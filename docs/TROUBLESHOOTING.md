# Troubleshooting

| Problem | Try |
| --- | --- |
| The other device does not appear | Both on the same network, both apps open. Guest and office Wi-Fi often block devices from seeing each other. Use the phone's hotspot or USB. Pairing by QR works without discovery |
| "Cannot be reached" after scanning | Allow port 47800 through the computer's firewall. A VPN on either side can also hide the local network |
| The code expired | Codes last two minutes and work once. A new one appears by itself |
| "Too many attempts" | Wait a minute |
| The phone disconnects when its screen is off | Exclude the app from battery optimisation |
| A transfer stops | It continues when the device returns. If it was paused, press Resume |
| Transfers are slow | Use **Measure speed** on the device page. Prefer 5 GHz Wi-Fi or a USB 3 cable. Phones with a USB 2 port reach roughly 30–40 MB/s by cable |
| Mirroring is black in Netflix, Chaupal, Prime Video or a banking app | The app forbids screen capture and Android enforces it. Watch it in the computer's browser with the same account, or use the app's own Cast button |
| Mirroring stops when the phone locks | Android ends screen capture at the lock screen. The app keeps the screen on while mirroring, so this happens only when the power button is pressed |
| Mirroring has no sound | Needs Android 10, the microphone permission, and an app that allows capture |
| Clicks do nothing while mirroring | Turn on the accessibility service in the phone app's settings |
| No picture on Linux | `sudo apt install gstreamer1.0-libav gstreamer1.0-plugins-good` |
| Blank window on Linux | Start with `WEBKIT_DISABLE_DMABUF_RENDERER=1` |
| The first video takes a few seconds to start on Linux | The media libraries load once per start: about 1 s with the .deb, up to 4 s with the AppImage |
| A video does not play | Choose **Open in VLC or mpv**. The built-in player lacks some formats |
| "The keyring is locked" | Log in to the desktop normally or unlock it in Passwords and Keys, then start the app again |
| The hand is not seen | Use light from the front, keep the whole hand in the picture about 30 to 60 cm away, and hold it open and still for half a second before closing it. **Try it** in the settings shows what is read |
| Nothing happens when the hand closes at the phone | Turn on **Control from computer** in Android’s accessibility settings, and open LinkBit once after restarting the phone: Android gives the camera only to an app that was opened |
| A hand gesture is missed | The hint “I see your hand” must appear first. Without it, hold the hand 30 to 50 cm away, whole and well lit. To see what the phone reads (numbers only): `adb shell setprop log.tag.LinkBitHand DEBUG`, then `adb logcat -s LinkBitHand` |
| A video call cannot use the webcam | Turn off **Also grab from this computer** |
| A dark box surrounds the hand message | Turn on the compositor of the desktop, in Mint’s Window Manager Tweaks |
| The port is in use | Another copy is running, perhaps `mdlink` |

For USB see [USB_SETUP.md](USB_SETUP.md).
