// Blood Aura — Agent 14: Interactive IMAX Cinema & 120Hz Hyper Gaming Lab tests.
// Covers JS syntax, CSS validity, exported presets/math helpers, aspect ratios,
// gaming profiles, cadence math, crosshair geometry, command plans and live
// SpatialWorld integration.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { SpatialWorld } from '../site/js/world.js';
import {
  mountExperienceDemos,
  CINEMA_LIMITS,
  CINEMA_ASPECTS,
  CINEMA_DEFAULTS,
  EQ_CURVES,
  GAMING_SOURCES,
  GAMING_SOURCE_BY_ID,
  CROSSHAIR_STYLES,
  HUD_COLORS,
  HUD_COLOR_BY_ID,
  GAMING_DEFAULTS,
  MOTION_TRACKS,
  HZ120_FRAME_MS,
  cinemaAspect,
  normalizeCinemaState,
  cinemaScreenWidthMeters,
  eqGainAt,
  sampleEqCurve,
  dimLabel,
  frameCadenceMs,
  normalizeGamingState,
  samplePursuit,
  motionSampleWithGhosts,
  getSourceCadence,
  crosshairGeometry,
  computeCinemaGeometry,
  buildCinemaCommandPlan,
  buildGamingCommandPlan,
  applyCinemaToWorld,
  applyGamingToWorld,
} from '../site/js/experience-demos.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'experience-demos.js');
const CSS_PATH = join(ROOT, 'site', 'styles', 'experience-demos.css');
const jsSource = readFileSync(JS_PATH, 'utf8');
const cssSource = readFileSync(CSS_PATH, 'utf8');
const tokensCss = readFileSync(join(ROOT, 'site', 'styles', 'tokens.css'), 'utf8');

const approx = (actual, expected, epsilon = 1e-3) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

function freshWorld(options = {}) {
  return new SpatialWorld(options);
}

// ---------------------------------------------------------------------------
// File presence, syntax & CSS validity
// ---------------------------------------------------------------------------

