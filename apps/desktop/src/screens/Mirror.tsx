import { ArrowLeft, Camera, Circle, Expand, Maximize, Minimize, Monitor, Square, Volume2, VolumeX, WifiOff } from "lucide-react";
import { type PointerEvent, useEffect, useRef, useState } from "react";
import { PhoneArt } from "../components/art";
import { label, online } from "../components/device";
import { Button, Card, cx, EmptyState, IconButton, Page, Select } from "../components/ui";
import { call, native, shell } from "../lib/bridge";
import { canDecode, Mirror, type MirrorStats } from "../lib/mirror";
import { act, report, toast, useApp } from "../store";

const sizes: [string, string][] = [["960", "Low, 960"], ["1280", "Medium, 1280"], ["1600", "High, 1600"], ["1920", "Very high, 1920"], ["3840", "Original"]];
const rates: [string, string][] = [["30", "30"], ["60", "60"]];
const bitrate = (size: string, fps: string) => Math.round(({ 960: 3, 1280: 6, 1600: 9, 1920: 12, 3840: 20 }[size] ?? 8) * (fps === "60" ? 1.4 : 1) * 1e6);
const idle = { state: "idle" as const, peer: "", url: "", detail: "" };

/** Where a pointer is on the phone, from 0 to 1. Accounts for bars around the picture and for cropping. */
function place(c: HTMLCanvasElement, fill: boolean, e: { clientX: number; clientY: number }) {
  const r = c.getBoundingClientRect();
  const k = (fill ? Math.max : Math.min)(r.width / c.width, r.height / c.height);
  return { x: (e.clientX - r.left - r.width / 2) / (c.width * k) + 0.5, y: (e.clientY - r.top - r.height / 2) / (c.height * k) + 0.5 };
}

function ScreenViewer({ url, peer, control, fill, onStats, muted, canvas }: {
  url: string; peer: string; control: boolean; fill: boolean; muted: boolean; onStats: (s: MirrorStats) => void; canvas: React.RefObject<HTMLCanvasElement | null>;
}) {
  const mirror = useRef<Mirror | null>(null);
  const down = useRef<{ x: number; y: number; t: number } | null>(null);
  const typed = useRef({ text: "", timer: 0 });
  const wheel = useRef(0);
  useEffect(() => {
    const m = new Mirror(canvas.current!, onStats, (error) => {
      useApp.setState({ screen: idle });
      // Nobody is watching any more, so the phone must not keep sharing.
      if (error) void call("stop_screen", { peer }).catch(() => {});
      if (error) report({ code: "CONNECTION_LOST", message: `Mirroring stopped: ${error}` });
    }, () => void call("input", { peer, action: "keyframe" }).catch(() => {}));
    mirror.current = m;
    void m.run(url);
    canvas.current!.focus();
    return () => m.close();
  }, [url]);
  useEffect(() => { if (mirror.current) mirror.current.muted = muted; }, [muted, url]);

  const send = (action: string, more = {}) => { if (control) void act("input", { peer, action, ...more }); };
  const at = (e: { clientX: number; clientY: number }) => place(canvas.current!, fill, e);
  const inside = (p: { x: number; y: number }) => p.x >= 0 && p.x <= 1 && p.y >= 0 && p.y <= 1;
  const flush = () => { clearTimeout(typed.current.timer); if (typed.current.text) send("text", { text: typed.current.text }); typed.current.text = ""; };
  const up = (e: PointerEvent) => {
    const a = down.current;
    down.current = null;
    if (!a) return;
    const b = at(e), ms = Math.round(performance.now() - a.t);
    if (Math.hypot(b.x - a.x, b.y - a.y) > 0.015) send("swipe", { x: a.x, y: a.y, x2: b.x, y2: b.y, ms: Math.max(80, ms) });
    else send(ms > 500 ? "long" : "tap", { x: a.x, y: a.y });
  };
  return (
    <canvas ref={canvas} tabIndex={0} role="img" aria-label="Phone screen"
      className={cx("size-full outline-none", fill ? "object-cover" : "object-contain", control && "cursor-pointer touch-none")}
      onPointerDown={(e) => { if (e.button === 2) return send("back"); if (!inside(at(e))) return; e.currentTarget.setPointerCapture(e.pointerId); down.current = { ...at(e), t: performance.now() }; }}
      onPointerUp={up} onContextMenu={(e) => e.preventDefault()}
      onWheel={(e) => {
        if (performance.now() - wheel.current < 160) return;
        wheel.current = performance.now();
        if (!inside(at(e))) return;
        const { x, y } = at(e), d = Math.sign(e.deltaY) * 0.22;
        send("swipe", { x, y, x2: x, y2: Math.min(0.98, Math.max(0.02, y - d)), ms: 140 });
      }}
      onKeyDown={(e) => {
        // Tab stays free so keyboard users can leave the screen.
        if (!control || e.ctrlKey || e.metaKey || e.altKey || e.key === "Tab") return;
        if (e.key === "Backspace" || e.key === "Enter") { flush(); send(e.key.toLowerCase()); }
        else if (e.key === "Escape") send("back");
        else if (e.key.length === 1) { typed.current.text += e.key; clearTimeout(typed.current.timer); typed.current.timer = window.setTimeout(flush, 90); }
        else return;
        e.preventDefault();
      }} />
  );
}

