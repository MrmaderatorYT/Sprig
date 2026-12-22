# Daily request workflows

Java/Material3 UI, English and Ukrainian strings. No new dependencies. Implementation added 2026-11-28; automated test execution is reported separately by the integration validation.

## Repeater

- Up to eight named tabs. Tabs shows target URL and a star for bookmarks; Tab actions renames, toggles bookmark or closes the selected tab.
- Request history stores up to eight unique snapshots, on explicit Save revision and before Send. Selecting a revision restores only the request; it does not send it. Revisions are newest first and older revisions are evicted within the memory budget.
- Responses belong to their originating tab even if another tab becomes selected during the request. The response view retains at most 256 KiB with an explicit truncation marker. Search is literal, case-sensitive, at most 200 query characters and 1,000 highlighted matches.
- Process-local workspace has a 12 MiB text accounting limit (two bytes per character), 1 MiB characters/request and 8,192 characters/URL. Requests and responses never enter saved-state Bundle or transfer Intents. The active request must fit before changing tabs. This accounting excludes Java object overhead and is not a heap benchmark.
- Keep edited Host, Raw mode and Send group in parallel are described in [RAW_REPEATER.md](RAW_REPEATER.md). The two switches are process-local, visible on the Repeater page and off after a process restart.
- No network job is restored automatically. Explicit project save/open supports tab names, bookmark stars, targets, protocols and request drafts; history revisions and response bodies are not project draft data.

## HTTP history

Search now includes URL/method/status/errors, request/response headers and captured request/response bodies interpreted as UTF-8. Query length is capped at 200 characters. UTF-8 search is case-insensitive; binary data is displayed/searched only as its decoded capture text. Missing portions of truncated captures are not searched. A dedicated worker with a one-task queue performs snapshot/filter/DiffUtil computation; updates coalesce over 160 ms and stale results are discarded. RecyclerView receives item-level diffs rather than notifyDataSetChanged. Published body arrays remain read-only. This improves update behavior by design; no UI-jank performance measurement has yet been recorded.

## Offline cURL and HAR import

Import cURL / HAR accepts pasted text or Storage Access Framework Open file. File I/O and parsing run off the main thread. No command is executed and no request is sent automatically. Imports create new tabs with protocol AUTO unless cURL explicitly selects HTTP/1.1, HTTP/2 or HTTP/3; inspect the target and request before Send.

Limits: 2 MiB file bytes / text characters, eight HAR entries, 128 request headers, 512 cURL arguments, 32 unknown JSON nesting levels, 1 MiB reconstructed request. Import fails visibly when there is insufficient workspace capacity; it never silently selects only the first entries.

Supported cURL options: `-X/--request`, `-H/--header`, `-d/--data`, `--data-raw`, `--data-binary`, `--url`, `-b/--cookie` for inline cookie data, `-I/--head`; protocol switches `--http1.1`, `--http2`, `--http3` populate the visible protocol selector. Formatting switches `-s`, `-S`, `--silent`, `--show-error`, `--compressed` are accepted. Single/double quotes and backslash continuation are tokenized locally. Multiple targets, file references, unknown options, shell operators, insecure TLS flags and header injection fail closed. Shell substitution is never executed, including literal quoted text.

HAR uses `log.entries[].request`, exact postData text (UTF-8) or Base64 with encoding/_encoding, request method and headers. Truncated Sprig captures and form params without exact wire text are rejected rather than replayed as complete. Content-Length/Transfer-Encoding/Connection and Host are reconstructed: the URL selects route and TLS identity; imported Host never silently changes the network destination. HTTP/2 pseudo headers are not copied into HTTP/1 editor text. Response content in the HAR is not imported.

## Explicit sharing with redaction

Tab actions → Copy with redaction requires confirmation. Query values, known authentication/cookie/API-key/token headers and the complete body are omitted. Framing headers are removed; the preview is intentionally unsuitable for direct replay. Path segments and arbitrary custom headers may still contain secrets; review the copied text before sharing. The original draft is untouched. No clipboard operation or export occurs automatically.

## Verification scope

Regression fixtures cover cURL destination pinning and UTF-8 lengths, unsupported/file/shell rejection, HAR binary bodies/truncation/nesting, redaction, tab response isolation, bounded revisions and rejected oversize mutations. Robolectric/device results must be listed separately after they run; this document makes no claim of measured throughput or battery improvements.
