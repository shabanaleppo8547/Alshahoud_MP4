package org.lecturecompressor;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.SystemClock;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
@OptIn(markerClass = UnstableApi.class)
public final class ExportDeviceTest {
    private static final Planner.Options SHORT_LECTURE = new Planner.Options(
            Planner.Level.BALANCED, Planner.Mode.VIDEO, Planner.Codec.H264, Planner.Speed.FAST,
            480, 15, 320, 64, 100, 0, 0, 2000, 0, 0, "", "");
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();

    @Test public void homeOpensInArabicLightAndEnglishDark() {
        var preferences = UiLocale.preferences(app);
        String oldLanguage = preferences.getString("language", "ar");
        String oldTheme = preferences.getString("theme", "system");
        try {
            assertTrue(preferences.edit().putString("language", "ar").putString("theme", "light").commit());
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                scenario.onActivity(activity -> {
                    assertTrue(UiLocale.arabic(activity));
                    assertFalse(activity.style.dark);
                    assertTrue(containsText(activity.getWindow().getDecorView(), "ضغط فيديو المحاضرة"));
                });
            }
            assertTrue(preferences.edit().putString("language", "en").putString("theme", "dark").commit());
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                scenario.onActivity(activity -> {
                    assertFalse(UiLocale.arabic(activity));
                    assertTrue(activity.style.dark);
                    assertTrue(containsText(activity.getWindow().getDecorView(), "Compress a lecture video"));
                });
            }
        } finally {
            preferences.edit().putString("language", oldLanguage).putString("theme", oldTheme).commit();
        }
    }

    private static boolean containsText(android.view.View view, String expected) {
        if (view instanceof android.widget.TextView text && expected.contentEquals(text.getText())) return true;
        if (view instanceof android.view.ViewGroup parent) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                if (containsText(parent.getChildAt(i), expected)) return true;
            }
        }
        return false;
    }

    @Test public void compressesAndDecodesAShortLecture() throws Exception {
        File file = fixture("board-1080p-avc.mp4");
        var source = VideoInspector.inspect(app, Uri.fromFile(file), false);
        var plan = Planner.plan(source, SHORT_LECTURE, false);
        try (var engine = new MediaEngine(app)) {
            File output = export(engine, file, source, SHORT_LECTURE, plan, "short-lecture");
            assertTrue(output.length() < source.bytes());
            var verified = MediaEngine.verify(output, plan);
            assertEquals(Planner.AVC, verified.mime());
            assertTrue(verified.height() <= 480);
            assertEquals(15, VideoInspector.inspect(app, Uri.fromFile(output), false).fps(), 1f);
        }
    }

    @Test public void fivePresetExportsHavePlayableTracks() throws Exception {
        File file = fixture("board-1080p-presets.mp4");
        Planner.Source source = VideoInspector.inspect(app, Uri.fromFile(file), true);
        assertEquals(1920, source.width());
        assertEquals(1080, source.height());
        try (var engine = new MediaEngine(app)) {
            for (Planner.Level level : Planner.Level.values()) {
                var options = Planner.Options.defaults().withLevel(level);
                var plan = Planner.plan(source, options, VideoInspector.hasHardwareHevc());
                var out = export(engine, file, source, options, plan, level.name());
                assertTrue(level + " should shrink the fixture", out.length() < source.bytes());
            }
        }
    }

    @Test public void rotationVfrAudioTrimAndGeotag() throws Exception {
        try (var engine = new MediaEngine(app)) {
            File portrait = fixture("board-portrait-rotation.mp4");
            var rotated = VideoInspector.inspect(app, Uri.fromFile(portrait), false);
            assertTrue("Source rotation interpreted", rotated.height() > rotated.width());
            var video = Planner.Options.defaults().withLevel(Planner.Level.STRONG);
            var plan = Planner.plan(rotated, video, false);
            File result = export(engine, portrait, rotated, video, plan, "portrait");
            var portraitVerified = MediaEngine.verify(result, plan);
            assertTrue(portraitVerified.height() > portraitVerified.width());

            File vfr = fixture("board-720p-vfr.mp4");
            var variable = VideoInspector.inspect(app, Uri.fromFile(vfr), false);
            assertTrue(variable.variableFps());
            var vfrPlan = Planner.plan(variable, Planner.Options.defaults(), false);
            assertEquals(vfrPlan.inputFps(), vfrPlan.fps(), .01f);
            export(engine, vfr, variable, Planner.Options.defaults(), vfrPlan, "vfr");

            File shortAudio = fixture("board-short-audio.mp4");
            var source = VideoInspector.inspect(app, Uri.fromFile(shortAudio), false);
            var sound = Planner.Options.defaults().withMode(Planner.Mode.AUDIO);
            var audioPlan = Planner.plan(source, sound, false);
            var audio = export(engine, shortAudio, source, sound, audioPlan, "voice");
            assertTrue(MediaEngine.verify(audio, audioPlan).durationMs() < 2500);

            File geotag = fixture("board-geotag.mov");
            var tagged = VideoInspector.inspect(app, Uri.fromFile(geotag), false);
            assertNotNull(metadata(geotag, MediaMetadataRetriever.METADATA_KEY_LOCATION));
            var compact = Planner.Options.defaults();
            var tagPlan = Planner.plan(tagged, compact, false);
            assertTrue(tagPlan.passVideo());
            var clean = export(engine, geotag, tagged, compact, tagPlan, "location-clean");
            assertNull(metadata(clean, MediaMetadataRetriever.METADATA_KEY_LOCATION));

            File board = fixture("board-1080p-avc.mp4");
            var tall = VideoInspector.inspect(app, Uri.fromFile(board), false);
            var trim = new Planner.Options(Planner.Level.BALANCED, Planner.Mode.SILENT,
                    Planner.Codec.H264, Planner.Speed.STANDARD, 720, 15, 0, 0, 100, 0, 1250, 6100, 0, 0, "", "");
            var trimmed = Planner.plan(tall, trim, false);
            var silent = export(engine, board, tall, trim, trimmed, "trim-muted");
            assertNull(metadata(silent, MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO));
        }
    }

    @Test public void inspectsLongLargeAndHighResolutionSources() throws Exception {
        var sixtyMinutes = fixture("lecture-one-hour.mp4");
        var longSource = VideoInspector.inspect(app, Uri.fromFile(sixtyMinutes), false);
        assertTrue(longSource.durationMs() >= 3_599_000);
        assertEquals(1.0, longSource.fps(), .05);

        var ultra = VideoInspector.inspect(app, Uri.fromFile(fixture("board-4k-avc.mp4")), false);
        assertEquals(3840, ultra.width());
        assertEquals(2160, ultra.height());

        File hevc = fixture("board-720p-hevc.mp4");
        var source = VideoInspector.inspect(app, Uri.fromFile(hevc), false);
        assertEquals(Planner.HEVC, source.videoMime());
        assertEquals(1280, source.width());

        File board = fixture("board-1080p-avc.mp4");
        File large = new File(app.getCacheDir(), "board-with-large-free-box.mp4");
        try (var output = new java.io.RandomAccessFile(large, "rw");
             var original = new java.io.FileInputStream(board)) {
            output.setLength(0);
            byte[] chunk = new byte[64 * 1024];
            int count;
            while ((count = original.read(chunk)) >= 0) output.write(chunk, 0, count);
            long remaining = 2_200_000_000L - output.getFilePointer();
            output.writeInt(1);
            output.writeInt(0x66726565);
            output.writeLong(remaining);
            output.setLength(2_200_000_000L);
        }
        try {
            var largeSource = VideoInspector.inspect(app, Uri.fromFile(large), false);
            assertEquals(2_200_000_000L, largeSource.bytes());
            assertEquals(1920, largeSource.width());
        } finally {
            large.delete();
        }
    }

    @Test public void removesAnInteriorRange() throws Exception {
        File file = fixture("board-1080p-avc.mp4");
        var source = VideoInspector.inspect(app, Uri.fromFile(file), false);
        var options = new Planner.Options(Planner.Level.STRONG, Planner.Mode.VIDEO,
                Planner.Codec.H264, Planner.Speed.STANDARD, 480, 15, 0, 0, 100, 0,
                0, 0, 2000, 4000, "", "");
        var plan = Planner.plan(source, options, false);
        assertEquals(source.durationMs() - 2000, plan.durationMs());
        try (var engine = new MediaEngine(app)) {
            export(engine, file, source, options, plan, "middle-cut");
        }
    }

    @Test public void queueExportsLocalFilesAndAllowsCancellation() throws Exception {
        File input = fixture("board-1080p-avc.mp4");
        File otherInput = fixture("board-1080p-presets.mp4");
        var source = VideoInspector.inspect(app, Uri.fromFile(input), false);
        var otherSource = VideoInspector.inspect(app, Uri.fromFile(otherInput), false);
        var first = QueueStore.Job.newJob(Uri.fromFile(input), source, SHORT_LECTURE, false);
        var secondOptions = SHORT_LECTURE.withLevel(Planner.Level.STRONG).withTrim(0, 900);
        var second = QueueStore.Job.newJob(Uri.fromFile(otherInput), otherSource, secondOptions, false);
        var skipped = QueueStore.Job.newJob(Uri.fromFile(input), source, SHORT_LECTURE, false);
        var queued = ((LectureApplication) app).queue;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            queued.add(List.of(first, second, skipped));
            scenario.onActivity(CompressionService::start);
            long end = SystemClock.elapsedRealtime() + 9000;
            while (queued.find(first.id()).state() == QueueStore.State.WAITING
                    && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100);
            try {
                assertTrue(queued.cancelWaiting(skipped.id()));
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                for (var job : List.of(first, second)) {
                    var finished = await(queued, job.id());
                    assertEquals(finished.problem().name(), QueueStore.State.COMPLETE, finished.state());
                    assertNotNull(finished.output());
                    var uri = Uri.parse(finished.output().uri());
                    try (var file = app.getContentResolver().openFileDescriptor(uri, "r")) {
                        assertNotNull(file);
                        assertEquals(finished.output().bytes(), file.getStatSize());
                    }
                }
                assertNotEquals(queued.find(first.id()).output().uri(), queued.find(second.id()).output().uri());
                assertEquals(QueueStore.State.CANCELLED, queued.find(skipped.id()).state());
            } finally {
                for (var job : List.of(first, second, skipped)) {
                    var result = queued.find(job.id());
                    if (result.output() != null) OutputFiles.delete(app, result.output().uri());
                    queued.forget(job.id());
                }
            }
        }
    }

    @Test public void writesAndPublishesAnOwnedMediaStoreFile() throws Exception {
        File input = fixture("board-720p-vfr.mp4");
        var source = VideoInspector.inspect(app, Uri.fromFile(input), false);
        var job = QueueStore.Job.newJob(Uri.fromFile(input), source, Planner.Options.defaults(), true);
        Uri destination = OutputFiles.create(app, job);
        try {
            OutputFiles.copy(app, input, destination, () -> {}, progress -> {});
            assertFalse(OutputFiles.fingerprint(app, destination, true).isEmpty());
            try (var file = app.getContentResolver().openFileDescriptor(destination, "r")) {
                assertNotNull(file);
                assertEquals(input.length(), file.getStatSize());
            }
            OutputFiles.publish(app, job, destination);
            try (var result = app.getContentResolver().query(destination,
                    new String[]{android.provider.MediaStore.MediaColumns.IS_PENDING}, null, null, null)) {
                assertNotNull(result);
                assertTrue(result.moveToFirst());
                assertEquals(0, result.getInt(0));
            }
        } finally {
            assertTrue(OutputFiles.delete(app, destination.toString()));
        }
    }

    @Test public void cancelsAnActiveExportAndCleansUp() throws Exception {
        File input = fixture("board-1080p-avc.mp4");
        var source = VideoInspector.inspect(app, Uri.fromFile(input), false);
        var job = QueueStore.Job.newJob(Uri.fromFile(input), source, Planner.Options.defaults(), false);
        var queued = ((LectureApplication) app).queue;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            queued.add(List.of(job));
            scenario.onActivity(CompressionService::start);
            try {
                long deadline = SystemClock.elapsedRealtime() + 30_000;
                var state = queued.find(job.id()).state();
                while ((state == QueueStore.State.WAITING || state == QueueStore.State.PREPARING)
                        && SystemClock.elapsedRealtime() < deadline) {
                    SystemClock.sleep(60);
                    state = queued.find(job.id()).state();
                }
                assertEquals(QueueStore.State.ENCODING, state);
                scenario.onActivity(activity -> CompressionService.cancel(activity, job.id()));
                var stopped = await(queued, job.id());
                assertEquals(QueueStore.State.CANCELLED, stopped.state());
                assertNull(stopped.output());
                assertFalse(new File(OutputFiles.staging(app), job.id() + ".mp4").exists());
            } finally {
                queued.forget(job.id());
            }
        }
    }

    @Test public void rejectsBrokenInput() throws Exception {
        var bad = new File(app.getCacheDir(), "corrupt-input.mp4");
        try (var stream = new FileOutputStream(bad)) { stream.write(new byte[1024]); }
        assertThrows(Exception.class, () -> VideoInspector.inspect(app, Uri.fromFile(bad), false));
    }

    private QueueStore.Job await(QueueStore queue, String id) {
        long end = SystemClock.elapsedRealtime() + 110_000;
        QueueStore.Job job = queue.find(id);
        while (job.state().pending() && SystemClock.elapsedRealtime() < end) {
            SystemClock.sleep(250);
            job = queue.find(id);
        }
        return job;
    }

    private File export(MediaEngine engine, File file, Planner.Source source, Planner.Options options,
                        Planner.Plan plan, String name) throws Exception {
        var folder = new File(app.getNoBackupFilesDir(), "qa-exports");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Cannot create QA folder");
        var out = new File(folder, name + (plan.video() ? ".mp4" : ".m4a"));
        if (out.exists() && !out.delete()) throw new IOException("Cannot clear old QA export");
        long started = SystemClock.elapsedRealtime();
        var job = QueueStore.Job.newJob(Uri.fromFile(file), source, options, false);
        var export = engine.export(job, plan, out, false, plan.videoMime(), () -> {
            if (SystemClock.elapsedRealtime() - started > 150_000) throw new IOException("Test export timed out");
        }, percent -> {});
        var verified = MediaEngine.verify(out, plan);
        android.util.Log.i("LectureTest", name + "," + out.length() + ","
                + (SystemClock.elapsedRealtime() - started) + "," + verified.width() + ","
                + verified.height() + "," + verified.mime() + "," + export.videoEncoderName);
        if (plan.video()) {
            try (var video = new MediaMetadataRetriever()) {
                video.setDataSource(out.getAbsolutePath());
                var frame = video.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST, 96, 54);
                assertNotNull("A frame can actually be decoded", frame);
                frame.recycle();
            }
        }
        return out;
    }

    private String metadata(File input, int key) throws IOException {
        try (var info = new MediaMetadataRetriever()) {
            info.setDataSource(input.getAbsolutePath());
            return info.extractMetadata(key);
        }
    }

    private File fixture(String name) throws IOException {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        File path = new File(app.getCacheDir(), name);
        if (path.length() > 0) return path;
        try (var input = instrumentation.getContext().getAssets().open(name);
             var output = new FileOutputStream(path)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        }
        return path;
    }
}
