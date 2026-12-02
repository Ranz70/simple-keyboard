package rkr.simplekeyboard.inputmethod.ai;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

public class ScreenReaderService extends AccessibilityService {
    private static ScreenReaderService instance;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Event-driven updates handled on-demand when user taps Scan Soal
    }

    @Override
    public void onInterrupt() {
        // Required override
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (instance == this) {
            instance = null;
        }
    }

    public static boolean isConnected() {
        return instance != null;
    }

    public static String captureScreenText() {
        if (instance == null) return "";
        AccessibilityNodeInfo root = instance.getRootInActiveWindow();
        if (root == null) return "";

        List<String> lines = new ArrayList<>();
        collectText(root, lines);

        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(line);
        }
        return sb.toString();
    }

    private static void collectText(AccessibilityNodeInfo node, List<String> out) {
        if (node == null) return;
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();

        if (text != null) {
            String t = text.toString().trim();
            if (!t.isEmpty() && !out.contains(t)) {
                out.add(t);
            }
        } else if (desc != null) {
            String d = desc.toString().trim();
            if (!d.isEmpty() && !out.contains(d)) {
                out.add(d);
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectText(child, out);
            }
        }
    }
}
