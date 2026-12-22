package com.ccs.sprig.core.sequencer;

import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.net.CallCancellation;
import com.google.re2j.Matcher;
import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Live token capture for the Sequencer: replays one request, extracts a token from each response and
 * keeps them in arrival order. Bounded by token count, request budget, 1–4 workers and a fixed delay;
 * cancellation closes only this capture's own requests.
 */
public final class TokenCapture {
    public enum Source { COOKIE, HEADER, REGEX }
    @FunctionalInterface public interface Transport { Exchange send(String url, byte[] raw, String protocol) throws IOException; }
    public interface Listener { void progress(int tokens, int requests, int failures); }

    public static final class Config {
        public final String url, protocol, spec;
        public final byte[] raw;
        public final Source source;
        public final int target, workers, maxRequests;
        public final long delayMillis;
        final Pattern pattern;
        public Config(String url, byte[] raw, String protocol, Source source, String spec, int target, int workers, long delayMillis) {
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://"))) throw new IllegalArgumentException("Use an http:// or https:// URL");
            if (raw == null || raw.length == 0 || raw.length > 64 * 1024) throw new IllegalArgumentException("Request must have 1 byte to 64 KiB");
            if (source == null || spec == null || spec.trim().isEmpty() || spec.length() > 1000) throw new IllegalArgumentException("Choose where the token is and name it");
            if (target < SequencerAnalysis.MIN_TOKENS || target > SequencerAnalysis.MAX_TOKENS) throw new IllegalArgumentException("Collect " + SequencerAnalysis.MIN_TOKENS + "–" + SequencerAnalysis.MAX_TOKENS + " tokens");
            if (workers < 1 || workers > 4) throw new IllegalArgumentException("Use 1–4 workers");
            if (delayMillis < 0 || delayMillis > 5000) throw new IllegalArgumentException("Delay must be 0–5000 ms");
            this.url = url; this.raw = raw.clone(); this.protocol = protocol == null ? "AUTO" : protocol; this.source = source; this.spec = spec.trim();
            this.target = target; this.workers = workers; this.delayMillis = delayMillis; this.maxRequests = target + Math.max(20, target / 5);
            if (source == Source.REGEX) {
                try { pattern = Pattern.compile(this.spec); } catch (PatternSyntaxException e) { throw new IllegalArgumentException("Invalid RE2 expression: " + e.getDescription()); }
                if (pattern.groupCount() < 1) throw new IllegalArgumentException("The expression needs one capturing group around the token");
            } else pattern = null;
        }
    }

    public static final class Result {
        public final List<String> tokens;
        public final int requests, failures;
        public final boolean cancelled;
        public final String lastError;
        Result(List<String> tokens, int requests, int failures, boolean cancelled, String lastError) {
            this.tokens = Collections.unmodifiableList(tokens); this.requests = requests; this.failures = failures; this.cancelled = cancelled; this.lastError = lastError;
        }
    }

    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Set<CallCancellation.Token> active = Collections.newSetFromMap(new ConcurrentHashMap<>());

    public void cancel() { cancelled.set(true); for (CallCancellation.Token token : active) token.cancel(); }

    /** Blocks the calling worker thread until enough tokens are collected, the budget is spent or the capture is cancelled. */
    public Result run(Config config, Transport transport, Listener listener) {
        List<String> tokens = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger requests = new AtomicInteger(), failures = new AtomicInteger();
        String[] lastError = {""};
        Object pacing = new Object();
        long[] next = {0};
        List<Thread> threads = new ArrayList<>();
        for (int w = 0; w < config.workers; w++) {
            Thread thread = new Thread(() -> {
                while (!cancelled.get() && tokens.size() < config.target) {
                    if (requests.incrementAndGet() > config.maxRequests) break;
                    if (config.delayMillis > 0) {
                        long wait;
                        synchronized (pacing) { long now = System.nanoTime(), start = Math.max(now, next[0]); wait = start - now; next[0] = start + config.delayMillis * 1_000_000L; }
                        if (wait > 0) try { Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L)); } catch (InterruptedException stop) { return; }
                    }
                    CallCancellation.Token token = new CallCancellation.Token();
                    active.add(token);
                    if (cancelled.get()) token.cancel();
                    try (CallCancellation.Scope ignored = CallCancellation.enter(token)) {
                        Exchange exchange = transport.send(config.url, config.raw, config.protocol);
                        String value = exchange == null ? null : extract(exchange, config);
                        if (value == null) { failures.incrementAndGet(); if (exchange != null && exchange.error != null && !exchange.error.isEmpty()) synchronized (lastError) { lastError[0] = exchange.error; } }
                        else synchronized (tokens) { if (tokens.size() < config.target) tokens.add(value); }
                    } catch (IOException | RuntimeException error) {
                        failures.incrementAndGet();
                        synchronized (lastError) { lastError[0] = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(); }
                    } finally { active.remove(token); }
                    if (listener != null) try { listener.progress(tokens.size(), Math.min(requests.get(), config.maxRequests), failures.get()); } catch (RuntimeException ignored) { }
                    if (failures.get() > Math.max(20, config.target / 10) && tokens.size() < failures.get()) { synchronized (lastError) { if (lastError[0].isEmpty()) lastError[0] = "Most responses contained no token"; } break; }
                }
            }, "sprig-sequencer-" + w);
            thread.setDaemon(true);
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            try { thread.join(); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); cancel(); break; }
        }
        List<String> copy;
        synchronized (tokens) { copy = new ArrayList<>(tokens); }
        synchronized (lastError) { return new Result(copy, Math.min(requests.get(), config.maxRequests), failures.get(), cancelled.get(), lastError[0]); }
    }

    /** Token text, or null when the response does not carry one. Tokens are limited to 512 characters. */
    static String extract(Exchange exchange, Config config) {
        if (exchange.error != null && !exchange.error.isEmpty()) return null;
        String value = null, headers = exchange.responseHeaders == null ? "" : exchange.responseHeaders;
        switch (config.source) {
            case COOKIE:
                for (String line : headers.split("\r?\n")) {
                    if (!line.regionMatches(true, 0, "Set-Cookie:", 0, 11)) continue;
                    String pair = line.substring(11).trim().split(";", 2)[0];
                    int eq = pair.indexOf('=');
                    if (eq > 0 && pair.substring(0, eq).trim().equals(config.spec)) { value = pair.substring(eq + 1).trim(); break; }
                }
                break;
            case HEADER:
                for (String line : headers.split("\r?\n")) {
                    int colon = line.indexOf(':');
                    if (colon > 0 && line.substring(0, colon).trim().equalsIgnoreCase(config.spec)) { value = line.substring(colon + 1).trim(); break; }
                }
                break;
            default:
                byte[] body = exchange.responseBody == null ? new byte[0] : exchange.responseBody;
                String text = headers + "\r\n\r\n" + new String(body, 0, Math.min(body.length, 512 * 1024), java.nio.charset.StandardCharsets.UTF_8);
                Matcher m = config.pattern.matcher(text);
                if (m.find()) value = m.group(1);
        }
        if (value == null) return null;
        if (value.startsWith("\"") && value.endsWith("\"") && value.length() >= 2) value = value.substring(1, value.length() - 1);
        return value.isEmpty() || value.length() > SequencerAnalysis.MAX_TOKEN_LENGTH ? null : value;
    }

    public static String describe(Source source) { return source.name().toLowerCase(Locale.ROOT); }
}
