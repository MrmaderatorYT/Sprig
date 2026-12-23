# Sprig architecture

All repository code is Java; Android uses native Material 3 views. Gradle is Groovy. There is no Kotlin compiler plugin, JNI/NDK transport, remote capture gateway, analytics or default cloud connection.

## Packet and request paths

```text
Selected apps → Android VpnService TUN (IPv4/IPv6 TCP/UDP)
  TCP 80/443/8080/8443 → local proxy → optional TLS MITM / ALPN
      HTTP/1 codec or HTTP/2 framing + Netty HPACK
      → shared Intercept → bounded upstream admission → origin HTTP/1 or HTTP/2
      HTTP/1 Upgrade → independent WebSocket readers / ordered message delivery
  QUIC UDP → Initial SNI/ALPN inspection → optional local QUIC MITM
      HTTP/3 + QPACK → shared Intercept → admission → actual HTTP/3 origin
  Out-of-scope TLS/QUIC and other supported TCP/UDP → protected direct sockets
```

All origin TLS paths verify certificate trust and hostname, including the explicit raw and parallel Repeater paths in `core.raw` ([RAW_REPEATER.md](RAW_REPEATER.md)), which change only what is written after the connection is established. The original IP/port stays pinned for transparent capture. Explicit Repeater selects its origin from the URL and request path from the editor. Redirects are returned, never automatically followed by the transport.

IPv4 and bounded IPv6 TCP/UDP enter the same protected bridge. Unsupported IPv6 extension/fragment semantics are dropped before flow allocation (see IPV6.md). Fragmented IPv4, general ICMP/ICMPv6, IPv6-only/NAT64 acceptance and ECH need further support. Underlying IPv4/IPv6 DNS resolvers are reused; public resolvers remain fallback only.

VPN IPv6 advertisement follows a snapshot of the physical link: a usable IPv6 address and unicast default route are required. IPv6 DNS is omitted when that family is unavailable; no `allowFamily` bypass or origin-address rewrite is used. Address/route/family changes trigger serialized lifecycle reconciliation. This prevents an IPv4-only Wi-Fi connection from falsely appearing IPv6-capable to browsers. See [BROWSER_NETWORK_2026_11_29.md](BROWSER_NETWORK_2026_11_29.md).

## Modules

- `app`: VPN lifecycle/consent, adaptive budgets, Material 3 workspaces, explicit Storage Access Framework exports.
- `core`: packet bridge, proxy, HTTP/1/2/3 adapters, CA, history, interception, WebSocket, Intruder, Scanner, HAR, payload replay. Packages for the testing tools (0.3 Preview) in [TOOLS.md](TOOLS.md): `jwt`, `smuggle`, `miner`, `sequencer`, `compare`, `session` (cookie jar, macros, session rules), `discovery`, `poc`; WebSocket compression and rules live in `websocket`.
- `quic`: exact Kwik 0.12.2 source port, with its optional JMX heap logger replaced by a no-op hook for Android.
- `qpack`: exact QPACK 2.1 source port, replacing one newer InputStream method with an equivalent bounded loop.
- `oast`: Android-compatible authenticated Collaborator client and data models.
- `collaborator-server`: separate JDK 17 application serving OAST callbacks and an isolated authenticated API.

Original LGPL source JARs, complete modified source modules, patch descriptions and license texts are included. No QUIC/TLS cryptographic algorithms are rewritten by Sprig.

## Limits and privacy

- History: 1,000 entries, 10% of process heap bounded to 4–24 MiB. Body capture512 KiB per side; inspected message4 MiB; headers64 KiB; editor1 MiB.
- Capture workers, relay pumps and shared upstream admission: 2 at heap≤128 MiB,4 at≤256 MiB,8 above. Admission covers Scanner, Intruder, Repeater, payload replay, HTTP/1/2/3 and rejects overload explicitly. A validated WebSocket upgrade releases its HTTP permit and transfers sockets to a separately bounded hub.
- TUN: one NIO selector, up to96 TCP and128 UDP flows,32 KiB windows, packet queue512, idle/connect/retransmission limits.
- HTTP/2:8 active streams/connection,4 MiB aggregate pending request bodies,64 KiB header lists,4 KiB HPACK table,16 KiB inbound frames. Server push/extended CONNECT disabled.
- HTTP/3:2 or4 gateway flows,32 queued datagrams and64 KiB pending wire bytes per flow,512 KiB QUIC connection receive budget,64 KiB stream budget, bounded shared workers. QPACK dynamic capacity0.
- Intercept:16 waiting requests,120-second decision timeout. Stop cancels waits. Turning interception off forwards the originals.
- WebSocket: at most 4 active sessions (fewer on small heaps), separate readers and ordered delivery, 1 MiB messages, 2 MiB queued/session, 8 MiB captured history. Independent interception keeps Ping/Pong responsive. Ordered Close preserves accepted preceding data. Compression and H2/H3 extended CONNECT are disabled.
- Intruder: four lazy position modes; one active run, 1–4 workers, 100,000-attempt budget, global pacing, per-attempt cancellation/deadline, bounded payload/result memory, RE2 grep and explicit export. Recent two runs are retained in process memory.
- Scanner: one origin, GET-only by default; captured POST requires stateful opt-in. Sixteen selectable categories, bounded insertion discovery, per-check/global budgets and pacing. Credential templates are origin-validated. Reports include probe/control references and confidence; static/browser heuristics remain observations.
- DNS: two expiring resolver workers, queue eight, 12-second caller deadline. Numeric IPs are parsed without DNS; scoped cancellation wakes the waiting request even if the OS lookup ignores interruption. TLS/SNI still uses the original target name. Interface-scoped IPv6 literals are rejected.
- Scanner/Intruder cancellation owns only scoped sockets/QUIC handles. Closing is done away from the UI thread. UI work queues are bounded and reject excess actions explicitly.
- OAST server:128 sessions,24-hour TTL,256 events/2 MiB each,16 MiB aggregate,256 KiB JSON pages. Separate public-callback and management worker pools; SMTP/TCP DNS have absolute connection deadlines.
- Session handling (0.3 Preview): rules apply only to the tools and hosts they name; requests from tools pass through `SprigApp.sendTool`, which runs the rule's cookie jar, expiry check and single-flight macro before the normal replay path. Captured VPN and browser traffic is not changed by session rules. Rules are AES-GCM encrypted with the app Keystore key in no-backup storage; the cookie jar is process memory only.
- CA keys stay in app-private no-backup storage, public certificate export excludes the key. Keys are not hardware-backed in this version.
- Traffic, reports and OAST sessions are process-local and ephemeral by default. Explicit user-saved projects persist HTTP history and current Repeater drafts as folders in `Documents/Sprig/projects`, each `project.sprig` sealed with AES-256-GCM under a PBKDF2-HMAC-SHA256 key derived from the user's password (`projects.ProjectFile`, `ProjectFolders`); passwords are never stored, and an optionally remembered derived key is sealed with the Android Keystore key in no-backup storage (`KeyVault`). Older Keystore-only snapshots stay in no-backup storage until the user moves them. No network jobs resume. See PROJECTS.md for the format, import/export and reinstall behavior. HAR/JSON export is explicit and may contain sensitive target data. Collaborator API credentials never appear in callback domains or polling URLs.

