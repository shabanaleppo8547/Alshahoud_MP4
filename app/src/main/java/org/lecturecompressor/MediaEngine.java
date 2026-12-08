package org.lecturecompressor;

import android.content.Context;
import android.media.MediaCodecInfo;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;

import androidx.media3.common.Effect;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.muxer.BufferInfo;
import androidx.media3.muxer.Muxer;
import androidx.media3.muxer.MuxerException;
import androidx.media3.common.MediaItem;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.FrameDropEffect;
import androidx.media3.effect.Presentation;
import androidx.media3.transformer.AudioEncoderSettings;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.DefaultEncoderFactory;
import androidx.media3.transformer.DefaultMuxer;
import androidx.media3.transformer.EditedMediaItem;
import androidx.media3.transformer.EditedMediaItemSequence;
import androidx.media3.transformer.Effects;
import androidx.media3.transformer.EncoderUtil;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;
import androidx.media3.transformer.VideoEncoderSettings;

import com.google.common.collect.ImmutableList;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.IntConsumer;

@OptIn(markerClass = UnstableApi.class)
final class MediaEngine implements AutoCloseable {
    interface Checkpoint { void check() throws IOException; }
    record Verified(int width, int height, long durationMs, String mime) {}

    private final Context context;
    private final HandlerThread thread = new HandlerThread("LectureTransformer");
    private final Handler handler;

