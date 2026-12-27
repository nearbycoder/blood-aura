// Blood Aura — Interactive Holographic Earth Lab.
// Zero-dependency ES module for the GitHub Pages site:
//   `mountGlobeEarthLab(containerEl, options)` renders a canvas holographic
//   Earth with glowing lat/lon rings, polar aurora, great-circle flight arcs,
//   clickable city beacons and live satellite orbits.
// Pure geometry helpers (`latLonToVec3`, `computeGreatCircleArc`,
// `computeGreatCircleDistanceKm`, `projectGlobePoint`) are exported for Node
// tests and headless hosts. No DOM access happens at import time.

/* ── Constants ──────────────────────────────────────────────────────────── */

export const EARTH_RADIUS_KM = 6371;
export const GLOBE_LAUNCH_URL = './arcade.html?world=aura-earth';
export const GLOBE_EARTH_LAB_STYLE_ID = 'globe-earth-lab-styles';
export const GLOBE_LAB_STYLE_ID = GLOBE_EARTH_LAB_STYLE_ID;

const DEG2RAD = Math.PI / 180;
const RAD2DEG = 180 / Math.PI;
const TAU = Math.PI * 2;
const GLOBE_BG = '#05050a';
const GLOBE_CRIMSON = '#ff2e58';
const GLOBE_CYAN = '#38bdf8';

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const clamp01 = (value) => clamp(value, 0, 1);

function finiteOr(value, fallback) {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
}

function toBool(value, fallback = false) {
  if (typeof value === 'boolean') return value;
  if (typeof value === 'string') {
    const text = value.trim().toLowerCase();
    if (['true', 'on', 'yes', '1'].includes(text)) return true;
    if (['false', 'off', 'no', '0', ''].includes(text)) return false;
  }
  if (value === undefined || value === null) return fallback;
  return Boolean(value);
}

function normalizeKey(value) {
  return String(value ?? '')
    .trim()
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
}

/* ── City beacons & orbital satellites ──────────────────────────────────── */

/**
 * Six global Blood Aura uplink hubs. Coordinates are degrees; `utcOffset` is
 * standard-time offset in hours; `routes` lists destination hub ids served by
 * great-circle flight arcs.
 */
export const EARTH_CITY_BEACONS = Object.freeze([
  Object.freeze({
    id: 'tokyo',
    name: 'Tokyo',
    country: 'Japan',
    lat: 35.6762,
    lon: 139.6503,
    utcOffset: 9,
    utcOffsetLabel: 'UTC+09:00',
    accent: GLOBE_CRIMSON,
    routes: Object.freeze(['san-francisco', 'sydney', 'london']),
  }),
  Object.freeze({
    id: 'new-york',
    name: 'New York',
    country: 'United States',
    lat: 40.7128,
    lon: -74.006,
    utcOffset: -5,
    utcOffsetLabel: 'UTC-05:00',
    accent: GLOBE_CYAN,
    routes: Object.freeze(['london', 'san-francisco', 'sao-paulo']),
  }),
  Object.freeze({
    id: 'london',
    name: 'London',
    country: 'United Kingdom',
    lat: 51.5074,
    lon: -0.1278,
    utcOffset: 0,
    utcOffsetLabel: 'UTC+00:00',
    accent: GLOBE_CRIMSON,
    routes: Object.freeze(['new-york', 'tokyo', 'sao-paulo']),
  }),
  Object.freeze({
    id: 'san-francisco',
    name: 'San Francisco',
    country: 'United States',
    lat: 37.7749,
    lon: -122.4194,
    utcOffset: -8,
    utcOffsetLabel: 'UTC-08:00',
    accent: GLOBE_CYAN,
    routes: Object.freeze(['tokyo', 'new-york', 'sydney']),
  }),
  Object.freeze({
    id: 'sydney',
    name: 'Sydney',
    country: 'Australia',
    lat: -33.8688,
    lon: 151.2093,
    utcOffset: 10,
    utcOffsetLabel: 'UTC+10:00',
    accent: GLOBE_CRIMSON,
    routes: Object.freeze(['tokyo', 'san-francisco']),
  }),
  Object.freeze({
    id: 'sao-paulo',
    name: 'São Paulo',
    country: 'Brazil',
    lat: -23.5505,
    lon: -46.6333,
    utcOffset: -3,
    utcOffsetLabel: 'UTC-03:00',
    accent: GLOBE_CYAN,
    routes: Object.freeze(['new-york', 'london']),
  }),
]);

const CITY_BY_ID = new Map(EARTH_CITY_BEACONS.map((city) => [city.id, city]));

/** Find a city beacon by id, name or slug (accent-insensitive). */
export function findCityBeacon(value) {
  if (value && typeof value === 'object') {
    return findCityBeacon(value.id ?? value.name ?? '');
  }
  const key = normalizeKey(value);
  if (!key) return null;
  return CITY_BY_ID.get(key) || null;
}

/** Live orbital relay satellites rendered around the holographic Earth. */
export const ORBITAL_SATELLITES = Object.freeze([
  Object.freeze({
    id: 'aura-1',
    name: 'Aura-1',
    altitudeKm: 420,
    inclinationDeg: 51.6,
    periodMin: 92.9,
    phaseDeg: 12,
    raanDeg: 24,
    accent: GLOBE_CYAN,
  }),
  Object.freeze({
    id: 'helios-2',
    name: 'Helios-2',
    altitudeKm: 540,
    inclinationDeg: 64.2,
    periodMin: 95.4,
    phaseDeg: 138,
    raanDeg: 118,
    accent: GLOBE_CRIMSON,
  }),
  Object.freeze({
    id: 'kestrel-3',
    name: 'Kestrel-3',
    altitudeKm: 610,
    inclinationDeg: 97.8,
    periodMin: 96.9,
    phaseDeg: 254,
    raanDeg: 205,
    accent: GLOBE_CYAN,
  }),
  Object.freeze({
    id: 'lumen-4',
    name: 'Lumen-4',
    altitudeKm: 780,
    inclinationDeg: 28.5,
    periodMin: 100.3,
    phaseDeg: 318,
    raanDeg: 320,
    accent: GLOBE_CRIMSON,
  }),
  Object.freeze({
    id: 'vanta-5',
    name: 'Vanta-5',
    altitudeKm: 1200,
    inclinationDeg: 45.0,
    periodMin: 109.4,
    phaseDeg: 66,
    raanDeg: 62,
    accent: GLOBE_CYAN,
  }),
  Object.freeze({
    id: 'solstice-6',
    name: 'Solstice-6',
    altitudeKm: 2020,
    inclinationDeg: 55.4,
    periodMin: 128.0,
    phaseDeg: 202,
    raanDeg: 276,
    accent: GLOBE_CRIMSON,
  }),
]);

/* ── Pure geometry helpers ──────────────────────────────────────────────── */

function makeVec3(x, y, z) {
  const vec = { x, y, z };
  Object.defineProperties(vec, {
    0: { value: x, enumerable: false },
    1: { value: y, enumerable: false },
    2: { value: z, enumerable: false },
    length: { value: 3, enumerable: false },
  });
  return vec;
}

