// Pictures for the screens in the 3D scene, drawn here so nothing has to be downloaded.
export const C = { bg: "#141416", surface: "#1B1B1E", card: "#212125", raised: "#2C2C32", line: "#36363D", text: "#F6F4F0", muted: "#A9A6A2", warm: "#FF7A33", cool: "#7CC4FF" };
const FONT = "'Onest Variable', system-ui, sans-serif";

export function canvas(w, h, draw) {
  const c = document.createElement("canvas");
  c.width = w; c.height = h;
  draw(c.getContext("2d"), w, h);
  return c;
}
export const box = (g, x, y, w, h, r, fill) => { g.beginPath(); g.roundRect(x, y, w, h, r); g.fillStyle = fill; g.fill(); };
const text = (g, s, x, y, size, fill = C.text, weight = 500, align = "left") => { g.font = `${weight} ${size}px ${FONT}`; g.fillStyle = fill; g.textAlign = align; g.fillText(s, x, y); };
const blend = (g, x0, y0, x1, y1, ...stops) => { const l = g.createLinearGradient(x0, y0, x1, y1); stops.forEach((s, i) => l.addColorStop(i / (stops.length - 1), s)); return l; };

/** The photo that is carried over: a lake at the end of the day. */
export function photo(g, w, h, kind = 0) {
  const skies = [["#183B66", "#E9835A", "#FFD08A"], ["#0E4B5A", "#5FB3A8", "#F4E3B0"], ["#3A2A5C", "#C35B73", "#FFC08A"], ["#1C5D99", "#8CC7EE", "#F7F0DA"]];
  const hills = [["#7D4A5E", "#4A3150", "#1E2140"], ["#3F7F78", "#23595A", "#0F3238"], ["#7C4467", "#4A2C55", "#201B3A"], ["#5E93A8", "#33677C", "#173B4C"]];
  const s = skies[kind % 4], m = hills[kind % 4];
  g.save(); g.beginPath(); g.rect(0, 0, w, h); g.clip();
  g.fillStyle = blend(g, 0, 0, 0, h * 0.66, ...s); g.fillRect(0, 0, w, h);
  const sx = w * (0.62 - 0.1 * kind), sy = h * 0.47, glow = g.createRadialGradient(sx, sy, 0, sx, sy, w * 0.5);
  glow.addColorStop(0, "rgba(255,244,214,.95)"); glow.addColorStop(0.13, "rgba(255,238,196,.9)"); glow.addColorStop(0.15, "rgba(255,226,170,.35)"); glow.addColorStop(1, "rgba(255,226,170,0)");
  g.fillStyle = glow; g.fillRect(0, 0, w, h);
  const ridge = (y, a, f, o, fill) => { g.beginPath(); g.moveTo(0, h); for (let i = 0; i <= 60; i++) { const t = i / 60; g.lineTo(t * w, h * (y - a * (Math.abs(Math.sin(t * f + o)) * 0.7 + 0.3 * Math.sin(t * f * 2.7 + o * 2)))); } g.lineTo(w, h); g.fillStyle = fill; g.fill(); };
  ridge(0.62, 0.17, 4.2, kind + 0.4, m[0]); ridge(0.66, 0.12, 6.1, kind * 2 + 1.7, m[1]);
  g.fillStyle = blend(g, 0, h * 0.66, 0, h, s[1], m[2]); g.fillRect(0, h * 0.66, w, h);
  g.fillStyle = "rgba(255,236,196,.5)";
  for (let i = 0; i < 15; i++) { const y = h * (0.675 + i * 0.019), d = w * (0.17 - i * 0.006) * (0.6 + 0.4 * Math.sin(i * 2.4)); g.fillRect(sx - d / 2 + Math.sin(i * 1.7) * w * 0.015, y, d, h * 0.0042); }
  ridge(1.0, 0.13, 2.2, 5.1 + kind, "rgba(10,12,28,.92)");
  g.restore();
}

export const phoneScreen = () => canvas(540, 1140, (g, w, h) => {
  photo(g, w, h, 0);
  g.fillStyle = blend(g, 0, 0, 0, 170, "rgba(0,0,0,.45)", "rgba(0,0,0,0)"); g.fillRect(0, 0, w, 170);
  g.fillStyle = blend(g, 0, h - 230, 0, h, "rgba(0,0,0,0)", "rgba(0,0,0,.6)"); g.fillRect(0, h - 230, w, 230);
  text(g, "9:41", 44, 56, 27, "#fff", 600); box(g, w - 86, 36, 42, 21, 6, "rgba(255,255,255,.9)");
  text(g, "Lake, last evening", 44, 124, 25, "#fff", 500);
  ["Share", "Edit", "Album"].forEach((s, i) => text(g, s, w * (0.2 + i * 0.3), h - 70, 23, "#fff", 500, "middle"));
  box(g, w / 2 - 75, h - 24, 150, 6, 3, "rgba(255,255,255,.85)");
});

/** A tall page that scrolls on the phone and in the mirror window at the same time. */
export const feed = () => canvas(512, 2048, (g, w, h) => {
  g.fillStyle = "#121318"; g.fillRect(0, 0, w, h);
  for (let i = 0; i < 4; i++) {
    const y = i * 512;
    g.beginPath(); g.arc(56, y + 52, 23, 0, 7); g.fillStyle = [C.warm, C.cool, "#C86B8B", "#5FB3A8"][i]; g.fill();
    box(g, 94, y + 34, 170 + i * 22, 14, 7, "rgba(255,255,255,.85)"); box(g, 94, y + 58, 110, 10, 5, "rgba(255,255,255,.35)");
    g.save(); g.beginPath(); g.roundRect(26, y + 94, w - 52, 320, 26); g.clip(); g.translate(26, y + 94); photo(g, w - 52, 320, i); g.restore();
    box(g, 30, y + 436, 330, 12, 6, "rgba(255,255,255,.6)"); box(g, 30, y + 462, 220, 12, 6, "rgba(255,255,255,.28)");
  }
});