    MediaEngine(Context context) {
        this.context = context;
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    ExportResult export(QueueStore.Job job, Planner.Plan plan, File file, boolean software,
                        String requestedCodec, Checkpoint checkpoint, IntConsumer progress)
            throws IOException, ExportException {
        return export(job, plan, file, software, requestedCodec, true, checkpoint, progress);
    }

    ExportResult export(QueueStore.Job job, Planner.Plan plan, File file, boolean software,
                        String requestedCodec, boolean allowCbr, Checkpoint checkpoint,
                        IntConsumer progress) throws IOException, ExportException {
        var future = new CompletableFuture<ExportResult>();
        var finished = new CompletableFuture<Void>();
        var attempt = new Attempt();
        handler.post(() -> {
            try {
                attempt.transformer = makeTransformer(job, plan, software, requestedCodec, allowCbr, future);
                attempt.transformer.start(composition(job, plan), file.getAbsolutePath());
                handler.post(attempt.poll = new Runnable() {
                    @Override public void run() {
                        if (future.isDone()) return;
                        var holder = new ProgressHolder();
                        if (attempt.transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                            progress.accept(holder.progress);
                        }
                        handler.postDelayed(this, 750);
                    }
                });
            } catch (RuntimeException error) {
                future.completeExceptionally(error);
            }
        });
        try {
            while (true) {
                checkpoint.check();
                try {
                    return future.get(650, TimeUnit.MILLISECONDS);
                } catch (TimeoutException ignored) {
                    // Recheck storage, thermal status and cancellation while MediaCodec works.
                }
            }
        } catch (ExecutionException error) {
            if (error.getCause() instanceof ExportException export) throw export;
            throw new IOException("Transformer could not start", error.getCause());
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new IOException("Export thread interrupted", error);
        } finally {
            handler.post(() -> {
                try {
                    if (attempt.poll != null) handler.removeCallbacks(attempt.poll);
                    if (attempt.transformer != null) attempt.transformer.cancel();
                } finally {
                    finished.complete(null);
                }
            });
            try {
                finished.get(12, TimeUnit.SECONDS);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException error) {
                throw new IOException("Transformer did not stop", error);
            }
        }
    }

    private static final class PrivateMuxerFactory implements Muxer.Factory {
        private final DefaultMuxer.Factory delegate = new DefaultMuxer.Factory();

        @Override public ImmutableList<String> getSupportedSampleMimeTypes(int trackType) {
            return delegate.getSupportedSampleMimeTypes(trackType);
        }

        @Override public Muxer create(String path) throws MuxerException {
            Muxer muxer = delegate.create(path);
            return new Muxer() {
                @Override public int addTrack(Format format) throws MuxerException {
                    return muxer.addTrack(format);
                }
                @Override public void writeSampleData(int id, ByteBuffer data, BufferInfo info)
                        throws MuxerException {
                    muxer.writeSampleData(id, data, info);
                }
                @Override public void addMetadataEntry(Metadata.Entry entry) {
                    // Track orientation is in Format. Do not copy container metadata such as GPS.
                }
                @Override public void close() throws MuxerException { muxer.close(); }
            };
        }
    }

    private static final class Attempt {
        Transformer transformer;
        Runnable poll;
    }

    static boolean hasSoftwareEncoder(String mime) {
        return EncoderUtil.getSupportedEncoders(mime).stream().anyMatch(MediaCodecInfo::isSoftwareOnly);
    }

    static boolean encoderFailure(ExportException error) {
        return error.errorCode >= 4001 && error.errorCode <= 4003;
    }

    private Transformer makeTransformer(QueueStore.Job job, Planner.Plan plan, boolean software,
                                        String requestedCodec, boolean allowCbr, CompletableFuture<ExportResult> future) {
        var encoders = new DefaultEncoderFactory.Builder(context).setEnableFallback(true);
        boolean forceVideoEncode = !plan.passVideo() || !requestedCodec.equals(plan.videoMime())
                || plan.startMs() > 0;
        if (plan.video() && forceVideoEncode) {
            var tuning = new VideoEncoderSettings.Builder().setBitrate(plan.videoBps());
            switch (job.options().speed()) {
                case FAST -> tuning.setiFrameIntervalSeconds(3);
                case STANDARD -> tuning.setiFrameIntervalSeconds(5)
                        .setEncoderPerformanceParameters(Math.max(30, Math.round(plan.fps() * 2)), 1);
                case DETAIL -> tuning.setiFrameIntervalSeconds(8)
                        .setEncoderPerformanceParameters(Math.max(24, Math.round(plan.fps())), 1);
            }
            if (allowCbr && job.options().targetMB() > 0
                    && androidx.media3.transformer.EncoderSelector.DEFAULT.selectEncoderInfos(requestedCodec)
                    .stream().anyMatch(info -> supportsCbr(info, requestedCodec)) && !software) {
                tuning.setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
            }
            encoders.setRequestedVideoEncoderSettings(tuning.build());
        }
        if (plan.audio() && !plan.passAudio()) {
            encoders.setRequestedAudioEncoderSettings(new AudioEncoderSettings.Builder()
                    .setBitrate(plan.audioBps()).build());
        }
        if (software) {
            encoders.setVideoEncoderSelector(mime -> ImmutableList.copyOf(
                    EncoderUtil.getSupportedEncoders(mime).stream()
                            .filter(MediaCodecInfo::isSoftwareOnly).iterator()));
        }
        var builder = new Transformer.Builder(context).setLooper(thread.getLooper())
                .setEncoderFactory(encoders.build())
                .setUsePlatformDiagnostics(false)
                .setMuxerFactory(new PrivateMuxerFactory())
                .setMaxDelayBetweenMuxerSamplesMs(90_000)
                .addListener(new Transformer.Listener() {
                    @Override public void onCompleted(Composition composition, ExportResult result) {
                        future.complete(result);
                    }
                    @Override public void onError(Composition composition, ExportResult result,
                                                  ExportException error) {
                        future.completeExceptionally(error);
                    }
                });
        if (plan.video()) builder.setVideoMimeType(requestedCodec);
        if (plan.audio()) builder.setAudioMimeType(Planner.AAC);
        return builder.build();
    }

    private static Composition composition(QueueStore.Job job, Planner.Plan plan) {
        List<Effect> effects = new ArrayList<>();
        if (plan.video() && (plan.width() != job.source().width() || plan.height() != job.source().height())) {
            effects.add(Presentation.createForWidthAndHeight(plan.width(), plan.height(),
                    Presentation.LAYOUT_SCALE_TO_FIT));
        }
        if (plan.video() && job.source().fps() > 0 && plan.inputFps() - plan.fps() > 0.1f) {
            effects.add(FrameDropEffect.createDefaultFrameDropEffect(plan.fps()));
        }
        var clips = new ArrayList<EditedMediaItem>();
        if (plan.cutEndMs() > 0) {
            clips.add(clip(job, plan, plan.startMs(), plan.cutStartMs(), effects));
            clips.add(clip(job, plan, plan.cutEndMs(), plan.endMs(), effects));
        } else {
            clips.add(clip(job, plan, plan.startMs(), plan.endMs(), effects));
        }
        var composition = new Composition.Builder(new EditedMediaItemSequence.Builder(clips).build());
        if (job.source().hasHdr() && plan.video()) {
            composition.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL);
        }
        return composition.build();
    }

