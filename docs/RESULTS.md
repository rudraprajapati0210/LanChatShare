# Remote test results

## Phase 2 — 2026-11-29

Two phones connected across different networks using the Remote Test screen. The screenshots supplied by the owner show:

| Network | Selected path | RTT |
|---|---|---:|
| Mobile data (5G) | Direct | 152 ms |
| Wi-Fi | Direct | 16 ms |

These results prove the cross-network handshake and visible path/RTT. No relay fallback, path change, transfer speed, or file verification was measured in this test.

## Phase 3 — owner-reported success, 2026-11-30

The first 0.3.1 build disconnected when leaving Remote Test and did not resume. The 0.3.2 build moved the session to a foreground service and persisted the outgoing file. On 2026-11-30 the owner reported Phase 3 successful and said transfer speed was a little low. No numeric throughput, file size, or hash result was supplied, so those measurements remain unrecorded.

## Phase 4 — 1 GB pass reported, 2026-12-14

The owner reported that the 1 GB transfer passed and described the speed as acceptable but not particularly fast. No MB/s, stream count, network setup or interruption result was supplied for that run. The report advances the work to Phase 5. The detailed settings comparison below remains unmeasured.

Build 0.4.0 exposes **Benchmark controls** in Settings → Remote Test. Every run gets a fresh transfer ID, so repeating the same generated file measures the network again. The generated payload is deleted on the receiver after SHA-256 verification.

1. Install the same 0.4.0 debug APK on both phones and connect them in Remote Test.
2. Open **Benchmark controls**. Use 2 MB chunks and a 10 MB run once to confirm both screens show **Verified**.
3. Choose **1000 MB**. Run the same network setup with 1, 2, 4, then 8 streams. Record the receiver's average and peak MB/s, path type and RTT for each. Each mobile-data run uses roughly 1 GB of data.
4. Repeat the winning stream count on same Wi-Fi, Wi-Fi to mobile data, and both on mobile data. Toggle airplane mode and restart the receiving app mid-transfer in separate runs; record whether the bitmap resumes and the final SHA-256 verifies.
5. If a direct and relayed path are both available, record the same 1000 MB run on each. A custom relay is optional; do not infer relay speed from a direct run.

| Setup | Streams | Chunk size | Path | RTT | Average MB/s | Peak MB/s | Verified / resumed |
|---|---:|---:|---|---:|---:|---:|---|
| Same Wi-Fi | 1 | 2 MB | pending | pending | pending | pending | pending |
| Same Wi-Fi | 2 | 2 MB | pending | pending | pending | pending | pending |
| Same Wi-Fi | 4 | 2 MB | pending | pending | pending | pending | pending |
| Same Wi-Fi | 8 | 2 MB | pending | pending | pending | pending | pending |
| Wi-Fi to mobile data | winning count | 2 MB | pending | pending | pending | pending | pending |
| Both on mobile data | winning count | 2 MB | pending | pending | pending | pending | pending |
| Airplane-mode toggle | winning count | 2 MB | pending | pending | pending | pending | pending |
| Receiver restart | winning count | 2 MB | pending | pending | pending | pending | pending |
| Relayed, if observed | winning count | 2 MB | pending | pending | pending | pending | pending |

## Phase 5 — network handoff validation pending

With 0.5.0 on both phones, start a transfer and let several chunks arrive. For one run switch Wi-Fi to mobile data during the transfer. For another, enable airplane mode mid-transfer and disable it after a brief interruption. Record whether the transfer continues automatically and finishes with a matching SHA-256. Compare 0.4.0 and 0.5.0 on the same 1 GB payload, path and settings before attributing a speed difference to the new build.
