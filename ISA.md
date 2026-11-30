---
principal_stated_goal: "Phase 3 is a success; improve low transfer speed and complete Phase 4"
phase: climbing
progress: true
---

# LanChatShare Public mode

## Ideal State

L3: You can move a large file directly to a person on another network, with a trustworthy connection state and no VPN app, while LAN keeps working.

L2: You can measure and improve large-file speed across networks while preserving verified resume.

- Parallel QUIC data streams keep the pipeline full without unbounded memory.
- A durable chunk bitmap avoids resending verified chunks after interruption.
- The benchmark shows average and peak speed and which path and settings produced them.
- Existing LAN chat and file sharing remain intact.

L1: The full Public mode in `docs/APP_SPEC.md` combines verified remote identity, contacts, chat, and resumable file sharing. Phases 1–6 prove the remote transport and its speed first. This run covers Phase 4 after the owner's Phase 3 success report.

## Vision

You can compare 1, 2, 4 and 8 streams on the same 1 GB file and see whether parallelism actually raises verified throughput on each path. A killed transfer resumes missing chunks and still ends with the same SHA-256.

## Features

### Phase 4: Parallel chunks and benchmark

- ISC-1: A bounded offer and bitmap negotiate missing chunks; 1, 2, 4 or 8 unidirectional QUIC streams send them with chunk SHA-256. Falsifier: duplicates or corrupt chunks are accepted, or memory grows with file size.
- ISC-2: The receiver preallocates an app-owned partial file, writes at chunk offsets, and persists a verified bitmap without per-chunk fsync. Falsifier: restart resends all chunks or treats unwritten bytes as complete.
- ISC-3: Whole-file SHA-256 gates completion and the Phase 3 one-stream path remains compatible with an older pending offer. Falsifier: a corrupt assembled file is accepted or an older offer cannot finish.
- ISC-4: The debug screen exposes path, RTT, live and peak throughput, chunk and stream counts, and adjustable benchmark size, chunk size and stream count. Falsifier: the matrix cannot be run from the APK.
- ISC-5: The section 11 matrix has actual 1 GB measurements, including stream-count comparisons, and identifies the bottleneck for slow cases. Falsifier: measurements are absent or inferred from build tests.
- ISC-6: Existing LAN behavior and tests remain intact. Falsifier: baseline tests fail or a LAN route was replaced.

## Anti-criteria

- Phase 4 does not add accounts, directory server calls or remote chat.
- Remote connection codes and endpoint secrets are not logged.

## Test Strategy

| Criterion | Probe |
|---|---|
| ISC-1 | Chunk scheduler, framing and hash tests; APK build |
| ISC-2 | Store restart/corruption tests and receiver bitmap display |
| ISC-3 | Whole-file corruption test and legacy one-stream protocol check |
| ISC-4 | Emulator UI check of benchmark controls and live metrics |
| ISC-5 | Owner's real-device matrix in `docs/RESULTS.md` |
| ISC-6 | `.\gradlew.bat testDebugUnitTest` and LAN diff |

## Status

Phase 3 was reported successful by the owner on 2026-11-30, with speed described as a little low. Version 0.4.0 implements ISC-1 through ISC-4 and preserves the legacy protocol for ISC-3. All 29 repository unit tests pass; debug and release APK builds pass, and the final debug APK installs on one API 37 emulator. The benchmark controls were inspected there. ISC-5 remains open: there is no two-phone 1 GB throughput or interruption measurement, so no speed gain is claimed. ISC-6 has a passing unit-test baseline; a real LAN regression check remains unmeasured.
