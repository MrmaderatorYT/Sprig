package com.ccs.sprig.core.rules;

import com.ccs.sprig.core.proxy.HttpCodec;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class MatchReplaceRulesTest {
    private static MatchReplaceRule rule(MatchReplaceRule.Target target, boolean regex, String match, String replacement) {
        return new MatchReplaceRule(target, true, regex, match, replacement, "", "");
    }

    private static HttpCodec.Message message(String startLine, String body, String... headers) {
        HttpCodec.Message message = new HttpCodec.Message();
        message.startLine = startLine;
        for (int i = 0; i < headers.length; i += 2) message.headers.add(new String[]{headers[i], headers[i + 1]});
        message.body = body.getBytes(StandardCharsets.UTF_8);
        return message;
    }

    private static byte[] gzip(String text) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) { gzip.write(text.getBytes(StandardCharsets.UTF_8)); }
        return out.toByteArray();
    }

    @Test public void rulesRunInOrderAndOnlyOnTheirOwnDirection() {
        MatchReplaceRules rules = new MatchReplaceRules(Arrays.asList(
                rule(MatchReplaceRule.Target.REQUEST_BODY, false, "alpha", "beta"),
                rule(MatchReplaceRule.Target.REQUEST_BODY, false, "beta", "gamma"),
                rule(MatchReplaceRule.Target.RESPONSE_BODY, false, "gamma", "never")));
        HttpCodec.Message request = message("POST / HTTP/1.1", "alpha alpha");
        assertTrue(rules.applyRequest(request, "example.test"));
        assertEquals("gamma gamma", new String(request.body, StandardCharsets.UTF_8));
        assertEquals(1, rules.hits(0)); assertEquals(1, rules.hits(1)); assertEquals(0, rules.hits(2));
    }

    @Test public void headerRulesReplaceRemoveAndAddWholeLines() {
        MatchReplaceRules rules = new MatchReplaceRules(Arrays.asList(
                rule(MatchReplaceRule.Target.REQUEST_HEADER, true, "^user-agent: .*$", "User-Agent: sprig-test"),
                rule(MatchReplaceRule.Target.REQUEST_HEADER, true, "^X-Remove:.*$", ""),
                rule(MatchReplaceRule.Target.REQUEST_HEADER, false, "", "X-Added: yes")));
        HttpCodec.Message request = message("GET / HTTP/1.1", "", "Host", "example.test", "User-Agent", "Mozilla/5.0", "X-Remove", "1");
        assertTrue(rules.applyRequest(request, "example.test"));
        assertEquals("sprig-test", request.header("User-Agent"));
        assertNull(request.header("X-Remove"));
        assertEquals("yes", request.header("X-Added"));
        assertEquals("example.test", request.header("Host"));
    }

    @Test public void headerReplacementThatWouldBreakFramingIsRejectedAndCounted() {
        MatchReplaceRules rules = new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.RESPONSE_HEADER, true, "^(Server): (.*)$", "$2")));
        HttpCodec.Message response = message("HTTP/1.1 200 OK", "", "Server", "no colon here");
        assertFalse(rules.applyResponse(response, "example.test"));
        assertEquals("no colon here", response.header("Server"));
        assertEquals(0, rules.hits(0)); assertEquals(1, rules.skipped(0));
    }

    @Test public void lineBreaksAndInvalidRulesAreRefusedAtCreation() {
        String[][] invalid = {
                {"REQUEST_HEADER", "false", "X", "a\r\nInjected: 1"},
                {"REQUEST_HEADER", "false", "X\nY", "a"},
                {"REQUEST_HEADER", "false", "", "not a header"},
                {"REQUEST_BODY", "false", "", "x"},
                {"REQUEST_BODY", "true", "(", "x"},
                {"REQUEST_BODY", "true", "(a)", "$2"},
                {"REQUEST_BODY", "true", "a", "cost: $"},
                {"REQUEST_BODY", "true", "a", "${missing}"},
                {"REQUEST_BODY", "true", "a", "tail\\"}};
        for (String[] value : invalid) {
            try {
                new MatchReplaceRule(MatchReplaceRule.Target.valueOf(value[0]), true, Boolean.parseBoolean(value[1]), value[2], value[3], "", "");
                fail(Arrays.toString(value));
            } catch (IllegalArgumentException expected) { }
        }
        char[] longMatch = new char[MatchReplaceRule.MAX_MATCH + 1]; Arrays.fill(longMatch, 'a');
        try { rule(MatchReplaceRule.Target.REQUEST_BODY, false, new String(longMatch), ""); fail(); } catch (IllegalArgumentException expected) { }
        try { new MatchReplaceRule(MatchReplaceRule.Target.REQUEST_BODY, true, false, "a", "b", "bad host/", ""); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void regexGroupsAndLiteralDollarsBehaveAsWritten() {
        MatchReplaceRules regex = new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.RESPONSE_BODY, true, "\"role\":\"(\\w+)\"", "\"role\":\"admin\",\"was\":\"$1\"")));
        HttpCodec.Message response = message("HTTP/1.1 200 OK", "{\"role\":\"user\"}");
        assertTrue(regex.applyResponse(response, "h"));
        assertEquals("{\"role\":\"admin\",\"was\":\"user\"}", new String(response.body, StandardCharsets.UTF_8));
        MatchReplaceRules literal = new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.RESPONSE_BODY, false, "a.b", "$1\\x")));
        HttpCodec.Message plain = message("HTTP/1.1 200 OK", "a.b axb");
        assertTrue(literal.applyResponse(plain, "h"));
        assertEquals("$1\\x axb", new String(plain.body, StandardCharsets.UTF_8));
    }

    @Test public void unicodeTextMatchesUtf8BodiesAndBinaryBytesSurvive() {
        MatchReplaceRules rules = new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.RESPONSE_BODY, false, "привіт", "вітаю")));
        byte[] prefix = {(byte) 0xff, (byte) 0xfe, 0, (byte) 0x80};
        byte[] text = "привіт, світ".getBytes(StandardCharsets.UTF_8);
        HttpCodec.Message response = message("HTTP/1.1 200 OK", "");
        response.body = new byte[prefix.length + text.length];
        System.arraycopy(prefix, 0, response.body, 0, prefix.length);
        System.arraycopy(text, 0, response.body, prefix.length, text.length);
        assertTrue(rules.applyResponse(response, "h"));
        assertArrayEquals(prefix, Arrays.copyOf(response.body, prefix.length));
        assertEquals("вітаю, світ", new String(response.body, prefix.length, response.body.length - prefix.length, StandardCharsets.UTF_8));
    }

    @Test public void compressedBodyIsRewrittenAsIdentityOnlyWhenItChanges() throws Exception {
        MatchReplaceRules rules = new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.RESPONSE_BODY, false, "secure=false", "secure=true")));
        HttpCodec.Message changed = message("HTTP/1.1 200 OK", "", "Content-Encoding", "gzip");
        changed.body = gzip("flag secure=false end");
        assertTrue(rules.applyResponse(changed, "h"));
        assertNull(changed.header("Content-Encoding"));
        assertEquals("flag secure=true end", new String(changed.body, StandardCharsets.UTF_8));

        HttpCodec.Message untouched = message("HTTP/1.1 200 OK", "", "Content-Encoding", "gzip");
        byte[] wire = gzip("nothing to see"); untouched.body = wire;
        assertFalse(rules.applyResponse(untouched, "h"));
        assertSame(wire, untouched.body); assertEquals("gzip", untouched.header("Content-Encoding"));
    }

    @Test public void undecodableOversizedAndUnsupportedBodiesAreSkippedUnchanged() throws Exception {
        MatchReplaceRules rules = new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.RESPONSE_BODY, false, "a", "b")));
        HttpCodec.Message corrupt = message("HTTP/1.1 200 OK", "aaaa", "Content-Encoding", "gzip");
        byte[] corruptWire = corrupt.body;
        assertFalse(rules.applyResponse(corrupt, "h")); assertSame(corruptWire, corrupt.body);
        HttpCodec.Message zstd = message("HTTP/1.1 200 OK", "aaaa", "Content-Encoding", "zstd");
        assertFalse(rules.applyResponse(zstd, "h")); assertEquals("aaaa", new String(zstd.body, StandardCharsets.UTF_8));
        HttpCodec.Message large = message("HTTP/1.1 200 OK", "");
        large.body = new byte[MatchReplaceRules.MAX_BODY + 1]; Arrays.fill(large.body, (byte) 'a');
        byte[] largeWire = large.body;
        assertFalse(rules.applyResponse(large, "h")); assertSame(largeWire, large.body);
        HttpCodec.Message bomb = message("HTTP/1.1 200 OK", "", "Content-Encoding", "gzip");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) { gzip.write(new byte[3 * 1024 * 1024]); }
        bomb.body = out.toByteArray(); byte[] bombWire = bomb.body;
        assertFalse(rules.applyResponse(bomb, "h")); assertSame(bombWire, bomb.body);
        assertEquals("gzip", bomb.header("Content-Encoding"));
        assertEquals(4, rules.skipped(0)); assertEquals(0, rules.hits(0));
    }

    @Test public void hostScopeDisabledRulesAndLimitsAreHonoured() {
        MatchReplaceRule scoped = new MatchReplaceRule(MatchReplaceRule.Target.REQUEST_BODY, true, false, "a", "b", "*.Example.test", "note");
        MatchReplaceRule disabled = new MatchReplaceRule(MatchReplaceRule.Target.REQUEST_BODY, false, false, "a", "c", "", "");
        MatchReplaceRules rules = new MatchReplaceRules(Arrays.asList(scoped, disabled));
        HttpCodec.Message other = message("POST / HTTP/1.1", "a");
        assertFalse(rules.applyRequest(other, "other.test"));
        assertFalse(rules.applyRequest(other, "notexample.test"));
        HttpCodec.Message sub = message("POST / HTTP/1.1", "a");
        assertTrue(rules.applyRequest(sub, "api.example.test"));
        assertEquals("b", new String(sub.body, StandardCharsets.UTF_8));
        assertFalse(new MatchReplaceRules(Collections.singletonList(disabled)).isActive());
        assertFalse(MatchReplaceRules.EMPTY.isActive());
        List<MatchReplaceRule> many = new ArrayList<>();
        for (int i = 0; i <= MatchReplaceRules.MAX_RULES; i++) many.add(scoped);
        try { new MatchReplaceRules(many); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void previewMirrorsLiveSemanticsWithoutTouchingMessages() {
        assertEquals("Accept: */*\nX-Added: yes\n", rule(MatchReplaceRule.Target.REQUEST_HEADER, false, "", "X-Added: yes").preview("Accept: */*"));
        assertEquals("Cookie: redacted\nAccept: */*\n", rule(MatchReplaceRule.Target.REQUEST_HEADER, true, "^cookie: .*", "Cookie: redacted").preview("Cookie: a=b\r\nAccept: */*\r\n"));
        assertEquals("ціна 20", rule(MatchReplaceRule.Target.RESPONSE_BODY, true, "ціна \\d+", "ціна 20").preview("ціна 10"));
    }
}
