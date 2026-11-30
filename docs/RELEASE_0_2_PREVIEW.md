# Sprig 0.2 Preview

Published packaging date: 2026-11-30 (Europe/Kyiv). Package com.ccs.sprig, versionCode 4, minSdk26, targetSdk36. Java/Groovy, normal R8 release, existing developer signing certificate.

Includes encrypted local projects, Repeater tabs and cURL/HAR import, bounded search, Scanner evidence improvements, Intruder Retry-After, IPv6 packet support with physical-network family checks, proxy diagnostics, QPACK compatibility and Netty R8 fixes.

Versioned build succeeded: :app:testDebugUnitTest :app:lintDebug :app:assembleRelease :app:bundleRelease. Android 67 tests passed; lint 0 errors / 12 warnings. Unchanged module reports: core214, benchmark12, OAST3, server6, all passing. Full preceding packaging command also built debug and server distribution and collected third-party sources. Prior device evidence is attributed to its development builds in DEVELOPMENT_2026_11_28.md and BROWSER_NETWORK_2026_11_29.md; no fresh 0.2 device test is claimed.

APK signature, 16-KiB ZIP alignment, AAB jarsigner verification and bundletool validation passed. APK/AAB DEX payloads match. QPACK tables and QUIC version resources retained. Signing certificate SHA256: f5d9e47ab065f8ab8083d920c43ba8b149b52b9bdbe28e9d0cd0163762ea8878.

APK SHA256: 1d9606b77247e9474d36d2b4db699e2ad6beae6844b9f9f9e2b4eb26c6203806.

AAB SHA256: 5ef6113617e73ceefeb59b729183364a355620a675abdfa6689d5e6abec7b70d.

Source archive includes exact LGPL sources and rebuild instructions, excludes local signing keys, credentials, captures, SDK paths, caches and build outputs. Full OEM/API matrix, physical IPv6-only/NAT64 and long device soak remain open. No Play Console submission is implied.
