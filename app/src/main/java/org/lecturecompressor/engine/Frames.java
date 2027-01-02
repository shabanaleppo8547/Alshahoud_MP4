package org.lecturecompressor.engine;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Decodes selected frames to planar YUV 4:2:0 in memory. */
public final class Frames {
    public record Set(int width, int height, List<byte[]> frames) {}

    private Frames() {}

    static String seconds(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    /**
     * Reads every {@code every}-th frame of {@code [from, from + length)} from the input, scaled to
     * width x height. {@code input} is a path or {@link Ffmpeg#SOURCE}; {@code look} holds more
     * filters, each followed by a comma, or is empty.
     */
    public static Set read(Ffmpeg ffmpeg, Control control, String input, double from, double length,
                           int every, int width, int height, int limit, String look) throws IOException {
        var args = new ArrayList<>(List.of("-v", "error", "-nostdin"));
        if (from > 0) args.addAll(List.of("-ss", seconds(from)));
        if (length > 0) args.addAll(List.of("-t", seconds(length)));
        String filter = (every > 1 ? "select=not(mod(n\\," + every + "))," : "")
                + "scale=" + width + ":" + height + ":flags=bicubic," + look + "format=yuv420p";
        args.addAll(List.of("-i", input, "-map", "0:v:0", "-an", "-sn", "-dn", "-vf", filter,
                "-fps_mode", "passthrough", "-frames:v", Integer.toString(limit),
                "-f", "rawvideo", "pipe:1"));
        int size = width * height + 2 * ((width + 1) / 2) * ((height + 1) / 2);
        var frames = new ArrayList<byte[]>();
        try (var run = ffmpeg.start(args, control)) {
            InputStream in = run.stdout();
            while (true) {
                byte[] frame = new byte[size];
                int filled = 0;
                while (filled < size) {
                    int count = in.read(frame, filled, size - filled);
                    if (count < 0) break;
                    filled += count;
                }
                if (filled < size) break;
                frames.add(frame);
            }
            run.require();
        }
        return new Set(width, height, frames);
    }
}
