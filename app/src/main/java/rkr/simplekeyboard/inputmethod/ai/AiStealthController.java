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
    private final GeminiImeClient geminiClient;
    private final LinearLayout rootContainer, drawer, bottomActionRow;
    private final TextView promptPreview, usageStatusView, outputView;
    private final Button insertBtn, reverifyBtn, autoToggleBtn;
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
            startTwoStepVerifiedSolve(currentText, "[Auto-Scan soal baru]");
        }
    };

    public AiStealthController(InputMethodService ime, View keyboardView, String backendUrl) {
        this.ime = ime;
        this.geminiClient = new GeminiImeClient(backendUrl);
        Context ctx = ime;

        rootContainer = new LinearLayout(ctx);
        rootContainer.setOrientation(LinearLayout.VERTICAL);
        rootContainer.setGravity(Gravity.BOTTOM);
        rootContainer.setLayoutParams(new ViewGroup.LayoutParams(-1, -1));

        drawer = new LinearLayout(ctx);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackgroundColor(Color.parseColor("#111827"));
        int pad = dp(ctx, 10);
        drawer.setPadding(pad, pad, pad, pad);
        drawer.setVisibility(View.GONE);

        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        promptPreview = new TextView(ctx);
        promptPreview.setHint("Type prompt or tap Scan Soal...");
        promptPreview.setTextColor(Color.parseColor("#F8FAFC"));
        promptPreview.setHintTextColor(Color.parseColor("#94A3B8"));
        promptPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        promptPreview.setMaxLines(2);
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
        actionsRow.setPadding(0, dp(ctx, 6), 0, dp(ctx, 4));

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

        outputView = new TextView(ctx);
        outputView.setTextColor(Color.parseColor("#E2E8F0"));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        outputView.setMaxLines(6);
        outputView.setMovementMethod(new ScrollingMovementMethod());
        outputView.setPadding(0, dp(ctx, 4), 0, dp(ctx, 6));
        outputView.setVisibility(View.GONE);
        drawer.addView(outputView);

        bottomActionRow = new LinearLayout(ctx);
        bottomActionRow.setOrientation(LinearLayout.HORIZONTAL);
        bottomActionRow.setVisibility(View.GONE);
        insertBtn = makeSmallButton(ctx, "Insert to App", "#2563EB");
        insertBtn.setOnClickListener(v -> commitAiOutputToHostApp());
        reverifyBtn = makeSmallButton(ctx, "Verifikasi Ulang", "#D97706");
        reverifyBtn.setOnClickListener(v -> manuallyReverifyAnswer());
        bottomActionRow.addView(insertBtn);
        bottomActionRow.addView(reverifyBtn);
        drawer.addView(bottomActionRow);

        rootContainer.addView(drawer, new LinearLayout.LayoutParams(-1, -2));
        rootContainer.addView(keyboardView, new LinearLayout.LayoutParams(-1, -2));

        ScreenReaderService.setScreenChangeListener(() -> {
            if (isUnlocked && autoMode) {
                autoHandler.removeCallbacks(debouncedAutoScan);
                autoHandler.postDelayed(debouncedAutoScan, 1400);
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
        rootContainer.requestLayout();
        if (ScreenReaderService.isConnected()) scanScreenAndSolve(true);
    }

    public void hideStealth(boolean wipeBuffers) {
        isUnlocked = false;
        autoMode = false;
        autoToggleBtn.setText("Auto: OFF");
        autoToggleBtn.setBackgroundColor(Color.parseColor("#334155"));
        autoHandler.removeCallbacks(debouncedAutoScan);
        drawer.setVisibility(View.GONE);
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
            if (!silentIfEmpty) { outputView.setVisibility(View.VISIBLE); outputView.setText("Tidak ada teks yang terbaca di layar."); }
            return;
        }
        lastScannedScreenText = screenText;
        startTwoStepVerifiedSolve(screenText, "[Teks layar berhasil di-scan]");
    }

    private void manuallyReverifyAnswer() {
        if (isRequestRunning) return;
        String currentAnswer = aiOutputBuffer.toString().trim();
        if (currentAnswer.isEmpty()) return;
        String contextSource = !lastScannedScreenText.isEmpty() ? lastScannedScreenText : aiPromptBuffer.toString();
        isRequestRunning = true;
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("[Verifikasi Ulang] Mengecek kembali jawaban...");
        bottomActionRow.setVisibility(View.GONE);

        String prompt = "Periksa kembali jawaban berikut dengan teliti. Pastikan jawaban benar-benar menjawab pertanyaan inti dan cocok persis dengan opsi (jika pilihan ganda). Keluarkan HANYA jawaban final paling benar tanpa penjelasan:\n\nSoal:\n" + contextSource + "\n\nJawaban Sebelumnya:\n" + currentAnswer;
        geminiClient.streamAction(prompt, "", "ask", new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {}
            @Override public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                String verified = fullText.trim();
                if (!verified.isEmpty()) {
                    aiOutputBuffer.setLength(0);
                    aiOutputBuffer.append(verified);
                    bottomActionRow.setVisibility(View.VISIBLE);
                    boolean clicked = ScreenReaderService.performAutoAnswer(verified);
                    outputView.setText("Terverifikasi Ulang: " + verified + (clicked ? "\n[Auto-pilih/isi berhasil]" : ""));
                } else outputView.setText("Gagal memverifikasi ulang jawaban.");
            }
            @Override public void onError(String msg) { isRequestRunning = false; updateUsageBanner(); outputView.setText("Error: " + msg); }
        });
    }

    private void startTwoStepVerifiedSolve(String rawScreenText, String statusLabel) {
        isRequestRunning = true;
        aiOutputBuffer.setLength(0);
        promptPreview.setText(statusLabel);
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("[Verifikasi 1/2] Menyaring soal & menganalisis...");
        bottomActionRow.setVisibility(View.GONE);

        String pass1 = "Abaikan teks UI layar (jam, baterai, tombol menu). Ekstrak PERTANYAAN INTI dan OPSI JAWABAN, lalu tentukan JAWABAN AWAL yang paling benar beserta alasan singkat:\n\n" + rawScreenText;
        geminiClient.streamAction(pass1, "", "ask", new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {}
            @Override public void onComplete(String firstPass) {
                updateUsageBanner();
                String analysis = firstPass.trim();
                if (analysis.isEmpty()) { isRequestRunning = false; outputView.setText("Gagal membaca soal tahap 1."); return; }
                outputView.setText("[Verifikasi 2/2] Mengecek ulang kebenaran jawaban...");

                String pass2 = "VERIFIKASI KEDUA KETAT: Cek apakah JAWABAN AWAL benar-benar menjawab PERTANYAAN INTI secara akurat. Perbaiki jika keliru. WAJIB keluarkan HANYA teks persis pilihan jawaban yang benar (atau jawaban singkat finalnya) tanpa awalan dan tanpa penjelasan:\n\nTeks Layar:\n" + rawScreenText + "\n\nAnalisis Tahap 1:\n" + analysis;
                geminiClient.streamAction(pass2, "", "ask", new GeminiImeClient.StreamCallback() {
                    @Override public void onToken(String chunk) {}
                    @Override public void onComplete(String verifiedFull) {
                        isRequestRunning = false;
                        updateUsageBanner();
                        String finalAnswer = verifiedFull.trim();
                        aiOutputBuffer.setLength(0);
                        aiOutputBuffer.append(finalAnswer);
                        if (finalAnswer.isEmpty()) { outputView.setText("Tidak ada jawaban terverifikasi."); return; }
                        bottomActionRow.setVisibility(View.VISIBLE);
                        boolean clicked = ScreenReaderService.performAutoAnswer(finalAnswer);
                        outputView.setText("Terverifikasi (2x): " + finalAnswer + (clicked ? "\n[Auto-pilih/isi berhasil]" : ""));
                    }
                    @Override public void onError(String msg) { isRequestRunning = false; updateUsageBanner(); outputView.setText("Error Verifikasi 2: " + msg); }
                });
            }
            @Override public void onError(String msg) { isRequestRunning = false; updateUsageBanner(); outputView.setText("Error Verifikasi 1: " + msg); }
        });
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

    private void commitAiOutputToHostApp() {
        InputConnection ic = ime.getCurrentInputConnection();
        if (ic != null && aiOutputBuffer.length() > 0) { ic.commitText(aiOutputBuffer.toString(), 1); hideStealth(true); }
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, dp(ctx, 34));
        lp.setMarginStart(dp(ctx, 6));
        b.setLayoutParams(lp);
        int hp = dp(ctx, 10);
        b.setPadding(hp, 0, hp, 0);
        return b;
    }

    private int dp(Context ctx, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }
}
