// The dot swarm from DotShapes.java, DotSwarmView.java and DotCover.java, drawn with WebGL.

export const DOTS = 1600, GW = 112, GH = 46;
const ICON = 38, ROOM = DOTS - 140, LIT = 118, SPREAD = 230, HALO = 2.6;
const WHITE = [226, 233, 255];
const clamp = v => v < 0 ? 0 : v > 1 ? 1 : v;
const inOut = t => t * t * (3 - 2 * t);
const still = matchMedia('(prefers-reduced-motion: reduce)');

/** Same numbers on every visit, so the dust always settles in the same places. */
function dice(seed) {
  return () => {
    seed = seed + 0x6D2B79F5 | 0;
    let t = Math.imul(seed ^ seed >>> 15, 1 | seed);
    t = t + Math.imul(t ^ t >>> 7, 61 | t) ^ t;
    return ((t ^ t >>> 14) >>> 0) / 4294967296;
  };
}

// ---------------------------------------------------------------- pictures -> dots

const line = (c, w) => { c.lineWidth = w; c.stroke(); };
const round = (c, x, y, x2, y2, r) => { c.beginPath(); c.roundRect(x, y, x2 - x, y2 - y, r); };
const poly = (c, ...p) => {
  c.beginPath();
  for (let i = 0; i < p.length; i += 2) c.lineTo(p[i], p[i + 1]);
};

/** Glyphs on a 112x46 grid centred at (56, 23). */
const GLYPHS = {
  video(c) {
    round(c, 35, 5, 77, 41, 10); line(c, 3);
    poly(c, 50, 14, 50, 32, 66, 23); c.fill();
  },
  web(c) {
    c.beginPath(); c.arc(56, 23, 18.5, 0, 7); line(c, 2.6);
    c.beginPath(); c.ellipse(56, 23, 8, 18.5, 0, 0, 7); line(c, 2.2);
    poly(c, 38, 23, 74, 23); line(c, 2.2);
  },
  music(c) {
    for (const [x, y] of [[45, 34], [65, 30]]) {
      c.beginPath(); c.ellipse(x, y, 5.8, 4.4, -17 * Math.PI / 180, 0, 7); c.fill();
    }
    c.fillRect(48.2, 10, 2.8, 24);
    c.fillRect(68.2, 6, 2.8, 24);
    poly(c, 48.2, 9, 71, 5, 71, 12, 48.2, 16); c.fill();
  },
  bluetooth(c) { poly(c, 47, 13, 64, 31, 56, 40, 56, 6, 64, 15, 47, 33); line(c, 3.2); },
  gear(c) {
    c.beginPath(); c.arc(56, 23, 10.4, 0, 7); line(c, 5.4);
    for (let i = 0; i < 8; i++) {
      const x = Math.cos(i * Math.PI / 4), y = Math.sin(i * Math.PI / 4);
      poly(c, 56 + x * 14.6, 23 + y * 14.6, 56 + x * 16.8, 23 + y * 16.8); line(c, 5.6);
    }
  },
  power(c) {
    c.beginPath(); c.arc(56, 24.5, 16, -57 * Math.PI / 180, 237 * Math.PI / 180); line(c, 3.6);
    poly(c, 56, 5.5, 56, 22); line(c, 3.6);
  },
  moon(c) {
    c.beginPath(); c.arc(54, 24, 17.5, 0, 7); c.fill();
    c.globalCompositeOperation = 'destination-out';
    c.beginPath(); c.arc(62.5, 17, 14.5, 0, 7); c.fill();
    c.globalCompositeOperation = 'source-over';
    for (const [x, y, r] of [[70, 27, 3.6], [75, 13, 2.4]]) {
      const k = r * .3;
      poly(c, x, y - r, x + k, y - k, x + r, y, x + k, y + k, x, y + r, x - k, y + k, x - r, y, x - k, y - k); c.fill();
    }
  },
  bolt(c) { poly(c, 61, 3.5, 44, 25.5, 54.5, 25.5, 50.5, 42.5, 68, 20, 57.5, 20); c.fill(); },
  grid(c) {
    for (let i = 0; i < 9; i++) {
      const x = 40 + i % 3 * 11.5, y = 6.5 + (i / 3 | 0) * 11.5;
      round(c, x, y, x + 9, y + 9, 2.5); c.fill();
    }
  },
};

