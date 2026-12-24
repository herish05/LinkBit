import { Bell, BellRing, WifiOff } from "lucide-react";
import { AnimatePresence } from "motion/react";
import { NoteCard, NowPlayingCard, useLive } from "../components/phone";
import { Button, Card, EmptyState, Page } from "../components/ui";
import { act, nameOf, useApp } from "../store";

export function NotesScreen() {
  const phones = useApp((s) => s.snap!.devices).filter((d) => d.kind === "phone").map((d) => d.id);
  const live = useLive().filter((id) => phones.includes(id));
  const notes = useApp((s) => s.notes);
  const all = live.flatMap((peer) => (notes[peer] ?? []).filter((n) => !n.call).map((n) => ({ peer, n }))).sort((a, b) => b.n.time - a.n.time);
  return (
    <Page title="Notifications" actions={all.length > 0 && <Button onClick={() => { for (const { peer, n } of all) void act("note_act", { peer, id: n.id, action: -1 }); }}>Dismiss all</Button>}>
      {live.map((p) => <NowPlayingCard key={p} peer={p} />)}
      {!live.length ? <Card><EmptyState icon={WifiOff} title="No phone is connected">Its notifications, calls and music appear here once it connects.</EmptyState></Card>
        : !all.length ? <Card><EmptyState icon={Bell} title="Nothing new">Messages and calls from {nameOf(live[0])} appear here, and you can answer them. If they do not, open LinkBit on the phone, then Settings, and turn on Notifications and music.</EmptyState></Card>
          : <ul className="flex flex-col gap-2"><AnimatePresence initial={false}>{all.map(({ peer, n }) => <NoteCard key={peer + n.id} peer={peer} n={n} />)}</AnimatePresence></ul>}
      {all.length > 0 && <p className="flex items-center gap-2 text-[13px] text-muted"><BellRing size={14} aria-hidden />Android hides sign-in codes from other apps, so those stay on the phone.</p>}
    </Page>
  );
}
