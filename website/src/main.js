import "@fontsource-variable/onest";
import "@fontsource-variable/anybody/standard.css";
import "./style.css";
import { CODE, SIZE } from "./code.js";
import "./try.js";

const $ = (s) => document.querySelector(s), all = (s) => [...document.querySelectorAll(s)], root = document.documentElement;
let movie; const calm = matchMedia("(prefers-reduced-motion: reduce)").matches, clamp = (v) => Math.min(1, Math.max(0, v));

// Downloads
const at = "https://github.com/herish05/LinkBit/releases/latest/download/", ua = navigator.userAgent;
const systems = {
  android: ["Android", "LinkBit-android.apk", "Android 10 or later", "65 MB", "Open the downloaded file on your phone. When Android asks, allow your browser to install apps, then choose Install."],
  linux: ["Linux", "LinkBit-linux.deb", "Mint and Ubuntu, 64-bit", "24 MB", "Open the downloaded file, or run this in the folder where it is:", "sudo apt install ./LinkBit-linux.deb"],
  windows: ["Windows", "LinkBit-windows.exe", "Windows 10 and 11, beta", "14 MB", "Open the downloaded file. If Windows shows a blue warning, choose More info, then Run anyway. It appears because this version is not signed yet. This is a beta: it passed its automated tests on Windows, but we have not used it on our own Windows computer yet."],
};
const own = /Android/i.test(ua) ? "android" : /Windows/i.test(ua) ? "windows" : /Linux|X11/i.test(ua) ? "linux" : "";
const order = Object.keys(systems).sort((a, b) => (b === own) - (a === own));
$("#files").innerHTML = order.map((k) => { const [n, f, w, s] = systems[k]; return `<a class="file${k === own ? " yours" : ""}" href="${at + f}" data-k="${k}"><b>${n}</b><span>${w}. ${s}</span><i><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 4v13m-6-6 6 6 6-6M5 21h14"/></svg>Download</i></a>`; }).join("");
function how(k) {
  const [n, , , , t, c] = systems[k];
  $("#how").innerHTML = `<b>To install on ${n}:</b> ${t}${c ? `<code><span>${c}</span><button id="copy" type="button">Copy</button></code>Another Linux? Use the <a href="${at}LinkBit-linux.AppImage">AppImage, 170 MB</a>.` : ""}`;
  $("#copy")?.addEventListener("click", async (e) => { try { await navigator.clipboard.writeText(c); e.target.textContent = "Copied"; } catch { e.target.textContent = "Select it"; } });
}
how(own || "linux"); all(".file").forEach((a) => a.addEventListener("click", () => how(a.dataset.k)));
if (own) $("#mine").textContent = `Download for ${systems[own][0]}`;

$("#qr").setAttribute("viewBox", `0 0 ${SIZE} ${SIZE}`); $("#qr").innerHTML = `<path shape-rendering="crispEdges" d="${CODE}"/>`;

// Light and dark: the new look grows out of the button.
const tint = () => { $("meta[name=theme-color]").content = getComputedStyle(document.body).backgroundColor; };
$("#theme").addEventListener("click", (e) => {
  const swap = () => { root.dataset.theme = root.dataset.theme === "dark" ? "light" : "dark"; try { localStorage.theme = root.dataset.theme; } catch { /* Private mode: it lasts until the page is closed. */ } tint(); movie?.paint(); };
  if (calm || !document.startViewTransition) return swap();
  const b = e.currentTarget.getBoundingClientRect(), x = b.left + b.width / 2, y = b.top + b.height / 2, far = Math.hypot(Math.max(x, innerWidth - x), Math.max(y, innerHeight - y));
  document.startViewTransition(swap).ready.then(() => root.animate({ clipPath: [`circle(0 at ${x}px ${y}px)`, `circle(${far}px at ${x}px ${y}px)`] }, { duration: 800, easing: "cubic-bezier(.7,0,.2,1)", pseudoElement: "::view-transition-new(root)" })).catch(() => {});
}); tint();

