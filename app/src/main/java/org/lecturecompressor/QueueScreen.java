package org.lecturecompressor;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.View;
import android.text.TextUtils;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.lecturecompressor.engine.Control;

import java.util.EnumSet;
import java.util.List;
import java.util.stream.Collectors;

import static org.lecturecompressor.QueueStore.Job;
import static org.lecturecompressor.QueueStore.Note;
import static org.lecturecompressor.QueueStore.Problem;
import static org.lecturecompressor.QueueStore.State;

/** What is being compressed, what waits, and what needs a decision. */
final class QueueScreen extends Screen {
    private long revision;
    private boolean busy;
    private int heatShown;
    private EnumSet<Control.Hold> holds = EnumSet.noneOf(Control.Hold.class);
    private Job running;
    private ProgressBar bar;
    private TextView phase;
    private TextView figures;

    QueueScreen(MainActivity app) { super(app); }

    @Override CharSequence title() { return say(R.string.tab_queue); }

    @Override void build(LinearLayout page) {
        revision = app.queue.revision();
        busy = CompressionService.busy();
        holds = CompressionService.holds();
        running = null;
        page.addView(ink.title(title()));
        if (!app.queue.readable()) ink.notice(page, say(R.string.problem_queue), true);
        var jobs = app.queue.jobs();
        var waiting = select(jobs, State.WAITING);
        var stuck = select(jobs, State.FAILED, State.SKIPPED);
        for (var job : jobs) {
            if (job.state().active()) running = job;
        }
        if (running == null && waiting.isEmpty() && stuck.isEmpty()) {
            ink.gap(page, 24);
            page.addView(ink.body(say(R.string.queue_empty)));
            ink.gap(page, 16);
            page.addView(jobs.isEmpty() ? ink.primary(say(R.string.pick_video), () -> app.pickVideos(false))
                    : ink.secondary(say(R.string.see_results), () -> app.select(MainActivity.Tab.HISTORY)));
            return;
        }
        if (running != null) running(page, running);
        else if (!waiting.isEmpty() && !busy) interrupted(page);
        if (!waiting.isEmpty()) {
            section(page, R.string.queue_waiting);
            for (var job : waiting) waiting(page, job);
        }
        if (!stuck.isEmpty()) {
            section(page, R.string.queue_attention);
            for (var job : stuck) stuck(page, job);
        }
    }

    private static List<Job> select(List<Job> jobs, State... states) {
        var wanted = List.of(states);
        return jobs.stream().filter(job -> wanted.contains(job.state())).collect(Collectors.toList());
    }

    private void section(LinearLayout page, int title) {
        ink.gap(page, 32);
        page.addView(ink.heading(say(title)));
        ink.gap(page, 8);
        ink.rule(page);
    }

    private void running(LinearLayout page, Job job) {
        ink.gap(page, 20);
        var row = ink.row();
        var picture = new ImageView(app);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.setBackground(ink.fill(ink.wash, 6));
        picture.setClipToOutline(true);
        picture.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        app.thumbnails.show(picture, job.input());
        var size = new LinearLayout.LayoutParams(ink.dp(112), ink.dp(68));
        size.setMarginEnd(ink.dp(14));
        row.addView(picture, size);
        var name = ink.text(Facts.title(job), 17, ink.ink, true);
        name.setMaxLines(3);
        name.setEllipsize(TextUtils.TruncateAt.END);
        Ink.stretch(row, name);
        page.addView(row);
        ink.gap(page, 18);
        phase = ink.text("", 22, ink.ink, true);
        page.addView(phase);
        ink.gap(page, 8);
        bar = ink.progress();
        page.addView(bar);
        ink.gap(page, 8);
        figures = ink.small("");
        page.addView(figures);
        if (job.note() == Note.RESUMED) note(page, R.string.note_resumed);
        if (job.note() == Note.HARDWARE_FALLBACK) note(page, R.string.note_hardware);
        if (job.note() == Note.TONE_MAPPED) note(page, R.string.note_tone_mapped);
        heatShown = CompressionService.heatStatus();
        int warning = UiLocale.heat(heatShown, holds.contains(Control.Hold.HEAT));
        if (warning != 0) {
            ink.gap(page, 10);
            ink.notice(page, say(warning), heatShown >= android.os.PowerManager.THERMAL_STATUS_SEVERE);
        }
        ink.gap(page, 16);
        var actions = ink.row();
        boolean paused = holds.contains(Control.Hold.USER) || holds.contains(Control.Hold.HEAT);
        Ink.stretch(actions, ink.secondary(say(paused ? R.string.resume : R.string.pause), () -> {
            CompressionService.pause(app, !paused);
            refresh();
        }));
        ink.gapAcross(actions, 10);
        Ink.stretch(actions, ink.secondary(say(R.string.cancel), () -> app.confirm(say(R.string.cancel_prompt),
                R.string.cancel_action, () -> CompressionService.cancel(app, job.id()))));
        page.addView(actions);
        if (hardware(job)) note(page, R.string.fast_pause);
        ink.gap(page, 12);
        page.addView(ink.small(say(R.string.queue_background)));
        progress();
    }

