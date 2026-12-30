package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.lecturecompressor.engine.Strategy;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** The persisted list of jobs, oldest first. Every change is written atomically before it counts. */
final class QueueStore {
    enum State {
        WAITING, PREPARING, ANALYZING, ENCODING, SAVING, FINALIZING, COMPLETE, FAILED, CANCELLED, DELETED,
        /** Not encoded because it would not have saved space; the original is already efficient. */
        SKIPPED;

        boolean active() {
            return this == PREPARING || this == ANALYZING || this == ENCODING || this == SAVING
                    || this == FINALIZING;
        }
        boolean pending() { return this == WAITING || active(); }
    }

    enum Problem {
        NONE, INTERRUPTED, SOURCE, SPACE, CODEC, SAVE, LARGER, HEAT, SYSTEM, OUTPUT, NOT_WORTH, HDR, TARGET
    }

    /** Extra information about how a job ran, shown on its card. */
    enum Note { NONE, RESUMED, HARDWARE_FALLBACK, TONE_MAPPED }

    /**
     * @param codec     MIME type of the saved video, or audio MIME type for audio-only
     * @param elapsedMs working time, including earlier interrupted runs
     */
    record Output(String uri, String name, long bytes, int width, int height, long durationMs,
                  String codec, long elapsedMs, String fingerprint) {}

    record Job(String id, String input, SourceInfo source, JobSpec spec, Strategy.Plan plan, State state,
               Problem problem, Note note, String pendingUri, String pendingFingerprint, Output output,
               long workedMs, String detail) {
        static Job create(Uri input, SourceInfo source, JobSpec spec, Strategy.Plan plan) {
            return new Job(UUID.randomUUID().toString(), input.toString(), source, spec, plan,
                    State.WAITING, Problem.NONE, Note.NONE, "", "", null, 0, "");
        }

        Job with(State state, Problem problem) {
            return new Job(id, input, source, spec, plan, state, problem, note, pendingUri,
                    pendingFingerprint, output, workedMs, detail);
        }

        Job withPlan(Strategy.Plan value) {
            return new Job(id, input, source, spec, value, state, problem, note, pendingUri,
                    pendingFingerprint, output, workedMs, detail);
        }

        Job withNote(Note value) {
            return new Job(id, input, source, spec, plan, state, problem, value, pendingUri,
                    pendingFingerprint, output, workedMs, detail);
        }

        Job withPending(String uri, String fingerprint) {
            return new Job(id, input, source, spec, plan, state, problem, note, uri, fingerprint, output,
                    workedMs, detail);
        }

        Job withOutput(Output value) {
            return new Job(id, input, source, spec, plan, state, problem, note, pendingUri,
                    pendingFingerprint, value, workedMs, detail);
        }

        Job withWorked(long value) {
            return new Job(id, input, source, spec, plan, state, problem, note, pendingUri,
                    pendingFingerprint, output, value, detail);
        }

        Job withSpec(JobSpec value) {
            return new Job(id, input, source, value, plan, state, problem, note, pendingUri,
                    pendingFingerprint, output, workedMs, detail);
        }

        Job withDetail(String value) {
            return new Job(id, input, source, spec, plan, state, problem, note, pendingUri,
                    pendingFingerprint, output, workedMs, value);
        }
    }

    /**
     * Live progress of the running job (not persisted).
     *
     * @param percent     0..100 over the current phase, or -1 when unknown
     * @param remainingMs estimate, or -1
     * @param bytes       size written so far, or 0
     */
    record Progress(String id, State phase, int percent, long remainingMs, long bytes) {}

    interface Change { Job apply(Job job); }

    private final AtomicFile file;
    private volatile List<Job> jobs = List.of();
    private volatile Progress progress = new Progress("", State.WAITING, -1, -1, 0);
    private volatile long revision;
    private volatile boolean readable = true;

