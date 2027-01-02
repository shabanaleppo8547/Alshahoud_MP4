package org.lecturecompressor.engine;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;

/**
 * Produces one output file. Video is encoded in chunks that are kept in the work folder, so an
 * interrupted job (app killed, system time limit, reboot) continues from the last finished chunk.
 * Audio is taken from the source as it is, over exactly the same time ranges, and every frame keeps
 * its original timestamp.
 */
public final class Encoder {
    /** Chunk timestamps are shifted by this much so that none of them is ever negative. */
    private static final int LEAD = 10;

    /**
     * @param ranges       kept parts of the source in seconds, in order
     * @param video        null for audio-only output
     * @param keepAudio    whether the output has sound
     * @param audioKbps    0 copies the source track unchanged
     * @param chunkSeconds longest piece encoded in one process
     */
    public record Job(List<double[]> ranges, Recipe video, boolean keepAudio, int audioKbps,
                      int chunkSeconds) {
        public double seconds() {
            return ranges.stream().mapToDouble(range -> range[1] - range[0]).sum();
        }
    }

    public record Result(long bytes, long videoFrames, long durationMs, MediaInfo info) {}

    private final Ffmpeg ffmpeg;
    private final Control control;
    private final File work;
    private final MediaInfo source;
    private int threads;

    public Encoder(Ffmpeg ffmpeg, Control control, File work, MediaInfo source) {
        this.ffmpeg = ffmpeg;
        this.control = control;
        this.work = work;
        this.source = source;
    }

    public Encoder threads(int value) {
        threads = value;
        return this;
    }

    private record Chunk(double from, double length) {}

    private List<Chunk> chunks(Job job) {
        var result = new ArrayList<Chunk>();
        // Without an index, seeking is not exact; two-pass keeps one rate plan per kept range.
        boolean split = source.seekable() && !job.video().twoPass();
        for (var range : job.ranges()) {
            double length = range[1] - range[0];
            int pieces = split ? (int) Math.max(1, Math.ceil(length / job.chunkSeconds() - 0.25)) : 1;
            double step = length / pieces;
            for (int i = 0; i < pieces; i++) {
                double from = range[0] + i * step;
                double to = i == pieces - 1 ? range[1] : range[0] + (i + 1) * step;
                result.add(new Chunk(from, to - from));
            }
        }
        return result;
    }

    /** Encodes into {@code output} (an MP4 or M4A path). Progress runs from 0 to 1. */
    public Result run(Job job, File output, DoubleConsumer progress) throws IOException {
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Work folder unavailable");
        double total = job.seconds();
        var videoList = new ArrayList<String>();
        long frames = 0;
        if (job.video() != null) {
            var files = new ArrayList<File>();
            var lengths = new ArrayList<Double>();
            double pictureless = 0;
            double done = 0;
            int index = 0;
            var budget = new Budget(job.video(), total);
            for (var chunk : chunks(job)) {
                File file = new File(work, "v" + index + ".mkv");
                File count = new File(work, "v" + index + ".frames");
                index++;
                if (!file.isFile() || !count.isFile()) {
                    double before = done;
                    double[] shown = {0};
                    double quality = budget.quality();
                    for (int attempt = 0; ; attempt++) {
                        encodeChunk(job.video(), quality, chunk, file, count, position -> {
                            // A repeated piece does not move the progress backwards.
                            shown[0] = Math.max(shown[0], position);
                            progress.accept(0.97 * (before + shown[0]) / total);
                        });
                        double higher = budget.retry(file.length(), chunk.length(), quality);
                        if (higher <= quality || attempt == 3) break;
                        quality = higher;
                    }
                    writeText(new File(work, "v" + (index - 1) + ".crf"), Double.toString(quality));
                }
                budget.spent(file.length(), chunk.length(), readQuality(index - 1, job.video()));
                long held = readLong(count);
                frames += held;
                done += chunk.length();
                progress.accept(0.97 * done / total);
                // The sound can outlast the picture: such a stretch holds the neighbouring frame.
                if (held > 0) {
                    files.add(file);
                    lengths.add(chunk.length());
                } else if (files.isEmpty()) {
                    pictureless += chunk.length();
                } else {
                    lengths.set(lengths.size() - 1, lengths.get(lengths.size() - 1) + chunk.length());
                }
            }
            if (files.isEmpty()) throw new IOException("Encoder produced no frames");
            for (int i = 0; i < files.size(); i++) {
                // The duration directive places the next chunk exactly, whatever this one holds.
                // An earlier in-point delays the first picture past a silent-picture start.
                double lead = i == 0 ? LEAD - pictureless : LEAD;
                double length = i == 0 ? lengths.get(i) + pictureless : lengths.get(i);
                videoList.add("file '" + escape(files.get(i)) + "'\ninpoint " + Frames.seconds(lead)
                        + "\nduration " + Frames.seconds(length) + "\n");
            }
        }
        boolean sound = job.keepAudio() && !source.audio().isEmpty();
        var audioList = new ArrayList<String>();
        if (sound) {
            int index = 0;
            for (var range : job.ranges()) {
                File file = new File(work, "a" + index++ + ".m4a");
                extractAudio(range, job.audioKbps(), file);
                audioList.add("file '" + escape(file) + "'\ninpoint 0\nduration "
                        + Frames.seconds(range[1] - range[0]) + "\n");
            }
        }
        if (job.video() == null && !sound) throw new IOException("Nothing to write");
        progress.accept(0.98);
        mux(job, videoList, audioList, output);
        var result = verify(job, output, frames);
        progress.accept(1);
        return result;
    }

