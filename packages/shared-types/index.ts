/** JSON shapes produced by native/core. Field names match the Rust structs. */

export interface DeviceInfo { id: string; name: string; kind: "phone" | "desktop"; os: string }

export interface Link {
  transport: "usb" | "network";
  address: string;
  rtt_ms: number | null;
  /** Measured bytes per second; null until something was measured. */
  bps: number | null;
}

export interface PeerStatus {
  battery: number | null;
  charging: boolean | null;
  free_bytes: number | null;
  remote_input: boolean;
}

export interface Device extends DeviceInfo {
  alias: string | null;
  paired_at: number;
  last_seen: number;
  auto_accept: boolean;
  links: Link[];
  status: PeerStatus | null;
}

export interface UsbDevice { serial: string; state: "ready" | "unauthorized" | "offline" | "error"; detail: string }

export interface Snapshot {
  me: DeviceInfo;
  addresses: string[];
  port: number;
  devices: Device[];
  nearby: DeviceInfo[];
  usb: { adb_available: boolean; devices: UsbDevice[] };
}

export type TransferState =
  | "waiting" | "incoming" | "active" | "paused" | "interrupted" | "done" | "rejected" | "cancelled" | "failed";

export interface Transfer {
  id: string;
  peer: string;
  peer_name: string;
  outgoing: boolean;
  state: TransferState;
  name: string;
  files: number;
  files_done: number;
  total: number;
  done: number;
  bps: number;
  error_code: string | null;
  error: string | null;
  path: string | null;
  created: number;
  /** The download request this answers. */
  pull: number | null;
}

export interface FsEntry { name: string; path: string; dir: boolean; size: number; modified: number; thumb?: string }

export interface MediaItem {
  id: string; name: string; mime: string; size: number;
  duration_ms: number; width: number; height: number; modified: number;
}

/** A media item plus loopback URLs that stream it on demand. */
export interface PlayableItem extends MediaItem { url: string; thumb: string; peer: string }

export interface Settings {
  device_name: string;
  download_dir: string;
  shared_dirs: string[];
  chunk_kib: number;
  accept_clipboard: boolean;
  open_links: boolean;
  show_notes: boolean;
  muted_apps: string[];
  share_clipboard: boolean;
  keep_running: boolean;
  /** Ids of the phones that may move the mouse and type here. */
  pointer_from: string[];
  /** Drop here by hand; also grab here; also waves and two fingers. */
  hand: boolean;
  hand_watch: boolean;
  hand_more: boolean;
}

/** A notification on the phone. `icon` is a base64 PNG. */
export interface Note {
  id: string; app: string; package: string; title: string; text: string; time: number; icon?: string;
  actions: { title: string; reply: boolean }[]; call: boolean; silent: boolean;
}
export interface NowPlaying { app: string; title: string; artist: string; playing: boolean; position_ms: number; duration_ms: number; art?: string }

export interface AppError { code: string; message: string }

export type LinkEvent =
  | { event: "devices" }
  | { event: "transfer"; transfer: Transfer }
  | { event: "pairing_code"; device: DeviceInfo; code: string }
  | { event: "paired"; device: DeviceInfo }
  | { event: "pairing_failed"; code: string; message: string }
  | { event: "clipboard"; from: string; text: string }
  | { event: "picture"; from: string }
  | { event: "pointer_ask"; from: string }
  | { event: "hand_hold"; from: string; id: number; what: string }
  | { event: "hand_near"; from: string }
  | { event: "hand_taken"; by: string }
  | { event: "open_link"; from: string; url: string }
  | { event: "note"; from: string; note: Note }
  | { event: "note_gone"; from: string; id: string }
  | { event: "now_playing"; from: string; media: NowPlaying | null }
  | { event: "ring"; from: string; on: boolean }
  | { event: "play_media"; from: string; item: MediaItem }
  | { event: "stop_media"; from: string }
  | { event: "screen"; from: string; state: "requesting" | "live" | "reconnecting" | "stopped" | "denied" | "error"; detail: string }
  | { event: "notice"; code: string; message: string };
