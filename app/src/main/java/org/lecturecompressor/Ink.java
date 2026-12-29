package org.lecturecompressor;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * The look of the app: ink on paper by day, chalk on a blackboard by night, and one marker colour
 * that points at what matters. Screens build their views only through these helpers.
 */
final class Ink {
    /** Side margin of every page. */
    static final int MARGIN = 24;
    private static final int TOUCH = 48;

    final Context context;
    final boolean dark;
    private final boolean rtl;
    final int paper;
    /** Text, icons and filled buttons. */
    final int ink;
    final int soft;
    final int rule;
    /** A barely visible fill behind fields and pictures. */
    final int wash;
    final int marker;
    /** Text on top of the marker colour, in both themes. */
    final int onMarker = 0xFF17211D;
    final int danger;
    private final Typeface regular;
    private final Typeface bold;

    Ink(Context context) {
        this.context = context;
        dark = dark(context);
        rtl = UiLocale.arabic(context);
        paper = dark ? 0xFF15201B : 0xFFFBFBF8;
        ink = dark ? 0xFFF0EFE6 : 0xFF17211D;
        soft = dark ? 0xFFA7B3AC : 0xFF56615C;
        rule = dark ? 0xFF33423B : 0xFFDCE0DB;
        wash = dark ? 0xFF1E2B25 : 0xFFF0F2EE;
        marker = dark ? 0xFFF5D45F : 0xFFFFD94A;
        danger = dark ? 0xFFF2A093 : 0xFFA8281E;
        regular = context.getResources().getFont(R.font.plex_regular);
        bold = context.getResources().getFont(R.font.plex_semibold);
    }

