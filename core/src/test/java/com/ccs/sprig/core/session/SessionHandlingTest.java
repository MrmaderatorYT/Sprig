package com.ccs.sprig.core.session;

import com.ccs.sprig.core.model.Exchange;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class SessionHandlingTest {
    private static final long NOW = 1_700_000_000_000L;

    // ---------------------------------------------------------------- cookie jar

    @Test public void jarFollowsHostOnlyDomainSecureAndPrefixRules() {
        CookieJar jar = new CookieJar(host -> host.endsWith("example.test"));
        jar.update(URI.create("https://app.example.test/login"), headers(
                "Set-Cookie: host=1; Path=/",
                "Set-Cookie: shared=2; Domain=example.test; Path=/",
                "Set-Cookie: secure=3; Secure",
                "Set-Cookie: __Host-strict=4; Secure; Path=/",
                "Set-Cookie: __Host-bad=5; Secure; Path=/; Domain=example.test",
                "Set-Cookie: foreign=6; Domain=other.test",
                "Set-Cookie: tld=7; Domain=test"), NOW);
        String sameHost = jar.header(URI.create("https://app.example.test/x"), NOW);
        assertTrue(sameHost.contains("host=1"));
        assertTrue(sameHost.contains("shared=2"));
        assertTrue(sameHost.contains("secure=3"));
        assertTrue(sameHost.contains("__Host-strict=4"));
        assertFalse(sameHost.contains("__Host-bad"));
        assertFalse(sameHost.contains("foreign"));
        assertFalse(sameHost.contains("tld"));
        String sibling = jar.header(URI.create("http://api.example.test/"), NOW);
        assertEquals("Domain cookies reach siblings, host-only and Secure ones do not over plain HTTP", "shared=2", sibling);
        jar.update(URI.create("http://app.example.test/"), headers("Set-Cookie: insecure=8; Secure"), NOW);
        assertFalse("Secure cookies are only accepted from https", jar.header(URI.create("https://app.example.test/"), NOW).contains("insecure"));
        jar.update(URI.create("https://outside.test/"), headers("Set-Cookie: scoped=9"), NOW);
        assertNull("Responses outside the jar scope are ignored", jar.header(URI.create("https://outside.test/"), NOW));
    }

    @Test public void jarHonoursPathAndExpiry() {
        CookieJar jar = new CookieJar(host -> true);
        jar.update(URI.create("https://a.test/app/login"), headers("Set-Cookie: p=1; Path=/app", "Set-Cookie: short=2; Max-Age=10", "Set-Cookie: gone=3; Max-Age=0"), NOW);
        assertTrue(jar.header(URI.create("https://a.test/app/page"), NOW).contains("p=1"));
        assertFalse(String.valueOf(jar.header(URI.create("https://a.test/application"), NOW)).contains("p=1"));
        assertTrue(jar.header(URI.create("https://a.test/app/"), NOW).contains("short=2"));
        assertFalse(String.valueOf(jar.header(URI.create("https://a.test/app/"), NOW + 11_000)).contains("short=2"));
        assertFalse(String.valueOf(jar.header(URI.create("https://a.test/app/"), NOW)).contains("gone"));
    }

    // ---------------------------------------------------------------- request editing

    @Test public void rawEditUpdatesHeadersCookiesParametersAndLength() throws IOException {
        RawEdit edit = RawEdit.parse(request("POST /submit?csrf=old HTTP/1.1", "Host: a.test", "Cookie: a=1; sid=old", "Content-Type: application/x-www-form-urlencoded", "Content-Length: 13", "", "x=1&token=old").getBytes(StandardCharsets.ISO_8859_1));
        edit.setHeader("X-Token", "new");
        edit.setCookie("sid", "fresh");
        assertTrue(edit.setParameter("token", "a b&c"));
        assertTrue(edit.setParameter("csrf", "q"));
        assertFalse(edit.setParameter("missing", "v"));
        String out = new String(edit.bytes(), StandardCharsets.ISO_8859_1);
        assertTrue(out.startsWith("POST /submit?csrf=q HTTP/1.1\r\n"));
        assertTrue(out.contains("X-Token: new\r\n"));
        assertTrue(out.contains("Cookie: a=1; sid=fresh\r\n"));
        String body = out.substring(out.indexOf("\r\n\r\n") + 4);
        assertEquals("x=1&token=a+b%26c", body.replace("%20", "+"));
        assertTrue(out.contains("Content-Length: " + body.length() + "\r\n"));
        try { edit.setHeader("X-Evil", "a\r\nInjected: 1"); fail(); } catch (IllegalArgumentException expected) { }
    }

    // ---------------------------------------------------------------- macros and handler

    @Test public void expiredSessionRunsMacroOnceAndRetriesWithFreshValues() throws IOException {
        Macro macro = new Macro("Login", Arrays.asList(
                new Macro.Step("https://app.example.test/login", request("GET /login HTTP/1.1", "Host: app.example.test", "", ""), "AUTO",
                        Collections.singletonList(new Macro.Extraction("csrf", Macro.Source.BODY_REGEX, "name=\"csrf\" value=\"([a-z0-9]+)\""))),
                new Macro.Step("https://app.example.test/session", request("POST /session HTTP/1.1", "Host: app.example.test", "Content-Type: application/x-www-form-urlencoded", "Content-Length: 31", "", "user=demo&csrf=${sprig:csrf}&x=1"), "AUTO",
                        Collections.singletonList(new Macro.Extraction("token", Macro.Source.HEADER, "X-Auth-Token")))));
        SessionRule rule = new SessionRule("App", true, EnumSet.of(SessionRule.Tool.REPEATER), Collections.singletonList("app.example.test"), true, true,
                "", false, new LinkedHashSet<>(Collections.singletonList(401)), macro,
                Collections.singletonList(new SessionRule.Update(SessionRule.UpdateKind.HEADER, "Authorization", "token")));
        CookieJar jar = new CookieJar(rule::inScope);
        SessionHandler handler = new SessionHandler(Collections.singletonList(rule), jar);
        List<String> sent = new CopyOnWriteArrayList<>();
        AtomicInteger logins = new AtomicInteger();
        Macro.Transport server = (url, raw, protocol) -> {
            String text = new String(raw, StandardCharsets.ISO_8859_1);
            sent.add(url + "\n" + text);
            if (url.endsWith("/login")) return response(200, "Set-Cookie: pre=1; Path=/", "<input name=\"csrf\" value=\"abc123\">");
            if (url.endsWith("/session")) {
                assertTrue("Extracted value replaces the placeholder", text.contains("csrf=abc123"));
                assertTrue("Content-Length follows the substituted body", text.contains("Content-Length: " + text.substring(text.indexOf("\r\n\r\n") + 4).length()));
                assertTrue("Cookies from step 1 are sent in step 2", text.contains("pre=1"));
                logins.incrementAndGet();
                return response(200, "X-Auth-Token: tok" + logins.get() + "\r\nSet-Cookie: sid=s" + logins.get() + "; Path=/", "ok");
            }
            boolean valid = text.contains("Authorization: tok") && text.contains("sid=s");
            return response(valid ? 200 : 401, "", valid ? "account" : "login required");
        };
        Exchange result = handler.send(SessionRule.Tool.REPEATER, "https://app.example.test/account", request("GET /account HTTP/1.1", "Host: app.example.test", "", "").getBytes(StandardCharsets.ISO_8859_1), "AUTO", server);
        assertEquals(200, result.status);
        assertEquals(1, logins.get());
        String retry = sent.get(sent.size() - 1);
        assertTrue(retry.contains("Authorization: tok1"));
        assertTrue(retry.contains("sid=s1"));
        // Next request reuses the values without another login.
        handler.send(SessionRule.Tool.REPEATER, "https://app.example.test/account", request("GET /account HTTP/1.1", "Host: app.example.test", "", "").getBytes(StandardCharsets.ISO_8859_1), "AUTO", server);
        assertEquals(1, logins.get());
        // Another tool or another host is untouched.
        int before = sent.size();
        handler.send(SessionRule.Tool.INTRUDER, "https://app.example.test/account", request("GET /account HTTP/1.1", "Host: app.example.test", "", "").getBytes(StandardCharsets.ISO_8859_1), "AUTO", server);
        assertFalse(sent.get(before).contains("Authorization"));
        handler.send(SessionRule.Tool.REPEATER, "https://other.test/account", request("GET /account HTTP/1.1", "Host: other.test", "", "").getBytes(StandardCharsets.ISO_8859_1), "AUTO", server);
        String foreign = sent.get(sent.size() - 1);
        assertFalse("Credentials never move to another origin", foreign.contains("tok1") || foreign.contains("sid="));
    }

    /** Found on a device: the jar replaced a scanner's tampered JWT cookie with the captured one, so the check tested nothing. */
    @Test public void cookiesUnderTestAreNotReplacedByTheJar() throws IOException {
        SessionRule rule = new SessionRule("A", true, EnumSet.of(SessionRule.Tool.SCANNER), Collections.singletonList("a.test"), true, true, "", false, Collections.emptySet(), null, null);
        CookieJar jar = new CookieJar(rule::inScope);
        jar.update(URI.create("https://a.test/"), headers("Set-Cookie: auth=original", "Set-Cookie: session=fresh"), System.currentTimeMillis());
        SessionHandler handler = new SessionHandler(Collections.singletonList(rule), jar);
        List<String> sent = new CopyOnWriteArrayList<>();
        Macro.Transport transport = (url, raw, protocol) -> { sent.add(new String(raw, StandardCharsets.ISO_8859_1)); return response(200, "", "ok"); };
        byte[] probe = request("GET /me HTTP/1.1", "Host: a.test", "Cookie: auth=tampered; session=stale", "", "").getBytes(StandardCharsets.ISO_8859_1);
        handler.send(SessionRule.Tool.SCANNER, "https://a.test/me", probe, "AUTO", transport, Collections.singleton("auth"));
        handler.send(SessionRule.Tool.SCANNER, "https://a.test/me", probe, "AUTO", transport);
        assertTrue(sent.get(0), sent.get(0).contains("auth=tampered") && sent.get(0).contains("session=fresh") && !sent.get(0).contains("session=stale"));
        assertTrue("Without a tested cookie the jar still refreshes it", sent.get(1).contains("auth=original"));
        assertEquals(new LinkedHashSet<>(Arrays.asList("auth")), RawEdit.changedCookies("auth=tampered; session=fresh", RawEdit.cookieHeader("GET /me HTTP/2\r\ncookie: auth=original\r\ncookie: session=fresh\r\n")));
    }

    @Test public void failingMacroDoesNotLoopAndIsLogged() throws IOException {
        Macro macro = new Macro("Login", Collections.singletonList(new Macro.Step("https://a.test/login", request("GET /login HTTP/1.1", "Host: a.test", "", ""), "AUTO",
                Collections.singletonList(new Macro.Extraction("token", Macro.Source.HEADER, "X-Token")))));
        SessionRule rule = new SessionRule("A", true, EnumSet.of(SessionRule.Tool.SCANNER), Collections.singletonList("a.test"), false, false, "(?i)please log in", false, Collections.emptySet(), macro, Collections.emptyList());
        SessionHandler handler = new SessionHandler(Collections.singletonList(rule), new CookieJar(rule::inScope));
        AtomicInteger calls = new AtomicInteger();
        Exchange result = handler.send(SessionRule.Tool.SCANNER, "https://a.test/x", request("GET /x HTTP/1.1", "Host: a.test", "", "").getBytes(StandardCharsets.ISO_8859_1), "AUTO",
                (url, raw, protocol) -> { calls.incrementAndGet(); return response(200, "", "Please log in"); });
        assertEquals("Original request plus one macro step, no retry when the macro failed", 2, calls.get());
        assertEquals(200, result.status);
        assertTrue(String.join("\n", handler.log()).contains("macro failed"));
    }

    @Test public void rulesValidateScopeAndPlaceholders() {
        try { new Macro("M", Collections.singletonList(new Macro.Step("https://a.test/", request("GET /?x=${sprig:undefined} HTTP/1.1", "Host: a.test", "", ""), "AUTO", null))); fail(); }
        catch (IllegalArgumentException expected) { }
        Macro outside = new Macro("M", Collections.singletonList(new Macro.Step("https://evil.test/login", request("GET /login HTTP/1.1", "Host: evil.test", "", ""), "AUTO", null)));
        try { new SessionRule("R", true, EnumSet.of(SessionRule.Tool.REPEATER), Collections.singletonList("a.test"), true, true, "", false, Collections.singleton(401), outside, null); fail(); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("outside")); }
        try { new SessionRule("R", true, EnumSet.of(SessionRule.Tool.REPEATER), Collections.singletonList("*.test"), true, true, "", false, Collections.emptySet(), null, null); fail(); }
        catch (IllegalArgumentException expected) { }
        SessionRule wildcard = new SessionRule("R", true, EnumSet.of(SessionRule.Tool.REPEATER), Collections.singletonList("*.example.test"), true, true, "", false, Collections.emptySet(), null, null);
        assertTrue(wildcard.inScope("api.example.test"));
        assertFalse(wildcard.inScope("example.test.evil"));
    }

    @Test public void rulesRoundTripThroughJsonAndRejectDamage() {
        Macro macro = new Macro("Login", Collections.singletonList(new Macro.Step("https://a.test/login", request("GET /login HTTP/1.1", "Host: a.test", "", ""), "HTTP/2",
                Arrays.asList(new Macro.Extraction("t", Macro.Source.COOKIE, "sid"), new Macro.Extraction("c", Macro.Source.BODY_REGEX, "c=([0-9]+)")))));
        SessionRule rule = new SessionRule("A", false, EnumSet.of(SessionRule.Tool.SCANNER, SessionRule.Tool.SEQUENCER), Arrays.asList("a.test", "*.b.test"), true, false, "expired", true,
                new LinkedHashSet<>(Arrays.asList(401, 403)), macro, Arrays.asList(new SessionRule.Update(SessionRule.UpdateKind.COOKIE, "sid", "t"), new SessionRule.Update(SessionRule.UpdateKind.PARAMETER, "csrf", "c")));
        String json = SessionRules.toJson(Collections.singletonList(rule));
        List<SessionRule> back = SessionRules.fromJson(json);
        assertEquals(1, back.size());
        SessionRule r = back.get(0);
        assertEquals(rule.name, r.name);
        assertEquals(rule.enabled, r.enabled);
        assertEquals(rule.tools, r.tools);
        assertEquals(rule.hosts, r.hosts);
        assertEquals(rule.invalidStatuses, r.invalidStatuses);
        assertEquals(rule.regexMeansValid, r.regexMeansValid);
        assertEquals("HTTP/2", r.macro.steps.get(0).protocol);
        assertEquals(2, r.macro.steps.get(0).extractions.size());
        assertEquals(2, r.updates.size());
        assertEquals(json, SessionRules.toJson(back));
        for (String damaged : new String[]{"", "{}", "[]", json.replace("sprig-session-rules-1", "other"), json.replace("\"a.test\"", "\"a b\""), json.substring(0, json.length() / 2)}) {
            try { SessionRules.fromJson(damaged); fail("Accepted damaged rules: " + damaged); } catch (IllegalArgumentException expected) { }
        }
    }

    // ---------------------------------------------------------------- helpers

    private static String headers(String... lines) { return "HTTP/1.1 200 OK\r\n" + String.join("\r\n", lines) + "\r\n\r\n"; }

    private static String request(String... lines) { return String.join("\r\n", lines); }

    private static Exchange response(int status, String headers, String body) {
        Exchange e = new Exchange();
        e.status = status;
        e.responseHeaders = "HTTP/1.1 " + status + " X\r\n" + (headers.isEmpty() ? "" : headers.replaceAll("\r?\n?$", "") + "\r\n") + "\r\n";
        e.responseBody = body.getBytes(StandardCharsets.UTF_8);
        return e;
    }

    @SuppressWarnings("unused") private static Map<String, String> none() { return Collections.emptyMap(); }
    @SuppressWarnings("unused") private static List<String> list() { return new ArrayList<>(); }
}
