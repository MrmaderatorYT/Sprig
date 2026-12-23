# In-app inspection browser, site map and match/replace

Status: released in **0.3 Preview** (versionCode 5). JVM/Robolectric checks, one emulator session and one Pixel 7a session are recorded in [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md); no device matrix has been run.

## Why it exists

On stock, non-rooted Android 7+ an app trusts a user-installed CA only if its own network security configuration opts in. Sprig therefore cannot decrypt arbitrary third-party apps. The inspection browser is the path that works without root and without installing any CA: the pages are loaded by Sprig's own WebView, and Sprig decides which interception certificate that WebView accepts.

## Browser

- Tools → Browser (also the Overview checklist, the empty HTTP history and the empty Target page) opens `BrowserActivity`. It uses the Android System WebView through `androidx.webkit.ProxyController`; no browser engine is bundled.
- All WebView traffic is routed to the existing loopback `ProxyServer` (`127.0.0.1:<ephemeral port>`), so requests appear in HTTP history, Intercept, Site map and match/replace exactly like VPN-captured traffic. VPN capture does not have to be running.
- **No direct fallback.** If `WebViewFeature.PROXY_OVERRIDE` is unsupported, the WebView is missing, or the proxy cannot start, the browser shows the reason and loads nothing. Implicit bypass rules are removed, so loopback and local test servers are proxied too. The proxy's own port cannot be opened as a page.
- **Certificate decision** (`BrowserTrust`, `CertificateAuthority.issuedFor`): the WebView trusts the system store only. `onReceivedSslError` proceeds only when the sole reported problem is an unknown issuer and the leaf (a) is signed by this device's own CA key, not merely named like it, (b) is currently valid, (c) is not a CA certificate and (d) names exactly the requested host. Expired, not-yet-valid, mismatched or invalid certificates are always cancelled. The real origin is still verified by the proxy with normal chain and hostname validation; an origin that fails is shown as a Sprig error page.
- Hosts outside the inspection scope are tunnelled unchanged and validated by the WebView against the system store.
- Hardening: JavaScript and DOM storage on (needed for real applications); file and content access, multiple windows, geolocation, permission requests, downloads and file uploads off; non-http(s) schemes are not opened; Safe Browsing lookups and WebView metrics upload are disabled in the manifest.
- What WebView does on its own: it adds `X-Requested-With: <app package>` to requests, and the proxy removes a header with exactly that value from requests it can read (not from passed-through tunnels of out-of-scope hosts). It also queries `content-autofill.googleapis.com` for form-field predictions; explicit-proxy CONNECTs to that host are refused locally with 403 and are not history entries. Other WebView-internal traffic may exist in other WebView versions; anything the WebView sends through the proxy to an in-scope host is visible in history.
- Cookies, site storage and cache of the WebView live in app-private storage for the lifetime of the app process, or until the user chooses “Clear browsing data”. Whatever an earlier process left behind is cleared the first time the browser becomes ready in a new process. The app's backup rules already exclude all app data.
- The loopback proxy is reference-counted between owners (`vpn`, `browser`) in `SprigApp`; it stops only when the last owner releases it.

- One browser screen: opening it again from the checklist, HTTP history, Tools or Site map brings the existing screen forward with its page. The proxy override is process-wide, so only the last browser screen removes it.

Known limits: one tab; responses are buffered whole (up to 4 MiB) before the page receives them, so there is no streaming and larger bodies fail; no downloads/uploads; no client certificates; HTTP/3 is not offered to the WebView (it speaks HTTP/1.1 or HTTP/2 to the proxy path it is given); WebSocket capture follows the existing HTTP/1 Upgrade path; the WebView's user agent and TLS fingerprint differ from Chrome's. Behaviour depends on the installed WebView version.

## Page loading (after 0.3 Preview, not released)

A page asks for dozens of resources at once. The proxy makes them wait instead of refusing them:

| Bound | Value |
| --- | --- |
| Client connections served / queued | 32 / 32; while some are queued, idle HTTP/1 keep-alive connections are closed to admit them, never one whose next request was accepted; beyond that, 503 |
| Origin exchanges at once, capture and tools together | 2, 4 or 8 by heap size, as before |
| Wait for a free origin exchange | up to 30 s for proxied requests; Repeater, Intruder and Scanner still get "busy" at once |
| HTTP/2 streams | 8 per client connection; two workers per origin exchange, the rest wait |
| Request bodies in memory | 4 MiB × origin exchanges, shared by all client connections |
| HTTP/1 responses held until the client has read them | two per origin exchange |
| Intercept | 16 shown; later requests wait up to 120 s for a place |

Origin connections are reused (`UpstreamSession`), HTTP/1.1 and HTTP/2 alike:

- A kept connection belongs to one client connection and closes with it. It is never shared with another app, page connection or tool, and only serves the same destination address, port, TLS mode and host name. Certificate and hostname validation happens when it is opened.
- One exchange at a time. At most one idle connection per HTTP/1 client, the origin-exchange limit per HTTP/2 client, 32 per proxy, 15 s idle.
- Only bodyless GET, HEAD and OPTIONS use a kept connection. If it turns out to be closed before any response arrives, the request is sent once more on a new connection. Other methods always open a new connection and are never repeated.
- HTTP/2 origins get a 1 MiB receive window instead of 64 KiB.

The key for interception certificates is generated while the browser starts, not during the first HTTPS page.

## Site map

`core.sitemap.SiteMap` builds an origin → path tree from the bounded history on a worker thread and sends nothing. Limits: 4,000 nodes, depth 12, 32 parameter names per node; when a limit is hit the exchange is counted under the nearest retained ancestor and the map is flagged as truncated. Numeric, UUID, long-hex and token-like segments are grouped into `{number}`, `{uuid}`, `{hex}`, `{token}`. From a node the latest request can be sent to Repeater, the URL opened in Scanner or the browser, and an origin's host added to scope (with a warning when that narrows an empty “all hosts” scope).

## Match and replace

`core.rules.MatchReplaceRules`: up to 32 ordered rules for request/response headers and bodies, literal or RE2 regex, optional exact host. They run on proxied in-scope HTTP exchanges after Intercept; Repeater, Intruder, Scanner and WebSocket messages are not rewritten.

- A rule can rewrite the `Host` header that is sent, but the connection target and the TLS identity that is verified always come from the original destination.
- Header results containing CR/LF or an invalid header line are rejected and counted as skipped.
- Body rules decode complete `gzip`, `deflate` or `br` bodies (≤ 1 MiB decoded), rewrite them and forward them uncompressed with consistent framing; oversized, truncated or unsupported bodies pass through unchanged and are counted as skipped.
- Rules are stored in app-private preferences. A damaged stored value disables rewriting and is reported; it is never half-applied.

## Decoded body view

History detail, history search, Scanner text analysis and Intruder grep/extract use a bounded decoded view (`core.codec.ContentDecoder`: gzip, deflate, brotli, up to three layers, 4 MiB cap, partial output flagged; `zstd` is not supported and is reported as not decodable). Captured wire bytes and evidence are not modified.
