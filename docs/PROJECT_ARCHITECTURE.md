# Project architecture

Two peers, no server. The phone and the computer each run an engine that speaks one protocol over mutually authenticated TLS 1.3. USB and Wi-Fi differ only in how the TCP connection is reached.

```
 Android app (Kotlin)                          Desktop app (Tauri 2)
 ┌────────────────────────────┐                ┌────────────────────────────┐
 │ Compose UI                 │                │ React UI (system webview)  │
 │ LinkService, ScreenService │                │   │ commands      ▲ events │
 │ Files, Discovery, Data     │                │ src-tauri (thin shell)     │
 │ core: Wire Pairing Tls     │   TLS 1.3 over │ mdlink-core (Rust engine)  │
 │       Host Node Transfers  │◄──TCP/IP or ──►│   node transfer media      │
 └────────────────────────────┘   adb reverse  │   pairing share discovery  │
                                               └────────────────────────────┘
```

## Layout

| Path | Contents |
| --- | --- |
| `native/core` | The desktop engine: protocol, pairing, transfers, discovery, adb, storage, loopback media server |
| `native/cli` | `mdlink`, the same engine without a window. Used for scripting and the interop tests |
| `native/hand` | Reads hands and gestures from camera pictures, with the networks it needs |
| `apps/desktop/src` | React UI |
| `apps/desktop/src-tauri` | Window, dialogs, clipboard, keyring, packaging |
| `apps/android/core` | The phone engine as plain JVM Kotlin, so it is tested on a computer against the real Rust engine |
| `apps/android/app` | Android services, storage access, UI |
| `packages/protocol` | Test vectors both engines must satisfy |
| `packages/design-tokens` | Name, colours and radii for both apps |
| `packages/shared-types` | TypeScript types for the engine's JSON |
| `scripts` | Generators for vectors, theme files and icons |

## Boundaries

- The engines know nothing about user interfaces. The desktop UI reaches the engine through one function, `api::call(command, arguments)`, and one event stream.
- `apps/android/core` has no Android imports. Everything the platform provides arrives through the `Host` interface.
- The webview has no file system or shell access. It can only call the commands listed in `src-tauri/src/main.rs`.

## Where this departs from the original brief

| Brief | Built | Why |
| --- | --- | --- |
| WebRTC mirroring, WebSocket signalling | H.264 and PCM over the existing TLS channel | One pinned, authenticated transport covers everything, including USB. The Linux system webview cannot be relied on for WebRTC. The cost: TCP has no loss concealment, so weak Wi-Fi shows as delay |
| libmpv | The webview's `<video>`, or VLC/mpv for other formats | Avoids bundling a second media stack |
| QUIC | TCP | Not needed on a local link, and it cannot pass through `adb reverse` |
| BLE discovery | mDNS, QR addresses, USB | They cover both supported platforms. See the roadmap |
| Optional backend | None | No feature needs one |

## Dependencies

Rust: tokio, rustls (ring), rcgen, rusqlite (bundled SQLite), mdns-sd, serde, sha2, hmac. The hand reader uses tract, which runs its two MediaPipe networks without native libraries; on Android LiteRT runs the same networks. ML Kit and the MediaPipe library were not used because they can report usage to Google. The Tauri shell adds the dialog, opener, clipboard and single-instance plugins and `keyring`. UI: React, Zustand, Tailwind, Lucide, Motion, qrcode. Android: Compose, Room, DataStore, CameraX, ZXing. Exact versions are in `Cargo.lock`, `pnpm-lock.yaml` and the Gradle files.
