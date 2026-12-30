package org.lecturecompressor;

import android.content.Context;
import android.text.InputType;
import android.widget.LinearLayout;

import org.lecturecompressor.engine.Recipe;
import org.lecturecompressor.engine.Search;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** How to compress, and where the result has to play. */
final class ModeScreen extends Screen {
    private static final int[] TARGETS = {100, 200, 300, 500};
    private static final int[] SPEEDS = {R.string.speed_fastest, R.string.speed_fast, R.string.speed_medium,
            R.string.speed_careful, R.string.speed_slowest};
    private static final int[] RATES = {60, 50, 30, 25, 24, 15};
    private static final int[] KEYS = {0, 2, 5, 10};

    private final Session session;
    private final Choices choices;

    ModeScreen(MainActivity app) {
        super(app);
        session = app.session;
        choices = session.choices;
    }

    static CharSequence summary(Context context, Choices choices) {
        String mode = context.getString(Facts.mode(choices.mode));
        return switch (choices.mode) {
            case TARGET -> mode + " · " + UiLocale.bytes(context, choices.targetMB * 1_000_000L);
            case CUSTOM -> mode + " · " + Facts.ltr(UiLocale.codec(choices.codec.mime));
            default -> mode + " · " + context.getString(compat(choices.compat));
        };
    }

    private static int compat(Search.Compat compat) {
        return switch (compat) {
            case H264_ONLY -> R.string.compat_h264;
            case HEVC -> R.string.compat_hevc;
            case AV1 -> R.string.compat_av1;
        };
    }

    @Override CharSequence title() { return say(R.string.method); }

    @Override void build(LinearLayout page) {
        ink.rule(page);
        mode(page, JobSpec.Mode.FAST, R.string.mode_fast_detail);
        mode(page, JobSpec.Mode.TARGET, R.string.mode_target_detail);
        mode(page, JobSpec.Mode.SMART, R.string.mode_smart_detail);
        mode(page, JobSpec.Mode.MAXIMUM, R.string.mode_maximum_detail);
        mode(page, JobSpec.Mode.LOSSLESS, R.string.mode_lossless_detail);
        mode(page, JobSpec.Mode.CUSTOM, R.string.mode_custom_detail);
        ink.gap(page, 24);
        switch (choices.mode) {
            case TARGET -> target(page);
            case CUSTOM -> custom(page);
            case LOSSLESS -> ink.notice(page, say(R.string.lossless_warning), false);
            default -> { }
        }
        if (choices.mode != JobSpec.Mode.CUSTOM) compatibility(page);
    }

    private void mode(LinearLayout page, JobSpec.Mode mode, int detail) {
        ink.choice(page, say(Facts.mode(mode)), say(detail), false, choices.mode == mode, true, () -> {
            choices.mode = mode;
            refresh();
        });
    }

    private void compatibility(LinearLayout page) {
        ink.gap(page, 8);
        page.addView(ink.heading(say(R.string.compat)));
        ink.gap(page, 8);
        ink.rule(page);
        boolean av1 = Engines.device().av1();
        for (var value : Search.Compat.values()) {
            boolean enabled = value != Search.Compat.AV1 || av1;
            int detail = switch (value) {
                case H264_ONLY -> R.string.compat_h264_detail;
                case HEVC -> R.string.compat_hevc_detail;
                case AV1 -> av1 ? R.string.compat_av1_detail : R.string.av1_unavailable;
            };
            ink.choice(page, say(compat(value)), say(detail), false, choices.compat == value, enabled, () -> {
                choices.compat = value;
                refresh();
            });
        }
    }

    private void target(LinearLayout page) {
        page.addView(ink.heading(say(R.string.target_size)));
        ink.gap(page, 10);
        var labels = new ArrayList<String>();
        int selected = -1;
        for (int i = 0; i < TARGETS.length; i++) {
            labels.add(UiLocale.bytes(app, TARGETS[i] * 1_000_000L));
            if (TARGETS[i] == choices.targetMB) selected = i;
        }
        page.addView(ink.segments(labels, selected, index -> {
            choices.targetMB = TARGETS[index];
            refresh();
        }));
        ink.gap(page, 14);
        number(page, R.string.target_other, choices.targetMB, 5, 20_000, value -> choices.targetMB = value);
        if (!choices.renditions.isEmpty()) {
            ink.gap(page, 8);
            page.addView(ink.small(say(R.string.target_each)));
        }
        ink.gap(page, 20);
    }

