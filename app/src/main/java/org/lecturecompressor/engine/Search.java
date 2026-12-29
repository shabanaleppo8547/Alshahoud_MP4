package org.lecturecompressor.engine;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Chooses encoder settings by trying them: short windows of the source are encoded, decoded back
 * and measured against the original, and the smallest setting that keeps every window above the
 * quality floor wins. Sizes and times reported to the user come from the same trials.
 */
public final class Search {
    /** Which decoders the user wants the result to depend on. */
    public enum Compat { H264_ONLY, HEVC, AV1 }

    /** How hard to look. */
    public enum Effort { SMART, MAXIMUM }

    /**
     * @param videoBytesPerSecond expected for the full encode
     * @param secondsPerSecond    encoding time per second of video, measured on this device
     */
    public record Trial(Recipe recipe, Quality.Score worst, boolean passes,
                        double videoBytesPerSecond, double secondsPerSecond) {}

    public record Choice(Trial trial, List<Trial> tried, boolean reachedFloor) {}

    /** A short piece of the source, decoded once and reused by every trial. */
    private record Window(double from, double length, File reference, int frames, int every) {}

    private final Ffmpeg ffmpeg;
    private final Control control;
    private final File work;
    private final MediaInfo source;
    private final Analyzer.Features features;
    private final List<Window> windows = new ArrayList<>();
    private int width;
    private int height;
    private double outputFps;
    private int threads;
    private Consumer<Trial> observer = trial -> {};

    public Search(Ffmpeg ffmpeg, Control control, File work, MediaInfo source,
                  Analyzer.Features features) {
        this.ffmpeg = ffmpeg;
        this.control = control;
        this.work = work;
        this.source = source;
        this.features = features;
    }

    public Search threads(int value) {
        threads = value;
        return this;
    }

    public Search observe(Consumer<Trial> value) {
        observer = value;
        return this;
    }

    /** Window start times spread over the kept parts of the video. */
    static List<double[]> positions(List<double[]> ranges, int count, double length) {
        double total = 0;
        for (var range : ranges) total += range[1] - range[0];
        var result = new ArrayList<double[]>();
        if (total <= count * length * 1.5) {
            // Too short to sample: use the start of each kept part, up to the budget.
            double budget = count * length;
            for (var range : ranges) {
                double take = Math.min(budget, range[1] - range[0]);
                if (take < 0.2) continue;
                result.add(new double[]{range[0], take});
                budget -= take;
            }
            return result;
        }
        for (int i = 0; i < count; i++) {
            double wanted = total * (i + 0.5) / count - length / 2;
            for (var range : ranges) {
                double span = range[1] - range[0];
                if (wanted < span) {
                    double from = range[0] + Math.max(0, Math.min(wanted, span - length));
                    result.add(new double[]{from, Math.min(length, span)});
                    break;
                }
                wanted -= span;
            }
        }
        return result;
    }

    /** Decodes the reference frames for the output picture size. */
    public void prepare(List<double[]> ranges, int count, double length, int width, int height,
                        double outputFps) throws IOException {
        this.width = width;
        this.height = height;
        this.outputFps = outputFps;
        double rate = outputFps > 0 ? outputFps : source.fps() > 0 ? source.fps() : 30;
        // About three measured frames per second, offset from whole seconds so that I, P and B
        // frames all get sampled.
        int every = Math.max(1, (int) Math.round(rate / 3) | 1);
        windows.clear();
        int index = 0;
        for (var position : positions(ranges, count, length)) {
            File reference = new File(work, "ref" + index++ + ".yuv");
            var args = new ArrayList<>(List.of("-v", "error", "-nostdin", "-y",
                    "-ss", Frames.seconds(position[0]), "-t", Frames.seconds(position[1]),
                    "-i", Ffmpeg.SOURCE, "-map", "0:v:0", "-an", "-sn", "-dn",
                    "-vf", referenceFilter(every), "-fps_mode", "passthrough",
                    "-f", "rawvideo", reference.getPath()));
            ffmpeg.execute(args, control);
            int frames = (int) (reference.length() / frameSize());
            if (frames > 0) windows.add(new Window(position[0], position[1], reference, frames, every));
        }
        if (windows.isEmpty()) throw new IOException("No frames to sample");
    }

    private String referenceFilter(int every) {
        String filter = "";
        if (width != source.width() || height != source.height()) {
            filter = "scale=" + width + ":" + height + ":flags=lanczos+accurate_rnd,";
        }
        if (outputFps > 0 && (source.fps() <= 0 || outputFps < source.fps() - 0.01)) {
            filter += "fps=" + Frames.seconds(outputFps) + ",";
        }
        return filter + "select=not(mod(n\\," + every + ")),format=yuv420p";
    }

    private int frameSize() {
        return width * height + 2 * ((width + 1) / 2) * ((height + 1) / 2);
    }

    public void cleanup() {
        for (var window : windows) {
            if (!window.reference().delete()) window.reference().deleteOnExit();
        }
        windows.clear();
    }

    /** Encodes every window with the recipe and measures the result. */
    public Trial trial(Recipe recipe, Quality.Floor floor, boolean stopEarly) throws IOException {
        double bytes = 0;
        double covered = 0;
        double elapsed = 0;
        boolean passes = true;
        Quality.Score worst = null;
        File out = new File(work, "trial.mkv");
        for (var window : windows) {
            var args = new ArrayList<>(List.of("-v", "error", "-nostdin", "-y",
                    "-ss", Frames.seconds(window.from()), "-t", Frames.seconds(window.length()),
                    "-i", Ffmpeg.SOURCE, "-map", "0:v:0", "-an", "-sn", "-dn"));
            args.addAll(recipe.videoArgs(source, threads));
            args.addAll(List.of("-fps_mode", "passthrough", "-f", "matroska", out.getPath()));
            long started = System.nanoTime();
            ffmpeg.execute(args, control);
            elapsed += (System.nanoTime() - started) / 1e9;
            bytes += expectedBytes(out, recipe) * window.length();
            covered += window.length();
            // Once a window has failed, the remaining ones only refine the size estimate.
            if (passes || !stopEarly) {
                var score = measure(window, out);
                if (worst == null || score.p5() < worst.p5()) worst = score;
                passes &= floor.accepts(score);
            }
            if (!passes && stopEarly) break;
        }
        if (!out.delete()) out.deleteOnExit();
        var trial = new Trial(recipe, worst, passes, bytes / covered, elapsed / covered);
        observer.accept(trial);
        return trial;
    }

