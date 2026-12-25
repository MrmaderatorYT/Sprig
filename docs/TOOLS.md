# Testing tools added after 0.2 Preview

Released in 0.3 Preview (versionCode 5); developed on top of commit `401652a` (0.2 Preview). All tools are Java and Material 3 screens under **Tools**. They are listed with what they do, their limits and how they were checked. Run active tools only against systems you are allowed to test. None of them proves a vulnerability: each result is a lead to confirm by hand.

Every network tool shares the same rules:

- It starts only from an explicit button, usually after a confirmation that shows the host and the request budget.
- It has a fixed request budget, a delay, at most four workers and request-local cancellation.
- It uses the normal proxy replay path, so origin TLS always checks the chain and hostname, and the URL alone picks the route and TLS identity.
- It never contacts any other host. The OAST checks contact only your own Collaborator session.

## From editor text to bytes

After 0.3 Preview, Repeater, edited intercepted requests, payload replay, Param Miner, Sequencer, Content discovery, session macros and the CSRF PoC turn text into bytes in the same way (`RequestText` in `core`):

- **Characters.** A character up to U+00FF is one byte, so captured bytes stay as they were. Any other character, such as typed Cyrillic, is sent as UTF-8. A typed `é` fits one byte and is therefore sent as the byte `E9`, not as UTF-8.
- **Captured text.** Repeater and Intercept show captured UTF-8 one byte per character (`Кіт` looks like `ÐšÑ–Ñ‚`). Requests picked from History in Session handling and the PoC generator show Cyrillic as readable text. Both forms send the captured bytes.
- **Line breaks.** The head always gets CRLF. The body is never reformatted, so an unedited multipart or binary body arrives byte for byte.
- **Editing.** A typed or pasted line break takes the form of the line break before it. Deleting a line break removes both CR and LF.
- **Content-Length** is recalculated, except in Repeater raw mode, where it is sent as written.

A session rule saved by 0.3 Preview or earlier opens as it was saved. Its Cyrillic is now sent correctly, but the bytes lost when it was saved cannot be restored: line breaks in a multipart body, binary content, and accented Latin letters from a History step. Add such a step again.

## Earlier in this change set

| Tool | What it does | Limits | Checked by |
| --- | --- | --- | --- |
| JWT editor | Decodes a token found in the Repeater request and lets you edit the header and claims. It can keep the original signature, sign with HMAC (HS256/384/512) or RSA (RS256/384/512), produce `alg: none` with a chosen spelling, embed a generated RSA JWK, and try a short built-in secret list offline. All crypto goes through JCA. | Token ≤ 16 KiB; secret guessing ≤ 200,000 candidates. | `JwtTest` (6) |
| Request smuggling | Builds CL.TE, TE.CL, CL.0, H2.CL and H2.TE requests with correct lengths for Repeater raw mode. A timing probe runs CL.TE first and sends TE.CL only when CL.TE does not delay. | Prefix ≤ 64 KiB; probe timeout 10 s; a baseline over 4 s gives *inconclusive*. Reports a delay indicator, not a confirmed desync. | `SmugglingTest` (8) |
| Race conditions | Repeater parallel groups and the HTTP/2 single-write group. | See [RAW_REPEATER.md](RAW_REPEATER.md). | `RawReplayTest`, emulator session in [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md) |
| DOM monitor (inspection browser) | Opt-in script injected at document start. It reports when a canary reaches a dangerous sink, where the canary appears in page sources, and which web messages the page receives or listens for. | ≤ 200 findings, 6,000-character messages. Reports come from the page, so the page can forge or suppress them. They stay in memory and are never sent anywhere. | `ProductionWorkflowTest` (canary, bounds, duplicates, malformed reports) |
| Param Miner | Finds headers, query parameters and cookies a request reacts to. It sends candidates in batches with unique values and splits a batch whose response changed. Every request has a random cache-buster. | ≤ 4,000 names, ≤ 1,500 requests, ≤ 200 results, delay ≤ 5 s. | `ParamMinerTest` (5) |

## Scanner

