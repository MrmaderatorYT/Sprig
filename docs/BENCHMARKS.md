# Reproducible benchmarks and local device fixture

The Java17 `benchmark` module exercises Sprig's real portable proxy, not an Android VPN substitute. It contacts only numeric loopback destinations. Reports explicitly identify `host-jvm-loopback` and leave unsupported metrics null. Do not treat these numbers as Android throughput, battery, UI-jank or VpnService evidence.

## Host benchmark

From the repository root, with JDK17:

```sh
./gradlew :benchmark:test
./gradlew :benchmark:run --args='--scenario http --warmup-seconds 3 --seconds 15 --concurrency 2 --rate-per-second 100 --body-bytes 4096 --output dist/benchmarks/host-http.json'
./gradlew :benchmark:run --args='--scenario mixed --warmup-seconds 3 --seconds 60 --concurrency 2 --rate-per-second 100 --body-bytes 4096 --output dist/benchmarks/host-mixed.json'
```

The runner starts an ephemeral 127.0.0.1 HTTP/WS echo fixture and a real Sprig HTTP proxy. Main workers alternate between actual HTTP capture through the proxy socket and direct Repeater requests. Every main response must be status200 with the exact binary body. Fixture response bodies are deterministic; the report includes a fixture revision and request-body SHA256. No external targets, DNS service, credentials or CA installation are needed. The temporary CA directory is removed after cleanup; this HTTP-only workload never generates a trusted MITM CA.

`mixed` adds one WebSocket binary-echo stream, a one-worker Intruder with lazy numeric payloads, and a one-page Scanner with headers/reflection/SQL-error categories. Auxiliary HTTP responses must be successful; WS echoes must match exact bytes. HTTP history, WebSocket buffers/history and Intruder share one32MiB reservation budget (the same core admission system used by the app). Reports include reserved peak, rejected reservations and final usage; nonzero reserved bytes after clear/forget/close fails the run. These reservations are conservative ownership estimates rather than a measurement of total JVM heap. The workload uses at most eight proxy admissions. It does not benchmark TLS, H2/H3, TUN, JavaScript execution or all Scanner categories.

One shared monotonic FIFO pacer caps all main HTTP, WS-data, Intruder and Scanner sends together; setup handshakes are excluded. Main latency starts after rate admission and excludes the pacing wait. Offered rate, admitted workload count and achieved **main** HTTP throughput are reported separately. This is a controlled offered-load experiment, not a maximum-throughput claim.

Warmup runs the selected scenario separately and clears HTTP history before measurement. Workloads stop at the configured deadline. Main operations finishing after it are counted separately and excluded from throughput and latency. Cleanup cancels request-local handles and tool runs, closes WS sessions and stops fixture workers. A content/transport/cleanup failure makes `passed=false` and exits the CLI unsuccessfully after writing its report.

### Options and bounds

| Option | Default | Bounds |
| --- | --- | --- |
| `--scenario` | `http` | `http` or `mixed` |
| `--warmup-seconds` | 3 | 0–60 |
| `--seconds` | 15 | 1–3600 |
| `--concurrency` | 2 | 1–4 main workers |
| `--rate-per-second` | 100 | 0–10000 total workload operations/s; 0 is explicit unpaced stress |
| `--body-bytes` | 4096 | 0–262144 |
| `--output` | `dist/benchmarks/host-latest.json` | Explicit local artifact path |

Only one Gradle invocation should run in a workspace at once. CPU-heavy builds, other processes, thermal state and OS scheduling influence host results. Keep identical JDK/heap/configuration/fixture versions, run several repetitions on an otherwise idle machine, and compare distributions. `:benchmark:run` defaults to a 256MiB maximum heap. Use the installed application distribution or an explicit Java launch to compare other heap limits; record them from the report.

### Report semantics

- Version, JDK/VM, OS/architecture, logical processors, maximum heap, UTC time and exact configuration.
- Successful main operations/second, late completions, bounded error samples, and auxiliary operation counts.
- p50/p95 in microseconds from a fixed4096-bin logarithmic histogram; values are upper bounds with approximately1.6% relative bin error, apart from nanosecond rounding. No per-request latency list is retained.
- Resource samples at start, roughly once per second and after workload cleanup: process CPU nanoseconds, heap used/committed, GC collections/time, thread count/peak, open FDs and RSS when available.
- CPU/GC deltas cover phase setup, measurement and cleanup, not just the steady-state operation interval. No CPU-utilization percentage is inferred from a different interval.
- RSS is obtained from Linux `/proc/self/status` only; macOS/Windows RSS is null. FDs use the supported host Unix management bean, otherwise null. Missing counters are never reported as zero.
- Resource samples are bounded by the configured one-hour maximum. There is no unbounded metrics queue or latency-sample accumulation.

