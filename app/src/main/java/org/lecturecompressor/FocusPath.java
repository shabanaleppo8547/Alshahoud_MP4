package org.lecturecompressor;

import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;

/** Keeps a screen reader or keyboard on the same control when a page is rebuilt around it. */
final class FocusPath {
    private FocusPath() {}

    /** Child positions from the root down to the focused view, or null. */
    static int[] find(ViewGroup root) { return find(root, new int[0]); }

    private static int[] find(View view, int[] path) {
        if (view.isAccessibilityFocused() || view.isFocused()) return path;
        if (!(view instanceof ViewGroup group)) return null;
        for (int i = 0; i < group.getChildCount(); i++) {
            int[] next = Arrays.copyOf(path, path.length + 1);
            next[path.length] = i;
            int[] found = find(group.getChildAt(i), next);
            if (found != null) return found;
        }
        return null;
    }

    static void restore(ViewGroup root, int[] path) {
        if (path == null) return;
        View view = root;
        for (int index : path) {
            if (!(view instanceof ViewGroup group) || index >= group.getChildCount()) return;
            view = group.getChildAt(index);
        }
        var target = view;
        target.post(() -> {
            target.requestFocus();
            target.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null);
        });
    }
}
