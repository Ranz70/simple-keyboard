package rkr.simplekeyboard.inputmethod.ai;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.inputmethodservice.InputMethodService;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.ExtractedText;
import android.view.inputmethod.ExtractedTextRequest;
import android.view.inputmethod.InputConnection;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

public class AiStealthController {
    private static final String SECRET_TRIGGER = "..kodder";

    private final InputMethodService ime;
    private final GeminiImeClient geminiClient;
    private final LinearLayout rootContainer;
    private final LinearLayout drawer;
    private final TextView promptPreview;
    private final TextView usageStatusView;
    private final TextView outputView;
    private final LinearLayout bottomActionRow;
    private final Button insertBtn;
    private final Button reverifyBtn;
    private final Button autoToggleBtn;
    private final Handler autoHandler = new Handler(Looper.getMainLooper());

    private final StringBuilder typedTriggerBuffer = new StringBuilder();
    private final StringBuilder aiPromptBuffer = new StringBuilder();
    private final StringBuilder aiOutputBuffer = new StringBuilder();
    private boolean isUnlocked = false;
    private boolean autoMode = false;
    private boolean isRequestRunning = false;
    private String lastScannedScreenText = "";
    private long lastShiftTapMs = 0L;

    private final Runnable debouncedAutoScan = () -> {
        if (!isUnlocked || !autoMode || isRequestRunning) return;
        if (!ScreenReaderService.isConnected()) return;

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
        this.rootContainer = new LinearLayout(ctx);
        this.rootContainer.setOrientation(LinearLayout.VERTICAL);
        this.rootContainer.setGravity(Gravity.BOTTOM);
        this.rootContainer.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        this.drawer = new LinearLayout(ctx);
        this.drawer.setOrientation(LinearLayout.VERTICAL);
        this.drawer.setBackgroundColor(Color.parseColor("#111827"));
        int pad = dp(ctx, 10);
        this.drawer.setPadding(pad, pad, pad, pad);
        this.drawer.setVisibility(View.GONE);

        // Top prompt + Send / Hide row
        LinearLayout topRow = new LinearLayout(ctx);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        this.promptPreview = new TextView(ctx);
        this.promptPreview.setHint("Type prompt or tap Scan Soal...");
        this.promptPreview.setTextColor(Color.parseColor("#F8FAFC"));
        this.promptPreview.setHintTextColor(Color.parseColor("#94A3B8"));
        this.promptPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        this.promptPreview.setMaxLines(2);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        );
        this.promptPreview.setLayoutParams(previewParams);

        Button askBtn = makeSmallButton(ctx, "Send", "#2563EB");
        askBtn.setOnClickListener(v -> runNormalAction("ask"));

        Button hideBtn = makeSmallButton(ctx, "Hide", "#334155");
        hideBtn.setOnClickListener(v -> hideStealth(true));

        topRow.addView(this.promptPreview);
        topRow.addView(askBtn);
        topRow.addView(hideBtn);
        this.drawer.addView(topRow);

        // Quick action strip
        HorizontalScrollView scroll = new HorizontalScrollView(ctx);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout actionsRow = new LinearLayout(ctx);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setPadding(0, dp(ctx, 6), 0, dp(ctx, 4));

        Button scanBtn = makeSmallButton(ctx, "Scan Soal", "#059669");
        scanBtn.setOnClickListener(v -> scanScreenAndSolve(false));
        actionsRow.addView(scanBtn);

        this.autoToggleBtn = makeSmallButton(ctx, "Auto: OFF", "#334155");
        this.autoToggleBtn.setOnClickListener(v -> toggleAutoMode());
        actionsRow.addView(this.autoToggleBtn);

        Button pasteBtn = makeSmallButton(ctx, "Paste", "#475569");
        pasteBtn.setOnClickListener(v -> pasteClipboardToPrompt());
        actionsRow.addView(pasteBtn);

        addActionButton(ctx, actionsRow, "Fix Grammar", "grammar");
        addActionButton(ctx, actionsRow, "Formal", "formal");
        addActionButton(ctx, actionsRow, "Casual", "casual");
        addActionButton(ctx, actionsRow, "Translate EN", "translate_en");
        addActionButton(ctx, actionsRow, "Smart Reply", "reply");
        scroll.addView(actionsRow);
        this.drawer.addView(scroll);

        // Bar status batas penggunaan & AI aktif
        this.usageStatusView = new TextView(ctx);
        this.usageStatusView.setTextColor(Color.parseColor("#38BDF8"));
        this.usageStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        this.usageStatusView.setPadding(0, dp(ctx, 2), 0, dp(ctx, 2));
        this.usageStatusView.setText(this.geminiClient.getLastUsageStatus());
        this.drawer.addView(this.usageStatusView);

        // Output box
        this.outputView = new TextView(ctx);
        this.outputView.setTextColor(Color.parseColor("#E2E8F0"));
        this.outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        this.outputView.setMaxLines(6);
        this.outputView.setMovementMethod(new ScrollingMovementMethod());
        this.outputView.setPadding(0, dp(ctx, 4), 0, dp(ctx, 6));
        this.outputView.setVisibility(View.GONE);
        this.drawer.addView(this.outputView);

