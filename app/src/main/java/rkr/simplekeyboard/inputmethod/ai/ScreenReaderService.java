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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ScreenReaderService extends AccessibilityService {
    public interface ScreenChangeListener {
        void onScreenContentChanged();
    }

    private static final Pattern QUESTION_NUM_PATTERN = Pattern.compile("^(?:soal\\s*|no\\.?\\s*)?(\\d{1,3})\\s*[.):\\-]\\s*(.*)$", Pattern.CASE_INSENSITIVE);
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

    public static String captureScreenText() {
        if (instance == null) return "";
        List<String> lines = new ArrayList<>();

        DisplayMetrics dm = instance.getResources().getDisplayMetrics();
        int defaultTopY = (int) (75 * dm.density);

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
                            int viewportTop = findScrollContainerTop(root, defaultTopY);
                            boolean[] started = new boolean[]{false};
                            String[] lastTypeTag = new String[]{""};
                            collectMergedTextAndUiTypes(root, viewportTop, started, lastTypeTag, lines);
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
                    int viewportTop = findScrollContainerTop(activeRoot, defaultTopY);
                    boolean[] started = new boolean[]{false};
                    String[] lastTypeTag = new String[]{""};
                    collectMergedTextAndUiTypes(activeRoot, viewportTop, started, lastTypeTag, lines);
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

    private static int findScrollContainerTop(AccessibilityNodeInfo node, int fallbackTop) {
        if (node == null) return fallbackTop;
        CharSequence cls = node.getClassName();
        if (node.isScrollable() || (cls != null && cls.toString().contains("WebView"))) {
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (r.top > 0) {
                return Math.max(r.top, fallbackTop);
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            int found = findScrollContainerTop(node.getChild(i), -1);
            if (found > 0) return Math.max(found, fallbackTop);
        }
        return fallbackTop;
    }

    private static String detectElementTypeTag(AccessibilityNodeInfo node, String clsLower) {
        String roleDesc = "";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            Bundle extras = node.getExtras();
            if (extras != null) {
                CharSequence rd = extras.getCharSequence("AccessibilityNodeInfo.roleDescription");
                if (rd != null) roleDesc = rd.toString().toLowerCase();
            }
        }

        // 1. Kotak centang = Pilihan Ganda Kompleks (PGK)
        if (clsLower.contains("checkbox") || roleDesc.contains("check box") || roleDesc.contains("kotak centang")) {
            return "[TIPE: KOTAK CENTANG / PGK]";
        }
        // 2. Bulat = Pilihan Ganda / Benar Salah
        if (clsLower.contains("radiobutton") || roleDesc.contains("radio button") || roleDesc.contains("tombol radio")) {
            return "[TIPE: BULAT / PG-BENAR-SALAH]";
        }
        // 3 & 4. Kolom teks = Paragraf (Uraian/Isian) vs Jawaban Singkat (Isian)
        if (node.isEditable() || clsLower.contains("edittext")) {
            if (node.isMultiLine()) {
                return "[TIPE: PARAGRAF / ISIAN-URAIAN]";
            } else {
                return "[TIPE: JAWABAN SINGKAT / ISIAN]";
            }
        }
        return "";
    }

    private static void collectMergedTextAndUiTypes(
            AccessibilityNodeInfo node,
            int viewportTop,
            boolean[] started,
            String[] lastTypeTag,
            List<String> out
    ) {
        if (node == null) return;

        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);

        String cls = node.getClassName() != null ? node.getClassName().toString().toLowerCase() : "";
        boolean isImg = cls.contains("image") || cls.contains("svg") || cls.contains("canvas");
        String uiTypeTag = detectElementTypeTag(node, cls);

        String textStr = node.getText() != null ? node.getText().toString().trim() : "";
        String descStr = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
        String tooltipStr = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && node.getTooltipText() != null)
                ? node.getTooltipText().toString().trim() : "";

        if (!started[0]) {
            if (bounds.bottom > viewportTop && bounds.height() > 0) {
                if (!textStr.isEmpty() || !descStr.isEmpty() || !tooltipStr.isEmpty() || isImg || !uiTypeTag.isEmpty()) {
                    started[0] = true;
                }
            }
        }

        if (started[0]) {
            if (!uiTypeTag.isEmpty() && !uiTypeTag.equals(lastTypeTag[0])) {
                lastTypeTag[0] = uiTypeTag;
                out.add(uiTypeTag);
            }
            if (!textStr.isEmpty() && !isNoiseUiText(textStr)) {
                addFormattedLine(out, textStr, lastTypeTag);
            }
            if (!descStr.isEmpty() && !descStr.equals(textStr) && !isNoiseUiText(descStr)) {
                addFormattedLine(out, isImg ? "[Gambar Soal]: " + descStr : descStr, lastTypeTag);
            }
            if (!tooltipStr.isEmpty() && !tooltipStr.equals(textStr) && !tooltipStr.equals(descStr) && !isNoiseUiText(tooltipStr)) {
                addFormattedLine(out, "[Keterangan Gambar]: " + tooltipStr, lastTypeTag);
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                collectMergedTextAndUiTypes(child, viewportTop, started, lastTypeTag, out);
            }
        }
    }

    private static void addFormattedLine(List<String> out, String rawLine, String[] lastTypeTag) {
        Matcher m = QUESTION_NUM_PATTERN.matcher(rawLine);
        if (m.matches()) {
            String qNum = m.group(1);
            String rest = m.group(2) != null ? m.group(2).trim() : "";
            lastTypeTag[0] = ""; // Reset penanda tipe untuk soal baru
            out.add("[SOAL NOMOR " + qNum + "] " + qNum + ". " + rest);
        } else {
            out.add(rawLine);
        }
    }

    private static boolean isNoiseUiText(String s) {
        String lower = s.toLowerCase();
        return lower.equals("cari di halaman")
                || lower.equals("pertanyaan ini wajib diisi")
                || lower.equals("batalkan pilihan")
                || lower.equals("kirim")
                || lower.equals("kosongkan formulir")
                || lower.equals("jawaban anda");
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
            }
                
