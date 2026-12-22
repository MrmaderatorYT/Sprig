package com.ccs.sprig.ui;

import android.content.SharedPreferences;
import com.ccs.sprig.core.websocket.WebSocketHub;
import com.ccs.sprig.core.websocket.WebSocketRules;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** WebSocket rewrite rules and the interception filter in app-private preferences; strict decoding. */
public final class WebSocketRulesStore {
    static final String KEY = "ws_rules", FILTER_DIRECTION = "ws_filter_direction", FILTER_REGEX = "ws_filter_regex";
    private static final int MAX_ENCODED = 256 * 1024;
    private WebSocketRulesStore() { }

    public static WebSocketRules load(SharedPreferences preferences) { return new WebSocketRules(decode(preferences.getString(KEY, ""))); }

    public static String filterDirection(SharedPreferences preferences) {
        String value = preferences.getString(FILTER_DIRECTION, "");
        return WebSocketHub.CLIENT_TO_SERVER.equals(value) || WebSocketHub.SERVER_TO_CLIENT.equals(value) ? value : null;
    }

    public static String filterRegex(SharedPreferences preferences) { return preferences.getString(FILTER_REGEX, ""); }

    static void save(SharedPreferences preferences, List<WebSocketRules.Rule> rules, String direction, String regex) {
        new WebSocketRules(rules);
        preferences.edit().putString(KEY, encode(rules)).putString(FILTER_DIRECTION, direction == null ? "" : direction).putString(FILTER_REGEX, regex == null ? "" : regex).apply();
    }

    static String encode(List<WebSocketRules.Rule> rules) {
        try {
            JSONArray array = new JSONArray();
            for (WebSocketRules.Rule rule : rules) {
                JSONObject o = new JSONObject();
                o.put("enabled", rule.enabled); o.put("clientToServer", rule.clientToServer); o.put("serverToClient", rule.serverToClient);
                o.put("match", rule.match); o.put("replacement", rule.replacement); o.put("regex", rule.regex);
                array.put(o);
            }
            return array.toString();
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    static List<WebSocketRules.Rule> decode(String text) {
        List<WebSocketRules.Rule> rules = new ArrayList<>();
        if (text == null || text.isEmpty()) return rules;
        if (text.length() > MAX_ENCODED) throw new IllegalArgumentException("Saved WebSocket rules are too large");
        try {
            JSONArray array = new JSONArray(text);
            if (array.length() > WebSocketRules.MAX_RULES) throw new IllegalArgumentException("Too many WebSocket rules");
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                rules.add(new WebSocketRules.Rule(o.getBoolean("enabled"), o.getBoolean("clientToServer"), o.getBoolean("serverToClient"), o.getString("match"), o.getString("replacement"), o.getBoolean("regex")));
            }
        } catch (JSONException invalid) { throw new IllegalArgumentException("Saved WebSocket rules are damaged"); }
        return rules;
    }
}
