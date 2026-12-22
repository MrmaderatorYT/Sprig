package com.ccs.sprig.core.session;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * JSON form of session rules ("sprig-session-rules-1"). Macro request text may contain credentials;
 * callers store it only in app-private storage and export it only on an explicit user action.
 */
public final class SessionRules {
    public static final String FORMAT = "sprig-session-rules-1";
    public static final int MAX_JSON = 1024 * 1024;
    private SessionRules() { }

    public static String toJson(List<SessionRule> rules) {
        JsonObject root = new JsonObject();
        root.addProperty("format", FORMAT);
        JsonArray array = new JsonArray();
        for (SessionRule rule : rules) {
            JsonObject r = new JsonObject();
            r.addProperty("name", rule.name);
            r.addProperty("enabled", rule.enabled);
            JsonArray tools = new JsonArray(); for (SessionRule.Tool t : rule.tools) tools.add(t.name().toLowerCase(Locale.ROOT)); r.add("tools", tools);
            JsonArray hosts = new JsonArray(); for (String h : rule.hosts) hosts.add(h); r.add("hosts", hosts);
            r.addProperty("useJar", rule.useJar);
            r.addProperty("updateJar", rule.updateJar);
            r.addProperty("invalidRegex", rule.invalidRegex);
            r.addProperty("regexMeansValid", rule.regexMeansValid);
            JsonArray statuses = new JsonArray(); for (int s : rule.invalidStatuses) statuses.add(s); r.add("invalidStatuses", statuses);
            if (rule.macro != null) {
                JsonObject m = new JsonObject();
                m.addProperty("name", rule.macro.name);
                JsonArray steps = new JsonArray();
                for (Macro.Step step : rule.macro.steps) {
                    JsonObject s = new JsonObject();
                    s.addProperty("url", step.url); s.addProperty("protocol", step.protocol); s.addProperty("request", step.request);
                    JsonArray ex = new JsonArray();
                    for (Macro.Extraction e : step.extractions) { JsonObject o = new JsonObject(); o.addProperty("variable", e.variable); o.addProperty("source", e.source.name().toLowerCase(Locale.ROOT)); o.addProperty("expression", e.expression); ex.add(o); }
                    s.add("extract", ex);
                    steps.add(s);
                }
                m.add("steps", steps);
                r.add("macro", m);
            }
            JsonArray updates = new JsonArray();
            for (SessionRule.Update u : rule.updates) { JsonObject o = new JsonObject(); o.addProperty("kind", u.kind.name().toLowerCase(Locale.ROOT)); o.addProperty("name", u.name); o.addProperty("variable", u.variable); updates.add(o); }
            r.add("updates", updates);
            array.add(r);
        }
        root.add("rules", array);
        return root.toString();
    }

    /** All-or-nothing parse with the same validation as the constructors. */
    public static List<SessionRule> fromJson(String text) {
        if (text == null || text.trim().isEmpty()) throw new IllegalArgumentException("Session rules file is empty");
        if (text.length() > MAX_JSON) throw new IllegalArgumentException("Session rules are limited to 1 MiB");
        JsonObject root;
        try { root = JsonParser.parseString(text).getAsJsonObject(); } catch (RuntimeException invalid) { throw new IllegalArgumentException("Session rules are not valid JSON"); }
        if (!FORMAT.equals(string(root, "format"))) throw new IllegalArgumentException("Unsupported session rules format");
        if (!root.has("rules") || !root.get("rules").isJsonArray()) throw new IllegalArgumentException("Session rules file has no rules list");
        JsonArray array = root.getAsJsonArray("rules");
        if (array.size() > SessionHandler.MAX_RULES) throw new IllegalArgumentException("Use at most " + SessionHandler.MAX_RULES + " rules");
        List<SessionRule> out = new ArrayList<>();
        try {
            parse(array, out);
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (RuntimeException malformed) {
            throw new IllegalArgumentException("Session rules have a missing or mistyped field");
        }
        return out;
    }

    private static void parse(JsonArray array, List<SessionRule> out) {
        for (JsonElement element : array) {
            JsonObject r = element.getAsJsonObject();
            Set<SessionRule.Tool> tools = EnumSet.noneOf(SessionRule.Tool.class);
            for (JsonElement t : r.getAsJsonArray("tools")) tools.add(SessionRule.Tool.valueOf(t.getAsString().toUpperCase(Locale.ROOT)));
            List<String> hosts = new ArrayList<>();
            for (JsonElement h : r.getAsJsonArray("hosts")) hosts.add(h.getAsString());
            Set<Integer> statuses = new LinkedHashSet<>();
            if (r.has("invalidStatuses")) for (JsonElement s : r.getAsJsonArray("invalidStatuses")) statuses.add(s.getAsInt());
            Macro macro = null;
            if (r.has("macro") && r.get("macro").isJsonObject()) {
                JsonObject m = r.getAsJsonObject("macro");
                List<Macro.Step> steps = new ArrayList<>();
                for (JsonElement se : m.getAsJsonArray("steps")) {
                    JsonObject s = se.getAsJsonObject();
                    List<Macro.Extraction> ex = new ArrayList<>();
                    if (s.has("extract")) for (JsonElement ee : s.getAsJsonArray("extract")) {
                        JsonObject e = ee.getAsJsonObject();
                        ex.add(new Macro.Extraction(string(e, "variable"), Macro.Source.valueOf(string(e, "source").toUpperCase(Locale.ROOT)), string(e, "expression")));
                    }
                    steps.add(new Macro.Step(string(s, "url"), string(s, "request"), string(s, "protocol"), ex));
                }
                macro = new Macro(string(m, "name"), steps);
            }
            List<SessionRule.Update> updates = new ArrayList<>();
            if (r.has("updates")) for (JsonElement ue : r.getAsJsonArray("updates")) {
                JsonObject u = ue.getAsJsonObject();
                updates.add(new SessionRule.Update(SessionRule.UpdateKind.valueOf(string(u, "kind").toUpperCase(Locale.ROOT)), string(u, "name"), string(u, "variable")));
            }
            out.add(new SessionRule(string(r, "name"), bool(r, "enabled", true), tools, hosts, bool(r, "useJar", true), bool(r, "updateJar", true),
                    string(r, "invalidRegex"), bool(r, "regexMeansValid", false), statuses, macro, updates));
        }
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e == null || e.isJsonNull() ? null : e instanceof JsonPrimitive ? e.getAsString() : null;
    }

    private static boolean bool(JsonObject o, String key, boolean fallback) {
        JsonElement e = o.get(key);
        return e == null || !e.isJsonPrimitive() ? fallback : e.getAsBoolean();
    }
}
