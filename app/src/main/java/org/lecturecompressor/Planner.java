package org.lecturecompressor;

/** Device-independent export planning. Bitrates are in bits per second, sizes in bytes. */
final class Planner {
    static final long MB = 1_000_000L;
    static final String AVC = "video/avc";
    static final String HEVC = "video/hevc";
    static final String AAC = "audio/mp4a-latm";

    enum Level {
        HIGHEST(2_260_000, 160_000, 2160, 60),
        HIGH(1_540_000, 128_000, 1440, 30),
        BALANCED(900_000, 96_000, 1080, 30),
        STRONG(460_000, 72_000, 720, 24),
        EXTREME(245_000, 56_000, 540, 20);

        final int video, audio, detailHeight, fps;
        Level(int video, int audio, int detailHeight, int fps) {
            this.video = video;
            this.audio = audio;
            this.detailHeight = detailHeight;
            this.fps = fps;
        }
    }

    enum Mode { VIDEO, SILENT, AUDIO }
    enum Codec { SMART, H264, H265 }
    enum Speed { STANDARD, FAST, DETAIL }

    record Source(String name, long bytes, long durationMs, int width, int height,
                  float fps, String videoMime, String audioMime, long videoBps,
                  int audioBps, int channels, int sampleRate, float motion,
                  int rotation, boolean hasHdr, long audioDurationMs, boolean variableFps) {
        boolean hasAudio() { return !audioMime.isEmpty(); }
        int shortEdge() { return Math.min(width, height); }
        int longEdge() { return Math.max(width, height); }
    }

    record Options(Level level, Mode mode, Codec codec, Speed speed, int height, int fps,
                   int videoKbps, int audioKbps, int qualityPercent, int targetMB, long startMs,
                   long endMs, long cutStartMs, long cutEndMs, String name, String destination) {
        static Options defaults() {
            return new Options(Level.BALANCED, Mode.VIDEO, Codec.SMART, Speed.STANDARD,
                    0, 0, 0, 0, 100, 0, 0, 0, 0, 0, "", "");
        }

        Options withLevel(Level next) {
            return new Options(next, mode, codec, speed, height, fps, videoKbps, audioKbps,
                    qualityPercent, targetMB, startMs, endMs, cutStartMs, cutEndMs, name, destination);
        }

        Options withTrim(long from, long to) {
            return new Options(level, mode, codec, speed, height, fps, videoKbps, audioKbps,
                    qualityPercent, targetMB, from, to, cutStartMs, cutEndMs, name, destination);
        }

        Options withMode(Mode next) {
            return new Options(level, next, codec, speed, height, fps, videoKbps, audioKbps,
                    qualityPercent, targetMB, startMs, endMs, cutStartMs, cutEndMs, name, destination);
        }
    }

    record Plan(String videoMime, int width, int height, float inputFps, float fps, int videoBps,
                int audioBps, long startMs, long endMs, long cutStartMs, long cutEndMs, long durationMs, long estimatedBytes,
                boolean audio, boolean video, boolean passVideo, boolean passAudio,
                boolean severe, boolean missesTarget, boolean couldGrow, boolean alreadyCompact) {}

