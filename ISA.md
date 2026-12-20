---
principal_stated_goal: "okay now i have checked the phase 4 and transfer speed is okay not too fast so improve on that , the 1gb test is passed and now move onto next phase 5"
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

L1: The full Public mode in `docs/APP_SPEC.md` combines verified remote identity, contacts, chat, and resumable file sharing. Phases 1–6 prove the remote transport and its speed first. This run covers Phase 5 and transfer overhead after the owner's Phase 4 1 GB pass.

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

### Phase 5: Network changes and transfer overhead

- ISC-7: Remote transfers keep their foreground session and recover automatically when Android restores a network. Falsifier: Wi-Fi to mobile data or airplane-mode recovery requires reopening Remote Test or re-entering a code.
- ISC-8: A resumed transfer preserves its verified chunks and completes with the offered SHA-256. Falsifier: overlapping connection attempts write to the same partial file or a network switch loses its verified data.
- ISC-9: Transfer workers reuse their full-size send buffers and receiver progress uses cumulative counters. Falsifier: a new full chunk buffer is needed for every full-size send or each receiver progress update rescans the entire chunk set.
- ISC-10: The Android CI workflow passes on GitHub with its existing quality rules. Falsifier: Kotlin checks, Android lint, unit tests, or debug assembly fail on the pushed commit.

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
| ISC-7 | Debug APK build and device test with Wi-Fi to mobile data and airplane mode during transfer |
| ISC-8 | Store resume and verification tests, then verified device transfer after switching networks |
| ISC-9 | Counter and journal regression tests, worker inspection, then equivalent 1 GB throughput comparison |
| ISC-10 | `tools/check-kotlin.sh`, Android build checks, and the GitHub Android CI run |

## Status

Phase 3 was reported successful by the owner on 2026-11-30, with speed described as a little low. Version 0.4.0 implements ISC-1 through ISC-4 and preserves the legacy protocol for ISC-3. All 29 repository unit tests pass; debug and release APK builds pass, and the final debug APK installs on one API 37 emulator. The benchmark controls were inspected there. ISC-5 remains open: there is no two-phone 1 GB throughput or interruption measurement, so no speed gain is claimed. ISC-6 has a passing unit-test baseline; a real LAN regression check remains unmeasured.

On 2026-12-14 the owner reported a successful 1 GB transfer and directed the work to Phase 5. ISC-5 still has no numeric comparison. Version 0.5.0 adds network-aware reconnection and reduces transfer overhead. The debug APK built and all 29 unit tests passed, including resumed-byte and duplicate-chunk assertions. Phase 5 network handoff and throughput acceptance remain pending real-device evidence.

ISC-10 remains open. The Kotlin formatting scan now passes with the existing rules. Detekt reports pre-existing code complexity, numeric constants, and exception handling in the remote transfer implementation.
