// Blood Aura — Additive Micro-OLED Accessibility, Colorblind CVD & 32-PPD Legibility Lab.
// Zero-dependency ES module. Pure optical/accessibility engines + interactive lab mount.
//
// Matches android/core-xr/.../accessibility/OpticalAccessibilityEngine.kt:
//   • Machado, Oliveira & Fernandes (2009) severity-1.0 CVD matrices in linear RGB
//   • Additive micro-OLED optics: #000000 is transparent, 1050-nit peak emission,
//     5-level electrochromic transmittance 1.0 -> 0.02
//   • WCAG AA (4.5:1) / AAA (7.0:1) contrast grading
//   • 32 PPD angular legibility (degrees, arcminutes, rendered pixels)

/* ── Constants ──────────────────────────────────────────────────────────── */

export const PEAK_OLED_NITS = 1050;
export const TRANSPARENT_BLACK = '#000000';
export const WCAG_AA_RATIO = 4.5;
export const WCAG_AAA_RATIO = 7.0;

export const AMBIENT_MIN_LUX = 10;
export const AMBIENT_MAX_LUX = 40000;

export const MIN_DIMMING_LEVEL = 0;
export const MAX_DIMMING_LEVEL = 5;

export const MIN_FONT_SP = 12;
export const MAX_FONT_SP = 32;
export const MIN_DISTANCE_M = 1.0;
export const MAX_DISTANCE_M = 3.0;
export const DEFAULT_PPD = 32;

// 1 sp treated as a 1/72-inch virtual-photon unit (~0.3528 mm) for XR UI type.
export const SP_PHYSICAL_METERS = 0.0254 / 72;

// Electrochromic dimmer levels 0..5: clear 1.0 -> solar-blocking 0.02.
export const ELECTROCHROMIC_TRANSMITTANCE = Object.freeze([
  1.0,
  0.5,
  0.25,
  0.1,
  0.04,
  0.02,
]);

// Diffuse scene reflectance and reference white used to map ambient lux -> luminance.
export const SCENE_REFLECTANCE = 0.18;
export const REFERENCE_WHITE_NITS = 1000;

// 32-PPD legibility thresholds (rendered pixels; 12.8 px == 24 arcmin @ 32 PPD).
export const LEGIBILITY_CRISP_PX = 12.8;
export const LEGIBILITY_COMFORTABLE_PX = 8.0;

/* ── Small math helpers ─────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const clamp01 = (value) => clamp(value, 0, 1);

function finiteOr(value, fallback) {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
}

function srgbToLinear(channel) {
  const v = clamp(channel, 0, 255) / 255;
  return v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
}

function linearToSrgb(value) {
  const v = clamp01(value);
  const encoded = v <= 0.0031308 ? v * 12.92 : 1.055 * v ** (1 / 2.4) - 0.055;
  return Math.round(clamp(encoded * 255, 0, 255));
}

/* ── Color parsing / formatting ─────────────────────────────────────────── */

/**
 * Parses a color into `[r, g, b]` integers in 0..255.
 * Accepts `#RGB`, `#RRGGBB`, `rgb(r,g,b)`, `[r,g,b]` or `{ r, g, b }`.
 */
export function parseRgb(color) {
  if (typeof color === 'string') {
    const trimmed = color.trim();
    if (trimmed.startsWith('#')) {
      const hex = trimmed.slice(1);
      const expanded = hex.length === 3
        ? hex.split('').map((ch) => ch + ch).join('')
        : hex;
      if (expanded.length !== 6 || !/^[0-9a-fA-F]{6}$/.test(expanded)) {
        throw new Error(`Expected #RRGGBB color, got '${color}'`);
      }
      return [
        parseInt(expanded.slice(0, 2), 16),
        parseInt(expanded.slice(2, 4), 16),
        parseInt(expanded.slice(4, 6), 16),
      ];
    }
    const rgbMatch = trimmed.match(/^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)/i);
    if (rgbMatch) {
      return [
        clamp(Math.round(Number(rgbMatch[1])), 0, 255),
        clamp(Math.round(Number(rgbMatch[2])), 0, 255),
        clamp(Math.round(Number(rgbMatch[3])), 0, 255),
      ];
    }
    throw new Error(`Expected #RRGGBB color, got '${color}'`);
  }
  if (Array.isArray(color) || ArrayBuffer.isView(color)) {
    return [
      clamp(Math.round(finiteOr(color[0], 0)), 0, 255),
      clamp(Math.round(finiteOr(color[1], 0)), 0, 255),
      clamp(Math.round(finiteOr(color[2], 0)), 0, 255),
    ];
  }
  if (color && typeof color === 'object') {
    return [
      clamp(Math.round(finiteOr(color.r, 0)), 0, 255),
      clamp(Math.round(finiteOr(color.g, 0)), 0, 255),
      clamp(Math.round(finiteOr(color.b, 0)), 0, 255),
    ];
  }
  throw new Error('Expected an RGB array, object or #RRGGBB string');
}

/** Formats an RGB triple as uppercase `#RRGGBB`. */
export function rgbToHex(rgb) {
  const [r, g, b] = parseRgb(rgb);
  return `#${[r, g, b].map((v) => v.toString(16).padStart(2, '0')).join('').toUpperCase()}`;
}

/** Formats an RGB triple for CSS `rgb(r, g, b)`. */
export function rgbToCss(rgb) {
  const [r, g, b] = parseRgb(rgb);
  return `rgb(${r}, ${g}, ${b})`;
}

