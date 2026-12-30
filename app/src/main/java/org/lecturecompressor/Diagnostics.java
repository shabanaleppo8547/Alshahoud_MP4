package org.lecturecompressor;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.ExportException;

import org.lecturecompressor.engine.Ffmpeg;

import java.util.Locale;

/** The technical side of a failure, kept on the job so that its cause can be reported and fixed. */
@OptIn(markerClass = UnstableApi.class)
final class Diagnostics {
    private Diagnostics() {}

    static String describe(Throwable error) {
        return chain(error, 400);
    }

    private static String chain(Throwable error, int limit) {
        var text = new StringBuilder();
        int depth = 0;
        for (var cause = error; cause != null && depth < 4; cause = cause.getCause(), depth++) {
            if (depth > 0) text.append(" < ");
            text.append(cause.getClass().getSimpleName());
            if (cause instanceof ExportException export) {
                text.append(' ').append(export.getErrorCodeName());
                if (export.codecInfo != null) text.append(' ').append(end(export.codecInfo.toString(), 200));
            }
            if (cause instanceof Ffmpeg.Failure failure) {
                text.append(" exit ").append(failure.exitCode).append(' ').append(end(failure.log, limit));
            } else if (cause.getMessage() != null) {
                text.append(": ").append(end(cause.getMessage(), depth == 0 ? limit : 300));
            }
        }
        return text.toString();
    }

    private static String end(String text, int limit) {
        if (text == null) return "";
        String trimmed = text.trim();
        return trimmed.length() <= limit ? trimmed : "…" + trimmed.substring(trimmed.length() - limit);
    }

    static String report(Context context, QueueStore.Job job, QueueStore.Problem stage, Throwable error) {
        String version = "?";
        try {
            version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException ignored) {
            // The app is always installed while it runs.
        }
        var source = job.source();
        return String.format(Locale.ROOT, "%s · %s %s · Android %d%n%dx%d %.0ffps %s %d MB %d s · %s%nat %s: %s",
                version, Build.MANUFACTURER, Build.MODEL, Build.VERSION.SDK_INT, source.width(),
                source.height(), source.fps(), source.videoCodec(), source.bytes() / 1_000_000,
                source.durationMs() / 1000, job.spec().mode, stage, chain(error, 1600));
    }
}
