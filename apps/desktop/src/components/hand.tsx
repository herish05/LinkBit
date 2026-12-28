import type { Settings } from "@mdlink/types";
import { ArrowLeft, ArrowRight, Check, CircleAlert, ImageIcon, PlayCircle } from "lucide-react";
import { animate, AnimatePresence, motion, useReducedMotion } from "motion/react";
import { useEffect, useRef, useState } from "react";
import { type HandView, noHand, onHand, shell } from "../lib/bridge";
import { act, refreshSettings, report, useApp } from "../store";
import { LaptopArt, PhoneArt } from "./art";
import { Button, Card, cx, Heading, Switch } from "./ui";

type Pt = readonly [number, number];
/** Two real hands as the recogniser sees them, wrist at the bottom, in a square of 100. */
const OPEN: Pt[] = [[50, 92], [63, 84], [70, 71], [75, 59], [80, 50], [59, 58], [61, 40], [61, 30], [60, 23], [50, 58], [49, 39], [47, 28], [45, 19], [42, 60], [38, 43], [36, 33], [33, 26], [35, 64], [30, 52], [28, 44], [25, 39]];
const FIST: Pt[] = [[50, 92], [63, 87], [73, 72], [70, 59], [57, 55], [60, 56], [64, 49], [64, 62], [62, 67], [50, 58], [54, 49], [55, 67], [51, 69], [41, 60], [45, 52], [47, 69], [43, 72], [30, 64], [35, 59], [39, 69], [36, 72]];
const mix = (k: number): Pt[] => OPEN.map((p, i) => [p[0] + (FIST[i][0] - p[0]) * k, p[1] + (FIST[i][1] - p[1]) * k]);
const line = (p: Pt[]) => p.map((q, i) => `${i ? "L" : "M"}${q[0].toFixed(1)} ${q[1].toFixed(1)}`).join("");

/** A hand from its 21 points. `gap` is the colour behind it, which keeps the fingers apart. */
function HandShape({ at, k = 1, fill, gap }: { at: Pt[]; /** Finger width */ k?: number; fill: string; gap: string }) {
  // The wrist is one point; a real one is about half as wide as the palm.
  const wide = (s: number): Pt => [at[0][0] + s * (at[5][0] - at[17][0]), at[0][1] + s * (at[5][1] - at[17][1])];
  const fingers = [17, 13, 9, 5, 1].map((b) => line(at.slice(b, b + 4)));
  return (
    <g fill="none" strokeLinecap="round" strokeLinejoin="round">
      <path d={`${line([wide(-0.24), wide(0.24), ...[1, 5, 9, 13, 17].map((i) => at[i])])}Z`} fill={fill} stroke={fill} strokeWidth={9 * k} />
      {fingers.map((d, i) => <g key={i}><path d={d} stroke={gap} strokeWidth={11.5 * k} /><path d={d} stroke={fill} strokeWidth={8.5 * k} /></g>)}
    </g>
  );
}

export function HandIcon({ closed, size = 64, fill = "var(--primary)", gap = "var(--surface)" }: { closed: boolean; size?: number; fill?: string; gap?: string }) {
  const [k, setK] = useState(closed ? 1 : 0);
  const now = useRef(k);
  useEffect(() => animate(now.current, closed ? 1 : 0, { duration: 0.32, ease: [0.3, 1.2, 0.5, 1], onUpdate: (v) => { now.current = v; setK(v); } }).stop, [closed]);
  return <svg viewBox="8 8 84 92" width={size} height={size} aria-hidden><HandShape at={mix(k)} fill={fill} gap={gap} /></svg>;
}

/** The same drawing, closed as far as the real hand is. */
function FollowIcon({ curl, size }: { curl: number; size: number }) {
  const [k, setK] = useState(curl);
  const now = useRef(k);
  useEffect(() => animate(now.current, curl, { duration: 0.14, ease: "linear", onUpdate: (v) => { now.current = v; setK(v); } }).stop, [curl]);
  return <svg viewBox="8 8 84 92" width={size} height={size} aria-hidden><HandShape at={mix(k)} fill={k > 0.6 ? "var(--primary)" : "var(--text)"} gap="var(--surface)" /></svg>;
}

