import type { AppError, LinkEvent } from "@mdlink/types";
import { invoke, isTauri } from "@tauri-apps/api/core";
import { listen } from "@tauri-apps/api/event";
import { getCurrentWebview } from "@tauri-apps/api/webview";
import { getCurrentWindow } from "@tauri-apps/api/window";

/**
 * In the app, calls go to Rust through Tauri. For development the same UI runs
 * in a browser against a real engine: `mdlink --dev-bridge 1421` prints a URL
 * to pass as ?bridge=.
 */
const dev = import.meta.env.DEV ? new URLSearchParams(location.search).get("bridge") : null;
export const native = isTauri();

export function asError(e: unknown): AppError {
  if (e && typeof e === "object" && "message" in e) {
    const o = e as Partial<AppError>;
    // The engine writes its errors in lower case so they can be joined; people read them as sentences.
    const text = String(o.message);
    return { code: o.code ?? "INTERNAL", message: text.charAt(0).toUpperCase() + text.slice(1) };
  }
  return { code: "INTERNAL", message: String(e) };
}

export async function call<T = null>(cmd: string, args: Record<string, unknown> = {}): Promise<T> {
  if (native) return invoke<T>("call", { cmd, args });
  if (!dev) throw { code: "NO_ENGINE", message: "Open this in the desktop app." };
  const r = await fetch(`${dev}/call/${cmd}`, { method: "POST", body: JSON.stringify(args) });
  const body = await r.json();
  if (!r.ok) throw body;
  return body;
}

export async function onEvent(f: (e: LinkEvent) => void): Promise<() => void> {
  if (native) return listen<LinkEvent>("link", (e) => f(e.payload));
  if (!dev) return () => {};
  const s = new EventSource(`${dev}/events`);
  s.onmessage = (m) => f(JSON.parse(m.data));
  return () => s.close();
}

export async function onFileDrop(over: (on: boolean) => void, drop: (paths: string[]) => void): Promise<() => void> {
  if (!native) return () => {};
  return getCurrentWebview().onDragDropEvent(({ payload: p }) => {
    if (p.type === "enter" || p.type === "over") over(true);
    else over(false);
    if (p.type === "drop") drop(p.paths);
  });
}

/** The shell asks for a page after a click on a notification, or says the window is closing. */
export async function onOpen(f: (what: string) => void): Promise<void> {
  if (native) await listen<string>("open", (e) => f(e.payload));
}

/** What the webcam reads from a hand. Twin of `View` in src-tauri/src/hand.rs. */
export interface HandView {
  phase: "off" | "ready" | "looking" | "grabbed" | "taken" | "dropping" | "landed" | "wave" | "two" | "error";
  detail: string; holder: string; what: string; pose: "" | "open" | "fist" | "two" | "other"; points: [number, number][];
  /** From 0, open, to 1, closed. */ curl: number; /** Too close to fit. */ near: boolean; /** Data address of a small picture. */ thumb: string; /** Milliseconds. */ stays: number;
}
export const noHand: HandView = { phase: "off", detail: "", holder: "", what: "", pose: "", points: [], curl: 0, near: false, thumb: "", stays: 0 };

export async function onHand(f: (v: HandView) => void): Promise<() => void> {
  if (native) return listen<HandView>("hand", (e) => f(e.payload));
  // For looking at it in a browser during development.
  const g = (e: Event) => f({ ...noHand, ...(e as CustomEvent<Partial<HandView>>).detail });
  addEventListener("hand", g);
  return () => removeEventListener("hand", g);
}

/** The small window that shows hand messages runs the same page. */
export const isHandWindow = native ? getCurrentWindow().label === "hand" : import.meta.env.DEV && new URLSearchParams(location.search).has("hand");

/** Things only the native shell can do. */
export const shell = {
  pick: (kind: "files" | "folder") => invoke<string[]>("pick", { kind }),
  open: (path: string) => invoke("open_path", { path }),
  reveal: (path: string) => invoke("reveal_path", { path }),
  /** Opens a stream in VLC or mpv for formats the built-in player lacks. */
  external: (url: string) => invoke("open_player", { url }),
  /** Opens a web address in the default browser. */
  link: async (url: string) => { if (native) await invoke("open_link", { url }); else open(url, "_blank", "noopener"); },
  saveImage: (png: Uint8Array) => invoke<string>("save_screenshot", png),
  copy: (text: string) => (native ? invoke("write_clipboard", { text }) : navigator.clipboard.writeText(text)),
  /** Sends the copied picture; false when the clipboard holds none. */
  sendPicture: (peers: string[]) => (native ? invoke<boolean>("send_picture", { peers }) : Promise.resolve(false)),
  /** Whether the app starts at login; pass a value to change it. */
  autostart: (on?: boolean) => (native ? invoke<boolean>("autostart", { on: on ?? null }) : Promise.resolve(false)),
  handState: () => (native ? invoke<HandView>("hand_state") : Promise.resolve(noHand)),
  handPractice: (on: boolean) => (native ? invoke("hand_practice", { on }) : Promise.resolve()),
  quit: () => invoke("quit"),
  paste: () => (native ? invoke<string>("read_clipboard") : navigator.clipboard.readText()),
  fullscreen: async (on: boolean) => {
    if (native) await getCurrentWindow().setFullscreen(on);
    else if (on) await document.documentElement.requestFullscreen();
    else if (document.fullscreenElement) await document.exitFullscreen();
  },
};
