package org.lecturecompressor.engine;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleConsumer;

/** Turns what the user asked for into a concrete encode, with estimates from real trials. */
public final class Strategy {
    public enum Mode {
        /** A filmed board: as small as the writing allows, and never above the asked size. */
        BOARD,
        SMART,
        /** Hardly distinguishable from the recording even in still pictures; noise is kept. */
        HIGHEST,
        HIGH,
        BALANCED,
        /** The slowest settings, for the smallest file with readable writing. */
        MAXIMUM,
        /** Fixed settings and thread count, so that every phone makes the same picture. */
        UNIFORM,
        LOSSLESS, TARGET, CUSTOM
    }

    /** Settings of {@link Mode#UNIFORM}; changing them changes what "the same everywhere" means. */
    private static final int UNIFORM_CRF = 24;
    private static final int UNIFORM_THREADS = 6;
    /**
     * Half the time of "medium" on a filmed board, for a difference of 0.4 VMAF at nearly the same
     * size. Hour-long queues on a phone make the time and the battery matter more than that.
     */
    public static final String BOARD_PRESET = Recipe.BOARD;
    /** Full encodes of a real filmed board were 1.22 to 1.28 times what three-second samples said. */
    private static final double SAMPLE_GROWTH = 1.25;
    /** Beyond this, small writing is lost whatever the size. */
    static final int WORST_CRF = 36;

    /**
     * @param targetMB  size of the whole file for TARGET, of every 30 minutes for BOARD
     * @param constant  CUSTOM with a bitrate: hold it at every moment
     * @param denoise   CUSTOM: remove sensor noise first
     * @param shortEdge requested picture size (720, 1080 ...), 0 keeps the source size
     * @param stricter  hold a higher quality floor (the "FHD+" rendition)
     * @param ranges    kept parts of the source in seconds
     */
    public record Request(Mode mode, Search.Compat compat, int shortEdge, boolean stricter,
                          double fps, int targetMB, Recipe.Codec codec, String preset, int crf,
                          int videoKbps, boolean constant, boolean denoise, int keySeconds,
                          boolean silent, int audioKbps, List<double[]> ranges) {
        public double seconds() {
            return ranges.stream().mapToDouble(range -> range[1] - range[0]).sum();
        }
    }

    /** What this processor build can do. */
    public record Device(boolean tenBit, boolean av1, boolean slow, int threads) {}

    public enum Audio { NONE, COPIED, CONVERTED }

    /**
     * @param floorMet    the trials reached the quality floor
     * @param notWorth    re-encoding would save next to nothing
     * @param degrades    the requested size is too small to keep the quality floor
     * @param seconds     expected encoding time on this device
     */
    public record Plan(Recipe recipe, Audio audio, int audioKbps, long bytes, long qualityBytes,
                       long sourceBytes, long seconds, Quality.Score score, boolean floorMet,
                       boolean notWorth, boolean degrades, int trials) {
        public Plan withRecipe(Recipe value) {
            return new Plan(value, audio, audioKbps, bytes, qualityBytes, sourceBytes, seconds, score, floorMet,
                    notWorth, degrades, trials);
        }
    }

    /** The requested mode cannot be honoured for this file on this device. */
    public static final class Unsupported extends IOException {
        public final String reason;

        public Unsupported(String reason) {
            super(reason);
            this.reason = reason;
        }
    }

    private final Ffmpeg ffmpeg;
    private final Control control;
    private final File work;
    private final Device device;

    public Strategy(Ffmpeg ffmpeg, Control control, File work, Device device) {
        this.ffmpeg = ffmpeg;
        this.control = control;
        this.work = work;
        this.device = device;
    }

