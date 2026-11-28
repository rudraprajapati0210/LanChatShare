---
principal_stated_goal: "you have my full permission so complete phase 1 and then move onto phase 2"
phase: climbing
progress: true
---

# LanChatShare Public mode

## Ideal State

L3: You can move a large file directly to a person on another network, with a trustworthy connection state and no VPN app, while LAN keeps working.

L2: You can connect two phones across networks and see whether their link is direct or relayed.

- The connection code works by paste or QR without accounts.
- The path type and RTT update as the connection changes.
- A relay can be replaced without rebuilding the app.
- Existing LAN chat and file sharing remain intact.

L1: The full Public mode in `docs/APP_SPEC.md` combines verified remote identity, contacts, chat, and resumable file sharing. Phases 1–6 prove the remote transport and its speed first. This run covers only Phase 2.

## Vision

Two phones on different networks connect with a code in moments. You can see when the link becomes direct and can trust the result before testing remote file speed.

## Features

### Phase 2: Remote Test

- ISC-1: A pinned official iroh Android AAR resolves and a debug APK builds. Falsifier: Gradle dependency resolution or APK build fails.
- ISC-2: One phone can show a connection code as text and QR, and another can paste or scan it to connect without a directory server. Falsifier: a two-phone cross-network attempt cannot establish an authenticated iroh connection.
- ISC-3: The screen reports the selected path as Direct or Relayed and its RTT, updating after a path change. Falsifier: a path change leaves stale status.
- ISC-4: The relay URL can be set for the remote test and the default uses iroh's free public relays. Falsifier: configuration is hardcoded or the default requires a paid service.
- ISC-5: Existing LAN behavior and tests remain intact. Falsifier: a baseline LAN test fails or a LAN route was replaced.

## Anti-criteria

- Phase 2 does not add accounts, directory server calls, chat or file transfer over iroh.
- Remote connection codes and endpoint secrets are not logged.

## Test Strategy

| Criterion | Probe |
|---|---|
| ISC-1 | `.\gradlew.bat :app:assembleDebug` |
| ISC-2 | UI test where possible; two-phone different-network connection is owed as a real-device result |
| ISC-3 | Inspect path reporting against the pinned iroh API; two-phone path-change result is owed |
| ISC-4 | Inspect configuration path and test its selection |
| ISC-5 | `.\gradlew.bat testDebugUnitTest` and diff of LAN code |

## Status

Phase 1 architecture approved in chat on 2026-11-28. Phase 2 is built, awaiting the two-phone different-network result. Debug and release APK builds passed; the full unit suite passed with a clean PATH and fresh Gradle daemon. An Android emulator displayed the connection ticket and QR. ISC-2's cross-network handshake and ISC-3's actual path/RTT update remain open.