function paper(w, h) {
  const canvas = document.createElement('canvas');
  canvas.width = w; canvas.height = h;
  const c = canvas.getContext('2d', { willReadFrequently: true });
  c.fillStyle = c.strokeStyle = '#fff';
  c.lineCap = c.lineJoin = 'round';
  return c;
}

/** Lit cells, sorted by angle, so that neighbours fly together and the swarm swirls. */
function collect(data, w, h, colored) {
  const cells = [];
  for (let i = 0; i < w * h; i++) {
    if (data[i * 4 + 3] <= (colored ? 0 : LIT)) continue;
    const x = i % w + .5 - w / 2, y = (i / w | 0) + .5 - h / 2;
    cells.push({ x, y, angle: Math.atan2(y, x), ink: colored && [...data.slice(i * 4, i * 4 + 4)] });
  }
  cells.sort((a, b) => a.angle - b.angle);
  const take = Math.min(cells.length, ROOM);
  return Array.from({ length: take }, (_, i) => cells[Math.floor(i * cells.length / take)]);
}

/** A picture with more lit cells than dots is drawn smaller: a holey glyph looks worse. */
function raster(draw) {
  const c = paper(GW, GH);
  let scale = 1, data;
  for (let pass = 0; pass < 4; pass++) {
    c.clearRect(0, 0, GW, GH);
    c.save();
    c.translate(GW / 2, GH / 2); c.scale(scale, scale); c.translate(-GW / 2, -GH / 2);
    draw(c);
    c.restore();
    data = c.getImageData(0, 0, GW, GH).data;
    let n = 0;
    for (let i = 3; i < data.length; i += 4) if (data[i] > LIT) n++;
    if (n <= ROOM) break;
    scale *= Math.sqrt(ROOM / n) * .97;
  }
  return collect(data, GW, GH, false);
}

const text = (s, middle, size) => raster(c => {
  c.textAlign = 'center';
  c.font = `${size}px Console`;
  const width = c.measureText(s).width;
  if (width > GW - 6) c.font = `${size * (GW - 6) / width}px Console`;
  const m = c.measureText(s);
  c.fillText(s, GW / 2, middle + (m.fontBoundingBoxAscent - m.fontBoundingBoxDescent) / 2);
});

function icon(paint) {
  const c = paper(ICON, ICON);
  paint(c, ICON);
  const image = c.getImageData(0, 0, ICON, ICON), d = image.data;
  for (let i = 0; i < d.length; i += 4) {
    const dark = Math.max(d[i], d[i + 1], d[i + 2]) < 34;  // black does not glow
    d[i + 3] = d[i + 3] <= LIT || dark ? 0 : 255;
  }
  return collect(d, ICON, ICON, true);
}

// ---------------------------------------------------------------- drawing

const DOT_VERTEX = `
attribute vec4 place; attribute vec4 ink; uniform vec2 view; varying vec4 color;
void main() {
  gl_Position = vec4(place.xy / view * vec2(2., -2.) + vec2(-1., 1.), 0., 1.);
  gl_PointSize = place.z * ${HALO.toFixed(1)};
  color = ink;
}`;
const DOT_FRAGMENT = `
precision mediump float; varying vec4 color;
void main() {
  float d = length(gl_PointCoord - .5) * 32., core = 16. / ${HALO.toFixed(1)};
  float k = clamp(1. - (d - core) / (16. - core), 0., 1.);
  float a = d <= core + .6 ? 1. - clamp((d - core + .6) / 1.2, 0., 1.) * .84 : .16 * k * k;
  a *= color.a;
  gl_FragColor = vec4(color.rgb * a, a);
}`;
const GLOW_VERTEX = `attribute vec2 at; void main() { gl_Position = vec4(at, 0., 1.); }`;
const GLOW_FRAGMENT = `
precision highp float;
uniform vec2 view; uniform vec3 circle, tint; uniform vec2 ring; uniform float strength, line;
void main() {
  vec2 p = vec2(gl_FragCoord.x, view.y - gl_FragCoord.y);
  float far = distance(p, circle.xy), k = far / circle.z;
  float a = k < .55 ? mix(.302, .07, k / .55) : mix(.07, 0., clamp((k - .55) / .45, 0., 1.));
  a = a * strength + ring.y * clamp(line - abs(far - ring.x), 0., 1.);
  float grain = fract(52.98 * fract(dot(gl_FragCoord.xy, vec2(.0671, .00584)))) - .5;
  gl_FragColor = vec4(tint * a + grain / 255., a);
}`;