export function MirrorScreen() {
  const phones = useApp((s) => s.snap!.devices).filter((d) => online(d) && d.kind === "phone");
  const screen = useApp((s) => s.screen);
  const [peer, setPeer] = useState("");
  const [size, setSize] = useState(localStorage.mirrorSize ?? "1600");
  const [fps, setFps] = useState(localStorage.mirrorFps ?? "60");
  const [muted, setMuted] = useState(false);
  const [full, setFull] = useState(false);
  const [crop, setCrop] = useState(localStorage.mirrorFill !== "0");
  const [bar, setBar] = useState(true);
  const [stats, setStats] = useState<MirrorStats | null>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const dev = phones.find((d) => d.id === (screen.peer || peer)) ?? phones[0];
  const live = screen.state === "live";
  const [able, setAble] = useState(true);
  useEffect(() => { void canDecode().then(setAble); }, []);

  const start = (s = size, f = fps) => dev && act("start_screen", { peer: dev.id, max_size: +s, fps: +f, bitrate: bitrate(s, f), audio: true });
  // Mirroring started on the phone does not know the quality chosen here. The phone ignores a repeat.
  useEffect(() => { if (live) void call("start_screen", { peer: screen.peer, max_size: +size, fps: +fps, bitrate: bitrate(size, fps), audio: true }).catch(() => {}); }, [live]);
  const change = (s: string, f: string) => { setSize(s); setFps(f); localStorage.mirrorSize = s; localStorage.mirrorFps = f; if (live) void start(s, f); };
  const fullscreen = (on: boolean) => { setFull(on); setBar(on); if (on) setTimeout(() => setBar(false), 2500); void shell.fullscreen(on).catch(report); };
  useEffect(() => { if (!live) { setStats(null); if (full) fullscreen(false); } }, [live]);
  useEffect(() => {
    if (!live) return;
    const key = (e: KeyboardEvent) => { if (e.key === "F11") { e.preventDefault(); fullscreen(!full); } };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  }, [full, live]);
  const shot = () => canvas.current?.toBlob(async (b) => {
    if (!b) return;
    try {
      if (native) { const path = await shell.saveImage(new Uint8Array(await b.arrayBuffer())); toast("Screenshot saved.", "good", { label: "Show", run: () => void shell.reveal(path).catch(report) }); }
      else { const a = document.createElement("a"); a.href = URL.createObjectURL(b); a.download = "phone.png"; a.click(); }
    } catch (e) { report(e); }
  }, "image/png");

  if (!live) return (
    <Page title="Mirror" actions={dev && <>
      {phones.length > 1 && <Select label="Phone" value={dev.id} onChange={setPeer} options={phones.map((d) => [d.id, label(d)])} />}
      <Select label="Quality" value={size} options={sizes} onChange={(v) => change(v, fps)} />
      <Select label="Frames per second" value={fps} options={rates} onChange={(v) => change(size, v)} />
    </>}>
      <Card className="stage grid min-h-80 flex-1 place-items-center overflow-hidden">
        {!able ? <EmptyState icon={Monitor} title="This system cannot decode the stream">Update the system’s web engine (WebKitGTK 2.46 or newer, or WebView2) and install its H.264 codec. See docs/TROUBLESHOOTING.md.</EmptyState>
          : !dev ? <EmptyState icon={WifiOff} title="No phone is connected">Open the app on your phone to mirror it here.</EmptyState>
            : screen.state === "requesting" ? <EmptyState icon={Monitor} title={`Check ${label(dev)}`} action={<Button onClick={() => { void act("stop_screen", { peer: dev.id }); useApp.setState({ screen: idle }); }}>Cancel</Button>}>Android asks for permission every time a screen is shared. Allow it on the phone to continue.</EmptyState>
              : screen.state === "idle" ? (
                <div className="flex flex-wrap items-center justify-center gap-x-14 gap-y-8 px-6 py-8">
                  <PhoneArt className="w-[170px]"><Monitor size={40} strokeWidth={1.5} aria-hidden /></PhoneArt>
                  <div className="max-w-sm">
                    <h2 className="text-[30px] leading-[1.1] font-semibold tracking-[-0.02em]">Put {label(dev)} on this screen</h2>
                    <p className="mt-3">Picture and sound arrive live, over the cable or Wi-Fi. Your phone asks for permission each time.</p>
                    <Button tone="primary" icon={Monitor} className="mt-6 h-12 px-6 text-[15.5px]" onClick={() => start()}>Start mirroring</Button>
                    <p className="mt-5 text-[13px] text-muted">Protected video, such as Netflix, and most banking apps appear black. Android enforces that.</p>
                  </div>
                </div>
              )
              : <EmptyState icon={Monitor} title={screen.state === "denied" ? "The phone did not allow it" : "Mirroring could not start"}
                action={<Button tone="primary" icon={Monitor} onClick={() => start()}>Try again</Button>}>
                {screen.detail || "Try again, and choose Entire screen on the phone."}
              </EmptyState>}
      </Card>
    </Page>
  );
  const control = dev?.status?.remote_input ?? false;
  const link = dev?.links.find((l) => l.transport === screen.via);
  const rtt = link?.rtt_ms;
  const good = stats && stats.dropped === 0 && stats.late < 200;
  // Only a sideways picture can cover a computer screen without losing most of itself.
  const wide = !!stats && stats.width > stats.height;
  const fill = full && crop && wide;
  return (
    <div className={cx("flex h-full flex-col bg-bg", full ? "fixed inset-0 z-30 !bg-black" : "gap-3 py-4 pr-4")}
      onPointerMove={(e) => { if (full) setBar((b) => e.clientY < (b ? 72 : 6)); }}>
      <div className={cx("min-h-0 flex-1", !full && "overflow-hidden rounded-card bg-black")}>
        <ScreenViewer url={screen.url} peer={screen.peer} control={control} fill={fill} muted={muted} onStats={setStats} canvas={canvas} />
      </div>
      <div className={cx("flex flex-wrap items-center gap-x-2 gap-y-2", !full && "rounded-card bg-surface py-2 pr-2 pl-5", full && "absolute inset-x-0 top-0 bg-bg/90 px-4 py-2 transition-opacity focus-within:opacity-100", full && !bar && "pointer-events-none opacity-0")}>
        <div className="num mr-auto text-[13px] text-muted">
          {screen.moving ? <span className="text-warn">Connection changed, reconnecting</span> : stats && stats.width > 0 ? <><span className={good ? "text-success" : "text-warn"}>{screen.via === "usb" ? "USB" : "Wi-Fi"}{good ? "" : ", catching up"}</span>, {stats.width}×{stats.height}, {stats.fps ? `${stats.fps} fps` : "still picture"}, {(stats.kbps / 1000).toFixed(1)} Mbit/s{rtt != null && `, ${rtt.toFixed(0)} ms`}</> : "Waiting for the first picture"}
          {stats?.black && <span className="block text-warn">Black picture? Netflix, Chaupal and similar apps block screen sharing. Open them in this computer’s browser instead.</span>}
          {!control && <span className="block">Showing the screen only. Control is optional: turn it on under Mirror in the phone app.</span>}
        </div>
        {control && <div className="mr-2 flex gap-1" role="group" aria-label="Phone buttons">
          <IconButton icon={ArrowLeft} label="Back" onClick={() => act("input", { peer: screen.peer, action: "back" })} />
          <IconButton icon={Circle} label="Home" onClick={() => act("input", { peer: screen.peer, action: "home" })} />
          <IconButton icon={Square} label="Recent apps" onClick={() => act("input", { peer: screen.peer, action: "recents" })} />
        </div>}
        <Select label="Quality" value={size} options={sizes} onChange={(v) => change(v, fps)} />
        <Select label="FPS" value={fps} options={rates} onChange={(v) => change(size, v)} />
        <IconButton icon={muted ? VolumeX : Volume2} label={muted ? "Unmute" : "Mute"} onClick={() => setMuted(!muted)} />
        <IconButton icon={Camera} label="Save screenshot" onClick={shot} />
        {full && wide && <IconButton icon={Expand} label={crop ? "Show the whole phone screen" : "Fill this screen"} aria-pressed={crop} onClick={() => { localStorage.mirrorFill = crop ? "0" : "1"; setCrop(!crop); }} />}
        <IconButton icon={full ? Minimize : Maximize} label={full ? "Leave full screen (F11)" : "Full screen (F11)"} onClick={() => fullscreen(!full)} />
        <Button tone="danger" icon={Square} onClick={() => act("stop_screen", { peer: screen.peer })}>Stop</Button>
      </div>
    </div>
  );
}
