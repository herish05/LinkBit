import { mark } from "../mark";
import type { ReactNode } from "react";
import { cx } from "./ui";

/** Drawn devices. The computer is always cool and the phone always warm, here and in transfers. */
export function LaptopArt({ children, off, className }: { children?: ReactNode; off?: boolean; className?: string }) {
  return (
    <div className={cx("relative", className)}>
      <div className="mx-[7%] rounded-t-[14px] border border-b-0 border-white/15 bg-[#0c0c0e] p-[2.2%] pb-[3%]">
        <div className={cx("relative flex aspect-[16/10] items-center justify-center overflow-hidden rounded-[6px] text-[#f6f4f0]", off ? "bg-[#242429]" : "bg-gradient-to-br from-[#2b6f9f] to-[#143a56]")}>{children}</div>
      </div>
      <div className="relative h-[13px] rounded-t-[3px] rounded-b-[12px] bg-gradient-to-b from-[#d3d5d8] to-[#8b8e94]">
        <div className="absolute top-0 left-1/2 h-[5px] w-[16%] -translate-x-1/2 rounded-b-[5px] bg-[#74777d]" />
      </div>
    </div>
  );
}

export function PhoneArt({ children, off, className }: { children?: ReactNode; off?: boolean; className?: string }) {
  return (
    <div className={cx("relative aspect-[9/18.6] rounded-[26px] border border-white/20 bg-[#0c0c0e] p-[5px]", className)}>
      <div className={cx("relative grid size-full place-items-center overflow-hidden rounded-[21px] text-[#f6f4f0]", off ? "bg-[#242429]" : "bg-gradient-to-b from-[#e2602a] to-[#7c2a10]")}>{children}</div>
      <div className="absolute top-[12px] left-1/2 size-[7px] -translate-x-1/2 rounded-full bg-black/80" aria-hidden />
      <div className="absolute top-[24%] -right-[3px] h-[11%] w-[3px] rounded-r bg-[#8b8e94]" aria-hidden />
    </div>
  );
}

/** The same drawings at list size. */
export function MiniDevice({ kind, live, size = 44 }: { kind: string; live: boolean; size?: number }) {
  const phone = kind === "phone";
  return (
    <span aria-hidden className="grid shrink-0 place-items-center" style={{ width: size, height: size }}>
      <svg viewBox="0 0 44 44" width={size} height={size}>
        {phone
          ? <><rect x="12" y="3" width="20" height="38" rx="5" fill="#0c0c0e" stroke="var(--line)" /><rect x="14.5" y="5.5" width="15" height="33" rx="3" fill={live ? "#f0692c" : "var(--raised)"} /></>
          : <><rect x="6" y="8" width="32" height="23" rx="3" fill="#0c0c0e" stroke="var(--line)" /><rect x="8.5" y="10.5" width="27" height="18" rx="1.5" fill={live ? "#4a9fd8" : "var(--raised)"} /><path d="M2 32h40v1.5a3 3 0 0 1-3 3H5a3 3 0 0 1-3-3z" fill={live ? "#b4b7bc" : "var(--muted)"} /></>}
      </svg>
    </span>
  );
}

export const Mark = ({ size = 34 }: { size?: number }) => (
  <svg viewBox="0 0 100 100" width={size} height={size} fill="none" strokeWidth={mark.width} aria-hidden>
    <path d={mark.computer} stroke="var(--cool)" /><path d={mark.phone} stroke="var(--primary)" /><path d={mark.bit} fill="var(--text)" strokeWidth="0" />
  </svg>
);
