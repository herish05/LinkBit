import { Check, ChevronDown, type LucideIcon, Search, X } from "lucide-react";
import { AnimatePresence, motion } from "motion/react";
import { type ButtonHTMLAttributes, type CSSProperties, type KeyboardEvent, type ReactNode, useEffect, useId, useRef, useState } from "react";
import { createPortal } from "react-dom";

export const cx = (...c: (string | false | null | undefined)[]) => c.filter(Boolean).join(" ");

const tones = {
  primary: "bg-primary font-semibold text-on-primary hover:brightness-108 active:scale-[.98]",
  quiet: "bg-raised text-text hover:bg-line active:scale-[.98]",
  ghost: "text-muted hover:bg-raised hover:text-text",
  danger: "bg-danger/12 text-danger hover:bg-danger/20",
};

export function Button({ icon: Icon, tone = "quiet", small, busy, className, children, ...p }: {
  icon?: LucideIcon; tone?: keyof typeof tones; small?: boolean; busy?: boolean;
} & ButtonHTMLAttributes<HTMLButtonElement>) {
  return (
    <button type="button" {...p} disabled={p.disabled || busy} aria-busy={busy}
      className={cx("inline-flex shrink-0 items-center justify-center gap-2 rounded-control font-medium transition disabled:cursor-not-allowed disabled:opacity-50",
        small ? "h-9 px-3.5 text-[13.5px]" : "h-11 px-5", tones[tone], className)}>
      {Icon && <Icon size={small ? 15 : 17} aria-hidden />}
      {children}
    </button>
  );
}

export function IconButton({ icon: Icon, label, className, ...p }: { icon: LucideIcon; label: string } & ButtonHTMLAttributes<HTMLButtonElement>) {
  return (
    <button type="button" aria-label={label} title={label} {...p}
      className={cx("grid size-10 shrink-0 place-items-center rounded-control text-muted transition hover:bg-raised hover:text-text disabled:opacity-40", className)}>
      <Icon size={18} aria-hidden />
    </button>
  );
}

export function Card({ className, children }: { className?: string; children: ReactNode }) {
  return <section className={cx("rounded-card bg-surface p-6", className)}>{children}</section>;
}

export function Page({ title, actions, children, wide }: { title: string; actions?: ReactNode; children: ReactNode; wide?: boolean }) {
  return (
    <div className="h-full overflow-y-auto">
      <div className={cx("mx-auto flex min-h-full flex-col gap-6 px-6 pt-7 pb-10 lg:px-10", wide ? "max-w-[1500px]" : "max-w-6xl")}>
        <header className="flex min-h-10 flex-wrap items-center gap-3">
          <h1 className="mr-auto text-[30px] leading-tight font-semibold tracking-[-0.02em]">{title}</h1>
          {actions}
        </header>
        {children}
      </div>
    </div>
  );
}

export const Heading = ({ children, action }: { children: ReactNode; action?: ReactNode }) => (
  <div className="flex min-h-8 items-center"><h2 className="mr-auto text-[17px] font-semibold tracking-[-0.01em]">{children}</h2>{action}</div>
);

export function EmptyState({ icon: Icon, title, children, action }: { icon: LucideIcon; title: string; children?: ReactNode; action?: ReactNode }) {
  return (
    <div className="flex flex-col items-center gap-2 px-6 py-10 text-center">
      <span className="mb-2 grid size-16 place-items-center rounded-[22px] bg-raised text-link"><Icon size={28} strokeWidth={1.75} aria-hidden /></span>
      <p className="text-[18px] font-semibold tracking-[-0.01em]">{title}</p>
      {children && <p className="max-w-sm text-muted">{children}</p>}
      {action && <div className="mt-3">{action}</div>}
    </div>
  );
}

export function Segmented<T extends string>({ options, value, onChange, label }: { options: [T, string][]; value: T; onChange: (v: T) => void; label: string }) {
  return (
    <div role="radiogroup" aria-label={label} className="inline-flex rounded-control bg-raised p-1">
      {options.map(([k, text]) => (
        <button key={k} type="button" role="radio" aria-checked={k === value} onClick={() => onChange(k)}
          className={cx("h-9 rounded-[9px] px-4 text-[13.5px] font-medium transition", k === value ? "bg-text text-bg" : "text-muted hover:text-text")}>
          {text}
        </button>
      ))}
    </div>
  );
}