    private double readQuality(int index, Recipe recipe) throws IOException {
        File file = new File(work, "v" + index + ".crf");
        if (!file.isFile()) return recipe.crf();
        try {
            return Double.parseDouble(new String(java.nio.file.Files.readAllBytes(file.toPath()),
                    StandardCharsets.UTF_8).trim());
        } catch (NumberFormatException error) {
            throw new IOException("Damaged work file", error);
        }
    }

    /**
     * Keeps a constant-quality encode below {@link Recipe#capKbps}. Every piece starts from the
     * planned quality; when the pieces so far have used more or less than their share, the next one
     * is made smaller or better. Compared with two passes over the whole lecture this takes half the time and
     * can be resumed, and calm parts leave their unused bits to busy ones.
     */
    static final class Budget {
        private final Recipe recipe;
        private double left;
        private double seconds;
        /** Size of the lecture per second at the planned quality, learned from finished pieces. */
        private double rate;
        private double weight;

        /**
         * The limit is a promise, so it holds even where {@link Strategy#WORST_CRF} is not enough.
         * Only footage full of movement gets here, and the plan has already warned about it.
         */
        static final double LAST_RESORT = 44;

        Budget(Recipe recipe, double seconds) {
            this.recipe = recipe;
            this.seconds = seconds;
            left = recipe.capKbps() * 125.0 * seconds;
        }

        private boolean off() { return recipe.capKbps() <= 0; }

        /** Steps of x264's scale that halve the size of a filmed board; 6 is the textbook value. */
        private static final double HALVING = 4;

        private static double shrink(double crf) { return Math.pow(2, -crf / HALVING); }

        double quality() {
            if (off() || rate <= 0) return recipe.crf();
            double allowed = Math.max(1, left) / seconds;
            double more = HALVING * Strategy.log2(rate / allowed);
            return Math.min(LAST_RESORT, Math.max(recipe.finestCrf(), round(recipe.crf() + more)));
        }

        /** A higher value when this piece took so much that the rest would have to suffer for it. */
        double retry(long bytes, double length, double quality) {
            if (off() || quality >= LAST_RESORT) return quality;
            double rest = seconds - length;
            double allowed = left * length / seconds;
            // The last piece has nobody to borrow from; earlier ones may take half as much again.
            if (rest < 1 ? bytes <= left : bytes <= allowed * 1.5) return quality;
            double goal = rest < 1 ? left * 0.97 : allowed * 1.2;
            // Coarse pictures shrink more slowly, and every attempt costs the whole piece again.
            double halving = quality >= 30 ? 7 : HALVING;
            return Math.min(LAST_RESORT, round(quality + Math.max(0.5, halving * Strategy.log2(bytes / goal))));
        }

        void spent(long bytes, double length, double quality) {
            if (off()) return;
            left -= bytes;
            seconds = Math.max(0.001, seconds - length);
            double planned = bytes / length / shrink(quality - recipe.crf());
            // Recent pieces say more about what comes next.
            weight = weight * 0.7 + length;
            rate += (planned - rate) * length / weight;
        }

        private static double round(double value) { return Math.ceil(value * 4) / 4; }
    }

