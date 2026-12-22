package com.ccs.sprig.core.compare;

import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class ComparerTest {
    @Test public void chunksReconstructBothSidesInEveryMode() {
        Random random = new Random(42);
        String[] words = {"alpha", "beta", "gamma", "delta", "\n", " ", "<b>", "x=1&y=2", "тест"};
        for (int round = 0; round < 200; round++) {
            String left = sample(random, words, random.nextInt(60)), right = mutate(random, left, words);
            for (Comparer.Mode mode : Comparer.Mode.values()) {
                Comparer.Result result = Comparer.compare(left.getBytes(StandardCharsets.UTF_8), right.getBytes(StandardCharsets.UTF_8), mode);
                StringBuilder a = new StringBuilder(), b = new StringBuilder();
                for (Comparer.Chunk chunk : result.chunks) {
                    if (chunk.kind != Comparer.Kind.INSERTED) a.append(chunk.text);
                    if (chunk.kind != Comparer.Kind.DELETED) b.append(chunk.text);
                }
                assertEquals(mode + " left", left, new String(a.toString().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
                assertEquals(mode + " right", right, new String(b.toString().getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8));
                assertEquals(left.equals(right), result.identical);
                assertTrue(result.similarity() >= 0 && result.similarity() <= 1);
            }
        }
    }

    @Test public void minimalWordDiff() {
        Comparer.Result r = Comparer.compare("GET /a HTTP/1.1".getBytes(StandardCharsets.UTF_8), "GET /b HTTP/1.1".getBytes(StandardCharsets.UTF_8), Comparer.Mode.WORDS);
        assertEquals(1, r.deleted);
        assertEquals(1, r.inserted);
        assertFalse(r.approximate);
        assertEquals("0a", Comparer.hex("\n").trim());
    }

    @Test public void hugeDifferencesFallBackInsteadOfExhaustingMemory() {
        Random random = new Random(7);
        byte[] a = new byte[90_000], b = new byte[90_000];
        random.nextBytes(a); random.nextBytes(b);
        Comparer.Result r = Comparer.compare(a, b, Comparer.Mode.BYTES);
        assertTrue(r.approximate);
        try { Comparer.compare(new byte[Comparer.MAX_BYTES + 1], new byte[0], Comparer.Mode.LINES); fail(); } catch (IllegalArgumentException expected) { }
        try { Comparer.compare(new byte[Comparer.MAX_UNITS + 1], new byte[0], Comparer.Mode.BYTES); fail("Unit limit"); } catch (IllegalArgumentException expected) { }
    }

    private static String sample(Random random, String[] words, int n) { StringBuilder out = new StringBuilder(); for (int i = 0; i < n; i++) out.append(words[random.nextInt(words.length)]); return out.toString(); }

    private static String mutate(Random random, String text, String[] words) {
        StringBuilder out = new StringBuilder(text);
        int edits = random.nextInt(6);
        for (int i = 0; i < edits; i++) {
            int at = out.length() == 0 ? 0 : random.nextInt(out.length());
            if (random.nextBoolean() && out.length() > 0) out.delete(at, Math.min(out.length(), at + 1 + random.nextInt(5)));
            else out.insert(at, words[random.nextInt(words.length)]);
        }
        // Keep the UTF-8 valid: never split the Cyrillic word by deleting inside it.
        return new String(out.toString().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
    }
}