New checks are listed with the others in [SCANNER.md](SCANNER.md#checks-added-after-02-preview). Further changes:

- **Insertion points.** URL path segments, cookie values, and captured XML text and attributes were added. They are opt-in like headers, form fields and JSON.
- **Intrusive checks.** Path traversal file read, OS command injection (echo and sleep), XXE file read, and out-of-band command/SQL/JNDI payloads are hidden until **Intrusive checks** is switched on and confirmed. The engine refuses them unless `allowIntrusiveChecks` is set. File content is never copied into the report.
- **Out-of-band (OAST).** OAST checks need an active session on your own Collaborator server, opened on the Collaborator screen. There is no default or public callback service.
  - Every payload carries a fresh 12-hex marker, up to 5,000 per scan.
  - After the crawl, the scanner polls for 5–120 s (default 15 s).
  - An interaction is attributed only to the marker it contains. Interactions with unknown markers are ignored.
  - DNS-only interactions are reported as *Medium*.
- **Custom checks.** These are declarative JSON in the `sprig-check-1` format, managed on the **Custom checks** screen. They are data interpreted by the scanner; no code is downloaded or loaded. A check is one of:
  - *Passive:* an RE2 expression that must match or (with `negate`) must not match.
  - *Active:* 1–50 payloads, each with `{{marker}}`, `{{oob}}` or neither, plus at least one of:
    - an expected-response expression that must match twice and is absent from the baseline by default;
    - a minimum delay of 2–20 s, also seen twice;
    - an `{{oob}}` interaction.

  Locations: `response-body`, `response-headers`, `status`, `request-url`, `request-headers`, `request-body`. Limits: ≤ 50 checks, 16 KiB each. Parsing is all-or-nothing; an invalid file changes nothing.
- **Reports.** HTML now has a contents table and a severity × confidence summary, plus a CSP meta tag. XML export (`sprig-scan-xml-1`) escapes all text and drops characters XML cannot carry. Exports still start only from an explicit action through the system document picker.

## Sequencer

Collects tokens by replaying one request: a `Set-Cookie` value, a response header, or an RE2 expression with one group. You can also paste tokens.

- **Capture limits.** 100–20,000 tokens. At most `target + max(20, target/5)` requests, 1–4 workers, delay 0–5 s.
- **Analysis limits.** Tokens ≤ 512 characters, ≤ 4 MiB in total.
- **Character-level tests.** Chi-square on the distribution of each position and on the transitions between positions.
- **Bit-level tests.** Each position is converted to bits by exact mixed-radix arithmetic (BigInteger). The analysis covers ≤ 1,024 bits, with frequency, block and runs tests at the 0.01 level for each bit.
- **FIPS 140-2.** Monobit, poker, runs and long run on the first 20,000 bits. These run only when every position uses a power-of-two alphabet.
- **Ratings.** Based on the effective bits that pass: good ≥ 64, reasonable ≥ 32, poor ≥ 16, otherwise very poor.

This is a statistical estimate of one sample, not proof of unpredictability.

## Comparer

Words, lines or bytes. Either side can come from captured history (request or response) or be typed or pasted. The comparison runs on a worker thread.

- **Algorithm.** Common prefix and suffix are trimmed, then Myers diff runs on the middle.
- **Limits.** 2 MiB and 100,000 units per side. Up to 1,000 edits are exact; beyond that the middle is shown as one deleted and one inserted block, marked approximate.
- **Display.** Capped at 120,000 characters.

## Session handling

Rules apply only to requests sent by the chosen tools (Repeater, Intruder, Scanner, Param Miner, Content discovery, Sequencer) to the listed hosts. A host is exact or `*.example.com` with at least two labels.

A rule can:

- **Cookie jar.** Add cookies from the in-memory jar to requests, and store response cookies in it. The jar applies host-only and Domain rules, accepts Secure cookies only from https, and honours `__Secure-`/`__Host-` prefixes, Path and expiry. It holds at most 300 cookies.
- **Expiry detection.** Recognise an expired session by status codes or an RE2 expression. The expression can also mean *still valid*.
- **Login macro.** Run up to 10 steps recorded from history or Repeater. Each step:
  - must be inside the rule's hosts;
  - can extract values from a body expression with a group, a header or a cookie;
  - can use earlier values as `${sprig:name}`. Every placeholder must be defined by an earlier step, and Content-Length is recalculated.

  A value is at most 4,096 characters with no line breaks.
- **Request updates.** Put macro values into a header, a cookie or a query/form parameter of the request. Header values with CR/LF are refused.

Repeater raw mode and parallel groups send exactly what is written, without session handling. Captured VPN and browser traffic is never changed by session rules.

A jar cookie replaces a cookie of the same name in the request, except where a tool is testing that cookie:

- Scanner probes name the cookies they change compared with the captured request (an insertion-point payload, a tampered JWT, a truncated serialized object). Session handling leaves those cookies alone and may still refresh the others.
- In Repeater the jar does replace cookies you typed. The response line then says which ones (for example "session rules replaced cookies: auth"). To send an edited cookie as written, take Repeater off the rule or use raw mode.

When a response shows an expired session, the macro runs once and the request is retried once:

- The macro is single-flight per rule.
- Re-runs are at least 2 s apart, at most 100 per process.
- A failed macro is logged and the original response is returned.

Rules are stored encrypted with the app's Android Keystore project key in no-backup storage. JSON export (`sprig-session-rules-1`) is explicit and warns that it contains login requests. Import replaces all rules only after confirmation and fails as a whole on any invalid field.

## Content discovery

Requests names under one directory of the same origin and reports what exists. Content discovery skips names that look state-changing (logout, delete, reset and similar).

- **Limits.**
  - Names: built-in list of 368 entries plus your own, ≤ 20,000 in total.
  - Extensions: ≤ 10.
  - Recursion depth: ≤ 3.
  - Requests: ≤ 20,000.
  - Workers: 1–4.
  - Directories: ≤ 200.
  - Hits: ≤ 2,000.
- **Soft-404 calibration.** Each directory is first asked for three random names. A candidate is treated as the same catch-all page when all of these hold:
  - it has the same status and media type;
  - either its body is identical once the name and digits are normalised (names shorter than 4 characters are not removed), or its length differs from the calibration page only by the name-length difference times the number of times that page echoed its random name, within 2 % (minimum 8 bytes).
- **One request per name.** A name is requested once per directory, even when the list contains it and an extension produces it again.
- **Recursion** happens only into names that redirect to a trailing slash, or that return a bare 403.
- **Request template.** Header templates drop body, framing and conditional headers. Host always follows the base URL.
- **Rate limiting.** 429/503 responses are counted and reported as rate limiting.

## PoC generator

PoC pages are built on the device. Sprig does not host them; a page leaves the device only when you save it with the system document picker.

- **Multipart fields.** Field and file names are read as UTF-8. The notes under the page say how many parts could not be read, whether the closing boundary is missing, and when fields beyond the first 200 were left out.
- **CSRF.** URL-encoded, multipart, `text/plain` (a JSON body is padded into one field) or `fetch()` with credentials. Automatic selection uses the method and Content-Type. Every value is escaped for HTML attributes or JavaScript strings. Notes explain SameSite and CORS limits. Bodies ≤ 256 KiB.
- **Clickjacking.** A semi-transparent frame of the target with a decoy button at the chosen point. Frame size is 200–4,000 × 200–8,000 px. It reports whether the captured response sends `X-Frame-Options` or CSP `frame-ancestors`.

## WebSocket

- **permessage-deflate.** Supported on both legs, through the platform Deflater/Inflater.
  - **Browser leg.** The proxy accepts the browser's offer when it is acceptable, and agrees with the browser only when the origin also agreed. It declines `server_max_window_bits` other than 15.
  - **Origin leg.** The proxy offers plain `permessage-deflate` to the origin.
  - **History.** Messages are inflated for history, rules and interception, then deflated again.
  - **Inflation limits.** 1 MiB per message; a larger message closes the session with code 1009. Context takeover follows the agreement.
  - **Not supported.** `client_max_window_bits` values below 15 are not offered.
- **Rules.** Literal or RE2 replacement in text messages, per direction, ≤ 50 rules. A rule whose replacement cannot be applied is skipped and the message still flows. Rewritten messages are marked *Rewritten* in history.
- **Interception filter.** Choose a direction and an RE2 expression. While holding is on, only matching messages are held.

## Large projects: live journal

From the project menu, **Record live history here** writes every captured exchange, encrypted, into the project.

- **Format.**
  - Each record uses AES-GCM with the project key.
  - The authenticated data binds the project, segment and index.
  - Segments hold 500 records or 4 MiB.
- **Limits.**
  - Bodies are cut to 512 KiB and marked truncated.
  - The journal is limited to 256 MiB.
  - A non-blocking queue of 256 records or 16 MiB counts drops instead of blocking capture.
- **Interrupted writes.** An interrupted tail (for example after process death) is ignored, and new records start a new segment.
- **Browsing.** Recorded history is shown in pages of 200. A page is loaded into History only while VPN capture is stopped.
- **Restart.** Recording does not resume by itself after a process restart.

## Verification

JVM/Robolectric tests added for these features:

| Area | Tests |
| --- | --- |
| Scanner extensions | `ExtendedChecksTest` (9) |
| Session handling | `SessionHandlingTest` (8) |
| Sequencer | `SequencerTest` (4) |
| Comparer | `ComparerTest` (3) |
| Content discovery | `ContentDiscoveryTest` (3) |
| Scanner checks touched by the device session | `ExpandedScannerTest` (17, two of them new) |
| PoC generators | `PocTest` (3) |
| permessage-deflate | `PerMessageDeflateTest` (4) and `WebSocketDeflateProxyTest` (1, end to end through the proxy with an independent frame codec) |
| WebSocket rules and filter | `WebSocketRulesTest` (3) |
| Project journal and encrypted settings | `ProjectJournalTest` (4) |
| Screen text formats | `ToolDraftParsingTest` (5) |
| Screens open and survive recreation | `NewToolScreensTest` (4) |

Results of the full run are in [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md#testing-tools-change-set-21-december-2026).

Writing the tests found two defects, which were fixed:

- The soft-404 length tolerance (24 bytes) hid small real files.
- An empty session-rules file was accepted as "no rules".

### Device session (21 December 2026)

Tablet Samsung SM-T720, LineageOS 22 (Android 15, API 35, userdebug), WebView 156.0.8078.47, debug build. The VPN capture was off. All traffic went to a local fixture on the development Mac, reached through `adb reverse`; no public or third-party host was tested. Details and the list of what was not run: [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md#device-session-21-december-2026).

Worked on the device: Sequencer, Comparer, CSRF and clickjacking PoC, session rules with a two-step login macro, content discovery, and Param Miner (header, query and cookie modes). Also the Scanner with custom checks and the XML report, request smuggling timing, DOM monitor, JWT editor, WebSocket deflate/rules/filter, and the project journal.

Defects found on the device and fixed:

- **Content discovery, echoing catch-all pages.** A soft-404 page that repeats the requested name reported short names (`/app/m`) and a repeated path (`/app/admin/admin`) as real entries. The calibration now counts how often the page echoes its random name and allows a length change of exactly that many name-length differences. Very short names are no longer removed from the page text before comparison.
- **Content discovery, duplicates.** A word that already ends in an extension (`backup.zip`, plus `backup` + `.zip`) was requested and listed twice. Each directory now sends a name once.
- **Scanner and session rules.** A session rule for the Scanner put jar cookies back over the Scanner's own test values. The JWT and deserialization checks then compared the captured token or object with itself and found nothing. After the fix, the same device scan found an unverified JWT signature, a guessable HMAC secret and a deserializer error.
- **Template arithmetic check.** The check required the literal control (`{{AxB}}`) to return the baseline status. Strict engines such as Jinja2, Twig and FreeMarker answer it with a syntax error, so the check could not fire on them. An error page is now an acceptable control; a computed product in it is not.
- **Repeater.** Cookies replaced by a session rule are now named in the response line (see above).
- **History picker in the tools.** It listed only the newest 200 captures, without search. After a long Sequencer run, older requests could not be reached. It now has a filter (URL or method) over the whole history snapshot and lists up to 200 matches.
- **Session log.** The "Log" button could read and decrypt the stored rules on the main thread; it now loads off the main thread.
- **Clickjacking PoC.** The PoC now states it when the captured response sets neither `X-Frame-Options` nor CSP `frame-ancestors`.

Known gaps seen on the device, not changed:

- Some core messages stay in English in the Ukrainian UI: macro errors, the session log, the smuggling and JWT detail lines, and finding titles.
- The built-in WebSocket client does not offer permessage-deflate; only proxied sessions use it.
- The in-app browser has no direct route to the WebSocket or interception screens. Closing the browser closes its WebSocket sessions.

**Still not verified on a device:** OAST checks against a real Collaborator deployment, permessage-deflate with browsers other than WebView 156, journal behaviour under process death, Intruder and Repeater parallel groups (race conditions) in this change set, and the HTML scan report.