    public Plan plan(MediaInfo source, Analyzer.Features features, Request request, long sourceFileBytes,
                     DoubleConsumer progress) throws IOException {
        if (!source.hasVideo() || source.width() < 2 || source.height() < 2 || source.durationMs() <= 0) {
            throw new Unsupported("video");
        }
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Work folder unavailable");
        double seconds = request.seconds();
        long sourceBytes = Math.round(sourceFileBytes * seconds / (source.durationMs() / 1000.0));

        Audio audio = Audio.NONE;
        int audioKbps = 0;
        long audioBytes = 0;
        if (!request.silent() && !source.audio().isEmpty()) {
            // Sound that is already as small as asked would only get worse.
            boolean copy = source.audioCopyable()
                    && (request.audioKbps() == 0 || source.audioWithin(request.audioKbps()));
            audio = copy ? Audio.COPIED : Audio.CONVERTED;
            for (var track : source.audio()) {
                int kbps = request.audioKbps() > 0 ? request.audioKbps()
                        : track.channels() == 1 ? 128 : track.channels() <= 2 ? 192 : 320;
                if (!copy) audioKbps = Math.max(audioKbps, kbps);
                long bps = copy ? (track.bps() > 0 ? track.bps() : 128_000) : kbps * 1000L;
                audioBytes += Math.round(bps * seconds / 8);
            }
        }

        int width = Analyzer.even(source.width());
        int height = Analyzer.even(source.height());
        if (request.shortEdge() > 0 && request.shortEdge() < source.shortEdge()) {
            double scale = (double) request.shortEdge() / source.shortEdge();
            width = Analyzer.even((int) Math.round(source.width() * scale));
            height = Analyzer.even((int) Math.round(source.height() * scale));
        }
        double fps = request.fps() > 0 && request.fps() < source.fps() - 0.01 ? request.fps() : 0;
        int keySeconds = request.keySeconds() > 0 ? request.keySeconds()
                : features.lecture() ? 10 : 5;

        var mode = request.mode();
        boolean h264Only = mode == Mode.BOARD || mode == Mode.UNIFORM
                || mode == Mode.CUSTOM && request.codec() == Recipe.Codec.H264
                || request.compat() == Search.Compat.H264_ONLY;
        // HDR keeps its 10-bit signal only through x265 Main10; elsewhere it becomes ordinary colour.
        boolean tenBit = source.hdr() && device.tenBit() && !h264Only
                && !(mode == Mode.CUSTOM && request.codec() == Recipe.Codec.AV1);
        if (source.hdr() && !tenBit && mode == Mode.LOSSLESS) throw new Unsupported("hdr");

        boolean maximum = mode == Mode.MAXIMUM;
        var effort = maximum ? Search.Effort.MAXIMUM : Search.Effort.SMART;
        var floor = Quality.Floor.of(mode == Mode.BOARD ? Analyzer.Kind.BOARD : features.kind(),
                (maximum || mode == Mode.BOARD) && !request.stricter());
        if (request.stricter() || mode == Mode.HIGHEST || mode == Mode.HIGH) floor = stricter(floor);
        // A screen recording has no sensor noise, and nothing may touch a lossless picture.
        boolean denoise = switch (mode) {
            case LOSSLESS, HIGHEST -> false;
            case CUSTOM -> request.denoise();
            case UNIFORM -> true;
            default -> features.grainy();
        };

        var codecs = new ArrayList<Recipe.Codec>();
        if (mode == Mode.CUSTOM) {
            codecs.add(request.codec());
        } else if (tenBit) {
            codecs.add(Recipe.Codec.HEVC);
        } else {
            if (mode == Mode.LOSSLESS) {
                codecs.add(request.compat() == Search.Compat.H264_ONLY ? Recipe.Codec.H264
                        : Recipe.Codec.HEVC);
            } else {
                codecs.add(Recipe.Codec.H264);
                // x265 is several times slower; on 32-bit processors it is not practical.
                if (!h264Only && !device.slow()) {
                    codecs.add(Recipe.Codec.HEVC);
                }
                if (!h264Only && request.compat() == Search.Compat.AV1 && device.av1()) codecs.add(Recipe.Codec.AV1);
            }
        }
        if (mode == Mode.CUSTOM && codecs.get(0) == Recipe.Codec.AV1 && !device.av1()) {
            throw new Unsupported("codec");
        }

        var search = new Search(ffmpeg, control, work, source, features).threads(device.threads());
        int[] done = {0};
        boolean fixed = mode == Mode.LOSSLESS || mode == Mode.CUSTOM || mode == Mode.UNIFORM;
        int expectedTrials = fixed ? 1
                : codecs.size() * (maximum ? 5 : 4);
        search.observe(trial -> progress.accept(Math.min(0.98, 0.1 + 0.88 * ++done[0] / expectedTrials)));
        int windows = seconds < 60 ? 2 : maximum ? 5 : 3;
        double length = maximum ? 4 : 3;
        try {
            search.prepare(request.ranges(), windows, length, new Recipe(codecs.get(0), "", 0, 0, false,
                    tenBit, width, height, fps, keySeconds, denoise, false, 0, 0, 0));
            progress.accept(0.1);

            if (fixed) {
                boolean lossless = mode == Mode.LOSSLESS;
                boolean custom = mode == Mode.CUSTOM;
                int kbps = custom ? request.videoKbps() : 0;
                var recipe = new Recipe(codecs.get(0),
                        custom ? request.preset() : preset(codecs.get(0), Search.Effort.SMART),
                        custom ? request.crf() : UNIFORM_CRF, kbps, lossless, tenBit, width, height, fps,
                        keySeconds, denoise, custom && kbps > 0 && request.constant(), 0, 0,
                        mode == Mode.UNIFORM ? UNIFORM_THREADS : 0);
                var trial = search.trial(recipe, floor, false);
                long bytes = size(trial, seconds, audioBytes, recipe, kbps);
                return new Plan(recipe, audio, audioKbps, bytes, bytes, sourceBytes,
                        time(trial, seconds, recipe), trial.worst(), trial.passes(),
                        !lossless && notWorth(bytes, sourceBytes), false, done[0]);
            }

            Search.Choice best = null;
            double bestBytes = 0;
            var choices = new ArrayList<Search.Choice>();
            for (var codec : codecs) {
                var base = new Recipe(codec, mode == Mode.BOARD ? BOARD_PRESET : preset(codec, effort), 0, 0, false, tenBit, width, height, fps,
                        keySeconds, denoise, false, 0, 0, 0);
                choices.add(search.best(base, floor, effort));
            }
            for (var choice : choices) {
                if (best == null || better(choice, best, maximum)) best = choice;
            }
            bestBytes = best.trial().videoBytesPerSecond() * seconds + audioBytes;
            long qualityBytes = Math.round(bestBytes * 1.005 + 4096);

            if (mode == Mode.BOARD) {
                var readable = Quality.Floor.readable();
                long wanted = boardBytes(request.targetMB(), seconds);
                int kbps = (int) ((wanted * 0.985 - audioBytes) * 8 / seconds / 1000);
                if (kbps < 100) throw new Unsupported("target");
                var finest = best.trial();
                var trial = finest;
                // Trials only sample the lecture, so a choice at the very limit counts as above it.
                // A filmed board also comes out larger than its samples; without this the finished
                // piece is over the limit and has to be encoded a second time.
                double growth = features.grainy() ? SAMPLE_GROWTH : 1;
                double limit = kbps * 0.98 / growth;
                // What fits is usually two to five steps away; how fast the size falls with each
                // step depends on the noise that is left, so it is learned from the trials.
                double slope = 0.25;
                var above = finest;
                for (int round = 0; round < 3 && kilobits(above) > limit; round++) {
                    int from = above.recipe().crf();
                    int next = from + Math.max(1, (int) Math.ceil(log2(kilobits(above) / limit) / slope - 0.2));
                    if (trial != finest) next = Math.min(next, trial.recipe().crf() - 1);
                    if (next <= from || next > WORST_CRF) break;
                    var tried = search.trial(finest.recipe().withCrf(next), readable, false);
                    slope = Math.max(0.12, log2(kilobits(finest) / kilobits(tried))
                            / (next - finest.recipe().crf()));
                    if (kilobits(tried) > limit) above = tried;
                    else trial = tried;
                    // A choice well below the limit gives away quality; look once more in between.
                    if (trial != finest && kilobits(trial) > limit * 0.85) break;
                }
                if (kilobits(trial) > limit) trial = above;
                if (kilobits(trial) > limit * 1.3) throw new Unsupported("target");
                boolean reached = trial == finest ? best.reachedFloor() : readable.accepts(trial.worst());
                var recipe = trial.recipe().withCap(kbps, finest.recipe().crf());
                long bytes = Math.min(wanted,
                        Math.round(trial.videoBytesPerSecond() * growth * seconds * 1.005) + audioBytes + 4096);
                return new Plan(recipe, audio, audioKbps, bytes, qualityBytes, sourceBytes,
                        time(trial, seconds, recipe), trial.worst(), reached, notWorth(bytes, sourceBytes),
                        !reached && trial != finest, done[0]);
            }

            if (mode == Mode.TARGET) {
                long wanted = request.targetMB() * 1_000_000L;
                int kbps = (int) ((wanted * 0.975 - audioBytes) * 8 / seconds / 1000);
                if (kbps < 30) throw new Unsupported("target");
                // Never spend more than the constant-quality choice needs.
                if (wanted >= qualityBytes * 1.03) {
                    return new Plan(best.trial().recipe(), audio, audioKbps, qualityBytes, qualityBytes,
                            sourceBytes, time(best.trial(), seconds, best.trial().recipe()),
                            best.trial().worst(), best.reachedFloor(), notWorth(qualityBytes, sourceBytes),
                            false, done[0]);
                }
                var recipe = best.trial().recipe().withBitrate(kbps);
                var trial = search.trial(recipe, floor, false);
                return new Plan(recipe, audio, audioKbps, wanted * 975 / 1000, qualityBytes, sourceBytes,
                        time(trial, seconds, recipe), trial.worst(), trial.passes(), false,
                        !trial.passes(), done[0]);
            }

            return new Plan(best.trial().recipe(), audio, audioKbps, qualityBytes, qualityBytes,
                    sourceBytes, time(best.trial(), seconds, best.trial().recipe()), best.trial().worst(),
                    best.reachedFloor(), notWorth(qualityBytes, sourceBytes), false, done[0]);
        } finally {
            search.cleanup();
        }
    }

