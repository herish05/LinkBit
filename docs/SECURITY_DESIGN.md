# Security design

## What is protected against

| Threat | Defence |
| --- | --- |
| Someone on the network reads or alters traffic | TLS 1.3 with both certificates pinned at pairing |
| A device pretends to be a paired one | Trust is tied to the certificate fingerprint. Names, addresses, mDNS and adb serials prove nothing |
| Interception during pairing | The QR carries the fingerprint and a single-use secret. Code pairing commits to a nonce first, so an attacker has one chance in a million per attempt |
| Guessing | After 5 failed attempts in a minute pairing is refused |
| Replay | TLS keys are fresh for each connection, resumption is off, and QR secrets work once |
| Hostile file names | Absolute paths, `..`, drive letters, control characters and reserved Windows names are rejected or cleaned. Received files never replace existing ones |
| Browsing outside shared folders | Paths are resolved and checked against the shared roots, links included |
| Memory exhaustion | Frame limits, 16 KiB before trust |
| A web page probing the local media server | It listens on loopback only, under a random path |
| A link that is not a web page | Both sides accept only `http` and `https` addresses without spaces, quotes or control characters. `file:`, `javascript:` and app links are dropped |
| A received program running by accident | The desktop shows executable file types in their folder and does not open them |

Files from a paired device still need approval unless auto-accept is turned on for that device. Unknown devices can never send anything.

## Keys

Android creates its key in the Keystore and it cannot leave it. The desktop key goes into Secret Service or Windows Credential Manager. If a Linux system has no keyring, the key is written to a file only the user can read. If the keyring is locked the app stops with an explanation, because a new key would break every pairing.

## Removing a device

Removing a device deletes its fingerprint, closes its sessions and tells it. It is refused from then on even if it never received the message.

## Accepted risks

- Anyone who can use an unlocked paired device can use its connection.
- Other programs running as the same desktop user can read the keyring entry and the download folder.
- USB mode needs USB debugging, which gives a computer the user approves wide access to the phone through adb itself. Turn it off when it is not needed. Wi-Fi mode does not need it.
- The accessibility service can perform gestures. For a computer it acts only while a mirroring session is running, and only for the watching device. With hand gestures on, it also takes a picture of the screen when the owner closes a hand at the camera, swipes when they wave, and opens what they drop.
- A phone can move the mouse and type on a computer only after someone at that computer allowed that phone. This is as powerful as sitting at the keyboard, so pairing alone is not enough. It can be turned off per device and ends with the pairing. A held button is released when the connection drops.
- Hand gestures are off until turned on, separately on each device. The camera is then on while another device holds something, for a few seconds while another device sees an open hand (`HAND_NEAR`; nothing is acted on or shown then), and all the time only with the second switch; the phone shows a permanent notification and closes the camera when locked. Pictures are read in memory and only 21 points of the hand reach the page that shows them. What is grabbed can be taken by any paired, connected device for 30 seconds, once. Someone else in front of the camera could make the same gesture. Android refuses pictures of private windows, and that is respected.
- Clipboard pictures are checked for type and size, and decoded with limits on their dimensions and memory.
- Photos and scans are made and processed on the phone, without a cloud service. The app's own copies are deleted after two weeks.
- With notification access, a paired computer sees the phone's notifications and can press their buttons, reply and dismiss. The user grants this in Android's settings and can turn it off in the app. They are kept in memory on the computer and never written to disk. Android 15 and later hide sign-in codes from it.
- **Copy here, paste on the phone** sends everything copied on the computer, passwords included. It is off until turned on.
- A paired phone can open web pages in the desktop browser. **Open links from the phone** in Settings makes the desktop ask first.
- A paired computer can make the phone ring at full volume for up to one minute.
- Device names and the device id are visible on the local network through mDNS.
- This design has not had an independent security audit.

The apps send no telemetry and contact no outside service.
