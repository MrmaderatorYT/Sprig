package com.ccs.sprig.core.codec;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Text of a request editor. A character up to U+00FF stands for one byte, so captured bytes survive the editor. A character
 * without a single byte goes out as UTF-8. Line breaks matter only in the head; the body is never reformatted.
 */
public final class RequestText {
    private RequestText() { }

    public static byte[] encode(String text) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(text.length());
        for (int i = 0, end; i < text.length(); i = end) {
            end = i + 1;
            char c = text.charAt(i);
            if (c < 256) { bytes.write(c); continue; }
            while (end < text.length() && text.charAt(end) > 255) end++;
            byte[] encoded = text.substring(i, end).getBytes(StandardCharsets.UTF_8);
            bytes.write(encoded, 0, encoded.length);
        }
        return bytes.toByteArray();
    }

    /** Readable text for which {@link #encode} returns the same bytes: only UTF-8 characters above U+00FF are decoded. */
    public static String show(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length);
        for (int i = 0; i < bytes.length; ) {
            int first = bytes[i] & 255, length = first >= 0xc4 && first < 0xe0 ? 2 : first >= 0xe0 && first < 0xf0 ? 3 : first >= 0xf0 && first < 0xf5 ? 4 : 1;
            int point = length == 1 ? first : first & (0x7f >> length);
            for (int k = 1; k < length; k++) {
                if (i + k >= bytes.length || (bytes[i + k] & 0xc0) != 0x80) { length = 1; break; }
                point = point << 6 | bytes[i + k] & 0x3f;
            }
            // Overlong forms, surrogates and numbers beyond Unicode are not characters: they stay single bytes.
            if (length == 3 && (point < 0x800 || point >= 0xd800 && point < 0xe000) || length == 4 && (point < 0x10000 || point > 0x10ffff)) length = 1;
            if (length == 1) text.append((char) first); else text.appendCodePoint(point);
            i += length;
        }
        return text.toString();
    }

    /** The head with CRLF line breaks and an empty line after it, as the strict request parser expects, then the body as it is. */
    public static String canonical(String text) {
        int[] blank = blankLine(text);
        String head = text.substring(0, blank[0]);
        int end = head.length();
        while (end > 0 && (head.charAt(end - 1) == '\n' || head.charAt(end - 1) == '\r')) end--;
        return crlf(head.substring(0, end)) + "\r\n\r\n" + text.substring(blank[1]);
    }

    /** Bytes of a request that goes through the strict parser. */
    public static byte[] request(String text) { return encode(canonical(text)); }

    /**
     * Bytes for the raw mode, which adds and repairs nothing. Head line breaks become CRLF and the body is sent as it is; text
     * without a single CRLF was typed or pasted as a whole, so there every line break becomes CRLF.
     */
    public static byte[] exact(String text) {
        int body = text.contains("\r\n") ? blankLine(text)[1] : text.length();
        return encode(crlf(text.substring(0, body)) + text.substring(body));
    }

    private static String crlf(String text) { return text.replace("\r\n", "\n").replace("\n", "\r\n"); }

    /** End of the head and start of the body; both are the text length when there is no empty line. */
    private static int[] blankLine(String text) {
        for (int i = text.indexOf('\n'); i >= 0; i = text.indexOf('\n', i + 1)) {
            if (text.startsWith("\n", i + 1)) return new int[]{i, i + 2};
            if (text.startsWith("\r\n", i + 1)) return new int[]{i, i + 3};
        }
        return new int[]{text.length(), text.length()};
    }
}
