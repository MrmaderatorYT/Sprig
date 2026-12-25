package com.ccs.sprig.core.codec;

import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.Test;
import static org.junit.Assert.*;

public class RequestTextTest {
    private static byte[] utf8(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    @Test public void onlyCharactersWithoutASingleByteBecomeUtf8() {
        String captured = new String(utf8("Кіт"), StandardCharsets.ISO_8859_1);
        assertArrayEquals(utf8("КітКіт€😀"), RequestText.encode(captured + "Кіт€😀"));
        assertArrayEquals(new byte[]{(byte) 0xe9, 0, '\r', '\n', (byte) 0xff}, RequestText.encode("\u00e9\0\r\n\u00ff"));
    }

    @Test public void shownTextIsReadableAndGivesTheSameBytes() {
        assertEquals("Кіт € 😀", RequestText.show(utf8("Кіт € 😀")));
        assertEquals("A character that fits one byte must not be decoded", "\u00c3\u00a9", RequestText.show(utf8("é")));
        // Overlong forms, a surrogate, a number beyond Unicode and cut characters.
        for (int[] odd : new int[][]{{0xc1, 0x81}, {0xe0, 0x81, 0x81}, {0xed, 0xa0, 0x80, 0xed, 0xb0, 0x80}, {0xf0, 0x80, 0x81, 0x81}, {0xf4, 0x90, 0x80, 0x80}, {0xd0}, {0xe2, 0x82}, {0xf0, 0x9f, 0x98}, {0xd0, 0x41}}) {
            byte[] bytes = new byte[odd.length]; for (int i = 0; i < odd.length; i++) bytes[i] = (byte) odd[i];
            assertArrayEquals(bytes, RequestText.encode(RequestText.show(bytes)));
        }
        Random random = new Random(7);
        for (int round = 0; round < 20_000; round++) {
            byte[] bytes = new byte[random.nextInt(24)];
            // Mostly lead and continuation bytes, so that valid and broken characters meet often.
            for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (random.nextInt(4) == 0 ? random.nextInt(256) : 0x80 + random.nextInt(128));
            assertArrayEquals(bytes, RequestText.encode(RequestText.show(bytes)));
        }
    }

    @Test public void onlyTheHeadIsReformatted() {
        String body = "--b\r\n\r\none\ntwo\r\n\r\n--b--\r\n\n";
        for (String blank : new String[]{"\n\n", "\r\n\r\n", "\r\n\n", "\n\r\n"})
            assertEquals("POST / HTTP/1.1\r\nHost: a\r\n\r\n" + body, RequestText.canonical("POST / HTTP/1.1\nHost: a" + blank + body));
        assertEquals("GET / HTTP/1.1\r\nHost: a\r\n\r\n", RequestText.canonical("GET / HTTP/1.1\nHost: a"));
        assertEquals("GET / HTTP/1.1\r\nHost: a\r\n\r\n", RequestText.canonical("GET / HTTP/1.1\r\nHost: a\r\n"));
    }

    @Test public void rawModeAddsNothingAndKeepsTheBodyOfACapturedRequest() {
        assertArrayEquals(utf8("POST / HTTP/1.1\r\nX: a\r\n\r\n\1\n\r\n\n"), RequestText.exact("POST / HTTP/1.1\r\nX: a\n\r\n\1\n\r\n\n"));
        assertArrayEquals(utf8("POST / HTTP/1.1\r\nX: a\r\n\r\n0\r\n\r\nGET"), RequestText.exact("POST / HTTP/1.1\nX: a\n\n0\n\nGET"));
        assertArrayEquals(utf8("GET / HTTP/1.1\r\n"), RequestText.exact("GET / HTTP/1.1\n"));
    }
}