/* ── Color-vision deficiency simulation (Machado 2009) ──────────────────── */

const IDENTITY_MATRIX = Object.freeze([
  Object.freeze([1, 0, 0]),
  Object.freeze([0, 1, 0]),
  Object.freeze([0, 0, 1]),
]);

// Machado, Oliveira & Fernandes (2009) severity-1.0 matrices, matching Android.
const MACHADO_MATRICES = Object.freeze({
  PROTANOPIA: Object.freeze([
    Object.freeze([0.152286, 1.052583, -0.204868]),
    Object.freeze([0.114503, 0.786281, 0.099216]),
    Object.freeze([-0.003882, -0.048116, 1.051998]),
  ]),
  DEUTERANOPIA: Object.freeze([
    Object.freeze([0.367322, 0.860646, -0.227968]),
    Object.freeze([0.280085, 0.672501, 0.047413]),
    Object.freeze([-0.011820, 0.042940, 0.968881]),
  ]),
  TRITANOPIA: Object.freeze([
    Object.freeze([1.255528, -0.076749, -0.178779]),
    Object.freeze([-0.078411, 0.930809, 0.147602]),
    Object.freeze([0.004733, 0.691367, 0.303900]),
  ]),
});

// Achromatopsia collapses linear RGB to Rec.709 luminance (gray).
const ACHROMATOPSIA_MATRIX = Object.freeze([
  Object.freeze([0.2126, 0.7152, 0.0722]),
  Object.freeze([0.2126, 0.7152, 0.0722]),
  Object.freeze([0.2126, 0.7152, 0.0722]),
]);

export const CVD_MODES = Object.freeze({
  NONE: Object.freeze({
    id: 'NONE',
    label: 'Standard Vision',
    matrix: IDENTITY_MATRIX,
    deficiency: false,
  }),
  PROTANOPIA: Object.freeze({
    id: 'PROTANOPIA',
    label: 'Protanopia (L-cone)',
    matrix: MACHADO_MATRICES.PROTANOPIA,
    deficiency: true,
  }),
  DEUTERANOPIA: Object.freeze({
    id: 'DEUTERANOPIA',
    label: 'Deuteranopia (M-cone)',
    matrix: MACHADO_MATRICES.DEUTERANOPIA,
    deficiency: true,
  }),
  TRITANOPIA: Object.freeze({
    id: 'TRITANOPIA',
    label: 'Tritanopia (S-cone)',
    matrix: MACHADO_MATRICES.TRITANOPIA,
    deficiency: true,
  }),
  ACHROMATOPSIA: Object.freeze({
    id: 'ACHROMATOPSIA',
    label: 'Achromatopsia (monochrome)',
    matrix: ACHROMATOPSIA_MATRIX,
    deficiency: true,
  }),
});

export const CVD_MODE_IDS = Object.freeze(Object.keys(CVD_MODES));

/** Normalises a mode name (case-insensitive, common aliases) to a CVD_MODES key. */
export function normalizeCvdMode(mode) {
  if (typeof mode !== 'string') return 'NONE';
  const key = mode.trim().toUpperCase().replace(/[\s-]/g, '_');
  if (CVD_MODES[key]) return key;
  const aliases = {
    PROTAN: 'PROTANOPIA',
    PROTANOMALY: 'PROTANOPIA',
    DEUTAN: 'DEUTERANOPIA',
    DEUTERAN: 'DEUTERANOPIA',
    DEUTERANOMALY: 'DEUTERANOPIA',
    TRITAN: 'TRITANOPIA',
    TRITANOMALY: 'TRITANOPIA',
    ACHROMATOPSY: 'ACHROMATOPSIA',
    MONOCHROME: 'ACHROMATOPSIA',
    STANDARD: 'NONE',
  };
  return aliases[key] || 'NONE';
}

function applyMatrix(matrix, vector) {
  return matrix.map((row) =>
    clamp01(row[0] * vector[0] + row[1] * vector[1] + row[2] * vector[2]));
}

function linearSrgb(color) {
  const [r, g, b] = parseRgb(color);
  return [srgbToLinear(r), srgbToLinear(g), srgbToLinear(b)];
}

function encodeLinear(linear) {
  return [
    linearToSrgb(linear[0]),
    linearToSrgb(linear[1]),
    linearToSrgb(linear[2]),
  ];
}

/**
 * Simulates how `rgb` appears under a color-vision deficiency.
 * Interpolates in linear RGB between identity (severity 0) and the full
 * Machado 2009 matrix (severity 1).
 */
export function simulateCvdRgb(rgb, mode = 'NONE', severity = 1) {
  const input = parseRgb(rgb);
  const key = normalizeCvdMode(mode);
  const amount = clamp01(finiteOr(severity, 1));
  if (key === 'NONE' || amount === 0) return input;

  const linear = linearSrgb(input);
  const simulated = applyMatrix(CVD_MODES[key].matrix, linear);
  const mixed = [
    linear[0] + (simulated[0] - linear[0]) * amount,
    linear[1] + (simulated[1] - linear[1]) * amount,
    linear[2] + (simulated[2] - linear[2]) * amount,
  ];
  return encodeLinear(mixed);
}

/**
 * Daltonization correction: pushes the lost chromatic error into surviving
 * channels. Standard redistribution matrices:
 *   protan/deutan: R error -> G + B (0.7 each), G/B errors preserved
 *   tritan:        B error -> R + G (0.7 each), R/G errors preserved
 */
