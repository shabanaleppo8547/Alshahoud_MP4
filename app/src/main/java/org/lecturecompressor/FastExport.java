package org.lecturecompressor;

import android.content.Context;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.ExportException;

import org.lecturecompressor.engine.Control;
import org.lecturecompressor.engine.Encoder;
import org.lecturecompressor.engine.EncoderLadder;
import org.lecturecompressor.engine.HardwarePlan;
import org.lecturecompressor.engine.MediaInfo;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.DoubleConsumer;

/**
 * The fast method: the phone's video chip encodes the picture in one-minute pieces, then the
 * pieces are joined with the original sound. A pause or heat stop loses at most the piece in
 * progress, and a restart continues after the last finished piece.
 */
@OptIn(markerClass = UnstableApi.class)
final class FastExport {
    static volatile int pieceSeconds = 60;

    private static final String TAG = "LectureFast";

    private FastExport() {}

    /** @return true when an HDR recording had to become ordinary colours */
    static boolean run(Context context, QueueStore.Job job, MediaInfo info, List<double[]> ranges, File work,
                    File staging, Control control, DoubleConsumer progress) throws IOException, ExportException {
        var spec = job.spec();
        var fast = Requests.fast(job.source(), spec, ranges);
        var pieces = pieces(ranges);
        double total = 0;
        for (var piece : pieces) total += piece[1] - piece[0];

        String signature = "2 " + fast.width() + "x" + fast.height() + " " + pieces.size() + " " + pieceSeconds + " "
                + spec.compat + " " + spec.targetMB;
        var saved = new File(work, "fast.properties");
        var state = load(saved);
        if (!signature.equals(state.getProperty("signature"))) {
            OutputFiles.deleteTree(work);
            state = new Properties();
            state.setProperty("signature", signature);
            state.setProperty("bps", Integer.toString(fast.plan().videoBps()));
        }
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Work folder unavailable");
        var steps = EncoderLadder.of(fast.hevc(), info.hdr());
        int step = Math.min(Integer.parseInt(state.getProperty("step", "0")), steps.size() - 1);
        int bps = Integer.parseInt(state.getProperty("bps"));
        boolean calibrated = Boolean.parseBoolean(state.getProperty("calibrated", "false"));
        save(state, saved);

        var files = new ArrayList<File>();
        var lengths = new ArrayList<Double>();
        var failures = new ArrayList<String>();
        boolean retried = false;
        double done = 0;
        int index = 0;
        while (index < pieces.size()) {
            double[] piece = pieces.get(index);
            double length = piece[1] - piece[0];
            File finished = new File(work, "h" + index + ".mp4");
            if (!finished.isFile()) {
                control.check();
                var way = steps.get(step);
                // H.264 needs more bits than H.265 for the same picture.
                double factor = way.hevc() == fast.hevc() ? 1 : 1.4;
                int rate = (int) Math.min(bps * factor, 80_000_000);
                File partial = new File(work, "h" + index + ".part.mp4");
                if (partial.exists() && !partial.delete()) throw new IOException("Could not replace a piece");
                var request = new HardwareExport.Request(Uri.parse(job.input()),
                        way.hevc() ? "video/hevc" : "video/avc", fast.width(), fast.height(), info.width(),
                        info.height(), rate, false, 0, true, info.hdr(), info.durationMs(), List.of(piece),
                        way.plain(), way.toneMap());
                long began = SystemClock.elapsedRealtime();
                double before = done;
                double whole = total;
                String problem = null;
                try {
                    boolean complete = HardwareExport.run(context, request, partial, control,
                            percent -> progress.accept(0.96 * (before + length * percent / 100.0) / whole),
                            () -> !control.holds().isEmpty());
                    // Paused or too hot: the piece starts again once the hold is lifted.
                    if (!complete) continue;
                    problem = substituted(partial, way.hevc(), fast.width(), fast.height());
                } catch (Control.Cancelled cancelled) {
                    throw cancelled;
                } catch (ExportException | IOException | RuntimeException error) {
                    problem = Diagnostics.describe(error);
                }
                if (problem != null) {
                    Log.w(TAG, way.label() + " failed on piece " + (index + 1) + ": " + problem);
                    failures.add(way.label() + " piece " + (index + 1) + ": " + problem);
                    // A busy encoder often works a moment later, so each way gets a second chance.
                    if (!retried) {
                        retried = true;
                        SystemClock.sleep(2000);
                        continue;
                    }
                    retried = false;
                    if (step + 1 >= steps.size()) {
                        state.setProperty("step", "0");
                        save(state, saved);
                        throw new IOException(String.join("\n", failures));
                    }
                    if (!way.joins(steps.get(++step))) {
                        for (var file : files) {
                            if (!file.delete()) throw new IOException("Could not replace a piece");
                        }
                        files.clear();
                        lengths.clear();
                        done = 0;
                        index = 0;
                        calibrated = false;
                        state.setProperty("calibrated", "false");
                    }
                    state.setProperty("step", Integer.toString(step));
                    save(state, saved);
                    continue;
                }
                retried = false;
                if (!calibrated) {
                    // Some encoders spend far more than asked; correct that on the first piece.
                    double actual = partial.length() * 8.0 / length;
                    calibrated = true;
                    state.setProperty("calibrated", "true");
                    // The automatic choice never goes far below what writing needs; a chosen size may.
                    double least = spec.mode == JobSpec.Mode.TARGET ? 150_000
                            : fast.plan().floorBps() * 0.7 * factor;
                    if (actual > rate * 1.35 && rate > least) {
                        bps = (int) (Math.max(least, rate * (rate / actual)) / factor);
                        state.setProperty("bps", Integer.toString(bps));
                        save(state, saved);
                        continue;
                    }
                    save(state, saved);
                }
                Speed.record(context, fast.width(), fast.height(), info.fps(), length,
                        SystemClock.elapsedRealtime() - began);
                if (!partial.renameTo(finished)) throw new IOException("Could not keep the finished piece");
            }
            files.add(finished);
            lengths.add(length);
            done += length;
            progress.accept(0.96 * done / total);
            index++;
        }
        boolean sound = !spec.silent && !info.audio().isEmpty();
        int audioKbps = spec.audioKbps > 0 ? spec.audioKbps : info.audioCopyable() ? 0 : 192;
        var encoder = new Encoder(new AndroidFfmpeg(context, Uri.parse(job.input())), control, work, info);
        boolean hevc = steps.get(step).hevc();
        try {
            encoder.assemble(files, lengths, ranges, sound, audioKbps, hevc, staging);
        } catch (Control.Cancelled cancelled) {
            throw cancelled;
        } catch (IOException error) {
            if (!sound || audioKbps != 0) throw error;
            // Sound that cannot be copied as it is gets converted instead.
            Log.w(TAG, "Joining with the original sound failed: " + Diagnostics.describe(error));
            encoder.assemble(files, lengths, ranges, true, 192, hevc, staging);
        }
        progress.accept(1);
        return info.hdr() && steps.get(step).toneMap();
    }

