package rkr.simplekeyboard.inputmethod.ai;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rkr.simplekeyboard.inputmethod.BuildConfig;

public class GeminiImeClient {
    private static class ProviderTarget {
        final String name;
        final String endpoint;
        final String apiKey;
        final String model;
        final boolean isSmartTier;
        final boolean isNativeGemini;

        ProviderTarget(String name, String endpoint, String apiKey, String model, boolean isSmartTier, boolean isNativeGemini) {
            this.name = name;
            this.endpoint = endpoint;
            this.apiKey = apiKey;
            this.model = model;
            this.isSmartTier = isSmartTier;
            this.isNativeGemini = isNativeGemini;
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile String lastUsageStatus = "Verifikasi Berantai 8B -> Gemini/70B Siap";

    public interface StreamCallback {
        void onToken(String chunk);
        void onComplete(String fullText);
        void onError(String message);
    }

    public GeminiImeClient(String ignoredEndpointUrl) {}

    public String getLastUsageStatus() {
        return lastUsageStatus;
    }

    private List<ProviderTarget> buildOrderedTargets() {
        List<ProviderTarget> targets = new ArrayList<>();

        String groqKey = safeTrim(BuildConfig.GROQ_API_KEY);
        String cfAccountId = safeTrim(BuildConfig.CF_ACCOUNT_ID);
        String cfToken = safeTrim(BuildConfig.CF_API_TOKEN);
        String openrouterKey = safeTrim(BuildConfig.OPENROUTER_API_KEY);
        String geminiKey = safeTrim(BuildConfig.GEMINI_API_KEY);
        String cfUrl = (!cfAccountId.isEmpty() && !cfToken.isEmpty())
                ? "https://api.cloudflare.com/client/v4/accounts/" + cfAccountId + "/ai/v1/chat/completions"
                : "";

        // Tier 1: AI Paling Ringan (Penyusun Draf Awal)
        if (!groqKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Groq 8B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    groqKey,
                    "llama-3.1-8b-instant",
                    false,
                    false
            ));
        }
        if (!cfUrl.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Cloudflare 8B",
                    cfUrl,
                    cfToken,
                    "@cf/meta/llama-3.1-8b-instruct-fast",
                    false,
                    false
            ));
        }

        // Tier 2: AI Paling Pintar (Prioritas Utama: Native Gemini 2.5 Flash -> Groq 70B -> Cloudflare 70B -> OpenRouter)
        if (!geminiKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Gemini 2.5 Flash",
                    "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=" + geminiKey,
                    geminiKey,
                    "gemini-2.5-flash",
                    true,
                    true
            ));
        }
        if (!groqKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Groq 70B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    groqKey,
                    "llama-3.3-70b-versatile",
                    true,
                    false
            ));
        }
        if (!cfUrl.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Cloudflare 70B",
                    cfUrl,
                    cfToken,
                    "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                    true,
                    false
            ));
        }
        if (!openrouterKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "OpenRouter",
                    "https://openrouter.ai/api/v1/chat/completions",
                    openrouterKey,
                    "openrouter/free",
                    true,
                    false
            ));
        }

        return targets;
    }

    public void solveWithProgressiveVerification(String initialPrompt, String formatRules, StreamCallback callback) {
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> allTargets = buildOrderedTargets();
            if (allTargets.isEmpty()) {
                lastUsageStatus = "API Key belum diisi di GitHub Secrets";
                postError(callback, "Belum ada API Key yang terpasang.");
                return;
            }

            List<ProviderTarget> draftModels = new ArrayList<>();
            List<ProviderTarget> smartModels = new ArrayList<>();
            for (ProviderTarget t : allTargets) {
                if (t.isSmartTier) smartModels.add(t);
                else draftModels.add(t);
            }

            String systemInstruction = "Kamu adalah pakar akademik dan korektor ujian yang menjawab dengan akurasi 100% sesuai tipe elemen UI soal.";
            String draftAnswer = "";
            String draftUsedName = "";

            for (ProviderTarget draftTarget : draftModels) {
                String res = executeSingleSync(draftTarget, systemInstruction, initialPrompt);
                if (isValidResponse(res)) {
                    draftAnswer = res.trim();
                    draftUsedName = draftTarget.name;
                    break;
                }
            }

            String finalAnswer = "";
            String smartUsedName = "";
            String lastErr = "Gagal menghubungi AI korektor";

            String verifyPrompt = draftAnswer.isEmpty()
                    ? initialPrompt
                    : "Berikut adalah SOAL UJIAN beserta DRAF JAWABAN AWAL dari asisten junior.\n"
                    + "TUGASMU SEBAGAI AUDITOR AHLI:\n"
                    + "1. Periksa kebenaran setiap jawaban pada draf awal secara mandiri dari nol.\n"
                    + "2. Perbaiki SEMUA jawaban yang keliru, kurang tepat, atau salah format!\n"
                    + "3. Pastikan seluruh aturan format di bawah ini dipatuhi 100%:\n"
                    + formatRules + "\n\n"
                    + "=== DATA SOAL ===\n" + initialPrompt + "\n\n"
                    + "=== DRAF JAWABAN AWAL (" + draftUsedName + ") ===\n" + draftAnswer + "\n\n"
                    + "Tulis analisis koreksi di dalam <analisis>...</analisis>, lalu tulis JAWABAN FINAL YANG SUDAH DIPERBAIKI setelah </analisis>:";

            List<ProviderTarget> finalPool = !smartModels.isEmpty() ? smartModels : draftModels;
            for (ProviderTarget smartTarget : finalPool) {
                String res = executeSingleSync(smartTarget, systemInstruction, verifyPrompt);
                if (isValidResponse(res)) {
                    finalAnswer = res.trim();
                    smartUsedName = smartTarget.name;
                    break;
                } else {
                    lastErr = "Gagal pada " + smartTarget.name;
                }
            }

            if (!isValidResponse(finalAnswer) && isValidResponse(draftAnswer)) {
                finalAnswer = draftAnswer;
                smartUsedName = draftUsedName + " (fallback)";
            }

            if (!isValidResponse(finalAnswer)) {
                lastUsageStatus = "Semua AI gagal merespons";
                postError(callback, lastErr);
                return;
            }

            double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
            String chainLabel = (!draftUsedName.isEmpty() && !draftUsedName.equals(smartUsedName))
                    ? (draftUsedName + " -> " + smartUsedName)
                    : smartUsedName;
            lastUsageStatus = String.format("%.1fdtk | %s", elapsedSec, chainLabel);

            String outputToReturn = finalAnswer;
            mainHandler.post(() -> callback.onComplete(outputToReturn));
        });
    }

    private boolean isValidResponse(String s) {
        if (s == null) return false;
        String t = s.trim();
        return !t.isEmpty() && !"null".equalsIgnoreCase(t);
    }

    private String executeSingleSync(ProviderTarget target, String systemText, String userText) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            if (target.isNativeGemini) {
                JSONArray sysParts = new JSONArray().put(new JSONObject().put("text", systemText));
                body.put("systemInstruction", new JSONObject().put("parts", sysParts));

                JSONArray userParts = new JSONArray().put(new JSONObject().put("text", userText));
                JSONArray contents = new JSONArray().put(new JSONObject().put("role", "user").put("parts", userParts));
                body.put("contents", contents);

                JSONObject genConfig = new JSONObject();
                genConfig.put("temperature", 0.0);
                genConfig.put("maxOutputTokens", 1400);
                genConfig.put("thinkingConfig", new JSONObject().put("thinkingBudget", 0));
                body.put("generationConfig", genConfig);
            } else {
                JSONArray messages = new JSONArray();
                messages.put(new JSONObject().put("role", "system").put("content", systemText));
                messages.put(new JSONObject().put("role", "user").put("content", userText));

                body.put("model", target.model);
                body.put("messages", messages);
                body.put("temperature", 0.0);
                body.put("max_tokens", 1400);
                body.put("stream", false);
            }

            URL url = new URL(target.endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(20000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            if (!target.isNativeGemini) {
                conn.setRequestProperty("Authorization", "Bearer " + target.apiKey);
                if (target.endpoint.contains("openrouter.ai")) {
                    conn.setRequestProperty("HTTP-Referer", "https://github.com/ranzship/simple-keyboard");
                    conn.setRequestProperty("X-Title", "Simple Keyboard AI");
                }
            }

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }

            String rawJson = readStream(conn.getInputStream());
            JSONObject obj = new JSONObject(rawJson);

            if (target.isNativeGemini) {
                JSONArray candidates = obj.optJSONArray("candidates");
                if (candidates == null || candidates.length() == 0) return null;
                JSONObject contentObj = candidates.optJSONObject(0).optJSONObject("content");
                if (contentObj == null) return null;
                JSONArray parts = contentObj.optJSONArray("parts");
                if (parts == null || parts.length() == 0) return null;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.optJSONObject(i);
                    if (p != null && !p.optBoolean("thought", false)) {
                        String txt = p.optString("text", "");
                        if (!"null".equalsIgnoreCase(txt.trim())) {
                            sb.append(txt);
                        }
                    }
                }
                String extracted = sb.toString().trim();
                return isValidResponse(extracted) ? extracted : null;
            } else {
                JSONArray choices = obj.optJSONArray("choices");
                if (choices == null || choices.length() == 0) return null;
                JSONObject msgObj = choices.optJSONObject(0).optJSONObject("message");
                if (msgObj == null) return null;
                String content = msgObj.isNull("content") ? "" : msgObj.optString("content", "").trim();
                if (!isValidResponse(content) && !msgObj.isNull("reasoning")) {
                    content = msgObj.optString("reasoning", "").trim();
                }
                return isValidResponse(content) ? content : null;
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public void streamAction(String prompt, String editorText, String action, StreamCallback callback) {
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> targets = buildOrderedTargets();
            if (targets.isEmpty()) {
                postError(callback, "Belum ada API Key.");
                return;
            }
            ProviderTarget best = targets.get(0);
            for (ProviderTarget t : targets) {
                if (t.isSmartTier) {
                    best = t;
                    break;
                }
            }
            String sys = buildSystemInstruction(action);
            String usr = buildUserMessage(action, prompt, editorText);
            String res = executeSingleSync(best, sys, usr);
            if (!isValidResponse(res)) {
                postError(callback, "Gagal memproses teks.");
                return;
            }
            double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
            lastUsageStatus = String.format("%.1fdtk | %s", elapsedSec, best.name);
            mainHandler.post(() -> {
                callback.onToken(res);
                callback.onComplete(res);
            });
        });
    }

    private String buildSystemInstruction(String action) {
        String base = "You are a helpful AI assistant inside a mobile keyboard.";
        switch (action) {
            case "grammar": return base + " Fix spelling and grammar. Output ONLY the corrected text.";
            case "formal": return base + " Rewrite in a formal tone. Output ONLY the rewritten text.";
            case "casual": return base + " Rewrite in a casual tone. Output ONLY the rewritten text.";
            case "translate_en": return base + " Translate into English. Output ONLY the translation.";
            case "reply": return base + " Draft a short reply. Output ONLY the reply.";
            default: return base + " Answer accurately and concisely.";
        }
    }

    private String buildUserMessage(String action, String prompt, String editorText) {
        boolean hasEditor = editorText != null && !editorText.trim().isEmpty();
        boolean hasPrompt = prompt != null && !prompt.trim().isEmpty();
        if ("ask".equals(action)) {
            if (hasEditor && hasPrompt) return "App text:\n" + editorText + "\n\nRequest: " + prompt;
            return hasPrompt ? prompt : (hasEditor ? editorText : "");
        }
        return hasEditor ? editorText : (hasPrompt ? prompt : "");
    }

    private String safeTrim(String val) { return val == null ? "" : val.trim(); }

    private String readStream(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l);
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private void postError(StreamCallback cb, String msg) { mainHandler.post(() -> cb.onError(msg)); }
                         }
