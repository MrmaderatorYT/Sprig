package com.ccs.sprig.ui;

import android.content.SharedPreferences;
import com.ccs.sprig.core.rules.MatchReplaceRule;
import com.ccs.sprig.core.rules.MatchReplaceRules;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * User-authored rule configuration in app-private preferences (the app is excluded from backup).
 * Decoding is strict: a damaged value is reported to the caller instead of being partially applied.
 */
public final class MatchReplaceStore {
    public static final String KEY = "match_replace_rules";
    private static final int MAX_ENCODED = 512 * 1024;

    private MatchReplaceStore() { }

    public static List<MatchReplaceRule> load(SharedPreferences preferences) {
        return decode(preferences.getString(KEY, ""));
    }

    public static void save(SharedPreferences preferences, List<MatchReplaceRule> rules) {
        preferences.edit().putString(KEY, encode(rules)).apply();
    }

    public static String encode(List<MatchReplaceRule> rules) {
        new MatchReplaceRules(rules);
        try {
            JSONArray array = new JSONArray();
            for (MatchReplaceRule rule : rules) {
                JSONObject item = new JSONObject();
                item.put("target", rule.target.name()); item.put("enabled", rule.enabled); item.put("regex", rule.regex);
                item.put("match", rule.match); item.put("replacement", rule.replacement);
                item.put("host", rule.host); item.put("comment", rule.comment);
                array.put(item);
            }
            return new JSONObject().put("version", 1).put("rules", array).toString();
        } catch (JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    /** @throws IllegalArgumentException when the stored value is not a complete, valid version 1 rule list */
    public static List<MatchReplaceRule> decode(String encoded) {
        List<MatchReplaceRule> rules = new ArrayList<>();
        if (encoded == null || encoded.isEmpty()) return rules;
        if (encoded.length() > MAX_ENCODED) throw new IllegalArgumentException("Stored match/replace rules are too large");
        try {
            JSONObject root = new JSONObject(encoded);
            if (root.getInt("version") != 1) throw new IllegalArgumentException("Unsupported match/replace rule format");
            JSONArray array = root.getJSONArray("rules");
            if (array.length() > MatchReplaceRules.MAX_RULES) throw new IllegalArgumentException("Too many stored match/replace rules");
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.getJSONObject(i);
                rules.add(new MatchReplaceRule(MatchReplaceRule.Target.valueOf(item.getString("target")), item.getBoolean("enabled"),
                        item.getBoolean("regex"), item.getString("match"), item.getString("replacement"),
                        item.optString("host", ""), item.optString("comment", "")));
            }
            return rules;
        } catch (JSONException damaged) { throw new IllegalArgumentException("Stored match/replace rules are damaged", damaged); }
    }
}
