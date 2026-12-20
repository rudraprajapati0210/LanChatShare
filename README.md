<img src="design/lanchatshare-128.png" width="72" height="72" alt="Two overlapping speech bubbles">

# LanChatShare

[![Android CI](https://github.com/rudraprajapati0210/LanChatShare/actions/workflows/android.yml/badge.svg)](https://github.com/rudraprajapati0210/LanChatShare/actions/workflows/android.yml)
[![Licence: MIT](https://img.shields.io/badge/licence-MIT-006457)](LICENSE)
![Android 11 and newer](https://img.shields.io/badge/Android-11%2B-006457)

LanChatShare lets nearby Android phones chat and share files over Wi-Fi or a hotspot, even with mobile data off. The **0.5.0 debug build** also includes an experimental **Remote Test** screen for file transfers between phones on different internet connections.

[Download the debug prerelease](https://github.com/rudraprajapati0210/LanChatShare/releases) · [Two-phone checklist](docs/TWO_PHONE_CHECKLIST.md) · [Security](SECURITY.md)

## Development status

**Phase 5 of 14 is in progress.** The debug build has automatic reconnection and resumes from chunks the receiver already verified. It also reuses transfer buffers and reduces progress-update overhead. The speed gain and recovery after switching from Wi-Fi to mobile data or toggling airplane mode still need two-phone measurements.

| Phase | Status |
|---|---|
| 1. LAN architecture review | Complete |
| 2. Remote connection | Direct connections observed on Wi-Fi and mobile data |
| 3. Remote files | Single-stream transfer, background service and resume tested on phones |
| 4. Parallel transfers | A 1 GB transfer passed on phones. The benchmark compares 1, 2, 4 or 8 streams. |
| 5. Network changes | Recovery code is in 0.5.0. Device handoff tests are pending. |

[Full roadmap](docs/APP_SPEC.md) · [Test results](docs/RESULTS.md)

## What you can do

- Set a display name once. DataStore remembers it, and Settings lets you change it.
- Find a phone over Bluetooth, compare the pairing code, then open a one-to-one conversation. Messages queue locally until the other phone saves them.
- Send an image in chat or open **Share files**. Transfers resume at verified offsets and check the final file hash. The Library indexes sent and received items by category, contact and date.
- Reply or mark messages read from notifications. Enable **Stay reachable** to receive messages while the app is in the background.
- Choose a palette, dark or AMOLED mode, a conversation wallpaper and reduced motion. Chat uses grouped bubbles and the Share hub uses Material 3 Expressive motion.

## How LAN mode works

```mermaid
sequenceDiagram
    participant A as Your phone
    participant B as Paired phone
    A<<->>B: Bluetooth discovery and identity verification
    A<<->>B: Pinned TLS over local Wi-Fi or hotspot
    A->>B: Chat over WebSocket
    B-->>A: Receipt after saving
    B->>A: Request verified file ranges over HTTPS
    B-->>A: Receipt after final SHA-256 check
```

TLS terminates on the paired phones. Chat and file bytes travel over Wi-Fi. Pairing identity keys authorize separate TLS keys so a certificate can rotate while the peer remains trusted. [Protocol](docs/PROTOCOL.md) · [Architecture](docs/ARCHITECTURE.md)

## Screenshots

| Share hub | Appearance |
|---|---|
| <img src="docs/screenshots/share.png" alt="Share hub with nearby recipients and transfers" width="240"> | <img src="docs/screenshots/appearance.png" alt="Appearance settings with a live chat preview" width="240"> |

| Planned screenshot | Capture |
|---|---|
| Conversation | A verified peer, an image and its delivery receipt |
| Transfers | A large file resuming after reconnect |

[How to contribute screenshots](docs/screenshots/README.md) · [Design system](DESIGN.md)

## Build and run

Install Git, JDK 25 (the build verification environment), Android SDK Platform 37.1 and Build Tools 36.0.0. Set `JAVA_HOME` and `ANDROID_HOME`, or select the SDK in Android Studio. Gradle downloads dependencies on the first build.

```sh
git clone https://github.com/rudraprajapati0210/LanChatShare.git
cd LanChatShare
./gradlew :app:assembleDebug testDebugUnitTest lintDebug
```

In Windows PowerShell use `.\gradlew.bat :app:assembleDebug testDebugUnitTest lintDebug`. Install `app/build/outputs/apk/debug/app-debug.apk` on both phones. Use the same signing key for updates. A local or CI debug APK signed with another key cannot update an existing install. Clearing app data removes history and pairing.

## Pair and test on two phones

1. Connect both phones to the same Wi-Fi. For a hotspot test, enable the hotspot on one phone and join it from the other. Keep mobile data off.
2. Open **Nearby** on both phones and allow the requested permissions. Compare the displayed code and confirm on both. In **Chats**, send a message and wait for its delivery receipt.
3. Open **Share files**, send a large file, and accept it. Disconnect and rejoin during transfer. Check the saved file and receipt. Swap hotspot hosts and repeat.
4. Enable **Stay reachable**, lock one phone, and send it another message. Check the notification, inline reply and transfer progress. [Full acceptance checklist](docs/TWO_PHONE_CHECKLIST.md)

## Send a file over the internet

Install the same debug build on both phones. Open **Settings → Remote Test → Open** on each phone. Scan the other phone’s QR code or paste its connection code, then connect and choose **Send file remotely**. The screen shows the direct or relayed path, progress and the final SHA-256 result. Benchmark controls let you choose file size, chunk size and stream count. Remote Test uses internet data and can use an iroh relay when a direct connection is unavailable.

## Permissions and troubleshooting

| When | Why |
|---|---|
| Discovering and pairing | Android 12+ asks for nearby Bluetooth permissions. Older versions require location permission and may require Location services for scanning. Turn Bluetooth on and open Nearby on both phones. |
| Connecting and sharing | Nearby Wi-Fi permission allows direct-network setup on Android 13+. Approve local-network access when Android requests it. Android's internet socket permission also covers ordinary LAN sockets. |
| Running in the background | Foreground service and power permissions support an active transfer. Android 13+ notification permission enables alerts and their actions. Check Settings → Diagnostics if either phone stops receiving. |
| Picking media or documents | The system picker grants access to the items you choose. |

If discovery works but chat cannot connect, guest Wi-Fi or router client isolation may block traffic between devices. Try a private router network or a phone hotspot. Hotspot discovery, band selection, system confirmation and simultaneous infrastructure Wi-Fi vary by phone. Turbo is opt-in pending more physical measurements.

Samsung, Xiaomi, Oppo and Vivo battery managers may restrict background work. Use Settings → Diagnostics and the in-app battery guide to check app-specific background permission, sleeping-app lists or autostart on the affected phone. Offline delivery has no push service: if Android stops the listener, incoming messages stay queued at the sender until reconnection.

## Measure a slow transfer

On both phones open Settings → Diagnostics → Transfer benchmark. Compare a 100 MB file on the same route, in the same direction, with the debug TCP and pinned-TLS memory tests. Export both reports. A Wi-Fi link rate and a verified file throughput measure different things. [Step-by-step procedure](docs/FIELD_GUIDE.md#measure-a-slow-transfer) · [Measured results and limitations](docs/BENCHMARKS.md)

## Roadmap and credits

Phase 6 is the checkpoint for reviewing the remote transfer measurements and deciding whether to continue with public-mode accounts, contacts and chat. LAN testing across routers, hotspots and phone manufacturers remains part of the project.

Built with Kotlin, Jetpack Compose, Material 3, Room, DataStore and Ktor. The original **Back & forth** mark is included as [SVG](design/lanchatshare.svg). Project source is available under the [MIT licence](LICENSE). Dependencies retain their own licences. [Contributing](CONTRIBUTING.md) · [Changelog](CHANGELOG.md)
