package org.lecturecompressor;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.View;
import android.widget.LinearLayout;

import org.lecturecompressor.engine.Control;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.function.Supplier;

/** Ways of looking at two versions: a dragged line, both pictures, or playing them with sound. */
final class ComparePanel extends LinearLayout {
    private record Pair(Bitmap before, Bitmap after) {}

    private final MainActivity app;
    private final Ink ink;
    private final LinearLayout tabs;
    private final LinearLayout body;
    private final LinearLayout pictures;
    private final CompareView view;
    private final Supplier<PairPlayer> players;
    private PairPlayer player;
    private int way;
    private Control loading = new Control();

    /**
     * @param chooser controls under the pictures that choose the moment
     * @param players makes a player for the moment that is chosen when playing begins
     */
    ComparePanel(MainActivity app, View chooser, Supplier<PairPlayer> players) {
        super(app);
        this.app = app;
        this.players = players;
        ink = app.ink;
        setOrientation(VERTICAL);
        tabs = ink.column();
        addView(tabs);
        ink.gap(this, 12);
        body = ink.column();
        addView(body);
        view = new CompareView(ink);
        pictures = ink.column();
        pictures.addView(view, new LayoutParams(-1, -2));
        var zoom = ink.row();
        Ink.stretch(zoom, ink.plain(app.getText(R.string.zoom_in), () -> view.zoomBy(1.6f)));
        Ink.stretch(zoom, ink.plain(app.getText(R.string.zoom_out), () -> view.zoomBy(1 / 1.6f)));
        Ink.stretch(zoom, ink.plain(app.getText(R.string.zoom_fit), view::fit));
        pictures.addView(zoom);
        pictures.addView(chooser);
        ink.gap(pictures, 6);
        pictures.addView(ink.small(app.getText(R.string.compare_hint)));
        choose(0);
    }

    private void choose(int value) {
        way = value;
        tabs.removeAllViews();
        tabs.addView(ink.segments(List.of(app.getText(R.string.compare_wipe), app.getText(R.string.compare_both),
                app.getText(R.string.compare_play)), way, this::choose));
        body.removeAllViews();
        player = null;
        if (way == 2) {
            player = players.get();
            body.addView(player);
        } else {
            view.wipe(way == 0);
            body.addView(pictures);
        }
    }

    void show(File before, File after) {
        loading.cancel();
        var control = new Control();
        loading = control;
        app.prepareMedia(control, () -> new Pair(decode(before), decode(after)), pair -> {
            if (pair != null) view.show(pair.before(), pair.after());
        });
    }

    void pause() {
        if (player != null) player.pause();
    }

    private static Bitmap decode(File file) throws IOException {
        // Android refuses to draw bitmaps over about 100 MB, so very large pictures are halved.
        var bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), bounds);
        var options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / options.inSampleSize > 4096) options.inSampleSize *= 2;
        var bitmap = BitmapFactory.decodeFile(file.getPath(), options);
        if (bitmap == null) throw new IOException("Picture could not be read");
        return bitmap;
    }
}
