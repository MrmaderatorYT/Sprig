# Production readiness checklist

Date: 16 December 2026. Base: commit `401652a` (0.2 Preview, versionCode 4) plus uncommitted work described here. Nothing in this document is a release; the version was not changed.

A box is ticked only where there is evidence in this repository. “Owner” items cannot be done from the source tree.

## Done in this change set (with evidence)

- [x] Decoded body view for gzip/deflate/brotli in history, search, Scanner and Intruder grep — `ContentDecoderTest` (8).
- [x] Match and replace rules with proxy integration — `MatchReplaceRulesTest` (10), `MatchReplaceProxyTest` (6: consistent framing, Host rewrite does not change the connected origin, out-of-scope and replay untouched, embedder header removal, refused service host, no shutdown noise in history).
- [x] Passive site map — `SiteMapTest` (5).
- [x] In-app inspection browser with pinned own-CA trust and no direct fallback — `CertificateAuthorityTrustTest` (4), `ProductionWorkflowTest` (5). See [BROWSER.md](BROWSER.md).
- [x] Shared loopback proxy ownership between VPN capture and browser — `ProductionWorkflowTest.sharedProxyStopsOnlyWhenItsLastOwnerLeaves`.
- [x] CI workflow definition `.github/workflows/ci.yml` and `dependencyInventory` Gradle task (task run locally: 82 app release components, 2 server components).
- [x] Third-party notices for `org.brotli:dec` and `androidx.webkit` in `docs/THIRD_PARTY.md`, `third-party/` and APK assets.

### Checks actually run (16 December 2026, macOS, JDK 17)

| Check | Result |
| --- | --- |
| `:core:test` | 253 tests, 0 failures, 0 errors, 0 skipped (re-run after the raw/parallel Repeater change; 6 new tests in `RawReplayTest`) |
| `:oast:test` | 3 / 0 / 0 / 0 |
| `:collaborator-server:test` | 6 / 0 / 0 / 0 |
| `:app:testDebugUnitTest` (Robolectric) | 72 / 0 / 0 / 0 |
| `:app:assembleDebug :app:lintDebug` | success; lint 0 errors, 25 warnings, no baseline (new code contributes `RequiresFeature`, `NotifyDataSetChanged`, `PluralsCandidate`, `SetTextI18n`, `ObsoleteSdkInt` warnings) |
| `:app:assembleRelease` (R8, unsigned) | success; `app-release-unsigned.apk` 5,037,976 bytes (not signed, not aligned-verified, not a release artifact) |

Emulator session (AVD API 33 userdebug, Android System WebView 109.0.5414.123, debug build, VPN capture off):

- `https://example.com/` loaded in the browser through the loopback proxy with HTTPS inspection; the exchanges (`/` and one script) appeared in Site map.
- `https://expired.badssl.com/` was refused by the proxy's origin validation and rendered as a Sprig error page (“Unacceptable certificate”), not as the site.

Physical device session (Pixel 7a, Android 17 / API 37 user build, Android System WebView 159.0.8154.58, debug-signed build installed fresh — Sprig was not installed on the device beforehand, VPN capture off, UI driven over adb):

- Browser started, the proxy override was applied, `https://example.com/` and `https://www.wikipedia.org/` (HTTP/2) loaded with inspection; exchanges appeared in HTTP history and Site map.
- Rotation to landscape and back kept the loaded page (no reload, same activity).
- `expired.badssl.com`, `wrong.host.badssl.com`, `self-signed.badssl.com` and `untrusted-root.badssl.com` were each refused by the proxy's origin validation and shown as a Sprig error page.
- Match/replace: an “add request header” rule created in the UI reached the origin (seen on `httpbin.org/headers` and in the captured request); the hit counter advanced; the rule was then deleted.
- History detail showed a gzip response decoded with the “decoded from gzip” note; body search matched decoded text.
- Site map listed the visited origins; expand/collapse worked.

Defects found in that session and fixed (each re-checked on the device after the fix):

