import type { FsEntry } from "@mdlink/types";
import { ArrowDownToLine, ArrowDownWideNarrow, ChevronRight, CircleAlert, CircleCheck, Download, FileArchive, FileIcon, FileText, Film, Folder, FolderOpen, Image, type LucideIcon, Music, Pause, Play, WifiOff, X } from "lucide-react";
import { AnimatePresence, motion } from "motion/react";
import { type MouseEvent, useEffect, useMemo, useRef, useState } from "react";
import { label, online } from "../components/device";
import { Button, Card, cx, EmptyState, IconButton, Page, SearchBox, Select } from "../components/ui";
import { asError, call, shell } from "../lib/bridge";
import { advice, ago, bytes, left, speed } from "../lib/format";
import { type Row, rows } from "../lib/pull";
import { act, answerTo, download, forgetPull, nameOf, type Pull, report, useApp } from "../store";

type Sort = "name" | "size" | "modified";
const count = (n: number, what = "file") => `${n} ${what}${n === 1 ? "" : "s"}`;

const kinds: [RegExp, LucideIcon][] = [
  [/\.(mp4|mkv|mov|webm|avi|3gp)$/i, Film], [/\.(jpe?g|png|gif|webp|heic|bmp|svg)$/i, Image], [/\.(mp3|m4a|flac|ogg|opus|wav|aac)$/i, Music],
  [/\.(pdf|docx?|txt|md|odt|xlsx?|pptx?|csv)$/i, FileText], [/\.(zip|rar|7z|tar|gz|apk|jar)$/i, FileArchive],
];

/** A small preview for pictures and videos, an icon for everything else. */
function Picture({ f }: { f: FsEntry }) {
  const [broken, setBroken] = useState(false);
  const Icon = f.dir ? Folder : kinds.find(([r]) => r.test(f.name))?.[1] ?? FileIcon;
  return (
    <span className="relative grid size-11 shrink-0 place-items-center overflow-hidden rounded-xl bg-raised">
      <Icon size={20} className={f.dir ? "fill-primary/25 text-link" : "text-muted"} aria-hidden />
      {f.thumb && !broken && <img src={f.thumb} alt="" loading="lazy" decoding="async" onError={() => setBroken(true)} className="absolute inset-0 size-full object-cover" />}
    </span>
  );
}

const Bar = ({ value, still }: { value: number; still?: boolean }) => (
  <div className="absolute inset-0 overflow-hidden" aria-hidden>
    <div className={cx("h-full origin-left transition-transform duration-300 ease-linear", still ? "bg-muted/15" : "bg-cool/25")} style={{ transform: `scaleX(${value})` }}>{!still && <div className="sheen size-full" />}</div>
  </div>
);

/** The latest download: what is happening, how long it takes, and where the files went. */
function PullBar({ p }: { p: Pull }) {
  const t = useApp((s) => answerTo(p, s.transfers));
  const dir = useApp((s) => s.settings?.download_dir);
  const f = t?.total ? t.done / t.total : 0;
  const going = !t || ["waiting", "active", "paused", "interrupted"].includes(t.state);
  const what = t ? (t.files === 1 ? t.name : count(t.files)) : p.items.length === 1 ? p.items[0].name : count(p.items.length, "item");
  const [title, text] = !t || t.state === "waiting" ? [`Getting ${what}`, `Asking ${nameOf(p.peer)}…`]
    : t.state === "active" ? [`Downloading ${what}`, `${bytes(t.done)} of ${bytes(t.total)}, ${speed(t.bps)}${t.bps > 0 ? `, ${left((t.total - t.done) / t.bps)}` : ""}`]
      : t.state === "done" ? [`${what} downloaded`, `Checked and saved in ${dir}`]
        : t.state === "paused" ? [`Paused, ${what}`, `${bytes(t.done)} of ${bytes(t.total)}`]
          : t.state === "interrupted" ? [`Waiting for ${nameOf(p.peer)}`, advice("CONNECTION_LOST")]
            : t.state === "cancelled" || t.state === "rejected" ? ["Download cancelled", what] : [`${what} did not download`, `${t.error ?? "Something went wrong"}. ${advice(t.error_code)}`];
  const Icon = t?.state === "done" ? CircleCheck : going ? ArrowDownToLine : CircleAlert;
  return (
    <>
      {going && <Bar value={f} still={t?.state !== "active"} />}
      <span className={cx("relative grid size-11 shrink-0 place-items-center rounded-full", t?.state === "done" ? "bg-success/15 text-success" : going ? "bg-cool/18 text-cool" : "bg-danger/15 text-danger")}><Icon size={20} aria-hidden /></span>
      <div className="relative min-w-0 flex-1" role="status">
        <p className="truncate font-semibold">{title}</p>
        <p className="num truncate text-[13px] text-muted">{text}</p>
      </div>
      {t?.state === "active" && <span className="num relative text-[22px] font-semibold tracking-[-0.02em]">{Math.floor(f * 100)}%</span>}
      <div className="relative flex shrink-0 items-center gap-1">
        {t?.state === "active" && <IconButton icon={Pause} label="Pause" onClick={() => act("pause_transfer", { id: t.id })} />}
        {(t?.state === "paused" || t?.state === "interrupted") && <IconButton icon={Play} label="Resume" onClick={() => act("resume_transfer", { id: t.id })} />}
        {t?.state === "done" && t.path && <>
          <Button small onClick={() => shell.reveal(t.path!).catch(report)}>Show in folder</Button>
          {t.files === 1 && <Button small tone="primary" onClick={() => shell.open(t.path!).catch(report)}>Open</Button>}
        </>}
        {t && <IconButton icon={X} label={going ? "Cancel" : "Close"} onClick={() => (going ? act("cancel_transfer", { id: t.id }) : forgetPull(p))} />}
      </div>
    </>
  );
}