export function daltonizeRgb(rgb, mode = 'NONE') {
  const input = parseRgb(rgb);
  const key = normalizeCvdMode(mode);
  if (key === 'NONE' || key === 'ACHROMATOPSIA') return input;

  const linear = linearSrgb(input);
  const simulated = applyMatrix(CVD_MODES[key].matrix, linear);
  const error = [
    linear[0] - simulated[0],
    linear[1] - simulated[1],
    linear[2] - simulated[2],
  ];

  let redistribution;
  if (key === 'TRITANOPIA') {
    redistribution = [
      [1, 0, 0.7],
      [0, 1, 0.7],
      [0, 0, 0],
    ];
  } else {
    redistribution = [
      [0, 0, 0],
      [0.7, 1, 0],
      [0.7, 0, 1],
    ];
  }

  const corrected = [0, 1, 2].map((row) =>
    clamp01(
      linear[row] +
        redistribution[row][0] * error[0] +
        redistribution[row][1] * error[1] +
        redistribution[row][2] * error[2],
    ));
  return encodeLinear(corrected);
}

/** Euclidean distance in simulated sRGB space between two colors. */
export function simulatedDistance(colorA, colorB, mode = 'NONE', severity = 1) {
  const a = simulateCvdRgb(colorA, mode, severity);
  const b = simulateCvdRgb(colorB, mode, severity);
  return Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]);
}

/* ── Additive micro-OLED palettes ───────────────────────────────────────── */

function makePalette(id, label, description, palette) {
  const colors = Object.freeze([
    Object.freeze({ key: 'primary', label: 'Primary', hex: palette.primary }),
    Object.freeze({ key: 'secondary', label: 'Secondary', hex: palette.secondary }),
    Object.freeze({ key: 'warning', label: 'Warning', hex: palette.warning }),
    Object.freeze({ key: 'success', label: 'Success', hex: palette.success }),
  ]);
  return Object.freeze({
    id,
    label,
    description,
    background: TRANSPARENT_BLACK,
    primary: palette.primary,
    secondary: palette.secondary,
    warning: palette.warning,
    success: palette.success,
    colors,
    foregrounds: Object.freeze(colors.map((entry) => entry.hex)),
  });
}

export const ADDITIVE_PALETTES = Object.freeze({
  OBSIDIAN_CRIMSON: makePalette(
    'OBSIDIAN_CRIMSON',
    'Obsidian Crimson',
    'Blood Aura signature crimson on transparent black.',
    { primary: '#FF7088', secondary: '#FFB3C1', warning: '#FFD166', success: '#5CE6A0' },
  ),
  PRISM_CYAN_AAA: makePalette(
    'PRISM_CYAN_AAA',
    'Prism Cyan AAA',
    'High-luminance cyan prism ink for maximal additive contrast.',
    { primary: '#3FC8FF', secondary: '#E08CFF', warning: '#FFD23F', success: '#4CE08A' },
  ),
  HIGH_CONTRAST_AMBER: makePalette(
    'HIGH_CONTRAST_AMBER',
    'High-Contrast Amber',
    'Solar-amber warnings with bright neutral secondary for glare.',
    { primary: '#FFC400', secondary: '#FFFFFF', warning: '#FF8A00', success: '#6BFFB0' },
  ),
  DEUTERAN_SAFE_OKABE: makePalette(
    'DEUTERAN_SAFE_OKABE',
    'Deuteran-Safe Okabe-Ito',
    'Okabe-Ito colorblind-safe additive set tuned for deutan/protan separation.',
    { primary: '#56B4E9', secondary: '#F0E442', warning: '#E69F00', success: '#009E73' },
  ),
});

export const PALETTE_IDS = Object.freeze(Object.keys(ADDITIVE_PALETTES));

/* ── WCAG luminance & additive contrast ─────────────────────────────────── */

/** WCAG 2.1 relative luminance in 0..1 for an RGB color. */
export function computeRelativeLuminance(rgb) {
  const [r, g, b] = parseRgb(rgb);
  return (
    0.2126 * srgbToLinear(r) +
    0.7152 * srgbToLinear(g) +
    0.0722 * srgbToLinear(b)
  );
}

/** WCAG 2.1 contrast ratio between two colors (1..21). */
export function computeContrastRatio(foregroundRgb, backgroundRgb = TRANSPARENT_BLACK) {
  const l1 = computeRelativeLuminance(foregroundRgb);
  const l2 = computeRelativeLuminance(backgroundRgb);
  const lighter = Math.max(l1, l2);
  const darker = Math.min(l1, l2);
  return (lighter + 0.05) / (darker + 0.05);
}

/** Grades a contrast ratio as `AAA`, `AA`, `AA_LARGE` or `FAIL`. */
export function gradeWcagContrast(ratio) {
  const value = finiteOr(ratio, 1);
  if (value >= WCAG_AAA_RATIO) return 'AAA';
  if (value >= WCAG_AA_RATIO) return 'AA';
  if (value >= 3) return 'AA_LARGE';
  return 'FAIL';
}

/** Maps ambient illuminance (lux) to diffuse scene luminance in cd/m². */
export function luxToSceneNits(ambientLux) {
  const lux = Math.max(0, finiteOr(ambientLux, 0));
  return (lux * SCENE_REFLECTANCE) / Math.PI;
}

/** Transmittance for electrochromic dimmer level 0..5. */
export function electrochromicTransmittance(dimmingLevel) {
  const level = clamp(Math.round(finiteOr(dimmingLevel, 0)), MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL);
  return ELECTROCHROMIC_TRANSMITTANCE[level];
}

