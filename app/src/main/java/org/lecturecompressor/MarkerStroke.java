package org.lecturecompressor;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;

/** A slightly uneven stroke: a highlighter behind ink, a chalk line under chalk. */
final class MarkerStroke extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final boolean underline;

    MarkerStroke(int color, boolean underline) {
        paint.setColor(color);
        this.underline = underline;
    }

    @Override public void draw(Canvas canvas) {
        var box = getBounds();
        float height = box.height();
        float top = box.top + height * (underline ? 0.90f : 0.58f);
        float bottom = box.top + height * (underline ? 0.99f : 0.92f);
        float slant = (bottom - top) * 0.22f;
        path.rewind();
        path.moveTo(box.left, top + slant);
        path.quadTo(box.left + box.width() * 0.4f, top - slant * 0.5f, box.right, top);
        path.lineTo(box.right - slant, bottom - slant);
        path.quadTo(box.left + box.width() * 0.6f, bottom + slant * 0.5f, box.left + slant, bottom);
        path.close();
        canvas.drawPath(path, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