    /** Says how the phone's encoder swapped the codec or shrank the picture, or null if it did not. */
    private static String substituted(File file, boolean hevc, int width, int height) throws IOException {
        var made = format(file);
        int madeWidth = made.getInteger(MediaFormat.KEY_WIDTH);
        int madeHeight = made.getInteger(MediaFormat.KEY_HEIGHT);
        boolean smaller = Math.min(madeWidth, madeHeight) < Math.min(width, height) - 16
                || Math.max(madeWidth, madeHeight) < Math.max(width, height) - 16;
        String mime = made.getString(MediaFormat.KEY_MIME);
        if (!smaller && hevc == "video/hevc".equals(mime)) return null;
        return "encoder made " + madeWidth + "x" + madeHeight + " " + mime + " instead of " + width + "x" + height;
    }

    private static MediaFormat format(File file) throws IOException {
        var extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getPath());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                var format = extractor.getTrackFormat(i);
                if (String.valueOf(format.getString(MediaFormat.KEY_MIME)).startsWith("video/")) return format;
            }
            throw new IOException("The phone's encoder made no picture");
        } finally {
            extractor.release();
        }
    }

    /** Cuts the kept ranges into pieces of about {@link #pieceSeconds}. */
    private static List<double[]> pieces(List<double[]> ranges) {
        var result = new ArrayList<double[]>();
        for (var range : ranges) {
            double length = range[1] - range[0];
            int count = (int) Math.max(1, Math.ceil(length / pieceSeconds - 0.25));
            double step = length / count;
            for (int i = 0; i < count; i++) {
                result.add(new double[]{range[0] + i * step,
                        i == count - 1 ? range[1] : range[0] + (i + 1) * step});
            }
        }
        return result;
    }

    private static Properties load(File file) throws IOException {
        var state = new Properties();
        if (file.isFile()) {
            try (var in = new FileInputStream(file)) {
                state.load(in);
            }
        }
        return state;
    }

    private static void save(Properties state, File file) throws IOException {
        try (var out = new FileOutputStream(file)) {
            state.store(out, null);
            out.getFD().sync();
        }
    }

    /** How fast this phone's encoder has actually been, for honest time estimates. */
    static final class Speed {
        /** Source pixels per second before anything was measured: about 2.5 times real time at 1080p30. */
        private static final double UNMEASURED = 160_000_000;

        private Speed() {}

        static void record(Context context, int width, int height, double fps, double seconds, long millis) {
            if (millis < 1000 || seconds < 5) return;
            double rate = width * (double) height * (fps > 0 ? fps : 30) * seconds * 1000 / millis;
            UiLocale.preferences(context).edit().putFloat("fast_rate", (float) rate).apply();
        }

        static long seconds(Context context, int width, int height, double fps, double length) {
            double rate = UiLocale.preferences(context).getFloat("fast_rate", (float) UNMEASURED);
            return Math.max(1, Math.round(width * (double) height * (fps > 0 ? fps : 30) * length / rate));
        }
    }
}
