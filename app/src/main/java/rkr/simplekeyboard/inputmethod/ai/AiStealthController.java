package rkr.simplekeyboard.inputmethod.ai;

import android.content.*;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.*;
import android.provider.Settings;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;

public class AiStealthController {
    private static final String SECRET_TRIGGER = "..kodder";
    private final InputMethodService ime;
    private final View keyboardView;
    private final GeminiImeClient geminiClient;
    private final LinearLayout rootContainer, drawer, bottomActionRow;
    private final TextView promptPreview, usageStatusView, outputView;
    private final Button copyBtn, reverifyBtn, autoToggleBtn;
    private final Handler autoHandler = new Handler(Looper.getMainLooper());
    private final StringBuilder typedTriggerBuffer = new StringBuilder();
    private final StringBuilder aiPromptBuffer = new StringBuilder();
    private final StringBuilder aiOutputBuffer = new StringBuilder();
    private boolean isUnlocked = false, autoMode = false, isRequestRunning = false;
    private String lastScannedScreenText = "";
    private long lastShiftTapMs = 0L;

    private final Runnable debouncedAutoScan = () -> {
        if (!isUnlocked || !autoMode || isRequestRunning || !ScreenReaderService.isConnected()) return;
        String currentText = ScreenReaderService.captureScreenText().trim();
        if (!currentText.isEmpty() && !currentText.equals(lastScannedScreenText)) {
            lastScannedScreenText = currentText;
            startFastVerifiedSolve(currentText, "[Auto-Scan Aktif]");
        }
    };

