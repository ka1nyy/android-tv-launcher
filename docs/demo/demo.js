// The home screen around the swarm: the list, the music screen and the screensaver.
import { Screen, Swarm, Cover } from './swarm.js';
import { compose, Beat, paintCover, lyrics, LENGTH } from './song.js';

const $ = id => document.getElementById(id);
const tv = $('tv'), list = $('list');
const still = matchMedia('(prefers-reduced-motion: reduce)');
const REST_AFTER = 40_000;

/** An app without a glyph of its own is shown as its icon, dot for pixel. This one is invented. */
function fish(c, size) {
  c.scale(size / 38, size / 38);
  const sea = c.createLinearGradient(0, 0, 0, 38);
  sea.addColorStop(0, '#2aa7ff'); sea.addColorStop(1, '#1647b8');
  c.fillStyle = sea; c.beginPath(); c.roundRect(1, 1, 36, 36, 9); c.fill();
  c.fillStyle = '#ff9a3d'; c.beginPath(); c.ellipse(17, 19, 10.5, 7.5, 0, 0, 7); c.fill();
  c.beginPath(); c.moveTo(25, 19); c.lineTo(34, 11); c.lineTo(34, 27); c.fill();
  c.fillStyle = '#fff'; c.fillRect(14, 12, 3, 14); c.fillRect(21, 13, 3, 12);
  c.beginPath(); c.arc(10.5, 17, 2.6, 0, 7); c.fill();
  c.fillStyle = '#16203c'; c.beginPath(); c.arc(10.2, 17, 1.4, 0, 7); c.fill();
}

const APPS = [
  { name: 'Music', show: { glyph: 'music', color: [255, 60, 132] }, open: playMusic },
  { name: 'Video', show: { glyph: 'video', color: [255, 66, 54] } },
  { name: 'Browser', show: { glyph: 'web', color: [52, 146, 255] } },
  { name: 'Aquarium', show: { icon: fish, color: [92, 178, 255] } },
  { name: 'Bluetooth', show: { glyph: 'bluetooth', color: [160, 104, 255] } },
  { name: 'All apps', show: { glyph: 'grid', color: [80, 236, 186] } },
  { name: 'Settings', show: { glyph: 'gear', color: [157, 180, 255] } },
  { name: 'Free memory', show: { glyph: 'bolt', color: [255, 210, 60] }, open: () => say('Freed 268 MB') },
  { name: 'Screensaver', show: { glyph: 'moon', color: [185, 174, 255] }, open: rest },
];

const screen = new Screen($('dots')), swarm = new Swarm(screen);
let mode = 'intro', index = 0, position = 0, slide = null, idle = performance.now(), noticeTimer, closing;
let song, beat, cover, audio, source, songStart = 0, silentStart = 0;

const rows = APPS.map((app, i) => {
  const row = document.createElement('div');
  row.textContent = app.name;
  row.setAttribute('role', 'option');
  row.onclick = event => { event.stopPropagation(); if (mode !== 'home') press('Backspace'); else if (i === index) press('Enter'); else select(i); };
  list.append(row);
  return row;
});

// ---------------------------------------------------------------- home

function select(at, animate = true) {
  index = at;
  slide = { from: position, at: performance.now() };
  if (!animate || still.matches) { slide = null; position = at; arrange(); }
  rows.forEach((row, i) => row.setAttribute('aria-selected', i === at));
  $('help').textContent = '↑ ↓  choose     OK  open';
  $('hint').textContent = '$ open ' + APPS[at].name.toLowerCase() + '▮';
  tv.style.setProperty('--tint', `rgb(${APPS[at].show.color})`);
  swarm.show(APPS[at].show, animate);
}

