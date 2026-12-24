import type { PlayableItem } from "@mdlink/types";
import { ExternalLink, Film, ImageIcon, Music, Play, WifiOff, X } from "lucide-react";
import { useCallback, useEffect, useRef, useState } from "react";
import { label, online } from "../components/device";
import { Button, Card, cx, EmptyState, IconButton, Page, SearchBox, Segmented } from "../components/ui";
import { asError, call, native, shell } from "../lib/bridge";
import { bytes, clock } from "../lib/format";
import { nameOf, report, useApp } from "../store";

type Kind = "video" | "audio" | "image";
interface Saved { item: PlayableItem; at: number }
const icons = { video: Film, audio: Music, image: ImageIcon };

/** Resume points and recent items. URLs are refreshed before use, as they change every run. */
const history = {
  read: (): Saved[] => { try { return JSON.parse(localStorage.played ?? "[]"); } catch { return []; } },
  save: (item: PlayableItem, at: number) => { localStorage.played = JSON.stringify([{ item, at }, ...history.read().filter((h) => h.item.id !== item.id || h.item.peer !== item.peer)].slice(0, 12)); },
  at: (i: PlayableItem) => history.read().find((h) => h.item.id === i.id && h.item.peer === i.peer)?.at ?? 0,
};

export const play = async (i: PlayableItem) => {
  const { url: _u, thumb: _t, peer, ...item } = i;
  try { useApp.setState({ playing: await call<PlayableItem>("playable", { peer, item }) }); } catch (e) { report(e); }
};

function Player({ item }: { item: PlayableItem }) {
  const ref = useRef<HTMLVideoElement>(null);
  const [error, setError] = useState("");
  const [state, setState] = useState("Connecting");
  const kind = item.mime.split("/")[0];
  useEffect(() => { setError(""); setState("Connecting"); }, [item.url]);
  // Stop the download at once when leaving, instead of waiting for garbage collection.
  useEffect(() => () => { const v = ref.current; if (v) { v.removeAttribute("src"); v.load(); } }, [item.url]);
  const save = () => { const v = ref.current; if (v && v.currentTime > 0) history.save(item, v.duration - v.currentTime < 5 ? 0 : v.currentTime); };
  const external = () => shell.external(item.url).catch(report);
  return (
    <Card className="overflow-hidden !p-0">
      {kind === "image" ? <img src={item.url} alt={item.name} className="max-h-[70vh] w-full bg-black object-contain" />
        : error ? <EmptyState icon={Film} title="The built-in player cannot play this" action={native && <Button tone="primary" icon={ExternalLink} onClick={external}>Open in VLC or mpv</Button>}>{error}</EmptyState>
          : <video ref={ref} src={item.url} controls autoPlay className={cx("w-full bg-black", kind === "audio" ? "h-24" : "max-h-[65vh]")}
            onLoadedMetadata={(e) => { const at = history.at(item); if (at > 5) e.currentTarget.currentTime = at; }}
            onPlaying={() => setState("Playing")} onWaiting={() => setState("Buffering")} onPause={() => { setState("Paused"); save(); }}
            onTimeUpdate={(e) => { if (Math.floor(e.currentTarget.currentTime) % 5 === 0) save(); }} onEnded={save}
            onError={async (e) => {
              const unsupported = e.currentTarget.error?.code === MediaError.MEDIA_ERR_SRC_NOT_SUPPORTED;
              setError(unsupported ? "Its format is not supported here, or the phone stopped answering." : "The connection to the phone was interrupted.");
            }} />}
      <div className="flex items-center gap-3 p-4">
        <div className="min-w-0 flex-1"><p className="truncate font-semibold">{item.name}</p><p className="num text-[13px] text-muted">{kind !== "image" && !error && `${state} from ${nameOf(item.peer)}, `}{item.height > 0 && `${item.width}×${item.height}, `}{bytes(item.size)}</p></div>
        {native && kind !== "image" && !error && <Button small icon={ExternalLink} onClick={external}>Other player</Button>}
        <IconButton icon={X} label="Close player" onClick={() => { save(); useApp.setState({ playing: null }); }} />
      </div>
    </Card>
  );
}

