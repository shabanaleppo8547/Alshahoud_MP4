package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.ExportException;

import org.lecturecompressor.engine.Control;
import org.lecturecompressor.engine.Ffmpeg;
import org.lecturecompressor.engine.MediaInfo;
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
@OptIn(markerClass = UnstableApi.class)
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

        return pictures(context, uri, info, clip, folder, start, length, recipe.width(), recipe.height(), control);
    }

    /** The same, made by the phone's own encoder exactly as the fast method will. */
    static Sample fast(Context context, Uri uri, MediaInfo info, SourceInfo source, JobSpec spec,
                       long startMs, long lengthMs, Control control) throws IOException {
        File folder = folder(context);
        OutputFiles.deleteTree(folder);
        if (!folder.mkdirs()) throw new IOException("Preview folder unavailable");
        long duration = info.durationMs();
        long length = Math.min(lengthMs, duration);
        long start = Math.max(0, Math.min(startMs, duration - length));
        var fast = Requests.fast(source, spec, spec.ranges(duration));
        boolean audio = !spec.silent && !info.audio().isEmpty();
        File clip = new File(folder, "sample.mp4");
        var request = new HardwareExport.Request(uri, fast.hevc() ? "video/hevc" : "video/avc", fast.width(),
                fast.height(), info.width(), info.height(), fast.plan().videoBps(), audio,
                audio && !info.audioCopyable() ? 192 : 0, true, info.hdr(), duration,
                List.of(new double[]{start / 1000.0, (start + length) / 1000.0}), false, false);
        try {
            HardwareExport.run(context, request, clip, control, percent -> { }, () -> false);
        } catch (ExportException error) {
            throw new IOException("The phone's encoder failed", error);
        }
        return pictures(context, uri, info, clip, folder, start, length, fast.width(), fast.height(), control);
    }

    /** Still pictures of the same instants from the original and the sample. */
    private static Sample pictures(Context context, Uri uri, MediaInfo info, File clip, File folder, long start,
                                   long length, int width, int height, Control control) throws IOException {
        var ffmpeg = new AndroidFfmpeg(context, uri);
        double fps = info.fps() > 0 ? info.fps() : 30;
        int every = Math.max(1, (int) Math.round(fps / 4));
        int limit = (int) Math.ceil(length / 1000.0 * fps / every);
        limit = Math.max(1, Math.min(limit, 24));
        String pick = "select=not(mod(n\\," + every + ")),scale=" + width + ":" + height
                + ":flags=lanczos+accurate_rnd,format=rgb24";
        ffmpeg.execute(List.of("-v", "error", "-nostdin", "-y", "-ss", seconds(start), "-t", seconds(length), "-i",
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
                Math.round(every * 1000.0 / fps), width, height);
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
