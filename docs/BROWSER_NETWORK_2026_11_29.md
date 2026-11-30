# Browser proxy and physical-network investigation

Date: 2026-11-29, Europe/Kyiv. Java/Groovy only; package/version remain `com.ccs.sprig`, `0.1.2 Preview`, code 3. These are local development changes, separate from the published 0.1.2 artifacts.

## Observed causes

1. Brave reproduced `ERR_PROXY_CONNECTION_FAILED` on an explicitly started private-LAN HTTP fixture. Android's legacy `http_proxy` setting was null, but its newer global proxy host/port were `127.0.0.1:8080`. Wi-Fi reported no proxy. Sprig uses an ephemeral internal proxy for transparent TUN forwarding and does not configure a system HTTP proxy. The stale global override therefore directed the browser to the wrong listener. After backing up those settings outside the repository, removing the override immediately restored the fixture page.
2. The saved VPN allowlist contained only `com.ccs.sprig.fixture`. Brave was added without clearing application data; a restarted real VPN included both UIDs. The browser then received the expected 37-byte HTTP body, and Sprig history recorded HTTP 200. The fixture intentionally closes requests outside its exact token URL, so favicon requests and an accidental extra query parameter produced separate fixture rejections. Those are preserved in local evidence and are not claimed as successful requests.
3. HTTPS initially stopped at `NET::ERR_CERT_AUTHORITY_INVALID`. The user explicitly authorized installing the public CA exported from this existing Sprig installation and manually unlocked Android's credential installer. No private key was exported, no browser certificate warning was bypassed, and no TLS validation was disabled.
4. After CA installation, a real IPv6 routing defect became visible: the Wi-Fi network had IPv4 Internet routing and only a link-local IPv6 address, while Sprig unconditionally advertised an IPv6 VPN address/default route. Brave selected an AAAA destination; the protected upstream IPv6 connection failed with `ENETUNREACH`. The same HTTPS page loaded with VPN stopped. This differs from the original manual-proxy error.

## Code changes

Settings reads Android's effective `ConnectivityManager.getDefaultProxy()`, distinguishes none/direct/loopback/PAC/unavailable, and explains the manual-proxy conflict in English and Ukrainian. The read-only card opens network settings and refreshes on return. PAC scripts are not evaluated, and their URLs, credentials and exclusion lists are not retained/displayed. The Traffic screen shows the saved VPN app selection and explains browser inclusion and capture restart.

`UnderlyingNetworkConfig` snapshots the selected physical network's link properties for DNS and family configuration. IPv6 is advertised only with a usable non-local IPv6 address and a unicast IPv6 default route. Tentative, DAD-failed and deprecated addresses do not qualify. Without that route, IPv6 DNS servers are also excluded because adding one would implicitly enable Android's VPN IPv6 family. `allowFamily` is never used to bypass capture.

The active physical default has selection priority. If it is hidden by another VPN or unavailable and several physical candidates exist, IPv6 stays conservatively disabled until the actual default becomes visible. Fingerprints include addresses, routes, DNS, API30+ NAT64 prefix and the actual IPv6 decision; changing these facts triggers the existing serialized lifecycle rebuild. Original destination IP/port and TLS identity stay pinned: there is no automatic IPv6-to-IPv4 origin rewrite.

The device-only protocol fixture receiver now uses `ContextCompat.RECEIVER_EXPORTED` explicitly because results originate from a separate fixture UID. Its per-run identifier validation remains. This fixes the precise lint finding without a suppression or production permission change.

## Final verification

The serialized command succeeded (`BUILD SUCCESSFUL in 1m 15s`):

```sh
./gradlew --console=plain --max-workers=2 :core:test :oast:test :collaborator-server:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:compileDebugAndroidTestJavaWithJavac
```

| Suite | Passing | Execution in final command |
| --- | ---: | --- |
| Android unit/UI | 67 | Executed; includes 6 proxy/UI and 7 physical-network regressions |
| Core | 214 | Unchanged, UP-TO-DATE results from the preceding development verification |
| OAST | 3 | Unchanged, UP-TO-DATE |
| Collaborator server | 6 | Unchanged, UP-TO-DATE |

All listed reports have zero failures/errors/skips. Lint has 0 errors and 12 warnings, without a baseline. Android-test Java compilation passed. New fixture construction uses numeric-address constructors to avoid Android-only `InetAddress` helpers in the host JVM. Lint caught that the public NAT64 getter requires API30; the final implementation guards API30 and its regression runs at SDK30. Neither earlier failed harness runs nor their incomplete outputs are counted as passing.

Final normal R8 APK (no device-test keep-rule property): `dist/development-2026-11-29/Sprig-browser-network-fix-r8.apk`, SHA256 `5ac6f2ccebade80b584c920a7b3447b9eec5037837e639a9a94b3f98dfb23cd8`. Package/version/min/target are `com.ccs.sprig` / `0.1.2 Preview` / code3 / API26 / API36. Signature matches the existing developer certificate; APK signature and 16-KiB ZIP alignment verification passed. Both QPACK tables, QUIC/Agent15 version resources and matching third-party notices are packaged. Native library count is zero. Installation used an in-place update, preserving preferences, CA and application data.

On Pixel7a/API37, the final VPN network had only `10.89.0.2/32`, IPv4 DNS/default routing, and Android's implicit `::/0 unreachable` family block. There was no IPv6 VPN address or IPv6 DNS advertisement. Brave was inside the actual VPN UID allowlist. After a fresh browser process, the HTTPS example page rendered without a certificate warning. Sprig's real history also showed successful captured HTTP/2/TLS responses (200/204) for Brave's normal startup traffic; no Scanner/Intruder was used. The particular example.com history row was not individually filtered before the user closed Sprig, so that exact page is not claimed as an independently byte-checked origin response. The earlier private-LAN HTTP 200/body check used the diagnostic-only R8 build before the family change, and is recorded separately in the JSON report.

At 00:47:34 Europe/Kyiv Android recorded `USER REQUESTED / REMOVE TASK` for Sprig, after the successful browser/history observations. Subsequent inspection found VPN stopped, not an application crash. That user-changed state was retained; no automatic capture restart was issued. The owned host HTTP fixture was stopped. Local evidence: `browser-proxy-fix.json`, `https-capture-observation.json`, `brave-https-final-loaded.png` and the earlier before/after screenshots in the same dist directory. No captured request headers or bodies were exported for this follow-up report.

## Boundaries

This does not establish IPv6-only/NAT64, dual-stack physical-device or multi-OEM acceptance. Packet-level IPv6 remains implemented and separately tested; the new family decision prevents advertising an unavailable upstream path. Ambiguous private-DNS selection between multiple physical candidates is not redesigned into per-socket network binding here. Explicit permission to install this device's CA is not a change to the application's default trust policy.

Local screenshots/reports/APKs belong in `dist/development-2026-11-29/`; device-specific CA material and settings backups are not source files. Published AAB/version metadata are unchanged.