function arrange() {
  const u = tv.clientHeight && unit(), middle = tv.clientHeight / 2 - 28 * u;
  rows.forEach((row, i) => {
    const d = i - position, a = Math.abs(d);
    row.style.visibility = a >= 3 ? 'hidden' : '';
    row.style.opacity = a < 1 ? 1 - .6 * a : a < 2 ? .4 - .17 * (a - 1) : Math.max(0, .23 * (3 - a));
    row.style.transform = `translateY(${middle + (d * 56 + Math.sign(d) * Math.min(1, a) * 14) * u}px) scale(${1 + .5 * Math.max(0, 1 - a)})`;
  });
}

function openApp() {
  const app = APPS[index];
  if (app.open) return app.open();
  swarm.burst();
  closing = setTimeout(() => {
    say(`On a TV, ${app.name} opens here`);
    if (mode === 'home') swarm.show(app.show);
  }, 620);
}

function say(text) {
  $('notice').textContent = text;
  $('notice').classList.add('on');
  clearTimeout(noticeTimer);
  noticeTimer = setTimeout(() => $('notice').classList.remove('on'), 2600);
}

function enter(next) {
  mode = next;
  $('home').classList.toggle('on', next === 'home');
  $('rest').classList.toggle('on', next === 'rest');
  $('music').classList.toggle('on', next === 'music');
}

// ---------------------------------------------------------------- music

function prepareSong() {
  if (song) return;
  song = compose();
  beat = new Beat(song);
  beat.clock = () => songTime() * 1000;
  const picture = paintCover(400);
  cover = new Cover(screen, picture);
  $('haze').style.backgroundImage = `url(${picture.toDataURL('image/jpeg', .8)})`;
  $('lyrics').firstElementChild.replaceChildren(...lyrics.map(line => Object.assign(document.createElement('p'), { textContent: line.text })));
}

/** Seconds into the song; without sound the page's own clock keeps the time. */
function songTime() {
  if (!source && !silentStart) return -1;
  const at = source ? audio.currentTime - songStart - (audio.outputLatency || 0) : (performance.now() - silentStart) / 1000;
  return at < 0 ? -1 : at % LENGTH;
}

function playMusic() {
  prepareSong();
  enter('music');
  if (source || silentStart) return;
  try {
    audio ??= new AudioContext();
    audio.resume();
    const buffer = audio.createBuffer(2, song.left.length, song.rate);
    buffer.copyToChannel(song.left, 0);
    buffer.copyToChannel(song.right, 1);
    source = audio.createBufferSource();
    source.buffer = buffer;
    source.loop = true;
    source.connect(audio.destination);
    songStart = audio.currentTime + .05;
    source.start(songStart);
  } catch {
    source = null;
    silentStart = performance.now();
  }
}

function stopMusic() {
  source?.stop();
  source = null;
  silentStart = 0;
}

let sung = -1;
function drawMusic(now) {
  const at = Math.max(0, songTime()), box = $('cover').getBoundingClientRect(), stage = tv.getBoundingClientRect();
  cover.draw(box.left - stage.left, box.top - stage.top, box.width, beat, 1);
  $('bar').firstElementChild.style.transform = `scaleX(${at / LENGTH})`;
  const clock = s => `${s / 60 | 0}:${String(s % 60 | 0).padStart(2, '0')}`, times = $('times').children;
  times[0].textContent = clock(at);
  times[1].textContent = '−' + clock(LENGTH - at);
  const line = lyrics.findLastIndex(l => l.at <= at + .15);
  if (line === sung) return;
  sung = line;
  const lines = $('lyrics').firstElementChild;
  [...lines.children].forEach((p, i) => p.classList.toggle('now', i === line));
  lines.style.transform = `translateY(${-Math.max(0, line) * 50 * unit()}px)`;
}

// ---------------------------------------------------------------- screensaver

const time = () => new Date().toLocaleTimeString('en-GB', { hour: '2-digit', minute: '2-digit' });

function rest() {
  enter('rest');
  swarm.put(.5, .47);
  swarm.show({ clock: time() });
}

function wake() {
  enter('home');
  swarm.put(.7, .5);
  swarm.show(APPS[index].show);
}

// ---------------------------------------------------------------- keys, touch, time