function readVec3(value) {
  if (!value) return { x: 0, y: 0, z: 0 };
  if (Array.isArray(value) || ArrayBuffer.isView(value)) {
    return {
      x: finiteOr(value[0], 0),
      y: finiteOr(value[1], 0),
      z: finiteOr(value[2], 0),
    };
  }
  return {
    x: finiteOr(value.x, 0),
    y: finiteOr(value.y, 0),
    z: finiteOr(value.z, 0),
  };
}

function readLatLon(value) {
  if (!value) return { lat: 0, lon: 0 };
  if (Array.isArray(value) || ArrayBuffer.isView(value)) {
    return { lat: finiteOr(value[0], 0), lon: finiteOr(value[1], 0) };
  }
  if (typeof value === 'object' && ('lat' in value || 'lon' in value)) {
    return { lat: finiteOr(value.lat, 0), lon: finiteOr(value.lon, 0) };
  }
  const v = readVec3(value);
  const radius = Math.hypot(v.x, v.y, v.z) || 1;
  return {
    lat: Math.asin(clamp(v.y / radius, -1, 1)) * RAD2DEG,
    lon: Math.atan2(v.x, v.z) * RAD2DEG,
  };
}

function vecToLatLonOrPoint(value, radius) {
  if (value && typeof value === 'object' && !Array.isArray(value) && !ArrayBuffer.isView(value) && ('lat' in value || 'lon' in value)) {
    return latLonToVec3(finiteOr(value.lat, 0), finiteOr(value.lon, 0), radius);
  }
  const v = readVec3(value);
  const len = Math.hypot(v.x, v.y, v.z);
  if (len < 1e-12) return { x: 0, y: 0, z: radius };
  const s = radius / len;
  return { x: v.x * s, y: v.y * s, z: v.z * s };
}

/**
 * Converts geodetic latitude/longitude in degrees to a right-handed 3D vector.
 * Longitude 0° faces the viewer at +Z; +X is east and +Y is north.
 */
export function latLonToVec3(lat, lon, radius = 1) {
  const phi = finiteOr(lat, 0) * DEG2RAD;
  const lambda = finiteOr(lon, 0) * DEG2RAD;
  const r = Math.max(0, finiteOr(radius, 1));
  const cosPhi = Math.cos(phi);
  return makeVec3(
    r * cosPhi * Math.sin(lambda),
    r * Math.sin(phi),
    r * cosPhi * Math.cos(lambda),
  );
}

/**
 * Great-circle surface distance in kilometres using the haversine formula.
 * Accepts city beacons (`{ lat, lon }`) or `[lat, lon]` pairs.
 */
export function computeGreatCircleDistanceKm(a, b) {
  const from = readLatLon(a);
  const to = readLatLon(b);
  const lat1 = from.lat * DEG2RAD;
  const lat2 = to.lat * DEG2RAD;
  const dLat = lat2 - lat1;
  const dLon = (to.lon - from.lon) * DEG2RAD;
  const sinLat = Math.sin(dLat / 2);
  const sinLon = Math.sin(dLon / 2);
  const h = clamp01(sinLat * sinLat + Math.cos(lat1) * Math.cos(lat2) * sinLon * sinLon);
  return 2 * EARTH_RADIUS_KM * Math.atan2(Math.sqrt(h), Math.sqrt(Math.max(0, 1 - h)));
}

function slerpUnit(a, b, t) {
  const dot = clamp(a.x * b.x + a.y * b.y + a.z * b.z, -1, 1);
  const omega = Math.acos(dot);
  const sinOmega = Math.sin(omega);
  if (omega < 1e-7) return { x: a.x, y: a.y, z: a.z };
  if (Math.PI - omega < 1e-5) {
    // Antipodal endpoints: pick a stable orthogonal great circle.
    const ref = Math.abs(a.y) < 0.9 ? { x: 0, y: 1, z: 0 } : { x: 1, y: 0, z: 0 };
    const cross = {
      x: a.y * ref.z - a.z * ref.y,
      y: a.z * ref.x - a.x * ref.z,
      z: a.x * ref.y - a.y * ref.x,
    };
    const len = Math.hypot(cross.x, cross.y, cross.z) || 1;
    const orth = { x: cross.x / len, y: cross.y / len, z: cross.z / len };
    if (t <= 0.5) return slerpUnit(a, orth, clamp01(t * 2));
    return slerpUnit(orth, b, clamp01(t * 2 - 1));
  }
  const w1 = Math.sin((1 - t) * omega) / sinOmega;
  const w2 = Math.sin(t * omega) / sinOmega;
  const x = a.x * w1 + b.x * w2;
  const y = a.y * w1 + b.y * w2;
  const z = a.z * w1 + b.z * w2;
  const len = Math.hypot(x, y, z) || 1;
  return { x: x / len, y: y / len, z: z / len };
}

/**
 * Samples a raised great-circle arc between two hubs.
 * Endpoints sit on the surface at `radius`; the midpoint lifts outward
 * proportionally to the angular distance. Returns `steps + 1` points.
 */
export function computeGreatCircleArc(from, to, steps = 48, radius = 1) {
  const count = clamp(Math.round(finiteOr(steps, 48)), 2, 512);
  const baseRadius = Math.max(0.001, finiteOr(radius, 1));
  const a = vecToLatLonOrPoint(from, 1);
  const b = vecToLatLonOrPoint(to, 1);
  const dot = clamp(a.x * b.x + a.y * b.y + a.z * b.z, -1, 1);
  const angle = Math.acos(dot);
  const lift = 0.03 + 0.12 * (angle / Math.PI);
  const points = [];
  for (let i = 0; i <= count; i += 1) {
    const t = i / count;
    const dir = slerpUnit(a, b, t);
    const altitude = baseRadius + baseRadius * lift * Math.sin(Math.PI * t);
    points.push(makeVec3(dir.x * altitude, dir.y * altitude, dir.z * altitude));
  }
  return points;
}

/**
 * Rotates a 3D point by globe yaw (around Y) then pitch (around X) and
 * reports its depth. `visible` is true on the front hemisphere (z > 0).
 */
export function projectGlobePoint(vec3, yaw = 0, pitch = 0) {
  const v = readVec3(vec3);
  const yawRad = finiteOr(yaw, 0);
  const pitchRad = finiteOr(pitch, 0);
  const cy = Math.cos(yawRad);
  const sy = Math.sin(yawRad);
  const cp = Math.cos(pitchRad);
  const sp = Math.sin(pitchRad);
  const x1 = v.x * cy + v.z * sy;
  const z1 = -v.x * sy + v.z * cy;
  const y2 = v.y * cp - z1 * sp;
  const z2 = v.y * sp + z1 * cp;
  return {
    x: x1,
    y: y2,
    z: z2,
    depth: z2,
    visible: z2 > 1e-9,
  };
}

function orbitPoint(sat, phaseRad, radius) {
  const inc = finiteOr(sat?.inclinationDeg, 0) * DEG2RAD;
  const raan = finiteOr(sat?.raanDeg, 0) * DEG2RAD;
  const ox = Math.cos(phaseRad) * radius;
  const oz = Math.sin(phaseRad) * radius;
  const ix = ox;
  const iy = oz * Math.sin(inc);
  const iz = oz * Math.cos(inc);
  const cr = Math.cos(raan);
  const sr = Math.sin(raan);
  return makeVec3(
    ix * cr + iz * sr,
    iy,
    -ix * sr + iz * cr,
  );
}

