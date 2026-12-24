import { ArrowDownUp } from "lucide-react";
import { running, TransferList } from "../components/transfer";
import { Button, Card, EmptyState, Heading, Page } from "../components/ui";
import { act, refreshTransfers, useApp } from "../store";

export function TransfersScreen() {
  const all = useApp((s) => s.transfers);
  const now = all.filter(running), old = all.filter((t) => !running(t));
  return (
    <Page title="Transfers">
      {!all.length && <Card><EmptyState icon={ArrowDownUp} title="No transfers yet">Everything you send and receive is listed here.</EmptyState></Card>}
      {now.length > 0 && <section className="flex flex-col gap-3"><Heading>In progress</Heading><TransferList items={now} /></section>}
      {old.length > 0 && <section className="flex flex-col gap-3"><Heading action={<Button small tone="ghost" onClick={async () => { if (await act("clear_history")) await refreshTransfers(); }}>Clear history</Button>}>Finished</Heading><TransferList items={old} /></section>}
    </Page>
  );
}
