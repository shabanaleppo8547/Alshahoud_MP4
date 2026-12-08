package org.lecturecompressor;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.IOException;

final class VideoInspector {
    private VideoInspector() {}

    static Planner.Source inspect(Context context, Uri uri, boolean sampleMotion) throws IOException {
        String name = "";
        long bytes = 0;
        try (Cursor cursor = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                name = cursor.getString(0);
                bytes = cursor.getLong(1);
            }
        }
        if (bytes <= 0) {
            try (var descriptor = context.getContentResolver().openFileDescriptor(uri, "r")) {
                if (descriptor != null) bytes = Math.max(0, descriptor.getStatSize());
            }
        }

        MediaExtractor extractor = new MediaExtractor();
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            extractor.setDataSource(context, uri, null);
            metadata.setDataSource(context, uri);
            MediaFormat video = null;
            MediaFormat audio = null;
            int videoIndex = -1;
            int videoTracks = 0;
            int audioTracks = 0;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME, "");
                if (mime.startsWith("video/")) {
                    videoTracks++;
                    video = format;
                    videoIndex = i;
                }
                if (mime.startsWith("audio/")) {
                    audioTracks++;
                    audio = format;
                }
            }
            if (video == null) throw new IOException("Missing video track");
            if (videoTracks > 1 || audioTracks > 1) throw new MultipleTracksException();
            long videoDuration = longValue(video, MediaFormat.KEY_DURATION, 0) / 1000;
            long duration = videoDuration > 0 ? videoDuration
                    : number(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            int width = video.getInteger(MediaFormat.KEY_WIDTH, 0);
            int height = video.getInteger(MediaFormat.KEY_HEIGHT, 0);
            if (width < 2 || height < 2 || duration <= 0) throw new IOException("Invalid media dimensions or duration");
            int rotation = (int) number(metadata.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
            if (rotation == 90 || rotation == 270) {
                int swap = width;
                width = height;
                height = swap;
            }
            float fps = frameRate(video);
            var cadence = sampleCadence(extractor, videoIndex);
            if (fps <= 0) fps = cadence.fps();
            long totalBps = bytes > 0 ? Math.round(bytes * 8_000.0 / duration)
                    : number(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE));
            int audioBps = audio == null ? 0 : audio.getInteger(MediaFormat.KEY_BIT_RATE, 0);
            int videoBps = video.getInteger(MediaFormat.KEY_BIT_RATE, 0);
            if (audioBps == 0 && audio != null && videoBps > 0 && totalBps > videoBps) {
                long difference = totalBps - videoBps;
                if (difference <= 512_000) audioBps = (int) difference;
            }
            long estimatedVideoBps = videoBps > 0 ? videoBps : (long) Math.max(0,
                    totalBps - (audio == null ? 0 : audioBps > 0 ? audioBps : Math.min(96_000, totalBps * 0.18)));
            boolean hdr = switch (video.getInteger(MediaFormat.KEY_COLOR_TRANSFER, -1)) {
                case MediaFormat.COLOR_TRANSFER_HLG, MediaFormat.COLOR_TRANSFER_ST2084 -> true;
                default -> false;
            };
            return new Planner.Source(name == null ? "" : name, bytes, duration, width, height,
                    fps, video.getString(MediaFormat.KEY_MIME, ""),
                    audio == null ? "" : audio.getString(MediaFormat.KEY_MIME, ""), estimatedVideoBps,
                    audioBps, audio == null ? 0 : audio.getInteger(MediaFormat.KEY_CHANNEL_COUNT, 0),
                    audio == null ? 0 : audio.getInteger(MediaFormat.KEY_SAMPLE_RATE, 0),
                    sampleMotion ? estimateMotion(metadata, duration) : -1, rotation, hdr,
                    audio == null ? 0 : longValue(audio, MediaFormat.KEY_DURATION, 0) / 1000,
                    cadence.variable());
        } finally {
            extractor.release();
        }
    }

    private static float frameRate(MediaFormat format) {
        try {
            Number value = format.getNumber(MediaFormat.KEY_FRAME_RATE);
            return value != null && value.floatValue() > 0 ? value.floatValue() : 0;
        } catch (ClassCastException ignored) {
            return 0;
        }
    }

    private static long longValue(MediaFormat format, String key, long fallback) {
        Number value = format.getNumber(key);
        return value != null ? value.longValue() : fallback;
    }

    static final class MultipleTracksException extends IOException {}

    private record Cadence(float fps, boolean variable) {}

    private static Cadence sampleCadence(MediaExtractor extractor, int index) {
        extractor.selectTrack(index);
        long[] timestamps = new long[150];
        int count = 0;
        while (count < timestamps.length) {
            long time = extractor.getSampleTime();
            if (time < 0) break;
            timestamps[count++] = time;
            if (!extractor.advance()) break;
        }
        if (count < 3) return new Cadence(0, true);
        java.util.Arrays.sort(timestamps, 0, count);
        long span = timestamps[count - 1] - timestamps[0];
        if (span <= 0) return new Cadence(0, true);
        double interval = (double) span / (count - 1);
        int irregular = 0;
        for (int i = 1; i < count; i++) {
            if (Math.abs(timestamps[i] - timestamps[i - 1] - interval) > interval * 0.22) irregular++;
        }
        return new Cadence((count - 1) * 1_000_000f / span, irregular >= 2);
    }

    private static float estimateMotion(MediaMetadataRetriever metadata, long duration) {
        final int width = 96;
        final int height = 54;
        int[] current = new int[width * height];
        int[] previous = new int[current.length];
        double score = 0;
        int pairs = 0;
        for (int i = 1; i <= 2; i++) {
            long start = duration * i / 3;
            try {
                if (!readLuma(metadata, start, width, height, previous)
                        || !readLuma(metadata, Math.min(duration - 1, start + 700), width, height, current)) {
                    continue;
                }
                int changed = 0;
                for (int p = 0; p < current.length; p++) {
                    if (Math.abs(current[p] - previous[p]) > 18) changed++;
                }
                score += (double) changed / current.length;
                pairs++;
            } catch (RuntimeException ignored) {
                // The clip can still be exported when the device cannot decode preview frames.
            }
        }
        return pairs > 0 ? (float) (score / pairs) : -1;
    }

    private static boolean readLuma(MediaMetadataRetriever metadata, long ms, int width, int height, int[] luminance) {
        Bitmap frame = metadata.getScaledFrameAtTime(ms * 1000,
                MediaMetadataRetriever.OPTION_CLOSEST, width, height);
        if (frame == null) return false;
        Bitmap grid = frame;
        try {
            if (frame.getWidth() != width || frame.getHeight() != height) {
                grid = Bitmap.createScaledBitmap(frame, width, height, true);
            }
            grid.getPixels(luminance, 0, width, 0, 0, width, height);
            for (int i = 0; i < luminance.length; i++) {
                int color = luminance[i];
                luminance[i] = (54 * ((color >>> 16) & 255) + 183 * ((color >>> 8) & 255)
                        + 19 * (color & 255)) / 256;
            }
            return true;
        } finally {
            if (grid != frame) grid.recycle();
            frame.recycle();
        }
    }

    static boolean hasHardwareHevc() {
        for (MediaCodecInfo codec : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!codec.isEncoder() || !codec.isHardwareAccelerated()) continue;
            for (String mime : codec.getSupportedTypes()) {
                if (Planner.HEVC.equalsIgnoreCase(mime)) return true;
            }
        }
        return false;
    }

    private static long number(String value) {
        if (value == null) return 0;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }
}
