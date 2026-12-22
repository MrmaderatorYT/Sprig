# Sprig 0.3 Preview

Packaging date: 2026-12-22 (Europe/Kyiv). Package com.ccs.sprig, versionCode 5, versionName "0.3 Preview", minSdk 26, targetSdk 36. Java/Groovy, normal R8 release.

Includes the testing tools described in [TOOLS.md](TOOLS.md) and the fixes from the 21 December 2026 device session ([PRODUCTION_READINESS.md](PRODUCTION_READINESS.md#device-session-21-december-2026)). The tools are: JWT editor, request smuggling, DOM monitor, Param Miner, Sequencer, Comparer, session rules and macros, content discovery, CSRF/clickjacking PoC, custom checks, OAST checks through your own Collaborator, WebSocket deflate and rules, and the live project journal.

## Artifact

- `dist/release-0.3-preview/Sprig-0.3-Preview-signed.apk`: for direct installation. 5,424,505 bytes, SHA256 `2d19422f4b7c32457318afcc9c75843b2c8ce48445dd81c316709b658aafe787`. A v4 signature file, `.idsig`, is kept locally and is not a release asset.
- `dist/release-0.3-preview/Sprig-0.3-Preview-signed.aab`: the file to upload to Google Play. 7,024,889 bytes, SHA256 `193859f42dd20be7099132c2a76eed6241ba838c6ea781e33a363ce54ed1eb9a`.
- `dist/release-0.3-preview/Sprig-0.3-Preview-unsigned.aab`: the Gradle output before signing. 6,950,134 bytes, SHA256 `4e3097e8f539a0c842a275442a8089aad623bb98e04120c9ff8bec60bb8b21f1`.

The developer signed both files with the existing key (alias `sprig`), the same key as 0.2 Preview: the bundle with `jarsigner`, the APK with `apksigner`. The source ZIP is `git archive` of tag `v0.3-preview`. It holds only tracked files: no build outputs, keys or `local.properties`. This report is inside that archive, so the archive's SHA256 is given only in `SHA256SUMS.txt` on the GitHub release.

## Checks

- `:app:bundleRelease` succeeded. The bundle contains the following, as listed with `unzip`:
  - `base/dex/classes.dex` and `classes2.dex`;
  - the QPACK `statictable.txt` and `huffmancode.txt`;
  - the Kwik core and Agent15 `version.properties`.
- Manifest read with `aapt2` after proto→binary conversion: `com.ccs.sprig`, versionCode 5, "0.3 Preview", minSdk 26, targetSdk 36.
- Unsigned bundle: `jarsigner -verify` reports "jar is unsigned", as expected.
- Signed bundle:
  - `jarsigner -verify` reports "jar verified". It contains `META-INF/SPRIG.SF` and `SPRIG.RSA`.
  - Certificate: SHA256withRSA, valid until 2054-04-02. Its SHA256 is `f5d9e47ab065f8ab8083d920c43ba8b149b52b9bdbe28e9d0cd0163762ea8878`, the same as 0.2 Preview.
  - Two warnings appear, the same as for the 0.2 Preview bundle: the certificate is self-signed (PKIX path), and the signature has no timestamp. Both are expected for a Play upload key.
  - `base/dex/classes.dex` is byte-identical to the unsigned bundle.
- Signed APK (built with `:app:assembleRelease` after the version change):
  - `apksigner verify` passes with schemes v2, v3 and v4 (v4 uses the `.idsig` file).
  - Certificate SHA256 is `f5d9e47ab065f8ab8083d920c43ba8b149b52b9bdbe28e9d0cd0163762ea8878`, with an RSA 3072-bit key.
  - `zipalign -c -P 16 4` passes.
  - `aapt2` reports `com.ccs.sprig`, versionCode 5, "0.3 Preview", minSdk 26, targetSdk 36.
  - `classes.dex` is byte-identical to `base/dex/classes.dex` in the AAB.
  - The QPACK tables and the Kwik `version.properties` files are packaged.
- Tests after the version change, `./gradlew :core:test :oast:test :collaborator-server:test :app:testDebugUnitTest`:
  - core 312, oast 3, collaborator-server 6, app 87;
  - 0 failures, 0 errors, 0 skipped.
- Lint ran before the version change: 0 errors, 25 warnings.

## Not done

- **`bundletool validate`.** The only bundletool on this machine (a Gradle cache copy of 1.15.2) is a corrupt jar.
- **Not built:** the Collaborator server ZIP.
- **Not installed:** the signed release APK was not installed on a device. The device session used the debug build of the same source, before the version change.
- **Not updated:** the Play Data Safety answers for browser cookies and site data (ROADMAP, no-root section).
- **No Play Console upload or submission is implied.**