## Performance and verification

Buffered protocol parsing, bounded queues/bodies, cached leaf credentials, batched UI refresh, independent HTTP/2 stream dispatch and R8/resource shrinking are implemented. Large drafts live in process memory rather than Android saved-state parcels. The QUIC source port creates no JMX monitor thread.

Proxied traffic reuses origin connections only inside the client connection that opened them (`UpstreamSession`), and waits for a free exchange instead of failing; bounds are in [BROWSER.md](BROWSER.md#page-loading-after-03-preview-not-released). For tools, fresh origin connections remain the default. Forced HTTP/1.1 bodyless GET/HEAD without Cookie/Authorization/Proxy-Authorization can reuse a bounded idle pool keyed by the exact route, TLS identity and normalized request head. Other protocols/methods use fresh connections. General pooling, resumption and streaming bodies remain pending; see HTTP1_POOL.md. Stage0.4 adds one shared retained-owner byte budget for history, WebSocket and Intruder; transient protocol/native/UI/snapshot memory is not universally reserved. See MEMORY_BUDGET.md. Host unpaced testing also exposes ephemeral-port/TIME_WAIT exhaustion, so the reproducible load harness offers explicit pacing. Current controls do not prove maximum throughput or battery efficiency. Initial Pixel7a/API37 debug runtime and HTTP/IPv4 VpnService evidence are recorded in STAGE_0_4.md. Other API/OEM/browser protocols, sustained profiling and radio/battery validation remain pending.

See `VALIDATION.md`, `DEVICE_TESTING.md`, `WEBSOCKET.md`, `INTRUDER.md`, `SCANNER.md`, `HTTP3.md` and `COLLABORATOR.md` for concrete checks and deployment requirements.

## Privacy boundaries (0.1.2 plus projects, 0.2–0.3 Preview)

Launcher-app catalog is queried on demand on the UI work queue. Only the selected package names persist in private preferences, consumed by VpnService.Builder; catalog data is not a network/export input. Before user-started capture, a DialogFragment requires explicit disclosure consent ahead of normal Android permission flow. Captures are process-local by default; explicit encrypted project snapshots are the local persistence exception. The development disclosure describes that choice. Upstream traffic still leaves the device. EmojiCompat automatic downloadable-font initialization is disabled; platform font rendering remains. Detailed dependency/DEX evidence and limits: [PRIVACY_AUDIT.md](PRIVACY_AUDIT.md).

## Inspection browser, site map and match/replace (0.3 Preview)

`SprigApp.acquireProxy/releaseProxy` reference-count the loopback `ProxyServer` between VPN capture and the in-app browser. `BrowserActivity` routes the Android System WebView through that proxy with `ProxyController` and refuses to load when the override is unavailable. `BrowserTrust` accepts an interception certificate only when `CertificateAuthority.issuedFor` confirms it was signed by this device's CA key for exactly the requested host; origin TLS is still verified by the proxy. `core.rules.MatchReplaceRules` (32 rules, 1 MiB bodies) runs after Intercept on in-scope proxied exchanges and never changes the route or verified TLS identity. `core.sitemap.SiteMap` (4,000 nodes, depth 12) and `core.codec.ContentDecoder` (4 MiB, three layers) are passive, bounded views. Details and limits: `BROWSER.md`; verification status: `PRODUCTION_READINESS.md`.

## UI navigation (after 0.3 Preview)

`MainActivity` hosts Overview, Target, Proxy, Repeater, Tools and Settings as pages built in Java. `SprigNavigation` creates a `BottomNavigationView` below 600 dp of width and a `NavigationRailView` from 600 dp; `SprigNavigation.attach` wraps the content of the other tool activities in the same rail. The rail takes the start, top and bottom system insets and passes the rest to the content. Destinations that belong to another activity are opened with `FLAG_ACTIVITY_REORDER_TO_FRONT`, so running Intruder and Scanner work is not finished by navigation. `SiteMapPanel` holds the site map, which is shown on the Target page and in `SiteMapActivity`; it rebuilds the tree on its own single worker queue. `ToolCatalog` holds the tool descriptions used by the Tools page and the help buttons. Details: [UI_NAVIGATION.md](UI_NAVIGATION.md).
