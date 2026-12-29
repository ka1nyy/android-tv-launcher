// "First Light" by Dune Radio: a song and a band that exist only here, computed in the browser.

const RATE = 44100, BPM = 112, BEAT = 60 / BPM, BARS = 18;
export const LENGTH = BARS * 4 * BEAT;

const LINES = [
  'The night lets go of the road',
  'One thin line of gold',
  'Every dune is a slow wave',
  'Every window a small sun',
  'Turn the dial, find the morning',
  'It was there all along',
  'First light, first light',
  'Keep the engine warm',
];
/** Two bars for every line; the singer waits for the first two. */
export const lyrics = LINES.map((text, i) => ({ at: (2 + i * 2) * 4 * BEAT, text }));

export function compose() {
  const n = Math.round(LENGTH * RATE), left = new Float32Array(n), right = new Float32Array(n);
  let seed = 3;
  const noise = () => (seed = Math.imul(seed, 1664525) + 1013904223 | 0) / 2147483648;
  const hz = key => 440 * 2 ** ((key - 69) / 12), tau = 2 * Math.PI;
  const add = (at, seconds, sound, l = 1, r = 1) => {
    const from = Math.round(at * RATE), to = Math.min(n, from + Math.round(seconds * RATE));
    for (let i = Math.max(0, from); i < to; i++) {
      const v = sound((i - from) / RATE);
      left[i] += v * l; right[i] += v * r;
    }
  };
  const kick = t => Math.sin(tau * (46 * t + 2.5 * (1 - Math.exp(-38 * t)))) * Math.exp(-9 * t) * .95;
  const hat = t => noise() * Math.exp(-70 * t) * .07;
  const clap = t => noise() * Math.exp(-24 * t) * .1;
  const bass = f => t => (Math.sin(tau * f * t) + .35 * Math.sin(2 * tau * f * t) + .12 * Math.sin(3 * tau * f * t)) * Math.min(1, t * 200) * Math.exp(-3.2 * t) * .36;
  const pad = (f, d) => t => (Math.sin(tau * f * t) + .4 * Math.sin(tau * f * 2.003 * t)) * Math.min(1, t * 3) * Math.min(1, (d - t) * 4) * .045;
  const pluck = f => t => (Math.sin(tau * f * t) + .3 * Math.sin(3 * tau * f * t)) * Math.exp(-9 * t) * .13;

  const roots = [57, 53, 48, 55];
  for (let bar = 0; bar < BARS; bar++) {
    const root = roots[bar % 4], minor = bar % 4 === 0, at = bar * 4 * BEAT;
    for (const step of [0, minor ? 3 : 4, 7]) add(at, 4 * BEAT, pad(hz(root + step), 4 * BEAT));
    for (let q = 0; q < 4 && bar >= 1; q++) {
      add(at + q * BEAT, .32, kick);
      add(at + (q + .5) * BEAT, .45 * BEAT, bass(hz(root - 24)));
      if (bar < 2) continue;
      add(at + (q + .5) * BEAT, .06, hat, .7, 1);
      if (q % 2) add(at + q * BEAT, .16, clap);
    }
    if (bar < 3) continue;
    const steps = minor ? [0, 3, 7, 10, 12, 10, 7, 3] : [0, 4, 7, 9, 12, 9, 7, 4];
    steps.forEach((step, k) => add(at + k * .5 * BEAT, .5, pluck(hz(root + 12 + step)), k % 2 ? 1 : .5, k % 2 ? .5 : 1));
  }
  for (const side of [left, right]) for (let i = 0; i < n; i++) side[i] = Math.tanh(side[i] * 1.05) * .82;
  return { left, right, rate: RATE };
}

/** How hard the bass is hitting at every moment: Beat.java, run over the whole song at once. */
export class Beat {
  constructor({ left, right, rate }) {
    const step = 352, k = .0184;  // one AirPlay packet; a pole at 130 Hz
    let low = 0, lower = 0, loudest = 60, hit = 0, average = 0;
    this.stepMs = step / rate * 1000;
    this.levels = new Float32Array(Math.ceil(left.length / step));
    for (let p = 0; p < this.levels.length; p++) {
      let energy = 0;
      for (let i = p * step; i < Math.min(left.length, (p + 1) * step); i++) {
        low += k * ((left[i] + right[i]) * 16384 - low);
        lower += k * (low - lower);
        energy += lower * lower;
      }
      const bass = Math.sqrt(energy / step);
      loudest = Math.max(bass, 60, loudest * .9995);
      hit = Math.max(bass / loudest, hit * .93);
      average += .01 * (hit - average);
      this.levels[p] = Math.max(0, hit - .6 * average);
    }
    this.clock = () => -1;  // milliseconds into the song, or below zero when it is quiet
  }

  /** The level now, lagMs ago, twice lagMs ago: a hit runs across the picture like a ripple. */
  fill(ripple, lagMs) {
    const now = this.clock();
    let moving = false;
    for (let i = 0; i < ripple.length; i++) {
      ripple[i] = now < 0 ? 0 : this.levels[Math.floor((now - i * lagMs) / this.stepMs)] || 0;
      moving ||= ripple[i] > .02;
    }
    return moving;
  }
}

/** The cover: a sun over layered dunes. */
export function paintCover(size) {
  const canvas = document.createElement('canvas'), c = canvas.getContext('2d'), k = size / 1200;
  canvas.width = canvas.height = size;
  c.scale(k, k);
  const sky = c.createLinearGradient(0, 0, 0, 860);
  for (let i = 0; i <= 8; i++) {
    const t = (i / 8) ** 1.25;
    sky.addColorStop(i / 8, `rgb(${28 + 219 * t},${16 + 76 * t},${74 + 18 * t})`);
  }
  c.fillStyle = sky; c.fillRect(0, 0, 1200, 1200);
  const glow = c.createRadialGradient(600, 540, 160, 600, 540, 430);
  glow.addColorStop(0, '#ffc46eb0'); glow.addColorStop(1, '#ffc46e00');
  c.fillStyle = glow; c.fillRect(0, 0, 1200, 1200);
  c.fillStyle = '#ffe296'; c.beginPath(); c.arc(600, 540, 205, 0, 7); c.fill();
  for (const [y, height, shift, color] of [[700, 46, .2, '#c43a68'], [800, 60, 1.7, '#862668'], [910, 52, 3.1, '#4e1a5c'], [1030, 40, 4.4, '#22103e']]) {
    c.fillStyle = color; c.beginPath(); c.moveTo(0, 1200);
    for (let x = 0; x <= 1200; x += 6) c.lineTo(x, y + height * Math.sin(x / 1200 * 4.6 + shift) + height * .35 * Math.sin(x / 1200 * 11 + shift * 2));
    c.lineTo(1200, 1200); c.fill();
  }
  return canvas;
}