/** The hand in front of the camera. Only its points are shown; there is no picture. */
function LiveHand({ v, className }: { v: HandView; className?: string }) {
  const at = v.points.map((p): Pt => [p[0] * 400, p[1] * 300]);
  const size = at.length ? Math.hypot(at[0][0] - at[9][0], at[0][1] - at[9][1]) : 0;
  return <svg viewBox="0 0 400 300" className={className} role="img" aria-label={at.length ? `Your hand: ${words[v.pose] ?? "seen"}` : "No hand in view"}>
    {at.length > 0 && <HandShape at={at} k={size / 34} fill={v.pose === "fist" ? "var(--primary)" : "var(--cool)"} gap="var(--raised)" />}
  </svg>;
}
const words: Record<string, string> = { open: "open", fist: "closed", two: "two fingers", other: "seen" };

const ease = (t: number) => (t <= 0 ? 0 : t >= 1 ? 1 : t * t * (3 - 2 * t));

/** A hand takes a picture from the phone, carries it over and lets go. */
export function GrabDemo({ className }: { className?: string }) {
  const still = useReducedMotion();
  const [t, setT] = useState(0.5);
  useEffect(() => {
    if (still) return;
    const c = animate(0, 1, { duration: 4.6, repeat: Infinity, ease: "linear", onUpdate: setT });
    return () => c.stop();
  }, [still]);
  const close = ease((t - 0.16) / 0.07) - ease((t - 0.62) / 0.07), move = ease((t - 0.28) / 0.3), land = ease((t - 0.64) / 0.1), out = ease((t - 0.9) / 0.08), come = ease(t / 0.1);
  const picture = <ImageIcon size={18} aria-hidden />;
  return (
    <div aria-hidden className={cx("stage relative h-44 overflow-hidden rounded-card", className)}>
      <div className="absolute top-5 left-[12%] w-[66px]"><PhoneArt><span className="grid size-10 place-items-center rounded-lg bg-white/25" style={{ opacity: 1 - 0.75 * close * (1 - move), transform: `scale(${1 - 0.12 * close * (1 - move)})` }}>{picture}</span></PhoneArt></div>
      <div className="absolute right-[7%] bottom-6 w-[210px]"><LaptopArt><span className="grid h-[64%] w-[52%] place-items-center rounded-md bg-white/25" style={{ opacity: land * (1 - out), transform: `scale(${1.5 - 0.5 * land})` }}>{picture}</span></LaptopArt></div>
      <div className="absolute top-[52px]" style={{ left: `calc(12% + 26px + ${move} * (81% - 150px))`, opacity: come * (1 - out), transform: `translateY(${(1 - come) * 24 - Math.sin(move * Math.PI) * 16}px)` }}>
        <span className="absolute -top-3 -left-2 grid size-8 place-items-center rounded-lg bg-primary text-on-primary shadow-lg" style={{ opacity: close > 0.5 && land < 0.1 ? 1 : 0, transform: "rotate(-9deg)" }}>{picture}</span>
        <svg viewBox="8 8 84 92" width="84" height="84" className="relative drop-shadow-lg"><HandShape at={mix(close)} fill="var(--text)" gap="var(--stage-warm, var(--surface))" /></svg>
      </div>
    </div>
  );
}

export function useHand(): HandView {
  const [v, set] = useState<HandView>(noHand);
  useEffect(() => {
    let off = () => {}, gone = false;
    void onHand(set).then((f) => { if (gone) f(); else off = f; });
    void shell.handState().then(set).catch(() => {});
    return () => { gone = true; off(); };
  }, []);
  return v;
}

/** Home, until it is on: what it is and how to start. */
export function HandInvite({ onOpen }: { onOpen: () => void }) {
  return (
    <section aria-label="Grab and drop" className="grid items-center gap-x-8 gap-y-4 overflow-hidden rounded-card bg-surface sm:grid-cols-[1.25fr_1fr]">
      <GrabDemo className="rounded-none" />
      <div className="px-6 pb-6 sm:px-0 sm:py-5 sm:pr-7">
        <Heading>Grab it there, drop it here</Heading>
        <p className="mt-1 mb-4 text-[13.5px] text-muted">Close your hand in front of the phone to pick up what it shows. Open your hand in front of this computer, and it is here.</p>
        <Button onClick={onOpen}>Set up hand gestures</Button>
      </div>
    </section>
  );
}

