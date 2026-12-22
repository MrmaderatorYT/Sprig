package com.ccs.sprig.core.proxy;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.websocket.PerMessageDeflate;
import com.ccs.sprig.core.websocket.WebSocketHandshake;
import com.ccs.sprig.core.websocket.WebSocketHub;
import com.ccs.sprig.core.websocket.WebSocketRules;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/**
 * permessage-deflate end to end through the proxy: both legs negotiate compression, the hub inflates for history
 * and rules, then deflates again. Frames are read and written by a small independent codec in this test.
 */
public class WebSocketDeflateProxyTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String WELCOME = "welcome " + "compressible text ".repeat(40);

    @Test(timeout = 25000) public void compressedMessagesAreInflatedRewrittenAndRecompressed() throws Exception {
        ProxyServer proxy = new ProxyServer(new SessionStore(), new InterceptController(), directory.newFolder("ca"), socket -> socket.isBound());
        proxy.getWebSockets().setRules(new WebSocketRules(Collections.singletonList(new WebSocketRules.Rule(true, true, false, "secret", "public", false))));
        BlockingQueue<String> originReceived = new LinkedBlockingQueue<>();
        BlockingQueue<String> originExtensions = new LinkedBlockingQueue<>();
        try (ServerSocket origin = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread server = new Thread(() -> serve(origin, originReceived, originExtensions), "deflate-origin");
            server.setDaemon(true);
            server.start();
            proxy.start(0);
            try (Socket client = new Socket("127.0.0.1", proxy.getPort())) {
                client.setSoTimeout(10000);
                String key = Base64.getEncoder().encodeToString(new byte[16]);
                String target = "http://127.0.0.1:" + origin.getLocalPort() + "/chat";
                OutputStream out = client.getOutputStream();
                out.write(("GET " + target + " HTTP/1.1\r\nHost: 127.0.0.1:" + origin.getLocalPort() + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Version: 13\r\nSec-WebSocket-Key: " + key
                        + "\r\nSec-WebSocket-Extensions: permessage-deflate; client_max_window_bits\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                InputStream in = new BufferedInputStream(client.getInputStream());
                String head = readHead(in);
                assertTrue(head, head.startsWith("HTTP/1.1 101"));
                assertTrue(head, head.contains("Sec-WebSocket-Accept: " + WebSocketHandshake.accept(key)));
                String extension = header(head, "Sec-WebSocket-Extensions");
                assertNotNull("Proxy agrees to compression with the browser", extension);
                assertTrue(extension.startsWith("permessage-deflate"));
                assertTrue("Proxy offered compression to the origin", originExtensions.poll(5, TimeUnit.SECONDS).contains("permessage-deflate"));
                try (PerMessageDeflate browser = PerMessageDeflate.forOrigin(PerMessageDeflate.parseResponse(extension))) {
                    Frame welcome = read(in);
                    assertTrue("Large welcome is recompressed for the browser", welcome.rsv1);
                    assertEquals(WELCOME, new String(browser.decompress(welcome.payload, 1 << 20), StandardCharsets.UTF_8));
                    String message = "my secret value " + "padding ".repeat(20);
                    write(out, true, 1, browser.compress(message.getBytes(StandardCharsets.UTF_8)));
                    assertEquals("Rule applied to the inflated text", message.replace("secret", "public"), originReceived.poll(5, TimeUnit.SECONDS));
                    Frame echo = read(in);
                    assertEquals(message.replace("secret", "public"), new String(echo.rsv1 ? browser.decompress(echo.payload, 1 << 20) : echo.payload, StandardCharsets.UTF_8));
                    // A compressed message split over three frames: RSV1 only on the first, continuation frames after it.
                    String second = "fragmented secret " + "chunk ".repeat(60);
                    byte[] packed = browser.compress(second.getBytes(StandardCharsets.UTF_8));
                    int one = packed.length / 3, two = 2 * packed.length / 3;
                    assertTrue(one > 0 && two > one);
                    frame(out, true, 1, Arrays.copyOfRange(packed, 0, one), true, false);
                    frame(out, false, 0, Arrays.copyOfRange(packed, one, two), true, false);
                    frame(out, false, 0, Arrays.copyOfRange(packed, two, packed.length), true, true);
                    assertEquals("Fragments are joined before inflation", second.replace("secret", "public"), originReceived.poll(5, TimeUnit.SECONDS));
                    Frame echoed = read(in);
                    assertEquals(second.replace("secret", "public"), new String(echoed.rsv1 ? browser.decompress(echoed.payload, 1 << 20) : echoed.payload, StandardCharsets.UTF_8));
                }
            }
            WebSocketHub hub = proxy.getWebSockets();
            for (int i = 0; i < 300 && hub.messages(0).size() < 5; i++) Thread.sleep(10);
            List<WebSocketHub.Message> history = hub.messages(0);
            assertTrue(history.stream().anyMatch(m -> m.opcode == 1 && new String(m.payload, StandardCharsets.UTF_8).equals(WELCOME)));
            assertTrue(history.stream().anyMatch(m -> "Rewritten".equals(m.disposition)));
        } finally { proxy.stop(); }
    }

    private static void serve(ServerSocket listener, BlockingQueue<String> received, BlockingQueue<String> extensions) {
        try (Socket socket = listener.accept()) {
            socket.setSoTimeout(10000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            String head = readHead(in);
            String offered = header(head, "Sec-WebSocket-Extensions");
            extensions.add(offered == null ? "" : offered);
            PerMessageDeflate.Offer offer = PerMessageDeflate.acceptableOffer(offered == null ? Collections.emptyList() : Collections.singletonList(offered));
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + WebSocketHandshake.accept(header(head, "Sec-WebSocket-Key"))
                    + (offer == null ? "" : "\r\nSec-WebSocket-Extensions: " + PerMessageDeflate.clientResponse(offer)) + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            if (offer == null) return;
            try (PerMessageDeflate codec = PerMessageDeflate.forClient(offer)) {
                writeServer(out, true, 1, codec.compress(WELCOME.getBytes(StandardCharsets.UTF_8)));
                for (int n = 0; n < 2; n++) {
                    Frame frame = read(in);
                    assertTrue("Proxy compresses toward the origin", frame.rsv1);
                    byte[] text = codec.decompress(frame.payload, 1 << 20);
                    received.add(new String(text, StandardCharsets.UTF_8));
                    writeServer(out, true, 1, codec.compress(text));
                }
                read(in);
            }
        } catch (IOException | AssertionError ignored) { }
    }

    // ---------------------------------------------------------------- independent minimal frame codec

    private static final class Frame { boolean rsv1; int opcode; byte[] payload; }

    private static Frame read(InputStream in) throws IOException {
        int a = one(in), b = one(in);
        Frame frame = new Frame();
        frame.rsv1 = (a & 0x40) != 0;
        frame.opcode = a & 0x0f;
        long length = b & 0x7f;
        if (length == 126) length = (one(in) << 8) | one(in);
        else if (length == 127) { length = 0; for (int i = 0; i < 8; i++) length = (length << 8) | one(in); }
        byte[] mask = null;
        if ((b & 0x80) != 0) { mask = new byte[4]; for (int i = 0; i < 4; i++) mask[i] = (byte) one(in); }
        if (length > (2 << 20)) throw new IOException("Frame too large for test");
        byte[] payload = new byte[(int) length];
        for (int i = 0; i < payload.length; i++) payload[i] = (byte) (one(in) ^ (mask == null ? 0 : mask[i & 3]));
        frame.payload = payload;
        if ((a & 0x80) == 0) throw new IOException("Test codec expects unfragmented messages");
        return frame;
    }

    private static void write(OutputStream out, boolean rsv1, int opcode, byte[] payload) throws IOException { frame(out, rsv1, opcode, payload, true, true); }
    private static void writeServer(OutputStream out, boolean rsv1, int opcode, byte[] payload) throws IOException { frame(out, rsv1, opcode, payload, false, true); }

    private static void frame(OutputStream out, boolean rsv1, int opcode, byte[] payload, boolean masked, boolean fin) throws IOException {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        wire.write((fin ? 0x80 : 0) | (rsv1 ? 0x40 : 0) | opcode);
        int maskBit = masked ? 0x80 : 0;
        if (payload.length < 126) wire.write(maskBit | payload.length);
        else if (payload.length < 65536) { wire.write(maskBit | 126); wire.write(payload.length >>> 8); wire.write(payload.length & 0xff); }
        else { wire.write(maskBit | 127); for (int i = 7; i >= 0; i--) wire.write((int) ((long) payload.length >>> (8 * i)) & 0xff); }
        byte[] mask = new byte[4];
        if (masked) { RANDOM.nextBytes(mask); wire.write(mask); }
        for (int i = 0; i < payload.length; i++) wire.write(payload[i] ^ (masked ? mask[i & 3] : 0));
        out.write(wire.toByteArray());
        out.flush();
    }

    private static int one(InputStream in) throws IOException { int n = in.read(); if (n < 0) throw new EOFException(); return n; }

    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int c = one(in);
            head.write(c);
            matched = (c == '\r' && (matched == 0 || matched == 2)) || (c == '\n' && (matched == 1 || matched == 3)) ? matched + 1 : 0;
            if (head.size() > 65536) throw new IOException("Head too large");
        }
        return head.toString("ISO-8859-1");
    }

    private static String header(String head, String name) {
        for (String line : head.split("\r\n")) { int c = line.indexOf(':'); if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) return line.substring(c + 1).trim(); }
        return null;
    }
}