const KEYS = { ArrowRight: 'Enter', ' ': 'Enter', Escape: 'Backspace', ArrowLeft: 'Backspace' };

function press(key) {
  idle = performance.now();
  key = KEYS[key] || key;
  if (mode === 'intro') return begin();
  if (mode === 'rest') return wake();
  if (mode === 'music') {
    if (key === 'Backspace') { enter('home'); swarm.show(APPS[index].show); }
    return;
  }
  clearTimeout(closing);
  if (key === 'ArrowUp') select((index + APPS.length - 1) % APPS.length);
  else if (key === 'ArrowDown') select((index + 1) % APPS.length);
  else if (key === 'Enter') openApp();
  else if (key === 'Backspace') { if (source || silentStart) { stopMusic(); say('Music stopped'); } else if (index) select(0); }
}

addEventListener('keydown', event => {
  if (event.metaKey || event.ctrlKey || event.altKey) return;
  const onButton = event.target.closest?.('button, a') && (event.key === 'Enter' || event.key === ' ');
  if (onButton || !['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight', 'Enter', ' ', 'Backspace', 'Escape'].includes(event.key)) return;
  event.preventDefault();
  press(event.key);
});
$('remote').onclick = event => event.target.dataset.key && press(event.target.dataset.key);

let touchY = null;
tv.addEventListener('pointerdown', event => { touchY = event.clientY; idle = performance.now(); });
tv.addEventListener('pointerup', event => {
  const moved = event.clientY - touchY;
  if (Math.abs(moved) > 24) press(moved > 0 ? 'ArrowUp' : 'ArrowDown');
});
tv.addEventListener('click', () => { if (mode === 'rest' || mode === 'intro') press('Enter'); else if (mode === 'music') press('Backspace'); });
let wheel = 0;
tv.addEventListener('wheel', event => {
  event.preventDefault();
  if (mode !== 'home' || performance.now() - wheel < 160 || Math.abs(event.deltaY) < 4) return;
  wheel = performance.now();
  press(event.deltaY > 0 ? 'ArrowDown' : 'ArrowUp');
}, { passive: false });

const unit = () => Math.min(tv.clientWidth / 960, tv.clientHeight / 540);

function resize() {
  tv.style.setProperty('--u', unit() + 'px');
  screen.resize(tv.clientWidth, tv.clientHeight, Math.min(2, devicePixelRatio || 1));
  swarm.resize(tv.clientWidth, tv.clientHeight);
  sung = -2;
  arrange();
}

function tick() {
  const now = new Date(), day = now.toLocaleDateString('en-GB', { weekday: 'long', day: 'numeric', month: 'long' });
  $('clock').textContent = time();
  $('date').textContent = $('day').textContent = day;
  if (mode === 'rest' && swarm.shown.clock !== time()) swarm.show({ clock: time() });
  if (mode === 'home' && performance.now() - idle > REST_AFTER) rest();
}

function frame(now) {
  requestAnimationFrame(frame);
  screen.clear();
  if (slide) {
    const t = Math.min(1, (now - slide.at) / 230);
    position = slide.from + (index - slide.from) * (1 - (1 - t) ** 3);
    if (t === 1) slide = null;
    arrange();
  }
  if (mode === 'music') drawMusic(now);
  else swarm.draw(now, beat && (source || silentStart) ? beat : null);
}

let greeting = [];
function begin() {
  if (mode !== 'intro') return;
  greeting.forEach(clearTimeout);
  swarm.put(.7, .5);
  enter('home');
  select(0);
}

await document.fonts.load('30px Console');
swarm.put(.5, .5);
resize();
new ResizeObserver(resize).observe(tv);
if (still.matches) begin();
else {
  swarm.scatter();
  greeting = [setTimeout(() => swarm.show({ text: 'hello', color: [124, 255, 203] }), 500), setTimeout(begin, 2700)];
}
tick();
setInterval(tick, 1000);
requestAnimationFrame(frame);
requestIdleCallback?.(prepareSong, { timeout: 5000 });
tv.focus({ preventScroll: true });