export function FilesScreen() {
  const devices = useApp((s) => s.snap!.devices).filter(online);
  const [peer, setPeer] = useState("");
  const dev = devices.find((d) => d.id === peer) ?? devices[0];
  const [trail, setTrail] = useState<{ path: string; name: string }[]>([]);
  const [list, setList] = useState<FsEntry[] | null>(null);
  const [error, setError] = useState("");
  const [picked, setPicked] = useState<Set<string>>(new Set());
  const [query, setQuery] = useState("");
  const [sort, setSort] = useState<Sort | "">("");
  const path = trail.at(-1)?.path ?? "";
  // In a photo or video list the newest are what people look for.
  const order: Sort = sort || (path.startsWith("m:") ? "modified" : "name");
  const last = useRef(-1);
  const pulls = useApp((s) => s.pulls), transfers = useApp((s) => s.transfers);
  const id = dev?.id;
  useEffect(() => setTrail([]), [id]);
  useEffect(() => {
    if (!id) return;
    let live = true;
    setList(null); setError(""); setPicked(new Set()); setQuery(""); last.current = -1;
    call<FsEntry[]>("list_files", { peer: id, path }).then((l) => live && setList(l)).catch((e) => live && setError(asError(e).message));
    return () => { live = false; };
  }, [id, path]);
  const shown = useMemo(() => (list ?? []).filter((f) => f.name.toLowerCase().includes(query.toLowerCase())).sort((a, b) =>
    Number(b.dir) - Number(a.dir) || (order === "name" ? a.name.localeCompare(b.name, undefined, { numeric: true }) : b[order] - a[order])), [list, query, order]);
  const chosen = (list ?? []).filter((f) => picked.has(f.path));
  const all = shown.length > 0 && shown.every((f) => picked.has(f.path));
  const where = useMemo(() => {
    const m = new Map<string, Row>();
    for (const p of pulls) if (p.peer === id) rows(p.items, answerTo(p, transfers)).forEach((r, i) => m.set(p.items[i].path, r));
    return m;
  }, [pulls, transfers, id]);
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.target instanceof HTMLInputElement && e.target.type !== "checkbox") return;
      if (e.key === "Escape") setPicked(new Set());
      else if (e.ctrlKey && e.key === "a" && path) { e.preventDefault(); setPicked(new Set(shown.map((f) => f.path))); }
    };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  }, [shown, path]);
  if (!dev) return <Page title="Files"><Card><EmptyState icon={WifiOff} title="No device is connected">Open the app on the other device to browse its files.</EmptyState></Card></Page>;
  const pull = async (items: FsEntry[]) => { if (await download(dev.id, items)) setPicked(new Set()); };
  const toggle = (i: number, e: MouseEvent) => {
    const from = e.shiftKey && last.current >= 0 ? last.current : i;
    const on = !picked.has(shown[i].path);
    last.current = i;
    setPicked((s) => {
      const n = new Set(s);
      for (const f of shown.slice(Math.min(from, i), Math.max(from, i) + 1)) if (on) n.add(f.path); else n.delete(f.path);
      return n;
    });
  };
  // One bar at a time: a selection first, then the newest download.
  const latest = pulls.filter((p) => p.peer === dev.id).at(-1);
  const size = chosen.reduce((n, f) => n + f.size, 0);
  const root = !path;
  return (
    <Page title="Files" actions={devices.length > 1 && <Select label="Device" value={dev.id} onChange={setPeer} options={devices.map((d) => [d.id, label(d)])} />}>
      <div className="flex flex-wrap items-center gap-3">
        <nav aria-label="Folder" className="mr-auto flex min-w-0 flex-wrap items-center gap-1">
          {[{ path: "", name: label(dev) }, ...trail].map((t, i, a) => (
            <span key={t.path} className="flex items-center gap-1">
              {i > 0 && <ChevronRight size={15} className="text-muted" aria-hidden />}
              <button type="button" disabled={i === a.length - 1} onClick={() => setTrail(trail.slice(0, i))} className="rounded px-1.5 py-1 font-medium text-link disabled:text-text">{t.name}</button>
            </span>
          ))}
        </nav>
        <div className="flex min-w-0 items-center gap-3">
          <SearchBox label="Search this folder" value={query} onChange={setQuery} />
          <Select label="Sort by" icon={ArrowDownWideNarrow} value={order} onChange={(v) => setSort(v as Sort)} options={[["name", "Name"], ["modified", "Newest first"], ["size", "Largest first"]]} />
        </div>
      </div>
      <Card className="!p-2">
        {error ? <EmptyState icon={FolderOpen} title="This folder cannot be shown">{error}</EmptyState>
          : !list ? <p role="status" className="p-6 text-center text-muted">Loading…</p>
            : !shown.length ? <EmptyState icon={FolderOpen} title={query ? "No name matches" : "This folder is empty"} />
              : <>
                {!root && (
                  <label className="flex h-11 cursor-pointer items-center gap-4 px-4 text-[13px] text-muted">
                    <input type="checkbox" checked={all} ref={(e) => { if (e) e.indeterminate = !all && picked.size > 0; }} onChange={() => setPicked(new Set(all ? [] : shown.map((f) => f.path)))} />
                    {picked.size ? `${picked.size} of ${list.length} selected` : `Select all ${shown.length}`}
                  </label>
                )}
                <ul>
                  {shown.slice(0, 2000).map((f, i) => {
                    const r = where.get(f.path), on = picked.has(f.path);
                    return (
                      <li key={f.path} className={cx("group relative flex h-16 items-center gap-4 overflow-hidden rounded-2xl px-4 transition-colors [contain-intrinsic-size:auto_64px] [content-visibility:auto]", on ? "bg-primary/12" : "hover:bg-raised/60")}>
                        {r?.at === "now" && <Bar value={r.value} />}
                        {!root && <input type="checkbox" aria-label={`Select ${f.name}`} className="relative shrink-0" checked={on} onChange={() => {}} onClick={(e) => toggle(i, e)} />}
                        <button type="button" className="relative flex min-w-0 flex-1 items-center gap-4 self-stretch text-left" onClick={(e) => (f.dir ? setTrail([...trail, f]) : toggle(i, e))}>
                          <Picture f={f} />
                          <span className="min-w-0">
                            <span className="block truncate font-medium">{f.name}</span>
                            {!root && <span className="num block truncate text-[13px] text-muted">{[!f.dir && bytes(f.size), f.modified > 0 && ago(f.modified)].filter(Boolean).join(", ") || "Folder"}</span>}
                          </span>
                        </button>
                        <span className="relative flex shrink-0 items-center gap-2 text-[13px]">
                          {r?.at === "now" && <span className="num font-semibold text-cool">{Math.floor(r.value * 100)}%</span>}
                          {r?.at === "queued" && <span className="text-muted">Waiting</span>}
                          {r?.at === "stopped" && <span className="text-muted">Paused</span>}
                          {r?.at === "failed" && <span className="text-danger">Not downloaded</span>}
                          {r?.at === "done" && <span className="inline-flex items-center gap-1.5 font-medium text-success"><CircleCheck size={16} aria-hidden />Downloaded</span>}
                          {root ? <ChevronRight size={18} className="text-muted" aria-hidden />
                            : r?.at !== "now" && r?.at !== "queued" && <IconButton icon={Download} label={`Download ${f.name}`} className="opacity-60 group-hover:opacity-100 focus-visible:opacity-100" onClick={() => pull([f])} />}
                        </span>
                      </li>
                    );
                  })}
                </ul>
              </>}
      </Card>
      <AnimatePresence mode="popLayout" initial={false}>
        {(chosen.length > 0 || latest) && (
          <motion.section key={chosen.length ? "pick" : `pull${latest!.req}`} aria-label={chosen.length ? "Selected files" : "Download"} initial={{ opacity: 0, y: 40 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0, y: 24 }} transition={{ type: "spring", stiffness: 420, damping: 36 }}
            className="sticky bottom-5 z-10 mx-auto mt-auto flex min-h-[72px] w-full max-w-2xl items-center gap-4 overflow-hidden rounded-[22px] border border-line bg-raised px-4 py-3 shadow-2xl">
            {chosen.length ? <>
              <div className="flex shrink-0 -space-x-5" aria-hidden>{(chosen.some((f) => f.thumb) ? chosen.filter((f) => f.thumb).slice(0, 3) : chosen.slice(0, 1)).map((f) => <span key={f.path} className="rounded-xl ring-3 ring-raised"><Picture f={f} /></span>)}</div>
              <div className="min-w-0 flex-1">
                <p className="truncate font-semibold">{chosen.length === 1 ? chosen[0].name : `${chosen.length} selected`}</p>
                <p className="num text-[13px] text-muted">{chosen.some((f) => f.dir) ? (size ? `${bytes(size)} and folders` : "With everything inside") : bytes(size)}</p>
              </div>
              <IconButton icon={X} label="Clear selection" onClick={() => setPicked(new Set())} />
              <Button tone="primary" icon={Download} onClick={() => pull(chosen)}>Download</Button>
            </> : <PullBar p={latest!} />}
          </motion.section>
        )}
      </AnimatePresence>
    </Page>
  );
}
