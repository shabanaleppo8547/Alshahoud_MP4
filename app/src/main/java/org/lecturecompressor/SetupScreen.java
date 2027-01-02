package org.lecturecompressor;

import android.text.TextUtils;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import org.lecturecompressor.engine.Search;
import org.lecturecompressor.engine.Strategy;

import java.util.List;

/** The picked video, what compressing it will bring, and one button to start. */
final class SetupScreen extends Screen {
    private final Session session;
    private List<Estimator.Item> items = List.of();
    private Estimator.Item measuring;
    private ProgressBar trialBar;
    private TextView trialText;
    private boolean deferred;

    /** Seconds of work from which a charger is worth a warning. */
    private static final int LONG_WORK = 10 * 60;

    SetupScreen(MainActivity app) {
        super(app);
        session = app.session;
        session.estimator.listen(this::changed);
    }

    @Override CharSequence title() {
        return say(session.drafts.size() + session.loading > 1 ? R.string.setup_many : R.string.setup_one);
    }

    void changed() { refresh(); }

    @Override void build(LinearLayout page) {
        trialBar = null;
        trialText = null;
        measuring = null;
        items = session.items();
        session.estimator.want(session.submitted ? List.of() : items);
        deferred = session.estimator.deferred();

        if (session.loading > 0) reading(page);
        for (var name : session.rejected) {
            ink.notice(page, say(R.string.video_unreadable, Facts.name(name)), true);
        }
        if (session.drafts.isEmpty()) {
            if (session.loading == 0) {
                ink.gap(page, 20);
                page.addView(ink.secondary(say(R.string.pick_another), () -> app.pickVideos(session.choices.audioOnly())));
            }
            return;
        }
        if (session.drafts.size() == 1) single(page, session.drafts.get(0));
        else many(page);
        long seconds = 0;
        for (var item : items) {
            if (item.plan() != null) seconds += item.plan().seconds();
        }
        if (seconds > LONG_WORK && !CompressionService.charging(app)) {
            ink.gap(page, 16);
            ink.notice(page, say(R.string.plug_in, UiLocale.percent(app, CompressionService.BATTERY_STOP)), true);
        }
        ink.gap(page, 28);
        settings(page);
    }

    private void reading(LinearLayout page) {
        ink.gap(page, 8);
        page.addView(ink.body(say(R.string.reading_video)));
        ink.gap(page, 8);
        var bar = ink.progress();
        Ink.show(bar, -1);
        page.addView(bar);
        ink.gap(page, 16);
    }

    // One video

    private void single(LinearLayout page, Draft draft) {
        page.addView(picture(draft.source.name(), draft.uri.toString()), new LinearLayout.LayoutParams(-1, ink.dp(190)));
        ink.gap(page, 14);
        page.addView(ink.heading(Facts.name(draft.source.name())));
        ink.gap(page, 4);
        page.addView(ink.small(Facts.line(app, draft.source)));
        if (draft.trimmed()) {
            ink.gap(page, 4);
            page.addView(ink.small(TrimScreen.summary(app, draft)));
        }
        versionRemarks(page, draft);
        ink.gap(page, 24);
        if (items.isEmpty()) {
            ink.notice(page, say(R.string.sound_none), true);
        } else if (items.size() == 1) {
            result(page, items.get(0));
        } else {
            page.addView(ink.heading(say(R.string.versions_title)));
            ink.gap(page, 6);
            for (var item : items) line(page, item);
            total(page);
        }
    }

    /** Everything about the one file that will be made. */
    private void result(LinearLayout page, Estimator.Item item) {
        var spec = item.spec();
        var source = item.draft().source;
        var plan = item.plan();
        long after = Session.expectedBytes(app, item);
        long before = Session.originalBytes(source, spec);
        if (Session.notWorth(item) && !session.choices.force) {
            page.addView(ink.marked(say(R.string.already_small), 22));
            ink.gap(page, 8);
            page.addView(ink.body(say(R.string.already_small_detail, UiLocale.bytes(app, after))));
        } else if (after > 0) {
            boolean smaller = after < before;
            var saving = Facts.saving(app, before, after);
            page.addView(smaller ? ink.marked(saving, 28) : ink.text(saving, 24, ink.ink, true));
            ink.gap(page, 14);
            page.addView(new SizeBars(ink, say(R.string.original), before, say(R.string.expected), after));
            if (!item.measurable()) {
                ink.gap(page, 6);
                page.addView(ink.small(say(R.string.approximate)));
            }
        } else if (item.result() == null) {
            trial(page, item);
        }
        ink.gap(page, 16);
        ink.rule(page);
        table(page, item);
        remarks(page, item);
        if (plan != null) {
            ink.gap(page, 16);
            page.addView(ink.secondary(say(R.string.preview_action), () -> app.push(new PreviewScreen(app, item))));
        }
    }

