// Blood Aura — additive-optics canvas renderer for the live spatial simulator.
// Draws the simulated real-world passthrough room (dimmed by the 5-level electrochromic
// lens model), an optional Blood XR backdrop, curved 3D glass panels with bespoke app
// UIs, parked-panel cards, hand rays, tool cursors and capture flashes.

import { THEMES, APP_BY_ID, WORLD_BY_ID, PUCK_LABELS, DIM_LABELS } from './protocol-data.js';

const clamp = (n, min, max) => Math.min(max, Math.max(min, n));
const lerp = (a, b, t) => a + (b - a) * t;
const TAU = Math.PI * 2;

const FONT_DISPLAY = '"Syne", "Space Grotesk", "Inter", system-ui, sans-serif';
const FONT_UI = '"Inter", "Space Grotesk", system-ui, -apple-system, "Segoe UI", sans-serif';
const FONT_MONO = '"JetBrains Mono", ui-monospace, "SFMono-Regular", Menlo, monospace';

// ── Small canvas helpers ─────────────────────────────────────────────────────

function hexToRgb(hex) {
  const match = /^#?([a-f\d]{2})([a-f\d]{2})([a-f\d]{2})$/i.exec(String(hex || ''));
  if (!match) return [255, 46, 88];
  return [parseInt(match[1], 16), parseInt(match[2], 16), parseInt(match[3], 16)];
}

function rgba(hex, alpha) {
  const [r, g, b] = hexToRgb(hex);
  return `rgba(${r}, ${g}, ${b}, ${clamp(alpha, 0, 1).toFixed(3)})`;
}

function rr(ctx, x, y, w, h, r = 0) {
  const rad = Math.max(0, Math.min(typeof r === 'number' ? r : 0, Math.abs(w) / 2, Math.abs(h) / 2));
  ctx.beginPath();
  ctx.moveTo(x + rad, y);
  ctx.lineTo(x + w - rad, y);
  ctx.arcTo(x + w, y, x + w, y + rad, rad);
  ctx.lineTo(x + w, y + h - rad);
  ctx.arcTo(x + w, y + h, x + w - rad, y + h, rad);
  ctx.lineTo(x + rad, y + h);
  ctx.arcTo(x, y + h, x, y + h - rad, rad);
  ctx.lineTo(x, y + rad);
  ctx.arcTo(x, y, x + rad, y, rad);
  ctx.closePath();
}

function fillRound(ctx, x, y, w, h, r, fill) {
  rr(ctx, x, y, w, h, r);
  ctx.fillStyle = fill;
  ctx.fill();
}

function strokeRound(ctx, x, y, w, h, r, stroke, width = 2) {
  rr(ctx, x, y, w, h, r);
  ctx.strokeStyle = stroke;
  ctx.lineWidth = width;
  ctx.stroke();
}

// Canvas gradients are canvas-neutral coordinate/stop descriptions: they are
// transformed at paint time. Reuse them per context across idle/static frames
// instead of re-creating + re-adding stops every animation tick.
const GRADIENT_CACHE_LIMIT = 128;
const gradientCaches = new WeakMap();

function gradientCache(ctx) {
  let cache = gradientCaches.get(ctx);
  if (!cache) {
    cache = new Map();
    gradientCaches.set(ctx, cache);
  }
  return cache;
}

function cachedGradientGet(cache, key) {
  const cached = cache.get(key);
  if (cached !== undefined) {
    cache.delete(key);
    cache.set(key, cached);
  }
  return cached;
}

function cachedGradientPut(cache, key, gradient) {
  if (cache.size >= GRADIENT_CACHE_LIMIT) cache.delete(cache.keys().next().value);
  cache.set(key, gradient);
}

function stopsKey(stops) {
  let key = '';
  for (let i = 0; i < stops.length; i += 1) {
    key += `${i ? '\u0001' : ''}${stops[i][0]}\u0002${stops[i][1]}`;
  }
  return key;
}

function grad(ctx, x0, y0, x1, y1, stops) {
  const cache = gradientCache(ctx);
  const key = `L\u0003${x0}\u0002${y0}\u0002${x1}\u0002${y1}\u0003${stopsKey(stops)}`;
  const cached = cachedGradientGet(cache, key);
  if (cached !== undefined) return cached;
  const g = ctx.createLinearGradient(x0, y0, x1, y1);
  for (const [offset, color] of stops) g.addColorStop(offset, color);
  cachedGradientPut(cache, key, g);
  return g;
}

function radial(ctx, cx, cy, r0, r1, stops) {
  const cache = gradientCache(ctx);
  const key = `R\u0003${cx}\u0002${cy}\u0002${r0}\u0002${r1}\u0003${stopsKey(stops)}`;
  const cached = cachedGradientGet(cache, key);
  if (cached !== undefined) return cached;
  const g = ctx.createRadialGradient(cx, cy, r0, cx, cy, r1);
  for (const [offset, color] of stops) g.addColorStop(offset, color);
  cachedGradientPut(cache, key, g);
  return g;
}

function txt(ctx, str, x, y, opts = {}) {
  const {
    size = 22,
    weight = 500,
    family = FONT_UI,
    color = 'rgba(246,244,250,0.94)',
    align = 'left',
    baseline = 'alphabetic',
    maxWidth,
    alpha = 1,
    track = 0,
  } = opts;
  ctx.save();
  ctx.font = `${weight} ${size}px ${family}`;
  ctx.textAlign = align;
  ctx.textBaseline = baseline;
  ctx.globalAlpha = alpha;
  if (track && 'letterSpacing' in ctx) ctx.letterSpacing = `${track}px`;
  ctx.fillStyle = color;
  if (maxWidth) ctx.fillText(str, x, y, Math.max(8, maxWidth));
  else ctx.fillText(str, x, y);
  ctx.restore();
}

function circle(ctx, x, y, r, fill) {
  ctx.beginPath();
  ctx.arc(x, y, Math.max(0, r), 0, TAU);
  if (fill) {
    ctx.fillStyle = fill;
    ctx.fill();
  }
}

function line(ctx, x1, y1, x2, y2) {
  ctx.beginPath();
  ctx.moveTo(x1, y1);
  ctx.lineTo(x2, y2);
  ctx.stroke();
}

function seeded(seed) {
  let state = seed >>> 0;
  return () => {
    state = (Math.imul(state, 1664525) + 1013904223) >>> 0;
    return state / 4294967296;
  };
}

const STARS = (() => {
  const rnd = seeded(90210);
  return Array.from({ length: 76 }, () => ({
    x: rnd(),
    y: rnd(),
    size: 0.5 + rnd() * 1.9,
    speed: 0.25 + rnd() * 1.1,
    phase: rnd() * TAU,
    warm: rnd() > 0.72,
  }));
})();

function clock(seconds) {
  const s = Math.max(0, Math.round(seconds));
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}

function pointInPolygon(x, y, pts) {
  let inside = false;
  for (let i = 0, j = pts.length - 1; i < pts.length; j = i, i += 1) {
    const xi = pts[i].x;
    const yi = pts[i].y;
    const xj = pts[j].x;
    const yj = pts[j].y;
    const intersect = yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi;
    if (intersect) inside = !inside;
  }
  return inside;
}

// ── App body art (drawn in a 1000-wide design space) ────────────────────────

function bodyBase(ctx, W, H, top, bottom) {
  ctx.fillStyle = grad(ctx, 0, 72, 0, H, [
    [0, top],
    [1, bottom],
  ]);
  ctx.fillRect(0, 72, W, H - 72);
}

function codeLine(ctx, x, y, parts, size = 19) {
  let cursor = x;
  for (const [text, color] of parts) {
    ctx.font = `500 ${size}px ${FONT_MONO}`;
    ctx.fillStyle = color;
    ctx.fillText(text, cursor, y);
    cursor += ctx.measureText(text).width;
  }
}

function drawBars(ctx, x, y, widths, { h = 10, gap = 16, color = 'rgba(255,255,255,0.18)', accent = null, maxW = 200 } = {}) {
  widths.forEach((w, i) => {
    fillRound(ctx, x, y + i * (h + gap), Math.min(w, maxW), h, h / 2, accent && i === 0 ? accent : color);
  });
}

// Decode an Android preview only once a panel for it is visible.
const worldPictures = new Map();
function worldPicture(id) {
  if (!WORLD_BY_ID[id]?.bundled || typeof Image === 'undefined') return null;
  if (!worldPictures.has(id)) {
    const picture = new Image();
    picture.decoding = 'async';
    picture.src = new URL(`../assets/worlds/${id}.webp`, import.meta.url).href;
    worldPictures.set(id, picture);
  }
  return worldPictures.get(id);
}

