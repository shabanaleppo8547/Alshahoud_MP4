package org.lecturecompressor;

import org.json.JSONException;
import org.json.JSONObject;
import org.lecturecompressor.engine.Quality;
import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Strategy;

/** A {@link Strategy.Plan} that can be stored with a job, so a resumed job encodes the same way. */
final class Estimate {
    private Estimate() {}

    static JSONObject toJson(Strategy.Plan plan) throws JSONException {
        var r = plan.recipe();
        var value = new JSONObject().put("audio", plan.audio()).put("ab", plan.audioKbps())
                .put("bytes", plan.bytes()).put("qualityBytes", plan.qualityBytes())
                .put("sourceBytes", plan.sourceBytes()).put("seconds", plan.seconds())
                .put("floor", plan.floorMet()).put("notWorth", plan.notWorth())
                .put("degrades", plan.degrades()).put("trials", plan.trials());
        if (r != null) {
            value.put("recipe", new JSONObject().put("codec", r.codec()).put("preset", r.preset())
                    .put("crf", r.crf()).put("kbps", r.kbps()).put("lossless", r.lossless())
                    .put("tenBit", r.tenBit()).put("width", r.width()).put("height", r.height())
                    .put("fps", r.fps()).put("key", r.keySeconds())
                    .put("denoise", r.denoise()).put("cbr", r.constant()).put("cap", r.capKbps())
                    .put("finest", r.finestCrf()).put("threads", r.threads()));
        }
        var s = plan.score();
        if (s != null) {
            value.put("score", new JSONObject().put("p1", s.p1()).put("p5", s.p5()).put("mean", s.mean())
                    .put("overall", s.overall()).put("chroma", s.chroma()).put("blocks", s.blocks()));
        }
        return value;
    }

    static Strategy.Plan fromJson(JSONObject o) throws JSONException {
        Recipe recipe = null;
        var r = o.optJSONObject("recipe");
        if (r != null) {
            recipe = new Recipe(Recipe.Codec.valueOf(r.getString("codec")), r.getString("preset"),
                    r.getInt("crf"), r.getInt("kbps"), r.getBoolean("lossless"), r.getBoolean("tenBit"),
                    r.getInt("width"), r.getInt("height"), r.getDouble("fps"), r.getInt("key"),
                    r.optBoolean("denoise"), r.optBoolean("cbr"), r.optInt("cap"), r.optInt("finest"),
                    r.optInt("threads"));
        }
        Quality.Score score = null;
        var s = o.optJSONObject("score");
        if (s != null) {
            score = new Quality.Score(s.getDouble("p1"), s.getDouble("p5"), s.getDouble("mean"),
                    s.getDouble("overall"), s.getDouble("chroma"), s.getLong("blocks"));
        }
        return new Strategy.Plan(recipe, Strategy.Audio.valueOf(o.getString("audio")), o.getInt("ab"),
                o.getLong("bytes"), o.getLong("qualityBytes"), o.getLong("sourceBytes"),
                o.getLong("seconds"), score, o.getBoolean("floor"), o.getBoolean("notWorth"),
                o.getBoolean("degrades"), o.getInt("trials"));
    }
}
