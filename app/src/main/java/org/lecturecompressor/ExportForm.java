package org.lecturecompressor;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class ExportForm {
    private final MainActivity activity;
    private final ScreenStyle style;
    private final Draft draft;
    private int height, fps, quality;
    private long start, end, cutStart, cutEnd;
    private String destination;
    private Planner.Codec codec;
    private Planner.Speed speed;
    private Planner.Mode mode;
    private TextView trimButton;

    ExportForm(MainActivity activity, Draft draft) {
        this.activity = activity;
        this.style = activity.style;
        this.draft = draft;
        var options = draft.options;
        height = options.height();
        fps = options.fps();
        quality = options.qualityPercent();
        start = options.startMs();
        end = options.endMs();
        cutStart = options.cutStartMs();
        cutEnd = options.cutEndMs();
        destination = options.destination();
        codec = options.codec();
        speed = options.speed();
        mode = options.mode();
    }

    void open() {
        var body = style.column();
        style.pad(body, 16, 9, 16, 12);
        int[] modeLabels = draft.source.hasAudio()
                ? new int[]{R.string.mode_video, R.string.mode_silent, R.string.mode_audio}
                : new int[]{R.string.mode_video, R.string.mode_silent};
        choice(body, R.string.mode, labels(modeLabels), mode.ordinal(), index -> mode = Planner.Mode.values()[index]);
        choice(body, R.string.codec, List.of(text(R.string.smart), "H.264 / AVC", "H.265 / HEVC"),
                codec.ordinal(), index -> codec = Planner.Codec.values()[index]);
        assetChoice(body, R.string.resolution, R.string.original_edge, height,
                new int[]{2160, 1440, 1080, 900, 720, 540, 480, 360, 240}, draft.source.shortEdge(),
                value -> value + "p", selected -> height = selected);
        assetChoice(body, R.string.fps, R.string.original_fps, fps,
                new int[]{60, 50, 30, 25, 24, 20, 15, 12, 10}, (int) draft.source.fps(),
                value -> activity.fps(value), selected -> fps = selected);
        choice(body, R.string.speed, labels(R.string.speed_normal, R.string.speed_fast,
                R.string.speed_detail), speed.ordinal(), index -> speed = Planner.Speed.values()[index]);
        choice(body, R.string.video_quality, labels(R.string.quality_low, R.string.quality_normal,
                R.string.quality_high), quality == 76 ? 0 : quality == 125 ? 2 : 1,
                index -> quality = new int[]{76, 100, 125}[index]);

        var videoRate = number(body, R.string.video_bitrate, R.string.number_hint, draft.options.videoKbps());
        var audioRate = new EditText(activity);
        int initialRate = draft.options.audioKbps();
        int initialQuality = initialRate == 64 ? 1 : initialRate == 128 ? 2 : initialRate == 192 ? 3 : 0;
        choice(body, R.string.audio_quality, labels(R.string.smart, R.string.audio_voice,
                R.string.audio_high, R.string.audio_best), initialQuality, index -> {
            int selected = new int[]{0, 64, 128, 192}[index];
            audioRate.setText(selected > 0 ? Integer.toString(selected) : "");
        });
        setupEdit(body, audioRate, R.string.audio_bitrate, R.string.number_hint,
                initialRate > 0 ? Integer.toString(initialRate) : "", true);
        var target = number(body, R.string.target, R.string.target_hint, draft.options.targetMB());
        body.addView(style.text(text(R.string.target_note), 12, style.secondary, false));
        style.gap(body, 10);

        trimButton = style.button(trimLabel(), false, () -> trim(false));
        body.addView(trimButton);
        style.gap(body, 5);
        var cutButton = style.button(cutLabel(), false, () -> {});
        cutButton.setOnClickListener(view -> openCut(cutButton));
        body.addView(cutButton);
        style.gap(body, 10);
        var name = new EditText(activity);
        setupEdit(body, name, R.string.output_name, R.string.output_name_hint, draft.options.name(), false);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        body.addView(style.text(text(R.string.destination), 14, style.text, true));
        var place = style.text(activity.location(destination), 13, style.secondary, false);
        body.addView(place);
        style.gap(body, 6);
        body.addView(style.button(text(R.string.output_folder), false, () ->
                activity.folder(value -> {
                    destination = value;
                    place.setText(activity.location(destination));
                })));
        style.gap(body, 5);
        body.addView(style.button(text(R.string.default_folder_action), false, () -> {
            destination = "";
            place.setText(activity.location(destination));
        }));

        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.expand_advanced)
                .setView(activity.inScroll(body)).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.apply, null).create();
        dialog.setOnDismissListener(ignored -> activity.releaseUnreferenced(destination));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            Integer video = mode == Planner.Mode.AUDIO ? Integer.valueOf(0) : inputInt(videoRate, 55, 100_000);
            Integer audio = mode == Planner.Mode.SILENT ? Integer.valueOf(0) : inputInt(audioRate, 24, 320);
            Integer size = inputInt(target, 1, 100_000);
            if (video == null || audio == null || size == null) return;
            var options = new Planner.Options(draft.options.level(), mode, codec, speed, height, fps,
                    video, audio, quality, size, start, end, cutStart, cutEnd, name.getText().toString(),
                    destination);
            try {
                Planner.plan(draft.source, options, false);
            } catch (IllegalArgumentException invalidClip) {
                activity.toast(R.string.trim_bounds);
                return;
            }
            String previousFolder = draft.options.destination();
            draft.options = options;
            activity.releaseUnreferenced(previousFolder);
            dialog.dismiss();
            activity.render(true);
        });
    }

    void quickTrim() { trim(true); }

    private String cutLabel() {
        return cutEnd == 0 ? text(R.string.cut_title)
                : activity.getString(R.string.cut_summary, UiLocale.duration(cutStart), UiLocale.duration(cutEnd));
    }

    private void openCut(TextView button) {
        var body = style.column();
        style.pad(body, 16, 8, 16, 12);
        body.addView(style.text(text(R.string.cut_help), 13, style.secondary, false));
        style.gap(body, 8);
        var from = new EditText(activity);
        setupEdit(body, from, R.string.trim_start, 0, cutEnd == 0 ? "" : timeInput(cutStart), false);
        var to = new EditText(activity);
        setupEdit(body, to, R.string.trim_end, 0, cutEnd == 0 ? "" : timeInput(cutEnd), false);
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.cut_title)
                .setView(body).setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.cut_clear, (d, which) -> {
                    cutStart = 0;
                    cutEnd = 0;
                    button.setText(cutLabel());
                }).setPositiveButton(R.string.apply, null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                long a = parseTime(from.getText().toString());
                long b = parseTime(to.getText().toString());
                long clipEnd = end > 0 ? end : draft.source.durationMs();
                if (a - start < 300 || b <= a || clipEnd - b < 300) {
                    throw new IllegalArgumentException("Cut range");
                }
                cutStart = a;
                cutEnd = b;
                button.setText(cutLabel());
                dialog.dismiss();
            } catch (IllegalArgumentException invalid) {
                to.setError(text(R.string.cut_invalid));
            }
        });
    }

    private void trim(boolean applyToDraft) {
        var body = style.column();
        style.pad(body, 16, 8, 16, 12);
        var player = activity.videoView(draft.uri, 165);
        body.addView(player);
        var playhead = style.text(UiLocale.duration(start), 14, style.accent, true);
        body.addView(playhead);
        var seek = new SeekBar(activity);
        seek.setMax(10_000);
        seek.setProgress((int) (10_000.0 * start / draft.source.durationMs()));
        body.addView(seek);
        body.addView(style.text(text(R.string.trim_hint), 12, style.secondary, false));
        var from = new EditText(activity);
        setupEdit(body, from, R.string.trim_start, 0, timeInput(start), false);
        var to = new EditText(activity);
        setupEdit(body, to, R.string.trim_end, 0,
                timeInput(end == 0 ? draft.source.durationMs() : end), false);
        var shortcuts = style.row();
        style.addWeighted(shortcuts, style.button(text(R.string.trim_use_start), false,
                () -> from.setText(timeInput(now(player, seek)))), true);
        style.addWeighted(shortcuts, style.button(text(R.string.trim_use_end), false,
                () -> to.setText(timeInput(now(player, seek)))), false);
        body.addView(shortcuts);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                long pos = draft.source.durationMs() * value / seek.getMax();
                playhead.setText(UiLocale.duration(pos));
                if (user) player.seekTo((int) Math.min(Integer.MAX_VALUE, pos));
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { player.pause(); }
            @Override public void onStopTrackingTouch(SeekBar bar) {}
        });
        var dialog = new AlertDialog.Builder(activity).setTitle(R.string.trim)
                .setView(activity.inScroll(body)).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.apply, null).create();
        dialog.setOnDismissListener(ignored -> player.stopPlayback());
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                long first = parseTime(from.getText().toString());
                long last = parseTime(to.getText().toString());
                if (first < 0 || last > draft.source.durationMs()
                        || last - first < Math.min(300, draft.source.durationMs())) {
                    throw new IllegalArgumentException("Range");
                }
                start = first;
                end = last == draft.source.durationMs() ? 0 : last;
                if (applyToDraft) {
                    var options = draft.options.withTrim(start, end);
                    Planner.plan(draft.source, options, false);
                    draft.options = options;
                    activity.render(true);
                } else {
                    trimButton.setText(trimLabel());
                }
                dialog.dismiss();
            } catch (IllegalArgumentException error) {
                to.setError(text(R.string.trim_bounds));
            }
        });
    }

    private long now(android.widget.VideoView video, SeekBar seek) {
        int position = video.getCurrentPosition();
        return position > 0 ? Math.min(position, draft.source.durationMs())
                : draft.source.durationMs() * seek.getProgress() / seek.getMax();
    }

    private String trimLabel() {
        return start == 0 && end == 0 ? text(R.string.trim)
                : activity.getString(R.string.trim_summary, UiLocale.duration(start),
                        UiLocale.duration(end == 0 ? draft.source.durationMs() : end));
    }

    private static String timeInput(long ms) {
        String time = UiLocale.duration(ms);
        return ms % 1000 == 0 ? time : time + String.format(Locale.ROOT, ".%03d", ms % 1000);
    }

    static long parseTime(String raw) {
        String input = digits(raw.trim()).replace('٫', '.').replace(',', '.');
        if (!input.matches("[0-9]+(:[0-9]+){0,2}(\\.[0-9]{1,3})?")) {
            throw new IllegalArgumentException("Time format");
        }
        String[] units = input.split(":");
        long result = 0;
        for (int i = 0; i < units.length; i++) {
            double value = Double.parseDouble(units[i]);
            if (i > 0 && value >= 60 || value > 100_000_000) throw new IllegalArgumentException("Time unit");
            result = result * 60 + Math.round(value * 1000);
        }
        return result;
    }

    private static String digits(String input) {
        StringBuilder result = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            int digit = Character.digit(c, 10);
            result.append(digit >= 0 ? (char) ('0' + digit) : c);
        }
        return result.toString();
    }

    private interface ValueLabel { String label(int value); }
    private interface Selected { void select(int index); }

    private void assetChoice(LinearLayout body, int label, int original, int current, int[] candidates,
                             int max, ValueLabel format, Selected picked) {
        var values = new ArrayList<Integer>();
        var labels = new ArrayList<String>();
        values.add(0);
        labels.add(text(R.string.smart));
        values.add(-1);
        labels.add(text(original));
        for (int candidate : candidates) {
            if (candidate > max) continue;
            values.add(candidate);
            labels.add(format.label(candidate));
        }
        choice(body, label, labels, Math.max(0, values.indexOf(current)),
                index -> picked.select(values.get(index)));
    }

    private void choice(LinearLayout body, int title, List<String> options, int index, Selected selected) {
        var caption = style.text(text(title), 14, style.text, true);
        body.addView(caption);
        var state = new int[]{index};
        TextView[] button = new TextView[1];
        button[0] = style.button(options.get(index), false, () -> {
            var labels = options.toArray(new String[0]);
            new AlertDialog.Builder(activity).setTitle(title)
                    .setSingleChoiceItems(labels, state[0], (dialog, which) -> {
                        state[0] = which;
                        button[0].setText(labels[which]);
                        button[0].setContentDescription(text(title) + ". " + labels[which]);
                        selected.select(which);
                        dialog.dismiss();
                    }).setNegativeButton(R.string.cancel, null).show();
        });
        button[0].setContentDescription(text(title) + ". " + options.get(index));
        button[0].setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        body.addView(button[0]);
        style.gap(body, 8);
    }

    private EditText number(LinearLayout body, int label, int hint, int initial) {
        var input = new EditText(activity);
        setupEdit(body, input, label, hint, initial > 0 ? Integer.toString(initial) : "", true);
        return input;
    }

    private void setupEdit(LinearLayout body, EditText input, int label, int hint, String initial, boolean numeric) {
        var caption = style.text(text(label), 14, style.text, true);
        input.setId(View.generateViewId());
        caption.setLabelFor(input.getId());
        body.addView(caption);
        input.setSingleLine(true);
        input.setTextColor(style.text);
        input.setHintTextColor(style.secondary);
        input.setTextSize(15);
        input.setBackgroundTintList(ColorStateList.valueOf(style.border));
        input.setInputType(numeric ? InputType.TYPE_CLASS_NUMBER
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (numeric) input.setTextDirection(View.TEXT_DIRECTION_LTR);
        if (hint != 0) input.setHint(hint);
        input.setText(initial);
        body.addView(input);
        style.gap(body, 8);
    }

    private Integer inputInt(EditText input, int min, int max) {
        String raw = digits(input.getText().toString().trim());
        if (raw.isEmpty()) return 0;
        try {
            int value = Integer.parseInt(raw);
            if (value >= min && value <= max) return value;
        } catch (NumberFormatException ignored) {
            // The same bounds message covers values that exceed the integer range.
        }
        input.setError(activity.getString(R.string.invalid_number, min, max));
        input.requestFocus();
        return null;
    }

    private List<String> labels(int... ids) {
        var result = new ArrayList<String>();
        for (int id : ids) result.add(text(id));
        return result;
    }

    private String text(int id) { return activity.getString(id); }
}
