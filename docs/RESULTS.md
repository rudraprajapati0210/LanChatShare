# Remote test results

## Phase 2 — 2026-11-29

Two phones connected across different networks using the Remote Test screen. The screenshots supplied by the owner show:

| Network | Selected path | RTT |
|---|---|---:|
| Mobile data (5G) | Direct | 152 ms |
| Wi-Fi | Direct | 16 ms |

These results prove the cross-network handshake and visible path/RTT. No relay fallback, path change, transfer speed, or file verification was measured in this test.

## Phase 3 — pending device result

Owner result on 2026-11-29: remote connection speed was acceptable, but leaving Remote Test for Appearance disconnected the phones and stopped the transfer. Reconnecting did not resume it. No measured throughput or completed verified file was supplied. The required 1 GB kill-and-resume result remains open.

1. Install the same version 0.3.2 debug APK on both phones. Put one on mobile data and the other on Wi-Fi, then open **Settings → Remote Test** on both.
2. Connect by scanning or pasting the receiver's connection code on the sender. Select a 1 GB file using **Send file remotely**.
3. While bytes are moving, navigate to Appearance, press Home, and lock both phones briefly. Return and confirm the same transfer progressed without selecting the file again.
4. Once the receiver shows substantial progress in a second attempt, force-stop the receiving app in Android Settings, then reopen **Remote Test**. The sender's saved file should retry automatically when the link returns; confirm **Resuming** starts above zero without selecting the file again.
5. Wait for **Verified**, then tap **Save verified file** on the receiver. Report the resume offset, final verification text, and whether the saved file opens. A sender **Receiver verified** result is also expected.
