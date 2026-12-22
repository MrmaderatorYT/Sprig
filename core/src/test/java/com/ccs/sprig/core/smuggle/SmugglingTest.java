package com.ccs.sprig.core.smuggle;

import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.raw.Http2Burst;
import com.ccs.sprig.core.raw.RawRequests;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class SmugglingTest {
    private static final String PREFIX = "GET /admin HTTP/1.1\nX-Ignore: X";

    private static String body(String request) { return request.substring(request.indexOf("\r\n\r\n") + 4); }
    private static int declared(String request) {
        for (String line : request.split("\r\n")) if (line.toLowerCase().startsWith("content-length:")) return Integer.parseInt(line.substring(15).trim());
        return -1;
    }

    @Test public void clTeLengthCoversTheWholeBodyWhileChunkedParsingStopsBeforeTheSmuggledText() {
        String request = Smuggling.build(Smuggling.Technique.CL_TE, "target.test", "/", PREFIX, null);
        String body = body(request);
        assertEquals(body.length(), declared(request));
        assertTrue(body.startsWith("0\r\n\r\n"));
        assertEquals("GET /admin HTTP/1.1\r\nX-Ignore: X", body.substring(5));
        assertTrue(request.contains("\r\nTransfer-Encoding: chunked\r\n"));
    }

    @Test public void teClLengthCoversOnlyTheChunkSizeLineAndTheChunkSizeMatchesTheSmuggledBytes() {
        String request = Smuggling.build(Smuggling.Technique.TE_CL, "target.test", "/post", PREFIX, Smuggling.TE_VARIANTS.get(1));
        String body = body(request);
        String sizeLine = body.substring(0, body.indexOf("\r\n"));
        assertEquals(sizeLine.length() + 2, declared(request));
        int size = Integer.parseInt(sizeLine, 16);
        String chunk = body.substring(sizeLine.length() + 2, sizeLine.length() + 2 + size);
        assertEquals("GET /admin HTTP/1.1\r\nX-Ignore: X", chunk);
        assertEquals("\r\n0\r\n\r\n", body.substring(sizeLine.length() + 2 + size));
        assertTrue(request.contains("\r\nTransfer-Encoding: chunked\r\nTransfer-encoding: x\r\n"));
    }

    @Test public void clZeroCarriesAFollowUpRequestAndHttp2VariantsParseIntoRawHeaderLists() throws Exception {
        String clZero = Smuggling.build(Smuggling.Technique.CL_0, "target.test", "/resources/x.js", PREFIX + "\n\n", null);
        assertTrue(clZero.endsWith("GET / HTTP/1.1\r\nHost: target.test\r\n\r\n"));
        assertEquals("GET /admin HTTP/1.1\r\nX-Ignore: X\r\n\r\n".length(), declared(clZero));
        Http2Burst.Request h2cl = RawRequests.http2(Smuggling.build(Smuggling.Technique.H2_CL, "target.test", "/", PREFIX, null).getBytes(StandardCharsets.ISO_8859_1), "https", "ignored");
        assertEquals("0", value(h2cl.headers, "content-length"));
        assertEquals("target.test", value(h2cl.headers, ":authority"));
        assertEquals("GET /admin HTTP/1.1\r\nX-Ignore: X", new String(h2cl.body, StandardCharsets.ISO_8859_1));
        Http2Burst.Request h2te = RawRequests.http2(Smuggling.build(Smuggling.Technique.H2_TE, "target.test", "/", PREFIX, null).getBytes(StandardCharsets.ISO_8859_1), "https", "ignored");
        assertEquals("chunked", value(h2te.headers, "transfer-encoding"));
        assertTrue(new String(h2te.body, StandardCharsets.ISO_8859_1).startsWith("0\r\n\r\nGET /admin"));
        assertEquals("HTTP/2", Smuggling.Technique.H2_TE.protocol);
    }

    @Test public void builderRejectsInputThatWouldBreakTheCarrierRequest() {
        for (String[] bad : new String[][]{{"", "/", "x"}, {"a\r\nb", "/", "x"}, {"h", "no-slash", "x"}, {"h", "/a b", "x"}, {"h", "/", ""}}) {
            try { Smuggling.build(Smuggling.Technique.CL_TE, bad[0], bad[1], bad[2], null); fail(String.join("|", bad)); } catch (IllegalArgumentException expected) { }
        }
    }

    private static Exchange answer(long millis, String error) { Exchange exchange = new Exchange(); exchange.status = error.isEmpty() ? 200 : 0; exchange.durationMillis = millis; exchange.error = error; return exchange; }

    /** Simulated origin: which probe shape waits is decided by the pair of servers being modelled. */
    private static SmuggleProbe.Result run(boolean clTeWaits, boolean teClWaits, List<String> sent) throws Exception {
        return SmuggleProbe.run((url, raw, timeout) -> {
            String text = new String(raw, StandardCharsets.ISO_8859_1);
            sent.add(text);
            boolean clTe = text.endsWith("1\r\nZ\r\nQ"), teCl = text.endsWith("0\r\n\r\nX");
            return (clTe && clTeWaits) || (teCl && teClWaits) ? answer(timeout, "No complete response within 10 s") : answer(40, "");
        }, "http://target.test/", "target.test", "/", null);
    }

    @Test public void probeReportsARepeatedClTeDelayAndThenNeverSendsTheTeClRequest() throws Exception {
        List<String> sent = new ArrayList<>();
        SmuggleProbe.Result result = run(true, true, sent);
        assertEquals(SmuggleProbe.Verdict.CL_TE_DELAY, result.verdict);
        assertEquals(4, result.requests);
        for (String request : sent) assertFalse("a CL.TE back end must not receive the stray-byte request", request.endsWith("0\r\n\r\nX"));
    }

    @Test public void probeReportsTeClDelayOnlyAfterClTeAnsweredAndNoIndicatorWhenBothAnswer() throws Exception {
        List<String> sent = new ArrayList<>();
        SmuggleProbe.Result teCl = run(false, true, sent);
        assertEquals(SmuggleProbe.Verdict.TE_CL_DELAY, teCl.verdict);
        assertEquals(5, teCl.requests);
        SmuggleProbe.Result none = run(false, false, new ArrayList<>());
        assertEquals(SmuggleProbe.Verdict.NO_INDICATOR, none.verdict);
        assertEquals(4, none.requests);
    }

    @Test public void slowOrFailingBaselineAndFastRejectionsAreNotReportedAsDelays() throws Exception {
        SmuggleProbe.Result slow = SmuggleProbe.run((url, raw, timeout) -> answer(6000, ""), "http://t/", "t", "/", null);
        assertEquals(SmuggleProbe.Verdict.INCONCLUSIVE, slow.verdict);
        assertEquals(2, slow.requests);
        SmuggleProbe.Result dead = SmuggleProbe.run((url, raw, timeout) -> answer(10, "Connection reset"), "http://t/", "t", "/", null);
        assertEquals(SmuggleProbe.Verdict.INCONCLUSIVE, dead.verdict);
        assertEquals(1, dead.requests);
        // A front end that rejects the malformed probes quickly (error text, short duration) is no indicator.
        SmuggleProbe.Result rejected = SmuggleProbe.run((url, raw, timeout) -> new String(raw, StandardCharsets.ISO_8859_1).contains("Transfer-Encoding") ? answer(30, "Connection closed") : answer(30, ""), "http://t/", "t", "/", null);
        assertEquals(SmuggleProbe.Verdict.NO_INDICATOR, rejected.verdict);
    }

    @Test public void payloadExpansionReplacesOnlyTheMarkedRegionAndIsBounded() {
        List<String> requests = RawRequests.expand("POST /login HTTP/1.1\r\n\r\nuser=carlos&password=§x§&z=§", java.util.Arrays.asList("123456", "p&w"));
        assertEquals("POST /login HTTP/1.1\r\n\r\nuser=carlos&password=123456&z=§", requests.get(0));
        assertEquals("POST /login HTTP/1.1\r\n\r\nuser=carlos&password=p&w&z=§", requests.get(1));
        try { RawRequests.expand("no marker", java.util.Arrays.asList("a")); fail(); } catch (IllegalArgumentException expected) { }
        try { RawRequests.expand("§§", java.util.Collections.nCopies(Http2Burst.MAX_REQUESTS + 1, "a")); fail(); } catch (IllegalArgumentException expected) { }
    }

    private static String value(List<String[]> headers, String name) { for (String[] header : headers) if (header[0].equals(name)) return header[1]; return null; }
}
