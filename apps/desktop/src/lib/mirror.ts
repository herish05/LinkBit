/**
 * Decodes the phone's screen. The engine serves an endless HTTP body of
 * `u32 length, packet`; the first packet is JSON, later ones are
 * `u8 track, u8 flags, u64 microseconds, payload` (see ScreenService.kt).
 */

import { fragment, initSegment, nals } from "./fmp4";

/** Splits an incoming byte stream into length-prefixed packets. */
export class Packets {
  private buf = new Uint8Array(1 << 20);
  private from = 0;
  private to = 0;

  push(chunk: Uint8Array): Uint8Array[] {
    if (this.to + chunk.length > this.buf.length) {
      const n = this.to - this.from;
      const next = n + chunk.length > this.buf.length ? new Uint8Array((n + chunk.length) * 2) : this.buf;
      next.set(this.buf.subarray(this.from, this.to));
      [this.buf, this.from, this.to] = [next, 0, n];
    }
    this.buf.set(chunk, this.to);
    this.to += chunk.length;
    const out: Uint8Array[] = [];
    while (this.to - this.from >= 4) {
      const len = new DataView(this.buf.buffer, this.from).getUint32(0);
      if (this.to - this.from < 4 + len) break;
      out.push(this.buf.slice(this.from + 4, this.from + 4 + len));
      this.from += 4 + len;
    }
    return out;
  }
}

/** "avc1.PPCCLL" from the sequence header in an Annex B keyframe. */
export function codecOf(d: Uint8Array): string | null {
  for (let i = 0; i + 7 < d.length; i++) {
    if (d[i] === 0 && d[i + 1] === 0 && d[i + 2] === 1 && (d[i + 3] & 0x1f) === 7) {
      return "avc1." + [d[i + 4], d[i + 5], d[i + 6]].map((b) => b.toString(16).padStart(2, "0")).join("");
    }
  }
  return null;
}

export interface MirrorStats { fps: number; kbps: number; width: number; height: number; dropped: number; /** Milliseconds behind the fastest delivery seen so far. */ late: number; /** Nearly all of the picture has been pure black for a few seconds. */ black: boolean }

/** How far each frame arrives behind the best case, from the phone's own timestamps. */
export class Lateness {
  private best = Infinity;
  /** `us` is the phone's clock and `now` ours in ms; only the difference between frames matters. */
  of(us: number, now: number): number {
    const d = now - us / 1000;
    this.best = Math.min(this.best, d);
    return d - this.best;
  }
  /** Accept the present delay as normal, when skipping did not help. */
  reset() { this.best = Infinity; }
}
const TOO_LATE = 300;

const PROBE = "avc1.42c01f";
const mseType = (codec: string) => `video/mp4; codecs="${codec}"`;
const hasMse = () => typeof MediaSource !== "undefined" && MediaSource.isTypeSupported(mseType(PROBE));
const hasWebCodecs = async () => {
  // Some WebKitGTK builds have VideoDecoder but refuse H.264, so existence proves nothing.
  try { return (await VideoDecoder.isConfigSupported({ codec: PROBE, optimizeForLatency: true })).supported === true; } catch { return false; }
};
export const canDecode = async () => hasMse() || hasWebCodecs();

interface Sink { frame(data: Uint8Array, key: boolean, us: number): void; close(): void }

/** Plays live H.264 through Media Source Extensions and copies pictures to the canvas. */
class MseSink implements Sink {
  private video = document.createElement("video");
  private source = new MediaSource();
  private buffer: SourceBuffer | null = null;
  private queue: Uint8Array[] = [];
  private seq = 0;
  private base = -1;
  private held: { data: Uint8Array; key: boolean; us: number } | null = null;
  private url = URL.createObjectURL(this.source);
  private raf = 0;

  constructor(codec: string, init: Uint8Array, private paint: (v: HTMLVideoElement) => void, private fail: () => void) {
    this.queue.push(init);
    this.video.muted = true;
    this.video.playsInline = true;
    this.source.addEventListener("sourceopen", () => {
      try {
        this.buffer = this.source.addSourceBuffer(mseType(codec));
        this.buffer.addEventListener("updateend", () => this.pump());
        this.pump();
      } catch { this.fail(); }
    }, { once: true });
    this.video.addEventListener("error", () => this.fail());
    this.video.src = this.url;
    // Compare decoded pictures, so repaints of the same one are not counted.
    // requestVideoFrameCallback would be simpler, but WebKitGTK never calls it
    // for a video that is not in the page.
    let seen = 0;
    const tick = () => {
      this.raf = requestAnimationFrame(tick);
      const n = this.video.getVideoPlaybackQuality().totalVideoFrames;
      if (n !== seen && this.video.videoWidth) { seen = n; this.paint(this.video); }
    };
    tick();
  }