/** A button that opens a menu of choices. The menu is drawn on top of everything, so no panel can cut it off. */
export function Select({ label, icon: Icon, value, options, onChange }: { label: string; /** Shown in place of the label. */ icon?: LucideIcon; value: string; options: [string, string][]; onChange: (v: string) => void }) {
  const id = useId();
  const button = useRef<HTMLButtonElement>(null), menu = useRef<HTMLUListElement>(null);
  const [at, setAt] = useState<CSSProperties | null>(null);
  const [active, setActive] = useState(0);
  const now = options.findIndex(([v]) => v === value);
  const up = at?.bottom != null;
  const open = () => {
    const r = button.current!.getBoundingClientRect();
    const height = options.length * 44 + 14;
    // Lined up with the side of the button that leaves more room.
    const side = r.left + r.width / 2 > innerWidth / 2 ? { right: innerWidth - r.right } : { left: r.left };
    setActive(Math.max(0, now));
    setAt({ ...side, minWidth: Math.max(r.width, 176), ...(r.bottom + 8 + height > innerHeight && r.top > innerHeight - r.bottom ? { bottom: innerHeight - r.top + 8, maxHeight: r.top - 16 } : { top: r.bottom + 8, maxHeight: innerHeight - r.bottom - 16 }) });
  };
  const close = () => setAt(null);
  const pick = (i: number) => { close(); if (i !== now) onChange(options[i][0]); };
  useEffect(() => {
    if (!at) return;
    const away = (e: Event) => { if (!menu.current?.contains(e.target as Node) && !button.current?.contains(e.target as Node)) close(); };
    addEventListener("pointerdown", away, true); addEventListener("scroll", away, true); addEventListener("resize", close);
    return () => { removeEventListener("pointerdown", away, true); removeEventListener("scroll", away, true); removeEventListener("resize", close); };
  }, [at]);
  const key = (e: KeyboardEvent) => {
    if (e.ctrlKey || e.altKey || e.metaKey) return;
    const n = options.length;
    if (!at) { if (e.key !== "ArrowDown" && e.key !== "ArrowUp") return; open(); }
    else if (e.key === "ArrowDown") setActive((active + 1) % n);
    else if (e.key === "ArrowUp") setActive((active + n - 1) % n);
    else if (e.key === "Home") setActive(0);
    else if (e.key === "End") setActive(n - 1);
    else if (e.key === "Enter" || e.key === " ") pick(active);
    else if (e.key === "Escape") close();
    else if (e.key === "Tab") return close();
    else {
      const hit = options.findIndex(([, t]) => e.key.length === 1 && t.toLowerCase().startsWith(e.key.toLowerCase()));
      if (hit < 0) return;
      setActive(hit);
    }
    // Escape here closes the menu only, not a selection behind it.
    e.preventDefault(); e.stopPropagation();
  };
  return (
    <>
      <button ref={button} type="button" role="combobox" aria-label={label} aria-haspopup="listbox" aria-expanded={!!at} aria-controls={`${id}m`} aria-activedescendant={at ? `${id}${active}` : undefined} title={Icon && label}
        onClick={() => (at ? close() : open())} onKeyDown={key} onBlur={close}
        className={cx("inline-flex h-11 shrink-0 items-center gap-2.5 rounded-full pr-3.5 pl-4 text-[13.5px] transition active:scale-[.98]", at ? "bg-line" : "bg-raised hover:bg-line")}>
        {Icon ? <Icon size={16} className="text-link" aria-hidden /> : <span className="text-muted">{label}</span>}
        <span className="font-medium">{options[now]?.[1] ?? value}</span>
        <ChevronDown size={16} className={cx("text-muted transition-transform duration-200", at && "rotate-180")} aria-hidden />
      </button>
      {createPortal(
        <AnimatePresence>
          {at && (
            <motion.ul ref={menu} id={`${id}m`} role="listbox" aria-label={label} style={{ ...at, transformOrigin: `${at.right != null ? "right" : "left"} ${up ? "bottom" : "top"}` }}
              initial={{ opacity: 0, scale: 0.94, y: up ? 6 : -6 }} animate={{ opacity: 1, scale: 1, y: 0 }} exit={{ opacity: 0, scale: 0.97 }} transition={{ duration: 0.16, ease: [0.2, 0.8, 0.2, 1] }}
              // Keeps the focus on the button.
              onPointerDown={(e) => e.preventDefault()} onMouseDown={(e) => e.preventDefault()}
              className="fixed z-50 overflow-y-auto rounded-[18px] border border-line bg-raised p-1.5 shadow-2xl">
              {options.map(([v, t], i) => (
                <li key={v} id={`${id}${i}`} role="option" aria-selected={i === now} onPointerMove={() => setActive(i)} onClick={() => pick(i)}
                  className={cx("flex h-11 cursor-pointer items-center gap-6 rounded-xl px-3.5 text-[14px] whitespace-nowrap", i === active && "bg-line", i === now ? "font-semibold text-link" : "text-text")}>
                  <span className="flex-1">{t}</span>
                  <Check size={16} className={i === now ? "" : "opacity-0"} aria-hidden />
                </li>
              ))}
            </motion.ul>
          )}
        </AnimatePresence>, document.body)}
    </>
  );
}

