package org.lecturecompressor;

import org.json.JSONException;
import org.json.JSONObject;
import org.lecturecompressor.engine.MediaInfo;

/** What the screens show about a picked video, kept with its jobs. */
record SourceInfo(String name, long bytes, long durationMs, int width, int height, double fps,
                  String videoCodec, String audioCodec, int channels, int sampleRate,
                  long videoBps, boolean hdr) {

    static SourceInfo of(String name, long bytes, MediaInfo info) {
        var audio = info.audio().isEmpty() ? null : info.audio().get(0);
        return new SourceInfo(name, bytes, info.durationMs(), info.width(), info.height(), info.fps(),
                info.videoCodec(), audio == null ? "" : audio.codec(),
                audio == null ? 0 : audio.channels(), audio == null ? 0 : audio.sampleRate(),
                info.videoBps(), info.hdr());
    }

    boolean hasAudio() { return !audioCodec.isEmpty(); }
    int shortEdge() { return Math.min(width, height); }

    JSONObject toJson() throws JSONException {
        return new JSONObject().put("name", name).put("bytes", bytes).put("duration", durationMs)
                .put("width", width).put("height", height).put("fps", fps).put("video", videoCodec)
                .put("audio", audioCodec).put("channels", channels).put("rate", sampleRate)
                .put("vb", videoBps).put("hdr", hdr);
    }

    static SourceInfo fromJson(JSONObject o) throws JSONException {
        return new SourceInfo(o.getString("name"), o.getLong("bytes"), o.getLong("duration"),
                o.getInt("width"), o.getInt("height"), o.getDouble("fps"), o.getString("video"),
                o.getString("audio"), o.getInt("channels"), o.getInt("rate"), o.getLong("vb"),
                o.optBoolean("hdr"));
    }
}
