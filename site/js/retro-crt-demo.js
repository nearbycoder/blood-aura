// Blood Aura — Interactive Retro Spatial Arcade CRT Shader & 120Hz BFI Lab.
//
// Standalone, zero-dependency ES module for the Blood Aura GitHub Pages site.
// No DOM access happens at import time, so the pure math/catalog helpers can be
// imported directly in Node tests and headless hosts.
//
// `mountRetroCrtDemo(containerEl, options)` renders a live animated pixel-art
// retro starfighter / cyber-run scene inside an interactive curved CRT canvas:
//   - integer-scaled pixel grid with a live 1920×1200 Aura Micro-OLED readout
//   - real-time scanlines, RGB phosphor masks, barrel curvature, halation glow
//   - swappable arcade cabinets / bezels and a TATE vertical mode toggle
//   - 120Hz OLED Black Frame Insertion with duty-cycle brightness compensation
//     capped at Aura's 1050-nit peak, plus a motion-clarity comparator.
//
// Pure helpers exported for Node tests:
//   RETRO_SYSTEMS, PHOSPHOR_MASKS, CABINET_BEZELS,
//   computeIntegerScale, evaluateScanlineGain, distortBarrelUv,
//   computeBfiBrightnessCompensation, resolveRetroSystem, resolvePhosphorMask,
//   resolveCabinetBezel, formatIntegerScaleReadout, ensureRetroCrtStyles.

/* ── Small numeric helpers ─────────────────────────────────────────────────── */

const TAU = Math.PI * 2;

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const finiteNumber = (value, fallback = 0) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

const roundTo = (value, places = 2) => {
  const factor = 10 ** places;
  const rounded = Math.round((value + Number.EPSILON) * factor) / factor;
  return rounded === 0 ? 0 : rounded;
};

function hash01(seed, index) {
  let x = (seed ^ Math.imul((index + 1) | 0, 0x9e3779b1)) >>> 0;
  x = (x ^ (x << 13)) >>> 0;
  x = (x ^ (x >>> 17)) >>> 0;
  x = (x ^ (x << 5)) >>> 0;
  return x / 4294967296;
}

/* ── Aura display constants ────────────────────────────────────────────────── */

export const DEVICE_NAME = 'XREAL Aura';
export const AURA_TARGET_WIDTH = 1920;
export const AURA_TARGET_HEIGHT = 1200;
export const AURA_REFRESH_HZ = 120;
export const AURA_PEAK_NITS = 1050;
export const AURA_BASE_NITS = 420;
export const BFI_DUTY_CYCLE = 0.5;
export const BFI_SOURCE_HZ = 60;

export const AURA_DISPLAY = Object.freeze({
  name: 'XREAL Aura Micro-OLED',
  width: AURA_TARGET_WIDTH,
  height: AURA_TARGET_HEIGHT,
  aspect: '16:10',
  refreshHz: AURA_REFRESH_HZ,
  peakNits: AURA_PEAK_NITS,
  baseNits: AURA_BASE_NITS,
  opticsFloor: '#000000',
});

export const RETRO_CRT_STYLE_ID = 'retro-crt-demo-styles';
export const STYLE_ELEMENT_ID = RETRO_CRT_STYLE_ID;

/* ── Catalog: retro systems ────────────────────────────────────────────────── */

function systemDef(id, label, name, width, height, extra = {}) {
  return Object.freeze({
    id,
    label,
    name,
    shortName: label,
    width,
    height,
    nativeW: width,
    nativeH: height,
    aspectRatio: width / height,
    aspectLabel: `${width}:${height}`,
    ...extra,
    vertical: Boolean(extra.vertical),
    tate: Boolean(extra.vertical),
  });
}

/** Seven playable retro source resolutions, including vertical ARCADE_TATE. */
export const RETRO_SYSTEMS = Object.freeze({
  SNES: systemDef('SNES', 'SNES', 'Super Nintendo', 256, 224, {
    refreshHz: 60.0988,
    era: '1990',
    accent: '#ff2e58',
    pixelAspect: '8:7',
    description: '256×224 · 15-bit PPU · 60.09 Hz · classic 4:3 CRT console.',
  }),
  NES: systemDef('NES', 'NES', 'Nintendo Entertainment System', 256, 240, {
    refreshHz: 60.0988,
    era: '1983',
    accent: '#f5c451',
    pixelAspect: '8:7',
    description: '256×240 · 8-bit PPU · 60.09 Hz · NTSC overscan frame.',
  }),
  GENESIS: systemDef('GENESIS', 'GENESIS', 'Sega Mega Drive / Genesis', 320, 224, {
    refreshHz: 59.9227,
    era: '1988',
    accent: '#38bdf8',
    pixelAspect: '10:7',
    description: '320×224 · VDP · 59.92 Hz · wide 16-bit arcade action.',
  }),
  PS1: systemDef('PS1', 'PS1', 'Sony PlayStation', 320, 240, {
    refreshHz: 59.94,
    era: '1994',
    accent: '#a78bfa',
    pixelAspect: '1:1',
    description: '320×240 · 15-bit framebuffer · 59.94 Hz · 3D polygon era.',
  }),
  NEOGEO: systemDef('NEOGEO', 'NEOGEO', 'SNK Neo Geo AES / MVS', 320, 224, {
    refreshHz: 59.1856,
    era: '1990',
    accent: '#ffb347',
    pixelAspect: '1:1',
    description: '320×224 · LSPC2-A2 · 59.19 Hz · 4,096-color arcade sprites.',
  }),
  GBA: systemDef('GBA', 'GBA', 'Game Boy Advance', 240, 160, {
    refreshHz: 59.7275,
    era: '2001',
    accent: '#2dffb3',
    pixelAspect: '1:1',
    description: '240×160 · TFT LCD · 59.73 Hz · 3:2 handheld pixel grid.',
  }),
  ARCADE_TATE: systemDef('ARCADE_TATE', 'ARCADE TATE', 'Arcade TATE CRT', 224, 288, {
    refreshHz: 59.1856,
    era: '1985',
    accent: '#ff2e58',
    pixelAspect: '1:1',
    vertical: true,
    aspectLabel: '3:4 vertical',
    description: '224×288 · 3:4 vertical TATE · 59.19 Hz · shoot-’em-up monitor.',
  }),
});

export const RETRO_SYSTEM_IDS = Object.freeze(Object.keys(RETRO_SYSTEMS));
export const RETRO_SYSTEM_LIST = Object.freeze(RETRO_SYSTEM_IDS.map((id) => RETRO_SYSTEMS[id]));

/* ── Catalog: phosphor masks ───────────────────────────────────────────────── */

function maskDef(id, label, pattern, extra = {}) {
  return Object.freeze({
    id,
    label,
    pattern,
    rgb: Object.freeze(extra.rgb || ['#ff3b5e', '#38ff8c', '#3a7dff']),
    pitch: extra.pitch || 3,
    gap: extra.gap ?? 0.28,
    brightness: extra.brightness ?? 1,
    scanlineBias: extra.scanlineBias ?? 1,
    description: extra.description || '',
    ...extra,
  });
}

/** Five phosphor/aperture mask profiles for the CRT shader pass. */
export const PHOSPHOR_MASKS = Object.freeze({
  TRINITRON_GRILLE: maskDef('TRINITRON_GRILLE', 'Trinitron Grille', 'vertical_aperture', {
    pitch: 3,
    gap: 0.24,
    brightness: 1.08,
    rgb: ['#ff2e58', '#38ff8c', '#3a8bff'],
    description: 'Vertical RGB aperture grille with thin tungsten wires.',
  }),
  PVM_TRIAD: maskDef('PVM_TRIAD', 'PVM Triad', 'rgb_triad', {
    pitch: 3,
    gap: 0.3,
    brightness: 1.04,
    rgb: ['#ff3b5e', '#3bff8f', '#3b7bff'],
    description: 'Broadcast PVM shadow-mask triads in a staggered brick grid.',
  }),
  SLOT_MASK: maskDef('SLOT_MASK', 'Slot Mask', 'slot_mask', {
    pitch: 4,
    gap: 0.32,
    brightness: 1.02,
    rgb: ['#ff4a5f', '#4dff8f', '#4a86ff'],
    description: 'Staggered vertical phosphor slots with dark matrix separators.',
  }),
  GBA_LCD: maskDef('GBA_LCD', 'GBA LCD', 'lcd_grid', {
    pitch: 4,
    gap: 0.18,
    brightness: 0.96,
    rgb: ['#b6ffd8', '#8df5b8', '#d8ffe9'],
    description: 'Visible handheld TFT pixel grid with soft green backlight.',
  }),
  RAW_PIXELS: maskDef('RAW_PIXELS', 'Raw Pixels', 'none', {
    pitch: 1,
    gap: 0,
    brightness: 1,
    rgb: ['#ffffff', '#ffffff', '#ffffff'],
    description: 'No phosphor mask — clean integer-scaled pixels.',
  }),
});

export const PHOSPHOR_MASK_IDS = Object.freeze(Object.keys(PHOSPHOR_MASKS));
export const PHOSPHOR_MASK_LIST = Object.freeze(PHOSPHOR_MASK_IDS.map((id) => PHOSPHOR_MASKS[id]));

/* ── Catalog: cabinet bezels ───────────────────────────────────────────────── */

function bezelDef(id, label, extra = {}) {
  return Object.freeze({
    id,
    label,
    brand: extra.brand || 'AURA',
    tagline: extra.tagline || '',
    frameColor: extra.frameColor || '#12131c',
    frameDark: extra.frameDark || '#05060c',
    bevelColor: extra.bevelColor || '#2b2d42',
    accent: extra.accent || '#38bdf8',
    accent2: extra.accent2 || '#ff2e58',
    glow: extra.glow || '#38bdf8',
    innerRadius: extra.innerRadius ?? 18,
    insetRatio: extra.insetRatio ?? 0.045,
    additive: Boolean(extra.additive),
    description: extra.description || '',
    ...extra,
  });
}

/** Four arcade cabinet / bezel treatments, including additive bezel-free mode. */
export const CABINET_BEZELS = Object.freeze({
  NEON_TOKYO: bezelDef('NEON_TOKYO', 'Neon Tokyo', {
    brand: 'TOKYO ’89',
    tagline: 'NEON ARCADE',
    frameColor: '#160b24',
    frameDark: '#07030f',
    bevelColor: '#3a1b55',
    accent: '#ff2e58',
    accent2: '#38bdf8',
    glow: '#ff2e58',
    innerRadius: 20,
    insetRatio: 0.055,
    description: 'Midnight purple cabinet with magenta/cyan neon tube trim.',
  }),
  SONY_PVM: bezelDef('SONY_PVM', 'Sony PVM', {
    brand: 'PVM-20L5',
    tagline: 'TRINITRON BROADCAST',
    frameColor: '#27282b',
    frameDark: '#101113',
    bevelColor: '#4b4d52',
    accent: '#2dffb3',
    accent2: '#f5c451',
    glow: '#2dffb3',
    innerRadius: 12,
    insetRatio: 0.05,
    description: 'Pro broadcast charcoal monitor with green power LED and vents.',
  }),
  CYBER_PRISM: bezelDef('CYBER_PRISM', 'Cyber Prism', {
    brand: 'PRISM-Ω',
    tagline: 'SPECTRAL GLASS',
    frameColor: '#0a1424',
    frameDark: '#04060d',
    bevelColor: '#1f3f66',
    accent: '#a78bfa',
    accent2: '#f5c451',
    glow: '#38bdf8',
    innerRadius: 16,
    insetRatio: 0.05,
    description: 'Iridescent glass cabinet with prism cyan, violet and gold trim.',
  }),
  BEZEL_FREE_ADDITIVE: bezelDef('BEZEL_FREE_ADDITIVE', 'Bezel-Free Additive', {
    brand: '',
    tagline: '',
    frameColor: '#000000',
    frameDark: '#000000',
    bevelColor: '#000000',
    accent: '#ff2e58',
    accent2: '#38bdf8',
    glow: '#000000',
    innerRadius: 6,
    insetRatio: 0,
    additive: true,
    description: 'Floating additive-optics image on pure #000000 transparent glass.',
  }),
});

export const CABINET_BEZEL_IDS = Object.freeze(Object.keys(CABINET_BEZELS));
export const CABINET_BEZEL_LIST = Object.freeze(CABINET_BEZEL_IDS.map((id) => CABINET_BEZELS[id]));

/* ── Catalog resolvers ─────────────────────────────────────────────────────── */

const SYSTEM_ALIASES = Object.freeze({
  snes: 'SNES', supernintendo: 'SNES', 'super-nintendo': 'SNES', super_famicom: 'SNES', sfam: 'SNES',
  nes: 'NES', famicom: 'NES', nintendo: 'NES', '8bit': 'NES',
  genesis: 'GENESIS', megadrive: 'GENESIS', 'mega-drive': 'GENESIS', sega: 'GENESIS', md: 'GENESIS',
  ps1: 'PS1', psx: 'PS1', playstation: 'PS1', sonyps1: 'PS1',
  neogeo: 'NEOGEO', neo_geo: 'NEOGEO', 'neo-geo': 'NEOGEO', aes: 'NEOGEO', mvs: 'NEOGEO', snk: 'NEOGEO',
  gba: 'GBA', gameboyadvance: 'GBA', 'game-boy-advance': 'GBA', gameboy: 'GBA',
  arcadetate: 'ARCADE_TATE', arcade_tate: 'ARCADE_TATE', 'arcade-tate': 'ARCADE_TATE', tate: 'ARCADE_TATE',
  vertical: 'ARCADE_TATE', shootemup: 'ARCADE_TATE',
});

const MASK_ALIASES = Object.freeze({
  trinitrongrille: 'TRINITRON_GRILLE', trinitron: 'TRINITRON_GRILLE', grille: 'TRINITRON_GRILLE', aperture: 'TRINITRON_GRILLE',
  pvmtriad: 'PVM_TRIAD', pvm: 'PVM_TRIAD', triad: 'PVM_TRIAD', shadowmask: 'PVM_TRIAD',
  slotmask: 'SLOT_MASK', slot: 'SLOT_MASK', slots: 'SLOT_MASK',
  gbalcd: 'GBA_LCD', gba: 'GBA_LCD', lcd: 'GBA_LCD', tft: 'GBA_LCD',
  rawpixels: 'RAW_PIXELS', raw: 'RAW_PIXELS', none: 'RAW_PIXELS', clean: 'RAW_PIXELS', pixels: 'RAW_PIXELS',
});

