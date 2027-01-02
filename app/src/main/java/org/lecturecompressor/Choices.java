package org.lecturecompressor;

import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Search;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** What the user chose for all picked videos. The defaults suit a filmed board. */
final class Choices {
    enum Sound { KEEP, CONVERT, REMOVE, ONLY }

    /** Speed steps offered for x264 and x265, fastest first. */
    private static final String[] PRESETS = {"veryfast", "faster", "medium", "slow", "slower"};
    /** The same steps for SVT-AV1. */
    private static final String[] AV1_PRESETS = {"12", "10", "8", "6", "4"};
    static final int SPEEDS = PRESETS.length;

    /** A filmed board never needs more than this, even when the camera recorded 4K or 60 frames. */
    private static final int BOARD_EDGE = 1080;
    private static final int BOARD_FPS = 30;

    JobSpec.Mode mode = JobSpec.Mode.BOARD;
    Search.Compat compat = Search.Compat.H264_ONLY;
    /** The most that 30 minutes of a board recording may take. */
    int boardMB = 300;
    /** Empty keeps one file at the original size. */
    final EnumSet<Rendition> renditions = EnumSet.noneOf(Rendition.class);
    int targetMB = 300;
    /** Null until the user decides; then the mode no longer matters. */
    private Sound sound;
    int soundKbps = 96;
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
    boolean constantRate;
    boolean denoise = true;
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
        if (spec.mode != JobSpec.Mode.AUDIO) result.mode = spec.mode;
        result.sound = spec.mode == JobSpec.Mode.AUDIO ? Sound.ONLY : spec.silent ? Sound.REMOVE
                : spec.audioKbps > 0 ? Sound.CONVERT : Sound.KEEP;
        if (spec.audioKbps > 0) result.soundKbps = spec.audioKbps;
        result.compat = spec.compat;
        for (var rendition : Rendition.values()) {
            if (rendition.label.equals(spec.rendition)) result.renditions.add(rendition);
        }
        if (spec.targetMB > 0) {
            if (spec.mode == JobSpec.Mode.BOARD || spec.mode == JobSpec.Mode.FAST) result.boardMB = spec.targetMB;
            else result.targetMB = spec.targetMB;
        }
        result.name = spec.name;
        result.destination = spec.destination;
        result.force = spec.allowLarger;
        if (spec.mode == JobSpec.Mode.CUSTOM) {
            result.codec = spec.codec;
            var steps = List.of(spec.codec == Recipe.Codec.AV1 ? AV1_PRESETS : PRESETS);
            result.speed = Math.max(0, steps.indexOf(spec.preset));
            result.crf = spec.crf;
            result.videoKbps = spec.videoKbps;
            result.constantRate = spec.constantRate;
            result.denoise = spec.denoise;
            result.fps = spec.fps;
            result.keySeconds = spec.keySeconds;
        }
        return result;
    }

    void pick(Sound value) { sound = value; }

    /** Speech stays clear at a third of what phones record; only the exact modes keep the original. */
    Sound sound() {
        if (sound != null) return sound;
        return mode == JobSpec.Mode.LOSSLESS || mode == JobSpec.Mode.HIGHEST ? Sound.KEEP : Sound.CONVERT;
    }

    boolean audioOnly() { return sound == Sound.ONLY; }

    /** Lossless and sound-only results have no smaller versions, and a board gives exactly one file. */
    boolean versionsApply() {
        return !audioOnly() && mode != JobSpec.Mode.LOSSLESS && mode != JobSpec.Mode.BOARD;
    }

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
        spec.silent = sound() == Sound.REMOVE;
        spec.audioKbps = sound() == Sound.CONVERT ? soundKbps : 0;
        spec.startMs = draft.startMs;
        spec.endMs = draft.endMs;
        spec.cutStartMs = draft.cutStartMs;
        spec.cutEndMs = draft.cutEndMs;
        spec.name = name;
        spec.destination = destination;
        spec.allowLarger = force;
        if (spec.mode == JobSpec.Mode.TARGET) spec.targetMB = targetMB;
        if (spec.mode == JobSpec.Mode.FAST) spec.targetMB = boardMB;
        if (spec.mode == JobSpec.Mode.BOARD) {
            spec.targetMB = boardMB;
            if (draft.source.shortEdge() > BOARD_EDGE) spec.shortEdge = BOARD_EDGE;
            if (draft.source.fps() > BOARD_FPS + 1) spec.fps = BOARD_FPS;
        }
        if (spec.mode == JobSpec.Mode.CUSTOM) {
            spec.codec = codec;
            spec.preset = (codec == Recipe.Codec.AV1 ? AV1_PRESETS : PRESETS)[speed];
            spec.crf = crf;
            spec.videoKbps = videoKbps;
            spec.constantRate = videoKbps > 0 && constantRate;
            spec.denoise = denoise;
            spec.fps = fps;
            spec.keySeconds = keySeconds;
        }
        return spec;
    }
}
