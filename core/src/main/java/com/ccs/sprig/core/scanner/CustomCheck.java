package com.ccs.sprig.core.scanner;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A declarative, user-authored scan check ("sprig-check-1"). Checks are data, never code: payloads are
 * strings and matching uses RE2 (linear-time) expressions, so an imported check cannot run on the device
 * or hang the scanner. Active checks still send their payloads to the target and need the scan's opt-ins.
 */
public final class CustomCheck {
    public static final String FORMAT = "sprig-check-1", PREFIX = "custom:";
    public static final int MAX_JSON = 16 * 1024, MAX_PAYLOADS = 50, MAX_CHECKS = 50, MAX_FILE = MAX_CHECKS * MAX_JSON;
    public static final String MARKER = "{{marker}}", OOB = "{{oob}}";
    public enum Location { RESPONSE_BODY, RESPONSE_HEADERS, STATUS, REQUEST_URL, REQUEST_HEADERS, REQUEST_BODY }

    public final String id, title, description, remediation, severity, confidence, json;
    public final boolean active, intrusive;
    final Location location;
    final String regex;
    final boolean negate, append, absentInBaseline;
    final List<String> payloads;
    final long minDelayMillis;

    private CustomCheck(JsonObject o, String json) throws IOException {
        this.json = json;
        if (!FORMAT.equals(string(o, "format", 32, false))) throw new IOException("Unsupported check format; expected " + FORMAT);
        id = string(o, "id", 40, true).toLowerCase(Locale.ROOT);
        if (!id.matches("[a-z0-9][a-z0-9-]{2,39}")) throw new IOException("Check id must be 3–40 lowercase letters, digits or dashes");
        title = string(o, "title", 120, true);
        description = string(o, "description", 2000, false);
        remediation = string(o, "remediation", 2000, false);
        severity = choice(string(o, "severity", 16, true), "Info", "Low", "Medium", "High");
        confidence = choice(string(o, "confidence", 16, true), "Tentative", "Firm", "Certain");
        boolean hasPassive = o.has("passive"), hasActive = o.has("active");
        if (hasPassive == hasActive) throw new IOException("Define exactly one of \"passive\" or \"active\"");
        active = hasActive;
        if (!active) {
            JsonObject p = object(o, "passive");
            location = location(string(p, "in", 32, true));
            regex = string(p, "regex", 2000, true);
            negate = bool(p, "negate");
            compile(regex, "regex");
            payloads = Collections.emptyList(); append = false; absentInBaseline = false; minDelayMillis = 0; intrusive = false;
        } else {
            JsonObject a = object(o, "active");
            JsonElement values = a.get("payloads");
            if (values == null || !values.isJsonArray()) throw new IOException("\"payloads\" must be an array of strings");
            JsonArray array = values.getAsJsonArray();
            if (array.size() < 1 || array.size() > MAX_PAYLOADS) throw new IOException("Use 1–" + MAX_PAYLOADS + " payloads");
            List<String> list = new ArrayList<>();
            for (JsonElement e : array) {
                if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IOException("Payloads must be strings");
                String value = e.getAsString();
                if (value.isEmpty() || value.length() > 2048) throw new IOException("Each payload must have 1–2048 characters");
                list.add(value);
            }
            payloads = Collections.unmodifiableList(list);
            append = !a.has("append") || bool(a, "append");
            intrusive = bool(a, "intrusive");
            long delay = a.has("minDelayMillis") ? number(a, "minDelayMillis") : 0;
            if (delay != 0 && (delay < 2000 || delay > 20000)) throw new IOException("minDelayMillis must be 0 or 2000–20000");
            minDelayMillis = delay;
            if (a.has("expect")) {
                JsonObject e = object(a, "expect");
                location = location(string(e, "in", 32, true));
                if (location == Location.REQUEST_URL || location == Location.REQUEST_BODY || location == Location.REQUEST_HEADERS)
                    throw new IOException("Active expectations must inspect the response");
                regex = string(e, "regex", 2000, true);
                compile(regex.replace(MARKER, "sprigmarker"), "expect.regex");
                absentInBaseline = !e.has("absentInBaseline") || bool(e, "absentInBaseline");
            } else {
                location = Location.RESPONSE_BODY; regex = ""; absentInBaseline = false;
            }
            negate = false;
            boolean oob = false;
            for (String p : payloads) oob |= p.contains(OOB);
            if (!a.has("expect") && delay == 0 && !oob) throw new IOException("An active check needs \"expect\", \"minDelayMillis\" or an {{oob}} payload");
        }
    }

