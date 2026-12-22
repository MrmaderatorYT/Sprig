package com.ccs.sprig.core.miner;

import com.ccs.sprig.core.model.Exchange;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Finds request inputs the application reacts to although nothing on the page mentions them:
 * extra headers, query parameters or cookies. Candidates are sent in batches with unique marker
 * values; a batch whose response differs from the baseline is split until single names remain.
 *
 * <p>Active and bounded: an explicit start, a fixed request budget, sequential requests with a
 * delay and cooperative cancellation. Every request carries a random cache-buster query parameter
 * so that a shared cache is neither read nor poisoned for other visitors. A reported name means
 * "the response changed or echoed the value" — it is a lead to inspect in Repeater, not a finding
 * of a vulnerability.</p>
 */
public final class ParamMiner {
    public static final int MAX_WORDS = 4000, MAX_BUDGET = 1500, MAX_FINDINGS = 200, MAX_DELAY_MILLIS = 5000;

    public enum Kind { HEADER, QUERY, COOKIE }

    @FunctionalInterface public interface Transport { Exchange send(String url, byte[] raw, String protocol) throws IOException; }

    public interface Listener { void progress(int requestsSent, int budget, int candidatesDone, int candidatesTotal); }

    public static final class Config {
        public final String url, raw, protocol;
        public final Kind kind;
        public final List<String> words;
        public final int budget, batch, delayMillis;
        public Config(String url, String raw, String protocol, Kind kind, List<String> words, int budget, int batch, int delayMillis) {
            if (url == null || raw == null || protocol == null || kind == null || words == null) throw new IllegalArgumentException("Miner configuration is incomplete");
            if (budget < 3 || budget > MAX_BUDGET) throw new IllegalArgumentException("Request budget must be 3 to " + MAX_BUDGET);
            if (batch < 1 || batch > 40) throw new IllegalArgumentException("Batch size must be 1 to 40");
            if (delayMillis < 0 || delayMillis > MAX_DELAY_MILLIS) throw new IllegalArgumentException("Delay must be 0 to " + MAX_DELAY_MILLIS + " ms");
            if (raw.length() > 1024 * 1024) throw new IllegalArgumentException("Base request exceeds 1 MiB");
            Set<String> unique = new LinkedHashSet<>();
            for (String word : words) {
                String name = word == null ? "" : word.trim();
                if (kind == Kind.HEADER) name = name.toLowerCase(Locale.ROOT);
                if (usable(kind, name) && unique.size() < MAX_WORDS) unique.add(name);
            }
            if (unique.isEmpty()) throw new IllegalArgumentException("No usable names in the word list");
            this.url = url; this.raw = raw; this.protocol = protocol; this.kind = kind; this.words = new ArrayList<>(unique);
            this.budget = budget; this.batch = batch; this.delayMillis = delayMillis;
        }
    }

    public static final class Finding {
        public final String name, evidence;
        public final Kind kind;
        Finding(Kind kind, String name, String evidence) { this.kind = kind; this.name = name; this.evidence = evidence; }
    }

    public static final class Report {
        public final List<Finding> findings;
        public final int requests, candidatesTested, candidatesTotal;
        public final boolean budgetExhausted, cancelled, unstable;
        public final String note;
        Report(List<Finding> findings, int requests, int tested, int total, boolean budgetExhausted, boolean cancelled, boolean unstable, String note) {
            this.findings = findings; this.requests = requests; this.candidatesTested = tested; this.candidatesTotal = total;
            this.budgetExhausted = budgetExhausted; this.cancelled = cancelled; this.unstable = unstable; this.note = note;
        }
    }

    private static final class Print {
        final int status, length; final String location; final Set<String> echoed;
        Print(int status, int length, String location, Set<String> echoed) { this.status = status; this.length = length; this.location = location; this.echoed = echoed; }
    }

    private static final Set<String> FRAMING = new LinkedHashSet<>(Arrays.asList("host", "content-length", "transfer-encoding", "connection", "upgrade",
            "te", "trailer", "expect", "keep-alive", "proxy-connection", "proxy-authorization", "cookie", "content-type", "content-encoding"));

