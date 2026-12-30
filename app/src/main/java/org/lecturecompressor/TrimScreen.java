package org.lecturecompressor;

import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

/** Keeps a part of the video, or removes a part from its middle. */
final class TrimScreen extends Screen implements VideoPane.Listener {
    private final Draft draft;
    private final long duration;
    private String start;
    private String end;
    private String cutStart;
    private String cutEnd;
    private boolean cutting;
    private long position;

    private VideoPane player;
    private SeekBar slider;
    private TextView clock;
    private Button play;
    private Button apply;
    private TimelineView timeline;
    private TextView verdict;

    TrimScreen(MainActivity app, Draft draft) {
        super(app);
        this.draft = draft;
        duration = draft.source.durationMs();
        start = TimeText.format(draft.startMs);
        end = TimeText.format(draft.endMs == 0 ? duration : draft.endMs);
        cutting = draft.cutEndMs != 0;
        cutStart = cutting ? TimeText.format(draft.cutStartMs) : "";
        cutEnd = cutting ? TimeText.format(draft.cutEndMs) : "";
        position = draft.startMs;
    }

    static String summary(Context context, Draft draft) {
        String text = context.getString(R.string.trim_range, Facts.clock(draft.startMs),
                Facts.clock(draft.endMs == 0 ? draft.source.durationMs() : draft.endMs));
        return draft.cutEndMs == 0 ? text : text + " · " + context.getString(R.string.trim_without,
                Facts.clock(draft.cutStartMs), Facts.clock(draft.cutEndMs));
    }

    @Override CharSequence title() { return say(R.string.trim); }

    @Override void build(LinearLayout page) {
        player = new VideoPane(ink, draft.uri, draft.source.width(), draft.source.height(), position, this);
        page.addView(player);
        var controls = ink.row();
        play = ink.plain(say(R.string.play), this::toggle);
        Ink.enable(play, false);
        controls.addView(play);
        clock = ink.body(Facts.clock(position));
        ink.pad(clock, 8, 0, 0, 0);
        Ink.stretch(controls, clock);
        page.addView(controls);
        slider = ink.slider((int) Math.max(1, duration / 100), (int) (position / 100), say(R.string.position), step -> {
            position = Math.min(duration, step * 100L);
            clock.setText(Facts.clock(position));
        }, () -> player.seek(position));
        page.addView(slider);
        ink.gap(page, 4);
        timeline = new TimelineView(ink, duration);
        var strip = new LinearLayout.LayoutParams(-1, ink.dp(20));
        // Lines up with the slider's track.
        strip.setMarginStart(slider.getPaddingStart());
        strip.setMarginEnd(slider.getPaddingEnd());
        page.addView(timeline, strip);

        ink.gap(page, 24);
        page.addView(ink.heading(say(R.string.trim_keep)));
        time(page, R.string.trim_from, start, value -> start = value);
        time(page, R.string.trim_to, end, value -> end = value);

        ink.gap(page, 20);
        ink.rule(page);
        ink.choice(page, say(R.string.cut_middle), say(R.string.cut_middle_detail), true, cutting, true, () -> {
            cutting = !cutting;
            position = player.position();
            refresh();
        });
        if (cutting) {
            time(page, R.string.cut_from, cutStart, value -> cutStart = value);
            time(page, R.string.cut_to, cutEnd, value -> cutEnd = value);
        }
        ink.gap(page, 16);
        verdict = ink.body("");
        page.addView(verdict);
        ink.gap(page, 8);
        page.addView(ink.small(say(R.string.trim_hint)));
        if (draft.trimmed()) {
            ink.gap(page, 8);
            page.addView(ink.plain(say(R.string.trim_clear), () -> {
                draft.startMs = 0;
                draft.endMs = 0;
                draft.cutStartMs = 0;
                draft.cutEndMs = 0;
                app.pop();
            }), new LinearLayout.LayoutParams(-2, -2));
        }
    }

    private void time(LinearLayout page, int label, String value, java.util.function.Consumer<String> changed) {
        ink.gap(page, 12);
        page.addView(ink.small(say(label)));
        ink.gap(page, 4);
        var row = ink.row();
        EditText field = ink.field(value, "00:00:00", InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        field.setContentDescription(say(label));
        field.setTextDirection(View.TEXT_DIRECTION_LTR);
        Ink.onText(field, text -> {
            changed.accept(text);
            check();
        });
        Ink.stretch(row, field);
        var here = ink.plain(say(R.string.trim_here), () -> field.setText(TimeText.format(position)));
        here.setContentDescription(say(label) + ": " + say(R.string.trim_here));
        row.addView(here);
        page.addView(row);
    }

    @Override View footer() {
        apply = ink.primary(say(R.string.apply), this::apply);
        check();
        return apply;
    }

    /** The settings as typed, or null when they do not describe a part of this video. */
    private JobSpec typed() {
        var spec = new JobSpec.Builder();
        spec.startMs = TimeText.parse(start);
        long to = TimeText.parse(end);
        if (spec.startMs < 0 || to <= 0) return null;
        // The end is shown in tenths, so the last tenth stands for the real end.
        spec.endMs = to >= duration - 100 ? 0 : to;
        if (cutting) {
            spec.cutStartMs = TimeText.parse(cutStart);
            spec.cutEndMs = TimeText.parse(cutEnd);
            if (spec.cutStartMs < 0 || spec.cutEndMs <= 0) return null;
        }
        var result = spec.build();
        try {
            result.ranges(duration);
            return result;
        } catch (IllegalArgumentException outside) {
            return null;
        }
    }

    private void check() {
        var spec = typed();
        Ink.enable(apply, spec != null);
        timeline.keep(spec == null ? java.util.List.of() : spec.ranges(duration));
        verdict.setTextColor(spec == null ? ink.danger : ink.ink);
        verdict.setText(spec == null ? say(R.string.trim_invalid)
                : say(R.string.trim_result, Facts.clock(Session.keptMs(draft.source, spec))));
    }

    private void apply() {
        var spec = typed();
        if (spec == null) return;
        draft.trimLike(spec);
        app.pop();
    }

    private void toggle() {
        if (player.playing()) player.pause();
        else player.play();
        play.setText(say(player.playing() ? R.string.pause : R.string.play));
    }

    @Override public void ready() { Ink.enable(play, true); }
    @Override public void ended() { play.setText(say(R.string.play)); }
    @Override public void failed() {
        Ink.enable(play, false);
        clock.setText(say(R.string.cannot_play));
    }

    @Override void tick() {
        if (!player.playing()) return;
        position = player.position();
        slider.setProgress((int) (position / 100));
        clock.setText(Facts.clock(position));
    }

    @Override void hidden() {
        position = player.position();
        player.pause();
        play.setText(say(R.string.play));
    }
}
