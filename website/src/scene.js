import * as THREE from "three";
import { RoomEnvironment } from "three/addons/environments/RoomEnvironment.js";
import { canvas, box, feed, file, laptopScreen, phoneScreen, photo } from "./art.js";

const V = (x, y, z) => new THREE.Vector3(x, y, z);
const clamp = (v, a = 0, b = 1) => Math.min(b, Math.max(a, v));
const ease = (t) => { t = clamp(t); return t * t * (3 - 2 * t); };
/** 0 before a, 1 after b, smooth between. */
const step = (t, a, b) => ease((t - a) / (b - a));
const WARM = new THREE.Color("#FF7A33"), COOL = new THREE.Color("#5BB8F5");

function rounded(w, h, r) {
  const s = new THREE.Shape(), x = -w / 2, y = -h / 2;
  s.moveTo(x + r, y); s.lineTo(x + w - r, y); s.absarc(x + w - r, y + r, r, -Math.PI / 2, 0); s.lineTo(x + w, y + h - r); s.absarc(x + w - r, y + h - r, r, 0, Math.PI / 2);
  s.lineTo(x + r, y + h); s.absarc(x + r, y + h - r, r, Math.PI / 2, Math.PI); s.lineTo(x, y + r); s.absarc(x + r, y + r, r, Math.PI, Math.PI * 1.5);
  return s;
}
/** A slab with rounded corners and softened edges, `d` thick, centred. */
function slab(w, h, d, r, bevel) {
  const g = new THREE.ExtrudeGeometry(rounded(w - bevel * 2, h - bevel * 2, r - bevel), { depth: d - bevel * 2, bevelEnabled: true, bevelSize: bevel, bevelThickness: bevel, bevelSegments: 4, curveSegments: 14 });
  return g.translate(0, 0, -(d - bevel * 2) / 2);
}
/** A flat rounded picture whose texture fills it. */
function plate(w, h, r) {
  const g = new THREE.ShapeGeometry(rounded(w, h, r), 14), p = g.attributes.position, uv = g.attributes.uv;
  for (let i = 0; i < p.count; i++) uv.setXY(i, p.getX(i) / w + 0.5, p.getY(i) / h + 0.5);
  return g;
}

