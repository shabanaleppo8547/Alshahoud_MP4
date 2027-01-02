package org.lecturecompressor.engine;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Runs the app's engine on a computer: the same analysis, search and encode code, with a desktop
 * build of the same FFmpeg. Timings are the computer's, not a phone's.
 *
 * usage: EngineCli FFMPEG INPUT OUTPUT [mode=SMART] [compat=HEVC] [edge=0] [target=0]
 *        [stricter=false] [from=0] [to=0] [cutFrom=0] [cutTo=0] [chunk=120]
 */
public final class EngineCli {
    public static void main(String[] args) throws Exception {
        String binary = args[0];
        File input = new File(args[1]);
        File output = new File(args[2]);
        var mode = Strategy.Mode.SMART;
        var compat = Search.Compat.HEVC;
        var codec = Recipe.Codec.H264;
        String preset = "medium";
        int edge = 0;
        int target = 0;
        int crf = 23;
        int kbps = 0;
        int audio = 0;
        boolean constant = false;
        boolean denoise = false;
        int chunk = 120;
        boolean stricter = false;
        boolean force = true;
        double from = 0;
        double to = 0;
        double cutFrom = 0;
        double cutTo = 0;
        for (int i = 3; i < args.length; i++) {
            String[] pair = args[i].split("=", 2);
            switch (pair[0]) {
                case "mode" -> mode = Strategy.Mode.valueOf(pair[1]);
                case "compat" -> compat = Search.Compat.valueOf(pair[1]);
                case "codec" -> codec = Recipe.Codec.valueOf(pair[1]);
                case "preset" -> preset = pair[1];
                case "edge" -> edge = Integer.parseInt(pair[1]);
                case "target" -> target = Integer.parseInt(pair[1]);
                case "kbps" -> kbps = Integer.parseInt(pair[1]);
                case "audio" -> audio = Integer.parseInt(pair[1]);
                case "constant" -> constant = Boolean.parseBoolean(pair[1]);
                case "denoise" -> denoise = Boolean.parseBoolean(pair[1]);
                case "crf" -> crf = Integer.parseInt(pair[1]);
                case "chunk" -> chunk = Integer.parseInt(pair[1]);
                case "stricter" -> stricter = Boolean.parseBoolean(pair[1]);
                case "from" -> from = Double.parseDouble(pair[1]);
                case "to" -> to = Double.parseDouble(pair[1]);
                case "cutFrom" -> cutFrom = Double.parseDouble(pair[1]);
                case "cutTo" -> cutTo = Double.parseDouble(pair[1]);
                default -> throw new IllegalArgumentException(args[i]);
            }
        }
        var ffmpeg = new DesktopFfmpeg(binary, input.getAbsolutePath());
        var control = new Control();
        var work = new File(output.getAbsolutePath() + ".work");
        long started = System.nanoTime();
        var info = MediaInfo.probe(ffmpeg, control);
        var features = Analyzer.analyze(ffmpeg, control, info, 10);
        System.out.println("info " + info);
        System.out.println("features " + features);
        double end = to > 0 ? to : info.durationMs() / 1000.0;
        List<double[]> ranges = new ArrayList<>();
        if (cutTo > 0) {
            ranges.add(new double[]{from, cutFrom});
            ranges.add(new double[]{cutTo, end});
        } else {
            ranges.add(new double[]{from, end});
        }
        var request = new Strategy.Request(mode, compat, edge, stricter, 0, target, codec, preset, crf, kbps,
                constant, denoise, 0, false, audio, ranges);
        var strategy = new Strategy(ffmpeg, control, work,
                new Strategy.Device(true, true, false, 0));
        var plan = strategy.plan(info, features, request, input.length(), p -> {});
        double analysed = (System.nanoTime() - started) / 1e9;
        System.out.println("plan " + plan);
        var encoder = new Encoder(ffmpeg, control, work, info);
        long encodeStart = System.nanoTime();
        var result = encoder.run(new Encoder.Job(ranges, plan.recipe(), plan.audio() != Strategy.Audio.NONE,
                plan.audioKbps(), chunk), output, p -> {});
        double encoded = (System.nanoTime() - encodeStart) / 1e9;
        System.out.println(String.format(Locale.ROOT,
                "RESULT bytes=%d source=%d saved=%.1f%% predicted=%d frames=%d durationMs=%d analyse=%.1fs encode=%.1fs codec=%s crf=%d preset=%s audio=%s",
                result.bytes(), input.length(), 100 - 100.0 * result.bytes() / input.length(), plan.bytes(),
                result.videoFrames(), result.durationMs(), analysed, encoded, plan.recipe().codec(),
                plan.recipe().crf(), plan.recipe().preset(), plan.audio()));
        File[] left = work.listFiles();
        if (left != null) for (File file : left) file.delete();
        work.delete();
    }
}
