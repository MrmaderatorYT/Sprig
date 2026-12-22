package com.ccs.sprig.core.miner;

import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.proxy.HttpCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class ParamMinerTest {
    private static final String BASE = "GET /home?lang=en HTTP/1.1\r\nHost: target.test\r\nCookie: session=abc\r\n\r\n";

    /** Tiny simulated application; every request is first checked against the strict editor parser the real transport uses. */
    private static ParamMiner.Transport application(List<String> seen, boolean noisy) {
        AtomicInteger counter = new AtomicInteger();
        return (url, raw, protocol) -> {
            HttpCodec.Message request = HttpCodec.parseEditedRequest(raw);
            seen.add(new String(raw, StandardCharsets.ISO_8859_1));
            Exchange exchange = new Exchange();
            exchange.status = 200;
            String target = request.startLine.split(" ")[1];
            StringBuilder body = new StringBuilder("<html><a href=\"" + target.replaceAll("[&?]debug=[^&]*", "").replaceAll("[&?]utm_source=[^&]*", "") + "\">home</a>");
            String forwarded = request.header("X-Forwarded-Host");
            if (forwarded != null) body.append("<script src=\"//").append(forwarded).append("/tracking.js\"></script>");
            if (request.header("X-Original-URL") != null) exchange.status = 404;
            if (target.contains("debug=")) body.append("<!-- debug build 1.2.3 with extra diagnostics -->");
            String cookie = request.header("Cookie");
            if (cookie != null && cookie.contains("; admin=")) { exchange.status = 302; exchange.responseHeaders = "HTTP/1.1 302 Found\r\nLocation: /admin\r\n\r\n"; }
            if (noisy) body.append("<!-- ").append("x".repeat(counter.incrementAndGet() % 7)).append(" -->");
            exchange.responseBody = body.toString().getBytes(StandardCharsets.ISO_8859_1);
            return exchange;
        };
    }

    private static Set<String> names(ParamMiner.Report report) { Set<String> names = new HashSet<>(); for (ParamMiner.Finding finding : report.findings) names.add(finding.name); return names; }

    @Test public void findsAnEchoedHeaderAndAStatusChangingHeaderAmongManyAndKeepsEveryRequestCacheBusted() throws Exception {
        List<String> seen = new ArrayList<>();
        ParamMiner.Config config = new ParamMiner.Config("http://target.test/home", BASE, "HTTP/1.1", ParamMiner.Kind.HEADER, MinerWordlists.HEADERS, 200, 20, 0);
        ParamMiner.Report report = new ParamMiner(config, application(seen, false), null).run();
        assertEquals(new HashSet<>(Arrays.asList("x-forwarded-host", "x-original-url")), names(report));
        assertFalse(report.budgetExhausted);
        assertEquals(config.words.size(), report.candidatesTested);
        assertEquals(seen.size(), report.requests);
        assertTrue(report.requests <= 200);
        Set<String> busters = new HashSet<>();
        for (String request : seen) {
            String line = request.substring(0, request.indexOf("\r\n"));
            assertTrue(line, line.matches("GET /home\\?lang=en&cb[0-9a-z]{4}=[0-9a-z]{8} HTTP/1\\.1"));
            busters.add(line);
            assertFalse("framing headers are never candidates", request.toLowerCase().contains("\r\ntransfer-encoding:"));
            assertEquals(1, request.split("\r\nHost:", -1).length - 1);
        }
        assertEquals("each request uses its own cache buster", seen.size(), busters.size());
    }

    @Test public void findsALengthChangingQueryParameterButNotOneThatOnlyEchoesIntoALinkTheBaselineAlreadyHas() throws Exception {
        List<String> seen = new ArrayList<>();
        ParamMiner.Config config = new ParamMiner.Config("http://target.test/home", BASE, "HTTP/1.1", ParamMiner.Kind.QUERY, MinerWordlists.PARAMETERS, 300, 25, 0);
        ParamMiner.Report report = new ParamMiner(config, application(seen, false), null).run();
        assertTrue(names(report).contains("debug"));
        // Every other query name is echoed inside the self-link, which is reported as an echo, not hidden behaviour.
        for (ParamMiner.Finding finding : report.findings) if (!finding.name.equals("debug")) assertEquals("value echoed in the response", finding.evidence);
    }

    @Test public void findsACookieThatChangesTheRedirectAndMergesIntoTheExistingCookieHeader() throws Exception {
        List<String> seen = new ArrayList<>();
        ParamMiner.Config config = new ParamMiner.Config("http://target.test/home", BASE, "HTTP/1.1", ParamMiner.Kind.COOKIE, Arrays.asList("theme", "admin", "lang", "debug"), 50, 4, 0);
        ParamMiner.Report report = new ParamMiner(config, application(seen, false), null).run();
        assertEquals(new HashSet<>(Arrays.asList("admin")), names(report));
        assertTrue(report.findings.get(0).evidence.startsWith("status 200"));
        for (String request : seen) assertEquals(1, request.split("\r\nCookie:", -1).length - 1);
        assertTrue(seen.get(2).contains("Cookie: session=abc; theme="));
    }

    @Test public void unstableLengthsDisableLengthComparisonInsteadOfProducingFalseFindings() throws Exception {
        ParamMiner.Config config = new ParamMiner.Config("http://target.test/home", BASE, "HTTP/1.1", ParamMiner.Kind.HEADER, Arrays.asList("x-a", "x-b", "x-c", "x-forwarded-host", "x-original-url"), 60, 5, 0);
        ParamMiner.Report report = new ParamMiner(config, application(new ArrayList<>(), true), null).run();
        assertEquals(new HashSet<>(Arrays.asList("x-forwarded-host", "x-original-url")), names(report));
        assertFalse(report.note.isEmpty());
    }

    @Test public void budgetAndCancellationStopTheRunAndInvalidConfigurationIsRejected() throws Exception {
        List<String> seen = new ArrayList<>();
        ParamMiner.Config small = new ParamMiner.Config("http://target.test/home", BASE, "HTTP/1.1", ParamMiner.Kind.HEADER, MinerWordlists.HEADERS, 4, 5, 0);
        ParamMiner.Report limited = new ParamMiner(small, application(seen, false), null).run();
        assertTrue(limited.budgetExhausted);
        assertEquals(4, seen.size());
        assertTrue(limited.candidatesTested < limited.candidatesTotal);

        List<String> cancelledSeen = new ArrayList<>();
        ParamMiner[] holder = new ParamMiner[1];
        ParamMiner.Config config = new ParamMiner.Config("http://target.test/home", BASE, "HTTP/1.1", ParamMiner.Kind.HEADER, MinerWordlists.HEADERS, 200, 5, 0);
        holder[0] = new ParamMiner(config, application(cancelledSeen, false), (sent, budget, done, total) -> { if (done >= 10) holder[0].cancel(); });
        ParamMiner.Report cancelled = holder[0].run();
        assertTrue(cancelled.cancelled);
        assertTrue(cancelledSeen.size() < 20);

        try { new ParamMiner.Config("http://t/", BASE, "HTTP/1.1", ParamMiner.Kind.HEADER, Arrays.asList("host", "content-length", "bad name", ""), 10, 5, 0); fail(); } catch (IllegalArgumentException expected) { }
        try { new ParamMiner.Config("http://t/", BASE, "HTTP/1.1", ParamMiner.Kind.HEADER, Arrays.asList("x-a"), ParamMiner.MAX_BUDGET + 1, 5, 0); fail(); } catch (IllegalArgumentException expected) { }
    }
}
