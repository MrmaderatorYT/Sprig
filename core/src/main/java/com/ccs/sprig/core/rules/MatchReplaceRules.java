package com.ccs.sprig.core.rules;

import com.ccs.sprig.core.codec.ContentDecoder;
import com.ccs.sprig.core.proxy.HttpCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Ordered, immutable rule set applied to captured in-scope proxy traffic. Rules only rewrite header
 * lines and bodies of an already routed message: the connection target, TLS server name and
 * certificate verification are decided before this class runs and are never derived from its output.
 */
public final class MatchReplaceRules {
    public static final int MAX_RULES = 32;
    /** Bodies above this size (wire or decoded) are forwarded unmodified and counted as skipped. */
    public static final int MAX_BODY = 1024 * 1024;
    public static final MatchReplaceRules EMPTY = new MatchReplaceRules(Collections.emptyList());

    private final List<MatchReplaceRule> rules;
    private final AtomicLongArray hits, skipped;
    private final boolean anyEnabled;

    public MatchReplaceRules(List<MatchReplaceRule> ordered) {
        if (ordered == null) throw new IllegalArgumentException("Rules are required");
        if (ordered.size() > MAX_RULES) throw new IllegalArgumentException("At most " + MAX_RULES + " match/replace rules are supported");
        List<MatchReplaceRule> copy = new ArrayList<>(ordered.size());
        boolean enabled = false;
        for (MatchReplaceRule rule : ordered) {
            if (rule == null) throw new IllegalArgumentException("Null rule");
            copy.add(rule); enabled |= rule.enabled;
        }
        rules = Collections.unmodifiableList(copy);
        hits = new AtomicLongArray(copy.size()); skipped = new AtomicLongArray(copy.size());
        anyEnabled = enabled;
    }

    public List<MatchReplaceRule> rules() { return rules; }
    public boolean isActive() { return anyEnabled; }
    /** Messages changed by the rule at {@code index} since this set was installed. */
    public long hits(int index) { return hits.get(index); }
    /** Messages the rule could not safely process (oversized, undecodable or invalid result). */
    public long skipped(int index) { return skipped.get(index); }

    /** @return true when any header or the body changed. Callers must re-normalize message framing. */
    public boolean applyRequest(HttpCodec.Message request, String host) { return apply(request, host, true); }
    public boolean applyResponse(HttpCodec.Message response, String host) { return apply(response, host, false); }

    private boolean apply(HttpCodec.Message message, String host, boolean request) {
        if (!anyEnabled) return false;
        boolean changed = false;
        for (int index = 0; index < rules.size(); index++) {
            MatchReplaceRule rule = rules.get(index);
            if (!rule.enabled || rule.isRequest() != request || !rule.appliesToHost(host)) continue;
            int outcome;
            // Construction validates patterns and group references; a runtime failure still must not break the exchange.
            try { outcome = rule.isHeader() ? applyHeaders(rule, message) : applyBody(rule, message); }
            catch (RuntimeException failure) { outcome = -1; }
            if (outcome > 0) { hits.incrementAndGet(index); changed = true; }
            else if (outcome < 0) skipped.incrementAndGet(index);
        }
        return changed;
    }

    /** @return 1 changed, 0 untouched, -1 a replacement produced an invalid header line and was not applied. */
    private static int applyHeaders(MatchReplaceRule rule, HttpCodec.Message message) {
        if (rule.addsHeader()) {
            int colon = rule.replacement.indexOf(':');
            if (message.headers.size() >= 256) return -1;
            message.headers.add(new String[]{rule.replacement.substring(0, colon), rule.replacement.substring(colon + 1).trim()});
            return 1;
        }
        boolean changed = false, rejected = false;
        for (int i = 0; i < message.headers.size(); i++) {
            String[] header = message.headers.get(i);
            String line = header[0] + ": " + header[1];
            String replaced = rule.replaceIn(line);
            if (replaced == line || replaced.equals(line)) continue;
            if (replaced.trim().isEmpty()) { message.headers.remove(i--); changed = true; continue; }
            if (replaced.length() > HttpCodec.MAX_HEADERS / 4 || !MatchReplaceRule.validHeaderLine(replaced)) { rejected = true; continue; }
            int colon = replaced.indexOf(':');
            message.headers.set(i, new String[]{replaced.substring(0, colon), replaced.substring(colon + 1).trim()});
            changed = true;
        }
        return changed ? 1 : rejected ? -1 : 0;
    }

    /** @return 1 changed, 0 untouched, -1 the body could not be inspected or the result was too large. */
    private static int applyBody(MatchReplaceRule rule, HttpCodec.Message message) {
        byte[] wire = message.body;
        if (wire == null || wire.length == 0) return 0;
        if (wire.length > MAX_BODY) return -1;
        String encoding = "";
        for (String[] header : message.headers) if (header[0].equalsIgnoreCase("Content-Encoding"))
            encoding = encoding.isEmpty() ? header[1] : encoding + "," + header[1];
        byte[] plain = wire;
        boolean decoded = false;
        if (!encoding.trim().isEmpty()) {
            ContentDecoder.Result view = ContentDecoder.decode(encoding, wire, MAX_BODY);
            if (view.decoded) { if (!view.complete) return -1; plain = view.body; decoded = true; }
            else if (!view.encoding.isEmpty()) return -1;
        }
        String text = new String(plain, StandardCharsets.ISO_8859_1);
        String replaced = rule.replaceIn(text);
        if (replaced == text || replaced.equals(text)) return 0;
        if (replaced.length() > HttpCodec.MAX_BODY) return -1;
        message.body = replaced.getBytes(StandardCharsets.ISO_8859_1);
        // A rewritten body is forwarded as identity; the stale coding header must not describe it.
        if (decoded) message.remove("Content-Encoding");
        return 1;
    }
}
