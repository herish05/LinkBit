export function bytes(n: number): string {
  if (n < 1000) return `${n} B`;
  let v = n / 1000;
  for (const u of ["KB", "MB", "GB"]) {
    if (v < 999.5) return `${v < 10 ? v.toFixed(1) : v.toFixed(0)} ${u}`;
    v /= 1000;
  }
  return `${v.toFixed(2)} TB`;
}

export const speed = (bps: number) => `${bytes(Math.round(bps))}/s`;

/** 75 -> "1:15", 3700 -> "1:01:40" */
export function clock(s: number): string {
  s = Math.max(0, Math.floor(s));
  const mm = Math.floor(s / 60) % 60, ss = String(s % 60).padStart(2, "0"), h = Math.floor(s / 3600);
  return h ? `${h}:${String(mm).padStart(2, "0")}:${ss}` : `${mm}:${ss}`;
}

export function left(s: number): string {
  if (!Number.isFinite(s)) return "";
  if (s < 60) return `${Math.max(1, Math.round(s))} s left`;
  if (s < 3600) return `${Math.floor(s / 60)} min ${Math.round(s % 60)} s left`;
  return `${Math.floor(s / 3600)} h ${Math.round((s % 3600) / 60)} min left`;
}

const rel = new Intl.RelativeTimeFormat("en", { numeric: "auto" });
export function ago(ms: number, now = Date.now()): string {
  const s = (now - ms) / 1000;
  if (s < 60) return "just now";
  if (s < 3600) return rel.format(-Math.floor(s / 60), "minute");
  if (s < 86400) return rel.format(-Math.floor(s / 3600), "hour");
  return rel.format(-Math.floor(s / 86400), "day");
}

export const fingerprint = (id: string) => id.slice(0, 16).match(/.{4}/g)!.join(" ");

/** The message says what happened; this says what to do about it. */
export function advice(code: string | null): string {
  switch (code) {
    case "UNREACHABLE": case "TIMEOUT": return "Check that both devices are on the same Wi-Fi, or connect a USB cable.";
    case "CONNECTION_LOST": return "It continues by itself when the devices reconnect.";
    case "INSUFFICIENT_STORAGE": return "Free some space, then send again.";
    case "STORAGE": return "Try again. If it keeps failing, restart the app on the receiving device.";
    case "AUTH_FAILED": return "Remove the pairing on both devices and pair again.";
    case "NOT_TRUSTED": case "REVOKED": return "Pair the devices again.";
    case "PAIRING_FAILED": return "Show a new code and try again.";
    case "VERSION": return "Update the app on both devices.";
    case "NOT_FOUND": return "Select the item again.";
    default: return "";
  }
}
