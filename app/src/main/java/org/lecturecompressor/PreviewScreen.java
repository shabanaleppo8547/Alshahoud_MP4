package org.lecturecompressor;

import android.net.Uri;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.lecturecompressor.engine.Control;

/** A few real seconds compressed with the planned settings, next to the original. */
final class PreviewScreen extends Screen {
    private static final long LENGTH_MS = 6000;
    private final Estimator.Item item;
    private final long kept;
    /** Moment of the finished video where the sample starts. */
    private long at;
    private int frame;
    private Sample sample;
    private boolean failed;
    private boolean started;
    private Control control = new Control();
    private ComparePanel panel;

    PreviewScreen(MainActivity app, Estimator.Item item) {
        super(app);
        this.item = item;
        kept = Session.keptMs(item.draft().source, item.spec());
        at = Math.max(0, kept / 2 - LENGTH_MS / 2);
    }

    @Override CharSequence title() {
        return item.spec().rendition.isEmpty() ? say(R.string.preview)
                : say(R.string.preview) + " · " + Facts.rendition(app, item.spec().rendition);
    }

    @Override void build(LinearLayout page) {
        panel = null;
        if (sample != null) {
            compare(page);
        } else if (failed) {
            ink.notice(page, say(R.string.preview_failed), true);
            ink.gap(page, 8);
            page.addView(ink.secondary(say(R.string.retry), this::make));
        } else {
            page.addView(ink.body(say(R.string.preview_making)));
            ink.gap(page, 8);
            var bar = ink.progress();
            Ink.show(bar, -1);
            page.addView(bar);
            if (control.cancelled() || !started) make();
        }
        ink.gap(page, 24);
        ink.rule(page);
        ink.gap(page, 14);
        place(page);
        ink.gap(page, 14);
        ink.rule(page);
        facts(page);
    }

    private void make() {
        control.cancel();
        control = new Control();
        started = true;
        boolean waiting = sample == null && !failed;
        sample = null;
        failed = false;
        frame = 0;
        var draft = item.draft();
        long from = Session.originalTime(draft.source, item.spec(), at);
        var current = control;
        app.prepareMedia(current, () -> item.spec().hardware()
                ? Sample.fast(app.getApplicationContext(), draft.uri, draft.info, draft.source, item.spec(),
                        from, LENGTH_MS, current)
                : Sample.make(app.getApplicationContext(), draft.uri, draft.info, item.plan(), from, LENGTH_MS,
                        current), result -> {
            sample = result;
            failed = result == null;
            refresh();
        });
        if (!waiting) refresh();
    }

    private void compare(LinearLayout page) {
        var ready = sample;
        int last = ready.original().size() - 1;
        var chooser = ink.column();
        TextView label = ink.small("");
        chooser.addView(label);
        var row = ink.row();
        var slider = new android.widget.SeekBar[1];
        Runnable show = () -> {
            label.setText(say(R.string.picture_at, frame + 1, last + 1,
                    Facts.clock(ready.startMs() + frame * ready.frameMs())));
            slider[0].setProgress(frame);
            panel.show(ready.original().get(frame), ready.encoded().get(frame));
        };
        slider[0] = ink.slider(last, frame, say(R.string.picture), value -> frame = value, () -> show.run());
        row.addView(ink.iconButton(R.drawable.ic_back, R.string.picture_previous, () -> {
            frame = Math.max(0, frame - 1);
            show.run();
        }));
        Ink.stretch(row, slider[0]);
        row.addView(ink.iconButton(R.drawable.ic_forward, R.string.picture_next, () -> {
            frame = Math.min(last, frame + 1);
            show.run();
        }));
        chooser.addView(row);
        panel = new ComparePanel(app, chooser, () -> new PairPlayer(ink,
                new PairPlayer.Clip(item.draft().uri, item.draft().source.width(), item.draft().source.height(),
                        ready.startMs()),
                new PairPlayer.Clip(Uri.fromFile(ready.clip()), ready.width(), ready.height(), 0),
                ready.lengthMs()));
        page.addView(panel, new LinearLayout.LayoutParams(-1, -2));
        show.run();
    }

    /** Chooses another part of the video for the sample. */
    private void place(LinearLayout page) {
        page.addView(ink.heading(say(R.string.preview_place)));
        ink.gap(page, 4);
        var label = ink.small(say(R.string.preview_from, Facts.clock(Session.originalTime(item.draft().source,
                item.spec(), at))));
        page.addView(label);
        int steps = (int) Math.max(1, Math.max(0, kept - LENGTH_MS) / 1000);
        page.addView(ink.slider(steps, (int) Math.min(steps, at / 1000), say(R.string.preview_place), value -> {
            at = Math.min(Math.max(0, kept - LENGTH_MS), value * 1000L);
            label.setText(say(R.string.preview_from, Facts.clock(Session.originalTime(item.draft().source,
                    item.spec(), at))));
        }, () -> { }));
        page.addView(ink.secondary(say(R.string.preview_here), this::make));
    }

    private void facts(LinearLayout page) {
        var plan = item.plan();
        long before = Session.originalBytes(item.draft().source, item.spec());
        long after = Session.expectedBytes(app, item);
        ink.fact(page, say(R.string.expected_size), Facts.change(app, UiLocale.bytes(app, before),
                UiLocale.bytes(app, after)));
        ink.fact(page, say(R.string.space_saved), Facts.saving(app, before, after));
        ink.fact(page, say(R.string.expected_time), Facts.span(app, Session.expectedSeconds(app, item)));
        ink.fact(page, say(R.string.sound), Facts.sound(app, item));
        if (plan != null && plan.recipe().kbps() > 0) {
            ink.gap(page, 8);
            page.addView(ink.small(say(R.string.preview_two_pass)));
        }
    }

    @Override void hidden() {
        control.cancel();
        if (panel != null) panel.pause();
    }
}
