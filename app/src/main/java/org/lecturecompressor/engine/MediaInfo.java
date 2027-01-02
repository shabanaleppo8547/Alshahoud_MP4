package org.lecturecompressor.engine;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What ffmpeg reports about a file. Width and height are display dimensions (after rotation).
 * {@code fps} is the average frame rate; {@code baseRate} is the rate ffmpeg hands to encoders,
 * which is higher for variable-rate recordings.
 */
public record MediaInfo(String container, long durationMs, double startSeconds, long totalBps,
                        String videoCodec, String pixelFormat, String colorInfo, int width,
                        int height, double fps, double baseRate, long videoBps, int rotation,
                        List<Audio> audio, int videoTracks) {

    public record Audio(String codec, int sampleRate, int channels, String layout, long bps) {}

    public boolean hasVideo() { return !videoCodec.isEmpty(); }
    public boolean hdr() { return colorInfo.contains("smpte2084") || colorInfo.contains("arib-std-b67"); }
    public boolean tenBit() { return pixelFormat.contains("10") || pixelFormat.contains("12"); }
    public int shortEdge() { return Math.min(width, height); }

    /** Containers with an index, where input seeking lands exactly on the requested time. */
    public boolean seekable() {
        return container.contains("mp4") || container.contains("matroska") || container.contains("webm");
    }

    /** Audio that can go into an MP4 untouched and still play on Android 10 and later. */
    public static boolean copyable(String codec) {
        return codec.equals("aac") || codec.equals("mp3");
    }

    public boolean audioCopyable() {
        return audio.stream().allMatch(track -> copyable(track.codec()));
    }

    /** True when no sound track is noticeably larger than the given bitrate. */
    public boolean audioWithin(int kbps) {
        return audio.stream().allMatch(track -> track.bps() > 0 && track.bps() <= kbps * 1100L);
    }

    private static final Pattern INPUT = Pattern.compile("^Input #0, (\\S+), from ");
    private static final Pattern DURATION = Pattern.compile(
            "Duration: (N/A|(\\d+):(\\d+):(\\d+)\\.(\\d+))(?:, start: (-?[0-9.]+))?, bitrate: (N/A|(\\d+) kb/s)");
    private static final Pattern STREAM = Pattern.compile(
            "^\\s*Stream #0:\\d+(?:\\[[^\\]]*\\])?(?:\\([^)]*\\))?: (Video|Audio): (\\w+)(.*)$");
    private static final Pattern SIZE = Pattern.compile(", (\\d{2,5})x(\\d{2,5})(?=[ ,\\[]|$)");
    private static final Pattern RATE = Pattern.compile("(\\d+(?:\\.\\d+)?) (fps|tbr)");
    private static final Pattern KBPS = Pattern.compile("(\\d+) kb/s");
    private static final Pattern HERTZ = Pattern.compile("(\\d+) Hz, ([^,]+)");
    private static final Pattern ROTATION = Pattern.compile("rotation of (-?[0-9.]+) degrees");

    public static MediaInfo probe(Ffmpeg ffmpeg, Control control) throws IOException {
        try (var run = ffmpeg.start(List.of("-hide_banner", "-i", Ffmpeg.SOURCE), control, 2000)) {
            run.await();
            if (control != null) control.check();
            return parse(run.log());
        }
    }

    public static MediaInfo probeFile(Ffmpeg ffmpeg, Control control, String path) throws IOException {
        try (var run = ffmpeg.start(List.of("-hide_banner", "-i", path), control, 2000)) {
            run.await();
            if (control != null) control.check();
            return parse(run.log());
        }
    }

    static MediaInfo parse(String text) throws IOException {
        String container = "";
        long duration = 0;
        double start = 0;
        long total = 0;
        String codec = "";
        String pixel = "";
        String color = "";
        int width = 0;
        int height = 0;
        double fps = 0;
        double baseRate = 0;
        long videoBps = 0;
        int rotation = 0;
        int videoTracks = 0;
        boolean inVideo = false;
        var audio = new ArrayList<Audio>();
        for (String line : text.split("\n")) {
            Matcher match = INPUT.matcher(line);
            if (match.find()) {
                container = match.group(1);
                continue;
            }
            match = DURATION.matcher(line);
            if (match.find()) {
                if (match.group(2) != null) {
                    String fraction = (match.group(5) + "000").substring(0, 3);
                    duration = (Long.parseLong(match.group(2)) * 3600 + Long.parseLong(match.group(3)) * 60
                            + Long.parseLong(match.group(4))) * 1000 + Long.parseLong(fraction);
                }
                if (match.group(6) != null) start = Double.parseDouble(match.group(6));
                if (match.group(8) != null) total = Long.parseLong(match.group(8)) * 1000;
                continue;
            }
            match = STREAM.matcher(line);
            if (match.find()) {
                String kind = match.group(1);
                String name = match.group(2);
                String rest = match.group(3);
                inVideo = false;
                if (kind.equals("Video")) {
                    if (rest.contains("(attached pic)")) continue;
                    videoTracks++;
                    if (videoTracks > 1) continue;
                    inVideo = true;
                    codec = name;
                    Matcher size = SIZE.matcher(rest);
                    if (size.find()) {
                        width = Integer.parseInt(size.group(1));
                        height = Integer.parseInt(size.group(2));
                        String head = rest.substring(0, size.start());
                        String[] parts = splitTop(head);
                        if (parts.length > 1) {
                            String spec = parts[1].trim();
                            int open = spec.indexOf('(');
                            pixel = open < 0 ? spec : spec.substring(0, open);
                            color = open < 0 ? "" : spec.substring(open);
                        }
                    }
                    double tbr = 0;
                    Matcher rate = RATE.matcher(rest);
                    while (rate.find()) {
                        if (rate.group(2).equals("fps")) fps = Double.parseDouble(rate.group(1));
                        else tbr = Double.parseDouble(rate.group(1));
                    }
                    if (fps <= 0) fps = tbr;
                    baseRate = tbr > 0 ? tbr : fps;
                    Matcher bits = KBPS.matcher(rest);
                    if (bits.find()) videoBps = Long.parseLong(bits.group(1)) * 1000;
                } else {
                    Matcher rate = HERTZ.matcher(rest);
                    Matcher bits = KBPS.matcher(rest);
                    int hertz = 0;
                    String layout = "";
                    if (rate.find()) {
                        hertz = Integer.parseInt(rate.group(1));
                        layout = rate.group(2).trim();
                    }
                    audio.add(new Audio(name, hertz, channels(layout), layout,
                            bits.find() ? Long.parseLong(bits.group(1)) * 1000 : 0));
                }
                continue;
            }
            if (inVideo) {
                match = ROTATION.matcher(line);
                if (match.find()) {
                    rotation = Math.floorMod((int) Math.round(Double.parseDouble(match.group(1))), 360);
                }
            }
        }
        if (container.isEmpty()) throw new IOException("Unreadable media");
        if (rotation == 90 || rotation == 270) {
            int swap = width;
            width = height;
            height = swap;
        }
        if (videoBps == 0 && total > 0) {
            long sound = audio.stream().mapToLong(Audio::bps).sum();
            videoBps = Math.max(0, total - sound);
        }
        return new MediaInfo(container, duration, start, total, codec, pixel, color, width, height, fps,
                baseRate, videoBps, rotation, List.copyOf(audio), videoTracks);
    }

    /** Splits on commas that are not inside parentheses. */
    private static String[] splitTop(String text) {
        var parts = new ArrayList<String>();
        int depth = 0;
        int from = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) {
                parts.add(text.substring(from, i));
                from = i + 1;
            }
        }
        parts.add(text.substring(from));
        return parts.toArray(new String[0]);
    }

    private static int channels(String layout) {
        if (layout.startsWith("mono")) return 1;
        if (layout.startsWith("stereo")) return 2;
        if (layout.startsWith("2.1") || layout.startsWith("3.0")) return 3;
        if (layout.startsWith("quad") || layout.startsWith("4.0")) return 4;
        if (layout.startsWith("5.0")) return 5;
        if (layout.startsWith("5.1")) return 6;
        if (layout.startsWith("7.1")) return 8;
        Matcher count = Pattern.compile("^(\\d+) channels").matcher(layout);
        return count.find() ? Integer.parseInt(count.group(1)) : 0;
    }
}
