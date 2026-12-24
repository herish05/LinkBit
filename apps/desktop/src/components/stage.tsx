import type { Device, Transfer } from "@mdlink/types";
import { BatteryCharging, BatteryMedium, FileIcon, Monitor, Smartphone, Usb, Wifi, WifiOff } from "lucide-react";
import { AnimatePresence, motion } from "motion/react";
import type { ReactNode } from "react";
import { bytes, speed } from "../lib/format";
import { go, useApp } from "../store";
import { LaptopArt, PhoneArt } from "./art";
import { label, online } from "./device";
import { cx } from "./ui";

/** How full the receiving screen is. */
const Level = ({ value }: { value: number }) => (
  <span aria-hidden className="absolute inset-0 origin-bottom bg-white/22 transition-transform duration-500 ease-out" style={{ transform: `scaleY(${value})` }} />
);

/** The tick appears on the device that now has the file. */
function Arrived({ text }: { text: string }) {
  return (
    <motion.span key="arrived" initial={{ opacity: 0 }} animate={{ opacity: 1 }} exit={{ opacity: 0 }} transition={{ duration: 0.2 }} className="absolute inset-0 z-10 grid place-items-center bg-[#0f6b45] text-white">
      <span className="flex flex-col items-center gap-3">
        <span className="relative grid size-14 place-items-center">
          <span className="ripple-once absolute inset-0 rounded-full bg-white/50" />
          <motion.span initial={{ scale: 0 }} animate={{ scale: 1 }} transition={{ type: "spring", stiffness: 420, damping: 18 }} className="relative grid size-14 place-items-center rounded-full bg-white text-[#0f6b45]">
            <svg viewBox="0 0 24 24" width="30" height="30" fill="none" stroke="currentColor" strokeWidth="3" strokeLinecap="round" strokeLinejoin="round" aria-hidden>
              <motion.path d="M5 12.5l4.5 4.5L19 7.5" initial={{ pathLength: 0 }} animate={{ pathLength: 1 }} transition={{ delay: 0.18, duration: 0.35, ease: "easeOut" }} />
            </svg>
          </motion.span>
        </span>
        <span className="text-[13px] font-semibold">{text}</span>
      </span>
    </motion.span>
  );
}

/** The connection itself. Files run in the direction the data does. */
export function LinkBeam({ device, moving }: { device?: Device; moving?: Transfer }) {
  const live = !!device && online(device);
  const usb = device?.links.some((l) => l.transport === "usb");
  const best = device?.links.find((l) => l.transport === (usb ? "usb" : "network"));
  const Icon = !live ? WifiOff : usb ? Usb : Wifi;
  const rate = moving ? moving.bps : best?.bps;
  return (
    <div className="flex min-w-0 flex-col items-center gap-3">
      <span className="num text-center text-[13px] font-medium text-text">{live ? (rate ? speed(rate) : "Connected") : "Not connected"}</span>
      <div className="link relative h-10 w-full">
        <motion.div key={live ? "on" : "off"} initial={{ scaleX: 0 }} animate={{ scaleX: 1 }} transition={{ duration: 0.6, ease: [0.2, 0.8, 0.2, 1] }} className={cx("absolute inset-x-0 top-[18.5px] h-[3px] rounded-full", live ? "beam" : "beam-off")} />
        {moving && [0, 1, 2].map((i) => (
          <span key={i} aria-hidden className={cx("parcel absolute top-[3px] left-0 grid h-[34px] w-[28px] place-items-center rounded-[8px] text-[#1f0b00] shadow-lg", moving.outgoing ? "bg-primary" : "parcel-back bg-cool")} style={{ animationDelay: `${i * -0.6}s` }}><FileIcon size={15} /></span>
        ))}
      </div>
      <span className={cx("inline-flex h-8 items-center gap-2 rounded-full bg-bg/70 px-3.5 text-[13px] font-medium", live ? "text-text" : "text-muted")}>
        <Icon size={15} aria-hidden />{!live ? "Offline" : usb ? "USB cable" : device!.kind === "phone" ? "Wi-Fi" : "Network"}
      </span>
    </div>
  );
}

function PhoneFace({ d }: { d: Device }) {
  const s = d.status;
  if (!online(d)) return <span className="px-2 text-center text-[12px] text-white/65">Open the app here</span>;
  if (s?.battery == null) return <Smartphone size={30} aria-hidden />;
  const Battery = s.charging ? BatteryCharging : BatteryMedium;
  return (
    <span className="num flex flex-col items-center leading-tight">
      <span className="text-[30px] font-semibold tracking-[-0.03em]">{s.battery}%</span>
      <span className="flex items-center gap-1 text-[12px] text-white/90"><Battery size={14} aria-hidden />{s.charging ? "Charging" : "Battery"}</span>
      {s.free_bytes != null && <span className="mt-3 text-center text-[12px] text-white/90">{bytes(s.free_bytes)}<br />free</span>}
    </span>
  );
}

