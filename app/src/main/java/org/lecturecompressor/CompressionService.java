package org.lecturecompressor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.transformer.ExportException;

import org.lecturecompressor.engine.Analyzer;
import org.lecturecompressor.engine.Control;
import org.lecturecompressor.engine.Encoder;
import org.lecturecompressor.engine.Ffmpeg;
import org.lecturecompressor.engine.MediaInfo;
import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Strategy;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.lecturecompressor.QueueStore.Job;
import static org.lecturecompressor.QueueStore.Note;
import static org.lecturecompressor.QueueStore.Problem;
import static org.lecturecompressor.QueueStore.State;

/**
 * Processes the queue one video at a time in a foreground service. Encoding happens in chunks, so
 * a job stopped by the system, the daily foreground time limit or a reboot continues where it was.
 */
@OptIn(markerClass = UnstableApi.class)
public final class CompressionService extends Service {
    static final String ACTION_CANCEL = "org.lecturecompressor.CANCEL";
    static final String ACTION_PAUSE = "org.lecturecompressor.PAUSE";
    static final String ACTION_RESUME = "org.lecturecompressor.RESUME";
    static final String EXTRA_JOB = "job";
    private static final String CHANNEL = "exports";
    private static final int NOTIFICATION = 37;
    private static final int STOPPED = 38;
    /** Percent of the battery that is always left to the user. */
    static final int BATTERY_STOP = 30;
    private static final int BATTERY_RESUME = 35;
    /** Longest piece encoded in one go; device tests shorten it to exercise resuming. */
    static int chunkSeconds = 120;
    private static final Object RECOVERY_LOCK = new Object();

    /** The running job's controls, visible to the screens in this process. */
    private static volatile Running running;

    private static final class Running {
        final String id;
        final Control control = new Control();
        volatile boolean cancelRequested;
        /** False while the phone's own encoder runs, which cannot be frozen. */
        volatile boolean holdable = true;
        PowerManager.WakeLock wake;
        Running(String id) { this.id = id; }

        /**
         * The processor may sleep while the user or a low battery holds the job. Heat holds keep
         * it awake so that the job notices when the phone has cooled.
         */
        synchronized void syncWake() {
            if (wake == null) return;
            var holds = control.holds();
            boolean idle = holds.contains(Control.Hold.USER) || holds.contains(Control.Hold.BATTERY);
            if (idle && wake.isHeld()) wake.release();
            else if (!idle && !wake.isHeld()) wake.acquire(12 * 60 * 60 * 1000L);
        }

