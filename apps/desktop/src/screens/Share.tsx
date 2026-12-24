import { ClipboardPaste, FileIcon, FolderPlus, Link, Plus, Send, WifiOff, X } from "lucide-react";
import { AnimatePresence, motion, useIsPresent } from "motion/react";
import { useEffect, useRef, useState } from "react";
import { DevicePicker, online } from "../components/device";
import { DeviceStage } from "../components/stage";
import { running, TransferList } from "../components/transfer";
import { Button, Card, EmptyState, Heading, IconButton, Page, Segmented, cx, field } from "../components/ui";
import { shell } from "../lib/bridge";
import { act, choose, nameOf, report, toast, useApp } from "../store";

const base = (p: string) => p.split(/[\\/]/).filter(Boolean).pop() ?? p;

const ease = [0.2, 0.8, 0.2, 1] as const;
/** Chosen files wait as tiles. Sending throws them towards the device; removing one just drops it. */
const tile = {
  hidden: { opacity: 0, scale: 0.85, y: 12 },
  shown: { opacity: 1, scale: 1, x: 0, y: 0, rotate: 0, transition: { duration: 0.28, ease } },
  drop: { opacity: 0, scale: 0.8, transition: { duration: 0.15 } },
  fly: (i: number) => ({ opacity: 0, scale: 0.35, x: 420, y: -70 - i * 12, rotate: 14, transition: { duration: 0.5, delay: Math.min(i, 8) * 0.05, ease: [0.6, 0, 0.8, 0.4] as const } }),
};

function FileDropZone() {
  const now = useApp((s) => s.chosen);
  // The selection is already empty when the tray leaves, so keep the last one for the flight.
  const here = useIsPresent();
  const last = useRef(now);
  if (here) last.current = now;
  const chosen = last.current;
  const drop = (p: string) => useApp.setState({ chosen: chosen.filter((x) => x !== p) });
  return (
    <motion.div initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0, transition: { delay: chosen.length ? 0.42 : 0, duration: 0.16 } }} className="stage flex min-h-[340px] flex-col rounded-[28px] p-6">
      {chosen.length === 0 ? (
        <div className="m-auto py-6 text-center">
          <Send size={40} strokeWidth={1.5} className="mx-auto mb-4" aria-hidden />
          <p className="text-[26px] leading-tight font-semibold tracking-[-0.02em]">Drop files or folders here</p>
          <p className="mt-2">They go straight to the other device, never through a server.</p>
        </div>
      ) : (
        <ul className="mb-5 grid max-h-72 grid-cols-1 content-start gap-2 overflow-x-hidden overflow-y-auto md:grid-cols-2">
          <AnimatePresence initial={false}>{chosen.map((p, i) => (
            <motion.li key={p} layout custom={i} variants={tile} initial="hidden" animate={here ? "shown" : "fly"} exit="drop" className="flex h-14 items-center gap-3 rounded-2xl bg-bg/65 pr-1.5 pl-4"><FileIcon size={18} className="shrink-0 text-link" aria-hidden /><span className="min-w-0 flex-1 truncate font-medium" title={p}>{base(p)}</span><IconButton icon={X} label={`Remove ${base(p)}`} onClick={() => drop(p)} /></motion.li>
          ))}</AnimatePresence>
        </ul>
      )}
      <div className="mt-auto flex flex-wrap justify-center gap-2">
        <Button icon={Plus} onClick={() => choose("files")}>Add files</Button>
        <Button icon={FolderPlus} onClick={() => choose("folder")}>Add folder</Button>
      </div>
    </motion.div>
  );
}