// Each body receives ctx already translated to the body's top-left in design units.
const BODY_DRAWERS = {
  bundled(ctx, W, H, t, world, win, appColor) {
    const image = worldPicture(win.worldId);
    bodyBase(ctx, W, H, '#151628', '#06070e');
    if (image?.naturalWidth) {
      const scale = Math.max(W / image.naturalWidth, H / image.naturalHeight);
      const w = image.naturalWidth * scale;
      const h = image.naturalHeight * scale;
      ctx.drawImage(image, (W - w) / 2, (H - h) / 2, w, h);
    }
    fillRound(ctx, 20, H - 60, W - 40, 44, 14, 'rgba(5, 6, 14, 0.85)');
    txt(ctx, WORLD_BY_ID[win.worldId]?.description || win.title, 39, H - 31, { size: 19, weight: 600, color: appColor });
  },

  youtube(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#120d26', '#05050c');
    const vx = 26;
    const vy = 86;
    const vw = W - 52;
    const vh = (H - 76) * 0.6;
    const playing = world.media.playing;

    ctx.save();
    rr(ctx, vx, vy, vw, vh, 18);
    ctx.clip();
    ctx.fillStyle = grad(ctx, 0, vy, 0, vy + vh, [
      [0, '#17113f'],
      [0.45, '#5b1b4d'],
      [0.72, '#c22a4a'],
      [0.9, '#ff7a45'],
      [1, '#ffc07a'],
    ]);
    ctx.fillRect(vx, vy, vw, vh);

    // Sun / moon glow sinking behind the skyline.
    const sunX = vx + vw * 0.69;
    const sunY = vy + vh * 0.58;
    ctx.fillStyle = radial(ctx, sunX, sunY, 4, vh * 0.62, [
      [0, 'rgba(255,240,205,0.95)'],
      [0.2, 'rgba(255,190,120,0.55)'],
      [0.6, 'rgba(255,90,90,0.12)'],
      [1, 'rgba(255,90,90,0)'],
    ]);
    ctx.fillRect(vx, vy, vw, vh);
    circle(ctx, sunX, sunY, vh * 0.13, 'rgba(255,236,196,0.92)');

    // Distant ridge + skyline silhouettes.
    ctx.fillStyle = 'rgba(30,12,46,0.6)';
    ctx.beginPath();
    ctx.moveTo(vx, vy + vh * 0.78);
    for (let i = 0; i <= 12; i += 1) {
      const px = vx + (i / 12) * vw;
      const py = vy + vh * (0.68 + 0.08 * Math.sin(i * 1.7 + 0.6));
      ctx.lineTo(px, py);
    }
    ctx.lineTo(vx + vw, vy + vh);
    ctx.lineTo(vx, vy + vh);
    ctx.closePath();
    ctx.fill();

    for (let i = 0; i < 16; i += 1) {
      const bw = 26 + ((i * 37) % 34);
      const bh = 42 + ((i * 53) % 120);
      const bx = vx + 14 + i * (vw / 16.4);
      const by = vy + vh - bh - 14;
      ctx.fillStyle = `rgba(7,5,18,${0.72 + (i % 3) * 0.08})`;
      ctx.fillRect(bx, by, bw, bh + 20);
      for (let k = 0; k < 4; k += 1) {
        const lit = (i * 7 + k * 3 + Math.floor(t * 0.6)) % 5 !== 0;
        if (lit) {
          ctx.fillStyle = k % 2 ? 'rgba(255,92,124,0.75)' : 'rgba(56,189,248,0.7)';
          ctx.fillRect(bx + 6 + (k % 2) * 12, by + 10 + k * 13, 5, 7);
        }
      }
    }
    // Neon horizon + subtle scanlines.
    ctx.fillStyle = grad(ctx, vx, 0, vx + vw, 0, [
      [0, 'rgba(56,189,248,0)'],
      [0.3, 'rgba(56,189,248,0.65)'],
      [0.55, 'rgba(255,255,255,0.85)'],
      [0.8, 'rgba(255,46,88,0.72)'],
      [1, 'rgba(255,46,88,0)'],
    ]);
    ctx.fillRect(vx, vy + vh - 3, vw, 3);

    ctx.fillStyle = 'rgba(6,5,16,0.2)';
    for (let y = vy; y < vy + vh; y += 6) ctx.fillRect(vx, y, vw, 1);

    // Title lock-up.
    txt(ctx, 'NEON SKYLINE', vx + 26, vy + vh - 64, { size: 50, weight: 800, family: FONT_DISPLAY, color: '#ffffff', track: -1 });
    txt(ctx, 'EP. 04 · THE GLASS CITY', vx + 28, vy + vh - 34, { size: 17, weight: 500, family: FONT_MONO, color: 'rgba(255,200,170,0.9)', track: 2 });
    fillRound(ctx, vx + vw - 138, vy + 22, 112, 34, 17, 'rgba(5,5,12,0.55)');
    txt(ctx, '4K HDR · HDR10', vx + vw - 82, vy + 45, { size: 15, weight: 600, family: FONT_MONO, align: 'center', color: 'rgba(255,255,255,0.88)' });

    // Transport glyph.
    const cx = vx + vw / 2;
    const cy = vy + vh / 2;
    circle(ctx, cx, cy, 46, 'rgba(5,5,12,0.42)');
    ctx.strokeStyle = 'rgba(255,255,255,0.85)';
    ctx.lineWidth = 2.4;
    ctx.beginPath();
    ctx.arc(cx, cy, 46, 0, TAU);
    ctx.stroke();
    if (playing) {
      fillRound(ctx, cx - 15, cy - 19, 10, 38, 4, '#ffffff');
      fillRound(ctx, cx + 5, cy - 19, 10, 38, 4, '#ffffff');
    } else {
      ctx.fillStyle = '#ffffff';
      ctx.beginPath();
      ctx.moveTo(cx - 11, cy - 18);
      ctx.lineTo(cx + 20, cy);
      ctx.lineTo(cx - 11, cy + 18);
      ctx.closePath();
      ctx.fill();
    }
    if (!playing) {
      ctx.fillStyle = 'rgba(4,4,12,0.32)';
      ctx.fillRect(vx, vy, vw, vh);
    }
    if (world.media.subtitles) {
      const sub = 'This city looks different through additive glass.';
      ctx.font = `500 21px ${FONT_UI}`;
      const tw = Math.min(ctx.measureText(sub).width + 36, vw - 60);
      fillRound(ctx, cx - tw / 2, vy + vh - 104, tw, 36, 18, 'rgba(4,5,12,0.66)');
      txt(ctx, sub, cx, vy + vh - 80, { size: 21, weight: 500, align: 'center', color: 'rgba(255,255,255,0.95)', maxWidth: vw - 90 });
    }
    ctx.restore();

    // Meta + progress.
    const below = vy + vh;
    txt(ctx, 'Neon Skyline — 4K HDR', 30, below + 36, { size: 27, weight: 700, family: FONT_DISPLAY, maxWidth: 480 });
    txt(ctx, 'BLOOD AURA THEATER · 42° CURVE', W - 30, below + 34, { size: 15, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.55)', track: 1 });
    const trackX = 30;
    const trackW = W - 60;
    const trackY = below + 56;
    fillRound(ctx, trackX, trackY, trackW, 7, 3.5, 'rgba(255,255,255,0.16)');
    const progress = clamp(world.media.position / world.media.duration, 0, 1);
    ctx.fillStyle = grad(ctx, trackX, 0, trackX + trackW, 0, [
      [0, 'rgba(56,189,248,0.95)'],
      [0.5, '#ff2e58'],
      [1, appColor],
    ]);
    rr(ctx, trackX, trackY, Math.max(8, trackW * progress), 7, 3.5);
    ctx.fill();
    circle(ctx, trackX + trackW * progress, trackY + 3.5, 8, '#ffffff');
    txt(ctx, clock(world.media.position), 30, trackY + 32, { size: 17, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.62)' });
    txt(ctx, clock(world.media.duration), W - 30, trackY + 32, { size: 17, weight: 500, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.62)' });
  },

  plex(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#1a140a', '#080604');
    ctx.fillStyle = radial(ctx, W * 0.82, 90, 10, 420, [
      [0, 'rgba(229,160,13,0.24)'],
      [1, 'rgba(229,160,13,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    txt(ctx, 'PLEX', 30, 122, { size: 22, weight: 700, family: FONT_DISPLAY, color: appColor, track: 3 });
    txt(ctx, 'Continue Watching', 30, 158, { size: 29, weight: 700, family: FONT_DISPLAY });
    txt(ctx, '4K · DIRECT PLAY', W - 30, 122, { size: 15, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.5)' });

    const cards = [
      { title: 'Crimson Orchard', meta: 'S2 · E4', grad: ['#ff2e58', '#3b0a1c'], p: 0.62 },
      { title: 'Glass Harbor', meta: 'Film · 4K', grad: ['#38bdf8', '#101a3a'], p: 0.34 },
      { title: 'Night Freight', meta: 'S1 · E9', grad: ['#a78bfa', '#1b1033'], p: 0.8 },
      { title: 'Velvet Static', meta: 'Film · HDR', grad: ['#f5c451', '#2a1a06'], p: 0.18 },
    ];
    const gap = 18;
    const cw = (W - 60 - gap * 3) / 4;
    const ch = (H - 76) * 0.5;
    cards.forEach((card, i) => {
      const x = 30 + i * (cw + gap);
      const y = 180;
      ctx.save();
      rr(ctx, x, y, cw, ch, 14);
      ctx.clip();
      ctx.fillStyle = grad(ctx, x, y, x + cw, y + ch, [
        [0, card.grad[0]],
        [1, card.grad[1]],
      ]);
      ctx.fillRect(x, y, cw, ch);
      ctx.fillStyle = radial(ctx, x + cw * 0.5, y + ch * 0.42, 2, cw * 0.7, [
        [0, 'rgba(255,255,255,0.32)'],
        [0.5, 'rgba(255,255,255,0.06)'],
        [1, 'rgba(0,0,0,0.25)'],
      ]);
      ctx.fillRect(x, y, cw, ch);
      // Abstract cover art.
      ctx.strokeStyle = 'rgba(255,255,255,0.4)';
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.arc(x + cw * 0.5, y + ch * 0.42, cw * 0.22, 0, TAU);
      ctx.stroke();
      ctx.beginPath();
      ctx.arc(x + cw * 0.5, y + ch * 0.42, cw * 0.13, 0, TAU);
      ctx.stroke();
      line(ctx, x + cw * 0.2, y + ch * 0.42, x + cw * 0.8, y + ch * 0.42);
      if (i === 0) {
        circle(ctx, x + cw - 24, y + 24, 15, 'rgba(5,5,10,0.55)');
        ctx.fillStyle = '#ffffff';
        ctx.beginPath();
        ctx.moveTo(x + cw - 29, y + 16);
        ctx.lineTo(x + cw - 14, y + 24);
        ctx.lineTo(x + cw - 29, y + 32);
        ctx.closePath();
        ctx.fill();
      }
      ctx.restore();
      strokeRound(ctx, x, y, cw, ch, 14, i === 0 ? rgba(appColor, 0.75) : 'rgba(255,255,255,0.12)', i === 0 ? 2.4 : 1.4);
      txt(ctx, card.title, x + 2, y + ch + 28, { size: 21, weight: 600, maxWidth: cw - 6 });
      txt(ctx, card.meta, x + 2, y + ch + 52, { size: 15, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.5)' });
      fillRound(ctx, x + 2, y + ch + 64, cw - 4, 5, 2.5, 'rgba(255,255,255,0.14)');
      fillRound(ctx, x + 2, y + ch + 64, Math.max(6, (cw - 4) * card.p), 5, 2.5, appColor);
    });
    txt(ctx, 'Recently Added  →  Spatial Collections  →  Playlists', 30, H - 20, { size: 16, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.4)' });
    txt(ctx, '●', W - 46, H - 20, { size: 20, color: rgba(appColor, 0.85 + 0.15 * Math.sin(t * 2)) });
  },

  spotify(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#07150e', '#030906');
    ctx.fillStyle = radial(ctx, 140, 160, 10, 360, [
      [0, 'rgba(30,215,96,0.22)'],
      [1, 'rgba(30,215,96,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    const artX = 36;
    const artY = 108;
    const artS = Math.min(226, (H - 76) * 0.48);
    ctx.save();
    rr(ctx, artX, artY, artS, artS, 22);
    ctx.clip();
    ctx.fillStyle = grad(ctx, artX, artY, artX + artS, artY + artS, [
      [0, '#ff2e58'],
      [0.55, '#7c2dff'],
      [1, '#0d0b1c'],
    ]);
    ctx.fillRect(artX, artY, artS, artS);
    const ax = artX + artS / 2;
    const ay = artY + artS / 2;
    for (let i = 6; i >= 1; i -= 1) {
      ctx.strokeStyle = `rgba(255,255,255,${0.05 + i * 0.035})`;
      ctx.lineWidth = 2;
      ctx.beginPath();
      ctx.arc(ax, ay, (artS * 0.09) * i + Math.sin(t * 1.6) * 2, 0, TAU);
      ctx.stroke();
    }
    circle(ctx, ax, ay, artS * 0.1, 'rgba(6,8,12,0.88)');
    circle(ctx, ax, ay, artS * 0.035, appColor);
    ctx.restore();
    strokeRound(ctx, artX, artY, artS, artS, 22, 'rgba(255,255,255,0.18)', 1.4);

    const rx = artX + artS + 34;
    const rw = W - rx - 30;
    txt(ctx, 'NOW PLAYING', rx, artY + 26, { size: 16, weight: 600, family: FONT_MONO, color: appColor, track: 2.5 });
    txt(ctx, 'Crimson Static', rx, artY + 78, { size: 42, weight: 800, family: FONT_DISPLAY, maxWidth: rw });
    txt(ctx, 'Blood Aura Radio · Spatial Sessions', rx, artY + 112, { size: 21, weight: 500, color: 'rgba(255,255,255,0.6)', maxWidth: rw });
    txt(ctx, `TRACK ${String((world.media.trackIndex % 12) + 1).padStart(2, '0')} · 24-BIT · BOSE SPATIAL`, rx, artY + 142, { size: 14, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.36)' });

    // Progress.
    const py = artY + 170;
    fillRound(ctx, rx, py, rw, 6, 3, 'rgba(255,255,255,0.16)');
    fillRound(ctx, rx, py, Math.max(8, rw * clamp(world.media.position / world.media.duration, 0, 1)), 6, 3, appColor);
    txt(ctx, clock(world.media.position), rx, py + 26, { size: 15, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.5)' });
    txt(ctx, clock(world.media.duration), rx + rw, py + 26, { size: 15, weight: 500, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.5)' });

    // Controls.
    const ctrlY = py + 68;
    const ctrlX = rx + 92;
    ctx.fillStyle = 'rgba(255,255,255,0.75)';
    ctx.beginPath();
    ctx.moveTo(ctrlX - 22, ctrlY - 9);
    ctx.lineTo(ctrlX - 22, ctrlY + 9);
    ctx.lineTo(ctrlX - 6, ctrlY);
    ctx.closePath();
    ctx.fill();
    ctx.fillRect(ctrlX - 30, ctrlY - 9, 5, 18);
    circle(ctx, ctrlX + 48, ctrlY, 25, '#ffffff');
    if (world.media.playing) {
      fillRound(ctx, ctrlX + 42, ctrlY - 10, 5, 20, 2, '#06100b');
      fillRound(ctx, ctrlX + 51, ctrlY - 10, 5, 20, 2, '#06100b');
    } else {
      ctx.fillStyle = '#06100b';
      ctx.beginPath();
      ctx.moveTo(ctrlX + 42, ctrlY - 11);
      ctx.lineTo(ctrlX + 58, ctrlY);
      ctx.lineTo(ctrlX + 42, ctrlY + 11);
      ctx.closePath();
      ctx.fill();
    }
    ctx.fillStyle = 'rgba(255,255,255,0.75)';
    ctx.beginPath();
    ctx.moveTo(ctrlX + 118, ctrlY - 9);
    ctx.lineTo(ctrlX + 118, ctrlY + 9);
    ctx.lineTo(ctrlX + 102, ctrlY);
    ctx.closePath();
    ctx.fill();
    ctx.fillRect(ctrlX + 122, ctrlY - 9, 5, 18);

    // Equalizer bars.
    const eqX = ctrlX + 168;
    for (let i = 0; i < 12; i += 1) {
      const amp = world.media.playing ? 10 + 46 * Math.abs(Math.sin(t * 5.2 + i * 0.72) * Math.cos(t * 2.1 + i * 0.38)) : 8;
      fillRound(ctx, eqX + i * 13, artY + 260 - amp / 2, 7, amp, 3.5, rgba(i % 3 === 0 ? '#ffffff' : appColor, 0.85));
    }
    txt(ctx, 'SPATIAL AUDIO ANCHORED TO THIS PANEL · OPENAI VOICE READY', 36, H - 24, { size: 14, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.36)' });
  },

  discord(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#12131f', '#0a0b13');
    // Sidebar.
    ctx.fillStyle = 'rgba(8,9,16,0.72)';
    ctx.fillRect(0, 72, 206, H - 72);
    ctx.fillStyle = 'rgba(255,255,255,0.07)';
    ctx.fillRect(206, 72, 1.5, H - 72);
    fillRound(ctx, 22, 92, 40, 40, 13, appColor);
    txt(ctx, 'BA', 42, 119, { size: 18, weight: 700, family: FONT_MONO, align: 'center', color: '#ffffff' });
    txt(ctx, 'Blood Aura HQ', 72, 110, { size: 17, weight: 700, maxWidth: 122 });
    txt(ctx, '12 online', 72, 128, { size: 13, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.45)' });

    const channels = [
      ['#', 'spatial-lounge', true],
      ['#', 'screen-share', false],
      ['#', 'xr-dev', false],
      ['♪', 'voice · war room', false],
      ['#', 'cinema-night', false],
      ['#', 'blood-xr-mods', false],
      ['#', 'off-topic', false],
    ];
    channels.forEach(([icon, name, active], i) => {
      const y = 154 + i * 36;
      if (active) fillRound(ctx, 16, y - 21, 176, 30, 9, 'rgba(88,101,242,0.26)');
      txt(ctx, icon, 28, y, { size: 18, weight: 500, family: FONT_MONO, color: active ? 'rgba(255,255,255,0.8)' : 'rgba(255,255,255,0.32)' });
      txt(ctx, name, 48, y, { size: 18, weight: active ? 600 : 500, color: active ? 'rgba(255,255,255,0.95)' : 'rgba(255,255,255,0.48)', maxWidth: 138 });
    });
    fillRound(ctx, 20, H - 46, 166, 4, 2, 'rgba(255,255,255,0.08)');
    txt(ctx, 'VOICE CONNECTED', 24, H - 22, { size: 12, weight: 600, family: FONT_MONO, color: '#3ddc84', track: 1.2 });

    // Chat header.
    const cx0 = 232;
    txt(ctx, '# spatial-lounge', cx0, 112, { size: 23, weight: 700, family: FONT_DISPLAY });
    txt(ctx, 'TODAY', W - 26, 110, { size: 13, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.32)', track: 1.5 });
    ctx.fillStyle = 'rgba(255,255,255,0.07)';
    ctx.fillRect(cx0, 126, W - cx0 - 24, 1.5);

    const messages = [
      { initials: 'JK', color: '#ff2e58', name: 'Jules', time: '9:41', text: 'Cinema Night snapshot is saved — the 42° curve feels unreal.', reaction: '🔥 4' },
      { initials: 'MV', color: '#38bdf8', name: 'Mira', time: '9:42', text: 'Pulling Blood Hunt into the cockpit now. 120Hz or nothing.', reaction: '⚡ 2' },
      { initials: 'AR', color: '#f5c451', name: 'Ari', time: '9:42', text: 'Try “dim lenses to 5” by voice — full blackout in one breath.', reaction: '👀 6' },
      { initials: 'NO', color: '#a78bfa', name: 'Nova', time: '9:43', text: 'On my way. Parking Discord in the orbital dock first.', reaction: null },
    ];
    messages.forEach((msg, i) => {
      const y = 156 + i * 82;
      circle(ctx, cx0 + 18, y + 6, 19, msg.color);
      txt(ctx, msg.initials, cx0 + 18, y + 11, { size: 14, weight: 700, family: FONT_MONO, align: 'center', color: '#07080f' });
      txt(ctx, msg.name, cx0 + 48, y, { size: 19, weight: 700, color: msg.color === '#f5c451' ? '#ffe7a3' : 'rgba(255,255,255,0.95)' });
      txt(ctx, `Today at ${msg.time}`, cx0 + 48 + 78, y, { size: 14, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.34)' });
      txt(ctx, msg.text, cx0 + 48, y + 27, { size: 20, weight: 500, color: 'rgba(255,255,255,0.84)', maxWidth: W - cx0 - 92 });
      if (msg.reaction) {
        ctx.font = `500 20px ${FONT_UI}`;
        const rw = ctx.measureText(msg.reaction).width + 26;
        fillRound(ctx, cx0 + 48, y + 38, rw, 28, 10, 'rgba(255,255,255,0.07)');
        strokeRound(ctx, cx0 + 48, y + 38, rw, 28, 10, 'rgba(255,255,255,0.12)', 1);
        txt(ctx, msg.reaction, cx0 + 61, y + 58, { size: 16, weight: 600, color: 'rgba(255,255,255,0.78)' });
      }
    });
    // Typing.
    const ty = H - 30;
    for (let i = 0; i < 3; i += 1) {
      circle(ctx, cx0 + 16 + i * 13, ty - 5, 4.5, `rgba(255,255,255,${0.28 + 0.5 * Math.abs(Math.sin(t * 4 - i * 0.9))})`);
    }
    txt(ctx, 'Aura is typing…', cx0 + 56, ty, { size: 16, weight: 500, color: 'rgba(255,255,255,0.44)' });
    fillRound(ctx, W - 154, ty - 19, 128, 26, 9, 'rgba(88,101,242,0.2)');
    txt(ctx, 'SPATIAL CHAT', W - 90, ty - 2, { size: 11, weight: 600, family: FONT_MONO, align: 'center', color: 'rgba(255,255,255,0.6)', track: 1 });
  },

  chrome(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#0c1422', '#070b12');
    // Tabs.
    fillRound(ctx, 24, 82, 200, 38, 13, 'rgba(255,255,255,0.06)');
    circle(ctx, 44, 101, 7, appColor);
    txt(ctx, 'Blood Aura — Spatial Web', 60, 106, { size: 16, weight: 600, color: 'rgba(255,255,255,0.8)', maxWidth: 150 });
    fillRound(ctx, 236, 82, 172, 38, 13, 'rgba(255,255,255,0.03)');
    txt(ctx, 'bloodxr.com', 256, 106, { size: 16, weight: 500, color: 'rgba(255,255,255,0.42)', maxWidth: 132 });
    fillRound(ctx, 420, 82, 144, 38, 13, 'rgba(255,255,255,0.03)');
    txt(ctx, 'Docs · NeuTTS', 440, 106, { size: 16, weight: 500, color: 'rgba(255,255,255,0.42)', maxWidth: 112 });
    txt(ctx, '+', W - 36, 108, { size: 30, weight: 400, align: 'center', color: 'rgba(255,255,255,0.55)' });

    // Omnibox.
    fillRound(ctx, 24, 130, W - 48, 42, 21, 'rgba(4,8,15,0.72)');
    strokeRound(ctx, 24, 130, W - 48, 42, 21, 'rgba(255,255,255,0.1)', 1.4);
    ctx.strokeStyle = 'rgba(255,255,255,0.6)';
    ctx.lineWidth = 2.2;
    strokeRound(ctx, 42, 146, 10, 10, 2, 'rgba(255,255,255,0.6)', 2.2);
    line(ctx, 51, 155, 56, 160);
    const url = win.url || 'aura://spatial/new-tab';
    txt(ctx, url, 70, 158, { size: 17, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.74)', maxWidth: W - 160 });
    txt(ctx, '★', W - 46, 158, { size: 18, align: 'center', color: rgba(appColor, 0.9) });

    // Hero card.
    const hy = 190;
    const hh = H - hy - 30;
    ctx.save();
    rr(ctx, 24, hy, W * 0.56, hh, 16);
    ctx.clip();
    ctx.fillStyle = grad(ctx, 24, hy, 24 + W * 0.56, hy + hh, [
      [0, '#ff2e58'],
      [0.52, '#5b21b6'],
      [1, '#0b1b3a'],
    ]);
    ctx.fillRect(24, hy, W * 0.56, hh);
    ctx.fillStyle = radial(ctx, 24 + W * 0.46, hy + hh * 0.24, 4, 230, [
      [0, 'rgba(255,255,255,0.5)'],
      [0.4, 'rgba(255,255,255,0.08)'],
      [1, 'rgba(255,255,255,0)'],
    ]);
    ctx.fillRect(24, hy, W * 0.56, hh);
    txt(ctx, 'SPATIAL WEB', 48, hy + 38, { size: 15, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.75)', track: 2 });
    txt(ctx, 'Every tab,', 48, hy + 76, { size: 34, weight: 800, family: FONT_DISPLAY, color: '#ffffff', maxWidth: W * 0.5 });
    txt(ctx, 'a floating panel.', 48, hy + 116, { size: 34, weight: 800, family: FONT_DISPLAY, color: '#ffffff', maxWidth: W * 0.5 });
    txt(ctx, 'Full desktop-class Chrome, running inside your 70° arc.', 48, hy + hh - 20, { size: 17, weight: 500, color: 'rgba(255,255,255,0.82)', maxWidth: W * 0.5 });
    ctx.restore();

    // Quick links.
    const qx = 24 + W * 0.56 + 18;
    const qw = W - qx - 24;
    const tiles = [
      ['BX', 'bloodxr.com', '#38bdf8'],
      ['GH', 'GitHub', '#f4f6fb'],
      ['HF', 'NeuTTS on Hugging Face', '#f5c451'],
      ['OA', 'OpenAI Subscription', '#2dffb3'],
    ];
    tiles.forEach(([mono, label, color], i) => {
      const ty = hy + i * ((hh - 6) / 4);
      const th = (hh - 6) / 4 - 8;
      fillRound(ctx, qx, ty, qw, th, 13, 'rgba(255,255,255,0.055)');
      strokeRound(ctx, qx, ty, qw, th, 13, 'rgba(255,255,255,0.09)', 1.2);
      fillRound(ctx, qx + 12, ty + th / 2 - 16, 32, 32, 9, rgba(color, 0.2));
      txt(ctx, mono, qx + 28, ty + th / 2 + 5, { size: 13, weight: 700, family: FONT_MONO, align: 'center', color });
      txt(ctx, label, qx + 54, ty + th / 2 + 5, { size: 16, weight: 600, maxWidth: qw - 64 });
    });
  },

  vscode(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#0c111b', '#070a11');
    const sideW = 196;
    ctx.fillStyle = 'rgba(5,8,14,0.68)';
    ctx.fillRect(0, 72, sideW, H - 72);
    ctx.fillStyle = 'rgba(255,255,255,0.06)';
    ctx.fillRect(sideW, 72, 1.5, H - 72);
    txt(ctx, 'EXPLORER', 18, 100, { size: 12, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.4)', track: 1.4 });
    const files = [
      ['▾', 'BLOOD-AURA', 0, false],
      ['▾', 'xr-engine', 1, false],
      ['', 'world.blood', 2, true],
      ['', 'stage.blood', 2, false],
      ['', 'voice.blood', 2, false],
      ['▸', 'site', 1, false],
      ['▸', 'android', 1, false],
      ['protocol.json', 'aura_commands', 1, false],
    ];
    files.forEach(([caret, name, depth, active], i) => {
      const y = 128 + i * 34;
      if (active) fillRound(ctx, 8, y - 21, sideW - 16, 30, 8, 'rgba(47,156,244,0.2)');
      txt(ctx, `${caret} ${name}`, 16 + depth * 14, y, { size: 17, weight: active ? 600 : 500, family: FONT_MONO, color: active ? 'rgba(255,255,255,0.94)' : 'rgba(255,255,255,0.5)', maxWidth: sideW - 26 - depth * 14 });
    });
    txt(ctx, 'OUTLINE  ·  TIMELINE  ·  BLOOD XR', 16, H - 54, { size: 11, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.28)' });
    txt(ctx, '● NeuTTS extension ready', 16, H - 28, { size: 12, weight: 500, family: FONT_MONO, color: 'rgba(45,255,179,0.72)' });

    // Editor tabs.
    const ex = sideW + 2;
    fillRound(ctx, ex + 12, 82, 150, 34, 10, 'rgba(255,255,255,0.07)');
    txt(ctx, 'world.blood', ex + 28, 105, { size: 16, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.85)' });
    txt(ctx, 'voice.blood', ex + 188, 105, { size: 16, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.38)' });
    ctx.fillStyle = 'rgba(255,255,255,0.06)';
    ctx.fillRect(ex + 12, 122, W - ex - 22, 1.5);

    const code = [
      [[['export ', '#c792ea'], ['fn ', '#82aaff'], ['mount_aura', '#ffcb6b'], ['(world: ', 'rgba(255,255,255,0.62)'], ['World', '#f5c451'], [') {', 'rgba(255,255,255,0.62)']]],
      [[['  let ', '#c792ea'], ['stage', '#ffcb6b'], [' = ', 'rgba(255,255,255,0.5)'], ['blood_xr', '#38bdf8'], ['.open(', 'rgba(255,255,255,0.62)'], ['"aura-hub"', '#2dffb3'], [')', 'rgba(255,255,255,0.62)']]],
      [[['  world', '#ffcb6b'], ['.arrange(', 'rgba(255,255,255,0.62)'], ['Carousel360', '#f5c451'], [')', 'rgba(255,255,255,0.62)']]],
      [[['  world', '#ffcb6b'], ['.lens_dim(', 'rgba(255,255,255,0.62)'], ['5', '#f78c6c'], [')  ', 'rgba(255,255,255,0.62)'], ['// full cinema blackout', 'rgba(255,255,255,0.3)']]],
      [[['  voice', '#ffcb6b'], ['.on_tool(', 'rgba(255,255,255,0.62)'], ['openai', '#38bdf8'], ['.subscription)', 'rgba(255,255,255,0.62)']]],
      [[['  neutts', '#ffcb6b'], ['.speak(', 'rgba(255,255,255,0.62)'], ['reply', '#ffcb6b'], [', .{ voice: ', 'rgba(255,255,255,0.62)'], ['Amelia', '#2dffb3'], [' })', 'rgba(255,255,255,0.62)']]],
      [[['  world', '#ffcb6b'], ['.snapshot(', 'rgba(255,255,255,0.62)'], ['"Cinema Night"', '#2dffb3'], [')', 'rgba(255,255,255,0.62)']]],
      [[['}', 'rgba(255,255,255,0.62)']]],
    ];
    code.forEach((lineParts, i) => {
      const y = 164 + i * 36;
      if (i === 3) fillRound(ctx, ex + 8, y - 24, W - ex - 20, 34, 8, 'rgba(255,255,255,0.05)');
      txt(ctx, String(i + 1), ex + 36, y, { size: 15, weight: 500, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.25)' });
      codeLine(ctx, ex + 58, y, lineParts, 19);
    });

    // Minimap.
    const mx = W - 74;
    ctx.fillStyle = 'rgba(255,255,255,0.08)';
    for (let i = 0; i < 26; i += 1) {
      const w = 8 + ((i * 13) % 28);
      ctx.fillRect(mx, 146 + i * 9, w, 3);
    }
    // Status bar.
    ctx.fillStyle = 'rgba(47,156,244,0.22)';
    ctx.fillRect(0, H - 34, W, 34);
    txt(ctx, '⑂ main*   Blood 0.0.28   UTF-8   LF', 18, H - 12, { size: 14, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.72)' });
    txt(ctx, '120 Hz · 32 PPD · Spatially yours', W - 18, H - 12, { size: 14, weight: 500, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.55)' });
  },

  notes(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#191407', '#0c0a05');
    ctx.fillStyle = radial(ctx, 90, 100, 4, 300, [
      [0, 'rgba(245,196,81,0.2)'],
      [1, 'rgba(245,196,81,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    txt(ctx, 'Spatial Notes', 32, 128, { size: 38, weight: 800, family: FONT_DISPLAY, color: '#fff7e0' });
    txt(ctx, 'TODAY · 9:44 PM · FLOATING IN 6DOF', 34, 160, { size: 14, weight: 600, family: FONT_MONO, color: rgba(appColor, 0.8), track: 1.4 });
    ctx.fillStyle = 'rgba(255,255,255,0.09)';
    ctx.fillRect(32, 178, W - 64, 1.5);
    const items = [
      ['Unlimited panels across the 70° arc', false, ''],
      ['Pin cinema hero to a 6DoF anchor', true, '01'],
      ['Record 6s sample → clone voice (.mtv)', false, ''],
      ['Save snapshot: “Cinema Night”', true, '02'],
    ];
    items.forEach(([label, done, tag], i) => {
      const y = 218 + i * 54;
      if (done) {
        fillRound(ctx, 30, y - 26, W - 60, 42, 11, 'rgba(245,196,81,0.09)');
        fillRound(ctx, 30, y - 26, 4, 42, 2, appColor);
      }
      strokeRound(ctx, 46, y - 17, 24, 24, 7, done ? appColor : 'rgba(255,255,255,0.38)', 2.2);
      if (done) {
        ctx.strokeStyle = appColor;
        ctx.lineWidth = 3;
        ctx.lineCap = 'round';
        ctx.beginPath();
        ctx.moveTo(52, y - 6);
        ctx.lineTo(57, y);
        ctx.lineTo(65, y - 11);
        ctx.stroke();
        ctx.lineCap = 'butt';
      }
      txt(ctx, label, 86, y + 1, { size: 23, weight: done ? 600 : 500, color: done ? 'rgba(255,255,255,0.92)' : 'rgba(255,255,255,0.66)', maxWidth: W - 150 - (tag ? 34 : 0) });
      if (tag) txt(ctx, tag, W - 46, y + 1, { size: 15, weight: 600, family: FONT_MONO, align: 'right', color: rgba(appColor, 0.72) });
      if (i < items.length - 1) {
        ctx.fillStyle = 'rgba(255,255,255,0.055)';
        ctx.fillRect(86, y + 22, W - 136, 1);
      }
    });
    txt(ctx, '⌘ + SPACE  ·  pinch and drag to reposition', 34, H - 28, { size: 15, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.32)' });
  },

  terminal(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#05100c', '#020706');
    ctx.fillStyle = 'rgba(45,255,179,0.05)';
    for (let y = 76; y < H; y += 4) ctx.fillRect(0, y, W, 1);
    txt(ctx, 'aura@xreal', 28, 112, { size: 18, weight: 600, family: FONT_MONO, color: appColor });
    txt(ctx, ':~/spatial', 136, 112, { size: 18, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.44)' });
    txt(ctx, '● session 0x3f2a', W - 28, 112, { size: 15, weight: 500, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.34)' });
    ctx.fillStyle = 'rgba(255,255,255,0.08)';
    ctx.fillRect(28, 126, W - 56, 1.5);

    const lines = [
      ['$ ', 'aura status', appColor],
      ['  ● ', `${world.windows.length} panels attached · ${world.mode.replace(/_/g, ' ')} · ${world.refreshHz}Hz`, '#e8fff7'],
      ['  ● ', `display 1920×1200×2 · 70° FOV · dim ${world.dimming}/5`, '#e8fff7'],
      ['  ● ', `voice ${world.voice.voiceId} · NeuTTS Mini 1 Q8_0 · 47 ms TTFA`, '#e8fff7'],
      ['  ● ', `blood xr host · wasm 99.0 KB gz · android-arm64`, '#e8fff7'],
      ['$ ', 'aura voice --listen', appColor],
      ['  ◉ ', '“Open Discord and dim the lenses to 4.”', '#38bdf8'],
      ['  ✓ ', 'tool_call open_app → discord  ·  dimming → 4', '#9fb8b0'],
      ['$ ', '', appColor],
    ];
    lines.forEach(([prompt, rest, color], i) => {
      const y = 164 + i * 33;
      txt(ctx, prompt, 28, y, { size: 20, weight: 600, family: FONT_MONO, color: color === '#e8fff7' ? 'rgba(255,255,255,0.35)' : color });
      txt(ctx, rest, 72, y, { size: 20, weight: 500, family: FONT_MONO, color, maxWidth: W - 100 });
    });
    const blink = Math.floor(t * 1.6) % 2 === 0;
    fillRound(ctx, 70, 164 + lines.length * 33 - 16, 11, 22, 2, blink ? appColor : 'rgba(45,255,179,0.15)');
  },

  gaming(ctx, W, H, t, world, win, appColor) {
    // Cockpit game feed / DP-In console.
    bodyBase(ctx, W, H, '#120a26', '#04050c');
    const horizon = (H - 76) * 0.56 + 72;
    ctx.save();
    ctx.fillStyle = radial(ctx, W * 0.5, horizon, 10, W * 0.62, [
      [0, 'rgba(56,189,248,0.36)'],
      [0.4, 'rgba(255,46,88,0.18)'],
      [1, 'rgba(4,5,12,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    // Sun / arena orb.
    circle(ctx, W * 0.5, horizon - 62, 78, 'rgba(255,46,88,0.14)');
    circle(ctx, W * 0.5, horizon - 62, 50, 'rgba(255,92,124,0.24)');
    circle(ctx, W * 0.5, horizon - 62, 24, 'rgba(255,255,255,0.24)');
    // Perspective deck grid.
    ctx.strokeStyle = 'rgba(56,189,248,0.32)';
    ctx.lineWidth = 1.5;
    for (let i = 0; i <= 10; i += 1) {
      const x = (i / 10) * W;
      line(ctx, W * 0.5 + (x - W * 0.5) * 0.16, horizon, x, H + 10);
    }
    for (let i = 1; i <= 6; i += 1) {
      const p = (i / 6) ** 2.1;
      const y = horizon + (H - horizon) * p;
      ctx.globalAlpha = 0.2 + p * 0.55;
      line(ctx, 0, y, W, y);
    }
    ctx.globalAlpha = 1;
    // Lane walls.
    fillRound(ctx, W * 0.5 - 170, horizon - 3, 340, 5, 2.5, rgba(appColor === '#66c0f4' ? '#38bdf8' : '#ff2e58', 0.75));
    // Speed streaks.
    for (let i = 0; i < 7; i += 1) {
      const phase = (t * (0.7 + i * 0.08) + i * 0.13) % 1;
      const x = W * 0.5 + (i - 3) * 78 * (0.5 + phase);
      const y = horizon + phase * (H - horizon) * 0.9;
      fillRound(ctx, x - 2, y - 16 * phase - 4, 4 + phase * 3, 20 + phase * 28, 4, rgba(i % 2 ? '#38bdf8' : '#ff2e58', 0.28 + phase * 0.35));
    }
    ctx.restore();

    // In-game HUD.
    const isDp = win.appId === 'dpin';
    txt(ctx, win.title.toUpperCase(), 28, 108, { size: 26, weight: 800, family: FONT_DISPLAY, color: '#ffffff' });
    txt(ctx, isDp ? 'DP-IN · USB-C ALT MODE · 4ms' : 'STEAM LINK · WI-FI 6E · 120Hz', 28, 132, { size: 14, weight: 600, family: FONT_MONO, color: rgba('#38bdf8', 0.85), track: 1.2 });

    if (world.gaming.fpsOverlay) {
      const fps = 116 + Math.round(3 * Math.abs(Math.sin(t * 0.7)) + Math.round(Math.sin(t * 5.1)));
      fillRound(ctx, W - 148, 92, 120, 38, 10, 'rgba(4,5,12,0.6)');
      strokeRound(ctx, W - 148, 92, 120, 38, 10, rgba('#38bdf8', 0.4), 1.2);
      txt(ctx, `${fps} FPS`, W - 88, 118, { size: 20, weight: 700, family: FONT_MONO, align: 'center', color: '#9be7ff' });
      txt(ctx, 'FRAME TIME 8.3ms', W - 28, 150, { size: 13, weight: 500, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.45)' });
    }
    if (world.gaming.lowLatencyMode) {
      fillRound(ctx, W - 196, H - 112, 168, 28, 9, 'rgba(45,255,179,0.12)');
      txt(ctx, 'X1S LOW-LATENCY', W - 112, H - 93, { size: 13, weight: 600, family: FONT_MONO, align: 'center', color: 'rgba(45,255,179,0.9)', track: 1 });
    }
    // Health + energy.
    fillRound(ctx, 28, H - 42, 190, 9, 4.5, 'rgba(255,255,255,0.14)');
    fillRound(ctx, 28, H - 42, 148, 9, 4.5, '#ff2e58');
    fillRound(ctx, 230, H - 42, 118, 9, 4.5, 'rgba(255,255,255,0.14)');
    fillRound(ctx, 230, H - 42, 84, 9, 4.5, '#38bdf8');
    txt(ctx, 'HULL 78', 28, H - 48, { size: 12, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.56)' });
    txt(ctx, 'SHIELD', 230, H - 48, { size: 12, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.56)' });

    // Gamepad indicator.
    fillRound(ctx, W - 190, H - 72, 162, 44, 14, 'rgba(4,5,12,0.62)');
    strokeRound(ctx, W - 190, H - 72, 162, 44, 14, 'rgba(255,255,255,0.16)', 1.2);
    fillRound(ctx, W - 176, H - 60, 24, 20, 8, 'rgba(56,189,248,0.5)');
    circle(ctx, W - 143, H - 50, 4, '#ffffff');
    circle(ctx, W - 160, H - 52, 2.6, '#ffffff');
    txt(ctx, 'GAMEPAD · BT 5.3', W - 40, H - 45, { size: 13, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.7)' });

    if (world.gaming.crosshairHud) {
      const cx = W * 0.5;
      const cy = horizon - 6;
      const pulse = 1 + 0.08 * Math.sin(t * 3.2);
      ctx.strokeStyle = 'rgba(56,189,248,0.9)';
      ctx.lineWidth = 2.4;
      ctx.beginPath();
      ctx.arc(cx, cy, 18 * pulse, 0, TAU);
      ctx.stroke();
      ctx.strokeStyle = 'rgba(255,255,255,0.9)';
      for (const [dx, dy] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) {
        line(ctx, cx + dx * 26, cy + dy * 26, cx + dx * 42, cy + dy * 42);
      }
      circle(ctx, cx, cy, 2.6, '#ff2e58');
    }
    if (!isDp && world.gaming.dpInEnabled) txt(ctx, 'LOCAL CAPTURE ARMED', W - 28, 108, { size: 13, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.46)', track: 1 });
  },

  bloodhunt(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#2a0713', '#060308');
    const horizon = (H - 76) * 0.63 + 72;
    ctx.fillStyle = radial(ctx, W * 0.68, horizon - 128, 8, W * 0.42, [
      [0, 'rgba(255,110,130,0.75)'],
      [0.28, 'rgba(255,46,88,0.36)'],
      [0.68, 'rgba(120,10,50,0.12)'],
      [1, 'rgba(120,10,50,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    const moonX = W * 0.68;
    const moonY = horizon - 132;
    const moonR = 58 + Math.sin(t * 1.4) * 3;
    circle(ctx, moonX, moonY, moonR, 'rgba(255,46,88,0.2)');
    circle(ctx, moonX, moonY, moonR * 0.72, 'rgba(255,92,124,0.38)');
    circle(ctx, moonX, moonY, moonR * 0.44, 'rgba(255,220,225,0.82)');

    // Crimson floor grid.
    ctx.strokeStyle = 'rgba(255,60,100,0.28)';
    ctx.lineWidth = 1.4;
    for (let i = 0; i <= 12; i += 1) {
      const x = (i / 12) * W;
      line(ctx, W * 0.5 + (x - W * 0.5) * 0.2, horizon, x, H + 10);
    }
    for (let i = 1; i <= 5; i += 1) {
      const p = (i / 5) ** 2;
      ctx.globalAlpha = 0.25 + p * 0.6;
      line(ctx, 0, horizon + (H - horizon) * p, W, horizon + (H - horizon) * p);
    }
    ctx.globalAlpha = 1;

    // Enemy spires / silhouettes.
    const spires = [
      [W * 0.22, 132, 44],
      [W * 0.4, 92, 60],
      [W * 0.55, 116, 38],
      [W * 0.83, 148, 52],
    ];
    spires.forEach(([sx, sh, sw], i) => {
      const lift = Math.sin(t * 1.6 + i * 1.2) * 4;
      ctx.fillStyle = 'rgba(8,3,10,0.86)';
      ctx.beginPath();
      ctx.moveTo(sx - sw / 2, horizon + 6);
      ctx.lineTo(sx - sw * 0.2, horizon - sh + 24 + lift);
      ctx.lineTo(sx, horizon - sh + lift);
      ctx.lineTo(sx + sw * 0.24, horizon - sh + 30 + lift);
      ctx.lineTo(sx + sw / 2, horizon + 6);
      ctx.closePath();
      ctx.fill();
      circle(ctx, sx, horizon - sh + 34 + lift, 3.4, 'rgba(255,46,88,0.95)');
      if (i === 1) circle(ctx, sx - 6, horizon - sh + 34 + lift, 3.0, 'rgba(255,46,88,0.95)');
    });

    // HUD.
    txt(ctx, 'BLOOD HUNT', 28, 116, { size: 38, weight: 800, family: FONT_DISPLAY, color: '#ffffff', track: -0.5 });
    txt(ctx, 'WAVE 07 · THE CRIMSON CHOIR', 30, 142, { size: 14, weight: 600, family: FONT_MONO, color: 'rgba(255,170,185,0.82)', track: 1.5 });
    fillRound(ctx, 28, H - 58, 230, 10, 5, 'rgba(255,255,255,0.14)');
    fillRound(ctx, 28, H - 58, 166, 10, 5, '#ff2e58');
    txt(ctx, 'VITAL 72 / 100', 28, H - 68, { size: 13, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.6)' });
    txt(ctx, '6 HOSTILES', W - 28, H - 40, { size: 14, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,190,200,0.76)' });
    txt(ctx, '26-JOINT HAND TRACKING', 28, H - 26, { size: 13, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.36)' });

    // Reticle.
    const cx = W * 0.5;
    const cy = horizon - 28;
    const r = 26 + Math.sin(t * 2.6) * 2.5;
    ctx.strokeStyle = 'rgba(255,255,255,0.86)';
    ctx.lineWidth = 2.2;
    ctx.beginPath();
    ctx.arc(cx, cy, r, 0, TAU);
    ctx.stroke();
    ctx.strokeStyle = 'rgba(255,46,88,0.95)';
    for (const [dx, dy] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) line(ctx, cx + dx * (r + 6), cy + dy * (r + 6), cx + dx * (r + 22), cy + dy * (r + 22));
    circle(ctx, cx, cy, 3, '#ff2e58');
    // Blood motes.
    for (let i = 0; i < 9; i += 1) {
      const px = ((i * 127 + 40) % W) + Math.sin(t * 0.7 + i) * 18;
      const py = 100 + ((i * 83 + t * 16) % (H - 190));
      circle(ctx, px, py, 2 + (i % 3), 'rgba(255,70,105,0.38)');
    }
  },

  veinshot(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#061524', '#040710');
    const cx = W * 0.63;
    const cy = (H - 76) * 0.5 + 72;
    ctx.fillStyle = radial(ctx, cx, cy, 10, W * 0.44, [
      [0, 'rgba(56,189,248,0.35)'],
      [0.5, 'rgba(56,189,248,0.1)'],
      [1, 'rgba(56,189,248,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    for (let i = 1; i <= 5; i += 1) {
      ctx.strokeStyle = `rgba(56,189,248,${0.16 + i * 0.07})`;
      ctx.lineWidth = i === 3 ? 3 : 1.6;
      ctx.beginPath();
      ctx.arc(cx, cy, i * 38 + Math.sin(t * 1.3 + i) * 3, 0, TAU);
      ctx.stroke();
    }
    ctx.strokeStyle = 'rgba(255,255,255,0.4)';
    ctx.lineWidth = 1.4;
    line(ctx, cx - 230, cy, cx + 230, cy);
    line(ctx, cx, cy - 210, cx, cy + 210);
    const pulse = 1 + 0.1 * Math.sin(t * 4);
    circle(ctx, cx, cy, 22 * pulse, 'rgba(255,46,88,0.9)');
    circle(ctx, cx, cy, 9, 'rgba(255,255,255,0.95)');

    // Incoming light arrows.
    for (let i = 0; i < 4; i += 1) {
      const p = (t * (0.45 + i * 0.12) + i * 0.27) % 1;
      const sx = 40 + i * 46;
      const sy = 100 + p * (H - 200);
      const tx = cx - 42;
      const ty = cy - 30 + i * 26;
      const x = lerp(sx, tx, p);
      const y = lerp(sy, ty, p);
      ctx.strokeStyle = rgba(i % 2 ? '#ff2e58' : '#38bdf8', 0.2 + p * 0.6);
      ctx.lineWidth = 3;
      line(ctx, x, y, x + 46, y - 14);
      circle(ctx, x + 46, y - 14, 4, rgba(i % 2 ? '#ff2e58' : '#38bdf8', 0.85));
    }
    txt(ctx, 'VEINSHOT', 28, 116, { size: 38, weight: 800, family: FONT_DISPLAY, color: '#ffffff', track: 1 });
    txt(ctx, 'RAIL 03 · PRISM RANGE', 30, 142, { size: 14, weight: 600, family: FONT_MONO, color: rgba('#38bdf8', 0.85), track: 1.6 });
    txt(ctx, 'SCORE', 28, H - 64, { size: 13, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.45)', track: 1.4 });
    txt(ctx, '12,480', 28, H - 28, { size: 38, weight: 800, family: FONT_DISPLAY, color: '#ffffff' });
    txt(ctx, 'COMBO ×7', W - 28, H - 34, { size: 24, weight: 700, family: FONT_MONO, align: 'right', color: 'rgba(255,92,124,0.95)' });
    txt(ctx, 'PERFECT', W - 28, H - 62, { size: 14, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.48)', track: 1.4 });
  },

  mechanicvr(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#0b1524', '#060a12');
    ctx.strokeStyle = 'rgba(56,189,248,0.07)';
    ctx.lineWidth = 1;
    for (let x = 0; x < W; x += 44) line(ctx, x, 72, x, H);
    for (let y = 72; y < H; y += 44) line(ctx, 0, y, W, y);

    // Wireframe engine gear.
    const gx = W * 0.38;
    const gy = (H - 76) * 0.52 + 72;
    const rot = t * 0.35;
    ctx.save();
    ctx.translate(gx, gy);
    ctx.rotate(rot);
    ctx.strokeStyle = 'rgba(245,196,81,0.92)';
    ctx.lineWidth = 3;
    ctx.beginPath();
    ctx.arc(0, 0, 108, 0, TAU);
    ctx.stroke();
    ctx.strokeStyle = 'rgba(245,196,81,0.45)';
    ctx.lineWidth = 2;
    ctx.beginPath();
    ctx.arc(0, 0, 72, 0, TAU);
    ctx.stroke();
    for (let i = 0; i < 12; i += 1) {
      const a = (i / 12) * TAU;
      ctx.strokeStyle = 'rgba(245,196,81,0.85)';
      ctx.lineWidth = 5;
      line(ctx, Math.cos(a) * 108, Math.sin(a) * 108, Math.cos(a) * 128, Math.sin(a) * 128);
      ctx.strokeStyle = 'rgba(56,189,248,0.5)';
      ctx.lineWidth = 2.5;
      line(ctx, Math.cos(a) * 20, Math.sin(a) * 20, Math.cos(a) * 62, Math.sin(a) * 62);
    }
    circle(ctx, 0, 0, 18, 'rgba(56,189,248,0.35)');
    ctx.strokeStyle = 'rgba(56,189,248,0.9)';
    ctx.lineWidth = 2.5;
    ctx.beginPath();
    ctx.arc(0, 0, 34, 0, TAU);
    ctx.stroke();
    ctx.restore();

    // Piston diagram right.
    const px = W * 0.7;
    const py = 150;
    strokeRound(ctx, px, py, 180, 86, 14, 'rgba(56,189,248,0.7)', 2.4);
    const stroke = 26 * Math.abs(Math.sin(t * 1.6));
    fillRound(ctx, px + 16, py + 16, 62, 54, 8, 'rgba(56,189,248,0.22)');
    ctx.strokeStyle = 'rgba(56,189,248,0.8)';
    ctx.lineWidth = 2.4;
    line(ctx, px + 78, py + 43, px + 128 + stroke, py + 43);
    circle(ctx, px + 138 + stroke, py + 43, 16, 'rgba(245,196,81,0.3)');
    txt(ctx, 'CYL 02 · TORQUE 42 Nm', px, py + 112, { size: 14, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.5)' });

    txt(ctx, 'MECHANIC VR', 28, 116, { size: 36, weight: 800, family: FONT_DISPLAY, color: '#ffffff' });
    txt(ctx, 'BAY 04 · HANDS-ON TEARDOWN', 30, 142, { size: 14, weight: 600, family: FONT_MONO, color: rgba('#f5c451', 0.85), track: 1.5 });
    // Dimension line.
    ctx.strokeStyle = 'rgba(255,255,255,0.3)';
    ctx.lineWidth = 1.5;
    line(ctx, W * 0.2, H - 38, W * 0.58, H - 38);
    line(ctx, W * 0.2, H - 46, W * 0.2, H - 30);
    line(ctx, W * 0.58, H - 46, W * 0.58, H - 30);
    txt(ctx, 'CRANKSHAFT · 640 mm', W * 0.39, H - 46, { size: 14, weight: 600, family: FONT_MONO, align: 'center', color: 'rgba(255,255,255,0.55)' });
    txt(ctx, 'TORQUE', W - 28, H - 44, { size: 13, weight: 600, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.4)' });
    txt(ctx, `${Math.round(80 + 20 * Math.sin(t * 1.6))}%`, W - 28, H - 18, { size: 22, weight: 700, family: FONT_MONO, align: 'right', color: rgba('#f5c451', 0.95) });
  },

  bloodmart(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#0b1726', '#050810');
    txt(ctx, 'BLOODMART', W / 2, 126, { size: 40, weight: 800, family: FONT_DISPLAY, align: 'center', color: '#e6f7ff', track: 4 });
    txt(ctx, 'OPEN 24/7 · AISLE 07', W / 2, 150, { size: 14, weight: 600, family: FONT_MONO, align: 'center', color: rgba('#38bdf8', 0.85), track: 2 });
    // Awning stripes.
    ctx.save();
    ctx.beginPath();
    ctx.rect(26, 166, W - 52, 34);
    ctx.clip();
    for (let i = 0; i < 22; i += 1) {
      ctx.fillStyle = i % 2 === 0 ? 'rgba(255,46,88,0.82)' : 'rgba(245,244,240,0.82)';
      ctx.fillRect(26 + i * 44, 166, 44, 34);
    }
    ctx.restore();
    fillRound(ctx, 26, 200, W - 52, 6, 3, 'rgba(0,0,0,0.35)');

    // Shelves with products.
    const shelfY = [288, 396, 504];
    const colors = ['#ff2e58', '#38bdf8', '#f5c451', '#a78bfa', '#2dffb3', '#ffb347', '#ff8aa3', '#7dd3fc'];
    shelfY.forEach((sy, row) => {
      if (sy > H - 90) return;
      for (let i = 0; i < 10; i += 1) {
        const bw = 44 + ((i * 17 + row * 11) % 22);
        const bh = 52 + ((i * 23 + row * 19) % 28);
        const bx = 40 + i * ((W - 80) / 10) + (i % 2) * 4;
        const color = colors[(i + row * 3) % colors.length];
        fillRound(ctx, bx, sy - bh, bw, bh, 8, rgba(color, 0.82));
        fillRound(ctx, bx + 6, sy - bh + 8, bw - 12, 14, 4, 'rgba(5,5,10,0.55)');
        txt(ctx, String.fromCharCode(65 + ((i * 7 + row * 5) % 26)), bx + bw / 2, sy - bh + 52, { size: 15, weight: 800, family: FONT_MONO, align: 'center', color: 'rgba(255,255,255,0.85)' });
      }
      fillRound(ctx, 26, sy, W - 52, 8, 4, 'rgba(255,255,255,0.18)');
      txt(ctx, ['SNACKS · ODDITIES', 'TONICS · TINCTURES', 'NIGHT SHIFT GOODS'][row] || 'AISLE', 30, sy + 28, { size: 13, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.36)', track: 1.3 });
    });
    fillRound(ctx, W - 190, H - 64, 160, 42, 14, 'rgba(255,46,88,0.2)');
    strokeRound(ctx, W - 190, H - 64, 160, 42, 14, 'rgba(255,46,88,0.6)', 1.4);
    txt(ctx, 'CART · 7 ITEMS', W - 110, H - 37, { size: 15, weight: 700, family: FONT_MONO, align: 'center', color: '#ffd3dc' });
    txt(ctx, `SHIFT 03:12 ${Math.floor(t * 2) % 2 ? '·' : ' '}`, 30, H - 36, { size: 14, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.4)' });
  },

  holdmybeer(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#2a1808', '#0e0804');
    ctx.fillStyle = radial(ctx, W * 0.68, (H - 76) * 0.45 + 72, 10, 330, [
      [0, 'rgba(255,179,71,0.34)'],
      [0.5, 'rgba(255,140,40,0.1)'],
      [1, 'rgba(255,140,40,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);

    // Wobbling beer mug.
    const mx = W * 0.66;
    const my = (H - 76) * 0.5 + 86;
    ctx.save();
    ctx.translate(mx, my);
    ctx.rotate(Math.sin(t * 1.7) * 0.07);
    // Handle.
    ctx.strokeStyle = 'rgba(255,205,130,0.85)';
    ctx.lineWidth = 20;
    ctx.beginPath();
    ctx.arc(92, 14, 50, -1.25, 1.25);
    ctx.stroke();
    // Glass.
    ctx.fillStyle = grad(ctx, -86, 0, 86, 0, [
      [0, 'rgba(255,210,120,0.92)'],
      [0.5, 'rgba(255,152,40,0.9)'],
      [1, 'rgba(170,82,18,0.92)'],
    ]);
    rr(ctx, -84, -88, 168, 196, 24);
    ctx.fill();
    ctx.strokeStyle = 'rgba(255,240,210,0.75)';
    ctx.lineWidth = 4;
    rr(ctx, -84, -88, 168, 196, 24);
    ctx.stroke();
    // Highlight stripe.
    fillRound(ctx, -64, -66, 14, 148, 7, 'rgba(255,255,255,0.28)');
    // Foam.
    for (let i = 0; i < 7; i += 1) {
      const fx = -76 + i * 25;
      const fy = -96 - (i % 2) * 12 + Math.sin(t * 2 + i) * 2;
      circle(ctx, fx, fy, 24 + (i % 3) * 4, 'rgba(255,247,228,0.94)');
    }
    // Bubbles.
    for (let i = 0; i < 8; i += 1) {
      const p = (t * (0.16 + i * 0.025) + i * 0.13) % 1;
      circle(ctx, -44 + (i * 29) % 100, 92 - p * 150, 3 + (i % 3), 'rgba(255,255,255,0.34)');
    }
    ctx.restore();

    txt(ctx, 'HOLD MY BEER', 28, 118, { size: 40, weight: 800, family: FONT_DISPLAY, color: '#fff3da', maxWidth: W * 0.58 });
    txt(ctx, 'ROUND 03 · THE WOBBLE', 30, 146, { size: 14, weight: 600, family: FONT_MONO, color: rgba('#ffb347', 0.86), track: 1.5 });
    txt(ctx, 'STABILITY', 30, H - 118, { size: 13, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.46)', track: 1.4 });
    txt(ctx, `${Math.round(78 + 9 * Math.sin(t * 1.7))}%`, 30, H - 70, { size: 46, weight: 800, family: FONT_DISPLAY, color: '#ffb347' });
    fillRound(ctx, 30, H - 54, 240, 10, 5, 'rgba(255,255,255,0.14)');
    fillRound(ctx, 30, H - 54, 190 + Math.sin(t * 1.7) * 14, 10, 5, '#ffb347');
    txt(ctx, 'ONE MORE ROUND · BARE-HAND PHYSICS', 30, H - 24, { size: 13, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.34)' });
  },

  interior(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#130f24', '#080711');
    // Blueprint grid.
    ctx.strokeStyle = 'rgba(167,139,250,0.08)';
    ctx.lineWidth = 1;
    for (let x = 28; x < W; x += 42) line(ctx, x, 76, x, H);
    for (let y = 96; y < H; y += 42) line(ctx, 0, y, W, y);

    txt(ctx, 'INTERIOR DESIGNER VR', 28, 114, { size: 34, weight: 800, family: FONT_DISPLAY, color: '#ffffff' });
    txt(ctx, 'LIVING ROOM 01 · SCANDI NOIR · 4.2 × 5.8m', 30, 140, { size: 14, weight: 600, family: FONT_MONO, color: rgba('#a78bfa', 0.9), track: 1.3 });

    // Room elevation wireframe.
    const floorY = H - 78;
    const leftX = 70;
    const rightX = W * 0.68;
    ctx.strokeStyle = 'rgba(196,181,253,0.55)';
    ctx.lineWidth = 2.4;
    ctx.strokeRect(leftX, 186, rightX - leftX, floorY - 186);
    line(ctx, 30, floorY, W - 30, floorY);

    // Sofa.
    strokeRound(ctx, 108, floorY - 150, 270, 96, 22, 'rgba(167,139,250,0.92)', 3);
    strokeRound(ctx, 124, floorY - 172, 238, 54, 18, 'rgba(167,139,250,0.72)', 2.4);
    line(ctx, 198, floorY - 152, 198, floorY - 58);
    line(ctx, 288, floorY - 152, 288, floorY - 58);
    fillRound(ctx, 116, floorY - 58, 18, 58, 5, 'rgba(167,139,250,0.35)');
    fillRound(ctx, 352, floorY - 58, 18, 58, 5, 'rgba(167,139,250,0.35)');
    // Coffee table.
    strokeRound(ctx, 230, floorY - 44, 150, 18, 8, 'rgba(245,196,81,0.9)', 2.6);
    line(ctx, 250, floorY - 26, 250, floorY);
    line(ctx, 360, floorY - 26, 360, floorY);
    // Arc lamp.
    ctx.strokeStyle = 'rgba(56,189,248,0.88)';
    ctx.lineWidth = 2.8;
    ctx.beginPath();
    ctx.moveTo(470, floorY);
    ctx.lineTo(470, 250);
    ctx.quadraticCurveTo(470, 188, 408, 188);
    ctx.stroke();
    ctx.beginPath();
    ctx.moveTo(382, 218);
    ctx.lineTo(408, 184);
    ctx.lineTo(434, 218);
    ctx.closePath();
    ctx.stroke();
    fillRound(ctx, 446, floorY - 8, 48, 8, 4, 'rgba(56,189,248,0.4)');
    // Rug.
    ctx.strokeStyle = 'rgba(255,255,255,0.26)';
    ctx.lineWidth = 2;
    ctx.beginPath();
    ctx.ellipse(276, floorY + 4, 195, 20, 0, 0, TAU);
    ctx.stroke();

    // Palette + inspector panel right.
    const ix = W * 0.72;
    fillRound(ctx, ix, 186, W - ix - 28, 200, 16, 'rgba(255,255,255,0.05)');
    strokeRound(ctx, ix, 186, W - ix - 28, 200, 16, 'rgba(255,255,255,0.1)', 1.2);
    txt(ctx, 'MATERIAL PALETTE', ix + 16, 212, { size: 12, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.45)', track: 1.2 });
    const swatches = ['#a78bfa', '#38bdf8', '#ff2e58', '#f5c451', '#2dffb3', '#f4f6fb'];
    swatches.forEach((color, i) => {
      const sx = ix + 16 + (i % 3) * 52;
      const sy = 226 + Math.floor(i / 3) * 52;
      fillRound(ctx, sx, sy, 42, 42, 12, color);
      if (i === 0) strokeRound(ctx, sx - 3, sy - 3, 48, 48, 14, '#ffffff', 2);
    });
    txt(ctx, 'LIVE 6DoF PREVIEW', ix + 16, 344, { size: 12, weight: 600, family: FONT_MONO, color: rgba('#2dffb3', 0.85), track: 1.2 });
    txt(ctx, 'Drag furniture with', ix + 16, 366, { size: 17, weight: 500, color: 'rgba(255,255,255,0.68)', maxWidth: W - ix - 56 });
    txt(ctx, 'two hands to reflow.', ix + 16, 390, { size: 17, weight: 500, color: 'rgba(255,255,255,0.68)', maxWidth: W - ix - 56 });

    txt(ctx, 'SOFA 2.4m', 158, floorY - 182, { size: 13, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.55)' });
    txt(ctx, 'ARC LAMP', 458, 232, { size: 13, weight: 600, family: FONT_MONO, color: 'rgba(56,189,248,0.72)' });
    txt(ctx, 'RUG 3×4', 232, floorY + 2, { size: 12, weight: 500, family: FONT_MONO, color: 'rgba(255,255,255,0.36)' });
  },

  velour(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#1a0c17', '#09050c');
    ctx.fillStyle = radial(ctx, W * 0.62, 180, 10, 380, [
      [0, 'rgba(255,138,163,0.28)'],
      [0.5, 'rgba(167,139,250,0.1)'],
      [1, 'rgba(255,138,163,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);

    // Flowing hair strands.
    const colors = ['#ff8aa3', '#f5c451', '#a78bfa', '#38bdf8', '#ff5b7c', '#ffe7ea'];
    for (let i = 0; i < 9; i += 1) {
      const phase = t * 0.7 + i * 0.5;
      ctx.strokeStyle = rgba(colors[i % colors.length], 0.62 - i * 0.03);
      ctx.lineWidth = 7 - (i % 4) * 1.3;
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(150 + i * 22, 92);
      ctx.bezierCurveTo(
        80 + i * 16 + Math.sin(phase) * 36,
        190,
        W * 0.66 + Math.cos(phase * 0.8) * 52 + i * 8,
        220 + i * 8,
        W * 0.56 + i * 22 + Math.sin(phase * 0.6) * 32,
        H - 104 - (i % 3) * 16,
      );
      ctx.stroke();
    }
    ctx.lineCap = 'butt';

    txt(ctx, 'VELOUR', 30, 116, { size: 44, weight: 800, family: FONT_DISPLAY, color: '#fff0f4', track: 2 });
    txt(ctx, 'HAIR STUDIO · COLLECTION 04 · SILK WAVE', 32, 144, { size: 14, weight: 600, family: FONT_MONO, color: rgba('#ff8aa3', 0.88), track: 1.4 });
    txt(ctx, 'Sculpt volume with your hands.', 32, H - 112, { size: 20, weight: 500, color: 'rgba(255,255,255,0.68)', maxWidth: 420 });

    // Colour swatches.
    const swatches = ['#ff8aa3', '#f5c451', '#a78bfa', '#38bdf8', '#f4f6fb'];
    swatches.forEach((color, i) => {
      const sx = 32 + i * 42;
      const sy = H - 86;
      circle(ctx, sx + 14, sy + 14, 16, color);
      if (i === 0) {
        ctx.strokeStyle = '#ffffff';
        ctx.lineWidth = 2.2;
        ctx.beginPath();
        ctx.arc(sx + 14, sy + 14, 21, 0, TAU);
        ctx.stroke();
      }
    });
    txt(ctx, 'LIVE PREVIEW · 8K STRANDS', 32, H - 24, { size: 13, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.4)', track: 1.2 });
  },

  aurahub(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, '#151033', '#05060d');
    const cx = W * 0.5;
    const cy = (H - 76) * 0.52 + 72;
    ctx.fillStyle = radial(ctx, cx, cy, 8, W * 0.42, [
      [0, 'rgba(196,181,253,0.46)'],
      [0.35, 'rgba(56,189,248,0.18)'],
      [1, 'rgba(56,189,248,0)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    for (let i = 4; i >= 1; i -= 1) {
      ctx.save();
      ctx.translate(cx, cy);
      ctx.rotate(t * 0.16 * (i % 2 ? 1 : -1) + i * 0.4);
      ctx.strokeStyle = rgba(i % 2 ? '#c4b5fd' : '#38bdf8', 0.2 + i * 0.11);
      ctx.lineWidth = i === 4 ? 3 : 1.8;
      ctx.beginPath();
      ctx.ellipse(0, 0, i * 46 + 40, i * 14 + 12, 0, 0, TAU);
      ctx.stroke();
      ctx.restore();
    }
    const coreR = 44 + Math.sin(t * 1.8) * 4;
    circle(ctx, cx, cy, coreR + 22, 'rgba(196,181,253,0.16)');
    circle(ctx, cx, cy, coreR, 'rgba(196,181,253,0.82)');
    circle(ctx, cx, cy, coreR * 0.5, 'rgba(255,255,255,0.9)');

    // Orbiting world tiles.
    const tiles = [['BH', '#ff2e58'], ['VE', '#38bdf8'], ['MV', '#f5c451']];
    tiles.forEach(([mono, color], i) => {
      const a = t * 0.5 + (i / tiles.length) * TAU;
      const ox = cx + Math.cos(a) * 236;
      const oy = cy + Math.sin(a) * 88;
      const front = Math.sin(a) > 0;
      fillRound(ctx, ox - 32, oy - 22, 64, 44, 12, front ? rgba(color, 0.9) : rgba(color, 0.35));
      txt(ctx, mono, ox, oy + 6, { size: 18, weight: 800, family: FONT_MONO, align: 'center', color: front ? '#07070f' : 'rgba(255,255,255,0.6)' });
    });

    txt(ctx, 'AURA HUB', 30, 116, { size: 36, weight: 800, family: FONT_DISPLAY, color: '#ffffff', track: 2 });
    txt(ctx, 'BLOOD XR ORBITAL FOYER · SELECT A WORLD', 32, 142, { size: 14, weight: 600, family: FONT_MONO, color: rgba('#c4b5fd', 0.86), track: 1.4 });
    txt(ctx, 'every Blood XR world, one orbit away', W / 2, H - 28, { size: 16, weight: 500, align: 'center', color: 'rgba(255,255,255,0.45)' });
  },

  generic(ctx, W, H, t, world, win, appColor) {
    bodyBase(ctx, W, H, rgba(appColor, 0.22), '#05060c');
    ctx.fillStyle = grad(ctx, 0, 72, W, H, [
      [0, 'rgba(8,10,18,0.25)'],
      [1, 'rgba(4,5,10,0.78)'],
    ]);
    ctx.fillRect(0, 72, W, H - 72);
    const cx = 120;
    const cy = 186;
    circle(ctx, cx, cy, 54, rgba(appColor, 0.9));
    txt(ctx, win.monogram || 'AP', cx, cy + 13, { size: 32, weight: 800, family: FONT_MONO, align: 'center', color: '#06070e' });
    txt(ctx, win.title, 200, 172, { size: 38, weight: 800, family: FONT_DISPLAY, color: '#ffffff', maxWidth: W - 240 });
    txt(ctx, (win.url || 'ANDROID APP · FLOATING PANEL').toUpperCase(), 202, 206, { size: 15, weight: 600, family: FONT_MONO, color: rgba(appColor, 0.85), track: 1.2 });
    drawBars(ctx, 68, 286, [W - 136, W - 220, W - 300, W - 176], { h: 15, gap: 22, maxW: W - 136, color: 'rgba(255,255,255,0.14)', accent: rgba(appColor, 0.5) });
    for (let i = 0; i < 3; i += 1) {
      const tx = 68 + i * ((W - 136) / 3);
      fillRound(ctx, tx, H - 116, (W - 136) / 3 - 16, 56, 12, 'rgba(255,255,255,0.06)');
      txt(ctx, ['SPATIAL', 'FLOATING', 'LIVE'][i], tx + 16, H - 82, { size: 16, weight: 600, family: FONT_MONO, color: 'rgba(255,255,255,0.55)' });
    }
  },
};

function drawAppBody(ctx, screen, W, H, t, world, win, appColor) {
  const drawer = BODY_DRAWERS[screen] || BODY_DRAWERS.generic;
  ctx.save();
  // Everything below is authored in a 1000 × (1000 / aspect) design space.
  drawer(ctx, W, H, t, world, win, appColor);
  ctx.restore();
}

// ── Renderer ────────────────────────────────────────────────────────────────

export class SpatialRenderer {
  constructor(canvas, options = {}) {
    this.canvas = canvas;
    this.ctx = canvas.getContext('2d', { alpha: false });
    this.compact = Boolean(options.compact);
    this.dprCap = options.dprCap ?? (this.compact ? 1.75 : 2);
    this.width = 0;
    this.height = 0;
    this.dpr = 1;
    this.smooth = new Map();
    this.hits = { windows: [], parked: [] };
    this.lastFocal = 1;
    this.lastCamera = { yaw: 0, pitch: 0 };
    this.prevTime = 0;
    this.frame = 0;
    this._onContextLost = (event) => event.preventDefault();
    canvas.addEventListener('contextlost', this._onContextLost);
  }

  destroy() {
    this.canvas.removeEventListener('contextlost', this._onContextLost);
  }

  resize() {
    const canvas = this.canvas;
    const rect = canvas.getBoundingClientRect();
    const cssW = Math.max(1, Math.round(rect.width || canvas.clientWidth || 640));
    const cssH = Math.max(1, Math.round(rect.height || canvas.clientHeight || 400));
    const dpr = Math.min(window.devicePixelRatio || 1, this.dprCap) * (this.quality ?? 1);
    const pxW = Math.round(cssW * dpr);
    const pxH = Math.round(cssH * dpr);
    if (canvas.width !== pxW || canvas.height !== pxH) {
      canvas.width = pxW;
      canvas.height = pxH;
    }
    this.width = cssW;
    this.height = cssH;
    this.dpr = dpr;
    return { width: cssW, height: cssH, dpr };
  }

  // ── Projection ────────────────────────────────────────────────────────────

  project(x, y, z, cam, focal, W, H) {
    const cy = Math.cos(cam.yaw);
    const sy = Math.sin(cam.yaw);
    const x1 = x * cy - z * sy;
    const z1 = x * sy + z * cy;
    const cp = Math.cos(cam.pitch);
    const sp = Math.sin(cam.pitch);
    const y1 = y * cp - z1 * sp;
    const z2 = y * sp + z1 * cp;
    if (z2 <= 0.16) return null;
    return { x: W / 2 + (x1 / z2) * focal, y: H / 2 - (y1 / z2) * focal, z: z2 };
  }

  smoothWindow(win, dt, firstFrame) {
    const target = { x: win.x, y: win.y, z: win.z, w: win.w, h: win.h, aspect: win.aspect, curve: win.curve, alpha: win.parked ? 0 : 1 };
    let state = this.smooth.get(win.id);
    if (!state) {
      state = { ...target, alpha: firstFrame ? target.alpha : 0 };
      if (!firstFrame) {
        state.w = target.w * 0.82;
        state.h = target.h * 0.82;
      }
      this.smooth.set(win.id, state);
      return state;
    }
    if (dt <= 0) return state;
    const k = 1 - Math.exp(-dt * 11);
    const ka = 1 - Math.exp(-dt * 14);
    state.x = lerp(state.x, target.x, k);
    state.y = lerp(state.y, target.y, k);
    state.z = lerp(state.z, target.z, k);
    state.w = lerp(state.w, target.w, k);
    state.h = lerp(state.h, target.h, k);
    state.curve = lerp(state.curve, target.curve, k);
    state.aspect = target.aspect;
    state.alpha = lerp(state.alpha, target.alpha, ka);
    return state;
  }

  // ── Main render ───────────────────────────────────────────────────────────

  /**
   * @param {import('./world.js').SpatialWorld} world
   * @param {{yaw:number,pitch:number}} camera
   * @param {number} timeSec
   * @param {{hoverId?:string|null, hoverParkedId?:string|null, flash?:number, tool?:string, pointer?:{x:number,y:number,inside:boolean}, reducedMotion?:boolean}} fx
   */
  render(world, camera, timeSec, fx = {}) {
    // Adaptive internal resolution: keep huge "unlimited apps" walls smooth on the CPU rasteriser.
    const windowCount = world.windows.length;
    this.quality = this.compact ? 1 : windowCount > 28 ? 0.66 : windowCount > 18 ? 0.8 : 1;
    const { width: W, height: H } = this.resize();
    const ctx = this.ctx;
    if (!ctx || W < 2 || H < 2) return;

    const dt = this.prevTime ? clamp(timeSec - this.prevTime, 0, 0.08) : 0.016;
    this.prevTime = timeSec;
    const firstFrame = this.frame === 0;
    this.frame += 1;

    const theme = THEMES[world.theme] || THEMES.blood_crimson;
    const palette = theme;
    const halfFov = (63 * Math.PI) / 360; // ~63° horizontal from a 70° diagonal lens at 16:9
    // Portrait / squarer canvases keep the optical centre sharp by narrowing the effective FOV slightly.
    const aspectBoost = W / H < 1.25 ? Math.min(1.38, 1.25 / (W / H)) : 1;
    const focal = (W / 2 / Math.tan(halfFov)) * aspectBoost;
    this.lastFocal = focal;
    this.lastCamera = { yaw: camera.yaw, pitch: camera.pitch };
    const cam = { yaw: camera.yaw, pitch: camera.pitch };
    const t = timeSec;

    // Prune smoothing state for removed windows.
    for (const id of [...this.smooth.keys()]) {
      if (!world.windows.some((win) => win.id === id)) this.smooth.delete(id);
    }

    ctx.setTransform(this.dpr, 0, 0, this.dpr, 0, 0);
    ctx.globalAlpha = 1;
    ctx.globalCompositeOperation = 'source-over';
    ctx.fillStyle = '#05050a';
    ctx.fillRect(0, 0, W, H);

    // 1. Simulated real-world room behind additive optics, darkened by electrochromic dimming.
    //    Cached to an offscreen layer: only re-rasterised when size, dimming or theme changes.
    const roomLayer = this._roomLayer(world, W, H, this.dpr);
    if (roomLayer) {
      const pad = 44;
      const shiftX = clamp(-Math.sin(cam.yaw) * W * 0.28, -pad + 6, pad - 6);
      const shiftY = clamp(Math.sin(cam.pitch) * H * 0.28, -pad + 6, pad - 6);
      ctx.drawImage(roomLayer.canvas, -pad + shiftX, -pad + shiftY, W + pad * 2, H + pad * 2);
    } else {
      this.drawRoom(ctx, world, cam, W, H, t, palette);
    }

    // 2. Blood XR backdrop when a launched world is running in Full Space immersion.
    if (world.xr.worldId && world.xr.immersive) {
      this.drawXrBackdrop(ctx, world, cam, W, H, t, palette, focal);
    }

    // 3. Panels.
    const visuals = [];
    for (const win of world.windows) {
      const state = this.smoothWindow(win, dt, firstFrame);
      if (state.alpha < 0.015 || win.parked) continue;
      const rotZ = state.x * Math.sin(cam.yaw) + state.z * Math.cos(cam.yaw);
      visuals.push({ win, state, rotZ });
    }
    visuals.sort((a, b) => {
      const af = a.win.id === world.focusId ? 1 : 0;
      const bf = b.win.id === world.focusId ? 1 : 0;
      if (af !== bf) return af - bf; // focused panel draws last (on top)
      return b.rotZ - a.rotZ;
    });

    const windowHits = [];
    for (const item of visuals) {
      const hit = this.drawPanel(ctx, world, item.win, item.state, cam, focal, W, H, t, palette, fx);
      if (hit) windowHits.push(hit);
    }

    // 4. Parked-panel orbital dock cards.
    const parkedLayer = this.drawParked(ctx, world, W, H, fx, palette);
    this.hits = { windows: windowHits, parked: parkedLayer };

    // 5. Hand rays + tool cursor.
    this.drawHands(ctx, world, windowHits, W, H, t, palette, fx);

    // 6. Capture flash.
    if (fx.flash && fx.flash > 0.005) {
      const flash = clamp(fx.flash, 0, 1);
      ctx.fillStyle = `rgba(255, 246, 248, ${flash * 0.72})`;
      ctx.fillRect(0, 0, W, H);
      ctx.fillStyle = `rgba(255, 46, 88, ${flash * 0.18})`;
      ctx.fillRect(0, 0, W, H);
    }

    // 7. Cinematic lens vignette (cached offscreen gradient).
    const vignette = this._vignetteLayer(W, H, this.dpr);
    if (vignette) ctx.drawImage(vignette, 0, 0, W, H);
    else {
      const gradient = radial(ctx, W / 2, H / 2, Math.min(W, H) * 0.32, Math.max(W, H) * 0.72, [
        [0, 'rgba(0,0,0,0)'],
        [1, 'rgba(0,0,0,0.42)'],
      ]);
      ctx.fillStyle = gradient;
      ctx.fillRect(0, 0, W, H);
    }
  }

  _roomLayer(world, W, H, dpr) {
    if (typeof document === 'undefined') return null;
    const key = `${W}x${H}@${dpr.toFixed(2)}|${world.dimming}|${world.theme}`;
    if (this._roomCache && this._roomCache.key === key) return this._roomCache;
    const pad = 44;
    const cw = Math.max(2, Math.round((W + pad * 2) * dpr));
    const ch = Math.max(2, Math.round((H + pad * 2) * dpr));
    const layer = this._roomCache?.canvas || document.createElement('canvas');
    layer.width = cw;
    layer.height = ch;
    const lctx = layer.getContext('2d');
    if (!lctx) return null;
    lctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    lctx.clearRect(0, 0, W + pad * 2, H + pad * 2);
    const theme = THEMES[world.theme] || THEMES.blood_crimson;
    this.drawRoom(lctx, world, { yaw: 0, pitch: 0 }, W + pad * 2, H + pad * 2, 0, theme);
    this._roomCache = { key, canvas: layer };
    return this._roomCache;
  }

  _vignetteLayer(W, H, dpr) {
    if (typeof document === 'undefined') return null;
    const key = `${W}x${H}@${dpr.toFixed(2)}`;
    if (this._vignetteCache && this._vignetteCache.key === key) return this._vignetteCache.canvas;
    const layer = this._vignetteCache?.canvas || document.createElement('canvas');
    layer.width = Math.max(2, Math.round(W * dpr));
    layer.height = Math.max(2, Math.round(H * dpr));
    const lctx = layer.getContext('2d');
    if (!lctx) return null;
    lctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    lctx.clearRect(0, 0, W, H);
    const gradient = radial(lctx, W / 2, H / 2, Math.min(W, H) * 0.32, Math.max(W, H) * 0.72, [
      [0, 'rgba(0,0,0,0)'],
      [1, 'rgba(0,0,0,0.42)'],
    ]);
    lctx.fillStyle = gradient;
    lctx.fillRect(0, 0, W, H);
    this._vignetteCache = { key, canvas: layer };
    return layer;
  }

  // ── Passthrough room ──────────────────────────────────────────────────────

  drawRoom(ctx, world, cam, W, H, t, palette) {
    const dim = clamp(world.dimming, 0, 5);
    const B = [1, 0.82, 0.62, 0.43, 0.22, 0.055][Math.round(dim)];
    if (B <= 0.01) return;
    const ox = -Math.sin(cam.yaw) * W * 0.42;
    const oy = Math.sin(cam.pitch) * H * 0.42;
    ctx.save();

    // Wall + floor wash.
    ctx.fillStyle = grad(ctx, 0, 0, 0, H, [
      [0, `rgba(132, 154, 190, ${0.58 * B})`],
      [0.42, `rgba(96, 104, 132, ${0.5 * B})`],
      [0.62, `rgba(128, 102, 96, ${0.46 * B})`],
      [0.64, `rgba(46, 36, 38, ${0.62 * B})`],
      [1, `rgba(22, 18, 26, ${0.72 * B})`],
    ]);
    ctx.fillRect(0, 0, W, H);

    // Large daylight window on the left/centre.
    const wx = W * 0.08 + ox * 0.35;
    const wy = H * 0.1 + oy * 0.2;
    const ww = W * 0.44;
    const wh = H * 0.54;
    ctx.save();
    rr(ctx, wx, wy, ww, wh, 22);
    ctx.clip();
    ctx.fillStyle = grad(ctx, 0, wy, 0, wy + wh, [
      [0, `rgba(140, 196, 255, ${0.92 * B})`],
      [0.55, `rgba(190, 224, 252, ${0.9 * B})`],
      [0.82, `rgba(255, 218, 188, ${0.88 * B})`],
      [1, `rgba(255, 176, 132, ${0.82 * B})`],
    ]);
    ctx.fillRect(wx, wy, ww, wh);
    // Sun bloom.
    ctx.fillStyle = radial(ctx, wx + ww * 0.68, wy + wh * 0.56, 4, ww * 0.5, [
      [0, `rgba(255, 246, 220, ${0.95 * B})`],
      [0.22, `rgba(255, 224, 176, ${0.6 * B})`],
      [1, `rgba(255, 200, 160, 0)`],
    ]);
    ctx.fillRect(wx, wy, ww, wh);
    // Skyline outside.
    for (let i = 0; i < 13; i += 1) {
      const bw = 20 + ((i * 29) % 34);
      const bh = 34 + ((i * 47) % 96);
      const bx = wx + i * (ww / 13) + 4;
      const by = wy + wh - bh;
      ctx.fillStyle = `rgba(58, 60, 92, ${0.5 * B})`;
      ctx.fillRect(bx, by, bw, bh + 8);
    }
    // Mullions.
    ctx.fillStyle = `rgba(22, 22, 36, ${0.7 * B})`;
    ctx.fillRect(wx + ww / 2 - 5, wy, 10, wh);
    ctx.fillRect(wx, wy + wh * 0.46, ww, 8);
    ctx.restore();
    rr(ctx, wx, wy, ww, wh, 22);
    ctx.strokeStyle = `rgba(245, 236, 228, ${0.5 * B})`;
    ctx.lineWidth = 8;
    ctx.stroke();

    // Warm arc lamp on the right.
    const lx = W * 0.84 + ox * 0.55;
    const ly = H * 0.16 + oy * 0.3;
    ctx.fillStyle = radial(ctx, lx, ly + H * 0.16, 8, W * 0.3, [
      [0, `rgba(255, 196, 118, ${0.62 * B})`],
      [0.34, `rgba(255, 160, 84, ${0.26 * B})`],
      [1, `rgba(255, 150, 70, 0)`],
    ]);
    ctx.fillRect(lx - W * 0.34, ly - 20, W * 0.68, H * 0.9);
    ctx.strokeStyle = `rgba(32, 28, 30, ${0.8 * B})`;
    ctx.lineWidth = 6;
    ctx.beginPath();
    ctx.moveTo(lx + 26, H * 0.7);
    ctx.lineTo(lx + 26, ly + 44);
    ctx.quadraticCurveTo(lx + 26, ly + 6, lx - 24, ly + 6);
    ctx.stroke();
    // Lamp shade.
    ctx.fillStyle = `rgba(255, 206, 140, ${0.88 * B})`;
    ctx.beginPath();
    ctx.moveTo(lx - 62, ly + 42);
    ctx.lineTo(lx - 30, ly - 4);
    ctx.lineTo(lx + 14, ly + 34);
    ctx.closePath();
    ctx.fill();

    // Plant silhouette bottom-left.
    const px = W * 0.035 + ox * 0.7;
    const py = H * 0.82 + oy * 0.5;
    ctx.strokeStyle = `rgba(16, 36, 30, ${0.82 * B})`;
    ctx.lineWidth = 5;
    for (let i = 0; i < 6; i += 1) {
      const a = -2.5 + i * 0.42 + Math.sin(t * 0.5 + i) * 0.02;
      const len = 70 + (i % 3) * 26;
      ctx.beginPath();
      ctx.moveTo(px, py);
      ctx.quadraticCurveTo(px + Math.cos(a) * len * 0.5, py + Math.sin(a) * len * 0.7, px + Math.cos(a) * len, py + Math.sin(a) * len * 0.9);
      ctx.stroke();
    }
    fillRound(ctx, px - 32, py - 8, 64, 56, 10, `rgba(34, 28, 32, ${0.85 * B})`);

    // Desk + monitor silhouette bottom-right.
    const dx = W * 0.6 + ox * 0.5;
    const dy = H * 0.74 + oy * 0.4;
    fillRound(ctx, dx, dy + 42, W * 0.32, 14, 7, `rgba(18, 16, 22, ${0.82 * B})`);
    fillRound(ctx, dx + W * 0.06, dy - 18, W * 0.16, H * 0.2, 8, `rgba(14, 16, 26, ${0.84 * B})`);
    fillRound(ctx, dx + W * 0.06 + 8, dy - 10, W * 0.16 - 16, H * 0.2 - 16, 5, `rgba(40, 58, 88, ${0.5 * B})`);
    fillRound(ctx, dx + W * 0.15, dy + 24, 28, 22, 4, `rgba(18, 16, 22, ${0.82 * B})`);

    // Ceiling cove light strips.
    ctx.fillStyle = grad(ctx, 0, 0, W, 0, [
      [0, `rgba(255, 228, 200, 0)`],
      [0.35, `rgba(255, 232, 208, ${0.5 * B})`],
      [0.65, `rgba(255, 232, 208, ${0.5 * B})`],
      [1, `rgba(255, 228, 200, 0)`],
    ]);
    ctx.fillRect(0, H * 0.045, W, 7);

    ctx.restore();
  }

  // ── Blood XR backdrop ─────────────────────────────────────────────────────

  drawXrBackdrop(ctx, world, cam, W, H, t, palette, focal) {
    const xr = world.xr;
    const accent = xr.accentColorHex || palette.primary;
    const secondary = palette.secondary;
    const grid = clamp(xr.gridIntensity, 0, 1);
    const vpx = W / 2 - cam.yaw * W * 0.42;
    const vpy = H * 0.6 + cam.pitch * H * 0.5;
    const dimming = clamp(world.dimming, 0, 5);

    ctx.save();
    // Sink the passthrough room beneath the world while keeping it additively present.
    ctx.fillStyle = `rgba(4, 5, 12, ${0.46 + 0.06 * grid})`;
    ctx.fillRect(0, 0, W, H);

    // Sky gradient.
    ctx.fillStyle = grad(ctx, 0, 0, 0, vpy + 40, [
      [0, rgba(accent, 0.3)],
      [0.5, 'rgba(10, 8, 26, 0.55)'],
      [1, rgba(secondary, 0.12)],
    ]);
    ctx.fillRect(0, 0, W, vpy + 40);

    ctx.globalCompositeOperation = 'lighter';

    // Backdrop-specific focal set pieces.
    if (xr.backdrop === 'crimson_nebula') {
      const blobs = [
        [0.3 + Math.sin(t * 0.11) * 0.04, 0.34, 0.55, accent, 0.36],
        [0.72, 0.38 + Math.cos(t * 0.09) * 0.04, 0.5, '#7c3aed', 0.3],
        [0.54, 0.24, 0.34, '#ff8aa3', 0.2],
      ];
      for (const [bx, by, br, color, a] of blobs) {
        ctx.fillStyle = radial(ctx, bx * W - cam.yaw * W * 0.2, by * H - cam.pitch * H * 0.2, 6, br * W * 0.7, [
          [0, rgba(color, a * (0.72 + 0.28 * Math.sin(t * 0.6 + bx * 9)))],
          [0.55, rgba(color, a * 0.28)],
          [1, rgba(color, 0)],
        ]);
        ctx.fillRect(0, 0, W, H);
      }
    } else if (xr.backdrop === 'orbital_ring') {
      const cx = vpx;
      const cy = vpy - H * 0.08;
      for (let i = 1; i <= 4; i += 1) {
        ctx.save();
        ctx.translate(cx, cy);
        ctx.rotate(Math.sin(t * 0.14 + i) * 0.16 + i * 0.24);
        ctx.strokeStyle = rgba(i % 2 ? accent : secondary, 0.26 - i * 0.03);
        ctx.lineWidth = i === 1 ? 9 : 5;
        ctx.beginPath();
        ctx.ellipse(0, 0, W * (0.16 + i * 0.09), H * (0.045 + i * 0.036), 0, 0, TAU);
        ctx.stroke();
        ctx.strokeStyle = rgba(i % 2 ? accent : secondary, 0.36 - i * 0.04);
        ctx.lineWidth = i === 1 ? 4 : 2;
        ctx.stroke();
        ctx.restore();
      }
      ctx.fillStyle = radial(ctx, cx, cy, 4, W * 0.2, [
        [0, rgba(accent, 0.5)],
        [0.4, rgba(accent, 0.16)],
        [1, rgba(accent, 0)],
      ]);
      ctx.fillRect(0, 0, W, H);
    } else if (xr.backdrop === 'cyber_deck') {
      // Glowing deck rim + distant beams.
      ctx.fillStyle = grad(ctx, 0, vpy - 36, 0, vpy + 70, [
        [0, rgba(secondary, 0)],
        [0.5, rgba(secondary, 0.34)],
        [1, rgba(accent, 0)],
      ]);
      ctx.fillRect(0, vpy - 36, W, 106);
      for (let i = 0; i < 6; i += 1) {
        const bx = ((i * 0.19 + 0.06) * W + Math.sin(t * 0.22 + i) * 26 - cam.yaw * W * 0.3) % (W + 80);
        ctx.fillStyle = rgba(i % 2 ? accent : secondary, 0.09 + grid * 0.12);
        ctx.beginPath();
        ctx.moveTo(bx, vpy);
        ctx.lineTo(bx + 16, vpy);
        ctx.lineTo(bx + 90, 0);
        ctx.lineTo(bx - 40, 0);
        ctx.closePath();
        ctx.fill();
      }
    } else if (xr.backdrop === 'midnight_cinema') {
      // Stage spotlight cone + curtains.
      ctx.fillStyle = grad(ctx, 0, vpy - 10, 0, H, [
        [0, rgba(accent, 0.3)],
        [0.55, rgba(accent, 0.07)],
        [1, rgba(accent, 0)],
      ]);
      ctx.beginPath();
      ctx.moveTo(W * 0.5, vpy - 30);
      ctx.lineTo(W * 0.92, H);
      ctx.lineTo(W * 0.08, H);
      ctx.closePath();
      ctx.fill();
      for (let side = 0; side < 2; side += 1) {
        const gx0 = side === 0 ? 0 : W;
        const dir = side === 0 ? 1 : -1;
        for (let i = 0; i < 5; i += 1) {
          ctx.fillStyle = rgba(accent, 0.07 + 0.05 * Math.sin(t * 0.4 + i));
          ctx.beginPath();
          ctx.moveTo(gx0, 0);
          ctx.lineTo(gx0 + dir * W * (0.14 + i * 0.035), 0);
          ctx.lineTo(gx0 + dir * W * (0.08 + i * 0.03), H);
          ctx.lineTo(gx0, H);
          ctx.closePath();
          ctx.fill();
        }
      }
    }

    // Stars / dust.
    if (xr.ambientParticles) {
      const drift = 0.45 + 0.55 * (1 - dimming / 5);
      for (const star of STARS) {
        const sx = ((star.x * W - cam.yaw * W * 0.5 - t * 4 * star.speed) % W + W) % W;
        const sy = ((star.y * H - cam.pitch * H * 0.5 - t * 3 * star.speed) % H + H) % H;
        const twinkle = 0.25 + 0.75 * Math.abs(Math.sin(t * star.speed + star.phase));
        const color = star.warm ? '#ffd7c2' : accent;
        circle(ctx, sx, sy, star.size * (0.8 + 0.3 * twinkle), rgba(color, 0.5 * twinkle * drift));
      }
    }

    // Perspective terrain grid.
    ctx.shadowBlur = 0;
    const gridAlpha = 0.08 + grid * 0.42;
    ctx.lineWidth = 1.2;
    ctx.strokeStyle = rgba(accent, gridAlpha);
    for (let i = 0; i <= 10; i += 1) {
      const x = (i / 10) * W;
      line(ctx, vpx + (x - vpx) * 0.16, vpy, x, H + 12);
    }
    for (let i = 1; i <= 7; i += 1) {
      const p = (i / 7) ** 2.05;
      ctx.globalAlpha = 0.35 + p * 0.65;
      line(ctx, 0, vpy + (H - vpy + 20) * p, W, vpy + (H - vpy + 20) * p);
    }
    ctx.globalAlpha = 1;

    // Horizon light arc.
    ctx.beginPath();
    ctx.ellipse(vpx, vpy, W * 0.36, H * 0.075, 0, Math.PI, TAU);
    ctx.strokeStyle = rgba(secondary, 0.14 + 0.1 * grid);
    ctx.lineWidth = 8;
    ctx.stroke();
    ctx.strokeStyle = rgba(secondary, 0.4 + 0.24 * grid);
    ctx.lineWidth = 2.4;
    ctx.stroke();

    // Floating world motes.
    if (xr.ambientParticles) {
      for (let i = 0; i < 14; i += 1) {
        const phase = (t * (0.05 + (i % 5) * 0.012) + i * 0.173) % 1;
        const mx = ((i * 0.137 + 0.04) * W + Math.sin(t * 0.4 + i * 1.7) * 34 - cam.yaw * W * 0.35);
        const my = H - phase * (H * 0.86) - 20;
        const r = 1.6 + (i % 4);
        circle(ctx, mx, my, r * 2.4, rgba(i % 3 === 0 ? secondary : accent, 0.12));
        circle(ctx, mx, my, r, rgba(i % 3 === 0 ? secondary : accent, 0.52));
      }
    }
    ctx.restore();
  }

  // ── Curved 3D glass panels ────────────────────────────────────────────────

  drawPanel(ctx, world, win, state, cam, focal, W, H, t, palette, fx) {
    const cols = 10;
    const face = Math.atan2(state.x, state.z);
    const sinF = Math.sin(face);
    const cosF = Math.cos(face);
    const k = Math.tan((clamp(state.curve, 0, 60) * Math.PI) / 180) * 0.55;
    const topPts = [];
    const botPts = [];
    const N = cols + 1;

    for (let i = 0; i <= cols; i += 1) {
      const u = -0.5 + i / cols;
      const sx = u * state.w;
      const depth = -k * u * u * state.w;
      const wx = state.x + cosF * sx + sinF * depth;
      const wz = state.z - sinF * sx + cosF * depth;
      const pt = this.project(wx, state.y + state.h / 2, wz, cam, focal, W, H);
      const pb = this.project(wx, state.y - state.h / 2, wz, cam, focal, W, H);
      if (!pt || !pb) return null;
      topPts.push(pt);
      botPts.push(pb);
    }

    const TL = topPts[0];
    const TR = topPts[cols];
    const BL = botPts[0];
    const BR = botPts[cols];
    const outline = [...topPts, ...botPts.slice().reverse()];
    let minX = Infinity;
    let maxX = -Infinity;
    let minY = Infinity;
    let maxY = -Infinity;
    for (const p of outline) {
      if (p.x < minX) minX = p.x;
      if (p.x > maxX) maxX = p.x;
      if (p.y < minY) minY = p.y;
      if (p.y > maxY) maxY = p.y;
    }
    if (maxX < -40 || minX > W + 40 || maxY < -40 || minY > H + 40) return null;
    if (maxX - minX < 8 || maxY - minY < 8) return null;

    const center = this.project(state.x, state.y, state.z, cam, focal, W, H);
    const ppm = center ? focal / center.z : focal / Math.max(1, state.z);
    const focused = win.id === world.focusId;
    const hovered = fx.hoverId === win.id;
    const app = APP_BY_ID[win.appId];
    const appColor = win.color || app?.color || palette.primary;
    const glow = clamp(world.borderGlow, 0, 1);
    const dimNorm = clamp(world.dimming, 0, 5) / 5;

    // Outer bloom halo behind the panel (additive).
    ctx.save();
    ctx.globalAlpha = clamp(state.alpha, 0, 1);
    ctx.globalCompositeOperation = 'lighter';
    ctx.beginPath();
    this.tracePolygon(ctx, outline);
    const haloAlpha = (focused ? 0.2 : 0.1) + 0.08 * dimNorm + 0.05 * glow;
    for (const [lineWidth, weight] of focused ? [[18, 0.34], [10, 0.74], [4, 1]] : [[12, 0.3], [6, 0.7]]) {
      ctx.lineWidth = lineWidth;
      ctx.strokeStyle = rgba(palette.primary, haloAlpha * weight);
      ctx.stroke();
    }
    ctx.restore();

    // Glass fill: additive optics means panels stay translucent and let the room breathe through.
    ctx.save();
    ctx.globalAlpha = clamp(state.alpha, 0, 1);
    ctx.beginPath();
    this.tracePolygon(ctx, outline);
    const fillAlpha = clamp(world.panelOpacity * (0.24 + 0.44 * dimNorm) + (focused ? 0.06 : 0) + (hovered ? 0.035 : 0), 0.12, 0.9);
    const fill = grad(ctx, 0, minY, 0, maxY, [
      [0, `rgba(11, 13, 24, ${(fillAlpha * 0.94).toFixed(3)})`],
      [0.5, `rgba(6, 8, 17, ${fillAlpha.toFixed(3)})`],
      [1, `rgba(3, 4, 10, ${Math.min(0.94, fillAlpha * 1.12).toFixed(3)})`],
    ]);
    ctx.fillStyle = fill;
    ctx.fill();

    // Clip + draw speculative glass sheen + app UI.
    ctx.save();
    ctx.clip();
    // Accent wash across the glass.
    const wash = grad(ctx, TL.x, TL.y, TR.x, BR.y, [
      [0, rgba(appColor, 0.13 + 0.06 * (1 - dimNorm))],
      [0.45, 'rgba(255,255,255,0.018)'],
      [1, rgba(palette.primary, 0.07)],
    ]);
    ctx.fillStyle = wash;
    ctx.fillRect(minX - 4, minY - 4, maxX - minX + 8, maxY - minY + 8);
    // Sheen band.
    const sheen = grad(ctx, TL.x, TL.y, TR.x, BR.y, [
      [0, 'rgba(255,255,255,0.1)'],
      [0.22, 'rgba(255,255,255,0.015)'],
      [0.6, 'rgba(255,255,255,0)'],
    ]);
    ctx.fillStyle = sheen;
    ctx.fillRect(minX - 4, minY - 4, maxX - minX + 8, Math.min(90, (maxY - minY) * 0.4));

    // Design-space affine transform.
    const DW = 1000;
    const DH = 1000 / state.aspect;
    const a = (TR.x - TL.x) / DW;
    const b = (TR.y - TL.y) / DW;
    const c = (BL.x - TL.x) / DH;
    const d = (BL.y - TL.y) / DH;
    ctx.transform(a, b, c, d, TL.x, TL.y);

    this.drawChrome(ctx, world, win, DW, DH, palette, appColor, focused, hovered, state);
    ctx.save();
    ctx.beginPath();
    ctx.rect(0, 74, DW, DH - 74);
    ctx.clip();
    drawAppBody(ctx, win.screen, DW, DH, t, world, win, appColor);
    ctx.restore();

    // Screen-space resize grip (bottom-right corner trident) drawn inside clip.
    ctx.restore(); // end clip

    // Rim strokes.
    ctx.save();
    ctx.beginPath();
    this.tracePolygon(ctx, outline);
    const rimA = (0.6 + 0.4 * glow) * (focused ? 1 : 0.78);
    const rim = grad(ctx, TL.x, TL.y, BR.x, BR.y, [
      [0, rgba(palette.primary, rimA)],
      [0.35, rgba(palette.hot, (focused ? 0.85 : 0.42) * (0.6 + 0.4 * glow))],
      [0.68, rgba(palette.secondary, rimA * 0.85)],
      [1, rgba(palette.primary, rimA * 0.65)],
    ]);
    if (focused || hovered) {
      ctx.save();
      ctx.globalCompositeOperation = 'lighter';
      const base = (focused ? 0.3 : 0.18) * (0.55 + glow);
      for (const [lineWidth, weight] of focused ? [[10, 0.32], [5, 0.62]] : [[7, 0.36], [3.5, 0.66]]) {
        ctx.lineWidth = lineWidth;
        ctx.strokeStyle = rgba(palette.primary, base * weight);
        ctx.stroke();
      }
      ctx.restore();
    }
    ctx.strokeStyle = rim;
    ctx.lineWidth = focused ? 2.6 : hovered ? 2.0 : 1.5;
    ctx.stroke();
    ctx.restore();

    // Focus brackets + status ribbon.
    if (focused) {
      this.drawFocusFrame(ctx, outline, minX, minY, maxX, maxY, palette, t);
      const label = `${win.pinned ? 'PINNED · ' + (win.anchorMode === 'head_hud' ? 'HEAD HUD' : win.anchorMode === 'body_follow' ? 'BODY FOLLOW' : '6DoF ANCHOR') + ' · ' : ''}${win.w.toFixed(2)}m · ${Math.round(state.curve)}° CURVE · ${state.z.toFixed(2)}m`;
      this.drawRibbon(ctx, label, (minX + maxX) / 2, Math.min(H - 12, maxY + 16), W, palette, focused);
    }
    if (win.pinned) this.drawAnchor(ctx, win, state, cam, focal, W, H, palette, t);

    // Hit regions (design → screen).
    const map = (dx, dy) => ({
      x: TL.x + (TR.x - TL.x) * (dx / DW) + (BL.x - TL.x) * (dy / DH),
      y: TL.y + (TR.y - TL.y) * (dx / DW) + (BL.y - TL.y) * (dy / DH),
    });
    const unitPx = Math.hypot(TR.x - TL.x, TR.y - TL.y) / DW;
    const closeC = map(DW - 48, 41);
    const pinC = map(DW - 106, 41);
    const resizeC = map(DW - 40, DH - 40);
    const hit = {
      id: win.id,
      win,
      outline,
      center: center ? { x: center.x, y: center.y } : { x: (minX + maxX) / 2, y: (minY + maxY) / 2 },
      ppm,
      unitPx,
      bounds: { x: minX, y: minY, w: maxX - minX, h: maxY - minY },
      buttons: {
        close: { x: closeC.x, y: closeC.y, r: Math.max(15, 30 * unitPx) },
        pin: { x: pinC.x, y: pinC.y, r: Math.max(15, 30 * unitPx) },
        resize: { x: resizeC.x, y: resizeC.y, r: Math.max(16, 44 * unitPx) },
      },
      focused,
    };
    ctx.restore();
    return hit;
  }

  tracePolygon(ctx, outline) {
    ctx.moveTo(outline[0].x, outline[0].y);
    for (let i = 1; i < outline.length; i += 1) ctx.lineTo(outline[i].x, outline[i].y);
    ctx.closePath();
  }

  drawChrome(ctx, world, win, DW, DH, palette, appColor, focused, hovered, state) {
    // Title bar plate.
    ctx.save();
    const plate = grad(ctx, 0, 14, 0, 72, [
      [0, 'rgba(255,255,255,0.075)'],
      [1, 'rgba(255,255,255,0.02)'],
    ]);
    fillRound(ctx, 18, 14, DW - 36, 54, 16, plate);
    // Subtle divider.
    ctx.fillStyle = 'rgba(255,255,255,0.07)';
    ctx.fillRect(26, 72, DW - 52, 1.5);

    // App monogram tile.
    ctx.fillStyle = grad(ctx, 30, 22, 72, 62, [
      [0, rgba(appColor, 0.98)],
      [1, rgba(appColor, 0.68)],
    ]);
    rr(ctx, 30, 22, 42, 40, 12);
    ctx.fill();
    txt(ctx, win.monogram || 'AP', 51, 49, { size: 18, weight: 800, family: FONT_MONO, align: 'center', color: '#07070f' });

    // Title + meta.
    const kindLabel =
      win.kind === 'blood_xr_world'
        ? 'BLOOD XR WORLD'
        : win.kind === 'dp_in_stream'
          ? 'DP-IN · USB-C'
          : win.kind === 'media_player'
            ? 'MEDIA PLAYER'
            : win.kind === 'web_panel'
              ? 'WEB PANEL'
              : 'ANDROID APP';
    txt(ctx, win.title, 86, 42, { size: 23, weight: 700, family: FONT_DISPLAY, color: 'rgba(248,246,252,0.96)', maxWidth: DW - 180 });
    txt(ctx, `${kindLabel}${win.pinned ? ' · PINNED' : ''}`, 86, 59, { size: 12, weight: 600, family: FONT_MONO, color: rgba(focused ? palette.primary : palette.secondary, 0.85), track: 1.2, maxWidth: DW - 200 });

    // Pin button.
    const pinX = DW - 106;
    const pinY = 41;
    circle(ctx, pinX, pinY, 23, win.pinned ? rgba(palette.primary, 0.24) : 'rgba(255,255,255,0.055)');
    rr(ctx, pinX - 23, pinY - 23, 46, 46, 23);
    ctx.strokeStyle = win.pinned ? rgba(palette.primary, 0.85) : 'rgba(255,255,255,0.15)';
    ctx.lineWidth = 1.4;
    ctx.stroke();
    ctx.strokeStyle = win.pinned ? '#ffffff' : 'rgba(255,255,255,0.68)';
    ctx.lineWidth = 2.4;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.arc(pinX, pinY - 6, 6, 0, TAU);
    ctx.stroke();
    line(ctx, pinX, pinY, pinX, pinY + 10);
    ctx.lineCap = 'butt';

    // Close button.
    const closeX = DW - 48;
    const closeY = 41;
    circle(ctx, closeX, closeY, 23, 'rgba(255,255,255,0.055)');
    rr(ctx, closeX - 23, closeY - 23, 46, 46, 23);
    ctx.strokeStyle = 'rgba(255,255,255,0.15)';
    ctx.lineWidth = 1.4;
    ctx.stroke();
    ctx.strokeStyle = 'rgba(255,255,255,0.72)';
    ctx.lineWidth = 2.6;
    ctx.lineCap = 'round';
    line(ctx, closeX - 7, closeY - 7, closeX + 7, closeY + 7);
    line(ctx, closeX + 7, closeY - 7, closeX - 7, closeY + 7);
    ctx.lineCap = 'butt';

    // Resize grip (always subtly present bottom-right).
    ctx.strokeStyle = rgba(palette.primary, focused ? 0.78 : 0.3);
    ctx.lineWidth = 2.6;
    ctx.lineCap = 'round';
    for (let i = 0; i < 3; i += 1) {
      const off = 14 + i * 9;
      line(ctx, DW - 22 - off, DH - 20, DW - 20, DH - 22 - off);
    }
    ctx.lineCap = 'butt';
    ctx.restore();
  }

  drawFocusFrame(ctx, outline, minX, minY, maxX, maxY, palette, t) {
    ctx.save();
    const len = Math.min(22, (maxX - minX) * 0.08, (maxY - minY) * 0.12);
    const pad = 8;
    const x0 = minX - pad;
    const x1 = maxX + pad;
    const y0 = minY - pad;
    const y1 = maxY + pad;
    ctx.lineCap = 'round';
    const corners = [
      [x0, y0, 1, 1],
      [x1, y0, -1, 1],
      [x0, y1, 1, -1],
      [x1, y1, -1, -1],
    ];
    for (const [lineWidth, color] of [[7, rgba(palette.primary, 0.22)], [2.2, rgba('#ffffff', 0.88)]]) {
      ctx.lineWidth = lineWidth;
      ctx.strokeStyle = color;
      for (const [cx, cy, dx, dy] of corners) {
        ctx.beginPath();
        ctx.moveTo(cx + dx * len, cy);
        ctx.lineTo(cx, cy);
        ctx.lineTo(cx, cy + dy * len);
        ctx.stroke();
      }
    }
    ctx.restore();
  }

  drawRibbon(ctx, label, x, y, W, palette, focused) {
    ctx.save();
    ctx.font = `600 10px ${FONT_MONO}`;
    if ('letterSpacing' in ctx) ctx.letterSpacing = '0.8px';
    const tw = ctx.measureText(label).width + 24;
    const px = clamp(x - tw / 2, 8, Math.max(8, W - tw - 8));
    const py = clamp(y - 9, 8, 4000);
    fillRound(ctx, px, py, tw, 22, 11, 'rgba(5, 6, 13, 0.82)');
    rr(ctx, px, py, tw, 22, 11);
    ctx.strokeStyle = rgba(palette.primary, 0.55);
    ctx.lineWidth = 1;
    ctx.stroke();
    circle(ctx, px + 11, py + 11, 3, palette.primary);
    ctx.fillStyle = 'rgba(246,244,250,0.92)';
    ctx.textBaseline = 'middle';
    ctx.textAlign = 'left';
    ctx.fillText(label, px + 19, py + 11.5);
    ctx.restore();
  }

  drawAnchor(ctx, win, state, cam, focal, W, H, palette, t) {
    const bottom = this.project(state.x, state.y - state.h / 2, state.z, cam, focal, W, H);
    const floor = this.project(state.x, -0.62, state.z, cam, focal, W, H);
    if (!bottom || !floor) return;
    ctx.save();
    ctx.setLineDash([2, 6]);
    ctx.strokeStyle = rgba(palette.primary, 0.55);
    ctx.lineWidth = 1.4;
    ctx.beginPath();
    ctx.moveTo(bottom.x, bottom.y + 4);
    ctx.lineTo(floor.x, floor.y);
    ctx.stroke();
    ctx.setLineDash([]);
    const pulse = 0.6 + 0.4 * Math.abs(Math.sin(t * 2.2));
    ctx.strokeStyle = rgba(palette.primary, 0.8 * pulse);
    ctx.lineWidth = 1.6;
    ctx.beginPath();
    ctx.ellipse(floor.x, floor.y, 16, 5, 0, 0, TAU);
    ctx.stroke();
    ctx.fillStyle = palette.primary;
    ctx.beginPath();
    ctx.moveTo(floor.x, floor.y - 5);
    ctx.lineTo(floor.x + 5, floor.y);
    ctx.lineTo(floor.x, floor.y + 5);
    ctx.lineTo(floor.x - 5, floor.y);
    ctx.closePath();
    ctx.fill();
    ctx.restore();
  }

  // ── Parked panels ─────────────────────────────────────────────────────────

  drawParked(ctx, world, W, H, fx, palette) {
    const parked = world.windows.filter((win) => win.parked);
    const layer = [];
    if (!parked.length) return layer;
    const cardW = Math.min(182, Math.max(130, W * 0.28));
    const cardH = 42;
    const gap = 7;
    const bottom = H - 64;
    const maxVisible = Math.max(1, Math.floor((bottom - 76) / (cardH + gap)));
    const visible = parked.slice(0, maxVisible);
    const overflow = parked.length - visible.length;
    ctx.save();
    visible.forEach((win, i) => {
      const x = W - cardW - 14;
      const y = bottom - cardH - i * (cardH + gap);
      const hovered = fx.hoverParkedId === win.id;
      const appColor = win.color || palette.primary;
      ctx.save();
      if (hovered) {
        ctx.globalCompositeOperation = 'lighter';
        rr(ctx, x, y, cardW, cardH, 13);
        ctx.strokeStyle = rgba(palette.primary, 0.24);
        ctx.lineWidth = 6;
        ctx.stroke();
        ctx.globalCompositeOperation = 'source-over';
      }
      fillRound(ctx, x, y, cardW, cardH, 13, 'rgba(7, 8, 16, 0.86)');
      rr(ctx, x, y, cardW, cardH, 13);
      ctx.strokeStyle = rgba(palette.primary, hovered ? 0.92 : 0.42);
      ctx.lineWidth = hovered ? 1.8 : 1.2;
      ctx.stroke();
      ctx.restore();
      fillRound(ctx, x + 8, y + 8, 26, 26, 8, rgba(appColor, 0.9));
      txt(ctx, win.monogram || 'AP', x + 21, y + 26, { size: 11, weight: 800, family: FONT_MONO, align: 'center', color: '#06070f' });
      txt(ctx, win.title, x + 42, y + 26, { size: 12, weight: 600, family: FONT_UI, color: 'rgba(255,255,255,0.9)', maxWidth: cardW - 86 });
      txt(ctx, '↗', x + cardW - 18, y + 27, { size: 13, weight: 600, align: 'center', color: rgba(palette.primary, 0.9) });
      layer.push({ id: win.id, x, y, w: cardW, h: cardH });
    });
    if (overflow > 0) {
      txt(ctx, `+${overflow} more parked`, W - 18, bottom - visible.length * (cardH + gap) + 2, { size: 10, weight: 500, family: FONT_MONO, align: 'right', color: 'rgba(255,255,255,0.5)' });
    }
    ctx.restore();
    return layer;
  }

  // ── Hands & tool cursors ──────────────────────────────────────────────────

  drawHands(ctx, world, windowHits, W, H, t, palette, fx) {
    const tool = fx.tool || 'direct';
    const showRays = world.hands.raysVisible !== false || tool !== 'direct';
    const hoverHit = fx.hoverId ? windowHits.find((hit) => hit.id === fx.hoverId) : null;
    const focusHit = windowHits.find((hit) => hit.id === world.focusId) || null;
    const target = hoverHit || focusHit || (windowHits.length ? windowHits[windowHits.length - 1] : null);

    ctx.save();
    if (showRays) {
      const left = { x: W * 0.115, y: H - 34 };
      const right = { x: W * 0.885, y: H - 34 };
      const tx = target ? target.center.x : W * 0.5;
      const ty = target ? target.center.y : H * 0.46;
      const pulse = 0.7 + 0.3 * Math.sin(t * 2.4);
      const drawRay = (from, color, phase) => {
        const g = grad(ctx, from.x, from.y, tx, ty, [
          [0, rgba(color, 0.55)],
          [0.6, rgba(color, 0.24)],
          [1, rgba(color, 0.04)],
        ]);
        ctx.save();
        ctx.globalCompositeOperation = 'lighter';
        ctx.setLineDash([2, 7]);
        ctx.lineDashOffset = -t * 26;
        ctx.beginPath();
        ctx.moveTo(from.x, from.y);
        ctx.lineTo(tx, ty);
        ctx.strokeStyle = g;
        ctx.lineWidth = 4.5;
        ctx.globalAlpha = 0.35;
        ctx.stroke();
        ctx.globalAlpha = 1;
        ctx.lineWidth = 1.4;
        ctx.stroke();
        ctx.setLineDash([]);
        circle(ctx, from.x, from.y, 11, 'rgba(6, 7, 14, 0.82)');
        ctx.strokeStyle = rgba(color, 0.85);
        ctx.lineWidth = 1.8;
        ctx.beginPath();
        ctx.arc(from.x, from.y, 11 + pulse * 3, 0, TAU);
        ctx.stroke();
        circle(ctx, from.x, from.y, 3.4, rgba(color, 0.95));
        // Travelling photon.
        const p = (t * 0.55 + phase) % 1;
        circle(ctx, lerp(from.x, tx, p), lerp(from.y, ty, p), 2.6, rgba('#ffffff', 0.85 - p * 0.5));
        ctx.restore();
      };
      drawRay(left, palette.secondary, 0);
      drawRay(right, palette.primary, 0.45);
    }

    // Tool cursor overlay.
    const ptr = fx.pointer;
    if (tool !== 'direct' && ptr && ptr.inside) {
      ctx.save();
      ctx.globalCompositeOperation = 'lighter';
      const color = tool === 'puck' ? palette.secondary : palette.primary;
      ctx.strokeStyle = rgba(color, 0.9);
      ctx.lineWidth = 1.8;
      if (tool === 'puck') {
        const mode = PUCK_LABELS[world.hands.puckTouchpadMode] || 'Laser pointer';
        ctx.beginPath();
        ctx.arc(ptr.x, ptr.y, 24, 0, TAU);
        ctx.stroke();
        ctx.beginPath();
        ctx.arc(ptr.x, ptr.y, 12 + Math.sin(t * 4) * 2, 0, TAU);
        ctx.stroke();
        line(ctx, ptr.x - 34, ptr.y, ptr.x - 16, ptr.y);
        line(ctx, ptr.x + 16, ptr.y, ptr.x + 34, ptr.y);
        line(ctx, ptr.x, ptr.y - 34, ptr.x, ptr.y - 16);
        line(ctx, ptr.x, ptr.y + 16, ptr.x, ptr.y + 34);
        circle(ctx, ptr.x, ptr.y, 3, rgba('#ffffff', 0.9));
        ctx.restore();
        this.drawRibbon(ctx, `PUCK TOUCHPAD · ${mode.toUpperCase()}`, ptr.x, ptr.y - 46, W, palette, false);
      } else if (tool === 'curve') {
        ctx.beginPath();
        ctx.arc(ptr.x, ptr.y, 30, -0.6, 1.5);
        ctx.stroke();
        ctx.beginPath();
        ctx.arc(ptr.x, ptr.y, 30, Math.PI - 0.6, Math.PI + 1.5);
        ctx.stroke();
        line(ctx, ptr.x - 48, ptr.y, ptr.x + 48, ptr.y);
        line(ctx, ptr.x - 48, ptr.y, ptr.x - 38, ptr.y - 6);
        line(ctx, ptr.x - 48, ptr.y, ptr.x - 38, ptr.y + 6);
        line(ctx, ptr.x + 48, ptr.y, ptr.x + 38, ptr.y - 6);
        line(ctx, ptr.x + 48, ptr.y, ptr.x + 38, ptr.y + 6);
        ctx.restore();
        this.drawRibbon(ctx, 'TWO-HAND CURVE · DRAG ↔ BEND · ↕ SCALE', ptr.x, ptr.y - 48, W, palette, false);
      } else if (tool === 'pinch') {
        const pinch = 10 + Math.abs(Math.sin(t * 3.2)) * 8;
        ctx.beginPath();
        ctx.arc(ptr.x - pinch, ptr.y, 9, 0.5, 4.6);
        ctx.stroke();
        ctx.beginPath();
        ctx.arc(ptr.x + pinch, ptr.y, 9, 1.9, 5.9);
        ctx.stroke();
        circle(ctx, ptr.x, ptr.y, 3, rgba('#ffffff', 0.9));
        ctx.restore();
        this.drawRibbon(ctx, 'PINCH + GRAB · DRAG ANY PANEL', ptr.x, ptr.y - 40, W, palette, false);
      } else {
        ctx.restore();
      }
    }
    ctx.restore();
  }

  // ── Hit testing ───────────────────────────────────────────────────────────

  hitTest(x, y) {
    for (let i = this.hits.parked.length - 1; i >= 0; i -= 1) {
      const card = this.hits.parked[i];
      if (x >= card.x && x <= card.x + card.w && y >= card.y && y <= card.y + card.h) {
        return { type: 'parked', id: card.id };
      }
    }
    for (let i = this.hits.windows.length - 1; i >= 0; i -= 1) {
      const hit = this.hits.windows[i];
      const near = (btn) => Math.hypot(x - btn.x, y - btn.y) <= btn.r;
      if (near(hit.buttons.close)) return { type: 'close', id: hit.id, hit };
      if (near(hit.buttons.pin)) return { type: 'pin', id: hit.id, hit };
      if (near(hit.buttons.resize)) return { type: 'resize', id: hit.id, hit };
      if (pointInPolygon(x, y, hit.outline)) return { type: 'panel', id: hit.id, hit };
    }
    return null;
  }

  /** Cursor style hint for the stage. */
  cursorFor(x, y, tool = 'direct') {
    const hit = this.hitTest(x, y);
    if (!hit) return tool === 'puck' ? 'none' : 'grab';
    if (hit.type === 'parked') return 'pointer';
    if (hit.type === 'close' || hit.type === 'pin') return 'pointer';
    if (hit.type === 'resize') return 'nwse-resize';
    if (tool === 'curve') return 'ew-resize';
    return 'grabbing';
  }
}

export { rgba, hexToRgb, pointInPolygon, DIM_LABELS };
export default SpatialRenderer;
