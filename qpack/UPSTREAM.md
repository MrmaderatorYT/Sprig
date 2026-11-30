# QPACK Android compatibility port

Source: `tech.kwik:qpack:2.1:sources`, preserved in `third-party/sources/qpack-2.1-sources.jar`. License: LGPL-3.0-or-later; original file headers are preserved, full texts are in `third-party/`.

Sprig compatibility change dated 2026-11-14. One change in `tech/kwik/qpack/impl/DecoderImpl.java`: replace `InputStream.readNBytes(byte[], int, int)` with an equivalent bounded read loop. The newer JDK method is unavailable on older Android releases and is not retargeted by the configured desugaring library. No QPACK table, Huffman or framing algorithms are changed.

The complete modified source and build file are included for rebuilding/relinking. Core HTTP/3 codec tests exercise this module directly.

Additional Sprig compatibility change dated 2026-11-28 in `tech/kwik/qpack/impl/Huffman.java`: replace `BufferedReader.lines().dropWhile(...).map(...).collect(...)` with a Java 8 reader loop. A real API29 runtime raised `NoSuchMethodError: java.util.stream.Stream.dropWhile` during packaged Huffman table initialization. The replacement closes its resource, uses explicit US-ASCII decoding, caps the table at 64 KiB, validates maximum 512-character lines and exactly ordered symbols 0–256, and reports missing/malformed resources explicitly. RFC table bytes, encoder, decoder and Huffman/framing algorithms remain unchanged. Original LGPL headers are preserved.

A source audit of both vendored modules found no remaining calls to `Stream.dropWhile`, `takeWhile`, `mapMulti`, `Stream.ofNullable`, `Stream.iterate` or Java16 `Stream.toList`; existing `Collectors.toList` and Java8 `IntStream` calls remain. Core `QpackHuffmanCompatibilityTest` checks independent RFC7541 Appendix C literals and the complete octet alphabet. JVM tests do not establish Android acceptance; actual API29/R8 results are recorded separately after execution.
