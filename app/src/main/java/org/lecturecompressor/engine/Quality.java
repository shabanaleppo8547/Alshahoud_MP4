package org.lecturecompressor.engine;

/**
 * Quality measure that looks where lectures matter. A whole-frame average is dominated by the
 * blank board, so structural similarity is collected only on blocks of the reference that hold
 * strokes or edges, and the decision uses the worst percentiles, not the mean. Coloured ink is
 * checked separately on the chroma planes.
 */
public final class Quality {
    private static final int BINS = 4000;

    private final int[] detail = new int[BINS + 1];
    private final int[] every = new int[BINS + 1];
    private final int width;
    private final int height;
    private final boolean denoise;
    private long chromaError;
    private long chromaSamples;

    /**
     * @param denoise smooth both pictures slightly before comparing, so sensor grain that no
     *                viewer can see does not force a huge bitrate. Strokes survive the filter.
     */
    public Quality(int width, int height, boolean denoise) {
        this.width = width;
        this.height = height;
        this.denoise = denoise;
    }

    /**
     * @param p1      structural similarity that 99% of detail blocks reach or exceed
     * @param p5      the same for 95% of detail blocks
     * @param mean    average over detail blocks
     * @param overall average over all blocks
     * @param chroma  PSNR in dB of the colour planes around coloured strokes (99 when none)
     */
    public record Score(double p1, double p5, double mean, double overall, double chroma, long blocks) {}

    public void add(byte[] reference, byte[] distorted) {
        byte[] a = denoise ? smooth(reference) : reference;
        byte[] b = denoise ? smooth(distorted) : distorted;
        for (int y = 0; y + 8 <= height; y += 8) {
            for (int x = 0; x + 8 <= width; x += 8) {
                int sumA = 0;
                int sumB = 0;
                long squareA = 0;
                long squareB = 0;
                long product = 0;
                int edges = 0;
                for (int j = y; j < y + 8; j++) {
                    int row = j * width;
                    for (int i = x; i < x + 8; i++) {
                        int p = a[row + i] & 255;
                        int q = b[row + i] & 255;
                        sumA += p;
                        sumB += q;
                        squareA += p * p;
                        squareB += q * q;
                        product += p * q;
                        // Edges are judged on the unfiltered reference.
                        int r = reference[row + i] & 255;
                        int right = i + 1 < width ? reference[row + i + 1] & 255 : r;
                        int below = j + 1 < height ? reference[row + width + i] & 255 : r;
                        if (Math.abs(right - r) + Math.abs(below - r) > 28) edges++;
                    }
                }
                double ma = sumA / 64.0;
                double mb = sumB / 64.0;
                double va = squareA / 64.0 - ma * ma;
                double vb = squareB / 64.0 - mb * mb;
                double covariance = product / 64.0 - ma * mb;
                double ssim = (2 * ma * mb + 6.5025) * (2 * covariance + 58.5225)
                        / ((ma * ma + mb * mb + 6.5025) * (va + vb + 58.5225));
                int bin = (int) Math.round(Math.max(0, Math.min(1, ssim)) * BINS);
                every[bin]++;
                if (edges >= 6) detail[bin]++;
            }
        }
        addChroma(reference, distorted);
    }

    private void addChroma(byte[] reference, byte[] distorted) {
        int cw = (width + 1) / 2;
        int ch = (height + 1) / 2;
        for (int plane = 0; plane < 2; plane++) {
            int base = width * height + plane * cw * ch;
            for (int y = 0; y + 4 <= ch; y += 4) {
                for (int x = 0; x + 4 <= cw; x += 4) {
                    int low = 255;
                    int high = 0;
                    for (int j = y; j < y + 4; j++) {
                        for (int i = x; i < x + 4; i++) {
                            int value = reference[base + j * cw + i] & 255;
                            low = Math.min(low, value);
                            high = Math.max(high, value);
                        }
                    }
                    if (high - low < 14) continue;
                    for (int j = y; j < y + 4; j++) {
                        for (int i = x; i < x + 4; i++) {
                            int d = (reference[base + j * cw + i] & 255) - (distorted[base + j * cw + i] & 255);
                            chromaError += (long) d * d;
                        }
                    }
                    chromaSamples += 16;
                }
            }
        }
    }

    private byte[] smooth(byte[] source) {
        byte[] out = new byte[width * height];
        for (int y = 0; y < height; y++) {
            int up = Math.max(0, y - 1) * width;
            int row = y * width;
            int down = Math.min(height - 1, y + 1) * width;
            for (int x = 0; x < width; x++) {
                int l = Math.max(0, x - 1);
                int r = Math.min(width - 1, x + 1);
                int sum = (source[up + l] & 255) + 2 * (source[up + x] & 255) + (source[up + r] & 255)
                        + 2 * (source[row + l] & 255) + 4 * (source[row + x] & 255) + 2 * (source[row + r] & 255)
                        + (source[down + l] & 255) + 2 * (source[down + x] & 255) + (source[down + r] & 255);
                out[row + x] = (byte) ((sum + 8) >> 4);
            }
        }
        return out;
    }

    public Score score() {
        long detailed = total(detail);
        // A picture without edges (a plain gradient, say) is judged on every block.
        int[] used = detailed >= 200 ? detail : every;
        double chroma = chromaSamples == 0 || chromaError == 0 ? 99
                : 10 * Math.log10(255.0 * 255.0 * chromaSamples / chromaError);
        return new Score(percentile(used, 0.01), percentile(used, 0.05), mean(used), mean(every),
                Math.min(99, chroma), total(used));
    }

    private static long total(int[] histogram) {
        long sum = 0;
        for (int value : histogram) sum += value;
        return sum;
    }

    private static double percentile(int[] histogram, double share) {
        long wanted = (long) (total(histogram) * share);
        long seen = 0;
        for (int i = 0; i <= BINS; i++) {
            seen += histogram[i];
            if (seen > wanted) return (double) i / BINS;
        }
        return 1;
    }

    private static double mean(int[] histogram) {
        double sum = 0;
        long count = 0;
        for (int i = 0; i <= BINS; i++) {
            sum += (double) histogram[i] * i / BINS;
            count += histogram[i];
        }
        return count == 0 ? 1 : sum / count;
    }

    /** Minimum acceptable score. */
    public record Floor(double p1, double p5, double mean, double chroma) {
        public boolean accepts(Score score) {
            return score.p1() >= p1 && score.p5() >= p5 && score.mean() >= mean && score.chroma() >= chroma;
        }

        /**
         * Writing and screens get a near-identical floor. Moving camera footage masks small
         * differences, so holding it to the same numbers would only bloat the file.
         */
        public static Floor of(Analyzer.Kind kind, boolean strictest) {
            return switch (kind) {
                case BOARD, SCREEN -> strictest ? new Floor(0.975, 0.989, 0.996, 38)
                        : new Floor(0.980, 0.992, 0.997, 39);
                case CAMERA -> strictest ? new Floor(0.920, 0.960, 0.985, 37)
                        : new Floor(0.935, 0.968, 0.988, 38);
                case MOTION -> strictest ? new Floor(0.820, 0.900, 0.970, 35)
                        : new Floor(0.850, 0.920, 0.976, 36);
            };
        }

        /**
         * Small writing is still as legible as in the recording, though texture is softer. Set from
         * zoomed side-by-side pictures of a filmed board; below this, thin strokes begin to suffer.
         */
        public static Floor readable() { return new Floor(0.970, 0.983, 0.994, 38); }
    }
}