export function start(el, calm) {
  const renderer = new THREE.WebGLRenderer({ canvas: el, antialias: true, alpha: true, powerPreference: "high-performance" });
  renderer.toneMapping = THREE.ACESFilmicToneMapping;
  renderer.toneMappingExposure = 1.05;
  const scene = new THREE.Scene(), camera = new THREE.PerspectiveCamera(30, 1, 0.1, 60);
  const pm = new THREE.PMREMGenerator(renderer);
  scene.environment = pm.fromScene(new RoomEnvironment(), 0.04).texture; scene.environmentIntensity = 0.42;
  const light = (c, i, x, y, z) => { const l = new THREE.DirectionalLight(c, i); l.position.set(x, y, z); scene.add(l); };
  light("#ffffff", 1.7, 2, 5, 6); light("#FF8A48", 3.2, 6, 1.5, -3); light("#5BB8F5", 3.4, -6, 2.5, -3);

  const tex = (c) => { const t = new THREE.CanvasTexture(c); t.colorSpace = THREE.SRGBColorSpace; t.anisotropy = 8; return t; };
  const flat = (map, o = {}) => new THREE.MeshBasicMaterial({ map, toneMapped: false, transparent: true, ...o });
  const mesh = (g, m, parent, x = 0, y = 0, z = 0) => { const o = new THREE.Mesh(g, m); o.position.set(x, y, z); parent.add(o); return o; };
  const metal = new THREE.MeshStandardMaterial({ color: "#3b3c42", metalness: 0.9, roughness: 0.34 }), dark = new THREE.MeshStandardMaterial({ color: "#0b0b0d", metalness: 0.4, roughness: 0.25 });
  const world = new THREE.Group(); scene.add(world);

  // Phone
  const phone = new THREE.Group(); world.add(phone);
  mesh(slab(1.0, 2.1, 0.1, 0.15, 0.028), metal, phone); mesh(plate(0.965, 2.065, 0.135), dark, phone, 0, 0, 0.0508);
  const still = mesh(plate(0.925, 2.0, 0.115), flat(tex(phoneScreen())), phone, 0, 0, 0.053);
  const feedMap = tex(feed()); feedMap.wrapT = THREE.RepeatWrapping; feedMap.repeat.y = 0.54;
  const phoneFeed = mesh(plate(0.925, 2.0, 0.115), flat(feedMap), phone, 0, 0, 0.0545);
  mesh(new THREE.CircleGeometry(0.024, 20), new THREE.MeshBasicMaterial({ color: "#050506" }), phone, 0, 0.93, 0.056);
  mesh(new THREE.BoxGeometry(0.02, 0.26, 0.05), metal, phone, 0.503, 0.35, 0);
  mesh(slab(0.34, 0.5, 0.05, 0.09, 0.015), metal, phone, -0.24, 0.7, -0.06);
  for (const y of [0.82, 0.58]) { const l = mesh(new THREE.CylinderGeometry(0.085, 0.085, 0.04, 28), dark, phone, -0.24, y, -0.09); l.rotation.x = Math.PI / 2; }

  // Laptop. Its origin is the hinge.
  const laptop = new THREE.Group(); world.add(laptop);
  const W = 3.5, H = 2.24, base = mesh(slab(W, 2.36, 0.11, 0.13, 0.03), metal, laptop, 0, -0.055, 1.18); base.rotation.x = -Math.PI / 2;
  const keys = new THREE.InstancedMesh(slab(0.19, 0.17, 0.03, 0.03, 0.008), new THREE.MeshStandardMaterial({ color: "#17171a", roughness: 0.65 }), 70), at = new THREE.Object3D();
  for (let r = 0, n = 0; r < 5; r++) for (let k = 0; k < 14; k++) { at.position.set((k - 6.5) * 0.222, 0.008, 0.36 + r * 0.2); at.rotation.x = -Math.PI / 2; at.updateMatrix(); keys.setMatrixAt(n++, at.matrix); }
  laptop.add(keys);
  const pad = mesh(plate(1.1, 0.68, 0.06), new THREE.MeshStandardMaterial({ color: "#2b2c31", metalness: 0.7, roughness: 0.4 }), laptop, 0, 0.004, 1.86); pad.rotation.x = -Math.PI / 2;
  const lid = new THREE.Group(); lid.rotation.x = -0.2; laptop.add(lid);
  mesh(slab(W, H, 0.07, 0.13, 0.025), metal, lid, 0, H / 2, -0.03); mesh(plate(W - 0.05, H - 0.05, 0.11), dark, lid, 0, H / 2, 0.0065);
  const SW = W - 0.17, SH = SW * 0.625; mesh(plate(SW, SH, 0.05), flat(tex(laptopScreen())), lid, 0, H / 2 + 0.01, 0.009);
  /** What appeared on the laptop: the dropped photo, or the phone's screen. */
  const picture = tex(canvas(720, 900, (g, w, h) => { box(g, 0, 0, w, h, 0, "#F6F4F0"); g.translate(22, 22); photo(g, w - 44, h - 44, 0); }));
  const dropped = mesh(plate(0.98, 1.225, 0.045), flat(picture), lid, 1.0, H / 2 + 0.09, 0.022);
  const mirror = new THREE.Group(); mirror.position.set(1.0, H / 2 + 0.07, 0.024); lid.add(mirror);
  mesh(plate(0.9, 1.88, 0.09), new THREE.MeshBasicMaterial({ color: "#0b0b0d" }), mirror); mesh(plate(0.85, 1.83, 0.07), flat(feedMap), mirror, 0, 0, 0.002);

  // The photo on its way, and files.
  const card = mesh(slab(0.72, 0.9, 0.025, 0.05, 0.008), new THREE.MeshStandardMaterial({ color: "#f6f4f0", roughness: 0.5 }), world);
  mesh(plate(0.69, 0.87, 0.04), flat(picture), card, 0, 0, 0.014); mesh(plate(0.69, 0.87, 0.04), flat(picture), card, 0, 0, -0.014).rotation.y = Math.PI;
  const files = [["Holiday.mp4", "1.4 GB", "#FF7A33"], ["Notes.pdf", "820 KB", "#D9486A"], ["Music", "64 songs", "#1B67A6"], ["Photos.zip", "310 MB", "#17734A"]].map(([n, s, c]) => {
    const m = flat(tex(file(n, s, c)), { side: THREE.DoubleSide }); return mesh(plate(0.72, 0.43, 0.075), m, world);
  });

  // The way between the two devices.
  const N = 54, dots = new THREE.InstancedMesh(new THREE.SphereGeometry(0.019, 10, 8), new THREE.MeshBasicMaterial({ toneMapped: false }), N); dots.frustumCulled = false; world.add(dots);
  const tint = new THREE.Color(); for (let i = 0; i < N; i++) dots.setColorAt(i, tint);

  // A hand of 21 points, the same ones that LinkBit reads from the camera.
  const hand = new THREE.Group(), skin = new THREE.MeshStandardMaterial({ color: "#d9d2ca", roughness: 0.5, metalness: 0.02 }), joint = new THREE.MeshBasicMaterial({ color: WARM, toneMapped: false }); world.add(hand);
  const bone = new THREE.CylinderGeometry(1, 1, 1, 18, 1, true), ball = new THREE.SphereGeometry(1, 20, 14);
  const roots = [[-0.27, 0.86, -0.16, 0.92], [-0.09, 0.92, -0.04, 1.02], [0.09, 0.89, 0.07, 0.95], [0.25, 0.8, 0.2, 0.78]];
  const fingers = [...roots, null].map(() => ({ bones: [0, 1, 2].map(() => mesh(bone, skin, hand)), balls: [0, 1, 2, 3].map(() => mesh(ball, skin, hand)), dots: [0, 1, 2, 3].map(() => mesh(ball, joint, hand)) }));
  const palm = new THREE.Shape(); palm.moveTo(-0.17, 0.02); palm.bezierCurveTo(-0.3, 0.2, -0.33, 0.5, -0.29, 0.82); palm.quadraticCurveTo(-0.08, 0.95, 0.12, 0.87); palm.lineTo(0.27, 0.78); palm.bezierCurveTo(0.3, 0.5, 0.24, 0.25, 0.17, 0.02); palm.quadraticCurveTo(0, -0.04, -0.17, 0.02);
  mesh(new THREE.ExtrudeGeometry(palm, { depth: 0.05, bevelEnabled: true, bevelSize: 0.06, bevelThickness: 0.075, bevelSegments: 7, curveSegments: 18 }).translate(0, 0, -0.03), skin, hand);
  const cuff = mesh(new THREE.CylinderGeometry(0.2, 0.3, 2.4, 30), new THREE.MeshStandardMaterial({ color: "#1f4c70", roughness: 0.8 }), hand, 0, -1.24, 0); cuff.scale.z = 0.68;
  mesh(ball, joint, hand, 0, 0.04, 0.118).scale.setScalar(0.024);
  const up = V(0, 1, 0), mid = V(0, 0, 0), dir = V(0, 0, 0), thumbs = [[V(-0.2, 0.24, 0), V(-0.42, 0.44, 0.02), V(-0.56, 0.64, 0), V(-0.65, 0.82, -0.02)], [V(-0.2, 0.24, -0.02), V(-0.36, 0.46, -0.14), V(-0.27, 0.65, -0.3), V(-0.1, 0.71, -0.39)]];
  function bend(k) {
    fingers.forEach((f, n) => {
      const pts = [], wide = n === 4 ? 0.092 : [0.085, 0.088, 0.084, 0.073][n];
      if (n < 4) {
        const [x, y, splay, len] = roots[n]; let a = 0.06 + k * 1.25, p = V(x, y, 0); pts.push(p);
        for (let i = 0; i < 3; i++) { p = p.clone().add(V(Math.sin(splay * (1 - k * 0.8)) * Math.cos(a), Math.cos(a), -Math.sin(a)).multiplyScalar([0.42, 0.27, 0.2][i] * len)); pts.push(p); a += 0.05 + k * [1.45, 1.05, 0][i]; }
      } else for (let i = 0; i < 4; i++) pts.push(thumbs[0][i].clone().lerp(thumbs[1][i], k));
      pts.forEach((p, i) => { const r = wide * (1 - i * 0.075); f.balls[i].position.copy(p); f.balls[i].scale.setScalar(r); f.dots[i].position.copy(p).add(V(0, i === 3 ? 0.02 : 0, r * 0.93)); f.dots[i].scale.setScalar(0.022); });
      f.bones.forEach((b, i) => { const p = pts[i], q = pts[i + 1], r = wide * (1 - i * 0.075); dir.subVectors(q, p); b.scale.set(r * 0.985, dir.length(), r * 0.985); b.position.copy(mid.addVectors(p, q).multiplyScalar(0.5)); b.quaternion.setFromUnitVectors(up, dir.normalize()); });
    });
  }

  // One pose for each part of the page: position, turn and size.
  const P = (x, y, z, rx, ry, rz, s = 1) => ({ p: V(x, y, z), q: new THREE.Quaternion().setFromEuler(new THREE.Euler(rx, ry, rz)), s });
  const poses = {
    phone: [P(-1.72, -0.1, 1.1, -0.06, 0.42, 0.05), P(0.85, 0.1, 0.7, -0.04, -0.2, -0.03, 1.1), P(-1.85, -0.05, 1.0, -0.03, 0.34, 0.02, 1.05), P(-1.5, -0.1, 0.8, -0.08, 0.5, 0.06, 0.9)],
    laptop: [P(0.75, -1.05, -0.7, 0.13, -0.34, 0), P(-1.55, -0.9, -1.7, 0.12, 0.42, 0, 0.72), P(0.72, -1.05, -0.3, 0.1, -0.18, 0), P(0.5, -0.92, -1.0, 0.16, -0.42, 0, 0.8)],
  };
  const now = { phone: P(-1.72, -0.1, 1.1, -0.06, 0.42, 0.05), laptop: P(0.75, -1.05, -0.7, 0.13, -0.34, 0) }, seen = [1, 0, 0, 0];
  let part = 0, side = 1, clock = 0, last = 0, ox = 0, px = 0, py = 0, tx = 0, ty = 0, wide = true, frame = 0, run = true;

  function size() {
    const w = el.clientWidth, h = el.clientHeight; if (!w || !h) return;
    renderer.setPixelRatio(Math.min(devicePixelRatio, w > 1500 ? 1.25 : 1.6)); renderer.setSize(w, h, false);
    wide = w > 860; camera.aspect = w / h; camera.position.set(0, 0.35, wide ? Math.max(10.6, 17.2 / camera.aspect) : Math.max(13.4, 7.9 / camera.aspect)); camera.lookAt(0, 0.05, 0); camera.updateProjectionMatrix();
  }
  new ResizeObserver(() => { size(); if (calm) draw(0); }).observe(el);

  const a = V(0, 0, 0), b = V(0, 0, 0), m = V(0, 0, 0), t1 = V(0, 0, 0);
  const curve = (t, out) => { const u = 1 - t; return out.set(0, 0, 0).addScaledVector(a, u * u).addScaledVector(m, 2 * u * t).addScaledVector(b, t * t); };
  const show = (o, v) => { o.visible = v > 0.01; o.traverse((c) => { if (c.material?.transparent) c.material.opacity = v; }); };
  const place = (o, s) => { o.position.copy(s.p); o.quaternion.copy(s.q); o.scale.setScalar(s.s); };

  function draw(dt) {
    clock += dt; const k = dt ? 1 - Math.exp(-dt * 4.2) : 1, T = clock;
    for (const n of ["phone", "laptop"]) { const s = now[n], g = poses[n][part]; s.p.lerp(g.p, k); s.q.slerp(g.q, k); s.s += (g.s - s.s) * k; place(n === "phone" ? phone : laptop, s); }
    for (let i = 0; i < 4; i++) seen[i] += ((i === part) - seen[i]) * k;
    phone.position.y += Math.sin(T * 0.9) * 0.045; laptop.position.y += Math.sin(T * 0.75 + 1) * 0.03;
    ox += (side - ox) * k; tx += (px - tx) * k; ty += (py - ty) * k;
    world.position.set(wide ? ox * 1.95 : 0, wide ? 0 : -1.95, 0); world.scale.setScalar(wide ? 1 : 0.84); world.rotation.set(ty * 0.07, tx * 0.16 + Math.sin(T * 0.3) * 0.03, 0);
    world.updateMatrixWorld(true);

    a.set(0, 0, 0.12); phone.localToWorld(a); world.worldToLocal(a); b.set(0.98 - 1.25 * seen[1], H / 2 + 0.1, 0.12); lid.localToWorld(b); world.worldToLocal(b);
    m.addVectors(a, b).multiplyScalar(0.5); m.y += 1.35 + 0.25 * seen[1]; m.z += 0.95 + 2.9 * seen[1];

    // Grab, carry, drop.
    const L = 7.2, h = calm ? 0.42 : (T % L) / L, story = clamp(seen[0] + seen[1]), close = step(h, 0.15, 0.21) - step(h, 0.55, 0.6), go = step(h, 0.26, 0.54), land = step(h, 0.555, 0.63), gone = step(h, 0.93, 0.99), come = step(h, 0.0, 0.12) - step(h, 0.68, 0.78);
    curve(go, t1); hand.visible = story > 0.03 && come > 0.01;
    if (hand.visible) {
      bend(close * 0.93); const s = (0.98 + 0.3 * seen[1]) * story;
      hand.position.copy(t1).add(V(0.12, -0.95 - (1 - come) * 1.7, 0.62)); hand.rotation.set(-0.16 + 0.1 * close, (0.2 - go * 0.5) * (1 - seen[1]), 0.12 - go * 0.24 + Math.sin(go * Math.PI) * 0.1); hand.scale.setScalar(s);
    }
    const inHand = step(h, 0.17, 0.25), held = story * step(h, 0.16, 0.17) * (1 - step(h, 0.61, 0.63)); card.visible = held > 0.02;
    if (card.visible) {
      const s = (1.25 - 0.47 * inHand) * (1 - land) + 1.36 * land; card.scale.setScalar(s * Math.min(1, held * 1.4)); card.position.copy(t1).add(V(0.05 * (1 - land), 0.42 * inHand * (1 - land), (0.1 + 0.2 * inHand) * (1 - land)));
      card.quaternion.copy(now.phone.q).slerp(now.laptop.q, go); card.rotateZ(-0.12 * inHand * (1 - land)); if (land > 0) card.rotateX(-0.2 * land);
    }
    still.material.color.setScalar(1 - 0.72 * story * step(h, 0.17, 0.22) * (1 - gone));
    const d = story * step(h, 0.6, 0.63) * (1 - gone); show(dropped, d); dropped.scale.setScalar(1 + 0.05 * (1 - step(h, 0.63, 0.7)));

    // The same page on the phone and in the window.
    show(phoneFeed, seen[2]); show(mirror, seen[2]); mirror.scale.setScalar(0.86 + 0.14 * ease(seen[2]));
    { const c = (T % 5.2) / 5.2, n = Math.floor(T / 5.2); feedMap.offset.y = 0.46 - 0.25 * (n + step(c, 0.35, 0.62)); }

    // Files on their way.
    files.forEach((f, i) => { const t = calm ? 0.14 + i * 0.22 : (T * 0.13 + i / 4) % 1, v = seen[3] * step(t, 0.02, 0.14) * (1 - step(t, 0.86, 0.98)); f.visible = v > 0.01; if (!f.visible) return; f.material.opacity = v; curve(t, f.position); f.position.y += Math.sin(i * 2.2) * 0.16; f.position.z += 0.12 * (i % 2); f.rotation.set(-0.05, 0.42 - t * 0.7, Math.sin(T * 0.8 + i * 2) * 0.09); f.scale.setScalar(0.55 + 0.6 * Math.sin(t * Math.PI)); });

    for (let i = 0; i < N; i++) { const t = ((i + T * (seen[3] > 0.5 ? 5 : 2.4)) / N) % 1; curve(t, at.position); at.rotation.set(0, 0, 0); at.scale.setScalar((0.35 + 0.75 * Math.sin(t * Math.PI)) * (1 - 0.45 * seen[1] - 0.6 * seen[2])); at.updateMatrix(); dots.setMatrixAt(i, at.matrix); dots.setColorAt(i, tint.lerpColors(WARM, COOL, step(t, 0.2, 0.8))); }
    dots.instanceColor.needsUpdate = true;
    dots.instanceMatrix.needsUpdate = true;
    renderer.render(scene, camera);
  }
  function loop(t) { frame = 0; const dt = Math.min(0.05, (t - last) / 1000 || 0.016); last = t; draw(dt); wake(); }
  function wake() { if (!frame && run && !calm && !document.hidden) frame = requestAnimationFrame(loop); }
  document.addEventListener("visibilitychange", wake);
  if (!calm) addEventListener("pointermove", (e) => { px = e.clientX / innerWidth - 0.5; py = e.clientY / innerHeight - 0.5; }, { passive: true });
  size(); draw(0); wake();
  return {
    /** Which part of the page is read, and on which side the scene has room. */
    part(i, s) { part = i; side = s; if (calm) draw(0); },
    run(v) { run = v; if (v) wake(); },
    /** For taking a picture of one moment. */
    at(s) { run = false; if (frame) cancelAnimationFrame(frame); frame = 0; clock = s; draw(0); },
  };
}
