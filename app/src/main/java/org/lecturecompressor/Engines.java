package org.lecturecompressor;

import android.content.Context;
import android.database.Cursor;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.net.Uri;
import android.os.Process;
import android.provider.OpenableColumns;

import org.lecturecompressor.engine.Control;
import org.lecturecompressor.engine.MediaInfo;
import org.lecturecompressor.engine.Strategy;

import java.io.IOException;

/** Facts about this phone and the picked video, shared by the screens and the service. */
final class Engines {
    private Engines() {}

    static Strategy.Device device() {
        // The 32-bit build has no 10-bit x265 and no AV1 encoder, and is much slower.
        boolean wide = Process.is64Bit();
        return new Strategy.Device(wide, wide, !wide, 0);
    }

    static String displayName(Context context, Uri uri, String fallback) {
        return OutputFiles.displayName(context, uri, fallback);
    }

    static long size(Context context, Uri uri) {
        try (var descriptor = context.getContentResolver().openFileDescriptor(uri, "r")) {
            if (descriptor != null && descriptor.getStatSize() > 0) return descriptor.getStatSize();
        } catch (IOException | RuntimeException ignored) {
            // Fall back to what the provider reports.
        }
        try (Cursor cursor = context.getContentResolver().query(uri, new String[]{OpenableColumns.SIZE},
                null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) return Math.max(0, cursor.getLong(0));
        } catch (RuntimeException ignored) {
            return 0;
        }
        return 0;
    }

    static MediaInfo probe(Context context, Uri uri, Control control) throws IOException {
        var info = MediaInfo.probe(new AndroidFfmpeg(context, uri), control);
        if (!info.hasVideo() || info.durationMs() <= 0 || info.width() < 2 || info.height() < 2) {
            throw new IOException("Not a readable video");
        }
        return info;
    }

    static SourceInfo source(Context context, Uri uri, MediaInfo info) {
        return SourceInfo.of(displayName(context, uri, context.getString(R.string.source_name_default)),
                size(context, uri), info);
    }

    /** True when the phone has a hardware encoder for the MIME type. */
    static boolean hardwareEncoder(String mime) {
        for (MediaCodecInfo codec : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
            if (!codec.isEncoder() || !codec.isHardwareAccelerated()) continue;
            for (String type : codec.getSupportedTypes()) {
                if (type.equalsIgnoreCase(mime)) return true;
            }
        }
        return false;
    }
}
