import type { Note } from "@mdlink/types";
import { BellOff, Music, Pause, Phone, Play, Send, SkipBack, SkipForward, X } from "lucide-react";
import { AnimatePresence, motion } from "motion/react";
import { useEffect, useState } from "react";
import { ago, clock } from "../lib/format";
import { act, nameOf, refreshSettings, toast, useApp } from "../store";
import { online } from "./device";
import { Button, cx, field, IconButton } from "./ui";

/** Phones that are connected now; the lists of others may be out of date. */
export const useLive = () => useApp((s) => s.snap?.devices.filter(online).map((d) => d.id).join() ?? "").split(",").filter(Boolean);

/** What the phone plays, with the same buttons. */
export function NowPlayingCard({ peer }: { peer: string }) {
  const m = useApp((s) => s.media[peer]);
  const [, tick] = useState(0);
  useEffect(() => {
    if (!m?.playing) return;
    const t = setInterval(() => tick((n) => n + 1), 1000);
    return () => clearInterval(t);
  }, [m?.playing]);
  if (!m) return null;
  const at = Math.min(m.duration_ms || Infinity, m.position_ms + (m.playing ? Date.now() - m.at : 0));
  const go = (action: string, position_ms = 0) => act("media_control", { peer, action, position_ms });
  return (
    <section aria-label={`Playing on ${nameOf(peer)}`} className="rise flex flex-wrap items-center gap-x-5 gap-y-3 rounded-card bg-surface p-4 pr-5">
      <span className="grid size-16 shrink-0 place-items-center overflow-hidden rounded-2xl bg-raised text-link">
        {m.art ? <img src={`data:image/jpeg;base64,${m.art}`} alt="" className="size-full object-cover" /> : <Music size={24} aria-hidden />}
      </span>
      <div className="min-w-40 flex-1">
        <p className="truncate font-semibold">{m.title || m.app}</p>
        <p className="truncate text-[13px] text-muted">{[m.artist, m.app].filter(Boolean).join(", ")}</p>
        {m.duration_ms > 0 && (
          <div className="num mt-1.5 flex items-center gap-3 text-[12px] text-muted">
            {clock(at / 1000)}
            <input type="range" aria-label="Position" min={0} max={m.duration_ms} value={at} onChange={(e) => {
              const p = +e.target.value;
              useApp.setState((s) => ({ media: { ...s.media, [peer]: { ...m, position_ms: p, at: Date.now() } } }));
            }} onPointerUp={(e) => go("seek", +e.currentTarget.value)} onKeyUp={(e) => go("seek", +e.currentTarget.value)}
              className="slider min-w-0 flex-1" style={{ "--at": `${(at / m.duration_ms) * 100}%` } as React.CSSProperties} />
            {clock(m.duration_ms / 1000)}
          </div>
        )}
      </div>
      <div className="flex items-center gap-1.5">
        <IconButton icon={SkipBack} label="Previous" onClick={() => go("previous")} />
        <button type="button" aria-label={m.playing ? "Pause" : "Play"} onClick={() => go(m.playing ? "pause" : "play")} className="grid size-12 place-items-center rounded-full bg-primary text-on-primary transition hover:brightness-108 active:scale-95">
          {m.playing ? <Pause size={20} fill="currentColor" aria-hidden /> : <Play size={20} fill="currentColor" className="ml-0.5" aria-hidden />}
        </button>
        <IconButton icon={SkipForward} label="Next" onClick={() => go("next")} />
      </div>
    </section>
  );
}

const press = (peer: string, n: Note, action: number, text = "") => act("note_act", { peer, id: n.id, action, text });

const Face = ({ n, size = "size-12" }: { n: Note; size?: string }) => (
  <span className={cx("grid shrink-0 place-items-center overflow-hidden rounded-2xl bg-raised font-semibold text-link", size)}>
    {n.icon ? <img src={`data:image/png;base64,${n.icon}`} alt="" className="size-full object-cover" /> : n.app.charAt(0)}
  </span>
);

