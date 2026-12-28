import "@fontsource-variable/onest";
import "./style.css";

const $ = (s) => document.querySelector(s);
const svg = (d) => `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${d}"/></svg>`;

const features = [
  ["Files", "Browse the folders the other device shares, and take what you need.", "M3 7a2 2 0 0 1 2-2h4l2 2.5h8a2 2 0 0 1 2 2V17a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"],
  ["Clipboard", "Copy on the computer, paste on the phone. The way back takes one tap.", "M9 4h6v3H9zM9 5.5H6.5V20h11V5.5H15M9.5 12h5M9.5 15.5h3.5"],
  ["Notifications and calls", "Read, reply and answer without picking the phone up.", "M6 16V11a6 6 0 0 1 12 0v5l1.5 2h-15zM10 20.5h4"],
  ["Phone camera", "Ask for a photo or a scan from the computer. Scans become clean PDF pages.", "M4 8h3.5L9 5.5h6L16.5 8H20v11H4zM12 16.200a3 3 0 1 0 0-6 3 3 0 0 0 0 6z"],
  ["Touchpad and keyboard", "Move the mouse, type and change slides from the sofa.", "M7 4h10a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2zM5 14h14M12 14v6"],
  ["Music control", "See and control what the phone plays.", "M9 18V6l10-2v12M9 18a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0zM19 16a2.5 2.5 0 1 1-5 0 2.5 2.5 0 0 1 5 0z"],
  ["Links", "Share a page on the phone, and it opens in the browser of the computer.", "M10 14a4 4 0 0 0 5.7 0l3-3A4 4 0 0 0 13 5.300l-1 1M14 10a4 4 0 0 0-5.7 0l-3 3A4 4 0 0 0 11 18.700l1-1"],
  ["Find my phone", "It rings at full volume, even on silent.", "M8 3h8v18H8zM4.5 9.500v5M19.5 9.500v5M11 18h2"],
  ["Always ready", "Starts with the computer and connects again by itself.", "M4 12a8 8 0 0 1 13.7-5.600L20 8.500M20 4v4.500h-4.500M20 12a8 8 0 0 1-13.7 5.600L4 15.500M4 20v-4.500h4.5"],
];
$("#features").innerHTML = features.map(([t, d, p]) => `<div>${svg(p)}<dt>${t}</dt><dd>${d}</dd></div>`).join("");

const at = "https://github.com/herish05/LinkBit/releases/latest/download/";
const systems = {
  android: ["Android", "LinkBit-android.apk", "Android 10 or later", "65 MB", "M7 3h10a1.5 1.5 0 0 1 1.5 1.500v15A1.5 1.5 0 0 1 17 21H7a1.5 1.5 0 0 1-1.5-1.500v-15A1.5 1.5 0 0 1 7 3zM10.5 18h3", "Open the downloaded file on your phone. When Android asks, allow your browser to install apps, then choose Install."],
  linux: ["Linux", "LinkBit-linux.deb", "Mint and Ubuntu, 64-bit", "24 MB", "M3 5h18v14H3zM7 9.500l3 2.5-3 2.500M12.5 15H17", "Open the downloaded file, or run this in the folder where it is:", "sudo apt install ./LinkBit-linux.deb"],
  windows: ["Windows", "LinkBit-windows.exe", "Windows 10 and 11. Not yet tried on a real PC", "14 MB", "M3.5 5.5 11 4.500V11.500H3.500zM13 4.2 20.5 3.200V11.500H13zM3.5 13.500H11V20.500L3.5 19.500zM13 13.500H20.500V21.800L13 20.800z", "Open the downloaded file. If Windows shows a blue warning, choose More info, then Run anyway. It appears because this version is not signed yet."],
};
const ua = navigator.userAgent, own = /Android/i.test(ua) ? "android" : /Windows/i.test(ua) ? "windows" : /Linux|X11/i.test(ua) ? "linux" : "";
$("#files").innerHTML = Object.entries(systems).map(([k, [n, f, w, s, p]]) => `<a class="file${k === own ? " yours" : ""}" href="${at + f}" data-k="${k}">${svg(p)}<b>${n}</b><span>${w}</span><i>Download<span style="margin:0;color:inherit">${s}</span></i></a>`).join("");
function how(k) {
  const [n, , , , , t, c] = systems[k];
  $("#how").innerHTML = `<b>To install on ${n}:</b> ${t}${c ? `<code><span>${c}</span><button id="copy" type="button">Copy</button></code>` : ""}${k === "linux" ? `<p class="note" style="margin-top:12px">Another Linux? Use the <a href="${at}LinkBit-linux.AppImage">AppImage (170 MB)</a>.</p>` : ""}`;
  $("#copy")?.addEventListener("click", async (e) => { try { await navigator.clipboard.writeText(c); e.target.textContent = "Copied"; } catch { e.target.textContent = "Select it"; } });
}
how(own || "linux");
document.querySelectorAll(".file").forEach((a) => { a.addEventListener("click", () => how(a.dataset.k)); a.addEventListener("focus", () => how(a.dataset.k)); });
if (own) $("#mine").textContent = `Download for ${systems[own][0]}`;

const head = $("header"), story = $("#story"), parts = [...document.querySelectorAll(".scene")];
let scene, part = -1;
function follow() {
  head.classList.toggle("solid", scrollY > innerHeight * 0.6);
  const mid = innerHeight * 0.55, i = Math.max(0, parts.findLastIndex((p) => p.getBoundingClientRect().top < mid));
  if (scene && i !== part) scene.part(part = i, +parts[i].dataset.side);
  if (!window.still) scene?.run(story.getBoundingClientRect().bottom > 0);
}
addEventListener("scroll", follow, { passive: true });
follow();

// The words come first; the scene follows when the page can already be read.
Promise.all([import("./scene.js"), document.fonts.load("600 20px 'Onest Variable'")]).then(([m]) => {
  scene = m.start($("#scene"), matchMedia("(prefers-reduced-motion: reduce)").matches);
  part = -1; follow();
  if (import.meta.env.DEV) window.scene = scene;
}).catch(() => { $("#stage").classList.add("plain"); });
