# Desktop setup

Needs Node 22 or later, pnpm and stable Rust.

## Linux (Mint 22, Ubuntu 24.04)

```sh
sudo apt install build-essential libwebkit2gtk-4.1-dev libgtk-3-dev librsvg2-dev libayatana-appindicator3-dev patchelf
pnpm install
pnpm dev      # run with live reload
pnpm build    # .deb and .AppImage in target/release/bundle/
```

At run time video needs `gstreamer1.0-libav` and `gstreamer1.0-plugins-good`, which the .deb pulls in. If a firewall is active, allow the app in: `sudo ufw allow 47800/tcp` and `sudo ufw allow 5353/udp`.

## Windows 10 and 11

Install the Visual Studio Build Tools with the C++ workload, then in PowerShell:

```powershell
pnpm install
pnpm --filter desktop tauri build --bundles nsis   # target\release\bundle\nsis\
```

`target\release\linkbit.exe` also runs on its own where WebView2 is installed, which is every current Windows 10 and 11. Allow the app on private networks when Windows Firewall asks. Sign the installer with your own code-signing certificate (`bundle.windows.certificateThumbprint` in `tauri.conf.json`), otherwise SmartScreen warns.

The workflow in `.github/workflows/build.yml` builds both systems.

## Data

| | Linux | Windows |
| --- | --- | --- |
| Settings, history, certificate | `~/.local/share/com.mdlink.desktop` | `%APPDATA%\com.mdlink.desktop` |
| Private key | Secret Service | Credential Manager |

## Without a window

`cargo run -p mdlink-cli -- --help` lists the options of the command-line version.
