package rkr.simplekeyboard.inputmethod.ai;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;

public class ScreenReaderService extends AccessibilityService {
    public interface ScreenChangeListener {
        void onScreenContentChanged();
    }

    private static ScreenReaderService instance;
    private static ScreenChangeListener listener;

    public static void setScreenChangeListener(ScreenChangeListener l) {
        listener = l;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (listener != null && event != null) {
            CharSequence pkg = event.getPackageName();
            if (pkg != null && "rkr.simplekeyboard.inputmethod".equals(pkg.toString())) {
                return;
            }
            int type = event.getEventType();
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    || type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                listener.onScreenContentChanged();
            }
        }
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) instance = null;
    }

    public static boolean isConnected() {
        return instance != null;
    }

    /**
     * Mengambil teks soal yang sedang berada di layar (dari bagian atas layar yang tampak
     * terus ke bawah melewati area yang terhalang keyboard sampai batas bawah layar fisik),
     * namun MEMBUANG soal-soal lama yang sudah ter-scroll ke atas keluar layar.
     */
    public static String captureScreenText() {
        if (instance == null) return "";
        List<String> lines = new ArrayList<>();

        DisplayMetrics dm = instance.getResources().getDisplayMetrics();
        int screenHeight = dm.heightPixels;
        // Batas atas layar efektif (melewati status bar & address bar browser ~65dp)
        int minTopY = (int) (65 * dm.density);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            List<AccessibilityWindowInfo> windows = instance.getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    int type = win.getType();
                    if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                            || type == AccessibilityWindowInfo.TYPE_SYSTEM) {
                        continue;
                    }
                    AccessibilityNodeInfo root = win.getRoot();
                    if (root != null) {
                        CharSequence pkg = root.getPackageName();
                        if (pkg != null && !"rkr.simplekeyboard.inputmethod".equals(pkg.toString())) {
                            root.refresh();
                            collectCurrentAndUnderKeyboardText(root, minTopY, screenHeight, lines);
                        }
                    }
                }
            }
        }

        if (lines.isEmpty()) {
            AccessibilityNodeInfo activeRoot = instance.getRootInActiveWindow();
            if (activeRoot != null) {
                CharSequence pkg = activeRoot.getPackageName();
                if (pkg == null || !"rkr.simplekeyboard.inputmethod".equals(pkg.toString())) {
                    activeRoot.refresh();
                    collectCurrentAndUnderKeyboardText(activeRoot, minTopY, screenHeight, lines);
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(line);
        }
        return sb.toString();
    }

    public static boolean performAutoAnswer(String aiAnswer) {
        if (instance == null || aiAnswer == null) return false;
        String cleanTarget = aiAnswer.trim();
        if (cleanTarget.isEmpty()) return false;

        AccessibilityNodeInfo root = getTargetAppRoot();
        if (root == null) return false;
        root.refresh();

        AccessibilityNodeInfo matchNode = findMatchingClickableNode(root, cleanTarget.toLowerCase());
        if (matchNode != null) {
            return clickNodeOrParent(matchNode);
        }

        AccessibilityNodeInfo editNode = findEditableNode(root);
        if (editNode != null) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cleanTarget);
            return editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        }

        return false;
    }

    private static AccessibilityNodeInfo getTargetAppRoot() {
        if (instance == null) return null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            List<AccessibilityWindowInfo> windows = instance.getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win != null && win.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                        AccessibilityNodeInfo root = win.getRoot();
                        if (root != null) return root;
                    }
                }
            }
        }
        return instance.getRootInActiveWindow();
    }

    private static AccessibilityNodeInfo findMatchingClickableNode(AccessibilityNodeInfo node, String targetLower) {
        if (node == null) return null;

        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        String nodeStr = text != null ? text.toString().trim().toLowerCase()
                : (desc != null ? desc.toString().trim().toLowerCase() : "");

        if (!nodeStr.isEmpty()) {
            boolean isExact = nodeStr.equals(targetLower);
            boolean isOptionMatch = targetLower.length() >= 2 && nodeStr.contains(targetLower) && nodeStr.length() < 200;
            if (isExact || isOptionMatch) {
                return node;
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo found = findMatchingClickableNode(node.getChild(i), targetLower);
            if (found != null) return found;
        }
        return null;
    }

    private static boolean clickNodeOrParent(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        int depth = 0;
        while (current != null && depth < 5) {
            if (current.isClickable()) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            current = current.getParent();
            depth++;
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
    }

    private static AccessibilityNodeInfo findEditableNode(AccessibilityNodeInfo node) {
        if (node == null) return null;
        if (node.isEditable()) return node;
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo found = findEditableNode(node.getChild(i));
            if (found != null) return found;
        }
        return null;
    }

    private static void collectCurrentAndUnderKeyboardText(
            AccessibilityNodeInfo node,
            int minTopY,
            int screenHeight,
            List<String> out
    ) {
        if (node == null) return;

        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);

        // 1. Abaikan semua elemen yang sudah ter-scroll ke atas keluar layar
        if (bounds.bottom <= minTopY) {
            return;
        }

        // 2. Abaikan elemen yang masih jauh di bawah layar fisik (belum di-scroll)
        //    Tetapi TETAP AMBIL elemen yang berada di area bawah yang tertutup keyboard (bounds.top < screenHeight)
        if (bounds.top >= screenHeight) {
            return;
        }

        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();

        if (text != null) {
            String t = text.toString().trim();
            if (!t.isEmpty() && !out.contains(t)) {
                out.add(t);
            }
        }
        if (desc != null) {
            String d = desc.toString().trim();
            if (!d.isEmpty() && !out.contains(d)) {
                out.add(d);
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectCurrentAndUnderKeyboardText(child, minTopY, screenHeight, out);
            }
        }
    }
}