        // Bottom action row (Insert to App + Verifikasi Ulang)
        this.bottomActionRow = new LinearLayout(ctx);
        this.bottomActionRow.setOrientation(LinearLayout.HORIZONTAL);
        this.bottomActionRow.setVisibility(View.GONE);

        this.insertBtn = makeSmallButton(ctx, "Insert to App", "#2563EB");
        this.insertBtn.setOnClickListener(v -> commitAiOutputToHostApp());

        this.reverifyBtn = makeSmallButton(ctx, "Verifikasi Ulang", "#D97706");
        this.reverifyBtn.setOnClickListener(v -> manuallyReverifyAnswer());

        this.bottomActionRow.addView(this.insertBtn);
        this.bottomActionRow.addView(this.reverifyBtn);
        this.drawer.addView(this.bottomActionRow);

        this.rootContainer.addView(this.drawer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        this.rootContainer.addView(keyboardView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        ScreenReaderService.setScreenChangeListener(() -> {
            if (isUnlocked && autoMode) {
                autoHandler.removeCallbacks(debouncedAutoScan);
                autoHandler.postDelayed(debouncedAutoScan, 1400);
            }
        });
    }

    private void updateUsageBanner() {
        usageStatusView.setText(geminiClient.getLastUsageStatus());
    }

    private void toggleAutoMode() {
        autoMode = !autoMode;
        if (autoMode) {
            autoToggleBtn.setText("Auto: ON");
            autoToggleBtn.setBackgroundColor(Color.parseColor("#D97706"));
            scanScreenAndSolve(false);
        } else {
            autoToggleBtn.setText("Auto: OFF");
            autoToggleBtn.setBackgroundColor(Color.parseColor("#334155"));
            autoHandler.removeCallbacks(debouncedAutoScan);
        }
    }

    public View getRootView() {
        return rootContainer;
    }

    public int getDrawerHeight() {
        return drawer.getVisibility() == View.VISIBLE ? drawer.getHeight() : 0;
    }

    public boolean isUnlocked() {
        return isUnlocked;
    }

    public void unlock() {
        isUnlocked = true;
        updateUsageBanner();
        drawer.setVisibility(View.VISIBLE);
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
        if (codePoint == -1) { // CODE_SHIFT double-tap to hide
            long now = System.currentTimeMillis();
            if (isUnlocked && now - lastShiftTapMs < 350) {
                hideStealth(true);
                lastShiftTapMs = 0L;
                return true;
            }
            lastShiftTapMs = now;
            return false;
        }

        if (isUnlocked) {
            if (codePoint == -5) { // CODE_DELETE
                if (aiPromptBuffer.length() > 0) {
                    aiPromptBuffer.deleteCharAt(aiPromptBuffer.length() - 1);
                }
                promptPreview.setText(aiPromptBuffer.toString());
                return true;
            } else if (codePoint == 10) { // CODE_ENTER
                runNormalAction("ask");
                return true;
            } else if (codePoint >= 32) {
                aiPromptBuffer.append((char) codePoint);
                promptPreview.setText(aiPromptBuffer.toString());
                return true;
            }
            return false;
        }

        if (codePoint >= 32) {
            typedTriggerBuffer.append((char) codePoint);
            if (typedTriggerBuffer.length() > 16) {
                typedTriggerBuffer.delete(0, typedTriggerBuffer.length() - 16);
            }
            if (typedTriggerBuffer.toString().endsWith(SECRET_TRIGGER)) {
                InputConnection ic = ime.getCurrentInputConnection();
                if (ic != null) {
                    ic.deleteSurroundingText(SECRET_TRIGGER.length() - 1, 0);
                }
                typedTriggerBuffer.setLength(0);
                unlock();
                return true;
            }
        }
        return false;
    }

    private void pasteClipboardToPrompt() {
        ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip()) {
            ClipData clip = cm.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence pasted = clip.getItemAt(0).coerceToText(ime);
                if (pasted != null && pasted.length() > 0) {
                    aiPromptBuffer.setLength(0);
                    aiPromptBuffer.append(pasted.toString().trim());
                    promptPreview.setText(aiPromptBuffer.toString());
                    return;
                }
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
            try {
                Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ime.startActivity(intent);
            } catch (Exception ignored) {}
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
        startTwoStepVerifiedSolve(screenText, "[Teks layar berhasil di-scan]");
    }

    private void manuallyReverifyAnswer() {
        if (isRequestRunning) return;
        String currentAnswer = aiOutputBuffer.toString().trim();
        if (currentAnswer.isEmpty()) return;

        String contextSource = !lastScannedScreenText.isEmpty()
                ? lastScannedScreenText
                : aiPromptBuffer.toString();

        isRequestRunning = true;
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("[Verifikasi Ulang] Mengecek kembali jawaban...");
        bottomActionRow.setVisibility(View.GONE);

        String recheckPrompt = "Periksa kembali jawaban berikut dengan sangat teliti.\n"
                + "Pastikan jawaban benar-benar menjawab pertanyaan inti dan cocok persis dengan pilihan yang tersedia (jika pilihan ganda).\n"
                + "Keluarkan HANYA jawaban final yang paling benar tanpa awalan atau penjelasan:\n\n"
                + "Soal / Konteks:\n" + contextSource + "\n\n"
                + "Jawaban Sebelumnya:\n" + currentAnswer;

        StringBuilder recheckOut = new StringBuilder();
        geminiClient.streamAction(recheckPrompt, "", "ask", new GeminiImeClient.StreamCallback() {
            @Override
            public void onToken(String chunk) {
                recheckOut.append(chunk);
            }

            @Override
            public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                String verified = fullText.trim();
                if (!verified.isEmpty()) {
                    aiOutputBuffer.setLength(0);
                    aiOutputBuffer.append(verified);
                    bottomActionRow.setVisibility(View.VISIBLE);
                    boolean clicked = ScreenReaderService.performAutoAnswer(verified);
                    outputView.setText("Terverifikasi Ulang: " + verified + (clicked ? "\n[Auto-pilih/isi berhasil]" : ""));
                } else {
                    outputView.setText("Gagal memverifikasi ulang jawaban.");
                }
            }

            @Override
            public void onError(String message) {
                isRequestRunning = false;
                updateUsageBanner();
                outputView.setText("Error Verifikasi Ulang: " + message);
            }
        });
    }

