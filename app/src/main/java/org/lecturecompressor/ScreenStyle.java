package org.lecturecompressor;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

final class ScreenStyle {
    final Context context;
    final int background, surface, text, secondary, accent, tint, border, warning, warningBackground;
    final int hero = 0xff073f38;
    final int heroText = 0xffe9fff8;
    final int pale = 0xffb5d8ce;
    final boolean dark;

    ScreenStyle(Context context, boolean dark) {
        this.context = context;
        this.dark = dark;
        background = dark ? 0xff101b19 : 0xfff2f6f4;
        surface = dark ? 0xff192723 : 0xffffffff;
        text = dark ? 0xffe9f5f0 : 0xff132923;
        secondary = dark ? 0xffa9c2b8 : 0xff4c655c;
        accent = dark ? 0xff75e3cb : 0xff006b59;
        tint = dark ? 0xff243e36 : 0xffdbf3e9;
        border = dark ? 0xff344842 : 0xffdce7e1;
        warning = dark ? 0xffffd090 : 0xff744309;
        warningBackground = dark ? 0xff3a2e21 : 0xfffff2db;
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    LinearLayout column() {
        var column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    LinearLayout row() {
        var row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    TextView text(CharSequence content, float size, int color, boolean bold) {
        var view = new TextView(context);
        view.setText(content);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        view.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        view.setLineSpacing(dp(2), 1);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    void pad(View view, int start, int top, int end, int bottom) {
        view.setPaddingRelative(dp(start), dp(top), dp(end), dp(bottom));
    }

    void gap(LinearLayout parent, int height) {
        var separator = new View(context);
        parent.addView(separator, new LinearLayout.LayoutParams(1, dp(height)));
    }

    void line(LinearLayout parent) {
        var line = new View(context);
        line.setBackgroundColor(border);
        parent.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    GradientDrawable shape(int color, int radius, int stroke) {
        var shape = new GradientDrawable();
        shape.setCornerRadius(dp(radius));
        shape.setColor(color);
        if (stroke != 0) shape.setStroke(dp(1), stroke);
        return shape;
    }

    LinearLayout card() {
        var card = column();
        card.setBackground(shape(surface, 20, border));
        pad(card, 16, 14, 16, 14);
        return card;
    }

    TextView button(CharSequence label, boolean primary, Runnable action) {
        return button(label, primary ? accent : tint, primary ? (dark ? 0xff092e26 : Color.WHITE) : accent,
                action);
    }

    TextView button(CharSequence label, int fill, int foreground, Runnable action) {
        var button = new TextView(context) {
            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                info.setClassName(android.widget.Button.class.getName());
            }
        };
        button.setText(label);
        button.setTextSize(15);
        button.setTextColor(foreground);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(50));
        pad(button, 14, 8, 14, 8);
        clickable(button, fill, 14, action);
        return button;
    }

    void clickable(View view, int fill, int radius, Runnable action) {
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22007861),
                shape(fill, radius, 0), shape(Color.WHITE, radius, 0)));
        view.setFocusable(true);
        view.setOnClickListener(v -> action.run());
    }

    void addWeighted(LinearLayout row, View view, boolean spacer) {
        var params = new LinearLayout.LayoutParams(0, -2, 1);
        if (spacer) params.setMarginEnd(dp(8));
        row.addView(view, params);
    }

    Icon icon(String symbol, int color) {
        return new Icon(context, symbol, color);
    }

    @android.annotation.SuppressLint("ViewConstructor") // Constructed in code with an icon and color.
    static final class Icon extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final String symbol;
        Icon(Context context, String symbol, int color) {
            super(context);
            this.symbol = symbol;
            paint.setColor(color);
            paint.setStrokeWidth(1.65f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStyle(Paint.Style.STROKE);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float dimension = Math.min(getWidth(), getHeight());
            canvas.save();
            canvas.translate((getWidth() - dimension) / 2f, (getHeight() - dimension) / 2f);
            canvas.scale(dimension / 24, dimension / 24);
            switch (symbol) {
                case "home" -> {
                    path(canvas, 3, 10, 12, 3, 21, 10, 20, 10, 20, 21, 14, 21, 14, 15,
                            10, 15, 10, 21, 4, 21, 4, 10);
                }
                case "tools" -> {
                    path(canvas, 4, 5, 20, 5);
                    path(canvas, 4, 12, 20, 12);
                    path(canvas, 4, 19, 20, 19);
                    ring(canvas, 8, 5);
                    ring(canvas, 15, 12);
                    ring(canvas, 10, 19);
                }
                case "queue" -> {
                    path(canvas, 4, 6, 6, 6); path(canvas, 10, 6, 20, 6);
                    path(canvas, 4, 12, 6, 12); path(canvas, 10, 12, 20, 12);
                    path(canvas, 4, 18, 6, 18); path(canvas, 10, 18, 17, 18);
                }
                case "history" -> {
                    canvas.drawArc(4, 4, 21, 21, 205, 310, false, paint);
                    path(canvas, 3, 5, 3, 10, 8, 10); path(canvas, 12, 8, 12, 13, 16, 15);
                }
                case "settings" -> {
                    canvas.drawCircle(12, 12, 3, paint);
                    path(canvas, 9, 3, 15, 3, 15, 6, 18, 7, 20, 6, 22, 10, 20, 12, 22, 14,
                            20, 18, 18, 17, 15, 18, 15, 21, 9, 21, 9, 18, 6, 17, 4, 18, 2, 14,
                            4, 12, 2, 10, 4, 6, 6, 7, 9, 6, 9, 3);
                }
                case "trim" -> {
                    canvas.drawCircle(5, 5, 2.6f, paint); canvas.drawCircle(5, 19, 2.6f, paint);
                    path(canvas, 7, 7, 20, 20); path(canvas, 7, 17, 20, 4);
                }
                case "silent" -> {
                    path(canvas, 3, 9, 7, 9, 13, 4, 13, 20, 7, 15, 3, 15, 3, 9);
                    path(canvas, 16, 10, 21, 15); path(canvas, 21, 10, 16, 15);
                }
                case "audio" -> {
                    path(canvas, 9, 17, 9, 5, 20, 3, 20, 14);
                    canvas.drawOval(3, 15, 9, 21, paint);
                    canvas.drawOval(14, 12, 20, 18, paint);
                }
                case "convert" -> {
                    path(canvas, 4, 8, 20, 8, 16, 4); path(canvas, 20, 16, 4, 16, 8, 20);
                }
                case "lock" -> {
                    canvas.drawRoundRect(4, 10, 20, 21, 3, 3, paint);
                    canvas.drawArc(8, 3, 16, 13, 180, 180, false, paint);
                    canvas.drawCircle(12, 15, 1, paint);
                }
                default -> {
                    canvas.drawRoundRect(2, 3, 22, 18, 3, 3, paint);
                    path(canvas, 10, 7, 16, 10.5f, 10, 14, 10, 7);
                    path(canvas, 8, 22, 16, 22); path(canvas, 12, 18, 12, 22);
                }
            }
            canvas.restore();
        }

        private void ring(Canvas canvas, float x, float y) {
            canvas.drawCircle(x, y, 2.5f, paint);
        }

        private void path(Canvas canvas, float... coordinates) {
            var path = new Path();
            path.moveTo(coordinates[0], coordinates[1]);
            for (int i = 2; i < coordinates.length; i += 2) {
                path.lineTo(coordinates[i], coordinates[i + 1]);
            }
            canvas.drawPath(path, paint);
        }
    }
}
