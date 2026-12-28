// One film for the whole story. The page's scroll position is its time: 0 is the first picture, 6 the last.
import * as THREE from "three";
import { feed, file, laptopScreen, phoneScreen, pictures, print } from "./art.js";
import { sky } from "./sky.js";

const V = (x, y, z) => new THREE.Vector3(x, y, z), clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v));
const step = (t, a, b) => { t = clamp((t - a) / (b - a)); return t * t * (3 - 2 * t); };
/** Reads a list of [time, ...values] at any time, gliding from one line to the next. */
const track = (...keys) => (p) => { let i = 0; while (i < keys.length - 2 && p > keys[i + 1][0]) i++; const a = keys[i], b = keys[i + 1], u = step(p, a[0], b[0]); return a.slice(1).map((v, n) => v + (b[n + 1] - v) * u); };
const rgb = (...c) => c.flatMap((h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16) / 255));

const PAPER = rgb("#E9E9E8", "#F6F6F5", "#D6D6D5"), NIGHT = rgb("#0D0D0F", "#17171A", "#2B2B30");
/** The page is light or dark; the arrival on the laptop is always at night. */
const SKY = { light: track([1.7, ...PAPER], [2.35, ...NIGHT], [3.2, ...NIGHT], [3.8, ...PAPER]), dark: () => NIGHT };
// The one colour: a sun that goes along with the photo. time, x, y, radius, softness
const SUN = {
  wide: track([0, 0.05, 0.0, 1.62, 0.012], [0.95, 1.45, 0, 1.72, 0.012], [1.75, 1.95, -0.62, 1.7, 0.012], [2.4, -0.7, -0.9, 1.1, 0.75], [3.1, -1.1, 0, 1.4, 1], [3.8, 2.55, 0.1, 1.5, 0.012], [4.5, 2.55, 0.1, 1.5, 0.012], [5.05, 0.25, -0.75, 1.05, 0.012], [6, 0.25, -0.65, 1.2, 0.012]),
  tall: track([0, 0, 0.62, 1.2, 0.012], [0.95, 0.1, -1.2, 1.5, 0.012], [1.75, 0.4, -1.75, 1.5, 0.012], [2.4, 0, -1, 0.8, 0.75], [3.1, 0, -0.8, 1.1, 0.9], [3.8, 0.55, -1.3, 1.25, 0.012], [4.5, 0.55, -1.3, 1.25, 0.012], [5.05, 0.3, -1.1, 1.1, 0.012], [6, 0.3, -1.0, 1.2, 0.012]),
};
const TURN = Math.PI * 2;
// time, x, y, z, turn x, turn y, turn z, size
const WIDE = {
  phone: track([0, 0.02, -0.12, 0, -0.1, -0.4, 0.15, 1.66], [0.95, 1.35, 0.05, 0, 0, TURN - 0.3, 0.04, 1.9], [1.75, 1.25, 0.05, 0, 0.02, TURN - 0.12, 0, 1.86], [2.45, 6.2, 0.9, -2, 0.2, TURN - 1.2, -0.3, 1.5], [3.1, 6.2, -0.6, 0, 0, TURN - 1, 0, 1], [3.85, 3.0, -0.42, 1.5, -0.03, TURN - 0.3, 0.02, 0.98], [4.45, 3.0, -0.38, 1.5, -0.03, TURN - 0.2, 0.02, 0.98], [5.05, 2.95, -0.62, 0.4, -0.05, TURN - 0.62, -0.1, 1.25], [6, 2.85, -0.42, 0.4, -0.05, TURN - 0.42, -0.06, 1.25]),
  laptop: track([1.5, -1.5, -5.6, -1, 0.5, 0.9, 0, 1.1], [2.4, -1.55, -1.45, 0, 0.16, 0.42, 0, 1.2], [3.15, -1.45, -1.38, 0.5, 0.1, 0.26, 0, 1.2], [3.85, 1.15, -1.3, 0, 0.1, -0.2, 0, 1.12], [4.45, 1.1, -1.25, 0.2, 0.08, -0.12, 0, 1.12], [5.05, -2.7, -1.45, 0, 0.14, 0.56, 0.02, 0.86], [6, -2.6, -1.3, 0, 0.12, 0.4, 0, 0.86]),
  hand: track([0.55, 5.2, -4.4, 1.6, -0.2, -0.5, 0.7, 1.35], [1.12, 1.95, -1.98, 1.7, -0.12, -0.18, 0.2, 1.35], [1.7, 1.85, -1.75, 1.8, -0.05, -0.2, 0.16, 1.3], [2.62, -0.62, -1.75, 2, -0.1, 0.12, 0.06, 1.12], [2.95, -0.5, -1.9, 2, -0.16, 0.1, 0.02, 1.12], [3.4, 0.6, -5.4, 2, -0.2, 0, -0.3, 1.1]),
};
const TALL = {
  phone: track([0, -0.08, 0.64, 0, -0.1, -0.4, 0.13, 1.06], [0.95, -0.12, -1.2, 0, 0, TURN - 0.25, 0.04, 1.72], [1.75, -0.12, -1.15, 0, 0.02, TURN - 0.1, 0, 1.7], [2.45, 3.6, 0.6, -2, 0.2, TURN - 1.2, -0.3, 1.5], [3.1, 3.4, -1.6, 0, 0, TURN - 1, 0, 0.9], [3.85, 1.05, -2.0, 1.4, -0.03, TURN - 0.25, 0.02, 0.84], [4.45, 1.05, -1.95, 1.4, -0.03, TURN - 0.15, 0.02, 0.84], [5.05, 0.75, -2.1, 0.5, -0.05, TURN - 0.5, -0.1, 1.0], [6, 0.75, -2.0, 0.5, -0.05, TURN - 0.4, -0.06, 1.0]),
  laptop: track([1.5, 0, -7, -1, 0.5, 0.9, 0, 0.9], [2.4, 0, -1.75, 0, 0.16, 0.36, 0, 0.94], [3.15, 0, -1.7, 0, 0.1, 0.18, 0, 0.95], [3.85, -0.12, -1.55, 0, 0.1, -0.12, 0, 0.9], [4.45, -0.12, -1.5, 0, 0.08, -0.08, 0, 0.9], [5.05, -0.55, 0.0, -0.5, 0.14, 0.45, 0.02, 0.62], [6, -0.55, 0.1, -0.5, 0.12, 0.36, 0, 0.62]),
  hand: track([0.55, 2.6, -6, 1.4, -0.2, -0.5, 0.6, 1.25], [1.12, 0.62, -3.05, 1.5, -0.12, -0.15, 0.16, 1.25], [1.7, 0.55, -2.85, 1.5, -0.05, -0.15, 0.12, 1.2], [2.62, 0.42, -2.3, 1.9, -0.1, 0.1, 0.05, 0.92], [2.95, 0.5, -2.45, 1.9, -0.16, 0.1, 0.02, 0.92], [3.4, 1, -6.5, 2, -0.2, 0, -0.3, 0.9]),
};
/** The moments that are shown when a person does not want movement. */
const STILLS = [0, 1.25, 3.1, 4.2, 5.5];