        synchronized void releaseWake() {
            if (wake != null && wake.isHeld()) wake.release();
            wake = null;
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private QueueStore queue;
    private PowerManager power;
    private NotificationManager notifications;
    private PowerManager.OnThermalStatusChangedListener thermal;
    private int lastStart;
    private boolean draining;
    private volatile boolean stopping;

    private static final class ExportProblem extends IOException {
        final Problem problem;
        final State state;
        ExportProblem(Problem problem) {
            this(State.FAILED, problem);
        }
        ExportProblem(State state, Problem problem) {
            super(problem.name());
            this.problem = problem;
            this.state = state;
        }
    }

    static void start(Context context) {
        context.startForegroundService(new Intent(context, CompressionService.class));
    }

    static void cancel(Context context, String id) {
        context.startService(new Intent(context, CompressionService.class)
                .setAction(ACTION_CANCEL).putExtra(EXTRA_JOB, id));
    }

    /** Pausing keeps the encoder alive but frozen; nothing is lost. */
    static void pause(boolean paused) {
        var current = running;
        if (current == null || paused && !current.holdable) return;
        current.control.hold(Control.Hold.USER, paused);
        current.syncWake();
    }

    /** Why the running job is waiting: empty when it is not. */
    static java.util.EnumSet<Control.Hold> holds() {
        var current = running;
        return current == null ? java.util.EnumSet.noneOf(Control.Hold.class) : current.control.holds();
    }

    static boolean busy() { return running != null; }

    /** Puts interrupted jobs back in line and removes leftovers of finished ones. */
    static void recover(Context context, QueueStore queue) throws IOException {
        synchronized (RECOVERY_LOCK) {
            if (running != null) return;
            File[] files = OutputFiles.staging(context).listFiles();
            if (files != null) {
                for (File path : files) {
                    if (!path.delete()) Log.w("LectureExport", "Could not remove staging file");
                }
            }
            for (var job : queue.jobs()) {
                if (job.state() == State.FINALIZING && job.output() != null) {
                    var out = job.output();
                    try {
                        Uri uri = Uri.parse(out.uri());
                        if (out.fingerprint().equals(OutputFiles.fingerprint(context, uri, true))) {
                            OutputFiles.publish(context, job, uri);
                            queue.update(job.id(), old -> old.with(State.COMPLETE, Problem.NONE).withPending("", ""));
                            continue;
                        }
                    } catch (IOException | RuntimeException error) {
                        Log.w("LectureExport", "Could not complete recovered export");
                    }
                }
                boolean deleted = OutputFiles.deleteOwned(context, job.pendingUri(),
                        job.pendingFingerprint(), false);
                if (job.state().active()) {
                    queue.update(job.id(), old -> {
                        var next = old.with(State.WAITING, Problem.NONE).withNote(Note.RESUMED).withOutput(null);
                        return deleted ? next.withPending("", "") : next;
                    });
                } else if (!job.pendingUri().isEmpty() && deleted) {
                    queue.update(job.id(), old -> old.withPending("", ""));
                }
            }
            // Work folders only matter while their job can still run.
            File[] folders = new File(context.getNoBackupFilesDir(), "work").listFiles();
            if (folders != null) {
                for (File folder : folders) {
                    var job = queue.find(folder.getName());
                    if (job == null || !job.state().pending() && job.state() != State.FAILED) {
                        OutputFiles.deleteTree(folder);
                    }
                }
            }
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        queue = ((LectureApplication) getApplication()).queue;
        power = getSystemService(PowerManager.class);
        notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                UiLocale.context(this).getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW));
        thermal = status -> applyThermal(status);
        power.addThermalStatusListener(thermal);
        // While the job waits for a charger the processor may sleep, and the regular check with it.
        registerReceiver(charger, new IntentFilter(Intent.ACTION_POWER_CONNECTED));
    }

