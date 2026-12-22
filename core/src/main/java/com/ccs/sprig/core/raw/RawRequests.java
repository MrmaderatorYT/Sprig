package com.ccs.sprig.core.raw;

import com.ccs.sprig.core.proxy.HttpCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Turns editor bytes into request forms for the explicit raw and parallel Repeater paths. */
public final class RawRequests {
    public static final int MAX_RAW_BYTES = 1024 * 1024, MAX_HEAD_BYTES = 64 * 1024;

    private RawRequests() {}

    /** Offset just past the blank line that ends the head, or the full length when there is none. */
    public static int headEnd(byte[] raw) {
        for (int i = 0; i < raw.length; i++) {
            if (raw[i] != '\n') continue;
            if (i + 1 < raw.length && raw[i + 1] == '\n') return i + 2;
            if (i + 2 < raw.length && raw[i + 1] == '\r' && raw[i + 2] == '\n') return i + 3;
        }
        return raw.length;
    }

    /** First token of the request line, for response framing and history only. */
    public static String method(byte[] raw) {
        int end = 0;
        while (end < raw.length && end < 32 && raw[end] > ' ' && raw[end] < 127) end++;
        return end == 0 ? "RAW" : new String(raw, 0, end, StandardCharsets.US_ASCII);
    }

    /**
     * Builds an HTTP/2 header list without validating or normalizing field content. The request line
     * supplies {@code :method} and {@code :path}; {@code Host} becomes {@code :authority}; a line that
     * starts with a colon overrides or adds a pseudo-header. In names and values the two-character
     * sequences {@code \r}, {@code \n} and {@code \\} stand for CR, LF and a backslash, because an
     * editor line cannot otherwise contain a line break. Names are lower-cased as HTTP/2 requires.
     */
    public static Http2Burst.Request http2(byte[] raw, String scheme, String authority) throws IOException {
        if (raw.length == 0 || raw.length > MAX_RAW_BYTES) throw new IOException("Raw request must hold 1 byte to 1 MiB");
        int end = headEnd(raw);
        if (end > MAX_HEAD_BYTES) throw new IOException("Raw request head exceeds 64 KiB");
        String[] lines = new String(raw, 0, end, StandardCharsets.ISO_8859_1).split("\r?\n");
        if (lines.length == 0 || lines[0].trim().isEmpty()) throw new IOException("Raw request needs a request line");
        String line = lines[0];
        int firstSpace = line.indexOf(' '), lastSpace = line.lastIndexOf(' ');
        String method = firstSpace < 0 ? line : line.substring(0, firstSpace);
        String path = firstSpace < 0 ? "/" : lastSpace > firstSpace && line.substring(lastSpace + 1).startsWith("HTTP/")
                ? line.substring(firstSpace + 1, lastSpace) : line.substring(firstSpace + 1);
        String[][] pseudo = {{":method", method}, {":scheme", scheme}, {":authority", authority}, {":path", path}};
        List<String[]> extraPseudo = new ArrayList<>(), regular = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String header = lines[i];
            if (header.isEmpty()) continue;
            int colon = header.indexOf(':', header.startsWith(":") ? 1 : 0);
            if (colon < 0) throw new IOException("Raw header line needs a colon: " + clip(header));
            String name = unescape(header.substring(0, colon)).toLowerCase(Locale.ROOT);
            int start = colon + 1;
            while (start < header.length() && (header.charAt(start) == ' ' || header.charAt(start) == '\t')) start++;
            String value = unescape(header.substring(start));
            if (name.isEmpty()) throw new IOException("Raw header name is empty");
            if (name.equals("host")) { pseudo[2][1] = value; continue; }
            boolean known = false;
            for (String[] entry : pseudo) if (entry[0].equals(name)) { entry[1] = value; known = true; }
            if (known) continue;
            (name.startsWith(":") ? extraPseudo : regular).add(new String[]{name, value});
        }
        List<String[]> headers = new ArrayList<>(Arrays.asList(pseudo));
        headers.addAll(extraPseudo);
        headers.addAll(regular);
        return new Http2Burst.Request(headers, Arrays.copyOfRange(raw, end, raw.length));
    }

    /** Header list for a request that already passed the strict editor parser. */
    public static Http2Burst.Request http2(HttpCodec.Message request, String scheme, String authority) {
        List<String[]> headers = new ArrayList<>();
        String[] parts = request.startLine.split(" ", 3);
        headers.add(new String[]{":method", parts[0]});
        headers.add(new String[]{":scheme", scheme});
        headers.add(new String[]{":authority", authority});
        headers.add(new String[]{":path", parts[1]});
        for (String[] header : request.headers) {
            String name = header[0].toLowerCase(Locale.ROOT);
            if (name.equals("host") || name.equals("connection") || name.equals("proxy-connection") || name.equals("keep-alive")
                    || name.equals("transfer-encoding") || name.equals("upgrade") || (name.equals("te") && !header[1].equals("trailers"))) continue;
            headers.add(new String[]{name, header[1]});
        }
        return new Http2Burst.Request(headers, request.body);
    }

    /**
     * One request text per payload: the first {@code §...§} region of the template is replaced by each payload.
     * Used to send different values in one synchronized group.
     */
    public static List<String> expand(String template, List<String> payloads) {
        int open = template.indexOf('\u00a7'), close = open < 0 ? -1 : template.indexOf('\u00a7', open + 1);
        if (close < 0) throw new IllegalArgumentException("Mark the payload position with a pair of \u00a7 characters");
        if (payloads.isEmpty() || payloads.size() > Http2Burst.MAX_REQUESTS) throw new IllegalArgumentException("A group needs 1 to " + Http2Burst.MAX_REQUESTS + " payloads");
        List<String> result = new ArrayList<>(payloads.size());
        for (String payload : payloads) result.add(template.substring(0, open) + payload + template.substring(close + 1));
        return result;
    }

    private static String unescape(String text) {
        if (text.indexOf('\\') < 0) return text;
        StringBuilder result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < text.length()) {
                char next = text.charAt(i + 1);
                if (next == 'r') { result.append('\r'); i++; continue; }
                if (next == 'n') { result.append('\n'); i++; continue; }
                if (next == '\\') { result.append('\\'); i++; continue; }
            }
            result.append(c);
        }
        return result.toString();
    }

    private static String clip(String text) { return text.length() > 60 ? text.substring(0, 60) : text; }
}
