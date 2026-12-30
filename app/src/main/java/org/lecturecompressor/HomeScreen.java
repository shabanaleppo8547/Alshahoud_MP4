package org.lecturecompressor;

import android.widget.LinearLayout;

/** One thing to do: pick a video. */
final class HomeScreen extends Screen {
    private boolean busy;

    HomeScreen(MainActivity app) { super(app); }

    @Override CharSequence title() { return say(R.string.tab_new); }

    @Override void build(LinearLayout page) {
        ink.gap(page, 28);
        var first = ink.text(say(R.string.home_line_one), 38, ink.ink, true);
        first.setAccessibilityHeading(true);
        page.addView(first);
        page.addView(ink.marked(say(R.string.home_line_two), 38));
        ink.gap(page, 16);
        page.addView(ink.text(say(R.string.home_copy), 17, ink.soft, false));
        ink.gap(page, 32);
        page.addView(ink.primary(say(R.string.pick_video), () -> app.pickVideos(false)));
        ink.gap(page, 10);
        page.addView(ink.small(say(R.string.pick_hint)));
        ink.gap(page, 32);

        ink.rule(page);
        busy = CompressionService.busy();
        if (busy) {
            ink.link(page, say(R.string.home_running), say(R.string.home_running_detail),
                    () -> app.select(MainActivity.Tab.QUEUE));
        } else if (app.queue.firstWaiting() != null) {
            ink.link(page, say(R.string.home_stopped), say(R.string.home_stopped_detail),
                    () -> app.select(MainActivity.Tab.QUEUE));
        }
        ink.link(page, say(R.string.extract_sound), say(R.string.extract_sound_detail),
                () -> app.pickVideos(true));
        ink.gap(page, 24);
        page.addView(ink.small(say(R.string.privacy)));
    }

    @Override void tick() {
        if (busy != CompressionService.busy()) refresh();
    }
}