/** Position of a satellite on its circular inclined orbit at `timeMs`. */
export function computeSatellitePosition(satellite, timeMs = 0) {
  const sat = satellite && typeof satellite === 'object' ? satellite : {};
  const altitudeKm = clamp(finiteOr(sat.altitudeKm, 420), 0, 100000);
  const radius = 1 + altitudeKm / EARTH_RADIUS_KM;
  const periodMs = Math.max(1, finiteOr(sat.periodMin, 90) * 60000);
  const phase = finiteOr(sat.phaseDeg, 0) * DEG2RAD + ((finiteOr(timeMs, 0) / periodMs) * TAU);
  const pos = orbitPoint(sat, phase, radius);
  const result = makeVec3(pos.x, pos.y, pos.z);
  result.radius = radius;
  return result;
}

/* ── Scoped styles ──────────────────────────────────────────────────────── */

export const GLOBE_EARTH_LAB_CSS = `
.gel {
  --gel-bg: #05050a;
  --gel-panel: rgba(12, 14, 24, 0.86);
  --gel-line: rgba(56, 189, 248, 0.22);
  --gel-line-strong: rgba(56, 189, 248, 0.48);
  --gel-ink: #eef4ff;
  --gel-muted: #93a4bf;
  --gel-crimson: #ff2e58;
  --gel-cyan: #38bdf8;
  color: var(--gel-ink);
  background:
    radial-gradient(120% 90% at 15% 0%, rgba(255, 46, 88, 0.12), transparent 55%),
    radial-gradient(100% 80% at 85% 100%, rgba(56, 189, 248, 0.14), transparent 58%),
    var(--gel-bg);
  border: 1px solid var(--gel-line);
  border-radius: 18px;
  padding: 18px;
  font-family: ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif;
  display: grid;
  gap: 16px;
  box-shadow: 0 24px 70px rgba(0, 0, 0, 0.55), inset 0 1px 0 rgba(255, 255, 255, 0.05);
}
.gel *, .gel *::before, .gel *::after { box-sizing: border-box; }
.gel button { font: inherit; color: inherit; cursor: pointer; }
.gel button:focus-visible, .gel a:focus-visible { outline: 2px solid var(--gel-cyan); outline-offset: 2px; }
.gel-head { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 12px 18px; }
.gel-kicker {
  display: inline-block;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 10px;
  letter-spacing: 0.18em;
  text-transform: uppercase;
  color: var(--gel-cyan);
}
.gel-title { margin: 7px 0 6px; font-size: clamp(21px, 2.8vw, 30px); line-height: 1.05; letter-spacing: -0.02em; }
.gel-title em { color: var(--gel-crimson); font-style: normal; }
.gel-sub { margin: 0; color: var(--gel-muted); font-size: 12.5px; line-height: 1.5; max-width: 62ch; }
.gel-head-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.gel-toggle {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  min-height: 36px;
  padding: 7px 12px;
  border-radius: 999px;
  border: 1px solid var(--gel-line);
  background: rgba(255, 255, 255, 0.035);
  font-size: 12px;
  font-weight: 600;
  color: var(--gel-muted);
  transition: border-color 0.18s ease, background 0.18s ease, color 0.18s ease, transform 0.18s ease;
}
.gel-toggle:hover { color: var(--gel-ink); border-color: var(--gel-line-strong); transform: translateY(-1px); }
.gel-toggle b { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 10px; letter-spacing: 0.08em; color: var(--gel-muted); }
.gel-toggle.is-on { color: var(--gel-ink); border-color: rgba(56, 189, 248, 0.55); background: rgba(56, 189, 248, 0.12); box-shadow: 0 0 18px rgba(56, 189, 248, 0.16); }
.gel-toggle.is-on b { color: var(--gel-cyan); }
.gel-toggle[data-gel-action="aurora"].is-on { border-color: rgba(255, 46, 88, 0.55); background: rgba(255, 46, 88, 0.12); box-shadow: 0 0 18px rgba(255, 46, 88, 0.18); }
.gel-toggle[data-gel-action="aurora"].is-on b { color: var(--gel-crimson); }
.gel-launch {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-height: 36px;
  padding: 7px 14px;
  border-radius: 999px;
  border: 1px solid rgba(255, 46, 88, 0.6);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.9), rgba(255, 46, 88, 0.62));
  color: #fff3f5;
  font-size: 12px;
  font-weight: 700;
  text-decoration: none;
  box-shadow: 0 8px 24px rgba(255, 46, 88, 0.24);
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}
.gel-launch:hover { transform: translateY(-1px); box-shadow: 0 12px 30px rgba(255, 46, 88, 0.34); }
.gel-stage {
  position: relative;
  width: min(100%, 680px);
  margin: 0 auto;
  aspect-ratio: 1 / 1;
  border-radius: 22px;
  border: 1px solid var(--gel-line);
  background: radial-gradient(circle at 50% 45%, rgba(56, 189, 248, 0.08), transparent 62%), #05050a;
  overflow: hidden;
  touch-action: none;
  cursor: grab;
  box-shadow: inset 0 0 70px rgba(56, 189, 248, 0.08), inset 0 0 24px rgba(255, 46, 88, 0.06);
}
.gel-stage.is-dragging { cursor: grabbing; }
.gel-canvas { display: block; width: 100%; height: 100%; }
.gel-beacons { position: absolute; inset: 0; pointer-events: none; }
.gel-beacon {
  position: absolute;
  left: var(--gel-x, 50%);
  top: var(--gel-y, 50%);
  transform: translate(-50%, -50%);
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 7px 3px 4px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.16);
  background: rgba(5, 5, 10, 0.72);
  color: var(--gel-ink);
  font-size: 9.5px;
  font-weight: 600;
  letter-spacing: 0.02em;
  white-space: nowrap;
  pointer-events: auto;
  transition: opacity 0.2s ease, border-color 0.2s ease, background 0.2s ease, transform 0.2s ease;
}
.gel-beacon[data-visible="false"] { opacity: 0; pointer-events: none; }
.gel-beacon:hover { border-color: var(--gel-cyan); background: rgba(10, 18, 30, 0.9); transform: translate(-50%, -50%) scale(1.05); }
.gel-beacon.is-selected { border-color: var(--gel-crimson); background: rgba(255, 46, 88, 0.18); box-shadow: 0 0 16px rgba(255, 46, 88, 0.35); }
.gel-beacon-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--gel-cyan);
  box-shadow: 0 0 8px rgba(56, 189, 248, 0.9), 0 0 0 3px rgba(56, 189, 248, 0.16);
  flex: 0 0 auto;
}
.gel-beacon.is-selected .gel-beacon-dot { background: var(--gel-crimson); box-shadow: 0 0 10px rgba(255, 46, 88, 0.95), 0 0 0 3px rgba(255, 46, 88, 0.2); }
.gel-readout {
  position: absolute;
  left: 12px;
  right: 12px;
  bottom: 12px;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 4px 12px;
  padding: 8px 11px;
  border-radius: 12px;
  border: 1px solid var(--gel-line);
  background: rgba(5, 5, 10, 0.78);
  backdrop-filter: blur(8px);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 10px;
  letter-spacing: 0.04em;
  color: var(--gel-muted);
  pointer-events: none;
}
.gel-readout b { color: var(--gel-ink); }
.gel-readout-dim { color: var(--gel-cyan); }
.gel-footer { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1.35fr); gap: 12px; }
.gel-panel {
  background: var(--gel-panel);
  border: 1px solid var(--gel-line);
  border-radius: 14px;
  padding: 13px 14px;
  display: grid;
  gap: 8px;
  align-content: start;
}
.gel-panel h3 {
  margin: 0;
  font-size: 10px;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--gel-cyan);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.gel-city-name { margin: 0; font-size: 20px; line-height: 1.1; letter-spacing: -0.01em; }
.gel-city-name em { color: var(--gel-crimson); font-style: normal; }
.gel-city-meta { margin: 0; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 10.5px; color: var(--gel-muted); line-height: 1.6; }
.gel-routes { list-style: none; margin: 0; padding: 0; display: grid; gap: 6px; }
.gel-route {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 6px 9px;
  border-radius: 9px;
  border: 1px solid rgba(255, 255, 255, 0.07);
  background: rgba(255, 255, 255, 0.025);
  font-size: 11.5px;
}
.gel-route span { display: inline-flex; align-items: center; gap: 7px; min-width: 0; }
.gel-route-dot { width: 6px; height: 6px; border-radius: 50%; background: var(--gel-crimson); box-shadow: 0 0 8px rgba(255, 46, 88, 0.8); flex: 0 0 auto; }
.gel-route b { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 10.5px; color: var(--gel-cyan); white-space: nowrap; }
.gel-destroyed { opacity: 0.4; }
@media (max-width: 720px) {
  .gel { padding: 14px; }
  .gel-footer { grid-template-columns: 1fr; }
  .gel-head-actions { width: 100%; }
}
@media (prefers-reduced-motion: reduce) {
  .gel-beacon, .gel-toggle, .gel-launch { transition: none; }
  .gel-stage { cursor: default; }
}
`;