- WebView sent `X-Requested-With: com.ccs.sprig` to every site. `WebSettingsCompat.setRequestedWithHeaderOriginAllowList` had no effect on WebView 159 and is a restricted API, so the proxy now removes a header with exactly the app's package as its value (`ProxyServer.setEmbedderPackage`).
- WebView contacted `content-autofill.googleapis.com` on its own when a page had form fields. Explicit-proxy CONNECTs to that host are now refused before any DNS lookup or upstream connection (`ProxyServer.setRefusedConnectHosts`).
- Closing the browser stopped the proxy and recorded its idle connections as `ERROR … Socket closed` history entries. Connections torn down by the proxy's own stop are no longer recorded.
- Site map rows showed a subtree request count next to the node's own status counts; rows now show subtree status counts.
- The address field took initial focus, so the first tap did not select the old URL.

Observed, not changed: switching the history detail to a response of about 256 KiB of text takes a few seconds on the Pixel 7a (the existing 256 KiB display limit; the decoded view is capped at the 512 KiB capture size). WebView advertises `zstd`; a zstd-encoded body is shown as not decodable.

Repeater raw mode, Keep edited Host and parallel groups (see [RAW_REPEATER.md](RAW_REPEATER.md)) — emulator session, API 33, debug build, against a local plain-HTTP fixture on the development machine only:

- Raw mode, HTTP/1.1: a request with both `Content-Length: 6` and `Transfer-Encoding: chunked` and a trailing `SMUGGLED` body arrived at the fixture byte-for-byte (88 bytes, CRLF line endings); the response and “88 B sent” were shown.
- Parallel group of 6 over HTTP/1.1 in raw mode: the fixture accepted six connections over about 36 ms and logged all six complete requests within 1 ms of each other; the Repeater showed `200 × 6` and per-request rows.
- Keep edited Host off: `Host: edited.test` was replaced by the URL authority. On: the fixture received `Host: edited.test` while the connection still went to the URL's address.
- No `AndroidRuntime` crash entries in logcat.

Not verified on any device: raw HTTP/2 and the HTTP/2 single-write group (JVM fixtures only, cleartext prior-knowledge HTTP/2; no TLS origin and no check that the final frames share one TCP segment on a real network), any real race-condition or request-smuggling target, the physical Pixel 7a (it was no longer attached).

Not covered on any device or emulator: API 26–28 certificate extraction path, release (R8) build of the browser, process death, sessions longer than a few minutes, WebSocket pages, simultaneous VPN capture and browser (needs the VPN consent dialog), body and regex match/replace rules, Site map actions (Repeater, Scanner, scope), other vendors, low-RAM devices.

## Testing tools change set (21 December 2026)

Released in 0.3 Preview (versionCode 5, [release report](RELEASE_0_3_PREVIEW.md)). Contents, limits and the test list: [TOOLS.md](TOOLS.md).

Included:

- JWT editor, request smuggling, DOM monitor and Param Miner.
- Scanner: 14 new check ids, an intrusive opt-in, OAST through the user's own Collaborator, declarative custom checks, new insertion points, and XML/HTML reports.
- Sequencer, Comparer, session handling rules and macros, content discovery, and CSRF/clickjacking PoC.
- WebSocket permessage-deflate, rules and an interception filter.
- Project live journal.

No dependency was added. Code is Java only.

### Checks actually run (21 December 2026, macOS, JDK 17)

| Check | Result |
| --- | --- |
| `:core:test` | 308 tests, 0 failures, 0 errors, 0 skipped. `WebSocketDeflateProxyTest` was extended afterwards with a fragmented compressed message and re-run alone: 1/0/0. |
| `:oast:test`, `:collaborator-server:test` | 3 and 6, 0 failures. Both were UP-TO-DATE: the modules did not change, and Gradle reused their last results. |
| `:app:testDebugUnitTest` (Robolectric) | 87 / 0 / 0 / 0. After the plural-string change, `NewToolScreensTest` (4) and `ToolDraftParsingTest` (5) were re-run alone. |
| `:app:lintDebug` | 0 errors, 25 warnings, no baseline. The same warning count as before this change set. The five warnings that new strings raised were fixed: plurals, plus one narrow `tools:ignore` for the name "FIPS 140-2". The 3 `TrustAllX509TrustManager` warnings are inside the bcpkix and vendored quic JARs, not in Sprig code. |
| `:app:assembleDebug`, `:app:assembleRelease` (R8, unsigned) | Both succeeded on the final tree: `app-debug.apk` 14,946,158 bytes; `app-release-unsigned.apk` 5,342,856 bytes, not signed and not a release artifact. One earlier attempt at `minifyReleaseWithR8` failed with "Compilation failed to complete" when the disk filled (ENOSPC); with free space the same tree built. Release APK: `com.ccs.sprig`, versionCode 4, "0.2 Preview", minSdk 26, targetSdk 36. It contains the QPACK `statictable.txt`/`huffmancode.txt` and the Kwik/Agent15 `version.properties`. |