  frame(data: Uint8Array, key: boolean, us: number) {
    // A sample's duration is only known when the next one arrives.
    const h = this.held;
    this.held = { data, key, us };
    if (!h) { this.base = us; return; }
    this.queue.push(fragment(++this.seq, h.us - this.base, Math.max(1, us - h.us), h.key, h.data));
    this.pump();
  }

  private pump() {
    const b = this.buffer;
    if (!b || b.updating || this.source.readyState !== "open") return;
    const r = this.video.buffered;
    if (r.length) {
      const end = r.end(r.length - 1), lag = end - this.video.currentTime;
      if (this.video.paused) void this.video.play().catch(() => {});
      // Stay close to live: speed up a little when behind, jump when far behind.
      if (lag > 0.6 || this.video.currentTime < r.start(r.length - 1)) this.video.currentTime = Math.max(r.start(r.length - 1), end - 0.03);
      else this.video.playbackRate = lag > 0.12 ? 1.15 : 1;
      if (this.video.currentTime - r.start(0) > 20) { b.remove(0, this.video.currentTime - 10); return; }
    }
    if (!this.queue.length) return;
    const all = new Uint8Array(this.queue.reduce((s, q) => s + q.length, 0));
    let at = 0;
    for (const q of this.queue) { all.set(q, at); at += q.length; }
    this.queue = [];
    try { b.appendBuffer(all); } catch { this.fail(); }
  }

  close() {
    cancelAnimationFrame(this.raf);
    this.video.removeAttribute("src");
    this.video.load();
    URL.revokeObjectURL(this.url);
  }
}

export class Mirror {
  muted = false;
  private stop = new AbortController();
  private decoder: VideoDecoder | null = null;
  private mse: Sink | null = null;
  private useCodecs = false;
  private header = "";
  private codec = "";
  private audio: AudioContext | null = null;
  private playAt = 0;
  private count = { frames: 0, bytes: 0, dropped: 0 };
  private timer = 0;
  private waitKey = true;
  private painted = 0;
  private errors = 0;
  private since = 0;
  private lateness = new Lateness();
  private late = 0;
  private skippedAt = -Infinity;
  private next: VideoFrame | null = null;
  private raf = 0;
  private probe = Object.assign(document.createElement("canvas"), { width: 32, height: 32 });
  private blackFor = 0;

  constructor(
    private canvas: HTMLCanvasElement,
    private onStats: (s: MirrorStats) => void,
    private onEnd: (error?: string) => void,
    private requestKey: () => void = () => {},
  ) {}

  async run(url: string) {
    this.timer = window.setInterval(() => {
      this.onStats({ fps: this.count.frames, kbps: (this.count.bytes * 8) / 1000, width: this.canvas.width, height: this.canvas.height, dropped: this.count.dropped, late: this.late, black: this.isBlack() });
      this.count = { frames: 0, bytes: 0, dropped: 0 };
      // Never leave the user in front of an empty screen without a reason.
      if (!this.painted && this.since && performance.now() - this.since > 12_000) this.finish("This computer receives the picture but cannot decode it. See docs/TROUBLESHOOTING.md");
    }, 1000);
    this.useCodecs = await hasWebCodecs();
    try {
      const r = await fetch(url, { signal: this.stop.signal });
      if (!r.ok || !r.body) throw new Error("The stream is not available.");
      const reader = r.body.getReader();
      const packets = new Packets();
      let first = true;
      for (;;) {
        const { done, value } = await reader.read();
        if (done) break;
        this.count.bytes += value.length;
        for (const p of packets.push(value)) {
          if (first) { first = false; continue; }
          if (p[0] === 0) this.video(p);
          else if (p[0] === 1 && !this.muted) this.sound(p);
        }
      }
      this.finish();
    } catch (e) {
      if (!this.stop.signal.aborted) this.finish(e instanceof Error ? e.message : String(e));
    }
  }

  private video(p: Uint8Array) {
    const key = (p[1] & 1) === 1;
    const data = p.subarray(10);
    const us = Number(new DataView(p.buffer, p.byteOffset).getBigUint64(2));
    this.since ||= performance.now();
    const now = performance.now();
    this.late = this.lateness.of(us, now);
    if (!this.useCodecs) return this.videoMse(data, key, us);
    if (key) {
      const codec = codecOf(data);
      // The codec string can stay the same when the size changes, so compare the whole header.
      const header = nals(data).filter((n) => (n[0] & 0x1f) === 7 || (n[0] & 0x1f) === 8).join("|") || this.header;
      if (codec && (header !== this.header || codec !== this.codec || this.decoder?.state !== "configured")) this.configure(codec);
      this.header = header;
      this.waitKey = false;
    }
    if (!this.decoder) return;
    if (this.waitKey) { this.count.dropped++; return; }
    // Late frames are worthless in a live view: skip to the next keyframe instead of lagging.
    const behind = this.late > TOO_LATE || this.decoder.decodeQueueSize > 8;
    if (behind && now - this.skippedAt > 2000) {
      if (!key) {
        this.skippedAt = now;
        this.waitKey = true;
        this.count.dropped++;
        this.requestKey();
        return;
      }
    } else if (behind && key) this.lateness.reset(); // Skipping did not help: the link itself is slower now.
    this.decoder.decode(new EncodedVideoChunk({ type: key ? "key" : "delta", timestamp: us, data }));
  }

