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

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class AiStealthController {
    private static final String SECRET_TRIGGER = "..kodder";
    private static final Pattern TAG_NUM_PATTERN = Pattern.compile("\\[SOAL NOMOR (\\d{1,3})\\]");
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
            startProgressiveVerifiedSolve(currentText, "[Auto-Scan Aktif]");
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
        topRow.setGravity(Gravity.TOP);

        promptPreview = new TextView(ctx);
        promptPreview.setHint("Ketik teks/soal panjang di sini atau tekan Scan Soal...");
        promptPreview.setTextColor(Color.parseColor("#F8FAFC"));
        promptPreview.setHintTextColor(Color.parseColor("#94A3B8"));
        promptPreview.setBackgroundColor(Color.parseColor("#1E293B"));
        promptPreview.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        promptPreview.setMinLines(1);
        promptPreview.setMaxLines(4);
        promptPreview.setVerticalScrollBarEnabled(true);
        promptPreview.setMovementMethod(new ScrollingMovementMethod());
        int inPad = dp(ctx, 6);
        promptPreview.setPadding(inPad, inPad, inPad, inPad);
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

        Button clearBtn = makeSmallButton(ctx, "Clear", "#7F1D1D");
        clearBtn.setOnClickListener(v -> {
            aiPromptBuffer.setLength(0);
            promptPreview.setText("");
        });
        actionsRow.addView(clearBtn);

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
        outputView.setTextColor(Color.parseColor("#F8FAFC"));
        outputView.setBackgroundColor(Color.parseColor("#1E293B"));
        outputView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        outputView.setMaxLines(10);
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
                syncPromptPreview();
                return true;
            } else if (codePoint == 10) {
                aiPromptBuffer.append('\n');
                syncPromptPreview();
                return true;
            } else if (codePoint >= 32) {
                aiPromptBuffer.append((char) codePoint);
                syncPromptPreview();
                return true;
            }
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

    private void syncPromptPreview() {
        promptPreview.setText(aiPromptBuffer.toString());
        promptPreview.post(() -> {
            if (promptPreview.getLayout() != null) {
                int scrollAmount = promptPreview.getLayout().getLineTop(promptPreview.getLineCount()) - promptPreview.getHeight();
                promptPreview.scrollTo(0, Math.max(scrollAmount, 0));
            }
        });
    }

    private void pasteClipboardToPrompt() {
        ClipboardManager cm = (ClipboardManager) ime.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
            CharSequence pasted = cm.getPrimaryClip().getItemAt(0).coerceToText(ime);
            if (pasted != null && pasted.length() > 0) {
                if (aiPromptBuffer.length() > 0) aiPromptBuffer.append('\n');
                aiPromptBuffer.append(pasted.toString().trim());
                syncPromptPreview();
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
                outputView.setText("Tidak ada teks/gambar soal yang terbaca di layar.");
            }
            return;
        }
        lastScannedScreenText = screenText;
        startProgressiveVerifiedSolve(screenText, "[Scan & Verifikasi 8B->70B]");
    }

    private void manuallyReverifyAnswer() {
        if (isRequestRunning) return;
        String contextSource = !lastScannedScreenText.isEmpty() ? lastScannedScreenText : aiPromptBuffer.toString();
        if (contextSource.isEmpty()) return;
        startProgressiveVerifiedSolve(contextSource, "[Cek Ulang 8B->70B]");
    }

    private List<String> extractDetectedQuestionNumbers(String text) {
        List<String> nums = new ArrayList<>();
        Matcher m = TAG_NUM_PATTERN.matcher(text);
        while (m.find()) {
            String n = m.group(1);
            if (!nums.contains(n)) nums.add(n);
        }
        return nums;
    }

    private void startProgressiveVerifiedSolve(String rawScreenText, String statusLabel) {
        isRequestRunning = true;
        aiOutputBuffer.setLength(0);
        if (aiPromptBuffer.length() == 0) {
            promptPreview.setHint(statusLabel);
        }
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Tahap 1: AI 8B memindai -> Tahap 2: AI 70B mengaudit...");
        bottomActionRow.setVisibility(View.GONE);

        String trimmedScreen = rawScreenText.length() > 9500 ? rawScreenText.substring(0, 9500) : rawScreenText;
        List<String> detectedNums = extractDetectedQuestionNumbers(trimmedScreen);
        String numberLockRule = detectedNums.isEmpty()
                ? "- WAJIB gunakan nomor soal asli yang tertulis di depan setiap soal (JANGAN ubah menjadi 1, 2, 3 jika soal dimulai dari nomor lain).\n"
                : "- DAFTAR NOMOR SOAL YANG TERDETEKSI: " + String.join(", ", detectedNums) + ". Wajib gunakan nomor asli tersebut!\n";

        String extraNote = aiPromptBuffer.length() > 0 ? ("\nKeterangan Tambahan Pengguna:\n" + aiPromptBuffer.toString() + "\n") : "";

        String formatRules = numberLockRule
                + "- DILARANG menulis kalimat pembuka seperti 'Berikut adalah...' atau 'Jawaban:'.\n"
                + "- Petakan bentuk elemen UI soal ke jenis soal & format penulisan WAJIB berikut:\n"
                + "  1. [TIPE: BULAT / PG-BENAR-SALAH] -> Pilihan Ganda (1 jawaban) atau Benar/Salah:\n"
                + "     Format: Nomor. Huruf. Teks jawaban (contoh: 4. C. Yaumul Hisab atau 5. Benar)\n"
                + "  2. [TIPE: KOTAK CENTANG / PGK] -> Pilihan Ganda Kompleks:\n"
                + "     * ANALISIS MENDALAM: Periksa setiap opsi satu per satu! Jumlah jawaban benar bisa KURANG dari 2 (hanya 1), TEPAT 2, atau LEBIH dari 2 (3 atau 4 opsi benar).\n"
                + "     * FORMAT PENULISAN PGK WAJIB BERTINGKAT SEPERTI CONTOH INI:\n"
                + "       1A\n"
                + "       -D\n"
                + "       (atau jika tanpa huruf opsi: 2C lalu baris bawahnya -AUDITORI, masing-masing opsi tambahan diawali tanda minus '-' di baris baru tanpa spasi setelah minus!)\n"
                + "  3. [TIPE: PARAGRAF / ISIAN-URAIAN] -> Isian panjang atau Uraian/Esai:\n"
                + "     Format: Nomor. Jawaban uraian inti yang padat, jelas, dan akurat\n"
                + "  4. [TIPE: JAWABAN SINGKAT / ISIAN] -> Isian singkat:\n"
                + "     Format: Nomor. Jawaban singkat dan tepat\n"
                + "  5. Soal Menjodohkan -> WAJIB berikan minimal 2 pasangan jawaban yang tepat (contoh: 7. 1) Premis A -> Pasangan X | 2) Premis B -> Pasangan Y)\n";

        String fullPrompt = "Kerjakan SEMUA soal (tulisan maupun gambar) di bawah ini dengan ketelitian 100%.\n"
                + "Pertama tulis analisis tiap soal (khusus PGK uji semua opsi apakah benar <2, =2, atau >2) di dalam <analisis>...</analisis>, lalu tulis JAWABAN FINAL setelah </analisis>.\n\n"
                + "ATURAN FORMAT:\n" + formatRules + extraNote + "\n"
                + "Data Soal Layar:\n" + trimmedScreen;

        geminiClient.solveWithProgressiveVerification(fullPrompt, formatRules, new GeminiImeClient.StreamCallback() {
            @Override public void onToken(String chunk) {}
            @Override public void onComplete(String fullText) {
                isRequestRunning = false;
                updateUsageBanner();
                String finalAnswer = alignAnswerNumbersWithQuestions(cleanAiAnswer(fullText), detectedNums);
                aiOutputBuffer.setLength(0);
                aiOutputBuffer.append(finalAnswer);
                if (finalAnswer.isEmpty()) {
                    outputView.setText("Gagal mendapatkan jawaban dari AI.");
                    return;
                }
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

    private String alignAnswerNumbersWithQuestions(String answerText, List<String> expectedNums) {
        if (answerText == null || answerText.isEmpty() || expectedNums == null || expectedNums.isEmpty()) {
            return answerText;
        }
        String[] lines = answerText.split("\\r?\\n");
        List<Integer> primaryAnswerLines = new ArrayList<>();
        // Cocokkan baris utama soal seperti "1. C..." atau "1A" (abaikan sub-baris PGK yang diawali "-")
        Pattern primaryLinePattern = Pattern.compile("^(\\d{1,3})(?:\\s*[.):\\-]\\s*(.*)|([A-Za-z].*))$");

        for (int i = 0; i < lines.length; i++) {
            String trimmed = lines[i].trim();
            if (trimmed.startsWith("-")) continue;
            if (primaryLinePattern.matcher(trimmed).matches()) {
                primaryAnswerLines.add(i);
            }
        }

        if (primaryAnswerLines.size() == expectedNums.size()) {
            for (int k = 0; k < primaryAnswerLines.size(); k++) {
                int lineIdx = primaryAnswerLines.get(k);
                String trimmed = lines[lineIdx].trim();
                Matcher m = primaryLinePattern.matcher(trimmed);
                if (m.matches()) {
                    if (m.group(2) != null) {
                        lines[lineIdx] = expectedNums.get(k) + ". " + m.group(2);
                    } else if (m.group(3) != null) {
                        lines[lineIdx] = expectedNums.get(k) + m.group(3);
                    }
                }
            }
            StringBuilder rebuilt = new StringBuilder();
            for (String l : lines) {
                if (rebuilt.length() > 0) rebuilt.append("\n");
                rebuilt.append(l);
            }
            return rebuilt.toString();
        }
        return answerText;
    }

        private String cleanAiAnswer(String rawResponse) {
        if (rawResponse == null) return "";
        String cleaned = rawResponse
                .replaceAll("(?s)<think>.*?</think>", "")
                .replaceAll("(?s)<analisis>.*?</analisis>", "")
                .trim();
        StringBuilder sb = new StringBuilder();
        for (String line : cleaned.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String lower = t.toLowerCase();
            if (lower.startsWith("berikut ") || lower.startsWith("jawaban yang benar") || lower.startsWith("tentu") || lower.startsWith("jawaban final")) {
                continue;
            }
            if (sb.length() > 0) sb.append("\n");
            sb.append(t);
        }
        return sb.length() > 0 ? sb.toString() : cleaned;
    }

    private void runNormalAction(String action) {
        String editorText = readHostEditorText();
        String combinedPrompt = aiPromptBuffer.toString().trim();
        if ("ask".equals(action) && !lastScannedScreenText.isEmpty() && !combinedPrompt.isEmpty()) {
            startProgressiveVerifiedSolve(lastScannedScreenText, "[Gabungan Layar + Ketikan]");
            return;
        }
        aiOutputBuffer.setLength(0);
        isRequestRunning = true;
        outputView.setVisibility(View.VISIBLE);
        outputView.setText("Thinking...");
        bottomActionRow.setVisibility(View.GONE);

        geminiClient.streamAction(combinedPrompt, editorText, action, new GeminiImeClient.StreamCallback() {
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
            @Override public void onError(String msg) {
                isRequestRunning = false;
                updateUsageBanner();
                outputView.setText("Error: " + msg);
            }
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
