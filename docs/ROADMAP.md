# Roadmap

**Before a first release**
- Complete the device checklist in [TESTING_GUIDE.md](TESTING_GUIDE.md) on several phones and on Windows
- An independent look at pairing and key storage
- Signing keys for Android and Windows

**Next, towards one ecosystem**
- Phone camera as a webcam. On Linux this needs the `v4l2loopback` kernel module
- Touchpad on Wayland, through the desktop's remote input portal
- Opening a single phone app in its own window
- Hand gestures on Windows and Wayland, where reading the camera and the screen needs other code
- Grabbing the photo or link itself instead of a picture of the screen, where an app offers it

**Not possible for apps from outside Google or the phone maker**
- Turning on the phone's hotspot from the computer
- Reading sign-in codes from notifications (Android 15 and later)
- Reading the phone's clipboard without a tap
- Mirroring with the phone locked

**Next**
- USB without debugging, through Android Open Accessory
- Hardware video decoding on Linux without the MP4 step
- Mirroring with loss recovery for weak Wi-Fi
- Uploading into shared folders, not only downloading from them
- Translations

**Later**
- iOS: pairing, sharing and media work with the same protocol. System-wide mirroring needs a ReplayKit broadcast extension, and remote control of an iPhone is not possible for third-party apps
- macOS: the engine is portable. The shell needs Keychain and notarisation
- Bluetooth discovery
- Computer screen shown on the phone