/**
 * Computes additive see-through contrast for an emitted foreground color.
 *
 * The `#000000` background pixel is transparent: its observed luminance is
 * ambient scene luminance attenuated by the electrochromic lens. The
 * foreground pixel adds its own micro-OLED emission (up to 1050 nits) on top.
 * Both are normalised to a 1000-nit reference white and clamped to 0..1
 * before WCAG grading.
 */
export function computeAdditiveContrastRatio(
  fgRgb,
  ambientLux = 1000,
  dimmingLevel = 0,
  oledNits = PEAK_OLED_NITS,
) {
  const level = clamp(Math.round(finiteOr(dimmingLevel, 0)), MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL);
  const transmittance = ELECTROCHROMIC_TRANSMITTANCE[level];
  const lux = clamp(finiteOr(ambientLux, 0), 0, 200000);
  const nits = clamp(finiteOr(oledNits, PEAK_OLED_NITS), 0, PEAK_OLED_NITS);
  const foregroundLuminance = computeRelativeLuminance(fgRgb);

  const backgroundNits = luxToSceneNits(lux) * transmittance;
  const emittedNits = nits * foregroundLuminance;
  const foregroundNits = emittedNits + backgroundNits;

  const backgroundLum = clamp01(backgroundNits / REFERENCE_WHITE_NITS);
  const foregroundLum = clamp01(foregroundNits / REFERENCE_WHITE_NITS);
  const lighter = Math.max(foregroundLum, backgroundLum);
  const darker = Math.min(foregroundLum, backgroundLum);
  const contrastRatio = (lighter + 0.05) / (darker + 0.05);
  const wcag = gradeWcagContrast(contrastRatio);

  return {
    contrastRatio,
    ratio: contrastRatio,
    wcag,
    grade: wcag,
    meetsAA: contrastRatio >= WCAG_AA_RATIO,
    meetsAAA: contrastRatio >= WCAG_AAA_RATIO,
    foregroundLuminance,
    transmittance,
    dimmingLevel: level,
    ambientLux: lux,
    oledNits: nits,
    emittedNits,
    backgroundNits,
    foregroundNits,
  };
}

/* ── 32-PPD angular legibility ──────────────────────────────────────────── */

/**
 * Computes vertical angular height and rendered pixel size of text at a given
 * distance and pixels-per-degree (default 32 PPD).
 */
export function computeAngularLegibility({
  fontSizeSp = 16,
  distanceM = 1.5,
  ppd = DEFAULT_PPD,
} = {}) {
  const sp = clamp(finiteOr(fontSizeSp, 16), 1, 256);
  const distance = clamp(finiteOr(distanceM, 1.5), 0.05, 100);
  const pixelsPerDegree = clamp(finiteOr(ppd, DEFAULT_PPD), 1, 512);

  const physicalMeters = sp * SP_PHYSICAL_METERS;
  const angleRad = 2 * Math.atan(physicalMeters / (2 * distance));
  const angularDeg = (angleRad * 180) / Math.PI;
  const angularArcmin = angularDeg * 60;
  const renderedPx = angularDeg * pixelsPerDegree;

  let rating;
  if (renderedPx >= LEGIBILITY_CRISP_PX) rating = 'CRISP_AAA';
  else if (renderedPx >= LEGIBILITY_COMFORTABLE_PX) rating = 'COMFORTABLE_AA';
  else rating = 'TOO_SMALL_STRAIN';

  return {
    fontSizeSp: sp,
    distanceM: distance,
    ppd: pixelsPerDegree,
    angularDeg,
    angularArcmin,
    renderedPx,
    rating,
    meetsCrisp: rating === 'CRISP_AAA',
    meetsComfortable: renderedPx >= LEGIBILITY_COMFORTABLE_PX,
  };
}

/* ── Lab styles & markup ────────────────────────────────────────────────── */

export const OPTICS_LAB_STYLE_ID = 'optics-accessibility-lab-styles';

