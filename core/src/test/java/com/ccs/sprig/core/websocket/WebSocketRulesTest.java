package com.ccs.sprig.core.websocket;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebSocketRulesTest {
    @Test public void rulesRewriteTextPerDirectionOnly() {
        WebSocketRules rules = new WebSocketRules(Arrays.asList(
                new WebSocketRules.Rule(true, true, false, "\"role\":\"user\"", "\"role\":\"admin\"", false),
                new WebSocketRules.Rule(true, false, true, "token=([a-z]+)", "token=[$1]", true),
                new WebSocketRules.Rule(false, true, true, "never", "applied", false),
                new WebSocketRules.Rule(true, true, true, "x", "$9", true)));
        assertEquals("{\"role\":\"admin\"}", text(rules.apply(WebSocketHub.CLIENT_TO_SERVER, 1, bytes("{\"role\":\"user\"}"))));
        assertEquals("{\"role\":\"user\"}", text(rules.apply(WebSocketHub.SERVER_TO_CLIENT, 1, bytes("{\"role\":\"user\"}"))));
        assertEquals("token=[abc] x", text(rules.apply(WebSocketHub.SERVER_TO_CLIENT, 1, bytes("token=abc x"))));
        assertEquals("never", text(rules.apply(WebSocketHub.CLIENT_TO_SERVER, 1, bytes("never"))));
        byte[] binary = {1, 2, 3, 'x'};
        assertSame("Binary messages are never rewritten", binary, rules.apply(WebSocketHub.CLIENT_TO_SERVER, 2, binary));
        byte[] unchanged = bytes("nothing here");
        assertSame(unchanged, rules.apply(WebSocketHub.CLIENT_TO_SERVER, 1, unchanged));
    }

    @Test public void invalidRulesAreRejected() {
        try { new WebSocketRules.Rule(true, false, false, "a", "b", false); fail(); } catch (IllegalArgumentException expected) { }
        try { new WebSocketRules.Rule(true, true, false, "", "b", false); fail(); } catch (IllegalArgumentException expected) { }
        try { new WebSocketRules.Rule(true, true, false, "(", "b", true); fail(); } catch (IllegalArgumentException expected) { }
        try { new WebSocketRules(Collections.nCopies(WebSocketRules.MAX_RULES + 1, new WebSocketRules.Rule(true, true, false, "a", "b", false))); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void interceptionFilterHoldsOnlyMatchingMessages() {
        WebSocketInterceptor interceptor = new WebSocketInterceptor();
        interceptor.setFilter(WebSocketHub.CLIENT_TO_SERVER, "\"type\":\"(buy|sell)\"");
        assertTrue(interceptor.matchesFilter(WebSocketHub.CLIENT_TO_SERVER, 1, bytes("{\"type\":\"buy\"}")));
        assertFalse(interceptor.matchesFilter(WebSocketHub.CLIENT_TO_SERVER, 1, bytes("{\"type\":\"ping\"}")));
        assertFalse(interceptor.matchesFilter(WebSocketHub.SERVER_TO_CLIENT, 1, bytes("{\"type\":\"buy\"}")));
        interceptor.setFilter(null, "");
        assertTrue(interceptor.matchesFilter(WebSocketHub.SERVER_TO_CLIENT, 2, new byte[]{0}));
        try { interceptor.setFilter("SIDEWAYS", ""); fail(); } catch (IllegalArgumentException expected) { }
        try { interceptor.setFilter(null, "("); fail(); } catch (IllegalArgumentException expected) { }
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static String text(byte[] b) { return new String(b, StandardCharsets.UTF_8); }
}
