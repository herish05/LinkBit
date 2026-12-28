# LinkBit

Your phone and computer, connected directly. Send files, see and control the phone's screen, play its videos and browse its files, over Wi-Fi or a USB cable. No account and no server.

**Platforms:** Android 10+, Linux (Mint, Ubuntu), Windows 10/11.

## Download

Website: **https://herish05.github.io/LinkBit/**

| Device | Newest version |
| --- | --- |
| Android 10+ | [LinkBit-android.apk](../../releases/latest/download/LinkBit-android.apk) |
| Linux Mint, Ubuntu | [LinkBit-linux.deb](../../releases/latest/download/LinkBit-linux.deb) |
| Other Linux | [LinkBit-linux.AppImage](../../releases/latest/download/LinkBit-linux.AppImage) |
| Windows 10/11 (untested) | [LinkBit-windows.exe](../../releases/latest/download/LinkBit-windows.exe) |

On Linux, install it with `sudo apt install ./LinkBit-linux.deb`. All versions are on the [Releases page](../../releases).

## Status

Version 0.5.1, for testing. Both engines and the Linux desktop app pass their automated tests, and the main features run on one physical phone (Android 16) over USB and Wi-Fi. **It has not run on Windows yet**, and other phones are untested. The checklist is in [docs/TESTING_GUIDE.md](docs/TESTING_GUIDE.md).

## What it does

- **Pairing** by QR code or by comparing six digits. Rename, remove, or allow a device to send without asking.
- **Share** (Instant Share): files and folders, several devices at once, drag and drop, pause and resume, automatic recovery, SHA-256 verification.
- **Mirror**: H.264 screen with sound, screenshots, full screen, and optional mouse and keyboard control.
- **Media**: play the phone's videos and music without copying them.
- **Files**: browse and download what the other device shares.
- **Hand gestures** (off until turned on; Android and Linux with X11): close your hand in front of the phone to pick up what it shows, and open it in front of the computer to drop it there. Also the other way round. Optionally wave to turn pages, and hold up two fingers to pause or play. The hand is read on the device; camera pictures are neither saved nor sent.
- **Phone camera**: ask for a photo or a scan from the computer, take it on the phone, and it is there. Scans find the page, straighten it, whiten the paper and become one PDF. All of it happens on the phone.
- **Touchpad, keyboard and slide remote**: the phone moves the mouse and types, after the computer has allowed it once.
- **Send later**: files for a device that is off leave by themselves when it returns.
- **Clipboard** text and pictures in both directions. From the computer it can go by itself. From the phone it takes one tap on a Quick Settings button, because Android does not let apps read it in the background.
- **Links**: share a page from any phone app and it opens in the computer's browser, and the other way round.
- **Notifications and calls** of the phone on the computer: answer, reply, dismiss, mute one app.
- **Music control**: see and control what the phone plays.
- **Always connected**: runs in the tray, can start at login, and the phone reconnects after a restart.
- **Find my phone**: the phone rings at full volume, even on silent.

## Quick start on Linux

```sh
sudo apt install build-essential libwebkit2gtk-4.1-dev libgtk-3-dev librsvg2-dev libayatana-appindicator3-dev patchelf
pnpm install
pnpm build                                   # target/release/bundle/deb and /appimage
cd apps/android && ./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Needs Node 22+, pnpm, stable Rust, JDK 21 and the Android SDK. Then choose **Add device** on the computer and scan the code with the phone.

## Documentation

| | |
| --- | --- |
| [Project architecture](docs/PROJECT_ARCHITECTURE.md) | Parts, boundaries, departures from the original brief |
| [System design](docs/SYSTEM_DESIGN.md) | Sessions, transfers, mirroring, storage |
| [Communication protocol](docs/COMMUNICATION_PROTOCOL.md) | Wire format |
| [Security design](docs/SECURITY_DESIGN.md) | Threats, keys, accepted risks |
| [Android](docs/ANDROID_SETUP.md), [desktop](docs/DESKTOP_SETUP.md), [USB](docs/USB_SETUP.md) | Setup, permissions, signing |
| [Development](docs/DEVELOPMENT_GUIDE.md), [testing](docs/TESTING_GUIDE.md), [releasing](docs/RELEASING.md) | Working on the code |
| [Troubleshooting](docs/TROUBLESHOOTING.md), [roadmap](docs/ROADMAP.md) | |

## Known limits

- Apps can block screen capture. Protected video and many banking apps appear black.
- USB mode needs USB debugging. USB tethering works without it.
- The touchpad needs an X11 session or Windows. Wayland does not let apps move the mouse.
- Android hands over the clipboard only while the app is on screen.
- An iPhone could share files and media in the future, but third-party apps cannot control it remotely.