const icons = (g, i, x, y) => { // folder, screen, play, share
  g.strokeStyle = i === 0 ? C.warm : C.muted; g.lineWidth = 4; g.lineJoin = g.lineCap = "round"; g.beginPath();
  if (i === 0) { g.moveTo(x, y + 22); g.lineTo(x + 22, y + 11); g.moveTo(x, y + 22); g.lineTo(x + 22, y + 33); g.moveTo(x + 26, y + 9); g.arc(x + 25, y + 9, 5, 0, 7); g.moveTo(x + 30, y + 35); g.arc(x + 25, y + 35, 5, 0, 7); g.moveTo(x + 5, y + 22); g.arc(x, y + 22, 5, 0, 7); }
  if (i === 1) { g.roundRect(x - 4, y + 7, 34, 23, 4); g.moveTo(x + 5, y + 37); g.lineTo(x + 21, y + 37); }
  if (i === 2) { g.moveTo(x + 3, y + 8); g.lineTo(x + 27, y + 22); g.lineTo(x + 3, y + 36); g.closePath(); }
  if (i === 3) { g.moveTo(x - 3, y + 35); g.lineTo(x - 3, y + 10); g.lineTo(x + 9, y + 10); g.lineTo(x + 14, y + 16); g.lineTo(x + 30, y + 16); g.lineTo(x + 30, y + 35); g.closePath(); }
  g.stroke();
};

export const laptopScreen = () => canvas(1600, 1000, (g, w, h) => {
  g.fillStyle = blend(g, 0, 0, w, h, "#12283F", "#1B2130", "#4A2413"); g.fillRect(0, 0, w, h);
  const glow = g.createRadialGradient(w * 0.85, h, 0, w * 0.85, h, w * 0.6); glow.addColorStop(0, "rgba(255,122,51,.42)"); glow.addColorStop(1, "rgba(255,122,51,0)"); g.fillStyle = glow; g.fillRect(0, 0, w, h);
  box(g, 0, h - 54, w, 54, 0, "rgba(12,12,15,.72)"); text(g, "9:41", w - 88, h - 19, 23, "#fff", 500);
  [C.warm, C.cool, "#8A8A92"].forEach((c, i) => box(g, 26 + i * 50, h - 42, 30, 30, 9, c));
  // The LinkBit window.
  g.shadowColor = "rgba(0,0,0,.5)"; g.shadowBlur = 60; g.shadowOffsetY = 24; box(g, 90, 74, 900, 800, 30, C.bg); g.shadowColor = "transparent";
  box(g, 90, 74, 210, 800, [30, 0, 0, 30], C.surface); text(g, "LinkBit", 124, 134, 31, C.text, 700);
  ["Share", "Mirror", "Media", "Files"].forEach((s, i) => { const y = 176 + i * 66; if (!i) box(g, 108, y, 174, 54, 15, C.raised); icons(g, i, 131, y + 5); text(g, s, 178, y + 36, 24, i ? C.muted : C.text, 500); });
  text(g, "Good evening", 340, 142, 38, C.text, 700); text(g, "Your phone is connected by cable", 340, 180, 23, C.muted, 400);
  const card = (x, y, cw, ch) => box(g, x, y, cw, ch, 24, C.card);
  card(340, 214, 610, 176); box(g, 368, 242, 62, 120, 13, "#3A3A42"); g.save(); g.beginPath(); g.roundRect(373, 247, 52, 110, 9); g.clip(); g.translate(373, 247); photo(g, 52, 110, 0); g.restore();
  text(g, "My phone", 460, 288, 29, C.text, 600); text(g, "Battery 82%", 460, 324, 23, C.muted, 400); box(g, 790, 276, 130, 52, 16, C.warm); text(g, "Mirror", 855, 310, 23, "#1F0B00", 600, "center");
  card(340, 412, 610, 222); g.setLineDash([12, 11]); g.strokeStyle = C.line; g.lineWidth = 3; g.beginPath(); g.roundRect(362, 434, 566, 178, 18); g.stroke(); g.setLineDash([]);
  text(g, "Drop files here to send them", 645, 532, 25, C.muted, 400, "center");
  card(340, 656, 294, 184); card(656, 656, 294, 184);
  text(g, "Clipboard", 366, 702, 24, C.text, 600); text(g, "Copied on the phone", 366, 734, 21, C.muted, 400); box(g, 366, 760, 210, 14, 7, C.raised); box(g, 366, 788, 150, 14, 7, C.raised);
  text(g, "Now playing", 682, 702, 24, C.text, 600); text(g, "From the phone", 682, 734, 21, C.muted, 400); box(g, 682, 788, 240, 8, 4, C.raised); box(g, 682, 788, 130, 8, 4, C.cool);
});

export const file = (name, size, color) => canvas(420, 250, (g, w, h) => {
  box(g, 0, 0, w, h, 44, "#F6F4F0"); box(g, 32, 34, 82, 96, 18, color);
  g.fillStyle = "rgba(255,255,255,.95)"; [0, 1, 2].forEach((i) => g.fillRect(50, 62 + i * 18, i === 2 ? 28 : 46, 7));
  text(g, name, 32, 178, 33, "#1C1B1A", 600); text(g, size, 32, 215, 25, "#625F5A", 400);
});
