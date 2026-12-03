package rkr.simplekeyboard.inputmethod.ai;

import android.accessibilityservice.AccessibilityService;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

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
            int type = event.getEventType();
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                    || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                listener.onScreenContentChanged();
            }
        }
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

    /**
     * Mencari elemen di layar yang cocok dengan jawaban AI lalu mengetuknya,
     * atau mengisinya ke kotak teks jika soal berupa isian singkat.
     */
    public static boolean performAutoAnswer(String aiAnswer) {
        if (instance == null || aiAnswer == null) return false;
        String cleanTarget = aiAnswer.trim();
        if (cleanTarget.isEmpty()) return false;

        AccessibilityNodeInfo root = instance.getRootInActiveWindow();
        if (root == null) return false;

        // 1. Coba cari elemen yang teksnya persis atau mengandung jawaban (untuk pilihan ganda)
        AccessibilityNodeInfo matchNode = findMatchingClickableNode(root, cleanTarget.toLowerCase());
        if (matchNode != null) {
            return clickNodeOrParent(matchNode);
        }

        // 2. Jika tidak ada pilihan ganda yang cocok, cari kolom ketik (EditText) untuk soal isian
        AccessibilityNodeInfo editNode = findEditableNode(root);
        if (editNode != null) {
            Bundle args = new Bundle();
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, cleanTarget);
            return editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
        }

        return false;
    }

    private static AccessibilityNodeInfo findMatchingClickableNode(AccessibilityNodeInfo node, String targetLower) {
        if (node == null) return null;

        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        String nodeStr = text != null ? text.toString().trim().toLowerCase()
                : (desc != null ? desc.toString().trim().toLowerCase() : "");

        if (!nodeStr.isEmpty()) {
            // Hindari mengeklik teks soal yang terlalu panjang atau elemen kecil 1 huruf acak kecuali persis sama
            boolean isExact = nodeStr.equals(targetLower);
            boolean isOptionMatch = targetLower.length() >= 2 && nodeStr.contains(targetLower) && nodeStr.length() < 150;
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
        if (node.isEditable()) {
            return node;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo found = findEditableNode(node.getChild(i));
            if (found != null) return found;
        }
        return null;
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
