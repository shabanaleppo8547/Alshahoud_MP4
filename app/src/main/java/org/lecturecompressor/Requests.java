package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;

import org.lecturecompressor.engine.MediaInfo;
import org.lecturecompressor.engine.Strategy;

import java.util.List;

/** Translates a job's settings into engine and hardware requests. */
final class Requests {
    private Requests() {}

    static Strategy.Request of(JobSpec spec, List<double[]> ranges) {
        var mode = switch (spec.mode) {
            case BOARD -> Strategy.Mode.BOARD;
            case HIGHEST -> Strategy.Mode.HIGHEST;
            case HIGH -> Strategy.Mode.HIGH;
            case BALANCED -> Strategy.Mode.BALANCED;
            case MAXIMUM -> Strategy.Mode.MAXIMUM;
            case UNIFORM -> Strategy.Mode.UNIFORM;
            case LOSSLESS -> Strategy.Mode.LOSSLESS;
            case TARGET -> Strategy.Mode.TARGET;
            case CUSTOM -> Strategy.Mode.CUSTOM;
            default -> Strategy.Mode.SMART;
        };
        return new Strategy.Request(mode, spec.compat, spec.shortEdge, spec.stricter, spec.fps,
                spec.targetMB, spec.codec, spec.preset, spec.crf, spec.videoKbps, spec.constantRate, spec.denoise,
                spec.keySeconds, spec.silent, spec.audioKbps, ranges);
    }

    /** Output picture size for the requested short edge, never larger than the source. */
    static int[] dimensions(int width, int height, int shortEdge) {
        int w = width / 2 * 2;
        int h = height / 2 * 2;
        int source = Math.min(width, height);
        if (shortEdge > 0 && shortEdge < source) {
            double scale = (double) shortEdge / source;
            w = (int) Math.round(width * scale) / 2 * 2;
            h = (int) Math.round(height * scale) / 2 * 2;
        }
        return new int[]{Math.max(2, w), Math.max(2, h)};
    }

    /**
     * Bitrate for the hardware path: generous per pixel, because phone encoders need more bits
     * than the software ones for the same picture, but never close to the source rate.
     */
    static int fastBitrate(int width, int height, double fps, long sourceBps, boolean hevc) {
        double rate = fps > 0 ? Math.min(fps, 60) : 30;
        double bps = width * (double) height * rate * (hevc ? 0.045 : 0.065);
        if (sourceBps > 0) bps = Math.min(bps, sourceBps * 0.6);
        return (int) Math.max(150_000, Math.min(bps, 60_000_000));
    }

    /** Keeps the phone's encoder below the limit per 30 minutes, where the job has one. */
    static int limited(int bitrate, JobSpec spec, long audioBps) {
        if (spec.targetMB <= 0 || spec.mode != JobSpec.Mode.FAST && spec.mode != JobSpec.Mode.BOARD) return bitrate;
        // Phone encoders only come near the rate they are asked for.
        long limit = Math.round(Strategy.boardBytes(spec.targetMB, 1) * 8 * 0.95) - audioBps;
        return (int) Math.max(150_000, Math.min(bitrate, limit));
    }

    private static long audioBps(JobSpec spec, boolean audio) {
        return !audio || spec.silent ? 0 : spec.audioKbps > 0 ? spec.audioKbps * 1000L : 256_000;
    }

    /** HDR needs H.265; where that may not be used, the picture gets ordinary colours instead. */
    static boolean fastKeepsHdr(JobSpec spec, boolean hdr) { return hdr && fastUsesHevc(spec); }

    static boolean fastUsesHevc(JobSpec spec) {
        return !spec.h264Only() && spec.compat != org.lecturecompressor.engine.Search.Compat.H264_ONLY
                && Engines.hardwareEncoder("video/hevc");
    }

    static long fastBytes(Context context, SourceInfo source, JobSpec spec) {
        if (spec.mode == JobSpec.Mode.AUDIO) {
            double seconds = spec.ranges(source.durationMs()).stream().mapToDouble(r -> r[1] - r[0]).sum();
            return Math.round(seconds * 192_000 / 8);
        }
        int[] size = dimensions(source.width(), source.height(), spec.shortEdge);
        double seconds = spec.ranges(source.durationMs()).stream().mapToDouble(r -> r[1] - r[0]).sum();
        long audio = audioBps(spec, source.hasAudio());
        long video = limited(fastBitrate(size[0], size[1], source.fps(), source.videoBps(), fastUsesHevc(spec)),
                spec, audio);
        return Math.round((video + audio) * seconds / 8);
    }

    static HardwareExport.Request hardware(Context context, QueueStore.Job job, MediaInfo info,
                                           List<double[]> ranges) {
        var spec = job.spec();
        var plan = job.plan();
        boolean audio = !info.audio().isEmpty() && !spec.silent;
        int[] size = dimensions(info.width(), info.height(), spec.shortEdge);
        boolean hevc = fastUsesHevc(spec);
        int bitrate = fastBitrate(size[0], size[1], info.fps(), info.videoBps(), hevc);
        if (plan != null) {
            // Fallback after the software encoder: aim near its size, with headroom for hardware.
            double seconds = ranges.stream().mapToDouble(r -> r[1] - r[0]).sum();
            bitrate = (int) Math.max(bitrate / 2, Math.min(bitrate, plan.bytes() * 8 * 1.6 / seconds));
        }
        bitrate = limited(bitrate, spec, audioBps(spec, audio));
        int audioKbps = !audio ? 0 : spec.audioKbps > 0 ? spec.audioKbps
                : info.audioCopyable() ? 0 : 192;
        return new HardwareExport.Request(Uri.parse(job.input()), hevc ? "video/hevc" : "video/avc",
                size[0], size[1], info.width(), info.height(), bitrate, audio, audioKbps, true, info.hdr(),
                fastKeepsHdr(spec, info.hdr()), info.durationMs(), ranges);
    }
}