    private void table(LinearLayout page, Estimator.Item item) {
        var spec = item.spec();
        var source = item.draft().source;
        var plan = item.plan();
        if (spec.mode != JobSpec.Mode.AUDIO) {
            ink.fact(page, say(R.string.resolution), Facts.change(app, Facts.size(source.width(), source.height()),
                    Facts.size(Facts.outputSize(spec, source, plan))));
            String codec = Facts.codec(spec, source, plan);
            String original = Facts.ltr(UiLocale.codec(source.videoCodec()));
            ink.fact(page, say(R.string.codec), codec == null ? original : Facts.change(app, original, codec));
        }
        ink.fact(page, say(R.string.sound), Facts.sound(app, item));
        long before = Session.originalBytes(source, spec);
        long after = Session.expectedBytes(app, item);
        if (after > 0 && after < before) {
            ink.fact(page, say(R.string.space_saved), UiLocale.bytes(app, before - after));
        }
        if (plan != null) ink.fact(page, say(R.string.expected_time), Facts.span(app, plan.seconds()));
    }

    private void trial(LinearLayout page, Estimator.Item item) {
        if (deferred) {
            page.addView(ink.body(say(R.string.estimate_later)));
            return;
        }
        measuring = item;
        trialText = ink.body(say(R.string.trying));
        page.addView(trialText);
        ink.gap(page, 8);
        trialBar = ink.progress();
        page.addView(trialBar);
        ink.gap(page, 8);
        page.addView(ink.small(say(R.string.trying_detail)));
        if (item.spec().mode == JobSpec.Mode.BOARD) {
            ink.gap(page, 6);
            page.addView(ink.small(say(R.string.board_ceiling, UiLocale.bytes(app, Strategy.boardBytes(
                    item.spec().targetMB, Session.keptMs(item.draft().source, item.spec()) / 1000.0)))));
        }
        tick();
    }

    /** What the trials found that the user should know before starting. */
    private void remarks(LinearLayout page, Estimator.Item item) {
        var spec = item.spec();
        var plan = item.plan();
        var result = item.result();
        if (spec.mode == JobSpec.Mode.LOSSLESS) ink.notice(page, say(R.string.lossless_warning), false);
        if (result != null && plan == null) {
            unsupported(page, item, result.unsupported());
            return;
        }
        if (plan == null) return;
        if (plan.recipe() != null && plan.recipe().toneMapped(item.draft().info)) {
            ink.notice(page, say(R.string.hdr_converted), false);
        }
        if (spec.mode == JobSpec.Mode.BOARD) {
            if (plan.degrades()) {
                double halfHours = Session.keptMs(item.draft().source, spec) / 1_800_000.0;
                int better = (int) Math.ceil(plan.qualityBytes() / halfHours / 50_000_000) * 50;
                ink.notice(page, say(R.string.board_tight, UiLocale.bytes(app, better * 1_000_000L)), true);
                ink.gap(page, 8);
                page.addView(ink.secondary(say(R.string.use_size, UiLocale.bytes(app, better * 1_000_000L)), () -> {
                    session.choices.boardMB = better;
                    refresh();
                }));
            } else if (!plan.floorMet()) {
                ink.notice(page, say(R.string.floor_missed), true);
            }
        } else if (spec.mode == JobSpec.Mode.TARGET) {
            if (plan.degrades()) {
                int better = (int) Math.ceil(plan.qualityBytes() * 1.04 / 1_000_000);
                ink.notice(page, say(R.string.target_degrades, UiLocale.bytes(app, spec.targetMB * 1_000_000L),
                        UiLocale.bytes(app, better * 1_000_000L)), true);
                ink.gap(page, 8);
                page.addView(ink.secondary(say(R.string.use_size, UiLocale.bytes(app, better * 1_000_000L)), () -> {
                    session.choices.targetMB = better;
                    refresh();
                }));
            } else if (plan.bytes() < spec.targetMB * 970_000L) {
                ink.notice(page, say(R.string.target_generous), false);
            }
        } else if (!plan.floorMet() && spec.mode != JobSpec.Mode.UNIFORM && spec.mode != JobSpec.Mode.CUSTOM) {
            ink.notice(page, say(R.string.floor_missed), true);
        }
    }

