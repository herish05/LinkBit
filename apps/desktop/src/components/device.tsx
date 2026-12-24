import type { Device, DeviceInfo } from "@mdlink/types";
import { BatteryCharging, BatteryMedium, BellOff, BellRing, Clock, Laptop, Smartphone, Usb, Wifi, WifiOff } from "lucide-react";
import { useState } from "react";
import { act, ring, useApp } from "../store";
import { bytes, speed } from "../lib/format";
import { MiniDevice } from "./art";
import { Button, cx } from "./ui";

export const DeviceIcon = ({ kind, size = 20 }: { kind: string; size?: number }) => kind === "phone" ? <Smartphone size={size} aria-hidden /> : <Laptop size={size} aria-hidden />;
export const label = (d: Device) => d.alias ?? d.name;
export const online = (d: Device) => d.links.length > 0;

/** One badge per live link, with the measured speed once there is one. */
export function ConnectionStatus({ device }: { device: Device }) {
  if (!online(device)) return <span className="inline-flex items-center gap-1.5 text-[13px] text-muted"><WifiOff size={14} aria-hidden />Not connected</span>;
  return (
    <span className="flex flex-wrap gap-x-4 gap-y-1">
      {device.links.map((l) => {
        const Icon = l.transport === "usb" ? Usb : Wifi;
        return (
          <span key={l.transport} title={l.address} className="num inline-flex items-center gap-1.5 text-[13px] text-success">
            <Icon size={14} aria-hidden />{l.transport === "usb" ? "USB" : device.kind === "phone" ? "Wi-Fi" : "Network"}
            {l.bps != null && <span className="text-muted">{speed(l.bps)}</span>}
          </span>
        );
      })}
    </span>
  );
}

export function PeerFacts({ device }: { device: Device }) {
  const s = device.status;
  if (!s) return null;
  const Battery = s.charging ? BatteryCharging : BatteryMedium;
  return (
    <span className="num flex flex-wrap gap-x-4 text-[13px] text-muted">
      {s.battery != null && <span className="inline-flex items-center gap-1.5"><Battery size={15} aria-hidden />{s.battery}%</span>}
      {s.free_bytes != null && <span>{bytes(s.free_bytes)} free</span>}
    </span>
  );
}

/** Rings a phone that is somewhere in the room. */
export function FindPhone({ device, small }: { device: Device; small?: boolean }) {
  const r = useApp((s) => s.ringing);
  if (device.kind !== "phone" || !online(device)) return null;
  const mine = r?.id === device.id;
  if (mine && r.on) return <Button small={small} tone="primary" icon={BellOff} onClick={() => ring(device.id, false)}>Stop ringing</Button>;
  return <Button small={small} icon={BellRing} busy={mine} onClick={() => ring(device.id, true)}>Find my phone</Button>;
}

export function DeviceAvatar({ kind, live }: { kind: string; live: boolean }) {
  return <MiniDevice kind={kind} live={live} />;
}

/** Devices found on the network that are not paired yet. */
export function DeviceDiscoveryList({ devices }: { devices: DeviceInfo[] }) {
  const [busy, setBusy] = useState("");
  if (!devices.length) return <p className="text-muted">Nothing found. Open the app on the other device, on the same Wi-Fi.</p>;
  return (
    <ul className="divide-y divide-line">
      {devices.map((d) => (
        <li key={d.id} className="flex items-center gap-3 py-3 first:pt-0 last:pb-0">
          <DeviceAvatar kind={d.kind} live={false} />
          <div className="min-w-0 flex-1"><p className="truncate font-medium">{d.name}</p><p className="text-[13px] text-muted">{d.os}</p></div>
          <Button small busy={busy === d.id} onClick={async () => { setBusy(d.id); await act("pair_nearby", { id: d.id }); setBusy(""); }}>{busy === d.id ? "Pairing…" : "Pair"}</Button>
        </li>
      ))}
    </ul>
  );
}

/** Devices to send to. Several can be chosen. */
export function DevicePicker({ value, onChange }: { value: string[]; onChange: (v: string[]) => void }) {
  const devices = [...useApp((s) => s.snap?.devices ?? [])].sort((a, b) => Number(online(b)) - Number(online(a)));
  return (
    <div role="group" aria-label="Send to" className="grid gap-2">
      {devices.map((d) => {
        const on = value.includes(d.id);
        return (
          <button key={d.id} type="button" aria-pressed={on} onClick={() => onChange(on ? value.filter((x) => x !== d.id) : [...value, d.id])}
            className={cx("flex items-center gap-3 rounded-2xl border-2 p-3 text-left transition", on ? "border-primary bg-primary/10" : "border-transparent bg-raised hover:bg-line")}>
            <DeviceAvatar kind={d.kind} live={online(d)} />
            <span className="min-w-0"><span className="block truncate font-medium">{label(d)}</span>{online(d) ? <ConnectionStatus device={d} /> : <span className="flex items-center gap-1.5 text-[13px] text-muted"><Clock size={14} aria-hidden />Goes when it is back</span>}</span>
          </button>
        );
      })}
    </div>
  );
}

/** Explains the cable's state, which users otherwise cannot see. */
export function UsbHelp() {
  const snap = useApp((s) => s.snap);
  if (!snap) return null;
  const { usb, devices } = snap;
  if (devices.some((d) => d.links.some((l) => l.transport === "usb"))) return null;
  const phone = usb.devices[0];
  const text = !usb.adb_available
    ? "USB needs Android’s adb tool, which was not found on this computer. Install the “adb” package (Linux) or Android Platform Tools (Windows)."
    : !phone ? "Connect the phone with a cable and turn on USB debugging in its Developer options. The app uses it only to reach itself through the cable."
      : phone.state === "unauthorized" ? "The phone is asking whether to allow USB debugging from this computer. Unlock it and tap Allow."
        : phone.state === "ready" ? "The cable is ready. Open the app on the phone to connect."
          : `The phone is on the cable but not responding (${phone.detail || phone.state}). Unplug it and plug it in again.`;
  return <p className="flex gap-2.5 text-[13px] text-muted"><Usb size={16} className="mt-0.5 shrink-0" aria-hidden />{text}</p>;
}
