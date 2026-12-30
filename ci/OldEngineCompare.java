package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Copied into a checkout of version 1.0.0 by CI, so that the old engine compresses exactly the same
 * inputs on the same emulator as the new one.
 */
@RunWith(AndroidJUnit4.class)
public final class OldEngineCompare {
    @Test public void exportSameInputsWithVersionOne() throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Context tests = InstrumentationRegistry.getInstrumentation().getContext();
        File results = new File(app.getFilesDir(), "results");
        if (!results.isDirectory() && !results.mkdirs()) throw new IllegalStateException("results");
        for (String name : new String[]{"board", "smalltext", "screen", "motion720", "vfr", "compact"}) {
            File input = new File(app.getCacheDir(), name + ".mp4");
            try (InputStream in = tests.getAssets().open(name + ".mp4");
                 OutputStream out = new FileOutputStream(input)) {
                in.transferTo(out);
            }
            export(app, results, input, name, Planner.Level.BALANCED);
            if (name.equals("board") || name.equals("smalltext")) {
                export(app, results, input, name, Planner.Level.EXTREME);
            }
        }
    }

    private static void export(Context app, File results, File input, String name, Planner.Level level)
            throws Exception {
        String label = "old-" + level.name().toLowerCase(java.util.Locale.ROOT) + "-" + name;
        var line = new JSONObject().put("label", label).put("sourceBytes", input.length());
        File output = new File(results, label + ".mp4");
        try (MediaEngine engine = new MediaEngine(app)) {
            Uri uri = Uri.fromFile(input);
            var source = VideoInspector.inspect(app, uri, true);
            var options = Planner.Options.defaults().withLevel(level);
            var plan = Planner.plan(source, options, VideoInspector.hasHardwareHevc());
            var job = QueueStore.Job.newJob(uri, source, options, false);
            long started = SystemClock.elapsedRealtime();
            engine.export(job, plan, output, false, plan.videoMime(), () -> {}, percent -> {});
            line.put("wallMs", SystemClock.elapsedRealtime() - started).put("bytes", output.length())
                    .put("width", plan.width()).put("height", plan.height()).put("fps", plan.fps())
                    .put("videoBps", plan.videoBps()).put("audioBps", plan.audioBps())
                    .put("passAudio", plan.passAudio()).put("codec", plan.videoMime());
        } catch (Exception error) {
            line.put("error", error.toString());
        }
        Log.i("OldEngineCompare", line.toString());
        try (var out = new FileOutputStream(new File(results, "results.jsonl"), true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }
}
