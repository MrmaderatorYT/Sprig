package com.ccs.sprig.core.discovery;

import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.net.CallCancellation;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Same-origin content discovery: GET requests for names (and name+extension) under a base directory,
 * one directory at a time. Each directory is first calibrated with random names so "soft 404" pages
 * are not reported. Names are generated lazily (no word × extension materialization); requests are
 * bounded by budget, 1–4 workers, a delay and recursion depth; names that suggest state changes are
 * skipped; redirects are reported, never followed.
 */
public final class ContentDiscovery {
    public static final int MAX_WORDS = 20_000, MAX_EXTENSIONS = 10, MAX_DEPTH = 3, MAX_REQUESTS = 20_000, MAX_DIRECTORIES = 200, MAX_HITS = 2_000;
    static final Pattern UNSAFE = Pattern.compile("(?i)(^|[/_.-])(log-?out|sign-?out|log-?off|delete|remove|destroy|drop|reset|unsubscribe|deactivate|disable|shutdown|restart|reboot|kill|purge|truncate|wipe|cancel|revoke)([/_.-]|$)");
    @FunctionalInterface public interface Transport { Exchange send(String url, byte[] raw, String protocol) throws IOException; }
    public interface Listener {
        void progress(int requests, int budget, int hits, String directory);
        void hit(Hit hit);
    }

    public static final class Config {
        public final URI base;
        public final String protocol;
        final List<String[]> headers;
        public final List<String> words, extensions;
        public final int depth, maxRequests, workers;
        public final long delayMillis;
        public final int skippedUnsafe;
        public Config(String baseUrl, byte[] templateRaw, String protocol, List<String> words, List<String> extensions, int depth, int maxRequests, int workers, long delayMillis) {
            URI uri;
            try { uri = new URI(baseUrl); } catch (URISyntaxException | NullPointerException e) { throw new IllegalArgumentException("Enter a valid http:// or https:// URL"); }
            if (uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) throw new IllegalArgumentException("Enter a valid http:// or https:// URL");
            String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
            path = path.endsWith("/") ? path : path.substring(0, path.lastIndexOf('/') + 1);
            try { base = new URI(uri.getScheme().toLowerCase(Locale.ROOT) + "://" + uri.getRawAuthority() + path); } catch (URISyntaxException e) { throw new IllegalArgumentException("Invalid base URL"); }
            if (words == null || words.isEmpty() || words.size() > MAX_WORDS) throw new IllegalArgumentException("Use 1–" + MAX_WORDS + " names");
            if (extensions == null || extensions.size() > MAX_EXTENSIONS) throw new IllegalArgumentException("Use at most " + MAX_EXTENSIONS + " extensions");
            if (depth < 0 || depth > MAX_DEPTH) throw new IllegalArgumentException("Recursion depth is 0–" + MAX_DEPTH);
            if (maxRequests < 1 || maxRequests > MAX_REQUESTS) throw new IllegalArgumentException("Request budget is 1–" + MAX_REQUESTS);
            if (workers < 1 || workers > 4) throw new IllegalArgumentException("Use 1–4 workers");
            if (delayMillis < 0 || delayMillis > 5000) throw new IllegalArgumentException("Delay must be 0–5000 ms");
            Set<String> clean = new LinkedHashSet<>();
            int unsafe = 0;
            for (String word : words) {
                String w = word == null ? "" : word.trim();
                while (w.startsWith("/")) w = w.substring(1);
                if (w.isEmpty() || w.startsWith("#") || w.length() > 200 || w.contains("..") || w.matches(".*[\\s?#\\\\].*")) continue;
                if (UNSAFE.matcher(w).find()) { unsafe++; continue; }
                clean.add(w);
            }
            if (clean.isEmpty()) throw new IllegalArgumentException("No usable names");
            Set<String> ext = new LinkedHashSet<>();
            ext.add("");
            for (String e : extensions) {
                String x = e == null ? "" : e.trim();
                if (x.isEmpty()) continue;
                if (!x.startsWith(".")) x = "." + x;
                if (!x.matches("\\.[A-Za-z0-9._~-]{1,15}")) throw new IllegalArgumentException("Invalid extension: " + e);
                ext.add(x);
            }
            this.words = Collections.unmodifiableList(new ArrayList<>(clean));
            this.extensions = Collections.unmodifiableList(new ArrayList<>(ext));
            this.headers = templateHeaders(templateRaw, base);
            this.protocol = protocol == null ? "AUTO" : protocol;
            this.depth = depth; this.maxRequests = maxRequests; this.workers = workers; this.delayMillis = delayMillis; this.skippedUnsafe = unsafe;
        }
    }

