# Repeater: raw mode, edited Host and parallel groups

Three explicit Repeater options for request-framing and timing experiments. They exist only in Repeater; proxied traffic, Intercept, Intruder and Scanner keep the strict parser and are unchanged. Use them only on targets you are allowed to test.

None of them changes routing or trust: the target URL alone selects the address, port, TLS SNI and the certificate chain and hostname check. Nothing is retried, pooled or sent to any host other than the URL's.

## Keep edited Host

Off (default): the `Host` header is replaced by the URL authority. On: `Host` is sent as written (as `:authority` over HTTP/2 and HTTP/3). This uses the same `preserveHost` path Intruder already had.

## Raw mode

Requires HTTP/1.1 or HTTP/2 selected explicitly; AUTO and HTTP/3 are refused.

- **HTTP/1.1**: the editor text is sent byte-for-byte on one new connection. Sprig does not repair `Content-Length`, does not remove `Transfer-Encoding`, does not reject duplicate or conflicting headers and does not add `Connection`. Line breaks in the head become CRLF. The body is sent as it is in the editor, so a captured binary body keeps its bare LF and CR bytes. A line break that you type follows the one before it, which is CRLF in a captured request. If the whole text has no CRLF at all, it was typed or pasted as a whole, and every line break becomes CRLF. Characters outside one byte are sent as UTF-8: see [TOOLS.md](TOOLS.md#from-editor-text-to-bytes).
- The first response is parsed and shown. Sprig then waits up to 0.8 s for further bytes on the same connection (up to 256 KiB) and shows them under a separator; this is where a second, desynchronised response appears. If no complete response arrives within 20 s the result says so and shows the elapsed time.
- **HTTP/2**: the header list is sent without normalization or field validation. The request line gives `:method` and `:path`; `Host` becomes `:authority`; a line starting with `:` overrides or adds a pseudo-header. `Content-Length` and `Transfer-Encoding` are sent as written and no `content-length` is added. Names are lower-cased. Inside a name or value, the two-character sequences `\r`, `\n` and `\\` stand for CR, LF and a backslash, so a header can carry a line break. The body is sent as written.
- Limits: 1 MiB per raw request, 64 KiB head for HTTP/2, 16,000-byte body for HTTP/2 raw requests, 256 KiB per HTTP/2 response.

Raw requests are recorded in History as written.

## Send group in parallel

Sends either N copies of the current tab or every open tab with the same scheme, host and port once, so that all requests complete at the origin at nearly the same moment.

- **HTTP/2** (selected, or negotiated under AUTO): one connection. All request heads and all body bytes except the last are written first; after a 100 ms pause every final frame is written in a single write. Up to 30 requests, 16,000 bytes per body, 60,000 bytes of bodies per group, and never more than the origin's concurrent-stream limit.
- **HTTP/1.1**: one connection per request, up to 8. Every request is written except its last byte; after a 100 ms pause the last bytes are written in a tight loop. Responses are then read in order, so the per-request time is an upper bound, not a precise measurement.
- The whole group takes one slot of the shared upstream admission budget. HTTP/3 is not supported.
- Every response is saved to History; the Repeater shows status, size and time per request and the first response in full.
- With raw mode on, group members are sent raw; otherwise they pass the strict editor parser first.

## What is and is not verified

- JVM (`core/src/test/java/com/ccs/sprig/core/raw/RawReplayTest.java`, local fixtures): raw HTTP/1.1 bytes arrive unchanged while the normal path still rejects the same bytes; raw HTTP/2 keeps conflicting length headers, a CR LF inside a value, a pseudo-header override and the body; the HTTP/2 group performs exactly one write for all final frames and nothing completes a stream earlier; the HTTP/1.1 group completes no request before every connection is open; limits and protocol requirements are enforced.
- Emulator (API 33, debug build, local plain-HTTP fixture): raw HTTP/1.1, a group of six over HTTP/1.1, Keep edited Host. See [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md).
- Not verified: HTTP/2 paths on a device or against a TLS origin; that the single write leaves the device as one TCP segment (it depends on the TLS record size, path MTU and the network stack); any real smuggling or race-condition target. This is not a claim of parity with Burp Suite's single-packet attack or HTTP Request Smuggler.
- Not provided: sending several requests in sequence on one kept-alive connection as a tool feature (in raw HTTP/1.1 mode two requests can be written in one editor), per-request payload variation inside a group, typing a single bare LF or CR byte into a CRLF request, HTTP/2 frame-level editing.
