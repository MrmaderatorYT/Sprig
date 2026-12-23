# Projects

Settings → Projects saves the current HTTP history and Repeater tabs as a project, which can be opened again after Sprig is closed or reinstalled, or on another device. Saving is always a user action. Capturing traffic, editing requests and leaving a screen do not write traffic to disk.

## Where projects live

Each project is a folder in shared storage:

```
Documents/Sprig/projects/<project name>/project.sprig     the snapshot, password-protected
Documents/Sprig/projects/<project name>/journal/          optional live history, seg-00001.spj …
```

The folder name is the project name: 1–80 characters, NFC-normalized, without `/ \ : * ? " < > |` or control characters, not starting or ending with a dot. Names are unique ignoring letter case, because shared storage usually is case-insensitive.

On Android 11 and later Sprig writes these files with direct file access and needs no storage permission. Android 8–10 use `WRITE_EXTERNAL_STORAGE`, declared with `maxSdkVersion="29"` and requested on the Projects screen, plus `requestLegacyExternalStorage` for Android 10.

After Sprig is reinstalled, Android hides the files that the earlier installation created. The project folders stay visible, but Sprig cannot see `project.sprig`. Such a folder is listed as "project file not visible", with a pointer to Import: picking the file through the system picker makes it readable again.

## Operations

- **Save session as new project.** Asks for a name and a password, entered twice. "Remember on this device" is on by default.
- **Open.** Requires the password unless the key is unlocked in this process or remembered. VPN capture must be stopped first. Opening replaces HTTP history and Repeater tabs. No network jobs are resumed.
- **Save changes / Save current session here.** Re-encrypts the current session into the project. The project keeps its ID, key and journal.
- **Rename.** Renames the folder. A change of letter case alone goes through a temporary name.
- **Export.** Writes a copy through the system "save as" picker:
  - *With password*: a byte-for-byte copy of the encrypted file, protected by the same password.
  - *Without password*: shown only after a warning that anyone with the file can read the captured cookies, tokens and passwords. It needs the project to be unlocked.
  - Either way, the export holds HTTP history and Repeater tabs. Recorded live history stays in the project folder.
- **Import.** Picks a `.sprig` file through the system picker.
  - An encrypted file needs its password, unless its key is already known.
  - An unencrypted export asks for a new password for the stored copy.
  - The imported project gets a new ID and a free folder name: `name`, `name (2)` and so on.
  - *Move* then deletes the original through the document provider. If the provider refuses, Sprig keeps the copy and says the original is still in place.
  - *Copy* keeps the original.
- **Forget password on this device.** Removes the remembered key and the unlocked key in memory.
- **Delete.** Requires confirmation. Removes `project.sprig`, an interrupted `project.sprig.pending`, the journal segments and the remembered key, then the folder. A folder that still holds files Sprig did not create is kept, and those files are not touched.
- **Rename, delete and move are refused while the live journal records into that project.**

## Older projects inside the app

Projects saved by 0.3 Preview and earlier stay in app-private no-backup storage, sealed with the Android Keystore key. They are listed under "Older projects inside the app" with Open, Recorded history and Delete. **Move to Documents** asks for a new password, then:

1. Writes the snapshot into a new project folder, keeping its ID.
2. Re-encrypts every complete journal record with the new key, keeping segment and record positions.
3. Deletes the private copy.

If any step fails, the new folder is removed and the private copy is kept. Nothing moves without that action.

## File format

`project.sprig` (`SPP1`) holds a 37-byte header followed by an AES-256-GCM payload:

| Bytes | Field |
| --- | --- |
| 0–3 | `S P P 0x01` |
| 4 | key derivation: `1` = PBKDF2-HMAC-SHA256 |
| 5–8 | iterations, big-endian (600,000 for new keys; files above 5,000,000 are refused before derivation) |
| 9–24 | random 128-bit salt |
| 25–36 | random 96-bit IV |
| 37– | AES-256-GCM ciphertext and 128-bit tag of the `ProjectCodec` payload |

