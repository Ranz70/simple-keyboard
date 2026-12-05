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

        ProviderTarget(String name, String endpoint, String apiKey, String model) {
            this.name = name;
            this.endpoint = endpoint;
            this.apiKey = apiKey;
            this.model = model;
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile String lastUsageStatus = "AI Siap (Groq / OpenRouter / Cloudflare)";

    public interface StreamCallback {
        void onToken(String chunk);
        void onComplete(String fullText);
        void onError(String message);
    }

    public GeminiImeClient(String ignoredEndpointUrl) {
        // Menggunakan GROQ_API_KEY, OPENROUTER_API_KEY, dan CF_ACCOUNT_ID / CF_API_TOKEN
    }

    public String getLastUsageStatus() {
        return lastUsageStatus;
    }

    private List<ProviderTarget> buildAvailableTargets() {
        List<ProviderTarget> targets = new ArrayList<>();

        String groqKey = safeTrim(BuildConfig.GROQ_API_KEY);
        if (!groqKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Groq 70B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    groqKey,
                    "llama-3.3-70b-versatile"
            ));
            targets.add(new ProviderTarget(
                    "Groq 8B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    groqKey,
                    "llama-3.1-8b-instant"
            ));
        }

        String openrouterKey = safeTrim(BuildConfig.OPENROUTER_API_KEY);
        if (!openrouterKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "OpenRouter",
                    "https://openrouter.ai/api/v1/chat/completions",
                    openrouterKey,
                    "openrouter/free"
            ));
        }

        String cfAccountId = safeTrim(BuildConfig.CF_ACCOUNT_ID);
        String cfToken = safeTrim(BuildConfig.CF_API_TOKEN);
        if (!cfAccountId.isEmpty() && !cfToken.isEmpty()) {
            String cfUrl = "https://api.cloudflare.com/client/v4/accounts/" + cfAccountId + "/ai/v1/chat/completions";
            targets.add(new ProviderTarget(
                    "Cloudflare 70B",
                    cfUrl,
                    cfToken,
                    "@cf/meta/llama-3.3-70b-instruct-fp8-fast"
            ));
            targets.add(new ProviderTarget(
                    "Cloudflare 8B",
                    cfUrl,
                    cfToken,
                    "@cf/meta/llama-3.1-8b-instruct-fast"
            ));
        }

        return targets;
    }

    public void streamAction(String prompt, String editorText, String action, StreamCallback callback) {
        executor.execute(() -> {
            List<ProviderTarget> targets = buildAvailableTargets();
            if (targets.isEmpty()) {
                lastUsageStatus = "API Key belum diisi di GitHub Secrets";
                postError(callback, "Belum ada API Key (GROQ_API_KEY, OPENROUTER_API_KEY, atau CF_API_TOKEN) di GitHub Secrets.");
                return;
            }

            String systemText = buildSystemInstruction(action);
            String userText = buildUserMessage(action, prompt, editorText);
            String lastError = "Network error";
            String switchedNote = "";

            for (int i = 0; i < targets.size(); i++) {
                ProviderTarget target = targets.get(i);
                StringBuilder fullResponse = new StringBuilder();
                HttpURLConnection conn = null;

                try {
                    JSONArray messages = new JSONArray();
                    messages.put(new JSONObject().put("role", "system").put("content", systemText));
                    messages.put(new JSONObject().put("role", "user").put("content", userText));

                    JSONObject body = new JSONObject();
                    body.put("model", target.model);
                    body.put("messages", messages);
                    body.put("stream", true);

                    JSONObject streamOpts = new JSONObject();
                    streamOpts.put("include_usage", true);
                    body.put("stream_options", streamOpts);

                    URL url = new URL(target.endpoint);
                    conn = (HttpURLConnection) url.openConnection();
                    conn.setRequestMethod("POST");
                    conn.setConnectTimeout(10000);
                    conn.setReadTimeout(30000);
                    conn.setDoOutput(true);
                    conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    conn.setRequestProperty("Authorization", "Bearer " + target.apiKey);
                    conn.setRequestProperty("HTTP-Referer", "https://github.com/ranzship/simple-keyboard");
                    conn.setRequestProperty("X-Title", "Simple Keyboard AI");

                    try (OutputStream os = conn.getOutputStream()) {
                        os.write(body.toString().getBytes(StandardCharsets.UTF_8));
                    }

                    int code = conn.getResponseCode();
                    if (code < 200 || code >= 300) {
                        String errBody = readStream(conn.getErrorStream());
                        String reason = (code == 429 || code == 402) ? "Limit/Habis" : ("HTTP " + code);
                        lastError = "[" + target.name + "] " + reason + (errBody.isEmpty() ? "" : ": " + errBody);
                        if (i < targets.size() - 1) {
                            switchedNote = " (" + target.name + " " + reason + " -> pindah)";
                            Thread.sleep(300);
                            continue;
                        }
                        lastUsageStatus = "Semua API Limit/Error (" + target.name + " " + reason + ")";
                        postError(callback, lastError);
                        return;
                    }

                    // Baca info sisa kuota dari header HTTP (terutama Groq)
                    String remReq = conn.getHeaderField("x-ratelimit-remaining-requests");
                    String limReq = conn.getHeaderField("x-ratelimit-limit-requests");
                    String remTok = conn.getHeaderField("x-ratelimit-remaining-tokens");
                    int totalTokensUsed = 0;

                    BufferedReader reader = new BufferedReader(
                            new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8)
                    );
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.startsWith("data: ")) {
                            String jsonStr = line.substring(6).trim();
                            if (jsonStr.isEmpty() || "[DONE]".equals(jsonStr)) continue;
                            JSONObject data = new JSONObject(jsonStr);

                            JSONObject usageObj = data.optJSONObject("usage");
                            if (usageObj != null) {
                                totalTokensUsed = usageObj.optInt("total_tokens", totalTokensUsed);
                            }

                            JSONArray choices = data.optJSONArray("choices");
                            if (choices == null || choices.length() == 0) continue;
                            JSONObject delta = choices.optJSONObject(0).optJSONObject("delta");
                            if (delta == null) continue;
                            String chunk = delta.optString("content", "");
                            if (!chunk.isEmpty()) {
                                fullResponse.append(chunk);
                                mainHandler.post(() -> callback.onToken(chunk));
                            }
                        }
                    }

                    // Susun laporan batas penggunaan AI
                    StringBuilder statusSb = new StringBuilder();
                    statusSb.append("AI: ").append(target.name);
                    if (remReq != null && !remReq.isEmpty()) {
                        statusSb.append(" | Sisa Req: ").append(remReq);
                        if (limReq != null && !limReq.isEmpty()) {
                            statusSb.append("/").append(limReq);
                        }
                    }
                    if (remTok != null && !remTok.isEmpty()) {
                        statusSb.append(" | Sisa Token: ").append(remTok);
                    } else if (totalTokensUsed > 0) {
                        statusSb.append(" | Terpakai: ").append(totalTokensUsed).append(" token");
                    } else if (target.name.startsWith("Cloudflare")) {
                        statusSb.append(" | Kuota: 10.000 Neurons/hari");
                    } else if (target.name.startsWith("OpenRouter")) {
                        statusSb.append(" | Jalur Free Aktif");
                    }
                    statusSb.append(switchedNote);
                    lastUsageStatus = statusSb.toString();

                    String finalText = fullResponse.toString();
                    mainHandler.post(() -> callback.onComplete(finalText));
                    return;
                } catch (Exception e) {
                    lastError = "[" + target.name + "] " + (e.getMessage() != null ? e.getMessage() : "Network error");
                    if (i < targets.size() - 1) {
                        switchedNote = " (" + target.name + " error -> pindah)";
                        try {
                            Thread.sleep(300);
                        } catch (InterruptedException ignored) {}
                        continue;
                    }
                } finally {
                    if (conn != null) {
                        conn.disconnect();
                    }
                }
            }

            lastUsageStatus = "Semua API gagal dihubungi";
            postError(callback, lastError);
        });
    }

    private String buildSystemInstruction(String action) {
        String base = "You are a fast, accurate AI assistant built directly inside a mobile keyboard. Return ready-to-insert text without unnecessary preamble.";
        switch (action) {
            case "grammar":
                return base + " Fix spelling and grammar while keeping the original language. Output ONLY the corrected text.";
            case "formal":
                return base + " Rewrite in a polite, formal tone in the same language. Output ONLY the rewritten text.";
            case "casual":
                return base + " Rewrite in a natural, casual tone in the same language. Output ONLY the rewritten text.";
            case "translate_en":
                return base + " Translate accurately into natural English. Output ONLY the translation.";
            case "reply":
                return base + " Draft a short, natural reply ready to send. Output ONLY the reply.";
            default:
                return base + " Follow the user's instructions strictly and accurately.";
        }
    }

    private String buildUserMessage(String action, String prompt, String editorText) {
        boolean hasEditor = editorText != null && !editorText.trim().isEmpty();
        boolean hasPrompt = prompt != null && !prompt.trim().isEmpty();
        if ("ask".equals(action)) {
            if (hasEditor && hasPrompt) {
                return "App text:\n" + editorText + "\n\nRequest: " + prompt;
            }
            return hasPrompt ? prompt : (hasEditor ? editorText : "");
        }
        return hasEditor ? editorText : (hasPrompt ? prompt : "");
    }

    private String safeTrim(String val) {
        return val == null ? "" : val.trim();
    }

    private String readStream(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) sb.append(l);
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void postError(StreamCallback cb, String msg) {
        mainHandler.post(() -> cb.onError(msg));
    }
                    }
