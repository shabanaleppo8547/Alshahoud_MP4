package org.lecturecompressor;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** The round or square mark in front of an option; the marker colour fills the chosen one. */
final class ChoiceMark extends Drawable {
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sign = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tick = new Path();
    private final boolean square;
    private final boolean selected;

    ChoiceMark(Ink ink, boolean square, boolean selected) {
        this.square = square;
        this.selected = selected;
        fill.setColor(ink.marker);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(ink.dp(1.75f));
        line.setColor(selected ? ink.ink : ink.soft);
        sign.setStyle(square ? Paint.Style.STROKE : Paint.Style.FILL);
        sign.setStrokeWidth(ink.dp(2.25f));
        sign.setStrokeCap(Paint.Cap.ROUND);
        sign.setStrokeJoin(Paint.Join.ROUND);
        sign.setColor(ink.onMarker);
    }

    @Override public void draw(Canvas canvas) {
        var box = getBounds();
        float inset = line.getStrokeWidth() / 2;
        float left = box.left + inset;
        float top = box.top + inset;
        float size = Math.min(box.width(), box.height()) - 2 * inset;
        if (square) {
            float corner = size * 0.18f;
            if (selected) canvas.drawRoundRect(left, top, left + size, top + size, corner, corner, fill);
            canvas.drawRoundRect(left, top, left + size, top + size, corner, corner, line);
            if (selected) {
                tick.rewind();
                tick.moveTo(left + size * 0.25f, top + size * 0.52f);
                tick.lineTo(left + size * 0.44f, top + size * 0.70f);
                tick.lineTo(left + size * 0.76f, top + size * 0.32f);
                canvas.drawPath(tick, sign);
            }
        } else {
            float radius = size / 2;
            if (selected) canvas.drawCircle(left + radius, top + radius, radius, fill);
            canvas.drawCircle(left + radius, top + radius, radius, line);
            if (selected) canvas.drawCircle(left + radius, top + radius, radius * 0.38f, sign);
        }
    }

    @Override public void setAlpha(int alpha) {}
    @Override public void setColorFilter(ColorFilter filter) {}
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