const Name = ({ children, sub }: { children: ReactNode; sub: string }) => (
  <p className="mt-4 text-center"><span className="block truncate font-semibold">{children}</span><span className="block truncate text-[13px] text-muted">{sub}</span></p>
);

/** The computer, the other device and the link between them, showing their real state. */
export function DeviceStage({ device, screen, children }: { device?: Device; screen?: ReactNode; children?: ReactNode }) {
  const me = useApp((s) => s.snap!.me);
  const finished = useApp((s) => (s.finished && s.finished.peer === device?.id ? s.finished : null));
  const asked = useApp((s) => s.transfers.some((t) => t.state === "waiting" && t.outgoing && t.peer === device?.id));
  const mirroring = useApp((s) => s.screen.state === "live" && s.screen.peer === device?.id);
  const moving = useApp((s) => s.transfers.find((t) => t.state === "active" && t.peer === device?.id));
  const live = !!device && online(device);
  const waiting = asked && live;
  const now = live ? moving : undefined;
  const phone = !device || device.kind === "phone";
  const percent = now?.total ? Math.floor((now.done / now.total) * 100) : 0;
  const face = device ? <PhoneFace d={device} /> : <span className="px-2 text-center text-[12px] text-white/75">Scan the code</span>;
  return (
    <section aria-label="Connection" className="stage relative overflow-hidden rounded-[28px] px-6 pt-8 pb-7 lg:px-10">
      <div className={cx("mx-auto grid items-center gap-4 lg:gap-7", screen ? "max-w-[1000px] grid-cols-[minmax(0,2.4fr)_minmax(90px,1fr)_minmax(0,.9fr)]" : "max-w-[900px] grid-cols-[minmax(0,1.55fr)_minmax(90px,1fr)_minmax(0,1.05fr)]")}>
        <div className="min-w-0">
          <LaptopArt>
            {now && !now.outgoing && <Level value={percent / 100} />}
            <AnimatePresence>{finished && !finished.outgoing && <Arrived text="Received and checked" />}</AnimatePresence>
            {screen ?? (now
              ? <span className="num relative w-full min-w-0 px-4 text-center"><span className="block text-[44px] leading-none font-semibold tracking-[-0.03em]">{percent}%</span><span className="mt-2 block truncate text-[13px] text-white/90">{now.outgoing ? "Sending" : "Receiving"} {now.name}</span></span>
              : <span className="px-4 text-center"><span className="block text-[19px] font-semibold tracking-[-0.01em]">{waiting ? "Waiting for Accept" : mirroring ? "Mirroring now" : live ? "Drop files here" : "Waiting"}</span><span className="mt-1 block text-[13px] text-white/90">{waiting ? `Tap it on ${label(device!)}` : mirroring ? `Showing ${label(device!)}` : live ? `They go straight to ${label(device!)}` : device ? `for ${label(device)}` : "for your phone"}</span></span>)}
          </LaptopArt>
          <Name sub="This computer">{me.name}</Name>
        </div>
        <div className="pb-14"><LinkBeam device={device} moving={now} /></div>
        <div className="min-w-0">
          {phone
            ? live
              ? <div className={cx("relative mx-auto w-[132px]", waiting && "knock")}>
                {waiting && [0, 0.8].map((d) => <span key={d} aria-hidden className="ripple absolute inset-0 m-auto size-[132px] rounded-full border-2 border-primary" style={{ animationDelay: `${d}s` }} />)}
                <button type="button" aria-label={`Show the screen of ${label(device!)}`} onClick={() => go("mirror")} className="group relative block w-full rounded-[26px] transition-transform duration-200 hover:-translate-y-1.5">
                <PhoneArt>
                  {now?.outgoing && <Level value={percent / 100} />}
                  <AnimatePresence>{finished?.outgoing && <Arrived text="Delivered" />}</AnimatePresence>
                  <span className="relative">{face}</span>
                </PhoneArt>
                <span className="absolute inset-x-3 bottom-4 flex h-8 items-center justify-center gap-1.5 rounded-full bg-black/55 text-[12px] font-medium text-white opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100"><Monitor size={13} aria-hidden />View</span>
              </button></div>
              : <PhoneArt off={!!device} className="mx-auto w-[132px]">{face}</PhoneArt>
            : <LaptopArt off={!live} className="mx-auto max-w-[260px]"><span className="text-[13px] text-white/90">{live ? "Connected" : "Offline"}</span></LaptopArt>}
          <Name sub={device ? device.os : "Not paired yet"}>{device ? label(device) : "Your phone"}</Name>
        </div>
      </div>
      {children}
    </section>
  );
}