    public AiStealthController(InputMethodService ime, View keyboardView, String backendUrl) {
        this.ime = ime;
        this.keyboardView = keyboardView;
        this.geminiClient = new GeminiImeClient(backendUrl);
        Context ctx = ime;

        rootContainer = new LinearLayout(ctx);
        rootContainer.setOrientation(LinearLayout.VERTICAL);
        rootContainer.setGravity(Gravity.BOTTOM);
        rootContainer.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

        drawer = new LinearLayout(ctx);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackgroundColor(Color.parseColor("#111827"));
        int pad = dp(ctx, 8);
        drawer.setPadding(pad, pad, pad, pad);
        drawer.setVisibility(View.GONE);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        promptPreview = new TextView(ctx);
        promptPreview.setHint("Type prompt or tap Scan Soal...");
        promptPreview.setTextColor(Color.parseColor("#F8FAFC"));
        promptPreview.setHintTextColor(Color.parseColor("#94A3B8"));
        promptPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        promptPreview.setMaxLines(1);
        promptPreview.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));

        Button askBtn = makeSmallButton(ctx, "Send", "#2563EB");
        askBtn.setOnClickListener(v -> runNormalAction("ask"));

        Button hideBtn = makeSmallButton(ctx, "Hide", "#334155");
        hideBtn.setOnClickListener(v -> hideStealth(true));

        topRow.addView(promptPreview);
        topRow.addView(askBtn);
        topRow.addView(hideBtn);
        drawer.addView(topRow);

        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actionsRow = new LinearLayout(ctx);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setPadding(0, dp(ctx, 5), 0, dp(ctx, 3));

        Button scanBtn = makeSmallButton(ctx, "Scan Soal", "#059669");
        scanBtn.setOnClickListener(v -> scanScreenAndSolve(false));
        actionsRow.addView(scanBtn);

        autoToggleBtn = makeSmallButton(ctx, "Auto: OFF", "#334155");
        autoToggleBtn.setOnClickListener(v -> toggleAutoMode());
        actionsRow.addView(autoToggleBtn);

        Button pasteBtn = makeSmallButton(ctx, "Paste", "#475569");
        pasteBtn.setOnClickListener(v -> pasteClipboardToPrompt());
        actionsRow.addView(pasteBtn);

        addActionButton(ctx, actionsRow, "Fix Grammar", "grammar");
        addActionButton(ctx, actionsRow, "Formal", "formal");
        addActionButton(ctx, actionsRow, "Casual", "casual");
        addActionButton(ctx, actionsRow, "Translate EN", "translate_en");
        addActionButton(ctx, actionsRow, "Smart Reply", "reply");
        scroll.addView(actionsRow);
        drawer.addView(scroll);

        usageStatusView = new TextView(ctx);
        usageStatusView.setTextColor(Color.parseColor("#38BDF8"));
        usageStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        usageStatusView.setPadding(0, dp(ctx, 2), 0, dp(ctx, 2));
        usageStatusView.setText(geminiClient.getLastUsageStatus());
        drawer.addView(usageStatusView);

        // Kotak tempat munculnya jawaban langsung di atas keyboard
        outputView = new TextView(ctx);
        outputView.setTextColor(Color.parseColor("#F8FAFC"));
        outputView.setBackgroundColor(Color.parseColor("#1E293B"));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        outputView.setMaxLines(8);
        outputView.setMovementMethod(new ScrollingMovementMethod());
        int outPad = dp(ctx, 8);
        outputView.setPadding(outPad, outPad, outPad, outPad);
        outputView.setVisibility(View.GONE);
        drawer.addView(outputView);

        bottomActionRow = new LinearLayout(ctx);
        bottomActionRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomActionRow.setPadding(0, dp(ctx, 5), 0, 0);
        bottomActionRow.setVisibility(View.GONE);

        copyBtn = makeSmallButton(ctx, "Copy Jawaban", "#2563EB");
        copyBtn.setOnClickListener(v -> copyOutputToClipboard());

        reverifyBtn = makeSmallButton(ctx, "Cek Ulang", "#D97706");
        reverifyBtn.setOnClickListener(v -> manuallyReverifyAnswer());

        bottomActionRow.addView(copyBtn);
        bottomActionRow.addView(reverifyBtn);
        drawer.addView(bottomActionRow);

        rootContainer.addView(drawer, new LinearLayout.LayoutParams(-1, -2));
        rootContainer.addView(keyboardView, new LinearLayout.LayoutParams(-1, -2));

        ScreenReaderService.setScreenChangeListener(() -> {
            if (isUnlocked && autoMode) {
                autoHandler.removeCallbacks(debouncedAutoScan);
                autoHandler.postDelayed(debouncedAutoScan, 450);
            }
        });
    }

    private void updateUsageBanner() { usageStatusView.setText(geminiClient.getLastUsageStatus()); }

    private void toggleAutoMode() {
        autoMode = !autoMode;
        autoToggleBtn.setText(autoMode ? "Auto: ON" : "Auto: OFF");
        autoToggleBtn.setBackgroundColor(Color.parseColor(autoMode ? "#D97706" : "#334155"));
        if (autoMode) scanScreenAndSolve(false);
        else autoHandler.removeCallbacks(debouncedAutoScan);
    }

    public View getRootView() { return rootContainer; }
    public int getDrawerHeight() { return drawer.getVisibility() == View.VISIBLE ? drawer.getHeight() : 0; }
    public boolean isUnlocked() { return isUnlocked; }

    public void unlock() {
        isUnlocked = true;
        updateUsageBanner();
        drawer.setVisibility(View.VISIBLE);
        keyboardView.setVisibility(View.VISIBLE);
        rootContainer.requestLayout();
        if (ScreenReaderService.isConnected()) {
            scanScreenAndSolve(true);
        }
    }

    public void hideStealth(boolean wipeBuffers) {
        isUnlocked = false;
        autoMode = false;
        autoToggleBtn.setText("Auto: OFF");
        autoToggleBtn.setBackgroundColor(Color.parseColor("#334155"));
        autoHandler.removeCallbacks(debouncedAutoScan);
        drawer.setVisibility(View.GONE);
        keyboardView.setVisibility(View.VISIBLE);
        if (wipeBuffers) {
            aiPromptBuffer.setLength(0);
            aiOutputBuffer.setLength(0);
            lastScannedScreenText = "";
            promptPreview.setText("");
            outputView.setText("");
            outputView.setVisibility(View.GONE);
            bottomActionRow.setVisibility(View.GONE);
        }
        rootContainer.requestLayout();
    }

    public boolean handleCodeInput(int codePoint) {
        if (codePoint == -1) {
            long now = System.currentTimeMillis();
            if (isUnlocked && now - lastShiftTapMs < 350) { hideStealth(true); lastShiftTapMs = 0L; return true; }
            lastShiftTapMs = now;
            return false;
        }
        if (isUnlocked) {
            if (codePoint == -5) {
                if (aiPromptBuffer.length() > 0) aiPromptBuffer.deleteCharAt(aiPromptBuffer.length() - 1);
                promptPreview.setText(aiPromptBuffer.toString());
                return true;
            } else if (codePoint == 10) { runNormalAction("ask"); return true; }
            else if (codePoint >= 32) { aiPromptBuffer.append((char) codePoint); promptPreview.setText(aiPromptBuffer.toString()); return true; }
            return false;
        }
        if (codePoint >= 32) {
            typedTriggerBuffer.append((char) codePoint);
            if (typedTriggerBuffer.length() > 16) typedTriggerBuffer.delete(0, typedTriggerBuffer.length() - 16);
            if (typedTriggerBuffer.toString().endsWith(SECRET_TRIGGER)) {
                InputConnection ic = ime.getCurrentInputConnection();
                if (ic != null) ic.deleteSurroundingText(SECRET_TRIGGER.length() - 1, 0);
                typedTriggerBuffer.setLength(0);
                unlock();
                return true;
            }
        }
        return false;
    }

    private void pasteClipboardToPrompt() {
        ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence pasted = cm.getPrimaryClip().getItemAt(0).coerceToText(ime);
            if (pasted != null && pasted.length() > 0) {
                aiPromptBuffer.setLength(0);
                aiPromptBuffer.append(pasted.toString().trim());
                promptPreview.setText(aiPromptBuffer.toString());
                return;
            }
        }
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Clipboard kosong.");
    }

    private void copyOutputToClipboard() {
        if (aiOutputBuffer.length() == 0) return;
        ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("AI Answer", aiOutputBuffer.toString()));
            copyBtn.setText("Tersalin!");
            autoHandler.postDelayed(() -> copyBtn.setText("Copy Jawaban"), 1200);
        }
    }

    private void scanScreenAndSolve(boolean silentIfEmpty) {
        if (!ScreenReaderService.isConnected()) {
            if (silentIfEmpty) return;
            outputView.setVisibility(View.VISIBLE);
            outputView.setText("Aktifkan 'Simple Keyboard Screen Scanner' di Pengaturan > Aksesibilitas HP dulu.");
            try { Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS); i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); ime.startActivity(i); } catch (Exception ignored) {}
            return;
        }

        String screenText = ScreenReaderService.captureScreenText().trim();
        if (screenText.isEmpty()) {
            if (!silentIfEmpty) {
                outputView.setVisibility(View.VISIBLE);
                outputView.setText("Tidak ada teks yang terbaca di layar.");
            }
            return;
        }
        lastScannedScreenText = screenText;
        startFastVerifiedSolve(screenText, "[Scan Turbo Aktif]");
    }

    private void manuallyReverifyAnswer() {
        if (isRequestRunning) return;
        String contextSource = !lastScannedScreenText.isEmpty() ? lastScannedScreenText : aiPromptBuffer.toString();
        if (contextSource.isEmpty()) return;
        startFastVerifiedSolve(contextSource, "[Cek Ulang Cepat]");
    }

    private void startFastVerifiedSolve(String rawScreenText, String statusLabel) {
        isRequestRunning = true;
        aiOutputBuffer.setLength(0);
        promptPreview.setText(statusLabel);
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Memindai seluruh soal & memverifikasi...");
        bottomActionRow.setVisibility(View.GONE);

        String trimmedScreen = rawScreenText.length() > 4500 ? rawScreenText.substring(0, 4500) : rawScreenText;
        String fastPrompt = "Jawab semua soal yang tampak pada teks layar berikut. Abaikan menu browser/HP.\n"
                + "ATURAN WAJIB:\n"
                + "- DILARANG menulis kalimat pembuka seperti 'Berikut adalah...' atau 'Jawaban:'.\n"
                + "- Langsung tulis nomor soal diikuti huruf dan teks pilihan jawaban yang benar.\n"
                + "Contoh format:\n"
                + "1. B. Allah akan meninggikan orang-orang yang beriman...\n"
                + "2. B. Orang yang beriman dan orang yang berilmu pengetahuan\n\n"
                + "Teks Layar:\n" + trimmedScreen;

        geminiClient.streamAction(fastPrompt, "", "ask", new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {}
            @Override public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                String finalAnswer = cleanAiAnswer(fullText);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalAnswer);
                if (finalAnswer.isEmpty()) {
                    outputView.setText("Gagal mendapatkan jawaban dari AI.");
                    return;
                }
                // Tampilkan jawaban langsung di kotak panel keyboard tanpa mengetik ke kolom input aplikasi
                outputView.setText(finalAnswer);
                bottomActionRow.setVisibility(View.VISIBLE);
            }
            @Override public void onError(String msg) {
                isRequestRunning = false;
                updateUsageBanner();
                outputView.setText("Error: " + msg);
            }
        });
    }

    private String cleanAiAnswer(String rawResponse) {
        if (rawResponse == null) return "";
        String cleaned = rawResponse.replaceAll("(?s)<think>.*?</think>", "").trim();
        StringBuilder sb = new StringBuilder();
        for (String line : cleaned.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String lower = t.toLowerCase();
            if (lower.startsWith("berikut ") || lower.startsWith("jawaban yang benar") || lower.startsWith("tentu")) {
                continue;
            }
            if (sb.length() > 0) sb.append("\n");
            sb.append(t);
        }
        return sb.length() > 0 ? sb.toString() : cleaned;
    }

    private void runNormalAction(String action) {
        String editorText = readHostEditorText();
        aiOutputBuffer.setLength(0);
        isRequestRunning = true;
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Thinking...");
        bottomActionRow.setVisibility(View.GONE);

        geminiClient.streamAction(aiPromptBuffer.toString(), editorText, action, new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {
                if ("Thinking...".equals(outputView.getText().toString())) outputView.setText("");
                aiOutputBuffer.append(chunk);
                outputView.setText(aiOutputBuffer.toString());
            }
            @Override public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                bottomActionRow.setVisibility(fullText.isEmpty() ? View.GONE : View.VISIBLE);
            }
            @Override public void onError(String msg) { isRequestRunning = false; updateUsageBanner(); outputView.setText("Error: " + msg); }
        });
    }

    private String readHostEditorText() {
        InputConnection ic = ime.getCurrentInputConnection();
        if (ic == null) return "";
        ExtractedText et = ic.getExtractedText(new ExtractedTextRequest(), 0);
        return et != null && et.text != null ? et.text.toString() : "";
    }

    private void addActionButton(Context ctx, LinearLayout parent, String label, String action) {
        Button btn = makeSmallButton(ctx, label, "#1E293B");
        btn.setOnClickListener(v -> runNormalAction(action));
        parent.addView(btn);
    }

    private Button makeSmallButton(Context ctx, String label, String hexBg) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(hexBg));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(ctx, 32));
        lp.setMarginStart(dp(ctx, 5));
        b.setLayoutParams(lp);
        int hp = dp(ctx, 9);
        b.setPadding(hp, 0, hp, 0);
        return b;
    }

    private int dp(Context ctx, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }
            }
                