    /** The phone's own encoder cannot be frozen half way, so a pause repeats the current piece. */
    private static boolean hardware(Job job) {
        return job.spec().hardware() || job.note() == Note.HARDWARE_FALLBACK;
    }

    private void note(LinearLayout page, int text) {
        ink.gap(page, 8);
        page.addView(ink.small(say(text)));
    }

    private void interrupted(LinearLayout page) {
        ink.gap(page, 16);
        page.addView(ink.body(say(R.string.queue_stopped)));
        ink.gap(page, 12);
        page.addView(ink.primary(say(R.string.queue_continue), app::startQueue));
    }

    private void waiting(LinearLayout page, Job job) {
        var row = ink.row();
        ink.pad(row, 0, 12, 0, 12);
        var words = ink.column();
        words.addView(ink.text(Facts.title(job), 16, ink.ink, true));
        ink.gap(words, 2);
        var plan = job.plan();
        words.addView(ink.small(plan == null ? say(Facts.mode(job.spec().mode))
                : UiLocale.bytes(app, plan.bytes()) + " · " + say(R.string.about_time, Facts.span(app, plan.seconds()))));
        if (job.note() == Note.RESUMED) words.addView(ink.small(say(R.string.note_resumed)));
        Ink.stretch(row, words);
        row.addView(ink.plain(say(R.string.remove), () -> app.run(() -> {
            if (app.queue.cancelWaiting(job.id())) app.queue.forget(job.id());
        })));
        page.addView(row);
        ink.rule(page);
    }

    private void stuck(LinearLayout page, Job job) {
        ink.gap(page, 14);
        page.addView(ink.text(Facts.title(job), 16, ink.ink, true));
        ink.gap(page, 2);
        boolean skipped = job.state() == State.SKIPPED;
        page.addView(ink.text(say(UiLocale.state(job.state())), 14, skipped ? ink.soft : ink.danger, true));
        int problem = UiLocale.problem(job.problem());
        if (problem != 0) {
            ink.gap(page, 2);
            page.addView(ink.small(say(problem)));
        }
        if (!job.detail().isEmpty()) {
            ink.gap(page, 6);
            var detail = ink.small(job.detail());
            detail.setTextDirection(View.TEXT_DIRECTION_LTR);
            detail.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
            detail.setTextIsSelectable(true);
            page.addView(detail);
            ink.gap(page, 4);
            page.addView(ink.plain(say(R.string.copy_detail), () -> app.getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("error", job.detail()))));
        }
        ink.gap(page, 8);
        var actions = new FlowLayout(app, ink.dp(8));
        if (skipped) {
            actions.addView(ink.secondary(say(R.string.compress_anyway), () -> retry(job, true)));
        } else if (job.problem() == Problem.HDR) {
            actions.addView(ink.secondary(say(R.string.use_fast), () -> fast(job)));
        } else {
            actions.addView(ink.secondary(say(R.string.retry), () -> retry(job, false)));
        }
        actions.addView(ink.plain(say(R.string.change_settings), () -> app.edit(job)));
        actions.addView(ink.plain(say(R.string.remove), () -> app.forget(job.id())));
        page.addView(actions);
        ink.gap(page, 10);
        ink.rule(page);
    }

    private void retry(Job job, boolean allowLarger) {
        app.run(() -> {
            app.queue.retry(job.id(), allowLarger);
            app.runOnUiThread(app::startQueue);
        });
    }

    private void fast(Job job) {
        app.run(() -> {
            app.queue.update(job.id(), old -> {
                var spec = old.spec().edit();
                spec.mode = JobSpec.Mode.FAST;
                return old.withSpec(spec.build()).withPlan(null);
            });
            app.queue.retry(job.id(), false);
            app.runOnUiThread(app::startQueue);
        });
    }

    @Override void tick() {
        if (revision != app.queue.revision() || busy != CompressionService.busy()
                || !holds.equals(CompressionService.holds())
                || heatShown != CompressionService.heatStatus()) refresh();
        else if (running != null) progress();
    }

    private void progress() {
        var now = app.queue.progress();
        boolean mine = now.id().equals(running.id());
        int percent = mine ? now.percent() : -1;
        String state = app.getString(holds.isEmpty() ? UiLocale.state(mine ? now.phase() : running.state())
                : UiLocale.hold(holds));
        phase.setText(percent >= 0 ? state + " · " + UiLocale.percent(app, percent) : state);
        Ink.show(bar, percent);
        var text = new StringBuilder();
        if (mine && now.remainingMs() >= 0 && holds.isEmpty()) {
            text.append(app.getString(R.string.eta, Facts.clock(now.remainingMs())));
        }
        if (mine && now.bytes() > 0) {
            text.append(text.length() == 0 ? "" : " · ").append(app.getString(R.string.written,
                    UiLocale.bytes(app, now.bytes())));
        }
        long expected = running.plan() != null ? running.plan().bytes() : 0;
        if (expected > 0) {
            text.append(text.length() == 0 ? "" : " · ").append(app.getString(R.string.of_expected,
                    UiLocale.bytes(app, expected)));
        }
        figures.setText(text);
    }
}