Defects found by the new tests and fixed:

- Content discovery treated a real 19-byte file as a soft 404. The length tolerance was 24 bytes; matching now also needs the same media type, and the tolerance is 2 % with a minimum of 8 bytes.
- An empty session-rules file was accepted as "no rules".

### Device session (21 December 2026)

**Setup**

- Device: Samsung SM-T720 tablet (`gts4lvwifi`), LineageOS 22 (Android 15, API 35, userdebug), landscape 2560×1600, Ukrainian UI.
- WebView: 156.0.8078.47.
- Build: Sprig debug, versionCode 4, "0.2 Preview".
- VPN capture was off. The in-app browser and the tools sent traffic only to a local fixture: a Java program on the development Mac at `127.0.0.1:18080`, reached through `adb reverse`. No public or third-party target was tested.

**Results on the first build**

| Tool | Result on the device |
| --- | --- |
| Sequencer | Confirmation showed the correct Ukrainian plural for 360 copies; exactly 300 requests were sent. A random 16-byte token: rating "good", 127 effective bits, FIPS 140-2 passed. A counter token: "very weak", 1 bit. The draft survived leaving the screen. |
| Comparer | Two responses from history. Word mode: 1 unit removed and 1 added, 99.2 % similar, with highlighted spans. Byte mode kept CRLF. |
| CSRF / clickjacking PoC | CSRF form from a captured POST, saved with the document picker (464 B, the same as on screen). Opened from another origin in the in-app browser, it submitted `to=bob&amount=10` with no cookie, as the SameSite note says. The clickjacking page framed the target in review mode. |
| Session rules | A two-step macro (GET with CSRF extraction, then POST login) passed "Test macro". In Repeater, three requests used the jar session; on the fourth the server's 302 started the macro, and the request was retried once with the new session and got 200. |
| Content discovery | 1,000-request budget. All real entries were found and 0 state-changing names were requested. Defects below. |
| Param Miner | Header mode found `x-forwarded-host` (12 requests for 158 names). Query mode found `debug` and cookie mode found `admin` (23 requests for 259 names each). |
| Custom checks | A JSON file with one passive and two active checks was imported through the document picker. All three fired in a scan. |
| Scanner | 30 categories, intrusive opt-in, 22 pages, 474 requests, 0 network errors. Found reflected XSS, path traversal, OS command output, an XPath error, a template error, GraphQL introspection, CSRF-form and DOM observations, and the custom checks. The XML report saved through the picker is well formed. Selecting OAST checks without a Collaborator session showed the explanation and sent nothing. |
| Request smuggling | Timing probe: a CL.TE indicator on the fixture's TE-preferring path (the probe waited about 10 s); no indicator on a path that rejects CL+TE. |
| DOM monitor | Reported `location.search` and `location.hash` sources, the `message` listener, and `innerHTML` sinks for the canary from the hash and from a posted web message. |
| JWT editor | Decoded a captured token and found the secret offline. Re-signed it with `role=admin`; the HS256 signature was checked independently. The server answered "role admin (signature valid)". |
| WebSocket | Proxied WebView session: permessage-deflate negotiated. The rule rewrote `secret` to `public` in a compressed browser→origin message (`rsv1=true` at the origin). A fragmented compressed welcome (3 frames) and a 200 KB message with its echo arrived intact. The interception filter held only matching server→client messages, and forwarding them kept the order. |
| Project journal | Recording into an encrypted project wrote 8 exchanges (14 kB, 1 segment, 0 dropped). The recorded page loaded back into history. Stop recording worked. |

