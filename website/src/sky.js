// The moving colour behind everything: three colours folded like silk, drawn very small and stretched.
const FRAG = `precision highp float; uniform vec2 s; uniform float t; uniform vec3 a, b, c;
float n(vec2 p){ vec2 i = floor(p), f = fract(p); f = f*f*(3.-2.*f); vec4 h = fract(sin(vec4(dot(i, vec2(127.1,311.7)), dot(i+vec2(1,0), vec2(127.1,311.7)), dot(i+vec2(0,1), vec2(127.1,311.7)), dot(i+1., vec2(127.1,311.7))))*43758.5453); return mix(mix(h.x,h.y,f.x), mix(h.z,h.w,f.x), f.y); }
void main(){ vec2 p = gl_FragCoord.xy / s.y * 1.15; vec2 q = vec2(n(p*1.3 + t*.07), n(p*1.3 + 5.2 - t*.06)); vec2 r = vec2(n(p*1.1 + 2.6*q + t*.05), n(p*1.1 + 2.6*q + 8.3 - t*.04)); float f = n(p + 2.8*r);
  float fold = pow(.5 + .5*sin(f*9. + r.x*4. + p.x*1.5), 3.); vec3 k = mix(a, b, smoothstep(.25,.75,f)); k = mix(k, c, smoothstep(.35,.95,r.y)*.8); k += (c - k) * fold * .28; gl_FragColor = vec4(k, 1.); }`;
export function sky(el) {
  const g = el.getContext("webgl", { antialias: false }); if (!g) throw new Error("no webgl");
  const pr = g.createProgram(); [[g.VERTEX_SHADER, "attribute vec2 p; void main(){ gl_Position = vec4(p, 0., 1.); }"], [g.FRAGMENT_SHADER, FRAG]].forEach(([k, src]) => { const x = g.createShader(k); g.shaderSource(x, src); g.compileShader(x); g.attachShader(pr, x); });
  g.linkProgram(pr); g.useProgram(pr); g.bindBuffer(g.ARRAY_BUFFER, g.createBuffer()); g.bufferData(g.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), g.STATIC_DRAW); g.enableVertexAttribArray(0); g.bindAttribLocation(pr, 0, "p"); g.linkProgram(pr); g.useProgram(pr); g.vertexAttribPointer(0, 2, g.FLOAT, false, 0, 0);
  const u = (n) => g.getUniformLocation(pr, n), us = u("s"), ut = u("t"), ua = u("a"), ub = u("b"), uc = u("c");
  const size = () => { el.width = Math.max(2, el.clientWidth >> 2); el.height = Math.max(2, el.clientHeight >> 2); g.viewport(0, 0, el.width, el.height); }; size(); new ResizeObserver(size).observe(el);
  /** `k` holds three colours, nine numbers from 0 to 1. */
  return (t, k) => { g.uniform2f(us, el.width, el.height); g.uniform1f(ut, t); g.uniform3f(ua, k[0], k[1], k[2]); g.uniform3f(ub, k[3], k[4], k[5]); g.uniform3f(uc, k[6], k[7], k[8]); g.drawArrays(g.TRIANGLES, 0, 3); };
}
