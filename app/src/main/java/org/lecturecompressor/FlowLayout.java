package org.lecturecompressor;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;

/** Places children in reading direction and starts a new line when the width runs out. */
final class FlowLayout extends ViewGroup {
    private final int gap;

    FlowLayout(Context context, int gap) {
        super(context);
        this.gap = gap;
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int limit = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED ? Integer.MAX_VALUE
                : MeasureSpec.getSize(widthSpec);
        measureChildren(MeasureSpec.makeMeasureSpec(limit, limit == Integer.MAX_VALUE
                ? MeasureSpec.UNSPECIFIED : MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
        int[] size = place(limit, false);
        setMeasuredDimension(resolveSize(size[0], widthSpec), resolveSize(size[1], heightSpec));
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        place(right - left, true);
    }

    private int[] place(int limit, boolean layout) {
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int x = 0;
        int y = 0;
        int line = 0;
        int widest = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            int width = child.getMeasuredWidth();
            if (x > 0 && x + width > limit) {
                x = 0;
                y += line + gap;
                line = 0;
            }
            if (layout) {
                int start = rtl ? limit - x - width : x;
                child.layout(start, y, start + width, y + child.getMeasuredHeight());
            }
            widest = Math.max(widest, x + width);
            x += width + gap;
            line = Math.max(line, child.getMeasuredHeight());
        }
        return new int[]{widest, y + line};
    }
}