    private void unsupported(LinearLayout page, Estimator.Item item, String reason) {
        switch (reason) {
            case "hdr" -> {
                ink.notice(page, say(R.string.hdr_unsupported), true);
                ink.gap(page, 8);
                if (item.spec().compat == Search.Compat.H264_ONLY && Engines.device().tenBit()) {
                    page.addView(ink.secondary(say(R.string.allow_hevc), () -> {
                        session.choices.compat = Search.Compat.HEVC;
                        refresh();
                    }));
                    ink.gap(page, 8);
                }
                page.addView(ink.secondary(say(R.string.use_fast), () -> {
                    session.choices.mode = JobSpec.Mode.FAST;
                    refresh();
                }));
            }
            case "target" -> ink.notice(page, say(R.string.target_impossible), true);
            case "codec" -> ink.notice(page, say(R.string.codec_impossible), true);
            default -> ink.notice(page, say(R.string.estimate_failed), false);
        }
    }

    // Several files

    private void many(LinearLayout page) {
        total(page);
        for (var draft : List.copyOf(session.drafts)) {
            ink.gap(page, 20);
            var row = ink.row();
            var size = new LinearLayout.LayoutParams(ink.dp(96), ink.dp(60));
            size.setMarginEnd(ink.dp(14));
            row.addView(picture(draft.source.name(), draft.uri.toString()), size);
            var words = ink.column();
            var name = ink.text(Facts.name(draft.source.name()), 16, ink.ink, true);
            name.setMaxLines(2);
            name.setEllipsize(TextUtils.TruncateAt.END);
            words.addView(name);
            words.addView(ink.small(Facts.line(app, draft.source)));
            if (draft.trimmed()) words.addView(ink.small(TrimScreen.summary(app, draft)));
            Ink.stretch(row, words);
            page.addView(row);
            versionRemarks(page, draft);
            ink.gap(page, 8);
            var own = session.items(draft);
            if (own.isEmpty()) ink.notice(page, say(R.string.sound_none_skipped), true);
            for (var item : own) line(page, item);
            var actions = ink.row();
            actions.addView(ink.plain(say(R.string.trim), () -> app.push(new TrimScreen(app, draft))));
            actions.addView(ink.plain(say(R.string.remove_from_batch), () -> {
                session.drafts.remove(draft);
                refresh();
            }));
            page.addView(actions);
        }
    }

    /** One of several files: what it will be and how large. */
    private void line(LinearLayout page, Estimator.Item item) {
        var spec = item.spec();
        var source = item.draft().source;
        long after = Session.expectedBytes(app, item);
        long before = Session.originalBytes(source, spec);
        String label = !spec.rendition.isEmpty() ? Facts.ltr(spec.rendition)
                : spec.mode == JobSpec.Mode.AUDIO ? app.getString(R.string.mode_audio)
                : Facts.size(Facts.outputSize(spec, source, item.plan()));
        var detail = new StringBuilder();
        if (!spec.rendition.isEmpty()) detail.append(Facts.size(Facts.outputSize(spec, source, item.plan())));
        String codec = Facts.codec(spec, source, item.plan());
        if (codec != null) detail.append(detail.length() == 0 ? "" : " · ").append(codec);
        if (item.plan() != null) {
            detail.append(" · ").append(app.getString(R.string.about_time, Facts.span(app, item.plan().seconds())));
        }
        String figure;
        if (after > 0) {
            figure = UiLocale.bytes(app, after) + " · " + Facts.saving(app, before, after);
        } else if (item.result() != null) {
            figure = say(R.string.no_estimate).toString();
        } else if (deferred) {
            figure = say(R.string.estimate_later_short).toString();
        } else {
            figure = say(session.estimator.percent(item) >= 0 ? R.string.trying_short : R.string.estimate_waiting)
                    .toString();
        }
        String text = detail.length() == 0 ? figure : detail + "\n" + figure;
        if (item.plan() != null) {
            ink.link(page, label, text, () -> app.push(new PreviewScreen(app, item)));
        } else {
            var row = ink.column();
            ink.pad(row, 0, 14, 0, 14);
            row.addView(ink.text(label, 16, ink.ink, true));
            ink.gap(row, 2);
            row.addView(ink.small(text));
            page.addView(row);
            ink.rule(page);
        }
        if (Session.notWorth(item) && !session.choices.force) {
            ink.notice(page, say(R.string.will_be_skipped), false);
            ink.gap(page, 8);
        }
        remarks(page, item);
    }

    private void total(LinearLayout page) {
        long after = 0;
        long before = 0;
        long seconds = 0;
        boolean complete = !items.isEmpty();
        for (var item : items) {
            long bytes = Session.expectedBytes(app, item);
            complete &= bytes > 0;
            after += bytes;
            if (item.plan() != null) seconds += item.plan().seconds();
        }
        for (var draft : session.drafts) before += draft.source.bytes();
        ink.gap(page, 12);
        if (!complete) {
            page.addView(ink.body(say(deferred ? R.string.estimate_later : R.string.trying_many)));
            return;
        }
        ink.fact(page, say(R.string.original_total), UiLocale.bytes(app, before));
        ink.fact(page, say(R.string.expected_total), UiLocale.bytes(app, after));
        if (seconds > 0) {
            ink.fact(page, say(R.string.expected_time), Facts.span(app, seconds));
            page.addView(ink.small(say(R.string.versions_tap)));
        }
    }

