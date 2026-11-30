# Sprig — development verification, 2026-11-28–29

This work applies to the unreleased working tree after 0.1.2 Preview, not the existing GitHub/Play binary. Package, min/target SDK and release version/code were deliberately not changed. No new Kotlin, Compose, NDK, production dependency or telemetry endpoint was added. Original release artifacts remain unchanged.

Subsequent ordinary-browser investigation, system CA setup and VPN family correction are recorded separately in [BROWSER_NETWORK_2026_11_29.md](BROWSER_NETWORK_2026_11_29.md). The counts and remaining gates below describe the earlier verification phase, not a substitute for that follow-up evidence.

## Implemented scope

- Local projects: explicit save/open/overwrite/rename/archive/delete, AES-GCM with Android Keystore, authenticated version-1 format, atomic replacement, 20-project/4-MiB-snapshot/32-MiB-disk limits, corrupt-file isolation and no backup. Opening restores HTTP history and current Repeater drafts, never jobs. Empty-project restore clears previous credentials; leaving during an atomic project operation is blocked with feedback. See PROJECTS.md.
- Repeater: eight named/bookmarked tabs, eight bounded request revisions, per-tab response ownership, literal response search, offline bounded cURL/HAR import, explicit redacted clipboard preview. HTTP-history search covers captured headers/bodies on a bounded worker and uses DiffUtil/coalescing. See WORKFLOWS.md.
- Scanner: repeated probes/control/baseline checks, incomplete/truncated-evidence rejection, independent manual review, stable fingerprints, deduplication within a run and CWE/remediation in reports. Positive/negative corpus and UI triage regression tests. See SCANNER.md.
- Intruder: opt-in global Retry-After cooldown for 429/503, maximum 60 seconds, cancellation-aware. Completed requests are not replayed because of cooldown; automatic transport retries are limited to GET/HEAD/OPTIONS. See INTRUDER.md.
- IPv6 TCP/UDP packet codec, full-address flow isolation, protected numeric routing, DNS selection from both address families, IPv6 HTTP/3 destination pinning, bounded extension handling and explicit unsupported packets. UDP payload limit is 1,452 bytes for the configured 1,500-byte TUN MTU. See IPV6.md.
- Conservative forced HTTP/1.1 pooling with cancellation-owned leases and exact route/TLS/request isolation. Fresh TCP bind/connect collisions alone can use up to three protected sockets before any HTTP bytes; no TLS/write/response/stale-pool retries. See HTTP1_POOL.md.
- Network changes reconcile through the bounded lifecycle queue. Offline retains TUN/Stop control; reconnect cannot resurrect a stopped/revoked service. Explicit local diagnostics records up to 31 samples/60 seconds and uses SAF export. HAR Base64 export streams bounded blocks rather than whole-body Base64 strings. See DIAGNOSTICS.md.

## Automated verification

The integration commands used the JDK17 Gradle Wrapper, at most two workers, with no simultaneous Gradle builds. Core, benchmark and Android unit/UI suites were rerun when their sources changed. OAST/server suites passed earlier in this same work and were subsequently UP-TO-DATE; those are not claimed as fresh repeated executions.

The final full-source reports contain core 214, benchmark 12, app 54, OAST 3 and collaborator-server 6 tests: **289 passing, zero failures/errors/skips**. The final core/benchmark/app/lint Gradle batch completed successfully in 59 seconds; unchanged OAST/server evidence is attributed above. Twelve focused H3 regressions also passed, including sequential sessions above the two-flow limit, explicit overload rejection without origin forwarding, stale idle callbacks and continued traffic on a second active TUN flow. Android lint: **0 errors/fatal, 12 warnings**, no new baseline or blanket suppression. Remaining categories include dependency availability, platform attributes, explicit plaintext support, third-party trust-manager classes and the bounded project-list adapter. Origin TLS chain/hostname checks remain enabled.

Debug, optimized release-variant and its test APK build successfully. Device instrumentation is explicitly selected with `-PdeviceReleaseTests -PvpnProtocolTests`; test-only keep rules retain its fixture API, and fixture origin trust is injected only by the separately installed test APK. This is not acceptance of an unchanged published production APK. Normal release rules contain only narrowly scoped Netty reflection-name fixes, without disabling leak detection.

