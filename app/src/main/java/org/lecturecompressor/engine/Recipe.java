package org.lecturecompressor.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * A fully decided video encode. Frame rate 0 keeps every source frame with its own timestamp.
 *
 * @param crf     constant quality, used when {@code kbps} is 0
 * @param kbps    average bitrate (two passes, or constant when {@code constant} is set), or 0
 * @param keySeconds distance between key frames
 * @param denoise remove sensor noise before encoding; strokes are left alone
 * @param constant hold {@code kbps} at every moment instead of on average
 * @param capKbps with constant quality: the average the whole video may not exceed, or 0
 * @param finestCrf with a cap: the quality that parts of the video may return to when there is room
 * @param threads fixed encoder threads, so that the number of cores does not matter; 0 uses them all
 */
public record Recipe(Codec codec, String preset, int crf, int kbps, boolean lossless,
                     boolean tenBit, int width, int height, double fps, int keySeconds,
                     boolean denoise, boolean constant, int capKbps, int finestCrf,
                     int threads) {

    /**
     * Light on purpose: on a real board recording this cut the size by about a fifth, while the
     * writing measured and looked the same. The temporal part does most of the work, since the
     * board stands still and the noise does not.
     */
    static final String DENOISE = "hqdn3d=1:1:4:4";

    public Recipe(Codec codec, String preset, int crf, int kbps, boolean lossless, boolean tenBit,
                  int width, int height, double fps, int keySeconds) {
        this(codec, preset, crf, kbps, lossless, tenBit, width, height, fps, keySeconds, false, false, 0, 0, 0);
    }

    public enum Codec {
        H264("libx264", "video/avc"),
        HEVC("libx265", "video/hevc"),
        AV1("libsvtav1", "video/av01");

        public final String encoder;
        public final String mime;

        Codec(String encoder, String mime) {
            this.encoder = encoder;
            this.mime = mime;
        }

        /** Name ffmpeg reports for a stream of this kind. */
        public String probeName() {
            return switch (this) {
                case H264 -> "h264";
                case HEVC -> "hevc";
                case AV1 -> "av1";
            };
        }
    }

    public Recipe withCrf(int value) {
        return new Recipe(codec, preset, value, kbps, lossless, tenBit, width, height, fps, keySeconds,
                denoise, constant, capKbps, finestCrf, threads);
    }

    /**
     * x264's "fast" with less searching. It has its own name because pieces made with different
     * settings cannot be joined: jobs begun with plain "fast" must finish with it.
     */
    static final String BOARD = "board";

    public Recipe withPreset(String value) {
        return new Recipe(codec, value, crf, kbps, lossless, tenBit, width, height, fps, keySeconds,
                denoise, constant, capKbps, finestCrf, threads);
    }

    public Recipe withBitrate(int value) {
        return new Recipe(codec, preset, crf, value, lossless, tenBit, width, height, fps, keySeconds,
                denoise, constant, capKbps, finestCrf, threads);
    }

    public Recipe withCap(int value, int finest) {
        return new Recipe(codec, preset, crf, kbps, lossless, tenBit, width, height, fps, keySeconds,
                denoise, constant, value, finest, threads);
    }

    /** A bitrate that is reached on average, which takes a first pass over the whole video. */
    public boolean twoPass() { return kbps > 0 && !constant; }

    /** HDR shown as ordinary colours, because the output cannot carry HDR. */
    public boolean toneMapped(MediaInfo source) { return source.hdr() && !tenBit; }

    /**
     * Filters that show the untouched recording the way it must be compared with this output:
     * with the same size and colours, and nothing else changed. Ends with a comma.
     */
    public static String originalView(MediaInfo source, boolean toneMapped, int width, int height) {
        return (toneMapped ? ToneMap.filter(source) + "," : "")
                + "scale=" + width + ":" + height + ":flags=lanczos+accurate_rnd,";
    }

    /**
     * Everything done to the picture before it is encoded. Trials compare against the result of
     * this, not against the raw recording: otherwise bits spent on keeping noise count as quality.
     */
    List<String> pictureFilters(MediaInfo source) {
        var filters = new ArrayList<String>();
        if (toneMapped(source)) filters.add(ToneMap.filter(source));
        if (denoise) filters.add(DENOISE);
        if (width != source.width() || height != source.height()) {
            filters.add("scale=" + width + ":" + height + ":flags=lanczos+accurate_rnd");
        }
        if (fps > 0 && (source.fps() <= 0 || fps < source.fps() - 0.01)) {
            filters.add("fps=" + Frames.seconds(fps));
        }
        return filters;
    }

    /** Filter and encoder options for one output, given the source. */
    public List<String> videoArgs(MediaInfo source, int available) {
        int threads = this.threads > 0 ? this.threads : available;
        var args = new ArrayList<String>();
        var filters = new ArrayList<>(pictureFilters(source));
        filters.add("format=" + (tenBit ? "yuv420p10le" : "yuv420p"));
        args.addAll(List.of("-vf", String.join(",", filters)));
        double rate = fps > 0 ? fps : source.fps() > 0 ? source.fps() : 30;
        int key = (int) Math.max(30, Math.round(rate * keySeconds));
        int minKey = (int) Math.max(1, Math.round(rate));
        args.addAll(List.of("-c:v", codec.encoder, "-preset", preset.equals(BOARD) ? "fast" : preset));
        // Frames kept with their own times: x265 and SVT-AV1 budget bits by the base rate, which
        // would leave a variable-rate video far below the asked size.
        boolean uneven = fps <= 0 && source.fps() > 0 && source.baseRate() > source.fps() * 1.02;
        if (kbps > 0) {
            double scale = codec == Codec.AV1 && uneven ? Math.min(8, source.baseRate() / source.fps()) : 1;
            args.addAll(List.of("-b:v", Math.round(kbps * scale) + "k"));
            if (constant) args.addAll(List.of("-minrate", kbps + "k", "-maxrate", kbps + "k",
                    "-bufsize", kbps * 2 + "k"));
        }
        else if (!lossless) args.addAll(List.of("-crf", Integer.toString(crf)));
        switch (codec) {
            case H264 -> {
                // aq-mode 3 protects dark strokes on bright boards; a gentler deblock keeps thin
                // lines; 4 reference frames stay inside what older hardware decoders accept.
                String params = "keyint=" + key + ":min-keyint=" + minKey;
                if (lossless) {
                    args.addAll(List.of("-qp", "0"));
                } else {
                    params += ":aq-mode=3:aq-strength=0.9:deblock=-1,-1";
                    // A board barely moves: more reference frames cost time and save nothing.
                    params += preset.equals(BOARD) ? ":bframes=3:ref=1:mixed-refs=0:weightp=0" : ":bframes=6";
                    // The exhaustive search would undo what a faster preset saves.
                    if (!preset.equals(BOARD) && !preset.endsWith("fast") && !preset.equals("faster")) params += ":ref=4:b-adapt=2";
                }
                if (constant) params += ":nal-hrd=cbr";
                // At 4K a shorter lookahead saves about half a gigabyte of the phone's memory.
                if (!lossless && (long) width * height > 2560L * 1440) params += ":rc-lookahead=20";
                if (threads > 0) params += ":threads=" + threads;
                args.addAll(List.of("-x264-params", params));
            }
            case HEVC -> {
                // SAO and strong intra smoothing are turned off because they soften fine writing.
                String params = "keyint=" + key + ":min-keyint=" + minKey + ":log-level=error";
                if (lossless) params += ":lossless=1";
                else params += ":aq-mode=3:no-sao=1:strong-intra-smoothing=0:deblock=-1,-1:ref=4:bframes=6";
                if (constant) params += ":strict-cbr=1";
                if (threads > 0) params += ":pools=" + threads;
                if (kbps > 0 && uneven) params += ":fps=" + Frames.seconds(source.fps());
                args.addAll(List.of("-x265-params", params, "-tag:v", "hvc1"));
            }
            case AV1 -> {
                String params = "tune=0";
                if (threads > 0) params += ":lp=" + Math.max(1, Math.min(6, threads / 2));
                args.addAll(List.of("-g", Integer.toString(key), "-svtav1-params", params));
            }
        }
        return args;
    }
}
