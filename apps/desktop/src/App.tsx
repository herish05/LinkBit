import brand from "../../../packages/design-tokens/brand.json";
import { ArrowDownUp, Bell, CircleAlert, CircleCheck, Clapperboard, Folder, House, Info, type LucideIcon, Monitor, MonitorSmartphone, Send, Settings as Cog, X } from "lucide-react";
import { AnimatePresence, motion, MotionConfig } from "motion/react";
import { useEffect, useState } from "react";
import { Mark } from "./components/art";
import { label, online } from "./components/device";
import { CallCard, useLive } from "./components/phone";
import { PairDeviceDialog, PairingCodeDialog } from "./components/pairing";
import { Button, cx, Dialog, EmptyState } from "./components/ui";
import { onFileDrop } from "./lib/bridge";
import { DevicesScreen } from "./screens/Devices";
import { FilesScreen } from "./screens/Files";
import { HomeScreen } from "./screens/Home";
import { MediaScreen } from "./screens/Media";
import { MirrorScreen } from "./screens/Mirror";
import { NotesScreen } from "./screens/Notes";
import { SettingsScreen, useTheme } from "./screens/Settings";
import { ShareScreen } from "./screens/Share";
import { TransfersScreen } from "./screens/Transfers";
import { addPaths, allowPointer, choose, dismiss, go, nameOf, type Route, useApp } from "./store";

const nav: [Route, string, LucideIcon][] = [
  ["home", "Home", House], ["notes", "Notifications", Bell], ["mirror", "Mirror", Monitor], ["share", "Share", Send], ["media", "Media", Clapperboard], ["files", "Files", Folder],
  ["transfers", "Transfers", ArrowDownUp], ["devices", "Devices", MonitorSmartphone], ["settings", "Settings", Cog],
];
const screens: Record<Route, () => React.ReactNode> = {
  home: HomeScreen, notes: NotesScreen, devices: DevicesScreen, mirror: MirrorScreen, media: MediaScreen, share: ShareScreen, files: FilesScreen, transfers: TransfersScreen, settings: SettingsScreen,
};

function NavRail() {
  const route = useApp((s) => s.route);
  const incoming = useApp((s) => s.transfers.filter((t) => t.state === "incoming").length);
  const live = useApp((s) => s.snap?.devices)?.find(online);
  const phones = useLive(), notes = useApp((s) => s.notes);
  const count = { transfers: incoming, notes: phones.reduce((n, p) => n + (notes[p]?.filter((x) => !x.call).length ?? 0), 0) };
  return (
    <aside className="flex w-[92px] shrink-0 flex-col items-center overflow-y-auto pt-5 pb-4 [scrollbar-width:none]">
      <span title={brand.name} className="mb-4 shrink-0 [@media(max-height:660px)]:hidden"><Mark size={42} /></span>
      <nav aria-label="Main" className="flex w-full flex-1 flex-col items-center gap-0.5">
        {nav.map(([key, text, Icon], i) => {
          const on = route === key;
          return (
            <button key={key} type="button" aria-current={on ? "page" : undefined} aria-label={text} title={`${text} (Ctrl+${i + 1})`} aria-keyshortcuts={`Control+${i + 1}`} onClick={() => go(key)}
              className={cx("group flex w-full shrink-0 flex-col items-center gap-0.5 py-1.5 text-[12px] [@media(max-height:660px)]:gap-0 [@media(max-height:660px)]:py-px font-medium transition-colors", key === "devices" && "mt-auto", on ? "text-text" : "text-muted hover:text-text")}>
              <span className="relative grid h-8 w-14 place-items-center">
                {on ? <motion.span layoutId="rail" transition={{ type: "spring", stiffness: 520, damping: 40 }} className="absolute inset-0 rounded-full bg-primary" />
                  : <span className="absolute inset-0 rounded-full bg-raised opacity-0 transition-opacity group-hover:opacity-100" />}
                <Icon size={20} className={cx("relative", on && "text-on-primary")} aria-hidden />
                {(key === "transfers" || key === "notes") && count[key] > 0 && <span className="num absolute -top-1 right-1 grid h-[18px] min-w-[18px] place-items-center rounded-full bg-cool px-1 text-[12px] font-semibold text-bg">{count[key] > 99 ? "99+" : count[key]}</span>}
                {key === "devices" && <span className={cx("absolute top-0.5 right-2.5 size-2.5 rounded-full ring-2 ring-bg", live ? "bg-success" : "bg-muted")} role="img" aria-label={live ? `Connected to ${label(live)}` : "No device connected"} />}
              </span>
              {text}
            </button>
          );
        })}
      </nav>
    </aside>
  );
}

