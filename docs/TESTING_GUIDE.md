# Testing guide

## Automated

| Command | Covers |
| --- | --- |
| `cargo test` | Framing, pairing cryptography, file names, link choice, shared folders, and full pairings and transfers between two engines: pause, resume, restart, corruption, hostile input |
| `cd apps/android && ./gradlew :core:test` | The phone engine alone and against the real desktop engine: pairing, transfers, crash recovery, media ranges, browsing, clipboard, mirroring data. Run `cargo build` first, and keep 1 GB of disk free: on a full disk these tests fail at random |
| `cargo test --release -p mdlink-hand` | Hands in sample pictures, and gestures from `packages/protocol/gestures.json`, which the phone engine also runs |
| `cargo test --release -p linkbit webcam -- --ignored --nocapture` | The webcam delivers pictures. It is on for two seconds; nothing is saved |
| `pnpm test` | Formatting, stream parsing, the MP4 writer |
| `cargo test --release -p mdlink-core --test transfer -- --ignored --nocapture` | Throughput between two engines on one computer |

The benchmark includes disk writes. To measure the protocol without the disk on Linux, put `TMPDIR=/dev/shm` in front. Neither figure predicts Wi-Fi or USB speed.

### Camera and scanner on a phone

Unlock the phone, open its home screen and connect it over USB. The test takes one photo and scans two pages by pressing the real buttons, then deletes them. It sends nothing. It also reads the sample hands. Add `-e quiet 1` to leave out the camera, so no screen opens.

```sh
cd apps/android
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w com.mdlink.app.test/com.mdlink.app.PhoneCheck
adb uninstall com.mdlink.app.test
```

Afterwards open LinkBit once, because the test stops it.

## Measured on the development laptop

8 cores, Kingston UV100 SSD that was 97% full, 512 MB of random data, December 2026.

| Test | Result |
| --- | --- |
| Engine to engine, files in memory | 199, 204, 200 MB/s |
| Engine to engine, files on the SSD | 30–90 MB/s |
| The SSD alone, same kind of data | 43–94 MB/s |
| Mirror decoding of a 30 fps test feed, with a rotation | 28–32 fps, no dropped frames |
| 1080p30 H.264 in the desktop app | 120 of 120 frames in 4 s, seek in 365 ms |

Wi-Fi and USB speed, mirroring latency and battery use have not been measured yet.

## On a real phone

Use a physical phone with [USB debugging](USB_SETUP.md). Install with `adb install -r apps/android/app/build/outputs/apk/debug/app-debug.apk` and keep `adb logcat --pid=$(adb shell pidof com.mdlink.app)` open. For each step note the phone model, Android version and result.

**A. Pairing**
1. Desktop: Add device. Phone: Add → Scan code. Both show the other as connected.
2. Remove the device on one side. The other side loses the connection and cannot return.
3. Pair with the six-digit code. Then try again and answer "no" on one side. Nothing is paired.
4. Restart both apps. They reconnect without help.

**B and C. Sharing in both directions**
1. Send a photo, then several files, then a folder. Compare `sha256sum` on both sides.
2. Send a file over 4 GB. Pause and resume it from each side.
3. During a transfer turn Wi-Fi off for 20 s, then on. It continues from where it stopped.
4. During a transfer force-stop the phone app and open it again.
5. Send the same file twice. Both copies exist.
6. Decline a request. Nothing is saved.
7. Fill the phone's storage. The error names the missing space.

**D. Mirroring**
1. Start it from the desktop and accept the Android prompt. Then decline the prompt once.
2. Rotate the phone. The picture follows.
3. Play a YouTube video or a game with sound.
4. Turn on the accessibility service. Tap, swipe, type, and use Back and Home.
5. Film the phone and monitor together at 60 fps or more. Count the frames between them for the latency.
6. Lock the phone. Stop from the notification.

**E. Media**
1. Play a long video, seek to the end and back, close it and resume.
2. Play music. Open an MKV or HEVC file in VLC or mpv.

**F. USB**
1. Connect the cable with Wi-Fi off on the phone. The desktop shows USB.
2. Use **Measure speed** over USB and over Wi-Fi.
3. Pull the cable during a transfer with Wi-Fi on. It continues over Wi-Fi.

**Denied permissions.** Refuse camera, notifications, media and microphone one at a time. The app stays usable and says what is missing.

**Sleep.** Leave the phone locked for 30 minutes, then send it a file.

### Links, ringing and shortcuts

1. In the phone's browser choose Share, then LinkBit, then **Open on** the computer. The page opens there.
2. On the desktop, open **Share**, paste an address and choose **Open on phone**, once with the phone app open and once with it closed. When it is closed, a notification opens the page.
3. Put the phone on silent. Choose **Find my phone** on the desktop. It rings and vibrates. Stop it from the notification, from the app and from the desktop, and check that the alarm volume is back to its old value.
4. Hold the app icon and try the three shortcuts.

### Hand gestures

1. On the phone, open **Hand gestures** on Home, turn it on and finish the steps it asks for. On the computer choose **Set up hand gestures**. Use **Try it** on both.
2. Open a photo in the gallery. Show an open hand to the phone, close it. The picture shrinks into the message. Before that, a hint must appear and follow the hand. Within 30 seconds hold an open hand still in front of the webcam. The picture opens on the computer.
3. Check that the webcam light is off while no hand is in front of the phone, comes on when the phone sees an open hand, and goes off a few seconds after the drop.
4. Turn on **Also grab from this computer** and do it the other way round.
5. Grab in a banking app. A message says that the app does not allow it, or the picture is black.
6. Turn on **Wave and pause** and try it in the gallery, a video and a presentation.
7. Use the phone normally for ten minutes with everything on, and note false grabs and the battery used.
8. Lock the phone: the green camera dot must go. Take a photo with LinkBit's own camera while gestures are on.

### Working as one

1. Turn on **Notifications on your computer** on the phone. Let someone send a message. It appears once on the desktop. Reply from there. Dismiss it, and it leaves the phone too.
2. Have someone call. Answer and decline from the desktop, and check that the card leaves when the call ends.
3. Play music, then pause, skip and seek from the desktop.
4. Close the desktop window, repeat step 1, and accept a file from the notification.
5. Restart the phone and unlock it. It connects without opening the app. Leave it locked for an hour and check that a message still arrives.
6. Add **Copy to computer** to Quick Settings, copy text in another app and tap it.
7. Choose **Take a photo** on the computer's Home, once with the phone app open and once with it closed (tap the notification). The picture arrives without a second question. Cancel once on the phone; the computer says so.
8. Choose **Scan a page**. Check the found corners on a dark and on a light table, drag one, add a second page, send. Open the PDF.
9. Open **Touchpad** on the phone and allow it on the computer. Try moving, tapping, scrolling, the right button, dragging a window, typing with word suggestions, and **Slides** in a presentation. Switch the app off while dragging: the button must be released.
10. Take a screenshot on the computer with **Copy here, paste on the phone** on, and paste it into a phone chat. Copy a picture on the phone, tap **Copy to computer**, and paste it on the computer.
11. Turn the phone app off, send it a file, turn it on again. The file arrives. Repeat in the other direction.
