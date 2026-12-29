package com.hometv.shell;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

/**
 * Clicks, scrolls and types through the accessibility tree instead of injected touches.
 * This TV reports no touchscreen and cancels every accessibility gesture, so the remote
 * pointer acts on the node under it, as if that node were focused and OK pressed.
 */
final class NodeActions {

    private final AccessibilityService service;

    NodeActions(AccessibilityService service) {
        this.service = service;
    }

    /** App window under the point (our pointer overlays are skipped). */
    AccessibilityNodeInfo rootAt(int px, int py) {
        try {
            Rect r = new Rect();
            for (AccessibilityWindowInfo w : service.getWindows()) {
                if (w.getType() == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
                w.getBoundsInScreen(r);
                if (!r.contains(px, py)) continue;
                AccessibilityNodeInfo root = w.getRoot();
                if (root != null) return root;
            }
        } catch (Throwable ignored) {
        }
        try {
            return service.getRootInActiveWindow();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Deepest node under the point that supports the action. want: 0 = click,
     * 1 = long click, 2 = scroll. The returned node must be released (free).
     */
    AccessibilityNodeInfo nodeAt(int px, int py, int want) {
        AccessibilityNodeInfo n = rootAt(px, py), best = null;
        Rect b = new Rect();
        for (int depth = 0; n != null && depth < 64; depth++) {
            AccessibilityNodeInfo next = null;
            boolean keep = false;
            try {
                boolean fits = want == 0 ? n.isClickable() : want == 1 ? n.isLongClickable() : n.isScrollable();
                if (fits) {
                    n.getBoundsInScreen(b);
                    if (b.contains(px, py)) {
                        free(best);
                        best = n;
                        keep = true;
                    }
                }
                for (int i = n.getChildCount() - 1; i >= 0 && next == null; i--) {
                    AccessibilityNodeInfo c = n.getChild(i);
                    if (c == null) continue;
                    boolean under = false;
                    if (c.isVisibleToUser()) {
                        c.getBoundsInScreen(b);
                        under = b.contains(px, py);
                    }
                    if (under) next = c;
                    else free(c);
                }
            } catch (Throwable ignored) {
            }
            if (!keep) free(n);
            n = next;
        }
        if (n != best) free(n);
        return best;
    }

    /** Click what is under the pointer without touch: as if the node were focused and OK pressed. */
    void clickAt(int px, int py, boolean longPress) {
        AccessibilityNodeInfo n = nodeAt(px, py, longPress ? 1 : 0);
        if (n == null && longPress) n = nodeAt(px, py, 0); // no long click available: fall back to a regular click
        if (n == null) {
            android.util.Log.i("HomeTV-Remote", "nothing to click under the cursor");
            return;
        }
        try {
            if (n.isEditable() || n.isFocusable()) n.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            boolean ok = n.performAction(longPress && n.isLongClickable()
                    ? AccessibilityNodeInfo.ACTION_LONG_CLICK : AccessibilityNodeInfo.ACTION_CLICK);
            android.util.Log.i("HomeTV-Remote", "clicked " + label(n) + ": " + ok);
        } catch (Throwable t) {
            android.util.Log.w("HomeTV-Remote", "click", t);
        } finally {
            free(n);
        }
    }

    /** Scroll what is under the pointer: dx, dy = content direction (1 = down/right). */
    void scrollAt(int px, int py, int dx, int dy, int centerX, int centerY) {
        AccessibilityNodeInfo n = nodeAt(px, py, 2);
        if (n == null) n = nodeAt(centerX, centerY, 2);
        if (n == null) return;
        try {
            AccessibilityNodeInfo.AccessibilityAction dir = null;
            if (Build.VERSION.SDK_INT >= 23) {
                dir = dy > 0 ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
                        : dy < 0 ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP
                        : dx > 0 ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT
                        : AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT;
                if (!n.getActionList().contains(dir)) dir = null;
            }
            if (dir == null || !n.performAction(dir.getId())) {
                n.performAction(dy > 0 || dx > 0 ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD);
            }
        } catch (Throwable ignored) {
        } finally {
            free(n);
        }
    }

    /** Insert text into the input field at the current text cursor. */
    boolean insertText(String s) {
        android.view.accessibility.AccessibilityNodeInfo n = null;
        try {
            n = service.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT);
            if (n == null || !n.isEditable()) return false;
            CharSequence cur = n.getText();
            String text = cur == null || (Build.VERSION.SDK_INT >= 26 && n.isShowingHintText()) ? "" : cur.toString();
            int a = n.getTextSelectionStart(), b = n.getTextSelectionEnd();
            if (a < 0 || a > text.length()) a = text.length();
            if (b < a || b > text.length()) b = a;
            String next = text.substring(0, a) + s + text.substring(b);
            Bundle args = new Bundle();
            args.putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, next);
            if (!n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return false;
            Bundle sel = new Bundle();
            sel.putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, a + s.length());
            sel.putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, a + s.length());
            n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, sel);
            return true;
        } catch (Exception ex) {
            android.util.Log.w("HomeTV-Remote", "text input", ex);
            return false;
        } finally {
            if (n != null) n.recycle();
        }
    }

    /** The key that currently has the focus frame. */
    static android.view.accessibility.AccessibilityNodeInfo selectedKey(
            android.view.accessibility.AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 30) return null;
        if (depth > 0 && (n.isFocused() || n.isAccessibilityFocused() || n.isSelected())) return n;
        for (int i = 0; i < n.getChildCount(); i++) {
            android.view.accessibility.AccessibilityNodeInfo f = selectedKey(n.getChild(i), depth + 1);
            if (f != null) return f;
        }
        return null;
    }

    static String label(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        if (t == null) t = n.getClassName();
        String s = String.valueOf(t);
        return s.length() > 40 ? s.substring(0, 40) : s;
    }

    /** Before Android 13, visited nodes must be recycled or they leak. */
    static void free(AccessibilityNodeInfo node) {
        if (node == null || Build.VERSION.SDK_INT >= 33) return;
        try {
            node.recycle();
        } catch (Throwable ignored) {
        }
    }
}