    public static final class Hit {
        public final String url, contentType, location;
        public final int status, length, depth;
        public final boolean directory;
        Hit(String url, int status, int length, String contentType, String location, boolean directory, int depth) {
            this.url = url; this.status = status; this.length = length; this.contentType = contentType; this.location = location; this.directory = directory; this.depth = depth;
        }
    }

    public static final class Report {
        public final List<Hit> hits;
        public final int requests, directories, failures, skippedUnsafe;
        public final boolean cancelled, budgetReached, rateLimited;
        Report(List<Hit> hits, int requests, int directories, int failures, int skippedUnsafe, boolean cancelled, boolean budgetReached, boolean rateLimited) {
            this.hits = Collections.unmodifiableList(hits); this.requests = requests; this.directories = directories; this.failures = failures;
            this.skippedUnsafe = skippedUnsafe; this.cancelled = cancelled; this.budgetReached = budgetReached; this.rateLimited = rateLimited;
        }
    }

    static final int MIN_NORMALISED_NAME = 4, MAX_ECHOES = 16;

    /**
     * Response of a random, nonexistent name. A candidate matching it is a catch-all ("soft 404") page: same status and
     * media type, and either the same body once the name and digits are normalised, or a length that differs from the
     * calibration only by the name length difference times the number of times the calibration page repeated its random
     * name, within 2% (minimum 8 bytes) to absorb per-request tokens. Pages that echo the whole path are covered too:
     * the directory part is the same for the calibration and the candidate.
     */
    static final class Fingerprint {
        final int status, length, nameLength, echoes; final String body, type;
        Fingerprint(int status, int length, String body, String type, int nameLength, int echoes) {
            this.status = status; this.length = length; this.body = body; this.type = mediaType(type); this.nameLength = nameLength; this.echoes = echoes;
        }
        boolean matches(int otherStatus, int otherLength, String otherBody, String otherType, int otherNameLength) {
            if (status != otherStatus || !type.equals(mediaType(otherType))) return false;
            if (body.equals(otherBody)) return true;
            int expected = length + echoes * (otherNameLength - nameLength);
            return Math.abs(otherLength - expected) <= Math.max(8, length / 50);
        }
        private static String mediaType(String value) { return value == null ? "" : value.split(";", 2)[0].trim().toLowerCase(Locale.ROOT); }
    }

    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Set<CallCancellation.Token> active = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final SecureRandom random = new SecureRandom();

    public void cancel() { cancelled.set(true); for (CallCancellation.Token t : active) t.cancel(); }