export class Screen {
  constructor(canvas) {
    this.canvas = canvas;
    const gl = this.gl = canvas.getContext('webgl', { alpha: true, antialias: false, premultipliedAlpha: true });
    if (!gl) throw new Error('This browser has no WebGL');
    this.dots = this.program(DOT_VERTEX, DOT_FRAGMENT);
    this.glows = this.program(GLOW_VERTEX, GLOW_FRAGMENT);
    this.place = new Float32Array(DOTS * 4);
    this.ink = new Uint8Array(DOTS * 4);
    this.placeBuffer = gl.createBuffer();
    this.inkBuffer = gl.createBuffer();
    this.corners = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, this.corners);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
  }

  program(vertex, fragment) {
    const gl = this.gl, p = gl.createProgram();
    for (const [type, source] of [[gl.VERTEX_SHADER, vertex], [gl.FRAGMENT_SHADER, fragment]]) {
      const s = gl.createShader(type);
      gl.shaderSource(s, source); gl.compileShader(s);
      if (!gl.getShaderParameter(s, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(s));
      gl.attachShader(p, s);
    }
    gl.linkProgram(p);
    return p;
  }

  resize(width, height, ratio) {
    this.canvas.width = Math.round(width * ratio);
    this.canvas.height = Math.round(height * ratio);
    this.gl.viewport(0, 0, this.canvas.width, this.canvas.height);
    this.ratio = ratio;
  }

  clear() { this.gl.clearColor(0, 0, 0, 0); this.gl.clear(this.gl.COLOR_BUFFER_BIT); }

  set(i, x, y, size, r, g, b, a) {
    const k = this.ratio, p = this.place, c = this.ink, j = i * 4;
    p[j] = x * k; p[j + 1] = y * k; p[j + 2] = size * k;
    c[j] = r; c[j + 1] = g; c[j + 2] = b; c[j + 3] = a;
  }

  drawDots() {
    const gl = this.gl;
    gl.useProgram(this.dots);
    gl.uniform2f(gl.getUniformLocation(this.dots, 'view'), this.canvas.width, this.canvas.height);
    for (const [name, buffer, data, type] of [['place', this.placeBuffer, this.place, gl.FLOAT], ['ink', this.inkBuffer, this.ink, gl.UNSIGNED_BYTE]]) {
      const at = gl.getAttribLocation(this.dots, name);
      gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
      gl.bufferData(gl.ARRAY_BUFFER, data, gl.DYNAMIC_DRAW);
      gl.enableVertexAttribArray(at);
      gl.vertexAttribPointer(at, 4, type, type === gl.UNSIGNED_BYTE, 0, 0);
    }
    gl.drawArrays(gl.POINTS, 0, DOTS);
  }

  drawGlow(x, y, radius, [r, g, b], strength, ringRadius = 0, ringAlpha = 0, ringWidth = 1) {
    const gl = this.gl, p = this.glows, k = this.ratio, at = gl.getAttribLocation(p, 'at');
    const u = name => gl.getUniformLocation(p, name);
    gl.useProgram(p);
    gl.uniform2f(u('view'), this.canvas.width, this.canvas.height);
    gl.uniform3f(u('circle'), x * k, y * k, radius * k);
    gl.uniform3f(u('tint'), r / 255, g / 255, b / 255);
    gl.uniform1f(u('strength'), strength);
    gl.uniform2f(u('ring'), ringRadius * k, ringAlpha);
    gl.uniform1f(u('line'), ringWidth * k);
    gl.bindBuffer(gl.ARRAY_BUFFER, this.corners);
    gl.enableVertexAttribArray(at);
    gl.vertexAttribPointer(at, 2, gl.FLOAT, false, 0, 0);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
  }
}

// ---------------------------------------------------------------- the swarm

/** 1: lighter, 2: deeper. Keeps a one-colour glyph from looking flat. */
const shade = (c, tone) => tone === 1 ? c.map(v => v + (255 - v) * .55) : tone === 2 ? c.map(v => v * .62) : c;

const dot = () => ({ x: 0, y: 0, size: 0, ink: [...WHITE, 72], from: null, to: null, lit: false });

