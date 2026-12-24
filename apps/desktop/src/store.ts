import type { AppError, DeviceInfo, FsEntry, LinkEvent, Note, NowPlaying, PlayableItem, Settings, Snapshot, Transfer } from "@mdlink/types";
import { create } from "zustand";
import { asError, call, onEvent, onOpen, shell } from "./lib/bridge";
import { advice } from "./lib/format";

export type Route = "home" | "notes" | "devices" | "mirror" | "media" | "share" | "files" | "transfers" | "settings";
export interface Toast { id: number; text: string; tone: "info" | "good" | "bad"; action?: { label: string; run: () => void } }
export interface Screen { state: "idle" | "requesting" | "live" | "denied" | "error"; peer: string; url: string; detail: string; /** Link that carries the picture. */ via?: "usb" | "network"; /** The picture is between two links. */ moving?: boolean }

/** Files asked for in Files, from the click until the person puts the result away. */
export interface Pull { req: number; peer: string; at: number; items: FsEntry[] }

interface State {
  route: Route;
  snap: Snapshot | null;
  transfers: Transfer[];
  settings: Settings | null;
  fatal: AppError | null;
  toasts: Toast[];
  code: { device: DeviceInfo; code: string; sent: boolean } | null;
  pairing: boolean;
  screen: Screen;
  playing: PlayableItem | null;
  /** A transfer that finished a moment ago, so its success can be shown. */
  finished: Transfer | null;
  /** The phone making its "find me" sound. `on` once the phone itself says so. */
  ringing: { id: string; on: boolean } | null;
  pulls: Pull[];
  /** Per phone: what it shows, oldest first, and what it plays. `at` is when that position was true. */
  notes: Record<string, Note[]>;
  media: Record<string, NowPlaying & { at: number }>;
  /** A phone that asks to be the touchpad. */
  pointerAsk: string | null;
  /** Paths chosen in Share. */
  chosen: string[];
}

export const useApp = create<State>(() => ({
  route: "home", snap: null, transfers: [], settings: null, fatal: null, toasts: [], code: null, pairing: false,
  screen: { state: "idle", peer: "", url: "", detail: "" }, playing: null, finished: null, ringing: null, pulls: [], notes: {}, media: {}, pointerAsk: null, chosen: [],
}));

const set = useApp.setState;
const get = useApp.getState;
export const go = (route: Route) => set({ route });

let toastId = 0;
export function toast(text: string, tone: Toast["tone"] = "info", action?: Toast["action"]) {
  const id = ++toastId;
  set((s) => ({ toasts: [...s.toasts.slice(-3), { id, text, tone, action }] }));
  setTimeout(() => dismiss(id), action ? 9000 : 6000);
}
export const dismiss = (id: number) => set((s) => ({ toasts: s.toasts.filter((t) => t.id !== id) }));

export function report(e: unknown) {
  const { code, message } = asError(e);
  const text = message.charAt(0).toUpperCase() + message.slice(1);
  toast([/[.!?]$/.test(text) ? text : text + ".", advice(code)].filter(Boolean).join(" "), "bad");
}

/** Runs an engine command; failures become a toast. Resolves to true on success. */
export async function act(cmd: string, args: Record<string, unknown> = {}): Promise<boolean> {
  try {
    await call(cmd, args);
    return true;
  } catch (e) {
    report(e);
    return false;
  }
}

export async function choose(kind: "files" | "folder") {
  try {
    const paths = await shell.pick(kind);
    if (paths.length) addPaths(paths);
  } catch (e) { report(e); }
}
export const addPaths = (paths: string[]) => set((s) => ({ chosen: [...new Set([...s.chosen, ...paths])] }));

export const nameOf = (id: string) => {
  const d = get().snap?.devices.find((d) => d.id === id);
  return d ? (d.alias ?? d.name) : "the other device";
};

export async function refreshSettings() { set({ settings: await call<Settings>("settings") }); }
export async function refreshTransfers() { set({ transfers: await call<Transfer[]>("transfers") }); }

/** The transfer that answers a download. Request numbers repeat after a restart, so the time counts too. */
export const answerTo = (p: Pull, all: Transfer[]) => all.find((t) => t.pull === p.req && t.peer === p.peer && t.created >= p.at - 5000);
export const forgetPull = (p: Pull) => set((s) => ({ pulls: s.pulls.filter((x) => x !== p) }));

export async function download(peer: string, items: FsEntry[]) {
  try {
    const p: Pull = { at: Date.now(), peer, items, req: await call<number>("pull_files", { peer, paths: items.map((f) => f.path) }) };
    // A new download puts finished ones away.
    set((s) => ({ pulls: [...s.pulls.filter((x) => { const t = answerTo(x, s.transfers); return !t || !["done", "cancelled", "failed", "rejected"].includes(t.state); }), p] }));
    setTimeout(() => {
      if (!get().pulls.includes(p) || answerTo(p, get().transfers)) return;
      forgetPull(p);
      toast(`${nameOf(peer)} did not answer. Open the app on it and try again.`, "bad");
    }, 20000);
    return true;
  } catch (e) { report(e); return false; }
}

/** Makes a phone ring so it can be found, or stops it. */
export async function ring(id: string, on: boolean) {
  set({ ringing: on ? { id, on: false } : null });
  if (!(await act("ring", { peer: id, on }))) return set({ ringing: null });
  if (on) setTimeout(() => {
    const r = get().ringing;
    if (r?.id !== id || r.on) return;
    set({ ringing: null });
    toast(`${nameOf(id)} did not answer. Install the newest app on it, then try again.`, "bad");
  }, 5000);
}