export function HandCard({ s, save }: { s: Settings; save: (p: Partial<Settings>) => Promise<void> }) {
  const [on, setOn] = useState(false);
  return (
    <div id="hand"><Card>
      <Heading action={<Button small onClick={() => setOn(!on)}>{on ? "Stop" : "Try it"}</Button>}>Hand gestures</Heading>
      {on ? <Practice /> : <GrabDemo className="mt-4" />}
      <div className="mt-4">
        <Switch title="Drop here by hand" on={s.hand} onChange={(hand) => save({ hand })}>The webcam turns on when the phone sees your open hand, so it is ready in time, and stays on for up to 30 seconds after you grab something there. Hold your open hand in front of it, and the picture opens here.</Switch>
        <Switch title="Also grab from this computer" on={s.hand && s.hand_watch} onChange={(hand_watch) => save(hand_watch ? { hand: true, hand_watch } : { hand_watch, hand_more: false })}>Close an open hand to pick up the window in front. The webcam stays on while a phone is connected, so turn this off before a video call.</Switch>
        <Switch title="Wave and pause" on={s.hand && s.hand_watch && s.hand_more} onChange={(hand_more) => save(hand_more ? { hand: true, hand_watch: true, hand_more } : { hand_more })}>Wave left or right to turn pages, slides and photos. Hold up two fingers to pause or play. This also keeps the webcam on.</Switch>
      </div>
      <p className="mt-3 text-[13px] text-muted">Your hand is read on this computer. Webcam pictures are not saved and not sent.</p>
    </Card></div>
  );
}

function Practice() {
  const v = useHand();
  useEffect(() => {
    const go = () => void shell.handPractice(true).catch(report);
    go();
    const i = setInterval(go, 20_000);
    return () => { clearInterval(i); void shell.handPractice(false).catch(() => {}); };
  }, []);
  const held = v.phase === "grabbed";
  const say = v.phase === "error" ? v.detail : v.phase === "landed" ? "Dropped. That is all there is to it." : held ? "You are holding it. Now open your hand."
    : v.phase === "wave" ? "That was a wave." : v.phase === "two" ? "Two fingers: pause or play." : v.points.length ? "Hold your hand open and still, then close it." : "Show your open hand to the webcam.";
  return (
    <div className="mt-4 grid items-center gap-6 rounded-card bg-raised p-5 sm:grid-cols-[1.2fr_1fr]">
      <LiveHand v={v} className="aspect-[4/3] w-full rounded-2xl bg-bg/40" />
      <div aria-live="polite">
        <motion.span animate={{ scale: held ? 1 : 0.86, rotate: held ? -8 : 0 }} className={cx("grid size-20 place-items-center rounded-2xl transition-colors", held ? "bg-primary text-on-primary" : v.phase === "landed" ? "bg-cool text-bg" : "bg-surface text-muted")}><ImageIcon size={34} aria-hidden /></motion.span>
        <p className="mt-4 text-[17px] font-semibold tracking-[-0.01em]">{say}</p>
        <p className="mt-1 text-[13px] text-muted">Practice only. Nothing is picked up or sent.</p>
      </div>
    </div>
  );
}

/** Where the picture is: carried by the hand, given away, or landed here. */
const carried = {
  grabbed: { from: { y: -40, scale: 3, opacity: 0, rotate: 0 }, to: { y: -34, scale: 1, opacity: 1, rotate: -7 }, out: { opacity: 0 } },
  taken: { from: { y: -34, scale: 1, opacity: 1, rotate: -7 }, to: { y: -250, scale: 0.5, opacity: 0, rotate: 8 }, out: { opacity: 0 } },
  landed: { from: { y: -230, scale: 0.4, opacity: 0, rotate: -16 }, to: { y: -74, scale: 1.25, opacity: 1, rotate: 0 }, out: { scale: 3.2, opacity: 0 } },
} as const;

