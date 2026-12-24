import { expect, test } from "vitest";
import { ago, bytes, clock, left } from "./format";
import { codecOf, Lateness, Packets } from "./mirror";

test("sizes and times", () => {
  expect([0, 999, 1000, 9_950, 999_499, 999_600, 1_270_000_000].map(bytes)).toEqual(["0 B", "999 B", "1.0 KB", "9.9 KB", "999 KB", "1.0 MB", "1.3 GB"]);
  expect([0, 75.9, 3700].map(clock)).toEqual(["0:00", "1:15", "1:01:40"]);
  expect(left(0.2)).toBe("1 s left");
  expect(left(Infinity)).toBe("");
  expect(ago(0, 7_200_000)).toBe("2 hours ago");
});

test("packets survive any chunking and buffer growth", () => {
  const bodies = [0, 1, 5, 70_000, 2_500_000].map((n) => new Uint8Array(n).map((_, i) => (i * 7) & 255));
  const all = new Uint8Array(bodies.reduce((s, b) => s + 4 + b.length, 0));
  let at = 0;
  for (const b of bodies) { new DataView(all.buffer).setUint32(at, b.length); all.set(b, at + 4); at += 4 + b.length; }
  for (const step of [3, 65_536, all.length]) {
    if (step === 3 && all.length > 1e6) continue;
    const p = new Packets();
    const got: Uint8Array[] = [];
    for (let i = 0; i < all.length; i += step) got.push(...p.push(all.subarray(i, i + step)));
    expect(got.map((g) => g.length)).toEqual(bodies.map((b) => b.length));
    got.forEach((g, i) => expect(Buffer.from(g).equals(Buffer.from(bodies[i]))).toBe(true));
  }
  const p = new Packets();
  const small = new Uint8Array([0, 0, 0, 2, 9, 8, 0, 0, 0, 0]);
  expect([...small].flatMap((b) => p.push(new Uint8Array([b]))).map((x) => [...x])).toEqual([[9, 8], []]);
});

test("codec string comes from the sequence header", () => {
  expect(codecOf(new Uint8Array([0, 0, 0, 1, 0x67, 0x42, 0xc0, 0x1f, 1, 2, 3]))).toBe("avc1.42c01f");
  expect(codecOf(new Uint8Array([0, 0, 1, 0x65, 1, 2, 3, 4, 5]))).toBeNull();
});

test("lateness ignores the clock offset and shows only added delay", () => {
  const l = new Lateness();
  expect(l.of(1_000_000, 50_000)).toBe(0);
  expect(l.of(1_033_000, 50_043)).toBeCloseTo(10);
  expect(l.of(2_000_000, 51_500)).toBeCloseTo(500);
  l.reset();
  expect(l.of(2_033_000, 51_533)).toBe(0);
});
