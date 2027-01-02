package org.lecturecompressor;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.widget.LinearLayout;

/** Two lengths that compare the original with the result at a glance. */
final class SizeBars extends LinearLayout {
    SizeBars(Ink ink, CharSequence before, long beforeBytes, CharSequence after, long afterBytes) {
        super(ink.context);
        setOrientation(VERTICAL);
        long largest = Math.max(1, Math.max(beforeBytes, afterBytes));
        entry(ink, before, beforeBytes, (float) beforeBytes / largest, ink.soft);
        ink.gap(this, 10);
        entry(ink, after, afterBytes, (float) afterBytes / largest, ink.marker);
    }

    private void entry(Ink ink, CharSequence label, long bytes, float share, int color) {
        var words = ink.row();
        Ink.stretch(words, ink.small(label));
        words.addView(ink.text(UiLocale.bytes(getContext(), bytes), 16, ink.ink, true));
        addView(words, new LayoutParams(-1, -2));
        ink.gap(this, 4);
        addView(new Bar(ink, share, color), new LayoutParams(-1, ink.dp(8)));
    }

    private static final class Bar extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float share;
        private final float corner;

        Bar(Ink ink, float share, int color) {
            super(ink.context);
            this.share = Math.max(0.01f, share);
            corner = ink.dp(4);
            paint.setColor(color);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float length = getWidth() * share;
            float left = getLayoutDirection() == LAYOUT_DIRECTION_RTL ? getWidth() - length : 0;
            canvas.drawRoundRect(left, 0, left + length, getHeight(), corner, corner, paint);
        }
    }
}