    private final Config config;
    private final Transport transport;
    private final Listener listener;
    private final SecureRandom random = new SecureRandom();
    private final List<Finding> findings = new ArrayList<>();
    private final Set<String> reported = new LinkedHashSet<>();
    private volatile boolean cancelled;
    private int sent, done;
    private boolean exhausted, lengthStable;
    private Print baseline;

    public ParamMiner(Config config, Transport transport, Listener listener) { this.config = config; this.transport = transport; this.listener = listener; }

    /** Stops before the next request; a request already on the wire is closed by the caller's cancellation scope. */
    public void cancel() { cancelled = true; }

    public Report run() throws IOException {
        Print first = probe(new ArrayList<>()), second = first == null ? null : probe(new ArrayList<>());
        if (first == null || second == null) return report("The baseline request failed");
        if (first.status != second.status) return new Report(findings, sent, 0, config.words.size(), false, cancelled, true, "The baseline status changes between identical requests");
        lengthStable = first.length == second.length;
        baseline = second;
        for (int start = 0; start < config.words.size() && !stop(); start += config.batch) {
            List<String> batch = config.words.subList(start, Math.min(config.words.size(), start + config.batch));
            examine(new ArrayList<>(batch));
            done = Math.min(config.words.size(), start + config.batch);
            if (listener != null) listener.progress(sent, config.budget, done, config.words.size());
        }
        return report(lengthStable ? "" : "Response length varies between identical requests, so only status, redirect and echo differences were used");
    }

    private Report report(String note) { return new Report(findings, sent, done, config.words.size(), exhausted, cancelled, false, note); }

    private boolean stop() { return cancelled || exhausted || findings.size() >= MAX_FINDINGS; }

    private void examine(List<String> names) throws IOException {
        if (stop() || names.isEmpty()) return;
        Print print = probe(names);
        if (print == null) return;
        for (String name : print.echoed) add(name, "value echoed in the response");
        List<String> rest = new ArrayList<>(names);
        rest.removeAll(print.echoed);
        String difference = differs(print);
        if (difference == null || rest.isEmpty()) return;
        if (rest.size() == 1) {
            // Confirm against a fresh baseline so that one unstable response is not reported.
            Print again = probe(rest), plain = again == null ? null : probe(new ArrayList<>());
            if (again != null && plain != null && differs(again) != null && differs(plain) == null) add(rest.get(0), differs(again));
            return;
        }
        int middle = rest.size() / 2;
        examine(new ArrayList<>(rest.subList(0, middle)));
        examine(new ArrayList<>(rest.subList(middle, rest.size())));
    }

    private void add(String name, String evidence) {
        if (findings.size() < MAX_FINDINGS && reported.add(name)) findings.add(new Finding(config.kind, name, evidence));
    }

    private String differs(Print print) {
        if (print.status != baseline.status) return "status " + baseline.status + " → " + print.status;
        if (!print.location.equals(baseline.location)) return "redirect target changed";
        if (lengthStable && print.length != baseline.length) return "response length " + baseline.length + " → " + print.length;
        return null;
    }

