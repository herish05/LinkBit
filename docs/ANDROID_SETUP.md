# Android setup

Needs JDK 21 and the Android SDK with platform 37.1. The app runs on Android 10 (API 29) and later.

```sh
cd apps/android
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :app:assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:assembleRelease        # app/build/outputs/apk/release/
./gradlew :app:bundleRelease          # app/build/outputs/bundle/release/app-release.aab
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Signing a release

Without a key the release build is unsigned and will not install. Create a key once, back it up, and keep it out of the repository. Losing it means users cannot update.

```sh
keytool -genkeypair -v -keystore release.jks -alias mdlink -keyalg EC -groupname secp256r1 -validity 10000
```

Put the file in `apps/android` and create `apps/android/keystore.properties`. Git ignores both.

```properties
storeFile=release.jks
storePassword=…
keyAlias=mdlink
keyPassword=…
```

## Permissions

| Permission | Used for | If refused |
| --- | --- | --- |
| Camera | Scanning the pairing code | Pair with the six-digit code |
| Notifications | Transfer progress and requests | Requests appear only inside the app |
| Photos, videos, music | Listing media for the computer | Those lists stay empty. Sending picked files still works |
| Microphone | Android requires it to capture playback audio. The microphone itself is not recorded | Mirroring without sound |
| Screen capture | Mirroring, asked every time | No mirroring |
| Accessibility service | Control from the computer, off by default | View only |
| Foreground service, wake lock, network | Keeping the connection alive | Granted at install |

## Platform limits

- While the app is on screen, mirroring, transferring or streaming, it asks Android to keep Wi-Fi fully awake. Android honours this only while the screen is on, so wireless replies are slower when the phone is locked.
- Apps can block capture. Banking apps and protected video appear black.
- Android lets an app read the clipboard only while it is on screen.
- Scoped storage hides other apps' private files. Share folders with the folder picker.
- Some makers stop background apps. Exclude this one from battery optimisation if the connection drops when the screen is off.