export const OPTICS_LAB_CSS = `
.oal {
  --oal-bg: #04050a;
  --oal-panel: rgba(14, 18, 28, 0.92);
  --oal-border: rgba(120, 200, 255, 0.22);
  --oal-text: #eaf2ff;
  --oal-muted: #8ea3bf;
  --oal-accent: #3fc8ff;
  --oal-crimson: #ff5c7a;
  color: var(--oal-text);
  background: radial-gradient(circle at 20% 0%, rgba(255, 92, 122, 0.12), transparent 55%), var(--oal-bg);
  border: 1px solid var(--oal-border);
  border-radius: 16px;
  padding: 18px;
  font-family: ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif;
  display: grid;
  gap: 16px;
}
.oal * { box-sizing: border-box; }
.oal-header { display: flex; flex-wrap: wrap; align-items: baseline; justify-content: space-between; gap: 8px; }
.oal-title { font-size: 18px; font-weight: 700; letter-spacing: 0.02em; margin: 0; }
.oal-sub { color: var(--oal-muted); font-size: 12px; margin: 0; }
.oal-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); gap: 14px; }
.oal-panel { background: var(--oal-panel); border: 1px solid var(--oal-border); border-radius: 12px; padding: 14px; display: grid; gap: 10px; align-content: start; }
.oal-panel h3 { margin: 0; font-size: 13px; text-transform: uppercase; letter-spacing: 0.08em; color: var(--oal-accent); }
.oal-control { display: grid; gap: 4px; font-size: 12px; color: var(--oal-muted); }
.oal-control select, .oal-control input[type="range"] { width: 100%; accent-color: var(--oal-accent); }
.oal-control select { background: #0b1019; color: var(--oal-text); border: 1px solid var(--oal-border); border-radius: 8px; padding: 6px 8px; }
.oal-row { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: 12px; color: var(--oal-muted); }
.oal-toggle { display: flex; align-items: center; gap: 8px; font-size: 12px; color: var(--oal-text); }
.oal-readout { font-variant-numeric: tabular-nums; font-weight: 700; color: var(--oal-text); }
.oal-badge { display: inline-flex; align-items: center; padding: 2px 8px; border-radius: 999px; font-size: 11px; font-weight: 700; letter-spacing: 0.06em; border: 1px solid currentColor; }
.oal-badge[data-grade="AAA"] { color: #6bffb0; }
.oal-badge[data-grade="AA"] { color: #3fc8ff; }
.oal-badge[data-grade="AA_LARGE"] { color: #ffd166; }
.oal-badge[data-grade="FAIL"] { color: #ff5c7a; }
.oal-cards { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.oal-card { background: #000; border: 1px solid rgba(255, 255, 255, 0.14); border-radius: 10px; padding: 10px; min-height: 92px; display: grid; gap: 6px; align-content: start; }
.oal-card-title { font-size: 10px; letter-spacing: 0.08em; text-transform: uppercase; color: var(--oal-muted); }
.oal-swatch-row { display: grid; grid-template-columns: 54px 1fr 1fr 1fr; gap: 6px; align-items: center; font-size: 11px; color: var(--oal-muted); }
.oal-chip { height: 22px; border-radius: 6px; border: 1px solid rgba(255, 255, 255, 0.18); display: flex; align-items: center; justify-content: center; font-size: 10px; font-weight: 700; color: #02040a; text-shadow: 0 1px 0 rgba(255, 255, 255, 0.25); }
.oal-legibility-bar { height: 8px; border-radius: 999px; background: rgba(255, 255, 255, 0.08); overflow: hidden; }
.oal-legibility-fill { height: 100%; width: 0%; background: linear-gradient(90deg, #ff5c7a, #ffd166, #6bffb0); transition: width 120ms ease; }
.oal-destroyed { opacity: 0.4; }
@media (max-width: 640px) { .oal-cards { grid-template-columns: 1fr; } }
@media (prefers-reduced-motion: reduce) { .oal-legibility-fill { transition: none; } }
`;