test('module and stylesheet exist, are substantial and JS passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/experience-demos.js exists');
  assert.ok(existsSync(CSS_PATH), 'site/styles/experience-demos.css exists');
  assert.ok(statSync(JS_PATH).size > 20000, 'experience-demos.js is substantial');
  assert.ok(statSync(CSS_PATH).size > 12000, 'experience-demos.css is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.equal(typeof mountExperienceDemos, 'function');
  assert.match(jsSource, /export function mountExperienceDemos\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(cssSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  // Pure module: no top-level DOM access that would break Node imports.
  assert.doesNotMatch(jsSource, /^document\.|^window\./m);
});

test('stylesheet is syntactically balanced, token-driven, responsive and reduced-motion aware', () => {
  assert.ok(cssSource.includes('Blood Aura'), 'header comment names Blood Aura');
  let depth = 0;
  let inComment = false;
  let quote = null;
  for (let i = 0; i < cssSource.length; i += 1) {
    const ch = cssSource[i];
    const next = cssSource[i + 1];
    if (inComment) {
      if (ch === '*' && next === '/') {
        inComment = false;
        i += 1;
      }
      continue;
    }
    if (quote) {
      if (ch === quote && cssSource[i - 1] !== '\\') quote = null;
      continue;
    }
    if (ch === '/' && next === '*') {
      inComment = true;
      i += 1;
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      continue;
    }
    if (ch === '{') depth += 1;
    if (ch === '}') {
      depth -= 1;
      assert.ok(depth >= 0, `unbalanced closing brace at index ${i}`);
    }
  }
  assert.equal(depth, 0, 'all CSS blocks close');
  assert.equal(inComment, false, 'no unclosed comments');
  assert.equal(quote, null, 'no unclosed strings');
  const opens = (cssSource.match(/\(/g) || []).length;
  const closes = (cssSource.match(/\)/g) || []).length;
  assert.equal(opens, closes, 'parentheses balance');

  for (const selector of [
    '.exp-labs',
    '.exp-labs-head',
    '.exp-lab',
    '.exp-lab--cinema',
    '.exp-lab--gaming',
    '.exp-lab-body',
    '.exp-canvas',
    '.exp-canvas--cinema',
    '.exp-canvas--motion',
    '.exp-canvas--hud',
    '.exp-canvas--eq',
    '.exp-controls',
    '.exp-field',
    '.exp-range',
    '.exp-pill',
    '.exp-switch',
    '.exp-toggle-row',
    '.exp-apply-btn',
    '.exp-plan',
    '.exp-source',
    '.exp-source.is-active',
    '.exp-hud-builder',
    '.exp-swatch',
    '.exp-mtp-badge',
    '.exp-badge',
  ]) {
    assert.ok(cssSource.includes(selector), `stylesheet styles ${selector}`);
  }
  assert.ok(cssSource.includes('::-webkit-slider-thumb') && cssSource.includes('::-moz-range-thumb'), 'custom slider thumbs for WebKit + Firefox');
  assert.ok(cssSource.includes('@media (max-width: 1040px)'));
  assert.ok(cssSource.includes('@media (max-width: 760px)'));
  assert.ok(cssSource.includes('@media (max-width: 520px)'));
  assert.ok(cssSource.includes('@media (prefers-reduced-motion: reduce)'));
  assert.ok(cssSource.includes(':focus-visible'));
  assert.ok(cssSource.includes('backdrop-filter'));

  // Design tokens from tokens.css are used rather than hard-coded duplicates.
  assert.ok(tokensCss.includes('--crimson: #ff2e58'));
  assert.ok(tokensCss.includes('--cyan: #38bdf8'));
  for (const token of ['var(--crimson', 'var(--cyan', 'var(--ink', 'var(--muted', 'var(--dim', 'var(--font-mono', 'var(--font-display', 'var(--radius-lg']) {
    assert.ok(cssSource.includes(token), `stylesheet consumes token ${token}`);
  }
  // Scoped: every top-level custom rule is an .exp-* class or at-rule, never bare global elements.
  const stripped = cssSource.replace(/\/\*[\s\S]*?\*\//g, '');
  const selectors = [...stripped.matchAll(/(^|\})\s*([^{}@]+)\{/g)].map((m) => m[2].trim()).filter(Boolean);
  for (const group of selectors) {
    for (const selector of group.split(',').map((s) => s.trim()).filter(Boolean)) {
      if (/^(from|to|\d+%)$/.test(selector)) continue;
      assert.ok(selector.includes('.exp-'), `selector is scoped to .exp-*: ${selector}`);
    }
  }
  // No unreachable local url() assets.
  for (const match of cssSource.matchAll(/url\(\s*(['"]?)([^'")]+)\1\s*\)/g)) {
    const ref = match[2].trim();
    if (!ref || ref.startsWith('data:') || ref.startsWith('#') || /^https?:/.test(ref)) continue;
    assert.ok(existsSync(resolve(ROOT, 'site', 'styles', ref.split(/[?#]/)[0])), `url(${ref}) resolves`);
  }
});

test('every exp-* class used by the module has a matching CSS rule', () => {
  const used = new Set(
    [...jsSource.matchAll(/class="([^"]+)"/g)]
      .flatMap((m) => m[1].split(/\s+/))
      .filter((token) => /^exp-[a-z0-9-]+$/.test(token)),
  );
  // Dynamic class fragments that are only composed in template expressions.
  for (const extra of ['exp-pill--aspect', 'exp-pill--eq', 'exp-pill--hud', 'exp-swatch--crimson', 'exp-swatch--cyan', 'exp-swatch--emerald', 'exp-source', 'exp-pill', 'exp-badge', 'exp-chip']) {
    used.add(extra);
  }
  const missing = [...used].filter((name) => !cssSource.includes(`.${name}`));
  assert.deepEqual(missing, [], `classes missing CSS: ${missing.join(', ')}`);
});

// ---------------------------------------------------------------------------
// IMAX Cinema Lab — presets, normalization & EQ helpers
// ---------------------------------------------------------------------------

test('cinema aspect presets cover 16:9, 21:9, 2.39:1 Anamorphic and 3D SBS with correct ratios', () => {
  assert.deepEqual(CINEMA_ASPECTS.map((item) => item.id), ['16:9', '21:9', '2.39:1', '3d_sbs']);
  const byId = Object.fromEntries(CINEMA_ASPECTS.map((item) => [item.id, item]));
  assert.equal(byId['16:9'].ratio, 16 / 9);
  assert.equal(byId['21:9'].ratio, 21 / 9);
  assert.equal(byId['2.39:1'].ratio, 2.39);
  assert.equal(byId['2.39:1'].label, '2.39:1 Anamorphic');
  assert.equal(byId['3d_sbs'].label, '3D SBS');
  assert.equal(byId['3d_sbs'].ratio, 16 / 9);
  assert.equal(byId['3d_sbs'].sbs, true);
  for (const item of CINEMA_ASPECTS) {
    assert.equal(item.sbs, item.id === '3d_sbs');
    assert.ok(item.tag.length >= 4 && item.blurb.length >= 10);
    assert.ok(item.ratio >= 1.7 && item.ratio <= 2.5);
  }
  assert.equal(cinemaAspect('2.39:1').label, '2.39:1 Anamorphic');
  assert.equal(cinemaAspect('3d_sbs').sbs, true);
  assert.equal(cinemaAspect('nope').id, CINEMA_DEFAULTS.aspectId);
});

test('cinema limits, defaults and normalizeCinemaState clamp every optic control', () => {
  assert.deepEqual(CINEMA_LIMITS, { screenSize: [100, 300], curvatureDeg: [0, 50], dimming: [0, 5] });
  assert.ok(CINEMA_LIMITS.screenSize[0] <= CINEMA_DEFAULTS.screenSize && CINEMA_DEFAULTS.screenSize <= CINEMA_LIMITS.screenSize[1]);
  assert.ok(CINEMA_LIMITS.curvatureDeg[0] <= CINEMA_DEFAULTS.curvatureDeg && CINEMA_DEFAULTS.curvatureDeg <= CINEMA_LIMITS.curvatureDeg[1]);
  assert.ok(CINEMA_LIMITS.dimming[0] <= CINEMA_DEFAULTS.dimming && CINEMA_DEFAULTS.dimming <= CINEMA_LIMITS.dimming[1]);
  assert.equal(CINEMA_DEFAULTS.aspectId, '21:9');

  const defaults = normalizeCinemaState();
  assert.deepEqual(defaults, CINEMA_DEFAULTS);
  assert.deepEqual(normalizeCinemaState(null), CINEMA_DEFAULTS);
  assert.deepEqual(normalizeCinemaState('bad'), CINEMA_DEFAULTS);

  const clamped = normalizeCinemaState({ screenSize: 999, curvatureDeg: 90, dimming: 12, aspectId: '4:3', eqId: 'metal', ambientGlow: false });
  assert.equal(clamped.screenSize, 300);
  assert.equal(clamped.curvatureDeg, 50);
  assert.equal(clamped.dimming, 5);
  assert.equal(clamped.aspectId, CINEMA_DEFAULTS.aspectId);
  assert.equal(clamped.eqId, CINEMA_DEFAULTS.eqId);
  assert.equal(clamped.ambientGlow, false);

  const low = normalizeCinemaState({ screenSize: 20, curvatureDeg: -10, dimming: -3, ambientGlow: true });
  assert.equal(low.screenSize, 100);
  assert.equal(low.curvatureDeg, 0);
  assert.equal(low.dimming, 0);
  assert.equal(low.ambientGlow, true);

  // String values arrive from range inputs.
  assert.equal(normalizeCinemaState({ screenSize: '250', curvatureDeg: '42', dimming: '5' }).screenSize, 250);
  // Invalid / non-numeric values fall back rather than producing NaN.
  assert.equal(normalizeCinemaState({ screenSize: 'wide', curvatureDeg: NaN, dimming: undefined }).screenSize, CINEMA_DEFAULTS.screenSize);
  // Non-boolean ambient glow is ignored in favour of the default.
  assert.equal(normalizeCinemaState({ ambientGlow: 'yes' }).ambientGlow, CINEMA_DEFAULTS.ambientGlow);
});

test('virtual screen size maps monotonically into the live cinema hero width in meters', () => {
  assert.equal(cinemaScreenWidthMeters(100), 1.9);
  assert.equal(cinemaScreenWidthMeters(300), 2.8);
  assert.equal(cinemaScreenWidthMeters(200), 2.35);
  approx(cinemaScreenWidthMeters(150), 2.125, 1e-3);
  assert.ok(cinemaScreenWidthMeters(160) > cinemaScreenWidthMeters(150));
  assert.equal(cinemaScreenWidthMeters(9999), 2.8);
  assert.equal(cinemaScreenWidthMeters(-50), 1.9);
  assert.equal(cinemaScreenWidthMeters('bad'), cinemaScreenWidthMeters(CINEMA_DEFAULTS.screenSize));
  // Always inside the cinema_hero clamp range used by SpatialWorld.
  for (let size = 100; size <= 300; size += 5) {
    const width = cinemaScreenWidthMeters(size);
    assert.ok(width >= 1.9 && width <= 2.8, `${size}" → ${width}m inside hero range`);
  }
});

test('Bose EQ curves cover Spatial, Cinema Bass and Voice Clarity with protocol-mapped presets', () => {
  assert.deepEqual(Object.keys(EQ_CURVES), ['spatial', 'cinema_bass', 'voice_clarity']);
  assert.equal(EQ_CURVES.spatial.label, 'Spatial');
  assert.equal(EQ_CURVES.cinema_bass.label, 'Cinema Bass');
  assert.equal(EQ_CURVES.voice_clarity.label, 'Voice Clarity');
  assert.equal(EQ_CURVES.spatial.eqPreset, 'bose_spatial');
  assert.equal(EQ_CURVES.cinema_bass.eqPreset, 'cinema_bass');
  assert.equal(EQ_CURVES.voice_clarity.eqPreset, 'voice_clarity');

  for (const curve of Object.values(EQ_CURVES)) {
    assert.equal(curve.frequencies.length, 10);
    assert.equal(curve.gains.length, 10);
    assert.equal(curve.frequencies[0], 32);
    assert.equal(curve.frequencies[curve.frequencies.length - 1], 16000);
    for (let i = 1; i < curve.frequencies.length; i += 1) assert.ok(curve.frequencies[i] > curve.frequencies[i - 1]);
    for (const gain of curve.gains) assert.ok(gain >= -3 && gain <= 8);
    assert.equal(curve.colors.length, 2);
    assert.ok(curve.blurb.length > 8);
    // Band points round-trip through the interpolator.
    curve.frequencies.forEach((freq, index) => approx(eqGainAt(curve, freq), curve.gains[index], 1e-2));
  }

  // Character of each curve: bass heavy low end, clarity boost in presence band.
  assert.ok(EQ_CURVES.cinema_bass.gains[0] > EQ_CURVES.spatial.gains[0]);
  assert.ok(EQ_CURVES.cinema_bass.gains[1] > 6);
  assert.ok(eqGainAt('voice_clarity', 2000) > eqGainAt('spatial', 2000));
  assert.ok(eqGainAt('voice_clarity', 2000) >= 4.5);
  assert.ok(eqGainAt('cinema_bass', 32) > eqGainAt('cinema_bass', 16000));
  // Interpolated between bands, clamped at edges, safe on bad input.
  const mid = eqGainAt('spatial', 700);
  assert.ok(mid > Math.min(EQ_CURVES.spatial.gains[4], EQ_CURVES.spatial.gains[5]) - 0.01);
  assert.ok(mid < Math.max(EQ_CURVES.spatial.gains[4], EQ_CURVES.spatial.gains[5]) + 0.01);
  assert.equal(eqGainAt('spatial', 1), EQ_CURVES.spatial.gains[0]);
  assert.equal(eqGainAt('spatial', 99999), EQ_CURVES.spatial.gains[9]);
  assert.equal(eqGainAt('missing', 1000), 0);
  assert.equal(eqGainAt('spatial', NaN), 0);

  const samples = sampleEqCurve('cinema_bass', 33);
  assert.equal(samples.length, 33);
  assert.equal(samples[0].t, 0);
  assert.equal(samples[samples.length - 1].t, 1);
  approx(samples[0].freq, 32, 0.01);
  approx(samples[samples.length - 1].freq, 16000, 0.01);
  for (let i = 1; i < samples.length; i += 1) {
    assert.ok(samples[i].freq > samples[i - 1].freq, 'log-spaced frequencies ascend');
    assert.ok(samples[i].t > samples[i - 1].t);
    assert.ok(Number.isFinite(samples[i].gain));
  }
  assert.equal(sampleEqCurve('spatial', 1).length, 2, 'minimum two points');
});

test('electrochromic dimming labels mirror the protocol DIM_LABELS', () => {
  assert.match(dimLabel(0), /passthrough/i);
  assert.match(dimLabel(5), /blackout/i);
  assert.equal(dimLabel(99), dimLabel(5));
  assert.equal(dimLabel(-4), dimLabel(0));
  assert.equal(dimLabel('2'), dimLabel(2));
});

// ---------------------------------------------------------------------------
// Perspective-curved cinema projector
// ---------------------------------------------------------------------------

test('flat screen projects as a symmetric rectangle with zero curvature bulge', () => {
  const g = computeCinemaGeometry({ screenSize: 200, curvatureDeg: 0, aspectId: '16:9' }, 1000, 600);
  assert.equal(g.segments.length, 29);
  assert.equal(g.outline.length, 58);
  assert.equal(g.radius, null);
  approx(g.bulgePx, 0, 0.05);
  const first = g.segments[0];
  const last = g.segments[g.segments.length - 1];
  approx(first.top.x, g.centerX - (last.top.x - g.centerX), 0.05);
  approx(first.top.y, last.top.y, 0.05);
  approx(first.bottom.y, last.bottom.y, 0.05);
  approx(g.bounds.x + g.bounds.w / 2, g.centerX, 0.05);
  // Every top edge sits on the same horizontal line when flat.
  g.segments.forEach((seg) => approx(seg.top.y, first.top.y, 0.02));
  // Projection centred vertically around centerY and symmetric.
  approx(g.bounds.y + g.bounds.h / 2, g.centerY, 0.05);
  assert.equal(g.aspectRatio, 16 / 9);
  assert.equal(g.aspect.sbs, false);
  // Every outline point lives inside bounds.
  for (const pt of g.outline) {
    assert.ok(pt.x >= g.bounds.x - 0.02 && pt.x <= g.bounds.x + g.bounds.w + 0.02);
    assert.ok(pt.y >= g.bounds.y - 0.02 && pt.y <= g.bounds.y + g.bounds.h + 0.02);
  }
});

test('curvature wraps edges toward the viewer and creates symmetric bulge', () => {
  const flat = computeCinemaGeometry({ screenSize: 220, curvatureDeg: 0, aspectId: '21:9' }, 1000, 600);
  const curved = computeCinemaGeometry({ screenSize: 220, curvatureDeg: 42, aspectId: '21:9' }, 1000, 600);
  assert.ok(curved.radius > 0 && Number.isFinite(curved.radius));
  assert.ok(curved.bulgePx > 0, `curved edges rise above center: ${curved.bulgePx}`);
  assert.ok(curved.bulgePx > flat.bulgePx);
  const left = curved.segments[0];
  const mid = curved.segments[14];
  const right = curved.segments[28];
  // Arc edges are physically closer to the eye than the centre.
  approx(mid.wz, curved.distance, 1e-4);
  assert.ok(left.wz < mid.wz && right.wz < mid.wz);
  approx(left.wz, right.wz, 0.01);
  approx(left.wx, -right.wx, 0.05);
  approx(left.top.y, right.top.y, 0.05);
  // Mid segment is the largest scale (closest is actually edges? edges closer, larger scale).
  assert.ok(left.scale > mid.scale);
  // Aspect ratio and curvature are stored on the geometry result.
  assert.equal(curved.state.curvatureDeg, 42);
  assert.equal(curved.state.screenSize, 220);
  assert.equal(curved.aspectRatio, 21 / 9);

  // Greater curvature for the same curvature angle clamps at 50°.
  const maxCurve = computeCinemaGeometry({ curvatureDeg: 50 }, 1000, 600);
  assert.equal(maxCurve.state.curvatureDeg, 50);
  assert.ok(maxCurve.bulgePx > curved.bulgePx);
});

test('screen size, aspect ratio and dual-eye SBS change the projected geometry', () => {
  const small = computeCinemaGeometry({ screenSize: 100, curvatureDeg: 24 }, 900, 560);
  const large = computeCinemaGeometry({ screenSize: 300, curvatureDeg: 24 }, 900, 560);
  assert.ok(large.bounds.w > small.bounds.w, '300-inch wall projects wider than 100-inch');
  assert.ok(large.bounds.h > small.bounds.h, '300-inch wall projects taller');
  assert.ok(large.bounds.w < 900 && small.bounds.w > 100, 'screen stays within canvas bounds');

  const wide = computeCinemaGeometry({ size: 240, screenSize: 240, curvatureDeg: 20, aspectId: '16:9' }, 900, 560);
  const ultra = computeCinemaGeometry({ screenSize: 240, curvatureDeg: 20, aspectId: '21:9' }, 900, 560);
  const anamorphic = computeCinemaGeometry({ screenSize: 240, curvatureDeg: 20, aspectId: '2.39:1' }, 900, 560);
  const sbs = computeCinemaGeometry({ screenSize: 240, curvatureDeg: 20, aspectId: '3d_sbs' }, 900, 560);
  approx(wide.bounds.w, ultra.bounds.w, 0.1);
  approx(ultra.bounds.w, anamorphic.bounds.w, 0.1);
  assert.ok(anamorphic.bounds.h < ultra.bounds.h && ultra.bounds.h < wide.bounds.h);
  assert.equal(sbs.aspect.sbs, true);
  assert.equal(sbs.aspectRatio, 16 / 9);
  approx(sbs.bounds.w, wide.bounds.w, 0.1);
  approx(sbs.bounds.h, wide.bounds.h, 0.1);

  // Degenerate canvas sizes never produce NaN / Infinity.
  const tiny = computeCinemaGeometry({}, 0, 0);
  for (const value of [tiny.width, tiny.height, tiny.bounds.x, tiny.bounds.y, tiny.bounds.w, tiny.bounds.h, tiny.focal]) {
    assert.ok(Number.isFinite(value), 'geometry stays finite for zero viewport');
  }
});

// ---------------------------------------------------------------------------
// 120Hz Hyper Gaming Lab — sources, cadence, crosshair & HUD palette
// ---------------------------------------------------------------------------

test('gaming source catalog exposes the five required USB-C DP-In profiles', () => {
  const expected = ['Steam Deck 1200p@120Hz', 'PS5 1080p@120Hz', 'Nintendo Switch', 'MacBook Pro', 'Native Blood XR — Aura Pulse'];
  assert.deepEqual(GAMING_SOURCES.map((source) => source.label), expected);
  assert.equal(new Set(GAMING_SOURCES.map((source) => source.id)).size, 5);

  const steam = GAMING_SOURCE_BY_ID.steam_deck;
  assert.equal(steam.resolution, '1200p');
  assert.equal(steam.hz, 120);
  assert.equal(steam.kind, 'dp_in_stream');
  assert.equal(steam.target, 'dpin');
  assert.equal(steam.aspect, 1.6);

  const ps5 = GAMING_SOURCE_BY_ID.ps5;
  assert.equal(ps5.resolution, '1080p');
  assert.equal(ps5.hz, 120);
  assert.equal(ps5.kind, 'dp_in_stream');
  assert.equal(ps5.target, 'dpin');

  const nintendo = GAMING_SOURCE_BY_ID['switch'];
  assert.equal(nintendo.label, 'Nintendo Switch');
  assert.equal(nintendo.hz, 60);
  assert.equal(nintendo.kind, 'dp_in_stream');
  assert.equal(getSourceCadence('switch').frameMs, 16.667);

  const mac = GAMING_SOURCE_BY_ID.macbook;
  assert.equal(mac.label, 'MacBook Pro');
  assert.equal(mac.hz, 120);

  const native = GAMING_SOURCE_BY_ID.native_xr;
  assert.equal(native.label, 'Native Blood XR — Aura Pulse');
  assert.equal(native.kind, 'blood_xr_world');
  assert.equal(native.target, 'bloodhunt');
  assert.equal(native.worldId, 'blood-hunt');
  assert.equal(native.hz, 120);

  for (const source of GAMING_SOURCES) {
    assert.equal(source.latencyMs, 3, `${source.id} uses X1S 3 ms MTP`);
    assert.ok(source.link.length > 5 && source.note.length > 20 && source.status.length > 5);
    assert.ok(source.glyph.length >= 2 && source.glyph.length <= 3);
    assert.ok(source.widthMeters >= 1.5 && source.widthMeters <= 1.9, 'fits gaming cockpit width clamp');
    assert.ok(source.curveDeg >= 28 && source.curveDeg <= 30);
    assert.ok(source.aspect >= 1.5 && source.aspect <= 1.8);
    assert.equal(getSourceCadence(source).hz, source.hz);
  }
  assert.equal(getSourceCadence('steam_deck').frameMs, 8.333);
  assert.equal(getSourceCadence('nope').hz, 60);
});

test('frame cadence math reports 8.333 ms at 120Hz and 16.667 ms at 60Hz', () => {
  assert.equal(frameCadenceMs(120), 8.333);
  assert.equal(frameCadenceMs(60), 16.667);
  assert.equal(frameCadenceMs(90), 11.111);
  assert.equal(frameCadenceMs(72), 13.889);
  assert.equal(HZ120_FRAME_MS, 8.333);
  assert.equal(frameCadenceMs(0), 0);
  assert.equal(frameCadenceMs('fast'), 16.667);
  assert.equal(MOTION_TRACKS.length, 2);
  assert.deepEqual(MOTION_TRACKS.map((track) => track.hz), [120, 60]);
  assert.deepEqual(MOTION_TRACKS.map((track) => track.frameMs), [8.333, 16.667]);
  assert.equal(MOTION_TRACKS[0].ghostFrames, 0);
  assert.ok(MOTION_TRACKS[1].ghostFrames >= 1);
  assert.equal(MOTION_TRACKS[0].color, '#38bdf8');
  assert.equal(MOTION_TRACKS[1].color, '#ff2e58');
});

test('normalizeGamingState validates source, reticle, color and boolean toggles', () => {
  assert.deepEqual(normalizeGamingState(), GAMING_DEFAULTS);
  assert.deepEqual(normalizeGamingState(null), GAMING_DEFAULTS);
  const custom = normalizeGamingState({
    sourceId: 'ps5',
    crosshairStyle: 'chevron',
    hudColor: 'emerald',
    crosshairHud: false,
    fpsOverlay: false,
    lowLatencyMode: false,
    slowMotion: true,
  });
  assert.deepEqual(custom, {
    sourceId: 'ps5',
    crosshairStyle: 'chevron',
    hudColor: 'emerald',
    crosshairHud: false,
    fpsOverlay: false,
    lowLatencyMode: false,
    slowMotion: true,
  });
  const invalid = normalizeGamingState({ sourceId: 'dreamcast', crosshairStyle: 'star', hudColor: 'magenta', crosshairHud: 'no', fpsOverlay: 0 });
  assert.equal(invalid.sourceId, GAMING_DEFAULTS.sourceId);
  assert.equal(invalid.crosshairStyle, GAMING_DEFAULTS.crosshairStyle);
  assert.equal(invalid.hudColor, GAMING_DEFAULTS.hudColor);
  assert.equal(invalid.crosshairHud, GAMING_DEFAULTS.crosshairHud);
  assert.equal(invalid.fpsOverlay, GAMING_DEFAULTS.fpsOverlay);
});

test('samplePursuit holds discrete 120Hz and 60Hz frame positions along the prism track', () => {
  const speed = 0.72;
  // 120Hz: frame hold lasts 8.333ms.
  const a = samplePursuit(0.001, 120, { speed });
  const b = samplePursuit(0.008, 120, { speed });
  const c = samplePursuit(0.009, 120, { speed });
  assert.equal(a.frame, 0);
  assert.equal(b.frame, 0);
  assert.equal(c.frame, 1);
  assert.equal(a.position, b.position, 'held for the first 8.333ms frame');
  assert.notEqual(b.position, c.position, 'advances at the 120Hz boundary');
  assert.equal(a.cadenceMs, 8.333);
  approx(a.frameProgress, 0.12, 1e-3);
  approx(b.frameProgress, 0.96, 1e-3);
  approx(b.holdMs, 8, 1e-3);
  approx(c.position, round(wrap(1 / 120 * speed), 5), 1e-4);
  assert.ok(a.continuous > 0 && a.continuous < 0.01);
  assert.ok(a.continuous !== a.position, 'continuous pursuit and held frame diverge inside a hold');

  // 60Hz: the same instant is a double-length hold with double the jump.
  const s1 = samplePursuit(0.001, 60, { speed });
  const s2 = samplePursuit(0.016, 60, { speed });
  const s3 = samplePursuit(0.017, 60, { speed });
  assert.equal(s1.frame, 0);
  assert.equal(s2.frame, 0);
  assert.equal(s3.frame, 1);
  assert.equal(s1.position, s2.position);
  assert.notEqual(s2.position, s3.position);
  assert.equal(s1.cadenceMs, 16.667);
  approx(s2.holdMs, 16, 1e-3);
  const step120 = c.position - b.position;
  const step60 = s3.position - s2.position;
  approx(step60, step120 * 2, 1e-4);
  assert.ok(s3.position > s2.position, 'prism moves left to right');

  // Deterministic & wraps cleanly.
  assert.deepEqual(samplePursuit(1.25, 120, { speed }), samplePursuit(1.25, 120, { speed }));
  const late = samplePursuit(5.3, 120, { speed });
  assert.ok(late.position >= 0 && late.position < 1);
  assert.ok(late.holdMs >= 0 && late.holdMs < 8.334);
  assert.ok(Number.isFinite(samplePursuit(NaN, 120).position));
  assert.ok(Number.isFinite(samplePursuit(0.5, 0).position));

  // Ghosts: 60Hz smears with previous frames, 120Hz stays crisp.
  const smooth = motionSampleWithGhosts(0.05, 120, { speed });
  assert.equal(smooth.ghosts.length, 0);
  assert.equal(smooth.cadenceMs, 8.333);
  const smear = motionSampleWithGhosts(0.05, 60, { speed });
  assert.equal(smear.ghosts.length, 2);
  assert.equal(smear.ghosts[0].ageFrames, 1);
  assert.equal(smear.ghosts[0].ageMs, 16.667);
  assert.equal(smear.ghosts[1].ageMs, 33.333);
  assert.ok(smear.ghosts[0].alpha > smear.ghosts[1].alpha);
  const explicit = motionSampleWithGhosts(0.05, 120, { ghostFrames: 3 });
  assert.equal(explicit.ghosts.length, 3);
});

function round(value, places = 5) {
  const f = 10 ** places;
  return Math.round(value * f) / f;
}
function wrap(value) {
  return ((value % 1) + 1) % 1;
}

// ---------------------------------------------------------------------------
// Crosshair & additive HUD builder helpers
// ---------------------------------------------------------------------------

test('crosshair styles cover Dot, Cross, Chevron and Circle-Dot with unique geometry', () => {
  assert.deepEqual(CROSSHAIR_STYLES.map((style) => style.label), ['Dot', 'Cross', 'Chevron', 'Circle-Dot']);
  assert.deepEqual(CROSSHAIR_STYLES.map((style) => style.id), ['dot', 'cross', 'chevron', 'circle_dot']);
  for (const style of CROSSHAIR_STYLES) {
    assert.ok(style.blurb.length > 10);
    const geom = crosshairGeometry(style.id, 100, 80, 40);
    assert.equal(geom.style, style.id);
    assert.equal(geom.cx, 100);
    assert.equal(geom.cy, 80);
    assert.equal(geom.size, 40);
    assert.ok(geom.strokeWidth >= 1.5);
    const paths = geom.circles.length + geom.lines.length + geom.dots.length;
    assert.ok(paths >= 2, `${style.id} draws visible geometry`);
    for (const circle of geom.circles) {
      approx(circle.cx, 100, 0.01);
      approx(circle.cy, 80, 0.01);
      assert.ok(circle.r > 2 && circle.r <= 20);
    }
    for (const line of geom.lines) {
      for (const key of ['x1', 'y1', 'x2', 'y2']) assert.ok(Number.isFinite(line[key]));
      assert.ok(Math.hypot(line.x2 - line.x1, line.y2 - line.y1) > 2);
    }
    for (const dot of geom.dots) {
      assert.ok(Number.isFinite(dot.cx) && Number.isFinite(dot.cy) && dot.r > 0);
    }
  }

  const dot = crosshairGeometry('dot', 0, 0, 50);
  assert.equal(dot.dots.length, 1);
  assert.equal(dot.circles.length, 1);
  assert.equal(dot.lines.length, 0);
  assert.equal(dot.circles[0].fill, false);

  const cross = crosshairGeometry('cross', 0, 0, 50);
  assert.equal(cross.lines.length, 4);
  assert.equal(cross.dots.length, 1);
  // Four stems are symmetric about the centre and leave a gap in the middle.
  const lengths = cross.lines.map((line) => Math.hypot(line.x2 - line.x1, line.y2 - line.y1));
  lengths.forEach((len) => approx(len, lengths[0], 0.01));
  for (const line of cross.lines) {
    const midX = (line.x1 + line.x2) / 2;
    const midY = (line.y1 + line.y2) / 2;
    assert.ok(Math.hypot(midX, midY) > 4, 'stem stops short of the centre');
  }

  const chevron = crosshairGeometry('chevron', 0, 0, 50);
  assert.equal(chevron.lines.length, 4);
  assert.equal(chevron.dots.length, 1);
  approx(chevron.lines[0].x1, -chevron.lines[1].x2, 0.01);
  approx(chevron.lines[0].y2, chevron.lines[1].y1, 0.01);
  assert.ok(chevron.lines[0].y2 < chevron.lines[0].y1, 'chevron apex points up');
  assert.ok(chevron.dots[0].cy > 0, 'anchor dot sits below the apex');
  assert.ok(chevron.lines[2].weight < chevron.lines[0].weight, 'inner chevron is lighter');

  const circled = crosshairGeometry('circle_dot', 0, 0, 50);
  assert.equal(circled.circles.length, 1);
  assert.equal(circled.circles[0].fill, false);
  assert.equal(circled.dots.length, 1);
  assert.equal(circled.lines.length, 4);
  assert.ok(circled.dots[0].r >= 2);
  assert.ok(circled.circles[0].r > circled.dots[0].r);

  // Invalid style falls back to Dot; geometry scales with size.
  assert.equal(crosshairGeometry('laser', 10, 10, 30).style, 'dot');
  assert.equal(crosshairGeometry('dot', 0, 0, 80).dots[0].r, 80 * 0.13);
  assert.equal(crosshairGeometry('dot', 0, 0, 1).size, 6, 'minimum reticle size guard');
});

test('HUD colors are crimson, cyan and emerald with exact optical hex values', () => {
  assert.deepEqual(HUD_COLORS.map((color) => color.id), ['crimson', 'cyan', 'emerald']);
  assert.deepEqual(HUD_COLORS.map((color) => color.label), ['Crimson', 'Cyan', 'Emerald']);
  assert.equal(HUD_COLOR_BY_ID.crimson.hex, '#ff2e58');
  assert.equal(HUD_COLOR_BY_ID.cyan.hex, '#38bdf8');
  assert.equal(HUD_COLOR_BY_ID.emerald.hex, '#2dffb3');
  for (const color of HUD_COLORS) assert.match(color.hex, /^#[0-9a-f]{6}$/);
});

// ---------------------------------------------------------------------------
// Protocol command plans
// ---------------------------------------------------------------------------

test('buildCinemaCommandPlan emits valid protocol commands conditioned on context', () => {
  const plan = buildCinemaCommandPlan({ screenSize: 280, curvatureDeg: 46, dimming: 4, aspectId: '2.39:1', ambientGlow: true, eqId: 'cinema_bass' });
  assert.deepEqual(plan.map((entry) => entry.name), ['switch_mode', 'set_electrochromic_dimming', 'audio_control']);
  assert.deepEqual(plan[0].args, { mode: 'imax_cinema' });
  assert.deepEqual(plan[1].args, { level: 4 });
  assert.deepEqual(plan[2].args, { eqPreset: 'cinema_bass' });

  const voice = buildCinemaCommandPlan({ eqId: 'voice_clarity', dimming: 0 });
  assert.deepEqual(voice[1].args, { level: 0 });
  assert.deepEqual(voice[2].args, { eqPreset: 'voice_clarity' });

  // Ambient toggle is only sent when the desired state differs from the live world.
  const noToggle = buildCinemaCommandPlan({ ambientGlow: true }, { ambientGlow: true });
  assert.equal(noToggle.some((entry) => entry.name === 'media_control'), false);
  const toggleOff = buildCinemaCommandPlan({ ambientGlow: false }, { ambientGlow: true });
  assert.deepEqual(toggleOff.find((entry) => entry.name === 'media_control').args, { action: 'toggle_ambient_glow' });
  const toggleOn = buildCinemaCommandPlan({ ambientGlow: true }, { ambientGlow: false });
  assert.deepEqual(toggleOn.at(-1).args, { action: 'toggle_ambient_glow' });

  // Move/resize is planned when a current window width is known and clamped to protocol scale bounds.
  const resized = buildCinemaCommandPlan({ screenSize: 300, curvatureDeg: 50 }, { windowWidth: 1.5, windowId: 'panel-07' });
  const move = resized.find((entry) => entry.name === 'move_resize_window');
  assert.deepEqual(move.args, { windowId: 'panel-07', curveDeg: 50, scale: round(2.8 / 1.5, 4) });
  const shrunk = buildCinemaCommandPlan({ screenSize: 100 }, { windowWidth: 2.6, windowId: 'panel-02' });
  assert.equal(shrunk.find((entry) => entry.name === 'move_resize_window').args.scale, round(1.9 / 2.6, 4));
  const clampedMove = buildCinemaCommandPlan({ screenSize: 300 }, { windowWidth: 0.35 });
  assert.ok(clampedMove.find((entry) => entry.name === 'move_resize_window').args.scale <= 3.0);
  assert.equal(clampedMove.find((entry) => entry.name === 'move_resize_window').args.windowId, 'focused');
  // No window width → no move/resize op.
  assert.equal(buildCinemaCommandPlan({}, { windowWidth: 0 }).some((entry) => entry.name === 'move_resize_window'), false);
});

test('buildGamingCommandPlan emits valid protocol commands for every source and toggle state', () => {
  const plan = buildGamingCommandPlan({ sourceId: 'steam_deck', crosshairStyle: 'chevron', hudColor: 'emerald', crosshairHud: true, fpsOverlay: true, lowLatencyMode: true });
  assert.deepEqual(plan.map((entry) => entry.name), [
    'switch_mode',
    'set_refresh_rate',
    'set_electrochromic_dimming',
    'gaming_profile',
    'audio_control',
    'open_app',
  ]);
  assert.deepEqual(plan[0].args, { mode: 'hyper_gaming' });
  assert.deepEqual(plan[1].args, { hz: 120 });
  assert.deepEqual(plan[2].args, { level: 4 });
  assert.deepEqual(plan[3].args, { dpInEnabled: true, lowLatencyMode: true, fpsOverlay: true, crosshairHud: true });
  assert.deepEqual(plan[4].args, { eqPreset: 'gaming_footsteps' });
  assert.deepEqual(plan[5].args, {
    target: 'dpin',
    kind: 'dp_in_stream',
    slot: 'center',
    widthMeters: GAMING_SOURCE_BY_ID.steam_deck.widthMeters,
    aspectRatio: 1.6,
    curveDeg: 30,
  });

  const toggledOff = buildGamingCommandPlan({ sourceId: 'ps5', crosshairHud: false, fpsOverlay: false, lowLatencyMode: false });
  assert.deepEqual(toggledOff[3].args, { dpInEnabled: true, lowLatencyMode: false, fpsOverlay: false, crosshairHud: false });
  assert.equal(toggledOff[5].args.target, 'dpin');
  assert.equal(toggledOff[5].args.aspectRatio, 16 / 9);

  const nintendo = buildGamingCommandPlan({ sourceId: 'switch' });
  assert.equal(nintendo[1].args.hz, 120, 'Aura panel always locks to 120Hz');
  assert.equal(nintendo[5].args.target, 'dpin');
  assert.equal(nintendo[5].args.aspectRatio, 16 / 9);

  const native = buildGamingCommandPlan({ sourceId: 'native_xr', lowLatencyMode: true });
  assert.deepEqual(native[3].args, { dpInEnabled: false, lowLatencyMode: true, fpsOverlay: true, crosshairHud: true });
  assert.equal(native[5].args.target, 'bloodhunt');
  assert.equal(native[5].args.kind, 'blood_xr_world');
  assert.equal('worldId' in native[5].args, false, 'open_app protocol payload only uses documented fields');

  // Every op name is a real command in the shared protocol.
  const known = new Set(['switch_mode', 'set_refresh_rate', 'set_electrochromic_dimming', 'gaming_profile', 'audio_control', 'open_app', 'move_resize_window', 'media_control']);
  for (const entry of [...plan, ...toggledOff, ...native, ...buildCinemaCommandPlan({}, { ambientGlow: false, windowWidth: 2 })]) {
    assert.ok(known.has(entry.name), `known command ${entry.name}`);
  }
});

// ---------------------------------------------------------------------------
// Live SpatialWorld integration
// ---------------------------------------------------------------------------

test('applyCinemaToWorld syncs mode, dimming, EQ, glow, curvature, size and aspect into SpatialWorld', () => {
  const world = freshWorld();
  const beforeRevision = world.revision;
  const result = applyCinemaToWorld(world, {
    screenSize: 300,
    curvatureDeg: 48,
    dimming: 5,
    aspectId: '2.39:1',
    ambientGlow: false,
    eqId: 'cinema_bass',
  });
  assert.equal(result.ok, true, result.error || 'apply succeeds');
  assert.equal(result.state.aspectId, '2.39:1');
  assert.ok(result.records.length >= 5);
  assert.ok(result.records.every((record) => record.ok === true));
  assert.deepEqual(result.records.map((record) => record.name), [
    'switch_mode',
    'set_electrochromic_dimming',
    'audio_control',
    'media_control',
    'move_resize_window',
  ]);
  assert.ok(world.revision > beforeRevision);
  assert.equal(world.mode, 'imax_cinema');
  assert.equal(world.layout, 'cinema_hero');
  assert.equal(world.dimming, 5);
  assert.equal(world.autoDimming, false);
  assert.equal(world.refreshHz, 90);
  assert.equal(world.audio.eqPreset, 'cinema_bass');
  assert.equal(world.media.ambientGlow, false);

  const hero = world.windows.find((win) => win.id === world.focusId);
  assert.ok(hero, 'focused hero window exists');
  assert.equal(hero.kind, 'media_player');
  assert.equal(hero.id, result.windowId);
  assert.equal(hero.curve, 48);
  approx(hero.w, 2.8, 1e-3);
  approx(hero.aspect, 2.39, 1e-4);
  approx(hero.h, round(hero.w / 2.39, 4), 1e-3);
  assert.equal(hero.sbs, false);
  assert.equal(hero.manual, true);
  assert.equal(hero.cinemaLab.aspectId, '2.39:1');
  assert.equal(hero.cinemaLab.screenSize, 300);
  assert.equal(hero.cinemaLab.ambientGlow, false);
  assert.equal(hero.cinemaLab.eqId, 'cinema_bass');

  // Second apply with ambient glow restored and 3D SBS at 100".
  const sbs = applyCinemaToWorld(world, {
    screenSize: 100,
    curvatureDeg: 12,
    dimming: 3,
    aspectId: '3d_sbs',
    ambientGlow: true,
    eqId: 'voice_clarity',
  });
  assert.equal(sbs.ok, true, sbs.error || 'SBS apply succeeds');
  assert.deepEqual(sbs.records.map((record) => record.name), [
    'switch_mode',
    'set_electrochromic_dimming',
    'audio_control',
    'media_control',
    'move_resize_window',
  ]);
  assert.equal(world.media.ambientGlow, true);
  assert.equal(world.dimming, 3);
  assert.equal(world.audio.eqPreset, 'voice_clarity');
  const sbsHero = world.windows.find((win) => win.id === world.focusId);
  assert.equal(sbsHero.sbs, true);
  assert.equal(sbsHero.curve, 12);
  approx(sbsHero.w, 1.9, 1e-3);
  approx(sbsHero.aspect, 16 / 9, 1e-4);
  approx(sbsHero.h, round(sbsHero.w / (16 / 9), 4), 1e-3);
  assert.equal(sbsHero.aspect && sbsHero.cinemaLab.aspectId, '3d_sbs');

  // Third apply: matching glow state emits no media_control toggle.
  const steady = applyCinemaToWorld(world, {
    screenSize: 200,
    curvatureDeg: 30,
    dimming: 4,
    aspectId: '21:9',
    ambientGlow: true,
    eqId: 'spatial',
  });
  assert.equal(steady.ok, true);
  assert.equal(steady.records.some((record) => record.name === 'media_control'), false);
  approx(world.windows.find((win) => win.id === world.focusId).w, cinemaScreenWidthMeters(200), 1e-3);
});

test('applyCinemaToWorld handles an empty world, bad input and broken worlds without throwing', () => {
  const blank = freshWorld({ seed: false });
  const seeded = applyCinemaToWorld(blank, { screenSize: 180, curvatureDeg: 20, dimming: 2, aspectId: '16:9', ambientGlow: true, eqId: 'spatial' });
  assert.equal(seeded.ok, true, seeded.error || 'empty world bootstraps a cinema panel');
  assert.equal(blank.mode, 'imax_cinema');
  assert.ok(blank.windows.length >= 1);
  const hero = blank.windows.find((win) => win.id === blank.focusId);
  assert.equal(hero.cinemaLab.aspectId, '16:9');

  assert.equal(applyCinemaToWorld(null, {}).ok, false);
  assert.match(applyCinemaToWorld(undefined, {}).error, /No live simulator/i);
  const noExecute = applyCinemaToWorld({}, {});
  assert.equal(noExecute.ok, false);
  assert.deepEqual(noExecute.records, []);

  const throwingWorld = {
    windows: [],
    focusId: null,
    execute() {
      throw new Error('stage offline');
    },
  };
  const failed = applyCinemaToWorld(throwingWorld, {});
  assert.equal(failed.ok, false);
  assert.match(failed.error, /stage offline/);
  assert.equal(failed.records.length, 3);
  assert.ok(failed.records.every((record) => record.ok === false));

  const rejectingWorld = {
    windows: [],
    focusId: null,
    execute(name) {
      return name === 'switch_mode' ? { ok: false, name, message: 'Nope' } : { ok: true, name, message: 'ok' };
    },
  };
  const rejected = applyCinemaToWorld(rejectingWorld, {});
  assert.equal(rejected.ok, false);
  assert.equal(rejected.error, 'Nope');
  // NaN / junk input normalizes to defaults before touching the world.
  const junk = applyCinemaToWorld(freshWorld(), { screenSize: 'huge', curvatureDeg: null, dimming: 'x', aspectId: '9:16', eqId: 'nope' });
  assert.equal(junk.ok, true);
  assert.equal(junk.state.screenSize, CINEMA_DEFAULTS.screenSize);
  assert.equal(junk.state.aspectId, CINEMA_DEFAULTS.aspectId);
});

test('applyGamingToWorld syncs Hyper Gaming mode, 120Hz, source, HUD profile and reticle metadata', () => {
  const world = freshWorld();
  const result = applyGamingToWorld(world, {
    sourceId: 'ps5',
    crosshairStyle: 'chevron',
    hudColor: 'emerald',
    crosshairHud: true,
    fpsOverlay: false,
    lowLatencyMode: false,
    slowMotion: true,
  });
  assert.equal(result.ok, true, result.error || 'gaming apply succeeds');
  assert.ok(result.records.every((record) => record.ok === true));
  assert.deepEqual(result.records.map((record) => record.name), [
    'switch_mode',
    'set_refresh_rate',
    'set_electrochromic_dimming',
    'gaming_profile',
    'audio_control',
    'open_app',
  ]);
  assert.equal(world.mode, 'hyper_gaming');
  assert.equal(world.layout, 'gaming_cockpit');
  assert.equal(world.refreshHz, 120);
  assert.equal(world.dimming, 4);
  assert.equal(world.audio.eqPreset, 'gaming_footsteps');
  assert.equal(world.gaming.dpInEnabled, true);
  assert.equal(world.gaming.lowLatencyMode, false);
  assert.equal(world.gaming.fpsOverlay, false);
  assert.equal(world.gaming.crosshairHud, true);
  assert.equal(world.gaming.dpInSource, 'ps5');
  assert.equal(world.gaming.crosshairStyle, 'chevron');
  assert.equal(world.gaming.hudColor, 'emerald');
  assert.equal(world.gaming.hudColorHex, '#2dffb3');
  assert.equal(result.source.id, 'ps5');
  assert.equal(result.state.slowMotion, true);

  const win = world.windows.find((item) => item.id === world.focusId);
  assert.equal(win.id, result.windowId);
  assert.equal(win.appId, 'dpin');
  assert.equal(win.kind, 'dp_in_stream');
  assert.equal(win.screen, 'gaming');
  assert.equal(win.dpInSource, 'ps5');
  assert.equal(win.crosshairStyle, 'chevron');
  assert.equal(win.hudColor, '#2dffb3');
  assert.equal(win.curve, 30);
  approx(win.aspect, 16 / 9, 1e-4);
  approx(win.w, GAMING_SOURCE_BY_ID.ps5.widthMeters, 1e-3);
  approx(win.h, round(win.w / (16 / 9), 4), 1e-3);
  assert.ok(world.windows.some((item) => item.appId === 'steamlink'), 'gaming preset keeps Steam Link alongside');

  // Re-applying with a Steam Deck source focuses the 16:10 DP-In feed.
  const deck = applyGamingToWorld(world, { sourceId: 'steam_deck', crosshairStyle: 'circle_dot', hudColor: 'cyan' });
  assert.equal(deck.ok, true);
  const deckWin = world.windows.find((item) => item.id === world.focusId);
  assert.equal(deckWin.dpInSource, 'steam_deck');
  approx(deckWin.aspect, 1.6, 1e-4);
  assert.equal(deckWin.crosshairStyle, 'circle_dot');
  assert.equal(deckWin.hudColor, '#38bdf8');
  assert.equal(world.gaming.hudColorHex, '#38bdf8');
  assert.equal(world.gaming.crosshairStyle, 'circle_dot');
});

test('applyGamingToWorld launches a native Blood XR window for Native Blood XR — Aura Pulse', () => {
  const world = freshWorld();
  const result = applyGamingToWorld(world, {
    sourceId: 'native_xr',
    crosshairStyle: 'dot',
    hudColor: 'crimson',
    crosshairHud: true,
    fpsOverlay: true,
    lowLatencyMode: true,
  });
  assert.equal(result.ok, true, result.error || 'native XR apply succeeds');
  assert.equal(world.mode, 'hyper_gaming');
  assert.equal(world.refreshHz, 120);
  assert.equal(world.gaming.dpInEnabled, false);
  assert.equal(world.gaming.dpInSource, 'native_xr');
  assert.equal(world.gaming.hudColorHex, '#ff2e58');
  const focus = world.windows.find((win) => win.id === world.focusId);
  assert.equal(focus.appId, 'bloodhunt');
  assert.equal(focus.kind, 'blood_xr_world');
  assert.equal(focus.worldId, 'blood-hunt');
  assert.equal(focus.dpInSource, 'native_xr');
  assert.equal(focus.crosshairStyle, 'dot');
  assert.equal(focus.hudColor, '#ff2e58');
  assert.equal(focus.curve, 30);
  approx(focus.w, GAMING_SOURCE_BY_ID.native_xr.widthMeters, 1e-3);
  assert.equal(world.lastResult.name, 'open_app');
  assert.equal(world.lastResult.ok, true);

  // Switch source still maps onto the DP-In handler with its 60Hz signal metadata.
  const nintendoWorld = freshWorld();
  const nintendo = applyGamingToWorld(nintendoWorld, { sourceId: 'switch', fpsOverlay: true, crosshairHud: false });
  assert.equal(nintendo.ok, true);
  assert.equal(nintendo.source.hz, 60);
  assert.equal(nintendoWorld.refreshHz, 120);
  assert.equal(nintendoWorld.gaming.crosshairHud, false);
  assert.equal(nintendoWorld.gaming.fpsOverlay, true);
  assert.equal(nintendoWorld.gaming.dpInEnabled, true);
  assert.equal(nintendoWorld.windows.find((win) => win.id === nintendoWorld.focusId).appId, 'dpin');
});

test('applyGamingToWorld guards against missing or broken worlds', () => {
  const missing = applyGamingToWorld(null, {});
  assert.equal(missing.ok, false);
  assert.match(missing.error, /No live simulator/i);
  assert.deepEqual(missing.records, []);
  assert.equal(missing.source.id, GAMING_DEFAULTS.sourceId);
  assert.equal(applyGamingToWorld({}, {}).ok, false);

  const broken = {
    windows: [],
    focusId: null,
    execute() {
      throw new Error('bus lost');
    },
  };
  const failed = applyGamingToWorld(broken, { sourceId: 'ps5' });
  assert.equal(failed.ok, false);
  assert.match(failed.error, /bus lost/);
  assert.equal(failed.records.length, 6);
  assert.ok(failed.records.every((record) => record.ok === false));

  // The world shipped with the site remains healthy after a full lab sync.
  const live = freshWorld();
  applyCinemaToWorld(live, { screenSize: 260, curvatureDeg: 40, dimming: 5, aspectId: '21:9', ambientGlow: true, eqId: 'cinema_bass' });
  applyGamingToWorld(live, { sourceId: 'steam_deck', crosshairStyle: 'cross', hudColor: 'cyan' });
  assert.equal(live.mode, 'hyper_gaming');
  assert.equal(live.windows.every((win) => Number.isFinite(win.x) && Number.isFinite(win.y) && Number.isFinite(win.z) && Number.isFinite(win.w) && Number.isFinite(win.h)), true);
  assert.equal(live.history.slice(-12).every((entry) => entry.ok), true, 'all recent protocol calls succeeded');
});

// ---------------------------------------------------------------------------
// UI contract, required copy & mount guards
// ---------------------------------------------------------------------------

test('markup templates expose every required cinema control, gaming control and canvas', () => {
  // Cinema sliders and ranges
  assert.ok(jsSource.includes("label: 'Virtual Screen Size'"));
  assert.ok(jsSource.includes("label: 'Screen Curvature'"));
  assert.ok(jsSource.includes("label: 'Electrochromic Dimming'"));
  const screenBlock = /key: 'screenSize'[\s\S]*?hint:/.exec(jsSource);
  assert.ok(screenBlock, 'screen size range block exists');
  assert.match(screenBlock[0], /min: 100,/);
  assert.match(screenBlock[0], /max: 300,/);
  assert.match(screenBlock[0], /step: 5,/);
  const curveBlock = /key: 'curvatureDeg'[\s\S]*?hint:/.exec(jsSource);
  assert.ok(curveBlock, 'curvature range block exists');
  assert.match(curveBlock[0], /min: 0,/);
  assert.match(curveBlock[0], /max: 50,/);
  assert.match(curveBlock[0], /step: 1,/);
  const dimBlock = /key: 'dimming'[\s\S]*?hint:/.exec(jsSource);
  assert.ok(dimBlock, 'dimming range block exists');
  assert.match(dimBlock[0], /min: 0,/);
  assert.match(dimBlock[0], /max: 5,/);
  assert.ok(jsSource.includes("['100\"', '300\"']"), '100" → 300" scale labels present');
  assert.ok(jsSource.includes("['0° flat', '50° wrap']"));

  for (const marker of [
    'Virtual Screen Size',
    'Screen Curvature',
    'Electrochromic Dimming',
    '2.39:1 Anamorphic',
    '3D SBS',
    '16:9',
    '21:9',
    'Ambient Reactive Glow',
    'BOSE OPEN-EAR EQ',
    'Spatial',
    'Cinema Bass',
    'Voice Clarity',
    'data-cinema-slider',
    'data-cinema-aspect',
    'data-cinema-eq',
    'data-cinema-toggle="ambientGlow"',
    'data-exp-canvas="cinema"',
    'data-exp-canvas="eq"',
    'Apply to Live Simulator',
    'data-exp-apply="cinema"',
  ]) {
    assert.ok(jsSource.includes(marker), `cinema UI marker: ${marker}`);
  }

  for (const marker of [
    "label: '120 Hz'",
    "label: '60 Hz'",
    'TRACK',
    '8.33 ms / frame',
    '16.67 ms / frame',
    'X1S · 3 ms MTP',
    '8.33 ms',
    '16.67 ms',
    'Slow-mo ×0.2',
    'USB-C DP-IN SOURCE',
    'ACTIVE DP-IN SOURCE',
    'Steam Deck 1200p@120Hz',
    'PS5 1080p@120Hz',
    'Nintendo Switch',
    'MacBook Pro',
    'Native Blood XR — Aura Pulse',
    'ADDITIVE-OPTICS HUD BUILDER',
    'Dot',
    'Cross',
    'Chevron',
    'Circle-Dot',
    'Crimson',
    'Cyan',
    'Emerald',
    'data-gaming-source',
    'data-hud-style',
    'data-hud-color',
    'data-gaming-toggle="slowMotion"',
    "key: 'crosshairHud'",
    "key: 'fpsOverlay'",
    "key: 'lowLatencyMode'",
    'data-${family}-toggle="${key}"',
    'data-exp-canvas="motion"',
    'data-exp-canvas="hud"',
    'data-exp-apply="gaming"',
  ]) {
    assert.ok(jsSource.includes(marker), `gaming UI marker: ${marker}`);
  }
  // One primary apply button label per lab plus accessible canvas labels.
  assert.equal((jsSource.match(/Apply to Live Simulator/g) || []).length >= 2, true);
  for (const canvas of ['cinema', 'eq', 'motion', 'hud']) {
    assert.ok(jsSource.includes(`data-exp-canvas="${canvas}"`), `canvas hook ${canvas}`);
  }
  // All canvases are labelled for assistive tech.
  assert.ok((jsSource.match(/role="img"/g) || []).length >= 4);
  assert.ok((jsSource.match(/aria-label="[^"]*(cinema|equalizer|comparator|crosshair)[^"]*"/gi) || []).length >= 4);
  // Static template markup never interpolates raw user input.
  assert.equal(/innerHTML\s*=\s*[^;`]*\$\{/.test(jsSource.replace(/escapeHtml\([^)]*\)/g, '')), false);
});

test('mountExperienceDemos returns null for missing containers and wires destroy/isolation hooks', () => {
  assert.equal(mountExperienceDemos(null), null);
  assert.equal(mountExperienceDemos(undefined), null);
  assert.equal(mountExperienceDemos({}), null);
  assert.equal(mountExperienceDemos('not-an-element'), null);

  // Mount lifecycle wiring is present in source (DOM behaviour is covered in browser QA).
  for (const hook of ['ResizeObserver', 'IntersectionObserver', 'requestAnimationFrame', 'cancelAnimationFrame', 'prefers-reduced-motion', 'CustomEvent', 'aura:experience-apply', 'destroy()']) {
    assert.ok(jsSource.includes(hook), `controller handles ${hook}`);
  }
  assert.ok(jsSource.includes('mountedInstances'), 're-mounts tear down their previous controller');
  assert.ok(jsSource.includes('const controller = {'), 'mount returns a controller');
  assert.ok(jsSource.includes('setCinemaState') && jsSource.includes('setGamingState'), 'controller exposes state setters');
  assert.ok(jsSource.includes('applyCinema,') && jsSource.includes('applyGaming,'), 'controller exposes apply methods');
  // Default export mirrors the named mount function.
  assert.match(jsSource, /export default mountExperienceDemos;/);
});
