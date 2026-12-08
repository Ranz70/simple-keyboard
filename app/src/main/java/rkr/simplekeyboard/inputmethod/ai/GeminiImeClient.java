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
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rkr.simplekeyboard.inputmethod.BuildConfig;

public class GeminiImeClient {
    private static final String GITHUB_OWNER = "hamzahwardoyo-cmd";
    private static final String GITHUB_REPO = "simple-keyboard";
    private static final String GITHUB_BRANCH = "master";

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

    private static class AttemptResult {
        final String text;
        final String errorReason;

        AttemptResult(String text, String errorReason) {
            this.text = text;
            this.errorReason = errorReason;
        }
    }

    private static class ScoredPath {
        final String path;
        final int score;

        ScoredPath(String path, int score) {
            this.path = path;
            this.score = score;
        }
    }

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<String> cachedRepoTree = new ArrayList<>();
    private volatile long repoTreeCachedAtMs = 0L;
    private volatile String lastUsageStatus = "Gemini 3 Flash Siap";

    public interface StreamCallback {
        void onToken(String chunk);
        void onComplete(String fullText);
        void onError(String message);
    }

    public GeminiImeClient(String ignoredEndpointUrl) {}

    public String getLastUsageStatus() {
        return lastUsageStatus;
    }

    public static String cleanReadableOutput(String raw) {
        if (raw == null) return "";
        String s = raw
                .replaceAll("(?s)<think>.*?</think>", "")
                .replaceAll("(?s)<analisis>.*?</analisis>", "")
                .replaceAll("(?i)</?(think|analisis)>", "")
                .replaceAll("(?m)^\\s*```[a-zA-Z0-9_-]*\\s*$", "")
                .replace("$$", "")
                .replace("$", "")
                .replaceAll("\\\\left|\\\\right", "")
                .replaceAll("\\\\(?:text|mathrm|mathbf|operatorname)\\{([^}]*)\\}", "$1")
                .replaceAll("\\\\frac\\{([A-Za-z0-9]+)\\}\\{([A-Za-z0-9]+)\\}", "$1/$2")
                .replaceAll("\\\\frac\\{([^{}]+)\\}\\{([^{}]+)\\}", "($1)/($2)")
                .replaceAll("\\\\sqrt\\{([^{}]+)\\}", "√($1)")
                .replace("\\times", "×")
                .replace("\\div", "÷")
                .replace("\\cdot", "·")
                .replace("\\pm", "±")
                .replace("\\leq", "≤")
                .replace("\\le", "≤")
                .replace("\\geq", "≥")
                .replace("\\ge", "≥")
                .replace("\\neq", "≠")
                .replace("\\ne", "≠")
                .replace("\\approx", "≈")
                .replace("\\pi", "π")
                .replace("^\\circ", "°")
                .replace("\\circ", "°")
                .replace("\\Rightarrow", "=>")
                .replace("\\rightarrow", "->")
                .replace("\\to", "->")
                .replace("\\,", " ")
                .replace("\\;", " ")
                .replace("\\quad", " ")
                .replaceAll("(?m)^\\s*#{1,6}\\s*", "")
                .replaceAll("(?m)^\\s*[-*_]{3,}\\s*$", "")
                .replaceAll("(?m)^\\s*\\*\\s+", "• ")
                .replace("**", "")
                .replace("__", "")
                .replace("`", "")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
        return s;
    }