    private void encodeChunk(Recipe recipe, double quality, Chunk chunk, File file, File count, DoubleConsumer position)
            throws IOException {
        File partial = new File(work, file.getName() + ".part");
        var args = new ArrayList<>(List.of("-v", "error", "-nostdin", "-y", "-progress", "pipe:1",
                "-nostats"));
        boolean indexed = source.seekable();
        double offset = LEAD;
        if (indexed) {
            // Input seeking with original timestamps; the offset moves the chunk start to LEAD.
            args.addAll(List.of("-copyts", "-ss", Frames.seconds(chunk.from()),
                    "-t", Frames.seconds(chunk.length()), "-i", Ffmpeg.SOURCE));
            offset = LEAD - source.startSeconds() - chunk.from();
        } else {
            args.addAll(List.of("-i", Ffmpeg.SOURCE));
            if (chunk.from() > 0) args.addAll(List.of("-ss", Frames.seconds(chunk.from())));
            if (chunk.from() > 0 || chunk.from() + chunk.length() < source.durationMs() / 1000.0 - 0.05) {
                args.addAll(List.of("-t", Frames.seconds(chunk.length())));
            }
        }
        args.addAll(List.of("-map", "0:v:0", "-an", "-sn", "-dn"));
        var encoding = new ArrayList<>(recipe.videoArgs(source, threads));
        int constant = encoding.indexOf("-crf") + 1;
        if (constant > 0) encoding.set(constant, String.format(java.util.Locale.ROOT, "%.2f", quality));
        if (indexed) {
            // Before a late-starting picture, input seeking hands out that picture's first
            // seconds; trimming by time keeps each frame in exactly one chunk.
            double begin = source.startSeconds() + chunk.from();
            String trim = "trim=start=" + Frames.seconds(begin);
            if (chunk.from() + chunk.length() < source.durationMs() / 1000.0 - 0.05) {
                trim += ":end=" + Frames.seconds(begin + chunk.length());
            }
            int filter = encoding.indexOf("-vf") + 1;
            encoding.set(filter, trim + "," + encoding.get(filter));
        }
        args.addAll(encoding);
        args.addAll(List.of("-fps_mode", "passthrough", "-enc_time_base:v", "1/90000",
                "-avoid_negative_ts", "disabled", "-output_ts_offset", Frames.seconds(offset),
                "-f", "matroska"));
        long[] frames = {0};
        java.util.function.Consumer<String> watch = line -> {
            if (line.startsWith("frame=")) {
                frames[0] = parse(line.substring(6), frames[0]);
                double rate = recipe.fps() > 0 ? recipe.fps() : source.fps() > 0 ? source.fps() : 30;
                position.accept(Math.min(chunk.length(), frames[0] / rate));
            }
        };
        if (recipe.twoPass()) {
            var first = new ArrayList<>(args);
            first.addAll(List.of("-pass", "1", "-passlogfile", new File(work, "twopass").getPath(), "-y",
                    partial.getPath()));
            ffmpeg.lines(first, control, line -> {
                if (line.startsWith("frame=")) {
                    double rate = source.fps() > 0 ? source.fps() : 30;
                    position.accept(Math.min(chunk.length(), parse(line.substring(6), 0) / rate) / 2);
                }
            });
            args.addAll(List.of("-pass", "2", "-passlogfile", new File(work, "twopass").getPath()));
        }
        args.add(partial.getPath());
        ffmpeg.lines(args, control, watch);
        writeText(count, Long.toString(frames[0]));
        if (!partial.renameTo(file)) throw new IOException("Could not keep the finished chunk");
    }

    private static long parse(String value, long fallback) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private void extractAudio(double[] range, int kbps, File file) throws IOException {
        double start = source.startSeconds();
        var args = new ArrayList<>(List.of("-v", "error", "-nostdin", "-y", "-copyts",
                "-i", Ffmpeg.SOURCE));
        // A range from the very beginning is not seeked: seeking would drop the encoder's priming
        // packet, which sits just before time zero and belongs to the original sound.
        if (range[0] > 0) args.addAll(List.of("-ss", Frames.seconds(start + range[0])));
        if (range[1] < source.durationMs() / 1000.0 - 0.05) {
            args.addAll(List.of("-to", Frames.seconds(start + range[1])));
        }
        args.addAll(List.of("-map", "0:a", "-vn", "-sn", "-dn"));
        if (kbps > 0) args.addAll(List.of("-c:a", "aac", "-b:a", kbps + "k"));
        else args.addAll(List.of("-c:a", "copy"));
        if (range[0] <= 0 && start != 0) args.addAll(List.of("-output_ts_offset", Frames.seconds(-start)));
        args.addAll(List.of("-avoid_negative_ts", "disabled", "-f", "mp4", file.getPath()));
        ffmpeg.execute(args, control);
    }

