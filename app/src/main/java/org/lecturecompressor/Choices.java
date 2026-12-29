package org.lecturecompressor;

import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Search;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** What the user chose for all picked videos. The defaults are the best automatic settings. */
final class Choices {
    enum Sound { KEEP, CONVERT, REMOVE, ONLY }

    /** Speed steps offered for x264 and x265, fastest first. */
    private static final String[] PRESETS = {"veryfast", "faster", "medium", "slow", "slower"};
    /** The same steps for SVT-AV1. */
    private static final String[] AV1_PRESETS = {"12", "10", "8", "6", "4"};
    static final int SPEEDS = PRESETS.length;

    JobSpec.Mode mode = JobSpec.Mode.SMART;
    Search.Compat compat = Search.Compat.HEVC;
    /** Empty keeps one file at the original size. */
    final EnumSet<Rendition> renditions = EnumSet.noneOf(Rendition.class);
    int targetMB = 300;
    Sound sound = Sound.KEEP;
    int soundKbps = 128;
    String name = "";
    String destination = "";
    /** Also compress videos that would hardly get smaller. */
    boolean force;

    // Professional settings
    Recipe.Codec codec = Recipe.Codec.H264;
    int speed = 2;
    int crf = defaultCrf(Recipe.Codec.H264);
    /** 0 uses constant quality instead. */
    int videoKbps;
    /** 0 keeps the original rate. */
    int fps;
    /** 0 lets the app decide. */
    int keySeconds;

    static int defaultCrf(Recipe.Codec codec) {
        return switch (codec) {
            case H264 -> 21;
            case HEVC -> 23;
            case AV1 -> 30;
        };
    }

    static Choices like(JobSpec spec) {
        var result = new Choices();
        if (spec.mode == JobSpec.Mode.AUDIO) result.sound = Sound.ONLY;
        else result.mode = spec.mode;
        if (spec.silent) result.sound = Sound.REMOVE;
        if (spec.audioKbps > 0) {
            if (result.sound == Sound.KEEP) result.sound = Sound.CONVERT;
            result.soundKbps = spec.audioKbps;
        }
        result.compat = spec.compat;
        for (var rendition : Rendition.values()) {
            if (rendition.label.equals(spec.rendition)) result.renditions.add(rendition);
        }
        if (spec.targetMB > 0) result.targetMB = spec.targetMB;
        result.name = spec.name;
        result.destination = spec.destination;
        result.force = spec.allowLarger;
        if (spec.mode == JobSpec.Mode.CUSTOM) {
            result.codec = spec.codec;
            var steps = List.of(spec.codec == Recipe.Codec.AV1 ? AV1_PRESETS : PRESETS);
            result.speed = Math.max(0, steps.indexOf(spec.preset));
            result.crf = spec.crf;
            result.videoKbps = spec.videoKbps;
            result.fps = spec.fps;
            result.keySeconds = spec.keySeconds;
        }
        return result;
    }

    boolean audioOnly() { return sound == Sound.ONLY; }

    /** Lossless and sound-only results have no smaller versions. */
    boolean versionsApply() { return !audioOnly() && mode != JobSpec.Mode.LOSSLESS; }

    /** One specification for every file that this video will produce; empty when there is none. */
    List<JobSpec> specs(Draft draft) {
        var result = new ArrayList<JobSpec>();
        if (audioOnly() && !draft.source.hasAudio()) return result;
        if (versionsApply()) {
            for (var rendition : renditions) {
                if (!rendition.fits(draft.source)) continue;
                var spec = spec(draft);
                spec.rendition = rendition.label;
                spec.shortEdge = rendition.shortEdge;
                spec.stricter = rendition == Rendition.BEST;
                result.add(spec.build());
            }
        }
        if (result.isEmpty()) result.add(spec(draft).build());
        return result;
    }

    private JobSpec.Builder spec(Draft draft) {
        var spec = new JobSpec.Builder();
        spec.mode = audioOnly() ? JobSpec.Mode.AUDIO : mode;
        spec.compat = compat;
        spec.silent = sound == Sound.REMOVE;
        spec.audioKbps = sound == Sound.CONVERT ? soundKbps : 0;
        spec.startMs = draft.startMs;
        spec.endMs = draft.endMs;
        spec.cutStartMs = draft.cutStartMs;
        spec.cutEndMs = draft.cutEndMs;
        spec.name = name;
        spec.destination = destination;
        spec.allowLarger = force;
        if (spec.mode == JobSpec.Mode.TARGET) spec.targetMB = targetMB;
        if (spec.mode == JobSpec.Mode.CUSTOM) {
            spec.codec = codec;
            spec.preset = (codec == Recipe.Codec.AV1 ? AV1_PRESETS : PRESETS)[speed];
            spec.crf = crf;
            spec.videoKbps = videoKbps;
            spec.fps = fps;
            spec.keySeconds = keySeconds;
        }
        return spec;
    }
}
