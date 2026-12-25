package com.ccs.sprig.core.session;

import com.ccs.sprig.core.codec.RequestText;
import com.ccs.sprig.core.raw.RawRequests;
import java.io.IOException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Minimal editor for a raw HTTP/1.x request: headers, cookies and existing query/form parameters. */
public final class RawEdit {
    String requestLine;
    final List<String[]> headers = new ArrayList<>();
    byte[] body;
    private boolean bodyChanged;

    private RawEdit() { }

    public static RawEdit parse(byte[] raw) throws IOException {
        if (raw == null || raw.length > RawRequests.MAX_RAW_BYTES) throw new IOException("Request is empty or larger than 1 MiB");
        int end = RawRequests.headEnd(raw);
        if (end > RawRequests.MAX_HEAD_BYTES) throw new IOException("Request head is larger than 64 KiB");
        String head = new String(raw, 0, end, StandardCharsets.ISO_8859_1);
        String[] lines = head.split("\r?\n");
        if (lines.length == 0 || lines[0].trim().isEmpty()) throw new IOException("Request line is missing");
        RawEdit edit = new RawEdit();
        edit.requestLine = lines[0];
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isEmpty()) continue;
            int colon = lines[i].indexOf(':');
            if (colon <= 0) throw new IOException("Malformed header line " + i);
            edit.headers.add(new String[]{lines[i].substring(0, colon).trim(), lines[i].substring(colon + 1).trim()});
        }
        edit.body = java.util.Arrays.copyOfRange(raw, end, raw.length);
        return edit;
    }

    public String header(String name) {
        for (String[] h : headers) if (h[0].equalsIgnoreCase(name)) return h[1];
        return null;
    }

    public void setHeader(String name, String value) {
        if (name.indexOf('\r') >= 0 || name.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) throw new IllegalArgumentException("Header line breaks are not allowed");
        for (String[] h : headers) if (h[0].equalsIgnoreCase(name)) { h[1] = value; return; }
        headers.add(new String[]{name, value});
    }

    /** Sets or adds one cookie in the Cookie header, keeping other cookies and their order. */
    public void setCookie(String name, String value) {
        String current = header("Cookie");
        List<String> parts = new ArrayList<>();
        boolean replaced = false;
        if (current != null) for (String part : current.split(";")) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            int eq = p.indexOf('=');
            String n = eq < 0 ? p : p.substring(0, eq);
            if (n.equals(name)) { if (!replaced) parts.add(name + "=" + value); replaced = true; }
            else parts.add(p);
        }
        if (!replaced) parts.add(name + "=" + value);
        setHeader("Cookie", String.join("; ", parts));
    }

    /** Replaces the value of an existing query or form parameter; returns false when the request has none with that name. */
    public boolean setParameter(String name, String value) {
        boolean changed = false;
        String[] line = requestLine.split(" ", 3);
        if (line.length == 3) {
            int q = line[1].indexOf('?');
            if (q >= 0) {
                String query = replacePairs(line[1].substring(q + 1), name, value);
                if (query != null) { requestLine = line[0] + " " + line[1].substring(0, q + 1) + query + " " + line[2]; changed = true; }
            }
        }
        String type = header("Content-Type");
        if (type != null && type.toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) {
            String form = replacePairs(new String(body, StandardCharsets.ISO_8859_1), name, value);
            if (form != null) { body = form.getBytes(StandardCharsets.ISO_8859_1); bodyChanged = true; changed = true; }
        }
        return changed;
    }

    private static String replacePairs(String pairs, String name, String value) {
        String[] parts = pairs.split("&", -1);
        boolean found = false;
        for (int i = 0; i < parts.length; i++) {
            int eq = parts[i].indexOf('=');
            String rawName = eq < 0 ? parts[i] : parts[i].substring(0, eq), decoded;
            try { decoded = URLDecoder.decode(rawName, "UTF-8"); } catch (IllegalArgumentException | java.io.UnsupportedEncodingException e) { decoded = rawName; }
            if (decoded.equals(name)) {
                try { parts[i] = rawName + "=" + URLEncoder.encode(value, "UTF-8"); } catch (java.io.UnsupportedEncodingException impossible) { throw new IllegalStateException(impossible); }
                found = true;
            }
        }
        return found ? String.join("&", parts) : null;
    }

    /** Marks the body as changed so {@link #bytes()} rewrites an existing Content-Length, e.g. after variable substitution. */
    public void syncContentLength() { bodyChanged = true; }

    public byte[] bytes() {
        if (bodyChanged) for (String[] h : headers) if (h[0].equalsIgnoreCase("Content-Length")) h[1] = Integer.toString(body.length);
        StringBuilder head = new StringBuilder(requestLine).append("\r\n");
        for (String[] h : headers) head.append(h[0]).append(": ").append(h[1]).append("\r\n");
        head.append("\r\n");
        byte[] prefix = RequestText.encode(head.toString());
        byte[] out = java.util.Arrays.copyOf(prefix, prefix.length + body.length);
        System.arraycopy(body, 0, out, prefix.length, body.length);
        return out;
    }

    /** Cookie values of one or more {@code Cookie} header values joined with "; " (the first value of a repeated name wins). */
    public static java.util.Map<String, String> cookieValues(String header) {
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        if (header == null) return values;
        for (String part : header.split(";")) {
            String pair = part.trim();
            if (pair.isEmpty()) continue;
            int eq = pair.indexOf('=');
            String name = eq < 0 ? pair : pair.substring(0, eq).trim();
            if (!values.containsKey(name)) values.put(name, eq < 0 ? "" : pair.substring(eq + 1).trim());
        }
        return values;
    }

    /** Names of cookies that {@code after} adds or sets to a value other than {@code before}'s. */
    public static java.util.Set<String> changedCookies(String before, String after) {
        java.util.Map<String, String> original = cookieValues(before);
        java.util.Set<String> changed = new java.util.LinkedHashSet<>();
        for (java.util.Map.Entry<String, String> cookie : cookieValues(after).entrySet())
            if (!cookie.getValue().equals(original.get(cookie.getKey()))) changed.add(cookie.getKey());
        return changed;
    }

    /** Cookies of {@code sentHeaders} (a request head as recorded, HTTP/2 cookie crumbs included) as one header value. */
    public static String cookieHeader(String sentHeaders) {
        StringBuilder joined = new StringBuilder();
        if (sentHeaders == null) return "";
        for (String line : sentHeaders.split("\r?\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0 || !line.substring(0, colon).trim().equalsIgnoreCase("cookie")) continue;
            if (joined.length() > 0) joined.append("; ");
            joined.append(line.substring(colon + 1).trim());
        }
        return joined.toString();
    }
}
