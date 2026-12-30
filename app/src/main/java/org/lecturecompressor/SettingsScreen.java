package org.lecturecompressor;

import android.content.pm.PackageManager;
import android.widget.LinearLayout;

import java.util.List;

/** Appearance, language and what the app is made of. */
final class SettingsScreen extends Screen {
    private static final List<String> THEMES = List.of("system", "light", "dark");
    private static final List<String> LANGUAGES = List.of("ar", "en");

    SettingsScreen(MainActivity app) { super(app); }

    @Override CharSequence title() { return say(R.string.settings); }

    @Override void build(LinearLayout page) {
        var saved = UiLocale.preferences(app);
        page.addView(ink.heading(say(R.string.theme)));
        ink.gap(page, 10);
        page.addView(ink.segments(List.of(say(R.string.theme_system), say(R.string.theme_light),
                say(R.string.theme_dark)), THEMES.indexOf(saved.getString("theme", "system")),
                index -> change("theme", THEMES.get(index))));
        ink.gap(page, 28);
        page.addView(ink.heading(say(R.string.language)));
        ink.gap(page, 10);
        page.addView(ink.segments(List.of(say(R.string.language_ar), say(R.string.language_en)),
                LANGUAGES.indexOf(saved.getString("language", "ar")), index -> change("language", LANGUAGES.get(index))));
        ink.gap(page, 28);
        page.addView(ink.heading(say(R.string.heat_title)));
        ink.gap(page, 10);
        page.addView(ink.segments(List.of(say(R.string.heat_warn), say(R.string.heat_early)),
                "early".equals(saved.getString(CompressionService.HEAT_STOP, "warn")) ? 1 : 0,
                index -> change(CompressionService.HEAT_STOP, index == 1 ? "early" : "warn")));
        ink.gap(page, 8);
        page.addView(ink.small(say(R.string.heat_detail)));
        ink.gap(page, 16);
        page.addView(ink.heading(say(R.string.heat_resume_title)));
        ink.gap(page, 10);
        page.addView(ink.segments(List.of(say(R.string.heat_manual), say(R.string.heat_auto)),
                "auto".equals(saved.getString(CompressionService.HEAT_RESUME, "manual")) ? 1 : 0,
                index -> change(CompressionService.HEAT_RESUME, index == 1 ? "auto" : "manual")));
        ink.gap(page, 28);
        page.addView(ink.heading(say(R.string.about)));
        ink.gap(page, 8);
        page.addView(ink.body(say(R.string.about_copy)));
        ink.gap(page, 8);
        page.addView(ink.small(say(R.string.privacy)));
        ink.gap(page, 8);
        page.addView(ink.small(say(R.string.version, Facts.ltr(version()))));
        ink.gap(page, 16);
        ink.rule(page);
        ink.link(page, say(R.string.licenses), say(R.string.licenses_detail), () -> app.push(new LicensesScreen(app)));
    }

    private void change(String key, String value) {
        UiLocale.preferences(app).edit().putString(key, value).apply();
        app.recreate();
    }

    private String version() {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
