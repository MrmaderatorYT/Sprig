# IPv6 TCP/UDP transport

Implementation: 2026-11-28. This extends the portable packet bridge; Android device/OEM validation remains separate from simulated TUN/JVM socket fixtures.

Android VPN family advertisement was corrected on 2026-11-29 after a browser exposed an IPv4-only Wi-Fi failure. Sprig advertises its IPv6 address/default route only when the selected physical link has a usable IPv6 source and unicast IPv6 default route. It also omits IPv6 DNS when that family is unavailable and never enables a bypass with `allowFamily`. Changes to address flags, routes, DNS, NAT64 prefix or family availability enter the lifecycle fingerprint. An ambiguous multi-network fallback conservatively waits for a known physical default before advertising IPv6. Original captured destinations remain pinned. See [browser investigation](BROWSER_NETWORK_2026_11_29.md) for exact device evidence and limits.

## Supported path

IPv4 APIs remain available. IpPacket carries an immutable 4- or 16-byte source/destination address, a version, transport fields and captured payload. TCP/UDP builders choose the IP version from address lengths and compute the corresponding pseudoheader checksum. IPv6 UDP always requires a nonzero valid checksum; zero-checksum UDP is rejected. IPv6 UDP length must match the transport payload; jumbograms are unsupported.

TunEngine flow keys contain complete address bytes and both ports, separating IPv4/IPv6 and different IPv6 addresses sharing the same low bits. Numeric InetAddress routes avoid DNS lookups. Protected sockets, existing bounded selector queues, flow limits, TCP windows/retransmissions and cancellation are reused. Transparent proxy CONNECT uses bracketed IPv6 authority and retains the original numeric destination.

HTTP/3 gateway keys include version and complete numeric addresses. Reply UDP packets preserve the original address family; upstream routing stays pinned to the original IPv6 destination. Equivalent IPv6 authority spellings are compared by address bytes, while hostname/TLS trust validation remains enabled. QUIC clients still require the documented crypto providers and valid origin certificates.

TCP segment payload remains capped at 1,200 bytes. UDP IPv6 payload is capped at 1,452 bytes (the configured 1,500-byte TUN MTU minus 40-byte IP and 8-byte UDP headers). Oversized incoming IPv6 UDP yields an ICMPv6 Packet Too Big with MTU 1,500 without allocating a flow. Other rejected supported UDP flows receive valid ICMPv6 destination-unreachable/port-unreachable replies. Oversized upstream datagrams are discarded; they are never truncated and replayed as complete datagrams.

## Explicit unsupported packets

- Fragment header, including atomic fragments; no reassembly.
- Routing headers, AH/ESP, jumbograms and ICMPv6 passthrough/neighbor discovery.
- Scoped link-local, unspecified, multicast and IPv4-mapped IPv6 endpoints.
- Hop-by-Hop headers outside the first extension position; chains beyond eight headers or 256 bytes.
- Unknown IPv6 options whose action bits require discard. Action-00 options may be skipped after validating their lengths.

Only bounded Hop-by-Hop/Destination Options preceding TCP/UDP are parsed. Unsupported or malformed packets are dropped before flow allocation and cannot escape through a fallback route. Routing semantics requiring link/interface scope are not guessed. IPv6-only DNS, DNS64/NAT64 and mobile/OEM handover still require dedicated implementation/validation; packet support does not establish those capabilities.

## Regression fixtures

Ipv6PacketTest exercises independent pseudoheader checksum verification, odd UDP, immutable address snapshots, mandatory UDP checksum, bounded extension parsing, fragment/routing/scoped rejection, malformed prefixes, ICMPv6 quotes and Packet Too Big checksum/MTU. Ipv6TunEngineTest uses independent Java IPv6 loopback TCP/UDP peers with simulated TUN packets for handshake/data, full-address flow-key separation, bracketed transparent CONNECT and oversized UDP rejection. Http3GatewayTest adds real QUIC/TLS/HTTP3 MITM with the original destination pinned to IPv6 loopback and IPv6 reply packets across a simulated TUN boundary. These fixtures do not replace a physical Android VPN-path test. Actual test execution/results belong in the integration validation report.
