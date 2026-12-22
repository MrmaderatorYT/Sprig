package com.ccs.sprig.core.sequencer;

import com.ccs.sprig.core.model.Exchange;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class SequencerTest {
    @Test public void randomTokensRateBetterThanCountersAndTimestamps() {
        SecureRandom random = new SecureRandom();
        List<String> strong = new ArrayList<>(), counter = new ArrayList<>(), weak = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            byte[] bytes = new byte[16];
            random.nextBytes(bytes);
            StringBuilder hex = new StringBuilder();
            for (byte b : bytes) hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            strong.add(hex.toString());
            counter.add(String.format(Locale.ROOT, "sess%08d", 100000 + i));
            weak.add(String.format(Locale.ROOT, "%08x%02x", 0x65000000 + i * 3, random.nextInt(4)));
        }
        SequencerAnalysis good = SequencerAnalysis.analyze(strong);
        assertEquals(SequencerAnalysis.Rating.GOOD, good.rating);
        assertTrue(good.effectiveBits >= 100);
        assertTrue("hex digits use a power-of-two alphabet", good.powerOfTwoAlphabet);
        assertNotNull(good.fips);
        assertEquals(0, good.duplicates());
        SequencerAnalysis sequential = SequencerAnalysis.analyze(counter);
        assertTrue(sequential.effectiveBits < 16);
        assertTrue(sequential.rating == SequencerAnalysis.Rating.VERY_POOR || sequential.rating == SequencerAnalysis.Rating.POOR);
        SequencerAnalysis timestamps = SequencerAnalysis.analyze(weak);
        assertTrue(timestamps.effectiveBits < good.effectiveBits / 2);
    }

    @Test public void inputLimitsAreEnforced() {
        List<String> few = new ArrayList<>();
        for (int i = 0; i < SequencerAnalysis.MIN_TOKENS - 1; i++) few.add("t" + i);
        try { SequencerAnalysis.analyze(few); fail(); } catch (IllegalArgumentException expected) { }
        List<String> longOnes = new ArrayList<>();
        char[] big = new char[SequencerAnalysis.MAX_TOKEN_LENGTH + 1];
        java.util.Arrays.fill(big, 'a');
        for (int i = 0; i < SequencerAnalysis.MIN_TOKENS; i++) longOnes.add(new String(big));
        try { SequencerAnalysis.analyze(longOnes); fail(); } catch (IllegalArgumentException expected) { }
        assertEquals(java.util.Arrays.asList("a", "b"), SequencerAnalysis.lines(" a \r\n\r\nb\n"));
    }

    @Test public void captureStopsAtTargetAndUsesFreshRequests() {
        SecureRandom random = new SecureRandom();
        AtomicInteger calls = new AtomicInteger();
        TokenCapture.Config config = new TokenCapture.Config("https://fixture.test/", "GET / HTTP/1.1\r\nHost: fixture.test\r\n\r\n".getBytes(StandardCharsets.US_ASCII),
                "AUTO", TokenCapture.Source.COOKIE, "sid", 150, 2, 0);
        assertEquals(180, config.maxRequests);
        TokenCapture.Result result = new TokenCapture().run(config, (url, raw, protocol) -> {
            calls.incrementAndGet();
            byte[] value = new byte[12];
            random.nextBytes(value);
            Exchange e = new Exchange();
            e.status = 200;
            e.responseHeaders = "HTTP/1.1 200 OK\r\nSet-Cookie: other=1\r\nSet-Cookie: sid=" + Base64.getUrlEncoder().withoutPadding().encodeToString(value) + "; HttpOnly\r\n\r\n";
            e.responseBody = new byte[0];
            return e;
        }, (tokens, requests, failures) -> { });
        assertEquals(150, result.tokens.size());
        assertFalse(result.cancelled);
        assertTrue(calls.get() >= 150 && calls.get() <= config.maxRequests);
        assertFalse(result.tokens.get(0).contains(";"));
    }

    @Test public void captureGivesUpWithinBudgetWhenTokenIsMissing() {
        AtomicInteger calls = new AtomicInteger();
        TokenCapture.Config config = new TokenCapture.Config("https://fixture.test/", "GET / HTTP/1.1\r\nHost: fixture.test\r\n\r\n".getBytes(StandardCharsets.US_ASCII),
                "AUTO", TokenCapture.Source.REGEX, "token=\"([^\"]+)\"", 100, 1, 0);
        TokenCapture.Result result = new TokenCapture().run(config, (url, raw, protocol) -> {
            calls.incrementAndGet();
            Exchange e = new Exchange();
            e.status = 200; e.responseHeaders = "HTTP/1.1 200 OK\r\n\r\n"; e.responseBody = "no token".getBytes(StandardCharsets.UTF_8);
            return e;
        }, (tokens, requests, failures) -> { });
        assertTrue(result.tokens.isEmpty());
        assertTrue("Never exceeds the request budget", calls.get() <= config.maxRequests);
        try { new TokenCapture.Config("https://f.test/", new byte[]{1}, "AUTO", TokenCapture.Source.REGEX, "no-group", 100, 1, 0); fail(); } catch (IllegalArgumentException expected) { }
    }
}