    static Plan plan(Source src, Options opt, boolean hevcAvailable) {
        long start = opt.startMs();
        long availableDuration = opt.mode() == Mode.AUDIO && src.audioDurationMs() > 0
                ? src.audioDurationMs() : src.durationMs();
        long end = opt.endMs() == 0 ? availableDuration : Math.min(opt.endMs(), availableDuration);
        if (start < 0 || opt.endMs() > src.durationMs() && opt.mode() != Mode.AUDIO
                || end - start < Math.min(availableDuration, 300)) {
            throw new IllegalArgumentException("trim");
        }
        if (opt.mode() == Mode.AUDIO && !src.hasAudio()) {
            throw new IllegalArgumentException("audio");
        }
        long cutStart = opt.cutStartMs();
        long cutEnd = opt.cutEndMs();
        if ((cutStart != 0 || cutEnd != 0)
                && (cutStart - start < 300 || cutEnd <= cutStart || end - cutEnd < 300)) {
            throw new IllegalArgumentException("cut");
        }
        long duration = end - start - (cutEnd - cutStart);
        boolean video = opt.mode() != Mode.AUDIO;
        boolean audio = src.hasAudio() && opt.mode() != Mode.SILENT;
        Level level = opt.level();
        double motion = src.motion() < 0 ? 0.20 : src.motion();
        boolean keepCodec = opt.codec() == Codec.SMART && HEVC.equals(src.videoMime());
        String mime = switch (opt.codec()) {
            case H264 -> AVC;
            case H265 -> HEVC;
            case SMART -> (keepCodec || (hevcAvailable && level.ordinal() >= Level.STRONG.ordinal()
                    && opt.speed() != Speed.FAST)) ? HEVC : AVC;
        };

        int audioBps = audio ? (opt.audioKbps() > 0 ? opt.audioKbps() * 1000 : level.audio) : 0;
        if (audio && opt.audioKbps() == 0) {
            if (src.channels() == 1) audioBps = Math.min(audioBps, 96_000);
            if (src.audioBps() > 0) audioBps = Math.min(audioBps, src.audioBps());
            audioBps = Math.max(audioBps, 24_000);
        }

        double frameRate = Math.max(0, src.fps());
        double motionFactor = 0.94 + Math.min(motion, 0.6) * 0.55;
        double areaFactor = Math.max(0.44, Math.min(1.3, Math.pow(
                (double) src.width() * src.height() / (1920.0 * 1080.0), 0.23)));
        int videoBps = video ? (int) (level.video * motionFactor * areaFactor
                * (HEVC.equals(mime) ? 0.89 : 1.0) * opt.qualityPercent() / 100) : 0;

        long availableBps = Long.MAX_VALUE;
        if (opt.targetMB() > 0) {
            availableBps = Math.round(opt.targetMB() * (double) MB * 8_000 / duration * 0.975);
            if (video && opt.videoKbps() == 0 && audio && opt.audioKbps() == 0) {
                audioBps = (int) Math.min(audioBps, Math.max(24_000L, availableBps / 6));
            }
            if (!video && audio && opt.audioKbps() == 0) {
                audioBps = (int) Math.max(24_000, Math.min(audioBps, availableBps));
            }
            if (video && opt.videoKbps() == 0) {
                videoBps = (int) Math.min(videoBps, Math.max(55_000L, availableBps - audioBps));
            }
        }
        if (video && opt.videoKbps() > 0) videoBps = opt.videoKbps() * 1_000;

        int shortEdge = src.shortEdge();
        float fps = (float) frameRate;
        boolean sameCodec = mime.equals(src.videoMime());
        boolean bitrateOnlyAuto = opt.videoKbps() == 0 && opt.targetMB() == 0
                && opt.qualityPercent() == 100 && opt.speed() == Speed.STANDARD;
        boolean compact = video && bitrateOnlyAuto && sameCodec && src.videoBps() > 0
                && src.videoBps() <= videoBps * 1.10 && !src.hasHdr()
                && (src.width() & 1) == 0 && (src.height() & 1) == 0;
        if (video) {
            if (opt.height() > 0) {
                shortEdge = Math.min(shortEdge, opt.height());
            }
            if (opt.height() == 0 && !compact) {
                boolean staticBoard = motion < 0.19;
                int suggestedEdge = level.detailHeight;
                if (!staticBoard && level.ordinal() >= Level.BALANCED.ordinal()) {
                    suggestedEdge = suggestedEdge * 4 / 5;
                }
                if (opt.targetMB() > 0) {
                    int cap = videoBps < 160_000 ? 432 : videoBps < 340_000 ? 540
                            : videoBps < 660_000 ? 720 : suggestedEdge;
                    suggestedEdge = Math.min(suggestedEdge, cap);
                }
                shortEdge = Math.min(shortEdge, suggestedEdge);
            }
            if (opt.fps() > 0 && src.fps() > 0) {
                fps = Math.min(fps, opt.fps());
            }
            if (opt.fps() == 0 && !compact && src.fps() > 0 && !src.variableFps()) {
                int cap = level.fps;
                if (motion < 0.14 && level.ordinal() >= Level.BALANCED.ordinal()) cap = 20;
                if (videoBps < 230_000) cap = Math.min(cap, 15);
                fps = Math.min(fps, cap);
            }
            if (opt.videoKbps() == 0 && src.videoBps() > 0) {
                videoBps = (int) Math.min(videoBps, Math.max(55_000, src.videoBps()));
            }
        }
        double scale = video ? (double) shortEdge / src.shortEdge() : 0;
        int width = video ? even(src.width() * scale) : 0;
        int height = video ? even(src.height() * scale) : 0;

        boolean passVideo = cutEnd == 0 && compact && width == src.width() && height == src.height()
                && fps == frameRate;
        if (passVideo) videoBps = (int) Math.min(Integer.MAX_VALUE, src.videoBps());
        boolean passAudio = cutEnd == 0 && audio && AAC.equals(src.audioMime()) && src.audioBps() > 0
                && opt.audioKbps() == 0 && src.audioBps() <= audioBps * 1.08;
        if (passAudio) audioBps = src.audioBps();
        long estimated = Math.max(1, Math.round((videoBps + (long) audioBps)
                * duration / 8_000.0 * 1.014 + 24_000));
        boolean severe = (video && opt.targetMB() > 0
                && (shortEdge < Math.min(600, src.shortEdge())
                || videoBps < 300_000 && src.shortEdge() >= 720));
        boolean couldGrow = src.bytes() > 0 && estimated >= src.bytes();
        return new Plan(mime, width, height, (float) frameRate, fps, videoBps, audioBps,
                start, end, cutStart, cutEnd, duration, estimated, audio, video, passVideo, passAudio,
                severe, videoBps + (long) audioBps > availableBps, couldGrow, passVideo && (!audio || passAudio));
    }

    private static int even(double value) {
        return Math.max(2, (int) Math.floor(value) / 2 * 2);
    }
}