export function NoteCard({ peer, n }: { peer: string; n: Note }) {
  const [open, setOpen] = useState(false);
  const [text, setText] = useState("");
  const reply = n.actions.findIndex((a) => a.reply);
  const mute = async () => {
    const s = useApp.getState().settings!;
    if (await act("update_settings", { settings: { ...s, muted_apps: [...new Set([...s.muted_apps, n.package])] } })) { await refreshSettings(); toast(`${n.app} no longer alerts on this computer. Undo it in Settings.`); }
  };
  const send = async () => { if (text.trim() && await press(peer, n, reply, text.trim())) { setText(""); setOpen(false); toast(`Reply sent with ${n.app}.`, "good"); } };
  return (
    <motion.li layout="position" initial={{ opacity: 0, y: 12 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, x: 40 }} transition={{ duration: 0.24 }} className="group flex gap-4 rounded-2xl bg-surface p-4">
      <Face n={n} />
      <div className="min-w-0 flex-1">
        <p className="flex items-baseline gap-2 text-[13px] text-muted"><span className="truncate">{n.app}</span><span className="num shrink-0">{ago(n.time)}</span></p>
        {n.title && <p className="selectable truncate font-semibold">{n.title}</p>}
        {n.text && <p className="selectable line-clamp-6 break-words whitespace-pre-line text-text/85">{n.text}</p>}
        {open ? (
          <form className="mt-3 flex gap-2" onSubmit={(e) => { e.preventDefault(); void send(); }}>
            <input autoFocus aria-label={`Reply to ${n.title}`} placeholder="Type a reply" maxLength={4000} className={cx(field, "min-w-0 flex-1 !rounded-full !px-5")} value={text} onChange={(e) => setText(e.target.value)} onKeyDown={(e) => { if (e.key === "Escape") setOpen(false); }} />
            <Button type="submit" tone="primary" icon={Send} disabled={!text.trim()}>Send</Button>
          </form>
        ) : n.actions.length > 0 && (
          <div className="mt-3 flex flex-wrap gap-2">
            {n.actions.map((a, i) => <Button key={i} small onClick={() => (a.reply ? setOpen(true) : press(peer, n, i))}>{a.title}</Button>)}
          </div>
        )}
      </div>
      <div className="flex shrink-0 opacity-60 transition-opacity group-focus-within:opacity-100 group-hover:opacity-100">
        <IconButton icon={BellOff} label={`Mute ${n.app}`} onClick={mute} />
        <IconButton icon={X} label="Dismiss on the phone too" onClick={() => press(peer, n, -1)} />
      </div>
    </motion.li>
  );
}

/** A call shows on top of every page, with the phone's own buttons. */
export function CallCard() {
  const notes = useApp((s) => s.notes);
  const live = useLive();
  const found = live.flatMap((peer) => (notes[peer] ?? []).filter((n) => n.call).map((n) => ({ peer, n }))).at(-1);
  return (
    <AnimatePresence>
      {found && (
        <motion.section key={found.n.id} role="alert" aria-label="Call on the phone" initial={{ opacity: 0, y: -40 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: -40 }} transition={{ type: "spring", stiffness: 420, damping: 34 }}
          className="fixed top-5 left-1/2 z-50 flex w-[min(540px,calc(100%-3rem))] -translate-x-1/2 items-center gap-4 rounded-[26px] border border-line bg-raised p-4 shadow-2xl">
          <Face n={found.n} size="size-14" />
          <div className="min-w-0 flex-1">
            <p className="truncate text-[17px] font-semibold">{found.n.title || "Call"}</p>
            <p className="flex items-center gap-1.5 truncate text-[13px] text-muted"><Phone size={13} aria-hidden />{found.n.text || `On ${nameOf(found.peer)}`}</p>
          </div>
          {found.n.actions.filter((a) => !a.reply).slice(0, 3).map((a, i) => (
            <Button key={i} tone={/answer|accept/i.test(a.title) ? "primary" : /decline|reject|hang|end/i.test(a.title) ? "danger" : "quiet"} onClick={() => press(found.peer, found.n, found.n.actions.indexOf(a))}>{a.title}</Button>
          ))}
        </motion.section>
      )}
    </AnimatePresence>
  );
}
