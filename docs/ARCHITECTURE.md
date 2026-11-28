# LanChatShare architecture and Public transport proposal

Phase 1 review, 2026-11-28. **Current code** and the **proposed Public mode** are separated below. The proposal awaits owner approval; no transport code changed.

## Current application

The Gradle build has four modules: `:app`, `:core:design`, `:core:data`, and `:core:connectivity` (`settings.gradle.kts`). The previous version of this document named domain, protocol, transfer, feature, and benchmark modules that this checkout does not include. The app targets SDK 37 with **min SDK 30** (`app/build.gradle.kts`).

| Concern | Current implementation |
|---|---|
| Profile | `ProfileRepository.kt` keeps a local display name, random device UUID, and avatar colour in DataStore. There is no account or public username. |
| Pairing | `NearbyRadio.kt` scans and advertises over BLE, then opens encrypted LE L2CAP. `Pairing.kt` exchanges signed, role-bound hellos and has both people compare a six-digit code when a peer is new or changed. `TrustStore` retains the verified peer and a short-lived handoff token. |
| Identity and trust | `Trust.kt` creates a P-256 ECDSA identity key in Android Keystore. Room `peers.db` stores the peer UUID, name, colour, SHA-256 SPKI pin, and optional certificate digest. This is distinct from the proposed Ed25519 account key and iroh endpoint key. |
| LAN routing | `LanDiscovery.kt` uses DNS-SD and UDP broadcast on local interfaces. `LanChat.kt` combines discovery with pairing hints, restricts routes to local subnets, and reconnects on network changes. Optional `TurboLink.kt` negotiates Wi-Fi Direct or a local hotspot. |
| Connection | `LanChat.kt` runs a Ktor/Netty listener and uses Ktor/CIO to dial. `DeviceTls.kt` and `TlsBinding.kt` derive rotating delegated RSA transport certificates from the pinned P-256 identity. Chat uses a mutually authenticated TLS WebSocket; file bytes use authenticated HTTPS ranges. `ChatService.kt` owns the listener and foreground notification. |
| Chat | `ChatWire.kt` serializes version-1 JSON WebSocket frames. A challenge and signed proof authenticate the session. Text is saved in Room before acknowledgement; pending outgoing text is retried until acknowledged. The same channel carries profile, typing, file offers, grants, and saved events. |
| File transfer | `Transfer.kt` stages outgoing data in app-private `attachments/sent`, computes whole-file SHA-256, and journals state in Room. `TransferWire.kt` serves bounded HTTPS byte ranges under a bearer grant, with optional CRC32 per 256 KiB block. The receiver writes a `.partial`, syncs and checkpoints a **contiguous offset**, truncates to a safe block boundary on restart, verifies final SHA-256, then renames. `TransferWorker.kt` schedules retry signals, but a live authenticated session supplies the grant. There is no persisted chunk bitmap or QUIC engine today. |

```text
BLE discovery → encrypted L2CAP pairing → compare code / pin P-256 key
             → local route discovery → mutual pinned TLS
             → WebSocket chat + HTTPS ranged file download
             → Room ack / offset checkpoint / final SHA-256
```

Current file transfer is **receiver-pulled**. The Public spec proposes sender-pushed QUIC chunks. An interface alone cannot reuse the entire LAN file engine unchanged. Reuse manifest metadata, SHA-256, journal concepts, and UI state where semantics match; give QUIC its own data adapter and leave the LAN range path intact.

## Proposed transport boundary

Introduce a boundary in `:core:connectivity` with this conceptual contract. It is a proposal, not implemented code:

```kotlin
interface PeerTransport {
    suspend fun connect(peer: PeerAddress): PeerSession
}

interface PeerSession : AutoCloseable {
    suspend fun openChatStream(): ChatChannel
    suspend fun openFileStreams(count: Int): List<FileChannel>
    fun pathInfo(): Flow<PathInfo> // Direct or Relayed, RTT if available
    override fun close()
}
```

`PeerAddress` is mode-specific: a pinned local peer with LAN hints, or a pinned iroh endpoint ID with address information. The session verifies the authenticated peer against the pin before opening application channels. `ChatChannel` and `FileChannel` describe framed operations, not necessarily native streams: `LanTransport` adapts today's WebSocket and HTTPS behavior; `IrohTransport` maps to QUIC streams. A coordinator chooses the LAN range adapter or Public chunk adapter. Mapping `openFileStreams` directly to LAN HTTP connections would accidentally change existing behavior.

Phase 2 can add a standalone debug `IrohTransport` connection probe before refactoring the working LAN stack. Extract shared operations when a concrete remote use case proves the abstraction. The local P-256 identity and future Ed25519 account identity need separate storage and explicit binding.

### Likely change sites in later phases

| Phase | Files or area | Purpose |
|---|---|---|
| 2 | `gradle/libs.versions.toml`, `core/connectivity/build.gradle.kts`, new transport adapter, `app` debug UI | Pin the Android AAR, initialize it, exchange address info, show live path and RTT. |
| 3–4 | `Transfer.kt`, `TransferWire.kt` or a new QUIC adapter, transfer tests and debug benchmark UI | Reuse metadata and hashing; add QUIC framing, bitmap persistence, bounded streams, and measurement. Preserve LAN ranges. |
| 5 | `ChatService.kt` or dedicated transfer service, `NetworkChanges.kt`, manifest, power and worker code | Support active remote transfer and reconnection under Android foreground-service rules. |
| 7 onward | `Trust.kt` and Room migration or separate public entities, key storage, directory client, Public screens, chat adapter | Add public identity and contacts without conflating UUID/P-256 and username/Ed25519. |

These are candidates, not permission to start later phases. Final external file storage is unspecified; today files are app-private. Resolve that before Phase 3 publication work.

## iroh decision for the experiment

**Recommend iroh for Phases 2–6**, with the measured Phase 6 checkpoint. Authenticated QUIC streams, direct path discovery, hole punching, and relay fallback match the no-VPN remote test. This does not guarantee fast relayed transfer or justify replacing the working LAN route.

Recommend the **official `computer.iroh:iroh-android:1.2.0` AAR** for this Android-only app, subject to Phase 2 Gradle resolution and an Android smoke test. The [upstream release guide](https://github.com/n0-computer/iroh-ffi/blob/main/RELEASING.md) specifies the Android dependency and bundled native libraries. The [1.2.0 API support matrix](https://n0-computer.github.io/iroh-ffi/) lists endpoints, protocols, connections/multipath, and custom relays for Kotlin. Community [iroh4k](https://github.com/annexflow/iroh4k) targets Kotlin Multiplatform and recommends upstream's binding for JVM-only apps. A custom Rust JNI bridge is unnecessary unless an actual build or required API fails. No binding was added or run in this phase.

**Free-service limit:** [iroh's Community plan](https://www.iroh.computer/pricing) offers rate-limited public relays without an uptime guarantee. Its paid hosted tiers violate the free-only constraint. Community relays suit the experiment, not a promise of free production capacity. Keep relay and discovery configuration replaceable and measure direct and relayed throughput. Self-hosted open-source infrastructure may still incur hosting and bandwidth costs. Default address lookup is an external iroh service dependency that the later app must disclose.

## Phase 1 verification and decision

The baseline `.\gradlew.bat testDebugUnitTest --offline` passed on 2026-11-28 (91 tasks, many up to date). This is a code-test baseline, not a two-phone or throughput result. The proposal awaits owner approval.
