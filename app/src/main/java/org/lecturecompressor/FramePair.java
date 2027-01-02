package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;

import org.lecturecompressor.engine.Control;
import org.lecturecompressor.engine.Ffmpeg;
import org.lecturecompressor.engine.Recipe;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** The same instant of a finished video and its original, as pictures of the same size. */
record FramePair(File original, File result) {
    static FramePair extract(Context context, QueueStore.Job job, long outputMs, Control control)
            throws IOException {
        File folder = new File(context.getCacheDir(), "compare");
        OutputFiles.deleteTree(folder);
        if (!folder.mkdirs()) throw new IOException("Compare folder unavailable");
        var out = job.output();
        var pair = new FramePair(new File(folder, "original.png"), new File(folder, "result.png"));
        // No frame starts in the last instant of a file.
        long at = Math.max(0, Math.min(outputMs, out.durationMs() - 500));
        var source = Engines.probe(context, Uri.parse(job.input()), control);
        var result = Engines.probe(context, Uri.parse(out.uri()), control);
        frame(context, Uri.parse(job.input()), Session.originalTime(job.source(), job.spec(), at),
                Recipe.originalView(source, source.hdr() && !result.hdr(), out.width(), out.height()),
                pair.original, control);
        frame(context, Uri.parse(out.uri()), at,
                Recipe.originalView(result, false, out.width(), out.height()), pair.result, control);
        return pair;
    }

    private static void frame(Context context, Uri uri, long at, String view, File file, Control control)
            throws IOException {
        new AndroidFfmpeg(context, uri).execute(List.of("-v", "error", "-nostdin", "-y", "-ss",
                String.format(Locale.ROOT, "%.3f", at / 1000.0), "-i", Ffmpeg.SOURCE, "-map", "0:v:0", "-frames:v", "1",
                "-vf", view + "format=rgb24",
                file.getPath()), control);
        if (file.length() == 0) throw new IOException("No picture at this position");
    }
}