const BEZEL_ALIASES = Object.freeze({
  neontokyo: 'NEON_TOKYO', tokyo: 'NEON_TOKYO', neon: 'NEON_TOKYO', arcade: 'NEON_TOKYO',
  sonypvm: 'SONY_PVM', pvm: 'SONY_PVM', sony: 'SONY_PVM', broadcast: 'SONY_PVM',
  cyberprism: 'CYBER_PRISM', prism: 'CYBER_PRISM', cyber: 'CYBER_PRISM', spectral: 'CYBER_PRISM',
  bezelfreeadditive: 'BEZEL_FREE_ADDITIVE', bezelfree: 'BEZEL_FREE_ADDITIVE', 'bezel-free': 'BEZEL_FREE_ADDITIVE',
  additive: 'BEZEL_FREE_ADDITIVE', free: 'BEZEL_FREE_ADDITIVE', none: 'BEZEL_FREE_ADDITIVE', raw: 'BEZEL_FREE_ADDITIVE',
});

function normalizeKey(value) {
  return String(value == null ? '' : value).trim().toLowerCase().replace(/[\s_]+/g, '');
}

export function resolveRetroSystem(value) {
  if (value && typeof value === 'object' && typeof value.id === 'string' && RETRO_SYSTEMS[value.id]) {
    return RETRO_SYSTEMS[value.id];
  }
  if (typeof value !== 'string' || !value.trim()) return null;
  const raw = value.trim();
  if (RETRO_SYSTEMS[raw.toUpperCase()]) return RETRO_SYSTEMS[raw.toUpperCase()];
  const key = normalizeKey(raw);
  const aliased = SYSTEM_ALIASES[key] || SYSTEM_ALIASES[key.replace(/-/g, '')];
  if (aliased) return RETRO_SYSTEMS[aliased];
  const upper = raw.toUpperCase().replace(/[\s-]+/g, '_');
  return RETRO_SYSTEMS[upper] || null;
}

export function resolvePhosphorMask(value) {
  if (value && typeof value === 'object' && typeof value.id === 'string' && PHOSPHOR_MASKS[value.id]) {
    return PHOSPHOR_MASKS[value.id];
  }
  if (typeof value !== 'string' || !value.trim()) return null;
  const raw = value.trim();
  const upper = raw.toUpperCase().replace(/[\s-]+/g, '_');
  if (PHOSPHOR_MASKS[upper]) return PHOSPHOR_MASKS[upper];
  const key = normalizeKey(raw);
  const aliased = MASK_ALIASES[key];
  return aliased ? PHOSPHOR_MASKS[aliased] : null;
}

export function resolveCabinetBezel(value) {
  if (value && typeof value === 'object' && typeof value.id === 'string' && CABINET_BEZELS[value.id]) {
    return CABINET_BEZELS[value.id];
  }
  if (typeof value !== 'string' || !value.trim()) return null;
  const raw = value.trim();
  const upper = raw.toUpperCase().replace(/[\s-]+/g, '_');
  if (CABINET_BEZELS[upper]) return CABINET_BEZELS[upper];
  const key = normalizeKey(raw);
  const aliased = BEZEL_ALIASES[key] || BEZEL_ALIASES[key.replace(/-/g, '')];
  return aliased ? CABINET_BEZELS[aliased] : null;
}

/* ── Pure CRT / scaling math ───────────────────────────────────────────────── */

/**
 * Fit a native retro framebuffer into a target display using the largest exact
 * integer scale that fits. Returns scaled dimensions, per-side and total
 * margins, fill ratios and aspect accuracy (1 = native aspect equals target).
 */
export function computeIntegerScale(nativeW, nativeH, targetW = AURA_TARGET_WIDTH, targetH = AURA_TARGET_HEIGHT) {
  const nw = Math.max(1, Math.round(finiteNumber(nativeW, 256)));
  const nh = Math.max(1, Math.round(finiteNumber(nativeH, 224)));
  const tw = Math.max(1, Math.round(finiteNumber(targetW, AURA_TARGET_WIDTH)));
  const th = Math.max(1, Math.round(finiteNumber(targetH, AURA_TARGET_HEIGHT)));

  const rawScale = Math.min(tw / nw, th / nh);
  const scale = Math.max(0, Math.floor(rawScale + 1e-9));
  const scaledW = nw * scale;
  const scaledH = nh * scale;
  const totalMarginX = tw - scaledW;
  const totalMarginY = th - scaledH;
  const marginX = Math.floor(totalMarginX / 2);
  const marginY = Math.floor(totalMarginY / 2);
  const nativeAspect = nw / nh;
  const targetAspect = tw / th;
  const aspectError = Math.abs(nativeAspect - targetAspect) / targetAspect;
  const aspectAccuracy = roundTo(clamp(1 - aspectError, 0, 1), 4);
  const scaledAspect = scaledW > 0 && scaledH > 0 ? scaledW / scaledH : nativeAspect;

  return {
    nativeW: nw,
    nativeH: nh,
    targetW: tw,
    targetH: th,
    scale,
    integerScale: scale,
    rawScale: roundTo(rawScale, 4),
    scaledW,
    scaledH,
    scaledWidth: scaledW,
    scaledHeight: scaledH,
    layoutWidth: scaledW,
    layoutHeight: scaledH,
    marginX,
    marginY,
    horizontalMargin: totalMarginX,
    verticalMargin: totalMarginY,
    totalMarginPixels: totalMarginX + totalMarginY,
    marginPixels: marginX + marginY,
    fillRatioW: roundTo(scaledW / tw, 4),
    fillRatioH: roundTo(scaledH / th, 4),
    widthFillPct: roundTo((scaledW / tw) * 100, 2),
    heightFillPct: roundTo((scaledH / th) * 100, 2),
    areaFillPct: roundTo(((scaledW * scaledH) / (tw * th)) * 100, 2),
    nativeAspectRatio: roundTo(nativeAspect, 5),
    targetAspectRatio: roundTo(targetAspect, 5),
    scaledAspectRatio: roundTo(scaledAspect, 5),
    aspectRatio: roundTo(nativeAspect, 5),
    aspectAccuracy,
    aspectAccuracyPct: roundTo(aspectAccuracy * 100, 2),
    aspectErrorPct: roundTo(aspectError * 100, 2),
    aspectPreserved: scaledW === nw * scale && scaledH === nh * scale,
    pixelPerfect: scale >= 1 && Number.isInteger(scaledW) && Number.isInteger(scaledH),
    overscan: scaledW > tw || scaledH > th,
    integer: Number.isInteger(scale),
  };
}

/**
 * Multiplicative CRT scanline beam profile. v is the normalized vertical
 * coordinate [0, 1]; gain peaks at 1.0 at each scanline centre and falls to
 * `1 - intensity` at the inter-line boundary. The gain is strictly
 * multiplicative and non-negative, so `#000000` pixels remain exactly black
 * (the Aura additive-optics transparency floor).
 */
export function evaluateScanlineGain(v, lineCount, intensity = 0.55) {
  const vv = clamp(finiteNumber(v, 0), 0, 1);
  const lines = Math.max(1, Math.round(finiteNumber(lineCount, 224)));
  const amt = clamp(finiteNumber(intensity, 0.55), 0, 1);
  if (amt <= 0) return 1;

  const y = vv * lines;
  const phase = y - Math.floor(y);
  const distFromCenter = Math.abs(phase - 0.5) * 2; // 0 at centre, 1 at boundary
  const edge = Math.exp(-3.2);
  const beam = (Math.exp(-3.2 * distFromCenter * distFromCenter) - edge) / (1 - edge);
  const normalized = clamp(beam, 0, 1);
  const gain = 1 - amt * (1 - normalized);
  return clamp(gain, 0, 1);
}

/**
 * Barrel-distortion UV mapping for the CRT shader. Maps an output UV in
 * [0, 1] to the warped source UV: centre stays fixed, edges/corners are pushed
 * outward by `1 + curvature * r²` (normalized so corners sit at r² = 1).
 * Samples whose warped UV leaves [0, 1] are flagged `inside: false` and are
 * rendered as pure #000000 bezel / optics floor.
 */
export function distortBarrelUv(u, v, curvature = 0.22) {
  const uu = finiteNumber(u, 0.5);
  const vv = finiteNumber(v, 0.5);
  const k = clamp(finiteNumber(curvature, 0.22), 0, 0.75);
  const dx = uu - 0.5;
  const dy = vv - 0.5;
  const r2 = dx * dx + dy * dy;
  const r2Norm = clamp(r2 / 0.5, 0, 4);
  const radialGain = 1 + k * r2Norm;
  const outU = 0.5 + dx * radialGain;
  const outV = 0.5 + dy * radialGain;
  const inside = outU >= 0 && outU <= 1 && outV >= 0 && outV <= 1;
  const edge = k <= 0 ? 0 : clamp(Math.sqrt(r2Norm), 0, 1);

  return {
    u: outU,
    v: outV,
    sourceU: outU,
    sourceV: outV,
    inside,
    edge,
    dx,
    dy,
    r2,
    r2Norm,
    radialGain,
    curvature: k,
    clampedU: clamp(outU, 0, 1),
    clampedV: clamp(outV, 0, 1),
  };
}

/**
 * 120Hz OLED Black Frame Insertion brightness compensation.
 * BFI inserts a black frame every other 120Hz refresh (50% duty cycle), so the
 * emission frame is boosted by 1 / dutyCycle = 2× to preserve perceived nits,
 * then safely capped at Aura's 1050-nit peak. Motion clarity doubles (sample &
 * hold smear is replaced by a crisp 1/120s impulse).
 */
export function computeBfiBrightnessCompensation(bfiEnabled, baseNits = AURA_BASE_NITS, maxNits = AURA_PEAK_NITS) {
  const peak = Math.max(1, finiteNumber(maxNits, AURA_PEAK_NITS));
  const base = clamp(finiteNumber(baseNits, AURA_BASE_NITS), 0, peak);
  const enabled = Boolean(bfiEnabled);
  const dutyCycle = enabled ? BFI_DUTY_CYCLE : 1;
  const boostFactor = 1 / dutyCycle;
  const requestedNits = base * boostFactor;
  const outputNits = Math.min(peak, requestedNits);
  const capped = requestedNits > peak + 1e-9;
  const perceivedNits = outputNits * dutyCycle;
  const clarityGain = boostFactor;

  return {
    enabled,
    bfiEnabled: enabled,
    baseNits: roundTo(base, 2),
    peakNits: roundTo(peak, 2),
    maxNits: roundTo(peak, 2),
    dutyCycle,
    dutyCyclePct: roundTo(dutyCycle * 100, 1),
    boostFactor: roundTo(boostFactor, 3),
    boostPct: roundTo((boostFactor - 1) * 100, 1),
    requestedNits: roundTo(requestedNits, 2),
    compensatedNits: roundTo(outputNits, 2),
    outputNits: roundTo(outputNits, 2),
    nits: roundTo(outputNits, 2),
    perceivedNits: roundTo(perceivedNits, 2),
    capped,
    clamped: capped,
    headroomNits: roundTo(peak - outputNits, 2),
    safe: outputNits <= peak + 1e-9,
    motionClarityGain: roundTo(clarityGain, 3),
    motionClarityPct: roundTo(clarityGain * 100, 1),
    refreshHz: AURA_REFRESH_HZ,
    sourceHz: enabled ? BFI_SOURCE_HZ : AURA_REFRESH_HZ,
    blackFramesPerSecond: enabled ? AURA_REFRESH_HZ * BFI_DUTY_CYCLE : 0,
    reason: !enabled ? 'bfi_off' : capped ? 'peak_nits_cap' : 'duty_cycle_compensated',
  };
}

/* ── Readout formatters ────────────────────────────────────────────────────── */

export function formatIntegerScaleReadout(layout, system = null) {
  if (!layout || typeof layout !== 'object') return '';
  const label = system && typeof system === 'object' ? (system.label || system.id || '') : String(system || '');
  const prefix = label ? `${label} ` : '';
  return `${prefix}${layout.nativeW}×${layout.nativeH} → ${layout.scale}× integer = ${layout.scaledW}×${layout.scaledH} · margins ${layout.marginX}×${layout.marginY}px/side (${layout.totalMarginPixels}px total) · fit ${layout.heightFillPct}% · aspect accuracy ${layout.aspectAccuracyPct}% · Aura ${layout.targetW}×${layout.targetH}`;
}

export function formatBfiReadout(comp) {
  if (!comp || typeof comp !== 'object') return '';
  if (!comp.enabled) {
    return `120Hz BFI OFF · ${comp.baseNits} nits base · 60Hz sample & hold · clarity ${comp.motionClarityPct}%`;
  }
  const cap = comp.capped ? ` · CAPPED at ${comp.peakNits}-nit peak` : '';
  return `120Hz BFI ON · 50% duty · ${comp.baseNits} → ${comp.outputNits} nits (requested ${comp.requestedNits})${cap} · clarity ${comp.motionClarityPct}% · peak ${comp.peakNits} nits`;
}

/* ── Scoped CSS ────────────────────────────────────────────────────────────── */