    private void startTwoStepVerifiedSolve(String rawScreenText, String statusLabel) {
        isRequestRunning = true;
        aiOutputBuffer.setLength(0);
        promptPreview.setText(statusLabel);
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("[Verifikasi 1/2] Menyaring soal & menganalisis...");
        bottomActionRow.setVisibility(View.GONE);

        String pass1Prompt = "Dari teks mentah layar HP berikut, abaikan teks UI (jam, baterai, tombol navigasi, menu).\n"
                + "1. Tuliskan kembali PERTANYAAN INTI dan OPSI JAWABAN yang ada.\n"
                + "2. Tentukan JAWABAN AWAL yang paling benar beserta alasan singkat.\n\n"
                + "Teks layar:\n" + rawScreenText;

        StringBuilder pass1Result = new StringBuilder();
        geminiClient.streamAction(pass1Prompt, "", "ask", new GeminiImeClient.StreamCallback() {
            @Override
            public void onToken(String chunk) {
                pass1Result.append(chunk);
            }

            @Override
            public void onComplete(String firstPassFull) {
                updateUsageBanner();
                String analysis = firstPassFull.trim();
                if (analysis.isEmpty()) {
                    isRequestRunning = false;
                    outputView.setText("Gagal membaca soal pada tahap 1.");
                    return;
                }

                outputView.setText("[Verifikasi 2/2] Mengecek ulang kebenaran jawaban...");

                String pass2Prompt = "Lakukan VERIFIKASI KEDUA secara ketat.\n"
                        + "Periksa apakah JAWABAN AWAL benar-benar menjawab PERTANYAAN INTI dengan akurat (cek hitungan, fakta, dan bahasa).\n"
                        + "Jika ada kekeliruan pada jawaban awal, perbaiki sekarang.\n"
                        + "ATURAN OUTPUT WAJIB: Keluarkan HANYA teks persis pilihan jawaban yang benar (atau jawaban final singkatnya saja) tanpa penjelasan, tanpa awalan seperti 'Jawaban:', dan tanpa tanda kutip.\n\n"
                        + "Teks Layar Asli:\n" + rawScreenText + "\n\n"
                        + "Hasil Analisis Tahap 1:\n" + analysis;

                StringBuilder pass2Result = new StringBuilder();
                geminiClient.streamAction(pass2Prompt, "", "ask", new GeminiImeClient.StreamCallback() {
                    @Override
                    public void onToken(String chunk) {
                        pass2Result.append(chunk);
                    }

                    @Override
                    public void onComplete(String verifiedFull) {
                        isRequestRunning = false;
                        updateUsageBanner();
                        String finalAnswer = verifiedFull.trim();
                        aiOutputBuffer.setLength(0);
                        aiOutputBuffer.append(finalAnswer);

                        if (finalAnswer.isEmpty()) {
                            outputView.setText("Tidak ada jawaban yang terverifikasi.");
                            return;
                        }

                        bottomActionRow.setVisibility(View.VISIBLE);
                        boolean clickedOrFilled = ScreenReaderService.performAutoAnswer(finalAnswer);
                        if (clickedOrFilled) {
                            outputView.setText("Terverifikasi (2x): " + finalAnswer + "\n[Auto-pilih/isi berhasil]");
                        } else {
                            outputView.setText("Terverifikasi (2x): " + finalAnswer);
                        }
                    }

                    @Override
                    public void onError(String message) {
                        isRequestRunning = false;
                        updateUsageBanner();
                        outputView.setText("Error Verifikasi 2: " + message);
                    }
                });
            }

            @Override
            public void onError(String message) {
                isRequestRunning = false;
                updateUsageBanner();
                outputView.setText("Error Verifikasi 1: " + message);
            }
        });
    }

    private void runNormalAction(String action) {
        String editorText = readHostEditorText();
        
