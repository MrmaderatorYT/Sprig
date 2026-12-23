package com.ccs.sprig.core.proxy;

import com.ccs.sprig.core.InterceptController;
import com.ccs.sprig.core.model.Exchange;
import com.ccs.sprig.core.model.SessionStore;
import com.ccs.sprig.core.http2.Alpn;
import com.ccs.sprig.core.http2.Http2Connection;
import com.ccs.sprig.core.http3.Http3Client;
import com.ccs.sprig.core.net.CallCancellation;
import com.ccs.sprig.core.raw.Http2Burst;
import com.ccs.sprig.core.raw.RawRequests;
import com.ccs.sprig.core.rules.MatchReplaceRules;
import com.ccs.sprig.core.websocket.WebSocketHandshake;
import com.ccs.sprig.core.websocket.WebSocketHub;
import java.io.ByteArrayInputStream;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.SequenceInputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Semaphore;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/** Loopback HTTP/1 and HTTP/2 MITM proxy. Upstream chain and hostname validation stay enabled. */
public final class ProxyServer {
    private static final int CONNECT_TIMEOUT = 12_000;
    private static final int READ_TIMEOUT = 45_000;
    private static final int KEEP_ALIVE_IDLE_TIMEOUT = 5_000;
    private static final int CAPTURE_LIMIT = 512 * 1024;
    private int connectionLimit = 8;
    /**
     * Client connections are mostly idle keep-alive sockets, so they get more room than origin exchanges. A WebView
     * opens at most 32 connections to one proxy; a few more may wait, and idle ones are closed to admit them.
     */
    private static final int CLIENT_CONNECTIONS = 32, CLIENT_QUEUE = 32;
    /** Every stream of every client connection (8 each) fits, so an HTTP/2 stream waits instead of being refused. */
    private static final int STREAM_QUEUE = CLIENT_CONNECTIONS * 8;
    /** Proxied requests wait this long for a free origin exchange; tools still fail at once and may retry. */
    private static final int ADMISSION_WAIT_SECONDS = 30;
    private Semaphore requestBudget = new Semaphore(8, true);
    /**
     * More client connections must not mean more buffered bodies: request bytes stay within what one full body per
     * origin exchange needs, and HTTP/1 responses held until the client has read them within two per exchange
     * (HTTP/2 ones are bounded the same way by streamWorkers).
     */
    private Semaphore requestBytes = new Semaphore(8 * HttpCodec.MAX_BODY, true), heldResponses = new Semaphore(16, true);
    private final Semaphore interceptSlots = new Semaphore(InterceptController.MAX_PENDING, true);
    private int inFlightRequests;
    private final SessionStore store;
    private final InterceptController intercept;
    private final CertificateAuthority authority;
    private final SocketProtector protector;
    private final SSLSocketFactory upstreamTls;
    private final java.util.function.Supplier<Socket> socketFactory;
    private final Set<Socket> sockets = Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());
    private final Http1Pool http1Pool=new Http1Pool(socket->{sockets.remove(socket);close(socket);});
    private final java.util.LinkedHashSet<Socket> idleClients=new java.util.LinkedHashSet<>();
    private final java.util.concurrent.atomic.AtomicInteger idleUpstreams=new java.util.concurrent.atomic.AtomicInteger();
    private volatile boolean mitmEnabled = true;
    private volatile Set<String> scope = Collections.emptySet();
    private volatile ServerSocket listener;
    private volatile ThreadPoolExecutor workers;
    private ExecutorService pumps;
    private ExecutorService streamWorkers;
    private volatile Http3Client http3Client;
    private final WebSocketHub webSockets;
    private volatile MatchReplaceRules matchReplace = MatchReplaceRules.EMPTY;
    private volatile String embedderPackage = "";
    private volatile java.util.Set<String> refusedConnectHosts = java.util.Collections.emptySet();

    public ProxyServer(SessionStore store, InterceptController intercept, File caDirectory, SocketProtector protector) throws IOException {
        this(store, intercept, caDirectory, protector, (SSLSocketFactory) SSLSocketFactory.getDefault());
    }

    /** Package-private trust injection for local TLS fixtures; the app always uses the system trust manager. */
    ProxyServer(SessionStore store, InterceptController intercept, File caDirectory, SocketProtector protector,
                SSLSocketFactory upstreamTls) throws IOException {this(store,intercept,caDirectory,protector,upstreamTls,Socket::new);}

    /** Local fixture injection; production always creates ordinary platform sockets. */
    ProxyServer(SessionStore store,InterceptController intercept,File caDirectory,SocketProtector protector,
                SSLSocketFactory upstreamTls,java.util.function.Supplier<Socket> socketFactory)throws IOException {
        this.socketFactory=java.util.Objects.requireNonNull(socketFactory);
        this.store = store;
        this.intercept = intercept;
        this.protector = protector;
        this.upstreamTls = upstreamTls;
        authority = new CertificateAuthority(caDirectory);
        webSockets = new WebSocketHub(this::openManualWebSocket,store.memoryBudget());
    }

    public com.ccs.sprig.core.memory.MemoryBudget getMemoryBudget() { return store.memoryBudget(); }
    public CertificateAuthority getAuthority() { return authority; }
    public WebSocketHub getWebSockets() { return webSockets; }
    public boolean shouldInspectHost(String host) { return mitmEnabled && inScope(host); }
    public void setHttp3Client(Http3Client client) { http3Client = client; }
    public void setMitmEnabled(boolean enabled) { mitmEnabled = enabled; }
    /** Applies to captured in-scope HTTP exchanges only; Repeater, Intruder and Scanner requests are sent as authored. */
    /**
     * The embedding app's package name. A WebView adds {@code X-Requested-With: <package>} to requests, telling every
     * site which app is browsing; a header with exactly this value is removed from requests the proxy can read.
     * Other values (for example {@code XMLHttpRequest}) and passed-through TLS tunnels are untouched.
     */
    public void setEmbedderPackage(String packageName) { embedderPackage = packageName == null ? "" : packageName; }
    /**
     * Exact host names an explicit-proxy client (the in-app browser's WebView) may not reach through this proxy.
     * Used for services the WebView contacts on its own initiative rather than for a page. VPN-captured
     * connections are never affected.
     */
    public void setRefusedConnectHosts(java.util.Collection<String> hosts) {
        java.util.Set<String> next = new java.util.HashSet<>();
        if (hosts != null) for (String host : hosts) if (host != null && next.size() < 64) next.add(host.toLowerCase(java.util.Locale.ROOT));
        refusedConnectHosts = java.util.Collections.unmodifiableSet(next);
    }
    private void dropEmbedderHeader(HttpCodec.Message request) {
        String own = embedderPackage;
        if (!own.isEmpty()) request.headers.removeIf(h -> h[0].equalsIgnoreCase("x-requested-with") && h[1].trim().equals(own));
    }
    public void setMatchReplaceRules(MatchReplaceRules rules) { matchReplace = rules == null ? MatchReplaceRules.EMPTY : rules; }
    public MatchReplaceRules getMatchReplaceRules() { return matchReplace; }
    /** Configure while stopped; limits concurrent origin exchanges of capture and tools together. */
    public synchronized void setConnectionLimit(int limit) {
        if (limit < 1 || limit > 8) throw new IllegalArgumentException("Connection limit must be between 1 and 8");
        if (listener != null && !listener.isClosed()) throw new IllegalStateException("Stop the proxy before changing its connection limit");
        if (inFlightRequests != 0) throw new IllegalStateException("Wait for active requests before changing the connection limit");
        if (webSockets.hasActive()) throw new IllegalStateException("Close WebSockets before changing the connection limit");
        connectionLimit = limit;
        requestBudget = new Semaphore(limit, true);
        requestBytes = new Semaphore(limit * HttpCodec.MAX_BODY, true);
        heldResponses = new Semaphore(limit * 2, true);
        webSockets.setMaxSessions(Math.min(4, limit));
    }
    public void setScope(Set<String> hosts) {
        Set<String> normalized = new HashSet<>();
        if (hosts != null) for (String host : hosts) {
            if (host == null || host.trim().isEmpty()) continue;
            host = host.trim().toLowerCase(Locale.ROOT);
            if (host.startsWith("*.")) host = host.substring(2);
            try { normalized.add(CertificateAuthority.normalizeHost(host)); }
            catch (IOException e) { throw new IllegalArgumentException("Invalid scope host: " + host, e); }
        }
        scope = Collections.unmodifiableSet(normalized);
    }

    public synchronized void start(int port) throws IOException {
        if (listener != null && !listener.isClosed()) return;
        http1Pool.enable();
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        try { server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32); }
        catch (IOException e) { close(server); throw e; }
        ThreadPoolExecutor acceptingWorkers = queued("sprig-proxy", CLIENT_CONNECTIONS, CLIENT_QUEUE);
        workers = acceptingWorkers;
        // Each raw tunnel already occupies a client worker, so its second direction needs a matching thread.
        pumps = executor("sprig-relay", CLIENT_CONNECTIONS);
        streamWorkers = queued("sprig-http-stream", connectionLimit * 2, STREAM_QUEUE);
        listener = server;
        Thread accept = new Thread(() -> acceptLoop(server,acceptingWorkers), "sprig-proxy-accept");
        accept.setDaemon(true);
        accept.start();
    }

    public synchronized int getPort() { return listener == null ? -1 : listener.getLocalPort(); }

    public synchronized void stop() {
        ServerSocket current = listener;
        listener = null;
        http1Pool.stop();
        close(current);
        webSockets.closeAll();
        for (Socket socket : sockets) close(socket);
        sockets.clear();
        if (workers != null) workers.shutdownNow();
        if (pumps != null) pumps.shutdownNow();
        if (streamWorkers != null) streamWorkers.shutdownNow();
        Http3Client quic = http3Client;
        if (quic != null) quic.close();
    }

    /** Sends one user-authored request directly, with the same framing and certificate checks as capture. */
    public Exchange replay(String url, byte[] rawRequest) throws IOException {
        return replay(url, rawRequest, "AUTO");
    }

    /** Explicit protocol selection never silently falls back to a different requested version. */
    public Exchange replay(String url, byte[] rawRequest, String protocol) throws IOException {
        return replay(url,rawRequest,protocol,false);
    }

    /** Explicit Host testing keeps the socket route, TLS SNI and certificate verification pinned to URL. */
    public Exchange replay(String url, byte[] rawRequest, String protocol, boolean preserveHost) throws IOException {
        CallCancellation.check();
        if (!("AUTO".equals(protocol) || "HTTP/1.1".equals(protocol) || "HTTP/2".equals(protocol) || "HTTP/3".equals(protocol)))
            throw new IOException("Unknown HTTP protocol preference");
        Target target = Target.url(url);
        HttpCodec.Message request = HttpCodec.parseEditedRequest(rawRequest);
        target = target.withPath(request.startLine.split(" ", 3)[1]);
        Exchange exchange = begin(request, target);
        if (!"AUTO".equals(protocol)) exchange.protocol = protocol;
        long started = System.nanoTime();
        try {
            request.startLine = request.method() + " " + target.path + " HTTP/1.1";
            HttpCodec.Message response = perform(request, target, exchange, protocol, preserveHost);
            captureResponse(exchange, response);
            if (!exchange.upstreamProtocol.isEmpty()) exchange.protocol = exchange.upstreamProtocol;
            return exchange;
        } catch (IOException e) {
            exchange.error = safeMessage(e);
            exchange.truncated |= exchange.error.contains("limit") || exchange.error.contains("exceeds");
            throw e;
        } finally {
            exchange.durationMillis = elapsed(started);
            store.recordOwned(exchange);
        }
    }

    private static final int RAW_READ_TIMEOUT = 20_000, RAW_SURPLUS_WAIT = 800, RAW_SURPLUS_LIMIT = 256 * 1024;
    /** Parallel HTTP/1.1 groups open one connection per request, so they stay much smaller than HTTP/2 groups. */
    public static final int HTTP1_GROUP_LIMIT = 8;

    /** One raw HTTP/1.1 send: the first parsed response and any further bytes the origin wrote on the same connection. */
    public static final class RawReply {
        public final Exchange exchange;
        public final byte[] surplus;
        public final int sentBytes;
        public RawReply(Exchange exchange, byte[] surplus, int sentBytes) { this.exchange = exchange; this.surplus = surplus; this.sentBytes = sentBytes; }
    }

    /**
     * Explicit raw send for request-framing experiments. HTTP/1.1 bytes reach the origin unchanged on one
     * new connection; HTTP/2 headers skip normalization and field validation. The URL alone still decides
     * the route, TLS SNI and certificate verification, and nothing is retried or pooled.
     * A missing or failed response is reported in {@code exchange.error} rather than thrown.
     */
    public RawReply replayRaw(String url, byte[] bytes, String protocol) throws IOException { return replayRaw(url, bytes, protocol, RAW_READ_TIMEOUT); }

    /** As {@link #replayRaw(String, byte[], String)} with a response wait of 1 to 30 seconds (HTTP/1.1 only; HTTP/2 keeps the default). */
    public RawReply replayRaw(String url, byte[] bytes, String protocol, int readTimeoutMillis) throws IOException {
        if (readTimeoutMillis < 1000 || readTimeoutMillis > 30_000) throw new IOException("Raw response wait must be 1 to 30 seconds");
        CallCancellation.check();
        if (bytes == null || bytes.length == 0 || bytes.length > RawRequests.MAX_RAW_BYTES) throw new IOException("Raw request must hold 1 byte to 1 MiB");
        if ("HTTP/2".equals(protocol)) return new RawReply(replayGroup(url, Collections.singletonList(bytes), protocol, true, false).get(0), new byte[0], bytes.length);
        if (!"HTTP/1.1".equals(protocol)) throw new IOException("Raw mode needs an explicit HTTP/1.1 or HTTP/2 protocol");
        Target target = Target.url(url);
        Exchange exchange = rawExchange(target, bytes, "HTTP/1.1");
        long started = System.nanoTime(), finished = 0;
        Semaphore budget = null;
        Socket origin = null;
        try {
            budget = acquireRequestBudget();
            origin = connect(target, "HTTP/1.1");
            origin.setSoTimeout(readTimeoutMillis);
            origin.getOutputStream().write(bytes);
            origin.getOutputStream().flush();
            BufferedInputStream input = new BufferedInputStream(origin.getInputStream(), 16 * 1024);
            byte[] surplus = new byte[0];
            try {
                HttpCodec.Message response = HttpCodec.readResponse(input, RawRequests.method(bytes));
                finished = System.nanoTime();
                captureResponse(exchange, response);
                exchange.upstreamProtocol = response.startLine.split(" ", 2)[0];
                surplus = readSurplus(origin, input);
            } catch (IOException failure) {
                CallCancellation.check();
                if (finished == 0) finished = System.nanoTime();
                exchange.error = failure instanceof SocketTimeoutException ? "No complete response within " + readTimeoutMillis / 1000 + " s" : safeMessage(failure);
            }
            return new RawReply(exchange, surplus, bytes.length);
        } catch (IOException failure) {
            exchange.error = safeMessage(failure);
            throw failure;
        } finally {
            exchange.durationMillis = TimeUnit.NANOSECONDS.toMillis((finished == 0 ? System.nanoTime() : finished) - started);
            store.recordOwned(exchange);
            if (origin != null) { sockets.remove(origin); close(origin); }
            if (budget != null) releaseRequestBudget(budget);
        }
    }

    /**
     * Sends a bounded group so that every request completes at the origin at nearly the same moment.
     * HTTP/2 uses one connection and releases all final frames in one write; HTTP/1.1 uses one connection
     * per request and withholds each last byte. The whole group counts as one upstream admission.
     * Per-request failures are reported in each {@code Exchange.error}; requests are never retried.
     */
    public List<Exchange> replayGroup(String url, List<byte[]> requests, String protocol, boolean raw, boolean preserveHost) throws IOException {
        CallCancellation.check();
        if (requests == null || requests.isEmpty() || requests.size() > Http2Burst.MAX_REQUESTS) throw new IOException("A parallel group holds 1 to " + Http2Burst.MAX_REQUESTS + " requests");
        if (!("AUTO".equals(protocol) || "HTTP/1.1".equals(protocol) || "HTTP/2".equals(protocol))) throw new IOException("Parallel groups support HTTP/1.1 and HTTP/2 only");
        for (byte[] bytes : requests) if (bytes == null || bytes.length == 0 || bytes.length > RawRequests.MAX_RAW_BYTES) throw new IOException("Each request must hold 1 byte to 1 MiB");
        Target target = Target.url(url);
        Semaphore budget = acquireRequestBudget();
        List<Socket> opened = new ArrayList<>();
        try {
            Socket first = connect(target, protocol);
            opened.add(first);
            boolean h2 = first instanceof SSLSocket ? "h2".equals(Alpn.selected((SSLSocket) first)) : "HTTP/2".equals(protocol);
            if ("HTTP/2".equals(protocol) && !h2) throw new IOException("Origin did not negotiate requested HTTP/2");
            return h2 ? burst(target, first, requests, raw, preserveHost) : lastByteSync(target, opened, requests, raw, preserveHost);
        } finally {
            for (Socket socket : opened) { sockets.remove(socket); close(socket); }
            releaseRequestBudget(budget);
        }
    }

    private List<Exchange> burst(Target target, Socket origin, List<byte[]> requests, boolean raw, boolean preserveHost) throws IOException {
        String scheme = target.tls ? "https" : "http";
        List<Http2Burst.Request> prepared = new ArrayList<>(requests.size());
        List<Exchange> exchanges = new ArrayList<>(requests.size());
        for (byte[] bytes : requests) {
            if (raw) { prepared.add(RawRequests.http2(bytes, scheme, target.authority())); exchanges.add(rawExchange(target, bytes, "HTTP/2")); continue; }
            HttpCodec.Message request = HttpCodec.parseEditedRequest(bytes);
            Target routed = target.withPath(request.startLine.split(" ", 3)[1]);
            String authority = preserveHost && request.header("Host") != null ? request.header("Host") : target.authority();
            HttpCodec.stripHopHeaders(request);
            request.startLine = request.method() + " " + routed.path + " HTTP/1.1";
            HttpCodec.normalizeLength(request, false);
            prepared.add(RawRequests.http2(request, scheme, authority));
            Exchange exchange = begin(request, routed);
            exchange.protocol = "HTTP/2";
            exchanges.add(exchange);
        }
        origin.setSoTimeout(RAW_READ_TIMEOUT);
        List<Http2Burst.Result> results;
        try {
            results = Http2Burst.send(new BufferedInputStream(origin.getInputStream(), 16 * 1024), origin.getOutputStream(), prepared, raw);
        } catch (IOException failure) {
            for (Exchange exchange : exchanges) { exchange.error = safeMessage(failure); store.recordOwned(exchange); }
            throw failure;
        }
        for (int i = 0; i < exchanges.size(); i++) {
            Exchange exchange = exchanges.get(i);
            Http2Burst.Result result = results.get(i);
            exchange.upstreamProtocol = "HTTP/2";
            exchange.status = result.status;
            if (result.status != 0) {
                StringBuilder head = new StringBuilder("HTTP/2 ").append(result.status).append("\r\n");
                for (String[] header : result.headers) head.append(header[0]).append(": ").append(header[1]).append("\r\n");
                exchange.responseHeaders = head.append("\r\n").toString();
            }
            exchange.responseBody = capture(result.body);
            exchange.truncated |= result.truncated || result.body.length > CAPTURE_LIMIT;
            exchange.error = result.error;
            exchange.durationMillis = result.millis;
            store.recordOwned(exchange);
        }
        return exchanges;
    }

    private List<Exchange> lastByteSync(Target target, List<Socket> opened, List<byte[]> requests, boolean raw, boolean preserveHost) throws IOException {
        if (requests.size() > HTTP1_GROUP_LIMIT) throw new IOException("Origin uses HTTP/1.1; a parallel HTTP/1.1 group holds at most " + HTTP1_GROUP_LIMIT + " requests");
        List<byte[]> wire = new ArrayList<>(requests.size());
        List<Exchange> exchanges = new ArrayList<>(requests.size());
        for (byte[] bytes : requests) {
            if (raw) { wire.add(bytes); exchanges.add(rawExchange(target, bytes, "HTTP/1.1")); continue; }
            HttpCodec.Message request = HttpCodec.parseEditedRequest(bytes);
            Target routed = target.withPath(request.startLine.split(" ", 3)[1]);
            HttpCodec.stripHopHeaders(request);
            request.startLine = request.method() + " " + routed.path + " HTTP/1.1";
            if (!preserveHost || request.header("Host") == null) request.set("Host", target.authority());
            request.set("Connection", "close");
            HttpCodec.normalizeLength(request, false);
            wire.add(request.raw());
            exchanges.add(begin(request, routed));
        }
        while (opened.size() < wire.size()) opened.add(connect(target, "HTTP/1.1"));
        for (int i = 0; i < wire.size(); i++) {
            Socket socket = opened.get(i);
            socket.setSoTimeout(RAW_READ_TIMEOUT);
            socket.getOutputStream().write(wire.get(i), 0, wire.get(i).length - 1);
            socket.getOutputStream().flush();
        }
        try { Thread.sleep(Http2Burst.RELEASE_PAUSE_MILLIS); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("Parallel group cancelled"); }
        // Tight release loop: every connection is ready and needs exactly one more byte.
        for (int i = 0; i < wire.size(); i++) {
            byte[] bytes = wire.get(i);
            try { opened.get(i).getOutputStream().write(bytes, bytes.length - 1, 1); opened.get(i).getOutputStream().flush(); }
            catch (IOException failure) { exchanges.get(i).error = safeMessage(failure); }
        }
        long released = System.nanoTime();
        for (int i = 0; i < wire.size(); i++) {
            Exchange exchange = exchanges.get(i);
            if (exchange.error.isEmpty()) {
                try {
                    HttpCodec.Message response = HttpCodec.readResponse(new BufferedInputStream(opened.get(i).getInputStream(), 16 * 1024), exchange.method);
                    captureResponse(exchange, response);
                    exchange.upstreamProtocol = response.startLine.split(" ", 2)[0];
                } catch (IOException failure) {
                    CallCancellation.check();
                    exchange.error = failure instanceof SocketTimeoutException ? "No complete response within " + RAW_READ_TIMEOUT / 1000 + " s" : safeMessage(failure);
                }
            }
            exchange.durationMillis = elapsed(released);
            store.recordOwned(exchange);
        }
        return exchanges;
    }

    private static byte[] readSurplus(Socket origin, InputStream input) throws IOException {
        java.io.ByteArrayOutputStream extra = new java.io.ByteArrayOutputStream();
        origin.setSoTimeout(RAW_SURPLUS_WAIT);
        byte[] buffer = new byte[8 * 1024];
        try {
            int count;
            while (extra.size() < RAW_SURPLUS_LIMIT && (count = input.read(buffer, 0, Math.min(buffer.length, RAW_SURPLUS_LIMIT - extra.size()))) != -1) extra.write(buffer, 0, count);
        } catch (SocketTimeoutException quiet) { /* the origin kept the connection open and sent nothing more */ }
        catch (IOException closed) { CallCancellation.check(); }
        return extra.toByteArray();
    }

    private Exchange rawExchange(Target target, byte[] bytes, String protocol) {
        Exchange exchange = new Exchange();
        exchange.id = store.nextId(); exchange.timeMillis = System.currentTimeMillis();
        exchange.method = RawRequests.method(bytes); exchange.url = target.url(); exchange.tls = target.tls; exchange.protocol = protocol;
        int end = Math.min(RawRequests.headEnd(bytes), RawRequests.MAX_HEAD_BYTES);
        exchange.requestHeaders = new String(bytes, 0, end, StandardCharsets.ISO_8859_1);
        exchange.requestBody = capture(Arrays.copyOfRange(bytes, end, bytes.length));
        exchange.truncated = bytes.length - end > CAPTURE_LIMIT;
        return exchange;
    }

    private void acceptLoop(ServerSocket server,ThreadPoolExecutor acceptingWorkers) {
        while (!server.isClosed()) {
            Socket client = null;
            try {
                client = server.accept();
                client.setTcpNoDelay(true);
                client.setSoTimeout(READ_TIMEOUT);
                Socket accepted = client;
                synchronized(this) {
                    // An old accept loop must never submit work into a restarted generation.
                    if(listener!=server){close(client);return;}
                    sockets.add(client);
                    acceptingWorkers.execute(() -> handle(accepted));
                }
                if (clientsWaiting(acceptingWorkers)) closeOldestIdleClient();
            } catch (RejectedExecutionException e) {
                if (client != null) {
                    try { sendError(client.getOutputStream(), 503, "Concurrent connection limit reached"); }
                    catch (IOException ignored) { }
                    sockets.remove(client);
                    close(client);
                }
            } catch (IOException e) {
                if (client != null) { sockets.remove(client); close(client); }
                if (server.isClosed()) return;
            }
        }
    }

    private void handle(Socket client) {
        Target fixed = null;
        boolean transparentPlain = false;
        OutputStream output = null;
        boolean ownershipTransferred = false;
        // HTTP/1 clients send one request at a time, so one kept origin connection is enough.
        try (UpstreamSession upstream = new UpstreamSession(1, idleUpstreams, this::discard); BodyLease body = new BodyLease(requestBytes)) {
            InputStream input = new BufferedInputStream(client.getInputStream(), 16 * 1024);
            output = client.getOutputStream();
            if (Http2Connection.hasPreface(input)) { serveHttp2(input, output, client, null, false); return; }
            HttpCodec.Message first = HttpCodec.readRequest(input, output, body);
            if (first == null) return;
            if (first.method().equals("CONNECT")) {
                boolean transparent = "1".equals(first.header("X-Sprig-Transparent"));
                fixed = Target.authority(first.startLine.split(" ", 3)[1], 443, true);
                if (!transparent && refusedConnectHosts.contains(fixed.host.toLowerCase(java.util.Locale.ROOT))) {
                    // Refused before any DNS lookup or upstream connection; deliberately not a history entry.
                    sendError(output, 403, "Refused by Sprig: embedder service host");
                    return;
                }
                output.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                output.flush();
                ClientHello hello = ClientHello.read(input);
                if (hello.consumed.length == 0) return;
                String host = hello.serverName == null ? fixed.host : hello.serverName;
                fixed = fixed.withHost(host, hello.tls);
                if (!hello.tls && !looksHttp(hello.consumed[0])) {
                    relay(client, input, output, fixed, hello.consumed);
                    return;
                }
                transparentPlain = transparent && !hello.tls;
                if (hello.tls && (!inScope(host) || !mitmEnabled)) {
                    relay(client, input, output, fixed, hello.consumed);
                    return;
                }
                InputStream replayed = new SequenceInputStream(new ByteArrayInputStream(hello.consumed), input);
                if (hello.tls) {
                    TlsStreams tls = new TlsStreams(authority.serverContext(host), replayed, output);
                    input = new BufferedInputStream(tls.input, 16 * 1024);
                    output = tls.output;
                    if ("h2".equals(tls.applicationProtocol())) { serveHttp2(input, output, client, fixed, false); return; }
                } else input = new BufferedInputStream(replayed, 16 * 1024);
                if (Http2Connection.hasPreface(input)) { serveHttp2(input, output, client, fixed, transparentPlain); return; }
                first = null;
            }
            boolean completedTransaction = false;
            for (int transaction = 0; transaction < 1000 && !client.isClosed(); transaction++) {
                if (first == null && completedTransaction && !awaitNextRequest(client, input)) return;
                HttpCodec.Message request = first == null ? HttpCodec.readRequest(input, output, body) : first;
                first = null;
                if (request == null) return;
                Target target = fixed == null ? targetFor(request) : fixed.withPath(request.startLine.split(" ", 3)[1]);
                if (transparentPlain && request.header("Host") != null) {
                    String logicalHost = Target.authority(request.header("Host"), 80, false).host;
                    target = target.withHost(logicalHost, false);
                }
                if (transparentPlain && !inScope(target.host)) {
                    body.close(); // A tunnel may live long after its first request.
                    relay(client, input, output, target, request.raw());
                    return;
                }
                if (WebSocketHandshake.isWebSocket(request)) {
                    ownershipTransferred = upgradeWebSocket(request, input, output, client, target);
                    return;
                }
                boolean shouldClose = "close".equalsIgnoreCase(request.header("Connection")) || request.startLine.endsWith("HTTP/1.0");
                if (!transact(request, output, target, shouldClose, upstream)) return;
                body.close();
                if (shouldClose) return;
                completedTransaction = true;
            }
        } catch (Exception e) {
            // Connections torn down by this proxy's own stop() are not traffic failures; keep them out of history.
            if (!(listener == null && client.isClosed())) recordFailure(fixed, e);
            if (output != null) try { sendError(output, 502, safeMessage(e)); } catch (IOException ignored) { }
        } finally {
            if (!ownershipTransferred) { sockets.remove(client); close(client); }
        }
    }

    private boolean upgradeWebSocket(HttpCodec.Message request, InputStream clientInput, OutputStream clientOutput, Socket client, Target target) throws IOException {
        Exchange exchange = begin(request, target); exchange.protocol = "HTTP/1.1"; exchange.url = socketUrl(target);
        long started = System.nanoTime(); Socket origin = null; boolean transferred = false, sent101 = false;
        try (WebSocketHub.Reservation reservation = webSockets.reserve()) {
            if (inScope(target.host) && intercept.isEnabled()) {
                byte[] forwarded = interceptInTurn(exchange, request.raw());
                if (forwarded == null) { exchange.error = "Dropped by user"; sendError(clientOutput,403,exchange.error); return false; }
                request = HttpCodec.parseEditedRequest(forwarded); target = target.withPath(request.startLine.split(" ",3)[1]);
                exchange.url = socketUrl(target);
            }
            com.ccs.sprig.core.websocket.PerMessageDeflate.Offer offer = WebSocketHandshake.clientOffer(request);
            WebSocketHandshake.prepareRequest(request, offer != null);
            request.startLine = "GET " + target.path + " HTTP/1.1";
            captureRequest(exchange,request);
            Semaphore budget = acquireRequestBudget();
            try {
                origin = connect(target,"HTTP/1.1");
                request.writeTo(origin.getOutputStream());
                InputStream originInput = new BufferedInputStream(origin.getInputStream(),16384);
                HttpCodec.Message response = HttpCodec.readWebSocketResponse(originInput);
                exchange.upstreamProtocol = "HTTP/1.1";
                if (response.status() != 101) {
                    HttpCodec.stripHopHeaders(response);HttpCodec.normalizeLength(response,false);response.set("Connection","close");
                    captureResponse(exchange,response);response.writeTo(clientOutput);return false;
                }
                com.ccs.sprig.core.websocket.PerMessageDeflate.Agreement agreement = WebSocketHandshake.validateResponse(request,response);
                captureResponse(exchange,response);
                // Each leg is negotiated on its own; the browser only sees compression when the origin also agreed to it.
                String originHead = response.headText();
                response.remove("Sec-WebSocket-Extensions");
                boolean compress = agreement != null && offer != null;
                if (compress) response.set("Sec-WebSocket-Extensions", com.ccs.sprig.core.websocket.PerMessageDeflate.clientResponse(offer));
                com.ccs.sprig.core.websocket.PerMessageDeflate clientCodec = compress ? com.ccs.sprig.core.websocket.PerMessageDeflate.forClient(offer) : null;
                com.ccs.sprig.core.websocket.PerMessageDeflate originCodec = agreement != null ? com.ccs.sprig.core.websocket.PerMessageDeflate.forOrigin(agreement) : null;
                try { response.writeTo(clientOutput); }
                catch (IOException failed) { if (clientCodec != null) clientCodec.close(); if (originCodec != null) originCodec.close(); throw failed; }
                sent101 = true;
                Socket ownedOrigin = origin;
                webSockets.adoptProxy(reservation,socketUrl(target),request.headText(),originHead,clientInput,clientOutput,client,
                        originInput,origin.getOutputStream(),origin,()->{sockets.remove(client);sockets.remove(ownedOrigin);},clientCodec,originCodec);
                transferred = true; return true;
            } finally { releaseRequestBudget(budget); }
        } catch (IOException failure) {
            exchange.error = safeMessage(failure);
            if (!sent101) sendError(clientOutput,502,exchange.error);
            return false;
        } finally {
            if (!transferred && origin != null) { sockets.remove(origin); close(origin); }
            exchange.durationMillis = elapsed(started); store.recordOwned(exchange);
        }
    }

    private WebSocketHub.ClientTransport openManualWebSocket(String value,String extraHeaders) throws IOException {
        CallCancellation.check();
        URI uri;
        try { uri = new URI(value); } catch (URISyntaxException error) { throw new IOException("Invalid WebSocket URL",error); }
        HttpCodec.Message request = WebSocketHandshake.clientRequest(uri,extraHeaders,new java.security.SecureRandom());
        boolean tls = "wss".equalsIgnoreCase(uri.getScheme());
        Target target = Target.url((tls?"https":"http")+value.substring(value.indexOf(':'))).withPath(request.startLine.split(" ",3)[1]);
        Exchange exchange = begin(request,target);exchange.protocol="HTTP/1.1";exchange.url=socketUrl(target);
        long started=System.nanoTime();Socket origin=null;boolean transferred=false;
        Semaphore budget=acquireRequestBudget();
        try {
            origin=connect(target,"HTTP/1.1");request.writeTo(origin.getOutputStream());
            InputStream input=new BufferedInputStream(origin.getInputStream(),16384);
            HttpCodec.Message response=HttpCodec.readWebSocketResponse(input);captureResponse(exchange,response);
            WebSocketHandshake.validateResponse(request,response);exchange.upstreamProtocol="HTTP/1.1";
            Socket owned=origin;transferred=true;
            return new WebSocketHub.ClientTransport(socketUrl(target),request.headText(),response.headText(),origin,input,origin.getOutputStream(),()->sockets.remove(owned));
        } catch (IOException failure) {exchange.error=safeMessage(failure);throw failure;}
        finally {releaseRequestBudget(budget);if(!transferred&&origin!=null){sockets.remove(origin);close(origin);}exchange.durationMillis=elapsed(started);store.recordOwned(exchange);}
    }

    private static String socketUrl(Target target) {return (target.tls?"wss://":"ws://")+target.authority()+target.path;}

    private void serveHttp2(InputStream input, OutputStream output, Socket client, Target fixed, boolean transparentPlain) throws IOException {
        try (UpstreamSession upstream = new UpstreamSession(connectionLimit, idleUpstreams, this::discard)) {
        Http2Connection.serve(input, output, client, streamWorkers, (request, host, scheme) -> {
            Target target;
            if (fixed == null) target = Target.authority(host, "https".equals(scheme) ? 443 : 80, "https".equals(scheme))
                    .withPath(request.startLine.split(" ", 3)[1]);
            else {
                if (!scheme.equals(fixed.tls ? "https" : "http")) throw new IOException("HTTP/2 :scheme differs from its TLS origin");
                target = fixed.withPath(request.startLine.split(" ", 3)[1]);
                if (transparentPlain) target = target.withHost(Target.authority(host, 80, false).host, false);
            }
            return dispatch(request, target, "HTTP/2", upstream);
        }, requestBytes);
        }
    }

    /** Common decoded-message path used by HTTP/2 and the Java QUIC HTTP/3 endpoint. */
    public HttpCodec.Message dispatchHttpMessage(HttpCodec.Message request, String logicalHost, String connectIp,
                                                int port, boolean tls, String inboundProtocol) throws IOException {
        String host = CertificateAuthority.normalizeHost(logicalHost);
        if (port < 1 || port > 65535) throw new IOException("Invalid origin port");
        Target target = new Target(host, connectIp == null || connectIp.isEmpty() ? host : connectIp,
                port, tls, "/", true).withPath(request.startLine.split(" ", 3)[1]);
        return dispatch(request, target, inboundProtocol, null);
    }

    private HttpCodec.Message dispatch(HttpCodec.Message request, Target target, String protocol, UpstreamSession upstream) throws IOException {
        Exchange exchange = begin(request, target);
        exchange.protocol = protocol;
        long started = System.nanoTime();
        try {
            if (request.header("Upgrade") != null) throw new IOException("Extended CONNECT and WebSocket editing are not supported");
            if (inScope(target.host) && intercept.isEnabled()) {
                byte[] edited = interceptInTurn(exchange, request.raw());
                if (edited == null) {
                    exchange.error = "Dropped by user";
                    HttpCodec.Message dropped = errorMessage(403, exchange.error);
                    captureResponse(exchange, dropped);
                    return dropped;
                }
                request = HttpCodec.parseEditedRequest(edited);
                target = target.withPath(request.startLine.split(" ", 3)[1]);
                exchange.url = target.url(); exchange.method = request.method();
            }
            // The route and TLS identity are already fixed in target; rules rewrite only message content.
            dropEmbedderHeader(request);
            MatchReplaceRules rules = inScope(target.host) ? matchReplace : MatchReplaceRules.EMPTY;
            if (rules.isActive()) rules.applyRequest(request, target.host);
            HttpCodec.Message response = performCaptured(request, target, exchange, "HTTP/3".equals(protocol) ? "HTTP/3" : "AUTO", upstream);
            HttpCodec.stripHopHeaders(response);
            if (rules.isActive() && rules.applyResponse(response, target.host)) HttpCodec.stripHopHeaders(response);
            int status = response.status();
            HttpCodec.normalizeLength(response, request.method().equalsIgnoreCase("HEAD") || status == 204 || status == 304);
            captureResponse(exchange, response);
            return response;
        } catch (IOException failure) {
            exchange.error = safeMessage(failure);
            exchange.truncated |= exchange.error.contains("limit") || exchange.error.contains("exceeds");
            throw failure;
        } finally { exchange.durationMillis = elapsed(started); store.recordOwned(exchange); }
    }

    /** Only an idle gap before the first HTTP byte is an ordinary timeout; parsing keeps the full read timeout. */
    private boolean awaitNextRequest(Socket client, InputStream input) throws IOException {
        client.setSoTimeout(KEEP_ALIVE_IDLE_TIMEOUT);
        synchronized (idleClients) { idleClients.add(client); }
        boolean arrived = false;
        try {
            // A connection with nothing to do does not keep a worker that another client is waiting for.
            if (!clientsWaiting(workers) || input.available() > 0) {
                input.mark(1);
                if (input.read() >= 0) { input.reset(); arrived = true; }
            }
        } catch (IOException ended) {
            // Idle timeout, or closed between requests by either side or by closeOldestIdleClient: an ordinary keep-alive end.
            arrived = false;
        }
        // Once chosen for closing, a connection must not start its next request: the client could not learn the outcome
        // and would send it again.
        synchronized (idleClients) { arrived &= idleClients.remove(client); }
        if (arrived) client.setSoTimeout(READ_TIMEOUT);
        return arrived;
    }

    private static boolean clientsWaiting(ThreadPoolExecutor pool) {
        return !pool.getQueue().isEmpty() && pool.getActiveCount() >= CLIENT_CONNECTIONS;
    }

    /** Clients reopen an idle keep-alive connection when they need it; a waiting new connection cannot proceed otherwise. */
    private void closeOldestIdleClient() {
        Socket oldest = null;
        synchronized (idleClients) {
            java.util.Iterator<Socket> clients = idleClients.iterator();
            if (clients.hasNext()) { oldest = clients.next(); clients.remove(); }
        }
        close(oldest);
    }

    private boolean transact(HttpCodec.Message request, OutputStream output, Target target, boolean shouldClose, UpstreamSession upstream) throws IOException {
        Exchange exchange = begin(request, target);
        long started = System.nanoTime();
        Semaphore held = null;
        try {
            if (request.header("Upgrade") != null) throw new IOException("Protocol upgrades and WebSockets are not inspected in this version");
            if (inScope(target.host) && intercept.isEnabled()) {
                byte[] forwarded = interceptInTurn(exchange, request.raw());
                if (forwarded == null) {
                    exchange.error = "Dropped by user";
                    sendError(output, 403, exchange.error);
                    return false;
                }
                request = HttpCodec.parseEditedRequest(forwarded);
                if (target.fixed) {
                    target = target.withPath(request.startLine.split(" ", 3)[1]);
                } else target = targetFor(request);
                exchange.url = target.url();
                exchange.method = request.method();
            }
            // The route and TLS identity are already fixed in target; rules rewrite only message content.
            dropEmbedderHeader(request);
            MatchReplaceRules rules = inScope(target.host) ? matchReplace : MatchReplaceRules.EMPTY;
            if (rules.isActive()) rules.applyRequest(request, target.host);
            Semaphore slots = heldResponses;
            await(slots, 1, ADMISSION_WAIT_SECONDS, "no free response buffer");
            held = slots;
            HttpCodec.Message response = performCaptured(request, target, exchange, "AUTO", upstream);
            HttpCodec.stripHopHeaders(response);
            if (rules.isActive() && rules.applyResponse(response, target.host)) HttpCodec.stripHopHeaders(response);
            int status = response.status();
            HttpCodec.normalizeLength(response, request.method().equalsIgnoreCase("HEAD") || status == 204 || status == 304);
            response.set("Connection", shouldClose ? "close" : "keep-alive");
            captureResponse(exchange, response);
            if (response.startLine.startsWith("HTTP/2")) response.startLine = "HTTP/1.1 " + status + " ";
            response.writeTo(output);
            return true;
        } catch (IOException e) {
            exchange.error = safeMessage(e);
            exchange.truncated |= exchange.error.contains("limit") || exchange.error.contains("exceeds");
            sendError(output, 502, exchange.error);
            return false;
        } finally {
            if (held != null) held.release();
            exchange.durationMillis = elapsed(started);
            store.recordOwned(exchange);
        }
    }

    /** Proxied traffic waits for admission: a page asks for many resources at once and cannot retry a refusal. */
    private HttpCodec.Message performCaptured(HttpCodec.Message request, Target target, Exchange exchange, String protocol, UpstreamSession upstream) throws IOException {
        Semaphore budget = awaitRequestBudget();
        try { return performGranted(request, target, exchange, protocol, false, upstream); }
        finally { releaseRequestBudget(budget); }
    }

    private HttpCodec.Message perform(HttpCodec.Message request, Target target, Exchange exchange, String protocol, boolean preserveHost) throws IOException {
        Semaphore budget = acquireRequestBudget();
        try { return performGranted(request, target, exchange, protocol, preserveHost, null); }
        finally { releaseRequestBudget(budget); }
    }

    private synchronized Semaphore acquireRequestBudget() throws IOException {
        CallCancellation.check();
        Semaphore budget=requestBudget;
        if(!budget.tryAcquire())throw new IOException("Sprig is busy: maximum "+connectionLimit+" concurrent upstream exchanges");
        inFlightRequests++;return budget;
    }
    private Semaphore awaitRequestBudget() throws IOException {
        CallCancellation.check();
        Semaphore budget;
        synchronized(this) {budget=requestBudget;inFlightRequests++;}
        boolean granted=false;
        try {await(budget,1,ADMISSION_WAIT_SECONDS,"no free origin exchange");granted=true;return budget;}
        finally {if(!granted)synchronized(this){inFlightRequests--;}}
    }
    private static void await(Semaphore slots,int permits,long seconds,String reason) throws IOException {
        try {if(!slots.tryAcquire(permits,seconds,TimeUnit.SECONDS))throw new IOException("Sprig is busy: "+reason+" within "+seconds+" s");}
        catch(InterruptedException stopped) {Thread.currentThread().interrupt();throw new java.io.InterruptedIOException("Request cancelled while waiting");}
    }
    /** The Intercept queue shows 16 requests; the rest of a page's burst waits for a place in it. */
    private byte[] interceptInTurn(Exchange exchange,byte[] raw) throws IOException {
        await(interceptSlots,1,InterceptController.TIMEOUT_SECONDS,"Intercept queue full");
        try {return intercept.intercept(exchange,raw);}finally{interceptSlots.release();}
    }
    /** Request-body bytes of one HTTP/1 client connection, held from before the body is read until its exchange ends. */
    private static final class BodyLease implements HttpCodec.BodyGate, AutoCloseable {
        private final Semaphore bytes;private int held;
        BodyLease(Semaphore bytes) {this.bytes=bytes;}
        @Override public void admit(int count) throws IOException {
            if(count==0)return;
            await(bytes,count,ADMISSION_WAIT_SECONDS,"no free request-body buffer");held+=count;
        }
        @Override public void close() {bytes.release(held);held=0;}
    }
    private synchronized void releaseRequestBudget(Semaphore budget) {inFlightRequests--;budget.release();}

    private HttpCodec.Message performGranted(HttpCodec.Message request, Target target, Exchange exchange, String protocol, boolean preserveHost, UpstreamSession upstream) throws IOException {
        boolean poolable="HTTP/1.1".equals(protocol)&&("GET".equals(request.method())||"HEAD".equals(request.method()))
                &&request.body.length==0&&request.header("Cookie")==null&&request.header("Authorization")==null
                &&request.header("Proxy-Authorization")==null&&request.header("Upgrade")==null&&!connectionClose(request);
        HttpCodec.stripHopHeaders(request);
        request.startLine = request.method() + " " + target.path + " HTTP/1.1";
        if ((!target.fixed && !preserveHost) || request.header("Host") == null) request.set("Host", target.authority());
        String requestAuthority=preserveHost && request.header("Host")!=null ? request.header("Host") : target.authority();
        request.set("Connection", poolable||upstream!=null?"keep-alive":"close");
        HttpCodec.normalizeLength(request, false);
        captureRequest(exchange, request);
        if ("HTTP/3".equals(protocol)) {
            Http3Client client = http3Client;
            if (!target.tls) throw new IOException("HTTP/3 requires an https:// target URL");
            if (client == null) throw new IOException("HTTP/3 client is not configured");
            exchange.upstreamProtocol = "HTTP/3";
            return preserveHost ? client.execute(target.host,target.connectHost,target.port,request,requestAuthority)
                    : client.execute(target.host, target.connectHost, target.port, request);
        }
        if(poolable)return performPooledHttp1(request,target,exchange);
        if(upstream!=null)return performOnSession(request,target,exchange,requestAuthority,upstream);
        Socket origin = connect(target, protocol);
        try {
            boolean h2 = origin instanceof SSLSocket ? "h2".equals(Alpn.selected((SSLSocket) origin)) : "HTTP/2".equals(protocol);
            if ("HTTP/2".equals(protocol) && !h2) throw new IOException("Origin did not negotiate requested HTTP/2");
            if (h2) {
                exchange.upstreamProtocol = "HTTP/2";
                return Http2Connection.exchange(new BufferedInputStream(origin.getInputStream(), 16 * 1024),
                        origin.getOutputStream(), origin, request, requestAuthority, target.tls ? "https" : "http");
            }
            request.writeTo(origin.getOutputStream());
            HttpCodec.Message response = HttpCodec.readResponse(new BufferedInputStream(origin.getInputStream(), 16 * 1024), request.method());
            exchange.upstreamProtocol = response.startLine.split(" ", 2)[0];
            return response;
        } finally { sockets.remove(origin); close(origin); }
    }

    /** Reuses this client connection's own origin links. Only a safe, bodyless request may meet a stale link and be sent again. */
    private HttpCodec.Message performOnSession(HttpCodec.Message request,Target target,Exchange exchange,String authority,UpstreamSession session)throws IOException {
        String key=target.connectHost+"\n"+target.port+"\n"+target.tls+"\n"+target.host;
        String method=request.method();
        if(request.body.length==0&&("GET".equals(method)||"HEAD".equals(method)||"OPTIONS".equals(method))) {
            UpstreamSession.Link kept=session.borrow(key);
            if(kept!=null)try{return exchangeOn(kept,request,target,exchange,authority,session);}
            catch(UpstreamSession.StaleException ended){CallCancellation.check();if(listener==null)throw ended;}
        }
        Socket origin=connect(target);
        UpstreamSession.Link link;
        try {
            BufferedInputStream input=new BufferedInputStream(origin.getInputStream(),16*1024);
            boolean h2=origin instanceof SSLSocket&&"h2".equals(Alpn.selected((SSLSocket)origin));
            link=new UpstreamSession.Link(key,origin,input,h2?new Http2Connection.Client(input,origin.getOutputStream(),origin):null);
        } catch(IOException|RuntimeException failure){discard(origin);throw failure;}
        return exchangeOn(link,request,target,exchange,authority,session);
    }

    private HttpCodec.Message exchangeOn(UpstreamSession.Link link,HttpCodec.Message request,Target target,Exchange exchange,String authority,UpstreamSession session)throws IOException {
        boolean reusable=false;
        try {
            HttpCodec.Message response;
            if(link.http2!=null) {
                exchange.upstreamProtocol="HTTP/2";
                try{response=link.http2.exchange(request,authority,target.tls?"https":"http");}
                catch(Http2Connection.NoResponseException ended){if(link.reused)throw new UpstreamSession.StaleException(ended);throw ended;}
                reusable=link.http2.reusable();
                return response;
            }
            try {
                request.writeTo(link.socket.getOutputStream());
                link.input.mark(1);
                if(link.input.read()<0)throw new java.io.EOFException("Origin closed without a response");
                link.input.reset();
            } catch(SocketTimeoutException slow){throw slow;}
            catch(IOException ended){if(link.reused)throw new UpstreamSession.StaleException(ended);throw ended;}
            response=HttpCodec.readResponse(link.input,request.method());
            exchange.upstreamProtocol=response.startLine.split(" ",2)[0];
            reusable=reusable(request,response,link.input);
            return response;
        } finally {if(reusable)session.offer(link);else discard(link.socket);}
    }

    /** Rejects buffered surplus as well as EOF-delimited, upgraded, closing or HTTP/1.0 responses. */
    private static boolean reusable(HttpCodec.Message request,HttpCodec.Message response,InputStream input)throws IOException {
        boolean framed="HEAD".equals(request.method())||response.status()==204||response.status()==304
                ||response.header("Content-Length")!=null||"chunked".equalsIgnoreCase(response.header("Transfer-Encoding"));
        return framed&&!response.closeDelimited&&!connectionClose(response)&&response.startLine.startsWith("HTTP/1.1 ")&&input.available()==0;
    }

    private void discard(Socket socket){sockets.remove(socket);close(socket);}

    private static boolean connectionClose(HttpCodec.Message message){for(String[] header:message.headers)if(header[0].equalsIgnoreCase("Connection"))for(String value:header[1].split(","))if(value.trim().equalsIgnoreCase("close"))return true;return false;}

    private HttpCodec.Message performPooledHttp1(HttpCodec.Message request,Target target,Exchange exchange)throws IOException {
        // Exact normalized request head intentionally isolates authority, headers, path and framing.
        String key=target.connectHost+"\n"+target.port+"\n"+target.tls+"\n"+target.host+"\nHTTP/1.1\n"+request.headText();
        Http1Pool.Lease lease=http1Pool.borrow(key);boolean reusable=false;
        try{
            CallCancellation.track(lease);
            Socket origin=lease.socket();
            if(origin==null){origin=connect(target,"HTTP/1.1",lease);lease.input(new BufferedInputStream(origin.getInputStream(),16*1024));}
            CallCancellation.check();BufferedInputStream input=lease.input();if(input==null)throw new java.io.InterruptedIOException("Request cancelled");request.writeTo(origin.getOutputStream());
            HttpCodec.Message response=HttpCodec.readResponse(input,request.method());
            exchange.upstreamProtocol=response.startLine.split(" ",2)[0];
            reusable=reusable(request,response,input);
            CallCancellation.check();return response;
        }catch(IOException|RuntimeException error){reusable=false;throw error;}finally{lease.release(reusable);}
    }

    private Socket connect(Target target) throws IOException {
        return connect(target, "AUTO");
    }

    private Socket connect(Target target, String protocol) throws IOException {return connect(target,protocol,null);}

    private Socket connect(Target target,String protocol,Http1Pool.Lease lease)throws IOException {
        Socket origin = connectTcp(target,lease);
        try {
            if (target.tls) {
                SSLSocket tls = (SSLSocket) upstreamTls.createSocket(origin, target.host, target.port, true);
                SSLParameters parameters = tls.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                if ("HTTP/1.1".equals(protocol)) Alpn.configure(parameters, "http/1.1");
                else if ("HTTP/2".equals(protocol)) Alpn.configure(parameters, "h2");
                else Alpn.configure(parameters, "h2", "http/1.1");
                tls.setSSLParameters(parameters);
                if(lease!=null)lease.socket(tls);
                tls.startHandshake();
                sockets.remove(origin);
                sockets.add(tls);
                origin = tls;
            }
            CallCancellation.check();
            return origin;
        } catch (IOException | RuntimeException e) {
            sockets.remove(origin);
            close(origin);
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("Cannot connect upstream", e);
        }
    }

    private Socket connectTcp(Target target,Http1Pool.Lease lease)throws IOException {
        java.net.InetAddress resolved=com.ccs.sprig.core.net.HostResolver.resolve(target.connectHost,false);
        for(int attempt=0;attempt<3;attempt++){
            CallCancellation.check();Socket origin=socketFactory.get();
            if(lease==null)CallCancellation.track(origin);else lease.socket(origin);
            sockets.add(origin);boolean localCollision=false;
            try{
                // Materialize the descriptor before Android VPN protection; no request bytes exist yet.
                try{origin.bind(null);}catch(java.net.BindException collision){localCollision=true;throw collision;}
                if(protector!=null&&!protector.protect(origin))throw new IOException("Cannot exclude upstream socket from VPN");
                origin.setTcpNoDelay(true);origin.setSoTimeout(READ_TIMEOUT);CallCancellation.check();
                try{origin.connect(new InetSocketAddress(resolved,target.port),CONNECT_TIMEOUT);}catch(java.net.BindException collision){localCollision=true;throw collision;}
                CallCancellation.check();return origin;
            }catch(IOException|RuntimeException failure){
                sockets.remove(origin);close(origin);CallCancellation.check();
                // Only a local bind/connect collision can retry, at most three newly protected sockets.
                // TLS, HTTP writes, stale pooled sockets and response errors are outside this loop.
                if(localCollision&&attempt<2)continue;
                if(failure instanceof IOException)throw (IOException)failure;
                throw new IOException("Cannot connect upstream",failure);
            }
        }
        throw new IOException("Cannot connect upstream after local port collisions");
    }

    private void relay(Socket client, InputStream input, OutputStream output, Target target, byte[] prefix) throws IOException {
        // Raw forwarding must not create a second TLS layer around the client's TLS stream.
        Target raw = new Target(target.host, target.connectHost, target.port, false, "/", true);
        Socket origin = connect(raw);
        Exchange exchange = new Exchange();
        exchange.id = store.nextId(); exchange.timeMillis = System.currentTimeMillis();
        exchange.method = "TUNNEL"; exchange.protocol = "TCP"; exchange.tls = target.tls;
        exchange.url = (target.tls ? "tls://" : "tcp://") + target.authority();
        long started = System.nanoTime();
        try {
            origin.getOutputStream().write(prefix);
            origin.getOutputStream().flush();
            Future<?> upload = pumps.submit(() -> {
                try { copy(input, origin.getOutputStream()); origin.shutdownOutput(); }
                catch (IOException e) { close(origin); }
            });
            copy(origin.getInputStream(), output);
            // A peer's FIN closes one direction only; uploads may still finish after a response FIN.
            client.shutdownOutput();
            try { upload.get(READ_TIMEOUT, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException("Raw relay interrupted", e); }
            catch (ExecutionException e) { throw new IOException("Raw relay upload failed", e.getCause()); }
            catch (TimeoutException e) { upload.cancel(true); throw new IOException("Raw relay half-close timed out", e); }
        } catch (RejectedExecutionException e) { throw new IOException("Raw relay concurrency limit reached", e); }
        finally {
            exchange.durationMillis = elapsed(started);
            store.recordOwned(exchange);
            sockets.remove(origin);
            close(origin);
        }
    }

    private Exchange begin(HttpCodec.Message request, Target target) {
        Exchange exchange = new Exchange();
        exchange.id = store.nextId(); exchange.timeMillis = System.currentTimeMillis();
        exchange.method = request.method(); exchange.url = target.url(); exchange.tls = target.tls;
        captureRequest(exchange, request);
        return exchange;
    }

    private static void captureRequest(Exchange exchange, HttpCodec.Message request) {
        exchange.requestHeaders = request.headText();
        exchange.requestBody = capture(request.body);
        exchange.truncated |= request.body.length > CAPTURE_LIMIT;
    }

    private static void captureResponse(Exchange exchange, HttpCodec.Message response) throws IOException {
        exchange.status = response.status();
        exchange.responseHeaders = response.headText();
        exchange.responseBody = capture(response.body);
        exchange.truncated |= response.body.length > CAPTURE_LIMIT;
    }

    private void recordFailure(Target target, Exception failure) {
        Exchange exchange = new Exchange();
        exchange.id = store.nextId(); exchange.timeMillis = System.currentTimeMillis();
        exchange.method = "ERROR"; exchange.error = safeMessage(failure);
        exchange.url = target == null ? "proxy://local" : target.url();
        exchange.tls = target != null && target.tls;
        exchange.truncated = exchange.error.contains("limit") || exchange.error.contains("exceeds");
        store.recordOwned(exchange);
    }

    private boolean inScope(String host) {
        Set<String> allowed = scope;
        if (allowed.isEmpty()) return true;
        host = host.toLowerCase(Locale.ROOT);
        for (String suffix : allowed) if (host.equals(suffix) || host.endsWith("." + suffix)) return true;
        return false;
    }

    private static Target targetFor(HttpCodec.Message request) throws IOException {
        String path = request.startLine.split(" ", 3)[1];
        if (WebSocketHandshake.isWebSocket(request) && (path.startsWith("ws://") || path.startsWith("wss://")))
            return Target.url((path.startsWith("wss://") ? "https" : "http") + path.substring(path.indexOf(':')));
        if (path.startsWith("http://") || path.startsWith("https://")) return Target.url(path);
        if (!path.startsWith("/") && !path.equals("*")) throw new IOException("Unsupported request target");
        String host = request.header("Host");
        if (host == null) throw new IOException("HTTP request requires Host");
        return Target.authority(host, 80, false).withPath(path);
    }

    private static byte[] capture(byte[] bytes) { return Arrays.copyOf(bytes, Math.min(bytes.length, CAPTURE_LIMIT)); }
    private static long elapsed(long start) { return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start); }
    private static boolean looksHttp(byte first) { return first >= 'A' && first <= 'Z'; }
    private static String safeMessage(Throwable throwable) {
        String text = throwable.getMessage();
        if (text == null || text.isEmpty()) text = throwable.getClass().getSimpleName();
        text = text.replace('\r', ' ').replace('\n', ' ');
        return text.length() > 512 ? text.substring(0, 512) : text;
    }

    private static void sendError(OutputStream output, int status, String message) throws IOException {
        byte[] body = ("Sprig: " + message + "\n").getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + (status == 403 ? " Forbidden" : status == 503 ? " Service Unavailable" : " Bad Gateway")
                + "\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        output.write(head.getBytes(StandardCharsets.US_ASCII));
        output.write(body); output.flush();
    }

    private static HttpCodec.Message errorMessage(int status, String error) {
        HttpCodec.Message message = new HttpCodec.Message(); message.startLine = "HTTP/1.1 " + status;
        message.body = ("Sprig: " + error + "\n").getBytes(StandardCharsets.UTF_8);
        message.set("Content-Type", "text/plain; charset=utf-8"); message.set("Content-Length", Integer.toString(message.body.length));
        return message;
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        int count;
        while ((count = input.read(buffer)) != -1) { output.write(buffer, 0, count); output.flush(); }
    }

    private static ExecutorService executor(String name, int maximum) {
        ThreadFactory factory = runnable -> { Thread thread = new Thread(runnable, name); thread.setDaemon(true); return thread; };
        return new ThreadPoolExecutor(0, maximum, 45, TimeUnit.SECONDS, new SynchronousQueue<>(), factory);
    }

    /** A full fixed pool with a bounded queue; idle threads end after 45 seconds. */
    private static ThreadPoolExecutor queued(String name, int threads, int queue) {
        ThreadFactory factory = runnable -> { Thread thread = new Thread(runnable, name); thread.setDaemon(true); return thread; };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(threads, threads, 45, TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(queue), factory);
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }

    private static void close(java.io.Closeable closeable) {
        if (closeable != null) try { closeable.close(); } catch (IOException ignored) { }
    }

    private static final class Target {
        final String host, connectHost, path;
        final int port;
        final boolean tls, fixed;
        Target(String host, String connectHost, int port, boolean tls, String path, boolean fixed) {
            this.host = host; this.connectHost = connectHost; this.port = port; this.tls = tls; this.path = path; this.fixed = fixed;
        }
        static Target url(String value) throws IOException {
            try {
                URI uri = new URI(value);
                boolean tls = "https".equalsIgnoreCase(uri.getScheme());
                if (!tls && !"http".equalsIgnoreCase(uri.getScheme())) throw new IOException("URL must use HTTP or HTTPS");
                if (uri.getHost() == null || uri.getUserInfo() != null) throw new IOException("URL requires a host without credentials");
                String host = CertificateAuthority.normalizeHost(uri.getHost());
                int port = uri.getPort() < 0 ? (tls ? 443 : 80) : uri.getPort();
                if (port < 1 || port > 65535) throw new IOException("Invalid URL port");
                String path = uri.getRawPath();
                if (path == null || path.isEmpty()) path = "/";
                if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
                return new Target(host, host, port, tls, path, false);
            } catch (URISyntaxException e) { throw new IOException("Invalid URL", e); }
        }
        static Target authority(String value, int defaultPort, boolean tls) throws IOException {
            Target parsed = url((tls ? "https://" : "http://") + value);
            if (!parsed.path.equals("/")) throw new IOException("Invalid proxy authority");
            return new Target(parsed.host, parsed.host, parsed.port, tls, "/", true);
        }
        Target withHost(String value, boolean useTls) { return new Target(value, connectHost, port, useTls, path, true); }
        Target withPath(String value) throws IOException {
            String path = value;
            if (value.startsWith("http://") || value.startsWith("https://")) {
                Target absolute = url(value);
                if (!absolute.host.equalsIgnoreCase(host) || absolute.port != port || absolute.tls != tls)
                    throw new IOException("Request target cannot escape its CONNECT origin; use Repeater for a new target");
                path = absolute.path;
            }
            if (!path.startsWith("/") && !path.equals("*")) throw new IOException("Unsupported request target");
            return new Target(host, connectHost, port, tls, path, fixed);
        }
        String authority() {
            String formatted = host.indexOf(':') >= 0 ? "[" + host + "]" : host;
            return formatted + (port == (tls ? 443 : 80) ? "" : ":" + port);
        }
        String url() { return (tls ? "https://" : "http://") + authority() + path; }
    }
}