function rounded(w, h, r) {
  const s = new THREE.Shape(), x = -w / 2, y = -h / 2;
  s.moveTo(x + r, y); s.lineTo(x + w - r, y); s.absarc(x + w - r, y + r, r, -Math.PI / 2, 0); s.lineTo(x + w, y + h - r); s.absarc(x + w - r, y + h - r, r, 0, Math.PI / 2);
  s.lineTo(x + r, y + h); s.absarc(x + r, y + h - r, r, Math.PI / 2, Math.PI); s.lineTo(x, y + r); s.absarc(x + r, y + r, r, Math.PI, Math.PI * 1.5); return s;
}
const slab = (w, h, d, r, b) => new THREE.ExtrudeGeometry(rounded(w - b * 2, h - b * 2, r - b), { depth: d - b * 2, bevelEnabled: true, bevelSize: b, bevelThickness: b, bevelSegments: 6, curveSegments: 22 }).translate(0, 0, -(d - b * 2) / 2);
function plate(w, h, r) { const g = new THREE.ShapeGeometry(rounded(w, h, r), 20), p = g.attributes.position, uv = g.attributes.uv; for (let i = 0; i < p.count; i++) uv.setXY(i, p.getX(i) / w + 0.5, p.getY(i) / h + 0.5); return g; }