    /** The most a board recording of this length may take; {@code perHalfHour} is in megabytes. */
    public static long boardBytes(int perHalfHour, double seconds) {
        return Math.round((perHalfHour > 0 ? perHalfHour : 300) * 1_000_000.0 * seconds / 1800);
    }

    private static double kilobits(Search.Trial trial) { return trial.videoBytesPerSecond() * 8 / 1000; }

    static double log2(double value) { return Math.log(value) / Math.log(2); }

    private static boolean better(Search.Choice next, Search.Choice current, boolean maximum) {
        if (next.reachedFloor() != current.reachedFloor()) return next.reachedFloor();
        double a = next.trial().videoBytesPerSecond();
        double b = current.trial().videoBytesPerSecond();
        if (maximum) return a < b;
        // Smart mode takes a much slower codec only when it saves a worthwhile amount.
        double slower = next.trial().secondsPerSecond() / Math.max(1e-6, current.trial().secondsPerSecond());
        if (slower > 1.6) return a < b * 0.78;
        if (slower < 0.62) return a < b * 1.22;
        return a < b;
    }

    static String preset(Recipe.Codec codec, Search.Effort effort) {
        boolean maximum = effort == Search.Effort.MAXIMUM;
        return switch (codec) {
            case H264 -> maximum ? "slow" : "medium";
            case HEVC -> maximum ? "medium" : "fast";
            case AV1 -> maximum ? "6" : "8";
        };
    }

    private static Quality.Floor stricter(Quality.Floor floor) {
        return new Quality.Floor(1 - (1 - floor.p1()) * 0.65, 1 - (1 - floor.p5()) * 0.65,
                1 - (1 - floor.mean()) * 0.65, floor.chroma() + 1);
    }

    private static boolean notWorth(long bytes, long sourceBytes) {
        return sourceBytes > 0 && bytes >= sourceBytes * 0.88;
    }

    private static long size(Search.Trial trial, double seconds, long audioBytes, Recipe recipe, int kbps) {
        double video = kbps > 0 && !recipe.lossless() ? kbps * 125.0 : trial.videoBytesPerSecond();
        return Math.round((video * seconds + audioBytes) * 1.005 + 4096);
    }

    private static long time(Search.Trial trial, double seconds, Recipe recipe) {
        return Math.max(1, Math.round(trial.secondsPerSecond() * seconds * (recipe.twoPass() ? 1.7 : 1)));
    }
}
