package com.ccs.sprig.ui;

import com.ccs.sprig.core.scanner.CustomCheck;
import com.ccs.sprig.core.session.Macro;
import com.ccs.sprig.core.session.SessionRule;
import com.ccs.sprig.core.websocket.WebSocketRules;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/** Text formats behind the new tool screens (Robolectric only for the platform org.json). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = com.ccs.sprig.SprigApp.class)
public class ToolDraftParsingTest {
    @Test public void sessionRuleDraftRoundTrips() {
        SessionRulesActivity.Draft draft = new SessionRulesActivity.Draft();
        draft.name = "App"; draft.hosts = "app.example.test\n*.api.example.test"; draft.statuses = "401, 302"; draft.regex = "(?i)sign in";
        draft.updates = "header:X-CSRF = csrf\ncookie:sid = sid\nparameter:token = csrf";
        SessionRulesActivity.StepDraft step = new SessionRulesActivity.StepDraft();
        step.url = "https://app.example.test/login";
        step.request = "POST /login HTTP/1.1\nHost: app.example.test\nContent-Type: application/x-www-form-urlencoded\nContent-Length: 9\n\nuser=demo";
        step.extractions = "csrf = body:name=\"csrf\" value=\"([^\"]+)\"\nsid = cookie:sid";
        draft.steps.add(step);
        SessionRule rule = SessionRulesActivity.build(draft);
        assertEquals(Arrays.asList("app.example.test", "*.api.example.test"), rule.hosts);
        assertEquals(2, rule.invalidStatuses.size());
        assertEquals(3, rule.updates.size());
        assertEquals(SessionRule.UpdateKind.PARAMETER, rule.updates.get(2).kind);
        Macro.Step built = rule.macro.steps.get(0);
        assertTrue("Head uses CRLF and the body is kept", built.request.startsWith("POST /login HTTP/1.1\r\nHost: app.example.test\r\n") && built.request.endsWith("\r\n\r\nuser=demo"));
        assertEquals(Macro.Source.BODY_REGEX, built.extractions.get(0).source);
        assertEquals("name=\"csrf\" value=\"([^\"]+)\"", built.extractions.get(0).expression);
        SessionRulesActivity.Draft back = SessionRulesActivity.toDraft(rule, 0);
        SessionRule again = SessionRulesActivity.build(back);
        assertEquals(rule.hosts, again.hosts);
        assertEquals(rule.updates.size(), again.updates.size());
        assertEquals(rule.macro.steps.get(0).request, again.macro.steps.get(0).request);
        assertEquals(rule.macro.steps.get(0).extractions.get(1).expression, again.macro.steps.get(0).extractions.get(1).expression);
    }

    @Test public void malformedDraftLinesAreRejected() {
        for (String bad : new String[]{"token", "token = query:x", "= body:(x)", "t = body:no-group"}) {
            try { SessionRulesActivity.extractions(bad); fail(bad); } catch (IllegalArgumentException expected) { }
        }
        for (String bad : new String[]{"Authorization token", "query:x = t", "header:X-A"}) {
            try { SessionRulesActivity.updates(bad); fail(bad); } catch (IllegalArgumentException expected) { }
        }
        SessionRulesActivity.Draft draft = new SessionRulesActivity.Draft();
        draft.name = "A"; draft.hosts = "a.test"; draft.statuses = "40x";
        try { SessionRulesActivity.build(draft); fail(); } catch (IllegalArgumentException expected) { }
        assertEquals("abcd•••• (10)", SessionRulesActivity.mask("abcdefghij"));
        assertEquals("•••• (3)", SessionRulesActivity.mask("abc"));
    }

    @Test public void webSocketRulesEncodeStrictly() {
        List<WebSocketRules.Rule> rules = Arrays.asList(new WebSocketRules.Rule(true, true, false, "a\"b", "c\n", false), new WebSocketRules.Rule(false, false, true, "x(\\d+)", "$1", true));
        List<WebSocketRules.Rule> back = WebSocketRulesStore.decode(WebSocketRulesStore.encode(rules));
        assertEquals(2, back.size());
        assertEquals("a\"b", back.get(0).match);
        assertEquals("c\n", back.get(0).replacement);
        assertTrue(back.get(1).regex);
        assertFalse(back.get(1).enabled);
        assertTrue(WebSocketRulesStore.decode("").isEmpty());
        for (String damaged : new String[]{"{", "[{}]", "[{\"enabled\":true}]"}) {
            try { WebSocketRulesStore.decode(damaged); fail(damaged); } catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void customCheckMergeReplacesByIdAndRespectsLimit() throws Exception {
        CustomCheck a = CustomCheck.parse(passive("aaa")), b = CustomCheck.parse(passive("bbb")), a2 = CustomCheck.parse(passive("aaa").replace("Title", "Changed"));
        List<CustomCheck> merged = CustomChecksActivity.merge(Arrays.asList(a, b), Collections.singletonList(a2), null);
        assertEquals(2, merged.size());
        assertEquals("Changed", merged.get(0).title);
        assertEquals(1, CustomChecksActivity.merge(Arrays.asList(a, b), Collections.emptyList(), "bbb").size());
        CustomCheck.parseAll(CustomChecksActivity.TEMPLATE);
    }

    @Test public void canonicalRequestUsesCrlfHeadAndKeepsBody() {
        assertEquals("GET / HTTP/1.1\r\nHost: a\r\n\r\n", ToolSupport.canonical("GET / HTTP/1.1\nHost: a\n"));
        assertEquals("POST / HTTP/1.1\r\nHost: a\r\n\r\nline1\nline2", ToolSupport.canonical("POST / HTTP/1.1\r\nHost: a\r\n\r\nline1\nline2"));
    }

    private static String passive(String id) {
        return "{\"format\":\"sprig-check-1\",\"id\":\"" + id + "\",\"title\":\"Title\",\"severity\":\"Low\",\"confidence\":\"Firm\",\"passive\":{\"in\":\"response-body\",\"regex\":\"x\"}}";
    }
}