## Failures found and corrected

- UI test dialog-handler timing was corrected without removing assertions. A lint enum-equality diagnostic was fixed in the implementation; UI formatting was localized.
- The first IPv6 HTTP/3 regression failed because an overly conservative 1,232-byte datagram cap dropped normal QUIC packets. The limit now follows the actual TUN MTU (1,452 bytes), and the real IPv6 loopback MITM regression passed.
- Real Android 10 raised `NoSuchMethodError` for QPACK's Java9 `Stream.dropWhile`. The vendored resource loader now uses a bounded, closed Java8 reader loop. RFC7541 vectors and the full octet alphabet remain correct; provenance and APK notices were updated.
- Real R8 execution exposed Netty reflective leak-detector exclusions whose method names had been changed. Exact referenced member names are retained; no broad Netty keep or leak-detector disable was added.
- Repeated real HTTP/3 VPN sessions exposed a retained-flow capacity/passthrough defect. Peer-close reclamation now uses generation/ownership guards; overloaded Initials receive an explicit ICMP refusal rather than direct UDP fallback, and bounded retired-tuple tracking rejects late packets. An accepted new connection is not closed by an old idle callback. The underlying public Kwik close API retains its documented draining bound; no unsupported reflective shutdown was added.

## Android 10 emulator evidence

A read-only Control_API29 ARM64 emulator was started without saving changes to its AVD. An initial transient System UI ANR during cold boot was allowed to recover; it is not attributed to Sprig. Before the QPACK fix, the native runtime report failed only H3. After the fix, **all five native/UI checks passed**: activity recreation, HTTP1, TLS/H2, QUIC/H3 with wrong-hostname rejection, and WS echo. These are native loopback paths, not VPN paths.

Exact installed debug APK SHA256: `290fbee54d27fbd751e6a3811940efe38dad0f68713ca06f3ce474eb2f3262ff`. Later empty-project/Back-guard patches are covered separately by regression tests and were not in that installed debug APK.

GUI checks used a synthetic empty QA project: real Android Keystore encryption, force-stop/reopen/decryption, rename, archive, unarchive and delete. The QA envelope was SPE v1, 117 bytes, with no plaintext project name. Only the QA file was deleted; project storage was empty afterward. Diagnostics Start/Finish and actual SAF export passed: schema1, 17,911ms, 9 samples, stoppedEarly=true, 50,331,648-byte heap limit. These idle, plugged-in emulator counters do not establish battery efficiency or performance under capture load. QA export and the temporary emulator were cleaned up.

Local evidence under ignored `dist/development-2026-11-28/`: `api29-runtime-before-qpack-fix.json`, `api29-runtime-fixed.json`, the exact tested debug APK, `api29-project-diagnostics-acceptance.json` and `api29-diagnostics-ui-export.json`.

## Pixel 7a/API37 — real VPN acceptance

The final optimized release-variant test fixture passed **20/20 HTTPS/H2/H3/WSS checks in five rounds** through a separate selected fixture UID and the real Android VpnService TUN. Captured protocols/statuses and 16 KiB binary request/response bytes were checked independently, including WSS binary echo. H1 frontend negotiated H2 upstream, H2 used H2, H3 used H3 and WSS used HTTP1. This does not assert every browser/client interoperability case or Android IPv6 VPN acceptance.

The final run finished at 23:59:25 on 2026-11-28 (Europe/Kyiv); explicit cleanup finished at 00:00:05 on 2026-11-29. It took 6,910ms and observed 388,011 VPN upload / 427,542 download bytes. `debuggable=false`, `testOnlyTrustInjection=true`. Target APK SHA256: `9dbcf0f509d6930ba5cb215ff4cfa4703608eeadc153c46de8e72e210cbc74c4`; test APK SHA256: `7a8745361b9b68484ee3096ff563741b2ec15947848585a859c7cbb503b27888`. Both use the existing developer certificate; signature and ZIP alignment were verified. They are local development artifacts, not a new published release or a production AAB.

