package org.lecturecompressor;

import android.text.InputType;
import android.widget.LinearLayout;

/** Name and folder of the new file. The original always stays where it is. */
final class SaveScreen extends Screen {
    private final Session session;
    private final Choices choices;

    SaveScreen(MainActivity app) {
        super(app);
        session = app.session;
        choices = session.choices;
    }

    @Override CharSequence title() { return say(R.string.saving_to); }

    @Override void build(LinearLayout page) {
        page.addView(ink.heading(say(R.string.folder)));
        ink.gap(page, 8);
        ink.rule(page);
        boolean standard = choices.destination.isEmpty();
        ink.choice(page, say(R.string.default_folder), say(R.string.default_folder_detail), false, standard, true, () -> {
            choices.destination = "";
            Grants.useDefaultFolder(app);
            refresh();
        });
        ink.choice(page, standard ? say(R.string.other_folder) : Facts.folder(app, choices.destination),
                say(R.string.other_folder_detail), false, !standard, true, app::pickFolder);
        if (session.drafts.size() == 1) {
            ink.gap(page, 24);
            page.addView(ink.heading(say(R.string.file_name)));
            ink.gap(page, 10);
            var field = ink.field(choices.name, say(R.string.file_name_hint), InputType.TYPE_CLASS_TEXT);
            field.setContentDescription(say(R.string.file_name));
            Ink.onText(field, text -> choices.name = text.trim());
            page.addView(field, new LinearLayout.LayoutParams(-1, -2));
        }
        ink.gap(page, 20);
        page.addView(ink.small(say(R.string.original_kept)));
    }
}
