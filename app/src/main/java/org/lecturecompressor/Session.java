package org.lecturecompressor;

import android.content.Context;

import org.lecturecompressor.engine.Strategy;

import java.util.ArrayList;
import java.util.List;

/** The videos being prepared and the choices for them. Survives rotation and theme changes. */
final class Session {
    final List<Draft> drafts = new ArrayList<>();
    final Choices choices;
    final Estimator estimator;
    /** Videos still being read. */
    int loading;
    /** Redraws the current setup page; replaced when the activity is recreated. */
    Runnable changed = () -> {};
    /** Names of picked files that could not be used. */
    final List<String> rejected = new ArrayList<>();
    /** Queue entry whose settings are being changed, or empty. */
    final String replaces;
    /** Guards against pressing start twice. */
    boolean submitted;

    Session(Context context, Choices choices, String replaces) {
        this.choices = choices;
        this.replaces = replaces;
        estimator = new Estimator(context);
    }

    List<Estimator.Item> items() {
        var result = new ArrayList<Estimator.Item>();
        for (var draft : drafts) result.addAll(items(draft));
        return result;
    }

    List<Estimator.Item> items(Draft draft) {
        var result = new ArrayList<Estimator.Item>();
        for (var spec : choices.specs(draft)) result.add(new Estimator.Item(draft, spec));
        return result;
    }

    /** Size of the finished file: measured, or worked out when the mode needs no trials; else 0. */
    static long expectedBytes(Context context, Estimator.Item item) {
        var plan = item.plan();
        if (plan != null) return plan.bytes();
        if (item.measurable()) return 0;
        if (item.spec().mode == JobSpec.Mode.AUDIO) return soundBytes(item);
        return Requests.fastBytes(context, item.draft().source, item.spec());
    }

    /** Seconds of work: from the trials, or from how fast the phone's encoder has been; else 0. */
    static long expectedSeconds(Context context, Estimator.Item item) {
        var plan = item.plan();
        if (plan != null) return plan.seconds();
        var spec = item.spec();
        if (!spec.hardware()) return 0;
        var source = item.draft().source;
        return FastExport.Speed.seconds(context, source.width(), source.height(), source.fps(),
                keptMs(source, spec) / 1000.0);
    }

    static Requests.Fast fast(Estimator.Item item) {
        var source = item.draft().source;
        return Requests.fast(source, item.spec(), item.spec().ranges(source.durationMs()));
    }

    /** The same share of the original that the finished file covers. */
    static long originalBytes(SourceInfo source, JobSpec spec) {
        return Math.round(source.bytes() * (double) keptMs(source, spec) / source.durationMs());
    }

    static long keptMs(SourceInfo source, JobSpec spec) {
        double seconds = 0;
        for (var range : spec.ranges(source.durationMs())) seconds += range[1] - range[0];
        return Math.round(seconds * 1000);
    }

    /** Where the original shows what the finished file shows after {@code outputMs}. */
    static long originalTime(SourceInfo source, JobSpec spec, long outputMs) {
        double rest = outputMs / 1000.0;
        double at = 0;
        for (var range : spec.ranges(source.durationMs())) {
            double length = range[1] - range[0];
            at = range[0] + Math.min(rest, length);
            if (rest < length) break;
            rest -= length;
        }
        return Math.round(at * 1000);
    }

    private static long soundBytes(Estimator.Item item) {
        var info = item.draft().info;
        long bits = 0;
        for (var track : info.audio()) {
            bits += item.spec().audioKbps > 0 ? item.spec().audioKbps * 1000L
                    : !info.audioCopyable() ? 192_000 : track.bps() > 0 ? track.bps() : 128_000;
        }
        return bits * keptMs(item.draft().source, item.spec()) / 8000;
    }

    /**
     * Room needed to finish everything: the videos run one at a time, so only the largest needs
     * working space next to the finished files.
     */
    static long requiredBytes(Context context, List<Estimator.Item> items) {
        long largest = 0;
        long total = 0;
        String destination = "";
        for (var item : items) {
            long bytes = expectedBytes(context, item);
            if (bytes == 0) {
                bytes = item.spec().mode == JobSpec.Mode.LOSSLESS
                        ? originalBytes(item.draft().source, item.spec())
                        : Requests.fastBytes(context, item.draft().source, item.spec());
            }
            largest = Math.max(largest, bytes);
            total += bytes;
            destination = item.spec().destination;
        }
        long others = OutputFiles.sameVolume(destination) ? total - largest : 0;
        return others + CompressionService.requiredBytes(largest, destination);
    }

    static boolean notWorth(Estimator.Item item) {
        if (item.spec().mode == JobSpec.Mode.FAST) return fast(item).plan().notWorth();
        Strategy.Plan plan = item.plan();
        return plan != null && plan.notWorth() && item.spec().mode != JobSpec.Mode.LOSSLESS;
    }
}
