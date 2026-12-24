import type { FsEntry, Transfer } from "@mdlink/types";

export type Row = { at: "queued" | "stopped" | "done" | "failed" } | { at: "now"; value: number };

/**
 * Where each requested item is. Files arrive in the order they were asked for,
 * so the bytes received so far tell which one is on its way. A folder has no
 * size of its own; items from the first folder on share the overall progress.
 */
export function rows(items: FsEntry[], t: Transfer | undefined): Row[] {
  if (!t || t.state === "waiting" || t.state === "incoming") return items.map(() => ({ at: "queued" }));
  if (t.state === "done") return items.map(() => ({ at: "done" }));
  const failed = t.state !== "active" && t.state !== "paused" && t.state !== "interrupted";
  let before = 0, folder = false;
  return items.map((f) => {
    folder ||= f.dir;
    if (folder) return failed ? { at: "failed" } : { at: "now", value: t.total ? t.done / t.total : 0 };
    const got = t.done - before;
    before += f.size;
    if (got >= f.size && t.done > 0) return { at: "done" };
    if (failed) return { at: "failed" };
    if (got <= 0) return { at: t.state === "active" ? "queued" : "stopped" };
    return { at: "now", value: got / f.size };
  });
}