    /**
     * Bytes per second the full encode would need. A short window carries one key frame, while the
     * real file has one every {@code keySeconds}, so the key frame is accounted separately.
     */
    private double expectedBytes(File encoded, Recipe recipe) throws IOException {
        var sizes = new ArrayList<Long>();
        var keys = new ArrayList<Boolean>();
        ffmpeg.lines(List.of("-v", "error", "-nostdin", "-i", encoded.getPath(), "-map", "0:v:0",
                "-c", "copy", "-f", "framemd5", "-"), control, line -> {
            if (line.startsWith("#")) return;
            String[] fields = line.split(",");
            if (fields.length >= 5) sizes.add(Long.parseLong(fields[4].trim()));
        });
        if (sizes.isEmpty()) throw new IOException("Trial produced no frames");
        double rate = recipe.fps() > 0 ? recipe.fps() : source.fps() > 0 ? source.fps() : 30;
        if (sizes.size() == 1) return sizes.get(0) * rate;
        long rest = 0;
        for (int i = 1; i < sizes.size(); i++) rest += sizes.get(i);
        double average = (double) rest / (sizes.size() - 1);
        double keys_ = Math.max(0, sizes.get(0) - average) / recipe.keySeconds();
        return average * rate + keys_;
    }

    private Quality.Score measure(Window window, File encoded) throws IOException {
        boolean denoise = features.noise() > 0.7;
        var quality = new Quality(width, height, denoise);
        var args = List.of("-v", "error", "-nostdin", "-i", encoded.getPath(), "-map", "0:v:0",
                "-vf", "select=not(mod(n\\," + window.every() + ")),format=yuv420p",
                "-fps_mode", "passthrough", "-f", "rawvideo", "pipe:1");
        int size = frameSize();
        byte[] reference = new byte[size];
        byte[] distorted = new byte[size];
        int measured = 0;
        try (var run = ffmpeg.start(args, control);
             var original = new DataInputStream(new BufferedInputStream(
                     new FileInputStream(window.reference()), 1 << 16))) {
            InputStream in = run.stdout();
            for (int i = 0; i < window.frames(); i++) {
                if (!fill(in, distorted)) break;
                original.readFully(reference);
                quality.add(reference, distorted);
                measured++;
            }
            byte[] rest = new byte[1 << 16];
            while (in.read(rest) >= 0) {
                // Drain so that the decoder can exit normally.
            }
            run.require();
        } catch (EOFException error) {
            throw new IOException("Reference frames are short", error);
        }
        if (measured < window.frames() - 1 || measured == 0) {
            throw new IOException("Trial lost frames: " + measured + " of " + window.frames());
        }
        return quality.score();
    }

    private static boolean fill(InputStream in, byte[] into) throws IOException {
        int filled = 0;
        while (filled < into.length) {
            int count = in.read(into, filled, into.length - filled);
            if (count < 0) return false;
            filled += count;
        }
        return true;
    }

    private record Scale(int low, int high, int start, int step, int fine) {}

    private static Scale scale(Recipe.Codec codec, Effort effort) {
        return switch (codec) {
            case H264 -> new Scale(17, 31, 25, 3, effort == Effort.MAXIMUM ? 1 : 2);
            case HEVC -> new Scale(18, 33, 27, 3, effort == Effort.MAXIMUM ? 1 : 2);
            case AV1 -> new Scale(20, 52, 38, 8, effort == Effort.MAXIMUM ? 2 : 4);
        };
    }

    /**
     * Largest constant-quality value (smallest file) whose every window stays above the floor,
     * found by stepping from a typical value and then bisecting.
     */
    public Choice best(Recipe base, Quality.Floor floor, Effort effort) throws IOException {
        var scale = scale(base.codec(), effort);
        var tried = new ArrayList<Trial>();
        Trial passed = null;
        int passedAt = -1;
        int failedAt = scale.high() + 1;
        int value = scale.start();
        while (true) {
            Trial trial = trial(base.withCrf(value), floor, true);
            tried.add(trial);
            if (trial.passes()) {
                passed = trial;
                passedAt = value;
                if (value >= scale.high() || failedAt <= scale.high()) break;
                value = Math.min(scale.high(), value + scale.step());
            } else {
                failedAt = value;
                if (passed != null || value <= scale.low()) break;
                value = Math.max(scale.low(), value - scale.step());
            }
        }
        while (passed != null && failedAt <= scale.high() && failedAt - passedAt > scale.fine()) {
            int middle = (passedAt + failedAt) / 2;
            Trial trial = trial(base.withCrf(middle), floor, true);
            tried.add(trial);
            if (trial.passes()) {
                passed = trial;
                passedAt = middle;
            } else {
                failedAt = middle;
            }
        }
        if (passed != null) {
            // Failed trials stop early, so their sizes are partial; the passing one saw all windows.
            return new Choice(passed, tried, true);
        }
        // Even the best quality step misses the floor (very noisy footage): use it and say so.
        return new Choice(trial(base.withCrf(scale.low()), floor, false), tried, false);
    }
}
