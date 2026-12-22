package com.ccs.sprig.core.websocket;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Random;
import java.util.zip.Deflater;
import org.junit.Test;
import static org.junit.Assert.*;

public class PerMessageDeflateTest {
    private static final int LIMIT = 1024 * 1024;

    @Test public void decodesRfc7692Example() throws Exception {
        try (PerMessageDeflate origin = PerMessageDeflate.forOrigin(PerMessageDeflate.parseResponse("permessage-deflate"))) {
            byte[] hello = {(byte) 0xf2, 0x48, (byte) 0xcd, (byte) 0xc9, (byte) 0xc9, 0x07, 0x00};
            assertEquals("Hello", new String(origin.decompress(hello, LIMIT), StandardCharsets.UTF_8));
            // Context takeover: the same message compressed again with the shared window.
            byte[] again = {(byte) 0xf2, 0x00, 0x11, 0x00, 0x00};
            assertEquals("Hello", new String(origin.decompress(again, LIMIT), StandardCharsets.UTF_8));
        }
    }

    @Test public void roundTripsBothDirectionsWithContextTakeover() throws Exception {
        PerMessageDeflate.Offer offer = PerMessageDeflate.acceptableOffer(Collections.singletonList("permessage-deflate; client_max_window_bits"));
        assertNotNull(offer);
        Random random = new Random(1);
        try (PerMessageDeflate proxyToBrowser = PerMessageDeflate.forClient(offer);
             PerMessageDeflate browser = PerMessageDeflate.forOrigin(PerMessageDeflate.parseResponse(PerMessageDeflate.clientResponse(offer)))) {
            for (int i = 0; i < 50; i++) {
                byte[] message = ("{\"seq\":" + i + ",\"data\":\"" + "abc".repeat(random.nextInt(2000)) + "\"}").getBytes(StandardCharsets.UTF_8);
                assertArrayEquals(message, browser.decompress(proxyToBrowser.compress(message), LIMIT));
                assertArrayEquals(message, proxyToBrowser.decompress(browser.compress(message), LIMIT));
            }
            byte[] large = new byte[300_000];
            random.nextBytes(large);
            assertArrayEquals("Incompressible input larger than the deflate buffer", large, browser.decompress(proxyToBrowser.compress(large), LIMIT));
        }
    }

    @Test public void decompressionBombIsRejected() throws Exception {
        Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
        deflater.setInput(new byte[4 * 1024 * 1024]);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int n;
        do { n = deflater.deflate(buffer, 0, buffer.length, Deflater.SYNC_FLUSH); out.write(buffer, 0, n); } while (n == buffer.length);
        deflater.end();
        byte[] bomb = out.toByteArray();
        assertTrue(bomb.length < 20_000);
        try (PerMessageDeflate origin = PerMessageDeflate.forOrigin(PerMessageDeflate.parseResponse("permessage-deflate"))) {
            origin.decompress(Arrays.copyOf(bomb, bomb.length - 4), LIMIT);
            fail("Expanded past the limit");
        } catch (WebSocketFrames.ProtocolException expected) {
            assertEquals(1009, expected.closeCode);
        }
    }

    @Test public void negotiationIsStrict() throws Exception {
        assertNull(PerMessageDeflate.acceptableOffer(Collections.singletonList("permessage-deflate; server_max_window_bits=10")));
        assertNull(PerMessageDeflate.acceptableOffer(Collections.singletonList("permessage-deflate; unknown=1")));
        assertNull(PerMessageDeflate.acceptableOffer(Collections.singletonList("x-webkit-deflate-frame")));
        assertNotNull(PerMessageDeflate.acceptableOffer(Collections.singletonList("x-other, permessage-deflate; server_no_context_takeover")));
        for (String bad : new String[]{"permessage-deflate; client_max_window_bits=10", "permessage-deflate; server_max_window_bits=7", "permessage-deflate; server_max_window_bits=16", "permessage-deflate; bogus", "other"}) {
            try { PerMessageDeflate.parseResponse(bad); fail(bad); } catch (java.io.IOException expected) { }
        }
        // RFC 7692 7.1.2.1: the server may announce a smaller window it will use; a 15-bit inflater decodes it.
        assertEquals(9, PerMessageDeflate.parseResponse("permessage-deflate; server_max_window_bits=9").serverMaxWindowBits);
        PerMessageDeflate.Agreement agreement = PerMessageDeflate.parseResponse("permessage-deflate; server_no_context_takeover; client_no_context_takeover");
        assertTrue(agreement.serverNoContextTakeover);
        assertTrue(agreement.clientNoContextTakeover);
    }
}
