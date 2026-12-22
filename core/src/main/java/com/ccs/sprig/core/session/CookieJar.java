package com.ccs.sprig.core.session;

import java.net.URI;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Bounded cookie jar for session handling, following the RFC 6265 storage and matching rules that matter
 * for testing: host-only versus Domain cookies, path matching, Secure, Max-Age/Expires and the
 * __Secure-/__Host- prefixes. Without a public-suffix list a Domain attribute must have at least two
 * labels, and the jar is only ever consulted for hosts inside a session rule's scope.
 */
public final class CookieJar {
    public static final int MAX_COOKIES = 300, MAX_NAME = 256, MAX_VALUE = 4096;

    public static final class Cookie {
        public final String name, value, domain, path;
        public final boolean hostOnly, secure, httpOnly;
        public final long expiresAt;
        Cookie(String name, String value, String domain, String path, boolean hostOnly, boolean secure, boolean httpOnly, long expiresAt) {
            this.name = name; this.value = value; this.domain = domain; this.path = path;
            this.hostOnly = hostOnly; this.secure = secure; this.httpOnly = httpOnly; this.expiresAt = expiresAt;
        }
        String key() { return domain + "|" + path + "|" + name; }
        boolean expired(long now) { return expiresAt >= 0 && expiresAt <= now; }
    }

    private final LinkedHashMap<String, Cookie> cookies = new LinkedHashMap<>();
    private final Predicate<String> scope;

    /** @param scope hosts whose cookies may be stored; others are ignored. */
    public CookieJar(Predicate<String> scope) { this.scope = scope == null ? host -> true : scope; }

    /** Stores the Set-Cookie headers of a response to {@code url}; returns the number of cookies stored or removed. */
    public synchronized int update(URI url, String responseHeaders, long now) {
        if (url == null || url.getHost() == null || responseHeaders == null || !scope.test(url.getHost().toLowerCase(Locale.ROOT))) return 0;
        int changed = 0;
        for (String line : responseHeaders.split("\r?\n")) {
            if (line.regionMatches(true, 0, "Set-Cookie:", 0, 11) && store(url, line.substring(11).trim(), now)) changed++;
        }
        return changed;
    }

    boolean store(URI url, String header, long now) {
        String host = url.getHost().toLowerCase(Locale.ROOT);
        boolean https = "https".equalsIgnoreCase(url.getScheme());
        String[] parts = header.split(";");
        int eq = parts[0].indexOf('=');
        if (eq <= 0) return false;
        String name = parts[0].substring(0, eq).trim(), value = parts[0].substring(eq + 1).trim();
        if (name.isEmpty() || name.length() > MAX_NAME || value.length() > MAX_VALUE) return false;
        String domain = null, path = null;
        boolean secure = false, httpOnly = false;
        long expires = -1, maxAge = Long.MIN_VALUE;
        for (int i = 1; i < parts.length; i++) {
            String attribute = parts[i].trim();
            int e = attribute.indexOf('=');
            String key = (e < 0 ? attribute : attribute.substring(0, e)).trim().toLowerCase(Locale.ROOT), v = e < 0 ? "" : attribute.substring(e + 1).trim();
            switch (key) {
                case "domain": if (!v.isEmpty()) domain = (v.startsWith(".") ? v.substring(1) : v).toLowerCase(Locale.ROOT); break;
                case "path": if (v.startsWith("/")) path = v; break;
                case "secure": secure = true; break;
                case "httponly": httpOnly = true; break;
                case "max-age":
                    try { maxAge = Long.parseLong(v); } catch (NumberFormatException ignored) { }
                    break;
                case "expires":
                    try { expires = ZonedDateTime.parse(v, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli(); } catch (DateTimeParseException ignored) { }
                    break;
                default:
            }
        }
        if (secure && !https) return false;
        if (name.startsWith("__Secure-") && !secure) return false;
        if (name.startsWith("__Host-") && (!secure || domain != null || !"/".equals(path))) return false;
        boolean hostOnly = domain == null;
        if (domain != null) {
            if (!domain.contains(".") || ip(host) && !domain.equals(host)) return false;
            if (!host.equals(domain) && !host.endsWith("." + domain)) return false;
        } else domain = host;
        if (path == null) path = defaultPath(url.getRawPath());
        if (maxAge != Long.MIN_VALUE) expires = maxAge <= 0 ? 0 : now + Math.min(maxAge, 400L * 24 * 3600) * 1000;
        Cookie cookie = new Cookie(name, value, domain, path, hostOnly, secure, httpOnly, expires);
        cookies.remove(cookie.key());
        if (cookie.expired(now)) return true;
        cookies.put(cookie.key(), cookie);
        while (cookies.size() > MAX_COOKIES) { Iterator<String> oldest = cookies.keySet().iterator(); oldest.next(); oldest.remove(); }
        return true;
    }

    /** Cookies for a request to {@code url}, most specific path first, or null when none match. */
    public synchronized String header(URI url, long now) {
        if (url == null || url.getHost() == null) return null;
        String host = url.getHost().toLowerCase(Locale.ROOT), path = url.getRawPath() == null || url.getRawPath().isEmpty() ? "/" : url.getRawPath();
        if (!scope.test(host)) return null;
        boolean https = "https".equalsIgnoreCase(url.getScheme());
        List<Cookie> matched = new ArrayList<>();
        for (Iterator<Cookie> it = cookies.values().iterator(); it.hasNext(); ) {
            Cookie c = it.next();
            if (c.expired(now)) { it.remove(); continue; }
            if (c.secure && !https) continue;
            if (c.hostOnly ? !host.equals(c.domain) : !(host.equals(c.domain) || host.endsWith("." + c.domain))) continue;
            if (!pathMatches(path, c.path)) continue;
            matched.add(c);
        }
        if (matched.isEmpty()) return null;
        matched.sort((a, b) -> Integer.compare(b.path.length(), a.path.length()));
        StringBuilder out = new StringBuilder();
        for (Cookie c : matched) { if (out.length() > 0) out.append("; "); out.append(c.name).append('=').append(c.value); }
        return out.toString();
    }

    /** Name → value of the cookies that would be sent to {@code url}. */
    public synchronized Map<String, String> values(URI url, long now) {
        Map<String, String> out = new LinkedHashMap<>();
        String header = header(url, now);
        if (header != null) for (String pair : header.split("; ")) { int eq = pair.indexOf('='); if (eq > 0 && !out.containsKey(pair.substring(0, eq))) out.put(pair.substring(0, eq), pair.substring(eq + 1)); }
        return out;
    }

    public synchronized List<Cookie> snapshot() { return Collections.unmodifiableList(new ArrayList<>(cookies.values())); }
    public synchronized int size() { return cookies.size(); }
    public synchronized void clear() { cookies.clear(); }
    public synchronized boolean remove(Cookie cookie) { return cookies.remove(cookie.key()) != null; }

    static boolean pathMatches(String requestPath, String cookiePath) {
        if (requestPath.equals(cookiePath)) return true;
        if (!requestPath.startsWith(cookiePath)) return false;
        return cookiePath.endsWith("/") || requestPath.charAt(cookiePath.length()) == '/';
    }

    static String defaultPath(String path) {
        if (path == null || !path.startsWith("/")) return "/";
        int last = path.lastIndexOf('/');
        return last == 0 ? "/" : path.substring(0, last);
    }

    private static boolean ip(String host) { return host.matches("[0-9.]+") || host.contains(":"); }
}
