package com.ccs.sprig.core.codec;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import org.brotli.dec.BrotliInputStream;

/**
 * Bounded Content-Encoding decoding for inspection only. Captured wire bytes are never modified;
 * callers receive a separate decoded view together with explicit completeness information.
 */
public final class ContentDecoder {
    /** Largest decoded view any caller may request. */
    public static final int MAX_DECODED = 4 * 1024 * 1024;
    private static final int MAX_LAYERS = 3;

    private ContentDecoder() { }

    public static final class Result {
        /** Decoded bytes, or the unchanged wire bytes when {@link #decoded} is false. */
        public final byte[] body;
        /** Normalized encoding chain in header order, empty for identity. */
        public final String encoding;
        /** True when {@link #body} differs from the wire representation. */
        public final boolean decoded;
        /** False when the limit, a truncated capture or corrupt data ended decoding early. */
        public final boolean complete;
        /** Empty, or a short reason for an incomplete or skipped decode. */
        public final String note;

        Result(byte[] body, String encoding, boolean decoded, boolean complete, String note) {
            this.body = body; this.encoding = encoding; this.decoded = decoded; this.complete = complete; this.note = note;
        }
    }

    /** Reads every Content-Encoding header of an HTTP/1 style head; repeated headers are joined in order. */
    public static String contentEncoding(String headText) {
        if (headText == null || headText.isEmpty()) return "";
        StringBuilder joined = new StringBuilder();
        int start = 0, length = headText.length();
        while (start < length) {
            int end = headText.indexOf('\n', start);
            if (end < 0) end = length;
            int lineEnd = end > start && headText.charAt(end - 1) == '\r' ? end - 1 : end;
            if (lineEnd == start && start != 0) break;
            if (lineEnd - start > 17 && headText.regionMatches(true, start, "Content-Encoding:", 0, 17)) {
                String value = headText.substring(start + 17, lineEnd).trim();
                if (!value.isEmpty()) { if (joined.length() > 0) joined.append(','); joined.append(value); }
            }
            start = end + 1;
        }
        return joined.toString();
    }

    public static Result decodeMessage(String headText, byte[] body, int limit) {
        return decode(contentEncoding(headText), body, limit);
    }

    /**
     * @param contentEncoding raw header value, for example {@code gzip} or {@code deflate, br}
     * @param limit maximum decoded size in bytes, 1..{@link #MAX_DECODED}
     */
    public static Result decode(String contentEncoding, byte[] body, int limit) {
        if (limit < 1 || limit > MAX_DECODED) throw new IllegalArgumentException("Decode limit must be between 1 byte and 4 MiB");
        byte[] wire = body == null ? new byte[0] : body;
        List<String> layers = new ArrayList<>();
        if (contentEncoding != null) for (String token : contentEncoding.split(",")) {
            String name = token.trim().toLowerCase(Locale.ROOT);
            if (name.isEmpty() || name.equals("identity")) continue;
            if (name.equals("x-gzip")) name = "gzip";
            layers.add(name);
        }
        if (layers.isEmpty()) return new Result(wire, "", false, true, "");
        String chain = String.join(", ", layers);
        if (layers.size() > MAX_LAYERS) return new Result(wire, chain, false, false, "More than " + MAX_LAYERS + " content codings are not decoded");
        for (String layer : layers) if (!(layer.equals("gzip") || layer.equals("deflate") || layer.equals("br")))
            return new Result(wire, chain, false, false, "Unsupported Content-Encoding: " + clip(layer));
        if (wire.length == 0) return new Result(wire, chain, false, true, "");
        byte[] current = wire;
        boolean complete = true;
        String note = "";
        // Codings are listed in the order they were applied, so they are removed last to first.
        for (int index = layers.size() - 1; index >= 0; index--) {
            Layer decoded = inflate(layers.get(index), current, limit);
            current = decoded.bytes;
            if (!decoded.complete) { complete = false; if (note.isEmpty()) note = decoded.note; }
        }
        return new Result(current, chain, true, complete, note);
    }

    private static final class Layer {
        final byte[] bytes; final boolean complete; final String note;
        Layer(byte[] bytes, boolean complete, String note) { this.bytes = bytes; this.complete = complete; this.note = note; }
    }

    private static Layer inflate(String coding, byte[] source, int limit) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(Math.min(limit, Math.max(256, source.length * 2)));
        Inflater inflater = null;
        InputStream input = null;
        try {
            ByteArrayInputStream raw = new ByteArrayInputStream(source);
            if (coding.equals("gzip")) input = new GZIPInputStream(raw, 8192);
            else if (coding.equals("br")) input = new BrotliInputStream(raw, 8192);
            else {
                // RFC 9110 "deflate" is the zlib container, but some origins send a bare DEFLATE stream.
                inflater = new Inflater(!looksLikeZlib(source));
                input = new InflaterInputStream(raw, inflater, 8192);
            }
            byte[] buffer = new byte[8192];
            for (;;) {
                int count = input.read(buffer);
                if (count < 0) return new Layer(output.toByteArray(), true, "");
                if (count > limit - output.size()) {
                    output.write(buffer, 0, limit - output.size());
                    return new Layer(output.toByteArray(), false, "Decoded body exceeds the " + limit + " byte inspection limit");
                }
                output.write(buffer, 0, count);
            }
        } catch (IOException | RuntimeException failure) {
            // A truncated capture or corrupt stream still yields the bytes decoded so far.
            return new Layer(output.toByteArray(), false, "Incomplete or invalid " + coding + " data");
        } finally {
            if (input != null) try { input.close(); } catch (IOException ignored) { }
            if (inflater != null) inflater.end();
        }
    }

    private static boolean looksLikeZlib(byte[] source) {
        if (source.length < 2) return true;
        int first = source[0] & 255, second = source[1] & 255;
        return (first & 0x0f) == 8 && (first >>> 4) <= 7 && ((first << 8) | second) % 31 == 0;
    }

    private static String clip(String value) { return value.length() <= 32 ? value : value.substring(0, 32); }
}
