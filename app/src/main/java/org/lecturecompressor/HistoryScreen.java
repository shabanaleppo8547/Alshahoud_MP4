package org.lecturecompressor;

import android.widget.ImageView;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.Collections;

import static org.lecturecompressor.QueueStore.Job;
import static org.lecturecompressor.QueueStore.State;

/** Finished files, newest first. */
final class HistoryScreen extends Screen {
    private static final int STEP = 25;
    private long revision;
    private int limit = STEP;

    HistoryScreen(MainActivity app) { super(app); }

    @Override CharSequence title() { return say(R.string.tab_history); }

    @Override void build(LinearLayout page) {
        revision = app.queue.revision();
        page.addView(ink.title(title()));
        var ended = new ArrayList<Job>();
        long saved = 0;
        for (var job : app.queue.jobs()) {
            if (job.state() == State.COMPLETE) {
                saved += Math.max(0, Session.originalBytes(job.source(), job.spec()) - job.output().bytes());
            }
            if (job.state() == State.COMPLETE || job.state() == State.CANCELLED || job.state() == State.DELETED) {
                ended.add(job);
            }
        }
        if (ended.isEmpty()) {
            ink.gap(page, 24);
            page.addView(ink.body(say(R.string.history_empty)));
            return;
        }
        if (saved > 0) {
            ink.gap(page, 8);
            page.addView(ink.small(say(R.string.history_saved, UiLocale.bytes(app, saved))));
        }
        ink.gap(page, 20);
        ink.rule(page);
        Collections.reverse(ended);
        for (var job : ended.subList(0, Math.min(limit, ended.size()))) entry(page, job);
        if (ended.size() > limit) {
            ink.gap(page, 12);
            page.addView(ink.secondary(say(R.string.show_more), () -> {
                limit += STEP;
                refresh();
            }));
        }
    }

    private void entry(LinearLayout page, Job job) {
        boolean complete = job.state() == State.COMPLETE;
        var row = ink.row();
        ink.pad(row, 0, 14, 0, 14);
        var picture = new ImageView(app);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.setBackground(ink.fill(ink.wash, Ink.SMALL));
        picture.setClipToOutline(true);
        picture.setImportantForAccessibility(ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO);
        app.thumbnails.show(picture, job.input());
        var size = new LinearLayout.LayoutParams(ink.dp(72), ink.dp(48));
        size.setMarginEnd(ink.dp(14));
        row.addView(picture, size);
        var words = ink.column();
        words.addView(ink.text(Facts.title(job), 16, ink.ink, true));
        ink.gap(words, 2);
        long before = Session.originalBytes(job.source(), job.spec());
        words.addView(ink.small(complete ? Facts.change(app, UiLocale.bytes(app, before),
                UiLocale.bytes(app, job.output().bytes())) : say(UiLocale.state(job.state()))));
        if (complete) words.addView(ink.small(Facts.saving(app, before, job.output().bytes())));
        Ink.stretch(row, words);
        page.addView(row, new LinearLayout.LayoutParams(-1, -2));
        if (complete) {
            ink.act(row, () -> app.push(new ResultScreen(app, job)));
        } else {
            var actions = new FlowLayout(app, ink.dp(8));
            if (job.state() == State.CANCELLED) {
                actions.addView(ink.plain(say(R.string.retry), () -> app.run(() -> {
                    app.queue.retry(job.id(), false);
                    app.runOnUiThread(() -> {
                        app.startQueue();
                        app.select(MainActivity.Tab.QUEUE);
                    });
                })));
                actions.addView(ink.plain(say(R.string.change_settings), () -> app.edit(job)));
            }
            actions.addView(ink.plain(say(R.string.forget), () -> app.forget(job.id())));
            page.addView(actions);
        }
        ink.rule(page);
    }

    @Override void tick() {
        if (revision != app.queue.revision()) refresh();
    }
}
