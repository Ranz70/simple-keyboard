package rkr.simplekeyboard.inputmethod.ai;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class StealthHistoryStore {
    private static final String PREF_NAME = "ai_stealth_history_v2";
    private static final String KEY_SEARCH = "search_history";
    private static final String KEY_SESSIONS = "chat_sessions";
    private static final String KEY_ACTIVE_SESSION_ID = "active_session_id";

    private static final int MAX_SEARCH = 40;
    private static final int MAX_SESSIONS = 25;
    private static final int MAX_TURNS_PER_SESSION = 24;

    public static class SearchEntry {
        public final String query;
        public final String mode;
        public final String preview;
        public final long timestamp;

        public SearchEntry(String query, String mode, String preview, long timestamp) {
            this.query = query;
            this.mode = mode;
            this.preview = preview;
            this.timestamp = timestamp;
        }
    }

    public static class ChatTurn {
        public final String role; // "user" atau "assistant"
        public final String text;
        public final long timestamp;

        public ChatTurn(String role, String text, long timestamp) {
            this.role = role;
            this.text = text;
            this.timestamp = timestamp;
        }
    }

    public static class ChatSession {
        public final String id;
        public String title;
        public long updatedAt;
        public final List<ChatTurn> turns;

        public ChatSession(String id, String title, long updatedAt, List<ChatTurn> turns) {
            this.id = id;
            this.title = title;
            this.updatedAt = updatedAt;
            this.turns = turns;
        }
    }

    private final SharedPreferences prefs;

    public StealthHistoryStore(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
    }

    // ==================== HISTORI PENELUSURAN ====================

    public synchronized void addSearch(String query, String mode, String answerPreview) {
        String cleanQuery = query == null ? "" : query.trim();
        if (cleanQuery.isEmpty()) return;

        String cleanPreview = answerPreview == null ? "" : answerPreview.replace('\n', ' ').trim();
        if (cleanPreview.length() > 110) {
            cleanPreview = cleanPreview.substring(0, 110) + "...";
        }

        List<SearchEntry> list = getSearchHistory();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).query.equalsIgnoreCase(cleanQuery)) {
                list.remove(i);
            }
        }
        list.add(0, new SearchEntry(
                cleanQuery,
                mode == null ? "ask" : mode,
                cleanPreview,
                System.currentTimeMillis()
        ));
        if (list.size() > MAX_SEARCH) {
            list = new ArrayList<>(list.subList(0, MAX_SEARCH));
        }
        saveSearchHistory(list);
    }

    public synchronized List<SearchEntry> getSearchHistory() {
        List<SearchEntry> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY_SEARCH, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    String q = o.optString("q", "");
                    if (!q.isEmpty()) {
                        out.add(new SearchEntry(
                                q,
                                o.optString("m", "ask"),
                                o.optString("p", ""),
                                o.optLong("t", 0L)
                        ));
                    }
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized List<SearchEntry> filterSearchHistory(String keyword) {
        List<SearchEntry> all = getSearchHistory();
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        if (kw.isEmpty()) return all;

        List<SearchEntry> filtered = new ArrayList<>();
        for (SearchEntry e : all) {
            if (e.query.toLowerCase().contains(kw) || e.preview.toLowerCase().contains(kw)) {
                filtered.add(e);
            }
        }
        return filtered;
    }

    public synchronized void deleteSearchByQuery(String query) {
        if (query == null) return;
        List<SearchEntry> list = getSearchHistory();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).query.equals(query)) {
                list.remove(i);
            }
        }
        saveSearchHistory(list);
    }

    public synchronized void clearSearchHistory() {
        prefs.edit().remove(KEY_SEARCH).apply();
    }

    private void saveSearchHistory(List<SearchEntry> list) {
        JSONArray arr = new JSONArray();
        for (SearchEntry e : list) {
            try {
                arr.put(new JSONObject()
                        .put("q", e.query)
                        .put("m", e.mode)
                        .put("p", e.preview)
                        .put("t", e.timestamp));
            } catch (Exception ignored) {}
        }
        prefs.edit().putString(KEY_SEARCH, arr.toString()).apply();
    }

    // ==================== HISTORI PERCAKAPAN ====================

    public synchronized String getActiveSessionId() {
        String id = prefs.getString(KEY_ACTIVE_SESSION_ID, "");
        if (id == null || id.isEmpty()) {
            List<ChatSession> sessions = getChatSessions();
            if (!sessions.isEmpty()) {
                id = sessions.get(0).id;
                prefs.edit().putString(KEY_ACTIVE_SESSION_ID, id).apply();
            }
        }
        return id == null ? "" : id;
    }

    public synchronized void setActiveSessionId(String sessionId) {
        prefs.edit().putString(KEY_ACTIVE_SESSION_ID, sessionId == null ? "" : sessionId).apply();
    }

    public synchronized String startNewSession() {
        String newId = UUID.randomUUID().toString();
        prefs.edit().putString(KEY_ACTIVE_SESSION_ID, newId).apply();
        return newId;
    }

    public synchronized ChatSession getActiveSession() {
        String activeId = getActiveSessionId();
        if (activeId.isEmpty()) return null;
        List<ChatSession> sessions = getChatSessions();
        for (ChatSession s : sessions) {
            if (s.id.equals(activeId)) return s;
        }
        return null;
    }

    public synchronized List<ChatTurn> getActiveTurns() {
        ChatSession s = getActiveSession();
        return s != null ? new ArrayList<>(s.turns) : new ArrayList<ChatTurn>();
    }

    public synchronized void appendExchangeToActiveSession(String userPrompt, String assistantReply) {
        String uText = userPrompt == null ? "" : userPrompt.trim();
        String aText = assistantReply == null ? "" : assistantReply.trim();
        if (uText.isEmpty() && aText.isEmpty()) return;

        String activeId = prefs.getString(KEY_ACTIVE_SESSION_ID, "");
        if (activeId == null || activeId.isEmpty()) {
            activeId = UUID.randomUUID().toString();
            prefs.edit().putString(KEY_ACTIVE_SESSION_ID, activeId).apply();
        }

        List<ChatSession> sessions = getChatSessions();
        ChatSession target = null;
        for (int i = 0; i < sessions.size(); i++) {
            if (sessions.get(i).id.equals(activeId)) {
                target = sessions.remove(i);
                break;
            }
        }

        long now = System.currentTimeMillis();
        if (target == null) {
            String titleSource = !uText.isEmpty() ? uText : aText;
            target = new ChatSession(activeId, makeTitle(titleSource), now, new ArrayList<ChatTurn>());
        }

        if (!uText.isEmpty()) {
            target.turns.add(new ChatTurn("user", uText, now));
        }
        if (!aText.isEmpty()) {
            target.turns.add(new ChatTurn("assistant", aText, now));
        }
        if (target.title.isEmpty() && !uText.isEmpty()) {
            target.title = makeTitle(uText);
        }
        target.updatedAt = now;

        while (target.turns.size() > MAX_TURNS_PER_SESSION) {
            target.turns.remove(0);
        }

        sessions.add(0, target);
        if (sessions.size() > MAX_SESSIONS) {
            sessions = new ArrayList<>(sessions.subList(0, MAX_SESSIONS));
        }
        saveChatSessions(sessions);
    }

    public synchronized List<ChatSession> getChatSessions() {
        List<ChatSession> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString(KEY_SESSIONS, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "");
                if (id.isEmpty()) continue;
                String title = o.optString("title", "Percakapan");
                long updatedAt = o.optLong("updatedAt", 0L);
                JSONArray turnsArr = o.optJSONArray("turns");
                List<ChatTurn> turns = new ArrayList<>();
                if (turnsArr != null) {
                    for (int j = 0; j < turnsArr.length(); j++) {
                        JSONObject t = turnsArr.optJSONObject(j);
                        if (t != null) {
                            String role = t.optString("r", "user");
                            String text = t.optString("x", "");
                            long ts = t.optLong("t", 0L);
                            if (!text.isEmpty()) {
                                turns.add(new ChatTurn(role, text, ts));
                            }
                        }
                    }
                }
                out.add(new ChatSession(id, title, updatedAt, turns));
            }
        } catch (Exception ignored) {}
        return out;
    }

    public synchronized void deleteSession(String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return;
        List<ChatSession> sessions = getChatSessions();
        for (int i = sessions.size() - 1; i >= 0; i--) {
            if (sessions.get(i).id.equals(sessionId)) {
                sessions.remove(i);
            }
        }
        saveChatSessions(sessions);

        String activeId = prefs.getString(KEY_ACTIVE_SESSION_ID, "");
        if (sessionId.equals(activeId)) {
            String nextId = sessions.isEmpty() ? "" : sessions.get(0).id;
            prefs.edit().putString(KEY_ACTIVE_SESSION_ID, nextId).apply();
        }
    }

    public synchronized void clearAllChatSessions() {
        prefs.edit()
                .remove(KEY_SESSIONS)
                .remove(KEY_ACTIVE_SESSION_ID)
                .apply();
    }

    private void saveChatSessions(List<ChatSession> sessions) {
        JSONArray arr = new JSONArray();
        for (ChatSession s : sessions) {
            try {
                JSONArray turnsArr = new JSONArray();
                for (ChatTurn t : s.turns) {
                    turnsArr.put(new JSONObject()
                            .put("r", t.role)
                            .put("x", t.text)
                            .put("t", t.timestamp));
                }
                arr.put(new JSONObject()
                        .put("id", s.id)
                        .put("title", s.title)
                        .put("updatedAt", s.updatedAt)
                        .put("turns", turnsArr));
            } catch (Exception ignored) {}
        }
        prefs.edit().putString(KEY_SESSIONS, arr.toString()).apply();
    }

    private String makeTitle(String raw) {
        String clean = raw == null ? "Percakapan" : raw.replace('\n', ' ').trim();
        if (clean.isEmpty()) return "Percakapan";
        return clean.length() > 42 ? clean.substring(0, 42) + "..." : clean;
    }
                 }
