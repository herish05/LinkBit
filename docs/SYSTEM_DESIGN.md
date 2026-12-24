# System design

## Sessions

Each pair of devices keeps one control session per reachable transport. Either side can dial. A ping goes out every 5 s and a session is dropped after 16 s of silence. When a device can be reached more than one way, each candidate is scored:

    measured bytes per second × 0.75^(recent drops) / (1 + round trip / 200 ms)

USB gets a higher starting guess than the network, but any measurement replaces it, so a USB 2 cable loses to fast Wi-Fi. Transfers above 64 MB measure unmeasured links first.

Bulk data uses separate connections called channels. The side that dialled the session always dials the channels too, because a phone behind `adb reverse` or a firewall cannot be dialled.

## Transfers

```
Incoming ─accept→ Waiting → Active → Done
   └─reject→ Rejected   │      ├─pause→ Paused ─resume→ Waiting
                        │      ├─link lost→ Interrupted ─retry→ Waiting
                        └──────┴─→ Cancelled | Failed
```

- The receiver decides where to resume. It answers a request with the bytes it already holds for each file, or −1 for finished files.
- Partial data lives in `<downloads>/.mdlink-partial/<transfer>/<index>` on the desktop, so it survives a crash or restart.
- SHA-256 covers the whole file, including the part received before an interruption. A mismatch deletes that file's partial data and sends it again.
- Finished files are moved into place under a free name. Nothing is overwritten.
- Up to 5 retries without progress, then the transfer fails with a reason.
- The speed shown is bytes moved over a sliding window. There is no estimate when nothing has moved.

## Mirroring

`MediaProjection → MediaCodec (H.264) → channel → loopback HTTP → webview canvas`. The desktop asks, and Android shows its own consent dialog every time. Where the webview offers WebCodecs for H.264 it is used directly. Some WebKitGTK setups do not, and there each frame is wrapped as a fragmented MP4 and decoded by a `<video>`. Rotation starts a new codec configuration in the same stream. When the viewer falls behind, frames are dropped up to the next key frame.

Audio needs Android 10 and is limited to apps that allow capture. Remote input goes through an accessibility service the user must enable, and is accepted only from the device that is currently watching.

## Media

The desktop runs an HTTP server on 127.0.0.1 with an unguessable path. It turns the player's `Range` requests into `MEDIA_READ` channels, so seeking reads only what is needed and nothing is copied to disk first.

## Storage

| Data | Desktop | Android |
| --- | --- | --- |
| Private key | OS keyring, or a file readable only by the user when there is none | Android Keystore, not exportable |
| Paired devices, history | SQLite | Room |
| Settings | SQLite | DataStore |
