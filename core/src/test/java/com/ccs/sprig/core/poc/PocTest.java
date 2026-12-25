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

    @Test public void multipartFormHasEveryFieldAndNamesWhatItCannotRead() {
        String body = "--b1\r\nContent-Disposition: form-data; name=\"\u0456\u043c'\u044f\"\r\n\r\n\u041a\u0456\u0442 --b1 \"x\"\r\n--b1\r\nContent-Disposition: form-data; name=second\r\n\r\n\r\n--b1--\r\n";
        for (String sent : new String[]{body, body.replace("\r\n", "\n")}) {
            CsrfPoc.Result form = multipart(sent);
            assertEquals(form.html, 2, form.html.split("type=\"hidden\"", -1).length - 1);
            assertTrue(form.html, form.html.contains("name=\"\u0456\u043c&#39;\u044f\" value=\"\u041a\u0456\u0442 --b1 &quot;x&quot;\""));
            assertTrue(form.html, form.html.contains("name=\"second\" value=\"\""));
            assertFalse(form.notes, form.notes.contains("multipart body"));
        }
        CsrfPoc.Result file = multipart("--b1\r\nContent-Disposition: form-data; filename=\"\u0457.txt\"; name=\"doc\"\r\nContent-Type: text/plain\r\n\r\none\ntwo\r\n--b1--");
        assertTrue(file.html, file.html.contains("data.append('doc', new Blob(['one\\u000atwo'], {type: 'text\\u002fplain'}), '\u0457.txt')"));

        CsrfPoc.Result damaged = multipart("--b1\r\nContent-Disposition: form-data\r\n\r\nlost\r\n--b1\r\nContent-Disposition: form-data; name=\"kept\"\r\n\r\n1");
        assertTrue(damaged.html, damaged.html.contains("name=\"kept\" value=\"1\""));
        assertTrue(damaged.notes, damaged.notes.contains("missing from the form: 1.") && damaged.notes.contains("no closing boundary"));
        assertTrue(multipart("--other\r\n\r\nx").notes.contains("No parts were found"));
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 201; i++) many.append("--b1\r\nContent-Disposition: form-data; name=\"n").append(i).append("\"\r\n\r\nv\r\n");
        assertTrue(multipart(many + "--b1--").notes.contains("first 200 fields"));
    }
    private static CsrfPoc.Result multipart(String body) { return CsrfPoc.generate("https://api.test/x", "POST", "Content-Type: multipart/form-data; boundary=b1", body.getBytes(StandardCharsets.UTF_8), CsrfPoc.Technique.AUTO, false); }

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