    private void mux(Job job, List<String> video, List<String> audio, File output) throws IOException {
        var args = new ArrayList<>(List.of("-v", "error", "-nostdin", "-y", "-copyts"));
        if (!video.isEmpty()) args.addAll(List.of("-f", "concat", "-safe", "0", "-i", list("video.txt", video)));
        if (audio.size() == 1) args.addAll(List.of("-i", new File(work, "a0.m4a").getPath()));
        else if (!audio.isEmpty()) args.addAll(List.of("-f", "concat", "-safe", "0", "-i", list("audio.txt", audio)));
        if (!video.isEmpty()) args.addAll(List.of("-map", "0:v:0"));
        if (!audio.isEmpty()) args.addAll(List.of("-map", (video.isEmpty() ? "0" : "1") + ":a"));
        args.addAll(List.of("-c", "copy", "-map_metadata", "-1", "-map_chapters", "-1"));
        if (job.video() != null && job.video().codec() == Recipe.Codec.HEVC) {
            args.addAll(List.of("-tag:v", "hvc1"));
        }
        args.addAll(List.of("-movflags", "+faststart", "-f", "mp4", output.getPath()));
        ffmpeg.execute(args, control);
    }

    private String list(String name, List<String> entries) throws IOException {
        File file = new File(work, name);
        writeText(file, "ffconcat version 1.0\n" + String.join("", entries));
        return file.getPath();
    }

    private static String escape(File file) {
        return file.getAbsolutePath().replace("'", "'\\''");
    }

    /** Counts packets and decodes pieces of the finished file before it is accepted. */
    private Result verify(Job job, File output, long expectedFrames) throws IOException {
        if (output.length() == 0) throw new IOException("No output");
        var info = MediaInfo.probeFile(ffmpeg, control, output.getPath());
        double expected = job.seconds();
        long[] packets = {0};
        if (job.video() != null) {
            var recipe = job.video();
            if (!info.videoCodec().equals(recipe.codec().probeName())) {
                throw new IOException("Output codec is " + info.videoCodec());
            }
            if (info.width() != recipe.width() || info.height() != recipe.height()) {
                throw new IOException("Output is " + info.width() + "x" + info.height());
            }
            ffmpeg.lines(List.of("-v", "error", "-nostdin", "-i", output.getPath(), "-map", "0:v:0",
                    "-c", "copy", "-f", "framemd5", "-"), control, line -> {
                if (!line.startsWith("#") && !line.isEmpty()) packets[0]++;
            });
            // Every encoded frame must be in the file: a lost or doubled frame shows here.
            if (packets[0] != expectedFrames) {
                throw new IOException("Output has " + packets[0] + " frames, expected " + expectedFrames);
            }
        }
        if (job.keepAudio() && !source.audio().isEmpty() && info.audio().size() != source.audio().size()) {
            throw new IOException("Output lost an audio track");
        }
        // The source's picture can end slightly before its container says; allow a short tail.
        double tolerance = Math.max(2.0, expected * 0.002);
        double actual = info.durationMs() / 1000.0;
        // A recording's sound can end before its picture, so a sound-only result may be shorter.
        boolean wrong = job.video() == null ? actual <= 0 || actual > expected + tolerance
                : Math.abs(actual - expected) > tolerance;
        if (wrong) {
            throw new IOException("Output lasts " + info.durationMs() / 1000.0 + " s, expected " + expected);
        }
        double length = info.durationMs() / 1000.0;
        double[] probes = {0, length / 2, Math.max(0, length - 3)};
        for (double at : probes) {
            var args = new ArrayList<>(List.of("-v", "error", "-nostdin", "-xerror"));
            if (at > 0) args.addAll(List.of("-ss", Frames.seconds(at)));
            args.addAll(List.of("-i", output.getPath(), "-t", "2", "-f", "null", "-"));
            ffmpeg.execute(args, control);
        }
        return new Result(output.length(), packets[0], info.durationMs(), info);
    }

    private static long readLong(File file) throws IOException {
        try (var in = new java.io.FileInputStream(file)) {
            byte[] data = new byte[32];
            int count = in.read(data);
            return Long.parseLong(new String(data, 0, Math.max(0, count), StandardCharsets.UTF_8).trim());
        } catch (NumberFormatException error) {
            throw new IOException("Damaged work file", error);
        }
    }

    private static void writeText(File file, String text) throws IOException {
        try (var stream = new FileOutputStream(file);
             var writer = new BufferedWriter(new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
            writer.write(text);
            writer.flush();
            stream.getFD().sync();
        }
    }
}