export class Swarm {
  constructor(screen) {
    this.screen = screen;
    this.dots = Array.from({ length: DOTS }, dot);
    this.focus = [.7, .5];
    this.color = this.colorFrom = WHITE;
    this.wave = null;
    this.started = -1e9;
    this.shown = null;
    this.ripple = new Float32Array(GW / 2);
  }

  /** Middle of the picture, as parts of the stage's width and height. */
  put(x, y) { this.focus = [x, y]; this.frame(); }

  resize(width, height) {
    this.width = width; this.height = height;
    this.frame();
    if (this.shown) this.show(this.shown, false);
  }

  frame() {
    const [fx, fy] = this.focus, { width: w, height: h } = this;
    this.cx = w * fx; this.cy = h * fy;
    this.cell = Math.max(1, Math.min(Math.min(this.cx, w - this.cx) * 2 / GW, Math.min(this.cy, h - this.cy) * 2 / (GH + 6)));
    const random = dice(7), span = this.cell * GW * .5;
    for (const d of this.dots) {
      const a = random() * Math.PI * 2, far = span * (.84 + random() * .66);
      d.home = [this.cx + Math.cos(a) * far, this.cy + Math.sin(a) * far * .62];
      d.wait = random() * SPREAD;
      d.bend = (random() - .5) * .42;
      const s = random();
      d.tone = s < .16 ? 1 : s < .3 ? 2 : 0;
      if (!d.to) { [d.x, d.y] = d.home; d.size = this.small; }
    }
  }

  get small() { return Math.max(1.4, this.cell * .3); }

  /** Dust across the whole stage, before the greeting. */
  scatter() {
    const random = dice(11);
    for (const d of this.dots) {
      d.x = (random() * 1.5 - .25) * this.width;
      d.y = (random() * 1.5 - .25) * this.height;
      d.size = this.small; d.ink = [...WHITE, 72]; d.lit = false; d.to = null;
    }
    this.shown = null;
    this.glowing = 0;
  }

  /** what: { glyph } | { icon, color } | { text, color } | { clock } */
  show(what, animate = true) {
    this.shown = what;
    const cells = what.glyph ? raster(GLYPHS[what.glyph]) : what.icon ? icon(what.icon)
      : what.text ? text(what.text, GH * .6, GH * .7) : text(what.clock, GH * .5, GH * .64);
    const color = what.color ?? WHITE;
    let low = Infinity, high = -Infinity;
    this.dots.forEach((d, i) => {
      d.from = { x: d.x, y: d.y, size: d.size, ink: d.ink };
      const c = cells[i];
      d.lit = !!c;
      if (!c) {
        d.to = { x: d.home[0], y: d.home[1], size: this.small, ink: [...color, 72] };
        return;
      }
      d.to = { x: this.cx + c.x * this.cell, y: this.cy + c.y * this.cell, size: this.cell * .74, ink: c.ink || [...shade(color, d.tone), 255] };
      const p = (d.to.x - this.cx) * .94 + (d.to.y - this.cy) * .34;
      low = Math.min(low, p); high = Math.max(high, p);
    });
    this.sweep = [low - this.cell * 7, high + this.cell * 7];
    this.colorFrom = this.glowing ? this.color : color;
    this.color = color;
    this.glowing = 1;
    this.gone = false;
    this.fly(700, animate && !still.matches, animate && !!(what.glyph || what.icon));
  }

  /** The app is starting: the dots collapse into the middle. */
  burst() {
    for (const d of this.dots) {
      d.from = { x: d.x, y: d.y, size: d.size, ink: d.ink };
      d.to = { x: this.cx, y: this.cy, size: 0, ink: d.ink };
    }
    this.gone = true;
    this.fly(260, !still.matches, false);
  }

  fly(ms, animate, ring) {
    this.ms = ms;
    this.ring = ring;
    this.wave = null;
    this.started = animate ? performance.now() : -1e9;
    this.waveAt = performance.now() + (animate ? ms + SPREAD : 0) + 1900;
  }

