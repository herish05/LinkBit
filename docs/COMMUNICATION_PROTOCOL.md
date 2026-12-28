# Communication protocol, version 1

The reference implementations are `native/core/src/wire.rs` and `apps/android/core/.../Wire.kt`. Both are tested against `packages/protocol/vectors.json`.

## Transport

TCP port 47800 with TLS 1.3 only, no session resumption. Both sides present a self-signed P-256 certificate. A **device id** is the lowercase hex SHA-256 of that certificate in DER form. Over USB the phone dials `127.0.0.1:47810`, which adb forwards to the computer's port 47800.

mDNS service: `_mdlink._tcp`. Announcements are hints only. They never grant trust.

## Frames

    u8 kind   1 = JSON message, 2 = binary data
    u32 length, big endian
    payload

Limits: JSON 16 KiB before the peer is known to be paired and 8 MiB after, data 4 MiB. An unknown kind or an oversized frame closes the connection. JSON messages carry `"type"`. Unknown types and fields are ignored.

## Handshake

The dialler sends `HELLO {v, min_v, role, device, channel?}` and the listener answers `HELLO_OK {v, device}` or `ERROR {code, message}`. `device.id` must match the certificate. Roles:

| Role | Purpose | Paired devices only |
| --- | --- | --- |
| `pair` | Pairing | No |
| `control` | The long-lived session | Yes |
| `channel` | One bulk stream | Yes |

## Pairing

QR contents: `mdlink://pair?v=1&id=<device id>&s=<128-bit secret>&p=<port>&h=<addresses>&n=<name>`. The secret works once and for 120 s.

- **QR.** The scanner checks the certificate against `id`, then `PAIR_QR {proof}` → `PAIR_QR_OK {proof}`. Each proof is `HMAC-SHA256(secret, "mdlink-qr-v1|<side>|<scanner id>|<shower id>")` with side `scanner` or `shower`.
- **Code.** `PAIR_COMMIT` → `PAIR_NONCE` → `PAIR_REVEAL`. Both screens show six digits from `SHA-256("mdlink-sas-v1|<dialler id>|<listener id>|<dialler nonce>|<listener nonce>")`: the first 8 bytes as a big-endian integer, modulo 1,000,000. Then `PAIR_CONFIRM {accept}` goes both ways.

## Control messages

| Group | Messages |
| --- | --- |
| Session | `PING`, `PONG`, `DEVICE_STATUS`, `OPEN_CHANNEL`, `DISCONNECT`, `UNPAIR` |
| Transfers | `TRANSFER_REQUEST`, `TRANSFER_ACCEPT {offsets}`, `TRANSFER_REJECT`, `TRANSFER_PAUSE`, `TRANSFER_RESUME`, `TRANSFER_CANCEL` |
| Files | `FS_LIST` → `FS_ENTRIES`, `FS_PULL` (answered by a `TRANSFER_REQUEST` carrying the same `pull` number) |
| Media | `MEDIA_LIST` → `MEDIA_ITEMS`, `START_MEDIA_STREAM`, `STOP_MEDIA_STREAM` |
| Screen | `START_SCREEN_STREAM`, `SCREEN_STATE`, `STOP_SCREEN_STREAM`, `REMOTE_INPUT` |
| Clipboard and links | `CLIPBOARD_UPDATE`, `CLIPBOARD_IMAGE {mime, data}` (base64 of a PNG or JPEG of at most 5 MB), `OPEN_LINK {url}` (only `http` and `https`, at most 4096 characters) |
| Notifications | `NOTIFICATION {note}`, `NOTIFICATION_GONE {id}` from the phone, `NOTIFICATION_ACT {id, action, text}` to it. After connecting the phone sends `NOTIFICATION_GONE` with an empty id, then its list marked `silent` |
| Playing media | `NOW_PLAYING {media}` from the phone, `MEDIA_CONTROL {action, position_ms}` to it |
| Camera | `CAPTURE {req, kind}` to the phone, `kind` is `photo` or `scan`. It answers like `FS_PULL`: a transfer whose `pull` is `req`, or `FS_ENTRIES` with an error |
| Hand gestures | `HAND_HOLD {id, what}` to every connected device when something is grabbed; `id` 0 means it is no longer held. `HAND_TAKE {req, id}` asks for it within 30 seconds and is answered like `FS_PULL`. The first device that takes it gets it. `HAND_NEAR` says that an open hand rests in front of the sender, so the others can have their camera ready |
| Touchpad | `POINTER {action, dx, dy, text}` to the computer, `POINTER_STATE {state}` back: `allowed`, `asking`, `denied`, `unsupported`. The phone begins with `start`; anything else is dropped until the owner has allowed it. Actions: `move`, `scroll`, `down`, `up`, `click`, `right`, `text`, `key` (such as `ctrl+c`), `stop` |
| Find my phone | `RING {on}` to the phone, which answers `RING {on}` when it starts and when it stops |

## Channels

The first message states the purpose.

| Purpose | Sequence |
| --- | --- |
| Transfer | `TRANSFER_START`, then for each file `FILE_BEGIN {offset}`, data, `FILE_END {sha256}`, and finally `TRANSFER_COMPLETE`. The receiver returns a `FILE_RESULT` per file and a closing `TRANSFER_COMPLETE` |
| Media | `MEDIA_READ {item, offset, length}` → data → `MEDIA_END` |
| Thumbnail | `THUMB_READ {item}` → data |
| Screen | `SCREEN_STREAM {width, height, codec, audio}`, then data frames |
| Speed test | `PROBE_START`, data, `PROBE_END` → `PROBE_RESULT {bytes, micros}` |

Screen data frame: `u8 track (0 video, 1 audio) | u8 flags (1 = key frame) | u64 time in µs, big endian | payload`. Video is H.264 Annex B, audio is 48 kHz stereo signed 16-bit little endian.

## Compatibility

A new optional field or message type does not need a new version. A change old peers would misread raises `v`. A side refuses a peer whose `v` is below its own `min_v` with `VERSION`.
