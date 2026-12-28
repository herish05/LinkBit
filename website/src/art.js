// What the screens in the 3D scene show. The landscapes come from tools/photos.py.
import lake from "./img/lake.webp"; import fjord from "./img/fjord.webp"; import dusk from "./img/dusk.webp"; import morning from "./img/morning.webp";
const FONT = "'Onest Variable', system-ui, sans-serif", INK = "#161210", CREAM = "#F8F3EA", WARM = "#FF6A1F", COOL = "#6FC3FF";
const load = (src) => new Promise((ok, no) => { const i = new Image(); i.onload = () => ok(i); i.onerror = no; i.src = src; });
export const pictures = () => Promise.all([lake, fjord, dusk, morning].map(load));

function canvas(w, h, draw) { const c = document.createElement("canvas"); c.width = w; c.height = h; draw(c.getContext("2d"), w, h); return c; }
const box = (g, x, y, w, h, r, fill) => { g.beginPath(); g.roundRect(x, y, w, h, r); g.fillStyle = fill; g.fill(); };
const text = (g, s, x, y, size, fill, weight = 500, align = "left") => { g.font = `${weight} ${size}px ${FONT}`; g.fillStyle = fill; g.textAlign = align; g.fillText(s, x, y); };
/** Fills a rounded box with a picture, cut to fit. */
function pic(g, img, x, y, w, h, r) {
  const k = Math.max(w / img.width, h / img.height), sw = w / k, sh = h / k;
  g.save(); g.beginPath(); g.roundRect(x, y, w, h, r); g.clip(); g.drawImage(img, (img.width - sw) / 2, (img.height - sh) / 2, sw, sh, x, y, w, h); g.restore();
}

export const phoneScreen = (P) => canvas(720, 1560, (g, w, h) => {
  pic(g, P[0], 0, 0, w, h, 0);
  text(g, "9:41", 62, 78, 34, "#fff", 650); box(g, w - 118, 52, 56, 28, 9, "#fff");
  g.save(); g.shadowColor = "rgba(20,20,60,.35)"; g.shadowBlur = 40; text(g, "Lake", w / 2, 246, 96, "#fff", 700, "center"); text(g, "Yesterday, 19:42", w / 2, 304, 34, "#fff", 500, "center"); g.restore();
  box(g, 60, h - 190, w - 120, 116, 58, "rgba(14,16,28,.55)"); ["Share", "Edit", "Album"].forEach((s, i) => text(g, s, 180 + i * 180, h - 120, 32, "#fff", 600, "center"));
  box(g, w / 2 - 100, h - 34, 200, 8, 4, "#fff");
});

/** A tall page. The phone and the window on the laptop scroll it together. */
export const feed = (P) => canvas(720, 3120, (g, w, h) => {
  g.fillStyle = CREAM; g.fillRect(0, 0, w, h);
  ["Fjord", "Last light", "Early start", "The lake"].forEach((s, i) => {
    const y = i * 780; pic(g, P[[1, 2, 3, 0][i]], 28, y + 28, w - 56, 560, 56);
    text(g, s, 60, y + 664, 54, INK, 750); text(g, ["Boat leaves at nine", "From the terrace", "Coffee first", "One more swim"][i], 60, y + 714, 32, "#7B7068", 500);
    box(g, w - 150, y + 624, 90, 90, 45, [COOL, WARM, "#1D3B53", WARM][i]);
  });
});

export const laptopScreen = (P) => canvas(1800, 1125, (g, w, h) => {
  pic(g, P[3], 0, 0, w, h, 0);
  box(g, w / 2 - 170, h - 96, 340, 76, 26, "rgba(255,255,255,.55)"); [WARM, COOL, INK, "#fff"].forEach((c, i) => box(g, w / 2 - 146 + i * 76, h - 84, 52, 52, 16, c));
  g.shadowColor = "rgba(10,30,50,.45)"; g.shadowBlur = 80; g.shadowOffsetY = 30; box(g, 90, 90, 830, 850, 44, CREAM); g.shadowColor = "transparent";
  text(g, "LinkBit", 146, 180, 46, INK, 800); box(g, 700, 136, 164, 60, 30, "#DDF1E0"); text(g, "Connected", 782, 175, 25, "#14532B", 600, "center");
  box(g, 130, 236, 750, 300, 36, "#1D3B53"); pic(g, P[0], 166, 268, 110, 236, 20);
  text(g, "My phone", 320, 344, 48, "#fff", 700); text(g, "By cable, battery 82%", 320, 392, 29, "#BFDDF2", 500); box(g, 320, 428, 200, 72, 36, COOL); text(g, "Mirror", 420, 474, 29, "#08263C", 650, "center");
  box(g, 130, 560, 365, 340, 36, WARM); text(g, "Send", 168, 630, 42, "#1D0D05", 750); text(g, "Drop files here", 168, 674, 27, "#4A1D05", 500);
  g.strokeStyle = "#1D0D05"; g.lineWidth = 12; g.lineCap = g.lineJoin = "round"; g.beginPath(); g.moveTo(410, 836); g.lineTo(410, 736); g.moveTo(368, 778); g.lineTo(410, 736); g.lineTo(452, 778); g.stroke();
  box(g, 515, 560, 365, 340, 36, "#EAE1D3"); text(g, "Playing", 553, 630, 42, INK, 750); text(g, "From the phone", 553, 674, 27, "#7B7068", 500);
  for (let i = 0; i < 11; i++) { const b = 30 + 90 * Math.abs(Math.sin(i * 1.9 + 1)); box(g, 553 + i * 27, 852 - b, 15, b, 7, i < 6 ? WARM : "#C9BBA6"); }
});

export const file = (name, size, color, ink) => canvas(460, 580, (g, w, h) => {
  box(g, 0, 0, w, h, 64, color); g.fillStyle = ink; g.globalAlpha = .16; g.beginPath(); g.moveTo(w - 150, 0); g.lineTo(w, 150); g.lineTo(w - 90, 150); g.quadraticCurveTo(w - 150, 150, w - 150, 90); g.fill(); g.globalAlpha = 1;
  text(g, name.split(".")[1] ?? "", 44, 130, 62, ink, 800); text(g, name.split(".")[0], 44, h - 104, 54, ink, 750); text(g, size, 44, h - 54, 34, ink, 500);
});
export const print = (img) => canvas(460, 580, (g, w, h) => pic(g, img, 0, 0, w, h, 64));
