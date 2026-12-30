package org.lecturecompressor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.UiAutomation;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.lecturecompressor.engine.MediaInfo;
import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Search;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * End-to-end tests on an Android device or emulator: the real service, the real bundled FFmpeg and
 * MediaStore. Outputs and measurements are left in files/results for the host to pull and judge.
 */
@RunWith(AndroidJUnit4.class)
public final class DeviceTest {
    private static final String TAG = "DeviceTest";
    private Context app;
    private Context tests;
    private QueueStore queue;
    private File results;
    private ActivityScenario<MainActivity> scenario;

    @Before public void setUp() {
        app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        tests = InstrumentationRegistry.getInstrumentation().getContext();
        queue = ((LectureApplication) app.getApplicationContext()).queue;
        results = new File(app.getFilesDir(), "results");
        assertTrue(results.isDirectory() || results.mkdirs());
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            shell("pm grant " + app.getPackageName() + " android.permission.POST_NOTIFICATIONS");
        }
        // Foreground services may only be started while the app is visible.
        scenario = ActivityScenario.launch(MainActivity.class);
    }

    @After public void tearDown() {
        CompressionService.chunkSeconds = 120;
        FastExport.pieceSeconds = 60;
        UiLocale.preferences(app).edit().remove(CompressionService.HEAT_STOP)
                .remove(CompressionService.HEAT_RESUME).commit();
        if (android.os.Build.VERSION.SDK_INT >= 29) shell("cmd thermalservice reset");
        scenario.close();
    }

    @Test public void smartModeOnEveryLecture() throws Exception {
        for (String name : new String[]{"board", "smalltext", "screen", "motion720", "vfr", "portrait",
                "board60", "board4k"}) {
            if (!has(name)) continue;
            var job = finish(enqueue(name, careful()), "smart-" + name);
            assertEquals(name, QueueStore.State.COMPLETE, job.state());
            assertEquals(name, job.source().width(), job.output().width());
            assertEquals(name, job.source().height(), job.output().height());
            assertTrue(name, job.output().bytes() < job.source().bytes());
            assertEquals(name, QueueStore.Note.NONE, job.note());
        }
    }

    @Test public void alreadyCompactVideoIsNotReencoded() throws Exception {
        var job = finish(enqueue("compact", careful()), "smart-compact");
        assertEquals(QueueStore.State.SKIPPED, job.state());
    }

    @Test public void severalQualitiesFromOneSource() throws Exception {
        for (int edge : new int[]{720, 480, 360}) {
            var spec = JobSpec.defaults().edit();
            spec.shortEdge = edge;
            spec.rendition = edge + "p";
            var job = finish(enqueue("board", spec.build()), "ladder-" + edge);
            assertEquals(QueueStore.State.COMPLETE, job.state());
            assertEquals(edge, Math.min(job.output().width(), job.output().height()));
        }
        var best = JobSpec.defaults().edit();
        best.shortEdge = 1440;
        best.stricter = true;
        best.rendition = "FHD+";
        var job = finish(enqueue("board", best.build()), "ladder-fhdplus");
        assertEquals("never upscaled", 1080, Math.min(job.output().width(), job.output().height()));
    }

    @Test public void everyModeProducesAPlayableFile() throws Exception {
        var spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.MAXIMUM;
        spec.compat = Search.Compat.AV1;
        assertComplete(finish(enqueue("smalltext", spec.build()), "maximum-av1"));

        spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.FAST;
        assertComplete(finish(enqueue("smalltext", spec.build()), "fast"));

        spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.LOSSLESS;
        spec.allowLarger = true;
        assertComplete(finish(enqueue("short", spec.build()), "lossless"));

        spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.TARGET;
        spec.targetMB = 1;
        var target = finish(enqueue("smalltext", spec.build()), "target");
        assertComplete(target);
        // Phone encoders only approximate a chosen size; some emulator ones overshoot it widely.
        assertTrue("target size " + target.output().bytes(), target.output().bytes() < target.source().bytes());

        spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.CUSTOM;
        spec.codec = Recipe.Codec.H264;
        spec.preset = "veryfast";
        spec.crf = 28;
        spec.fps = 15;
        assertComplete(finish(enqueue("smalltext", spec.build()), "custom"));

        spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.AUDIO;
        assertComplete(finish(enqueue("smalltext", spec.build()), "audio"));

        spec = JobSpec.defaults().edit();
        spec.silent = true;
        spec.startMs = 1000;
        spec.cutStartMs = 3000;
        spec.cutEndMs = 5000;
        spec.endMs = 9000;
        var cut = finish(enqueue("smalltext", spec.build()), "cut-silent");
        assertComplete(cut);
        assertTrue(Math.abs(cut.output().durationMs() - 6000) < 300);
    }

    @Test public void unsupportedAudioIsConvertedAndHdrStaysTenBit() throws Exception {
        var ac3 = finish(enqueue("ac3", JobSpec.defaults()), "ac3");
        assertComplete(ac3);
        var info = probe(Uri.parse(ac3.output().uri()));
        assertEquals("aac", info.audio().get(0).codec());

        var hdr = finish(enqueue("hdr", careful()), "hdr");
        if (Engines.device().tenBit()) {
            assertComplete(hdr);
            assertTrue(probe(Uri.parse(hdr.output().uri())).hdr());
        }
    }

    @Test public void originalAudioIsCopiedBitForBit() throws Exception {
        var job = finish(enqueue("smalltext", JobSpec.defaults()), "audio-copy");
        assertComplete(job);
        assertEquals(audioPackets(Uri.parse(job.input())), audioPackets(Uri.parse(job.output().uri())));
    }

    @Test public void pauseFreezesAndResumeFinishes() throws Exception {
        var spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.CUSTOM;
        spec.preset = "slow";
        var job = enqueue("board", spec.build());
        waitForPhase(job.id(), QueueStore.State.ENCODING, 180_000);
        SystemClock.sleep(3000);
        CompressionService.pause(app, true);
        SystemClock.sleep(2000);
        int frozen = queue.progress().percent();
        SystemClock.sleep(6000);
        assertEquals("paused encoder must not advance", frozen, queue.progress().percent());
        CompressionService.pause(app, false);
        assertComplete(finish(job, "paused"));
    }

    @Test public void cancellingRemovesEverything() throws Exception {
        var spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.CUSTOM;
        spec.preset = "slow";
        var job = enqueue("board", spec.build());
        waitForPhase(job.id(), QueueStore.State.ENCODING, 180_000);
        CompressionService.cancel(app, job.id());
        var ended = await(job.id(), 60_000);
        assertEquals(QueueStore.State.CANCELLED, ended.state());
        SystemClock.sleep(1500);
        assertTrue(!OutputFiles.work(app, job.id()).exists());
    }

    @Test public void stoppedServiceResumesFromFinishedChunks() throws Exception {
        CompressionService.chunkSeconds = 3;
        var spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.CUSTOM;
        spec.preset = "medium";
        var job = enqueue("board", spec.build());
        File work = OutputFiles.work(app, job.id());
        long deadline = SystemClock.elapsedRealtime() + 240_000;
        while (!new File(work, "v1.mkv").isFile()) {
            assertTrue("no chunks appeared", SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(200);
        }
        long firstChunk = new File(work, "v0.mkv").lastModified();
        app.stopService(new Intent(app, CompressionService.class));
        var stopped = waitFor(job.id(), QueueStore.State.WAITING, 60_000);
        assertEquals(QueueStore.Note.RESUMED, stopped.note());
        assertEquals("finished chunk is kept", firstChunk, new File(work, "v0.mkv").lastModified());
        SystemClock.sleep(1000);
        CompressionService.start(app);
        var done = finish(job, "resumed");
        assertComplete(done);
        assertTrue(Math.abs(done.output().durationMs() - done.source().durationMs()) < 300);
    }

    @Test public void fastModeKeepsThePictureSizeAndShrinks() throws Exception {
        for (String name : new String[]{"board", "smalltext", "motion720", "portrait", "ac3"}) {
            if (!has(name)) continue;
            var job = finish(enqueue(name, JobSpec.defaults()), "fast-" + name);
            assertComplete(job);
            assertEquals(name, job.source().width(), job.output().width());
            assertEquals(name, job.source().height(), job.output().height());
            assertTrue(name, job.output().bytes() < job.source().bytes());
            assertTrue(name, Math.abs(job.output().durationMs() - job.source().durationMs()) < 700);
        }
    }

    @Test public void fastModeNeverShrinksThePictureToFitTheEncoder() throws Exception {
        if (!has("board4k")) return;
        var job = finish(enqueue("board4k", JobSpec.defaults()), "fast-board4k");
        // An encoder without 4K must make the job fail, not hand back a smaller picture.
        if (job.state() == QueueStore.State.COMPLETE) {
            assertEquals(job.source().width(), job.output().width());
            assertEquals(job.source().height(), job.output().height());
        } else {
            assertEquals(QueueStore.State.FAILED, job.state());
            // Every way of asking was tried, and the reason is kept for the person to report.
            assertTrue(job.detail(), job.detail().contains("H264 plain"));
        }
    }

    @Test public void fastModePauseKeepsFinishedPieces() throws Exception {
        FastExport.pieceSeconds = 3;
        var job = enqueue("board", JobSpec.defaults());
        File first = new File(OutputFiles.work(app, job.id()), "h0.mp4");
        long deadline = SystemClock.elapsedRealtime() + 240_000;
        while (!first.isFile()) {
            assertTrue("no pieces appeared", SystemClock.elapsedRealtime() < deadline);
            assertTrue("ended early " + queue.find(job.id()).state(), queue.find(job.id()).state().pending());
            SystemClock.sleep(100);
        }
        CompressionService.pause(app, true);
        long made = first.lastModified();
        SystemClock.sleep(3000);
        assertTrue(queue.find(job.id()).state().pending());
        CompressionService.pause(app, false);
        if (first.isFile()) assertEquals("finished piece is kept", made, first.lastModified());
        var done = finish(job, "fast-paused");
        assertComplete(done);
        assertTrue(Math.abs(done.output().durationMs() - done.source().durationMs()) < 700);
    }

    @Test public void severeHeatWarnsAndOnlyCriticalHeatStops() throws Exception {
        FastExport.pieceSeconds = 3;
        var spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.CUSTOM;
        spec.preset = "slow";
        var job = enqueue("board", spec.build());
        waitForPhase(job.id(), QueueStore.State.ENCODING, 180_000);
        shell("cmd thermalservice override-status 3");
        SystemClock.sleep(3000);
        // Some images have no thermal service to command.
        org.junit.Assume.assumeTrue(CompressionService.heatStatus() == 3);
        assertTrue("severe heat only warns", CompressionService.holds().isEmpty());
        shell("cmd thermalservice override-status 4");
        SystemClock.sleep(3000);
        assertTrue("critical heat stops", CompressionService.holds()
                .contains(org.lecturecompressor.engine.Control.Hold.HEAT));
        shell("cmd thermalservice override-status 3");
        SystemClock.sleep(2000);
        CompressionService.pause(app, false);
        SystemClock.sleep(3000);
        assertTrue("continuing is respected while still severe", CompressionService.holds().isEmpty());
        shell("cmd thermalservice reset");
        assertComplete(finish(job, "heat"));
    }

    @Test public void screenshots() throws Exception {
        var preferences = UiLocale.preferences(app);
        var lecture = enqueueWithoutStarting("board");
        for (String[] look : new String[][]{{"ar", "light"}, {"en", "dark"}}) {
            preferences.edit().putString("language", look[0]).putString("theme", look[1]).commit();
            scenario.close();
            scenario = ActivityScenario.launch(MainActivity.class);
            SystemClock.sleep(1500);
            shot("home-" + look[0]);
            scenario.onActivity(activity -> activity.edit(lecture));
            waitForText(look[0].equals("ar") ? "عاين عينة قبل الضغط" : "Preview a sample", 240_000);
            SystemClock.sleep(1500);
            shot("setup-" + look[0]);
            click(look[0].equals("ar") ? "عاين عينة قبل الضغط" : "Preview a sample");
            waitForText(look[0].equals("ar") ? "أنشئ عينة من هنا" : "Make a sample here", 30_000);
            SystemClock.sleep(25_000);
            shot("preview-" + look[0]);
            scenario.onActivity(activity -> activity.select(MainActivity.Tab.HISTORY));
            SystemClock.sleep(1500);
            shot("history-" + look[0]);
        }
        preferences.edit().remove("language").remove("theme").commit();
    }

    // Helpers

    private static JobSpec careful() {
        var spec = JobSpec.defaults().edit();
        spec.mode = JobSpec.Mode.SMART;
        return spec.build();
    }

    private static void assertComplete(QueueStore.Job job) {
        assertEquals(job.spec().mode + " " + job.problem(), QueueStore.State.COMPLETE, job.state());
        assertNotNull(job.output());
    }

    private boolean has(String name) throws IOException {
        for (String asset : tests.getAssets().list("")) {
            if (asset.equals(name + ".mp4")) return true;
        }
        return false;
    }

    /** Puts a fixture into MediaStore, as a recorded lecture would be. */
    private Uri fixture(String name) throws IOException {
        ContentResolver resolver = app.getContentResolver();
        var row = new ContentValues();
        row.put(MediaStore.MediaColumns.DISPLAY_NAME, name + "-" + System.nanoTime() + ".mp4");
        row.put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4");
        row.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/LectureTests");
        Uri uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), row);
        assertNotNull(uri);
        try (InputStream in = tests.getAssets().open(name + ".mp4");
             OutputStream out = resolver.openOutputStream(uri)) {
            copy(in, out);
        }
        return uri;
    }

    private QueueStore.Job prepare(String name, JobSpec spec) throws Exception {
        Uri uri = fixture(name);
        var info = probe(uri);
        return QueueStore.Job.create(uri, Engines.source(app, uri, info), spec, null);
    }

    private MediaInfo probe(Uri uri) throws IOException {
        return Engines.probe(app, uri, new org.lecturecompressor.engine.Control());
    }

    private QueueStore.Job enqueueWithoutStarting(String name) throws Exception {
        return prepare(name, JobSpec.defaults());
    }

    private QueueStore.Job enqueue(String name, JobSpec spec) throws Exception {
        var job = prepare(name, spec);
        queue.add(List.of(job));
        CompressionService.start(app);
        return job;
    }

    private QueueStore.Job await(String id, long timeout) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (queue.find(id).state().pending()) {
            assertTrue("timed out in " + queue.find(id).state(), SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(250);
        }
        return queue.find(id);
    }

    private QueueStore.Job waitFor(String id, QueueStore.State state, long timeout) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (queue.find(id).state() != state) {
            assertTrue("timed out in " + queue.find(id).state(), SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(100);
        }
        return queue.find(id);
    }

    private void waitForPhase(String id, QueueStore.State state, long timeout) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        while (!(queue.progress().id().equals(id) && queue.progress().phase() == state)) {
            assertTrue("never reached " + state, SystemClock.elapsedRealtime() < deadline);
            assertTrue("ended early " + queue.find(id).state(), queue.find(id).state().pending());
            SystemClock.sleep(100);
        }
    }

    /** Waits for the end, keeps the output and records what was measured. */
    private QueueStore.Job finish(QueueStore.Job queued, String label) throws Exception {
        long started = SystemClock.elapsedRealtime();
        var peak = new long[1];
        var stop = new AtomicReference<>(false);
        var sampler = new Thread(() -> {
            while (!stop.get()) {
                peak[0] = Math.max(peak[0], encoderMemoryKb());
                SystemClock.sleep(300);
            }
        });
        sampler.start();
        QueueStore.Job job;
        try {
            job = await(queued.id(), 40 * 60_000);
        } finally {
            stop.set(true);
            sampler.join();
        }
        var line = new JSONObject().put("label", label).put("state", job.state()).put("problem", job.problem())
                .put("note", job.note()).put("sourceBytes", job.source().bytes())
                .put("wallMs", SystemClock.elapsedRealtime() - started).put("peakEncoderKb", peak[0])
                .put("sdk", android.os.Build.VERSION.SDK_INT)
                .put("abi", android.os.Build.SUPPORTED_ABIS[0]);
        if (job.plan() != null) line.put("plan", Estimate.toJson(job.plan()));
        if (job.output() != null) {
            var output = job.output();
            line.put("bytes", output.bytes()).put("width", output.width()).put("height", output.height())
                    .put("durationMs", output.durationMs()).put("codec", output.codec())
                    .put("elapsedMs", output.elapsedMs());
            String extension = output.codec().startsWith("audio/") ? ".m4a" : ".mp4";
            try (InputStream in = app.getContentResolver().openInputStream(Uri.parse(output.uri()));
                 OutputStream out = new FileOutputStream(new File(results, label + extension))) {
                copy(in, out);
            }
        }
        Log.i(TAG, line.toString());
        try (var out = new FileOutputStream(new File(results, "results.jsonl"), true)) {
            out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        }
        return job;
    }

    /** Resident memory of the encoder processes started by the app. */
    private static long encoderMemoryKb() {
        long total = 0;
        File[] processes = new File("/proc").listFiles();
        if (processes == null) return 0;
        for (File process : processes) {
            if (!process.getName().matches("[0-9]+")) continue;
            try {
                if (!read(new File(process, "cmdline")).contains("libffmpeg.so")) continue;
                for (String line : read(new File(process, "status")).split("\n")) {
                    if (line.startsWith("VmRSS:")) total += Long.parseLong(line.replaceAll("[^0-9]", ""));
                }
            } catch (IOException | RuntimeException gone) {
                // The process ended while being read.
            }
        }
        return total;
    }

    private static String read(File file) throws IOException {
        try (var in = new FileInputStream(file)) {
            var out = new ByteArrayOutputStream();
            copy(in, out);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /** Sizes and checksums of the audio packets, in order. */
    private List<String> audioPackets(Uri uri) throws IOException {
        var packets = new ArrayList<String>();
        new AndroidFfmpeg(app, uri).lines(List.of("-v", "error", "-nostdin", "-i",
                        org.lecturecompressor.engine.Ffmpeg.SOURCE, "-map", "0:a", "-c", "copy", "-f",
                        "framemd5", "-"), null, line -> {
            if (line.startsWith("#")) return;
            String[] fields = line.split(",");
            if (fields.length >= 6) packets.add(fields[4].trim() + ":" + fields[5].trim());
        });
        assertTrue(packets.size() > 100);
        return packets;
    }

    private void shot(String name) throws IOException {
        UiAutomation automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        Bitmap bitmap = automation.takeScreenshot();
        assertNotNull(bitmap);
        try (var out = new FileOutputStream(new File(results, "screen-" + name + ".png"))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    /** InputStream.transferTo and readAllBytes only exist from Android 13. */
    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
    }

    private static void shell(String command) {
        try (var output = InstrumentationRegistry.getInstrumentation().getUiAutomation()
                .executeShellCommand(command)) {
            copy(new FileInputStream(output.getFileDescriptor()), new ByteArrayOutputStream());
        } catch (IOException error) {
            Log.w(TAG, command, error);
        }
    }

    private static View find(View view, String text) {
        if (view instanceof TextView label && text.contentEquals(label.getText())) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = find(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private void waitForText(String text, long timeout) {
        long deadline = SystemClock.elapsedRealtime() + timeout;
        var found = new AtomicReference<>(false);
        while (true) {
            scenario.onActivity(activity ->
                    found.set(find(activity.getWindow().getDecorView(), text) != null));
            if (found.get()) return;
            assertTrue("never showed " + text, SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(500);
        }
    }

    private void click(String text) {
        scenario.onActivity(activity -> {
            View view = find(activity.getWindow().getDecorView(), text);
            while (view != null && !view.hasOnClickListeners()) view = (View) view.getParent();
            assertNotNull(text, view);
            view.performClick();
        });
    }
}