The runner's public API keep rules and explicit fixture CA apply only with the opt-in device-test properties. Normal product TLS remains system-trusted/hostname-verified. Instrumentation selection is a Gradle property because AGP replaces the single test-runner manifest entry. Its receiver uses framework APIs so R8 does not require otherwise-inlined AndroidX helper classes. The separate fixture waits at most five seconds for its own UID's VPN capability publication before sending; no permission bypass or relaxed content assertions were introduced.

Failed R8 runs (Netty reflection failure, 17/20 before H3 slot reclamation, fixture readiness/expired-origin errors) remain local evidence and are not counted as successful device acceptance. Capture preferences and the normal proxy were restored, temporary test CA files cleaned, VPN stopped, and only the owned host origin was terminated. Reports: `pixel37-r8-vpn-protocols-final.json` and `pixel37-r8-vpn-protocols-cleanup.json` under ignored `dist/development-2026-11-28/`.

## Host mixed load and allocations

The isolated five-minute mixed run passed: **9,438 main HTTP responses, zero errors**, 2,920 Intruder requests, 3,562 WS echoes and 1,909 Scanner requests. Cleanup terminated the fixture and returned shared reservations to zero, with no rejected reservations. Peak reserved memory: 1,938,753 of 33,554,432 bytes. Observed host heap: 18,044,288–93,450,240 bytes; measurement FDs: 31–39. Post-cleanup: 7 threads/29 FDs. Runtime JAR hashes remained unchanged.

Earlier failures remain preserved: an untraced socket EINVAL whose exact cause is unresolved; a traced native pre-request TCP bind collision; and a subsequent harness failure after live classpath JARs were replaced. The successful run used immutable copied JARs and the freshly compiled connection-fix/diagnostic overlay. This is host correctness/cleanup evidence under concurrent development load, not a device speed comparison. See BENCHMARKS.md and `host-mixed-300s-connect-fixed-isolated.json`.

The standalone host search benchmark reduced ASCII-body search allocations from 131,152 bytes to zero per search with a reused query object. Its Unicode fallback retained the old semantics/allocations and was slower in that run. No Android-wide speedup is asserted; see TEXT_SEARCH.md.

## Remaining acceptance and release gates

Full physical multi-OEM/API26/29/33/36 matrix, Android IPv6-only/NAT64, Wi-Fi/mobile/captive-portal acceptance, long mixed Android VPN soak, system CA installation/browser interoperability, real TalkBack/large-font matrix and unplugged energy measurements remain open. This task does not prove maximum optimization, absence of every leak, or Burp Professional parity.

Projects do not persist Scanner/Intruder results, Repeater revisions or response views. Transport bodies remain buffered and bounded; general disk spooling, SSE, broad HTTP2/3 connection reuse/resumption and browser-driven/authenticated Scanner workflows remain roadmap work. Published privacy policy/distribution metadata and a new version/code must be prepared before publishing a binary with these development features. No new release, Play Console declaration or review submission was published by this work. Code changes remain in the local working tree for review.

## Artifact packaging check

The final installed R8 target signature matches the existing developer certificate SHA256 `f5d9e47ab065f8ab8083d920c43ba8b149b52b9bdbe28e9d0cd0163762ea8878`; APK signature verification and 16-KiB page ZIP alignment checks passed. Package/version/min/target remain com.ccs.sprig / 0.1.2 Preview / code3 / API26 / API36. Packaged QPACK static/Huffman tables and QUIC/Agent15 version resources remain, native .so count is zero, and packaged notices match docs/THIRD_PARTY.md. Original published 0.1.2 AAB SHA256 remains `85126c3e5f0a5922fd81965e78786e62ab50928a0213fdaea5ad2021991c23ef`. The separately installed test runner was removed after verification; the application and its data were retained.

## Subsequent device state

After the verified cleanup, a read-only inspection observed a new Sprig VPN network created at 00:02:11 on 2026-11-29 (Europe/Kyiv), with a new service startId1. No test worker issued another capture start after cleanup. Its cause is not established; it was left unchanged to avoid interrupting a later session. The successful cleanup report describes its recorded instant, not a guarantee that the user/device never starts another session afterward. No new explicit start/stop or permission change was made during that observation.
