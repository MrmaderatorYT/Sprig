package com.ccs.sprig.core.session;

import com.ccs.sprig.core.model.Exchange;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Applies session rules around a tool's transport: adds in-scope cookies from the jar and the latest
 * macro values, stores response cookies, and when a response shows the session is invalid runs the
 * rule's macro once (single flight across workers) and retries the request once. Macro runs are rate
 * limited and capped so a broken login cannot loop.
 */
public final class SessionHandler {
    public static final int MAX_RULES = 20, MAX_MACRO_RUNS = 100, LOG_LINES = 100;
    public static final long MIN_MACRO_INTERVAL_MILLIS = 2000;

    private final List<SessionRule> rules;
    private final CookieJar jar;
    private final Object macroLock = new Object();
    private final Map<SessionRule, Map<String, String>> variables = new HashMap<>();
    private final Map<SessionRule, Long> generations = new HashMap<>(), lastRun = new HashMap<>();
    private final ArrayDeque<String> log = new ArrayDeque<>();
    private int macroRuns;

    public SessionHandler(List<SessionRule> rules, CookieJar jar) {
        if (rules == null || rules.size() > MAX_RULES) throw new IllegalArgumentException("Use at most " + MAX_RULES + " rules");
        this.rules = Collections.unmodifiableList(new ArrayList<>(rules));
        this.jar = jar;
    }

    public List<SessionRule> rules() { return rules; }
    public CookieJar jar() { return jar; }

    public boolean appliesTo(SessionRule.Tool tool, String url) {
        URI uri = uri(url);
        for (SessionRule rule : rules) if (rule.applies(tool, uri)) return true;
        return false;
    }

    /** Sends through the rules that cover {@code tool} and {@code url}; with none it is a plain transport call. */
    public Exchange send(SessionRule.Tool tool, String url, byte[] raw, String protocol, Macro.Transport transport) throws IOException {
        return send(tool, url, raw, protocol, transport, Collections.emptySet());
    }

    /**
     * As {@link #send(SessionRule.Tool, String, byte[], String, Macro.Transport)}, but the cookies named in {@code keepCookies}
     * are the tool's own test values (a scanner payload, a tampered token): neither the jar nor a macro update replaces them.
     */
    public Exchange send(SessionRule.Tool tool, String url, byte[] raw, String protocol, Macro.Transport transport, Set<String> keepCookies) throws IOException {
        Set<String> keep = keepCookies == null ? Collections.emptySet() : keepCookies;
        URI uri = uri(url);
        List<SessionRule> active = new ArrayList<>();
        for (SessionRule rule : rules) if (rule.applies(tool, uri)) active.add(rule);
        if (active.isEmpty()) return transport.send(url, raw, protocol);
        Map<SessionRule, Long> seen = new HashMap<>();
        synchronized (macroLock) { for (SessionRule rule : active) seen.put(rule, generations.getOrDefault(rule, 0L)); }
        Exchange response = transport.send(url, prepare(active, uri, raw, keep), protocol);
        absorb(active, uri, response);
        for (SessionRule rule : active) {
            if (rule.macro == null || !rule.invalid(response)) continue;
            if (!refresh(rule, seen.get(rule), transport)) return response;
            Exchange retry = transport.send(url, prepare(active, uri, raw, keep), protocol);
            absorb(active, uri, retry);
            if (rule.invalid(retry)) record("Rule \"" + rule.name + "\": session still invalid after the macro for " + shortUrl(url));
            return retry;
        }
        return response;
    }

    byte[] prepare(List<SessionRule> active, URI uri, byte[] raw) throws IOException { return prepare(active, uri, raw, Collections.emptySet()); }

    byte[] prepare(List<SessionRule> active, URI uri, byte[] raw, Set<String> keep) throws IOException {
        RawEdit edit = RawEdit.parse(raw);
        boolean changed = false;
        long now = System.currentTimeMillis();
        for (SessionRule rule : active) {
            if (rule.useJar && jar != null) for (Map.Entry<String, String> cookie : jar.values(uri, now).entrySet()) {
                if (keep.contains(cookie.getKey())) continue;
                edit.setCookie(cookie.getKey(), cookie.getValue()); changed = true;
            }
            Map<String, String> values;
            synchronized (macroLock) { values = variables.get(rule); }
            if (values == null) continue;
            for (SessionRule.Update update : rule.updates) {
                String value = values.get(update.variable);
                if (value == null) continue;
                switch (update.kind) {
                    case HEADER: edit.setHeader(update.name, value); changed = true; break;
                    case COOKIE: if (!keep.contains(update.name)) { edit.setCookie(update.name, value); changed = true; } break;
                    default: changed |= edit.setParameter(update.name, value);
                }
            }
        }
        return changed ? edit.bytes() : raw;
    }

    private void absorb(List<SessionRule> active, URI uri, Exchange response) {
        if (jar == null || response == null) return;
        for (SessionRule rule : active) if (rule.updateJar) { jar.update(uri, response.responseHeaders, System.currentTimeMillis()); return; }
    }

    /** Runs the rule's macro unless another worker already refreshed the session since {@code seen}. */
    private boolean refresh(SessionRule rule, long seen, Macro.Transport transport) {
        synchronized (macroLock) {
            long generation = generations.getOrDefault(rule, 0L);
            if (generation != seen) return true;
            long now = System.currentTimeMillis();
            if (now - lastRun.getOrDefault(rule, 0L) < MIN_MACRO_INTERVAL_MILLIS && generation > 0) return false;
            if (macroRuns >= MAX_MACRO_RUNS) { record("Macro limit reached (" + MAX_MACRO_RUNS + " runs); session handling continues without re-login"); return false; }
            macroRuns++;
            lastRun.put(rule, now);
            try {
                Map<String, String> values = rule.macro.run(transport, rule.useJar || rule.updateJar ? jar : null, rule);
                variables.put(rule, values);
                generations.put(rule, generation + 1);
                record("Rule \"" + rule.name + "\": macro \"" + rule.macro.name + "\" ran (" + values.size() + " values)");
                return true;
            } catch (IOException | RuntimeException failed) {
                record("Rule \"" + rule.name + "\": macro failed: " + (failed.getMessage() == null ? failed.getClass().getSimpleName() : failed.getMessage()));
                return false;
            }
        }
    }

    /** Runs a rule's macro now (for the "Test macro" action) and keeps its values. */
    public Map<String, String> runMacro(SessionRule rule, Macro.Transport transport) throws IOException {
        if (rule.macro == null) throw new IOException("This rule has no macro");
        synchronized (macroLock) {
            Map<String, String> values = rule.macro.run(transport, rule.useJar || rule.updateJar ? jar : null, rule);
            variables.put(rule, values);
            generations.put(rule, generations.getOrDefault(rule, 0L) + 1);
            lastRun.put(rule, System.currentTimeMillis());
            record("Rule \"" + rule.name + "\": macro \"" + rule.macro.name + "\" tested (" + values.size() + " values)");
            return Collections.unmodifiableMap(new HashMap<>(values));
        }
    }

    public List<String> log() { synchronized (log) { return new ArrayList<>(log); } }

    private void record(String line) {
        synchronized (log) { log.addLast(line); while (log.size() > LOG_LINES) log.removeFirst(); }
    }

    private static String shortUrl(String url) { return url.length() > 120 ? url.substring(0, 120) + "…" : url; }

    private static URI uri(String url) {
        try { return new URI(url); } catch (URISyntaxException | NullPointerException invalid) { return null; }
    }
}
