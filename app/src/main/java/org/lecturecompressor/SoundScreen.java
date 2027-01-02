package org.lecturecompressor;

import android.content.Context;
import android.widget.LinearLayout;

import org.lecturecompressor.engine.MediaInfo;

import java.util.ArrayList;

/** What happens to the sound track. */
final class SoundScreen extends Screen {
    private static final int[] RATES = {48, 64, 96, 128, 192, 256};
    private final Session session;
    private final Choices choices;

    SoundScreen(MainActivity app) {
        super(app);
        session = app.session;
        choices = session.choices;
    }

    static CharSequence summary(Context context, Choices choices) {
        return switch (choices.sound()) {
            case KEEP -> context.getText(R.string.sound_keep);
            case CONVERT -> context.getString(R.string.sound_convert_asked, choices.soundKbps);
            case REMOVE -> context.getText(R.string.sound_remove);
            case ONLY -> context.getText(R.string.sound_only);
        };
    }

    @Override CharSequence title() { return say(R.string.sound); }

    @Override void build(LinearLayout page) {
        option(page, Choices.Sound.KEEP, R.string.sound_keep, say(R.string.sound_keep_detail));
        option(page, Choices.Sound.CONVERT, R.string.sound_convert, say(R.string.sound_convert_detail));
        if (choices.sound() == Choices.Sound.CONVERT) {
            var labels = new ArrayList<String>();
            int selected = -1;
            for (int i = 0; i < RATES.length; i++) {
                labels.add(say(R.string.bitrate_value, RATES[i]));
                if (RATES[i] == choices.soundKbps) selected = i;
            }
            ink.gap(page, 14);
            page.addView(ink.segments(labels, selected, index -> {
                choices.pick(Choices.Sound.CONVERT);
                choices.soundKbps = RATES[index];
                refresh();
            }));
            ink.gap(page, 14);
        }
        option(page, Choices.Sound.REMOVE, R.string.sound_remove, say(R.string.sound_remove_detail));
        option(page, Choices.Sound.ONLY, R.string.sound_only, say(R.string.sound_only_detail));
        for (var draft : session.drafts) {
            if (draft.source.hasAudio() && !draft.info.audioCopyable() && choices.sound() != Choices.Sound.REMOVE) {
                var foreign = draft.info.audio().stream().map(MediaInfo.Audio::codec)
                        .filter(codec -> !MediaInfo.copyable(codec)).findFirst().orElse(draft.source.audioCodec());
                ink.notice(page, say(R.string.sound_convert_named, Facts.name(draft.source.name()),
                        Facts.ltr(UiLocale.codec(foreign))), false);
            }
        }
    }

    private void option(LinearLayout page, Choices.Sound value, int label, CharSequence detail) {
        ink.choice(page, say(label), detail, false, choices.sound() == value, true, () -> {
            choices.pick(value);
            refresh();
        });
    }
}