    static boolean dark(Context context) {
        return switch (UiLocale.preferences(context).getString("theme", "system")) {
            case "dark" -> true;
            case "light" -> false;
            default -> (context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                    == Configuration.UI_MODE_NIGHT_YES;
        };
    }

    int dp(float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    // Layout

    LinearLayout column() {
        var view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    LinearLayout row() {
        var view = new LinearLayout(context);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    /**
     * Pages are assembled before they are attached to a window, when Android may still resolve
     * relative padding as left-to-right, so the side is decided here.
     */
    void pad(View view, int start, int top, int end, int bottom) {
        view.setPadding(dp(rtl ? end : start), dp(top), dp(rtl ? start : end), dp(bottom));
    }

    void gap(LinearLayout parent, int height) {
        parent.addView(new View(context), new LinearLayout.LayoutParams(1, dp(height)));
    }

    void gapAcross(LinearLayout parent, int width) {
        parent.addView(new View(context), new LinearLayout.LayoutParams(dp(width), 1));
    }

    void rule(LinearLayout parent) {
        var line = new View(context);
        line.setBackgroundColor(rule);
        parent.addView(line, new LinearLayout.LayoutParams(-1, Math.max(1, dp(1))));
    }

    /** Adds a view that takes the remaining width of a row. */
    static void stretch(LinearLayout row, View view) {
        row.addView(view, new LinearLayout.LayoutParams(0, -2, 1));
    }

    // Text

    TextView text(CharSequence value, float size, int color, boolean strong) {
        var view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(strong ? bold : regular);
        view.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        view.setTextDirection(direction());
        view.setIncludeFontPadding(false);
        return view;
    }

    /** Sentences follow the language of the app even when they begin with a Latin name. */
    private int direction() { return rtl ? View.TEXT_DIRECTION_RTL : View.TEXT_DIRECTION_LTR; }

    TextView title(CharSequence value) {
        var view = text(value, 28, ink, true);
        view.setAccessibilityHeading(true);
        return view;
    }

    TextView heading(CharSequence value) {
        var view = text(value, 18, ink, true);
        view.setAccessibilityHeading(true);
        return view;
    }

    TextView body(CharSequence value) { return text(value, 16, ink, false); }
    TextView small(CharSequence value) { return text(value, 14, soft, false); }

    /** The one figure or phrase on a page that the marker underlines. */
    TextView marked(CharSequence value, float size) {
        var view = text(value, size, ink, true);
        view.setBackground(new MarkerStroke(marker, dark));
        pad(view, 2, 0, 6, dark ? 5 : 1);
        view.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        return view;
    }

    /** A remark the user should read before going on. */
    void notice(LinearLayout parent, CharSequence value, boolean serious) {
        var row = row();
        row.setGravity(Gravity.TOP);
        row.setBackground(fill(wash, 6));
        pad(row, 14, 12, 14, 12);
        var icon = icon(R.drawable.ic_notice, serious ? danger : ink);
        var params = new LinearLayout.LayoutParams(dp(20), dp(20));
        params.setMarginEnd(dp(10));
        params.topMargin = dp(2);
        row.addView(icon, params);
        stretch(row, text(value, 14, serious ? danger : ink, false));
        gap(parent, 12);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    /** "label ........ value" */
    void fact(LinearLayout parent, CharSequence label, CharSequence value) {
        var row = row();
        row.setGravity(Gravity.TOP);
        pad(row, 0, 7, 0, 7);
        var name = text(label, 14, soft, false);
        pad(name, 0, 0, 8, 0);
        row.addView(name, new LinearLayout.LayoutParams(0, -2, 4));
        row.addView(text(value, 14, ink, true), new LinearLayout.LayoutParams(0, -2, 6));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }

    // Controls

    Button primary(CharSequence label, Runnable action) {
        var view = button(label, 17, paper, action);
        view.setBackground(ripple(fill(ink, 6), paper, fill(ink, 6)));
        view.setMinHeight(dp(56));
        return view;
    }

    Button secondary(CharSequence label, Runnable action) {
        var view = button(label, 15, ink, action);
        var outline = fill(0, 6);
        outline.setStroke(dp(1), soft);
        view.setBackground(ripple(outline, ink, fill(ink, 6)));
        return view;
    }

    /** A plain word that acts. */
    Button plain(CharSequence label, Runnable action) {
        var view = button(label, 15, ink, action);
        view.setBackground(ripple(null, ink, fill(ink, 6)));
        pad(view, 10, 8, 10, 8);
        return view;
    }

    Button destructive(CharSequence label, Runnable action) {
        var view = plain(label, action);
        view.setTextColor(danger);
        return view;
    }

    private Button button(CharSequence label, float size, int color, Runnable action) {
        var view = new Button(context, null, 0, 0);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(bold);
        view.setIncludeFontPadding(false);
        view.setGravity(Gravity.CENTER);
        view.setTextDirection(direction());
        view.setMinHeight(dp(TOUCH));
        view.setMinWidth(dp(TOUCH));
        pad(view, 16, 10, 16, 10);
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    static void enable(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1 : 0.4f);
    }

    ImageButton iconButton(int drawable, int label, Runnable action) {
        var view = new ImageButton(context, null, 0, 0);
        view.setImageDrawable(tinted(drawable, ink));
        view.setScaleType(ImageView.ScaleType.CENTER);
        view.setBackground(ripple(null, ink, fill(ink, 24)));
        view.setContentDescription(context.getText(label));
        view.setMinimumWidth(dp(TOUCH));
        view.setMinimumHeight(dp(TOUCH));
        view.setOnClickListener(ignored -> action.run());
        return view;
    }

    ImageView icon(int drawable, int color) {
        var view = new ImageView(context);
        view.setImageDrawable(tinted(drawable, color));
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private Drawable tinted(int drawable, int color) {
        var image = context.getDrawable(drawable).mutate();
        image.setTint(color);
        return image;
    }

    /** A line that opens something: a title, what is chosen now, and an arrow. */
    void link(LinearLayout parent, CharSequence label, CharSequence value, Runnable action) {
        var row = row();
        pad(row, 0, 14, 0, 14);
        row.setMinimumHeight(dp(60));
        var words = column();
        words.addView(text(label, 16, ink, true));
        if (!TextUtils.isEmpty(value)) {
            gap(words, 2);
            words.addView(small(value));
        }
        stretch(row, words);
        var arrow = icon(R.drawable.ic_forward, soft);
        var size = new LinearLayout.LayoutParams(dp(20), dp(20));
        size.setMarginStart(dp(12));
        row.addView(arrow, size);
        act(row, action);
        row.setAccessibilityDelegate(role(Button.class, false, false));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        rule(parent);
    }

    /** One option of a list: a round mark for "one of", a square one for "any of". */
    void choice(LinearLayout parent, CharSequence label, CharSequence detail, boolean any,
                boolean selected, boolean enabled, Runnable action) {
        var row = row();
        row.setGravity(Gravity.TOP);
        pad(row, 0, 13, 0, 13);
        row.setMinimumHeight(dp(52));
        var mark = new View(context);
        mark.setBackground(new ChoiceMark(this, any, selected));
        var size = new LinearLayout.LayoutParams(dp(22), dp(22));
        size.setMarginEnd(dp(14));
        size.topMargin = dp(1);
        row.addView(mark, size);
        var words = column();
        words.addView(text(label, 16, ink, true));
        if (!TextUtils.isEmpty(detail)) {
            gap(words, 2);
            words.addView(small(detail));
        }
        stretch(row, words);
        if (enabled) act(row, action);
        else {
            mark.setAlpha(0.4f);
            words.getChildAt(0).setAlpha(0.5f);
            row.setEnabled(false);
        }
        row.setAccessibilityDelegate(role(any ? android.widget.CheckBox.class
                : android.widget.RadioButton.class, true, selected));
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        rule(parent);
    }

    /** Short alternatives next to each other, wrapping when they do not fit. */
    View segments(List<? extends CharSequence> labels, int selected, IntConsumer chosen) {
        var flow = new FlowLayout(context, dp(8));
        for (int i = 0; i < labels.size(); i++) {
            int index = i;
            boolean on = i == selected;
            var view = button(labels.get(i), 15, on ? paper : ink, () -> chosen.accept(index));
            var shape = fill(on ? ink : 0, 6);
            if (!on) shape.setStroke(dp(1), rule);
            view.setBackground(ripple(shape, on ? paper : ink, fill(ink, 6)));
            pad(view, 14, 8, 14, 8);
            view.setAccessibilityDelegate(role(android.widget.RadioButton.class, true, on));
            flow.addView(view);
        }
        return flow;
    }

    EditText field(CharSequence value, CharSequence hint, int inputType) {
        var view = new EditText(context, null, 0, 0);
        view.setInputType(inputType);
        view.setText(value);
        view.setHint(hint);
        view.setTextSize(16);
        view.setTypeface(regular);
        view.setTextColor(ink);
        view.setHintTextColor(soft);
        view.setHighlightColor(marker & 0x66FFFFFF);
        view.setFocusableInTouchMode(true);
        view.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        view.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        view.setMinHeight(dp(TOUCH));
        var shape = fill(wash, 6);
        shape.setStroke(dp(1), soft);
        view.setBackground(shape);
        pad(view, 14, 10, 14, 10);
        var cursor = fill(ink, 0);
        cursor.setSize(dp(2), dp(20));
        view.setTextCursorDrawable(cursor);
        return view;
    }

    static void onText(EditText field, Consumer<String> changed) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { changed.accept(text.toString()); }
        });
    }

    ProgressBar progress() {
        var bar = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgressTintList(ColorStateList.valueOf(ink));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(soft));
        bar.setIndeterminateTintList(ColorStateList.valueOf(ink));
        return bar;
    }

    /** Shows a percentage, or motion without a figure for -1. */
    static void show(ProgressBar bar, int percent) {
        bar.setIndeterminate(percent < 0);
        if (percent >= 0) bar.setProgress(percent);
    }

    SeekBar slider(int max, int value, CharSequence label, IntConsumer moved, Runnable released) {
        var bar = new SeekBar(context);
        bar.setMax(max);
        bar.setProgress(value);
        // The bar ignores a minimum height; padding makes it tall enough to grab.
        bar.setPadding(bar.getPaddingLeft(), dp(16), bar.getPaddingRight(), dp(16));
        bar.setContentDescription(label);
        bar.setProgressTintList(ColorStateList.valueOf(ink));
        bar.setThumbTintList(ColorStateList.valueOf(ink));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(soft));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean touching;
            @Override public void onProgressChanged(SeekBar view, int progress, boolean user) {
                if (!user) return;
                moved.accept(progress);
                // Keys and accessibility services move the slider without touching it.
                if (!touching) released.run();
            }
            @Override public void onStartTrackingTouch(SeekBar view) { touching = true; }
            @Override public void onStopTrackingTouch(SeekBar view) {
                touching = false;
                released.run();
            }
        });
        return bar;
    }

    // Shapes and behaviour

    GradientDrawable fill(int color, int radius) {
        var shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    void act(View view, Runnable action) {
        view.setBackground(ripple(null, ink, new ColorDrawable(ink)));
        view.setFocusable(true);
        view.setOnClickListener(ignored -> action.run());
    }

    private static RippleDrawable ripple(Drawable content, int color, Drawable mask) {
        return new RippleDrawable(ColorStateList.valueOf(color & 0x26FFFFFF), content, mask);
    }

    private static View.AccessibilityDelegate role(Class<?> widget, boolean checkable, boolean checked) {
        return new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(widget.getName());
                info.setCheckable(checkable);
                info.setChecked(checked);
            }
        };
    }
}
