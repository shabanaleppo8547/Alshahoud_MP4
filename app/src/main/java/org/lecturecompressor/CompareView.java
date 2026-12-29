package org.lecturecompressor;

import android.annotation.SuppressLint;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * Two pictures of the same instant. Either both are shown next to each other, or one covers the
 * other up to a line that can be dragged. Zoom and position always apply to both.
 */
final class CompareView extends View {
    private static final float MAX_ZOOM = 10;
    private final Ink ink;
    private final CharSequence beforeLabel;
    private final CharSequence afterLabel;
    private final Paint picture = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF target = new RectF();
    private final ScaleGestureDetector pinch;
    private final GestureDetector touch;
    private Bitmap before;
    private Bitmap after;
    private boolean wipe = true;
    /** Share of the width, from the reading start, that shows the original. */
    private float divider = 0.5f;
    private boolean dragging;
    private float zoom = 1;
    /** Centre of the visible part, as a share of the picture. */
    private float centerX = 0.5f;
    private float centerY = 0.5f;

    CompareView(Ink ink) {
        super(ink.context);
        this.ink = ink;
        beforeLabel = ink.context.getText(R.string.original);
        afterLabel = ink.context.getText(R.string.compressed);
        setContentDescription(ink.context.getText(R.string.compare_description));
        setFocusable(true);
        paint.setTypeface(ink.context.getResources().getFont(R.font.plex_semibold));
        paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12,
                getResources().getDisplayMetrics()));
        pinch = new ScaleGestureDetector(ink.context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector gesture) {
                zoom(zoom * gesture.getScaleFactor());
                return true;
            }
        });
        touch = new GestureDetector(ink.context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) {
                dragging = wipe && Math.abs(event.getX() - dividerX()) < ink.dp(28);
                getParent().requestDisallowInterceptTouchEvent(dragging || zoom > 1);
                return true;
            }
            @Override public boolean onScroll(MotionEvent from, MotionEvent to, float dx, float dy) {
                if (pinch.isInProgress()) return true;
                if (dragging || wipe && zoom == 1 && Math.abs(dx) > Math.abs(dy)) {
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    moveDivider(share(to.getX()));
                } else if (zoom > 1) {
                    move(dx, dy);
                }
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if (zoom > 1) {
                    fit();
                    return true;
                }
                // Come closer to the writing that was tapped.
                float width = pane();
                float x = wipe || !beside() ? event.getX() : event.getX() % (width + gap());
                float y = wipe || beside() ? event.getY() : event.getY() % (height() + gap());
                place(0, 0, width, height());
                centerX = (x - target.left) / target.width();
                centerY = (y - target.top) / target.height();
                zoom(3);
                return true;
            }
        });
    }

    void show(Bitmap original, Bitmap compressed) {
        before = original;
        after = compressed;
        requestLayout();
        invalidate();
    }

    void wipe(boolean value) {
        wipe = value;
        requestLayout();
        invalidate();
    }

    void zoomBy(float factor) { zoom(zoom * factor); }

    void fit() {
        zoom = 1;
        centerX = 0.5f;
        centerY = 0.5f;
        invalidate();
    }

    private void zoom(float value) {
        zoom = Math.max(1, Math.min(MAX_ZOOM, value));
        clamp();
        invalidate();
    }

    private void move(float dx, float dy) {
        place(0, 0, pane(), height());
        centerX += dx / target.width();
        centerY += dy / target.height();
        clamp();
        invalidate();
    }

    /** The picture may not be pushed away from an edge it reaches past. */
    private void clamp() {
        if (before == null || getWidth() == 0) return;
        place(0, 0, pane(), height());
        float halfX = Math.min(0.5f, pane() / target.width() / 2);
        float halfY = Math.min(0.5f, height() / target.height() / 2);
        centerX = Math.max(halfX, Math.min(1 - halfX, centerX));
        centerY = Math.max(halfY, Math.min(1 - halfY, centerY));
    }

    private void moveDivider(float value) {
        divider = Math.max(0, Math.min(1, value));
        invalidate();
    }

    private boolean rtl() { return getLayoutDirection() == LAYOUT_DIRECTION_RTL; }
    private float share(float x) { return rtl() ? 1 - x / getWidth() : x / getWidth(); }
    private float dividerX() { return getWidth() * (rtl() ? 1 - divider : divider); }

    // Two panes: beside each other for tall pictures, stacked for wide ones.
    private boolean beside() { return before != null && before.getHeight() > before.getWidth(); }
    private int gap() { return ink.dp(4); }
    private float pane() { return wipe || !beside() ? getWidth() : (getWidth() - gap()) / 2f; }
    private float height() { return wipe || beside() ? getHeight() : (getHeight() - gap()) / 2f; }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        float shape = before == null ? 9 / 16f : (float) before.getHeight() / before.getWidth();
        float height = width * shape;
        if (!wipe) height = beside() ? height / 2 : height * 2 + gap();
        // A little higher than the picture needs, so that zooming shows more of it.
        else height = Math.max(height, width * 0.7f);
        int limit = Math.round(getResources().getDisplayMetrics().heightPixels * 0.62f);
        setMeasuredDimension(width, Math.max(ink.dp(120), Math.min(limit, Math.round(height))));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) { clamp(); }

    /** Puts the picture's rectangle for a pane into {@link #target}. */
    private void place(float left, float top, float width, float height) {
        float scale = Math.min(width / before.getWidth(), height / before.getHeight()) * zoom;
        float w = before.getWidth() * scale;
        float h = before.getHeight() * scale;
        float x = left + width / 2 - centerX * w;
        float y = top + height / 2 - centerY * h;
        target.set(x, y, x + w, y + h);
    }

    private void draw(Canvas canvas, Bitmap bitmap, float left, float top, float width, float height) {
        canvas.save();
        canvas.clipRect(left, top, left + width, top + height);
        place(left, top, width, height);
        canvas.drawBitmap(bitmap, null, target, picture);
        canvas.restore();
    }

    @Override protected void onDraw(Canvas canvas) {
        canvas.drawColor(ink.wash);
        if (before == null || after == null) return;
        float width = pane();
        float height = height();
        if (!wipe) {
            boolean beside = beside();
            float next = beside ? width + gap() : 0;
            draw(canvas, before, beside && rtl() ? next : 0, 0, width, height);
            draw(canvas, after, beside && !rtl() ? next : 0, beside ? 0 : height + gap(), width, height);
            label(canvas, beforeLabel, beside && rtl() ? next : 0, 0, width, true);
            label(canvas, afterLabel, beside && !rtl() ? next : 0, beside ? 0 : height + gap(), width, true);
            return;
        }
        float line = dividerX();
        draw(canvas, after, 0, 0, width, height);
        canvas.save();
        canvas.clipRect(rtl() ? line : 0, 0, rtl() ? width : line, height);
        canvas.drawColor(ink.wash);
        draw(canvas, before, 0, 0, width, height);
        canvas.restore();
        label(canvas, beforeLabel, 0, 0, width, true);
        label(canvas, afterLabel, 0, 0, width, false);
        paint.setColor(ink.onMarker);
        canvas.drawRect(line - ink.dp(2), 0, line + ink.dp(2), height, paint);
        paint.setColor(ink.marker);
        canvas.drawRect(line - ink.dp(1), 0, line + ink.dp(1), height, paint);
        float knob = height / 2;
        paint.setColor(ink.onMarker);
        canvas.drawCircle(line, knob, ink.dp(17), paint);
        paint.setColor(ink.marker);
        canvas.drawCircle(line, knob, ink.dp(15.5f), paint);
        paint.setColor(ink.onMarker);
        for (int i = -1; i <= 1; i++) {
            float x = line + i * ink.dp(5);
            canvas.drawRect(x - ink.dp(0.75f), knob - ink.dp(5), x + ink.dp(0.75f), knob + ink.dp(5), paint);
        }
    }

    private void label(Canvas canvas, CharSequence text, float left, float top, float width, boolean atStart) {
        String value = text.toString();
        float length = paint.measureText(value);
        boolean onLeft = atStart != rtl();
        float x = onLeft ? left + ink.dp(8) : left + width - length - ink.dp(20);
        var metrics = paint.getFontMetrics();
        float height = metrics.descent - metrics.ascent + ink.dp(2);
        paint.setColor(0xD917211D);
        canvas.drawRoundRect(x, top + ink.dp(8), x + length + ink.dp(12), top + ink.dp(8) + height,
                ink.dp(3), ink.dp(3), paint);
        paint.setColor(0xFFF0EFE6);
        canvas.drawText(value, x + ink.dp(6), top + ink.dp(9) - metrics.ascent, paint);
    }

    // Zooming and the line have buttons and accessibility actions of their own.
    @SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent event) {
        if (before == null) return false;
        if (event.getPointerCount() > 1) {
            dragging = false;
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        pinch.onTouchEvent(event);
        touch.onTouchEvent(event);
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (!wipe) return;
        info.setClassName(android.widget.SeekBar.class.getName());
        info.setRangeInfo(AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT, 0, 100, divider * 100));
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }

    @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
        boolean forward = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
        if (wipe && (forward || action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            moveDivider(divider + (forward ? 0.1f : -0.1f));
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }
}
