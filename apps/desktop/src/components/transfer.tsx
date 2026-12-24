import type { Transfer } from "@mdlink/types";
import { ArrowDownToLine, ArrowUpFromLine, Check, Pause, Play, ShieldCheck, X } from "lucide-react";
import { motion } from "motion/react";
import { shell } from "../lib/bridge";
import { advice, ago, bytes, left, speed } from "../lib/format";
import { act, report, useApp } from "../store";
import { Button, cx, IconButton } from "./ui";

export const running = (t: Transfer) => !["done", "rejected", "cancelled", "failed"].includes(t.state);

/** The whole row fills up as the file arrives: warm for sending, cool for receiving. */
function Fill({ value, t }: { value: number; t: Transfer }) {
  return (
    <div role="progressbar" aria-label={`${t.name} progress`} aria-valuenow={Math.round(value * 100)} aria-valuemin={0} aria-valuemax={100} className="absolute inset-0 overflow-hidden">
      <div className={cx("h-full origin-left transition-transform duration-300 ease-linear", t.state !== "active" ? "bg-muted/15" : t.outgoing ? "bg-primary/25" : "bg-cool/25")} style={{ transform: `scaleX(${value})` }}>{t.state === "active" && <div className="sheen size-full" />}</div>
    </div>
  );
}

export function TransferCard({ t }: { t: Transfer }) {
  const f = t.total ? t.done / t.total : 0;
  const Icon = t.outgoing ? ArrowUpFromLine : ArrowDownToLine;
  const id = { id: t.id };
  const here = useApp((s) => s.snap?.devices.some((d) => d.id === t.peer && d.links.length > 0));
  const line = {
    waiting: here ? `Waiting for ${t.peer_name}` : `Goes by itself when ${t.peer_name} is back`,
    incoming: "",
    // The last bytes are written to the disk and compared with the original.
    active: t.total > 0 && t.done === t.total ? "Saving and checking" : `${bytes(t.done)} of ${bytes(t.total)}, ${speed(t.bps)}${t.bps > 0 ? `, ${left((t.total - t.done) / t.bps)}` : ""}`,
    paused: `Paused at ${Math.floor(f * 100)}%`,
    interrupted: `Interrupted at ${Math.floor(f * 100)}%. ${advice("CONNECTION_LOST")}`,
    done: `${t.bps > 0 ? `${speed(t.bps)} average, ` : ""}${ago(t.created)}`,
    rejected: "Declined",
    cancelled: "Cancelled",
    failed: `${t.error ?? "Failed"}. ${advice(t.error_code)}`,
  }[t.state];
  return (
    <motion.li layout="position" initial={{ opacity: 0, y: 14 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.32, ease: [0.2, 0.8, 0.2, 1] }} className={cx("relative overflow-hidden rounded-2xl bg-surface p-4", t.state === "incoming" && "ring-2 ring-cool")}>
      {running(t) && t.state !== "incoming" && <Fill value={f} t={t} />}
      <div className="relative flex items-center gap-4">
        <span className={cx("grid size-11 shrink-0 place-items-center rounded-full", t.state === "failed" ? "bg-danger/15 text-danger" : t.outgoing ? "bg-primary/18 text-link" : "bg-cool/18 text-cool")}><motion.span key={t.state === "done" ? "done" : "way"} initial={{ scale: 0.4 }} animate={{ scale: 1 }} transition={{ type: "spring", stiffness: 500, damping: 18 }}><Icon size={18} aria-hidden /></motion.span></span>
        <div className="min-w-0 flex-1">
          <p className="truncate font-medium" title={t.name}>{t.name}{t.files > 1 && <span className="text-muted"> and {t.files - 1} more</span>}</p>
          <p className="num truncate text-[13px] text-muted">{t.outgoing ? "To" : "From"} {t.peer_name}, {bytes(t.total)}</p>
          {line && <p className={cx("num mt-0.5 flex flex-wrap items-center gap-x-1.5 text-[13px]", t.state === "failed" ? "text-danger" : t.state === "active" ? "text-text" : "text-muted")}>
            {t.state === "done" && <span className="inline-flex items-center gap-1 text-success"><ShieldCheck size={14} aria-hidden />Verified</span>}{line}
          </p>}
        </div>
        {t.state === "incoming" && <>
          <Button small onClick={() => act("answer_transfer", { ...id, accept: false })}>Decline</Button>
          <Button small tone="primary" icon={Check} onClick={() => act("answer_transfer", { ...id, accept: true })}>Accept</Button>
        </>}
        {(t.state === "active" || t.state === "waiting") && <IconButton icon={Pause} label="Pause" onClick={() => act("pause_transfer", id)} />}
        {(t.state === "paused" || t.state === "interrupted") && <IconButton icon={Play} label="Resume" onClick={() => act("resume_transfer", id)} />}
        {running(t) && t.state !== "incoming" && <IconButton icon={X} label="Cancel" onClick={() => act("cancel_transfer", id)} />}
        {t.state === "done" && !t.outgoing && t.path && <>
          <Button small tone="ghost" onClick={() => shell.reveal(t.path!).catch(report)}>Show</Button>
          <Button small onClick={() => shell.open(t.path!).catch(report)}>Open</Button>
        </>}
      </div>
    </motion.li>
  );
}

export const TransferList = ({ items }: { items: Transfer[] }) => <ul className="flex flex-col gap-2">{items.map((t) => <TransferCard key={t.id} t={t} />)}</ul>;