/** Injects the scoped lab stylesheet into a document head exactly once. */
export function ensureGlobeEarthLabStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const head = doc.head || doc.documentElement || null;
  if (!head || typeof head.appendChild !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(GLOBE_EARTH_LAB_STYLE_ID);
    if (existing) return existing;
  }
  if (Array.isArray(head.children)) {
    const existing = head.children.find((child) => child && child.id === GLOBE_EARTH_LAB_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = GLOBE_EARTH_LAB_STYLE_ID;
  style.textContent = GLOBE_EARTH_LAB_CSS;
  head.appendChild(style);
  return style;
}

/* ── Markup ─────────────────────────────────────────────────────────────── */

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

function beaconStyle(city, state) {
  const p = projectGlobePoint(latLonToVec3(city.lat, city.lon, 1), state.yaw, state.pitch);
  const left = clamp(50 + p.x * 38, 6, 94);
  const top = clamp(50 - p.y * 38, 8, 88);
  return `--gel-x:${left.toFixed(1)}%;--gel-y:${top.toFixed(1)}%;`;
}

function routesMarkup(city) {
  return city.routes.map((routeId) => {
    const to = CITY_BY_ID.get(routeId);
    if (!to) return '';
    const km = computeGreatCircleDistanceKm(city, to);
    return `<li class="gel-route" data-gel-route="${escapeHtml(to.id)}"><span><i class="gel-route-dot" aria-hidden="true"></i>${escapeHtml(city.name)} → ${escapeHtml(to.name)}</span><b>${Math.round(km).toLocaleString('en-US')} km</b></li>`;
  }).join('');
}

function globeMarkup(state) {
  const city = CITY_BY_ID.get(state.selectedCityId) || EARTH_CITY_BEACONS[0];
  const beacons = EARTH_CITY_BEACONS.map((entry) => {
    const selected = entry.id === city.id;
    const p = projectGlobePoint(latLonToVec3(entry.lat, entry.lon, 1), state.yaw, state.pitch);
    return `<button type="button" class="gel-beacon${selected ? ' is-selected' : ''}" data-gel-city="${escapeHtml(entry.id)}" data-visible="${p.visible ? 'true' : 'false'}" aria-pressed="${selected ? 'true' : 'false'}" aria-label="Select ${escapeHtml(entry.name)}" style="${beaconStyle(entry, state)}"><span class="gel-beacon-dot" aria-hidden="true"></span>${escapeHtml(entry.name)}</button>`;
  }).join('');

  const satelliteDots = ORBITAL_SATELLITES.length;

  return `
<div class="gel" data-gel-root data-aurora="${state.aurora ? 'true' : 'false'}" data-orbit="${state.orbit ? 'true' : 'false'}" data-selected-city="${escapeHtml(city.id)}">
  <div class="gel-head">
    <div>
      <span class="gel-kicker">Orbital Earth · Holographic Uplink</span>
      <h2 class="gel-title">Blood Aura <em>Earth Lab</em></h2>
      <p class="gel-sub">Six global hubs · great-circle flight arcs · polar aurora · ${satelliteDots} live orbital relays. Drag the globe to orbit.</p>
    </div>
    <div class="gel-head-actions">
      <button type="button" class="gel-toggle${state.aurora ? ' is-on' : ''}" data-gel-action="aurora" data-gel-aurora aria-pressed="${state.aurora ? 'true' : 'false'}">Aurora <b data-gel-aurora-state>${state.aurora ? 'ON' : 'OFF'}</b></button>
      <button type="button" class="gel-toggle${state.orbit ? ' is-on' : ''}" data-gel-action="orbit" data-gel-orbit aria-pressed="${state.orbit ? 'true' : 'false'}">Orbit <b data-gel-orbit-state>${state.orbit ? 'ON' : 'OFF'}</b></button>
      <a class="gel-launch" data-gel-launch href="${GLOBE_LAUNCH_URL}">Launch in Arcade →</a>
    </div>
  </div>

  <div class="gel-stage" data-gel-stage>
    <canvas class="gel-canvas" data-gel-canvas width="720" height="720" role="img" aria-label="Holographic Earth with glowing latitude and longitude rings, flight arcs and live satellite orbits"></canvas>
    <div class="gel-beacons" data-gel-beacons>${beacons}</div>
    <div class="gel-readout" data-gel-readout aria-live="polite">
      <span><b>${escapeHtml(city.name)}</b> · ${escapeHtml(city.utcOffsetLabel)} · ${city.routes.length} routes</span>
      <span class="gel-readout-dim">AURORA ${state.aurora ? 'ON' : 'OFF'} · ORBIT ${state.orbit ? 'ON' : 'OFF'} · ${satelliteDots} SATS</span>
    </div>
  </div>

  <div class="gel-footer">
    <section class="gel-panel" aria-label="Selected city uplink">
      <h3>Selected Hub</h3>
      <p class="gel-city-name" data-gel-city-name>${escapeHtml(city.name)}</p>
      <p class="gel-city-meta" data-gel-city-coords>${city.lat.toFixed(2)}° ${city.lat >= 0 ? 'N' : 'S'} · ${Math.abs(city.lon).toFixed(2)}° ${city.lon >= 0 ? 'E' : 'W'}</p>
      <p class="gel-city-meta" data-gel-utc>${escapeHtml(city.utcOffsetLabel)} · ${escapeHtml(city.country)} · ${city.routes.length} great-circle routes</p>
    </section>
    <section class="gel-panel" aria-label="Great-circle flight routes">
      <h3>Flight Routes from <span data-gel-routes-city>${escapeHtml(city.name)}</span></h3>
      <ul class="gel-routes" data-gel-routes>${routesMarkup(city)}</ul>
    </section>
  </div>
</div>`;
}

/* ── Canvas rendering ───────────────────────────────────────────────────── */

function drawGlobeFrame(ctx, width, height, state) {
  if (!ctx || typeof ctx !== 'object') return;
  const w = Math.max(1, finiteOr(width, 720));
  const h = Math.max(1, finiteOr(height, 720));
  const cx = w / 2;
  const cy = h / 2;
  const R = Math.min(w, h) * 0.37;
  const yaw = state.yaw;
  const pitch = state.pitch;
  const has = (name) => typeof ctx[name] === 'function';
  const call = (name, ...args) => {
    if (typeof ctx[name] === 'function') return ctx[name](...args);
    return undefined;
  };
  const setDash = (dash) => {
    if (has('setLineDash')) {
      try { ctx.setLineDash(dash); } catch { /* ignore */ }
    }
  };

  if (has('clearRect')) ctx.clearRect(0, 0, w, h);
  call('save');

  // Subtle obsidian glass backdrop with deterministic star field.
  if (has('createRadialGradient') && has('fillRect')) {
    const glow = ctx.createRadialGradient(cx, cy, R * 0.1, cx, cy, Math.max(w, h) * 0.68);
    if (glow && typeof glow.addColorStop === 'function') {
      glow.addColorStop(0, 'rgba(18, 32, 54, 0.85)');
      glow.addColorStop(0.55, 'rgba(8, 12, 22, 0.7)');
      glow.addColorStop(1, 'rgba(5, 5, 10, 1)');
      ctx.fillStyle = glow;
      ctx.fillRect(0, 0, w, h);
    }
  }
  if (has('beginPath') && has('arc')) {
    for (let i = 0; i < 48; i += 1) {
      const sx = ((Math.sin(i * 12.9898) * 43758.5453) % 1 + 1) % 1;
      const sy = ((Math.sin(i * 78.233 + 1.7) * 12543.123) % 1 + 1) % 1;
      ctx.fillStyle = i % 5 === 0 ? 'rgba(255, 46, 88, 0.5)' : 'rgba(160, 210, 255, 0.38)';
      ctx.beginPath();
      ctx.arc(sx * w, sy * h, i % 7 === 0 ? 1.4 : 0.8, 0, TAU);
      call('fill');
    }
  }

  // Earth sphere body.
  if (has('beginPath') && has('arc')) {
    ctx.beginPath();
    ctx.arc(cx, cy, R, 0, TAU);
    if (has('createRadialGradient')) {
      const body = ctx.createRadialGradient(cx - R * 0.32, cy - R * 0.34, R * 0.05, cx, cy, R);
      if (body && typeof body.addColorStop === 'function') {
        body.addColorStop(0, 'rgba(38, 74, 122, 0.92)');
        body.addColorStop(0.45, 'rgba(14, 28, 52, 0.96)');
        body.addColorStop(0.82, 'rgba(8, 12, 24, 0.98)');
        body.addColorStop(1, 'rgba(5, 5, 10, 1)');
        ctx.fillStyle = body;
      }
    } else {
      ctx.fillStyle = 'rgba(10, 18, 34, 0.96)';
    }
    call('fill');
    ctx.strokeStyle = 'rgba(56, 189, 248, 0.55)';
    ctx.lineWidth = 1.4;
    call('stroke');
  }

  const strokeRing = (pts, color, lineWidth, dash = [], shadow = null) => {
    if (!has('beginPath') || !has('moveTo') || !has('lineTo') || !has('stroke')) return;
    ctx.strokeStyle = color;
    ctx.lineWidth = lineWidth;
    ctx.shadowBlur = shadow ? shadow.blur : 0;
    ctx.shadowColor = shadow ? shadow.color : 'transparent';
    setDash(dash);
    ctx.beginPath();
    let pen = false;
    for (const pt of pts) {
      const q = projectGlobePoint(pt, yaw, pitch);
      if (q.visible) {
        const sx = cx + q.x * R;
        const sy = cy - q.y * R;
        if (!pen) {
          ctx.moveTo(sx, sy);
          pen = true;
        } else {
          ctx.lineTo(sx, sy);
        }
      } else {
        pen = false;
      }
    }
    call('stroke');
    ctx.shadowBlur = 0;
    setDash([]);
  };

  // Glowing latitude rings.
  for (let lat = -60; lat <= 60; lat += 30) {
    const pts = [];
    for (let lon = 0; lon <= 360; lon += 6) pts.push(latLonToVec3(lat, lon, 1));
    strokeRing(pts, lat === 0 ? 'rgba(56, 189, 248, 0.48)' : 'rgba(56, 189, 248, 0.24)', lat === 0 ? 1.3 : 0.9);
  }
  // Glowing longitude meridians.
  for (let lon = 0; lon < 360; lon += 30) {
    const pts = [];
    for (let lat = -90; lat <= 90; lat += 6) pts.push(latLonToVec3(lat, lon, 1));
    strokeRing(pts, 'rgba(255, 46, 88, 0.2)', 0.8);
  }

  // Polar aurora ribbons.
  if (state.aurora) {
    const drift = Math.sin((state.timeMs || 0) * 0.00035) * 4;
    for (const sign of [1, -1]) {
      for (const [latBase, alpha] of [[64, 0.5], [70, 0.72], [76, 0.45]]) {
        const pts = [];
        for (let lon = 0; lon <= 360; lon += 5) {
          const wave = Math.sin((lon * 3 + state.timeMs * 0.02) * DEG2RAD) * 2.2;
          pts.push(latLonToVec3(sign * (latBase + wave) + drift * 0.2, lon, 1.005));
        }
        strokeRing(
          pts,
          sign > 0 ? `rgba(56, 189, 248, ${alpha})` : `rgba(255, 46, 88, ${alpha})`,
          2.2,
          [],
          { blur: 14, color: sign > 0 ? 'rgba(56, 189, 248, 0.85)' : 'rgba(255, 46, 88, 0.8)' },
        );
      }
    }
  }

  // Great-circle flight arcs from the selected hub.
  const selected = CITY_BY_ID.get(state.selectedCityId) || EARTH_CITY_BEACONS[0];
  for (let routeIndex = 0; routeIndex < selected.routes.length; routeIndex += 1) {
    const dest = CITY_BY_ID.get(selected.routes[routeIndex]);
    if (!dest) continue;
    const arc = computeGreatCircleArc(selected, dest, 56, 1);
    const projected = arc.map((pt) => projectGlobePoint(pt, yaw, pitch));
    if (has('beginPath') && has('moveTo') && has('lineTo') && has('stroke')) {
      ctx.strokeStyle = routeIndex % 2 === 0 ? 'rgba(255, 46, 88, 0.78)' : 'rgba(56, 189, 248, 0.72)';
      ctx.lineWidth = 1.7;
      ctx.shadowBlur = 9;
      ctx.shadowColor = routeIndex % 2 === 0 ? 'rgba(255, 46, 88, 0.8)' : 'rgba(56, 189, 248, 0.8)';
      setDash([5, 6]);
      ctx.beginPath();
      let pen = false;
      for (const q of projected) {
        if (q.visible) {
          const sx = cx + q.x * R;
          const sy = cy - q.y * R;
          if (!pen) { ctx.moveTo(sx, sy); pen = true; } else ctx.lineTo(sx, sy);
        } else {
          pen = false;
        }
      }
      call('stroke');
      ctx.shadowBlur = 0;
      setDash([]);
    }
    // Moving flight pulse along the arc.
    if (state.orbit || !state.reducedMotion) {
      const progress = (((state.timeMs || 0) / 9000 + routeIndex * 0.31 + 0.15) % 1 + 1) % 1;
      const idx = Math.min(projected.length - 2, Math.floor(progress * (projected.length - 1)));
      const frac = progress * (projected.length - 1) - idx;
      const a = projected[idx];
      const b = projected[idx + 1];
      if (a && b && a.visible && b.visible) {
        const px = cx + (a.x + (b.x - a.x) * frac) * R;
        const py = cy - (a.y + (b.y - a.y) * frac) * R;
        if (has('beginPath') && has('arc') && has('fill')) {
          ctx.fillStyle = '#ffe6ea';
          ctx.shadowBlur = 12;
          ctx.shadowColor = '#ff2e58';
          ctx.beginPath();
          ctx.arc(px, py, 2.8, 0, TAU);
          ctx.fill();
          ctx.shadowBlur = 0;
        }
      }
    }
  }

  // Live satellite orbits and relay dots.
  for (let satIndex = 0; satIndex < ORBITAL_SATELLITES.length; satIndex += 1) {
    const sat = ORBITAL_SATELLITES[satIndex];
    const physicalRadius = 1 + finiteOr(sat.altitudeKm, 420) / EARTH_RADIUS_KM;
    const visualRadius = 1 + ((physicalRadius - 1) * 2.6);
    const orbitPts = [];
    for (let k = 0; k <= 72; k += 1) {
      orbitPts.push(orbitPoint(sat, (k / 72) * TAU, visualRadius));
    }
    strokeRing(orbitPts, sat.accent === GLOBE_CRIMSON ? 'rgba(255, 46, 88, 0.24)' : 'rgba(56, 189, 248, 0.24)', 0.8);
    const pos = computeSatellitePosition(sat, state.timeMs || 0);
    const visual = {
      x: pos.x * (visualRadius / pos.radius),
      y: pos.y * (visualRadius / pos.radius),
      z: pos.z * (visualRadius / pos.radius),
    };
    const q = projectGlobePoint(visual, yaw, pitch);
    if (q.z > -0.2 && has('beginPath') && has('arc') && has('fill')) {
      const sx = cx + q.x * R;
      const sy = cy - q.y * R;
      const alpha = q.visible ? 1 : 0.35;
      ctx.globalAlpha = alpha;
      ctx.fillStyle = sat.accent === GLOBE_CRIMSON ? GLOBE_CRIMSON : GLOBE_CYAN;
      ctx.shadowBlur = 10;
      ctx.shadowColor = ctx.fillStyle;
      ctx.beginPath();
      ctx.arc(sx, sy, satIndex % 3 === 0 ? 3.1 : 2.3, 0, TAU);
      ctx.fill();
      ctx.shadowBlur = 0;
      ctx.globalAlpha = 1;
    }
  }

  // City beacon glows + selected hub crosshair.
  for (const city of EARTH_CITY_BEACONS) {
    const q = projectGlobePoint(latLonToVec3(city.lat, city.lon, 1), yaw, pitch);
    if (!q.visible) continue;
    const sx = cx + q.x * R;
    const sy = cy - q.y * R;
    const isSelected = city.id === selected.id;
    if (has('beginPath') && has('arc') && has('fill')) {
      ctx.fillStyle = isSelected ? GLOBE_CRIMSON : GLOBE_CYAN;
      ctx.shadowBlur = isSelected ? 16 : 9;
      ctx.shadowColor = ctx.fillStyle;
      ctx.beginPath();
      ctx.arc(sx, sy, isSelected ? 4.2 : 2.6, 0, TAU);
      ctx.fill();
      if (isSelected && has('stroke')) {
        ctx.lineWidth = 1.1;
        ctx.strokeStyle = 'rgba(255, 46, 88, 0.75)';
        ctx.beginPath();
        ctx.arc(sx, sy, 9, 0, TAU);
        ctx.stroke();
      }
      ctx.shadowBlur = 0;
    }
  }

  call('restore');
}

/* ── Controller state ───────────────────────────────────────────────────── */

function createInitialState(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const initialCity = findCityBeacon(opts.selectedCityId ?? opts.cityId ?? opts.city) || EARTH_CITY_BEACONS[0];
  return {
    selectedCityId: initialCity.id,
    aurora: opts.aurora === undefined ? true : toBool(opts.aurora, true),
    orbit: opts.orbit === undefined ? true : toBool(opts.orbit, true),
    yaw: finiteOr(opts.yaw, 0.58),
    pitch: finiteOr(opts.pitch, -0.34),
    timeMs: Math.max(0, finiteOr(opts.timeMs, 0)),
  };
}

function buildGlobeState(state, reducedMotion = false, destroyed = false) {
  const selectedCity = CITY_BY_ID.get(state.selectedCityId) || EARTH_CITY_BEACONS[0];
  const routes = selectedCity.routes.map((routeId) => {
    const to = CITY_BY_ID.get(routeId);
    return {
      fromId: selectedCity.id,
      toId: routeId,
      from: selectedCity,
      to,
      toName: to ? to.name : routeId,
      distanceKm: to ? computeGreatCircleDistanceKm(selectedCity, to) : 0,
      arc: to ? computeGreatCircleArc(selectedCity, to, 48, 1) : [],
    };
  });
  const satellites = ORBITAL_SATELLITES.map((sat) => ({
    ...sat,
    position: computeSatellitePosition(sat, state.timeMs),
  }));
  return {
    selectedCityId: selectedCity.id,
    selectedCity,
    city: selectedCity,
    aurora: state.aurora,
    orbit: state.orbit,
    yaw: state.yaw,
    pitch: state.pitch,
    timeMs: state.timeMs,
    reducedMotion: Boolean(reducedMotion),
    destroyed: Boolean(destroyed),
    cities: EARTH_CITY_BEACONS,
    cityCount: EARTH_CITY_BEACONS.length,
    satellites,
    satelliteCount: satellites.length,
    routes,
    launchUrl: GLOBE_LAUNCH_URL,
  };
}

function resolveReducedMotion(doc, options) {
  if (options && typeof options.reducedMotion === 'boolean') return options.reducedMotion;
  const view = (doc && doc.defaultView) || (typeof window !== 'undefined' ? window : null);
  try {
    if (view && typeof view.matchMedia === 'function') {
      const query = view.matchMedia('(prefers-reduced-motion: reduce)');
      return Boolean(query && query.matches);
    }
  } catch {
    // ignore matchMedia failures in headless hosts
  }
  return false;
}

function attrOf(el, name) {
  if (!el) return null;
  if (typeof el.getAttribute === 'function') {
    try {
      const value = el.getAttribute(name);
      if (value !== null && value !== undefined) return String(value);
    } catch {
      // ignore
    }
  }
  if (el.dataset && typeof el.dataset === 'object' && name.startsWith('data-')) {
    const key = name.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
    if (el.dataset[key] !== undefined) return String(el.dataset[key]);
  }
  return null;
}

/* ── Mount / controller ─────────────────────────────────────────────────── */

function makeNoopController(options = {}) {
  const state = createInitialState(options);
  const reduced = resolveReducedMotion(null, options && typeof options === 'object' ? options : {});
  return {
    selectCity: () => null,
    setAurora: () => null,
    setOrbit: () => null,
    getState: () => buildGlobeState(state, reduced, false),
    destroy: () => {},
  };
}

/**
 * Mounts the interactive holographic Earth lab into `containerEl`.
 * Returns `{ selectCity, setAurora, setOrbit, getState, destroy }`.
 */
export function mountGlobeEarthLab(containerEl, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  let container = containerEl;
  if (typeof container === 'string') {
    const doc = typeof document !== 'undefined' ? document : null;
    container = doc && typeof doc.querySelector === 'function' ? doc.querySelector(container) : null;
  }
  if (!container || typeof container !== 'object') {
    return makeNoopController(opts);
  }

  const doc = container.ownerDocument || (typeof document !== 'undefined' ? document : null);
  const state = createInitialState(opts);
  const reducedMotion = resolveReducedMotion(doc, opts);

  if (doc) ensureGlobeEarthLabStyles(doc);

  const resolve = (selector) => {
    if (typeof container.querySelector !== 'function') return null;
    try {
      return container.querySelector(selector);
    } catch {
      return null;
    }
  };

  try {
    container.innerHTML = globeMarkup(state);
  } catch {
    return makeNoopController(opts);
  }

  const els = {
    root: resolve('[data-gel-root]'),
    stage: resolve('[data-gel-stage]'),
    canvas: resolve('[data-gel-canvas]'),
    readout: resolve('[data-gel-readout]'),
    cityName: resolve('[data-gel-city-name]'),
    cityCoords: resolve('[data-gel-city-coords]'),
    utc: resolve('[data-gel-utc]'),
    routes: resolve('[data-gel-routes]'),
    routesCity: resolve('[data-gel-routes-city]'),
    auroraBtn: resolve('[data-gel-action="aurora"]') || resolve('[data-gel-aurora]'),
    auroraBtnAlt: resolve('[data-gel-aurora]'),
    orbitBtn: resolve('[data-gel-action="orbit"]') || resolve('[data-gel-orbit]'),
    orbitBtnAlt: resolve('[data-gel-orbit]'),
    auroraState: resolve('[data-gel-aurora-state]'),
    orbitState: resolve('[data-gel-orbit-state]'),
  };

  let ctx = null;
  try {
    if (els.canvas && typeof els.canvas.getContext === 'function') {
      ctx = els.canvas.getContext('2d');
    }
  } catch {
    ctx = null;
  }

  const listeners = [];
  const boundClickElements = new Set();
  const listen = (el, type, handler) => {
    if (!el || typeof el.addEventListener !== 'function') return;
    el.addEventListener(type, handler);
    listeners.push({ el, type, handler });
  };

  let destroyed = false;
  let rafId = null;
  let intervalId = null;
  let cancelRaf = null;
  let lastTs = null;

  const setText = (el, text) => {
    if (el && 'textContent' in el) {
      try { el.textContent = text; } catch { /* ignore */ }
    }
  };
  const setHtml = (el, html) => {
    if (el && 'innerHTML' in el) {
      try { el.innerHTML = html; } catch { /* ignore */ }
    }
  };
  const setAttr = (el, name, value) => {
    if (el && typeof el.setAttribute === 'function') {
      try { el.setAttribute(name, String(value)); } catch { /* ignore */ }
    }
  };
  const setClass = (el, name, enabled) => {
    if (!el || !el.classList) return;
    try {
      if (enabled) {
        if (typeof el.classList.add === 'function') el.classList.add(name);
      } else if (typeof el.classList.remove === 'function') {
        el.classList.remove(name);
      }
    } catch {
      // ignore
    }
  };
  const setStyle = (el, prop, value) => {
    if (!el || !el.style || typeof el.style !== 'object') return;
    try {
      if (typeof el.style.setProperty === 'function') el.style.setProperty(prop, value);
      else el.style[prop] = value;
    } catch {
      // ignore
    }
  };

  function getCity() {
    return CITY_BY_ID.get(state.selectedCityId) || EARTH_CITY_BEACONS[0];
  }

  function paint() {
    if (destroyed) return;
    const width = els.canvas && Number.isFinite(Number(els.canvas.width)) ? Number(els.canvas.width) : 720;
    const height = els.canvas && Number.isFinite(Number(els.canvas.height)) ? Number(els.canvas.height) : 720;
    if (ctx) {
      try {
        drawGlobeFrame(ctx, width || 720, height || 720, { ...state, reducedMotion });
      } catch {
        // A partial/mock 2D context must never break the lab.
      }
    }
    for (const city of EARTH_CITY_BEACONS) {
      const beaconEl = resolve(`[data-gel-city="${city.id}"]`);
      if (!beaconEl) continue;
      const q = projectGlobePoint(latLonToVec3(city.lat, city.lon, 1), state.yaw, state.pitch);
      const left = clamp(50 + q.x * 38, 6, 94);
      const top = clamp(50 - q.y * 38, 8, 88);
      setStyle(beaconEl, 'left', `${left.toFixed(1)}%`);
      setStyle(beaconEl, 'top', `${top.toFixed(1)}%`);
      setAttr(beaconEl, 'data-visible', q.visible ? 'true' : 'false');
      setAttr(beaconEl, 'aria-pressed', city.id === state.selectedCityId ? 'true' : 'false');
      setClass(beaconEl, 'is-selected', city.id === state.selectedCityId);
    }
  }

  function render() {
    if (destroyed) return null;
    const city = getCity();
    const snapshot = buildGlobeState(state, reducedMotion, destroyed);

    setAttr(els.root, 'data-aurora', state.aurora ? 'true' : 'false');
    setAttr(els.root, 'data-orbit', state.orbit ? 'true' : 'false');
    setAttr(els.root, 'data-selected-city', city.id);

    for (const button of new Set([els.auroraBtn, els.auroraBtnAlt])) {
      if (!button) continue;
      setAttr(button, 'aria-pressed', state.aurora ? 'true' : 'false');
      setAttr(button, 'data-active', state.aurora ? 'true' : 'false');
      setClass(button, 'is-on', state.aurora);
    }
    for (const button of new Set([els.orbitBtn, els.orbitBtnAlt])) {
      if (!button) continue;
      setAttr(button, 'aria-pressed', state.orbit ? 'true' : 'false');
      setAttr(button, 'data-active', state.orbit ? 'true' : 'false');
      setClass(button, 'is-on', state.orbit);
    }
    setText(els.auroraState, state.aurora ? 'ON' : 'OFF');
    setText(els.orbitState, state.orbit ? 'ON' : 'OFF');

    setText(els.cityName, city.name);
    setText(
      els.cityCoords,
      `${city.lat.toFixed(2)}° ${city.lat >= 0 ? 'N' : 'S'} · ${Math.abs(city.lon).toFixed(2)}° ${city.lon >= 0 ? 'E' : 'W'}`,
    );
    setText(els.utc, `${city.utcOffsetLabel} · ${city.country} · ${city.routes.length} great-circle routes`);
    setText(els.routesCity, city.name);
    setHtml(els.routes, routesMarkup(city));
    setText(
      els.readout,
      `${city.name} · ${city.utcOffsetLabel} · ${city.routes.length} routes · AURORA ${state.aurora ? 'ON' : 'OFF'} · ORBIT ${state.orbit ? 'ON' : 'OFF'} · ${ORBITAL_SATELLITES.length} SATS`,
    );

    paint();
    return snapshot;
  }

  /* Public state-changing methods */

  function selectCity(cityId) {
    if (destroyed) return null;
    const city = findCityBeacon(cityId);
    if (!city) return null;
    state.selectedCityId = city.id;
    render();
    return city;
  }

  function setAurora(enabled) {
    if (destroyed) return null;
    state.aurora = toBool(enabled, state.aurora);
    render();
    return state.aurora;
  }

  function setOrbit(enabled) {
    if (destroyed) return null;
    state.orbit = toBool(enabled, state.orbit);
    render();
    return state.orbit;
  }

  function getState() {
    return buildGlobeState(state, reducedMotion, destroyed);
  }

  /* Animation loop (headless-safe; all handles cleared on destroy) */

  function stopLoop() {
    if (cancelRaf) {
      try { cancelRaf(); } catch { /* ignore */ }
      cancelRaf = null;
    }
    rafId = null;
    if (intervalId !== null) {
      clearInterval(intervalId);
      intervalId = null;
    }
    lastTs = null;
  }

  function advance(dtMs) {
    if (destroyed) return;
    const dt = clamp(finiteOr(dtMs, 16), 0, 120);
    state.timeMs += dt;
    if (state.orbit) {
      const next = state.yaw + dt * 0.00018;
      state.yaw = ((next + Math.PI) % TAU + TAU) % TAU - Math.PI;
    }
    paint();
  }

  function startLoop() {
    if (destroyed || reducedMotion || !ctx || rafId !== null || intervalId !== null) return;
    const view = (doc && doc.defaultView) || (typeof window !== 'undefined' ? window : null);
    if (view && typeof view.requestAnimationFrame === 'function' && typeof view.cancelAnimationFrame === 'function') {
      lastTs = null;
      const loop = (ts) => {
        if (destroyed) return;
        const now = finiteOr(ts, 0);
        const dt = lastTs === null ? 16 : clamp(now - lastTs, 0, 120);
        lastTs = now;
        advance(dt);
        if (destroyed) return;
        rafId = view.requestAnimationFrame(loop);
      };
      rafId = view.requestAnimationFrame(loop);
      cancelRaf = () => {
        if (rafId !== null) view.cancelAnimationFrame(rafId);
        rafId = null;
      };
    } else if (typeof setInterval === 'function') {
      intervalId = setInterval(() => {
        if (destroyed) return;
        advance(16);
      }, 33);
    }
  }

  /* Event wiring */

  const onContainerClick = (event) => {
    if (destroyed) return;
    const target = event && event.target;
    if (!target || typeof target.closest !== 'function') return;
    let cityEl = null;
    let actionEl = null;
    try {
      cityEl = target.closest('[data-gel-city]');
      actionEl = target.closest('[data-gel-action]');
    } catch {
      return;
    }
    if (cityEl) {
      const id = attrOf(cityEl, 'data-gel-city');
      if (id) selectCity(id);
      return;
    }
    if (actionEl) {
      const action = attrOf(actionEl, 'data-gel-action');
      if (action === 'aurora') setAurora(!state.aurora);
      else if (action === 'orbit') setOrbit(!state.orbit);
    }
  };
  listen(container, 'click', onContainerClick);

  const bindDirectClick = (el, handler) => {
    if (!el || boundClickElements.has(el)) return;
    boundClickElements.add(el);
    listen(el, 'click', (event) => {
      if (event && typeof event.stopPropagation === 'function') event.stopPropagation();
      handler(event);
    });
  };

  bindDirectClick(els.auroraBtn, () => setAurora(!state.aurora));
  if (els.auroraBtnAlt !== els.auroraBtn) {
    bindDirectClick(els.auroraBtnAlt, () => setAurora(!state.aurora));
  }
  bindDirectClick(els.orbitBtn, () => setOrbit(!state.orbit));
  if (els.orbitBtnAlt !== els.orbitBtn) {
    bindDirectClick(els.orbitBtnAlt, () => setOrbit(!state.orbit));
  }
  for (const city of EARTH_CITY_BEACONS) {
    const beaconEl = resolve(`[data-gel-city="${city.id}"]`);
    bindDirectClick(beaconEl, () => selectCity(city.id));
  }

  // Orbit drag on the stage (pointer events, guarded for headless hosts).
  let dragging = false;
  let lastX = 0;
  let lastY = 0;
  const onPointerDown = (event) => {
    if (destroyed || reducedMotion) return;
    dragging = true;
    lastX = finiteOr(event?.clientX, 0);
    lastY = finiteOr(event?.clientY, 0);
    setClass(els.stage, 'is-dragging', true);
    if (event && typeof event.preventDefault === 'function') event.preventDefault();
  };
  const onPointerMove = (event) => {
    if (destroyed || !dragging) return;
    const x = finiteOr(event?.clientX, lastX);
    const y = finiteOr(event?.clientY, lastY);
    const dx = x - lastX;
    const dy = y - lastY;
    lastX = x;
    lastY = y;
    state.yaw = ((state.yaw - dx * 0.008 + Math.PI) % TAU + TAU) % TAU - Math.PI;
    state.pitch = clamp(state.pitch + dy * 0.006, -1.35, 1.35);
    paint();
  };
  const onPointerUp = () => {
    if (!dragging) return;
    dragging = false;
    setClass(els.stage, 'is-dragging', false);
  };
  listen(els.stage, 'pointerdown', onPointerDown);
  listen(els.stage, 'pointermove', onPointerMove);
  listen(els.stage, 'pointerup', onPointerUp);
  listen(els.stage, 'pointercancel', onPointerUp);
  listen(els.stage, 'pointerleave', onPointerUp);

  function destroy() {
    if (destroyed) return;
    destroyed = true;
    stopLoop();
    for (const { el, type, handler } of listeners) {
      if (el && typeof el.removeEventListener === 'function') {
        try { el.removeEventListener(type, handler); } catch { /* ignore */ }
      }
    }
    listeners.length = 0;
    boundClickElements.clear();
    dragging = false;
    ctx = null;
    try {
      container.innerHTML = '';
    } catch {
      // ignore read-only hosts
    }
    setClass(container, 'gel-destroyed', true);
  }

  render();
  if (opts.animate !== false && opts.autoStart !== false && !reducedMotion) {
    startLoop();
  }

  return {
    selectCity,
    setAurora,
    setOrbit,
    getState,
    destroy,
  };
}

export default mountGlobeEarthLab;