function ToastNotifications() {
  const toasts = useApp((s) => s.toasts);
  // Files has its download bar at the bottom.
  const high = useApp((s) => s.route === "files");
  return (
    <div role="status" aria-live="polite" className={cx("pointer-events-none fixed right-6 z-50 flex w-96 flex-col gap-2", high ? "bottom-28" : "bottom-6")}>
      <AnimatePresence>
        {toasts.map((t) => {
          const Icon = t.tone === "bad" ? CircleAlert : t.tone === "good" ? CircleCheck : Info;
          return (
            <motion.div key={t.id} layout initial={{ opacity: 0, y: 12 }} animate={{ opacity: 1, y: 0 }} exit={{ opacity: 0 }} transition={{ duration: 0.18 }}
              className="pointer-events-auto flex items-start gap-3 rounded-2xl border border-line bg-raised p-4 shadow-2xl">
              <Icon size={18} className={cx("mt-px shrink-0", t.tone === "bad" ? "text-danger" : t.tone === "good" ? "text-success" : "text-link")} aria-hidden />
              <p className="selectable min-w-0 flex-1 break-words">{t.text}</p>
              {t.action && <button type="button" className="font-medium text-link" onClick={() => { t.action!.run(); dismiss(t.id); }}>{t.action.label}</button>}
              <button type="button" aria-label="Dismiss" className="text-muted hover:text-text" onClick={() => dismiss(t.id)}><X size={16} /></button>
            </motion.div>
          );
        })}
      </AnimatePresence>
    </div>
  );
}

export function App() {
  const { route, snap, fatal, pairing, code, pointerAsk } = useApp();
  const [over, setOver] = useState(false);
  useTheme();
  // Files can be dropped anywhere; they land in Instant Share.
  useEffect(() => {
    let off = () => {};
    void onFileDrop(setOver, (p) => { addPaths(p); go("share"); }).then((f) => { off = f; });
    return () => off();
  }, []);
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (!e.ctrlKey || e.altKey || e.shiftKey || e.metaKey || document.querySelector("dialog[open], [role=dialog]")) return;
      const page = nav[Number(e.key) - 1];
      if (page) go(page[0]);
      else if (e.key === "o") { go("share"); void choose("files"); }
      else return;
      e.preventDefault();
    };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  }, []);
  const Screen = screens[route];
  if (fatal) return <main className="grid h-full place-items-center"><EmptyState icon={CircleAlert} title="The app could not start" action={<Button onClick={() => location.reload()}>Try again</Button>}>{fatal.message}</EmptyState></main>;
  return (
    <MotionConfig reducedMotion="user">
    <div className="flex h-full">
      <NavRail />
      <main className="min-w-0 flex-1">
        {snap && <motion.div key={route} className="h-full" initial={{ opacity: 0, y: 8 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.22, ease: [0.2, 0.8, 0.2, 1] }}><Screen /></motion.div>}
      </main>
      <AnimatePresence>
        {over && (
          <motion.div initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }} transition={{ duration: 0.12 }} className="pointer-events-none fixed inset-0 z-40 grid place-items-center bg-primary text-on-primary">
            <span className="flex flex-col items-center gap-4 text-[40px] font-semibold tracking-[-0.03em]"><Send size={56} strokeWidth={1.75} aria-hidden />Let go to send</span>
          </motion.div>
        )}
      </AnimatePresence>
      {pairing && !code && <PairDeviceDialog />}
      {code && <PairingCodeDialog />}
      {pointerAsk && !code && (
        <Dialog title={`Use ${nameOf(pointerAsk)} as a touchpad?`} onClose={() => allowPointer(pointerAsk, false)}>
          <p className="text-muted">It can then move the mouse and type on this computer whenever it is connected. Allow only a phone that you keep yourself. You can turn this off again in Devices.</p>
          <div className="mt-6 flex justify-end gap-2">
            <Button onClick={() => allowPointer(pointerAsk, false)}>Not now</Button>
            <Button tone="primary" onClick={() => allowPointer(pointerAsk, true)}>Allow</Button>
          </div>
        </Dialog>
      )}
      <ToastNotifications />
      <CallCard />
    </div>
    </MotionConfig>
  );
}
