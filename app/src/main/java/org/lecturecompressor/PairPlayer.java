package org.lecturecompressor;

import android.net.Uri;
import android.widget.Button;
import android.widget.LinearLayout;

import java.util.List;

/** The original and the compressed video playing the same moment together, one of them audible. */
final class PairPlayer extends LinearLayout {
    /** @param startMs where this version shows the common moment */
    record Clip(Uri uri, int width, int height, long startMs) {}

    private final Ink ink;
    private final VideoPane before;
    private final VideoPane after;
    private final Clip first;
    private final Clip second;
    private final long lengthMs;
    private final LinearLayout sound;
    private final Button play;
    private final LinearLayout message;
    private boolean hearAfter = true;
    private boolean started;
    private final Runnable stop = this::rewind;

    PairPlayer(Ink ink, Clip original, Clip compressed, long lengthMs) {
        super(ink.context);
        this.ink = ink;
        this.lengthMs = lengthMs;
        first = original;
        second = compressed;
        setOrientation(VERTICAL);
        before = pane(original);
        after = pane(compressed);
        // Wide pictures go under each other, tall ones next to each other, to stay as large as possible.
        boolean tall = original.height() > original.width();
        var pictures = tall ? ink.row() : ink.column();
        add(pictures, tall, R.string.original, before);
        if (tall) ink.gapAcross(pictures, 8);
        else ink.gap(pictures, 12);
        add(pictures, tall, R.string.compressed, after);
        addView(pictures);
        ink.gap(this, 12);
        play = ink.secondary(ink.context.getText(R.string.play_both), this::toggle);
        Ink.enable(play, false);
        addView(play, new LayoutParams(-1, -2));
        ink.gap(this, 16);
        addView(ink.small(ink.context.getText(R.string.hear)));
        ink.gap(this, 6);
        sound = ink.column();
        addView(sound);
        message = ink.column();
        addView(message, new LayoutParams(-1, -2));
        chooseSound();
    }

    private void add(LinearLayout pictures, boolean tall, int label, VideoPane pane) {
        var cell = ink.column();
        cell.addView(ink.small(ink.context.getText(label)));
        ink.gap(cell, 4);
        cell.addView(pane, new LayoutParams(-1, -2));
        pictures.addView(cell, tall ? new LayoutParams(0, -2, 1) : new LayoutParams(-1, -2));
    }

    private VideoPane pane(Clip clip) {
        return new VideoPane(ink, clip.uri(), clip.width(), clip.height(), clip.startMs(), new VideoPane.Listener() {
            @Override public void ready() { Ink.enable(play, before.ready() && after.ready()); }
            @Override public void ended() { rewind(); }
            @Override public void failed() {
                rewind();
                Ink.enable(play, false);
                message.removeAllViews();
                ink.notice(message, ink.context.getText(R.string.cannot_play), true);
            }
        });
    }

    private void chooseSound() {
        before.audible(!hearAfter);
        after.audible(hearAfter);
        sound.removeAllViews();
        sound.addView(ink.segments(List.of(ink.context.getText(R.string.original),
                ink.context.getText(R.string.compressed)), hearAfter ? 1 : 0, index -> {
            hearAfter = index == 1;
            chooseSound();
        }));
    }

    private void toggle() {
        if (started) {
            pause();
            return;
        }
        before.play();
        after.play();
        started = true;
        play.setText(R.string.pause);
        postDelayed(stop, Math.max(200, lengthMs - (after.position() - second.startMs())));
    }

    void pause() {
        removeCallbacks(stop);
        before.pause();
        after.pause();
        started = false;
        play.setText(R.string.play_both);
    }

    private void rewind() {
        pause();
        before.seek(first.startMs());
        after.seek(second.startMs());
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(stop);
        super.onDetachedFromWindow();
    }
}
