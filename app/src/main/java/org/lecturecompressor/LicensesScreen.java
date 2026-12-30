package org.lecturecompressor;

import android.os.FileUtils;
import android.util.Log;
import android.view.View;
import android.widget.LinearLayout;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** The licence texts shipped with the app, one at a time. */
final class LicensesScreen extends Screen {
    private static final String FOLDER = "licenses";
    private String open = "";

    LicensesScreen(MainActivity app) { super(app); }

    @Override CharSequence title() { return say(R.string.licenses); }

    @Override void build(LinearLayout page) {
        ink.rule(page);
        try {
            for (String file : app.getAssets().list(FOLDER)) {
                boolean shown = file.equals(open);
                ink.link(page, Facts.ltr(file.replaceFirst("\\.[a-z]+$", "")), null, () -> {
                    open = shown ? "" : file;
                    refresh();
                });
                if (!shown) continue;
                var text = ink.text(read(file), 13, ink.soft, false);
                text.setTextDirection(View.TEXT_DIRECTION_LTR);
                text.setTextIsSelectable(true);
                ink.pad(text, 0, 12, 0, 20);
                page.addView(text);
                ink.rule(page);
            }
        } catch (IOException error) {
            Log.e("LectureLicenses", "Licence texts are missing", error);
        }
    }

    private String read(String file) throws IOException {
        try (var in = app.getAssets().open(FOLDER + "/" + file)) {
            var text = new ByteArrayOutputStream();
            FileUtils.copy(in, text);
            return new String(text.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
