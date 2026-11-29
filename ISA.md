---
principal_stated_goal: "If Phase 2 results are good, complete Phase 3 and then Phase 4 if Phase 3 passes"
phase: climbing
progress: true
---

# LanChatShare Public mode

## Ideal State

L3: You can move a large file directly to a person on another network, with a trustworthy connection state and no VPN app, while LAN keeps working.

L2: You can send a large file across networks, resume it after the receiving app is killed, and trust its SHA-256 result.

- A single QUIC stream carries a file with a bounded-memory protocol.
- The receiver keeps a durable partial file and restarts at a verified offset.
- A matching final hash is required before the file appears complete.
- Existing LAN chat and file sharing remain intact.

L1: The full Public mode in `docs/APP_SPEC.md` combines verified remote identity, contacts, chat, and resumable file sharing. Phases 1–6 prove the remote transport and its speed first. This run covers Phase 3; Phase 4 begins only after the real 1 GB kill-and-resume result closes Phase 3.

## Vision

You send a 1 GB file between the connected phones, kill the receiver, reconnect, and watch it continue from its saved bytes. The completed file reports a matching SHA-256 hash.

## Features

### Phase 3: One-stream transfer

- ISC-1: The sender sends a bounded manifest and file payload over one iroh bidirectional stream; memory use is bounded independent of file size. Falsifier: a 1 GB file is buffered in memory or uses parallel data streams.
- ISC-2: The receiver writes a partial file durably and offers its saved offset after process death and reconnection. Falsifier: retry starts at zero after the app is killed.
- ISC-3: The receiver publishes completion only after expected length and SHA-256 match; mismatch is reported and not accepted. Falsifier: a corrupt or truncated payload is marked verified.
- ISC-4: A real 1 GB cross-network kill-and-resume transfer arrives with a matching hash. Falsifier: the owner device test fails or has not been run.
- ISC-5: Existing LAN behavior and tests remain intact. Falsifier: a baseline LAN test fails or a LAN route was replaced.
- ISC-6: Remote Test clearly exposes the remote file action before the connection code and distinguishes it from the LAN-only Share files action. Falsifier: a connected phone's first screen has no visible remote send action or the header routes it to LAN sharing.
- ISC-7: The remote endpoint and active transfer are owned by a foreground service, surviving navigation, Home, and lock screen while a user-enabled session remains active. Falsifier: leaving Remote Test closes the endpoint or stops transfer progress.
- ISC-8: An interrupted outgoing transfer retains its staged bytes and automatically retries the same manifest after reconnection, resuming from the receiver's durable offset. Falsifier: reconnecting requires selecting and hashing the source again or restarts the payload at zero.

## Anti-criteria

- Phase 3 does not add accounts, directory server calls, chat or parallel chunk transfer.
- Remote connection codes and endpoint secrets are not logged.

## Test Strategy

| Criterion | Probe |
|---|---|
| ISC-1 | Protocol unit tests and `.\gradlew.bat :app:assembleDebug` |
| ISC-2 | Protocol restart test with persisted partial file; real-device kill-and-resume |
| ISC-3 | Corruption and truncation tests; final receiver hash display |
| ISC-4 | Owner's 1 GB two-phone result, recorded in `docs/RESULTS.md` |
| ISC-5 | `.\gradlew.bat testDebugUnitTest` and diff of LAN code |
| ISC-6 | Inspect the phone layout and navigation; verify the debug APK version advances |
| ISC-7 | Emulator navigation/Home/lock probe, service and notification state, active transfer probe |
| ISC-8 | Persistence/retry tests and a two-device interruption result with nonzero resume offset |

## Status

Phase 2 closed on 2026-11-29 using owner screenshots: Direct on mobile data (152 ms) and Wi-Fi (16 ms). The owner then found that navigating away from Remote Test drops the link, stops sharing, and does not resume on reconnect. APK 0.3.2 moves the session into a foreground service and persists endpoint identity, the peer code and the sender payload. Twenty-four unit tests and a debug build pass; a one-emulator probe retained the same endpoint and foreground service through Appearance, Home and lock. A two-emulator transfer test was blocked by host memory and Android system UI stalls. Phase 3 remains built, awaiting real-device evidence for background progress, automatic nonzero-offset resume, and the 1 GB hash result. Phase 4 remains unopened.