  private videoMse(data: Uint8Array, key: boolean, us: number) {
    if (key) {
      const units = nals(data);
      const sps = units.find((n) => (n[0] & 0x1f) === 7), pps = units.find((n) => (n[0] & 0x1f) === 8);
      const header = sps && pps ? `${sps}|${pps}` : this.header;
      // A new header means a new size, for example after rotation.
      if (sps && pps && (header !== this.header || !this.mse)) {
        this.mse?.close();
        this.header = header;
        this.mse = new MseSink(codecOf(data)!, initSegment(sps, pps), (v) => this.paint(v, v.videoWidth, v.videoHeight), () => { this.mse?.close(); this.mse = null; });
      }
    }
    this.mse?.frame(data, key, us);
  }

  /** Android sends protected video as pure black, which looks like a fault unless explained. */
  private isBlack(): boolean {
    if (!this.painted || !this.canvas.width) return false;
    const c = this.probe.getContext("2d", { alpha: false, willReadFrequently: true })!;
    c.drawImage(this.canvas, 0, 0, 32, 32);
    const d = c.getImageData(0, 0, 32, 32).data;
    let dark = 0;
    for (let i = 0; i < d.length; i += 4) if (d[i] + d[i + 1] + d[i + 2] < 6) dark++;
    this.blackFor = dark > 32 * 32 * 0.8 ? this.blackFor + 1 : 0;
    return this.blackFor >= 4;
  }

  private paint(img: CanvasImageSource, w: number, h: number) {
    if (this.canvas.width !== w || this.canvas.height !== h) { this.canvas.width = w; this.canvas.height = h; }
    this.canvas.getContext("2d", { alpha: false })!.drawImage(img, 0, 0);
    this.count.frames++;
    this.painted++;
    this.errors = 0;
  }

  private configure(codec: string) {
    if (this.decoder && this.decoder.state !== "closed") this.decoder.close();
    this.decoder = new VideoDecoder({
      output: (f) => {
        // Several pictures can be ready between two repaints; draw only the newest.
        this.painted++;
        this.errors = 0;
        this.next?.close();
        this.next = f;
        this.raf ||= requestAnimationFrame(() => {
          this.raf = 0;
          const n = this.next;
          this.next = null;
          if (n) { this.paint(n, n.displayWidth, n.displayHeight); n.close(); }
        });
      },
      error: (e) => {
        this.codec = "";
        this.waitKey = true;
        // Otherwise the picture stays frozen until the phone's next regular keyframe.
        setTimeout(() => { if (!this.stop.signal.aborted) this.requestKey(); }, 100);
        console.warn("decoder restarted", e);
        // Failing again without a single picture in between: use the other decoder.
        if (++this.errors >= 2 && hasMse()) { this.useCodecs = false; this.header = ""; }
      },
    });
    // No description: the stream is Annex B and carries its own headers.
    this.decoder.configure({ codec, optimizeForLatency: true });
    this.codec = codec;
  }

  private sound(p: Uint8Array) {
    const a = (this.audio ??= new AudioContext({ sampleRate: 48000, latencyHint: "interactive" }));
    const n = (p.length - 10) >> 2;
    if (!n) return;
    const pcm = new Int16Array(p.slice(10, 10 + n * 4).buffer);
    const b = a.createBuffer(2, n, 48000);
    for (let ch = 0; ch < 2; ch++) {
      const out = b.getChannelData(ch);
      for (let i = 0; i < n; i++) out[i] = pcm[i * 2 + ch] / 32768;
    }
    // Restart the small jitter buffer after a gap, and drop audio that has piled up.
    if (this.playAt < a.currentTime) this.playAt = a.currentTime + 0.06;
    if (this.playAt > a.currentTime + 0.3) return;
    const s = a.createBufferSource();
    s.buffer = b;
    s.connect(a.destination);
    s.start(this.playAt);
    this.playAt += b.duration;
  }

  private finish(error?: string) {
    this.close();
    this.onEnd(error);
  }

  close() {
    clearInterval(this.timer);
    cancelAnimationFrame(this.raf);
    this.next?.close();
    this.next = null;
    this.stop.abort();
    if (this.decoder && this.decoder.state !== "closed") this.decoder.close();
    this.decoder = null;
    this.mse?.close();
    this.mse = null;
    void this.audio?.close();
    this.audio = null;
  }
}
