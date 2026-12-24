/** Minimal fragmented MP4 writer for one live H.264 track, one frame per fragment. */

const u32 = (n: number) => [(n >>> 24) & 255, (n >>> 16) & 255, (n >>> 8) & 255, n & 255];
const u16 = (n: number) => [(n >>> 8) & 255, n & 255];
const zeros = (n: number) => new Array<number>(n).fill(0);
type Part = number[] | Uint8Array;

function box(type: string, ...parts: Part[]): Uint8Array {
  const size = 8 + parts.reduce((s, p) => s + p.length, 0);
  const out = new Uint8Array(size);
  out.set(u32(size));
  for (let i = 0; i < 4; i++) out[4 + i] = type.charCodeAt(i);
  let at = 8;
  for (const p of parts) { out.set(p, at); at += p.length; }
  return out;
}

/** NAL units of an Annex B buffer, without start codes. */
export function nals(d: Uint8Array): Uint8Array[] {
  const starts: [number, number][] = [];
  for (let i = 0; i + 2 < d.length; i++) {
    if (d[i] === 0 && d[i + 1] === 0 && d[i + 2] === 1) { starts.push([i > 0 && d[i - 1] === 0 ? i - 1 : i, i + 3]); i += 2; }
  }
  return starts.map(([, from], i) => d.subarray(from, starts[i + 1]?.[0] ?? d.length));
}

/** Frame size from a sequence parameter set, cropping included. */
export function spsSize(sps: Uint8Array): { width: number; height: number } {
  const b: number[] = [];
  for (let i = 1; i < sps.length; i++) if (!(i > 2 && sps[i] === 3 && sps[i - 1] === 0 && sps[i - 2] === 0)) b.push(sps[i]);
  let p = 24;
  const bit = () => ((b[p >> 3] ?? 0) >> (7 - (p++ & 7))) & 1;
  const ue = () => { let z = 0; while (!bit() && z < 32) z++; let v = 1; while (z--) v = v * 2 + bit(); return v - 1; };
  const se = () => { const v = ue(); return v & 1 ? (v + 1) / 2 : -v / 2; };
  ue();
  let chroma = 1;
  if ([100, 110, 122, 244, 44, 83, 86, 118, 128].includes(b[0])) {
    chroma = ue();
    if (chroma === 3) bit();
    ue(); ue(); bit();
    if (bit()) for (let i = 0; i < (chroma === 3 ? 12 : 8); i++) if (bit()) { let last = 8, next = 8; for (let j = 0; j < (i < 6 ? 16 : 64); j++) { if (next) next = (last + se() + 256) % 256; last = next || last; } }
  }
  ue();
  const poc = ue();
  if (poc === 0) ue();
  else if (poc === 1) { bit(); se(); se(); for (let n = ue(); n > 0; n--) se(); }
  ue(); bit();
  const w = (ue() + 1) * 16, mapH = ue() + 1, frame = bit();
  if (!frame) bit();
  bit();
  let [l, r, t, bot] = [0, 0, 0, 0];
  if (bit()) [l, r, t, bot] = [ue(), ue(), ue(), ue()];
  const cx = chroma === 1 || chroma === 2 ? 2 : 1, cy = (chroma === 1 ? 2 : 1) * (2 - frame);
  return { width: w - (l + r) * cx, height: mapH * 16 * (2 - frame) - (t + bot) * cy };
}

const matrix = [...u32(0x10000), ...zeros(12), ...u32(0x10000), ...zeros(12), ...u32(0x40000000)];

/** Timescale is microseconds, matching the stream's timestamps. */
export function initSegment(sps: Uint8Array, pps: Uint8Array): Uint8Array {
  const { width, height } = spsSize(sps);
  const scale = u32(1_000_000);
  const str = (s: string) => [...s].map((c) => c.charCodeAt(0));
  const avcC = box("avcC", [1, sps[1], sps[2], sps[3], 0xff, 0xe1, ...u16(sps.length)], sps, [1, ...u16(pps.length)], pps);
  const avc1 = box("avc1", [...zeros(6), 0, 1, ...zeros(16), ...u16(width), ...u16(height), ...u32(0x480000), ...u32(0x480000), ...zeros(4), 0, 1, ...zeros(32), 0, 24, 255, 255], avcC);
  const stbl = box("stbl", box("stsd", u32(0), u32(1), avc1), box("stts", zeros(8)), box("stsc", zeros(8)), box("stsz", zeros(12)), box("stco", zeros(8)));
  const minf = box("minf", box("vmhd", [0, 0, 0, 1, ...zeros(8)]), box("dinf", box("dref", u32(0), u32(1), box("url ", [0, 0, 0, 1]))), stbl);
  const mdia = box("mdia", box("mdhd", zeros(12), scale, zeros(4), [0x55, 0xc4, 0, 0]), box("hdlr", zeros(8), str("vide"), zeros(12), str("video\0")), minf);
  const trak = box("trak", box("tkhd", [0, 0, 0, 3, ...zeros(8)], u32(1), zeros(24), matrix, u32(width << 16), u32(height << 16)), mdia);
  const mvhd = box("mvhd", zeros(12), scale, zeros(4), u32(0x10000), [1, 0], zeros(10), matrix, zeros(24), u32(2));
  const moov = box("moov", mvhd, trak, box("mvex", box("trex", zeros(4), u32(1), u32(1), zeros(12))));
  const ftyp = box("ftyp", str("isom"), u32(1), str("isomavc1"));
  const out = new Uint8Array(ftyp.length + moov.length);
  out.set(ftyp);
  out.set(moov, ftyp.length);
  return out;
}

export function fragment(seq: number, time: number, duration: number, key: boolean, frame: Uint8Array): Uint8Array {
  // Parameter sets live in the init segment; delimiters are not allowed in AVC samples.
  const units = nals(frame).filter((n) => ![7, 8, 9].includes(n[0] & 0x1f));
  const size = units.reduce((s, n) => s + 4 + n.length, 0);
  const sample = new Uint8Array(size);
  let at = 0;
  for (const n of units) { sample.set(u32(n.length), at); sample.set(n, at + 4); at += 4 + n.length; }
  const moof = (offset: number) => box("moof", box("mfhd", u32(0), u32(seq)), box("traf",
    box("tfhd", [0, 2, 0, 0], u32(1)),
    box("tfdt", [1, 0, 0, 0], u32(Math.floor(time / 2 ** 32)), u32(time % 2 ** 32)),
    // data offset, duration, size and flags present
    box("trun", [0, 0, 7, 1], u32(1), u32(offset), u32(duration), u32(size), u32(key ? 0x02000000 : 0x01010000))));
  const head = moof(moof(0).length + 8);
  const out = new Uint8Array(head.length + 8 + size);
  out.set(head);
  out.set(u32(8 + size), head.length);
  out.set([0x6d, 0x64, 0x61, 0x74], head.length + 4);
  out.set(sample, head.length + 8);
  return out;
}