/** A photo studio: dark, with a few long lamps, so that metal and glass get clean lines of light. */
function studio(renderer) {
  const s = new THREE.Scene(); s.background = new THREE.Color("#0b0c10");
  const lamp = (c, k, w, h, x, y, z) => { const m = new THREE.Mesh(new THREE.PlaneGeometry(w, h), new THREE.MeshBasicMaterial({ color: new THREE.Color(c).multiplyScalar(k), side: THREE.DoubleSide })); m.position.set(x, y, z); m.lookAt(0, 0, 0); s.add(m); };
  lamp("#ffffff", 9, 3, 9, -7, 3, 5); lamp("#ffffff", 5, 9, 2, 1, 8, 3); lamp("#ffffff", 6, 1.4, 9, 8, 0, 2); lamp("#ffffff", 4, 6, 5, -5, 1, -8); lamp("#ffffff", 1.2, 14, 8, 0, -8, 4);
  return new THREE.PMREMGenerator(renderer).fromScene(s, 0.02).texture;
}

/** The 21 points LinkBit reads from a hand, open (0) to closed (1), and the shape around them. */
const ROOTS = [[-0.27, 0.86, -0.16, 0.92], [-0.09, 0.92, -0.04, 1.02], [0.09, 0.89, 0.07, 0.95], [0.25, 0.8, 0.2, 0.78]];
const THUMB = [[V(-0.2, 0.24, 0), V(-0.42, 0.44, 0.02), V(-0.56, 0.64, 0), V(-0.65, 0.82, -0.02)], [V(-0.2, 0.24, -0.02), V(-0.36, 0.46, -0.14), V(-0.27, 0.65, -0.3), V(-0.1, 0.71, -0.39)]];
function joints(k) {
  const out = ROOTS.map(([x, y, splay, len]) => { let a = 0.06 + k * 1.25, p = V(x, y, 0); const pts = [p]; for (let i = 0; i < 3; i++) { p = p.clone().add(V(Math.sin(splay * (1 - k * 0.8)) * Math.cos(a), Math.cos(a), -Math.sin(a)).multiplyScalar([0.42, 0.27, 0.2][i] * len)); pts.push(p); a += 0.05 + k * [1.45, 1.05, 0][i]; } return pts; });
  out.push(THUMB[0].map((p, i) => p.clone().lerp(THUMB[1][i], k))); return out;
}
const POSES = [0, 0.45, 0.93];
function handCloud(count) {
  const P = POSES.map(joints), pos = POSES.map(() => new Float32Array(count * 3)), nor = POSES.map(() => new Float32Array(count * 3)), seed = new Float32Array(count), d = V(0, 0, 0), e = V(0, 0, 0), f = V(0, 0, 0), n = V(0, 0, 0), q = V(0, 0, 0);
  for (let i = 0; i < count; i++) {
    seed[i] = Math.random(); const pick = Math.random(), a = Math.random() * TURN, u = Math.random();
    if (pick < 0.55) { // fingers: rings around each bone, a dome at the tip
      const fi = Math.floor(Math.random() * 5), w = Math.random(), b = w < 0.42 ? 0 : w < 0.7 ? 1 : 2, tip = b === 2 && Math.random() < 0.35, th = Math.acos(Math.random());
      POSES.forEach((_, k) => { const A = P[k][fi][b], B = P[k][fi][b + 1]; d.subVectors(B, A).normalize(); e.set(1, 0, 0).addScaledVector(d, -d.x).normalize(); f.crossVectors(d, e); const r = (fi === 4 ? 0.095 : 0.088) * (1 - (b + u) * 0.075);
        n.copy(e).multiplyScalar(Math.cos(a)).addScaledVector(f, Math.sin(a)); if (tip) { n.multiplyScalar(Math.sin(th)).addScaledVector(d, Math.cos(th)); q.copy(B); } else q.lerpVectors(A, B, u); q.addScaledVector(n, r); q.toArray(pos[k], i * 3); n.toArray(nor[k], i * 3); });
    } else { // palm and the arm that fades out below it
      const arm = pick > 0.82, y = arm ? -1.5 * u * u : 0.02 + u * 0.92, wx = arm ? 0.2 + 0.06 * -y : 0.21 + 0.17 * Math.sin(Math.min(1, u * 1.35) * Math.PI / 2), wz = arm ? 0.13 + 0.03 * -y : 0.125 - 0.03 * u, c = Math.cos(a), s = Math.sin(a), sq = (v) => Math.sign(v) * Math.abs(v) ** 0.75;
      POSES.forEach((_, k) => { q.set(sq(c) * wx - (arm ? 0 : 0.01), y, sq(s) * wz); n.set(c * wz, 0, s * wx).normalize(); q.toArray(pos[k], i * 3); n.toArray(nor[k], i * 3); });
    }
  }
  const g = new THREE.BufferGeometry(); ["position", "pos1", "pos2"].forEach((k, i) => g.setAttribute(k, new THREE.BufferAttribute(pos[i], 3))); ["nor0", "nor1", "nor2"].forEach((k, i) => g.setAttribute(k, new THREE.BufferAttribute(nor[i], 3))); g.setAttribute("seed", new THREE.BufferAttribute(seed, 1)); return g;
}

