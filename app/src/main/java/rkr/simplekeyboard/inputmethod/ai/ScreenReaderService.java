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

    private static final int MAX_QUESTIONS_PER_SCAN = 2;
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
        int defaultTopY = (int) (72 * dm.density);
        int screenBottomY = dm.heightPixels;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            List<AccessibilityWindowInfo> windows = instance.getWindows();
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    int type = win.getType();
                    if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                        Rect imeBounds = new Rect();
                        win.getBoundsInScreen(imeBounds);
                        if (imeBounds.top > 150) {
                            screenBottomY = Math.min(screenBottomY, imeBounds.top + (int) (60 * dm.density));
                        }
                    }
                }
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
                            String[] lastTypeTag = new String[]{""};
                            int[] questionCount = new int[]{0};
                            collectVisibleNodes(root, viewportTop, screenBottomY, lastTypeTag, questionCount, lines);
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
                    String[] lastTypeTag = new String[]{""};
                    int[] questionCount = new int[]{0};
                    collectVisibleNodes(activeRoot, viewportTop, screenBottomY, lastTypeTag, questionCount, lines);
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

        if (clsLower.contains("checkbox") || roleDesc.contains("check box") || roleDesc.contains("kotak centang")) {
            return "[TIPE: KOTAK CENTANG / PGK]";
        }
        if (clsLower.contains("radiobutton") || roleDesc.contains("radio button") || roleDesc.contains("tombol radio")) {
            return "[TIPE: BULAT / PG-BENAR-SALAH]";
        }
        if (node.isEditable() || clsLower.contains("edittext")) {
            if (node.isMultiLine()) {
                return "[TIPE: PARAGRAF / ISIAN-URAIAN]";
            } else {
                return "[TIPE: JAWABAN SINGKAT / ISIAN]";
            }
        }
        return "";
    }

    private static boolean collectVisibleNodes(
            AccessibilityNodeInfo node,
            int viewportTop,
            int viewportBottom,
            String[] lastTypeTag,
            int[] questionCount,
            List<String> out
    ) {
        if (node == null) return false;
        if (questionCount[0] > MAX_QUESTIONS_PER_SCAN) return true;

        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);

        boolean isInVisibleArea = bounds.height() > 0
                && bounds.bottom > viewportTop
                && bounds.top < viewportBottom;

        String cls = node.getClassName() != null ? node.getClassName().toString().toLowerCase() : "";
        boolean isImg = cls.contains("image") || cls.contains("svg") || cls.contains("canvas");
        String uiTypeTag = detectElementTypeTag(node, cls);

        if (isInVisibleArea) {
            String textStr = node.getText() != null ? node.getText().toString().trim() : "";
            String descStr = node.getContentDescription() != null ? node.getContentDescription().toString().trim() : "";
            String tooltipStr = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && node.getTooltipText() != null)
                    ? node.getTooltipText().toString().trim() : "";

            if (!textStr.isEmpty() && !isNoiseUiText(textStr)) {
                if (addFormattedLine(out, textStr, lastTypeTag, questionCount)) {
                    return true;
                }
            }
            if (!uiTypeTag.isEmpty() && !uiTypeTag.equals(lastTypeTag[0])) {
                lastTypeTag[0] = uiTypeTag;
                out.add(uiTypeTag);
            }
            if (!descStr.isEmpty() && !descStr.equals(textStr) && !isNoiseUiText(descStr)) {
                if (addFormattedLine(out, isImg ? "[Gambar Soal]: " + descStr : descStr, lastTypeTag, questionCount)) {
                    return true;
                }
            }
            if (!tooltipStr.isEmpty() && !tooltipStr.equals(textStr) && !tooltipStr.equals(descStr) && !isNoiseUiText(tooltipStr)) {
                if (addFormattedLine(out, "[Keterangan Gambar]: " + tooltipStr, lastTypeTag, questionCount)) {
                    return true;
                }
            }
        }

        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                if (collectVisibleNodes(child, viewportTop, viewportBottom, lastTypeTag, questionCount, out)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean addFormattedLine(List<String> out, String rawLine, String[] lastTypeTag, int[] questionCount) {
        Matcher m = QUESTION_NUM_PATTERN.matcher(rawLine);
        if (m.matches()) {
            questionCount[0]++;
            if (questionCount[0] > MAX_QUESTIONS_PER_SCAN) {
                return true;
            }
            String qNum = m.group(1);
            String rest = m.group(2) != null ? m.group(2).trim() : "";
            lastTypeTag[0] = "";
            out.add("[SOAL NOMOR " + qNum + "] " + qNum + ". " + rest);
        } else {
            out.add(rawLine);
        }
        return false;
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
}