- The whole header is the associated data, so a changed salt, work factor or IV fails authentication.
- The payload is the existing versioned `ProjectCodec` snapshot, the same format the older private projects use. It includes the project name, history and Repeater tabs.
- A wrong password and a damaged file cannot be told apart. Both are reported as "Wrong password, or the file is damaged", and the file is not changed.
- The unencrypted export (`SPX1`) is `S P X 0x01`, a SHA-256 checksum of the payload, then the plain `ProjectCodec` payload. The checksum only detects accidental damage.
- All cryptography uses platform providers: `SecretKeyFactory` `PBKDF2WithHmacSHA256`, `AES/GCM/NoPadding` and `SecureRandom`.

## Passwords and remembered keys

- Passwords must be 8–256 characters. Sprig never stores a password.
- Password characters are cleared from memory after key derivation.
- An unlocked key stays in process memory, at most 64 keys, so saving, exporting and recording do not ask again until the process ends.
- With "Remember on this device", the derived 256-bit key and its work factor are stored in `no_backup/project-keys/<salt>.key`. The file is sealed with the Android Keystore key through `SecureBlob`.
- If the Keystore key is lost, for example after a reinstall, Sprig asks for the password again.
- A forgotten password cannot be recovered.

## Live journal

**Record live history here** appends every captured exchange to the `journal/` folder inside the project, AES-GCM per record with the project key. The associated data binds project ID, segment and record index.

- Segments hold 500 records or 4 MiB. The journal is limited to 256 MiB, and bodies to 512 KiB (cut bodies are marked truncated).
- Capture never waits for the disk: a queue of 256 records or 16 MiB counts drops.
- An interrupted tail is ignored, and new records start a new segment.
- Recorded history is browsed in pages of 200. A page replaces History only while VPN capture is stopped.
- Recording stops with the process and is not resumed automatically.
- Older private projects keep their journal in `<project id>.journal/` until they are moved.

## Bounds and threading

- 4 MiB maximum encoded snapshot, 1,000 HTTP exchanges and 8 Repeater drafts per project.
- Each captured body is limited to 512 KiB, and drafts to 1 MiB encoded UTF-8. Oversized fields fail explicitly.
- Imports read at most one maximal project file and fail rather than truncate.
- The list shows at most 200 project folders and decrypts nothing: it reads only each file's 37-byte header.
- Saving writes `project.sprig.pending`, syncs it and atomically renames it over `project.sprig`. If atomic replacement is unsupported, the save fails and the previous file remains.
- One worker runs every project operation. Its queue has room for one list refresh and one action; further taps get "busy" feedback. No file access, key derivation or encryption runs on the main thread. The operation state lives in a ViewModel.
- The screen is a `RecyclerView` with `ListAdapter`/`DiffUtil`, capped at 840 dp wide on tablets.
- Key derivation with 600,000 iterations takes about 0.8 s on the JVM test host. On a Samsung SM-T720 (Android 15) saving a new project took 5–6 s from the OK tap to the written file; key derivation was not timed separately there. A remembered key skips derivation.

## Verification

- `ProjectFoldersTest` (12 tests) covers:
  - no plaintext in Documents, including cookies, URL and project name;
  - a locked project after a restart, where a wrong password leaves the file unchanged;
  - remembered keys without the password, and fallback when the Keystore key changes;
  - tampering with header, IV, body and tag, and a refused oversized work factor;
  - the product work factor and password rules;
  - folder-safe and case-insensitive names;
  - save identity, with no temporary file left;
  - deletion that keeps foreign files and refuses while recording;
  - export and import with and without a password;
  - damaged or foreign files;
  - moving an older project with journal re-encryption.
- `ProjectsActivityTest` (Robolectric API 28) drives the dialogs:
  - save with password and its repetition;
  - reopen after a simulated restart, including a wrong password;
  - rename with name validation;
  - export without password through the create-document picker, with the list refresh that runs when the activity returns from the picker;
  - import with a new password;
  - deletion;
  - moving an older project into Documents.

If an export fails after the picker created the target document, Sprig deletes that document so no empty or partial file is left. The same happens, with an explanation, when Android restarted Sprig while the picker was open.

Device results for the shared-storage paths are in `VALIDATION.md`. Android 8–10 paths and the move behavior of other document providers are not device-verified.
