# Remote test results

## Phase 2 — 2026-11-29

Two phones connected across different networks using the Remote Test screen. The screenshots supplied by the owner show:

| Network | Selected path | RTT |
|---|---|---:|
| Mobile data (5G) | Direct | 152 ms |
| Wi-Fi | Direct | 16 ms |

These results prove the cross-network handshake and visible path/RTT. No relay fallback, path change, transfer speed, or file verification was measured in this test.

## Phase 3 — pending device result

The one-stream transfer APK is built. The required 1 GB transfer with the receiver killed mid-transfer has not yet been observed on real phones.

1. Install the same debug APK on both phones. Put one on mobile data and the other on Wi-Fi, then open **Settings → Remote Test** on both.
2. Connect by scanning or pasting the receiver's connection code on the sender. Select a 1 GB file using **Send one file**.
3. Once the receiver shows substantial progress, force-stop the receiving app in Android Settings, then reopen its **Remote Test** screen.
4. Connect the sender to the receiver's new connection code. Select the same file again. Confirm the receiver says **Resuming** with a nonzero MB count, then wait for **Verified**.
5. Tap **Save verified file** on the receiver. Report the resume offset, final verification text, and whether the saved file opens. A sender **Receiver verified** result is also expected.
