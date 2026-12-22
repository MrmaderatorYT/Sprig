package com.ccs.sprig.core.scanner;

import com.ccs.sprig.core.model.Exchange;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Correlates out-of-band payloads with interactions on the user's own Collaborator session. Every payload
 * carries a fresh 12-hex marker label; an interaction is attributed only when it contains that marker.
 */
final class OobTracker {
    static final int MAX_MARKERS = 5000;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern MARKER = Pattern.compile("(?i)(?<![0-9a-f])([0-9a-f]{12})(?![0-9a-f])");
    private final OobChannel channel;
    private final String host;
    private final ConcurrentHashMap<String, Sent> sent = new ConcurrentHashMap<>();
    private final Map<String, List<OobChannel.Event>> seen = new LinkedHashMap<>();
    private final List<String> errors = new ArrayList<>();

    static final class Sent {
        final String family, checkId, title, severity, detail, point, payload;
        final ScanRequest request;
        volatile long baselineId, probeId;
        Sent(String family, String checkId, String title, String severity, String detail, ScanRequest request, String point, String payload) {
            this.family = family; this.checkId = checkId; this.title = title; this.severity = severity; this.detail = detail;
            this.request = request; this.point = point; this.payload = payload;
        }
    }

    OobTracker(OobChannel channel) throws IOException {
        this.channel = channel;
        String value = channel.payloadHost();
        if (value == null || !value.matches("(?i)[a-z0-9.-]{3,200}") || value.startsWith(".") || value.endsWith(".")) throw new IOException("Collaborator session host is invalid");
        host = value.toLowerCase(Locale.ROOT);
    }

    String marker() {
        byte[] bytes = new byte[6];
        RANDOM.nextBytes(bytes);
        StringBuilder out = new StringBuilder(12);
        for (byte b : bytes) out.append(Character.forDigit((b >>> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return out.toString();
    }

    String host(String marker) { return marker + "." + host; }

    /** Returns false when the per-scan marker budget is exhausted; the payload must not be sent then. */
    boolean register(String marker, Sent value) {
        if (sent.size() >= MAX_MARKERS) return false;
        sent.put(marker, value);
        return true;
    }

    void sentWith(String marker, Exchange baseline, Exchange probe) {
        Sent value = sent.get(marker);
        if (value == null) return;
        if (baseline != null) value.baselineId = baseline.id;
        if (probe != null) value.probeId = probe.id;
    }

    int markers() { return sent.size(); }
    List<String> errors() { synchronized (errors) { return new ArrayList<>(errors); } }

    /** Polls for up to {@code waitMillis}; returns one finding per marker that produced interactions. */
    List<Finding> collect(long waitMillis, BooleanSupplier cancelled) {
        long deadline = System.currentTimeMillis() + Math.max(0, waitMillis);
        int failures = 0;
        do {
            try { absorb(channel.poll()); failures = 0; }
            catch (IOException | RuntimeException error) {
                synchronized (errors) { if (errors.size() < 20) errors.add("Collaborator poll failed: " + ScanSupport.trim(String.valueOf(error.getMessage()), 200)); }
                if (++failures >= 3) break;
            }
            if (System.currentTimeMillis() >= deadline || cancelled.getAsBoolean()) break;
            try { Thread.sleep(Math.min(3000, Math.max(0, deadline - System.currentTimeMillis()))); }
            catch (InterruptedException stop) { Thread.currentThread().interrupt(); break; }
        } while (!cancelled.getAsBoolean());
        return findings();
    }

    /** Package-visible for tests: attributes events to markers without contacting the channel. */
    void absorb(List<OobChannel.Event> events) {
        if (events == null) return;
        for (OobChannel.Event event : events) {
            Matcher m = MARKER.matcher(event.summary + "\n" + event.details);
            java.util.Set<String> markers = new java.util.LinkedHashSet<>();
            while (m.find() && markers.size() < 16) markers.add(m.group(1).toLowerCase(Locale.ROOT));
            for (String marker : markers) {
                if (!sent.containsKey(marker)) continue;
                synchronized (seen) {
                    List<OobChannel.Event> list = seen.computeIfAbsent(marker, k -> new ArrayList<>());
                    if (list.size() < 8) list.add(event);
                }
            }
        }
    }

    List<Finding> findings() {
        List<Finding> out = new ArrayList<>();
        synchronized (seen) {
            for (Map.Entry<String, List<OobChannel.Event>> entry : seen.entrySet()) {
                Sent value = sent.get(entry.getKey());
                if (value == null) continue;
                boolean http = false;
                StringBuilder evidence = new StringBuilder("Marker ").append(entry.getKey()).append("; payload: ").append(ScanSupport.trim(value.payload, 300));
                for (OobChannel.Event event : entry.getValue()) {
                    http |= event.protocol.toUpperCase(Locale.ROOT).startsWith("HTTP");
                    evidence.append("\n").append(event.protocol).append(" from ").append(event.remoteAddress).append(" at ").append(event.timeMillis).append(": ").append(ScanSupport.trim(event.summary, 300));
                }
                String severity = value.severity, title = value.title, check = value.checkId;
                if (value.family.equals("url") || value.family.startsWith("header")) {
                    title = http ? "External service interaction (HTTP)" : "External service interaction (DNS)";
                    severity = http ? "High" : "Medium";
                    check = http ? "oob-http-interaction" : "oob-dns-interaction";
                }
                String detail = value.detail + " The interaction carried a marker generated for this single payload. DNS lookups often arrive through the target's resolver, so the remote address may not be the application host.";
                out.add(new Finding(0, check, severity, "Certain", title, detail, value.request.uri.toString(), ScanSupport.trim(value.point, 160),
                        ScanSupport.trim(evidence.toString(), 2000), value.baselineId, value.probeId));
            }
        }
        return out;
    }
}