export async function film({ back, front, calm }) {
  const paint = sky(back), P = await pictures(), small = innerWidth < 760;
  const renderer = new THREE.WebGLRenderer({ canvas: front, antialias: true, alpha: true, powerPreference: "high-performance" });
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  const scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera(28, 1, 0.1, 60); scene.environment = studio(renderer);
  const sun = new THREE.DirectionalLight("#fff", 1.4); sun.position.set(-3, 5, 6); scene.add(sun);
  const tex = (c) => { const t = new THREE.CanvasTexture(c); t.colorSpace = THREE.SRGBColorSpace; t.anisotropy = 8; return t; };
  const flat = (map, o = {}) => new THREE.MeshBasicMaterial({ map, toneMapped: false, transparent: true, ...o });
  const mesh = (g, m, to, x = 0, y = 0, z = 0) => { const o = new THREE.Mesh(g, m); o.position.set(x, y, z); to.add(o); return o; };
  const frame = new THREE.MeshPhysicalMaterial({ color: "#8d8a88", metalness: 1, roughness: 0.24 }), shell = new THREE.MeshPhysicalMaterial({ color: "#2a2a2d", metalness: 0.55, roughness: 0.38, clearcoat: 1, clearcoatRoughness: 0.12 });
  const alu = new THREE.MeshPhysicalMaterial({ color: "#b9bcc2", metalness: 1, roughness: 0.33 }), black = new THREE.MeshPhysicalMaterial({ color: "#050506", roughness: 0.12, clearcoat: 1 });
  const glass = new THREE.MeshPhysicalMaterial({ color: "#000", roughness: 0.06, specularIntensity: 0.45, transparent: true, blending: THREE.AdditiveBlending, depthWrite: false, envMapIntensity: 0.09 });
  const shadowMap = (() => { const c = document.createElement("canvas"); c.width = c.height = 128; const g = c.getContext("2d"), r = g.createRadialGradient(64, 64, 4, 64, 64, 64); r.addColorStop(0, "rgba(0,0,0,.62)"); r.addColorStop(.45, "rgba(0,0,0,.26)"); r.addColorStop(1, "rgba(0,0,0,0)"); g.fillStyle = r; g.fillRect(0, 0, 128, 128); return new THREE.CanvasTexture(c); })();
  const shadow = (w, h) => { const m = mesh(new THREE.PlaneGeometry(w, h), new THREE.MeshBasicMaterial({ map: shadowMap, transparent: true, depthWrite: false, toneMapped: false }), scene); m.renderOrder = -1; return m; };

  // Phone
  const phone = new THREE.Group(); scene.add(phone); const PW = 0.945, PH = 2.047;
  mesh(slab(1.0, 2.1, 0.105, 0.165, 0.03), frame, phone); mesh(plate(0.982, 2.082, 0.156), black, phone, 0, 0, 0.0532); mesh(plate(0.96, 2.06, 0.15), shell, phone, 0, 0, -0.0535).rotation.y = Math.PI;
  const lock = mesh(plate(PW, PH, 0.138), flat(tex(phoneScreen(P))), phone, 0, 0, 0.0545), feedMap = tex(feed(P)); feedMap.wrapT = THREE.RepeatWrapping; feedMap.repeat.y = 0.5;
  const page = mesh(plate(PW, PH, 0.138), flat(feedMap), phone, 0, 0, 0.0555); mesh(new THREE.CircleGeometry(0.026, 24), new THREE.MeshBasicMaterial({ color: "#000" }), phone, 0, 0.95, 0.057); mesh(plate(0.982, 2.082, 0.156), glass, phone, 0, 0, 0.059);
  mesh(slab(0.02, 0.3, 0.05, 0.009, 0.003), frame, phone, 0.506, 0.35, 0); mesh(slab(0.02, 0.16, 0.05, 0.009, 0.003), frame, phone, 0.506, 0.68, 0);
  mesh(slab(0.9, 0.4, 0.05, 0.14, 0.015), shell, phone, 0, 0.78, -0.07); for (const x of [-0.27, 0, 0.27]) { mesh(new THREE.CylinderGeometry(0.115, 0.115, 0.04, 40), frame, phone, x, 0.78, -0.105).rotation.x = Math.PI / 2; mesh(new THREE.CylinderGeometry(0.092, 0.092, 0.045, 40), black, phone, x, 0.78, -0.107).rotation.x = Math.PI / 2; }
  const phoneShadow = shadow(3.1, 4.6);

  // Laptop. Its origin is the hinge.
  const laptop = new THREE.Group(); scene.add(laptop); const W = 3.5, H = 2.24, at = new THREE.Object3D();
  mesh(slab(W, 2.36, 0.1, 0.13, 0.03), alu, laptop, 0, -0.05, 1.18).rotation.x = -Math.PI / 2; mesh(plate(3.16, 1.06, 0.04), black, laptop, 0, 0.002, 0.77).rotation.x = -Math.PI / 2;
  const keys = new THREE.InstancedMesh(slab(0.195, 0.175, 0.024, 0.03, 0.008), new THREE.MeshPhysicalMaterial({ color: "#26272b", roughness: 0.55 }), 70);
  for (let r = 0, n = 0; r < 5; r++) for (let k = 0; k < 14; k++) { at.position.set((k - 6.5) * 0.222, 0.01, 0.36 + r * 0.204); at.rotation.x = -Math.PI / 2; at.updateMatrix(); keys.setMatrixAt(n++, at.matrix); } laptop.add(keys);
  mesh(plate(1.3, 0.78, 0.06), new THREE.MeshPhysicalMaterial({ color: "#a9acb3", metalness: 1, roughness: 0.42 }), laptop, 0, 0.003, 1.84).rotation.x = -Math.PI / 2;
  const lid = new THREE.Group(); laptop.add(lid); mesh(slab(W, H, 0.06, 0.13, 0.022), alu, lid, 0, H / 2, -0.03); mesh(plate(W - 0.04, H - 0.04, 0.112), black, lid, 0, H / 2, 0.0012);
  const SW = W - 0.13, SH = SW * 0.625, desk = new THREE.Group(); desk.position.set(0, H / 2, 0.004); lid.add(desk);
  mesh(plate(SW, SH, 0.07), flat(tex(laptopScreen(P))), desk); const lake = tex(P[0]), DW = 0.88, DH = DW * 13 / 6, DX = 1.02;
  const dropped = mesh(plate(DW, DH, 0.07), flat(lake), desk, DX, 0.02, 0.006), mirror = mesh(plate(DW, DH, 0.1), flat(feedMap), desk, DX, 0.02, 0.008); mesh(plate(SW, SH, 0.07), glass, desk, 0, 0, 0.012);
  const deskShadow = shadow(7, 2.4);

  // The photo, taken apart into small squares: on the phone, around the hand, on the laptop.
  const COLS = small ? 62 : 84, ROWS = Math.round(COLS * 13 / 6), N = COLS * ROWS, uv = new Float32Array(N * 3), cloud = new Float32Array(N * 3), seeds = new Float32Array(N * 3);
  for (let i = 0; i < N; i++) { uv[i * 3] = (i % COLS + 0.5) / COLS; uv[i * 3 + 1] = (Math.floor(i / COLS) + 0.5) / ROWS; const a = Math.random() * TURN, r = 0.62 + 0.42 * Math.random() ** 1.6; cloud.set([Math.cos(a) * r, (Math.random() + Math.random() - 1) * 0.13, Math.sin(a) * r], i * 3); seeds.set([Math.random(), Math.random(), Math.random()], i * 3); }
  const bits = new THREE.BufferGeometry(); bits.setAttribute("position", new THREE.BufferAttribute(uv, 3)); bits.setAttribute("cloud", new THREE.BufferAttribute(cloud, 3)); bits.setAttribute("seed", new THREE.BufferAttribute(seeds, 3));
  const U = { map: { value: lake }, A: { value: phone.matrixWorld }, B: { value: new THREE.Matrix4() }, C: { value: desk.matrixWorld }, pick: { value: 0 }, drop: { value: 0 }, t: { value: 0 }, px: { value: 1 } };
  const swarm = new THREE.Points(bits, new THREE.ShaderMaterial({ uniforms: U, vertexShader: `
    attribute vec3 cloud, seed; uniform mat4 A, B, C; uniform float pick, drop, t, px; varying vec2 vUv; varying float glow;
    float s(float a, float b, float x){ x = clamp((x-a)/(b-a), 0., 1.); return x*x*(3.-2.*x); }
    void main(){ vUv = position.xy; vec2 g = position.xy - .5; float d = (1. - position.y) * .45 + seed.x * .2; float p = s(d, d + .35, pick), q = s(seed.x * .5, seed.x * .5 + .5, drop);
      vec3 a = (A * vec4(g * vec2(${PW}, ${PH}), .062, 1.)).xyz; float w = t * (.7 + .5 * seed.y); mat2 r = mat2(cos(w), -sin(w), sin(w), cos(w)); vec3 k = cloud; k.xz = r * k.xz; k.xy = mat2(.94, .34, -.34, .94) * k.xy; k.yz = mat2(.9, .43, -.43, .9) * k.yz;
      vec3 b = (B * vec4(k + vec3(0., .82, -.1), 1.)).xyz; vec3 c = (C * vec4(g * vec2(${DW}, ${DH}) + vec2(${DX}, .02), .014, 1.)).xyz;
      vec3 o = mix(mix(a, b, p), c, q); float air = p * (1. - p) + q * (1. - q); o += (seed - .5) * vec3(1.6, 1.8, 2.2) * air * 2.4; o.y += air * .9; o.z += air * 1.2;
      float loose = p * (1. - q); glow = loose; vec4 m = viewMatrix * vec4(o, 1.); gl_Position = projectionMatrix * m;
      float cell = mix(length(A[0].xyz) * ${PW}, length(C[0].xyz) * ${DW}, step(.5, q)) / ${COLS}.; gl_PointSize = px * mix(cell * 1.12, .009 + .026 * seed.y * seed.y, max(loose, min(1., air * 4.))) / -m.z; if (pick <= d) gl_PointSize = 0.; }`,
    fragmentShader: "uniform sampler2D map; varying vec2 vUv; varying float glow; void main(){ vec3 c = texture2D(map, vUv).rgb; gl_FragColor = vec4(mix(c, c * 1.25 + vec3(.1,.05,.02), glow), 1.); \n#include <colorspace_fragment>\n }" })); swarm.frustumCulled = false; scene.add(swarm);

  // The hand, as LinkBit sees it.
  const HU = { k: { value: 0 }, px: { value: 1 }, ink: { value: new THREE.Color() }, rim: { value: new THREE.Color() } }, hand = new THREE.Points(handCloud(small ? 15000 : 26000), new THREE.ShaderMaterial({ uniforms: HU, transparent: true, vertexShader: `
    attribute vec3 pos1, pos2, nor0, nor1, nor2; attribute float seed; uniform float k, px; varying float f, l, fade; void main(){ float a = clamp(k*2., 0., 1.), b = clamp(k*2.-1., 0., 1.); vec3 p = mix(mix(position, pos1, a), pos2, b), n = normalize(normalMatrix * mix(mix(nor0, nor1, a), nor2, b));
      vec4 m = modelViewMatrix * vec4(p, 1.); vec3 e = normalize(-m.xyz); float d = dot(n, e); f = pow(1. - max(d, 0.), 2.); l = .5 + .5 * dot(n, normalize(vec3(-.6,.7,.5))); fade = smoothstep(-1.4, -.2, p.y); gl_Position = projectionMatrix * m; gl_PointSize = d < -.05 || seed > fade + .05 ? 0. : px * (.0125 + .006 * seed) / -m.z; }`,
    fragmentShader: "uniform vec3 ink, rim; varying float f, l, fade; void main(){ if (length(gl_PointCoord - .5) > .5) discard; gl_FragColor = vec4(mix(ink * (.45 + .6 * l), rim, f), 1.); \n#include <colorspace_fragment>\n }" })); hand.frustumCulled = false; scene.add(hand);
  const LINKS = [[0, 1], [1, 2], [2, 3]], line = new THREE.LineSegments(new THREE.BufferGeometry().setAttribute("position", new THREE.BufferAttribute(new Float32Array((15 + 5) * 6), 3)), new THREE.LineBasicMaterial({ color: "#fff", transparent: true, opacity: 0.9, depthTest: false, toneMapped: false })); line.frustumCulled = false; hand.add(line);
  const nodes = new THREE.InstancedMesh(new THREE.SphereGeometry(0.026, 14, 10), new THREE.MeshBasicMaterial({ color: "#fff", depthTest: false, transparent: true, toneMapped: false }), 21); nodes.frustumCulled = false; hand.add(nodes); line.renderOrder = nodes.renderOrder = 5;
  function bones(k) { const J = joints(k * 0.93), a = line.geometry.attributes.position; let n = 0, m = 0; const wrist = V(0, 0.02, 0.1), out = (p) => V(p.x, p.y, p.z + 0.1), put = (p) => { at.position.copy(p); at.rotation.set(0, 0, 0); at.updateMatrix(); nodes.setMatrixAt(m++, at.matrix); }; put(wrist);
    J.forEach((f) => { a.setXYZ(n++, ...wrist); a.setXYZ(n++, ...out(f[0])); f.forEach((p) => put(out(p))); LINKS.forEach(([x, y]) => { a.setXYZ(n++, ...out(f[x])); a.setXYZ(n++, ...out(f[y])); }); }); a.needsUpdate = nodes.instanceMatrix.needsUpdate = true; }

  // Files on their way.
  const cards = [["Holiday.mp4", "1.4 GB", "#111113", "#FFFFFF"], 1, ["Notes.pdf", "820 KB", "#FFFFFF", "#111113"], 2, ["Songs.zip", "310 MB", "#3A3A3F", "#FFFFFF"], 3, ["Plan.docx", "64 KB", "#FFFFFF", "#111113"], 0].map((c) => { const o = new THREE.Group(), m = flat(tex(Array.isArray(c) ? file(...c) : print(P[c]))); mesh(plate(0.58, 0.731, 0.08), m, o, 0, 0, 0.012); mesh(slab(0.58, 0.731, 0.02, 0.08, 0.006), new THREE.MeshPhysicalMaterial({ color: "#fff", roughness: 0.4 }), o); scene.add(o); return o; });

  // Fixed drawing order, so that a fading picture always lies on top of the screen behind it.
  lock.renderOrder = desk.children[0].renderOrder = 1; page.renderOrder = dropped.renderOrder = mirror.renderOrder = 2; hand.renderOrder = 4; scene.traverse((o) => { if (o.material === glass) o.renderOrder = 3; }); cards.forEach((c) => { c.children[0].renderOrder = 4; });

  let wide = true, p = 0, want = 0, T = 3, last = 0, raf = 0, run = true, mx = 0, my = 0, sx = 0, sy = 0, ratio = Math.min(devicePixelRatio, small ? 2 : 1.75), slow = 0;
  function size() { const w = front.clientWidth, h = front.clientHeight; if (!w || !h) return; renderer.setPixelRatio(ratio); renderer.setSize(w, h, false); wide = w / h > 1.05; camera.aspect = w / h; const t = Math.tan(14 * Math.PI / 180) * 2; camera.position.set(0, 0, wide ? Math.max(10, 8.4 / camera.aspect / t) : Math.max(12, 3.5 / camera.aspect / t)); camera.updateProjectionMatrix(); U.px.value = HU.px.value = h * ratio / t; }
  new ResizeObserver(() => { size(); if (!raf) draw(0); }).observe(front);
  const place = (o, [x, y, z, rx, ry, rz, s]) => { o.position.set(x, y, z); o.rotation.set(rx, ry, rz); o.scale.setScalar(s); }, show = (o, v) => { o.visible = v > 0.01; o.material.opacity = v; };
  const A = V(0, 0, 0), B = V(0, 0, 0), INK = [new THREE.Color("#ffffff"), new THREE.Color("#ffffff")];

  function draw(dt) {
    T += dt; sx += (mx - sx) * Math.min(1, dt * 4); sy += (my - sy) * Math.min(1, dt * 4); const K = wide ? WIDE : TALL, idle = calm ? 0 : 1;
    const view = camera.position.z * Math.tan(14 * Math.PI / 180) * 2, S = SUN[wide ? "wide" : "tall"](p); paint(calm ? 3 : T, SKY[document.documentElement.dataset.theme === "dark" ? "dark" : "light"](p), S.map((v, i) => (v + (i < 2 ? [-sx, sy][i] * 0.25 : 0)) / view));
    place(phone, K.phone(p)); phone.position.y += Math.sin(T * 0.9) * 0.04 * idle; phone.rotation.y += sx * 0.35 + Math.sin(T * 0.6) * 0.05 * idle; phone.rotation.x += sy * 0.22;
    place(laptop, K.laptop(p)); laptop.position.y += Math.sin(T * 0.7 + 1) * 0.02 * idle; laptop.rotation.y += sx * 0.1; laptop.rotation.x += sy * 0.05; laptop.visible = p > 1.5; lid.rotation.x = 1.52 - 1.72 * step(p, 1.75, 2.4);
    place(hand, K.hand(p)); hand.visible = p > 0.55 && p < 3.4; const fist = step(p, 1.28, 1.5) - step(p, 2.62, 2.8); hand.rotation.z += Math.sin(T * 1.1) * 0.03 * idle; hand.position.x += sx * 0.12;
    HU.k.value = fist; HU.ink.value.copy(INK[0]); HU.rim.value.copy(INK[1]); if (hand.visible) bones(fist);
    scene.updateMatrixWorld(true);
    phoneShadow.position.set(phone.position.x + 0.25, phone.position.y - 0.35 * phone.scale.x, phone.position.z - 0.9); phoneShadow.scale.setScalar(phone.scale.x * 0.62); phoneShadow.material.opacity = 0.75;
    deskShadow.visible = laptop.visible; deskShadow.position.set(laptop.position.x, laptop.position.y - 0.42, laptop.position.z - 0.6); deskShadow.scale.setScalar(laptop.scale.x * 0.8); deskShadow.material.opacity = 0.7;

    U.pick.value = step(p, 1.42, 1.85); U.drop.value = step(p, 2.68, 3.08); U.t.value = T; U.B.value.copy(hand.matrixWorld); swarm.visible = p > 1.42 && p < 3.45;
    lock.material.color.setScalar(1 - 0.86 * U.pick.value); show(page, step(p, 3.05, 3.2)); show(dropped, step(p, 3.04, 3.1) * (1 - step(p, 3.45, 3.6))); show(mirror, step(p, 3.45, 3.65) * (1 - step(p, 4.7, 4.9)));
    feedMap.offset.y = 0.5 - 0.25 * (step(p, 3.75, 4.05) + step(p, 4.15, 4.45)) - 0.25 * (step((T / 5) % 1, 0.4, 0.6) + Math.floor(T / 5)) * idle * (p > 4.5 ? 1 : 0);

    const f = step(p, 4.75, 5.05); if (f > 0) { desk.getWorldPosition(A); phone.getWorldPosition(B); }
    cards.forEach((c, i) => { c.visible = f > 0; if (!f) return; const t = (i / cards.length + p * 0.32 + (calm ? 0 : T * 0.055)) % 1, w = t * TURN * 1.15 + 0.6, r = Math.sin(t * Math.PI) * (wide ? 0.95 : 0.55); c.position.lerpVectors(A, B, t); c.position.y += Math.cos(w) * r * 0.75 - 0.05; c.position.z += Math.sin(w) * r * 1.1 + 0.55; c.rotation.set(0.1 + sy * 0.3, Math.sin(w) * 0.5, Math.cos(w * 1.3) * 0.2); c.scale.setScalar(f * (wide ? 1.12 : 0.8) * step(t, 0, 0.16) * (1 - step(t, 0.86, 1)) + 0.0001); });
    renderer.render(scene, camera);
  }
  function loop(now) { raf = 0; const gap = (now - last) / 1000; last = now; const dt = Math.min(0.05, gap || 0.016); p += (want - p) * (1 - Math.exp(-Math.min(1, gap || 0.016) * 6)); draw(dt);
    // A slower computer gets fewer pixels, not fewer pictures per second.
    slow = gap < 1.5 && gap > 0.026 ? slow + Math.min(8, gap / 0.026) : Math.max(0, slow - 0.5); if (slow > 40 && ratio > 0.8) { ratio *= 0.78; slow = 0; size(); } wake(); }
  function wake() { if (!raf && run && !calm && !document.hidden) raf = requestAnimationFrame(loop); }
  document.addEventListener("visibilitychange", wake);
  if (!calm) addEventListener("pointermove", (e) => { if (e.pointerType === "mouse") { mx = e.clientX / innerWidth - 0.5; my = e.clientY / innerHeight - 0.5; } }, { passive: true });
  size(); draw(0); wake();
  return {
    to(v) { if (calm) { const s = STILLS.findLast((x) => v >= x - 0.55) ?? 0; if (s !== p) { p = s; draw(0); } } else want = v; },
    run(v) { run = v; if (v) wake(); },
    /** After the page changed between light and dark. */
    paint() { if (!raf) draw(0); },
    /** For taking a picture of one moment. */
    at(v) { run = false; cancelAnimationFrame(raf); raf = 0; p = want = v; draw(0); },
  };
}