### Fresh TCP connections and the unpaced stress failure

Each HTTP exchange currently opens fresh origin connections; capture also opens its client-to-proxy socket. An unpaced60-second attempt exhausted host ephemeral ports and reported BindException / Address already in use rather than completing valid load. Its failed JSON is preserved as `dist/stage04/host-mixed-60s-unpaced-failed.json`. The run is not a passing baseline. High-rate repeated runs can exhaust TCP/TIME_WAIT resources before testing useful app capacity. Allow the host TCP state to drain, select an explicit offered rate, and preserve failures. Pooling belongs to roadmap0.5; the harness does not silently introduce it or alter kernel networking settings. A rate cap reduces demand but cannot guarantee availability under unrelated host traffic. `--rate-per-second 0` remains an intentional unpaced stress option whose failure must remain visible.

A failed workload worker stops its own operation loop; remaining workers may keep running until the configured deadline. Error samples and `passed=false` must therefore be read before interpreting throughput or resource samples.

The loopback fixture shares the measured JVM, so CPU, heap, GC, threads and FDs include fixture and harness overhead. Sampled heap is not allocation-per-operation or a reliable retained-size measurement; allocation optimization needs a profiler/JFR comparison. No automatic performance pass/fail thresholds are invented before baseline/device measurements.

## HTTP/WS fixture for a real Android test device

A separate Java main can serve an explicit private-LAN interface. It never changes Wi-Fi/firewall settings, installs APKs or grants VPN consent. Choose an assigned private IPv4 address and a fixture port intercepted by the current VPN (for example8080).

```sh
./gradlew :benchmark:serveFixture -PfixtureArgs='--bind 192.168.1.20 --port 8080 --seconds 600 --token sprig040fixture --ready-file /private/tmp/sprig-fixture-ready.json'
```

Omit `--token` to generate a fresh128-bit token. Allowed tokens contain12–64 ASCII URL-safe characters. The server prints/writes ready JSON with its actual address/port, URLs, expected GET body and expiration duration. It accepts only assigned loopback/private-LAN numericIPv4 binds; wildcard/public binds are rejected. Default bind is127.0.0.1, port0, lifetime600seconds (maximum3600).

- GET `/sprig-fixture?token=<token>` returns exactly `sprig-fixture-v1:<token>` as UTF-8.
- POST to the same path echoes exact body bytes, allowing binary capture validation.
- A WebSocket upgrade on the same URL/port echoes text/binary/fragments and responds to Ping/Close.
- Incorrect token/path suffix closes the connection. A token is temporary fixture isolation, not production authentication.
- One bounded12-worker fixture pool, connection deadlines and the core codec's4MiB body limit protect the host from unbounded workers/bodies. The test fixture is not a production HTTP server.

Run the separately authorized Android fixture client against the printed LAN URL while Sprig VPN capture is active. Sprig excludes itself from VPN, so requests made by Sprig alone cannot prove another app's TUN capture. Record device/API/OEM, APK hash, VPN state and independently verified captured request/response. Root `docs/DEVICE_TESTING.md` covers the broader acceptance matrix.

Device CPU/RSS/heap/GC, FDs, UI frame timing and battery require separate Android instrumentation/Perfetto/profiler artifacts. A successful host benchmark or LAN fixture launch must not check off those device measurements.

## History copy/ownership allocation comparison

```sh
./gradlew :benchmark:storeAllocation -PallocationArgs='--iterations 5000 --warmup-iterations 1000 --rounds 5 --output dist/benchmarks/store-allocation.json'
```

This independent same-JVM experiment compares `SessionStore.record` (defensive copies) with `recordOwned` (already immutable capture buffers). Both consume the same prepared exchange with32KiB request and32KiB response bodies and retain at most eight entries under a2MiB shared budget. Source-body creation, snapshot validation and clear are outside the timed/allocation interval. Warmup and alternating variant order reduce simple order/JIT effects; individual rounds remain in the JSON.

