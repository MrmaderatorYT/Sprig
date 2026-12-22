package com.ccs.sprig.core.proxy;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.rules.MatchReplaceRule;
import com.ccs.sprig.core.rules.MatchReplaceRules;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.zip.GZIPOutputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Rules must change message content only: routing, framing and out-of-scope traffic stay untouched. */
public class MatchReplaceProxyTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private SessionStore store;
    private ProxyServer proxy;
    private EchoOrigin origin;

    @Before public void start() throws Exception {
        store = new SessionStore();
        proxy = new ProxyServer(store, new InterceptController(), temporary.newFolder("ca"), socket -> true);
        proxy.start(0);
        origin = new EchoOrigin();
    }

    @After public void stop() throws Exception { proxy.stop(); origin.close(); }

    private static MatchReplaceRule rule(MatchReplaceRule.Target target, boolean regex, String match, String replacement) {
        return new MatchReplaceRule(target, true, regex, match, replacement, "", "");
    }

    private HttpCodec.Message exchange(String request) throws IOException {
        try (Socket client = new Socket(InetAddress.getByName("127.0.0.1"), proxy.getPort())) {
            client.setSoTimeout(10000);
            client.getOutputStream().write(request.getBytes(StandardCharsets.ISO_8859_1));
            client.getOutputStream().flush();
            return HttpCodec.readResponse(client.getInputStream(), "GET");
        }
    }

    private Exchange awaitRecorded() throws InterruptedException {
        for (int i = 0; i < 200 && store.size() == 0; i++) Thread.sleep(10);
        assertEquals(1, store.size());
        return store.snapshot().get(0);
    }

    @Test(timeout = 20000) public void requestAndCompressedResponseAreRewrittenWithConsistentFraming() throws Exception {
        proxy.setMatchReplaceRules(new MatchReplaceRules(Arrays.asList(
                rule(MatchReplaceRule.Target.REQUEST_HEADER, true, "^X-Role: .*$", "X-Role: admin"),
                rule(MatchReplaceRule.Target.REQUEST_HEADER, false, "", "Transfer-Encoding: chunked"),
                rule(MatchReplaceRule.Target.RESPONSE_BODY, false, "X-Role: admin", "ROLE-WAS-REWRITTEN"),
                rule(MatchReplaceRule.Target.RESPONSE_HEADER, false, "", "Transfer-Encoding: chunked"))));
        HttpCodec.Message response = exchange("GET http://127.0.0.1:" + origin.port() + "/gzip HTTP/1.1\r\nHost: ignored\r\nX-Role: user\r\nConnection: close\r\n\r\n");
        String body = new String(response.body, StandardCharsets.ISO_8859_1);
        assertTrue(body, body.contains("ROLE-WAS-REWRITTEN"));
        assertFalse("origin must not receive a rule-injected framing header", body.toLowerCase().contains("transfer-encoding"));
        assertNull("a rewritten body is forwarded as identity", response.header("Content-Encoding"));
        assertNull("client framing stays Content-Length based", response.header("Transfer-Encoding"));
        assertEquals(Integer.toString(response.body.length), response.header("Content-Length"));
        Exchange recorded = awaitRecorded();
        assertTrue("history shows the request as sent", recorded.requestHeaders.contains("X-Role: admin"));
        assertTrue(new String(recorded.responseBody, StandardCharsets.ISO_8859_1).contains("ROLE-WAS-REWRITTEN"));
        assertEquals(1, proxy.getMatchReplaceRules().hits(0));
        assertEquals(1, proxy.getMatchReplaceRules().hits(2));
    }

    @Test(timeout = 20000) public void onlyTheEmbedderPackageRequestedWithHeaderIsRemoved() throws Exception {
        proxy.setEmbedderPackage("com.ccs.sprig");
        String base = "http://127.0.0.1:" + origin.port();
        String own = new String(exchange("GET " + base + "/own HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Requested-With: com.ccs.sprig\r\nX-Other: kept\r\nConnection: close\r\n\r\n").body, StandardCharsets.ISO_8859_1);
        assertFalse(own, own.toLowerCase(java.util.Locale.ROOT).contains("x-requested-with"));
        assertTrue(own, own.contains("X-Other: kept"));
        String ajax = new String(exchange("GET " + base + "/ajax HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Requested-With: XMLHttpRequest\r\nConnection: close\r\n\r\n").body, StandardCharsets.ISO_8859_1);
        assertTrue(ajax, ajax.contains("X-Requested-With: XMLHttpRequest"));
    }

    @Test(timeout = 20000) public void stoppingTheProxyDoesNotRecordItsIdleConnectionsAsErrors() throws Exception {
        try (Socket idle = new Socket(InetAddress.getByName("127.0.0.1"), proxy.getPort())) {
            idle.getOutputStream().write("GET http://127.0.0.1:".getBytes(StandardCharsets.US_ASCII));
            idle.getOutputStream().flush();
            Thread.sleep(300);
            proxy.stop();
            Thread.sleep(700);
        }
        for (Exchange recorded : store.snapshot()) assertNotEquals(recorded.error, "ERROR", recorded.method);
    }

    @Test(timeout = 20000) public void refusedConnectHostIsRejectedWithoutUpstreamContactOrHistory() throws Exception {
        proxy.setRefusedConnectHosts(Collections.singleton("Service.Refused.Invalid"));
        try (Socket client = new Socket(InetAddress.getByName("127.0.0.1"), proxy.getPort())) {
            client.setSoTimeout(10000);
            client.getOutputStream().write("CONNECT service.refused.invalid:443 HTTP/1.1\r\nHost: service.refused.invalid:443\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
            assertEquals(403, HttpCodec.readHead(client.getInputStream()).status());
        }
        Thread.sleep(300);
        assertTrue(store.snapshot().isEmpty());
        assertEquals(0, origin.requests);
        // Hosts that are not listed still get a tunnel.
        try (Socket client = new Socket(InetAddress.getByName("127.0.0.1"), proxy.getPort())) {
            client.setSoTimeout(10000);
            client.getOutputStream().write(("CONNECT 127.0.0.1:" + origin.port() + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            client.getOutputStream().flush();
            assertEquals(200, HttpCodec.readHead(client.getInputStream()).status());
        }
    }

    @Test(timeout = 20000) public void rewritingHostNeverChangesTheConnectedOrigin() throws Exception {
        proxy.setMatchReplaceRules(new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.REQUEST_HEADER, true, "^Host: .*$", "Host: attacker.invalid"))));
        try (Socket client = new Socket(InetAddress.getByName("127.0.0.1"), proxy.getPort())) {
            client.setSoTimeout(10000);
            OutputStream output = client.getOutputStream();
            output.write(("CONNECT 127.0.0.1:" + origin.port() + " HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            output.flush();
            assertEquals(200, HttpCodec.readHead(client.getInputStream()).status());
            output.write("GET /pinned HTTP/1.1\r\nHost: fixture.test\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            output.flush();
            HttpCodec.Message response = HttpCodec.readResponse(client.getInputStream(), "GET");
            assertEquals(200, response.status());
            assertTrue(new String(response.body, StandardCharsets.ISO_8859_1).contains("GET /pinned HTTP/1.1"));
        }
        assertEquals("the pinned origin received the rewritten header", "attacker.invalid", origin.lastHost);
        assertEquals(1, origin.requests);
        assertTrue(awaitRecorded().url.contains("/pinned"));
    }

    @Test(timeout = 20000) public void outOfScopeHostsAndRepeaterRequestsAreNotRewritten() throws Exception {
        proxy.setMatchReplaceRules(new MatchReplaceRules(Collections.singletonList(
                rule(MatchReplaceRule.Target.REQUEST_HEADER, false, "", "X-Injected: yes"))));
        Exchange replayed = proxy.replay("http://127.0.0.1:" + origin.port() + "/replay",
                ("GET /replay HTTP/1.1\r\nHost: 127.0.0.1:" + origin.port() + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        assertEquals(200, replayed.status);
        assertFalse(new String(replayed.responseBody, StandardCharsets.ISO_8859_1).contains("X-Injected"));
        store.clear();
        proxy.setScope(new HashSet<>(Collections.singletonList("in-scope.test")));
        HttpCodec.Message response = exchange("GET http://127.0.0.1:" + origin.port() + "/plain HTTP/1.1\r\nHost: ignored\r\nConnection: close\r\n\r\n");
        assertFalse(new String(response.body, StandardCharsets.ISO_8859_1).contains("X-Injected"));
        assertEquals(0, proxy.getMatchReplaceRules().hits(0));
    }

    /** Echoes the received request head as the response body; "/gzip" answers with a gzip coding. */
    private static final class EchoOrigin implements AutoCloseable {
        final ServerSocket server = new ServerSocket();
        final Thread thread;
        volatile String lastHost;
        volatile int requests;
        EchoOrigin() throws IOException {
            server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
            thread = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket socket = server.accept()) {
                        socket.setSoTimeout(10000);
                        HttpCodec.Message request = HttpCodec.readRequest(socket.getInputStream(), null);
                        if (request == null) continue;
                        requests++; lastHost = request.header("Host");
                        byte[] body = request.headText().getBytes(StandardCharsets.ISO_8859_1);
                        boolean gzip = request.startLine.contains("/gzip");
                        if (gzip) {
                            ByteArrayOutputStream packed = new ByteArrayOutputStream();
                            try (GZIPOutputStream stream = new GZIPOutputStream(packed)) { stream.write(body); }
                            body = packed.toByteArray();
                        }
                        OutputStream output = socket.getOutputStream();
                        output.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n" + (gzip ? "Content-Encoding: gzip\r\n" : "")
                                + "Content-Length: " + body.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                        output.write(body); output.flush();
                    } catch (IOException ignored) { }
                }
            }, "sprig-echo-origin");
            thread.setDaemon(true); thread.start();
        }
        int port() { return server.getLocalPort(); }
        @Override public void close() throws Exception { server.close(); thread.join(1000); }
    }
}
