package org.lecturecompressor;

import android.content.Context;

import org.lecturecompressor.engine.HardwarePlan;
import org.lecturecompressor.engine.MediaInfo;
import org.lecturecompressor.engine.Strategy;

import java.util.List;

/** Translates a job's settings into engine and hardware requests. */
final class Requests {
    private Requests() {}

    static Strategy.Request of(JobSpec spec, List<double[]> ranges) {
        var mode = switch (spec.mode) {
            case MAXIMUM -> Strategy.Mode.MAXIMUM;
            case LOSSLESS -> Strategy.Mode.LOSSLESS;
            case TARGET -> Strategy.Mode.TARGET;
            case CUSTOM -> Strategy.Mode.CUSTOM;
            default -> Strategy.Mode.SMART;
        };
        return new Strategy.Request(mode, spec.compat, spec.shortEdge, spec.stricter, spec.fps,
                spec.targetMB, spec.codec, spec.preset, spec.crf, spec.videoKbps, spec.keySeconds,
                spec.silent, spec.audioKbps, ranges);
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

    static boolean fastUsesHevc(JobSpec spec) {
        return spec.compat != org.lecturecompressor.engine.Search.Compat.H264_ONLY
                && Engines.hardwareEncoder("video/hevc");
    }

    /** What the phone's own encoder will be asked for. */
    record Fast(int width, int height, boolean hevc, HardwarePlan plan) {}

    static Fast fast(SourceInfo source, JobSpec spec, List<double[]> ranges) {
        int[] size = dimensions(source.width(), source.height(), spec.shortEdge);
        boolean hevc = source.hdr() || fastUsesHevc(spec);
        double seconds = ranges.stream().mapToDouble(r -> r[1] - r[0]).sum();
        double whole = Math.max(0.5, source.durationMs() / 1000.0);
        long sourceBytes = Math.round(source.bytes() * seconds / whole);
        long audioBps = 0;
        if (source.hasAudio() && !spec.silent) {
            // What the file holds besides the picture is the sound.
            long rest = Math.round(source.bytes() * 8 / whole) - source.videoBps();
            audioBps = spec.audioKbps > 0 ? spec.audioKbps * 1000L
                    : !MediaInfo.copyable(source.audioCodec()) ? 192_000
                    : Math.max(64_000, Math.min(rest > 0 ? rest : 128_000, 320_000));
        }
        long target = spec.mode == JobSpec.Mode.TARGET ? spec.targetMB * 1_000_000L : 0;
        return new Fast(size[0], size[1], hevc, HardwarePlan.of(size[0], size[1], source.fps(), hevc, seconds,
                sourceBytes, source.videoBps(), Math.round(audioBps * seconds / 8), target));
    }

    static long fastBytes(Context context, SourceInfo source, JobSpec spec) {
        var ranges = spec.ranges(source.durationMs());
        if (spec.mode == JobSpec.Mode.AUDIO) {
            double seconds = ranges.stream().mapToDouble(r -> r[1] - r[0]).sum();
            return Math.round(seconds * 192_000 / 8);
        }
        return fast(source, spec, ranges).plan().bytes();
    }
}
