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
    private static final int[] BOARDS = {150, 200, 300, 450};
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
            case BOARD -> mode + " · " + context.getString(R.string.board_summary,
                    UiLocale.bytes(context, choices.boardMB * 1_000_000L));
            case UNIFORM -> mode;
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
        mode(page, JobSpec.Mode.BOARD, R.string.mode_board_detail);
        if (choices.mode == JobSpec.Mode.BOARD) board(page);
        mode(page, JobSpec.Mode.FAST, R.string.mode_fast_detail);
        if (choices.mode == JobSpec.Mode.FAST) board(page);
        mode(page, JobSpec.Mode.SMART, R.string.mode_smart_detail);
        group(page, R.string.modes_quality);
        mode(page, JobSpec.Mode.HIGHEST, R.string.mode_highest_detail);
        mode(page, JobSpec.Mode.HIGH, R.string.mode_high_detail);
        mode(page, JobSpec.Mode.BALANCED, R.string.mode_balanced_detail);
        mode(page, JobSpec.Mode.MAXIMUM, R.string.mode_maximum_detail);
        group(page, R.string.modes_control);
        mode(page, JobSpec.Mode.TARGET, R.string.mode_target_detail);
        if (choices.mode == JobSpec.Mode.TARGET) target(page);
        mode(page, JobSpec.Mode.UNIFORM, R.string.mode_uniform_detail);
        mode(page, JobSpec.Mode.LOSSLESS, R.string.mode_lossless_detail);
        if (choices.mode == JobSpec.Mode.LOSSLESS) ink.notice(page, say(R.string.lossless_warning), false);
        mode(page, JobSpec.Mode.CUSTOM, R.string.mode_custom_detail);
        if (choices.mode == JobSpec.Mode.CUSTOM) custom(page);
        else if (choices.mode != JobSpec.Mode.BOARD && choices.mode != JobSpec.Mode.UNIFORM) compatibility(page);
    }

    private void group(LinearLayout page, int title) {
        ink.gap(page, 20);
        page.addView(ink.heading(say(title)));
        ink.gap(page, 10);
    }

    private void board(LinearLayout page) {
        ink.gap(page, 6);
        page.addView(ink.small(say(choices.mode == JobSpec.Mode.FAST ? R.string.fast_limit : R.string.board_limit)));
        ink.gap(page, 8);
        var labels = new ArrayList<String>();
        int selected = -1;
        for (int i = 0; i < BOARDS.length; i++) {
            labels.add(UiLocale.bytes(app, BOARDS[i] * 1_000_000L));
            if (BOARDS[i] == choices.boardMB) selected = i;
        }
        page.addView(ink.segments(labels, selected, index -> {
            choices.boardMB = BOARDS[index];
            refresh();
        }));
        ink.gap(page, 16);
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
        var controls = new ArrayList<>(List.of(say(R.string.constant_quality), say(R.string.average_bitrate)));
        // SVT-AV1 has no dependable constant bitrate for files.
        boolean steady = choices.codec != Recipe.Codec.AV1;
        if (steady) controls.add(say(R.string.constant_bitrate));
        choices.constantRate &= steady;
        page.addView(ink.segments(controls, choices.videoKbps == 0 ? 0 : choices.constantRate ? 2 : 1, index -> {
            if (index == 0) choices.videoKbps = 0;
            else if (choices.videoKbps == 0) choices.videoKbps = 1200;
            choices.constantRate = index == 2;
            refresh();
        }));
        ink.gap(page, 6);
        page.addView(ink.small(say(choices.videoKbps == 0 ? R.string.constant_quality_detail
                : choices.constantRate ? R.string.constant_bitrate_detail : R.string.average_bitrate_detail)));
        ink.gap(page, 12);
        if (choices.videoKbps == 0) quality(page);
        else number(page, R.string.video_bitrate, choices.videoKbps, 50, 60_000, value -> choices.videoKbps = value);

        ink.gap(page, 22);
        ink.choice(page, say(R.string.denoise), say(R.string.denoise_detail), true, choices.denoise, true, () -> {
            choices.denoise = !choices.denoise;
            refresh();
        });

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
