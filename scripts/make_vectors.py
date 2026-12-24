#!/usr/bin/env python3
"""Regenerates packages/protocol/vectors.json, the fixtures both the Rust and
Kotlin implementations are tested against. Independent of both on purpose."""
import hashlib, hmac, json, pathlib

a, b, secret, na, nb = "aa" * 32, "bb" * 32, "0123456789abcdef" * 2, "11" * 32, "22" * 32
sha = lambda s: hashlib.sha256(s.encode())
proof = lambda side: hmac.new(secret.encode(), f"mdlink-qr-v1|{side}|{a}|{b}".encode(), "sha256").hexdigest()
dev = {"id": a, "name": "Pixel ✓", "kind": "phone", "os": "Android 16"}
item = {"id": "video:42", "name": "Lake.mp4", "mime": "video/mp4", "size": 5000000000,
        "duration_ms": 138000, "width": 3840, "height": 2160, "modified": 1766000000000}
vectors = {
    "crypto": {
        "a": a, "b": b, "secret": secret, "nonce_a": na, "nonce_b": nb,
        "qr_scanner": proof("scanner"), "qr_shower": proof("shower"),
        "commit_a": sha(f"mdlink-commit-v1|{na}").hexdigest(),
        "sas": f"{int.from_bytes(sha(f'mdlink-sas-v1|{a}|{b}|{na}|{nb}').digest()[:8], 'big') % 1_000_000:06d}",
    },
    "messages": [
        {"type": "HELLO", "v": 1, "min_v": 1, "role": "control", "device": dev},
        {"type": "HELLO", "v": 1, "min_v": 1, "role": "channel", "device": dev, "channel": "c1"},
        {"type": "HELLO_OK", "v": 1, "device": dev},
        {"type": "ERROR", "code": "NOT_TRUSTED", "message": "nope"},
        {"type": "PAIR_QR", "proof": "x"},
        {"type": "PAIR_CONFIRM", "accept": True},
        {"type": "PING", "t": 9007199254740993},
        {"type": "UNPAIR"},
        {"type": "DEVICE_STATUS", "battery": 80, "charging": False, "free_bytes": 123456789012, "remote_input": True},
        {"type": "OPEN_CHANNEL", "channel": "c1"},
        {"type": "TRANSFER_REQUEST", "id": "t1", "files": [{"name": "Trip/día.jpg", "size": 5000000000}], "resume": False},
        {"type": "TRANSFER_REQUEST", "id": "t1", "files": [], "resume": True, "pull": 7},
        {"type": "TRANSFER_ACCEPT", "id": "t1", "offsets": [0, -1, 5000000000]},
        {"type": "OPEN_LINK", "url": "https://example.org/a?b=1"},
        {"type": "RING", "on": True},
        {"type": "CLIPBOARD_IMAGE", "mime": "image/png", "data": "iVBORw0KGgo="},
        {"type": "CAPTURE", "req": 9, "kind": "scan"},
        {"type": "POINTER", "action": "move", "dx": 1.5, "dy": -2.25, "text": ""},
        {"type": "POINTER_STATE", "state": "asking"},
        {"type": "NOTIFICATION", "note": {"id": "0|a|1", "app": "Chat ✓", "package": "a.b", "title": "Asha", "text": "Hi", "time": 1766000000000, "icon": "aGk=",
                                          "actions": [{"title": "Reply", "reply": True}, {"title": "Mark as read", "reply": False}], "call": False, "silent": True}},
        {"type": "NOTIFICATION_GONE", "id": ""},
        {"type": "NOTIFICATION_ACT", "id": "0|a|1", "action": -1, "text": ""},
        {"type": "NOW_PLAYING", "media": {"app": "Music", "title": "T", "artist": "A", "playing": True, "position_ms": 1, "duration_ms": 200000}},
        {"type": "MEDIA_CONTROL", "action": "seek", "position_ms": 5000},
        {"type": "FS_LIST", "req": 1, "path": ""},
        {"type": "FS_ENTRIES", "req": 1, "entries": [{"name": "a", "path": "0/a", "dir": True, "size": 0, "modified": 0}]},
        {"type": "FS_PULL", "req": 2, "paths": ["0/a"]},
        {"type": "MEDIA_LIST", "req": 3, "kind": "video", "query": "", "offset": 0, "limit": 60},
        {"type": "MEDIA_ITEMS", "req": 3, "items": [item], "total": 1},
        {"type": "START_MEDIA_STREAM", "item": item},
        {"type": "START_SCREEN_STREAM", "max_size": 1280, "fps": 60, "bitrate": 8000000, "audio": True},
        {"type": "SCREEN_STATE", "state": "live", "detail": ""},
        {"type": "FILE_BEGIN", "index": 0, "offset": 5000000000},
        {"type": "FILE_RESULT", "index": 0, "ok": False, "error": "checksum"},
        {"type": "MEDIA_READ", "item": "video:42", "offset": 4999999999, "length": 1},
        {"type": "SCREEN_STREAM", "width": 1080, "height": 2400, "codec": "h264", "audio": False},
        {"type": "PROBE_RESULT", "bytes": 1, "micros": 2},
    ],
}
out = pathlib.Path(__file__).parent.parent / "packages/protocol/vectors.json"
out.write_text(json.dumps(vectors, indent=1, ensure_ascii=False) + "\n")