const CSS_TEXT = `
.rcrt {
  --rcrt-void: #05050a;
  --rcrt-panel: #0a0b14;
  --rcrt-panel-2: #10111e;
  --rcrt-ink: #f8f6fb;
  --rcrt-muted: #a39fb0;
  --rcrt-dim: #767286;
  --rcrt-crimson: #ff2e58;
  --rcrt-crimson-hot: #ff6b8b;
  --rcrt-cyan: #38bdf8;
  --rcrt-cyan-soft: #8bdcff;
  --rcrt-gold: #f5c451;
  --rcrt-green: #2dffb3;
  --rcrt-violet: #a78bfa;
  --rcrt-bezel: #160b24;
  --rcrt-bezel-dark: #07030f;
  --rcrt-bezel-accent: #ff2e58;
  --rcrt-bezel-accent-2: #38bdf8;
  --rcrt-bezel-glow: #ff2e58;
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px;
  border-radius: 22px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  background:
    radial-gradient(120% 90% at 12% 0%, rgba(255, 46, 88, 0.13), transparent 55%),
    radial-gradient(110% 90% at 92% 8%, rgba(56, 189, 248, 0.12), transparent 58%),
    linear-gradient(160deg, #0b0b15 0%, #07070d 55%, #05050a 100%);
  color: var(--rcrt-ink);
  font-family: "JetBrains Mono", ui-monospace, Menlo, Consolas, monospace;
  box-shadow: 0 28px 70px rgba(0, 0, 0, 0.5), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  overflow: hidden;
}
.rcrt::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.025) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.02) 1px, transparent 1px);
  background-size: 34px 34px;
  mask-image: radial-gradient(circle at 50% 0%, #000 0%, transparent 78%);
  opacity: 0.55;
}
.rcrt > * { position: relative; z-index: 1; }
.rcrt-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px 18px;
  flex-wrap: wrap;
}
.rcrt-titles { display: flex; flex-direction: column; gap: 5px; min-width: 0; }
.rcrt-eyebrow {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.18em;
  text-transform: uppercase;
  color: var(--rcrt-crimson-hot);
}
.rcrt-title {
  margin: 0;
  font-size: clamp(20px, 2.4vw, 28px);
  line-height: 1.08;
  letter-spacing: -0.02em;
  font-weight: 800;
  color: var(--rcrt-ink);
}
.rcrt-title em {
  font-style: normal;
  background: linear-gradient(100deg, var(--rcrt-crimson) 0%, var(--rcrt-gold) 48%, var(--rcrt-cyan) 100%);
  -webkit-background-clip: text;
  background-clip: text;
  color: transparent;
}
.rcrt-subtitle {
  margin: 0;
  max-width: 62ch;
  font-family: "Inter", system-ui, sans-serif;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--rcrt-muted);
}
.rcrt-readouts {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 7px;
  min-width: 0;
}
.rcrt-readout,
.rcrt-bfi-readout {
  display: inline-flex;
  align-items: center;
  gap: 9px;
  max-width: 100%;
  padding: 7px 11px;
  border-radius: 11px;
  border: 1px solid rgba(255, 255, 255, 0.1);
  background: rgba(6, 7, 14, 0.72);
  font-size: 10.5px;
  line-height: 1.35;
  letter-spacing: 0.02em;
  color: var(--rcrt-ink);
  text-align: right;
  overflow-wrap: anywhere;
}
.rcrt-readout::before,
.rcrt-bfi-readout::before {
  content: "";
  flex: 0 0 auto;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--rcrt-cyan);
  box-shadow: 0 0 12px var(--rcrt-cyan);
}
.rcrt-readout::before { background: var(--rcrt-crimson); box-shadow: 0 0 12px var(--rcrt-crimson); }
.rcrt[data-bfi="true"] .rcrt-bfi-readout {
  border-color: rgba(56, 189, 248, 0.55);
  background: linear-gradient(135deg, rgba(56, 189, 248, 0.16), rgba(255, 46, 88, 0.1));
  color: #fff;
}
.rcrt[data-bfi="true"] .rcrt-bfi-readout::before {
  background: var(--rcrt-gold);
  box-shadow: 0 0 14px var(--rcrt-gold);
}
.rcrt-stage {
  position: relative;
  border-radius: 20px;
  overflow: hidden;
  border: 1px solid color-mix(in srgb, var(--rcrt-bezel-accent) 40%, transparent);
  background: #000;
  box-shadow:
    0 0 0 1px rgba(255, 255, 255, 0.04),
    0 0 42px color-mix(in srgb, var(--rcrt-bezel-glow) 28%, transparent),
    inset 0 0 46px rgba(0, 0, 0, 0.7);
  transition: border-color 180ms ease, box-shadow 180ms ease;
}
.rcrt[data-bezel="BEZEL_FREE_ADDITIVE"] .rcrt-stage {
  border-color: rgba(255, 255, 255, 0.07);
  box-shadow: inset 0 0 30px #000;
  background: #000;
}
.rcrt-canvas {
  display: block;
  width: 100%;
  height: clamp(330px, 50vw, 560px);
  background: #000;
  touch-action: none;
  cursor: crosshair;
  user-select: none;
  -webkit-user-select: none;
  image-rendering: pixelated;
}
.rcrt-canvas:focus-visible {
  outline: 2px solid var(--rcrt-cyan-soft);
  outline-offset: -3px;
}
.rcrt-hud {
  position: absolute;
  inset: 10px 12px auto 12px;
  display: flex;
  justify-content: space-between;
  gap: 8px;
  pointer-events: none;
  flex-wrap: wrap;
}
.rcrt-hud-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 8px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.13);
  background: rgba(4, 5, 10, 0.7);
  color: var(--rcrt-cyan-soft);
  font-size: 9px;
  font-weight: 700;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  backdrop-filter: blur(4px);
}
.rcrt-hud-badge.is-bfi-on {
  color: #150b00;
  border-color: rgba(245, 196, 81, 0.9);
  background: linear-gradient(135deg, var(--rcrt-gold), #ffdf9a);
  box-shadow: 0 0 18px rgba(245, 196, 81, 0.45);
}
.rcrt-hud-badge.is-tate-on {
  color: #fff;
  border-color: rgba(255, 46, 88, 0.7);
  background: rgba(255, 46, 88, 0.35);
}
.rcrt-comparator {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto;
  align-items: center;
  gap: 8px 12px;
  padding: 9px 11px;
  border-radius: 13px;
  border: 1px solid rgba(255, 255, 255, 0.09);
  background: rgba(6, 7, 14, 0.74);
}
.rcrt-compare-lane {
  display: flex;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
  opacity: 0.66;
  transition: opacity 180ms ease;
}
.rcrt-compare-lane.is-active { opacity: 1; }
.rcrt-compare-label {
  font-size: 8.5px;
  font-weight: 700;
  letter-spacing: 0.13em;
  text-transform: uppercase;
  color: var(--rcrt-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.rcrt-compare-lane.is-active .rcrt-compare-label { color: var(--rcrt-cyan-soft); }
.rcrt-compare-track {
  position: relative;
  height: 14px;
  border-radius: 5px;
  overflow: hidden;
  border: 1px solid rgba(255, 255, 255, 0.08);
  background:
    repeating-linear-gradient(90deg, rgba(255, 255, 255, 0.06) 0 1px, transparent 1px 14px),
    #03040a;
}
.rcrt-compare-dot,
.rcrt-compare-ghost {
  position: absolute;
  top: 3px;
  left: 0;
  width: 7px;
  height: 7px;
  border-radius: 2px;
}
.rcrt-compare-dot {
  background: var(--rcrt-crimson);
  box-shadow: 0 0 10px var(--rcrt-crimson);
}
.rcrt-compare-ghost {
  background: rgba(255, 46, 88, 0.28);
  box-shadow: none;
}
.rcrt-compare-ghost.g2 { background: rgba(255, 46, 88, 0.16); }
.rcrt-compare-ghost.g3 { background: rgba(255, 46, 88, 0.08); }
.rcrt-compare-lane.is-hold .rcrt-compare-dot { animation: rcrt-hold-slide 2.4s linear infinite; }
.rcrt-compare-lane.is-hold .rcrt-compare-ghost.g1 { animation: rcrt-hold-slide 2.4s linear infinite; animation-delay: -0.13s; }
.rcrt-compare-lane.is-hold .rcrt-compare-ghost.g2 { animation: rcrt-hold-slide 2.4s linear infinite; animation-delay: -0.26s; }
.rcrt-compare-lane.is-hold .rcrt-compare-ghost.g3 { animation: rcrt-hold-slide 2.4s linear infinite; animation-delay: -0.39s; }
.rcrt-compare-lane.is-bfi .rcrt-compare-dot {
  background: var(--rcrt-cyan);
  box-shadow: 0 0 12px var(--rcrt-cyan);
  animation: rcrt-bfi-slide 2.4s steps(24, end) infinite;
}
.rcrt-compare-verdict {
  min-width: 84px;
  font-size: 9px;
  font-weight: 700;
  line-height: 1.35;
  letter-spacing: 0.08em;
  text-align: right;
  text-transform: uppercase;
  color: var(--rcrt-muted);
}
.rcrt-comparator[data-bfi="true"] .rcrt-compare-verdict { color: var(--rcrt-gold); }
.rcrt-controls {
  display: flex;
  flex-direction: column;
  gap: 11px;
}
.rcrt-groups {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.rcrt-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 9px 10px;
  border-radius: 13px;
  border: 1px solid rgba(255, 255, 255, 0.07);
  background: rgba(9, 10, 20, 0.62);
  min-width: 0;
}
.rcrt-group-label {
  font-size: 8.5px;
  font-weight: 700;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--rcrt-dim);
}
.rcrt-pills,
.rcrt-toggles,
.rcrt-sliders {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}
.rcrt-pill,
.rcrt-toggle {
  appearance: none;
  border: 1px solid rgba(255, 255, 255, 0.13);
  background: rgba(12, 13, 24, 0.85);
  color: var(--rcrt-muted);
  font: 700 10px/1.2 "JetBrains Mono", ui-monospace, Menlo, Consolas, monospace;
  letter-spacing: 0.03em;
  padding: 6px 8px;
  border-radius: 999px;
  cursor: pointer;
  white-space: nowrap;
  touch-action: manipulation;
  transition: color 140ms ease, border-color 140ms ease, background 140ms ease, box-shadow 140ms ease, transform 140ms ease;
}
.rcrt-pill:hover,
.rcrt-toggle:hover {
  color: var(--rcrt-ink);
  border-color: rgba(255, 255, 255, 0.3);
  transform: translateY(-1px);
}
.rcrt-pill.is-active {
  color: #fff;
  border-color: rgba(255, 46, 88, 0.8);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.36), rgba(56, 189, 248, 0.2));
  box-shadow: 0 0 16px rgba(255, 46, 88, 0.26), inset 0 0 10px rgba(255, 255, 255, 0.05);
}
.rcrt-toggle[aria-pressed="true"] {
  color: #fff;
  border-color: rgba(56, 189, 248, 0.8);
  background: linear-gradient(135deg, rgba(56, 189, 248, 0.32), rgba(255, 46, 88, 0.18));
  box-shadow: 0 0 16px rgba(56, 189, 248, 0.26);
}
.rcrt-toggle[data-action="bfi"][aria-pressed="true"] {
  color: #1a1000;
  border-color: rgba(245, 196, 81, 0.9);
  background: linear-gradient(135deg, var(--rcrt-gold), #ffe1a0);
  box-shadow: 0 0 18px rgba(245, 196, 81, 0.4);
}
.rcrt-toggle[data-action="tate"][aria-pressed="true"] {
  border-color: rgba(255, 46, 88, 0.8);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.38), rgba(167, 139, 250, 0.25));
}
.rcrt-pill:focus-visible,
.rcrt-toggle:focus-visible,
.rcrt-range:focus-visible {
  outline: 2px solid var(--rcrt-cyan-soft);
  outline-offset: 2px;
}
.rcrt-param {
  display: flex;
  align-items: center;
  gap: 7px;
  flex: 1 1 150px;
  min-width: 132px;
  padding: 5px 8px;
  border-radius: 10px;
  border: 1px solid rgba(255, 255, 255, 0.07);
  background: rgba(5, 6, 13, 0.66);
  font-size: 9px;
  letter-spacing: 0.05em;
  text-transform: uppercase;
  color: var(--rcrt-muted);
}
.rcrt-param output {
  margin-left: auto;
  color: var(--rcrt-cyan-soft);
  font-variant-numeric: tabular-nums;
}
.rcrt-range {
  flex: 1 1 70px;
  min-width: 60px;
  accent-color: var(--rcrt-crimson);
  height: 3px;
  cursor: pointer;
}
.rcrt-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px 14px;
  flex-wrap: wrap;
}
.rcrt-hint {
  margin: 0;
  font-size: 9.5px;
  line-height: 1.5;
  letter-spacing: 0.03em;
  color: var(--rcrt-dim);
}
.rcrt-hint kbd {
  display: inline-block;
  padding: 1px 5px;
  border-radius: 5px;
  border: 1px solid rgba(255, 255, 255, 0.14);
  background: rgba(255, 255, 255, 0.06);
  color: var(--rcrt-muted);
  font: inherit;
}
.rcrt-sr {
  position: absolute;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  overflow: hidden;
  clip: rect(0 0 0 0);
  clip-path: inset(50%);
  white-space: nowrap;
  border: 0;
}
@keyframes rcrt-hold-slide {
  0% { left: 0; }
  100% { left: calc(100% - 7px); }
}
@keyframes rcrt-bfi-slide {
  0% { left: 0; opacity: 1; }
  48% { left: calc(100% - 7px); opacity: 1; }
  50% { left: calc(100% - 7px); opacity: 0; }
  52% { left: calc(100% - 7px); opacity: 0; }
  100% { left: calc(100% - 7px); opacity: 0; }
}
@media (max-width: 760px) {
  .rcrt { padding: 13px; border-radius: 18px; gap: 11px; }
  .rcrt-groups { grid-template-columns: 1fr; }
  .rcrt-readouts { align-items: flex-start; }
  .rcrt-comparator { grid-template-columns: 1fr 1fr; }
  .rcrt-compare-verdict { grid-column: 1 / -1; text-align: left; }
  .rcrt-canvas { height: clamp(280px, 70vw, 430px); }
  .rcrt-pill, .rcrt-toggle { font-size: 9.5px; padding: 5px 8px; }
}
@media (prefers-reduced-motion: reduce) {
  .rcrt-pill,
  .rcrt-toggle,
  .rcrt-stage,
  .rcrt-compare-lane { transition: none; }
  .rcrt-pill:hover,
  .rcrt-toggle:hover { transform: none; }
  .rcrt-compare-lane .rcrt-compare-dot,
  .rcrt-compare-lane .rcrt-compare-ghost { animation: none; left: calc(50% - 3.5px); }
  .rcrt-compare-lane.is-hold .rcrt-compare-ghost { display: block; }
}
`;

export const RETRO_CRT_CSS = CSS_TEXT;
export const RETRO_CRT_STYLES = CSS_TEXT;

