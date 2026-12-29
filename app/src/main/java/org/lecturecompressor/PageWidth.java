package org.lecturecompressor;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;

/** Keeps lines readable on tablets and in landscape: its only child is centred and never too wide. */
final class PageWidth extends FrameLayout {
    private final int limit;

    PageWidth(Context context, View child, int limit) {
        super(context);
        this.limit = limit;
        addView(child, new LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        var params = (LayoutParams) getChildAt(0).getLayoutParams();
        params.width = MeasureSpec.getSize(widthSpec) > limit ? limit : LayoutParams.MATCH_PARENT;
        super.onMeasure(widthSpec, heightSpec);
    }
}