    private void versionRemarks(LinearLayout page, Draft draft) {
        var choices = session.choices;
        if (!choices.versionsApply() || choices.renditions.isEmpty()) return;
        var skipped = choices.renditions.stream().filter(value -> !value.fits(draft.source))
                .map(value -> Facts.ltr(value.label)).collect(java.util.stream.Collectors.toList());
        if (skipped.isEmpty()) return;
        ink.notice(page, say(skipped.size() == choices.renditions.size() ? R.string.versions_none_fit
                : R.string.versions_skipped, TextUtils.join(" · ", skipped)), false);
    }

    // Settings

    private void settings(LinearLayout page) {
        var choices = session.choices;
        page.addView(ink.heading(say(R.string.options)));
        ink.gap(page, 2);
        page.addView(ink.small(say(R.string.options_detail)));
        ink.gap(page, 8);
        if (!choices.audioOnly()) {
            ink.link(page, say(R.string.method), ModeScreen.summary(app, choices), () -> app.push(new ModeScreen(app)));
            if (choices.versionsApply()) {
                ink.link(page, say(R.string.versions), VersionsScreen.summary(app, choices),
                        () -> app.push(new VersionsScreen(app)));
            }
        }
        ink.link(page, say(R.string.sound), SoundScreen.summary(app, choices), () -> app.push(new SoundScreen(app)));
        if (session.drafts.size() == 1) {
            var draft = session.drafts.get(0);
            ink.link(page, say(R.string.trim), draft.trimmed() ? TrimScreen.summary(app, draft)
                    : say(R.string.trim_none), () -> app.push(new TrimScreen(app, draft)));
        }
        ink.link(page, say(R.string.saving_to), Facts.folder(app, choices.destination),
                () -> app.push(new SaveScreen(app)));
        if (items.stream().anyMatch(Session::notWorth) && items.size() > 1) {
            ink.choice(page, say(R.string.force), say(R.string.force_detail), true, choices.force, true, () -> {
                choices.force = !choices.force;
                refresh();
            });
        }
    }

    @Override View footer() {
        if (items.isEmpty()) return null;
        boolean one = items.size() == 1;
        if (one && Session.notWorth(items.get(0)) && !session.choices.force) {
            return ink.secondary(say(R.string.compress_anyway), () -> {
                session.choices.force = true;
                refresh();
            });
        }
        var label = !one ? app.getResources().getQuantityString(R.plurals.start_files, items.size(), items.size())
                : say(session.choices.audioOnly() ? R.string.start_sound : R.string.start);
        var button = ink.primary(label, this::start);
        Ink.enable(button, session.loading == 0 && !session.submitted && !(one && blocked(items.get(0))));
        return button;
    }

    /** The engine already said that it will refuse these settings. */
    private static boolean blocked(Estimator.Item item) {
        Estimator.Result result = item.result();
        return result != null && !result.unsupported().isEmpty();
    }

    private void start() {
        // Settings may have changed the list since the button was drawn.
        var chosen = session.items();
        long needed = Session.requiredBytes(app, chosen);
        long free = OutputFiles.free(app);
        Runnable go = () -> {
            app.enqueue(chosen);
            refresh();
        };
        if (free < needed) {
            app.confirm(say(R.string.space_short, UiLocale.bytes(app, needed), UiLocale.bytes(app, free)),
                    R.string.start_anyway, go);
        } else {
            go.run();
        }
    }

    private ImageView picture(String name, String uri) {
        var view = new ImageView(app);
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setBackground(ink.fill(ink.wash, Ink.SMALL));
        view.setClipToOutline(true);
        view.setContentDescription(say(R.string.picture_of, name));
        app.thumbnails.show(view, uri);
        return view;
    }

    @Override void tick() {
        // A compression that starts or ends elsewhere decides whether trials may run.
        session.estimator.advance();
        if (deferred != session.estimator.deferred()) {
            refresh();
            return;
        }
        if (measuring == null || trialBar == null) return;
        int percent = session.estimator.percent(measuring);
        Ink.show(trialBar, percent > 0 ? percent : -1);
        trialText.setText(percent > 0 ? say(R.string.trying_percent, UiLocale.percent(app, percent))
                : say(R.string.trying));
    }

    @Override void hidden() {
        // The preview needs the processor for itself, and other pages may change the settings.
        session.estimator.want(List.of());
    }
}