    private void custom(LinearLayout page) {
        section(page, R.string.codec);
        var codecs = new ArrayList<>(List.of(Recipe.Codec.H264, Recipe.Codec.HEVC));
        if (Engines.device().av1()) codecs.add(Recipe.Codec.AV1);
        var names = new ArrayList<String>();
        for (var codec : codecs) names.add(Facts.ltr(UiLocale.codec(codec.mime)));
        page.addView(ink.segments(names, codecs.indexOf(choices.codec), index -> {
            choices.codec = codecs.get(index);
            choices.crf = Choices.defaultCrf(choices.codec);
            refresh();
        }));
        if (!Engines.device().av1()) {
            ink.gap(page, 6);
            page.addView(ink.small(say(R.string.av1_unavailable)));
        }

        section(page, R.string.rate_control);
        page.addView(ink.segments(List.of(say(R.string.constant_quality), say(R.string.fixed_bitrate)),
                choices.videoKbps == 0 ? 0 : 1, index -> {
                    choices.videoKbps = index == 0 ? 0 : 1000;
                    refresh();
                }));
        ink.gap(page, 12);
        if (choices.videoKbps == 0) quality(page);
        else number(page, R.string.video_bitrate, choices.videoKbps, 50, 60_000, value -> choices.videoKbps = value);

        section(page, R.string.encoder_speed);
        var speeds = new ArrayList<CharSequence>();
        for (int speed : SPEEDS) speeds.add(say(speed));
        page.addView(ink.segments(speeds, choices.speed, index -> {
            choices.speed = index;
            refresh();
        }));
        ink.gap(page, 6);
        page.addView(ink.small(say(R.string.encoder_speed_detail)));

        section(page, R.string.fps);
        double fastest = session.drafts.stream().mapToDouble(draft -> draft.source.fps()).max().orElse(60);
        var rates = new ArrayList<>(List.of(0));
        for (int rate : RATES) {
            if (rate < fastest - 0.5) rates.add(rate);
        }
        var rateNames = new ArrayList<String>();
        for (int rate : rates) {
            rateNames.add(rate == 0 ? app.getString(R.string.fps_original) : say(R.string.fps_value, rate));
        }
        page.addView(ink.segments(rateNames, Math.max(0, rates.indexOf(choices.fps)), index -> {
            choices.fps = rates.get(index);
            refresh();
        }));

        section(page, R.string.key_frames);
        var keys = new ArrayList<String>();
        int key = 0;
        for (int i = 0; i < KEYS.length; i++) {
            keys.add(KEYS[i] == 0 ? app.getString(R.string.automatic) : say(R.string.seconds_value, KEYS[i]));
            if (KEYS[i] == choices.keySeconds) key = i;
        }
        page.addView(ink.segments(keys, key, index -> {
            choices.keySeconds = KEYS[index];
            refresh();
        }));
        ink.gap(page, 6);
        page.addView(ink.small(say(R.string.key_frames_detail)));

        ink.gap(page, 24);
        ink.rule(page);
        ink.link(page, say(R.string.versions), VersionsScreen.summary(app, choices),
                () -> app.push(new VersionsScreen(app)));
        ink.link(page, say(R.string.sound), SoundScreen.summary(app, choices),
                () -> app.push(new SoundScreen(app)));
    }

    private void quality(LinearLayout page) {
        int lowest = choices.codec == Recipe.Codec.AV1 ? 15 : 12;
        int highest = choices.codec == Recipe.Codec.AV1 ? 55 : 38;
        var value = ink.body(say(R.string.crf_value, choices.crf));
        page.addView(value);
        // The slider grows with quality, the CRF number falls with it.
        page.addView(ink.slider(highest - lowest, highest - choices.crf, say(R.string.constant_quality), step -> {
            choices.crf = highest - step;
            value.setText(say(R.string.crf_value, choices.crf));
        }, () -> { }));
        page.addView(ink.small(say(R.string.crf_detail)));
    }

    private void section(LinearLayout page, int title) {
        ink.gap(page, 22);
        page.addView(ink.heading(say(title)));
        ink.gap(page, 10);
    }

    private void number(LinearLayout page, int label, int value, int least, int most, IntConsumer accept) {
        page.addView(ink.small(say(label)));
        ink.gap(page, 4);
        var field = ink.field(Integer.toString(value), "", InputType.TYPE_CLASS_NUMBER);
        field.setContentDescription(say(label));
        Ink.onText(field, text -> {
            int typed = TimeText.wholeNumber(text);
            if (typed < least || typed > most) field.setError(say(R.string.invalid_number, least, most));
            else {
                field.setError(null);
                accept.accept(typed);
            }
        });
        page.addView(field, new LinearLayout.LayoutParams(-1, -2));
    }
}
