package com.ccs.sprig.core.proxy;

import com.ccs.sprig.core.http2.Http2Connection;
import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Origin connections kept for one client connection. They are never shared with another client connection or tool,
 * so reuse gives an origin nothing it would not see from the same client connecting directly. A link serves one
 * exchange at a time and only an exactly matching route, TLS identity and port. Idle links are bounded per session
 * and, through the shared counter, per proxy; closing the client connection closes them all.
 */
final class UpstreamSession implements Closeable {
    static final int MAX_IDLE_TOTAL = 32;
    static final long IDLE_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(15);

    /** A reused connection ended before any response arrived; a safe bodyless request may use a new connection once. */
    static final class StaleException extends IOException {
        StaleException(IOException cause) { super(cause.getMessage(), cause); }
    }

    static final class Link {
        final String key;
        final Socket socket;
        final BufferedInputStream input;
        /** Null for HTTP/1.1. */
        final Http2Connection.Client http2;
        boolean reused;
        private long idleSince;
        Link(String key, Socket socket, BufferedInputStream input, Http2Connection.Client http2) {
            this.key = key; this.socket = socket; this.input = input; this.http2 = http2;
        }
    }

    private final int maxIdle;
    private final AtomicInteger idleTotal;
    private final Consumer<Socket> disposer;
    private final ArrayDeque<Link> idle = new ArrayDeque<>();
    private boolean closed;

    UpstreamSession(int maxIdle, AtomicInteger idleTotal, Consumer<Socket> disposer) {
        this.maxIdle = maxIdle; this.idleTotal = idleTotal; this.disposer = disposer;
    }

    synchronized Link borrow(String key) {
        long now = System.nanoTime();
        Link chosen = null;
        for (Iterator<Link> links = idle.iterator(); links.hasNext(); ) {
            Link link = links.next();
            if (link.socket.isClosed() || now - link.idleSince >= IDLE_NANOS) { links.remove(); idleTotal.decrementAndGet(); disposer.accept(link.socket); }
            else if (chosen == null && link.key.equals(key)) { links.remove(); idleTotal.decrementAndGet(); chosen = link; }
        }
        if (chosen != null) chosen.reused = true;
        return chosen;
    }

    synchronized void offer(Link link) {
        if (closed || link.socket.isClosed()) { disposer.accept(link.socket); return; }
        while (idle.size() >= maxIdle) { idleTotal.decrementAndGet(); disposer.accept(idle.removeFirst().socket); }
        if (idleTotal.incrementAndGet() > MAX_IDLE_TOTAL) { idleTotal.decrementAndGet(); disposer.accept(link.socket); return; }
        link.idleSince = System.nanoTime();
        idle.addLast(link);
    }

    @Override public synchronized void close() {
        closed = true;
        for (Link link : idle) { idleTotal.decrementAndGet(); disposer.accept(link.socket); }
        idle.clear();
    }
}