/** Asks the phone for a photo or a scanned page. It arrives like any other file. */
export async function capture(peer: string, kind: "photo" | "scan") {
  if (await act("capture", { peer, kind })) toast(`Look at ${nameOf(peer)}. ${kind === "photo" ? "The photo" : "The page"} you take there comes here.`);
}

export async function allowPointer(id: string, on: boolean) {
  set({ pointerAsk: null });
  if (await act("allow_pointer", { id, on })) await refreshSettings();
}

const openLink = (url: string) => void shell.link(url).catch(report);

let pending = false;
async function refreshSnapshot() {
  if (pending) return;
  pending = true;
  // Several device events often arrive together; one read covers them.
  await new Promise((r) => setTimeout(r, 40));
  pending = false;
  const snap = await call<Snapshot>("snapshot");
  const r = get().ringing;
  // A phone that went away stops by itself after a minute; there is nothing left to stop from here.
  set({ snap, ringing: r && snap.devices.some((d) => d.id === r.id && d.links.length) ? r : null });
}

async function handle(e: LinkEvent) {
  switch (e.event) {
    case "devices": return refreshSnapshot();
    case "transfer": {
      const t = e.transfer;
      const before = get().transfers.find((x) => x.id === t.id);
      set((s) => ({ transfers: before ? s.transfers.map((x) => (x.id === t.id ? t : x)) : [t, ...s.transfers] }));
      if (t.state === "done" && before && before.state !== "done") {
        set({ finished: t });
        setTimeout(() => { if (get().finished?.id === t.id) set({ finished: null }); }, 3200);
      }
      if (t.state === "done" && before?.state !== "done" && !t.outgoing && !(get().route === "files" && get().pulls.some((p) => p.req === t.pull))) {
        toast(`Received ${t.files > 1 ? `${t.files} files` : t.name} from ${t.peer_name}.`, "good", t.path ? { label: "Show", run: () => void shell.reveal(t.path!).catch(report) } : undefined);
      }
      if (t.state === "failed" && before && before.state !== "failed") report({ code: t.error_code, message: `${t.name}: ${t.error ?? "transfer failed"}` });
      return;
    }
    case "pairing_code": return set({ code: { device: e.device, code: e.code, sent: false } });
    case "paired":
      set({ code: null, pairing: false });
      toast(`Paired with ${e.device.name}.`, "good");
      return;
    case "pairing_failed":
      set({ code: null });
      return report(e);
    case "clipboard":
      await shell.copy(e.text);
      return toast(`Copied text from ${nameOf(e.from)}.`);
    case "picture": return toast(`Copied a picture from ${nameOf(e.from)}. Paste it anywhere.`);
    case "pointer_ask": return set({ pointerAsk: e.from });
    case "open_link": {
      const site = new URL(e.url).hostname;
      if (!get().settings?.open_links) return toast(`${nameOf(e.from)} sent a link to ${site}.`, "info", { label: "Open", run: () => openLink(e.url) });
      openLink(e.url);
      return toast(`Opened ${site} from ${nameOf(e.from)}.`);
    }
    case "note": return set((s) => ({ notes: { ...s.notes, [e.from]: [...(s.notes[e.from] ?? []).filter((n) => n.id !== e.note.id), e.note].slice(-200) } }));
    case "note_gone": return set((s) => ({ notes: { ...s.notes, [e.from]: e.id ? (s.notes[e.from] ?? []).filter((n) => n.id !== e.id) : [] } }));
    case "now_playing": return set((s) => {
      const { [e.from]: _, ...rest } = s.media;
      return { media: e.media ? { ...rest, [e.from]: { ...e.media, at: Date.now() } } : rest };
    });
    case "ring": return set({ ringing: e.on ? { id: e.from, on: true } : null });
    case "play_media":
      set({ playing: await call<PlayableItem>("playable", { peer: e.from, item: e.item }), route: "media" });
      return;
    case "stop_media": return set({ playing: null });
    case "screen": {
      if (e.state === "live") {
        const s = await call<{ peer: string; url: string; meta: { transport: "usb" | "network" } } | null>("screen");
        if (s) set({ screen: { state: "live", peer: s.peer, url: s.url, detail: "", via: s.meta.transport }, route: "mirror" });
      } else if (e.state === "reconnecting") {
        const { screen } = get();
        if (screen.state === "live") set({ screen: { ...screen, moving: true } });
      } else if (e.state === "stopped") {
        if (get().screen.state === "live") set({ screen: { state: "idle", peer: "", url: "", detail: "" } });
      } else set({ screen: { state: e.state, peer: e.from, url: "", detail: e.detail } });
      return;
    }
    case "notice":
      if (e.code === "PULL_FAILED") set((s) => ({ pulls: s.pulls.filter((p) => answerTo(p, s.transfers)) }));
      return report(e);
  }
}

export async function start(): Promise<void> {
  try {
    await onEvent((e) => void handle(e).catch(report));
    await onOpen((what) => {
      if (what === "pointer-answered") { set({ pointerAsk: null }); return void refreshSettings(); }
      if (what !== "closing") return go(what as Route);
      // Nobody is watching a closed window.
      const { screen, playing } = get();
      if (screen.state === "live") void act("stop_screen", { peer: screen.peer });
      if (playing) set({ playing: null });
    });
    const now = Date.now();
    await Promise.all([refreshSnapshot(), refreshSettings(), refreshTransfers(), call<{ notes: Record<string, Note[]>; playing: Record<string, NowPlaying> }>("phone_state").then((p) =>
      set({ notes: p.notes, media: Object.fromEntries(Object.entries(p.playing).map(([k, v]) => [k, { ...v, at: now }])) }))]);
  } catch (e) {
    set({ fatal: asError(e) });
  }
}
