# Real VPN protocol fixture

This harness is test-only Java code. It validates a separate Android UID through the actual `VpnService` TUN, rather than sending direct loopback traffic from Sprig itself. It does not contact a public target or disable origin certificate-chain/hostname verification.

## Build

Builds must finish before starting the long-running fixture Gradle task:

```sh
./gradlew :benchmark:test :fixture-app:assembleDebug :app:assembleDebug -PvpnProtocolTests :app:assembleDebugAndroidTest
```

For the opt-in R8 test build use the repository's `-PdeviceReleaseTests` configuration and corresponding release/test tasks. Test trust injection requires the test-only reflection keep rules. The ordinary production manifest and trust configuration are unchanged.

Install the app, the matching test APK and the separate fixture APK. On the device grant Sprig's normal disclosure and Android VPN consent once, then stop capture. Do not revoke or replace another active VPN as part of an automated run. A debug/test build cannot replace an existing release-signed installation without compatible signing; do not uninstall user data automatically.

## Start a private origin

Select the Mac's assigned private LAN IPv4 and a fresh temporary token. TCP and UDP 8443 must be reachable by the test device:

```sh
./gradlew :benchmark:serveProtocols -PprotocolArgs='--bind PRIVATE_LAN_IPV4 --port 8443 --seconds 900 --token sprigProtocol2026 --ready-file /private/tmp/sprig-protocol-ready.json'
```

The CLI rejects public/unassigned bind addresses and unexpected options. It serves TLS HTTP/1.1, ALPN HTTP/2, QUIC HTTP/3 and WSS with a locally generated test CA for `sprig.fixture.test`. Only `/sprig-protocol?token=…` is accepted. HTTP POST echoes the exact binary body; WSS echoes frames and completes Close. Keys are generated under a private temporary directory and removed on normal/shutdown-hook cleanup; the ready file contains only the public CA certificate. No proxy to another host is implemented. The server expires after the specified 1–1800 seconds.

## Run the actual TUN test

Use the `originCaDerBase64` value from the ready file as `PUBLIC_ORIGIN_CA_BASE64`:

```sh
adb shell am instrument -w -r \
  -e ip PRIVATE_LAN_IPV4 \
  -e token sprigProtocol2026 \
  -e originCa PUBLIC_ORIGIN_CA_BASE64 \
  com.ccs.sprig.test/com.ccs.sprig.validation.VpnProtocolInstrumentation
```

Build the alternate runner explicitly with `-PvpnProtocolTests` (and `-PdeviceReleaseTests` for the optimized release variant); AGP uses the single runner selected in Gradle.

The instrumentation backs up the app's capture selection/scope/MITM/HTTP3/QUIC preferences, selects only `com.ccs.sprig.fixture`, and supplies the local origin CA through the existing package-private proxy fixture constructor in test code. The fixture app receives only the public MITM CA. Its TLS sockets enforce `HTTPS` hostname verification for `sprig.fixture.test`; its QUIC client retains certificate and hostname validation. The fixture client waits at most five seconds for its own UID’s VPN NetworkCapabilities before sending traffic, accounting for asynchronous route publication after service establishment. It records that readiness wait separately from protocol durations. Its sockets are deliberately unprotected so the selected UID enters the actual VPN. Sprig's origin sockets use the proper service `protect` path.

The client independently verifies status and 16 KiB binary bodies for HTTPS/H2/H3, WSS binary echo and Close. The instrumentation independently validates captured HTTP bytes/protocols and captured WSS payloads, then stops VPN, restores preferences and the normal proxy, and deletes temporary test CA files. It never clears existing history or installs a system CA. Standard VPN permission must already have been granted; no permission bypass is implemented.

Optional `-e rounds 1` through `-e rounds 10` repeats the four protocol cases under one VPN with exact-byte verification. Both processes report before/after heap, RSS/PSS, threads, FDs and CPU snapshots; these bounded batches are not steady-state mixed-load, UI-jank or unplugged battery measurements. The report also records the installed target APK SHA-256, version and test-only trust injection. An opt-in R8 test build must be attributed as a release-variant test fixture, not the unchanged published production APK.

The bounded client completion wait is 100 seconds, capture wait 10 seconds and absolute watchdog 150 seconds. A report is written to target app `files/vpn-protocol-result.json`; the separate client writes `files/protocol-result.json`. Reports must be attributed to the actual build/signature/API/device, with failed checks retained. Do not publish raw reports containing local addresses/tokens without review.

If the process was killed before settings restoration, run the same instrumentation with `-e cleanup true`. Recovery requires the unchanged fixture-only scope/selection and refuses to overwrite settings changed outside the fixture. A crash can leave test CA files in no-backup storage; those contain only generated test keys, never the user's Sprig CA.

## Verification levels

`ProtocolFixtureTest` exercises the host's real TLS/H2/H3/WSS and wrong-token rejection on loopback. It is not an Android VPN test. An instrumentation result with all four captured protocols and exact-byte checks is device evidence only for that installed build and device. Other APIs/OEMs, third-party browsers, system CA installation, network handover and sustained performance/battery testing remain separate acceptance work.

## Physical verification on 2026-11-28

The final working-tree release-variant R8 APK passed five rounds: 20/20 HTTPS/H2/H3/WSS client checks, all captured protocol/status records, exact 16 KiB HTTP request/response bytes and WSS binary echo. Pixel 7a, API37, `debuggable=false`; test-only CA injection was explicit. Target APK hash `9dbcf0f509d6930ba5cb215ff4cfa4703608eeadc153c46de8e72e210cbc74c4`, test APK hash `7a8745361b9b68484ee3096ff563741b2ec15947848585a859c7cbb503b27888`. Installed package/version remained `com.ccs.sprig`, `0.1.2 Preview`, code3; these are development artifacts, not newly published 0.1.2 release assets.

Reported total elapsed time: 6910ms, VPN bytes up/down: 388011/427542. The target’s before/after snapshots were heap 2,858,816/35,439,696 bytes, PSS 12,491/76,799KiB, RSS 77,111,296/184,913,920 bytes, threads17/50 and FDs100/162. “After” is sampled with VPN active; it is not post-cleanup retention or a leak measurement. HTTP/1 client requests used HTTP/2 upstream, while H2/H3 preserved their upstream protocols and WSS used HTTP/1 Upgrade. No proxy-wide TLS/hostname validation was disabled.

Initial failures are preserved separately: a Netty R8 reflection crash, followed by a 17/20 run that exposed closed H3 gateway slots falling through to direct UDP on overload. Production fixes are described in `THIRD_PARTY.md` and `HTTP3.md`. A fixture-only route-readiness race and an expired local origin were also handled; they are not successful protocol acceptance runs. Final cleanup confirmed the saved settings restored, VPN stopped and no Sprig service active; the owned private origin was terminated. This evidence does not establish comprehensive lifecycle, mixed load, browser interoperability or battery behavior.
