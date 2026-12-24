# Releasing

1. Set the new version in `Cargo.toml`, `apps/desktop/src-tauri/tauri.conf.json` and `apps/android/app/build.gradle.kts` (there also raise `versionCode`).
2. Update `docs/RELEASE_NOTES.md`, commit and push.
3. Tag it and push the tag:

   ```sh
   git tag v0.5.1 && git push origin v0.5.1
   ```

GitHub then builds the Linux, Windows and Android files and puts them on the Releases page.

## The Android key

Android installs an update only when it is signed with the same key as the version on the phone. Test versions use the key in `~/.android/debug.keystore`, and GitHub needs the same one:

1. Run `base64 -w0 ~/.android/debug.keystore` and copy the output.
2. On GitHub open **Settings → Secrets and variables → Actions → New repository secret**. Name it `ANDROID_TEST_KEYSTORE` and paste.

Copy the same file to `~/.android/` on every computer that builds the app. Never commit it. For a store release, create a separate key as described in [Android setup](ANDROID_SETUP.md).