    private static EditedMediaItem clip(QueueStore.Job job, Planner.Plan plan, long start, long end,
                                        List<Effect> effects) {
        var item = new MediaItem.Builder().setUri(Uri.parse(job.input()));
        if (start > 0 || end < job.source().durationMs()) {
            item.setClippingConfiguration(new MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(start).setEndPositionMs(end).build());
        }
        return new EditedMediaItem.Builder(item.build())
                .setRemoveAudio(!plan.audio()).setRemoveVideo(!plan.video())
                .setEffects(new Effects(List.of(), effects)).build();
    }

    static Verified verify(File file, Planner.Plan plan) throws IOException {
        if (file.length() == 0) throw new IOException("No output");
        try (MediaMetadataRetriever metadata = new MediaMetadataRetriever()) {
            metadata.setDataSource(file.getAbsolutePath());
            int width = value(metadata, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            int height = value(metadata, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            int rotation = value(metadata, MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            int duration = value(metadata, MediaMetadataRetriever.METADATA_KEY_DURATION);
            boolean hasVideo = "yes".equals(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO));
            boolean hasAudio = "yes".equals(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO));
            if (rotation == 90 || rotation == 270) {
                int swap = width;
                width = height;
                height = swap;
            }
            double ratio = hasVideo && height > 0
                    ? (double) width * plan.height() / ((double) height * plan.width()) : 1;
            long tolerance = Math.max(1200, plan.fps() > 0 ? Math.round(2500 / plan.fps()) : 1200);
            if (duration <= 0 || plan.video() != hasVideo || plan.audio() != hasAudio
                    || hasVideo && (width < 2 || height < 2 || ratio < 0.87 || ratio > 1.15)
                    || Math.abs(duration - plan.durationMs()) > tolerance) {
                throw new IOException("Output tracks or duration do not match the export");
            }
            return new Verified(width, height, duration, outputCodec(file, plan.video()));
        } catch (RuntimeException error) {
            throw new IOException("Export could not be read", error);
        }
    }

    private static boolean supportsCbr(MediaCodecInfo info, String codec) {
        return info.getCapabilitiesForType(codec).getEncoderCapabilities()
                .isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
    }

    private static String outputCodec(File file, boolean video) throws IOException {
        var extractor = new android.media.MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            for (int index = 0; index < extractor.getTrackCount(); index++) {
                String mime = extractor.getTrackFormat(index).getString(android.media.MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith(video ? "video/" : "audio/")) return mime;
            }
            throw new IOException("Missing encoded track");
        } finally {
            extractor.release();
        }
    }

    private static int value(MediaMetadataRetriever metadata, int key) {
        String result = metadata.extractMetadata(key);
        return result == null ? 0 : Integer.parseInt(result);
    }

    @Override public void close() {
        thread.quitSafely();
    }
}
