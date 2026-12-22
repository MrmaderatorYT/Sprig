package com.ccs.sprig.core.poc;

import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public class PocTest {
    @Test public void urlencodedFormEscapesUntrustedValues() {
        String body = "name=%22%3E%3Cscript%3Ealert(1)%3C%2Fscript%3E&x=%27";
        CsrfPoc.Result r = CsrfPoc.generate("https://bank.test/transfer?a=1&b=\"<x>", "POST", "POST /transfer HTTP/1.1\r\nHost: bank.test\r\nCookie: s=1\r\nContent-Type: application/x-www-form-urlencoded",
                body.getBytes(StandardCharsets.US_ASCII), CsrfPoc.Technique.AUTO, true);
        assertEquals("urlencoded-form", r.technique);
        assertFalse(r.html.contains("<script>alert"));
        assertFalse(r.html.contains("\"<x>"));
        assertTrue(r.html.contains("&quot;&gt;&lt;script&gt;"));
        assertTrue(r.html.contains("method=\"POST\"") || r.html.contains("method=\"post\""));
    }

    @Test public void jsonBodiesUseTextPlainAndFetchIsEscapedForScript() {
        CsrfPoc.Result json = CsrfPoc.generate("https://api.test/x", "POST", "Content-Type: application/json", "{\"a\":\"</script><b>\"}".getBytes(StandardCharsets.UTF_8), CsrfPoc.Technique.AUTO, false);
        assertEquals("text-plain-form", json.technique);
        assertTrue(json.html.contains("enctype=\"text/plain\""));
        assertFalse(json.html.contains("</script><b>"));
        CsrfPoc.Result fetch = CsrfPoc.generate("https://api.test/x", "PUT", "Content-Type: application/json", "{\"a\":\"</script><!--\"}".getBytes(StandardCharsets.UTF_8), CsrfPoc.Technique.AUTO, false);
        assertEquals("fetch", fetch.technique);
        int script = fetch.html.indexOf("<script>");
        assertTrue(script > 0);
        String code = fetch.html.substring(script + 8, fetch.html.indexOf("</script>", script));
        assertFalse("Body text cannot close the script element", code.toLowerCase().contains("</script") || code.contains("<!--"));
        assertTrue(fetch.notes.toLowerCase().contains("cors") || fetch.notes.toLowerCase().contains("preflight"));
    }

    @Test public void clickbanditFramesTargetAndReportsProtection() {
        String page = Clickbandit.generate("https://target.test/settings?x=\"><b>", 120, 340, 800, 1200, "<Win>");
        assertTrue(page.contains("<iframe"));
        assertFalse(page.contains("\"><b>"));
        assertFalse(page.contains("<Win>"));
        assertEquals(null, Clickbandit.frameProtection("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n"));
        assertNotNull(Clickbandit.frameProtection("HTTP/1.1 200 OK\r\nX-Frame-Options: DENY\r\n\r\n"));
        assertNotNull(Clickbandit.frameProtection("HTTP/1.1 200 OK\r\nContent-Security-Policy: default-src 'self'; frame-ancestors 'none'\r\n\r\n"));
        try { Clickbandit.generate("javascript:alert(1)", 1, 1, 100, 100, "x"); fail(); } catch (IllegalArgumentException expected) { }
    }
}