  draw(now, beat) {
    const { screen, cell, cx, cy } = this, age = now - this.started, done = age >= this.ms + SPREAD;
    const wave = this.waveNow(now, done), dance = beat && beat.fill(this.ripple, 11);
    const reach = cell * GW * .62, fade = clamp(age / 420);
    if (this.glowing) {
      const glow = this.gone ? 1 - clamp(age / 260) : 1, k = age / 560;
      const tint = this.color.map((v, i) => this.colorFrom[i] + (v - this.colorFrom[i]) * fade);
      const ring = this.ring && k < 1;
      screen.drawGlow(cx, cy, reach, tint, glow, ring ? cell * (10 + inOut(k) * 46) : 0, ring ? .4 * (1 - k) : 0, Math.max(1, cell * .16));
    }
    this.dots.forEach((d, i) => {
      if (d.to) this.move(d, done ? 1 : clamp((age - d.wait) / this.ms));
      let { x, y, size, ink } = d, light = 0;
      if (d.lit && wave !== null) {
        const k = 1 - Math.abs((x - cx) * .94 + (y - cy) * .34 - wave) / (cell * 6);
        if (k > 0) { const s = inOut(k); y -= s * cell * .55; size *= 1 + s * .22; light = s * .62; }
      }
      if (d.lit && dance) {
        const hit = this.ripple[Math.min(this.ripple.length - 1, Math.hypot(x - cx, y - cy) / cell | 0)];
        y -= hit * cell * 1.5; size *= 1 + hit * .35; light = Math.max(light, hit * .4);
      }
      screen.set(i, x, y, size, ink[0] + (255 - ink[0]) * light, ink[1] + (255 - ink[1]) * light, ink[2] + (255 - ink[2]) * light, ink[3]);
    });
    screen.drawDots();
  }

  /** An arc instead of a straight line, with a slight overshoot at the end. */
  move(d, t) {
    const a = d.from, b = d.to, u = t - 1, e = 1 + 2.3 * u * u * u + 1.3 * u * u, s = 4 * t * (1 - t) * d.bend;
    const dx = b.x - a.x, dy = b.y - a.y;
    d.x = a.x + dx * e - dy * s;
    d.y = a.y + dy * e + dx * s;
    d.size = a.size + (b.size - a.size) * t;
    d.ink = t >= 1 ? b.ink : t <= 0 ? a.ink : a.ink.map((v, i) => v + (b.ink[i] - v) * t);
  }

  /** Every few seconds a wave of light runs across a finished picture. */
  waveNow(now, done) {
    if (!done || this.gone || !this.shown || still.matches || now < this.waveAt) return null;
    const t = (now - this.waveAt) / 1500;
    if (t >= 1) { this.waveAt = now + 4600; return null; }
    return this.sweep[0] + (this.sweep[1] - this.sweep[0]) * t;
  }
}

// ---------------------------------------------------------------- the dancing cover

const SIDE = 40;

/** An album cover of 40x40 dots. Every bass hit starts in the middle and runs to the edges. */
export class Cover {
  constructor(screen, picture) {
    this.screen = screen;
    this.ripple = new Float32Array(28);
    const c = paper(SIDE, SIDE);
    c.imageSmoothingQuality = 'high';
    c.drawImage(picture, 0, 0, SIDE, SIDE);
    const d = c.getImageData(0, 0, SIDE, SIDE).data;
    this.dots = Array.from({ length: DOTS }, (_, i) => {
      const col = i % SIDE, row = i / SIDE | 0, dx = col - (SIDE - 1) / 2, dy = row - (SIDE - 1) / 2, far = Math.hypot(dx, dy);
      const push = Math.min(1, far / 4) / far;  // the middle stays closed
      const ink = [d[i * 4], d[i * 4 + 1], d[i * 4 + 2]];
      const lit = ink.map((v, k) => Math.min(255, v * 1.75 + (k === 1 ? 16 : 24)));  // brighter, in its own colour
      return { col, row, ring: far | 0, x: dx * push, y: dy * push, ink, lit };
    });
  }

  draw(left, top, size, beat, visible) {
    beat.fill(this.ripple, 13);
    const cell = size / SIDE;
    this.dots.forEach((d, i) => {
      const hit = still.matches ? 0 : this.ripple[d.ring];
      const [r, g, b] = d.ink.map((v, k) => v + (d.lit[k] - v) * hit);
      this.screen.set(i, left + (d.col + .5 + d.x * hit * 1.1) * cell, top + (d.row + .5 + d.y * hit * 1.1) * cell,
        cell * (.78 + hit * .45), r, g, b, 255 * visible);
    });
    this.screen.drawDots();
  }
}
