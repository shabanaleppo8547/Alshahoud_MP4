package org.lecturecompressor;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

import java.util.List;

/** The length of a video with its kept parts marked. */
final class TimelineView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Ink ink;
    private final double seconds;
    private List<double[]> ranges = List.of();

    TimelineView(Ink ink, long durationMs) {
        super(ink.context);
        this.ink = ink;
        seconds = durationMs / 1000.0;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void keep(List<double[]> value) {
        ranges = value;
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        float middle = getHeight() / 2f;
        paint.setColor(ink.soft);
        canvas.drawRect(0, middle - ink.dp(1), getWidth(), middle + ink.dp(1), paint);
        for (var range : ranges) {
            float from = place(range[0]);
            float to = place(range[1]);
            paint.setColor(ink.marker);
            canvas.drawRect(Math.min(from, to), 0, Math.max(from, to), getHeight(), paint);
            paint.setColor(ink.ink);
            canvas.drawRect(from - ink.dp(1), 0, from + ink.dp(1), getHeight(), paint);
            canvas.drawRect(to - ink.dp(1), 0, to + ink.dp(1), getHeight(), paint);
        }
    }

    private float place(double at) {
        float x = (float) (at / seconds) * getWidth();
        return getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - x : x;
    }
}