    QueueStore(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "queue2.json"));
        try {
            JSONArray array = new JSONArray(new String(file.readFully(), StandardCharsets.UTF_8));
            List<Job> loaded = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) loaded.add(read(array.getJSONObject(i)));
            jobs = List.copyOf(loaded);
        } catch (FileNotFoundException ignored) {
            // First launch.
        } catch (IOException | JSONException | IllegalArgumentException error) {
            Log.e("LectureQueue", "Queue could not be loaded", error);
            readable = false;
        }
    }

    boolean readable() { return readable; }
    List<Job> jobs() { return jobs; }
    long revision() { return revision; }
    Progress progress() { return progress; }

    void progress(Progress value) { progress = value; }

    void clearProgress() { progress = new Progress("", State.WAITING, -1, -1, 0); }

    Job find(String id) {
        for (var job : jobs) {
            if (job.id().equals(id)) return job;
        }
        return null;
    }

    Job firstWaiting() {
        for (var job : jobs) {
            if (job.state() == State.WAITING) return job;
        }
        return null;
    }

    synchronized void add(List<Job> added) throws IOException {
        List<Job> next = new ArrayList<>(jobs);
        next.addAll(added);
        commit(next);
    }

    /** Applies a change to one job and returns the new value. */
    synchronized Job update(String id, Change change) throws IOException {
        List<Job> next = new ArrayList<>(jobs);
        for (int i = 0; i < next.size(); i++) {
            if (!next.get(i).id().equals(id)) continue;
            Job changed = change.apply(next.get(i));
            next.set(i, changed);
            commit(next);
            return changed;
        }
        throw new IOException("Job is missing");
    }

    /**
     * Like {@link #update}, but when the disk is too full to save, the change still counts for this
     * run of the app: a failed job must never look as if it were still working.
     */
    synchronized void updateOrKeep(String id, Change change) {
        try {
            update(id, change);
        } catch (IOException error) {
            Log.e("LectureQueue", "Keeping an unsaved change", error);
            List<Job> next = new ArrayList<>(jobs);
            for (int i = 0; i < next.size(); i++) {
                if (next.get(i).id().equals(id)) next.set(i, change.apply(next.get(i)));
            }
            jobs = List.copyOf(next);
            revision++;
        }
    }

    /** Takes a waiting job for processing; false when it was cancelled meanwhile. */
    synchronized boolean claim(String id) throws IOException {
        Job job = find(id);
        if (job == null || job.state() != State.WAITING) return false;
        update(id, old -> old.with(State.PREPARING, Problem.NONE));
        return true;
    }

    synchronized boolean cancelWaiting(String id) throws IOException {
        Job job = find(id);
        if (job == null || job.state() != State.WAITING) return false;
        update(id, old -> old.with(State.CANCELLED, Problem.NONE));
        return true;
    }

    synchronized void retry(String id, boolean allowLarger) throws IOException {
        Job job = find(id);
        if (job == null || job.state() != State.FAILED && job.state() != State.CANCELLED
                && job.state() != State.SKIPPED) return;
        update(id, old -> {
            var spec = old.spec().edit();
            spec.allowLarger |= allowLarger;
            return old.withSpec(spec.build()).with(State.WAITING, Problem.NONE).withOutput(null).withDetail("");
        });
    }

    synchronized void forget(String id) throws IOException {
        Job job = find(id);
        if (job == null || job.state().pending()) return;
        List<Job> next = new ArrayList<>(jobs);
        next.remove(job);
        commit(next);
    }

    private void commit(List<Job> next) throws IOException {
        if (!readable) throw new IOException("Queue is unreadable");
        FileOutputStream stream = null;
        try {
            JSONArray array = new JSONArray();
            for (Job job : next) array.put(write(job));
            stream = file.startWrite();
            stream.write(array.toString().getBytes(StandardCharsets.UTF_8));
            stream.getFD().sync();
            file.finishWrite(stream);
        } catch (IOException | JSONException error) {
            if (stream != null) file.failWrite(stream);
            throw new IOException("Queue could not be saved", error);
        }
        jobs = List.copyOf(next);
        revision++;
    }

    private static JSONObject write(Job job) throws JSONException {
        JSONObject value = new JSONObject().put("id", job.id()).put("input", job.input())
                .put("source", job.source().toJson()).put("spec", job.spec().toJson())
                .put("state", job.state()).put("problem", job.problem()).put("note", job.note())
                .put("pendingUri", job.pendingUri()).put("pendingFingerprint", job.pendingFingerprint())
                .put("worked", job.workedMs()).put("detail", job.detail());
        if (job.plan() != null) value.put("plan", Estimate.toJson(job.plan()));
        Output out = job.output();
        if (out != null) {
            value.put("output", new JSONObject().put("uri", out.uri()).put("name", out.name())
                    .put("bytes", out.bytes()).put("width", out.width()).put("height", out.height())
                    .put("duration", out.durationMs()).put("codec", out.codec())
                    .put("elapsed", out.elapsedMs()).put("fingerprint", out.fingerprint()));
        }
        return value;
    }

    private static Job read(JSONObject job) throws JSONException {
        JSONObject out = job.optJSONObject("output");
        Output output = out == null ? null : new Output(out.getString("uri"), out.getString("name"),
                out.getLong("bytes"), out.getInt("width"), out.getInt("height"), out.getLong("duration"),
                out.getString("codec"), out.getLong("elapsed"), out.optString("fingerprint"));
        JSONObject plan = job.optJSONObject("plan");
        return new Job(job.getString("id"), job.getString("input"),
                SourceInfo.fromJson(job.getJSONObject("source")), JobSpec.fromJson(job.getJSONObject("spec")),
                plan == null ? null : Estimate.fromJson(plan), State.valueOf(job.getString("state")),
                Problem.valueOf(job.getString("problem")), Note.valueOf(job.optString("note", "NONE")),
                job.optString("pendingUri"), job.optString("pendingFingerprint"), output,
                job.optLong("worked"), job.optString("detail"));
    }
}