// Small moving pictures
$(".music").innerHTML = Array.from({ length: 9 }, (_, i) => `<i style="--h:${35 + 60 * Math.abs(Math.sin(i * 2.3 + 1))}%;animation-delay:${-i * 0.37}s;animation-duration:${0.7 + (i * 7 % 5) * 0.13}s"></i>`).join("");
{ const eye = (x, y) => `<path fill-rule="evenodd" d="M${x} ${y}h70v70h-70zM${x + 10} ${y + 10}v50h50v-50zM${x + 20} ${y + 20}h30v30h-30z"/>`; let s = eye(0, 0) + eye(160, 0) + eye(0, 160), r = 7;
  for (let y = 0; y < 23; y++) for (let x = 0; x < 23; x++) { r = (r * 1103515245 + 12345) % 2147483648; if ((x < 8 && y < 8) || (x > 14 && y < 8) || (x < 8 && y > 14) || r / 2147483648 < 0.52) continue; s += `<rect x="${x * 10}" y="${y * 10}" width="10" height="10" style="animation-delay:${((x + y) * 0.035).toFixed(2)}s"/>`; } $("#code").innerHTML = s; }
$("#pad").addEventListener("pointermove", (e) => { const b = e.currentTarget.getBoundingClientRect(); e.currentTarget.style.setProperty("--px", `${e.clientX - b.left - 12}px`); e.currentTarget.style.setProperty("--py", `${e.clientY - b.top - 8}px`); });
const word = all("#word span"); $("#word").addEventListener("pointermove", (e) => { const l = word.map((s) => { const b = s.getBoundingClientRect(); return b.left + b.width / 2; }); word.forEach((s, i) => { s.style.fontStretch = `${74 + 40 * Math.exp(-(((e.clientX - l[i]) / innerWidth) ** 2) * 40)}%`; }); }); $("#word").addEventListener("pointerleave", () => word.forEach((s) => { s.style.fontStretch = ""; }));
const say = $("#private h2"); say.innerHTML = say.textContent.split(" ").map((w) => `<span>${w}</span>`).join(" "); const words = all("#private h2 span");

// Scrolling drives everything
const box = $("#film"), stage = $("#stage"), parts = all(".part"), head = $("header"), shelf = $("#features"), rail = $(".rail"); let before = 0, room = 0;
function measure() {
  const slide = innerWidth > 760 && innerWidth / innerHeight > 1.05; root.classList.toggle("slide", slide); room = slide ? rail.scrollWidth - innerWidth : 0;
  shelf.style.setProperty("--len", `${room + innerHeight}px`); if (!slide) rail.style.transform = ""; follow();
}
function follow() {
  const h = innerHeight, y = scrollY, p = clamp(y / (box.offsetHeight - h)) * 6;
  if (!root.classList.contains("plain")) { movie?.to(p); movie?.run(y < box.offsetHeight + 50); stage.style.setProperty("--x", calm ? +(p > 0.45) : clamp(p / 0.85) ** 1.5); parts.forEach((e) => { e.classList.toggle("on", p >= +e.dataset.from && p < +e.dataset.to); e.classList.toggle("past", p >= +e.dataset.to); }); }
  if (room) rail.style.transform = `translate3d(${-Math.min(room, Math.max(0, y - shelf.offsetTop))}px,0,0)`;
  const b = say.getBoundingClientRect(), lit = calm ? 1 : clamp((h * 0.82 - b.top) / (b.height + h * 0.18)); words.forEach((w, i) => w.classList.toggle("lit", i / words.length < lit));
  if (Math.abs(y - before) > 6) { head.classList.toggle("away", y > before && y > h * 0.5); before = y; }
}
addEventListener("scroll", follow, { passive: true }); addEventListener("resize", measure); measure(); document.fonts.ready.then(measure);

// The words come first; the film follows when the page can already be read.
Promise.all([import("./film.js"), document.fonts.load("600 20px 'Onest Variable'")]).then(([m]) => m.film({ back: $("#back"), front: $("#front"), calm })).then((f) => {
  movie = f; root.classList.add("ready"); follow(); if (import.meta.env.DEV) window.movie = f;
}).catch((e) => { console.warn(e); root.classList.add("plain"); measure(); });
