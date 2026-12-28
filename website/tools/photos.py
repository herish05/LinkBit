"""Renders the landscape pictures shown on the devices. Run: python3 tools/photos.py"""
import numpy as np, os
from PIL import Image
OUT = os.path.join(os.path.dirname(__file__), "../src/img/")
hexc = lambda s: (np.array([int(s[i:i+2], 16) for i in (1, 3, 5)]) / 255.0) ** 2.2
def up(a, w, h): return np.asarray(Image.fromarray(a.astype(np.float32)).resize((w, h), Image.BICUBIC))
def fbm2(rng, w, h, fx, fy, o=6):
    r = np.zeros((h, w)); a = 1; t = 0
    for i in range(o):
        n = rng.random((max(2, int(fy * 2**i) + 2), max(2, int(fx * 2**i) + 2))); r += a * up(n, w, h); t += a; a *= .52
    return r / t
def fbm1(rng, w, f, o=9, g=.5):
    x = np.linspace(0, 1, w); r = np.zeros(w); a = 1; t = 0
    for i in range(o):
        n = rng.random(int(f * 2**i) + 3); p = x * (len(n) - 1); k = np.floor(p).astype(int).clip(0, len(n) - 2); u = p - k; u = u * u * (3 - 2 * u) if i < 3 else u
        r += a * (n[k] * (1 - u) + n[k + 1] * u); t += a; a *= g
    return r / t
def picture(name, w, h, seed, sky, far, near, sun, sunpos, horizon=.63, layers=6, trees=True):
    rng = np.random.default_rng(seed); W, H = w, h; Y, X = np.mgrid[0:H, 0:W]; y = Y / H; x = X / W; hz = int(H * horizon); asp = W / H
    t = (y / horizon).clip(0, 1)[..., None]; s = [hexc(c) for c in sky]; img = np.zeros((H, W, 3)); n = len(s) - 1
    for i in range(n): m = (t >= i / n) & (t <= (i + 1) / n); u = (t * n - i).clip(0, 1); img = np.where(m, s[i] * (1 - u) + s[i + 1] * u, img)
    d = np.hypot((x - sunpos[0]) * asp, y - sunpos[1]); S = hexc(sun)
    c = fbm2(rng, W, H, 2.2, 13, 7); c = ((c - .5) * 5).clip(0, 1) * np.sin(np.pi * t[..., 0] ** .8).clip(0, 1)
    lit = (S * 1.25 * np.exp(-d * 2.4)[..., None] + s[0] * .55 + s[-1] * .25)
    img = img * (1 - .72 * c[..., None]) + lit * .85 * c[..., None]
    glow = np.exp(-d * 5)[..., None] * .75 + np.exp(-d * 15)[..., None] * 1.1; img += S * glow; img = np.where((d < .026)[..., None], S * 3 + .8, img)
    F, N = hexc(far), hexc(near); tex = fbm2(rng, W, H, 14, 26, 6)
    for i in range(layers):
        k = i / (layers - 1); r = fbm1(rng, W, 2.3 + i * 1.1, 9, .47); r = (r - r.min()) / (r.max() - r.min())
        top = horizon - (.235 - .185 * k) * (.28 + .92 * r ** 1.25)
        if trees and i == layers - 1:
            for _ in range(int(150 * asp)):
                cx = rng.random(); th = .012 + .026 * rng.random(); hw = th * .19 / asp; q = np.abs(np.linspace(0, 1, W) - cx) / hw
                top = np.minimum(top, np.where(q < 1, horizon - .03 - th * (1 - q) * (1 + .16 * np.sin(q * 34)), 9))
        mask = (y > top) & (y < horizon + .002); depth = ((y - top) / .2).clip(0, 1)
        col = F * (1 - k) + N * k; shade = (.72 + .62 * tex)[..., None]; rim = np.exp(-(y - top).clip(0) * 95)[..., None] * np.exp(-np.abs(x - sunpos[0]) * 2.6)[..., None]
        mist = (depth * (1 - k) * .75)[..., None] * (S * .5 + F * .6)
        img = np.where(mask[..., None], col * shade + mist + S * rim * .34 * (1 - k * .5), img)
    # Water: the upper part mirrored, broken by ripples that grow towards the viewer.
    wy = np.arange(hz, H); p = (wy - hz) / (H - hz); rip = fbm2(rng, W, H - hz, 9, 120, 4) - .5; rip2 = fbm2(rng, W, H - hz, 34, 210, 3) - .5
    sy = (hz - 2 - p[:, None] * hz * .8 + (rip * 210 + rip2 * 120) * (.06 + p[:, None]) * H / 1900).clip(0, hz - 2).astype(int)
    sx = (X[hz:] + (rip * 60 + rip2 * 26) * p[:, None] * W / 900).clip(0, W - 1).astype(int)
    ref = img[sy, sx]; deep = hexc(near) * .7; f = (.86 - .5 * p)[:, None, None]; img[hz:] = ref * f + deep * (1 - f)
    path = np.exp(-((x[hz:] - sunpos[0]) * asp / (.035 + .1 * p[:, None])) ** 2) * ((rip2 + rip * .6) * 9 - .25).clip(0, 1); img[hz:] += S * path[..., None] * 1.1
    img[hz-1:hz+2] = img[hz-1:hz+2] * .6 + S * .16
    img *= (1 - .3 * ((x - .5) ** 2 + (y - .5) ** 2) * 1.6)[..., None]; img = img * 1.08; img = img * (1 + img * .12) / (1 + img * .55)
    out = (img.clip(0, 1) ** (1 / 2.2)); out = (out + rng.normal(0, .009, (H, W, 1))).clip(0, 1); Image.fromarray((out * 255).astype(np.uint8)).save(OUT + name + ".webp", quality=80, method=6)
# Greys only, and one orange sun: the pictures follow the colours of the page.
picture("lake", 900, 1950, 11, ["#37383d", "#86868b", "#d3cfcc", "#f5e6da"], "#98969a", "#131315", "#ff7a35", (.62, .47))
picture("fjord", 900, 620, 5, ["#45464b", "#acacb0", "#efefee"], "#a2a2a6", "#151517", "#ffffff", (.3, .4))
picture("dusk", 900, 620, 23, ["#1d1d21", "#5b595d", "#cdb3a4"], "#7d7a7e", "#0f0f11", "#ff7030", (.7, .5))
picture("morning", 900, 620, 42, ["#85878c", "#cbccce", "#f5f5f4"], "#aeafb2", "#1c1c1f", "#ffffff", (.45, .33))
