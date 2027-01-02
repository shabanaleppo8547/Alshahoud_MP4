package org.lecturecompressor.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;

/** Samples the whole video and describes what kind of content it holds. */
public final class Analyzer {
    public enum Kind { BOARD, SCREEN, CAMERA, MOTION }

    /**
     * @param motion   share of pixels that change noticeably within half a second
     * @param detail   share of blocks that hold edges (writing, lines, texture)
     * @param noise    typical frame-to-frame sensor noise on flat areas, in grey levels
     * @param bright   share of bright, nearly colourless blocks (board, paper, slides)
     * @param cuts     number of sampled positions where the picture differs strongly from the last
     */
    public record Features(Kind kind, double motion, double detail, double noise, double bright,
                           int cuts, int samples) {
        /**
         * A camera's picture always moves a little; a screen recording stands still. Measuring and
         * cleaning use the same answer: with two different limits, a slightly cleaner recording was
         * held to a far stricter standard and came out larger than a noisy one.
         */
        public boolean grainy() { return noise > 0.25; }

        public boolean lecture() { return kind == Kind.BOARD || kind == Kind.SCREEN; }
    }

    private Analyzer() {}

    public static Features analyze(Ffmpeg ffmpeg, Control control, MediaInfo info, int positions)
            throws IOException {
        double duration = info.durationMs() / 1000.0;
        // Small frames keep this light; noise is measured on a native-resolution crop instead.
        int width = even(Math.min(640, info.width()));
        int height = even((int) Math.round(width * (double) info.height() / info.width()));
        // Thresholds below are meant for ordinary brightness; the HDR signal looks flat and dark.
        String look = info.hdr() ? ToneMap.filter(info) + "," : "";
        int step = Math.max(1, (int) Math.round(Math.max(1, info.fps()) / 2));
        var motions = new ArrayList<Double>();
        var details = new ArrayList<Double>();
        var noises = new ArrayList<Double>();
        var brights = new ArrayList<Double>();
        int cuts = 0;
        byte[] previousPosition = null;
        int count = duration < positions ? Math.max(1, (int) duration) : positions;
        for (int i = 0; i < count; i++) {
            double at = duration * (i + 0.5) / count;
            at = Math.max(0, Math.min(at, duration - 1.2));
            var set = Frames.read(ffmpeg, control, Ffmpeg.SOURCE, at, 1.2, step, width, height, 2, look);
            if (set.frames().isEmpty()) continue;
            byte[] first = set.frames().get(0);
            details.add(detail(first, width, height));
            brights.add(bright(first, width, height));
            if (set.frames().size() > 1) {
                byte[] second = set.frames().get(1);
                motions.add(changed(first, second, width * height));
                noises.add(noise(first, second, width, height));
            }
            if (previousPosition != null && changed(previousPosition, first, width * height) > 0.45) cuts++;
            previousPosition = first;
        }
        if (details.isEmpty()) throw new IOException("No frames could be decoded");
        double motion = median(motions);
        double detail = median(details);
        double noise = median(noises);
        double bright = median(brights);
        Kind kind;
        if (motion > 0.22) kind = Kind.MOTION;
        else if (noise < 0.06 && motion < 0.12) kind = Kind.SCREEN;
        else if (motion < 0.12 && bright > 0.35 && detail > 0.004) kind = Kind.BOARD;
        else kind = Kind.CAMERA;
        return new Features(kind, motion, detail, noise, bright, cuts, details.size());
    }

    private static double changed(byte[] a, byte[] b, int pixels) {
        int changed = 0;
        for (int i = 0; i < pixels; i++) {
            if (Math.abs((a[i] & 255) - (b[i] & 255)) > 18) changed++;
        }
        return (double) changed / pixels;
    }

    private static double detail(byte[] frame, int width, int height) {
        int blocks = 0;
        int detailed = 0;
        for (int y = 0; y + 8 < height; y += 8) {
            for (int x = 0; x + 8 < width; x += 8) {
                int edges = 0;
                for (int j = y; j < y + 8; j++) {
                    for (int i = x; i < x + 8; i++) {
                        int p = frame[j * width + i] & 255;
                        int g = Math.abs((frame[j * width + i + 1] & 255) - p)
                                + Math.abs((frame[(j + 1) * width + i] & 255) - p);
                        if (g > 28) edges++;
                    }
                }
                blocks++;
                if (edges >= 6) detailed++;
            }
        }
        return blocks == 0 ? 0 : (double) detailed / blocks;
    }

    /** Median temporal difference over the calm blocks: close to zero for screen recordings. */
    private static double noise(byte[] a, byte[] b, int width, int height) {
        var values = new ArrayList<Double>();
        for (int y = 0; y + 8 <= height; y += 8) {
            for (int x = 0; x + 8 <= width; x += 8) {
                int sum = 0;
                for (int j = y; j < y + 8; j++) {
                    for (int i = x; i < x + 8; i++) {
                        sum += Math.abs((a[j * width + i] & 255) - (b[j * width + i] & 255));
                    }
                }
                double mean = sum / 64.0;
                if (mean < 6) values.add(mean);
            }
        }
        return median(values);
    }

    private static double bright(byte[] frame, int width, int height) {
        int chromaWidth = (width + 1) / 2;
        int chromaHeight = (height + 1) / 2;
        int u = width * height;
        int v = u + chromaWidth * chromaHeight;
        int matched = 0;
        int total = 0;
        for (int y = 0; y < chromaHeight; y += 4) {
            for (int x = 0; x < chromaWidth; x += 4) {
                int luma = frame[Math.min(height - 1, y * 2) * width + Math.min(width - 1, x * 2)] & 255;
                int cb = (frame[u + y * chromaWidth + x] & 255) - 128;
                int cr = (frame[v + y * chromaWidth + x] & 255) - 128;
                if (luma > 140 && Math.abs(cb) < 22 && Math.abs(cr) < 22) matched++;
                total++;
            }
        }
        return total == 0 ? 0 : (double) matched / total;
    }

    private static double median(ArrayList<Double> values) {
        if (values.isEmpty()) return 0;
        double[] sorted = values.stream().mapToDouble(Double::doubleValue).toArray();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    static int even(int value) { return Math.max(2, value / 2 * 2); }
}
