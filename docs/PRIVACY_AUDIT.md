# Data safety audit — 2026-11-16

Scope: user-reported Google Play warnings for versionCode2: Installed apps and Device or other IDs. Reviewed source, resolved release dependencies, merged manifest, signed0.1.1 APK/AAB and replacement0.1.2 build. This report distinguishes observed code/data flow from an unverified explanation of Google's detection.

## Baseline: what was found

Baseline signed APK SHA256: `62a93c68b6a989106f57674999d3f773396bfe20f74987aa147f12134d1cf7e2`. Its two DEX files are byte-identical to the corresponding base/dex files of the signed0.1.1 AAB. [DEX references](privacy/0.1.1-dex.json), [resolved dependency graph](privacy/0.1.1-runtime-dependencies.txt).

| Question | Observed evidence | Conclusion and limit |
| --- | --- | --- |
| Does Sprig access installed apps? | MainActivity.chooseApps invoked PackageManager.getInstalledApplications, then filtered launchable apps, on a worker after the user tapped Choose apps. | Yes, local access. Not evidence of off-device collection. Broader API than necessary; replaced with launcher query. |
| Where does that list go? | Labels/package names populate a local picker. Selected package names go to private SharedPreferences selected_apps, then VpnService.Builder.addAllowedApplication. HAR/report/OAST code does not read those preferences or the catalog. | No inventory upload or insertion into outbound requests/exports found in the reviewed paths. This is source tracing, not a device packet trace. |
| Does getDeviceId identify the handset? | Actual DEX method owners are android.view.KeyEvent and android.view.MotionEvent. AndroidX uses them for keyboard selection and scrolling/haptics. | Input event device IDs, not TelephonyManager.getDeviceId, Android ID, IMEI, MAC or advertising ID. These local UI calls remain; no corresponding outbound path found. |
| Are persistent ID APIs present? | DEX scan found no candidate TelephonyManager/Build.getSerial/WifiInfo MAC/NetworkInterface hardware-address/advertising-ID/Firebase-installation getter, Settings.Secure method reference or android_id marker in the baseline. | No positive evidence of those collection APIs. Static references cannot rule out every reflection/native/dynamic behavior; this APK has no native .so files. |
| Do dependencies add telemetry? | Runtime graph consists of Bouncy Castle, Netty, Kwik/Agent15/QPACK, HKDF/SipHash, Gson, RE2J, AndroidX/Material and Java desugaring dependencies. No analytics, advertising, Firebase, attribution or crash-reporting SDK in the resolved graph. Netty's unused hardware-address machinery from its full JAR is not referenced in the release DEX. | No telemetry SDK or developer telemetry endpoint found. A vendor-prefix string scan alone would not prove this; graph/source review supports it. |
| Does the management HTTP client add device metadata? | CollaboratorClient did not override HttpURLConnection User-Agent; Android runtime defaults may include OS/model/build information. | Optional user-selected server requests could receive this metadata. Set a static User-Agent in0.1.2 and verify create/poll/revoke requests against a local server. This is not proof of a persistent handset ID or Google's exact trigger. |
| Is any implicit external-service path present? | Merged baseline manifest eagerly initialized EmojiCompatInitializer. Its default implementation discovers a system downloadable font provider and requests the emojicompat font. | An unnecessary implicit provider-loading path is confirmed. It may download through the provider; actual traffic or device IDs from that provider were not captured here. Disabled in0.1.2. |

There is no proof that Google attributed its two warnings to these exact APIs or to the font initializer. The screenshot supplies categories and versionCode, but no endpoint, payload, SDK attribution or packet evidence. A false-positive/static heuristic is plausible, not established. Changes below minimize access and implicit service use; they do not establish that Google's warning has been cleared.

## Important distinction: network inspection still transmits traffic

Sprig forwards selected apps' network traffic to original destinations. That traffic can itself contain cookies, authentication tokens, account/device identifiers or other data supplied by those apps. Repeater/Intruder/Scanner/WebSocket send user-configured requests to selected targets. Collaborator sends API credentials and random per-test tokens to the user's configured server; it has no default external endpoint. These are different from Sprig reading/uploading a device identifier or an installed-app inventory.

Settings' own package/version are displayed locally. CA serials, QUIC IDs and callback session tokens are random protocol/security identifiers, not sourced from phone hardware. Explicit exports and voluntary email feedback are separate user actions. Do not infer that all Data safety questions should be answered No from this audit.

## Implemented changes in 0.1.2 Preview / versionCode3