    /** One check object, an array of checks, or {"checks":[...]}. All-or-nothing. */
    public static List<CustomCheck> parseAll(String text) throws IOException {
        if (text == null || text.length() > MAX_FILE) throw new IOException("Check file exceeds " + (MAX_FILE / 1024) + " KiB");
        JsonElement root;
        try { root = JsonParser.parseString(text); } catch (RuntimeException | StackOverflowError e) { throw new IOException("Invalid JSON", e); }
        JsonArray array;
        if (root.isJsonArray()) array = root.getAsJsonArray();
        else if (root.isJsonObject() && root.getAsJsonObject().has("checks") && root.getAsJsonObject().get("checks").isJsonArray()) array = root.getAsJsonObject().getAsJsonArray("checks");
        else if (root.isJsonObject()) { array = new JsonArray(); array.add(root); }
        else throw new IOException("Expected a check object or an array of checks");
        if (array.size() < 1 || array.size() > MAX_CHECKS) throw new IOException("Use 1–" + MAX_CHECKS + " checks per file");
        List<CustomCheck> out = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (JsonElement element : array) {
            if (!element.isJsonObject()) throw new IOException("Each check must be a JSON object");
            String json = element.toString();
            if (json.length() > MAX_JSON) throw new IOException("A check exceeds " + (MAX_JSON / 1024) + " KiB");
            CustomCheck check = new CustomCheck(element.getAsJsonObject(), json);
            if (!ids.add(check.id)) throw new IOException("Duplicate check id: " + check.id);
            out.add(check);
        }
        return out;
    }

    public static CustomCheck parse(String json) throws IOException {
        List<CustomCheck> all = parseAll(json);
        if (all.size() != 1) throw new IOException("Expected exactly one check");
        return all.get(0);
    }

    /** Serializes a list for storage or export, preserving each validated definition. */
    public static String toJson(List<CustomCheck> checks) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < checks.size(); i++) { if (i > 0) out.append(','); out.append(checks.get(i).json); }
        return out.append(']').toString();
    }

    public String scanId() { return PREFIX + id; }
    public boolean usesOob() { for (String p : payloads) if (p.contains(OOB)) return true; return false; }

    Pattern pattern(String marker) {
        return Pattern.compile(regex.replace(MARKER, Pattern.quote(marker)));
    }

    static String text(Location location, ScanRequest request, com.ccs.sprig.core.model.Exchange exchange, String body) {
        switch (location) {
            case RESPONSE_BODY: return body;
            case RESPONSE_HEADERS: return exchange.responseHeaders == null ? "" : exchange.responseHeaders;
            case STATUS: return Integer.toString(exchange.status);
            case REQUEST_URL: return request.uri.toString();
            case REQUEST_HEADERS: { StringBuilder s = new StringBuilder(); for (String[] h : request.headers) s.append(h[0]).append(": ").append(h[1]).append('\n'); return s.toString(); }
            default: return new String(request.body, java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private static void compile(String regex, String field) throws IOException {
        try { Pattern.compile(regex); } catch (PatternSyntaxException e) { throw new IOException("Invalid RE2 expression in " + field + ": " + e.getDescription()); }
    }
    private static Location location(String value) throws IOException {
        switch (value) {
            case "response-body": return Location.RESPONSE_BODY;
            case "response-headers": return Location.RESPONSE_HEADERS;
            case "status": return Location.STATUS;
            case "request-url": return Location.REQUEST_URL;
            case "request-headers": return Location.REQUEST_HEADERS;
            case "request-body": return Location.REQUEST_BODY;
            default: throw new IOException("Unknown location: " + value);
        }
    }
    private static String choice(String value, String... allowed) throws IOException {
        for (String a : allowed) if (a.equalsIgnoreCase(value)) return a;
        throw new IOException("Unsupported value: " + value);
    }
    private static JsonObject object(JsonObject o, String name) throws IOException {
        JsonElement e = o.get(name);
        if (e == null || !e.isJsonObject()) throw new IOException("\"" + name + "\" must be an object");
        return e.getAsJsonObject();
    }
    private static String string(JsonObject o, String name, int max, boolean required) throws IOException {
        JsonElement e = o.get(name);
        if (e == null || e.isJsonNull()) { if (required) throw new IOException("Missing \"" + name + "\""); return ""; }
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString()) throw new IOException("\"" + name + "\" must be a string");
        String value = e.getAsString();
        if (value.length() > max) throw new IOException("\"" + name + "\" exceeds " + max + " characters");
        if (required && value.trim().isEmpty()) throw new IOException("\"" + name + "\" must not be empty");
        return value;
    }
    private static boolean bool(JsonObject o, String name) throws IOException {
        JsonElement e = o.get(name);
        if (e == null) return false;
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isBoolean()) throw new IOException("\"" + name + "\" must be true or false");
        return e.getAsBoolean();
    }
    private static long number(JsonObject o, String name) throws IOException {
        JsonElement e = o.get(name);
        if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) throw new IOException("\"" + name + "\" must be a number");
        return e.getAsLong();
    }
}
