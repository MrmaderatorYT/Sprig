# Sprig 0.4 Preview

Packaging date: 2026-12-25 (Europe/Kyiv). Package com.ccs.sprig, versionCode 6, versionName "0.4 Preview", minSdk 26, targetSdk 36. Java/Groovy, normal R8 release.

## Changes since 0.3 Preview

- Reworked navigation for beginners: [UI_NAVIGATION.md](UI_NAVIGATION.md).
- Password-protected project folders in `Documents/Sprig/projects`: [PROJECTS.md](PROJECTS.md).
- The inspection browser loads whole pages: [BROWSER.md](BROWSER.md#page-loading-04-preview).
- Request bytes from the editors: Cyrillic is sent as UTF-8 instead of `?`, multipart keeps CRLF, raw Repeater sends the body unchanged, and the CSRF PoC reads multipart fields: [TOOLS.md](TOOLS.md#from-editor-text-to-bytes).
- HAR export names the current app version.

## Artifacts

- `Sprig-0.4-Preview-signed.apk`: for direct installation. 5,518,769 bytes, SHA256 `955650bda6674f17bd2803f6cfa4a3f45df69e8e4e5077ba23ad8a782d7eacf9`.
- `Sprig-0.4-Preview-signed.aab`: the file to upload to Google Play. 7,109,621 bytes, SHA256 `214209b7360c21e6599cf45a9bd7003fd3dc77a4b53f025e1652077b5d03d0b9`.

Both are kept in `dist/release-0.4-preview/`. The developer signed them with the existing key (alias `sprig`). The source ZIP is `git archive` of tag `v0.4-preview`; its SHA256 is only in `SHA256SUMS.txt` on the GitHub release.

## Checks

- Tests after the version change: core 330, oast 3, collaborator-server 6, app 125; 0 failures, errors or skips.
- Lint: 0 errors, 24 warnings. `assembleDebug`, `assembleRelease` and `bundleRelease` succeeded.
- APK: `apksigner verify` passes with v2, v3 and v4; `zipalign -c -P 16 4` passes; `aapt2` reports the package, version and SDK values above.
- AAB: `jarsigner -verify` reports "jar verified", with the expected self-signed and no-timestamp warnings.
- Certificate SHA256 of both files: `f5d9e47ab065f8ab8083d920c43ba8b149b52b9bdbe28e9d0cd0163762ea8878`, the same as 0.3 Preview.
- `classes.dex` and `classes2.dex` are identical in the APK, the signed AAB and the unsigned AAB. The QPACK tables and Kwik/Agent15 version resources are packaged.

## Not done

- The signed release APK was not installed or run on a device. Device checks used debug builds; see [VALIDATION.md](VALIDATION.md).
- `bundletool validate` was not run, and the Collaborator server ZIP was not built for this release.
- Nothing was uploaded to Play Console.
