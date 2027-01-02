package org.lecturecompressor.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public final class EngineTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    @Test public void readsPhoneRecordingDescription() throws Exception {
        var info = MediaInfo.parse(String.join("\n",
                "Input #0, mov,mp4,m4a,3gp,3g2,mj2, from 'fd:':",
                "  Duration: 01:02:03.50, start: 0.000000, bitrate: 14196 kb/s",
                "  Stream #0:0[0x1](eng): Video: hevc (Main 10) (hvc1 / 0x31637668), "
                        + "yuv420p10le(tv, bt2020nc/bt2020/arib-std-b67), 1920x1080, 14000 kb/s, "
                        + "29.98 fps, 30 tbr, 90k tbn (default)",
                "      Side data:",
                "        displaymatrix: rotation of -90.00 degrees",
                "  Stream #0:1[0x2](eng): Audio: aac (LC) (mp4a / 0x6134706D), 48000 Hz, stereo, fltp, 192 kb/s",
                "  Stream #0:2[0x3]: Video: mjpeg, yuvj420p(pc), 320x240 (attached pic)"));
        assertEquals(3_723_500, info.durationMs());
        assertEquals("hevc", info.videoCodec());
        assertEquals("yuv420p10le", info.pixelFormat());
        assertTrue(info.hdr());
        assertTrue(info.seekable());
        assertEquals(1080, info.width());
        assertEquals(1920, info.height());
        assertEquals(29.98, info.fps(), 0.001);
        assertEquals(1, info.videoTracks());
        assertEquals(2, info.audio().get(0).channels());
        assertTrue(info.audioCopyable());
    }

    @Test public void qualityIsPerfectForIdenticalAndFallsForBlurredWriting() {
        int width = 160;
        int height = 96;
        byte[] sharp = new byte[width * height * 3 / 2];
        var random = new Random(1);
        for (int i = 0; i < sharp.length; i++) sharp[i] = (byte) 220;
        for (int y = 8; y < height - 8; y += 6) {
            for (int x = 8; x < width - 8; x++) {
                if (random.nextInt(3) == 0) sharp[y * width + x] = 30;
            }
        }
        var same = new Quality(width, height, false);
        same.add(sharp, sharp.clone());
        assertEquals(1.0, same.score().p5(), 1e-9);

        byte[] soft = sharp.clone();
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int sum = 0;
                for (int j = -1; j <= 1; j++) {
                    for (int i = -1; i <= 1; i++) sum += sharp[(y + j) * width + x + i] & 255;
                }
                soft[y * width + x] = (byte) (sum / 9);
            }
        }
        var blurred = new Quality(width, height, false);
        blurred.add(sharp, soft);
        assertFalse(Quality.Floor.of(Analyzer.Kind.BOARD, true).accepts(blurred.score()));
    }

    @Test public void sampleWindowsStayInsideTheKeptParts() {
        var ranges = List.of(new double[]{10, 40}, new double[]{100, 130});
        for (var window : Search.positions(ranges, 4, 3)) {
            boolean inside = ranges.stream().anyMatch(r -> window[0] >= r[0] && window[0] + window[1] <= r[1] + 1e-9);
            assertTrue(inside);
        }
        assertEquals(4, Search.positions(ranges, 4, 3).size());
    }

    /**
     * Runs the real encoder on the build machine when it has ffmpeg: variable frame rate, chunks and
     * an interrupted run must keep every frame at its original time and the audio untouched.
     */
    @Test public void chunkedEncodeKeepsTimestampsAndAudio() throws Exception {
        assumeTrue("ffmpeg is not installed", run("ffmpeg", "-version") && run("ffprobe", "-version"));
        File source = folder.newFile("source.mp4");
        assertTrue(run("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=320x240:r=30:d=12",
                "-f", "lavfi", "-i", "sine=f=500:d=12", "-vf", "select='if(lt(mod(t\\,4)\\,2)\\,1\\,not(mod(n\\,3)))'",
                "-fps_mode", "vfr", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-shortest", source.getPath()));
        var ffmpeg = new DesktopFfmpeg("ffmpeg", source.getAbsolutePath());
        var control = new Control();
        var info = MediaInfo.probe(ffmpeg, control);
        var recipe = new Recipe(Recipe.Codec.H264, "ultrafast", 28, 0, false, false, 320, 240, 0, 2);
        var job = new Encoder.Job(List.of(new double[]{0, info.durationMs() / 1000.0}), recipe, true, 0, 4);
        File output = folder.newFile("out.mp4");
        new Encoder(ffmpeg, control, folder.newFolder("work"), info).run(job, output, progress -> {});
        var before = times(source, "v");
        var after = times(output, "v");
        assertEquals(before.size(), after.size());
        for (int i = 0; i < before.size(); i++) assertEquals(before.get(i), after.get(i), 0.002);
        var soundBefore = times(source, "a");
        var soundAfter = times(output, "a");
        assertEquals(soundBefore.size(), soundAfter.size());
        for (int i = 0; i < soundBefore.size(); i++) assertEquals(soundBefore.get(i), soundAfter.get(i), 0.002);
    }

    @Test public void boardLimitFollowsTheLength() {
        assertEquals(300_000_000, Strategy.boardBytes(300, 1800));
        assertEquals(10_000_000, Strategy.boardBytes(300, 60));
        assertEquals(300_000_000, Strategy.boardBytes(0, 1800));
    }

    @Test public void quickerPresetsAreNotSlowedDown() {
        var info = new MediaInfo("mp4", 1000, 0, 0, "h264", "yuv420p", "(tv, bt709)", 1920, 1080, 30, 30, 0, 0,
                List.of(), 1);
        var recipe = new Recipe(Recipe.Codec.H264, "medium", 26, 0, false, false, 1920, 1080, 0, 10, true, false,
                1200, 22, 0);
        assertTrue(recipe.videoArgs(info, 0).toString().contains("b-adapt=2"));
        var quick = recipe.withPreset(Strategy.BOARD_PRESET);
        assertTrue(!quick.videoArgs(info, 0).toString().contains("b-adapt=2"));
        assertTrue(quick.videoArgs(info, 0).toString().contains("-preset, fast"));
        // A video begun by 2.2.0 still gets exactly the settings of its finished pieces.
        assertTrue(recipe.withPreset("fast").videoArgs(info, 0).toString().contains("bframes=6]"));
        assertEquals(recipe.capKbps(), quick.capKbps());
    }

    /** Whatever the pieces cost, the whole must fit: a busy lecture, and one that is calm at first. */
    @Test public void cappedEncodeNeverExceedsItsLimit() {
        var recipe = new Recipe(Recipe.Codec.H264, "medium", 25, 0, false, false, 1920, 1080, 0, 10, true, false,
                1200, 22, 0);
        for (double[] need : new double[][]{{2, 2, 2, 2, 2, 2}, {0.3, 0.3, 0.3, 4, 4, 4}, {5, 1, 1, 1, 1, 1},
                {0.5, 0.5, 0.5, 0.5, 0.5, 0.5}, {3}, {7, 7, 7}, {7}}) {
            var budget = new Encoder.Budget(recipe, 120 * need.length);
            double limit = 1200 * 125.0 * 120 * need.length;
            double total = 0;
            for (double share : need) {
                double quality = budget.quality();
                long bytes;
                for (int attempt = 0; ; attempt++) {
                    assertTrue(quality >= 22 && quality <= Encoder.Budget.LAST_RESORT);
                    bytes = Math.round(share * 1200 * 125 * 120 * Math.pow(2, (25 - quality) / 4.5));
                    double higher = budget.retry(bytes, 120, quality);
                    if (higher <= quality || attempt == 3) break;
                    quality = higher;
                }
                budget.spent(bytes, 120, quality);
                total += bytes;
            }
            assertTrue(need[0] + ": " + total / limit, total <= limit);
        }
    }

    /** White paper must stay nearly white, grey must stay grey, and lamps must not exceed white. */
    @Test public void hdrBecomesOrdinaryBrightness() throws Exception {
        assumeTrue("ffmpeg is not installed", run("ffmpeg", "-version"));
        // Signal levels of 203 nits (white paper), about 50 nits and the brightest possible.
        double[][] pq = {{0.5806, 0.91, 0.99}, {0.4400, 0.50, 0.60}, {1.0, 0.99, 1.0}};
        double[][] hlg = {{0.75, 0.91, 0.99}, {0.50, 0.50, 0.60}, {1.0, 0.99, 1.0}};
        for (String curve : new String[]{"smpte2084", "arib-std-b67"}) {
            for (double[] level : curve.equals("smpte2084") ? pq : hlg) {
                var info = new MediaInfo("mp4", 1000, 0, 0, "hevc", "yuv420p10le", "(tv, bt2020nc/bt2020/" + curve
                        + ")", 64, 64, 30, 30, 0, 0, List.of(), 1);
                int luma = (int) Math.round(64 + 876 * level[0]);
                var process = new ProcessBuilder("ffmpeg", "-v", "error", "-f", "lavfi", "-i",
                        "color=s=64x64:d=0.04:r=25,format=yuv420p10le,geq=lum=" + luma + ":cb=512:cr=512,"
                                + "setparams=colorspace=bt2020nc:color_primaries=bt2020:color_trc=" + curve
                                + ":range=tv," + ToneMap.filter(info),
                        "-frames:v", "1", "-f", "rawvideo", "-").redirectError(ProcessBuilder.Redirect.INHERIT).start();
                byte[] picture = process.getInputStream().readAllBytes();
                assertEquals(0, process.waitFor());
                double shown = ((picture[32 * 64 + 32] & 255) - 16) / 219.0;
                assertTrue(curve + " " + level[0] + " shows " + shown, shown >= level[1] && shown <= level[2]);
                assertEquals("no colour cast", 128, picture[64 * 64 + 500] & 255, 1);
            }
        }
    }

    private static boolean run(String... command) {
        try {
            var process = new ProcessBuilder(command).redirectErrorStream(true)
                    .redirectOutput(new File("/dev/null")).start();
            return process.waitFor() == 0;
        } catch (IOException | InterruptedException error) {
            return false;
        }
    }

    private static List<Double> times(File file, String stream) throws Exception {
        var process = new ProcessBuilder("ffprobe", "-v", "error", "-select_streams", stream,
                "-show_entries", "packet=pts_time", "-of", "csv=p=0", file.getPath()).start();
        var values = new ArrayList<Double>();
        try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream(),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String value = line.replace(",", "").trim();
                if (!value.isEmpty()) values.add(Double.parseDouble(value));
            }
        }
        process.waitFor();
        values.sort(null);
        return values;
    }
}
