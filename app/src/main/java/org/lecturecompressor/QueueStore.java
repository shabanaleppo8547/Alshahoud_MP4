package org.lecturecompressor;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class QueueStore {
    enum State {
        WAITING, PREPARING, ENCODING, SAVING, FINALIZING, COMPLETE, FAILED, CANCELLED, DELETED;
        boolean active() { return this == PREPARING || this == ENCODING || this == SAVING || this == FINALIZING; }
        boolean pending() { return this == WAITING || active(); }
    }
    enum Problem { NONE, INTERRUPTED, SOURCE, SPACE, CODEC, SAVE, LARGER, HEAT, SYSTEM, OUTPUT }

    record Output(String uri, String name, long bytes, int width, int height, long durationMs,
                  String codec, long elapsedMs, String fingerprint) {}

    record Job(String id, String input, Planner.Source source, Planner.Options options,
               boolean allowLarger, State state, Problem problem, String pendingUri, String pendingFingerprint, Output output) {
        static Job newJob(Uri input, Planner.Source source, Planner.Options options, boolean allowLarger) {
            return new Job(UUID.randomUUID().toString(), input.toString(), source, options, allowLarger,
                    State.WAITING, Problem.NONE, "", "", null);
        }
    }

    record Progress(String id, int percent, long remainingMs) {}

    private final AtomicFile file;
    private volatile List<Job> jobs = List.of();
    private volatile Progress progress = new Progress("", -1, -1);
    private volatile long revision;
    private volatile boolean readable = true;

    QueueStore(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(), "queue.json"));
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

    void progress(String id, int percent, long remainingMs) {
        progress = new Progress(id, percent, remainingMs);
    }

    Job find(String id) {
        return jobs.stream().filter(job -> job.id().equals(id)).findFirst().orElse(null);
    }

    Job firstWaiting() {
        return jobs.stream().filter(job -> job.state() == State.WAITING).findFirst().orElse(null);
    }

    synchronized void add(List<Job> added) throws IOException {
        List<Job> next = new ArrayList<>(jobs);
        next.addAll(added);
        commit(next);
    }

    synchronized void change(String id, State state, Problem problem, String pending, Output output)
            throws IOException {
        Job old = find(id);
        if (old == null) throw new IOException("Job is missing");
        replace(new Job(id, old.input(), old.source(), old.options(), old.allowLarger(), state, problem,
                pending, pending.equals(old.pendingUri()) ? old.pendingFingerprint() : "", output));
    }

    synchronized void recordPending(String id, String uri, String fingerprint) throws IOException {
        Job old = find(id);
        if (old == null || old.state() != State.SAVING) throw new IOException("Job is no longer saving");
        replace(new Job(id, old.input(), old.source(), old.options(), old.allowLarger(),
                old.state(), old.problem(), uri, fingerprint, null));
    }

    synchronized boolean claim(String id) throws IOException {
        Job job = find(id);
        if (job == null || job.state() != State.WAITING) return false;
        change(id, State.PREPARING, Problem.NONE, job.pendingUri(), null);
        return true;
    }

    synchronized boolean cancelWaiting(String id) throws IOException {
        Job job = find(id);
        if (job == null || job.state() != State.WAITING) return false;
        change(id, State.CANCELLED, Problem.NONE, job.pendingUri(), null);
        return true;
    }

    synchronized void retry(String id, boolean allowLarger) throws IOException {
        Job old = find(id);
        if (old == null || old.state() != State.FAILED && old.state() != State.CANCELLED) return;
        replace(new Job(id, old.input(), old.source(), old.options(), old.allowLarger() || allowLarger,
                State.WAITING, Problem.NONE, old.pendingUri(), old.pendingFingerprint(), null));
    }

    synchronized void forget(String id) throws IOException {
        Job old = find(id);
        if (old == null || old.state().pending() || !old.pendingUri().isEmpty()) return;
        List<Job> next = new ArrayList<>(jobs);
        next.remove(old);
        commit(next);
    }

    private void replace(Job job) throws IOException {
        List<Job> next = new ArrayList<>(jobs);
        for (int i = 0; i < next.size(); i++) {
            if (!next.get(i).id().equals(job.id())) continue;
            next.set(i, job);
            break;
        }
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
        Planner.Source s = job.source();
        Planner.Options o = job.options();
        JSONObject source = new JSONObject().put("name", s.name()).put("bytes", s.bytes())
                .put("duration", s.durationMs()).put("width", s.width()).put("height", s.height())
                .put("fps", s.fps()).put("video", s.videoMime()).put("audio", s.audioMime())
                .put("vb", s.videoBps()).put("ab", s.audioBps()).put("channels", s.channels())
                .put("rate", s.sampleRate()).put("motion", s.motion()).put("rotation", s.rotation())
                .put("hdr", s.hasHdr()).put("audioDuration", s.audioDurationMs())
                .put("variableFps", s.variableFps());
        JSONObject options = new JSONObject().put("level", o.level()).put("mode", o.mode())
                .put("codec", o.codec()).put("speed", o.speed()).put("edge", o.height())
                .put("fps", o.fps()).put("vb", o.videoKbps()).put("ab", o.audioKbps())
                .put("quality", o.qualityPercent()).put("target", o.targetMB())
                .put("start", o.startMs()).put("end", o.endMs()).put("cutStart", o.cutStartMs())
                .put("cutEnd", o.cutEndMs()).put("name", o.name())
                .put("destination", o.destination());
        JSONObject value = new JSONObject().put("id", job.id()).put("input", job.input()).put("source", source)
                .put("options", options).put("larger", job.allowLarger()).put("state", job.state())
                .put("problem", job.problem()).put("pendingUri", job.pendingUri())
                .put("pendingFingerprint", job.pendingFingerprint());
        Output out = job.output();
        if (out != null) {
            value.put("output", new JSONObject().put("uri", out.uri()).put("name", out.name())
                    .put("bytes", out.bytes()).put("width", out.width()).put("height", out.height())
                    .put("duration", out.durationMs()).put("codec", out.codec()).put("elapsed", out.elapsedMs()).put("fingerprint", out.fingerprint()));
        }
        return value;
    }

    private static Job read(JSONObject job) throws JSONException {
        JSONObject s = job.getJSONObject("source");
        JSONObject o = job.getJSONObject("options");
        JSONObject out = job.optJSONObject("output");
        Planner.Source source = new Planner.Source(s.getString("name"), s.getLong("bytes"),
                s.getLong("duration"), s.getInt("width"), s.getInt("height"), (float) s.getDouble("fps"),
                s.getString("video"), s.getString("audio"), s.getLong("vb"), s.getInt("ab"),
                s.getInt("channels"), s.getInt("rate"), (float) s.getDouble("motion"),
                s.optInt("rotation"), s.optBoolean("hdr"), s.optLong("audioDuration"),
                s.optBoolean("variableFps"));
        Planner.Options options = new Planner.Options(Planner.Level.valueOf(o.getString("level")),
                Planner.Mode.valueOf(o.getString("mode")), Planner.Codec.valueOf(o.getString("codec")),
                Planner.Speed.valueOf(o.getString("speed")), o.getInt("edge"), o.getInt("fps"),
                o.getInt("vb"), o.getInt("ab"), o.getInt("quality"), o.getInt("target"),
                o.getLong("start"), o.getLong("end"), o.optLong("cutStart"), o.optLong("cutEnd"),
                o.getString("name"), o.getString("destination"));
        Output output = out == null ? null : new Output(out.getString("uri"), out.getString("name"),
                out.getLong("bytes"), out.getInt("width"), out.getInt("height"), out.getLong("duration"),
                out.getString("codec"), out.getLong("elapsed"), out.optString("fingerprint"));
        return new Job(job.getString("id"), job.getString("input"), source, options, job.getBoolean("larger"),
                State.valueOf(job.getString("state")), Problem.valueOf(job.getString("problem")),
                job.optString("pendingUri"), job.optString("pendingFingerprint"), output);
    }
}
