# Connecting over USB

USB uses Android's debug bridge (adb) as a cable. Traffic inside it has the same encryption and pairing as Wi-Fi.

1. On the phone open **Settings → About phone** and tap **Build number** seven times.
2. In **Settings → System → Developer options** turn on **USB debugging**. Some brands put this menu elsewhere.
3. Install adb on the computer. Linux: `sudo apt install adb`. Windows: unpack Google's platform-tools and add the folder to `PATH`.
4. Connect a cable that carries data and accept **Allow USB debugging** on the phone.
5. Open both apps. If the devices are not paired yet, pair them as usual.

Check with `adb devices`. The phone must be listed as `device`.

| Listed as | Do this |
| --- | --- |
| nothing | Try another cable or port. On Windows install the phone maker's USB driver |
| `unauthorized` | Unlock the phone and accept the prompt. If none appears, revoke USB debugging authorisations in Developer options and reconnect |
| `no permissions` (Linux) | `sudo apt install android-sdk-platform-tools-common`, then reconnect |
| `offline` | Unplug and reconnect |

**Without USB debugging:** turn on USB tethering on the phone. The computer then sees it as a network and the app uses it like Wi-Fi.
