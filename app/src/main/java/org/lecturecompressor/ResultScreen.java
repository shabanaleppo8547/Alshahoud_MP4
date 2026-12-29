package org.lecturecompressor;

import android.net.Uri;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.lecturecompressor.engine.Control;

/** A finished file: what it saved, how it looks next to the original, and what to do with it. */
final class ResultScreen extends Screen {
    private static final long PLAY_MS = 15_000;
    private final QueueStore.Job job;
    private long at;
    private Control control = new Control();
    private ComparePanel panel;
    private TextView message;

    ResultScreen(MainActivity app, QueueStore.Job job) {
        super(app);
        this.job = job;
        at = job.output().durationMs() / 2;
    }

    @Override CharSequence title() { return say(R.string.result); }

    @Override void build(LinearLayout page) {
        var out = job.output();
        var source = job.source();
        long before = Session.originalBytes(source, job.spec());
        page.addView(ink.heading(Facts.name(out.name())));
        ink.gap(page, 16);
        String saving = Facts.saving(app, before, out.bytes());
        page.addView(out.bytes() < before ? ink.marked(saving, 28) : ink.text(saving, 24, ink.ink, true));
        ink.gap(page, 14);
        page.addView(new SizeBars(ink, say(R.string.original), before, say(R.string.result_size), out.bytes()));
        ink.gap(page, 20);
        page.addView(ink.primary(say(R.string.share), () -> app.open(job, true)));
        ink.gap(page, 8);
        page.addView(ink.secondary(say(R.string.open), () -> app.open(job, false)));

        if (!OutputFiles.audioOnly(job)) {
            ink.gap(page, 28);
            page.addView(ink.heading(say(R.string.compare)));
            ink.gap(page, 12);
            compare(page);
        }

        ink.gap(page, 24);
        ink.rule(page);
        ink.fact(page, say(R.string.method), say(Facts.mode(job.spec().mode)));
        if (!OutputFiles.audioOnly(job)) {
            ink.fact(page, say(R.string.resolution), Facts.change(app, Facts.size(source.width(), source.height()),
                    Facts.size(out.width(), out.height())));
        }
        ink.fact(page, say(R.string.codec), Facts.change(app,
                Facts.ltr(UiLocale.codec(OutputFiles.audioOnly(job) ? source.audioCodec() : source.videoCodec())),
                Facts.ltr(UiLocale.codec(out.codec()))));
        ink.fact(page, say(R.string.sound), Facts.sound(app, job));
        ink.fact(page, say(R.string.duration), Facts.change(app, Facts.clock(source.durationMs()),
                Facts.clock(out.durationMs())));
        ink.fact(page, say(R.string.elapsed), Facts.clock(out.elapsedMs()));
        ink.fact(page, say(R.string.folder), Facts.folder(app, job.spec().destination));
        if (job.note() == QueueStore.Note.HARDWARE_FALLBACK) {
            ink.notice(page, say(R.string.note_hardware), false);
        }
        ink.gap(page, 20);
        page.addView(ink.destructive(say(R.string.delete), () -> app.confirm(say(R.string.delete_prompt,
                Facts.name(out.name())), R.string.delete, this::delete)));
        page.addView(ink.plain(say(R.string.forget), () -> app.confirm(say(R.string.forget_prompt),
                R.string.forget, () -> {
                    app.forget(job.id());
                    app.pop();
                })));
    }

    private void compare(LinearLayout page) {
        var out = job.output();
        long most = Math.max(0, out.durationMs() - 200);
        at = Math.min(at, most);
        var chooser = ink.column();
        var label = ink.small(say(R.string.moment, Facts.clock(at)));
        chooser.addView(label);
        chooser.addView(ink.slider((int) Math.max(1, most / 100), (int) (at / 100), say(R.string.position), value -> {
            at = Math.min(most, value * 100L);
            label.setText(say(R.string.moment, Facts.clock(at)));
        }, this::load));
        message = ink.small(say(R.string.loading_pictures));
        chooser.addView(message);
        panel = new ComparePanel(app, chooser, () -> new PairPlayer(ink,
                new PairPlayer.Clip(Uri.parse(job.input()), job.source().width(), job.source().height(),
                        Session.originalTime(job.source(), job.spec(), at)),
                new PairPlayer.Clip(Uri.parse(out.uri()), out.width(), out.height(), at),
                Math.min(PLAY_MS, out.durationMs() - at)));
        page.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        load();
    }

    private void load() {
        control.cancel();
        control = new Control();
        var current = control;
        message.setText(say(R.string.loading_pictures));
        app.prepareMedia(current, () -> FramePair.extract(app.getApplicationContext(), job, at, current), pair -> {
            message.setText(pair == null ? say(R.string.compare_failed) : "");
            if (pair != null) panel.show(pair.original(), pair.result());
        });
    }

    private void delete() {
        var out = job.output();
        app.run(() -> {
            if (!OutputFiles.deleteOwned(app, out.uri(), out.fingerprint(), true)) {
                app.runOnUiThread(() -> app.toast(R.string.delete_failed));
                return;
            }
            app.queue.update(job.id(), old -> old.with(QueueStore.State.DELETED, QueueStore.Problem.NONE));
            app.runOnUiThread(app::pop);
        });
    }

    @Override void hidden() {
        control.cancel();
        if (panel != null) panel.pause();
    }
}