export function ensureRetroCrtStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(RETRO_CRT_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = RETRO_CRT_STYLE_ID;
    if (typeof style.setAttribute === 'function') {
      style.setAttribute('data-rcrt-styles', '');
    }
    style.textContent = CSS_TEXT;
    const target = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

export const ensureStyles = ensureRetroCrtStyles;
export const RETRO_CRT_STYLE_ID_ALIAS = RETRO_CRT_STYLE_ID;

/* ── Canvas primitive helpers ──────────────────────────────────────────────── */

function roundedRectPath(ctx, x, y, width, height, radius) {
  const w = Math.max(0, width);
  const h = Math.max(0, height);
  const r = Math.max(0, Math.min(radius, w / 2, h / 2));
  if (typeof ctx.beginPath !== 'function') return;
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.lineTo(x + w - r, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + r);
  ctx.lineTo(x + w, y + h - r);
  ctx.quadraticCurveTo(x + w, y + h, x + w - r, y + h);
  ctx.lineTo(x + r, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - r);
  ctx.lineTo(x, y + r);
  ctx.quadraticCurveTo(x, y, x + r, y);
  ctx.closePath();
}

function fillRoundRect(ctx, x, y, w, h, r, color) {
  ctx.fillStyle = color;
  roundedRectPath(ctx, x, y, w, h, r);
  if (typeof ctx.fill === 'function') ctx.fill();
  else ctx.fillRect(x, y, w, h);
}

function strokeRoundRect(ctx, x, y, w, h, r, color, lineWidth = 1) {
  ctx.strokeStyle = color;
  ctx.lineWidth = lineWidth;
  roundedRectPath(ctx, x, y, w, h, r);
  if (typeof ctx.stroke === 'function') ctx.stroke();
  else ctx.strokeRect(x, y, w, h);
}

/* ── Pixel-art starfighter / cyber-run scene ───────────────────────────────── */

const SHIP_SPRITE = [
  '.....#.....',
  '....###....',
  '...##o##...',
  '..##ooo##..',
  '.#oo###oo#.',
  '###o#o#o###',
  '#.#..#..#.#',
];

const ENEMY_SPRITE = [
  '#..#',
  '.##.',
  '####',
  '.##.',
  '#..#',
];

function fillPixelSprite(ctx, sprite, ox, oy, pixel, palette, alpha = 1) {
  const prevAlpha = ctx.globalAlpha;
  if (alpha !== 1) ctx.globalAlpha = alpha;
  for (let row = 0; row < sprite.length; row += 1) {
    const line = sprite[row];
    for (let col = 0; col < line.length; col += 1) {
      const ch = line[col];
      const color = palette[ch];
      if (!color) continue;
      ctx.fillStyle = color;
      ctx.fillRect(ox + col * pixel, oy + row * pixel, pixel, pixel);
    }
  }
  if (alpha !== 1) ctx.globalAlpha = prevAlpha;
}

/**
 * Draw the deterministic animated pixel-art scene into a native-resolution
 * canvas context. `ghosts` draws extra sample-and-hold trailing copies (used
 * when 120Hz BFI is OFF to visualise LCD/OLED hold smear).
 */
function drawPixelScene(ctx, sw, sh, time, state, options = {}) {
  if (sw <= 0 || sh <= 0) return;
  const ghosts = options.ghosts !== false;
  const pixel = Math.max(1, Math.round(Math.min(sw, sh) / 112));
  const gw = Math.ceil(sw / pixel);
  const gh = Math.ceil(sh / pixel);
  const put = (gx, gy, w, h, color) => {
    ctx.fillStyle = color;
    ctx.fillRect(Math.floor(gx) * pixel, Math.floor(gy) * pixel, Math.max(1, Math.ceil(w)) * pixel, Math.max(1, Math.ceil(h)) * pixel);
  };

  // Deep-space sky bands.
  ctx.fillStyle = '#000000';
  ctx.fillRect(0, 0, sw, sh);
  const skyColors = ['#05040f', '#070618', '#0b0822', '#110a2c', '#180c34'];
  const horizon = Math.floor(gh * 0.6);
  for (let y = 0; y < horizon; y += 2) {
    const idx = Math.min(skyColors.length - 1, Math.floor((y / horizon) * skyColors.length));
    put(0, y, gw, 2, skyColors[idx]);
  }

  // Twinkling parallax stars.
  for (let i = 0; i < 44; i += 1) {
    const speed = 3 + hash01(17, i) * 14;
    const rawX = hash01(29, i) * gw - time * speed;
    const sx = ((rawX % gw) + gw) % gw;
    const sy = Math.floor(hash01(41, i) * horizon * 0.92);
    const twinkle = 0.55 + 0.45 * Math.sin(time * 5 + i * 1.7);
    const color = twinkle > 0.86 ? '#ffffff' : i % 5 === 0 ? '#ff6b8b' : '#38bdf8';
    put(sx, sy, 1, 1, color);
  }

  // Retro synth sun with horizontal cut stripes.
  const sunR = Math.max(5, Math.round(gh * 0.17));
  const sunX = Math.round(gw * 0.68);
  const sunY = Math.round(gh * 0.43);
  for (let dy = -sunR; dy <= sunR; dy += 1) {
    if (dy > sunR * 0.08 && Math.floor((dy + sunR) / 2) % 2 === 0) continue;
    const half = Math.floor(Math.sqrt(Math.max(0, sunR * sunR - dy * dy)));
    const color = dy < -sunR * 0.2 ? '#ff2e58' : dy < sunR * 0.12 ? '#ff5c4d' : '#f5c451';
    put(sunX - half, sunY + dy, half * 2 + 1, 1, color);
  }

  // Scrolling cyber skyline on the horizon.
  const skylineSpan = gw + 28;
  for (let i = 0; i < 12; i += 1) {
    const w = 3 + Math.floor(hash01(53, i) * 4);
    const h = 4 + Math.floor(hash01(61, i) * 11);
    const bx = ((i * 12 - time * 4) % skylineSpan + skylineSpan) % skylineSpan - 14;
    const by = horizon - h;
    put(bx, by, w, h, i % 3 === 0 ? '#120e2a' : '#0a0b1e');
    // Lit windows.
    for (let wy = 1; wy < h - 1; wy += 2) {
      for (let wx = 0; wx < w; wx += 2) {
        const lit = hash01(71 + i * 13, wy * 7 + wx) > 0.48;
        if (!lit) continue;
        const flicker = hash01(83, i * 31 + wy * 11 + wx) > 0.3 || Math.sin(time * 3 + i + wy) > -0.4;
        if (flicker) put(bx + wx, by + wy, 1, 1, (i + wy) % 2 === 0 ? '#38bdf8' : '#ff2e58');
      }
    }
  }

  // Cyber road below the horizon.
  const roadTop = horizon;
  put(0, roadTop, gw, gh - roadTop, '#070712');
  put(0, roadTop, gw, 1, '#ff2e58');
  put(0, roadTop + 1, gw, 1, '#3d1230');
  const centreX = Math.floor(gw * 0.5);
  // Vanishing-point perspective rails.
  const railSpread = Math.max(12, Math.round(gh * 0.25));
  const fromX = centreX;
  // Draw two converging neon rails from the vanishing point to the bottom.
  const y0 = roadTop + 2;
  const y1 = gh - 1;
  for (let y = y0; y <= y1; y += 2) {
    const f = (y - y0) / Math.max(1, y1 - y0);
    const lx = Math.round(fromX - f * railSpread);
    const rx = Math.round(fromX + f * railSpread);
    if (lx >= 0 && lx < gw) put(lx, y, 1, 2, '#38bdf8');
    if (rx >= 0 && rx < gw) put(rx, y, 1, 2, '#ff2e58');
  }
  // Scrolling horizontal road bands (perspective spacing).
  for (let k = 0; k < 8; k += 1) {
    const frac = ((k / 8 + (time * 0.45) % (1 / 8) * 8 / 8) % 1);
    const y = roadTop + 3 + Math.floor(frac * frac * (gh - roadTop - 4));
    if (y < gh) put(2, y, gw - 4, 1, k % 2 === 0 ? '#14223f' : '#0e1730');
  }
  for (let k = 0; k < 6; k += 1) {
    const frac = ((k / 6 + (time * 0.7) % 1) % 1);
    const y = roadTop + 3 + Math.floor(frac * frac * (gh - roadTop - 4));
    const spread = Math.round(frac * railSpread);
    if (y < gh) {
      put(centreX - spread, y, 2, 1, '#f5c451');
      put(centreX + spread, y, 2, 1, '#f5c451');
    }
  }

  // Player ship position follows interactive pointer X.
  const pointerX = clamp(finiteNumber(state.pointerX, 0.5), 0, 1);
  const shipX = Math.round(gw * (0.22 + pointerX * 0.56)) - 5;
  const bob = Math.round(Math.sin(time * 3.2) * 0.8);
  const shipY = Math.round(gh * 0.73) + bob;
  const shipPixel = pixel;

  if (ghosts) {
    // 60Hz sample-and-hold trailing ghosts (only when BFI is off).
    for (const [delay, alpha] of [[0.045, 0.34], [0.09, 0.2], [0.135, 0.11]]) {
      const tGhost = Math.max(0, time - delay);
      const gx = Math.round(gw * (0.22 + pointerX * 0.56)) - 5;
      const gy = Math.round(gh * 0.73) + Math.round(Math.sin(tGhost * 3.2) * 0.8);
      fillPixelSprite(ctx, SHIP_SPRITE, gx * pixel, gy * pixel, shipPixel, { '#': '#8fb8ff', o: '#ff2e58' }, alpha);
    }
  }

  // Enemy drones + ghost trails.
  const enemyCount = 3;
  for (let i = 0; i < enemyCount; i += 1) {
    const lanes = [0.2, 0.34, 0.27];
    const span = gw + 16;
    const raw = i * 37 + 12 - time * (8 + i * 3.2);
    const ex = ((raw % span) + span) % span - 8;
    const ey = Math.round(gh * lanes[i] + Math.sin(time * 2.1 + i * 2.3) * 2.2);
    if (ghosts) {
      for (const [delay, alpha] of [[0.055, 0.28], [0.11, 0.14]]) {
        const gex = (((i * 37 + 12 - (time - delay) * (8 + i * 3.2)) % span) + span) % span - 8;
        fillPixelSprite(ctx, ENEMY_SPRITE, Math.round(gex) * pixel, ey * pixel, shipPixel, { '#': '#ff6b8b' }, alpha);
      }
    }
    fillPixelSprite(ctx, ENEMY_SPRITE, Math.round(ex) * pixel, ey * pixel, shipPixel, { '#': '#ff2e58' });
  }

  // Stratosphere scan pulse ring around the ship.
  const pulse = 0.5 + 0.5 * Math.sin(time * 4.2);
  if (pulse > 0.4) {
    ctx.globalAlpha = 0.18 + (pulse - 0.4) * 0.35;
    ctx.fillStyle = '#38bdf8';
    const ringW = Math.round(14 + pulse * 5);
    ctx.fillRect((shipX - 1) * pixel, (shipY + 3) * pixel, 1 * pixel, 1 * pixel);
    ctx.fillRect((shipX + 11) * pixel, (shipY + 3) * pixel, 1 * pixel, 1 * pixel);
    ctx.fillRect((shipX + 5) * pixel, (shipY - 2) * pixel, 1 * pixel, 1 * pixel);
    ctx.fillRect((shipX + 5) * pixel, (shipY + 8) * pixel, 1 * pixel, 1 * pixel);
    ctx.globalAlpha = 1;
    ctx.fillStyle = '#38bdf8';
    ctx.fillRect(Math.round((shipX - ringW / 2 + 5) * pixel), Math.round((shipY - 2) * pixel), ringW * pixel, 1);
  }

  // Pixel-art starfighter.
  fillPixelSprite(ctx, SHIP_SPRITE, shipX * pixel, shipY * pixel, shipPixel, {
    '#': '#e6f1ff',
    o: '#ff2e58',
  });

  // Engine flame.
  const flame = Math.floor((time * 18) % 3);
  put(shipX + 4, shipY + 7, 2, 1 + flame, '#38bdf8');
  put(shipX + 5, shipY + 7, 1, 2 + flame, '#f5c451');
  put(shipX + 3, shipY + 7, 1, 1, '#ff2e58');
  put(shipX + 7, shipY + 7, 1, 1, '#ff2e58');

  // Laser burst (auto-fire + pointer-triggered fireFlash).
  const autoFirePhase = (time % 1.35) / 1.35;
  const firing = state.fireFlash > 0 || autoFirePhase < 0.14;
  if (firing) {
    const fireLen = Math.max(6, Math.round(gh * 0.28));
    const fireX = shipX + 5;
    put(fireX, shipY - fireLen, 1, fireLen, '#38bdf8');
    put(fireX, shipY - Math.round(fireLen * 0.45), 1, Math.round(fireLen * 0.45), '#ffffff');
    if (state.fireFlash > 0) {
      put(fireX - 1, shipY - fireLen, 3, 2, '#f5c451');
    }
  }

  // Aiming reticle at the pointer (interactive feedback).
  if (state.pointerActive) {
    const rx = Math.round(pointerX * (gw - 1));
    const ry = Math.round(clamp(finiteNumber(state.pointerY, 0.3), 0, 1) * (gh - 1));
    put(rx - 2, ry, 5, 1, '#f5c451');
    put(rx, ry - 2, 1, 5, '#f5c451');
  }
}

/* ── Mount: DOM harness ────────────────────────────────────────────────────── */

const mountById = new WeakMap();

const PARAM_SPECS = Object.freeze({
  scanlineIntensity: Object.freeze({ min: 0, max: 1, step: 0.01, defaultValue: 0.62, label: 'Scanlines' }),
  curvature: Object.freeze({ min: 0, max: 0.6, step: 0.01, defaultValue: 0.22, label: 'Barrel' }),
  maskStrength: Object.freeze({ min: 0, max: 1, step: 0.01, defaultValue: 0.62, label: 'Phosphor' }),
  halation: Object.freeze({ min: 0, max: 1, step: 0.01, defaultValue: 0.42, label: 'Halation' }),
});

export { PARAM_SPECS };

const SYSTEM_ORDER = RETRO_SYSTEM_IDS;
const MASK_ORDER = PHOSPHOR_MASK_IDS;
const BEZEL_ORDER = CABINET_BEZEL_IDS;

function effectiveNativeSize(system, tate) {
  if (!system) return { width: 256, height: 224 };
  return tate
    ? { width: system.height, height: system.width }
    : { width: system.width, height: system.height };
}

/**
 * Mount the Interactive Retro Spatial Arcade CRT Shader & 120Hz BFI Lab.
 * Returns a controller `{ setSystem, setMask, setBezel, setParams, getState,
 * render, destroy, ... }` or `null` when the container is invalid.
 */
export function mountRetroCrtDemo(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    target = document.querySelector(containerEl);
  }
  if (!target || typeof target !== 'object' || typeof target.appendChild !== 'function') return null;

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountById.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try { previous.destroy(); } catch { /* ignore stale instance teardown */ }
  }

  const win = opts.window || doc.defaultView || (typeof window !== 'undefined' ? window : null);

  ensureRetroCrtStyles(doc, target);

  /* ── rAF / clock / reduced motion ────────────────────────────────────── */

  const raf = typeof opts.requestAnimationFrame === 'function'
    ? (cb) => opts.requestAnimationFrame(cb)
    : win && typeof win.requestAnimationFrame === 'function'
      ? (cb) => win.requestAnimationFrame(cb)
      : typeof globalThis !== 'undefined' && typeof globalThis.requestAnimationFrame === 'function'
        ? (cb) => globalThis.requestAnimationFrame(cb)
        : null;
  const caf = typeof opts.cancelAnimationFrame === 'function'
    ? (id) => opts.cancelAnimationFrame(id)
    : win && typeof win.cancelAnimationFrame === 'function'
      ? (id) => win.cancelAnimationFrame(id)
      : typeof globalThis !== 'undefined' && typeof globalThis.cancelAnimationFrame === 'function'
        ? (id) => globalThis.cancelAnimationFrame(id)
        : null;

  function prefersReducedMotion() {
    try {
      const mq = win && typeof win.matchMedia === 'function'
        ? win.matchMedia('(prefers-reduced-motion: reduce)')
        : null;
      return Boolean(mq && mq.matches);
    } catch {
      return false;
    }
  }

  /* ── Initial state ───────────────────────────────────────────────────── */

  const initialSystem = resolveRetroSystem(opts.systemId || opts.system || 'SNES') || RETRO_SYSTEMS.SNES;
  const initialMask = resolvePhosphorMask(opts.maskId || opts.mask || 'TRINITRON_GRILLE') || PHOSPHOR_MASKS.TRINITRON_GRILLE;
  const initialBezel = resolveCabinetBezel(opts.bezelId || opts.bezel || 'NEON_TOKYO') || CABINET_BEZELS.NEON_TOKYO;
  const baseNits = clamp(finiteNumber(opts.baseNits, AURA_BASE_NITS), 0, AURA_PEAK_NITS);
  const peakNits = clamp(Math.max(1, finiteNumber(opts.peakNits, AURA_PEAK_NITS)), 1, 4000);
  const targetW = Math.max(1, Math.round(finiteNumber(opts.targetWidth, AURA_TARGET_WIDTH)));
  const targetH = Math.max(1, Math.round(finiteNumber(opts.targetHeight, AURA_TARGET_HEIGHT)));

  function initialParam(key, fallback) {
    const v = opts[key];
    const spec = PARAM_SPECS[key];
    return clamp(finiteNumber(v, fallback ?? spec.defaultValue), spec.min, spec.max);
  }

  const state = {
    systemId: initialSystem.id,
    maskId: initialMask.id,
    bezelId: initialBezel.id,
    tate: typeof opts.tate === 'boolean' ? opts.tate : false,
    bfi: Boolean(opts.bfi),
    paused: false,
    scanlineIntensity: initialParam('scanlineIntensity', opts.scanlines),
    curvature: initialParam('curvature', opts.barrel),
    maskStrength: initialParam('maskStrength', opts.phosphor),
    halation: initialParam('halation', opts.glow),
    time: Number.isFinite(Number(opts.time)) ? Number(opts.time) : 0,
    frame: 0,
    shots: 0,
    pointerX: 0.5,
    pointerY: 0.34,
    pointerActive: false,
    fireFlash: 0,
    announcement: '',
  };

  let cssWidth = 0;
  let cssHeight = 0;
  let dpr = 1;
  let running = false;
  let destroyed = false;
  let rafId = null;
  let lastFrameTs = null;
  let lastRenderTs = state.time;
  let resizeObserver = null;
  let sceneCanvas = null;
  let sceneCtx = null;

  /* ── DOM construction (no innerHTML; works with minimal shims) ───────── */

  const makeEl = (tag, className, attrs) => {
    const el = doc.createElement(tag);
    if (className) el.className = className;
    if (attrs) {
      for (const [key, value] of Object.entries(attrs)) {
        if (value === undefined || value === null || value === false) continue;
        if (typeof el.setAttribute === 'function') el.setAttribute(key, value === true ? '' : String(value));
      }
    }
    return el;
  };

  const rootEl = makeEl('section', 'rcrt', {
    'data-rcrt-root': '',
    'data-system': state.systemId,
    'data-mask': state.maskId,
    'data-bezel': state.bezelId,
    'data-bfi': String(state.bfi),
    'data-tate': String(state.tate),
    'aria-label': 'Blood Aura interactive retro spatial arcade CRT shader and 120Hz BFI lab',
  });

  const headEl = makeEl('header', 'rcrt-head');
  const titlesEl = makeEl('div', 'rcrt-titles');
  const eyebrowEl = makeEl('span', 'rcrt-eyebrow');
  eyebrowEl.textContent = 'SPATIAL ARCADE OPTICS · 120Hz BFI LAB';
  const titleEl = makeEl('h3', 'rcrt-title');
  const titleEm = makeEl('em');
  titleEm.textContent = 'Retro CRT Shader Lab';
  titleEl.appendChild(titleEm);
  const subtitleEl = makeEl('p', 'rcrt-subtitle');
  subtitleEl.textContent = 'Integer-scaled pixel starfighter inside a curved CRT shader — scanlines, RGB phosphor masks, cabinet bezels, TATE mode and 120Hz OLED Black Frame Insertion on Aura.';
  titlesEl.appendChild(eyebrowEl);
  titlesEl.appendChild(titleEl);
  titlesEl.appendChild(subtitleEl);

  const readoutsEl = makeEl('div', 'rcrt-readouts');
  const readoutEl = makeEl('div', 'rcrt-readout', { 'data-rcrt-readout': '', role: 'status', 'aria-live': 'off' });
  const bfiReadoutEl = makeEl('div', 'rcrt-bfi-readout', { 'data-rcrt-bfi-readout': '', role: 'status', 'aria-live': 'off' });
  readoutsEl.appendChild(readoutEl);
  readoutsEl.appendChild(bfiReadoutEl);
  headEl.appendChild(titlesEl);
  headEl.appendChild(readoutsEl);

  const stageEl = makeEl('div', 'rcrt-stage', { 'data-rcrt-stage': '' });
  const canvas = makeEl('canvas', 'rcrt-canvas', {
    tabindex: '0',
    role: 'img',
    'data-rcrt-canvas': '',
    'aria-label': 'Interactive retro CRT shader preview. Arrow keys cycle systems, B toggles 120Hz BFI, T toggles TATE, P pauses, and clicking or dragging fires the starfighter.',
  });
  const ctx = typeof canvas.getContext === 'function' ? canvas.getContext('2d') : null;
  stageEl.appendChild(canvas);

  const hudEl = makeEl('div', 'rcrt-hud');
  const systemBadge = makeEl('span', 'rcrt-hud-badge', { 'data-rcrt-badge': 'system' });
  const tateBadge = makeEl('span', 'rcrt-hud-badge', { 'data-rcrt-badge': 'tate' });
  const bfiBadge = makeEl('span', 'rcrt-hud-badge', { 'data-rcrt-badge': 'bfi' });
  hudEl.appendChild(systemBadge);
  hudEl.appendChild(tateBadge);
  hudEl.appendChild(bfiBadge);
  stageEl.appendChild(hudEl);

  // Motion-clarity comparator: 60Hz sample-and-hold ghosts vs 120Hz BFI crisp.
  const comparatorEl = makeEl('div', 'rcrt-comparator', { 'data-rcrt-comparator': '', 'data-bfi': String(state.bfi) });
  const holdLane = makeEl('div', 'rcrt-compare-lane is-hold', { 'data-rcrt-lane': 'hold' });
  const holdLabel = makeEl('span', 'rcrt-compare-label');
  holdLabel.textContent = '60Hz Sample & Hold · ghost trail';
  const holdTrack = makeEl('div', 'rcrt-compare-track');
  holdTrack.appendChild(makeEl('i', 'rcrt-compare-ghost g3'));
  holdTrack.appendChild(makeEl('i', 'rcrt-compare-ghost g2'));
  holdTrack.appendChild(makeEl('i', 'rcrt-compare-ghost g1'));
  holdTrack.appendChild(makeEl('i', 'rcrt-compare-dot'));
  holdLane.appendChild(holdLabel);
  holdLane.appendChild(holdTrack);

  const bfiLane = makeEl('div', 'rcrt-compare-lane is-bfi', { 'data-rcrt-lane': 'bfi' });
  const bfiLabel = makeEl('span', 'rcrt-compare-label');
  bfiLabel.textContent = '120Hz BFI · crisp 1/120s impulse';
  const bfiTrack = makeEl('div', 'rcrt-compare-track');
  bfiTrack.appendChild(makeEl('i', 'rcrt-compare-dot'));
  bfiLane.appendChild(bfiLabel);
  bfiLane.appendChild(bfiTrack);

  const verdictEl = makeEl('div', 'rcrt-compare-verdict', { 'data-rcrt-verdict': '' });
  verdictEl.textContent = '60Hz HOLD';
  comparatorEl.appendChild(holdLane);
  comparatorEl.appendChild(bfiLane);
  comparatorEl.appendChild(verdictEl);

  const controlsEl = makeEl('div', 'rcrt-controls');
  const groupsEl = makeEl('div', 'rcrt-groups');

  const systemGroup = makeEl('div', 'rcrt-group', { role: 'group', 'aria-label': 'Retro system' });
  const systemLabel = makeEl('span', 'rcrt-group-label');
  systemLabel.textContent = 'Source System';
  const systemPills = makeEl('div', 'rcrt-pills');
  const systemButtons = new Map();
  for (const id of SYSTEM_ORDER) {
    const sys = RETRO_SYSTEMS[id];
    const btn = makeEl('button', 'rcrt-pill', {
      type: 'button',
      'data-system': id,
      'aria-pressed': 'false',
      title: sys.description,
    });
    btn.textContent = `${sys.label} ${sys.width}×${sys.height}`;
    systemPills.appendChild(btn);
    systemButtons.set(id, btn);
  }
  systemGroup.appendChild(systemLabel);
  systemGroup.appendChild(systemPills);

  const maskGroup = makeEl('div', 'rcrt-group', { role: 'group', 'aria-label': 'Phosphor mask' });
  const maskLabel = makeEl('span', 'rcrt-group-label');
  maskLabel.textContent = 'Phosphor Mask';
  const maskPills = makeEl('div', 'rcrt-pills');
  const maskButtons = new Map();
  for (const id of MASK_ORDER) {
    const mask = PHOSPHOR_MASKS[id];
    const btn = makeEl('button', 'rcrt-pill', {
      type: 'button',
      'data-mask': id,
      'aria-pressed': 'false',
      title: mask.description,
    });
    btn.textContent = mask.label;
    maskPills.appendChild(btn);
    maskButtons.set(id, btn);
  }
  maskGroup.appendChild(maskLabel);
  maskGroup.appendChild(maskPills);

  const bezelGroup = makeEl('div', 'rcrt-group', { role: 'group', 'aria-label': 'Cabinet bezel' });
  const bezelLabel = makeEl('span', 'rcrt-group-label');
  bezelLabel.textContent = 'Cabinet Bezel';
  const bezelPills = makeEl('div', 'rcrt-pills');
  const bezelButtons = new Map();
  for (const id of BEZEL_ORDER) {
    const bezel = CABINET_BEZELS[id];
    const btn = makeEl('button', 'rcrt-pill', {
      type: 'button',
      'data-bezel': id,
      'aria-pressed': 'false',
      title: bezel.description,
    });
    btn.textContent = bezel.label;
    bezelPills.appendChild(btn);
    bezelButtons.set(id, btn);
  }
  bezelGroup.appendChild(bezelLabel);
  bezelGroup.appendChild(bezelPills);

  groupsEl.appendChild(systemGroup);
  groupsEl.appendChild(maskGroup);
  groupsEl.appendChild(bezelGroup);

  const togglesEl = makeEl('div', 'rcrt-toggles', { role: 'group', 'aria-label': 'CRT modes and transport' });
  const bfiToggle = makeEl('button', 'rcrt-toggle', {
    type: 'button',
    'data-action': 'bfi',
    'aria-pressed': String(state.bfi),
    title: 'Toggle 120Hz OLED Black Frame Insertion with 1050-nit-capped brightness compensation (B)',
  });
  bfiToggle.textContent = '120Hz BFI';
  const tateToggle = makeEl('button', 'rcrt-toggle', {
    type: 'button',
    'data-action': 'tate',
    'aria-pressed': String(state.tate),
    title: 'Toggle vertical TATE monitor orientation (T)',
  });
  tateToggle.textContent = 'TATE';
  const transportBtn = makeEl('button', 'rcrt-toggle', {
    type: 'button',
    'data-action': 'transport',
    'aria-pressed': 'false',
    title: 'Play or pause the animated scene (P)',
  });
  transportBtn.textContent = 'Pause';
  togglesEl.appendChild(bfiToggle);
  togglesEl.appendChild(tateToggle);
  togglesEl.appendChild(transportBtn);

  const slidersEl = makeEl('div', 'rcrt-sliders', { role: 'group', 'aria-label': 'CRT shader parameters' });
  const paramInputs = new Map();
  const paramOutputs = new Map();
  for (const key of Object.keys(PARAM_SPECS)) {
    const spec = PARAM_SPECS[key];
    const label = makeEl('label', 'rcrt-param');
    const text = makeEl('span');
    text.textContent = spec.label;
    const input = makeEl('input', 'rcrt-range', {
      type: 'range',
      min: spec.min,
      max: spec.max,
      step: spec.step,
      value: state[key],
      'data-param': key,
      'aria-label': `${spec.label} intensity`,
    });
    input.value = String(state[key]);
    const out = makeEl('output');
    label.appendChild(text);
    label.appendChild(input);
    label.appendChild(out);
    slidersEl.appendChild(label);
    paramInputs.set(key, input);
    paramOutputs.set(key, out);
  }

  controlsEl.appendChild(groupsEl);
  controlsEl.appendChild(togglesEl);
  controlsEl.appendChild(slidersEl);

  const footerEl = makeEl('div', 'rcrt-footer');
  const hintEl = makeEl('p', 'rcrt-hint');
  hintEl.textContent = 'Move pointer to steer + fire · Arrow keys cycle systems · M cycles mask · B 120Hz BFI · T TATE · P pause';
  footerEl.appendChild(hintEl);
  const liveEl = makeEl('div', 'rcrt-sr', { 'data-rcrt-live': '', 'aria-live': 'polite', 'aria-atomic': 'true' });

  rootEl.appendChild(headEl);
  rootEl.appendChild(stageEl);
  rootEl.appendChild(comparatorEl);
  rootEl.appendChild(controlsEl);
  rootEl.appendChild(footerEl);
  rootEl.appendChild(liveEl);
  target.appendChild(rootEl);

  const elements = {
    rootEl,
    headEl,
    readoutEl,
    bfiReadoutEl,
    stageEl,
    canvas,
    ctx,
    hudEl,
    systemBadge,
    tateBadge,
    bfiBadge,
    comparatorEl,
    holdLane,
    bfiLane,
    verdictEl,
    systemPills,
    maskPills,
    bezelPills,
    systemButtons,
    maskButtons,
    bezelButtons,
    bfiToggle,
    tateToggle,
    transportBtn,
    slidersEl,
    paramInputs,
    paramOutputs,
    hintEl,
    liveEl,
  };

  /* ── Disposers & helpers ─────────────────────────────────────────────── */

  const disposers = [];
  function listen(el, type, handler, listenerOpts) {
    if (!el || typeof el.addEventListener !== 'function') return;
    try {
      el.addEventListener(type, handler, listenerOpts);
      disposers.push(() => {
        try { el.removeEventListener?.(type, handler, listenerOpts); } catch { /* ignore */ }
      });
    } catch { /* ignore */ }
  }

  function announce(message) {
    state.announcement = String(message || '');
    if (liveEl) liveEl.textContent = state.announcement;
  }

  function currentSystem() { return RETRO_SYSTEMS[state.systemId] || RETRO_SYSTEMS.SNES; }
  function currentMask() { return PHOSPHOR_MASKS[state.maskId] || PHOSPHOR_MASKS.TRINITRON_GRILLE; }
  function currentBezel() { return CABINET_BEZELS[state.bezelId] || CABINET_BEZELS.NEON_TOKYO; }

  function computeLayout() {
    const sys = currentSystem();
    const eff = effectiveNativeSize(sys, state.tate);
    return computeIntegerScale(eff.width, eff.height, targetW, targetH);
  }

  function snapshotState() {
    const sys = currentSystem();
    const mask = currentMask();
    const bezel = currentBezel();
    const eff = effectiveNativeSize(sys, state.tate);
    const layout = computeIntegerScale(eff.width, eff.height, targetW, targetH);
    const bfiComp = computeBfiBrightnessCompensation(state.bfi, baseNits, peakNits);
    const readout = formatIntegerScaleReadout(layout, sys);
    const bfiReadout = formatBfiReadout(bfiComp);
    return {
      systemId: sys.id,
      system: sys,
      systemLabel: sys.label,
      maskId: mask.id,
      mask,
      maskLabel: mask.label,
      bezelId: bezel.id,
      bezel,
      bezelLabel: bezel.label,
      tate: state.tate,
      bfi: state.bfi,
      paused: state.paused,
      running,
      destroyed,
      time: roundTo(state.time, 4),
      frame: state.frame,
      shots: state.shots,
      pointerX: roundTo(state.pointerX, 4),
      pointerY: roundTo(state.pointerY, 4),
      pointerActive: state.pointerActive,
      scanlineIntensity: roundTo(state.scanlineIntensity, 4),
      curvature: roundTo(state.curvature, 4),
      maskStrength: roundTo(state.maskStrength, 4),
      halation: roundTo(state.halation, 4),
      params: {
        scanlineIntensity: roundTo(state.scanlineIntensity, 4),
        curvature: roundTo(state.curvature, 4),
        maskStrength: roundTo(state.maskStrength, 4),
        halation: roundTo(state.halation, 4),
      },
      effectiveWidth: eff.width,
      effectiveHeight: eff.height,
      effectiveNative: { width: eff.width, height: eff.height },
      nativeWidth: eff.width,
      nativeHeight: eff.height,
      targetWidth: layout.targetW,
      targetHeight: layout.targetH,
      layout,
      integerScale: layout,
      scale: layout.scale,
      scaledW: layout.scaledW,
      scaledH: layout.scaledH,
      marginX: layout.marginX,
      marginY: layout.marginY,
      aspectAccuracy: layout.aspectAccuracy,
      bfiCompensation: bfiComp,
      baseNits: roundTo(baseNits, 2),
      peakNits: roundTo(peakNits, 2),
      readout,
      bfiReadout,
      width: cssWidth,
      height: cssHeight,
      dpr,
      announcement: state.announcement,
    };
  }

  /* ── Resize / scene canvas ───────────────────────────────────────────── */

  function measureBox() {
    let w = 0;
    let h = 0;
    if (Number.isFinite(Number(opts.width)) && Number(opts.width) > 0) w = Number(opts.width);
    if (Number.isFinite(Number(opts.height)) && Number(opts.height) > 0) h = Number(opts.height);
    if ((!w || !h) && typeof canvas.getBoundingClientRect === 'function') {
      const rect = canvas.getBoundingClientRect();
      if (rect) {
        if (!w && rect.width > 0) w = rect.width;
        if (!h && rect.height > 0) h = rect.height;
      }
    }
    if ((!w || !h) && typeof target.getBoundingClientRect === 'function') {
      const rect = target.getBoundingClientRect();
      if (rect) {
        if (!w && rect.width > 0) w = rect.width;
        if (!h && rect.height > 0) h = rect.height;
      }
    }
    if (!w || !Number.isFinite(w)) w = 960;
    if (!h || !Number.isFinite(h)) h = 540;
    return { width: Math.max(160, Math.round(w)), height: Math.max(120, Math.round(h)) };
  }

  function resize() {
    const box = measureBox();
    const nextDpr = clamp(
      finiteNumber(opts.devicePixelRatio, win && Number.isFinite(Number(win.devicePixelRatio)) ? Number(win.devicePixelRatio) : 1),
      1,
      3,
    );
    const nextW = box.width;
    const nextH = box.height;
    const backingW = Math.max(1, Math.round(nextW * nextDpr));
    const backingH = Math.max(1, Math.round(nextH * nextDpr));
    const changed = nextW !== cssWidth || nextH !== cssHeight || nextDpr !== dpr || canvas.width !== backingW || canvas.height !== backingH;
    cssWidth = nextW;
    cssHeight = nextH;
    dpr = nextDpr;
    if (canvas.width !== backingW) canvas.width = backingW;
    if (canvas.height !== backingH) canvas.height = backingH;
    return changed;
  }

  function ensureSceneCanvas() {
    const sys = currentSystem();
    if (!sceneCanvas) {
      if (typeof doc.createElement !== 'function') return null;
      try {
        const c = doc.createElement('canvas');
        if (!c || typeof c.getContext !== 'function') return null;
        sceneCanvas = c;
      } catch {
        return null;
      }
    }
    if (sceneCanvas.width !== sys.width) sceneCanvas.width = sys.width;
    if (sceneCanvas.height !== sys.height) sceneCanvas.height = sys.height;
    if (!sceneCtx) {
      try { sceneCtx = sceneCanvas.getContext('2d'); } catch { sceneCtx = null; }
    }
    if (sceneCtx && typeof sceneCtx.setTransform === 'function') {
      try { sceneCtx.setTransform(1, 0, 0, 1, 0, 0); } catch { /* ignore */ }
    }
    return sceneCtx;
  }

  /* ── CRT render passes ───────────────────────────────────────────────── */

  function screenRectFor(W, H, bezel) {
    const inset = bezel.additive
      ? 2
      : clamp(Math.round(Math.min(W, H) * finiteNumber(bezel.insetRatio, 0.045)), 10, 34);
    return {
      x: inset,
      y: inset,
      w: Math.max(1, W - inset * 2),
      h: Math.max(1, H - inset * 2),
      inset,
    };
  }

  function destRectFor(screen, effW, effH) {
    const fit = Math.min(screen.w / effW, screen.h / effH);
    const drawScale = fit >= 2 ? Math.floor(fit) : fit;
    const dw = Math.max(1, Math.round(effW * drawScale));
    const dh = Math.max(1, Math.round(effH * drawScale));
    return {
      x: screen.x + Math.floor((screen.w - dw) / 2),
      y: screen.y + Math.floor((screen.h - dh) / 2),
      w: dw,
      h: dh,
      drawScale,
    };
  }

  function drawBezelFrame(g, W, H, bezel, screen) {
    g.fillStyle = '#000000';
    g.fillRect(0, 0, W, H);
    if (bezel.additive) {
      // Additive bezel-free mode: pure #000000 floor plus tiny corner ticks.
      g.fillStyle = bezel.accent;
      g.fillRect(4, 4, 14, 2);
      g.fillRect(4, 4, 2, 14);
      g.fillStyle = bezel.accent2;
      g.fillRect(W - 18, 4, 14, 2);
      g.fillRect(W - 6, 4, 2, 14);
      g.fillStyle = bezel.accent;
      g.fillRect(4, H - 6, 14, 2);
      g.fillRect(4, H - 18, 2, 14);
      g.fillStyle = bezel.accent2;
      g.fillRect(W - 18, H - 6, 14, 2);
      g.fillRect(W - 6, H - 18, 2, 14);
      return;
    }
    // Cabinet shell.
    fillRoundRect(g, 0, 0, W, H, clamp(Math.round(bezel.innerRadius + 8), 10, 30), bezel.frameColor);
    g.fillStyle = bezel.frameDark;
    g.fillRect(0, H - Math.max(8, screen.inset), W, Math.max(8, screen.inset));
    g.fillStyle = bezel.bevelColor;
    g.fillRect(0, 1, W, 2);
    g.fillStyle = 'rgba(255,255,255,0.08)';
    g.fillRect(3, 3, W - 6, 1);

    // Screen recess.
    const radius = clamp(bezel.innerRadius, 4, 30);
    fillRoundRect(g, screen.x - 3, screen.y - 3, screen.w + 6, screen.h + 6, radius + 3, '#020205');
    strokeRoundRect(g, screen.x - 2, screen.y - 2, screen.w + 4, screen.h + 4, radius + 2, bezel.bevelColor, 2);

    if (bezel.id === 'NEON_TOKYO') {
      strokeRoundRect(g, 5, 5, W - 10, H - 10, radius + 9, bezel.accent, 2);
      strokeRoundRect(g, 9, 9, W - 18, H - 18, radius + 6, bezel.accent2, 1);
      g.fillStyle = bezel.accent;
      g.fillRect(14, H - screen.inset + 4, Math.min(42, W * 0.12), 3);
      g.fillStyle = bezel.accent2;
      g.fillRect(W - 54, H - screen.inset + 4, Math.min(40, W * 0.1), 3);
    } else if (bezel.id === 'SONY_PVM') {
      for (let i = 0; i < 6; i += 1) {
        g.fillStyle = i % 2 === 0 ? '#1a1b1e' : '#313338';
        g.fillRect(screen.x + 6, 6 + i * 2, 34, 1);
      }
      g.fillStyle = bezel.accent;
      g.fillRect(W - 24, H - Math.max(9, screen.inset / 2 + 3), 6, 4);
      g.fillStyle = 'rgba(255,255,255,0.08)';
      g.fillRect(W - 14, H - Math.max(9, screen.inset / 2 + 3), 6, 4);
    } else if (bezel.id === 'CYBER_PRISM') {
      const step = Math.max(5, Math.round(Math.min(W, H) * 0.022));
      for (let i = 0; i < 5; i += 1) {
        g.fillStyle = i % 2 === 0 ? bezel.accent : bezel.accent2;
        g.fillRect(8 + i * step, 6, 2, 6 + i * 2);
        g.fillRect(W - 10 - i * step, H - 12, 2, 6 + i * 2);
      }
      strokeRoundRect(g, 5, 5, W - 10, H - 10, radius + 9, bezel.accent, 1);
    }

    if (bezel.brand && screen.inset >= 12) {
      g.fillStyle = bezel.accent;
      g.font = '700 9px "JetBrains Mono", ui-monospace, monospace';
      g.textAlign = 'left';
      g.textBaseline = 'middle';
      g.fillText(bezel.brand, screen.x + 2, H - screen.inset / 2 + 1);
    }
  }

  function blitCurved(g, src, srcW, srcH, dest, curvature) {
    if (curvature <= 0.001) {
      g.drawImage(src, 0, 0, srcW, srcH, dest.x, dest.y, dest.w, dest.h);
      return;
    }
    const strips = Math.max(10, Math.min(72, Math.round(dest.h / 7)));
    for (let i = 0; i < strips; i += 1) {
      const vMid = (i + 0.5) / strips;
      const dyv = vMid - 0.5;
      const r2Edge = 0.25 + dyv * dyv;
      const radialGain = 1 + curvature * clamp(r2Edge / 0.5, 0, 2);
      const inset = 0.5 - 0.5 / radialGain;
      const stripX = dest.x + dest.w * inset;
      const stripW = dest.w * (1 - inset * 2);
      const sy = (i / strips) * srcH;
      const sh = srcH / strips;
      const dy = dest.y + (i / strips) * dest.h;
      const dh = dest.h / strips;
      g.drawImage(src, 0, sy, srcW, sh + 0.75, stripX, dy, stripW, dh + 0.75);
    }
  }

  function drawScenePass(g, dest, srcW, srcH, stateNow, sys, curvature) {
    const sc = ensureSceneCanvas();
    if (sc && sceneCanvas) {
      drawPixelScene(sc, srcW, srcH, stateNow.time, stateNow, { ghosts: !stateNow.bfi });
      if (stateNow.tate) {
        // Rotate the rendered horizontal scene 90° into the vertical TATE viewport.
        g.save();
        g.translate(dest.x + dest.w / 2, dest.y + dest.h / 2);
        g.rotate(Math.PI / 2);
        const rw = dest.h;
        const rh = dest.w;
        g.drawImage(sceneCanvas, 0, 0, srcW, srcH, -rw / 2, -rh / 2, rw, rh);
        g.restore();
      } else {
        blitCurved(g, sceneCanvas, srcW, srcH, dest, curvature);
      }
      return true;
    }
    // Fallback when offscreen canvas is unavailable.
    if (typeof g.save === 'function') g.save();
    if (stateNow.tate) {
      g.translate(dest.x + dest.w / 2, dest.y + dest.h / 2);
      g.rotate(Math.PI / 2);
      g.translate(-dest.h / 2, -dest.w / 2);
      drawPixelScene(g, dest.h, dest.w, stateNow.time, stateNow, { ghosts: !stateNow.bfi });
    } else {
      g.translate(dest.x, dest.y);
      drawPixelScene(g, dest.w, dest.h, stateNow.time, stateNow, { ghosts: !stateNow.bfi });
    }
    if (typeof g.restore === 'function') g.restore();
    return false;
  }

  function drawHalation(g, dest, srcW, srcH, stateNow, comp) {
    const halo = stateNow.halation;
    const bfiBoost = stateNow.bfi ? clamp((comp.boostFactor - 1) * 0.3, 0, 0.42) : 0;
    if (halo <= 0.001 && bfiBoost <= 0.001) return;
    if (!sceneCanvas) return;
    g.save();
    g.globalCompositeOperation = 'lighter';
    if (halo > 0.001) {
      g.globalAlpha = clamp(halo * 0.22, 0, 0.5);
      g.filter = `blur(${Math.max(2, Math.round(dest.w * 0.006))}px)`;
      g.drawImage(sceneCanvas, 0, 0, srcW, srcH,
        dest.x - dest.w * 0.018, dest.y - dest.h * 0.018, dest.w * 1.036, dest.h * 1.036);
    }
    if (bfiBoost > 0.001) {
      g.globalAlpha = bfiBoost;
      g.filter = 'none';
      g.drawImage(sceneCanvas, 0, 0, srcW, srcH, dest.x, dest.y, dest.w, dest.h);
    }
    g.filter = 'none';
    g.restore();
  }

  function drawScanlines(g, dest, lineCount, intensity) {
    if (intensity <= 0.001) return;
    const lines = Math.max(1, Math.round(lineCount));
    const lineH = dest.h / lines;
    for (let i = 0; i < lines; i += 1) {
      const v = (i + 0.84) / lines;
      const gain = evaluateScanlineGain(v, lines, intensity);
      const darkness = clamp(1 - gain, 0, 1);
      if (darkness <= 0.002) continue;
      const y = dest.y + i * lineH;
      const barH = Math.max(1, lineH * 0.72);
      g.globalAlpha = clamp(darkness * 0.86, 0, 0.88);
      g.fillStyle = '#000000';
      g.fillRect(dest.x, y, dest.w, barH);
      if (lineH >= 3) {
        g.fillRect(dest.x, y + lineH - 1, dest.w, 1);
      }
    }
    g.globalAlpha = 1;
  }

  function drawPhosphorMask(g, dest, mask, strength) {
    if (!mask || mask.pattern === 'none' || strength <= 0.001) return;
    const s = clamp(strength, 0, 1);
    const pitchX = 5;
    const pitchY = 4;
    const [r, gr, b] = mask.rgb;
    const cols = Math.ceil(dest.w / pitchX);
    const rows = Math.ceil(dest.h / pitchY);
    g.save();
    // Multiply blending tints emitted pixels without ever lifting #000000.
    g.globalCompositeOperation = 'multiply';
    if (mask.pattern === 'vertical_aperture') {
      for (let c = 0; c < cols; c += 1) {
        const x = dest.x + c * pitchX;
        g.fillStyle = hexToRgba(r, 0.14 * s);
        g.fillRect(x, dest.y, 1.2, dest.h);
        g.fillStyle = hexToRgba(gr, 0.14 * s);
        g.fillRect(x + 1.2, dest.y, 1.2, dest.h);
        g.fillStyle = hexToRgba(b, 0.14 * s);
        g.fillRect(x + 2.4, dest.y, 1.2, dest.h);
        g.fillStyle = `rgba(0, 0, 0, ${0.42 * s})`;
        g.fillRect(x + 3.8, dest.y, pitchX - 3.8, dest.h);
      }
    } else if (mask.pattern === 'rgb_triad') {
      for (let c = 0; c < cols; c += 1) {
        const x = dest.x + c * pitchX;
        g.fillStyle = hexToRgba(r, 0.19 * s);
        g.fillRect(x, dest.y, 1.4, dest.h);
        g.fillStyle = hexToRgba(gr, 0.19 * s);
        g.fillRect(x + 1.5, dest.y, 1.4, dest.h);
        g.fillStyle = hexToRgba(b, 0.19 * s);
        g.fillRect(x + 3, dest.y, 1.4, dest.h);
      }
      for (let rIdx = 0; rIdx < rows; rIdx += 1) {
        g.fillStyle = `rgba(0, 0, 0, ${0.34 * s})`;
        g.fillRect(dest.x, dest.y + rIdx * pitchY, dest.w, 1.2);
      }
    } else if (mask.pattern === 'slot_mask') {
      for (let c = 0; c < cols; c += 1) {
        const x = dest.x + c * pitchX;
        g.fillStyle = hexToRgba(c % 3 === 0 ? r : c % 3 === 1 ? gr : b, 0.16 * s);
        g.fillRect(x, dest.y, 2.4, dest.h);
        g.fillStyle = `rgba(0, 0, 0, ${0.45 * s})`;
        g.fillRect(x + 2.8, dest.y, 1.4, dest.h);
      }
      for (let rIdx = 1; rIdx < rows; rIdx += 2) {
        g.fillStyle = `rgba(0, 0, 0, ${0.3 * s})`;
        g.fillRect(dest.x, dest.y + rIdx * pitchY + 1, dest.w, 1.5);
      }
    } else if (mask.pattern === 'lcd_grid') {
      g.fillStyle = hexToRgba(gr, 0.05 * s);
      g.fillRect(dest.x, dest.y, dest.w, dest.h);
      for (let c = 0; c < cols; c += 1) {
        g.fillStyle = `rgba(0, 0, 0, ${0.34 * s})`;
        g.fillRect(dest.x + c * pitchX, dest.y, 1.2, dest.h);
      }
      for (let rIdx = 0; rIdx < rows; rIdx += 1) {
        g.fillStyle = `rgba(0, 0, 0, ${0.34 * s})`;
        g.fillRect(dest.x, dest.y + rIdx * pitchY, dest.w, 1.2);
      }
      g.fillStyle = hexToRgba(gr, 0.045 * s);
      g.fillRect(dest.x, dest.y, dest.w, dest.h);
    }
    g.restore();
  }

  function hexToRgba(hex, alpha) {
    const clean = String(hex || '#ffffff').replace('#', '');
    const full = clean.length === 3 ? clean.split('').map((ch) => ch + ch).join('') : clean;
    const num = parseInt(full, 16);
    if (!Number.isFinite(num)) return `rgba(255, 255, 255, ${alpha})`;
    const rr = (num >> 16) & 255;
    const gg = (num >> 8) & 255;
    const bb = num & 255;
    return `rgba(${rr}, ${gg}, ${bb}, ${roundTo(alpha, 3)})`;
  }

  function drawCanvasHud(g, W, H, screen, dest, sys, eff, layout, comp, stateNow) {
    const font = '700 9px "JetBrains Mono", ui-monospace, monospace';
    g.font = font;
    g.textBaseline = 'middle';
    // Top status strip inside the screen.
    const stripH = 20;
    const sx = screen.x + 8;
    const sy = screen.y + 8;
    const stripW = Math.max(80, Math.min(screen.w - 16, 420));
    g.fillStyle = 'rgba(4, 5, 12, 0.62)';
    g.fillRect(sx, sy, stripW, stripH);
    g.fillStyle = 'rgba(56, 189, 248, 0.35)';
    g.fillRect(sx, sy + stripH - 1, stripW, 1);
    g.fillStyle = '#8bdcff';
    g.textAlign = 'left';
    g.font = '700 9px "JetBrains Mono", ui-monospace, monospace';
    g.fillText(`${sys.label} ${eff.width}×${eff.height} · ${layout.scale}× → ${layout.scaledW}×${layout.scaledH}`, sx + 7, sy + stripH / 2 + 0.5);

    g.font = '700 8px "JetBrains Mono", ui-monospace, monospace';
    g.textAlign = 'right';
    g.fillStyle = stateNow.bfi ? '#f5c451' : '#a39fb0';
    g.fillText(stateNow.bfi ? `120Hz BFI · ${comp.outputNits} nits` : 'BFI OFF · 60Hz HOLD', sx + stripW - 7, sy + stripH / 2 + 0.5);

    // Motion-clarity comparator inside the bottom of the screen.
    const panelW = Math.min(214, Math.max(132, Math.round(dest.w * 0.42)));
    const panelH = 48;
    const px = screen.x + 10;
    const py = screen.y + screen.h - panelH - 10;
    g.fillStyle = 'rgba(4, 5, 12, 0.74)';
    g.fillRect(px, py, panelW, panelH);
    g.fillStyle = stateNow.bfi ? '#f5c451' : 'rgba(163, 159, 176, 0.6)';
    g.fillRect(px, py, panelW, 1);
    g.fillStyle = 'rgba(255,255,255,0.08)';
    g.fillRect(px, py, 1, panelH);
    g.fillRect(px + panelW - 1, py, 1, panelH);
    g.fillRect(px, py + panelH - 1, panelW, 1);

    g.font = '700 7px "JetBrains Mono", ui-monospace, monospace';
    g.textAlign = 'left';
    g.fillStyle = '#a39fb0';
    g.fillText('60Hz HOLD', px + 7, py + 10);
    g.fillStyle = stateNow.bfi ? '#f5c451' : '#767286';
    g.fillText('120Hz BFI', px + 7, py + 29);

    const trackX = px + 58;
    const trackW = Math.max(36, panelW - 68);
    g.fillStyle = 'rgba(255,255,255,0.08)';
    g.fillRect(trackX, py + 6, trackW, 8);
    g.fillRect(trackX, py + 25, trackW, 8);

    const cycle = (stateNow.time * 0.42) % 1;
    const dotX = trackX + Math.round(cycle * (trackW - 6));
    // Hold lane: trailing ghosts.
    for (let k = 3; k >= 1; k -= 1) {
      const gx = Math.max(trackX, dotX - k * 7);
      g.fillStyle = `rgba(255, 46, 88, ${0.34 - k * 0.08})`;
      g.fillRect(gx, py + 7, 5, 6);
    }
    g.fillStyle = '#ff2e58';
    g.fillRect(dotX, py + 7, 5, 6);
    // BFI lane: crisp impulse with gold shutter marker when enabled.
    const bfiOn = stateNow.bfi;
    g.fillStyle = bfiOn ? '#38bdf8' : 'rgba(56, 189, 248, 0.45)';
    g.fillRect(dotX, py + 26, 5, 6);
    if (bfiOn) {
      g.fillStyle = '#f5c451';
      g.fillRect(dotX + 6, py + 26, 2, 6);
    }
  }

  function drawReticle(g, dest, stateNow) {
    if (!stateNow.pointerActive) return;
    const rx = dest.x + Math.round(stateNow.pointerX * dest.w);
    const ry = dest.y + Math.round(stateNow.pointerY * dest.h);
    g.fillStyle = '#f5c451';
    g.fillRect(rx - 6, ry, 5, 1);
    g.fillRect(rx + 2, ry, 5, 1);
    g.fillRect(rx, ry - 6, 1, 5);
    g.fillRect(rx, ry + 2, 1, 5);
  }

  function drawGlassReflection(g, screen, bezel) {
    if (bezel.additive) return;
    g.save();
    g.globalAlpha = 0.045;
    g.fillStyle = '#ffffff';
    if (typeof g.beginPath === 'function') {
      g.beginPath();
      g.moveTo(screen.x + screen.w * 0.08, screen.y);
      g.lineTo(screen.x + screen.w * 0.34, screen.y);
      g.lineTo(screen.x + screen.w * 0.16, screen.y + screen.h);
      g.lineTo(screen.x + screen.w * 0.02, screen.y + screen.h);
      g.closePath();
      if (typeof g.fill === 'function') g.fill();
    }
    g.restore();
  }

  function renderFrame(timeSec) {
    const sys = currentSystem();
    const mask = currentMask();
    const bezel = currentBezel();
    const comp = computeBfiBrightnessCompensation(state.bfi, baseNits, peakNits);
    const eff = effectiveNativeSize(sys, state.tate);
    const layout = computeIntegerScale(eff.width, eff.height, targetW, targetH);

    state.time = Number.isFinite(timeSec) ? timeSec : state.time;
    state.frame += 1;

    if (!ctx) return;
    const W = cssWidth || 960;
    const H = cssHeight || 540;

    if (typeof ctx.setTransform === 'function') {
      try { ctx.setTransform(dpr, 0, 0, dpr, 0, 0); } catch { /* ignore */ }
    }
    if (typeof ctx.clearRect === 'function') ctx.clearRect(0, 0, W, H);

    const screen = screenRectFor(W, H, bezel);
    drawBezelFrame(ctx, W, H, bezel, screen);

    ctx.save();
    roundedRectPath(ctx, screen.x, screen.y, screen.w, screen.h, clamp(bezel.innerRadius, 4, 30));
    if (typeof ctx.clip === 'function') ctx.clip();
    ctx.fillStyle = '#000000';
    ctx.fillRect(screen.x, screen.y, screen.w, screen.h);

    const dest = destRectFor(screen, eff.width, eff.height);
    const srcW = sys.width;
    const srcH = sys.height;

    drawScenePass(ctx, dest, srcW, srcH, state, sys, state.curvature);
    drawHalation(ctx, dest, srcW, srcH, state, comp);

    // Preserve the black optics floor: skip additive overlays on pure black.
    const lineCount = state.tate ? sys.width : sys.height;
    drawScanlines(ctx, dest, lineCount, state.scanlineIntensity);
    drawPhosphorMask(ctx, dest, mask, state.maskStrength);
    drawGlassReflection(ctx, screen, bezel);
    drawCanvasHud(ctx, W, H, screen, dest, sys, eff, layout, comp, state);
    drawReticle(ctx, dest, state);
    ctx.restore();
  }

  /* ── UI sync ─────────────────────────────────────────────────────────── */

  function syncUI() {
    if (destroyed) return;
    const sys = currentSystem();
    const mask = currentMask();
    const bezel = currentBezel();
    const eff = effectiveNativeSize(sys, state.tate);
    const layout = computeIntegerScale(eff.width, eff.height, targetW, targetH);
    const comp = computeBfiBrightnessCompensation(state.bfi, baseNits, peakNits);

    if (typeof rootEl.setAttribute === 'function') {
      rootEl.setAttribute('data-system', sys.id);
      rootEl.setAttribute('data-mask', mask.id);
      rootEl.setAttribute('data-bezel', bezel.id);
      rootEl.setAttribute('data-bfi', String(state.bfi));
      rootEl.setAttribute('data-tate', String(state.tate));
    }
    if (rootEl.style && typeof rootEl.style.setProperty === 'function') {
      rootEl.style.setProperty('--rcrt-bezel', bezel.frameColor);
      rootEl.style.setProperty('--rcrt-bezel-dark', bezel.frameDark);
      rootEl.style.setProperty('--rcrt-bezel-accent', bezel.accent);
      rootEl.style.setProperty('--rcrt-bezel-accent-2', bezel.accent2);
      rootEl.style.setProperty('--rcrt-bezel-glow', bezel.glow);
    }

    for (const [id, btn] of systemButtons) {
      const active = id === sys.id;
      if (btn.classList) btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    for (const [id, btn] of maskButtons) {
      const active = id === mask.id;
      if (btn.classList) btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
    }
    for (const [id, btn] of bezelButtons) {
      const active = id === bezel.id;
      if (btn.classList) btn.classList.toggle('is-active', active);
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
    }

    bfiToggle.setAttribute('aria-pressed', state.bfi ? 'true' : 'false');
    tateToggle.setAttribute('aria-pressed', state.tate ? 'true' : 'false');
    if (bfiToggle.classList) bfiToggle.classList.toggle('is-active', state.bfi);
    if (tateToggle.classList) tateToggle.classList.toggle('is-active', state.tate);
    bfiToggle.textContent = state.bfi ? '120Hz BFI ON' : '120Hz BFI';
    tateToggle.textContent = state.tate ? 'TATE ON' : 'TATE';
    transportBtn.textContent = state.paused ? 'Play' : 'Pause';
    transportBtn.setAttribute('aria-pressed', state.paused ? 'true' : 'false');

    for (const key of Object.keys(PARAM_SPECS)) {
      const input = paramInputs.get(key);
      const out = paramOutputs.get(key);
      const value = state[key];
      if (input) {
        if (String(input.value) !== String(value)) input.value = String(value);
        input.setAttribute('value', String(value));
      }
      if (out) {
        if (key === 'curvature') out.textContent = `${Math.round(value * 100)}%`;
        else out.textContent = `${Math.round(value * 100)}%`;
      }
    }

    readoutEl.textContent = formatIntegerScaleReadout(layout, sys);
    bfiReadoutEl.textContent = formatBfiReadout(comp);

    systemBadge.textContent = `${sys.label} · ${eff.width}×${eff.height}`;
    tateBadge.textContent = state.tate ? 'TATE · 90° VERTICAL' : `NATIVE · ${sys.width}×${sys.height}`;
    if (tateBadge.classList) tateBadge.classList.toggle('is-tate-on', state.tate);
    bfiBadge.textContent = state.bfi ? `120Hz BFI · ${comp.outputNits} NITS` : '60Hz HOLD · BFI OFF';
    if (bfiBadge.classList) bfiBadge.classList.toggle('is-bfi-on', state.bfi);

    comparatorEl.setAttribute('data-bfi', String(state.bfi));
    if (holdLane.classList) holdLane.classList.toggle('is-active', !state.bfi);
    if (bfiLane.classList) bfiLane.classList.toggle('is-active', state.bfi);
    verdictEl.textContent = state.bfi
      ? `2× CLARITY · ${comp.outputNits} NITS${comp.capped ? ' · CAPPED' : ''}`
      : 'SAMPLE & HOLD SMEAR';
  }

  function renderNow() {
    if (destroyed) return;
    resize();
    renderFrame(state.time);
  }

  /* ── Controller methods ──────────────────────────────────────────────── */

  function setSystem(id) {
    if (destroyed) return null;
    const sys = resolveRetroSystem(id);
    if (!sys) return null;
    state.systemId = sys.id;
    syncUI();
    if (!running) renderNow();
    announce(`System ${sys.label} · ${sys.width}×${sys.height} loaded.`);
    return sys;
  }

  function setMask(id) {
    if (destroyed) return null;
    const mask = resolvePhosphorMask(id);
    if (!mask) return null;
    state.maskId = mask.id;
    syncUI();
    if (!running) renderNow();
    announce(`Phosphor mask ${mask.label} selected.`);
    return mask;
  }

  function setBezel(id) {
    if (destroyed) return null;
    const bezel = resolveCabinetBezel(id);
    if (!bezel) return null;
    state.bezelId = bezel.id;
    syncUI();
    if (!running) renderNow();
    announce(`Cabinet bezel ${bezel.label} selected.`);
    return bezel;
  }

  function setParams(partial = {}) {
    if (destroyed) return null;
    const p = partial && typeof partial === 'object' ? partial : {};
    if (typeof p.systemId === 'string' || typeof p.system === 'string') setSystem(p.systemId || p.system);
    if (typeof p.maskId === 'string' || (typeof p.mask === 'string' && p.mask)) setMask(p.maskId || p.mask);
    if (typeof p.bezelId === 'string') setBezel(p.bezelId);

    const paramAliases = {
      scanlineIntensity: p.scanlineIntensity ?? p.scanlines ?? p.scanline,
      curvature: p.curvature ?? p.barrel,
      maskStrength: p.maskStrength ?? p.phosphor,
      halation: p.halation ?? p.glow,
    };
    for (const key of Object.keys(PARAM_SPECS)) {
      const raw = paramAliases[key];
      if (raw === undefined || raw === null || raw === '') continue;
      const spec = PARAM_SPECS[key];
      const n = Number(raw);
      if (!Number.isFinite(n)) continue;
      state[key] = roundTo(clamp(n, spec.min, spec.max), 4);
    }
    if (typeof p.tate === 'boolean') state.tate = p.tate;
    if (typeof p.bfi === 'boolean') state.bfi = p.bfi;
    if (typeof p.paused === 'boolean') state.paused = p.paused;
    syncUI();
    if (!running) renderNow();
    announce(`${currentSystem().label} · ${currentMask().label} · ${currentBezel().label} · ${state.bfi ? '120Hz BFI ON' : 'BFI OFF'}${state.tate ? ' · TATE' : ''}`);
    return snapshotState();
  }

  function render(timeSec = state.time) {
    if (destroyed) return null;
    const t = Number.isFinite(Number(timeSec)) ? Number(timeSec) : state.time;
    const dt = clamp(t - lastRenderTs, 0, 250);
    lastRenderTs = t;
    if (dt > 0) state.fireFlash = Math.max(0, state.fireFlash - dt);
    resize();
    renderFrame(t);
    return snapshotState();
  }

  function step(dtMs = 16.6667) {
    if (destroyed) return null;
    const dt = clamp(finiteNumber(dtMs, 16.6667), 0, 250) / 1000;
    return render(state.time + dt);
  }

  function start() {
    if (destroyed) return false;
    if (running) return true;
    if (!raf) return false;
    running = true;
    lastFrameTs = null;
    const loop = (ts) => {
      if (destroyed || !running) return;
      const dt = lastFrameTs == null ? 16.6667 : clamp(ts - lastFrameTs, 0, 100);
      lastFrameTs = ts;
      state.time += dt / 1000;
      state.fireFlash = Math.max(0, state.fireFlash - dt / 1000);
      renderFrame(state.time);
      rafId = raf(loop);
    };
    rafId = raf(loop);
    syncUI();
    return true;
  }

  function stop() {
    const was = running;
    running = false;
    if (rafId != null && caf) {
      try { caf(rafId); } catch { /* ignore */ }
    }
    rafId = null;
    lastFrameTs = null;
    if (!destroyed) syncUI();
    return was;
  }

  function toggleTransport() {
    if (destroyed) return false;
    if (running) {
      stop();
      state.paused = true;
      syncUI();
      announce('Animation paused.');
      return false;
    }
    state.paused = false;
    const started = start();
    if (!started) state.paused = true;
    renderNow();
    syncUI();
    announce(started ? 'Animation playing.' : 'Animation ready (reduced motion).');
    return started;
  }

  function cycleSystem(delta) {
    const idx = SYSTEM_ORDER.indexOf(state.systemId);
    const next = SYSTEM_ORDER[(idx + delta + SYSTEM_ORDER.length) % SYSTEM_ORDER.length];
    return setSystem(next);
  }

  function cycleMask(delta = 1) {
    const idx = MASK_ORDER.indexOf(state.maskId);
    const next = MASK_ORDER[(idx + delta + MASK_ORDER.length) % MASK_ORDER.length];
    return setMask(next);
  }

  function destroy() {
    if (destroyed) return false;
    destroyed = true;
    running = false;
    if (rafId != null && caf) {
      try { caf(rafId); } catch { /* ignore */ }
    }
    rafId = null;
    for (const dispose of disposers.splice(0)) {
      try { dispose(); } catch { /* ignore */ }
    }
    try { resizeObserver?.disconnect?.(); } catch { /* ignore */ }
    resizeObserver = null;
    try {
      if (rootEl.parentNode && typeof rootEl.parentNode.removeChild === 'function') {
        rootEl.parentNode.removeChild(rootEl);
      }
    } catch { /* ignore */ }
    sceneCanvas = null;
    sceneCtx = null;
    if (mountById.get(target) === controller) mountById.delete(target);
    return true;
  }

  /* ── Event wiring ────────────────────────────────────────────────────── */

  for (const [id, btn] of systemButtons) {
    listen(btn, 'click', () => { if (!destroyed) setSystem(id); });
  }
  for (const [id, btn] of maskButtons) {
    listen(btn, 'click', () => { if (!destroyed) setMask(id); });
  }
  for (const [id, btn] of bezelButtons) {
    listen(btn, 'click', () => { if (!destroyed) setBezel(id); });
  }
  listen(bfiToggle, 'click', () => { if (!destroyed) setParams({ bfi: !state.bfi }); });
  listen(tateToggle, 'click', () => { if (!destroyed) setParams({ tate: !state.tate }); });
  listen(transportBtn, 'click', () => { if (!destroyed) toggleTransport(); });

  for (const [key, input] of paramInputs) {
    const handler = (event) => {
      if (destroyed) return;
      const raw = event && event.target && event.target.value !== undefined ? event.target.value : input.value;
      setParams({ [key]: raw });
    };
    listen(input, 'input', handler);
    listen(input, 'change', handler);
  }

  function updatePointerFromEvent(event, allowActivate) {
    if (!event) return;
    if (event.pointerType === 'touch' && allowActivate) event.preventDefault?.();
    let rect = null;
    try {
      rect = typeof canvas.getBoundingClientRect === 'function' ? canvas.getBoundingClientRect() : null;
    } catch { rect = null; }
    const left = rect && Number.isFinite(Number(rect.left)) ? Number(rect.left) : 0;
    const top = rect && Number.isFinite(Number(rect.top)) ? Number(rect.top) : 0;
    const width = rect && Number(rect.width) > 0 ? Number(rect.width) : (cssWidth || 960);
    const height = rect && Number(rect.height) > 0 ? Number(rect.height) : (cssHeight || 540);
    const cx = finiteNumber(event.clientX, left + width / 2);
    const cy = finiteNumber(event.clientY, top + height / 2);
    state.pointerX = roundTo(clamp((cx - left) / width, 0, 1), 4);
    state.pointerY = roundTo(clamp((cy - top) / height, 0, 1), 4);
    state.pointerActive = true;
  }

  listen(canvas, 'pointermove', (event) => {
    if (destroyed) return;
    updatePointerFromEvent(event, false);
    if (!running) renderNow();
  });
  listen(canvas, 'pointerleave', () => {
    if (destroyed) return;
    state.pointerActive = false;
    if (!running) renderNow();
  });
  listen(canvas, 'pointerdown', (event) => {
    if (destroyed) return;
    updatePointerFromEvent(event, true);
    state.fireFlash = 0.35;
    state.shots += 1;
    if (!running) renderNow();
    announce(`Laser fired · ${state.shots} shots.`);
  });
  listen(canvas, 'keydown', (event) => {
    if (destroyed || !event) return;
    const key = String(event.key || '');
    if (key === 'ArrowRight' || key === 'ArrowDown') {
      event.preventDefault?.();
      cycleSystem(1);
    } else if (key === 'ArrowLeft' || key === 'ArrowUp') {
      event.preventDefault?.();
      cycleSystem(-1);
    } else if (key === 'm' || key === 'M') {
      event.preventDefault?.();
      cycleMask(1);
    } else if (key === 'b' || key === 'B') {
      event.preventDefault?.();
      setParams({ bfi: !state.bfi });
    } else if (key === 't' || key === 'T') {
      event.preventDefault?.();
      setParams({ tate: !state.tate });
    } else if (key === 'p' || key === 'P' || key === ' ') {
      event.preventDefault?.();
      toggleTransport();
    }
  });

  listen(win, 'resize', () => {
    if (destroyed) return;
    if (resize() && !running) renderNow();
  });
  listen(doc, 'visibilitychange', () => {
    if (destroyed) return;
    lastFrameTs = null;
  });

  const ResizeObserverCtor = opts.ResizeObserver
    || (typeof globalThis !== 'undefined' && typeof globalThis.ResizeObserver === 'function' ? globalThis.ResizeObserver : null);
  if (typeof ResizeObserverCtor === 'function') {
    try {
      resizeObserver = new ResizeObserverCtor(() => {
        if (destroyed) return;
        if (resize() && !running) renderNow();
      });
      resizeObserver.observe?.(target);
    } catch {
      resizeObserver = null;
    }
  }

  /* ── Controller object ───────────────────────────────────────────────── */

  const controller = {
    containerEl: target,
    rootEl,
    canvas,
    ctx,
    elements,
    get running() { return running; },
    get destroyed() { return destroyed; },
    get systemId() { return state.systemId; },
    get maskId() { return state.maskId; },
    get bezelId() { return state.bezelId; },
    get tate() { return state.tate; },
    get bfi() { return state.bfi; },
    get params() {
      return {
        scanlineIntensity: state.scanlineIntensity,
        curvature: state.curvature,
        maskStrength: state.maskStrength,
        halation: state.halation,
      };
    },

    setSystem,
    setMask,
    setBezel,
    setParams,
    getState: snapshotState,
    getLayout: computeLayout,
    render,
    step,
    start,
    stop,
    toggleTransport,
    cycleSystem,
    cycleMask,
    resize,
    destroy,

    /** @internal exposed for debugging/tests */
    _nodes: {
      rootEl, canvas, ctx, readoutEl, bfiReadoutEl, stageEl, comparatorEl,
      bfiToggle, tateToggle, transportBtn, liveEl,
    },
  };

  mountById.set(target, controller);

  // Initial layout, UI sync and first frame.
  resize();
  syncUI();
  renderFrame(state.time);

  const shouldAutoStart = typeof opts.autoStart === 'boolean' ? opts.autoStart : !prefersReducedMotion();
  if (shouldAutoStart) start();

  return controller;
}

export default mountRetroCrtDemo;