1. Query only ACTION_MAIN + CATEGORY_LAUNCHER activities on demand; deduplicate packages and exclude Sprig. No getInstalledApplications/getInstalledPackages. Preserve private selection and VPN routing behavior.
2. Explain local-only app selection next to Choose apps. No catalog data is added to HTTP history, exports, support intents or network requests.
3. Remove only EmojiCompatInitializer startup metadata; preserve lifecycle/profile startup components. Use platform emoji fonts, whose newest-character coverage can differ on older Android. Declare the already-resolved startup-runtime1.1.1 directly for source-manifest class verification, without upgrading runtime versions or adding a new SDK.
4. Before each user-started capture, show a rotation-safe explicit disclosure of sensitive traffic, local capture storage, forwarding, user-selected tool destinations and stop control. Declining does not prepare VPN or start capture. Agreeing proceeds to standard Android permission flow; it does not grant VPN permission itself.
5. Replace the ambiguous status text "traffic stays on this device" with "capture history stored locally". Add an in-app public privacy-policy link and EN/UK policy describing local selections, traffic forwarding, plaintext protocols, exports, CA storage and optional services/feedback.
6. Set a constant `Sprig-Collaborator/1` User-Agent on Collaborator API requests, avoiding Android's model/build-bearing default. A loopback HTTP fixture verifies all three operations, an empty body and only their explicit session/admin credentials. Forwarded traffic and user-created request templates are not rewritten.
7. Add a JDK17 audit utility, tools/ReleasePrivacyAudit.java, so release DEX references can be checked independently of JADX decompilation. --check flags broad inventory APIs, candidate persistent-ID APIs/markers or known tracking-SDK classes for review; this is a regression boundary, not an exfiltration detector.

## Verification and reproducibility

```sh
java tools/ReleasePrivacyAudit.java dist/releases/0.1.1-preview/Sprig-0.1.1-Preview.apk /private/tmp/sprig-v2-dex.json
java tools/ReleasePrivacyAudit.java dist/releases/0.1.2-preview/Sprig-0.1.2-Preview.apk /private/tmp/sprig-v3-dex.json --check
./gradlew --max-workers=2 :core:test :oast:test :collaborator-server:test :benchmark:test :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:bundleRelease
```

Five new Robolectric tests cover catalog deduplication/self exclusion, malformed entries, decline across rotation, explicit acceptance before Android VPN consent, and no EmojiCompat configuration or JDK socket attempts while navigating the main workspace. An additional OAST JVM loopback test records actual create/poll/revoke requests to verify the constant User-Agent and absence of extra request bodies; it is not an Android packet capture. The socket guard is test-only, relies on the specified JDK17 SecurityManager facility and emits its deprecation warning; it is not in Android production code. Its window starts after the test Application was created and covers main-workspace navigation, not all app/network features or Android/GMS behavior. Manifest/initialization assertions separately check that the downloadable-font initializer is absent.

JADX1.5.6 simple-mode baseline decompilation reported20 reconstruction errors; it was used for navigation, not as proof that a method is absent. Raw DEX references and actual source/data flows are the stronger evidence here. The utility scans known API/marker families, not arbitrary obfuscated behavior or every possible SDK.

Fresh automated results and artifact verification are in [RELEASE_0_1_2_PREVIEW.md](RELEASE_0_1_2_PREVIEW.md). No connected device appeared in `adb devices -l` during this audit, and no emulator is installed. Therefore no device packet capture, provider egress observation, fresh device VPN/UI acceptance or Play re-review outcome is claimed. Earlier Pixel7a reports are historical evidence of their respective builds only.

## Google Play next step

Upload the new signed code3 AAB rather than reusing code2. Use the published privacy-policy URL, and ensure the store listing/Data safety declarations reflect actual forwarding, optional services, exports and support processing. Do not mark Installed apps or persistent IDs as collected merely to silence a warning if that transmission is not actually present. If Google still flags these categories, request the endpoint, data field and SDK/call attribution, and provide this report plus the new APK/AAB hashes. The developer's actual Console form and previously linked policy were not available for verification in this audit; no form or review submission has been changed automatically.

Primary references:

- [Google Data safety scope and on-device processing](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en).
- [Android InputEvent.getDeviceId](https://developer.android.com/reference/android/view/InputEvent#getDeviceId()).
- [Android EmojiCompat downloadable fonts and initializer control](https://developer.android.com/develop/ui/views/text-and-emoji/emoji2).
- [Google user-data policy](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en).

- [AOSP RuntimeInit default HttpURLConnection User-Agent](https://android.googlesource.com/platform/frameworks/base/+/b9c98916b11932e7e55849c9c69d116002671a0e/core/java/com/android/internal/os/RuntimeInit.java).

## Addendum — 0.3 Preview browser and tool storage (22 December 2026)

Scope: the in-app inspection browser and the testing tools released in 0.3 Preview (versionCode 5), reviewed against source at commit `f714f17`. The 0.1.2 findings above are unchanged. This section describes where data is stored and what leaves the device. It is a source review and is not a device packet capture.

| Data | Where and how long | Leaves the device? | Evidence |
| --- | --- | --- | --- |
| Browser cookies, DOM storage, HTTP cache, form data | Kept in the WebView's app-private storage. They are cleared by "Clear browsing data", and automatically the first time the browser becomes ready in a new app process (the flag is static per process). Data from an earlier process stays on disk until then. | Only as ordinary requests to the sites the user opens, through the local proxy. Nothing is sent to the developer. | `BrowserActivity.java:66`, `:193`, `:443-449` |
| Browser exchanges with in-scope hosts | Kept in the same bounded in-memory history as VPN capture, plus a project journal if one is recording. | No, except through explicit export. | [BROWSER.md](BROWSER.md) |
| Backup | `allowBackup=false` and `fullBackupContent=false`. Data extraction rules exclude every domain for both cloud backup and device transfer. | No. | `AndroidManifest.xml:16-18`, `res/xml/data_extraction_rules.xml` |
| WebView's own services | Safe Browsing and metrics upload are off, in the manifest and in the settings. A connection to `content-autofill.googleapis.com` through the proxy is refused before DNS. `X-Requested-With: com.ccs.sprig` is removed from requests the proxy can read. | Other WebView-internal traffic depends on the WebView version and was not audited. | `AndroidManifest.xml:54-55`, `BrowserActivity.java:232-233`, `SprigApp.java:55-57` |
| Browser permissions | Location, file and content access, multiple windows, downloads, file choosers and site permission requests are denied. | Not applicable. | `BrowserActivity.java:221-225`, `:238`, `:547-549` |
| DOM monitor reports | An opt-in script runs at document start. At most 200 reports, held in memory. | No. The page itself can forge or suppress reports. | `BrowserActivity.java:321`, [TOOLS.md](TOOLS.md) |
| Match/replace rules, WebSocket rules and filter | Stored in the app-private `sprig` preferences until the user edits or deletes them. | No. | `MatchReplaceStore.java:17`, `WebSocketRulesStore.java:12` |
| Session rules and login macros, which can hold login requests and credentials | `session-rules.bin` in no-backup storage, encrypted with the Android Keystore project key. JSON export is explicit and warns about its contents. | Only as the requests the user configured, to the user's targets. | `SprigApp.java:121`, [TOOLS.md](TOOLS.md) |
| Session cookie jar | Memory only, at most 300 cookies. | Only into requests for in-scope hosts. | `CookieJar.java:23` |
| Custom scanner checks | `custom-checks.json` in no-backup storage, plain JSON. It holds data and never code. | No. | `CustomCheckStore.java:21` |
| Project live journal | `<project>.journal/` holds AES-GCM records encrypted with the project key, up to 256 MiB, with bodies cut at 512 KiB. Recording stops with the process. The journal is deleted with its project. | No. | [PROJECTS.md](PROJECTS.md) |
| Scanner OAST payloads | Callback addresses come from the user's own Collaborator session. There is no default endpoint. | Yes: to the scanned targets and, from them, to the user's server. | [TOOLS.md](TOOLS.md) |

DEX check: `java tools/ReleasePrivacyAudit.java app-release-unsigned.apk … --check` exited with 0 on a local R8 release build of 0.3 Preview (versionCode 5, built on 22 December 2026, unsigned APK SHA256 `adba5334…1b81`). The published signed APK has a different file hash because it carries a signature. The result is in [privacy/0.3-dex.json](privacy/0.3-dex.json), and every reference category matches 0.1.2:

- the only inventory API is `queryIntentActivities`;
- the only device-ID references are `KeyEvent` and `MotionEvent` input-event IDs;
- there are no persistent-ID candidate APIs, no `Settings.Secure` APIs, no identifier markers, no tracking-SDK classes and no native libraries.

The policy texts were updated to match: `docs/privacy/privacy.html` (EN/UK, now "Sprig 0.3 Preview", effective 22 December 2026). That file is the source copy. The live page at `mrmaderatoryt.github.io/Sprig/privacy.html` is served from the `play-demo` branch and changes only when that branch is updated. On 27 December 2026 the text was revised for 0.4 Preview (projects in Documents) and published there. The Play Console Data safety form was not changed. The facts for it are in [PLAY_DATA_SAFETY_RESPONSE.md](PLAY_DATA_SAFETY_RESPONSE.md#03-preview-browser-and-tools).

Not done in this addendum:

- No device observation of WebView egress beyond the 16 December 2026 Pixel 7a session.
- No check of the in-app capture disclosure against the browser. The disclosure covers VPN capture only; the browser has no separate disclosure screen.
- The CA private key is unchanged: a plain PKCS#8 file in no-backup storage (see [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md)).