/** Injects the scoped lab stylesheet into a document head exactly once. */
export function ensureOpticsLabStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const head = doc.head || doc.documentElement || null;
  if (!head || typeof head.appendChild !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(OPTICS_LAB_STYLE_ID);
    if (existing) return existing;
  }
  if (Array.isArray(head.children)) {
    const existing = head.children.find((child) => child && child.id === OPTICS_LAB_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = OPTICS_LAB_STYLE_ID;
  style.textContent = OPTICS_LAB_CSS;
  head.appendChild(style);
  return style;
}

function labMarkup(options) {
  const modeOptions = CVD_MODE_IDS
    .map((id) => `<option value="${id}"${id === options.cvdMode ? ' selected' : ''}>${CVD_MODES[id].label}</option>`)
    .join('');
  const paletteOptions = PALETTE_IDS
    .map((id) => `<option value="${id}"${id === options.paletteId ? ' selected' : ''}>${ADDITIVE_PALETTES[id].label}</option>`)
    .join('');

  return `
<div class="oal" data-optics-root>
  <div class="oal-header">
    <div>
      <h2 class="oal-title">Additive Micro-OLED Accessibility Lab</h2>
      <p class="oal-sub">CVD simulation · Daltonization · 1050-nit additive optics · 32-PPD legibility</p>
    </div>
    <span class="oal-badge" data-optics-contrast-badge data-grade="AAA">AAA</span>
  </div>

  <div class="oal-grid">
    <section class="oal-panel" aria-label="Color-vision deficiency controls">
      <h3>Color Vision</h3>
      <label class="oal-control">
        <span>CVD Simulation Mode</span>
        <select data-optics-cvd>${modeOptions}</select>
      </label>
      <label class="oal-control">
        <span>Severity <strong class="oal-readout" data-optics-severity-readout>${options.severity}%</strong></span>
        <input type="range" min="0" max="100" step="1" value="${options.severity}" data-optics-severity aria-label="CVD severity percent" />
      </label>
      <label class="oal-toggle">
        <input type="checkbox" data-optics-daltonize${options.daltonize ? ' checked' : ''} />
        <span>Daltonize correction</span>
      </label>
      <label class="oal-control">
        <span>Additive Palette</span>
        <select data-optics-palette>${paletteOptions}</select>
      </label>
    </section>

    <section class="oal-panel" aria-label="Additive optics controls">
      <h3>Additive Optics</h3>
      <label class="oal-control">
        <span>Ambient Light <strong class="oal-readout" data-optics-ambient-readout>${options.ambientLux} lux</strong></span>
        <input type="range" min="${AMBIENT_MIN_LUX}" max="${AMBIENT_MAX_LUX}" step="10" value="${options.ambientLux}" data-optics-ambient aria-label="Ambient lighting lux" />
      </label>
      <label class="oal-control">
        <span>Electrochromic Dimmer <strong class="oal-readout" data-optics-dimming-readout>${options.dimming}/5</strong></span>
        <input type="range" min="0" max="5" step="1" value="${options.dimming}" data-optics-dimming aria-label="Electrochromic dimming level" />
      </label>
      <label class="oal-control">
        <span>OLED Peak <strong class="oal-readout" data-optics-nits-readout>${options.oledNits} nits</strong></span>
        <input type="range" min="100" max="${PEAK_OLED_NITS}" step="10" value="${options.oledNits}" data-optics-nits aria-label="OLED brightness nits" />
      </label>
      <div class="oal-row">
        <span>Contrast</span>
        <span class="oal-readout" data-optics-contrast-readout>--</span>
      </div>
    </section>

    <section class="oal-panel" aria-label="32 PPD legibility controls">
      <h3>32-PPD Legibility</h3>
      <label class="oal-control">
        <span>Font Size <strong class="oal-readout" data-optics-font-readout>${options.fontSp} sp</strong></span>
        <input type="range" min="${MIN_FONT_SP}" max="${MAX_FONT_SP}" step="1" value="${options.fontSp}" data-optics-font aria-label="Font size in sp" />
      </label>
      <label class="oal-control">
        <span>Viewing Distance <strong class="oal-readout" data-optics-distance-readout>${options.distanceM.toFixed(1)} m</strong></span>
        <input type="range" min="${MIN_DISTANCE_M}" max="${MAX_DISTANCE_M}" step="0.1" value="${options.distanceM}" data-optics-distance aria-label="Viewing distance meters" />
      </label>
      <div class="oal-legibility-bar" aria-hidden="true">
        <div class="oal-legibility-fill" data-optics-legibility-fill></div>
      </div>
      <div class="oal-readout" data-optics-legibility-readout>--</div>
    </section>
  </div>

  <section class="oal-panel" aria-label="Live color-vision comparison">
    <h3>Raw HUD vs Simulated Vision vs Blood Aura Corrected</h3>
    <div class="oal-cards" data-optics-cards></div>
    <div data-optics-swatches></div>
  </section>
</div>`;
}

/* ── Interactive lab controller ─────────────────────────────────────────── */

function defaultState(options = {}) {
  return {
    cvdMode: normalizeCvdMode(options.cvdMode ?? 'DEUTERANOPIA'),
    severity: clamp(Math.round(finiteOr(options.severity, 100)), 0, 100),
    daltonize: Boolean(options.daltonize ?? false),
    paletteId: ADDITIVE_PALETTES[options.paletteId] ? options.paletteId : 'OBSIDIAN_CRIMSON',
    ambientLux: clamp(finiteOr(options.ambientLux, 1000), AMBIENT_MIN_LUX, AMBIENT_MAX_LUX),
    dimming: clamp(Math.round(finiteOr(options.dimming, 0)), MIN_DIMMING_LEVEL, MAX_DIMMING_LEVEL),
    oledNits: clamp(finiteOr(options.oledNits, PEAK_OLED_NITS), 100, PEAK_OLED_NITS),
    fontSp: clamp(finiteOr(options.fontSp, 20), MIN_FONT_SP, MAX_FONT_SP),
    distanceM: clamp(finiteOr(options.distanceM, 1.5), MIN_DISTANCE_M, MAX_DISTANCE_M),
  };
}

function buildSnapshot(state) {
  const mode = state.cvdMode;
  const severity = state.severity; // 0..100
  const severityUnit = severity / 100;
  const palette = ADDITIVE_PALETTES[state.paletteId] || ADDITIVE_PALETTES.OBSIDIAN_CRIMSON;

  const swatches = palette.colors.map(({ key, label, hex }) => {
    const raw = parseRgb(hex);
    const simulated = simulateCvdRgb(raw, mode, severityUnit);
    const corrected = state.daltonize ? daltonizeRgb(raw, mode) : raw;
    const correctedSimulated = simulateCvdRgb(corrected, mode, severityUnit);
    return {
      key,
      label,
      rawHex: hex,
      simulatedHex: rgbToHex(simulated),
      correctedHex: rgbToHex(corrected),
      correctedSimulatedHex: rgbToHex(correctedSimulated),
      rawRgb: raw,
      simulatedRgb: simulated,
      correctedRgb: corrected,
    };
  });

  const primaryRgb = parseRgb(palette.primary);
  const contrast = computeAdditiveContrastRatio(
    primaryRgb,
    state.ambientLux,
    state.dimming,
    state.oledNits,
  );
  const legibility = computeAngularLegibility({
    fontSizeSp: state.fontSp,
    distanceM: state.distanceM,
    ppd: DEFAULT_PPD,
  });

  return {
    cvdMode: mode,
    cvdLabel: CVD_MODES[mode].label,
    severity,
    daltonize: state.daltonize,
    paletteId: palette.id,
    paletteLabel: palette.label,
    palette,
    ambientLux: state.ambientLux,
    dimming: state.dimming,
    oledNits: state.oledNits,
    fontSp: state.fontSp,
    distanceM: state.distanceM,
    contrast,
    legibility,
    swatches,
  };
}

function makeNoopController() {
  const state = defaultState({});
  const noop = () => {};
  return {
    setCvdMode: noop,
    setCvdSeverity: noop,
    setDaltonize: noop,
    setPalette: noop,
    setAmbientLux: noop,
    setDimming: noop,
    setOledNits: noop,
    setFontSp: noop,
    setDistanceM: noop,
    getSnapshot: () => buildSnapshot(state),
    render: noop,
    destroy: noop,
  };
}

/**
 * Mounts the interactive optics accessibility lab into `containerEl`.
 * Returns a controller with live setters, `getSnapshot()` and `destroy()`.
 */
export function mountOpticsAccessibilityLab(containerEl, options = {}) {
  let container = containerEl;
  if (typeof container === 'string') {
    const doc = typeof document !== 'undefined' ? document : null;
    container = doc && typeof doc.querySelector === 'function'
      ? doc.querySelector(container)
      : null;
  }
  if (!container || typeof container !== 'object') {
    return makeNoopController();
  }

  const doc = container.ownerDocument || (typeof document !== 'undefined' ? document : null);
  const state = defaultState(options);

  if (doc) ensureOpticsLabStyles(doc);

  const resolve = (selector) => {
    if (typeof container.querySelector === 'function') {
      try {
        return container.querySelector(selector);
      } catch {
        return null;
      }
    }
    return null;
  };

  try {
    container.innerHTML = labMarkup(state);
  } catch {
    return makeNoopController();
  }

  const els = {
    cvd: resolve('[data-optics-cvd]'),
    severity: resolve('[data-optics-severity]'),
    severityReadout: resolve('[data-optics-severity-readout]'),
    daltonize: resolve('[data-optics-daltonize]'),
    palette: resolve('[data-optics-palette]'),
    ambient: resolve('[data-optics-ambient]'),
    ambientReadout: resolve('[data-optics-ambient-readout]'),
    dimming: resolve('[data-optics-dimming]'),
    dimmingReadout: resolve('[data-optics-dimming-readout]'),
    nits: resolve('[data-optics-nits]'),
    nitsReadout: resolve('[data-optics-nits-readout]'),
    font: resolve('[data-optics-font]'),
    fontReadout: resolve('[data-optics-font-readout]'),
    distance: resolve('[data-optics-distance]'),
    distanceReadout: resolve('[data-optics-distance-readout]'),
    contrastReadout: resolve('[data-optics-contrast-readout]'),
    contrastBadge: resolve('[data-optics-contrast-badge]'),
    legibilityReadout: resolve('[data-optics-legibility-readout]'),
    legibilityFill: resolve('[data-optics-legibility-fill]'),
    swatches: resolve('[data-optics-swatches]'),
    cards: resolve('[data-optics-cards]'),
  };

  const listeners = [];
  const listen = (el, type, handler) => {
    if (!el || typeof el.addEventListener !== 'function') return;
    el.addEventListener(type, handler);
    listeners.push({ el, type, handler });
  };

  let destroyed = false;

  const setText = (el, text) => {
    if (el && 'textContent' in el) el.textContent = text;
  };
  const setValue = (el, value) => {
    if (el && 'value' in el) el.value = String(value);
  };
  const setChecked = (el, value) => {
    if (el && 'checked' in el) el.checked = Boolean(value);
  };
  const setAttr = (el, name, value) => {
    if (el && typeof el.setAttribute === 'function') el.setAttribute(name, String(value));
  };

  const ratingLabels = {
    CRISP_AAA: 'CRISP · AAA',
    COMFORTABLE_AA: 'COMFORTABLE · AA',
    TOO_SMALL_STRAIN: 'TOO SMALL · EYE STRAIN',
  };

  const renderSwatches = (snapshot) => {
    if (!els.swatches) return;
    const rows = snapshot.swatches.map((sw) => `
      <div class="oal-swatch-row">
        <span>${sw.label}</span>
        <span class="oal-chip" style="background:${sw.rawHex};color:#02040a" title="Raw ${sw.rawHex}">${sw.rawHex}</span>
        <span class="oal-chip" style="background:${sw.simulatedHex};color:#02040a" title="Simulated ${sw.simulatedHex}">${sw.simulatedHex}</span>
        <span class="oal-chip" style="background:${sw.correctedHex};color:#02040a" title="Corrected ${sw.correctedHex}">${sw.correctedHex}</span>
      </div>`).join('');
    els.swatches.innerHTML = rows;
  };

  const renderCards = (snapshot) => {
    if (!els.cards) return;
    const [primary, secondary, warning, success] = snapshot.swatches;
    const card = (title, p, s, w) => `
      <div class="oal-card">
        <div class="oal-card-title">${title}</div>
        <div style="color:${p};font-weight:700;font-size:15px;line-height:1.1">Blood Aura HUD</div>
        <div style="color:${s};font-size:11px">Signal 98% · Link stable</div>
        <div style="color:${w};font-size:11px;border-left:2px solid ${w};padding-left:6px">Low battery warning</div>
      </div>`;
    els.cards.innerHTML = [
      card('Raw HUD', primary.rawHex, secondary.rawHex, warning.rawHex),
      card('Simulated Vision', primary.simulatedHex, secondary.simulatedHex, warning.simulatedHex),
      card('Blood Aura Corrected', primary.correctedHex, secondary.correctedHex, warning.correctedHex),
    ].join('');
    // Keep the success color referenced for screen-reader/status completeness.
    if (success && els.cards) {
      els.cards.setAttribute?.('data-success', success.correctedHex);
    }
  };

  const render = () => {
    if (destroyed) return null;
    const snapshot = buildSnapshot(state);

    setValue(els.cvd, state.cvdMode);
    setValue(els.severity, state.severity);
    setText(els.severityReadout, `${state.severity}%`);
    setChecked(els.daltonize, state.daltonize);
    setValue(els.palette, state.paletteId);
    setValue(els.ambient, state.ambientLux);
    setText(els.ambientReadout, `${state.ambientLux} lux`);
    setValue(els.dimming, state.dimming);
    setText(els.dimmingReadout, `${state.dimming}/5`);
    setValue(els.nits, state.oledNits);
    setText(els.nitsReadout, `${state.oledNits} nits`);
    setValue(els.font, state.fontSp);
    setText(els.fontReadout, `${state.fontSp} sp`);
    setValue(els.distance, state.distanceM.toFixed(1));
    setText(els.distanceReadout, `${state.distanceM.toFixed(1)} m`);

    const { contrast, legibility } = snapshot;
    setText(els.contrastReadout, `${contrast.contrastRatio.toFixed(2)}:1`);
    setText(els.contrastBadge, `WCAG ${contrast.wcag}`);
    setAttr(els.contrastBadge, 'data-grade', contrast.wcag);
    setText(
      els.legibilityReadout,
      `${legibility.angularDeg.toFixed(2)}° · ${legibility.angularArcmin.toFixed(1)}′ · ${legibility.renderedPx.toFixed(1)} px @ ${legibility.ppd} PPD · ${ratingLabels[legibility.rating]}`,
    );
    if (els.legibilityFill && els.legibilityFill.style) {
      const pct = clamp((legibility.renderedPx / 24) * 100, 0, 100);
      els.legibilityFill.style.width = `${pct.toFixed(1)}%`;
    }

    renderCards(snapshot);
    renderSwatches(snapshot);
    return snapshot;
  };

  listen(els.cvd, 'change', (event) => {
    const value = event?.target?.value ?? els.cvd?.value;
    if (value !== undefined) setCvdMode(value);
  });
  listen(els.severity, 'input', (event) => {
    const value = event?.target?.value ?? els.severity?.value;
    setCvdSeverity(Number(value));
  });
  listen(els.daltonize, 'change', (event) => {
    const checked = event?.target?.checked ?? Boolean(els.daltonize?.checked);
    setDaltonize(checked);
  });
  listen(els.palette, 'change', (event) => {
    const value = event?.target?.value ?? els.palette?.value;
    setPalette(value);
  });
  listen(els.ambient, 'input', (event) => {
    const value = event?.target?.value ?? els.ambient?.value;
    setAmbientLux(Number(value));
  });
  listen(els.dimming, 'input', (event) => {
    const value = event?.target?.value ?? els.dimming?.value;
    setDimming(Number(value));
  });
  listen(els.nits, 'input', (event) => {
    const value = event?.target?.value ?? els.nits?.value;
    setOledNits(Number(value));
  });
  listen(els.font, 'input', (event) => {
    const value = event?.target?.value ?? els.font?.value;
    setFontSp(Number(value));
  });
  listen(els.distance, 'input', (event) => {
    const value = event?.target?.value ?? els.distance?.value;
    setDistanceM(Number(value));
  });

  function setCvdMode(mode) {
    if (destroyed) return;
    state.cvdMode = normalizeCvdMode(mode);
    render();
  }

  function setCvdSeverity(severity) {
    if (destroyed) return;
    state.severity = clamp(Math.round(finiteOr(severity, state.severity)), 0, 100);
    render();
  }

  function setDaltonize(enabled) {
    if (destroyed) return;
    state.daltonize = Boolean(enabled);
    render();
  }

  function setPalette(paletteId) {
    if (destroyed) return;
    const key = typeof paletteId === 'string' ? paletteId.trim().toUpperCase() : '';
    if (ADDITIVE_PALETTES[key]) state.paletteId = key;
    render();
  }

  function setAmbientLux(lux) {
    if (destroyed) return;
    state.ambientLux = clamp(finiteOr(lux, state.ambientLux), AMBIENT_MIN_LUX, AMBIENT_MAX_LUX);
    render();
  }

  function setDimming(level) {
    if (destroyed) return;
    state.dimming = clamp(
      Math.round(finiteOr(level, state.dimming)),
      MIN_DIMMING_LEVEL,
      MAX_DIMMING_LEVEL,
    );
    render();
  }

  function setOledNits(nits) {
    if (destroyed) return;
    state.oledNits = clamp(finiteOr(nits, state.oledNits), 100, PEAK_OLED_NITS);
    render();
  }

  function setFontSp(sp) {
    if (destroyed) return;
    state.fontSp = clamp(finiteOr(sp, state.fontSp), MIN_FONT_SP, MAX_FONT_SP);
    render();
  }

  function setDistanceM(distance) {
    if (destroyed) return;
    state.distanceM = clamp(
      Math.round(finiteOr(distance, state.distanceM) * 10) / 10,
      MIN_DISTANCE_M,
      MAX_DISTANCE_M,
    );
    render();
  }

  function getSnapshot() {
    return buildSnapshot(state);
  }

  function destroy() {
    if (destroyed) return;
    destroyed = true;
    for (const { el, type, handler } of listeners) {
      if (el && typeof el.removeEventListener === 'function') {
        el.removeEventListener(type, handler);
      }
    }
    listeners.length = 0;
    try {
      container.innerHTML = '';
    } catch {
      // ignore read-only hosts
    }
    if (container.classList && typeof container.classList.add === 'function') {
      container.classList.add('oal-destroyed');
    }
  }

  render();

  return {
    setCvdMode,
    setCvdSeverity,
    setDaltonize,
    setPalette,
    setAmbientLux,
    setDimming,
    setOledNits,
    setFontSp,
    setDistanceM,
    getSnapshot,
    render,
    destroy,
  };
}

export default mountOpticsAccessibilityLab;
