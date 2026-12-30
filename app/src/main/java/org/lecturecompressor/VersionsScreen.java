package org.lecturecompressor;

import android.content.Context;
import android.widget.LinearLayout;

import java.util.stream.Collectors;

/** One file at the original size, or several qualities prepared from the same original. */
final class VersionsScreen extends Screen {
    private final Session session;
    private final Choices choices;

    /** The single video of a batch these qualities belong to, or null for all of them. */
    private final Draft only;
    private final java.util.EnumSet<Rendition> wanted;

    VersionsScreen(MainActivity app) {
        this(app, null);
    }

    VersionsScreen(MainActivity app, Draft only) {
        super(app);
        session = app.session;
        choices = session.choices;
        this.only = only;
        if (only != null && only.renditions == null) only.renditions = choices.renditions.clone();
        wanted = only != null ? only.renditions : choices.renditions;
    }

    static CharSequence summary(Context context, Choices choices) {
        if (choices.renditions.isEmpty()) return context.getText(R.string.versions_original);
        return choices.renditions.stream().map(value -> Facts.rendition(context, value.label))
                .collect(Collectors.joining(" · "));
    }

    @Override CharSequence title() { return say(R.string.versions); }

    @Override void build(LinearLayout page) {
        page.addView(ink.small(say(R.string.versions_detail)));
        ink.gap(page, 12);
        ink.rule(page);
        boolean one = only != null || session.drafts.size() == 1;
        var source = only != null ? only.source : one ? session.drafts.get(0).source : null;
        ink.choice(page, say(R.string.versions_original), one ? Facts.size(source.width(), source.height()) : null,
                false, wanted.isEmpty(), true, () -> {
                    wanted.clear();
                    refresh();
                });
        ink.gap(page, 24);
        page.addView(ink.heading(say(R.string.versions_title)));
        ink.gap(page, 8);
        ink.rule(page);
        for (var value : Rendition.values()) option(page, value, source);
        if (one && wanted.contains(Rendition.BEST) && wanted.contains(Rendition.P1080)
                && java.util.Arrays.equals(Rendition.BEST.size(source), Rendition.P1080.size(source))) {
            ink.notice(page, say(R.string.versions_same_size, Facts.size(Rendition.BEST.size(source))), false);
        }
        if (choices.mode == JobSpec.Mode.TARGET && !wanted.isEmpty()) {
            ink.notice(page, say(R.string.target_each), false);
        }
        ink.gap(page, 16);
        page.addView(ink.small(say(R.string.versions_names)));
    }

    /** @param source null when several videos are picked; then every quality is offered */
    private void option(LinearLayout page, Rendition value, SourceInfo source) {
        boolean fits = source == null || value.fits(source);
        String detail;
        if (!fits) {
            detail = say(value == Rendition.BEST ? R.string.version_best_small : R.string.version_too_large,
                    Facts.size(source.width(), source.height()));
        } else if (value == Rendition.ORIGINAL) {
            detail = source == null ? app.getString(R.string.version_original)
                    : Facts.size(source.width(), source.height()) + " · " + app.getString(R.string.version_original);
        } else if (value == Rendition.BEST) {
            detail = (source == null ? "" : Facts.size(value.size(source)) + " · ") + app.getString(R.string.version_best);
        } else {
            detail = source == null ? app.getString(use(value))
                    : Facts.size(value.size(source)) + " · " + app.getString(use(value));
        }
        ink.choice(page, Facts.rendition(app, value.label), detail, true, fits && wanted.contains(value), fits, () -> {
            if (!wanted.remove(value)) wanted.add(value);
            refresh();
        });
    }

    private static int use(Rendition value) {
        return switch (value) {
            case ORIGINAL -> R.string.version_original;
            case BEST -> R.string.version_best;
            case P1080 -> R.string.version_1080;
            case P720 -> R.string.version_720;
            case P480 -> R.string.version_480;
            case P360 -> R.string.version_360;
        };
    }
}
