package org.lecturecompressor;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONException;
import org.lecturecompressor.engine.Analyzer;
import org.lecturecompressor.engine.Control;
import org.lecturecompressor.engine.Strategy;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tries settings on short samples of the picked videos while the user looks at them, one after
 * another. Everything except the trials themselves happens on the main thread.
 */
final class Estimator {
    /** One output file to be made. */
    record Item(Draft draft, JobSpec spec) {
        Result result() { return draft.results.get(key(spec)); }
        Strategy.Plan plan() {
            var result = result();
            return result == null ? null : result.plan;
        }
        /** Hardware encodes and sound extraction are predicted by arithmetic instead. */
        boolean measurable() {
            return spec.mode != JobSpec.Mode.FAST && spec.mode != JobSpec.Mode.AUDIO;
        }
    }

    /**
     * @param unsupported why the engine cannot do this ("hdr", "target", "codec" ...), or empty
     * @param plan        null when unsupported or when the trials failed
     */
    record Result(Strategy.Plan plan, String unsupported) {}

    private static final class Run {
        final Item item;
        final String key;
        final Control control = new Control();
        volatile int percent;
        Run(Item item) {
            this.item = item;
            key = key(item.spec);
        }
    }

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private List<Item> wanted = List.of();
    private Run running;
    private Runnable listener = () -> {};

    Estimator(Context context) { this.context = context.getApplicationContext(); }

    /** Settings that change the measurement; the name and folder of the file do not. */
    static String key(JobSpec spec) {
        var plain = spec.edit();
        plain.name = "";
        plain.destination = "";
        plain.allowLarger = false;
        try {
            return plain.build().toJson().toString();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    void listen(Runnable changed) { listener = changed; }

    /** Percent of the trial that is running for this item, or -1. */
    int percent(Item item) {
        return running != null && running.item.draft == item.draft && running.key.equals(key(item.spec))
                ? running.percent : -1;
    }

    /** Trials wait while a video is being compressed, so that neither slows the other down. */
    boolean deferred() { return running == null && next() != null && CompressionService.busy(); }

    /** Sets what should be measured, most wanted first. Work on anything else stops. */
    void want(List<Item> items) {
        wanted = List.copyOf(items);
        advance();
    }

    void advance() {
        var next = next();
        if (next != null && running != null && !CompressionService.busy()
                && running.item.draft == next.draft && running.key.equals(key(next.spec))) return;
        if (running != null) {
            running.control.cancel();
            running = null;
        }
        if (next == null || CompressionService.busy()) return;
        var run = new Run(next);
        running = run;
        worker.execute(() -> measure(run));
    }

    void close() {
        want(List.of());
        worker.shutdown();
    }

    private Item next() {
        for (var item : wanted) {
            if (item.measurable() && item.result() == null) return item;
        }
        return null;
    }

    private void measure(Run run) {
        Result result;
        try {
            var draft = run.item.draft;
            var spec = run.item.spec;
            var ffmpeg = new AndroidFfmpeg(context, draft.uri);
            var features = draft.features;
            if (features == null) {
                features = Analyzer.analyze(ffmpeg, run.control, draft.info, 10);
                draft.features = features;
            }
            var strategy = new Strategy(ffmpeg, run.control, new File(context.getCacheDir(), "trials"),
                    Engines.device());
            result = new Result(strategy.plan(draft.info, features,
                    Requests.of(spec, spec.ranges(draft.info.durationMs())), draft.source.bytes(),
                    share -> run.percent = (int) (share * 100)), "");
        } catch (Control.Cancelled cancelled) {
            return;
        } catch (Strategy.Unsupported unsupported) {
            result = new Result(null, unsupported.reason);
        } catch (IOException | RuntimeException error) {
            Log.w("LectureEstimate", "Trials failed", error);
            result = new Result(null, "");
        }
        var finished = result;
        main.post(() -> {
            if (running != run) return;
            run.item.draft.results.put(run.key, finished);
            running = null;
            advance();
            listener.run();
        });
    }
}
