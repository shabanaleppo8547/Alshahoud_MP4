package org.lecturecompressor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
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

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Executors;

import static org.lecturecompressor.QueueStore.Problem;
import static org.lecturecompressor.QueueStore.State;

@OptIn(markerClass = UnstableApi.class)
public final class CompressionService extends Service {
    static final String ACTION_CANCEL = "org.lecturecompressor.CANCEL";
    static final String EXTRA_JOB = "job";
    private static final String CHANNEL = "exports";
    private static final int NOTIFICATION = 37;
    private static final Object RECOVERY_LOCK = new Object();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private QueueStore queue;
    private PowerManager power;
    private NotificationManager notifications;
    private int lastStart;
    private boolean running;
    private volatile boolean stopping;
    private volatile Ticket ticket;

    private static final class Ticket {
        final String id;
        private final AtomicInteger state = new AtomicInteger();
        Ticket(String id) { this.id = id; }
        void cancel() { state.compareAndSet(0, 1); }
        boolean cancelled() { return state.get() == 1; }
        boolean commit() { return state.compareAndSet(0, 2); }
    }

    private static final class ExportProblem extends IOException {
        final Problem problem;
        ExportProblem(Problem problem) {
            super(problem.name());
            this.problem = problem;
        }
    }

    static void start(Context context) {
        context.startForegroundService(new Intent(context, CompressionService.class));
    }

    static void cancel(Context context, String id) {
        context.startService(new Intent(context, CompressionService.class)
                .setAction(ACTION_CANCEL).putExtra(EXTRA_JOB, id));
    }