**Defects found on the device and fixed** (details in [TOOLS.md](TOOLS.md#device-session-21-december-2026)):

- content discovery reported echoing catch-all pages as entries, and requested duplicate names;
- session rules overwrote the Scanner's test cookies, so the JWT and deserialization checks tested nothing;
- the template arithmetic check could not fire on strict engines;
- Repeater did not show cookies replaced by session rules;
- the tools' history picker could not reach captures older than the newest 200;
- the session log read stored rules on the main thread;
- the clickjacking PoC did not say when the response had no framing protection.

**Re-checked on the device after the fixes** (new debug build, 14,948,322 bytes, installed over the old one):

- Content discovery on the same fixture: 8 hits, no echo false positives, no duplicate request in the fixture log.
- Template arithmetic on `/greet`: found, Medium/Tentative, 4 requests.
- Cookie scan of a captured `/jwt/me` with the session rule active:
  - the tampered tokens reached the server;
  - "JWT accepted with an invalid signature" (High/Firm) and the guessable-secret finding appeared.
- On `/scan`: "Server deserializes a client-supplied Java object" (Medium/Firm).
- Repeater showed "правила сесії замінили cookies: auth".
- The picker filter found `/app/robots.txt` among 1,000 captures.
- The session log and cookie jar opened.

**Checks after the fixes** (macOS, JDK 17)

- `:core:test`: 312 tests, 0 failures, 0 errors, 0 skipped.
- `:app:testDebugUnitTest`: 87 / 0 / 0 / 0.
- `:app:lintDebug`: 0 errors, 25 warnings, the same as before.
- `:app:assembleDebug`: succeeded.
- `:app:assembleRelease` (R8, unsigned): succeeded.
  - `app-release-unsigned.apk` is 5,347,160 bytes. It is not signed and is not a release artifact.
  - Package `com.ccs.sprig`, versionCode 4, minSdk 26, targetSdk 36.
  - The QPACK tables and the Kwik/Agent15 `version.properties` are still packaged.

**Not run:**

- No OAST check against a deployed Collaborator.
- No permessage-deflate with a browser other than WebView 156.
- No journal under real process death.
- No device run of Intruder, Repeater parallel groups or the HTML report in this change set.
- No phone-sized screen and no rotation test of the new screens; only one tablet in landscape.
- No performance measurement.

## Still open in the repository

- [ ] CI has never executed on GitHub (the workflow is not pushed). Action versions are pinned by major tag, not by commit SHA.
- [ ] CA private key is still a plain PKCS#8 file in app-private no-backup storage. Moving it to Android Keystore changes the signing path for every leaf and can invalidate CAs users already installed; it needs a migration design and device verification before it is attempted.
- [ ] Complete SBOM with hashes and licenses (only a coordinate inventory exists).
- [ ] Instrumented (device) tests for the browser, site map and match/replace.
- [ ] Browser: tabs, downloads/uploads under explicit action, client certificates, per-site data controls.
- [ ] Network engine items from ROADMAP 0.5 (general connection pooling, WebSocket over HTTP/2/3, compression extensions) are unchanged.
- [ ] Scanner quality work from ROADMAP 0.8 is unchanged apart from the decoded body view.
- [ ] Privacy documents ([PRIVACY_AUDIT.md](PRIVACY_AUDIT.md), policy texts, Play Data Safety answers) do not yet describe the browser's local cookie/site-data storage.

## Owner-only

- [ ] Physical device matrix beyond the single Pixel 7a session above (Android 8–16, Samsung, Xiaomi; low-RAM device): VPN lifecycle, browser, rotation, Doze, network switches — [DEVICE_TESTING.md](DEVICE_TESTING.md).
- [ ] Battery, memory and throughput measurements on devices; update [BENCHMARKS.md](BENCHMARKS.md) with real numbers.
- [ ] Production signing key outside the repository, Play App Signing, upgrade test from the published open-testing build.
- [ ] Google Play: updated Data Safety form and store listing for the browser, VpnService declaration re-check, pre-launch report and Android vitals review, staged rollout.
- [ ] Deployment and operation of a Collaborator server on infrastructure you control.
- [ ] Decide on crash reporting (opt-in only) and a support/update channel.