export function ShareScreen() {
  const [tab, setTab] = useState<"send" | "receive">("send");
  const [to, setTo] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [link, setLink] = useState("");
  const { chosen, transfers, settings, snap, finished } = useApp();
  const live = snap!.devices.filter(online).map((d) => d.id);
  const all = snap!.devices.map((d) => d.id);
  const key = [...live, "", ...all].join();
  /** Text and links go at once or not at all; files can wait. */
  const near = to.filter((x) => live.includes(x));
  // Keep valid choices; with one device there is nothing to choose.
  useEffect(() => setTo((t) => { const ok = t.filter((x) => all.includes(x)); return ok.length ? ok : (live.length ? live : all).slice(0, 1); }), [key]);
  const send = async () => {
    setBusy(true);
    if (await act("send_files", { peers: to, paths: chosen })) {
      useApp.setState({ chosen: [] });
      const away = to.filter((x) => !live.includes(x)).map(nameOf);
      if (away.length) toast(`Saved for ${away.join(" and ")}. Keep the files where they are: they go when it is back.`, "good");
    }
    setBusy(false);
  };
  const clip = async () => {
    try {
      const text = await shell.paste();
      if (!text) return (await shell.sendPicture(near)) ? toast("Picture sent. Paste it on the phone.", "good") : toast("The clipboard is empty.");
      for (const peer of near) if (!(await act("send_clipboard", { peer, text }))) return;
      toast("Clipboard text sent.", "good");
    } catch (e) { report(e); }
  };
  const open = async () => {
    // People paste addresses without the first part.
    const url = /^https?:\/\//i.test(link.trim()) ? link.trim() : `https://${link.trim()}`;
    for (const peer of near) if (!(await act("open_link", { peer, url }))) return;
    setLink("");
    toast("Link sent. If the phone app is closed, tap the notification on the phone.", "good");
  };
  // While files are on their way, the tray shows them travelling.
  const moving = finished?.outgoing ? finished : transfers.find((t) => t.outgoing && (t.state === "active" || t.state === "waiting"));
  const target = !chosen.length && moving ? snap!.devices.find((d) => d.id === moving.peer) : undefined;
  const mine = transfers.filter((t) => t.outgoing === (tab === "send"));
  const now = mine.filter(running), old = mine.filter((t) => !running(t)).slice(0, 5);
  return (
    <Page title="Share" actions={<Segmented label="Direction" value={tab} onChange={setTab} options={[["send", "Send"], ["receive", "Receive"]]} />}>
      {tab === "send" ? <>
        <div className="grid items-start gap-4 lg:grid-cols-[1.6fr_1fr]">
          <AnimatePresence mode="wait" initial={false}>
            {target ? (
              <motion.div key="going" initial={{ opacity: 0, scale: 0.97 }} animate={{ opacity: 1, scale: 1 }} exit={{ opacity: 0 }} transition={{ duration: 0.3, ease }}>
                <DeviceStage device={target}><div className="mt-5 flex justify-center"><Button icon={Plus} onClick={() => choose("files")}>Send more</Button></div></DeviceStage>
              </motion.div>
            ) : <FileDropZone key="tray" />}
          </AnimatePresence>
          {all.length ? (
            <Card className="flex flex-col gap-4 lg:min-h-[340px]">
              <Heading>Send to</Heading>
              <DevicePicker value={to} onChange={setTo} />
              <div className="mt-auto flex flex-col gap-2">
                <Button tone="primary" icon={Send} busy={busy} disabled={!chosen.length || !to.length} onClick={send} className="h-13 text-[15.5px]">
                  {chosen.length ? `Send ${chosen.length} ${chosen.length === 1 ? "item" : "items"}` : "Send"}
                </Button>
                <Button icon={ClipboardPaste} disabled={!near.length} onClick={clip}>Send what I copied</Button>
              </div>
            </Card>
          ) : <Card className="grid place-items-center lg:min-h-[340px]"><EmptyState icon={WifiOff} title="No paired device" action={<Button tone="primary" onClick={() => useApp.setState({ pairing: true })}>Add device</Button>}>Pair a device first.</EmptyState></Card>}
        </div>
        {live.length > 0 && (
          <form className="flex flex-wrap items-center gap-3 rounded-card bg-surface p-4 pl-5" onSubmit={(e) => { e.preventDefault(); void open(); }}>
            <Link size={20} className="text-link" aria-hidden />
            <input aria-label="Web address to open on the phone" placeholder="Paste a web address to open it on the phone" maxLength={4000} className={cx(field, "!w-auto min-w-0 flex-1")} value={link} onChange={(e) => setLink(e.target.value)} />
            <Button type="submit" disabled={!link.trim() || !near.length}>Open on phone</Button>
          </form>
        )}
      </> : <p className="selectable text-muted">Files are saved in {settings?.download_dir}. You are asked first, unless you allow a device to send without asking.</p>}
      {now.length > 0 && <section className="flex flex-col gap-3"><Heading>In progress</Heading><TransferList items={now} /></section>}
      {old.length > 0 && <section className="flex flex-col gap-3"><Heading>{tab === "send" ? "Recently sent" : "Recently received"}</Heading><TransferList items={old} /></section>}
      {tab === "receive" && !mine.length && <Card><EmptyState icon={Send} title="Nothing received yet">Tap Share in the phone app and choose this computer.</EmptyState></Card>}
    </Page>
  );
}