The host ThreadMXBean current-thread allocation counter is optional and explicitly null if unavailable. It measures allocations during record calls, not RSS or peak heap, and includes bookkeeping allocations. Outputs include elapsed/allocated bytes per operation and owned/copy ratios. Assertions check equal content/count/byte accounting, ownership semantics and zero reserved bytes after clear. No Android allocation or speedup claim follows from this host microbenchmark. The owned path is valid only for captures whose callers never mutate body arrays after publication; it must not replace defensive copying at untrusted/mutable API boundaries.

## Failure evidence and the 2026-11-28 mixed soak

The 300-second mixed host run at 60 offered operations/second recorded 9,018 successful main HTTP operations and one `SocketException: Invalid argument`. Auxiliary counters were 2,853 Intruder requests, 3,799 WebSocket echoes and 1,894 Scanner requests. Its report is retained at `dist/development-2026-11-28/host-mixed-300s.json` with `passed=false`. Fixture shutdown succeeded, shared reservations returned to zero, and no reservation was rejected. These facts do not turn the failed transport run into a passing stability result.

The old error sample contained neither a stack nor an operation offset. It cannot establish whether the native socket failure occurred in the client-to-proxy path, origin connection, or WebSocket path, nor attribute it to concurrent R8 load or ephemeral ports. CPU load, garbage collection and a historical port-exhaustion run are not evidence of this run's exact cause.

Subsequent reports include bounded `failureDetails`: operation label, elapsed phase milliseconds, up to three exception causes with eight stack frames each, and clipped messages. At most sixteen diagnostic events are retained per phase. Main HTTP failures distinguish direct Repeater POST from proxy capture POST through their preserved cause chain; Scanner transport exceptions are captured before its report flattens errors, and Intruder/WS operations have separate labels. These additions change evidence only; failures are not suppressed, retried or reclassified as success, and pass criteria remain unchanged.

A second 300-second traced run at the same offered rate also failed, with 9,664 successful main HTTP operations and one Intruder transport error. At 247,670 ms, the preserved stack identifies `BindException: Address already in use` at `Net.connect0` → `Socket.connect` → `ProxyServer.connect`. Cleanup again succeeded and reservations returned to zero. The report remains `host-mixed-300s-trace.json`, `passed=false`. This establishes a local TCP establishment failure in that run; it does not establish that the earlier untraced EINVAL had the same cause. The resulting narrowly bounded pre-write connection retry is described in HTTP1_POOL.md. Neither failed report is overwritten or reclassified.

The first post-fix run used a live `installDist` classpath while another build replaced its JARs. Its 300-second workload reached report writing but then failed to load the Json helper; the output file is empty and the workload result is unavailable. Preserve `host-mixed-300s-connect-fixed-harness-error.txt` and that partial output as a harness failure, not a successful or valid measured run.

The next run copied all runtime JARs and the freshly compiled ProxyServer/HttpCodec/Http1Pool plus diagnostic benchmark overlay into an immutable private temporary classpath. A one-second smoke first verified serialization. The isolated 300-second mixed run then **passed**, with 9,438 exact main HTTP responses, zero reported errors, 2,920 Intruder requests, 3,562 WebSocket echoes and 1,909 Scanner requests. Fixture termination passed, shared reservations returned to zero, and zero reservations were rejected. Peak reserved bytes were 1,938,753 of 33,554,432; observed host heap was 18,044,288–93,450,240 bytes and measurement FD count 31–39. After cleanup: 7 threads and 29 FDs. The process exited normally and all copied library hashes still matched.

Evidence: `dist/development-2026-11-28/host-mixed-300s-connect-fixed-isolated.json`, library manifest `host-mixed-isolated-classpath-sha256.txt`; build label `working-2026-11-28-connectfix-isolated-overlay`. Overlay sources were compiled with javac 17 against the installed dependencies; no parallel Gradle invocation was used for the soak. This is a passing host mixed-load/correctness/cleanup run after the narrowly bounded connection fix. Concurrent build load was uncontrolled, so latency figures are not an optimization comparison. It does not resolve the original untraced EINVAL cause, establish device performance, or replace the pending Android VPN/OEM soak matrix.
