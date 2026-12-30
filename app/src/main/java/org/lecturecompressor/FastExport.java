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

    static void run(Context context, QueueStore.Job job, MediaInfo info, List<double[]> ranges, File work,
                    File staging, Control control, DoubleConsumer progress) throws IOException, ExportException {
        var spec = job.spec();
        var fast = Requests.fast(job.source(), spec, ranges);
        boolean hevc = fast.hevc();
        var pieces = pieces(ranges);
        double total = 0;
        for (var piece : pieces) total += piece[1] - piece[0];

        String signature = fast.width() + "x" + fast.height() + " " + pieces.size() + " " + pieceSeconds + " "
                + spec.compat + " " + spec.targetMB;
        var state = load(new File(work, "fast.properties"));
        if (!signature.equals(state.getProperty("signature"))) {
            OutputFiles.deleteTree(work);
            state = new Properties();
            state.setProperty("signature", signature);
            state.setProperty("bps", Integer.toString(fast.plan().videoBps()));
            state.setProperty("hevc", Boolean.toString(hevc));
        }
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Work folder unavailable");
        int bps = Integer.parseInt(state.getProperty("bps"));
        hevc = Boolean.parseBoolean(state.getProperty("hevc"));
        boolean calibrated = Boolean.parseBoolean(state.getProperty("calibrated", "false"));
        save(state, new File(work, "fast.properties"));

        var files = new ArrayList<File>();
        var lengths = new ArrayList<Double>();
        double done = 0;
        int index = 0;
        while (index < pieces.size()) {
            double[] piece = pieces.get(index);
            double length = piece[1] - piece[0];
            File finished = new File(work, "h" + index + ".mp4");
            if (!finished.isFile()) {
                control.check();
                File partial = new File(work, "h" + index + ".part.mp4");
                if (partial.exists() && !partial.delete()) throw new IOException("Could not replace a piece");
                var request = new HardwareExport.Request(Uri.parse(job.input()), hevc ? "video/hevc" : "video/avc",
                        fast.width(), fast.height(), info.width(), info.height(), bps, false, 0, true,
                        info.hdr(), info.durationMs(), List.of(piece));
                long began = SystemClock.elapsedRealtime();
                double before = done;
                double whole = total;
                boolean complete;
                try {
                    complete = HardwareExport.run(context, request, partial, control,
                            percent -> progress.accept(0.96 * (before + length * percent / 100.0) / whole),
                            () -> !control.holds().isEmpty());
                } catch (ExportException error) {
                    // Some phones refuse H.265 for this picture; H.264 is the safe second choice.
                    if (!hevc || info.hdr() || index > 0) throw error;
                    Log.w(TAG, "H.265 encoder failed, using H.264: " + error.errorCode);
                    hevc = false;
                    bps = (int) Math.min(bps * 1.4, 80_000_000);
                    state.setProperty("hevc", "false");
                    state.setProperty("bps", Integer.toString(bps));
                    save(state, new File(work, "fast.properties"));
                    continue;
                }
                // Paused or too hot: the piece starts again once the hold is lifted.
                if (!complete) continue;
                // The phone's encoder may quietly substitute another codec or a smaller picture.
                var made = format(partial);
                int width = made.getInteger(MediaFormat.KEY_WIDTH);
                int height = made.getInteger(MediaFormat.KEY_HEIGHT);
                boolean smaller = Math.min(width, height) < Math.min(fast.width(), fast.height()) - 16
                        || Math.max(width, height) < Math.max(fast.width(), fast.height()) - 16;
                boolean otherCodec = hevc != "video/hevc".equals(made.getString(MediaFormat.KEY_MIME));
                if (smaller || otherCodec) {
                    if (!hevc || info.hdr() || index > 0) {
                        throw new IOException("This phone's encoder cannot keep " + fast.width() + "x"
                                + fast.height() + ", it made " + width + "x" + height);
                    }
                    hevc = false;
                    bps = (int) Math.min(bps * 1.4, 80_000_000);
                    state.setProperty("hevc", "false");
                    state.setProperty("bps", Integer.toString(bps));
                    save(state, new File(work, "fast.properties"));
                    continue;
                }
                if (!calibrated) {
                    // Some encoders spend far more than asked; correct that on the first piece.
                    double actual = partial.length() * 8.0 / length;
                    calibrated = true;
                    state.setProperty("calibrated", "true");
                    // The automatic choice never goes far below what writing needs; a chosen size may.
                    double least = spec.mode == JobSpec.Mode.TARGET ? 150_000 : fast.plan().floorBps() * 0.7;
                    if (actual > bps * 1.35 && bps > least) {
                        bps = (int) Math.max(least, bps * (bps / actual));
                        state.setProperty("bps", Integer.toString(bps));
                        save(state, new File(work, "fast.properties"));
                        continue;
                    }
                    save(state, new File(work, "fast.properties"));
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
        new Encoder(new AndroidFfmpeg(context, Uri.parse(job.input())), control, work, info)
                .assemble(files, lengths, ranges, sound, audioKbps, hevc, staging);
        progress.accept(1);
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
