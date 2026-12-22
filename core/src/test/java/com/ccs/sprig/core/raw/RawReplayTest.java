package com.ccs.sprig.core.raw;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.proxy.ProxyServer;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http2.DefaultHttp2HeadersDecoder;
import io.netty.handler.codec.http2.Http2Headers;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Local fixtures only: the explicit raw and parallel paths must send what was written, and only there. */
public class RawReplayTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private ProxyServer proxy;
    private SessionStore store;

    @Before public void setUp() throws Exception {
        store = new SessionStore();
        proxy = new ProxyServer(store, new InterceptController(), temporary.newFolder("ca"), socket -> true);
    }

    @After public void tearDown() { proxy.stop(); }

    @Test(timeout = 20000) public void rawHttp1BytesReachTheOriginUnchangedWhileTheNormalEditorStaysStrict() throws Exception {
        byte[] attack = ("POST / HTTP/1.1\r\nHost: fixture.test\r\nContent-Length: 6\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\nG").getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream seen = new ByteArrayOutputStream();
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            Thread origin = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    InputStream input = socket.getInputStream();
                    byte[] buffer = new byte[attack.length];
                    new DataInputStream(input).readFully(buffer);
                    seen.write(buffer);
                    OutputStream output = socket.getOutputStream();
                    output.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
                    output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    output.flush();
                } catch (IOException ignored) { }
            });
            origin.start();
            String url = "http://127.0.0.1:" + server.getLocalPort() + "/";
            ProxyServer.RawReply reply = proxy.replayRaw(url, attack, "HTTP/1.1");
            origin.join(5000);
            assertArrayEquals(attack, seen.toByteArray());
            assertEquals(200, reply.exchange.status);
            assertEquals("ok", new String(reply.exchange.responseBody, StandardCharsets.US_ASCII));
            assertTrue(new String(reply.surplus, StandardCharsets.US_ASCII).startsWith("HTTP/1.1 404"));
            assertEquals(attack.length, reply.sentBytes);
            assertTrue(reply.exchange.requestHeaders.contains("Transfer-Encoding: chunked"));
            try { proxy.replay(url, attack, "HTTP/1.1"); fail("normal Repeater must keep rejecting ambiguous framing"); }
            catch (IOException expected) { assertTrue(expected.getMessage().contains("Ambiguous")); }
        }
    }

    @Test(timeout = 20000) public void rawModeRequiresAnExplicitProtocolAndBoundedGroups() throws Exception {
        byte[] request = "GET / HTTP/1.1\r\nHost: fixture.test\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
        try { proxy.replayRaw("http://127.0.0.1:9/", request, "AUTO"); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("explicit")); }
        try { proxy.replayGroup("http://127.0.0.1:9/", Collections.nCopies(Http2Burst.MAX_REQUESTS + 1, request), "HTTP/2", false, false); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("1 to " + Http2Burst.MAX_REQUESTS)); }
        try { proxy.replayGroup("http://127.0.0.1:9/", Collections.singletonList(request), "HTTP/3", false, false); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("HTTP/1.1 and HTTP/2 only")); }
        try (ServerSocket server = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            try { proxy.replayGroup("http://127.0.0.1:" + server.getLocalPort() + "/", Collections.nCopies(ProxyServer.HTTP1_GROUP_LIMIT + 1, request), "HTTP/1.1", false, false); fail(); }
            catch (IOException expected) { assertTrue(expected.getMessage().contains("at most " + ProxyServer.HTTP1_GROUP_LIMIT)); }
        }
    }

    @Test(timeout = 20000) public void rawHttp2KeepsForbiddenHeadersLineBreaksAndBody() throws Exception {
        byte[] raw = ("POST /upload HTTP/2\r\nHost: alternate.test\r\nContent-Length: 0\r\nTransfer-Encoding: chunked\r\n"
                + "Foo: bar\\r\\nInjected: yes\r\n:path: /override\r\n\r\n0\r\n\r\nSMUGGLED").getBytes(StandardCharsets.ISO_8859_1);
        try (H2Fixture origin = new H2Fixture()) {
            ProxyServer.RawReply reply = proxy.replayRaw("http://127.0.0.1:" + origin.port() + "/", raw, "HTTP/2");
            assertEquals("", reply.exchange.error);
            assertEquals(200, reply.exchange.status);
            assertEquals("HTTP/2", reply.exchange.upstreamProtocol);
            List<String[]> headers = origin.headers.get(1);
            assertEquals("POST", value(headers, ":method"));
            assertEquals("/override", value(headers, ":path"));
            assertEquals("alternate.test", value(headers, ":authority"));
            assertEquals("http", value(headers, ":scheme"));
            assertEquals("0", value(headers, "content-length"));
            assertEquals("chunked", value(headers, "transfer-encoding"));
            assertEquals("bar\r\nInjected: yes", value(headers, "foo"));
            assertNull(value(headers, "host"));
            assertEquals("0\r\n\r\nSMUGGLED", origin.bodies.get(1).toString("ISO-8859-1"));
            assertTrue(reply.exchange.url.startsWith("http://127.0.0.1:"));
            assertEquals(1, store.snapshot().size());
        }
    }

    @Test(timeout = 20000) public void http2GroupReleasesEveryFinalFrameInOneWrite() throws Exception {
        try (H2Fixture origin = new H2Fixture(); Socket socket = new Socket(InetAddress.getLoopbackAddress(), origin.port())) {
            List<byte[]> writes = new ArrayList<>();
            OutputStream recording = new FilterOutputStream(socket.getOutputStream()) {
                @Override public void write(byte[] bytes, int offset, int length) throws IOException { writes.add(Arrays.copyOfRange(bytes, offset, offset + length)); out.write(bytes, offset, length); }
            };
            List<Http2Burst.Request> requests = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                byte[] body = i == 2 ? "abc".getBytes(StandardCharsets.US_ASCII) : new byte[0];
                requests.add(new Http2Burst.Request(Arrays.asList(new String[]{":method", i == 2 ? "POST" : "GET"}, new String[]{":scheme", "http"},
                        new String[]{":authority", "fixture.test"}, new String[]{":path", "/" + i}), body));
            }
            socket.setSoTimeout(10000);
            List<Http2Burst.Result> results = Http2Burst.send(socket.getInputStream(), recording, requests, false);
            assertEquals(5, results.size());
            for (int i = 0; i < 5; i++) {
                assertEquals("", results.get(i).error);
                assertEquals(200, results.get(i).status);
                assertEquals(Integer.toString(2 * i + 1), new String(results.get(i).body, StandardCharsets.US_ASCII));
            }
            assertEquals("abc", origin.bodies.get(5).toString("US-ASCII"));
            assertEquals("connection opening, prepared requests, one release write", 3, writes.size());
            for (int[] frame : frames(writes.get(1))) assertEquals("nothing may complete a stream before the release", 0, frame[1] & 1 & (frame[0] <= 1 ? 1 : 0));
            List<int[]> release = frames(writes.get(2));
            assertEquals(5, release.size());
            for (int i = 0; i < 5; i++) {
                assertEquals(0, release.get(i)[0]);
                assertEquals(1, release.get(i)[1]);
                assertEquals(2 * i + 1, release.get(i)[2]);
                assertEquals(i == 2 ? 1 : 0, release.get(i)[3]);
            }
            // The origin saw every request head before any request completed.
            int firstEnd = origin.order.indexOf("END");
            assertEquals(5, origin.order.subList(0, firstEnd).stream().filter("HEADERS"::equals).count());
        }
    }

    @Test(timeout = 20000) public void normalizedGroupOverHttp2UsesStrictHeadersAndRecordsEachExchange() throws Exception {
        byte[] request = "POST /coupon HTTP/1.1\r\nHost: ignored.test\r\nConnection: keep-alive\r\nContent-Type: text/plain\r\n\r\ncode".getBytes(StandardCharsets.US_ASCII);
        try (H2Fixture origin = new H2Fixture()) {
            int port = origin.port();
            List<Exchange> exchanges = proxy.replayGroup("http://127.0.0.1:" + port + "/", Collections.nCopies(4, request), "HTTP/2", false, false);
            assertEquals(4, exchanges.size());
            for (Exchange exchange : exchanges) { assertEquals("", exchange.error); assertEquals(200, exchange.status); assertEquals("HTTP/2", exchange.upstreamProtocol); }
            for (int id = 1; id <= 7; id += 2) {
                List<String[]> headers = origin.headers.get(id);
                assertEquals("127.0.0.1:" + port, value(headers, ":authority"));
                assertEquals("/coupon", value(headers, ":path"));
                assertEquals("4", value(headers, "content-length"));
                assertNull(value(headers, "connection"));
                assertEquals("code", origin.bodies.get(id).toString("US-ASCII"));
            }
            assertEquals(4, store.snapshot().size());
        }
    }

    @Test(timeout = 20000) public void http1GroupWithholdsEachLastByteUntilEveryConnectionIsReady() throws Exception {
        int count = 6;
        AtomicInteger accepted = new AtomicInteger();
        List<Integer> acceptedWhenComplete = new CopyOnWriteArrayList<>();
        List<String> hosts = new CopyOnWriteArrayList<>();
        try (ServerSocket server = new ServerSocket(0, 16, InetAddress.getLoopbackAddress())) {
            Thread acceptor = new Thread(() -> {
                for (int i = 0; i < count; i++) {
                    try {
                        Socket socket = server.accept();
                        accepted.incrementAndGet();
                        new Thread(() -> {
                            try (Socket connection = socket) {
                                ByteArrayOutputStream head = new ByteArrayOutputStream();
                                InputStream input = connection.getInputStream();
                                while (!head.toString("US-ASCII").endsWith("\r\n\r\n")) { int b = input.read(); if (b < 0) return; head.write(b); }
                                acceptedWhenComplete.add(accepted.get());
                                hosts.add(head.toString("US-ASCII"));
                                connection.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".getBytes(StandardCharsets.US_ASCII));
                                connection.getOutputStream().flush();
                            } catch (IOException ignored) { }
                        }).start();
                    } catch (IOException closed) { return; }
                }
            });
            acceptor.start();
            int port = server.getLocalPort();
            byte[] request = "GET /race HTTP/1.1\r\nHost: other.test\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
            List<Exchange> exchanges = proxy.replayGroup("http://127.0.0.1:" + port + "/", Collections.nCopies(count, request), "AUTO", false, true);
            assertEquals(count, exchanges.size());
            for (Exchange exchange : exchanges) { assertEquals("", exchange.error); assertEquals(200, exchange.status); }
            assertEquals(count, acceptedWhenComplete.size());
            for (int seen : acceptedWhenComplete) assertEquals("no request may complete before all connections are open", count, seen);
            for (String head : hosts) { assertTrue(head.contains("Host: other.test\r\n")); assertTrue(head.contains("Connection: close\r\n")); }
        }
    }

    private static String value(List<String[]> headers, String name) { for (String[] header : headers) if (header[0].equals(name)) return header[1]; return null; }

    /** {type, flags, stream, length} for each frame in a write that holds whole frames. */
    private static List<int[]> frames(byte[] bytes) {
        List<int[]> result = new ArrayList<>();
        for (int p = 0; p < bytes.length; ) {
            int length = ((bytes[p] & 255) << 16) | ((bytes[p + 1] & 255) << 8) | (bytes[p + 2] & 255);
            int stream = ((bytes[p + 5] & 127) << 24) | ((bytes[p + 6] & 255) << 16) | ((bytes[p + 7] & 255) << 8) | (bytes[p + 8] & 255);
            result.add(new int[]{bytes[p + 3] & 255, bytes[p + 4] & 255, stream, length});
            p += 9 + length;
        }
        return result;
    }

    /** Cleartext prior-knowledge HTTP/2 origin that records what arrives without validating it. */
    private static final class H2Fixture implements Closeable {
        final ServerSocket server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
        final Map<Integer, List<String[]>> headers = new ConcurrentHashMap<>();
        final Map<Integer, ByteArrayOutputStream> bodies = new ConcurrentHashMap<>();
        final List<String> order = new CopyOnWriteArrayList<>();
        private final Thread thread;

        H2Fixture() throws IOException {
            thread = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    DataInputStream input = new DataInputStream(socket.getInputStream());
                    OutputStream output = socket.getOutputStream();
                    input.readFully(new byte[24]);
                    output.write(new byte[]{0, 0, 0, 4, 0, 0, 0, 0, 0});
                    output.flush();
                    DefaultHttp2HeadersDecoder decoder = new DefaultHttp2HeadersDecoder(false);
                    for (;;) {
                        byte[] head = new byte[9];
                        input.readFully(head);
                        int length = ((head[0] & 255) << 16) | ((head[1] & 255) << 8) | (head[2] & 255), type = head[3] & 255, flags = head[4] & 255;
                        int id = ((head[5] & 127) << 24) | ((head[6] & 255) << 16) | ((head[7] & 255) << 8) | (head[8] & 255);
                        byte[] payload = new byte[length];
                        input.readFully(payload);
                        if (type == 1) {
                            Http2Headers decoded = decoder.decodeHeaders(id, Unpooled.wrappedBuffer(payload));
                            List<String[]> list = new ArrayList<>();
                            for (Map.Entry<CharSequence, CharSequence> entry : decoded) list.add(new String[]{entry.getKey().toString(), entry.getValue().toString()});
                            headers.put(id, list);
                            bodies.put(id, new ByteArrayOutputStream());
                            order.add("HEADERS");
                        } else if (type == 0) bodies.get(id).write(payload);
                        if ((type == 0 || type == 1) && (flags & 1) != 0) {
                            order.add("END");
                            byte[] body = Integer.toString(id).getBytes(StandardCharsets.US_ASCII);
                            ByteArrayOutputStream reply = new ByteArrayOutputStream();
                            reply.write(new byte[]{0, 0, 1, 1, 4, (byte) (id >>> 24), (byte) (id >>> 16), (byte) (id >>> 8), (byte) id, (byte) 0x88});
                            reply.write(new byte[]{0, 0, (byte) body.length, 0, 1, (byte) (id >>> 24), (byte) (id >>> 16), (byte) (id >>> 8), (byte) id});
                            reply.write(body);
                            output.write(reply.toByteArray());
                            output.flush();
                        }
                    }
                } catch (Exception closed) { /* client finished */ }
            });
            thread.start();
        }

        int port() { return server.getLocalPort(); }

        @Override public void close() throws IOException { server.close(); thread.interrupt(); }
    }
}