    private final BroadcastReceiver charger = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            var current = running;
            if (current == null) return;
            // The battery report may still say "unplugged" at this moment.
            current.control.hold(Control.Hold.BATTERY, false);
            current.syncWake();
            refreshNotification();
        }
    };

    private void applyThermal(int status) {
        var current = running;
        if (current == null || !current.holdable) return;
        if (status >= PowerManager.THERMAL_STATUS_SEVERE) current.control.hold(Control.Hold.HEAT, true);
        else if (status <= PowerManager.THERMAL_STATUS_MODERATE) current.control.hold(Control.Hold.HEAT, false);
    }

    private static Intent battery(Context context) {
        return context.getApplicationContext().registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    static boolean charging(Context context) {
        var status = battery(context);
        return status != null && status.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
    }

    /** Hours of work must not leave the user with an empty phone: without a charger it waits early. */
    private void applyBattery() {
        var current = running;
        if (current == null || !current.holdable) return;
        var status = battery(this);
        if (status == null) return;
        int level = status.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
        boolean plugged = status.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        if (level < 0 || scale <= 0) return;
        double share = (double) level / scale;
        if (plugged || share * 100 >= BATTERY_RESUME) current.control.hold(Control.Hold.BATTERY, false);
        else if (share * 100 <= BATTERY_STOP) current.control.hold(Control.Hold.BATTERY, true);
    }

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            applyBattery();
            applyThermal(power.getCurrentThermalStatus());
            var current = running;
            if (current != null) {
                current.syncWake();
                if (!current.control.holds().isEmpty()) refreshNotification();
            }
            main.postDelayed(this, 15_000);
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStart = startId;
        String action = intent == null ? null : intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            String id = intent.getStringExtra(EXTRA_JOB);
            var current = running;
            if (current != null && current.id.equals(id)) {
                current.cancelRequested = true;
                current.control.cancel();
            } else {
                try {
                    queue.cancelWaiting(id);
                } catch (IOException error) {
                    Log.e("LectureExport", "Could not cancel", error);
                }
            }
            if (!draining) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(action) || ACTION_RESUME.equals(action)) {
            pause(ACTION_PAUSE.equals(action));
            refreshNotification();
            if (!draining) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (stopping) {
            // A started foreground service must show itself before it may stop.
            goForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        // Android 15 has a separate daily allowance for each type: fall back to the second one.
        if (!goForeground(Build.VERSION.SDK_INT >= 35 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                : ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                && !(Build.VERSION.SDK_INT >= 35
                && goForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC))) {
            // Includes the daily time limit: jobs stay queued for later.
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        notifications.cancel(STOPPED);
        if (!draining) {
            draining = true;
            main.post(watch);
            worker.execute(this::drain);
        }
        return START_NOT_STICKY;
    }

    private boolean goForeground(int type) {
        try {
            startForeground(NOTIFICATION, notification(null, null), type);
            return true;
        } catch (IllegalStateException | SecurityException error) {
            Log.e("LectureExport", "Foreground processing unavailable", error);
            return false;
        }
    }

    private void drain() {
        boolean readFailed = false;
        try {
            synchronized (RECOVERY_LOCK) {
                recover(this, queue);
            }
            Job job;
            while (!stopping && (job = queue.firstWaiting()) != null) {
                // A service stopped a moment ago may still be winding its job down.
                while (running != null && !stopping) SystemClock.sleep(200);
                if (power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_CRITICAL) break;
                process(job);
            }
        } catch (IOException error) {
            readFailed = true;
            Log.e("LectureExport", "Queue worker stopped", error);
        } finally {
            boolean failed = readFailed;
            main.post(() -> {
                draining = false;
                if (!failed && !stopping && queue.firstWaiting() != null
                        && power.getCurrentThermalStatus() < PowerManager.THERMAL_STATUS_CRITICAL) {
                    draining = true;
                    worker.execute(this::drain);
                } else {
                    main.removeCallbacks(watch);
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf(lastStart);
                }
            });
        }
    }

    /** Jobs planned by an older version get today's speed, unless finished pieces would be lost. */
    private static Recipe quicker(Recipe recipe, JobSpec spec, File work) {
        return spec.mode == JobSpec.Mode.BOARD && recipe.codec() == Recipe.Codec.H264
                && !new File(work, "v0.frames").isFile() ? recipe.withPreset(Strategy.BOARD_PRESET) : recipe;
    }

    private void process(Job first) throws IOException {
        var current = new Running(first.id());
        synchronized (RECOVERY_LOCK) {
            running = current;
        }
        if (!queue.claim(first.id())) {
            running = null;
            return;
        }
        String id = first.id();
        File staging = new File(OutputFiles.staging(this), id + ".mp4");
        File work = OutputFiles.work(this, id);
        long started = SystemClock.elapsedRealtime();
        Problem stage = Problem.SOURCE;
        State finalState = State.FAILED;
        Problem failure;
        boolean saved = false;
        boolean keepWork = false;
        current.wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LectureCompressor:export");
        current.wake.setReferenceCounted(false);
        try {
            current.syncWake();
            applyThermal(power.getCurrentThermalStatus());
            applyBattery();
            current.control.check();
            report(id, State.PREPARING, -1, -1, 0);

            Job job = queue.find(id);
            if (!job.pendingUri().isEmpty()) {
                // A leftover that cannot be identified stays where it is; a new file gets a new name.
                if (!OutputFiles.deleteOwned(this, job.pendingUri(), job.pendingFingerprint(), false)) {
                    Log.w("LectureExport", "Leaving an unidentified partial file in place");
                }
                job = queue.update(id, old -> old.withPending("", ""));
            }
            stage = Problem.SOURCE;
            Uri input = Uri.parse(job.input());
            long bytes = Engines.size(this, input);
            if (bytes > 0 && job.source().bytes() > 0 && bytes != job.source().bytes()) {
                throw new IOException("Input changed after it was picked");
            }
            var ffmpeg = new AndroidFfmpeg(this, input);
            var info = MediaInfo.probe(ffmpeg, current.control);
            if (!staging.getParentFile().isDirectory() && !staging.getParentFile().mkdirs()) {
                throw new IOException("Staging folder unavailable");
            }
            JobSpec spec = job.spec();
            List<double[]> ranges = spec.ranges(info.durationMs());

            stage = Problem.CODEC;
            var plan = job.plan();
            if (plan == null && spec.mode != JobSpec.Mode.FAST && spec.mode != JobSpec.Mode.AUDIO) {
                queue.update(id, old -> old.with(State.ANALYZING, Problem.NONE));
                report(id, State.ANALYZING, 0, -1, 0);
                var features = Analyzer.analyze(ffmpeg, current.control, info, 10);
                var strategy = new Strategy(ffmpeg, current.control, new File(work, "trials"),
                        Engines.device());
                var made = strategy.plan(info, features, Requests.of(spec, ranges), job.source().bytes(),
                        share -> report(id, State.ANALYZING, (int) (share * 100), -1, 0));
                job = queue.update(id, old -> old.withPlan(made));
                plan = made;
            }
            if (plan != null && plan.notWorth() && !spec.allowLarger && spec.mode != JobSpec.Mode.LOSSLESS) {
                throw new ExportProblem(State.SKIPPED, Problem.NOT_WORTH);
            }

            stage = Problem.SPACE;
            long expected = plan != null ? plan.bytes() : Requests.fastBytes(this, job.source(), spec);
            if (OutputFiles.free(this) < requiredBytes(expected, spec.destination)) {
                throw new ExportProblem(Problem.SPACE);
            }

            stage = Problem.CODEC;
            queue.update(id, old -> old.with(State.ENCODING, Problem.NONE));
            var meter = new Meter(id, work, expected, job.workedMs());
            meter.accept(0);
            String mime = null;
            if (spec.mode == JobSpec.Mode.FAST) {
                hardware(job, info, ranges, staging, current, meter);
                mime = null;
            } else {
                if (spec.mode == JobSpec.Mode.AUDIO) {
                    int kbps = info.audioCopyable() && spec.audioKbps == 0 ? 0
                            : spec.audioKbps > 0 ? spec.audioKbps : 192;
                    new Encoder(ffmpeg, current.control, work, info)
                            .run(new Encoder.Job(ranges, null, true, kbps, chunkSeconds), staging, meter::accept);
                } else {
                    var recipe = quicker(plan.recipe(), spec, work);
                    if (!recipe.equals(plan.recipe())) {
                        // Kept with the job, so that a resumed job recognises its finished pieces.
                        var quick = plan.withRecipe(recipe);
                        job = queue.update(id, old -> old.withPlan(quick));
                        plan = quick;
                    }
                    keepOnly(work, recipe, ranges);
                    try {
                        new Encoder(ffmpeg, current.control, work, info).run(new Encoder.Job(ranges, recipe,
                                        plan.audio() != Strategy.Audio.NONE, plan.audioKbps(), chunkSeconds),
                                staging, meter::accept);
                    } catch (Ffmpeg.Failure crash) {
                        // The software encoder died (not a full disk): fall back to the phone's own
                        // encoder rather than losing the job. Lossless has no such fallback.
                        if (OutputFiles.free(this) < OutputFiles.RESERVE || recipe.lossless()
                                || recipe.tenBit()) throw crash;
                        Log.w("LectureExport", "Software encoder failed, using the hardware encoder: "
                                + crash.getMessage());
                        job = queue.update(id, old -> old.withNote(Note.HARDWARE_FALLBACK));
                        if (staging.exists() && !staging.delete()) throw new IOException("Could not replace output");
                        hardware(job, info, ranges, staging, current, meter);
                    }
                }
            }
            current.control.check();

            stage = Problem.OUTPUT;
            var verified = inspect(staging, spec.mode == JobSpec.Mode.AUDIO);
            long size = staging.length();
            long sourceShare = job.source().bytes() > 0 ? Math.round(job.source().bytes()
                    * ranges.stream().mapToDouble(r -> r[1] - r[0]).sum() / (info.durationMs() / 1000.0)) : 0;
            if (spec.mode != JobSpec.Mode.AUDIO && spec.mode != JobSpec.Mode.LOSSLESS && sourceShare > 0
                    && size >= sourceShare && !spec.allowLarger) {
                throw new ExportProblem(State.SKIPPED, Problem.LARGER);
            }
            if (OutputFiles.sameVolume(spec.destination)
                    && OutputFiles.free(this) < size + OutputFiles.RESERVE) throw new ExportProblem(Problem.SPACE);

            stage = Problem.SAVE;
            job = queue.update(id, old -> old.with(State.SAVING, Problem.NONE));
            report(id, State.SAVING, 0, -1, size);
            Uri destination = OutputFiles.create(this, job);
            String pending = destination.toString();
            // A MediaStore row can exist before its backing file is opened for writing.
            String fingerprint = spec.destination.isEmpty() ? ""
                    : OutputFiles.fingerprint(this, destination, false);
            job = queue.update(id, old -> old.withPending(pending, fingerprint));
            OutputFiles.copy(this, staging, destination, current.control::check,
                    percent -> report(id, State.SAVING, percent, -1, size));
            var output = new QueueStore.Output(pending, OutputFiles.displayName(this, destination,
                    OutputFiles.name(job)), size, verified.width, verified.height, verified.durationMs,
                    verified.mime, job.workedMs() + SystemClock.elapsedRealtime() - started,
                    OutputFiles.fingerprint(this, destination, true));
            job = queue.update(id, old -> old.with(State.FINALIZING, Problem.NONE).withOutput(output));
            OutputFiles.publish(this, job, destination);
            queue.update(id, old -> old.with(State.COMPLETE, Problem.NONE).withPending("", ""));
            saved = true;
        } catch (ExportProblem known) {
            failure = known.problem;
            finalState = known.state;
            end(current, id, finalState, failure);
        } catch (Strategy.Unsupported unsupported) {
            failure = switch (unsupported.reason) {
                case "hdr" -> Problem.HDR;
                case "target" -> Problem.TARGET;
                default -> Problem.CODEC;
            };
            end(current, id, State.FAILED, failure);
        } catch (Control.Cancelled cancelled) {
            if (current.cancelRequested) {
                end(current, id, State.CANCELLED, Problem.NONE);
            } else {
                // The system is stopping the service: leave the job in line with its chunks.
                keepWork = true;
                queue.update(id, old -> old.with(State.WAITING, Problem.NONE).withNote(Note.RESUMED)
                        .withWorked(old.workedMs() + SystemClock.elapsedRealtime() - started));
            }
        } catch (IOException | ExportException | RuntimeException error) {
            failure = OutputFiles.free(this) < OutputFiles.RESERVE ? Problem.SPACE : stage;
            Log.w("LectureExport", "Export failed at " + stage + ": " + error.getClass().getSimpleName()
                    + (error instanceof Ffmpeg.Failure f ? " " + f.exitCode + " " + f.log : ""), error);
            // Keep finished chunks so that "retry" does not start over.
            keepWork = failure == Problem.SPACE || failure == Problem.SAVE || failure == Problem.CODEC;
            end(current, id, current.cancelRequested ? State.CANCELLED : State.FAILED,
                    current.cancelRequested ? Problem.NONE : failure);
        } finally {
            current.releaseWake();
            if (staging.exists() && !staging.delete()) Log.w("LectureExport", "Could not delete staged export");
            if (!keepWork || saved) OutputFiles.deleteTree(work);
            synchronized (RECOVERY_LOCK) {
                if (running == current) {
                    queue.clearProgress();
                    running = null;
                }
            }
        }
    }

    /** Records an unsuccessful end and removes the partly written destination file. */
    private void end(Running current, String id, State state, Problem problem) {
        var job = queue.find(id);
        if (job == null) return;
        // Free the space the failed attempt took before saving the queue needs some of it.
        File staged = new File(OutputFiles.staging(this), id + ".mp4");
        if (staged.exists() && !staged.delete()) Log.w("LectureExport", "Could not delete staged export");
        File[] partial = OutputFiles.work(this, id).listFiles((folder, name) -> name.endsWith(".part"));
        if (partial != null) {
            for (File file : partial) OutputFiles.deleteTree(file);
        }
        OutputFiles.deleteTree(new File(OutputFiles.work(this, id), "trials"));
        boolean removed = OutputFiles.deleteOwned(this, job.pendingUri(), job.pendingFingerprint(), false);
        queue.updateOrKeep(id, old -> {
            var next = old.with(state, problem).withOutput(null);
            return removed ? next.withPending("", "") : next;
        });
    }

    /** Chunks made with other settings or ranges cannot be joined with new ones. */
    private static void keepOnly(File work, Recipe recipe, List<double[]> ranges) throws IOException {
        var key = new StringBuilder(recipe.toString());
        for (var range : ranges) key.append(';').append(range[0]).append('-').append(range[1]);
        File marker = new File(work, "settings");
        String previous = "";
        if (marker.isFile()) {
            previous = new String(Files.readAllBytes(marker.toPath()), StandardCharsets.UTF_8);
        }
        if (!previous.equals(key.toString())) {
            OutputFiles.deleteTree(work);
            if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Work folder unavailable");
            try (var out = new FileOutputStream(marker)) {
                out.write(key.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
        }
    }

    private void hardware(Job job, MediaInfo info, List<double[]> ranges, File staging, Running current,
                          Meter meter) throws IOException, ExportException {
        var request = Requests.hardware(this, job, info, ranges);
        current.holdable = false;
        for (var hold : Control.Hold.values()) current.control.hold(hold, false);
        current.syncWake();
        try {
            HardwareExport.run(this, request, staging, current.control, percent -> meter.accept(percent / 100.0));
        } catch (ExportException error) {
            boolean encoder = error.errorCode >= 4001 && error.errorCode <= 4003;
            if (!encoder || request.videoMime().equals("video/avc") || request.keepHdr()) throw error;
            if (staging.exists() && !staging.delete()) throw new IOException("Could not replace output");
            var h264 = new HardwareExport.Request(request.input(), "video/avc", request.width(),
                    request.height(), request.sourceWidth(), request.sourceHeight(), request.videoBps(),
                    request.audio(), request.audioKbps(), request.video(), request.hdr(), false, request.durationMs(),
                    request.ranges());
            HardwareExport.run(this, h264, staging, current.control, percent -> meter.accept(percent / 100.0));
        }
    }

    private record Verified(int width, int height, long durationMs, String mime) {}

    /** Reads the staged file back with Android's own parser, as players on this phone will. */
    private static Verified inspect(File file, boolean audioOnly) throws IOException {
        if (file.length() == 0) throw new IOException("No output");
        var extractor = new MediaExtractor();
        try (var metadata = new MediaMetadataRetriever()) {
            extractor.setDataSource(file.getAbsolutePath());
            String mime = null;
            int width = 0;
            int height = 0;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat format = extractor.getTrackFormat(i);
                String type = format.getString(MediaFormat.KEY_MIME);
                if (type != null && type.startsWith(audioOnly ? "audio/" : "video/")) {
                    mime = type;
                    if (!audioOnly) {
                        width = format.getInteger(MediaFormat.KEY_WIDTH, 0);
                        height = format.getInteger(MediaFormat.KEY_HEIGHT, 0);
                    }
                }
            }
            if (mime == null) throw new IOException("Output has no " + (audioOnly ? "sound" : "picture"));
            metadata.setDataSource(file.getAbsolutePath());
            String rotation = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            if ("90".equals(rotation) || "270".equals(rotation)) {
                int swap = width;
                width = height;
                height = swap;
            }
            String duration = metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long ms = duration == null ? 0 : Long.parseLong(duration);
            if (ms <= 0) throw new IOException("Output has no duration");
            return new Verified(width, height, ms, mime);
        } catch (RuntimeException error) {
            throw new IOException("Export could not be read", error);
        } finally {
            extractor.release();
        }
    }

    /** Turns encoder progress into percent, time left and size written. */
    private final class Meter {
        private final String id;
        private final File work;
        private final long expected;
        private long started = -1;
        private double from;
        private long last;

        Meter(String id, File work, long expected, long workedMs) {
            this.id = id;
            this.work = work;
            this.expected = expected;
        }

        synchronized void accept(double share) {
            long now = SystemClock.elapsedRealtime();
            var holds = holds();
            if (!holds.isEmpty()) started = -1;
            if (share < 1 && now - last < 800) return;
            last = now;
            if (started < 0) {
                started = now;
                from = share;
            }
            long remaining = share - from > 0.02 && now - started > 4000
                    ? Math.round((now - started) * (1 - share) / (share - from)) : -1;
            long written = 0;
            File[] files = work.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (file.getName().startsWith("v")) written += file.length();
                }
            }
            report(id, State.ENCODING, (int) Math.min(100, share * 100), remaining,
                    written > 0 ? written : expected > 0 ? Math.round(expected * share) : 0);
        }
    }

    private void report(String id, State phase, int percent, long remaining, long bytes) {
        queue.progress(new QueueStore.Progress(id, phase, percent, remaining, bytes));
        refreshNotification();
    }

    private void refreshNotification() {
        var progress = queue.progress();
        var job = queue.find(progress.id());
        if (job == null || stopping) return;
        try {
            notifications.notify(NOTIFICATION, notification(job, progress));
        } catch (RuntimeException failure) {
            Log.w("LectureExport", "Progress notification unavailable");
        }
    }

    private Notification notification(Job job, QueueStore.Progress progress) {
        Context local = UiLocale.context(this);
        var open = new Intent(this, MainActivity.class).putExtra("open_queue", true)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        var holds = holds();
        String text = local.getString(UiLocale.state(progress == null ? State.PREPARING : progress.phase()));
        if (!holds.isEmpty()) text = local.getString(UiLocale.hold(holds));
        if (progress != null && progress.percent() >= 0) text += " · " + UiLocale.percent(local, progress.percent());
        if (progress != null && progress.remainingMs() >= 0 && holds.isEmpty()) {
            text += " · " + local.getString(R.string.eta, UiLocale.duration(progress.remainingMs()));
        }
        if (progress != null && progress.bytes() > 0) text += " · " + UiLocale.bytes(local, progress.bytes());
        var builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(local.getText(R.string.app_name))
                .setContentText(text)
                .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE
                        | PendingIntent.FLAG_UPDATE_CURRENT))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_PROGRESS).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(100, progress == null ? 0 : Math.max(0, progress.percent()),
                        progress == null || progress.percent() < 0);
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (job != null) {
            boolean paused = holds.contains(Control.Hold.USER);
            // The phone's own encoder cannot be frozen, so the fast method offers no pause.
            if (job.spec().mode != JobSpec.Mode.FAST && job.note() != Note.HARDWARE_FALLBACK) {
                builder.addAction(action(local.getText(paused ? R.string.resume : R.string.pause),
                        paused ? ACTION_RESUME : ACTION_PAUSE, job.id(), 2));
            }
            builder.addAction(action(local.getText(R.string.cancel), ACTION_CANCEL, job.id(), 1));
        }
        return builder.build();
    }

    private Notification.Action action(CharSequence title, String action, String id, int request) {
        return new Notification.Action.Builder(null, title, PendingIntent.getService(this, request,
                new Intent(this, CompressionService.class).setAction(action)
                        .setData(Uri.parse("lecture://job/" + id)).putExtra(EXTRA_JOB, id),
                PendingIntent.FLAG_IMMUTABLE)).build();
    }

    static long requiredBytes(long estimate, String destination) {
        // Chunks and the joined file coexist, plus the copy at the destination on the same volume.
        double copies = OutputFiles.sameVolume(destination) ? 3.3 : 2.2;
        return Math.max(OutputFiles.RESERVE * 2, Math.round(estimate * copies) + OutputFiles.RESERVE);
    }

    /** Android 15 limits media processing to six hours a day; finished chunks are kept. */
    @Override public void onTimeout(int startId, int fgsType) {
        stopping = true;
        var current = running;
        if (current != null) current.control.cancel();
        stopForeground(STOP_FOREGROUND_REMOVE);
        tellStopped();
        stopSelf();
    }

    /** Otherwise the user would find an unfinished queue in the morning without knowing why. */
    private void tellStopped() {
        Context local = UiLocale.context(this);
        var open = new Intent(this, MainActivity.class).putExtra("open_queue", true)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        String text = local.getString(R.string.time_limit);
        try {
            notifications.notify(STOPPED, new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_notification).setContentTitle(local.getText(R.string.app_name))
                    .setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(PendingIntent.getActivity(this, 3, open, PendingIntent.FLAG_IMMUTABLE
                            | PendingIntent.FLAG_UPDATE_CURRENT))
                    .setAutoCancel(true).build());
        } catch (RuntimeException failure) {
            Log.w("LectureExport", "Stop notification unavailable");
        }
    }

    @Override public void onDestroy() {
        stopping = true;
        unregisterReceiver(charger);
        main.removeCallbacks(watch);
        power.removeThermalStatusListener(thermal);
        var current = running;
        if (current != null) current.control.cancel();
        worker.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
