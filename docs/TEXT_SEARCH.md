# Captured-text search allocation comparison

Implemented 2026-11-28. `CaptureTextSearch` precompiles one ROOT-lowercased query (up to 200 characters) with a KMP failure table, once per history filter. ASCII queries scan UTF-8 capture bytes and existing metadata strings without allocating a decoded/lowercased body. The scan is linear, including repeated-prefix inputs. It retains no body cache or extra captured data.

Semantics stay equal to `new String(bytes, UTF_8).toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))`: a failed ASCII scan that sees any non-ASCII byte falls back to platform UTF-8 decoding/ROOT lowercasing. This preserves Kelvin-sign/dotted-I transformations and malformed-UTF-8 replacement behavior. Non-ASCII queries use the same Unicode path directly. A successful ASCII match is sufficient; decoding is unnecessary. Unicode fallback still allocates and adds an initial scan, so this is an ASCII-heavy capture optimization, not a universal speedup.

Regression fixtures cover repeated-prefix/end-boundary matches, Unicode expansion/context/combining marks, malformed UTF-8 and randomized byte payloads against the decoded baseline.

## Measured host comparison

Executed with JDK `17.0.20.1+0`, `-Xms64m -Xmx128m`, 65,536-byte synthetic bodies, 500 warmup comparisons and 1,000 measured searches per implementation/case. Allocation uses `com.sun.management.ThreadMXBean`; candidate query compilation is outside the per-body loop, matching one compiled query reused over a filtered history. No network or user captures were involved.

| Case | Baseline allocated bytes/search | Candidate allocated bytes/search | Baseline ns/search | Candidate ns/search |
| --- | ---: | ---: | ---: | ---: |
| ASCII absent | 131152 | 0 | 399737 | 70687 |
| ASCII repeated prefix/end match | 131152 | 0 | 1209694 | 700305 |
| Unicode fallback | 524416 | 524416 | 465482 | 1083580 |

The Unicode case was slower because it performs the preliminary scan and then preserves the original Unicode algorithm. Wall-clock numbers are a single host run, not Android latency/UI-jank/battery measurements. Raw local artifact: `dist/text-search/host-allocation.json`.

Reproduce using JDK17 and Gradle Wrapper:

```sh
./gradlew :benchmark:textSearchAllocation --console=plain
```

The Gradle task runs the same standalone Java benchmark; the recorded run was compiled/executed directly with JDK17 to avoid competing Gradle builds during integration verification.