    /** One request with the given names added; null when the budget is spent, the run is cancelled or the request fails. */
    private Print probe(List<String> names) throws IOException {
        if (cancelled) return null;
        if (sent >= config.budget) { exhausted = true; return null; }
        if (sent > 0 && config.delayMillis > 0) {
            try { Thread.sleep(config.delayMillis); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new InterruptedIOException("Miner cancelled"); }
        }
        String buster = token(), prefix = "zq" + token();
        List<String> values = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) values.add(prefix + Integer.toString(i, 36) + "x");
        byte[] request = build(config.raw, config.kind, names, values, buster);
        sent++;
        Exchange exchange;
        try { exchange = transport.send(config.url, request, config.protocol); }
        catch (InterruptedIOException stopped) { throw stopped; }
        catch (IOException failed) { if (cancelled) return null; if (names.isEmpty()) throw failed; return null; }
        String body = exchange.responseBody == null ? "" : new String(exchange.responseBody, StandardCharsets.ISO_8859_1);
        String head = exchange.responseHeaders == null ? "" : exchange.responseHeaders;
        Set<String> echoed = new LinkedHashSet<>();
        int length = body.length();
        for (int i = 0; i < names.size(); i++) {
            int hits = count(body, values.get(i));
            if (hits > 0 || head.contains(values.get(i))) echoed.add(names.get(i));
            length -= hits * values.get(i).length();
        }
        length -= count(body, buster) * buster.length();
        String location = "";
        for (String line : head.split("\r?\n")) if (line.regionMatches(true, 0, "location:", 0, 9)) location = line.substring(9).trim().replace(buster, "").replaceAll(prefix + "[0-9a-z]+x", "");
        return new Print(exchange.status, length, location, echoed);
    }

    /** The base request with one candidate added, for inspecting a reported name in Repeater. No cache buster. */
    public static String withCandidate(String raw, Kind kind, String name, String value) {
        String built = new String(build(raw, kind, java.util.Collections.singletonList(name), java.util.Collections.singletonList(value), "00000000"), StandardCharsets.ISO_8859_1);
        return built.replace("?cb0000=00000000&", "?").replace("&cb0000=00000000", "").replace("?cb0000=00000000", "");
    }

    /** Adds the candidates and a cache buster to the base request text. Package-visible for tests. */
    static byte[] build(String raw, Kind kind, List<String> names, List<String> values, String buster) {
        String text = raw.replace("\r\n", "\n");
        int split = text.indexOf("\n\n");
        String head = split < 0 ? text : text.substring(0, split), body = split < 0 ? "" : text.substring(split + 2);
        while (head.endsWith("\n")) head = head.substring(0, head.length() - 1);
        List<String> lines = new ArrayList<>(Arrays.asList(head.split("\n")));
        String[] start = lines.get(0).split(" ", 3);
        if (start.length != 3) throw new IllegalArgumentException("Base request needs a request line");
        StringBuilder target = new StringBuilder(start[1]);
        int fragment = target.indexOf("#");
        if (fragment >= 0) target.setLength(fragment);
        StringBuilder query = new StringBuilder("cb").append(buster.substring(0, 4)).append('=').append(buster);
        if (kind == Kind.QUERY) for (int i = 0; i < names.size(); i++) query.append('&').append(names.get(i)).append('=').append(values.get(i));
        target.append(target.indexOf("?") >= 0 ? '&' : '?').append(query);
        lines.set(0, start[0] + " " + target + " " + start[2]);
        if (kind == Kind.HEADER) for (int i = 0; i < names.size(); i++) lines.add(names.get(i) + ": " + values.get(i));
        if (kind == Kind.COOKIE && !names.isEmpty()) {
            StringBuilder cookies = new StringBuilder();
            for (int i = 0; i < names.size(); i++) cookies.append(cookies.length() == 0 ? "" : "; ").append(names.get(i)).append('=').append(values.get(i));
            boolean merged = false;
            for (int i = 1; i < lines.size(); i++) if (lines.get(i).regionMatches(true, 0, "cookie:", 0, 7)) { lines.set(i, lines.get(i) + "; " + cookies); merged = true; break; }
            if (!merged) lines.add("Cookie: " + cookies);
        }
        return (String.join("\r\n", lines) + "\r\n\r\n" + body).getBytes(StandardCharsets.ISO_8859_1);
    }

    private static boolean usable(Kind kind, String name) {
        if (name.isEmpty() || name.length() > 64) return false;
        if (kind == Kind.HEADER) return name.matches("[!#$%&'*+.^_`|~0-9a-z-]+") && !FRAMING.contains(name);
        return name.matches("[A-Za-z0-9_.\\-\\[\\]]+");
    }

    private static int count(String text, String needle) { int hits = 0; for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) hits++; return hits; }

    private String token() { String value = Long.toString(random.nextLong() & Long.MAX_VALUE, 36); return (value + "0000000").substring(0, 8); }
}
