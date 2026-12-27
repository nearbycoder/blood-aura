import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';

import {
  ADDITIVE_PALETTES,
  AMBIENT_MAX_LUX,
  AMBIENT_MIN_LUX,
  CVD_MODES,
  CVD_MODE_IDS,
  DEFAULT_PPD,
  ELECTROCHROMIC_TRANSMITTANCE,
  LEGIBILITY_COMFORTABLE_PX,
  LEGIBILITY_CRISP_PX,
  OPTICS_LAB_CSS,
  OPTICS_LAB_STYLE_ID,
  PALETTE_IDS,
  PEAK_OLED_NITS,
  SP_PHYSICAL_METERS,
  WCAG_AA_RATIO,
  WCAG_AAA_RATIO,
  computeAdditiveContrastRatio,
  computeAngularLegibility,
  computeContrastRatio,
  computeRelativeLuminance,
  daltonizeRgb,
  electrochromicTransmittance,
  ensureOpticsLabStyles,
  gradeWcagContrast,
  luxToSceneNits,
  mountOpticsAccessibilityLab,
  normalizeCvdMode,
  parseRgb,
  rgbToCss,
  rgbToHex,
  simulateCvdRgb,
  simulatedDistance,
} from '../site/js/optics-accessibility-lab.js';

const JS_PATH = resolve('site/js/optics-accessibility-lab.js');

/* ── Mock DOM helpers ───────────────────────────────────────────────────── */

function createMockElement(tagName = 'div', attrs = {}) {
  const listeners = new Map();
  const attributes = new Map(Object.entries(attrs));
  const classSet = new Set();
  return {
    tagName: String(tagName).toUpperCase(),
    id: attrs.id || '',
    textContent: '',
    innerHTML: '',
    value: attrs.value ?? '',
    checked: Boolean(attrs.checked),
    style: {},
    attributes,
    classList: {
      add: (name) => classSet.add(name),
      remove: (name) => classSet.delete(name),
      contains: (name) => classSet.has(name),
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    },
    dispatch(type, event = {}) {
      const payload = { target: this, ...event };
      for (const fn of listeners.get(type) || []) fn(payload);
    },
    listenerCount(type) {
      return listeners.get(type)?.size || 0;
    },
    setAttribute(name, value) {
      attributes.set(name, String(value));
    },
    getAttribute(name) {
      return attributes.has(name) ? attributes.get(name) : null;
    },
  };
}

function createMockEnvironment() {
  const queryMap = new Map();
  const container = createMockElement('div');
  container.querySelector = (selector) => {
    if (!queryMap.has(selector)) {
      queryMap.set(selector, createMockElement('div'));
    }
    return queryMap.get(selector);
  };
  container.querySelectorAll = () => [];
  container.element = (selector) => container.querySelector(selector);

  const headChildren = [];
  const doc = {
    head: {
      children: headChildren,
      appendChild(el) {
        headChildren.push(el);
        return el;
      },
    },
    createElement(tag) {
      return createMockElement(tag);
    },
  };
  container.ownerDocument = doc;
  return { container, doc, headChildren };
}

/* ── 1. Module integrity & API ──────────────────────────────────────────── */

test('optics-accessibility-lab module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/optics-accessibility-lab.js exists');
  const source = readFileSync(JS_PATH, 'utf8');
  assert.ok(source.length > 12000, `module is substantial (${source.length} bytes)`);
  assert.ok(statSync(JS_PATH).size > 100);
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
});

test('module exports the complete public API and default mount', () => {
  assert.equal(typeof mountOpticsAccessibilityLab, 'function');
  assert.equal(typeof simulateCvdRgb, 'function');
  assert.equal(typeof daltonizeRgb, 'function');
  assert.equal(typeof computeRelativeLuminance, 'function');
  assert.equal(typeof computeAdditiveContrastRatio, 'function');
  assert.equal(typeof computeAngularLegibility, 'function');
  assert.equal(typeof ensureOpticsLabStyles, 'function');
  assert.ok(CVD_MODE_IDS.length === 5);
  assert.equal(PALETTE_IDS.length, 4);
  assert.equal(PEAK_OLED_NITS, 1050);
  assert.equal(DEFAULT_PPD, 32);
  assert.equal(WCAG_AA_RATIO, 4.5);
  assert.equal(WCAG_AAA_RATIO, 7.0);
});

/* ── 2. Color parsing & formatting ──────────────────────────────────────── */

