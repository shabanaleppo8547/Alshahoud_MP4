package org.lecturecompressor;

import org.json.JSONException;
import org.json.JSONObject;
import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Search;

import java.util.ArrayList;
import java.util.List;

/**
 * What the user asked for, for one output file. Immutable; build a changed copy with
 * {@link #edit()}.
 */
final class JobSpec {
    enum Mode { SMART, MAXIMUM, FAST, LOSSLESS, TARGET, CUSTOM, AUDIO }

    final Mode mode;
    final Search.Compat compat;
    /** Label of a rendition made from one source together with others ("720p"), or empty. */
    final String rendition;
    /** Requested short edge of the picture; 0 keeps the source size. */
    final int shortEdge;
    /** The "FHD+" rendition holds a higher quality floor. */
    final boolean stricter;
    final boolean silent;
    final long startMs;
    final long endMs;
    final long cutStartMs;
    final long cutEndMs;
    final int targetMB;
    final Recipe.Codec codec;
    final String preset;
    final int crf;
    /** Two-pass video bitrate for CUSTOM mode; 0 uses constant quality. */
    final int videoKbps;
    final int fps;
    final int keySeconds;
    /** 0 keeps the source audio untouched when MP4 can carry it. */
    final int audioKbps;
    final String name;
    /** SAF tree uri, or empty for Movies/Lecture Compressor. */
    final String destination;
    final boolean allowLarger;

    private JobSpec(Builder b) {
        mode = b.mode;
        compat = b.compat;
        rendition = b.rendition;
        shortEdge = b.shortEdge;
        stricter = b.stricter;
        silent = b.silent;
        startMs = b.startMs;
        endMs = b.endMs;
        cutStartMs = b.cutStartMs;
        cutEndMs = b.cutEndMs;
        targetMB = b.targetMB;
        codec = b.codec;
        preset = b.preset;
        crf = b.crf;
        videoKbps = b.videoKbps;
        fps = b.fps;
        keySeconds = b.keySeconds;
        audioKbps = b.audioKbps;
        name = b.name;
        destination = b.destination;
        allowLarger = b.allowLarger;
    }

    static final class Builder {
        Mode mode = Mode.FAST;
        Search.Compat compat = Search.Compat.HEVC;
        String rendition = "";
        int shortEdge;
        boolean stricter;
        boolean silent;
        long startMs;
        long endMs;
        long cutStartMs;
        long cutEndMs;
        int targetMB;
        Recipe.Codec codec = Recipe.Codec.H264;
        String preset = "medium";
        int crf = 23;
        int videoKbps;
        int fps;
        int keySeconds;
        int audioKbps;
        String name = "";
        String destination = "";
        boolean allowLarger;

        JobSpec build() { return new JobSpec(this); }
    }

    /** The picture is encoded by the phone's video chip. */
    boolean hardware() { return mode == Mode.FAST || mode == Mode.TARGET; }

    static JobSpec defaults() { return new Builder().build(); }

    Builder edit() {
        var b = new Builder();
        b.mode = mode;
        b.compat = compat;
        b.rendition = rendition;
        b.shortEdge = shortEdge;
        b.stricter = stricter;
        b.silent = silent;
        b.startMs = startMs;
        b.endMs = endMs;
        b.cutStartMs = cutStartMs;
        b.cutEndMs = cutEndMs;
        b.targetMB = targetMB;
        b.codec = codec;
        b.preset = preset;
        b.crf = crf;
        b.videoKbps = videoKbps;
        b.fps = fps;
        b.keySeconds = keySeconds;
        b.audioKbps = audioKbps;
        b.name = name;
        b.destination = destination;
        b.allowLarger = allowLarger;
        return b;
    }

    /**
     * The kept parts of a source of the given length, in seconds.
     *
     * @throws IllegalArgumentException when the trim or cut does not fit inside the video
     */
    List<double[]> ranges(long durationMs) {
        long end = endMs == 0 ? durationMs : Math.min(endMs, durationMs);
        if (startMs < 0 || endMs > durationMs || end - startMs < Math.min(durationMs, 300)) {
            throw new IllegalArgumentException("trim");
        }
        var result = new ArrayList<double[]>();
        if (cutStartMs != 0 || cutEndMs != 0) {
            if (cutStartMs - startMs < 300 || cutEndMs <= cutStartMs || end - cutEndMs < 300) {
                throw new IllegalArgumentException("cut");
            }
            result.add(new double[]{startMs / 1000.0, cutStartMs / 1000.0});
            result.add(new double[]{cutEndMs / 1000.0, end / 1000.0});
        } else {
            result.add(new double[]{startMs / 1000.0, end / 1000.0});
        }
        return result;
    }

    boolean trimmed() { return startMs != 0 || endMs != 0 || cutEndMs != 0; }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("mode", mode).put("compat", compat).put("rendition", rendition)
                .put("edge", shortEdge).put("stricter", stricter).put("silent", silent)
                .put("start", startMs).put("end", endMs).put("cutStart", cutStartMs)
                .put("cutEnd", cutEndMs).put("target", targetMB).put("codec", codec)
                .put("preset", preset).put("crf", crf).put("vb", videoKbps).put("fps", fps)
                .put("key", keySeconds).put("ab", audioKbps).put("name", name)
                .put("destination", destination).put("larger", allowLarger);
    }

    static JobSpec fromJson(JSONObject o) throws JSONException {
        var b = new Builder();
        b.mode = Mode.valueOf(o.getString("mode"));
        b.compat = Search.Compat.valueOf(o.getString("compat"));
        b.rendition = o.optString("rendition");
        b.shortEdge = o.optInt("edge");
        b.stricter = o.optBoolean("stricter");
        b.silent = o.optBoolean("silent");
        b.startMs = o.optLong("start");
        b.endMs = o.optLong("end");
        b.cutStartMs = o.optLong("cutStart");
        b.cutEndMs = o.optLong("cutEnd");
        b.targetMB = o.optInt("target");
        b.codec = Recipe.Codec.valueOf(o.optString("codec", "H264"));
        b.preset = o.optString("preset", "medium");
        b.crf = o.optInt("crf", 23);
        b.videoKbps = o.optInt("vb");
        b.fps = o.optInt("fps");
        b.keySeconds = o.optInt("key");
        b.audioKbps = o.optInt("ab");
        b.name = o.optString("name");
        b.destination = o.optString("destination");
        b.allowLarger = o.optBoolean("larger");
        return b.build();
    }
}
