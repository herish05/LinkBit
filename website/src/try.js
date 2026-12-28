// The phone and the computer in "Try it here". Nothing is sent anywhere: both live in this page.
import fjord from "./img/fjord.webp"; import dusk from "./img/dusk.webp"; import lake from "./img/lake.webp";
const $ = (s) => document.querySelector(s), table = $("#table"), told = $("#told"), tabs = [...document.querySelectorAll(".pick button")];
const HELP = { photo: "Drag a photo to the other device, or just tap it.", text: "Type on the computer and look at the phone.", mouse: "Use the phone as a touchpad.", ring: "Lost it again? This one makes a sound." };
function choose(k) { hush(); table.dataset.on = k; told.textContent = HELP[k]; tabs.forEach((t) => { const on = t.dataset.k === k; t.setAttribute("aria-selected", on); t.tabIndex = on ? 0 : -1; }); }
tabs.forEach((t, i) => { t.addEventListener("click", () => choose(t.dataset.k)); t.addEventListener("keydown", (e) => { const d = { ArrowRight: 1, ArrowLeft: -1 }[e.key]; if (d) { const n = tabs[(i + d + tabs.length) % tabs.length]; n.focus(); choose(n.dataset.k); } }); });

// Photos
const phone = $("#onphone"), pc = $("#onpc"), inside = (e, el) => { const b = el.getBoundingClientRect(); return e.clientX > b.left && e.clientX < b.right && e.clientY > b.top && e.clientY < b.bottom; };
function move(s) { const to = s.parentNode === phone ? pc : phone; to.append(s); told.textContent = `${s.title} is on the ${to === pc ? "computer" : "phone"}.`; }
for (const [n, src] of [["Fjord", fjord], ["Last light", dusk], ["The lake", lake]]) {
  const s = document.createElement("button"); s.type = "button"; s.className = "shot"; s.title = n; s.setAttribute("aria-label", `Send ${n} to the other device`); s.style.backgroundImage = `url("${src}")`; phone.append(s); let hold = null;
  s.addEventListener("pointerdown", (e) => { if (e.button) return; const b = s.getBoundingClientRect(); hold = { x: e.clientX, y: e.clientY, b, on: false }; s.setPointerCapture(e.pointerId); });
  s.addEventListener("pointermove", (e) => { if (!hold) return; const dx = e.clientX - hold.x, dy = e.clientY - hold.y; if (!hold.on && Math.hypot(dx, dy) < 6) return; if (!hold.on) { hold.on = true; hold.ghost = s.cloneNode(); hold.ghost.classList.add("up"); Object.assign(hold.ghost.style, { left: `${hold.b.left}px`, top: `${hold.b.top}px`, width: `${hold.b.width}px`, height: `${hold.b.height}px` }); document.body.append(hold.ghost); s.style.opacity = 0.25; } hold.ghost.style.transform = `translate(${dx}px, ${dy}px) rotate(${Math.max(-12, Math.min(12, dx / 22))}deg) scale(1.06)`; });
  const drop = (e) => { if (!hold) return; const { on, ghost } = hold; hold = null; if (!on) return; ghost.remove(); s.style.opacity = ""; s.dataset.dragged = "1"; setTimeout(() => delete s.dataset.dragged); if (e.type === "pointerup" && inside(e, (s.parentNode === phone ? pc : phone).parentNode)) move(s); };
  s.addEventListener("pointerup", drop); s.addEventListener("pointercancel", drop); s.addEventListener("click", () => { if (!s.dataset.dragged) { move(s); s.focus({ preventScroll: true }); } });
}

// Text
const typed = $("#typed"), copy = () => { $("#got").textContent = typed.value; }; typed.addEventListener("input", copy); copy();

// Mouse
const touch = $("#touch"), arrow = $("#arrow"), keys = [...document.querySelectorAll(".keys i")]; let ax = 0.3, ay = 0.36, from = null;
function point() { arrow.style.left = `${ax * 100}%`; arrow.style.top = `${ay * 100}%`; const b = arrow.parentNode.getBoundingClientRect(), x = b.left + ax * b.width, y = b.top + ay * b.height; keys.forEach((k) => { const c = k.getBoundingClientRect(); k.classList.toggle("over", x > c.left && x < c.right && y > c.top && y < c.bottom); }); }
touch.addEventListener("pointerdown", (e) => { touch.setPointerCapture(e.pointerId); from = { x: e.clientX, y: e.clientY, far: 0 }; });
touch.addEventListener("pointermove", (e) => { if (!from) return; const b = touch.getBoundingClientRect(), dx = e.clientX - from.x, dy = e.clientY - from.y; ax = Math.min(0.97, Math.max(0, ax + dx / b.width * 0.9)); ay = Math.min(0.95, Math.max(0, ay + dy / b.height * 1.3)); from = { x: e.clientX, y: e.clientY, far: from.far + Math.hypot(dx, dy) }; point(); });
touch.addEventListener("pointerup", () => { if (from && from.far < 5) { point(); keys.find((k) => k.classList.contains("over"))?.classList.toggle("hit"); } from = null; }); touch.addEventListener("pointercancel", () => { from = null; });

// Ring
let sound, timer;
function hush() { table.classList.remove("ringing"); clearInterval(timer); sound?.close(); sound = null; }
$("#call").addEventListener("click", () => {
  hush(); table.classList.add("ringing"); told.textContent = "Ringing. Press Found it on the phone."; let left = 8;
  try { sound = new AudioContext(); } catch { sound = null; }
  const beep = () => { if (!left--) return hush(); if (!sound) return; [0, 0.16].forEach((d) => { const o = sound.createOscillator(), g = sound.createGain(), t = sound.currentTime + d; o.frequency.value = d ? 1175 : 880; g.gain.setValueAtTime(0.0001, t); g.gain.exponentialRampToValueAtTime(0.12, t + 0.02); g.gain.exponentialRampToValueAtTime(0.0001, t + 0.15); o.connect(g).connect(sound.destination); o.start(t); o.stop(t + 0.16); }); };
  beep(); timer = setInterval(beep, 700);
});
$("#hush").addEventListener("click", () => { hush(); told.textContent = "Found. In the real app it rings at full volume, even on silent."; });
choose("photo");
