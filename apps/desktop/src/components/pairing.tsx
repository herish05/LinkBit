import QRCode from "qrcode";
import { useEffect, useState } from "react";
import { call } from "../lib/bridge";
import { act, report, useApp } from "../store";
import { DeviceDiscoveryList } from "./device";
import { Button, Dialog } from "./ui";

const LIFETIME = 120;

/** A one-time pairing code, replaced just before the secret in it expires. */
export function usePairingQr() {
  const [svg, setSvg] = useState("");
  const [age, setAge] = useState(0);
  const load = () => call<string>("new_qr").then((u) => QRCode.toString(u, { type: "svg", margin: 2, errorCorrectionLevel: "M" })).then((s) => { setSvg(s); setAge(0); }).catch(report);
  useEffect(() => {
    void load();
    const t = setInterval(() => setAge((a) => a + 1), 1000);
    return () => { clearInterval(t); void call("cancel_qr").catch(() => {}); };
  }, []);
  useEffect(() => { if (age >= LIFETIME - 5) void load(); }, [age]);
  return { svg, left: Math.max(0, LIFETIME - 5 - age) };
}

function QRCodeView() {
  const { svg, left } = usePairingQr();
  return (
    <div className="stage flex items-center gap-7 rounded-card p-6">
      <div role="img" aria-label="Pairing QR code" className="size-52 shrink-0 overflow-hidden rounded-2xl bg-white [&_svg]:size-full" dangerouslySetInnerHTML={{ __html: svg }} />
      <div>
        <ol className="list-decimal space-y-2 pl-4 marker:text-muted">
          <li>Open the app on your phone.</li>
          <li>Tap <b>Devices</b>, then <b>Add</b>.</li>
          <li>Point the camera here and confirm.</li>
        </ol>
        <p className="num mt-4 text-[13px] text-text">Works once. New code in {left} s.</p>
      </div>
    </div>
  );
}

export function PairDeviceDialog() {
  const nearby = useApp((s) => s.snap?.nearby ?? []);
  const close = () => useApp.setState({ pairing: false });
  return (
    <Dialog title="Add device" onClose={close} width="max-w-2xl">
      <QRCodeView />
      <h3 className="mt-6 mb-3 text-[17px] font-semibold">Or pair with a device nearby</h3>
      <DeviceDiscoveryList devices={nearby} />
      <div className="mt-6 flex justify-end"><Button onClick={close}>Close</Button></div>
    </Dialog>
  );
}

export function PairingCodeDialog() {
  const c = useApp((s) => s.code)!;
  const answer = (accept: boolean) => {
    useApp.setState({ code: accept ? { ...c, sent: true } : null });
    void act("answer_code", { accept });
  };
  return (
    <Dialog title={`Pair with ${c.device.name}?`} onClose={() => answer(false)}>
      <p className="text-muted">Check that {c.device.name} shows the same number. If it does not, someone may be interfering: cancel.</p>
      <p className="num stage my-6 rounded-card py-8 text-center text-[52px] leading-none font-semibold tracking-[0.08em]">{c.code.slice(0, 3)} {c.code.slice(3)}</p>
      <div className="flex items-center justify-end gap-2">
        {c.sent && <span className="mr-auto text-[13px] text-muted">Now confirm on the other device.</span>}
        <Button onClick={() => answer(false)}>Cancel</Button>
        <Button tone="primary" busy={c.sent} onClick={() => answer(true)}>They match</Button>
      </div>
    </Dialog>
  );
}
