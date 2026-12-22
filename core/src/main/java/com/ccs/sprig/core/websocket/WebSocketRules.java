package com.ccs.sprig.core.websocket;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Match-and-replace rules for proxied WebSocket text messages, applied per direction before the
 * interceptor sees a message. Literal or RE2 matching; results that would exceed the frame limit
 * are discarded and the original message is forwarded unchanged.
 */
public final class WebSocketRules {
    public static final int MAX_RULES = 50, MAX_PATTERN = 1000, MAX_REPLACEMENT = 4096;

    public static final class Rule {
        public final boolean enabled, regex, clientToServer, serverToClient;
        public final String match, replacement;
        final Pattern pattern;
        public Rule(boolean enabled, boolean clientToServer, boolean serverToClient, String match, String replacement, boolean regex) {
            if (!clientToServer && !serverToClient) throw new IllegalArgumentException("Choose at least one direction");
            if (match == null || match.isEmpty() || match.length() > MAX_PATTERN) throw new IllegalArgumentException("Match must be 1–" + MAX_PATTERN + " characters");
            String r = replacement == null ? "" : replacement;
            if (r.length() > MAX_REPLACEMENT) throw new IllegalArgumentException("Replacement is limited to " + MAX_REPLACEMENT + " characters");
            Pattern compiled;
            try { compiled = Pattern.compile(regex ? match : Pattern.quote(match)); }
            catch (PatternSyntaxException e) { throw new IllegalArgumentException("Invalid RE2 expression: " + e.getDescription()); }
            this.enabled = enabled; this.clientToServer = clientToServer; this.serverToClient = serverToClient;
            this.match = match; this.replacement = r; this.regex = regex; this.pattern = compiled;
        }
        boolean applies(String direction) {
            return enabled && (direction.equals(WebSocketHub.CLIENT_TO_SERVER) ? clientToServer : serverToClient);
        }
    }

    private final List<Rule> rules;

    public WebSocketRules(List<Rule> rules) {
        if (rules != null && rules.size() > MAX_RULES) throw new IllegalArgumentException("Use at most " + MAX_RULES + " rules");
        this.rules = rules == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(rules));
    }

    public List<Rule> rules() { return rules; }

    /** Rewritten payload, or the same array when no rule changed it. Only text messages are rewritten. */
    byte[] apply(String direction, int opcode, byte[] payload) {
        if (opcode != 1 || rules.isEmpty()) return payload;
        String text = new String(payload, StandardCharsets.UTF_8), original = text;
        for (Rule rule : rules) {
            if (!rule.applies(direction)) continue;
            try { text = rule.regex ? rule.pattern.matcher(text).replaceAll(rule.replacement) : text.replace(rule.match, rule.replacement); }
            catch (RuntimeException badReplacement) { continue; } // for example "$9" without that group: the rule is skipped, the message still flows
            if (text.length() > WebSocketFrames.MAX_MESSAGE_BYTES) return payload;
        }
        if (text.equals(original)) return payload;
        byte[] out = text.getBytes(StandardCharsets.UTF_8);
        return out.length > WebSocketFrames.MAX_MESSAGE_BYTES ? payload : out;
    }
}