    private List<ProviderTarget> buildOrderedTargets() {
        List<ProviderTarget> targets = new ArrayList<>();

        String geminiKey = safeTrim(BuildConfig.GEMINI_API_KEY);
        String groqKey = safeTrim(BuildConfig.GROQ_API_KEY);
        String cfAccountId = safeTrim(BuildConfig.CF_ACCOUNT_ID);
        String cfToken = safeTrim(BuildConfig.CF_API_TOKEN);
        String openrouterKey = safeTrim(BuildConfig.OPENROUTER_API_KEY);
        String cfUrl = (!cfAccountId.isEmpty() && !cfToken.isEmpty())
                ? "https://api.cloudflare.com/client/v4/accounts/" + cfAccountId + "/ai/v1/chat/completions"
                : "";

        // Tier 1: Draf Cepat (Groq 8B -> Cloudflare 8B)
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

        // Tier 2: Gemini Native (Gemini 3 Flash -> Gemini 3.1 Flash-Lite)
        if (!geminiKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Gemini 3 Flash",
                    "https://generativelanguage.googleapis.com/v1beta/models/gemini-3-flash-preview:generateContent",
                    geminiKey,
                    "gemini-3-flash-preview",
                    true,
                    true
            ));
            targets.add(new ProviderTarget(
                    "Gemini 3.1 Lite",
                    "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.1-flash-lite-preview:generateContent",
                    geminiKey,
                    "gemini-3.1-flash-lite-preview",
                    true,
                    true
            ));
        }

        // Tier 3: Cadangan Pintar Groq
        if (!groqKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Groq GPT-120B",
                    "https://api.groq.com/openai/v1/chat/completions",
                    groqKey,
                    "openai/gpt-oss-120b",
                    true,
                    false
            ));
            targets.add(new ProviderTarget(
                    "Groq Llama-4",
                    "https://api.groq.com/openai/v1/chat/completions",
                    groqKey,
                    "meta-llama/llama-4-scout-17b-16e-instruct",
                    true,
                    false
            ));
        }

        // Tier 4: Cadangan Pintar Cloudflare Workers AI
        if (!cfUrl.isEmpty()) {
            targets.add(new ProviderTarget(
                    "Cloudflare 70B",
                    cfUrl,
                    cfToken,
                    "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                    true,
                    false
            ));
            targets.add(new ProviderTarget(
                    "Cloudflare 70B-v3",
                    cfUrl,
                    cfToken,
                    "@cf/meta/llama-3.1-70b-instruct",
                    true,
                    false
            ));
        }

        // Tier 5: Cadangan OpenRouter (Multi-model Free Fallback)
        if (!openrouterKey.isEmpty()) {
            targets.add(new ProviderTarget(
                    "OpenRouter Auto",
                    "https://openrouter.ai/api/v1/chat/completions",
                    openrouterKey,
                    "openrouter/free",
                    true,
                    false
            ));
            targets.add(new ProviderTarget(
                    "OpenRouter Llama70B",
                    "https://openrouter.ai/api/v1/chat/completions",
                    openrouterKey,
                    "meta-llama/llama-3.3-70b-instruct:free",
                    true,
                    false
            ));
            targets.add(new ProviderTarget(
                    "OpenRouter Gemma27B",
                    "https://openrouter.ai/api/v1/chat/completions",
                    openrouterKey,
                    "google/gemma-3-27b-it:free",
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
                lastUsageStatus = "API Key kosong saat build";
                postError(callback, "Semua API Key kosong. Cek Settings > Secrets and variables > Actions di GitHub.");
                return;
            }

            List<ProviderTarget> draftModels = new ArrayList<>();
            List<ProviderTarget> smartModels = new ArrayList<>();
            for (ProviderTarget t : allTargets) {
                if (t.isSmartTier) smartModels.add(t);
                else draftModels.add(t);
            }

            String systemInstruction = "Kamu adalah pakar akademik Indonesia yang menjawab soal ujian dengan akurasi 100%. "
                    + "Jawab HANYA hasil akhirnya saja dalam Bahasa Indonesia sesuai format yang diminta. "
                    + "DILARANG menulis penjelasan panjang, alasan, catatan (Note), pembuka, tag XML, LaTeX ($...$, \\frac, \\times), atau Markdown (**, ##).";

            String draftAnswer = "";
            String draftUsedName = "";

            for (ProviderTarget draftTarget : draftModels) {
                AttemptResult res = executeSingleSync(draftTarget, systemInstruction, initialPrompt, false);
                if (isUsableExamResponse(res.text)) {
                    draftAnswer = cleanReadableOutput(res.text);
                    draftUsedName = draftTarget.name;
                    break;
                }
            }

            String finalAnswer = "";
            String smartUsedName = "";
            StringBuilder errorTrace = new StringBuilder();

            String verifyPrompt = draftAnswer.isEmpty()
                    ? initialPrompt
                    : "Periksa dan verifikasi ulang draf jawaban berikut berdasarkan DATA SOAL di bawah ini.\n"
                    + "Jika draf sudah benar, pertahankan formatnya; jika keliru, perbaiki.\n"
                    + "ATURAN WAJIB:\n" + formatRules + "\n"
                    + "=== DATA SOAL ===\n" + initialPrompt + "\n\n"
                    + "=== DRAF AWAL (" + draftUsedName + ") ===\n" + draftAnswer + "\n\n"
                    + "Tulis LANGSUNG JAWABAN FINAL saja (100% Bahasa Indonesia, tanpa penjelasan, tanpa Note, tanpa simbol LaTeX/Markdown):";

            List<ProviderTarget> finalPool = !smartModels.isEmpty() ? smartModels : draftModels;
            for (ProviderTarget smartTarget : finalPool) {
                AttemptResult res = executeSingleSync(smartTarget, systemInstruction, verifyPrompt, false);
                if (isUsableExamResponse(res.text)) {
                    finalAnswer = cleanReadableOutput(res.text);
                    smartUsedName = smartTarget.name;
                    break;
                } else {
                    if (errorTrace.length() > 0) errorTrace.append(" | ");
                    String reason = !res.errorReason.isEmpty() ? res.errorReason : "Respons tidak valid";
                    errorTrace.append(smartTarget.name).append(": ").append(reason);
                }
            }

            if (!isUsableExamResponse(finalAnswer) && isUsableExamResponse(draftAnswer)) {
                finalAnswer = draftAnswer;
                smartUsedName = draftUsedName + " (draf)";
            }

            if (!isUsableExamResponse(finalAnswer)) {
                lastUsageStatus = "Gagal menghubungi AI";
                String detail = errorTrace.length() > 0 ? errorTrace.toString() : "Tidak ada respons dari server AI";
                postError(callback, detail);
                return;
            }

            double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
            String chainLabel = (!draftUsedName.isEmpty() && !draftUsedName.equals(smartUsedName))
                    ? (draftUsedName + " -> " + smartUsedName)
                    : smartUsedName;
            lastUsageStatus = String.format(Locale.US, "%.1fdtk | %s", elapsedSec, chainLabel);

            final String outputToReturn = finalAnswer;
            mainHandler.post(() -> callback.onComplete(outputToReturn));
        });
    }

    public void streamAction(String prompt, String editorText, String action, StreamCallback callback) {
        executor.execute(() -> {
            long startMs = System.currentTimeMillis();
            List<ProviderTarget> allTargets = buildOrderedTargets();
            if (allTargets.isEmpty()) {
                postError(callback, "Belum ada API Key.");
                return;
            }

            List<ProviderTarget> orderedPool = new ArrayList<>();
            for (ProviderTarget t : allTargets) {
                if (t.isSmartTier) orderedPool.add(t);
            }
            for (ProviderTarget t : allTargets) {
                if (!t.isSmartTier) orderedPool.add(t);
            }

            String sys = buildSystemInstruction(action);
            String usr = buildUserMessage(action, prompt, editorText);

            boolean isAsk = "ask".equals(action);
            boolean isRepoQuery = isAsk && shouldSearchGitHubRepo(usr);
            boolean useWebSearch = isAsk && !isRepoQuery;

            if (isRepoQuery) {
                String repoContext = fetchGitHubRepoContext(usr);
                if (!repoContext.isEmpty()) {
                    sys = "Kamu adalah asisten kode untuk repositori GitHub " + GITHUB_OWNER + "/" + GITHUB_REPO + ". "
                            + "Jawab singkat, akurat, dan sertakan nama file yang relevan dalam teks biasa tanpa simbol Markdown (** atau ##).";
                    usr = "Pertanyaan user:\n" + usr + "\n\n=== ISI FILE REPO GITHUB ===\n" + repoContext;
                }
            }

            AttemptResult success = null;
            ProviderTarget usedTarget = null;
            StringBuilder errTrace = new StringBuilder();

            for (ProviderTarget target : orderedPool) {
                boolean googleSearchFlag = useWebSearch && target.isNativeGemini;
                AttemptResult res = executeSingleSync(target, sys, usr, googleSearchFlag);

                if (!isValidResponse(res.text) && googleSearchFlag) {
                    res = executeSingleSync(target, sys, usr, false);
                }

                if (isValidResponse(res.text)) {
                    success = res;
                    usedTarget = target;
                    break;
                }
                if (errTrace.length() > 0) errTrace.append(" | ");
                errTrace.append(target.name).append(": ").append(res.errorReason);
            }

            if (success == null || usedTarget == null) {
                lastUsageStatus = "Gagal menghubungi AI";
                postError(callback, "Gagal (" + errTrace + ")");
                return;
            }

            double elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0;
            String modeTag = isRepoQuery ? "RepoSearch" : (useWebSearch && usedTarget.isNativeGemini ? "WebSearch" : usedTarget.name);
            lastUsageStatus = String.format(Locale.US, "%.1fdtk | %s (%s)", elapsedSec, usedTarget.name, modeTag);

            final String finalOut = cleanReadableOutput(success.text);
            mainHandler.post(() -> {
                callback.onToken(finalOut);
                callback.onComplete(finalOut);
            });
        });
    }

    private boolean isUsableExamResponse(String s) {
        if (!isValidResponse(s)) return false;
        String t = s.trim();
        String lower = t.toLowerCase(Locale.US);
        if (lower.startsWith("(note:") || lower.startsWith("i cannot") || lower.startsWith("maaf, saya tidak dapat")) {
            return false;
        }
        return true;
    }

    private boolean shouldSearchGitHubRepo(String text) {
        if (text == null) return false;
        String lower = text.toLowerCase(Locale.US);
        return lower.contains("@repo")
                || lower.contains("/repo")
                || lower.contains("simple-keyboard")
                || lower.contains("github")
                || lower.contains("repo ")
                || lower.contains("source code")
                || lower.contains(".java")
                || lower.contains(".xml")
                || lower.contains("gradle");
    }

    private String fetchGitHubRepoContext(String query) {
        try {
            long now = System.currentTimeMillis();
            if (cachedRepoTree.isEmpty() || (now - repoTreeCachedAtMs) > 10 * 60 * 1000L) {
                String treeUrl = "https://api.github.com/repos/" + GITHUB_OWNER + "/" + GITHUB_REPO
                        + "/git/trees/" + GITHUB_BRANCH + "?recursive=1";
                String treeJson = httpGetSimple(treeUrl, 8000);
                if (!treeJson.isEmpty()) {
                    JSONObject root = new JSONObject(treeJson);
                    JSONArray tree = root.optJSONArray("tree");
                    if (tree != null) {
                        cachedRepoTree.clear();
                        for (int i = 0; i < tree.length(); i++) {
                            JSONObject item = tree.optJSONObject(i);
                            if (item != null && "blob".equals(item.optString("type"))) {
                                String path = item.optString("path", "");
                                if (isTextSourcePath(path)) {
                                    cachedRepoTree.add(path);
                                }
                            }
                        }
                        repoTreeCachedAtMs = now;
                    }
                }
            }

            if (cachedRepoTree.isEmpty()) return "";

            String[] rawTokens = query.toLowerCase(Locale.US)
                    .replaceAll("[^a-z0-9_./-]", " ")
                    .split("\\s+");
            List<String> keywords = new ArrayList<>();
            for (String tok : rawTokens) {
                if (tok.length() >= 3
                        && !tok.equals("repo")
                        && !tok.equals("github")
                        && !tok.equals("cari")
                        && !tok.equals("file")
                        && !tok.equals("yang")
                        && !tok.equals("dari")) {
                    keywords.add(tok);
                }
            }

            List<ScoredPath> scored = new ArrayList<>();
            for (String path : cachedRepoTree) {
                String lowerPath = path.toLowerCase(Locale.US);
                int score = 0;
                for (String kw : keywords) {
                    if (lowerPath.contains(kw)) score += 30;
                }
                if (lowerPath.endsWith("readme.md") || lowerPath.endsWith("androidmanifest.xml") || lowerPath.endsWith("build.gradle")) {
                    score += 5;
                }
                if (score > 0) {
                    scored.add(new ScoredPath(path, score));
                }
            }

            Collections.sort(scored, new Comparator<ScoredPath>() {
                @Override
                public int compare(ScoredPath a, ScoredPath b) {
                    return Integer.compare(b.score, a.score);
                }
            });

            StringBuilder ctx = new StringBuilder();
            int maxFiles = Math.min(4, scored.size());
            if (maxFiles == 0) {
                ctx.append("Daftar file di repo:\n");
                int limit = Math.min(40, cachedRepoTree.size());
                for (int i = 0; i < limit; i++) {
                    ctx.append("- ").append(cachedRepoTree.get(i)).append("\n");
                }
                return ctx.toString();
            }

            for (int i = 0; i < maxFiles; i++) {
                String path = scored.get(i).path;
                String rawUrl = "https://raw.githubusercontent.com/" + GITHUB_OWNER + "/" + GITHUB_REPO
                        + "/" + GITHUB_BRANCH + "/" + path;
                String fileBody = httpGetSimple(rawUrl, 6000);
                if (!fileBody.isEmpty()) {
                    if (fileBody.length() > 5000) {
                        fileBody = fileBody.substring(0, 5000) + "\n...(terpotong)";
                    }
                    ctx.append("--- FILE: ").append(path).append(" ---\n")
                            .append(fileBody).append("\n\n");
                }
            }
            return ctx.toString();
        } catch (Exception ignored) {
            return "";
        }
    }

    private boolean isTextSourcePath(String path) {
        String p = path.toLowerCase(Locale.US);
        return p.endsWith(".java") || p.endsWith(".kt") || p.endsWith(".xml")
                || p.endsWith(".gradle") || p.endsWith(".md") || p.endsWith(".yml")
                || p.endsWith(".yaml") || p.endsWith(".json") || p.endsWith(".properties");
    }

    private String httpGetSimple(String urlStr, int timeoutMs) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(timeoutMs);
            conn.setReadTimeout(timeoutMs);
            conn.setRequestProperty("User-Agent", "SimpleKeyboard-AI");
            int code = conn.getResponseCode();
            if (code >= 200 && code < 300) {
                return readStreamWithNewlines(conn.getInputStream());
            }
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
        return "";
    }

    private boolean isValidResponse(String s) {
        if (s == null) return false;
        String t = s.trim();
        return !t.isEmpty() && !"null".equalsIgnoreCase(t);
    }

    private AttemptResult executeSingleSync(ProviderTarget target, String systemText, String userText, boolean enableGoogleSearch) {
        AttemptResult res = executeHttpCall(target, systemText, userText, enableGoogleSearch, target.isNativeGemini);
        if (target.isNativeGemini && !isValidResponse(res.text) && res.errorReason.startsWith("HTTP 400")) {
            res = executeHttpCall(target, systemText, userText, enableGoogleSearch, false);
        }
        return res;
    }

    private AttemptResult executeHttpCall(ProviderTarget target, String systemText, String userText, boolean enableGoogleSearch, boolean includeThinkingLow) {
        HttpURLConnection conn = null;
        try {
            JSONObject body = new JSONObject();
            if (target.isNativeGemini) {
                String combinedPrompt = systemText + "\n\n" + userText;
                JSONArray userParts = new JSONArray().put(new JSONObject().put("text", combinedPrompt));
                JSONArray contents = new JSONArray().put(new JSONObject().put("role", "user").put("parts", userParts));
                body.put("contents", contents);

                JSONObject genConfig = new JSONObject();
                genConfig.put("temperature", 0.0);
                genConfig.put("maxOutputTokens", 4096);
                if (includeThinkingLow) {
                    genConfig.put("thinkingConfig", new JSONObject().put("thinkingLevel", "LOW"));
                }
                body.put("generationConfig", genConfig);

                if (enableGoogleSearch) {
                    JSONArray tools = new JSONArray().put(new JSONObject().put("google_search", new JSONObject()));
                    body.put("tools", tools);
                }
            } else {
                JSONArray messages = new JSONArray();
                messages.put(new JSONObject().put("role", "system").put("content", systemText));
                messages.put(new JSONObject().put("role", "user").put("content", userText));

                body.put("model", target.model);
                body.put("messages", messages);
                body.put("temperature", 0.0);
                body.put("max_tokens", 2048);
                body.put("stream", false);
            }

            URL url = new URL(target.endpoint);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(25000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");

            if (target.isNativeGemini) {
                conn.setRequestProperty("x-goog-api-key", target.apiKey);
            } else {
                conn.setRequestProperty("Authorization", "Bearer " + target.apiKey);
                if (target.endpoint.contains("openrouter.ai")) {
                    conn.setRequestProperty("HTTP-Referer", "https://github.com/" + GITHUB_OWNER + "/" + GITHUB_REPO);
                    conn.setRequestProperty("X-Title", "Simple Keyboard AI");
                }
            }

            try (OutputStream os = conn.getOutputStream()) {
                os.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errBody = readStream(conn.getErrorStream());
                String shortErr = extractShortApiError(errBody, code);
                return new AttemptResult(null, shortErr);
            }

            String rawJson = readStream(conn.getInputStream());
            JSONObject obj = new JSONObject(rawJson);

            if (target.isNativeGemini) {
                JSONArray candidates = obj.optJSONArray("candidates");
                if (candidates == null || candidates.length() == 0) {
                    return new AttemptResult(null, "Candidates kosong");
                }
                JSONObject contentObj = candidates.optJSONObject(0).optJSONObject("content");
                if (contentObj == null) {
                    return new AttemptResult(null, "Content kosong");
                }
                JSONArray parts = contentObj.optJSONArray("parts");
                if (parts == null || parts.length() == 0) {
                    return new AttemptResult(null, "Parts kosong");
                }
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
                return isValidResponse(extracted)
                        ? new AttemptResult(extracted, "")
                        : new AttemptResult(null, "Teks kosong");
            } else {
                JSONArray choices = obj.optJSONArray("choices");
                if (choices == null || choices.length() == 0) {
                    return new AttemptResult(null, "Choices kosong");
                }
                JSONObject msgObj = choices.optJSONObject(0).optJSONObject("message");
                if (msgObj == null) {
                    return new AttemptResult(null, "Message kosong");
                }
                String content = msgObj.isNull("content") ? "" : msgObj.optString("content", "").trim();
                return isValidResponse(content)
                        ? new AttemptResult(content, "")
                        : new AttemptResult(null, "Content null");
            }
        } catch (Exception e) {
            return new AttemptResult(null, e.getClass().getSimpleName());
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String extractShortApiError(String errJson, int httpCode) {
        try {
            JSONObject root = new JSONObject(errJson);
            JSONObject err = root.optJSONObject("error");
            if (err != null) {
                String msg = err.optString("message", "");
                if (!msg.isEmpty()) {
                    return "HTTP " + httpCode + " (" + (msg.length() > 65 ? msg.substring(0, 65) : msg) + ")";
                }
            }
        } catch (Exception ignored) {}
        return "HTTP " + httpCode;
    }

    private String buildSystemInstruction(String action) {
        String base = "You are a helpful AI assistant inside a mobile keyboard.";
        switch (action) {
            case "grammar": return base + " Fix spelling and grammar. Output ONLY the corrected text.";
            case "formal": return base + " Rewrite in a formal tone. Output ONLY the rewritten text.";
            case "casual": return base + " Rewrite in a casual tone. Output ONLY the casual text.";
            case "translate_en": return base + " Translate into English. Output ONLY the translation.";
            case "reply": return base + " Draft a short reply. Output ONLY the reply.";
            default: return base + " Jawab dengan singkat, jelas, dan akurat dalam Bahasa Indonesia. "
                    + "DILARANG menggunakan format LaTeX ($...$, $$...$$, \\frac, \\times, \\sqrt, \\cdot) atau simbol Markdown (**, ##, backtick). "
                    + "Untuk matematika, tulis langsung langkah singkat dan hasil akhirnya memakai teks biasa (+, -, ×, ÷, /, =, √, ^).";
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

    private String readStreamWithNewlines(InputStream is) {
        if (is == null) return "";
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) {
                sb.append(l).append('\n');
            }
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    private void postError(StreamCallback cb, String msg) { mainHandler.post(() -> cb.onError(msg)); }
                }
