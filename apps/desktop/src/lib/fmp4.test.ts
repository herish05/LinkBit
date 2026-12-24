import { expect, test } from "vitest";
import * as fmp4 from "./fmp4";

const hex = (s: string) => Uint8Array.from(s.match(/../g)!, (h) => parseInt(h, 16));

test("splits Annex B with 3- and 4-byte start codes", () => {
  const n = fmp4.nals(hex("000000016742" + "00000168ce" + "000000016588"));
  expect(n.map((x) => [...x])).toEqual([[0x67, 0x42], [0x68, 0xce], [0x65, 0x88]]);
  expect(fmp4.nals(hex("0102030405"))).toEqual([]);
});

test("reads the cropped size from real parameter sets", () => {
  // Written by x264 for 1920x1080 (cropped from 1088).
  expect(fmp4.spsSize(hex("67640028acd940780227e5c044000003000400000300f03c60c658"))).toEqual({ width: 1920, height: 1080 });
});

test("init segment is a well-formed ftyp + moov", () => {
  const d = fmp4.initSegment(hex("67640028acd940780227e5c044000003000400000300f03c60c658"), hex("68ebe3cb22c0"));
  const v = new DataView(d.buffer, d.byteOffset, d.length);
  const names: string[] = [];
  let at = 0;
  while (at < d.length) { names.push(String.fromCharCode(...d.subarray(at + 4, at + 8))); at += v.getUint32(at); }
  expect(names).toEqual(["ftyp", "moov"]);
  expect(at).toBe(d.length);
});
