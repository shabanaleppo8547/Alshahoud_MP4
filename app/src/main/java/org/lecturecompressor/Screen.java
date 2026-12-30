package org.lecturecompressor;

import android.view.View;
import android.widget.LinearLayout;

/** One page. Its views are rebuilt from its own state whenever it is shown or changes. */
abstract class Screen {
    final MainActivity app;
    final Ink ink;
    /** Kept by the activity while other pages are on top. */
    int scrollY;

    Screen(MainActivity app) {
        this.app = app;
        ink = app.ink;
    }

    /** Shown in the bar on top; tabs show it large. */
    abstract CharSequence title();
    abstract void build(LinearLayout page);

    /** Stays at the bottom while the page scrolls; null for none. */
    View footer() { return null; }

    /** Called about every 700 ms while the page is visible. */
    void tick() {}

    /** The page went out of sight, for good or for now. Players and pending work stop here. */
    void hidden() {}

    final void refresh() { app.refresh(this); }
    final CharSequence say(int id) { return app.getText(id); }
    final String say(int id, Object... values) { return app.getString(id, values); }
}