/** Search with a clear button. Ctrl+F puts the cursor in it. */
export function SearchBox({ label, value, onChange }: { label: string; value: string; onChange: (v: string) => void }) {
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => {
    const key = (e: globalThis.KeyboardEvent) => {
      if (!e.ctrlKey || e.altKey || e.shiftKey || e.key !== "f" || document.querySelector("dialog[open]")) return;
      e.preventDefault(); input.current?.focus(); input.current?.select();
    };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  }, []);
  return (
    <div role="search" className="group flex h-11 w-80 min-w-0 items-center gap-2.5 rounded-full bg-raised pr-1.5 pl-4 ring-primary/70 transition-shadow focus-within:ring-2 hover:bg-line focus-within:hover:bg-raised">
      <Search size={17} className="shrink-0 text-muted transition-colors group-focus-within:text-link" aria-hidden />
      <input ref={input} type="text" aria-label={label} placeholder={label} value={value} spellCheck={false} onChange={(e) => onChange(e.target.value)}
        onKeyDown={(e) => { if (e.key === "Escape") { if (value) onChange(""); else input.current?.blur(); } }}
        className="h-full min-w-0 flex-1 bg-transparent text-text outline-none placeholder:text-muted" />
      {value ? <button type="button" aria-label="Clear search" title="Clear search" onClick={() => { onChange(""); input.current?.focus(); }} className="grid size-8 shrink-0 place-items-center rounded-full text-muted transition hover:bg-line hover:text-text"><X size={16} aria-hidden /></button>
        : <kbd className="mr-1.5 shrink-0 rounded-md border border-line px-1.5 py-0.5 font-sans text-[12px] text-muted group-focus-within:hidden" aria-hidden>Ctrl F</kbd>}
    </div>
  );
}

export function Switch({ on, onChange, title, children }: { on: boolean; onChange: (on: boolean) => void; title: string; children?: ReactNode }) {
  const id = useId();
  return (
    <div className="flex items-center gap-4 py-1.5">
      <label htmlFor={id} className="flex-1 cursor-pointer">
        <span className="font-medium">{title}</span>
        {children && <span className="block text-[13px] text-muted">{children}</span>}
      </label>
      <button id={id} type="button" role="switch" aria-checked={on} onClick={() => onChange(!on)}
        className={cx("relative h-7 w-12 shrink-0 rounded-full transition-colors", on ? "bg-primary" : "bg-line")}>
        <span className={cx("absolute top-1 left-1 size-5 rounded-full bg-white shadow transition-transform duration-200", on && "translate-x-5")} />
      </button>
    </div>
  );
}

export const field = "h-11 w-full rounded-control border border-transparent bg-raised px-3.5 text-text placeholder:text-muted focus:border-primary focus:outline-none";

export function Dialog({ title, onClose, children, width = "max-w-md" }: { title: string; onClose?: () => void; children: ReactNode; width?: string }) {
  const ref = useRef<HTMLDialogElement>(null);
  const id = useId();
  // The native element provides focus trapping, Escape and an inert background.
  useEffect(() => { ref.current?.showModal(); }, []);
  return (
    <dialog ref={ref} aria-labelledby={id} onCancel={(e) => { e.preventDefault(); onClose?.(); }}
      className={cx("m-auto w-[calc(100%-3rem)] rounded-[26px] border border-line bg-surface p-0 text-text shadow-2xl backdrop:bg-black/65", width)}>
      <motion.div initial={{ opacity: 0, y: 14 }} animate={{ opacity: 1, y: 0 }} transition={{ duration: 0.24, ease: [0.2, 0.8, 0.2, 1] }} className="p-7">
        <h2 id={id} className="mb-3 text-[21px] font-semibold tracking-[-0.01em]">{title}</h2>
        {children}
      </motion.div>
    </dialog>
  );
}

export function ConfirmationDialog({ title, text, confirm, onConfirm, onClose }: { title: string; text: string; confirm: string; onConfirm: () => void; onClose: () => void }) {
  return (
    <Dialog title={title} onClose={onClose}>
      <p className="text-muted">{text}</p>
      <div className="mt-6 flex justify-end gap-2">
        <Button onClick={onClose}>Cancel</Button>
        <Button tone="danger" onClick={() => { onClose(); onConfirm(); }}>{confirm}</Button>
      </div>
    </Dialog>
  );
}

export const Fade = ({ children }: { children: ReactNode }) => (
  <AnimatePresence initial={false}>{children}</AnimatePresence>
);