function MediaCard({ item, kind, onPlay }: { item: PlayableItem; kind: Kind; onPlay: () => void }) {
  const [broken, setBroken] = useState(false);
  const Icon = icons[kind];
  return (
    <button type="button" onClick={onPlay} className="group text-left">
      <span className="relative grid aspect-video place-items-center overflow-hidden rounded-2xl bg-raised text-muted">
        {broken ? <Icon size={28} aria-hidden /> : <img src={item.thumb} alt="" loading="lazy" onError={() => setBroken(true)} className="size-full object-cover transition-transform duration-300 group-hover:scale-105" />}
        {kind !== "image" && <span className="absolute grid size-14 place-items-center rounded-full bg-primary text-on-primary opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100"><Play size={20} fill="currentColor" aria-hidden /></span>}
        {item.duration_ms > 0 && <span className="num absolute right-2 bottom-2 rounded bg-black/75 px-1.5 text-xs text-white">{clock(item.duration_ms / 1000)}</span>}
      </span>
      <span className="mt-2 block truncate font-medium" title={item.name}>{item.name}</span>
      <span className="num text-[13px] text-muted">{bytes(item.size)}{item.height > 0 && `, ${Math.min(item.width, item.height)}p`}</span>
    </button>
  );
}

export function MediaScreen() {
  const dev = useApp((s) => s.snap!.devices).find((d) => online(d) && d.kind === "phone");
  const playing = useApp((s) => s.playing);
  const [kind, setKind] = useState<Kind>("video");
  const [query, setQuery] = useState("");
  const [data, setData] = useState<{ items: PlayableItem[]; total: number } | null>(null);
  const [error, setError] = useState("");
  const id = dev?.id;
  const load = useCallback((offset: number) => call<{ items: PlayableItem[]; total: number }>("list_media", { peer: id, kind, query, offset }), [id, kind, query]);
  useEffect(() => {
    if (!id) return;
    let live = true;
    setData(null); setError("");
    const t = setTimeout(() => load(0).then((d) => live && setData(d)).catch((e) => live && setError(asError(e).message)), query ? 250 : 0);
    return () => { live = false; clearTimeout(t); };
  }, [id, load, query]);
  const recent = history.read().filter((h) => h.item.peer === id && h.item.mime.startsWith(kind));
  return (
    <Page wide title="Media" actions={dev && <>
      <SearchBox label="Search media" value={query} onChange={setQuery} />
      <Segmented label="Kind" value={kind} onChange={setKind} options={[["video", "Videos"], ["audio", "Music"], ["image", "Photos"]]} />
    </>}>
      {playing && <Player key={playing.url} item={playing} />}
      {!dev ? <Card><EmptyState icon={WifiOff} title="No phone is connected">Open the app on your phone to play its videos and music here.</EmptyState></Card>
        : error ? <Card><EmptyState icon={icons[kind]} title="The phone cannot show this yet" action={<Button onClick={() => { setError(""); load(0).then(setData).catch((e) => setError(asError(e).message)); }}>Try again</Button>}>{error}</EmptyState></Card>
          : !data ? <p role="status" className="py-10 text-center text-muted">Loading…</p>
            : !data.items.length ? <Card><EmptyState icon={icons[kind]} title={query ? "Nothing matches" : "Nothing here"}>{!query && "Downloads inside apps such as YouTube or Netflix are protected and do not appear. Watch those in the app or on its website."}</EmptyState></Card>
              : <>
                {recent.length > 0 && !query && kind !== "image" && <section><h2 className="mb-3 text-[17px] font-semibold">Recently played</h2><div className="grid grid-cols-[repeat(auto-fill,minmax(200px,1fr))] gap-4">{recent.slice(0, 5).map((h) => {
                  const fresh = data.items.find((i) => i.id === h.item.id) ?? h.item;
                  return <MediaCard key={h.item.id} kind={kind} item={fresh} onPlay={() => play(h.item)} />;
                })}</div></section>}
                <section><h2 className="num mb-3 text-[17px] font-semibold">{data.total} {data.total === 1 ? "item" : "items"} on {label(dev)}</h2>
                  <div className="grid grid-cols-[repeat(auto-fill,minmax(200px,1fr))] gap-x-4 gap-y-6">{data.items.map((i) => <MediaCard key={i.id} kind={kind} item={i} onPlay={() => play(i)} />)}</div>
                </section>
                {data.items.length < data.total && <Button className="self-center" onClick={() => load(data.items.length).then((d) => setData({ total: d.total, items: [...data.items, ...d.items] })).catch(report)}>Show more</Button>}
              </>}
    </Page>
  );
}
