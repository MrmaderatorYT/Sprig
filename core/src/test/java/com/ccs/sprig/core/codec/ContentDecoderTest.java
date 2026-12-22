package com.ccs.sprig.core.codec;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class ContentDecoderTest {
    private static final String BROTLI_FIXTURE = "H00EAETdlupDeSiKJRnSL1cPB2WomItM1GBVXKwbPkixTjh1/+fCEgUrq4edFfIWtykIt8w=";

    private static byte[] gzip(byte[] plain) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) { gzip.write(plain); }
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] plain, boolean raw) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, raw);
        try (DeflaterOutputStream stream = new DeflaterOutputStream(out, deflater)) { stream.write(plain); }
        finally { deflater.end(); }
        return out.toByteArray();
    }

    private static String brotliPlain() {
        StringBuilder text = new StringBuilder("Sprig brotli fixture: ");
        for (int i = 0; i < 40; i++) text.append("token=alpha-bravo-charlie; ");
        return text.toString();
    }

    @Test public void identityAndMissingEncodingKeepTheWireBytes() {
        byte[] wire = "plain".getBytes(StandardCharsets.UTF_8);
        ContentDecoder.Result missing = ContentDecoder.decode(null, wire, 1024);
        assertSame(wire, missing.body); assertFalse(missing.decoded); assertTrue(missing.complete); assertEquals("", missing.encoding);
        ContentDecoder.Result identity = ContentDecoder.decode(" Identity ", wire, 1024);
        assertSame(wire, identity.body); assertFalse(identity.decoded);
    }

    @Test public void decodesGzipBothDeflateFramingsAndBrotli() throws Exception {
        byte[] plain = "{\"session\":\"value\",\"items\":[1,2,3]}".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(plain, ContentDecoder.decode("gzip", gzip(plain), 4096).body);
        assertArrayEquals(plain, ContentDecoder.decode("X-GZIP", gzip(plain), 4096).body);
        assertArrayEquals(plain, ContentDecoder.decode("deflate", deflate(plain, false), 4096).body);
        assertArrayEquals(plain, ContentDecoder.decode("deflate", deflate(plain, true), 4096).body);
        ContentDecoder.Result brotli = ContentDecoder.decode("br", Base64.getDecoder().decode(BROTLI_FIXTURE), 4096);
        assertTrue(brotli.decoded); assertTrue(brotli.complete);
        assertEquals(brotliPlain(), new String(brotli.body, StandardCharsets.UTF_8));
    }

    @Test public void stackedCodingsAreRemovedInReverseOrder() throws Exception {
        byte[] plain = "layered body".getBytes(StandardCharsets.UTF_8);
        byte[] wire = gzip(deflate(plain, false));
        ContentDecoder.Result result = ContentDecoder.decode("deflate, gzip", wire, 4096);
        assertArrayEquals(plain, result.body); assertEquals("deflate, gzip", result.encoding); assertTrue(result.complete);
    }

    @Test public void decompressionBombStopsAtTheLimitAndIsFlagged() throws Exception {
        byte[] bomb = gzip(new byte[3 * 1024 * 1024]);
        assertTrue("fixture must be a high-ratio stream", bomb.length < 16 * 1024);
        ContentDecoder.Result result = ContentDecoder.decode("gzip", bomb, 64 * 1024);
        assertEquals(64 * 1024, result.body.length);
        assertTrue(result.decoded); assertFalse(result.complete); assertTrue(result.note.contains("limit"));
    }

    @Test public void truncatedCaptureYieldsFlaggedPartialOutput() throws Exception {
        byte[] plain = new byte[200_000];
        new java.util.Random(7).nextBytes(plain);
        for (int i = 0; i < plain.length; i += 3) plain[i] = 'a';
        byte[] wire = gzip(plain);
        ContentDecoder.Result result = ContentDecoder.decode("gzip", Arrays.copyOf(wire, wire.length / 2), 1024 * 1024);
        assertTrue(result.decoded); assertFalse(result.complete);
        assertTrue(result.body.length > 0 && result.body.length < plain.length);
        assertArrayEquals(Arrays.copyOf(plain, result.body.length), result.body);
    }

    @Test public void corruptUnsupportedAndExcessiveCodingsNeverThrow() {
        byte[] wire = "not compressed at all".getBytes(StandardCharsets.UTF_8);
        for (String coding : new String[]{"gzip", "deflate", "br"}) {
            ContentDecoder.Result corrupt = ContentDecoder.decode(coding, wire, 4096);
            assertFalse(coding, corrupt.complete); assertFalse(coding, corrupt.note.isEmpty());
        }
        ContentDecoder.Result zstd = ContentDecoder.decode("zstd", wire, 4096);
        assertSame(wire, zstd.body); assertFalse(zstd.decoded); assertFalse(zstd.complete); assertTrue(zstd.note.contains("zstd"));
        ContentDecoder.Result many = ContentDecoder.decode("gzip,gzip,gzip,gzip", wire, 4096);
        assertSame(wire, many.body); assertFalse(many.decoded); assertFalse(many.complete);
    }

    @Test public void limitsAreValidated() {
        try { ContentDecoder.decode("gzip", new byte[1], 0); fail(); } catch (IllegalArgumentException expected) { }
        try { ContentDecoder.decode("gzip", new byte[1], ContentDecoder.MAX_DECODED + 1); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void headerLookupIsCaseInsensitiveJoinsRepeatsAndStopsAtTheBody() {
        String head = "HTTP/1.1 200 OK\r\ncontent-encoding: deflate\r\nContent-Type: text/html\r\nCONTENT-ENCODING:  gzip \r\n\r\nContent-Encoding: br\r\n";
        assertEquals("deflate,gzip", ContentDecoder.contentEncoding(head));
        assertEquals("", ContentDecoder.contentEncoding("HTTP/1.1 200 OK\r\nX-Content-Encoding: gzip\r\n\r\n"));
        assertEquals("", ContentDecoder.contentEncoding(null));
    }
}
