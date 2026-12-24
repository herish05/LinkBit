import type { Settings } from "@mdlink/types";
import { FolderPlus, X } from "lucide-react";
import { useEffect, useState } from "react";
import { create } from "zustand";
import { HandCard } from "../components/hand";
import { Button, Card, field, Heading, IconButton, Page, Segmented, Select, Switch } from "../components/ui";
import { native, shell } from "../lib/bridge";
import { fingerprint } from "../lib/format";
import { act, refreshSettings, report, useApp } from "../store";

type Theme = "dark" | "light" | "system";
const theme = create<{ v: Theme }>(() => ({ v: (localStorage.theme as Theme) ?? "dark" }));

export function useTheme() {
  const v = theme((s) => s.v);
  useEffect(() => {
    localStorage.theme = v;
    const q = matchMedia("(prefers-color-scheme: light)");
    const apply = () => { document.documentElement.dataset.theme = v === "system" ? (q.matches ? "light" : "dark") : v; };
    apply();
    q.addEventListener("change", apply);
    return () => q.removeEventListener("change", apply);
  }, [v]);
}

export function SettingsScreen() {
  const s = useApp((s) => s.settings);
  const snap = useApp((s) => s.snap)!;
  const v = theme((t) => t.v);
  const [name, setName] = useState(s?.device_name ?? "");
  const notes = useApp((s) => s.notes);
  const [login, setLogin] = useState(false);
  useEffect(() => { void shell.autostart().then(setLogin).catch(() => {}); }, []);
  const appName = (p: string) => Object.values(notes).flat().find((n) => n.package === p)?.app ?? p;
  if (!s) return null;
  const save = async (p: Partial<Settings>) => { if (await act("update_settings", { settings: { ...s, ...p } })) await refreshSettings(); };
  const folder = async (f: (p: string) => void) => { try { const [p] = await shell.pick("folder"); if (p) f(p); } catch (e) { report(e); } };
  return (
    <Page title="Settings">
      <Card>
        <Heading>This computer</Heading>
        <form className="mt-3 flex gap-2" onSubmit={(e) => { e.preventDefault(); void save({ device_name: name }); }}>
          <input aria-label="Name of this computer" maxLength={64} className={field} value={name} onChange={(e) => setName(e.target.value)} />
          <Button type="submit" disabled={!name.trim() || name === s.device_name}>Save</Button>
        </form>
        <p className="num selectable mt-3 text-[13px] text-muted">{snap.me.os}. Address {snap.addresses.join(", ") || "none, not on a network"}, port {snap.port}. Fingerprint {fingerprint(snap.me.id)}</p>
      </Card>
      <Card>
        <Heading action={native && <Button small tone="ghost" onClick={() => shell.quit()}>Quit LinkBit</Button>}>Always connected</Heading>
        <div className="mt-3">
          <Switch title="Keep running when the window is closed" on={s.keep_running} onChange={(keep_running) => save({ keep_running })}>LinkBit stays in the tray, so files, messages and calls still reach you.</Switch>
          <Switch title="Start when I log in" on={login} onChange={(on) => void shell.autostart(on).then(setLogin).catch(report)}>Starts quietly in the tray and connects to your phone.</Switch>
        </div>
      </Card>
      <Card>
        <Heading>From your phone</Heading>
        <div className="mt-3">
          <Switch title="Show its notifications" on={s.show_notes} onChange={(show_notes) => save({ show_notes })}>Messages and calls appear like this computer’s own notifications.</Switch>
          {s.muted_apps.length > 0 && <div className="mt-2 flex flex-wrap items-center gap-2 text-[13px] text-muted">Muted:
            {s.muted_apps.map((p) => <button key={p} type="button" title={`Unmute ${appName(p)}`} onClick={() => save({ muted_apps: s.muted_apps.filter((x) => x !== p) })} className="inline-flex h-8 items-center gap-1.5 rounded-full bg-raised px-3 text-text hover:bg-line">{appName(p)}<X size={13} aria-hidden /></button>)}
          </div>}
        </div>
      </Card>
      {(native || import.meta.env.DEV) && !navigator.userAgent.includes("Windows") && <HandCard s={s} save={save} />}
      <Card>
        <Heading>Receiving</Heading>
        <div className="mt-3 flex items-center gap-3">
          <p className="min-w-0 flex-1"><span className="font-medium">Save files in</span><span className="selectable block truncate text-[13px] text-muted" title={s.download_dir}>{s.download_dir}</span></p>
          <Button small onClick={() => folder((p) => void save({ download_dir: p }))}>Change</Button>
        </div>
        <div className="mt-3"><Switch title="Accept what the phone copies" on={s.accept_clipboard} onChange={(accept_clipboard) => save({ accept_clipboard })}>Text or a picture sent by a paired device replaces this computer’s clipboard.</Switch></div>
        <div className="mt-3"><Switch title="Copy here, paste on the phone" on={s.share_clipboard} onChange={(share_clipboard) => save({ share_clipboard })}>Text and pictures you copy on this computer go to connected phones by themselves. That includes passwords you copy.</Switch></div>
        <div className="mt-3"><Switch title="Open links from the phone" on={s.open_links} onChange={(open_links) => save({ open_links })}>A link you share to this computer opens in your browser at once. When off, you are asked first.</Switch></div>
      </Card>
      <Card>
        <Heading action={<Button small icon={FolderPlus} onClick={() => folder((p) => void save({ shared_dirs: [...new Set([...s.shared_dirs, p])] }))}>Share a folder</Button>}>Shared with paired devices</Heading>
        <p className="mt-1 text-[13px] text-muted">Paired devices can browse and download from these folders, but not change them. The folder for received files is always included.</p>
        <ul className="mt-3 space-y-1">
          {s.shared_dirs.map((d) => <li key={d} className="flex items-center gap-2"><span className="min-w-0 flex-1 truncate" title={d}>{d}</span><IconButton icon={X} label={`Stop sharing ${d}`} onClick={() => save({ shared_dirs: s.shared_dirs.filter((x) => x !== d) })} /></li>)}
        </ul>
      </Card>
      <Card className="flex flex-wrap items-center gap-x-8 gap-y-4">
        <div className="mr-auto"><Heading>Appearance</Heading></div>
        <Segmented label="Theme" value={v} onChange={(v) => theme.setState({ v })} options={[["dark", "Dark"], ["light", "Light"], ["system", "System"]]} />
      </Card>
      <Card>
        <Heading>Advanced</Heading>
        <div className="mt-3"><Select label="Transfer block size" value={String(s.chunk_kib)} onChange={(c) => void save({ chunk_kib: +c })} options={[["256", "256 KB, for weak connections"], ["1024", "1 MB, recommended"], ["4096", "4 MB, for very fast links"]]} /></div>
      </Card>
      <Card>
        <Heading>Keyboard shortcuts</Heading>
        <dl className="mt-3 grid grid-cols-[auto_1fr] items-center gap-x-5 gap-y-2.5 text-[13.5px]">
          {[["Ctrl + 1 to 9", "Go to a page, in the order of the side bar"], ["Ctrl + F", "Search in Files and Media"], ["Ctrl + O", "Choose files to send"], ["F11", "Full screen while mirroring"]].map(([k, t]) => (
            <div key={k} className="contents"><dt><kbd className="rounded-md bg-raised px-2 py-1 font-sans text-[13px] font-medium">{k}</kbd></dt><dd className="text-muted">{t}</dd></div>
          ))}
        </dl>
      </Card>
      <p className="max-w-2xl text-[13px] text-muted">Everything travels directly between your paired devices, encrypted with TLS 1.3. There is no account, no server and no tracking. History and settings stay on this computer.</p>
    </Page>
  );
}