    /** Runs on the caller's background thread until the scan finishes, the budget is spent or it is cancelled. */
    public Report run(Config config, Transport transport, Listener listener) {
        List<Hit> hits = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger requests = new AtomicInteger(), failures = new AtomicInteger(), throttled = new AtomicInteger();
        ArrayDeque<Object[]> directories = new ArrayDeque<>();
        Set<String> queued = new LinkedHashSet<>();
        directories.add(new Object[]{config.base.getRawPath(), 0});
        queued.add(config.base.getRawPath());
        int scanned = 0;
        long[] nextSlot = {0};
        while (!directories.isEmpty() && !cancelled.get() && requests.get() < config.maxRequests) {
            Object[] job = directories.removeFirst();
            String dir = (String) job[0];
            int depth = (Integer) job[1];
            scanned++;
            List<Fingerprint> calibration = new ArrayList<>();
            for (String ext : new String[]{"", "/", config.extensions.size() > 1 ? config.extensions.get(1) : ".html"}) {
                String name = "sprig" + Long.toHexString(random.nextLong() & 0xffffffffffL) + ext;
                Exchange e = send(config, transport, dir + name, requests, failures, nextSlot);
                if (e != null) calibration.add(new Fingerprint(e.status, length(e), normalized(e, name), header(e, "content-type"), name.length(), echoes(e, name)));
            }
            final List<Fingerprint> fingerprints = calibration;
            final AtomicInteger cursor = new AtomicInteger();
            final int total = config.words.size() * config.extensions.size();
            List<Thread> threads = new ArrayList<>();
            List<String> found = Collections.synchronizedList(new ArrayList<>());
            // "backup" + ".zip" and a listed "backup.zip" are one request. Grows only as names are sent, so it is bounded by maxRequests.
            final Set<String> sent = ConcurrentHashMap.newKeySet();
            for (int w = 0; w < config.workers; w++) {
                Thread thread = new Thread(() -> {
                    while (!cancelled.get() && requests.get() < config.maxRequests && hits.size() < MAX_HITS) {
                        int index = cursor.getAndIncrement();
                        if (index >= total) break;
                        String word = config.words.get(index / config.extensions.size()), ext = config.extensions.get(index % config.extensions.size());
                        if (!ext.isEmpty() && word.contains(".")) continue;
                        String name = word + ext, path = dir + encodePath(name);
                        if (!sent.add(name)) continue;
                        Exchange e = send(config, transport, path, requests, failures, nextSlot);
                        if (e == null) continue;
                        if (e.status == 429 || e.status == 503) { throttled.incrementAndGet(); continue; }
                        if (!interesting(e.status)) continue;
                        int len = length(e);
                        String body = normalized(e, name);
                        boolean soft = false;
                        String type = header(e, "content-type");
                        for (Fingerprint f : fingerprints) if (f.matches(e.status, len, body, type, name.length())) { soft = true; break; }
                        if (soft) continue;
                        String location = header(e, "location");
                        boolean directory = location != null && (location.endsWith(path + "/") || location.endsWith("/" + name + "/"));
                        Hit hit = new Hit(origin(config.base) + path, e.status, len, header(e, "content-type"), location, directory, depth);
                        if (hits.size() < MAX_HITS) { hits.add(hit); if (listener != null) try { listener.hit(hit); } catch (RuntimeException ignored) { } }
                        // Recurse into names that redirect to a trailing slash, or that are forbidden as a bare name (typical of directories without an index).
                        if (directory || (e.status == 403 && ext.isEmpty() && !word.contains("."))) found.add(path + "/");
                        if (listener != null) try { listener.progress(requests.get(), config.maxRequests, hits.size(), dir); } catch (RuntimeException ignored) { }
                    }
                }, "sprig-discovery-" + w);
                thread.setDaemon(true);
                threads.add(thread);
                thread.start();
            }
            for (Thread t : threads) {
                try { t.join(); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); cancel(); }
            }
            if (depth < config.depth) {
                synchronized (found) {
                    for (String next : found) if (queued.size() < MAX_DIRECTORIES && queued.add(next)) directories.add(new Object[]{next, depth + 1});
                }
            }
            if (listener != null) try { listener.progress(requests.get(), config.maxRequests, hits.size(), dir); } catch (RuntimeException ignored) { }
        }
        List<Hit> copy;
        synchronized (hits) { copy = new ArrayList<>(hits); }
        return new Report(copy, Math.min(requests.get(), config.maxRequests), scanned, failures.get(), config.skippedUnsafe, cancelled.get(),
                requests.get() >= config.maxRequests, throttled.get() > 0);
    }

    private Exchange send(Config config, Transport transport, String path, AtomicInteger requests, AtomicInteger failures, long[] nextSlot) {
        if (cancelled.get() || requests.incrementAndGet() > config.maxRequests) return null;
        if (config.delayMillis > 0) {
            long wait;
            synchronized (nextSlot) { long now = System.nanoTime(), start = Math.max(now, nextSlot[0]); wait = start - now; nextSlot[0] = start + config.delayMillis * 1_000_000L; }
            if (wait > 0) try { Thread.sleep(wait / 1_000_000L); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); return null; }
        }
        CallCancellation.Token token = new CallCancellation.Token();
        active.add(token);
        if (cancelled.get()) token.cancel();
        try (CallCancellation.Scope ignored = CallCancellation.enter(token)) {
            Exchange e = transport.send(origin(config.base) + path, request(config, path), config.protocol);
            if (e == null || (e.error != null && !e.error.isEmpty())) { failures.incrementAndGet(); return null; }
            return e;
        } catch (IOException | RuntimeException failed) {
            failures.incrementAndGet();
            return null;
        } finally { active.remove(token); }
    }

    static byte[] request(Config config, String path) {
        StringBuilder out = new StringBuilder("GET ").append(path).append(" HTTP/1.1\r\n");
        for (String[] h : config.headers) out.append(h[0]).append(": ").append(h[1]).append("\r\n");
        return out.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Captured headers minus body/framing/conditional ones; Host always matches the base URL. */
    static List<String[]> templateHeaders(byte[] raw, URI base) {
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"Host", base.getRawAuthority()});
        if (raw != null && raw.length > 0) {
            String head = new String(raw, 0, Math.min(raw.length, 64 * 1024), StandardCharsets.ISO_8859_1);
            int end = head.indexOf("\r\n\r\n");
            if (end < 0) end = head.indexOf("\n\n");
            String[] lines = (end < 0 ? head : head.substring(0, end)).split("\r?\n");
            for (int i = 1; i < lines.length; i++) {
                int c = lines[i].indexOf(':');
                if (c <= 0) continue;
                String name = lines[i].substring(0, c).trim(), lower = name.toLowerCase(Locale.ROOT);
                if (lower.equals("host") || lower.equals("content-length") || lower.equals("content-type") || lower.equals("transfer-encoding")
                        || lower.startsWith("if-") || lower.equals("origin") || lower.equals("range") || lower.equals("expect") || lower.equals("upgrade")) continue;
                out.add(new String[]{name, lines[i].substring(c + 1).trim()});
                if (out.size() > 60) break;
            }
        }
        boolean accept = false, agent = false;
        for (String[] h : out) { accept |= h[0].equalsIgnoreCase("Accept"); agent |= h[0].equalsIgnoreCase("User-Agent"); }
        if (!accept) out.add(new String[]{"Accept", "*/*"});
        if (!agent) out.add(new String[]{"User-Agent", "Sprig content discovery"});
        return Collections.unmodifiableList(out);
    }

    static boolean interesting(int status) {
        return (status >= 200 && status < 300) || status == 301 || status == 302 || status == 303 || status == 307 || status == 308
                || status == 401 || status == 403 || status == 405 || status == 500;
    }

    static String encodePath(String name) {
        StringBuilder out = new StringBuilder();
        for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xff;
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || "-._~/!$&'()*+,;=:@".indexOf(c) >= 0) out.append((char) c);
            else out.append('%').append(String.format(Locale.ROOT, "%02X", c));
        }
        return out.toString();
    }

    private static String origin(URI base) { return base.getScheme() + "://" + base.getRawAuthority(); }

    private static int length(Exchange e) { return e.responseBody == null ? 0 : e.responseBody.length; }

    /** How often a calibration page repeats its random name; the name is long and random, so a count is reliable. */
    static int echoes(Exchange e, String name) {
        byte[] body = e.responseBody == null ? new byte[0] : e.responseBody;
        String text = new String(body, 0, Math.min(body.length, 256 * 1024), StandardCharsets.ISO_8859_1);
        int count = 0;
        for (int at = text.indexOf(name); at >= 0 && count < MAX_ECHOES; at = text.indexOf(name, at + name.length())) count++;
        return count;
    }

    private static String normalized(Exchange e, String name) {
        byte[] body = e.responseBody == null ? new byte[0] : e.responseBody;
        String text = new String(body, 0, Math.min(body.length, 256 * 1024), StandardCharsets.ISO_8859_1);
        // A very short name would also be removed from markup ("m" from "<html>"); the length model covers those names.
        return (name.length() >= MIN_NORMALISED_NAME ? text.replace(name, "") : text).replaceAll("[0-9]+", "0");
    }

    private static String header(Exchange e, String name) {
        if (e.responseHeaders == null) return null;
        for (String line : e.responseHeaders.split("\r?\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) return line.substring(c + 1).trim();
        }
        return null;
    }
}
