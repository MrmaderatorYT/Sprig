# Conservative HTTP/1.1 connection reuse

This page covers tool requests with forced HTTP/1.1. Proxied browser and app traffic has its own per-client reuse, described in [BROWSER.md](BROWSER.md#page-loading-after-03-preview-not-released).

Forced HTTP/1.1 bodyless GET/HEAD exchanges without Cookie, Authorization, Proxy-Authorization or Upgrade headers, and without an explicit Connection: close request, can reuse an origin connection. AUTO, HTTP/2, HTTP/3, WebSocket upgrades, requests with bodies and requests carrying those credentials keep their existing fresh-connection behavior. This narrow policy intentionally leaves general cross-path pooling and multiplexing for later work.

## Isolation and limits

- Four idle sockets per ProxyServer, 15-second monotonic idle TTL. TTL cleanup occurs at borrow; no background scheduler or extra thread is created. Eviction/stop closes and removes the socket from the proxy's owned-socket set.
- The key contains original route/connect host and port, TLS flag and certificate/SNI identity, forced protocol, and the complete normalized request head, including Host/authority, path and headers. Changing any of these creates a distinct pool key. A raw Host override never changes TLS identity or the connection route.
- TLS continues to use the existing trusted origin SSLSocketFactory, HTTPS endpoint identification and original hostname. No trust configuration or cryptographic algorithm changed.
- Only a fully parsed HTTP/1.1 response with known framing (Content-Length, chunked, or defined no-body semantics) and no Connection: close can return a connection. Buffered surplus bytes prevent reuse. The same BufferedInputStream is retained across sequential exchanges; no pipelining is introduced.
- A stale or failed reused socket produces an explicit request failure and is closed. There is no hidden reconnect/retry, even for GET.

## Cancellation ownership

Each borrowed connection has a new request-local Closeable lease registered with CallCancellation. New sockets are attached to that lease before connect, and the TLS socket is attached before its handshake. A completed lease atomically detaches its entry before the pool accepts it. A late cancellation of the previous call therefore cannot close the same socket after another call borrows it. Failed/cancelled exchanges never return their socket to idle storage.

The original raw-socket tracking path remains for non-pooled requests. Stop clears the idle pool and disables new returns until the proxy is started again; requests made directly after Stop can still use fresh connections as before.

## Verification and boundaries

Added Http1PoolTest exercises exact-request reuse, credential/header/authority isolation, Connection: close rejection, stale failure without retry, old-call cancellation ownership, bounded idle count and Stop cleanup using private loopback fixtures. Test results are recorded by the integrating change.

This establishes implemented reuse and deterministic socket-count checks, not measured throughput or battery improvement. HTTPS pooling on Android and provider-specific runtime behavior still need device acceptance. No HTTP/2 shared multiplexing or TLS/QUIC resumption is claimed.

## Fresh TCP source-port collisions

The 2026-11-28 traced host soak reproduced a `BindException: Address already in use` in `Net.connect0`, after the proxy had explicitly bound a protected source socket but before HTTP bytes were written. Fresh raw TCP establishment now makes at most three attempts when, and only when, `Socket.bind` or `Socket.connect` throws `BindException`. Each failed socket is closed and removed before a new descriptor is bound and protected. Cancellation is checked before each attempt and after failure; a cancelled call cannot retry.

TLS creation/handshake, HTTP writes, response parsing, stale pooled sockets, other SocketException values and other I/O failures are outside that retry boundary. In particular, this does not retry POST/PUT/PATCH/DELETE after any request bytes have been sent. The unchanged single-attempt behavior for other failures avoids treating the first untraced `Invalid argument` error as a diagnosed port collision.

`ConnectCollisionTest` injects sockets which deterministically fail before connect. It covers two collisions followed by a single observed POST, the three-attempt bound, cancellation, unrelated SocketException and a TLS-layer BindException which must not retry. These fixtures establish the retry boundary; subsequent host-soak reports and device verification remain separate evidence.
