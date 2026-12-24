import type { Device } from "@mdlink/types";
import { Gauge, MonitorSmartphone, Pencil, Plus, Trash2 } from "lucide-react";
import { useState } from "react";
import { ConnectionStatus, DeviceAvatar, DeviceDiscoveryList, FindPhone, label, online, PeerFacts, UsbHelp } from "../components/device";
import { Button, Card, ConfirmationDialog, Dialog, EmptyState, field, Heading, IconButton, Page, Switch } from "../components/ui";
import { ago, fingerprint } from "../lib/format";
import { act, allowPointer, useApp } from "../store";

function DeviceCard({ d }: { d: Device }) {
  const [removing, setRemoving] = useState(false);
  const [name, setName] = useState<string | null>(null);
  const [busy, setBusy] = useState("");
  const pointer = useApp((s) => s.settings?.pointer_from);
  const run = async (cmd: string) => { setBusy(cmd); await act(cmd, { id: d.id }); setBusy(""); };
  const rtt = d.links.find((l) => l.rtt_ms != null)?.rtt_ms;
  return (
    <Card>
      <div className="flex flex-wrap items-center gap-4">
        <DeviceAvatar kind={d.kind} live={online(d)} />
        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-1"><h2 className="truncate text-[17px] font-semibold tracking-[-0.01em]">{label(d)}</h2><IconButton icon={Pencil} label={`Rename ${label(d)}`} className="!size-7" onClick={() => setName(label(d))} /></div>
          <div className="flex flex-wrap gap-x-5 gap-y-1"><ConnectionStatus device={d} /><PeerFacts device={d} /></div>
        </div>
        {online(d) ? <>
          <FindPhone device={d} small />
          <Button small icon={Gauge} busy={busy === "measure"} onClick={() => run("measure")}>{busy === "measure" ? "Measuring…" : "Test speed"}</Button>
          <Button small onClick={() => run("disconnect")}>Disconnect</Button>
        </> : <Button small tone="primary" busy={busy === "connect"} onClick={() => run("connect")}>Connect</Button>}
        <IconButton icon={Trash2} label={`Remove ${label(d)}`} onClick={() => setRemoving(true)} />
      </div>
      <div className="mt-5 rounded-2xl bg-bg/50 px-4 py-3">
        <Switch title="Accept files automatically" on={d.auto_accept} onChange={(on) => act("set_auto_accept", { id: d.id, on })}>Save files from this device without asking each time.</Switch>
        {d.kind === "phone" && <div className="mt-2"><Switch title="Use as touchpad and keyboard" on={!!pointer?.includes(d.id)} onChange={(on) => allowPointer(d.id, on)}>Open Touchpad on the phone to move the mouse, type and change slides here.</Switch></div>}
        <p className="num selectable mt-2 text-[13px] text-muted">
          {d.os}. Paired {ago(d.paired_at)}, {online(d) ? "connected now" : `last seen ${ago(d.last_seen)}`}{rtt != null && `, ${rtt.toFixed(rtt < 10 ? 1 : 0)} ms delay`}. Fingerprint {fingerprint(d.id)}
        </p>
      </div>
      {removing && <ConfirmationDialog title={`Remove ${label(d)}?`} text="It loses access immediately, and running transfers stop. You can pair again later." confirm="Remove" onConfirm={() => act("unpair", { id: d.id })} onClose={() => setRemoving(false)} />}
      {name != null && (
        <Dialog title="Rename device" onClose={() => setName(null)}>
          <form onSubmit={(e) => { e.preventDefault(); void act("rename", { id: d.id, alias: name }); setName(null); }}>
            <input autoFocus aria-label="Device name" maxLength={64} className={field} value={name} onChange={(e) => setName(e.target.value)} />
            <p className="mt-2 text-[13px] text-muted">Only shown on this computer. Leave empty to use “{d.name}”.</p>
            <div className="mt-5 flex justify-end gap-2"><Button onClick={() => setName(null)}>Cancel</Button><Button tone="primary" type="submit">Save</Button></div>
          </form>
        </Dialog>
      )}
    </Card>
  );
}

export function DevicesScreen() {
  const snap = useApp((s) => s.snap)!;
  return (
    <Page title="Devices" actions={<Button tone="primary" icon={Plus} onClick={() => useApp.setState({ pairing: true })}>Add device</Button>}>
      {snap.devices.length ? snap.devices.map((d) => <DeviceCard key={d.id} d={d} />)
        : <Card><EmptyState icon={MonitorSmartphone} title="No paired devices">Paired devices reconnect by themselves. You still approve every transfer, unless you decide otherwise.</EmptyState></Card>}
      <Card><Heading>Nearby, not paired</Heading><div className="mt-3"><DeviceDiscoveryList devices={snap.nearby} /></div></Card>
      <UsbHelp />
    </Page>
  );
}
