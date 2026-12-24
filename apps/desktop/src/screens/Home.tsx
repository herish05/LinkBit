import { Camera, Clapperboard, Folder, ImageIcon, type LucideIcon, Monitor, Plus, RefreshCw, ScanText, Send } from "lucide-react";
import { useState } from "react";
import { DeviceDiscoveryList, FindPhone, label, online, UsbHelp } from "../components/device";
import { HandInvite, setUpHand } from "../components/hand";
import { NowPlayingCard } from "../components/phone";
import { usePairingQr } from "../components/pairing";
import { DeviceStage } from "../components/stage";
import { running, TransferList } from "../components/transfer";
import { Button, Card, cx, Heading, Page } from "../components/ui";
import { act, capture, go, type Route, useApp } from "../store";

const actions: [Route, LucideIcon, string, string][] = [
  ["share", Send, "Send files", "Photos, videos, whole folders"],
  ["mirror", Monitor, "Mirror phone", "See and control it here"],
  ["media", Clapperboard, "Play media", "Its videos on this screen"],
  ["files", Folder, "Browse files", "Copy what you need"],
];

function FirstRun() {
  const nearby = useApp((s) => s.snap!.nearby);
  const { svg, left } = usePairingQr();
  return (
    <Page title="Connect your phone">
      <DeviceStage screen={<div role="img" aria-label="Pairing QR code" className="aspect-square h-[92%] overflow-hidden rounded-lg bg-white [&_svg]:size-full" dangerouslySetInnerHTML={{ __html: svg }} />} />
      <div className="grid gap-6 lg:grid-cols-2">
        <Card>
          <Heading>Scan to pair</Heading>
          <ol className="mt-3 list-decimal space-y-1.5 pl-5 marker:text-muted">
            <li>Open the app on your phone.</li>
            <li>Tap <b>Scan pairing code</b>.</li>
            <li>Point the camera at the laptop picture above and confirm.</li>
          </ol>
          <p className="num mt-4 text-[13px] text-muted">You only do this once, with no account and no internet.<br />New code in {left} s.</p>
        </Card>
        <Card><Heading>Or pick it from nearby</Heading><div className="mt-3"><DeviceDiscoveryList devices={nearby} /></div></Card>
      </div>
    </Page>
  );
}

export function HomeScreen() {
  const snap = useApp((s) => s.snap)!;
  const transfers = useApp((s) => s.transfers);
  const hand = useApp((s) => s.settings?.hand);
  const [chosen, setChosen] = useState("");
  const devices = [...snap.devices].sort((a, b) => Number(online(b)) - Number(online(a)));
  if (!devices.length) return <FirstRun />;
  const d = devices.find((x) => x.id === chosen) ?? devices[0];
  const live = online(d);
  const recent = [...transfers.filter(running), ...transfers.filter((t) => !running(t))].slice(0, 4);
  return (
    <Page title={live ? `Connected to ${label(d)}` : `${label(d)} is offline`} actions={<><FindPhone device={d} /><Button icon={Plus} onClick={() => useApp.setState({ pairing: true })}>Add device</Button></>}>
      {devices.length > 1 && (
        <div role="group" aria-label="Device" className="flex flex-wrap gap-2">
          {devices.map((x) => (
            <button key={x.id} type="button" aria-pressed={x === d} onClick={() => setChosen(x.id)}
              className={cx("inline-flex h-9 items-center gap-2 rounded-full px-4 text-[13.5px] font-medium transition-colors", x === d ? "bg-text text-bg" : "bg-raised text-muted hover:text-text")}>
              <span className={cx("size-2 rounded-full", online(x) ? "bg-success" : "bg-muted")} aria-hidden />{label(x)}
            </button>
          ))}
        </div>
      )}
      <DeviceStage device={d}>
        {!live && (
          <div className="mt-5 flex flex-wrap items-center justify-center gap-4">
            <Button tone="primary" icon={RefreshCw} onClick={() => act("connect", { id: d.id })}>Connect</Button>
            <p className="text-text">Open the app on {label(d)}. It connects by itself.</p>
          </div>
        )}
      </DeviceStage>
      {live && <NowPlayingCard peer={d.id} />}
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        {actions.map(([r, Icon, title, text], i) => (
          <button key={r} type="button" onClick={() => go(r)} style={{ animationDelay: `${60 + i * 50}ms` }}
            className={cx("rise group flex flex-col gap-4 rounded-card p-5 text-left transition active:scale-[.98]", i === 0 && live ? "bg-primary text-on-primary hover:brightness-108" : "bg-surface hover:bg-raised")}>
            <Icon size={24} className={cx("transition-transform duration-200 group-hover:-translate-y-0.5", (i > 0 || !live) && "text-link")} aria-hidden />
            <span><span className="block text-[16px] font-semibold tracking-[-0.01em]">{title}</span><span className={cx("text-[13px]", (i > 0 || !live) && "text-muted")}>{text}</span></span>
          </button>
        ))}
      </div>
      {live && d.kind === "phone" && (
        <section aria-label="Phone camera" className="flex flex-wrap items-center gap-3 rounded-card bg-surface p-4 pl-5">
          <Camera size={22} className="text-link" aria-hidden />
          <p className="min-w-48 flex-1"><span className="font-semibold">Use the phone’s camera</span><span className="block text-[13px] text-muted">Take it on the phone, and it is on this computer.</span></p>
          <Button icon={ImageIcon} onClick={() => capture(d.id, "photo")}>Take a photo</Button>
          <Button icon={ScanText} onClick={() => capture(d.id, "scan")}>Scan a page</Button>
        </section>
      )}
      {live && hand === false && !navigator.userAgent.includes("Windows") && <HandInvite onOpen={() => void setUpHand()} />}
      <div className="empty:hidden"><UsbHelp /></div>
      {recent.length > 0 && <section className="flex flex-col gap-3"><Heading action={<Button small tone="ghost" onClick={() => go("transfers")}>See all</Button>}>Recent transfers</Heading><TransferList items={recent} /></section>}
      {snap.nearby.length > 0 && <Card><Heading>Nearby, not paired</Heading><div className="mt-3"><DeviceDiscoveryList devices={snap.nearby} /></div></Card>}
    </Page>
  );
}