/** The message over other windows. It is a window of its own that takes no clicks. */
export function HandOverlay() {
  const v = useHand();
  const live = v.phase === "ready" || v.phase === "looking";
  const [title, text] = v.phase === "ready" ? (v.near ? ["A little too close", "Move your hand back from the webcam."] : ["I see your hand", "Close it to pick up this window."])
    : v.phase === "looking" ? [`${v.holder} holds a ${v.what || "file"}`, v.pose === "fist" ? "Now open your hand." : v.pose === "open" ? "Hold it open to drop it here." : "Show your open hand to the webcam."]
    : v.phase === "grabbed" ? ["It is in your hand", v.detail]
    : v.phase === "taken" ? [`Dropped on ${v.detail || "the other device"}`, "It is on its way."]
    : v.phase === "dropping" ? ["Dropping it here", `From ${v.detail}`]
    : v.phase === "landed" ? ["It is here", v.detail]
    : v.phase === "error" ? ["That did not work", v.detail]
    : [v.detail, ""];
  const fly = v.thumb && v.phase in carried ? carried[v.phase as keyof typeof carried] : null;
  const counts = v.phase === "looking" || v.phase === "grabbed";
  return (
    <div className="grid h-full place-items-end justify-center p-5" role="status" aria-live="polite">
      <AnimatePresence>
        {v.phase !== "off" && (
          <motion.div initial={{ opacity: 0, y: 60, scale: 0.9 }} animate={{ opacity: 1, y: 0, scale: 1 }} exit={{ opacity: 0, y: 40, scale: 0.94 }} transition={{ type: "spring", stiffness: 420, damping: 30 }}
            className="relative flex w-[400px] items-center gap-4 rounded-[28px] border border-line bg-surface p-4 pr-6">
            {/* The edge fills while the hand closes, so it is clear that the hand is followed. */}
            {live && <svg className="pointer-events-none absolute -inset-px size-[calc(100%+2px)] overflow-visible" aria-hidden>
              <rect x="1" y="1" width="calc(100% - 2px)" height="calc(100% - 2px)" rx="27" fill="none" strokeWidth="3" strokeLinecap="round" stroke={v.curl > 0.6 ? "var(--primary)" : "var(--cool)"} pathLength={1} strokeDasharray={`${v.points.length ? Math.max(0.04, v.curl) : 0} 1`} style={{ transition: "stroke-dasharray .14s linear, stroke .2s", opacity: v.points.length ? 1 : 0 }} />
            </svg>}
            <span className="relative grid size-[88px] shrink-0 place-items-center">
              <span className="stage absolute inset-0 overflow-hidden rounded-[20px]" />
              {v.phase === "looking" && !v.points.length && <span className="ripple absolute size-12 rounded-full border-2 border-primary" />}
              <AnimatePresence>
                {fly && <motion.img key={v.phase + v.thumb.length} src={v.thumb} alt="" initial={fly.from} animate={fly.to} exit={fly.out} transition={{ type: "spring", stiffness: 260, damping: 24 }}
                  className="absolute max-h-[104px] max-w-[116px] rounded-xl border-2 border-white/80 object-contain shadow-xl" />}
              </AnimatePresence>
              <span className="relative">
                {v.phase === "error" ? <CircleAlert size={34} className="text-danger" aria-hidden />
                  : v.phase === "two" ? <PlayCircle size={36} className="text-link" aria-hidden />
                  : v.phase === "wave" ? (v.detail === "Next" ? <ArrowRight size={36} className="text-link" aria-hidden /> : <ArrowLeft size={36} className="text-link" aria-hidden />)
                  : v.phase === "landed" || v.phase === "taken" ? <motion.span initial={{ scale: 0 }} animate={{ scale: 1 }} transition={{ type: "spring", stiffness: 500, damping: 20, delay: 0.22 }} className={cx("grid place-items-center rounded-full bg-cool text-bg", v.thumb && v.phase === "landed" ? "size-11 translate-y-3" : "size-14")}><Check size={v.thumb && v.phase === "landed" ? 20 : 28} strokeWidth={2.6} aria-hidden /></motion.span>
                  : live && v.points.length ? <FollowIcon curl={v.curl} size={66} />
                  : <HandIcon closed={v.phase === "grabbed" || v.phase === "looking"} size={66} fill={v.phase === "grabbed" ? "var(--primary)" : "var(--text)"} gap="var(--surface)" />}
              </span>
            </span>
            <span className="min-w-0"><b className="block truncate text-[17px] font-semibold tracking-[-0.01em]">{title}</b><span className="line-clamp-2 text-[13.5px] text-muted">{text}</span></span>
            {counts && v.stays > 0 && <motion.span key={v.phase} aria-hidden initial={{ scaleX: 1 }} animate={{ scaleX: 0 }} transition={{ duration: v.stays / 1000, ease: "linear" }} className="absolute inset-x-7 bottom-[7px] h-[3px] origin-left rounded-full bg-primary" />}
          </motion.div>
        )}
      </AnimatePresence>
    </div>
  );
}

/** Turns the feature on from Home and shows where its settings are. */
export async function setUpHand() {
  const s = useApp.getState().settings;
  if (s && await act("update_settings", { settings: { ...s, hand: true } })) await refreshSettings();
  useApp.setState({ route: "settings" });
  setTimeout(() => document.getElementById("hand")?.scrollIntoView({ block: "center", behavior: "smooth" }), 300);
}
