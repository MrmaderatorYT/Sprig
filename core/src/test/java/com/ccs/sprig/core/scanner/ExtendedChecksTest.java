package com.ccs.sprig.core.scanner;

import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.proxy.HttpCodec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import static org.junit.Assert.*;

/** Local fixtures only: every "server" below is a lambda; nothing leaves the JVM. */
public class ExtendedChecksTest {
    private static final AtomicInteger IDS = new AtomicInteger();

    @Test public void xssBreakoutNeedsUnencodedCharactersTwice() throws Exception {
        ScanReport vulnerable = new ScanEngine((url, raw) -> html(url, "<p>" + value(url, "q") + "</p>")).run(config("https://fixture.test/?q=base", "xss-context"), null);
        Finding f = find(vulnerable, "reflected-xss-breakout");
        assertNotNull(f);
        assertTrue(f.evidence.contains("<"));
        ScanReport encoded = new ScanEngine((url, raw) -> html(url, "<p>" + value(url, "q").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;").replace("`", "&#96;") + "</p>"))
                .run(config("https://fixture.test/?q=base", "xss-context"), null);
        assertNull(find(encoded, "reflected-xss-breakout"));
    }

    @Test public void errorDifferentialRequiresControlWithoutSignature() throws Exception {
        ScanEngine xpath = new ScanEngine((url, raw) -> html(url, value(url, "q").contains("'") ? "javax.xml.xpath.XPathExpressionException: invalid" : "ok"));
        assertNotNull(find(xpath.run(config("https://fixture.test/?q=base", "xpath"), null), "xpath-error-signature"));
        ScanEngine noisy = new ScanEngine((url, raw) -> html(url, value(url, "q").equals("base") ? "ok" : "javax.xml.xpath.XPathExpressionException: invalid"));
        assertNull("A control that also errors must suppress the lead", find(noisy.run(config("https://fixture.test/?q=base", "xpath"), null), "xpath-error-signature"));
    }

    @Test public void intrusiveChecksNeedExplicitOptIn() throws Exception {
        ScanConfig config = config("https://fixture.test/?file=a.txt", "path-traversal");
        try { new ScanEngine((url, raw) -> { fail("Nothing may be sent"); return null; }).run(config, null); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage(), expected.getMessage().toLowerCase().contains("intrusive")); }
        config.allowIntrusiveChecks = true;
        ScanReport report = new ScanEngine((url, raw) -> {
            String file = value(url, "file");
            return html(url, file.contains("../") && file.endsWith("etc/passwd") ? "root:x:0:0:root:/root:/bin/sh" : "not found");
        }).run(config, null);
        Finding f = find(report, "path-traversal-file-read");
        assertNotNull(f);
        assertFalse("File content is not copied into the report", f.evidence.contains("/bin/sh"));
    }

    @Test public void commandInjectionNeedsJoinedMarkerTwice() throws Exception {
        Pattern echo = Pattern.compile("echo spr(?:''|\"\"|\\^)ig([0-9a-f]+)");
        ScanConfig config = config("https://fixture.test/?host=example", "os-command");
        config.allowIntrusiveChecks = true;
        ScanReport shell = new ScanEngine((url, raw) -> {
            Matcher m = echo.matcher(value(url, "host"));
            return html(url, m.find() ? "PING output\nsprig" + m.group(1) : "PING output");
        }).run(config, null);
        assertNotNull(find(shell, "os-command-output"));
        // A plain reflection of the payload contains "spr''ig", never the joined marker.
        ScanReport reflection = new ScanEngine((url, raw) -> html(url, value(url, "host"))).run(config, null);
        assertNull(find(reflection, "os-command-output"));
    }

    @Test public void oobChecksNeedOwnCollaboratorAndCorrelateMarkers() throws Exception {
        ScanConfig config = config("https://fixture.test/?url=https://example.test/a", "oob-interaction");
        try { new ScanEngine((url, raw) -> { fail(); return null; }).run(config, null); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("Collaborator")); }

        Set<String> fetched = ConcurrentHashMap.newKeySet();
        Pattern host = Pattern.compile("([0-9a-f]{12})\\.s1\\.oast\\.test");
        config.oob = new OobChannel() {
            @Override public String payloadHost() { return "s1.oast.test"; }
            @Override public List<Event> poll() {
                List<Event> events = new ArrayList<>();
                for (String marker : fetched) events.add(new Event("HTTP", "198.51.100.7", "GET /sprig/" + marker + " Host: " + marker + ".s1.oast.test", "", 1));
                // An unrelated interaction (another marker, never sent) must be ignored.
                events.add(new Event("DNS", "198.51.100.8", "A 0123456789ab.s1.oast.test", "", 2));
                return events;
            }
        };
        config.oobWaitMillis = 5000;
        ScanReport report = new ScanEngine((url, raw) -> {
            Matcher m = host.matcher(value(url, "url"));
            if (m.find()) fetched.add(m.group(1));   // the "server" fetches the URL parameter (SSRF-like)
            return html(url, "ok");
        }).run(config, null);
        Finding f = find(report, "oob-http-interaction");
        assertNotNull(f);
        assertEquals("Certain", f.confidence);
        assertEquals("url", f.parameter.replaceAll(".*:", ""));
        int oob = 0;
        for (Finding finding : report.findings) if (finding.checkId.startsWith("oob-")) oob++;
        assertEquals("Only the parameter whose marker came back is reported", 1, oob);
    }

    @Test public void trackerIgnoresUnknownMarkersAndCapsEvidence() throws Exception {
        OobTracker tracker = new OobTracker(new OobChannel() {
            @Override public String payloadHost() { return "abc.oast.test"; }
            @Override public List<Event> poll() { return Collections.emptyList(); }
        });
        String marker = tracker.marker();
        assertTrue(marker.matches("[0-9a-f]{12}"));
        assertEquals(marker + ".abc.oast.test", tracker.host(marker));
        ScanRequest request = ScanRequest.captured(URI.create("https://fixture.test/"), "GET / HTTP/1.1\r\nHost: fixture.test\r\n\r\n".getBytes(StandardCharsets.US_ASCII), false);
        assertTrue(tracker.register(marker, new OobTracker.Sent("command", "oob-command", "Out-of-band OS command injection", "High", "detail", request, "query:q", "x")));
        List<OobChannel.Event> events = new ArrayList<>();
        for (int i = 0; i < 20; i++) events.add(new OobChannel.Event("DNS", "192.0.2.1", "A " + marker + ".abc.oast.test", "", i));
        events.add(new OobChannel.Event("DNS", "192.0.2.1", "A ffffffffffff.abc.oast.test", "", 99));
        tracker.absorb(events);
        List<Finding> findings = tracker.findings();
        assertEquals(1, findings.size());
        assertEquals("oob-command", findings.get(0).checkId);
        assertTrue(findings.get(0).evidence.split("\n").length <= 9);
        try { new OobTracker(new OobChannel() { @Override public String payloadHost() { return "bad host"; } @Override public List<Event> poll() { return null; } }); fail(); }
        catch (IOException expected) { }
    }

    @Test public void customChecksAreDataAndMatchTwice() throws Exception {
        List<CustomCheck> checks = CustomCheck.parseAll("[" +
                "{\"format\":\"sprig-check-1\",\"id\":\"debug-banner\",\"title\":\"Debug banner\",\"severity\":\"Low\",\"confidence\":\"Firm\",\"passive\":{\"in\":\"response-body\",\"regex\":\"(?i)debug mode\"}}," +
                "{\"format\":\"sprig-check-1\",\"id\":\"marker-echo\",\"title\":\"Marker echo\",\"severity\":\"Medium\",\"confidence\":\"Tentative\",\"active\":{\"payloads\":[\"{{marker}}-x\"],\"expect\":{\"in\":\"response-body\",\"regex\":\"{{marker}}-x\"}}}" +
                "]");
        assertEquals(2, checks.size());
        ScanConfig config = config("https://fixture.test/?q=base");
        config.customChecks.addAll(checks);
        for (CustomCheck check : checks) config.enabledChecks.add(check.scanId());
        ScanReport report = new ScanEngine((url, raw) -> html(url, "Debug mode is ON " + value(url, "q"))).run(config, null);
        assertNotNull(find(report, "custom:debug-banner"));
        assertNotNull(find(report, "custom:marker-echo"));
        ScanReport quiet = new ScanEngine((url, raw) -> html(url, "fine")).run(config, null);
        assertNull(find(quiet, "custom:debug-banner"));
        assertNull(find(quiet, "custom:marker-echo"));
    }

    @Test public void customCheckValidationIsStrict() {
        String[] invalid = {
                "{\"format\":\"sprig-check-0\",\"id\":\"abc\",\"title\":\"t\",\"severity\":\"Low\",\"confidence\":\"Firm\",\"passive\":{\"in\":\"response-body\",\"regex\":\"x\"}}",
                "{\"format\":\"sprig-check-1\",\"id\":\"A B\",\"title\":\"t\",\"severity\":\"Low\",\"confidence\":\"Firm\",\"passive\":{\"in\":\"response-body\",\"regex\":\"x\"}}",
                "{\"format\":\"sprig-check-1\",\"id\":\"abc\",\"title\":\"t\",\"severity\":\"Critical\",\"confidence\":\"Firm\",\"passive\":{\"in\":\"response-body\",\"regex\":\"x\"}}",
                "{\"format\":\"sprig-check-1\",\"id\":\"abc\",\"title\":\"t\",\"severity\":\"Low\",\"confidence\":\"Firm\",\"passive\":{\"in\":\"response-body\",\"regex\":\"(\"}}",
                "{\"format\":\"sprig-check-1\",\"id\":\"abc\",\"title\":\"t\",\"severity\":\"Low\",\"confidence\":\"Firm\",\"active\":{\"payloads\":[\"x\"]}}",
                "{\"format\":\"sprig-check-1\",\"id\":\"abc\",\"title\":\"t\",\"severity\":\"Low\",\"confidence\":\"Firm\",\"passive\":{\"in\":\"response-body\",\"regex\":\"x\"},\"active\":{\"payloads\":[\"x\"],\"expect\":{\"in\":\"response-body\",\"regex\":\"x\"}}}",
        };
        for (String json : invalid) {
            try { CustomCheck.parse(json); fail("Accepted: " + json); } catch (IOException expected) { }
        }
        try {
            CustomCheck oob = CustomCheck.parse("{\"format\":\"sprig-check-1\",\"id\":\"oob-only\",\"title\":\"t\",\"severity\":\"High\",\"confidence\":\"Certain\",\"active\":{\"payloads\":[\"http://{{oob}}/\"]}}");
            assertTrue(oob.usesOob());
            assertEquals("custom:oob-only", oob.scanId());
        } catch (IOException unexpected) { fail(unexpected.getMessage()); }
    }

    @Test public void xmlReportEscapesUntrustedTextAndDropsInvalidCharacters() throws Exception {
        Finding finding = new Finding(1, "custom:x", "High", "Firm", "<script>&\"title\u0001", "detail ]]> \uFFFE", "https://fixture.test/?a=<b>", "q", "evidence \u0000 <x>", 0, 0);
        ScanReport report = new ScanReport("https://fixture.test/", "Completed", 1, 2, 1, 1, Collections.singletonList(finding), Collections.emptyList(), Collections.emptyList());
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        report.writeXml(out);
        String xml = new String(out.toByteArray(), StandardCharsets.UTF_8);
        assertTrue(xml.contains("sprig-scan-xml-1"));
        assertFalse(xml.contains("<script>"));
        assertFalse(xml.contains("\u0000"));
        assertFalse(xml.contains("\u0001"));
        assertFalse(xml.contains("\uFFFE"));
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        org.w3c.dom.Document document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(out.toByteArray()));
        assertTrue(document.getDocumentElement().getTextContent().contains("<script>&\"title"));
        ByteArrayOutputStream html = new ByteArrayOutputStream();
        report.writeHtml(html);
        String page = new String(html.toByteArray(), StandardCharsets.UTF_8);
        assertFalse(page.contains("<script>&"));
        assertTrue(page.contains("Content-Security-Policy"));
    }

    // ---------------------------------------------------------------- helpers

    private static ScanConfig config(String url, String... checks) {
        ScanConfig config = new ScanConfig(url);
        config.enabledChecks.clear();
        config.enabledChecks.addAll(Arrays.asList(checks));
        config.crawl = false;
        config.delayMillis = 200;
        return config;
    }

    private static Finding find(ScanReport report, String id) { for (Finding f : report.findings) if (f.checkId.equals(id)) return f; return null; }

    private static Exchange html(String url, String body) {
        Exchange e = new Exchange();
        e.id = IDS.incrementAndGet(); e.url = url; e.status = 200; e.method = "GET";
        e.responseHeaders = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n";
        e.responseBody = body.getBytes(StandardCharsets.UTF_8);
        return e;
    }

    private static String value(String url, String name) throws IOException {
        String raw = URI.create(url).getRawQuery();
        if (raw != null) for (String pair : raw.split("&")) {
            String[] kv = pair.split("=", 2);
            if (URLDecoder.decode(kv[0], "UTF-8").equals(name)) return kv.length > 1 ? URLDecoder.decode(kv[1], "UTF-8") : "";
        }
        return "";
    }

    @SuppressWarnings("unused") private static HttpCodec.Message parse(byte[] raw) throws IOException { return HttpCodec.parseEditedRequest(raw); }
}