    static void recover(Context context, QueueStore queue) throws IOException {
        synchronized (RECOVERY_LOCK) {
            File[] files = OutputFiles.staging(context).listFiles();
            if (files != null) {
                for (File path : files) {
                    if (path.getName().endsWith(".mp4") && !path.delete()) {
                        Log.w("LectureExport", "Could not remove staging file");
                    }
                }
            }
            for (var job : queue.jobs()) {
                if (job.state() == State.FINALIZING && job.output() != null) {
                    var out = job.output();
                    try {
                        Uri uri = Uri.parse(out.uri());
                        if (out.fingerprint().equals(OutputFiles.fingerprint(context, uri, true))) {
                            OutputFiles.publish(context, job, uri);
                            queue.change(job.id(), State.COMPLETE, Problem.NONE, "", out);
                            continue;
                        }
                    } catch (IOException | RuntimeException error) {
                        Log.w("LectureExport", "Could not complete recovered export");
                    }
                }
                boolean deleted = OutputFiles.deleteOwned(context, job.pendingUri(),
                        job.pendingFingerprint(), false);
                if (job.state().active() || !job.pendingUri().isEmpty() && deleted) {
                    queue.change(job.id(), job.state().active() ? State.FAILED : job.state(),
                            job.state().active() ? Problem.INTERRUPTED : job.problem(),
                            deleted ? "" : job.pendingUri(), job.output());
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
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStart = startId;
        if (intent != null && ACTION_CANCEL.equals(intent.getAction())) {
            String id = intent.getStringExtra(EXTRA_JOB);
            Ticket current = ticket;
            if (current != null && current.id.equals(id)) current.cancel();
            if (!running) stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (stopping) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIFICATION, notification(null, State.PREPARING, -1, -1),
                    Build.VERSION.SDK_INT >= 35 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
                            : ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } catch (IllegalStateException | SecurityException error) {
            Log.e("LectureExport", "Foreground processing unavailable", error);
            var waiting = queue.firstWaiting();
            if (waiting != null) {
                try {
                    queue.change(waiting.id(), State.FAILED, Problem.SYSTEM, waiting.pendingUri(), null);
                } catch (IOException storeError) {
                    Log.e("LectureExport", "Could not save foreground failure", storeError);
                }
            }
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            worker.execute(this::drain);
        }
        return START_NOT_STICKY;
    }

    private void drain() {
        boolean readFailed = false;
        try {
            synchronized (RECOVERY_LOCK) {
                if (stopping) return;
                recover(this, queue);
                QueueStore.Job job;
                while (!stopping && (job = queue.firstWaiting()) != null) {
                    if (power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_CRITICAL) break;
                    export(job);
                }
            }
        } catch (IOException error) {
            readFailed = true;
            Log.e("LectureExport", "Queue worker stopped", error);
        } finally {
            boolean failed = readFailed;
            main.post(() -> {
                running = false;
                if (!failed && !stopping && queue.firstWaiting() != null
                        && power.getCurrentThermalStatus() < PowerManager.THERMAL_STATUS_CRITICAL) {
                    running = true;
                    worker.execute(this::drain);
                } else {
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf(lastStart);
                }
            });
        }
    }

    private void export(QueueStore.Job job) throws IOException {
        var current = new Ticket(job.id());
        ticket = current;
        if (!queue.claim(job.id())) {
            ticket = null;
            return;
        }
        File staging = new File(OutputFiles.staging(this), job.id() + ".mp4");
        String pending = job.pendingUri();
        String pendingFingerprint = job.pendingFingerprint();
        boolean saved = false;
        Problem stageError = Problem.SOURCE;
        State finalState = State.FAILED;
        Problem failure = Problem.SOURCE;
        long started = SystemClock.elapsedRealtime();
        PowerManager.WakeLock wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "LectureCompressor:export");
        try {
            wake.acquire(6 * 60 * 60 * 1000L);
            checkpoint(current, false);
            update(job, State.PREPARING, -1, -1);
            if (!pending.isEmpty()) {
                stageError = Problem.SAVE;
                if (!OutputFiles.deleteOwned(this, pending, pendingFingerprint, false)) {
                    throw new IOException("Prior output needs cleanup");
                }
                pending = "";
                pendingFingerprint = "";
                queue.change(job.id(), State.PREPARING, Problem.NONE, pending, null);
            }
            stageError = Problem.SOURCE;
            try (var source = getContentResolver().openFileDescriptor(Uri.parse(job.input()), "r")) {
                if (source == null) throw new IOException("Input unavailable");
                long currentBytes = source.getStatSize();
                if (currentBytes > 0 && job.source().bytes() > 0 && currentBytes != job.source().bytes()) {
                    throw new IOException("Input size changed after analysis");
                }
            }
            var plan = Planner.plan(job.source(), job.options(), VideoInspector.hasHardwareHevc());
            stageError = Problem.SPACE;
            long estimate = plan.estimatedBytes();
            if (OutputFiles.free(this) < requiredBytes(estimate, job.options().destination())) throw new ExportProblem(Problem.SPACE);
            if (!staging.getParentFile().isDirectory() && !staging.getParentFile().mkdirs()) {
                throw new IOException("Staging folder unavailable");
            }
            stageError = Problem.CODEC;
            queue.change(job.id(), State.ENCODING, Problem.NONE, "", null);
            UpdateProgress encoding = new UpdateProgress(job, State.ENCODING, true);
            encoding.percent(-1);
            try (MediaEngine engine = new MediaEngine(this)) {
                encode(engine, job, plan, staging, current, encoding);
            }
            checkpoint(current, true);
            stageError = Problem.OUTPUT;
            var verified = MediaEngine.verify(staging, plan);
            if (plan.video() && job.options().codec() != Planner.Codec.SMART
                    && !plan.videoMime().equals(verified.mime())) throw new ExportProblem(Problem.CODEC);
            long size = staging.length();
            if (job.source().bytes() > 0 && size >= job.source().bytes() && !job.allowLarger()) {
                throw new ExportProblem(Problem.LARGER);
            }
            if (OutputFiles.sameVolume(job.options().destination())
                    && OutputFiles.free(this) < size + OutputFiles.RESERVE) throw new ExportProblem(Problem.SPACE);

            stageError = Problem.SAVE;
            queue.change(job.id(), State.SAVING, Problem.NONE, "", null);
            UpdateProgress saving = new UpdateProgress(job, State.SAVING, false);
            saving.percent(0);
            Uri destination = OutputFiles.create(this, job);
            pending = destination.toString();
            // A MediaStore row can exist before its backing file is opened for writing.
            pendingFingerprint = job.options().destination().isEmpty() ? ""
                    : OutputFiles.fingerprint(this, destination, false);
            queue.recordPending(job.id(), pending, pendingFingerprint);
            OutputFiles.copy(this, staging, destination, () -> checkpoint(current, true), saving::percent);
            checkpoint(current, false);
            if (!current.commit()) throw new ExportProblem(Problem.SYSTEM);
            var output = new QueueStore.Output(pending, OutputFiles.displayName(this, destination,
                    OutputFiles.name(job)), size, verified.width(), verified.height(), verified.durationMs(),
                    verified.mime(), SystemClock.elapsedRealtime() - started,
                    OutputFiles.fingerprint(this, destination, true));
            queue.change(job.id(), State.FINALIZING, Problem.NONE, pending, output);
            OutputFiles.publish(this, job, destination);
            queue.change(job.id(), State.COMPLETE, Problem.NONE, "", output);
            saved = true;
        } catch (ExportProblem known) {
            failure = known.problem;
        } catch (IOException | ExportException | RuntimeException error) {
            failure = OutputFiles.free(this) < OutputFiles.RESERVE ? Problem.SPACE : stageError;
            Log.w("LectureExport", "Export failed at " + stageError + " (" + error.getClass().getSimpleName()
                    + (error instanceof ExportException e ? ": " + e.getErrorCodeName() : "") + ")");
        } finally {
            if (wake.isHeld()) wake.release();
            if (staging.exists() && !staging.delete()) Log.w("LectureExport", "Could not delete staged export");
            try {
                if (!saved) {
                    if (current.cancelled()) {
                        finalState = State.CANCELLED;
                        failure = Problem.NONE;
                    } else if (stopping) {
                        failure = Problem.SYSTEM;
                    }
                    if (OutputFiles.deleteOwned(this, pending, pendingFingerprint, false)) pending = "";
                    queue.change(job.id(), finalState, failure, pending, null);
                }
            } finally {
                queue.progress("", -1, -1);
                ticket = null;
            }
        }
    }

    private void encode(MediaEngine engine, QueueStore.Job job, Planner.Plan plan, File staging,
                        Ticket current, UpdateProgress progress) throws IOException, ExportException {
        MediaEngine.Checkpoint check = () -> checkpoint(current, true);
        String mime = plan.videoMime();
        try {
            engine.export(job, plan, staging, false, mime, check, progress::percent);
        } catch (ExportException error) {
            if (!plan.video() || !MediaEngine.encoderFailure(error)) throw error;
            if (job.options().targetMB() > 0) {
                check.check();
                if (staging.exists() && !staging.delete()) throw new IOException("Could not replace attempt");
                progress.restart();
                try {
                    engine.export(job, plan, staging, false, mime, false, check, progress::percent);
                    return;
                } catch (ExportException variableRateError) {
                    if (!MediaEngine.encoderFailure(variableRateError)) throw variableRateError;
                }
            }
            boolean software = MediaEngine.hasSoftwareEncoder(mime);
            if (!software && (job.options().codec() != Planner.Codec.SMART || Planner.AVC.equals(mime))) {
                throw error;
            }
            check.check();
            if (staging.exists() && !staging.delete()) throw new IOException("Could not replace attempt");
            progress.restart();
            String fallback = software ? mime : Planner.AVC;
            try {
                engine.export(job, plan, staging, software, fallback, false, check, progress::percent);
            } catch (ExportException retry) {
                if (!software || job.options().codec() != Planner.Codec.SMART || Planner.AVC.equals(mime)
                        || !MediaEngine.encoderFailure(retry)) throw retry;
                check.check();
                if (staging.exists() && !staging.delete()) throw new IOException("Could not replace attempt");
                progress.restart();
                engine.export(job, plan, staging, false, Planner.AVC, false, check, progress::percent);
            }
        }
    }

    static long requiredBytes(long estimate, String destination) {
        double copies = OutputFiles.sameVolume(destination) ? 2.20 : 1.10;
        return Math.max(OutputFiles.RESERVE * 2, Math.round(estimate * copies) + OutputFiles.RESERVE);
    }

    private void checkpoint(Ticket current, boolean checkSpace) throws ExportProblem {
        if (stopping || current.cancelled()) throw new ExportProblem(Problem.SYSTEM);
        if (power.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_CRITICAL) {
            throw new ExportProblem(Problem.HEAT);
        }
        if (checkSpace && OutputFiles.free(this) < OutputFiles.RESERVE) throw new ExportProblem(Problem.SPACE);
    }

    private final class UpdateProgress {
        private final QueueStore.Job job;
        private final State phase;
        private final boolean eta;
        private long last = 0;
        private long started = SystemClock.elapsedRealtime();

        UpdateProgress(QueueStore.Job job, State phase, boolean eta) {
            this.job = job;
            this.phase = phase;
            this.eta = eta;
        }

        synchronized void restart() {
            started = SystemClock.elapsedRealtime();
            last = 0;
            percent(-1);
        }

        synchronized void percent(int value) {
            long now = SystemClock.elapsedRealtime();
            if (value > 0 && value < 100 && now - last < 850) return;
            last = now;
            long estimate = eta && value >= 4 && now - started > 3500
                    ? (now - started) * (100 - value) / value : -1;
            update(job, phase, value, estimate);
        }
    }

    private void update(QueueStore.Job job, State phase, int percent, long estimate) {
        queue.progress(job.id(), percent, estimate);
        try {
            if (!stopping) notifications.notify(NOTIFICATION, notification(job, phase, percent, estimate));
        } catch (RuntimeException failure) {
            Log.w("LectureExport", "Progress notification unavailable");
        }
    }

    private Notification notification(QueueStore.Job job, State phase, int percent, long estimate) {
        Context local = UiLocale.context(this);
        var open = new Intent(this, MainActivity.class).putExtra("open_queue", true)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        var builder = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(local.getText(R.string.app_name))
                .setContentText(local.getString(UiLocale.state(phase))
                        + (percent < 0 ? "" : " · " + UiLocale.percent(local, percent))
                        + (estimate < 0 ? "" : " · " + UiLocale.duration(estimate)))
                .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE
                        | PendingIntent.FLAG_UPDATE_CURRENT))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setCategory(Notification.CATEGORY_PROGRESS).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(100, Math.max(0, percent), percent < 0);
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (job != null) {
            builder.addAction(new Notification.Action.Builder(
                    null, local.getText(R.string.cancel),
                    PendingIntent.getService(this, 1,
                            new Intent(this, CompressionService.class).setAction(ACTION_CANCEL)
                                    .setData(Uri.parse("lecture://cancel/" + job.id()))
                                    .putExtra(EXTRA_JOB, job.id()), PendingIntent.FLAG_IMMUTABLE)).build());
        }
        return builder.build();
    }

    @Override public void onTimeout(int startId, int fgsType) {
        stopping = true;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        stopping = true;
        worker.shutdown();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