test('parseRgb parses hex, short hex, rgb() strings, arrays and objects', () => {
  assert.deepEqual(parseRgb('#FF8000'), [255, 128, 0]);
  assert.deepEqual(parseRgb('#f80'), [255, 136, 0]);
  assert.deepEqual(parseRgb('rgb(12, 34, 56)'), [12, 34, 56]);
  assert.deepEqual(parseRgb([1, 2, 3]), [1, 2, 3]);
  assert.deepEqual(parseRgb({ r: 9, g: 8, b: 7 }), [9, 8, 7]);
  assert.deepEqual(parseRgb([300, -20, 12.6]), [255, 0, 13]);
  assert.throws(() => parseRgb('#12'), /Expected #RRGGBB/);
  assert.throws(() => parseRgb('not-a-color'));
  assert.throws(() => parseRgb(null));
});

test('rgbToHex and rgbToCss format colors consistently', () => {
  assert.equal(rgbToHex([255, 0, 128]), '#FF0080');
  assert.equal(rgbToHex({ r: 0, g: 0, b: 0 }), '#000000');
  assert.equal(rgbToCss([1, 2, 3]), 'rgb(1, 2, 3)');
});

/* ── 3. Machado CVD simulation ──────────────────────────────────────────── */

test('CVD_MODES defines all five modes with 3×3 linear-RGB matrices', () => {
  assert.deepEqual(CVD_MODE_IDS, [
    'NONE',
    'PROTANOPIA',
    'DEUTERANOPIA',
    'TRITANOPIA',
    'ACHROMATOPSIA',
  ]);
  for (const id of CVD_MODE_IDS) {
    const mode = CVD_MODES[id];
    assert.equal(mode.id, id);
    assert.equal(typeof mode.label, 'string');
    assert.equal(mode.matrix.length, 3);
    for (const row of mode.matrix) {
      assert.equal(row.length, 3);
      assert.ok(row.every((n) => Number.isFinite(n)));
    }
  }
  assert.deepEqual(CVD_MODES.NONE.matrix, [[1, 0, 0], [0, 1, 0], [0, 0, 1]]);
});

test('Machado matrices match the Android OpticalAccessibilityEngine.kt values', () => {
  assert.deepEqual(CVD_MODES.PROTANOPIA.matrix, [
    [0.152286, 1.052583, -0.204868],
    [0.114503, 0.786281, 0.099216],
    [-0.003882, -0.048116, 1.051998],
  ]);
  assert.deepEqual(CVD_MODES.DEUTERANOPIA.matrix, [
    [0.367322, 0.860646, -0.227968],
    [0.280085, 0.672501, 0.047413],
    [-0.011820, 0.042940, 0.968881],
  ]);
  assert.deepEqual(CVD_MODES.TRITANOPIA.matrix, [
    [1.255528, -0.076749, -0.178779],
    [-0.078411, 0.930809, 0.147602],
    [0.004733, 0.691367, 0.303900],
  ]);
  for (const row of CVD_MODES.ACHROMATOPSIA.matrix) {
    assert.deepEqual(row, [0.2126, 0.7152, 0.0722]);
  }
});

test('simulateCvdRgb is identity at severity 0 and for NONE', () => {
  const colors = [[255, 0, 0], [0, 255, 0], [0, 0, 255], [123, 45, 67], [0, 0, 0], [255, 255, 255]];
  for (const mode of CVD_MODE_IDS) {
    for (const color of colors) {
      assert.deepEqual(simulateCvdRgb(color, mode, 0), color, `${mode} severity 0`);
    }
  }
  for (const color of colors) {
    assert.deepEqual(simulateCvdRgb(color, 'NONE', 1), color);
  }
});

test('simulateCvdRgb clamps severity and normalizes mode aliases', () => {
  const color = [200, 60, 120];
  const full = simulateCvdRgb(color, 'DEUTERANOPIA', 1);
  assert.deepEqual(simulateCvdRgb(color, 'DEUTERANOPIA', 9), full);
  assert.deepEqual(simulateCvdRgb(color, 'deuteranopia', 1), full);
  assert.deepEqual(simulateCvdRgb(color, 'Deuteranomaly', 1), full);
  assert.deepEqual(simulateCvdRgb(color, 'deutan', 1), full);
  assert.deepEqual(simulateCvdRgb(color, 'not-a-mode', 1), color);
  assert.equal(normalizeCvdMode('standard'), 'NONE');
  assert.equal(normalizeCvdMode('Protan'), 'PROTANOPIA');
  assert.equal(normalizeCvdMode('tritan'), 'TRITANOPIA');
  assert.equal(normalizeCvdMode(null), 'NONE');
});

test('simulateCvdRgb interpolates smoothly between identity and full severity', () => {
  const color = [230, 40, 40];
  const half = simulateCvdRgb(color, 'PROTANOPIA', 0.5);
  const full = simulateCvdRgb(color, 'PROTANOPIA', 1);
  assert.notDeepEqual(half, color);
  assert.notDeepEqual(half, full);
  for (let i = 0; i < 3; i += 1) {
    const low = Math.min(color[i], full[i]);
    const high = Math.max(color[i], full[i]);
    assert.ok(half[i] >= low - 1 && half[i] <= high + 1, `channel ${i} lies between`);
  }
});

test('full protanopia/deuteranopia simulate red and green toward similar hues', () => {
  const red = [255, 0, 0];
  const green = [0, 255, 0];
  const deutanRed = simulateCvdRgb(red, 'DEUTERANOPIA', 1);
  const deutanGreen = simulateCvdRgb(green, 'DEUTERANOPIA', 1);
  // Both collapse toward yellow-ish hues with similar red/green components.
  assert.ok(deutanRed[0] > 80 && deutanRed[1] > 80 && deutanRed[2] < 40, 'red simulates as dark yellow');
  assert.ok(deutanGreen[0] > 180 && deutanGreen[1] > 180 && deutanGreen[2] < 90, 'green simulates as yellow');
  // Simulated separation collapses compared with raw colors.
  const rawDistance = Math.hypot(red[0] - green[0], red[1] - green[1], red[2] - green[2]);
  const simDistance = simulatedDistance(red, green, 'DEUTERANOPIA', 1);
  assert.ok(simDistance < rawDistance * 0.5, `${simDistance} < ${rawDistance * 0.5}`);
});

test('tritanopia simulation shifts blue discrimination and achromatopsia outputs gray', () => {
  const blue = simulateCvdRgb([0, 0, 255], 'TRITANOPIA', 1);
  assert.notDeepEqual(blue, [0, 0, 255], 'blue shifts under tritan simulation');
  assert.ok(blue[1] > 60, 'blue gains green under tritan simulation');
  assert.ok(blue[2] > blue[0], 'blue remains blue-dominant but desaturated');
  for (const color of [[255, 0, 0], [0, 255, 0], [30, 140, 220], [255, 255, 255]]) {
    const gray = simulateCvdRgb(color, 'ACHROMATOPSIA', 1);
    assert.equal(gray[0], gray[1]);
    assert.equal(gray[1], gray[2]);
  }
  const partial = simulateCvdRgb([200, 60, 120], 'ACHROMATOPSIA', 0.5);
  assert.ok(partial[0] !== partial[1] || partial[1] !== partial[2], 'partial severity retains chroma');
});

/* ── 4. Daltonization ───────────────────────────────────────────────────── */

test('daltonizeRgb is identity for NONE/ACHROMATOPSIA and leaves out-of-range inputs clamped', () => {
  const color = [200, 60, 120];
  assert.deepEqual(daltonizeRgb(color, 'NONE'), color);
  assert.deepEqual(daltonizeRgb(color, 'ACHROMATOPSIA'), color);
  const corrected = daltonizeRgb([400, -20, 128], 'DEUTERANOPIA');
  assert.ok(corrected.every((v) => Number.isInteger(v) && v >= 0 && v <= 255));
});

test('daltonization improves simulated separation for protanopia and deuteranopia red/green pairs', () => {
  const pairs = [
    [[230, 40, 40], [40, 200, 70]],
    [[255, 80, 60], [60, 170, 90]],
  ];
  for (const mode of ['PROTANOPIA', 'DEUTERANOPIA']) {
    for (const [a, b] of pairs) {
      const before = simulatedDistance(a, b, mode, 1);
      const correctedA = daltonizeRgb(a, mode);
      const correctedB = daltonizeRgb(b, mode);
      const after = simulatedDistance(correctedA, correctedB, mode, 1);
      assert.ok(after > before, `${mode}: corrected separation ${after.toFixed(1)} > ${before.toFixed(1)}`);
    }
  }
});

test('daltonization improves tritanopia separation for blue/cyan pairs', () => {
  const a = [0, 0, 255];
  const b = [0, 255, 255];
  const before = simulatedDistance(a, b, 'TRITANOPIA', 1);
  const after = simulatedDistance(daltonizeRgb(a, 'TRITANOPIA'), daltonizeRgb(b, 'TRITANOPIA'), 'TRITANOPIA', 1);
  assert.ok(after > before, `${after} > ${before}`);
});

/* ── 5. Additive palettes ───────────────────────────────────────────────── */

test('ADDITIVE_PALETTES defines the four required additive palettes', () => {
  assert.deepEqual(PALETTE_IDS, [
    'OBSIDIAN_CRIMSON',
    'PRISM_CYAN_AAA',
    'HIGH_CONTRAST_AMBER',
    'DEUTERAN_SAFE_OKABE',
  ]);
  for (const id of PALETTE_IDS) {
    const palette = ADDITIVE_PALETTES[id];
    assert.equal(palette.id, id);
    assert.equal(palette.background, '#000000');
    assert.equal(palette.foregrounds.length, 4);
    assert.equal(palette.colors.length, 4);
    for (const hex of palette.foregrounds) {
      assert.match(hex, /^#[0-9A-F]{6}$/);
      assert.ok(computeContrastRatio(hex, '#000000') >= WCAG_AA_RATIO, `${id} ${hex} meets AA on black`);
    }
    assert.ok(Object.isFrozen(palette));
  }
});

test('each additive palette primary reaches WCAG AAA against transparent black', () => {
  for (const id of PALETTE_IDS) {
    const palette = ADDITIVE_PALETTES[id];
    assert.ok(
      computeContrastRatio(palette.primary, '#000000') >= WCAG_AAA_RATIO,
      `${id} primary meets AAA`,
    );
  }
});

/* ── 6. WCAG luminance & additive contrast ──────────────────────────────── */

test('computeRelativeLuminance matches WCAG reference values', () => {
  assert.equal(computeRelativeLuminance([0, 0, 0]), 0);
  assert.ok(Math.abs(computeRelativeLuminance([255, 255, 255]) - 1) < 1e-9);
  assert.ok(Math.abs(computeRelativeLuminance([128, 128, 128]) - 0.2158605) < 1e-4);
  assert.ok(Math.abs(computeRelativeLuminance('#FF0000') - 0.2126) < 1e-4);
  assert.ok(Math.abs(computeRelativeLuminance('#00FF00') - 0.7152) < 1e-4);
  assert.ok(Math.abs(computeRelativeLuminance('#0000FF') - 0.0722) < 1e-4);
});

test('computeContrastRatio yields 21:1 for white on black and 1:1 for identical colors', () => {
  assert.ok(Math.abs(computeContrastRatio('#FFFFFF', '#000000') - 21) < 1e-9);
  assert.ok(Math.abs(computeContrastRatio('#3FC8FF', '#3FC8FF') - 1) < 1e-9);
});

test('gradeWcagContrast assigns AAA, AA, AA_LARGE and FAIL boundaries', () => {
  assert.equal(gradeWcagContrast(7.0), 'AAA');
  assert.equal(gradeWcagContrast(12), 'AAA');
  assert.equal(gradeWcagContrast(4.5), 'AA');
  assert.equal(gradeWcagContrast(6.99), 'AA');
  assert.equal(gradeWcagContrast(3.0), 'AA_LARGE');
  assert.equal(gradeWcagContrast(2.99), 'FAIL');
  assert.equal(gradeWcagContrast(NaN), 'FAIL');
});

test('computeAdditiveContrastRatio grades white at zero ambient as 21:1 AAA', () => {
  const result = computeAdditiveContrastRatio([255, 255, 255], 0, 0, 1050);
  assert.ok(Math.abs(result.contrastRatio - 21) < 1e-6);
  assert.equal(result.wcag, 'AAA');
  assert.equal(result.grade, 'AAA');
  assert.equal(result.meetsAA, true);
  assert.equal(result.meetsAAA, true);
  assert.equal(result.backgroundNits, 0);
  assert.equal(result.emittedNits, 1050);
  assert.ok(Math.abs(result.foregroundNits - 1050) < 1e-9);
});

test('luxToSceneNits and electrochromicTransmittance expose the optical model', () => {
  assert.equal(luxToSceneNits(0), 0);
  assert.ok(luxToSceneNits(40000) > 2000);
  assert.deepEqual([...ELECTROCHROMIC_TRANSMITTANCE], [1.0, 0.5, 0.25, 0.1, 0.04, 0.02]);
  for (let i = 0; i <= 5; i += 1) {
    assert.equal(electrochromicTransmittance(i), ELECTROCHROMIC_TRANSMITTANCE[i]);
  }
  assert.equal(electrochromicTransmittance(-4), 1.0);
  assert.equal(electrochromicTransmittance(99), 0.02);
  assert.equal(electrochromicTransmittance(2.6), ELECTROCHROMIC_TRANSMITTANCE[3]);
});

test('electrochromic dimming boosts contrast in bright sunlight', () => {
  const fg = [255, 255, 255];
  const ratios = [];
  for (let dim = 0; dim <= 5; dim += 1) {
    ratios.push(computeAdditiveContrastRatio(fg, 40000, dim, 1050).contrastRatio);
  }
  for (let i = 1; i < ratios.length; i += 1) {
    assert.ok(ratios[i] >= ratios[i - 1], `level ${i} (${ratios[i]}) >= level ${i - 1} (${ratios[i - 1]})`);
  }
  assert.ok(ratios[2] > ratios[0], 'partial dimming starts rescuing contrast');
  assert.ok(ratios[4] > ratios[2], 'darker transmittance further boosts contrast');
  assert.ok(ratios[5] > ratios[4], 'darkest electrochromic level boosts contrast further');
  const undimmed = computeAdditiveContrastRatio(fg, 40000, 0, 1050);
  const dimmed = computeAdditiveContrastRatio(fg, 40000, 5, 1050);
  assert.ok(undimmed.contrastRatio < 1.5, 'undimmed sunlight washes out HUD');
  assert.equal(undimmed.wcag, 'FAIL');
  assert.ok(dimmed.contrastRatio > 7, 'max dimming restores AAA for white');
  assert.equal(dimmed.wcag, 'AAA');
});

test('dimming contrast boost also rescues crimson primary to WCAG AA in sunlight', () => {
  const primary = ADDITIVE_PALETTES.OBSIDIAN_CRIMSON.primary;
  const dimmed = computeAdditiveContrastRatio(primary, 40000, 5, 1050);
  assert.ok(dimmed.contrastRatio >= WCAG_AA_RATIO);
  assert.ok(dimmed.meetsAA);
  assert.ok(dimmed.contrastRatio > computeAdditiveContrastRatio(primary, 40000, 0, 1050).contrastRatio);
});

test('higher OLED nits increase contrast while dim ambient light reduces veiling glare', () => {
  const fg = [63, 200, 255];
  const lowNits = computeAdditiveContrastRatio(fg, 40000, 2, 100);
  const highNits = computeAdditiveContrastRatio(fg, 40000, 2, 1050);
  assert.ok(highNits.contrastRatio > lowNits.contrastRatio);

  const darkRoom = computeAdditiveContrastRatio(fg, 10, 0, 1050);
  const sunlight = computeAdditiveContrastRatio(fg, 40000, 0, 1050);
  assert.ok(darkRoom.contrastRatio > sunlight.contrastRatio);
  assert.ok(darkRoom.contrastRatio > 10);
});

test('computeAdditiveContrastRatio clamps ambient, dimming and nits inputs', () => {
  const fg = [200, 200, 200];
  const clampedLow = computeAdditiveContrastRatio(fg, -500, -2, -100);
  const clampedHigh = computeAdditiveContrastRatio(fg, 999999, 99, 99999);
  assert.equal(clampedLow.ambientLux, 0);
  assert.equal(clampedLow.dimmingLevel, 0);
  assert.equal(clampedLow.oledNits, 0);
  assert.equal(clampedHigh.ambientLux, 200000);
  assert.equal(clampedHigh.dimmingLevel, 5);
  assert.equal(clampedHigh.oledNits, PEAK_OLED_NITS);
  const ratio = computeAdditiveContrastRatio(fg, 100, 0, 500).contrastRatio;
  assert.ok(ratio >= 1 && ratio <= 21);
});

/* ── 7. 32-PPD legibility ───────────────────────────────────────────────── */

test('computeAngularLegibility converts sp and meters to degrees, arcminutes and 32-PPD pixels', () => {
  const result = computeAngularLegibility({ fontSizeSp: 32, distanceM: 1, ppd: DEFAULT_PPD });
  const sizeM = 32 * SP_PHYSICAL_METERS;
  const expectedDeg = (2 * Math.atan(sizeM / 2) * 180) / Math.PI;
  assert.ok(Math.abs(result.angularDeg - expectedDeg) < 1e-12);
  assert.ok(Math.abs(result.angularArcmin - expectedDeg * 60) < 1e-12);
  assert.ok(Math.abs(result.renderedPx - expectedDeg * 32) < 1e-12);
  assert.equal(result.ppd, 32);
  assert.equal(result.rating, 'CRISP_AAA');
});

test('computeAngularLegibility rates crisp, comfortable and eye-strain ranges', () => {
  const crisp = computeAngularLegibility({ fontSizeSp: 32, distanceM: 1 });
  assert.equal(crisp.rating, 'CRISP_AAA');
  assert.ok(crisp.renderedPx >= LEGIBILITY_CRISP_PX);
  assert.equal(crisp.meetsCrisp, true);

  const comfortable = computeAngularLegibility({ fontSizeSp: 32, distanceM: 2 });
  assert.equal(comfortable.rating, 'COMFORTABLE_AA');
  assert.ok(comfortable.renderedPx < LEGIBILITY_CRISP_PX);
  assert.ok(comfortable.renderedPx >= LEGIBILITY_COMFORTABLE_PX);
  assert.equal(comfortable.meetsComfortable, true);
  assert.equal(comfortable.meetsCrisp, false);

  const strain = computeAngularLegibility({ fontSizeSp: 12, distanceM: 3 });
  assert.equal(strain.rating, 'TOO_SMALL_STRAIN');
  assert.ok(strain.renderedPx < LEGIBILITY_COMFORTABLE_PX);
  assert.equal(strain.meetsComfortable, false);
});

test('computeAngularLegibility shrinks angular size with distance and grows with font size and PPD', () => {
  const near = computeAngularLegibility({ fontSizeSp: 24, distanceM: 1 });
  const far = computeAngularLegibility({ fontSizeSp: 24, distanceM: 3 });
  assert.ok(near.angularArcmin > far.angularArcmin);
  assert.ok(near.renderedPx > far.renderedPx);

  const small = computeAngularLegibility({ fontSizeSp: 12, distanceM: 1.5 });
  const large = computeAngularLegibility({ fontSizeSp: 32, distanceM: 1.5 });
  assert.ok(large.angularArcmin > small.angularArcmin);

  const ppd32 = computeAngularLegibility({ fontSizeSp: 20, distanceM: 1.5, ppd: 32 });
  const ppd64 = computeAngularLegibility({ fontSizeSp: 20, distanceM: 1.5, ppd: 64 });
  assert.ok(Math.abs(ppd64.angularDeg - ppd32.angularDeg) < 1e-12);
  assert.ok(Math.abs(ppd64.renderedPx - ppd32.renderedPx * 2) < 1e-9);
  assert.ok(ppd64.rating === 'CRISP_AAA');
});

test('computeAngularLegibility clamps invalid inputs and uses defaults', () => {
  const defaults = computeAngularLegibility();
  assert.equal(defaults.ppd, 32);
  const guarded = computeAngularLegibility({ fontSizeSp: NaN, distanceM: -3, ppd: 0 });
  assert.ok(Number.isFinite(guarded.angularDeg));
  assert.ok(guarded.angularDeg > 0);
  assert.ok(guarded.renderedPx > 0);
  const tiny = computeAngularLegibility({ fontSizeSp: 0, distanceM: 1000, ppd: 10000 });
  assert.ok(tiny.fontSizeSp >= 1);
  assert.ok(tiny.ppd <= 512);
});

/* ── 8. Stylesheet injection & mount ────────────────────────────────────── */

test('OPTICS_LAB_CSS is scoped, balanced and reduced-motion aware', () => {
  assert.equal(typeof OPTICS_LAB_CSS, 'string');
  assert.ok(OPTICS_LAB_CSS.length > 1500);
  assert.match(OPTICS_LAB_CSS, /\.oal\s*\{/);
  assert.match(OPTICS_LAB_CSS, /\.oal-badge/);
  assert.match(OPTICS_LAB_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.doesNotMatch(OPTICS_LAB_CSS, /lorem|TODO/i);
  const opens = (OPTICS_LAB_CSS.match(/\{/g) || []).length;
  const closes = (OPTICS_LAB_CSS.match(/\}/g) || []).length;
  assert.equal(opens, closes, 'balanced CSS braces');
});

test('ensureOpticsLabStyles injects the stylesheet exactly once', () => {
  const env = createMockEnvironment();
  const first = ensureOpticsLabStyles(env.doc);
  assert.ok(first);
  assert.equal(first.id, OPTICS_LAB_STYLE_ID);
  assert.equal(first.textContent, OPTICS_LAB_CSS);
  assert.equal(env.headChildren.length, 1);
  const second = ensureOpticsLabStyles(env.doc);
  assert.equal(second, first);
  assert.equal(env.headChildren.length, 1);
  assert.equal(ensureOpticsLabStyles(null), null);
  assert.equal(ensureOpticsLabStyles({}), null);
});

test('mountOpticsAccessibilityLab returns a safe no-op controller for invalid containers', () => {
  const controller = mountOpticsAccessibilityLab(null);
  for (const method of [
    'setCvdMode', 'setAmbientLux', 'setDimming', 'setFontSp', 'getSnapshot', 'destroy',
  ]) {
    assert.equal(typeof controller[method], 'function');
  }
  controller.setCvdMode('TRITANOPIA');
  controller.setAmbientLux(40000);
  controller.setDimming(5);
  controller.setFontSp(32);
  const snapshot = controller.getSnapshot();
  assert.equal(snapshot.cvdMode, 'DEUTERANOPIA');
  assert.equal(typeof snapshot.contrast.contrastRatio, 'number');
  controller.destroy();
});

test('mountOpticsAccessibilityLab mounts markup, injects styles and exposes the required API', () => {
  const env = createMockEnvironment();
  const controller = mountOpticsAccessibilityLab(env.container, {
    cvdMode: 'PROTANOPIA',
    severity: 60,
    daltonize: true,
    paletteId: 'PRISM_CYAN_AAA',
    ambientLux: 5000,
    dimming: 2,
    oledNits: 800,
    fontSp: 24,
    distanceM: 1.8,
  });
  for (const method of [
    'setCvdMode', 'setCvdSeverity', 'setDaltonize', 'setPalette',
    'setAmbientLux', 'setDimming', 'setOledNits', 'setFontSp', 'setDistanceM',
    'getSnapshot', 'render', 'destroy',
  ]) {
    assert.equal(typeof controller[method], 'function', `${method} is a function`);
  }
  assert.match(env.container.innerHTML, /data-optics-root/);
  assert.match(env.container.innerHTML, /Raw HUD/);
  assert.match(env.container.innerHTML, /Simulated Vision/);
  assert.match(env.container.innerHTML, /Blood Aura Corrected/);
  assert.equal(env.headChildren.length, 1);
  assert.equal(env.headChildren[0].id, OPTICS_LAB_STYLE_ID);

  const snap = controller.getSnapshot();
  assert.equal(snap.cvdMode, 'PROTANOPIA');
  assert.equal(snap.severity, 60);
  assert.equal(snap.daltonize, true);
  assert.equal(snap.paletteId, 'PRISM_CYAN_AAA');
  assert.equal(snap.ambientLux, 5000);
  assert.equal(snap.dimming, 2);
  assert.equal(snap.oledNits, 800);
  assert.equal(snap.fontSp, 24);
  assert.equal(snap.distanceM, 1.8);
  assert.equal(snap.swatches.length, 4);
  assert.equal(typeof snap.contrast.contrastRatio, 'number');
  assert.equal(typeof snap.legibility.angularDeg, 'number');
  controller.destroy();
});

test('controller setters update snapshot values, swatches and readouts', () => {
  const env = createMockEnvironment();
  const controller = mountOpticsAccessibilityLab(env.container, {
    cvdMode: 'NONE',
    severity: 0,
    ambientLux: 100,
    dimming: 0,
    fontSp: 24,
    distanceM: 1.5,
  });

  controller.setCvdMode('DEUTERANOPIA');
  controller.setCvdSeverity(100);
  controller.setDaltonize(true);
  controller.setPalette('DEUTERAN_SAFE_OKABE');
  controller.setAmbientLux(40000);
  controller.setDimming(5);
  controller.setOledNits(1050);
  controller.setFontSp(32);
  controller.setDistanceM(1.0);

  const snap = controller.getSnapshot();
  assert.equal(snap.cvdMode, 'DEUTERANOPIA');
  assert.equal(snap.severity, 100);
  assert.equal(snap.daltonize, true);
  assert.equal(snap.paletteId, 'DEUTERAN_SAFE_OKABE');
  assert.equal(snap.ambientLux, 40000);
  assert.equal(snap.dimming, 5);
  assert.equal(snap.oledNits, 1050);
  assert.equal(snap.fontSp, 32);
  assert.equal(snap.distanceM, 1.0);
  assert.equal(snap.legibility.rating, 'CRISP_AAA');

  assert.equal(env.container.element('[data-optics-contrast-badge]').textContent, `WCAG ${snap.contrast.wcag}`);
  assert.match(env.container.element('[data-optics-contrast-readout]').textContent, /:1$/);
  assert.match(env.container.element('[data-optics-legibility-readout]').textContent, /PPD/);
  assert.match(env.container.element('[data-optics-swatches]').innerHTML, /#/);
  assert.match(env.container.element('[data-optics-cards]').innerHTML, /Simulated Vision/);
  assert.equal(env.container.element('[data-optics-cvd]').value, 'DEUTERANOPIA');
  assert.equal(env.container.element('[data-optics-daltonize]').checked, true);
  controller.destroy();
});

test('controller clamps out-of-range and invalid setter inputs', () => {
  const env = createMockEnvironment();
  const controller = mountOpticsAccessibilityLab(env.container, {});
  controller.setAmbientLux(-999);
  assert.equal(controller.getSnapshot().ambientLux, AMBIENT_MIN_LUX);
  controller.setAmbientLux(1e9);
  assert.equal(controller.getSnapshot().ambientLux, AMBIENT_MAX_LUX);
  controller.setDimming(-3);
  assert.equal(controller.getSnapshot().dimming, 0);
  controller.setDimming(9);
  assert.equal(controller.getSnapshot().dimming, 5);
  controller.setFontSp(1);
  assert.equal(controller.getSnapshot().fontSp, 12);
  controller.setFontSp(100);
  assert.equal(controller.getSnapshot().fontSp, 32);
  controller.setDistanceM(0.1);
  assert.equal(controller.getSnapshot().distanceM, 1.0);
  controller.setDistanceM(9);
  assert.equal(controller.getSnapshot().distanceM, 3.0);
  controller.setCvdSeverity(-50);
  assert.equal(controller.getSnapshot().severity, 0);
  controller.setCvdSeverity(500);
  assert.equal(controller.getSnapshot().severity, 100);
  controller.setCvdMode('bogus');
  assert.equal(controller.getSnapshot().cvdMode, 'NONE');
  controller.setPalette('not-a-palette');
  assert.equal(controller.getSnapshot().paletteId, 'OBSIDIAN_CRIMSON');
  controller.setOledNits(1);
  assert.equal(controller.getSnapshot().oledNits, 100);
  controller.setOledNits(99999);
  assert.equal(controller.getSnapshot().oledNits, PEAK_OLED_NITS);
  controller.destroy();
});

test('swatch simulation responds to CVD mode, severity and daltonize toggle', () => {
  const env = createMockEnvironment();
  const controller = mountOpticsAccessibilityLab(env.container, {
    cvdMode: 'DEUTERANOPIA',
    severity: 100,
    daltonize: false,
    paletteId: 'OBSIDIAN_CRIMSON',
  });

  const rawSnap = controller.getSnapshot();
  assert.equal(rawSnap.swatches[0].simulatedHex, rgbToHex(simulateCvdRgb(parseRgb(rawSnap.swatches[0].rawHex), 'DEUTERANOPIA', 1)));
  assert.equal(rawSnap.swatches[0].correctedHex, rawSnap.swatches[0].rawHex);

  controller.setDaltonize(true);
  const correctedSnap = controller.getSnapshot();
  assert.notEqual(correctedSnap.swatches[0].correctedHex, correctedSnap.swatches[0].rawHex);
  assert.equal(correctedSnap.swatches[0].correctedHex, rgbToHex(daltonizeRgb(parseRgb(correctedSnap.swatches[0].rawHex), 'DEUTERANOPIA')));

  controller.setCvdMode('NONE');
  const noneSnap = controller.getSnapshot();
  for (const sw of noneSnap.swatches) {
    assert.equal(sw.simulatedHex, sw.rawHex);
  }

  controller.setCvdMode('DEUTERANOPIA');
  controller.setCvdSeverity(0);
  const zeroSeverity = controller.getSnapshot();
  for (const sw of zeroSeverity.swatches) {
    assert.equal(sw.simulatedHex, sw.rawHex);
  }
  controller.destroy();
});

test('control event listeners update state through DOM events', () => {
  const env = createMockEnvironment();
  const controller = mountOpticsAccessibilityLab(env.container, {});
  const el = (selector) => env.container.element(selector);

  const cvd = el('[data-optics-cvd]');
  cvd.value = 'TRITANOPIA';
  cvd.dispatch('change', { target: cvd });
  assert.equal(controller.getSnapshot().cvdMode, 'TRITANOPIA');

  const severity = el('[data-optics-severity]');
  severity.value = '45';
  severity.dispatch('input', { target: severity });
  assert.equal(controller.getSnapshot().severity, 45);

  const daltonize = el('[data-optics-daltonize]');
  daltonize.checked = true;
  daltonize.dispatch('change', { target: daltonize });
  assert.equal(controller.getSnapshot().daltonize, true);

  const ambient = el('[data-optics-ambient]');
  ambient.value = '30000';
  ambient.dispatch('input', { target: ambient });
  assert.equal(controller.getSnapshot().ambientLux, 30000);

  const dimming = el('[data-optics-dimming]');
  dimming.value = '4';
  dimming.dispatch('input', { target: dimming });
  assert.equal(controller.getSnapshot().dimming, 4);

  const font = el('[data-optics-font]');
  font.value = '30';
  font.dispatch('input', { target: font });
  assert.equal(controller.getSnapshot().fontSp, 30);

  const distance = el('[data-optics-distance]');
  distance.value = '2.4';
  distance.dispatch('input', { target: distance });
  assert.equal(controller.getSnapshot().distanceM, 2.4);

  assert.equal(severity.listenerCount('input'), 1);
  controller.destroy();
});

test('controller contrast snapshot matches pure engine for current settings', () => {
  const env = createMockEnvironment();
  const controller = mountOpticsAccessibilityLab(env.container, {
    paletteId: 'HIGH_CONTRAST_AMBER',
    ambientLux: 25000,
    dimming: 3,
    oledNits: 700,
  });
  const snap = controller.getSnapshot();
  const expected = computeAdditiveContrastRatio(
    ADDITIVE_PALETTES.HIGH_CONTRAST_AMBER.primary,
    25000,
    3,
    700,
  );
  assert.ok(Math.abs(snap.contrast.contrastRatio - expected.contrastRatio) < 1e-12);
  assert.equal(snap.contrast.wcag, expected.wcag);
  assert.ok(Math.abs(snap.legibility.angularDeg - computeAngularLegibility({
    fontSizeSp: snap.fontSp,
    distanceM: snap.distanceM,
  }).angularDeg) < 1e-12);
  controller.destroy();
});

test('destroy removes listeners, clears the container and makes setters safe no-ops', () => {
  const env = createMockEnvironment();
  const controller = mountOpticsAccessibilityLab(env.container, { cvdMode: 'PROTANOPIA' });
  const cvd = env.container.element('[data-optics-cvd]');
  assert.equal(cvd.listenerCount('change'), 1);
  assert.ok(env.container.innerHTML.length > 0);

  controller.destroy();
  assert.equal(env.container.innerHTML, '');
  assert.equal(cvd.listenerCount('change'), 0);
  assert.equal(env.container.classList.contains('oal-destroyed'), true);

  controller.setCvdMode('TRITANOPIA');
  controller.setAmbientLux(40000);
  assert.equal(controller.getSnapshot().cvdMode, 'PROTANOPIA');
  controller.destroy(); // idempotent
});

test('mount resolves string selectors through global document and handles plain objects', () => {
  const env = createMockEnvironment();
  const target = createMockElement('div');
  env.doc.querySelector = (selector) => (selector === '#optics-target' ? target : null);
  const previousDocument = globalThis.document;
  globalThis.document = env.doc;
  try {
    const controller = mountOpticsAccessibilityLab('#optics-target', { cvdMode: 'ACHROMATOPSIA' });
    assert.equal(controller.getSnapshot().cvdMode, 'ACHROMATOPSIA');
    assert.match(target.innerHTML, /data-optics-root/);
    controller.destroy();
    assert.equal(mountOpticsAccessibilityLab('#missing').getSnapshot().cvdMode, 'DEUTERANOPIA');
    const plainController = mountOpticsAccessibilityLab({}, {});
    assert.equal(typeof plainController.getSnapshot, 'function');
    plainController.destroy();
  } finally {
    if (previousDocument === undefined) delete globalThis.document;
    else globalThis.document = previousDocument;
  }
});
