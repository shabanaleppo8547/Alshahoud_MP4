package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;

import org.lecturecompressor.engine.Control;
import org.lecturecompressor.engine.Ffmpeg;
import org.lecturecompressor.engine.MediaInfo;
import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Strategy;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * A short piece of the video compressed with the planned settings, for looking before committing.
 * Still pictures of the same instants from both versions allow an exact, zoomable comparison.
 *
 * @param clip     the compressed sample (with its sound), playable on the phone
 * @param original PNG frames of the source, scaled to the output size
 * @param encoded  PNG frames of the sample; {@code original.get(i)} and {@code encoded.get(i)} show
 *                 the same instant
 * @param startMs  where the sample starts in the source
 * @param frameMs  time between consecutive pictures
 */
record Sample(File clip, List<File> original, List<File> encoded, long startMs, long lengthMs,
              long frameMs, int width, int height) {

    /** Runs on a background thread. Deletes the previous sample first. */
    static Sample make(Context context, Uri uri, MediaInfo info, Strategy.Plan plan, long startMs,
                       long lengthMs, Control control) throws IOException {
        var recipe = plan.recipe();
        if (recipe == null) throw new IOException("No video settings");
        File folder = folder(context);
        OutputFiles.deleteTree(folder);
        if (!folder.mkdirs()) throw new IOException("Preview folder unavailable");
        long duration = info.durationMs();
        long length = Math.min(lengthMs, duration);
        long start = Math.max(0, Math.min(startMs, duration - length));
        var ffmpeg = new AndroidFfmpeg(context, uri);
        String from = seconds(start);
        String span = seconds(length);

        File clip = new File(folder, "sample.mp4");
        var encode = new ArrayList<>(List.of("-v", "error", "-nostdin", "-y", "-ss", from, "-t", span,
                "-i", Ffmpeg.SOURCE, "-map", "0:v:0", "-map", "0:a?"));
        // The sample is judged, not delivered: two-pass targets are approximated in one pass.
        encode.addAll(recipe.videoArgs(info, 0));
        if (plan.audio() == Strategy.Audio.NONE) encode.add("-an");
        else if (plan.audio() == Strategy.Audio.COPIED) encode.addAll(List.of("-c:a", "copy"));
        else encode.addAll(List.of("-c:a", "aac", "-b:a", plan.audioKbps() + "k"));
        encode.addAll(List.of("-movflags", "+faststart", "-f", "mp4", clip.getPath()));
        ffmpeg.execute(encode, control);

        double fps = info.fps() > 0 ? info.fps() : 30;
        int every = Math.max(1, (int) Math.round(fps / 4));
        int limit = (int) Math.ceil(length / 1000.0 * fps / every);
        limit = Math.max(1, Math.min(limit, 24));
        String pick = "select=not(mod(n\\," + every + "))," + Recipe.originalView(info, recipe.toneMapped(info),
                recipe.width(), recipe.height()) + "format=rgb24";
        ffmpeg.execute(List.of("-v", "error", "-nostdin", "-y", "-ss", from, "-t", span, "-i",
                Ffmpeg.SOURCE, "-map", "0:v:0", "-an", "-vf", pick, "-fps_mode", "passthrough",
                "-frames:v", Integer.toString(limit), new File(folder, "a%03d.png").getPath()), control);
        ffmpeg.execute(List.of("-v", "error", "-nostdin", "-y", "-i", clip.getPath(), "-map", "0:v:0",
                "-an", "-vf", "select=not(mod(n\\," + every + ")),format=rgb24", "-fps_mode",
                "passthrough", "-frames:v", Integer.toString(limit),
                new File(folder, "b%03d.png").getPath()), control);
        var original = files(folder, "a");
        var encoded = files(folder, "b");
        int count = Math.min(original.size(), encoded.size());
        if (count == 0) throw new IOException("The sample has no pictures");
        return new Sample(clip, original.subList(0, count), encoded.subList(0, count), start, length,
                Math.round(every * 1000.0 / fps), recipe.width(), recipe.height());
    }

    static File folder(Context context) {
        return new File(context.getCacheDir(), "sample");
    }

    private static List<File> files(File folder, String prefix) {
        File[] found = folder.listFiles((dir, name) -> name.startsWith(prefix) && name.endsWith(".png"));
        if (found == null) return List.of();
        Arrays.sort(found);
        return Arrays.asList(found);
    }

    private static String seconds(long ms) {
        return String.format(Locale.ROOT, "%.3f", ms / 1000.0);
    }
}
