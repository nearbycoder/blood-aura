// Blood Aura — Live bxr.abi v1 WASM Runner & Obsidian Additive-Optics Canvas Renderer.
//
// Zero-dependency, standalone ES module usable from the browser and from Node tests.
// It instantiates the real compiled Blood 0.0.28 `site/xr/*.wasm` worlds with
// `WebAssembly.instantiate`, drives them through the exact `bxr.abi` v1 ABI
// (`bxr_boot`, `bxr_frame`, `bxr_mesh_info`, `bxr_copy_mesh`, `bxr_copy_materials`,
// `bxr_free`), parses the emitted draw records + instances, and projects them onto
// a pure `#000000` additive-optics Canvas 2D stage with wireframe + prism shading.
//
// No top-level DOM or window access happens at import time.

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. bxr.abi v1 constants (mirrored from site/xr/host/abi.js; no imports)
 * ───────────────────────────────────────────────────────────────────────────── */

const ABI_VERSION = 1;
const ABI_LABEL = 'bxr.abi v1';
const CFG_WORDS = 16;
const CFG_VERSION = 0;
const CFG_MAX_INSTANCES = 1;
const CFG_MAX_DRAWS = 2;
const CFG_MAX_EVENTS = 3;
const CFG_WANTS = 4;
const CFG_TARGET_HZ = 5;

const WANT_VR = 1;
const WANT_AR = 2;
const WANT_HANDS = 4;
const WANT_PLANES = 8;
const WANT_DEPTH = 16;
const WANT_LIGHT = 32;
const WANT_ANCHORS = 64;
const WANT_NO_MENU = 128;
const WANT_MENU_RIGHT = 256;
const WANT_RUN_ON = 512;

const IN_WORDS = 1024;
const IN_TIME = 0;
const IN_DT = 1;
const IN_VIEW_COUNT = 2;
const IN_MODE = 3;
const IN_DEVICE = 4;
const IN_REFRESH_HZ = 5;
const IN_BLEND = 6;
const IN_BEAT = 7;
const IN_HEAD = 8;
const IN_VIEWS = 16;
const VIEW_STRIDE = 32;
const IN_POINTERS = 544;
const IN_DESKTOP = 560;
const DESK_X = 0;
const DESK_Y = 1;
const DESK_BUTTONS = 2;

const MODE_FLAT = 0;
const MODE_VR = 1;
const MODE_AR = 2;
const BLEND_OPAQUE = 0;
const BLEND_ALPHA = 1;
const BLEND_ADDITIVE = 2;
const POINTER_NONE = 0;
const POINTER_LEFT = 2;
const DEVICE_UNKNOWN = 0;
const DEVICE_DESKTOP = 1;
const DEVICE_QUEST = 2;
const DEVICE_ANDROID_XR = 3;
const DEVICE_PHONE = 4;

const OUT_WORDS = 32;
const OUT_DRAWS = 0;
const OUT_INSTANCES = 1;
const OUT_EVENTS = 2;
const OUT_MESH_REV = 3;
const OUT_MESH_COUNT = 4;
const OUT_MATERIAL_REV = 5;
const OUT_MATERIAL_COUNT = 6;
const OUT_ENTITIES = 8;
const OUT_CULLED = 9;
const OUT_TRIANGLES = 10;
const OUT_POINTED = 12;
const OUT_STREAM_REV = 16;

const INSTANCE_STRIDE = 12;
const INST_POS = 0;
const INST_COLOR = 3;
const INST_ROT = 4;
const INST_SCALE = 8;
const INST_PARAM = 11;

const DRAW_STRIDE = 4;
const DRAW_MESH = 0;
const DRAW_MATERIAL = 1;
const DRAW_FIRST = 2;
const DRAW_COUNT = 3;

const MATERIAL_STRIDE = 16;
const MAX_MATERIALS = 128;
const MAT_SHADE = 0;
const MAT_FLAGS = 1;
const MAT_TEXTURE = 2;
const MAT_ROUGHNESS = 3;
const MAT_COLOR = 4;
const MAT_EMISSIVE = 8;
const MAT_METALLIC = 11;
const MAT_PARAMS = 12;

const ENV_WORDS = 96;
const ENV_SUN_DIR = 0;
const ENV_EXPOSURE = 3;
const ENV_SKY_TOP = 8;
const ENV_SKY_HORIZON = 12;
const ENV_SKY_GROUND = 16;

const VERTEX_STRIDE = 8;
const MESH_INFO_WORDS = 5;
const MESH_VERTEX_ROOM = 3;
const EVENT_STRIDE = 8;
const NO_BEAT = -1000.0;

const EVENT_SOUND = 1;
const EVENT_HAPTIC = 2;
const EVENT_NAVIGATE = 3;
const EVENT_EXIT = 4;
const EVENT_LOG = 5;

const MATF_BLEND = 1;
const MATF_ADDITIVE = 2;
const MATF_TWO_SIDED = 4;
const MATF_NO_DEPTH_WRITE = 8;

const TAU = Math.PI * 2;
const DEG_TO_RAD = Math.PI / 180;
const DEFAULT_FOV_DEG = 70;
const MAX_STORED_MESH_EDGES = 160;
const DIMMING_LUT = Object.freeze([1, 0.9, 0.8, 0.7, 0.6, 0.5]);
const HEX_BYTE = Object.freeze(Array.from({ length: 256 }, (_, value) => value.toString(16).padStart(2, '0')));

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. Catalog of all twelve compiled Blood XR WASM worlds
 * ───────────────────────────────────────────────────────────────────────────── */

function liveWorld(def) {
  return Object.freeze({
    id: def.id,
    title: def.title,
    targetHz: def.targetHz,
    category: def.category,
    accent: def.accent,
    defaultDimming: def.defaultDimming,
    wasmPath: def.wasmPath || `./xr/${def.id}.wasm`,
  });
}

/** All twelve compiled bxr.abi v1 worlds, frozen in launch order. */
export const LIVE_WASM_WORLDS = Object.freeze([
  liveWorld({ id: 'blood-aura', title: 'Blood Aura Stage', targetHz: 120, category: 'OS Stage', accent: '#ff2e58', defaultDimming: 2 }),
  liveWorld({ id: 'aura-pulse', title: 'Aura Pulse', targetHz: 120, category: 'Arcade', accent: '#2dffb3', defaultDimming: 4 }),
  liveWorld({ id: 'aura-cinema', title: 'Aura Cinema', targetHz: 90, category: 'Cinema', accent: '#ffb347', defaultDimming: 5 }),
  liveWorld({ id: 'aura-zen', title: 'Aura Zen', targetHz: 90, category: 'Meditation', accent: '#7dd3fc', defaultDimming: 1 }),
  liveWorld({ id: 'aura-solar', title: 'Aura Solar', targetHz: 120, category: 'Education', accent: '#f5c451', defaultDimming: 2 }),
  liveWorld({ id: 'aura-beats', title: 'Aura Beats', targetHz: 120, category: 'Music', accent: '#b06bff', defaultDimming: 3 }),
  liveWorld({ id: 'aura-whiteboard', title: 'Aura Whiteboard', targetHz: 120, category: 'Creative', accent: '#38bdf8', defaultDimming: 2 }),
  liveWorld({ id: 'aura-tabletop', title: 'Aura Tabletop', targetHz: 90, category: 'Tabletop', accent: '#ff8aa3', defaultDimming: 2 }),
  liveWorld({ id: 'aura-cyberdeck', title: 'Aura Cyber Deck', targetHz: 120, category: 'Telemetry', accent: '#22d3ee', defaultDimming: 4 }),
  liveWorld({ id: 'aura-earth', wasmPath: './xr/aura-earth.wasm', title: 'Aura Earth Globe', targetHz: 90, category: 'Education', accent: '#38bdf8', defaultDimming: 3 }),
  liveWorld({ id: 'aura-synth', wasmPath: './xr/aura-synth.wasm', title: 'Aura Synth Modular', targetHz: 120, category: 'Creative', accent: '#f472b6', defaultDimming: 4 }),
  liveWorld({ id: 'aura-studio3d', wasmPath: './xr/aura-studio3d.wasm', title: 'Aura Studio 3D', targetHz: 120, category: 'Creative', accent: '#fbbf24', defaultDimming: 3 }),
]);

export const LIVE_WASM_WORLD_IDS = Object.freeze(LIVE_WASM_WORLDS.map((world) => world.id));

export const LIVE_WASM_WORLD_BY_ID = Object.freeze(
  Object.fromEntries(LIVE_WASM_WORLDS.map((world) => [world.id, world])),
);

/** Approximate vertical stage center per world so every scene sits in the 70° FOV. */
const WORLD_CENTER_Y = Object.freeze({
  'blood-aura': 1.16,
  'aura-pulse': 0.2,
  'aura-cinema': 1.25,
  'aura-zen': 1.55,
  'aura-solar': 1.35,
  'aura-beats': 0.0,
  'aura-whiteboard': 0.72,
  'aura-tabletop': 0.95,
  'aura-cyberdeck': 0.0,
  'aura-earth': 1.35,
  'aura-synth': 1.05,
  'aura-studio3d': 1.0,
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. Small pure math / color helpers
 * ───────────────────────────────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const clamp01 = (value) => clamp(value, 0, 1);
const finiteOr = (value, fallback) => (Number.isFinite(value) ? value : fallback);

function nowMs() {
  if (typeof performance !== 'undefined' && typeof performance.now === 'function') return performance.now();
  return Date.now();
}

function roundTo(value, digits = 3) {
  const factor = 10 ** digits;
  const rounded = Math.round(value * factor) / factor;
  return rounded === 0 ? 0 : rounded;
}

function resolveMode(value, fallback = MODE_AR) {
  if (typeof value === 'number' && Number.isFinite(value)) return clamp(Math.trunc(value), 0, 2);
  if (typeof value === 'string') {
    const key = value.trim().toLowerCase();
    if (key === 'flat' || key === 'desktop' || key === '2d') return MODE_FLAT;
    if (key === 'vr' || key === 'immersive' || key === 'immersive-vr') return MODE_VR;
    if (key === 'ar' || key === 'xr' || key === 'additive' || key === 'immersive-ar') return MODE_AR;
  }
  return fallback;
}

function resolveBlend(value, fallback = BLEND_ADDITIVE) {
  if (typeof value === 'number' && Number.isFinite(value)) return clamp(Math.trunc(value), 0, 2);
  if (typeof value === 'string') {
    const key = value.trim().toLowerCase();
    if (key === 'opaque' || key === 'none') return BLEND_OPAQUE;
    if (key === 'alpha' || key === 'blend' || key === 'normal') return BLEND_ALPHA;
    if (key === 'additive' || key === 'add' || key === 'lighter') return BLEND_ADDITIVE;
  }
  return fallback;
}

function resolveDevice(value, fallback = DEVICE_ANDROID_XR) {
  if (typeof value === 'number' && Number.isFinite(value)) return clamp(Math.trunc(value), 0, 4);
  if (typeof value === 'string') {
    const key = value.trim().toLowerCase().replace(/[-\s]+/g, '_');
    if (key === 'unknown') return DEVICE_UNKNOWN;
    if (key === 'desktop' || key === 'pc') return DEVICE_DESKTOP;
    if (key === 'quest') return DEVICE_QUEST;
    if (key === 'android_xr' || key === 'aura' || key === 'xreal') return DEVICE_ANDROID_XR;
    if (key === 'phone') return DEVICE_PHONE;
  }
  return fallback;
}

/** Quaternion `x y z w` from yaw/pitch (same q = qYaw * qPitch convention as the host). */
function quatYawPitch(yaw, pitch, out = []) {
  const cy = Math.cos(yaw / 2);
  const sy = Math.sin(yaw / 2);
  const cp = Math.cos(pitch / 2);
  const sp = Math.sin(pitch / 2);
  out[0] = cy * sp;
  out[1] = sy * cp;
  out[2] = -sy * sp;
  out[3] = cy * cp;
  return out;
}

function normalizeQuat(quat, out = []) {
  const x = finiteOr(Number(quat?.[0]), 0);
  const y = finiteOr(Number(quat?.[1]), 0);
  const z = finiteOr(Number(quat?.[2]), 0);
  const w = finiteOr(Number(quat?.[3]), 1);
  const len = Math.hypot(x, y, z, w);
  if (quat?.length >= 4 && len > 1e-8) {
    out[0] = x / len;
    out[1] = y / len;
    out[2] = z / len;
    out[3] = w / len;
  } else {
    out[0] = out[1] = out[2] = 0;
    out[3] = 1;
  }
  return out;
}

function quatToMatrix(quat, out = []) {
  normalizeQuat(quat, out);
  const x = out[0], y = out[1], z = out[2], w = out[3];
  out[0] = 1 - 2 * (y * y + z * z);
  out[1] = 2 * (x * y - z * w);
  out[2] = 2 * (x * z + y * w);
  out[3] = 2 * (x * y + z * w);
  out[4] = 1 - 2 * (x * x + z * z);
  out[5] = 2 * (y * z - x * w);
  out[6] = 2 * (x * z - y * w);
  out[7] = 2 * (y * z + x * w);
  out[8] = 1 - 2 * (x * x + y * y);
  return out;
}

function writeQuatFromTo(out, fx, fy, fz, tx, ty, tz) {
  const dot = fx * tx + fy * ty + fz * tz;
  if (dot > 0.99999) {
    out[0] = 0;
    out[1] = 0;
    out[2] = 0;
    out[3] = 1;
    return out;
  }
  const cx = fy * tz - fz * ty;
  const cy = fz * tx - fx * tz;
  const cz = fx * ty - fy * tx;
  const cw = 1 + dot;
  const len = Math.hypot(cx, cy, cz, cw) || 1;
  out[0] = cx / len;
  out[1] = cy / len;
  out[2] = cz / len;
  out[3] = cw / len;
  return out;
}

/** Column-major OpenGL-style perspective, exactly like the Blood XR host's view buffer. */
function writePerspective(out, fovY, aspect, near, far) {
  const f = 1 / Math.tan(fovY / 2);
  out.fill(0);
  out[0] = f / aspect;
  out[5] = f;
  out[10] = (far + near) / (near - far);
  out[11] = -1;
  out[14] = (2 * far * near) / (near - far);
  return out;
}

/** Column-major view matrix from an eye position and quaternion. */
function writeView(out, eyeX, eyeY, eyeZ, quat) {
  const qx = quat[0];
  const qy = quat[1];
  const qz = quat[2];
  const qw = quat[3];
  const r00 = 1 - 2 * (qy * qy + qz * qz);
  const r01 = 2 * (qx * qy - qz * qw);
  const r02 = 2 * (qx * qz + qy * qw);
  const r10 = 2 * (qx * qy + qz * qw);
  const r11 = 1 - 2 * (qx * qx + qz * qz);
  const r12 = 2 * (qy * qz - qx * qw);
  const r20 = 2 * (qx * qz - qy * qw);
  const r21 = 2 * (qy * qz + qx * qw);
  const r22 = 1 - 2 * (qx * qx + qy * qy);
  out[0] = r00; out[1] = r10; out[2] = r20; out[3] = 0;
  out[4] = r01; out[5] = r11; out[6] = r21; out[7] = 0;
  out[8] = r02; out[9] = r12; out[10] = r22; out[11] = 0;
  out[12] = -(r00 * eyeX + r01 * eyeY + r02 * eyeZ);
  out[13] = -(r10 * eyeX + r11 * eyeY + r12 * eyeZ);
  out[14] = -(r20 * eyeX + r21 * eyeY + r22 * eyeZ);
  out[15] = 1;
  return out;
}

const CAMERA_PROJECTION = new Float32Array(16);
writePerspective(CAMERA_PROJECTION, DEFAULT_FOV_DEG * DEG_TO_RAD, 16 / 10, 0.05, 120);

const VIEW_SCRATCH_LEFT = new Float32Array(16);
const VIEW_SCRATCH_RIGHT = new Float32Array(16);
const QUAT_SCRATCH = new Float64Array(4);
const QUAT_MATRIX_SCRATCH = new Float64Array(9);
const POINTER_QUAT_SCRATCH = new Float64Array(4);

/**
 * Builds a reusable world -> screen projector that matches the WASM view matrix.
 * Camera lives at `(eyeX, eyeY, eyeZ)` and looks along -Z rotated by yaw then pitch.
 */
function buildProjector({
  width = 1280,
  height = 720,
  yaw = 0,
  pitch = 0,
  fovDeg = DEFAULT_FOV_DEG,
  eyeX = 0,
  eyeY = 0,
  eyeZ = 0,
  near = 0.05,
} = {}) {
  const safeW = Math.max(1, finiteOr(Number(width), 1280));
  const safeH = Math.max(1, finiteOr(Number(height), 720));
  const fov = clamp(finiteOr(Number(fovDeg), DEFAULT_FOV_DEG), 5, 170);
  const yawRad = finiteOr(Number(yaw), 0);
  const pitchRad = clamp(finiteOr(Number(pitch), 0), -Math.PI / 2 + 0.001, Math.PI / 2 - 0.001);
  const [qx, qy, qz, qw] = quatYawPitch(yawRad, pitchRad);
  const r00 = 1 - 2 * (qy * qy + qz * qz);
  const r01 = 2 * (qx * qy - qz * qw);
  const r02 = 2 * (qx * qz + qy * qw);
  const r10 = 2 * (qx * qy + qz * qw);
  const r11 = 1 - 2 * (qx * qx + qz * qz);
  const r12 = 2 * (qy * qz - qx * qw);
  const r20 = 2 * (qx * qz - qy * qw);
  const r21 = 2 * (qy * qz + qx * qw);
  const r22 = 1 - 2 * (qx * qx + qy * qy);
  const focal = (safeH / 2) / Math.tan((fov * DEG_TO_RAD) / 2);
  const cx = safeW / 2;
  const cy = safeH / 2;
  const ex = finiteOr(Number(eyeX), 0);
  const ey = finiteOr(Number(eyeY), 0);
  const ez = finiteOr(Number(eyeZ), 0);
  const nearPlane = finiteOr(Number(near), 0.05);

  return {
    width: safeW,
    height: safeH,
    focal,
    cx,
    cy,
    near: nearPlane,
    project(x, y, z) {
      const dx = x - ex;
      const dy = y - ey;
      const dz = z - ez;
      // right, up and back rows of the camera rotation (matching writeView).
      const viewX = r00 * dx + r10 * dy + r20 * dz;
      const viewY = r01 * dx + r11 * dy + r21 * dz;
      const viewZ = r02 * dx + r12 * dy + r22 * dz;
      const depth = -viewZ;
      if (!(depth > nearPlane)) return null;
      return {
        x: cx + (viewX * focal) / depth,
        y: cy - (viewY * focal) / depth,
        depth,
        pixelScale: focal / depth,
      };
    },
  };
}

/** Normalizes any accepted color form to `{ r, g, b, a, bytes, hex }`. */
function normalizeColor(input) {
  let r = 1;
  let g = 1;
  let b = 1;
  let a = 1;

  const fromArray = (arr) => {
    if (!arr || !arr.length) return;
    const raw = [Number(arr[0]), Number(arr[1]), Number(arr[2]), arr.length > 3 ? Number(arr[3]) : 255];
    const usesBytes = raw.slice(0, 3).some((v) => Number.isFinite(v) && v > 1);
    if (usesBytes) {
      r = finiteOr(raw[0], 255) / 255;
      g = finiteOr(raw[1], 255) / 255;
      b = finiteOr(raw[2], 255) / 255;
      a = raw.length > 3 ? finiteOr(raw[3], 255) / 255 : 1;
    } else {
      r = finiteOr(raw[0], 1);
      g = finiteOr(raw[1], 1);
      b = finiteOr(raw[2], 1);
      a = raw.length > 3 ? finiteOr(raw[3], 1) : 1;
    }
  };

  if (Array.isArray(input) || ArrayBuffer.isView(input)) {
    fromArray(input);
  } else if (typeof input === 'number' && Number.isFinite(input)) {
    const packed = input >>> 0;
    r = (packed & 255) / 255;
    g = ((packed >>> 8) & 255) / 255;
    b = ((packed >>> 16) & 255) / 255;
    a = ((packed >>> 24) & 255) / 255;
    if (packed <= 0xffffff && input <= 0xffffff && input > 0xffff) {
      // Could be an RGB packed integer without alpha.
      a = 1;
    }
  } else if (typeof input === 'string') {
    const hex = input.trim().replace(/^#/, '');
    if (/^[0-9a-f]{3}$/i.test(hex) || /^[0-9a-f]{4}$/i.test(hex)) {
      r = parseInt(hex[0] + hex[0], 16) / 255;
      g = parseInt(hex[1] + hex[1], 16) / 255;
      b = parseInt(hex[2] + hex[2], 16) / 255;
      a = hex.length === 4 ? parseInt(hex[3] + hex[3], 16) / 255 : 1;
    } else if (/^[0-9a-f]{6}$/i.test(hex) || /^[0-9a-f]{8}$/i.test(hex)) {
      r = parseInt(hex.slice(0, 2), 16) / 255;
      g = parseInt(hex.slice(2, 4), 16) / 255;
      b = parseInt(hex.slice(4, 6), 16) / 255;
      a = hex.length === 8 ? parseInt(hex.slice(6, 8), 16) / 255 : 1;
    }
  } else if (input && typeof input === 'object') {
    const usesBytes = [input.r, input.g, input.b].some((v) => Number.isFinite(Number(v)) && Number(v) > 1);
    const scale = usesBytes ? 255 : 1;
    r = finiteOr(Number(input.r), scale) / scale;
    g = finiteOr(Number(input.g), scale) / scale;
    b = finiteOr(Number(input.b), scale) / scale;
    a = input.a === undefined ? 1 : finiteOr(Number(input.a), scale) / scale;
  }

  r = clamp01(finiteOr(r, 1));
  g = clamp01(finiteOr(g, 1));
  b = clamp01(finiteOr(b, 1));
  a = clamp01(finiteOr(a, 1));
  const bytes = [Math.round(r * 255), Math.round(g * 255), Math.round(b * 255), Math.round(a * 255)];
  const hex = `#${bytes.slice(0, 3).map((v) => v.toString(16).padStart(2, '0')).join('')}`;
  return { r, g, b, a, bytes, hex };
}

function rgbaString(r, g, b, alpha) {
  const cr = clamp(Math.round(clamp01(r) * 255), 0, 255);
  const cg = clamp(Math.round(clamp01(g) * 255), 0, 255);
  const cb = clamp(Math.round(clamp01(b) * 255), 0, 255);
  const ca = clamp01(alpha);
  return `rgba(${cr}, ${cg}, ${cb}, ${roundTo(ca, 3)})`;
}

function hexToRgb(hex, fallback = [1, 1, 1]) {
  if (typeof hex !== 'string') return { r: fallback[0], g: fallback[1], b: fallback[2] };
  const parsed = normalizeColor(hex);
  return { r: parsed.r, g: parsed.g, b: parsed.b };
}

function readPosition(instance) {
  const pos = instance?.position ?? instance?.pos ?? instance?.worldPosition;
  if (pos && typeof pos === 'object') {
    return [finiteOr(Number(pos[0] ?? pos.x), 0), finiteOr(Number(pos[1] ?? pos.y), 0), finiteOr(Number(pos[2] ?? pos.z), -1)];
  }
  return [
    finiteOr(Number(instance?.worldX ?? instance?.x), 0),
    finiteOr(Number(instance?.worldY ?? instance?.y), 0),
    finiteOr(Number(instance?.worldZ ?? instance?.z), -1),
  ];
}

function readScale(instance) {
  const scale = instance?.scale ?? instance?.worldScale;
  if (typeof scale === 'number') return [finiteOr(scale, 1), finiteOr(scale, 1), finiteOr(scale, 1)];
  if (scale && typeof scale === 'object') {
    return [
      Math.abs(finiteOr(Number(scale[0] ?? scale.x), 1)),
      Math.abs(finiteOr(Number(scale[1] ?? scale.y), 1)),
      Math.abs(finiteOr(Number(scale[2] ?? scale.z), 1)),
    ];
  }
  return [1, 1, 1];
}

function readQuat(instance) {
  const rot = instance?.rotation ?? instance?.rot ?? instance?.quaternion;
  if (rot && typeof rot === 'object' && rot.length >= 4) {
    return normalizeQuat(rot);
  }
  return [0, 0, 0, 1];
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. Pure 3D -> 2D projection for WASM-emitted draw instances
 * ───────────────────────────────────────────────────────────────────────────── */

/**
 * Projects real WASM-emitted 3D instances onto a 2D stage.
 *
 * Pure math: the camera sits at the origin looking along -Z, orbited by `yaw`
 * (around Y) and `pitch` (around X), with a vertical field of view `fovDeg` and
 * a 16:10 default aspect derived from `width`/`height`. Results are depth-sorted
 * back-to-front (farthest first) for additive painter's-order Canvas 2D drawing.
 *
 * @param {Array<object>} instances
 * @param {{ width?: number, height?: number, yaw?: number, pitch?: number, fovDeg?: number }} [options]
 * @returns {Array<object>}
 */
export function projectBxrInstances(
  instances,
  { width, height, yaw, pitch, fovDeg = 70 } = {},
) {
  return projectInstancesInternal(instances, { width, height, yaw, pitch, fovDeg });
}

function projectInstancesInternal(instances, options = {}) {
  if (!instances || typeof instances.length === 'undefined') return [];
  const list = Array.isArray(instances) ? instances : Array.from(instances);
  const projector = buildProjector({
    width: finiteOr(Number(options.width), 1280),
    height: finiteOr(Number(options.height), 720),
    yaw: finiteOr(Number(options.yaw), 0),
    pitch: finiteOr(Number(options.pitch), 0),
    fovDeg: finiteOr(Number(options.fovDeg), DEFAULT_FOV_DEG),
    eyeX: options.eyeX ?? 0,
    eyeY: options.eyeY ?? 0,
    eyeZ: options.eyeZ ?? 0,
    near: options.near ?? 0.05,
  });
  const out = [];
  for (let i = 0; i < list.length; i += 1) {
    const instance = list[i];
    if (!instance || typeof instance !== 'object') continue;
    const [wx, wy, wz] = readPosition(instance);
    const projected = projector.project(wx, wy, wz);
    if (!projected) continue;
    const scale = readScale(instance);
    const maxScale = Math.max(scale[0], scale[1], scale[2]);
    const radius = clamp(maxScale * projected.pixelScale * 0.62, 1, 220);
    const color = normalizeColor(instance.color ?? instance.colorBytes ?? instance.rgba ?? instance.colorPacked ?? instance.packedColor);
    const visible = (
      projected.x + radius >= 0
      && projected.x - radius <= projector.width
      && projected.y + radius >= 0
      && projected.y - radius <= projector.height
    );
    out.push({
      ...instance,
      index: instance.index ?? i,
      position: [wx, wy, wz],
      rotation: readQuat(instance),
      scale,
      color: [color.r, color.g, color.b, color.a],
      colorHex: color.hex,
      alpha: color.a,
      worldX: wx,
      worldY: wy,
      worldZ: wz,
      x: projected.x,
      y: projected.y,
      screenX: projected.x,
      screenY: projected.y,
      depth: projected.depth,
      z: projected.depth,
      pixelScale: projected.pixelScale,
      radius,
      size: radius,
      visible,
    });
  }
  out.sort((a, b) => (b.depth - a.depth) || ((a.index ?? 0) - (b.index ?? 0)));
  for (let i = 0; i < out.length; i += 1) out[i].order = i;
  return out;
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 5. BloodXrWasmSession — real bxr.abi v1 WASM runtime
 * ───────────────────────────────────────────────────────────────────────────── */

function parseConfigFlags(wants, mode, blend, device, targetHz, viewCount) {
  const additive = blend === BLEND_ADDITIVE || mode === MODE_AR;
  return Object.freeze({
    version: ABI_VERSION,
    wants,
    additive,
    additiveOptics: additive,
    vr: (wants & WANT_VR) !== 0,
    ar: (wants & WANT_AR) !== 0,
    hands: (wants & WANT_HANDS) !== 0,
    planes: (wants & WANT_PLANES) !== 0,
    depth: (wants & WANT_DEPTH) !== 0,
    light: (wants & WANT_LIGHT) !== 0,
    anchors: (wants & WANT_ANCHORS) !== 0,
    noMenu: (wants & WANT_NO_MENU) !== 0,
    menuRight: (wants & WANT_MENU_RIGHT) !== 0,
    runOn: (wants & WANT_RUN_ON) !== 0,
    mode,
    blend,
    device,
    targetHz,
    viewCount,
  });
}

function parseMaterialTable(floats, count) {
  const materials = [];
  for (let i = 0; i < count; i += 1) {
    const base = i * MATERIAL_STRIDE;
    const flags = floats[base + MAT_FLAGS] >>> 0;
    const shade = floats[base + MAT_SHADE] >>> 0;
    materials.push({
      index: i,
      shade,
      flags,
      additive: (flags & MATF_ADDITIVE) !== 0 || shade === 2,
      blend: (flags & MATF_BLEND) !== 0,
      twoSided: (flags & MATF_TWO_SIDED) !== 0,
      noDepthWrite: (flags & MATF_NO_DEPTH_WRITE) !== 0,
      texture: floats[base + MAT_TEXTURE] >>> 0,
      roughness: finiteOr(floats[base + MAT_ROUGHNESS], 0.8),
      color: [floats[base + MAT_COLOR], floats[base + MAT_COLOR + 1], floats[base + MAT_COLOR + 2]],
      emissive: [floats[base + MAT_EMISSIVE], floats[base + MAT_EMISSIVE + 1], floats[base + MAT_EMISSIVE + 2]],
      metallic: finiteOr(floats[base + MAT_METALLIC], 0),
      params: [
        floats[base + MAT_PARAMS],
        floats[base + MAT_PARAMS + 1],
        floats[base + MAT_PARAMS + 2],
        floats[base + MAT_PARAMS + 3],
      ],
    });
  }
  return materials;
}

function parseMeshCopy(vertices, indices, meta) {
  const vertexCount = meta.vertexCount;
  const indexCount = meta.indexCount;
  const stride = VERTEX_STRIDE;
  const min = [Infinity, Infinity, Infinity];
  const max = [-Infinity, -Infinity, -Infinity];
  for (let i = 0; i < vertexCount; i += 1) {
    const base = i * stride;
    for (let k = 0; k < 3; k += 1) {
      const value = finiteOr(vertices[base + k], 0);
      if (value < min[k]) min[k] = value;
      if (value > max[k]) max[k] = value;
    }
  }
  if (!vertexCount) {
    min[0] = min[1] = min[2] = 0;
    max[0] = max[1] = max[2] = 0;
  }
  const center = [(min[0] + max[0]) / 2, (min[1] + max[1]) / 2, (min[2] + max[2]) / 2];
  const radius = Math.hypot(max[0] - center[0], max[1] - center[1], max[2] - center[2]);

  // Sample unique triangle edges for the live wireframe stage.
  const edgePairs = [];
  const seen = new Set();
  const edgeLimit = MAX_STORED_MESH_EDGES;
  const triLimit = Math.floor(indexCount / 3);
  for (let t = 0; t < triLimit && edgePairs.length < edgeLimit * 2; t += 1) {
    const i0 = indices[t * 3];
    const i1 = indices[t * 3 + 1];
    const i2 = indices[t * 3 + 2];
    if (i0 >= vertexCount || i1 >= vertexCount || i2 >= vertexCount) continue;
    const tri = [i0, i1, i2];
    for (let e = 0; e < 3 && edgePairs.length < edgeLimit * 2; e += 1) {
      const a = tri[e];
      const b = tri[(e + 1) % 3];
      if (a === b) continue;
      const lo = a < b ? a : b;
      const hi = a < b ? b : a;
      const key = lo * 1000003 + hi;
      if (seen.has(key)) continue;
      seen.add(key);
      edgePairs.push(lo, hi);
    }
  }

  return {
    id: meta.id,
    vertexCount,
    indexCount,
    revision: meta.revision,
    vertexRoom: meta.vertexRoom,
    indexRoom: meta.indexRoom,
    vertices,
    indices,
    edges: new Uint32Array(edgePairs),
    bounds: { min, max, center, radius },
    triangles: triLimit,
    streamed: meta.vertexRoom > 0,
  };
}

/** In-memory compiled WebAssembly.Module cache keyed by world wasmPath. */
const COMPILED_WASM_MODULE_CACHE = new Map();

async function compileWasmModule(source) {
  if (typeof WebAssembly.compile === 'function') return WebAssembly.compile(source);
  return new WebAssembly.Module(source);
}

/**
 * One live `bxr.abi` v1 Blood XR world running in linear WebAssembly memory.
 * No DOM, no WebXR, no GPU dependencies — works identically in browser and Node.
 */
export class BloodXrWasmSession {
  constructor() {
    this.e = null;
    this.exports = null;
    this.instance = null;
    this.module = null;
    this.h = null;
    this.abiVersion = ABI_VERSION;
    this.version = ABI_VERSION;
    this.disposed = false;
    this.frameCount = 0;
    this.framesStepped = 0;
    this.timeSec = 0;
    this.targetHz = 120;
    this.maxInstances = 0;
    this.maxDraws = 0;
    this.maxEvents = 0;
    this.wants = 0;
    this.meshCount = 0;
    this.materialCount = 0;
    this.meshes = [];
    this.materials = [];
    this.clearColor = [0, 0, 0, 1];
    this.flags = null;
    this.config = null;
    this.memoryPages = 0;
    this.initialPages = 0;
    this.baselinePages = 0;
    this.maxMemoryPages = 0;
    this.memoryGrowthPages = 0;
    this.frameGrowthPages = 0;
    this.zeroMemoryGrowth = true;
    this.lastFrameUs = 0;
    this.maxFrameUs = 0;
    this.totalFrameUs = 0;
    this.meanFrameUs = 0;
    this.lastFrame = null;
    this.lastInstances = [];
    this.bootFrame = null;
    this.size = null;
    this.at = null;
    this._buffer = null;
  }

  /** Shared in-memory compiled module cache keyed by wasmPath. */
  static get moduleCache() {
    return COMPILED_WASM_MODULE_CACHE;
  }

  /** Looks up a previously compiled WebAssembly.Module by wasmPath. */
  static getCachedModule(wasmPath) {
    if (typeof wasmPath !== 'string' || !wasmPath) return null;
    return COMPILED_WASM_MODULE_CACHE.get(wasmPath) || null;
  }

  /** Stores a compiled WebAssembly.Module under wasmPath for reuse. */
  static cacheModule(wasmPath, module) {
    if (typeof wasmPath !== 'string' || !wasmPath) return null;
    if (typeof WebAssembly === 'undefined' || typeof WebAssembly.Module !== 'function') return null;
    if (!(module instanceof WebAssembly.Module)) return null;
    COMPILED_WASM_MODULE_CACHE.set(wasmPath, module);
    return module;
  }

  /** Clears one wasmPath (or the whole cache when omitted). */
  static clearModuleCache(wasmPath) {
    if (wasmPath === undefined) {
      COMPILED_WASM_MODULE_CACHE.clear();
      return true;
    }
    return COMPILED_WASM_MODULE_CACHE.delete(wasmPath);
  }

  /** Compiles raw WASM bytes to a reusable WebAssembly.Module. */
  static async compileModule(bytes) {
    if (typeof WebAssembly === 'undefined') {
      throw new Error('BloodXrWasmSession: WebAssembly is not available in this environment');
    }
    if (bytes === null || bytes === undefined) {
      throw new Error('BloodXrWasmSession: compileModule requires WASM bytes');
    }
    if (typeof WebAssembly.Module === 'function' && bytes instanceof WebAssembly.Module) return bytes;
    let source = bytes;
    if (ArrayBuffer.isView(source)) {
      source = new Uint8Array(source.buffer, source.byteOffset, source.byteLength);
    }
    try {
      return await compileWasmModule(source);
    } catch (error) {
      throw new Error(`BloodXrWasmSession: failed to instantiate bxr.abi v1 module: ${error.message}`, { cause: error });
    }
  }

  /**
   * Instantiates real Blood 0.0.28 WASM bytes, calls `bxr_boot`, validates ABI
   * version 1, allocates the exact ABI buffers, runs one boot frame to populate
   * the revision counters, then extracts meshes and materials.
   */
  static async loadFromBytes(bytes, config = {}) {
    if (typeof WebAssembly === 'undefined') {
      throw new Error('BloodXrWasmSession: WebAssembly is not available in this environment');
    }
    const cfg = config && typeof config === 'object' ? config : {};
    const cacheKey = typeof cfg.wasmPath === 'string' && cfg.wasmPath ? cfg.wasmPath : null;
    const isModule = typeof WebAssembly.Module === 'function' && bytes instanceof WebAssembly.Module;
    const cachedModule = cacheKey && !isModule ? COMPILED_WASM_MODULE_CACHE.get(cacheKey) || null : null;
    if (bytes === null || bytes === undefined) {
      throw new Error('BloodXrWasmSession: loadFromBytes requires WASM bytes');
    }
    let instance;
    let module = null;
    try {
      if (isModule) {
        module = bytes;
      } else if (cachedModule) {
        module = cachedModule;
      } else {
        let source = bytes;
        if (ArrayBuffer.isView(source)) {
          source = new Uint8Array(source.buffer, source.byteOffset, source.byteLength);
        }
        module = await compileWasmModule(source);
        if (cacheKey) COMPILED_WASM_MODULE_CACHE.set(cacheKey, module);
      }
      if (cacheKey) {
        if (!(module instanceof WebAssembly.Module)) {
          throw new Error('compiled module was not a WebAssembly.Module');
        }
        if (!COMPILED_WASM_MODULE_CACHE.has(cacheKey)) COMPILED_WASM_MODULE_CACHE.set(cacheKey, module);
      }
      instance = await WebAssembly.instantiate(module, {});
    } catch (error) {
      throw new Error(`BloodXrWasmSession: failed to instantiate bxr.abi v1 module: ${error.message}`, { cause: error });
    }
    const session = new BloodXrWasmSession();
    session.instance = instance;
    session.module = module;
    try {
      await session.#boot(instance.exports, config || {});
    } catch (error) {
      session.dispose();
      throw error;
    }
    return session;
  }

  async #boot(e, config) {
    const required = ['bxr_boot', 'bxr_frame', 'bxr_mesh_info', 'bxr_copy_mesh', 'bxr_copy_materials', 'bxr_free', 'blood_alloc', 'blood_free', 'memory'];
    for (const name of required) {
      if (!(name in e)) {
        throw new Error(`BloodXrWasmSession: module is missing required bxr.abi v1 export "${name}"`);
      }
    }
    this.e = e;
    this.exports = e;
    if (typeof e.__wasm_call_ctors === 'function') e.__wasm_call_ctors();

    const alloc = (words) => {
      const ptr = e.blood_alloc(words * 4, 16) >>> 0;
      if (!ptr) throw new Error(`BloodXrWasmSession: out of WASM memory allocating ${words * 4} bytes`);
      return ptr;
    };

    const cfgAt = alloc(CFG_WORDS);
    const h = e.bxr_boot(cfgAt, CFG_WORDS);
    this.h = h;
    const cfg = new Uint32Array(e.memory.buffer, cfgAt, CFG_WORDS).slice();
    try {
      e.blood_free(cfgAt, CFG_WORDS * 4);
    } catch { /* boot config scratch can be reclaimed by the engine */ }

    const version = cfg[CFG_VERSION] >>> 0;
    if (version !== ABI_VERSION) {
      throw new Error(`BloodXrWasmSession: bxr.abi version mismatch — module speaks ${version}, host expects ${ABI_VERSION}`);
    }

    const maxInstances = cfg[CFG_MAX_INSTANCES] >>> 0;
    const maxDraws = cfg[CFG_MAX_DRAWS] >>> 0;
    const maxEvents = cfg[CFG_MAX_EVENTS] >>> 0;
    const wants = cfg[CFG_WANTS] >>> 0;
    const cfgTargetHz = cfg[CFG_TARGET_HZ] >>> 0;
    if (!maxInstances || !maxDraws) {
      throw new Error(`BloodXrWasmSession: invalid bxr_boot config (instances=${maxInstances}, draws=${maxDraws})`);
    }

    this.maxInstances = maxInstances;
    this.maxDraws = maxDraws;
    this.maxEvents = maxEvents;
    this.wants = wants;
    this.cfgTargetHz = cfgTargetHz > 0 ? cfgTargetHz : 120;
    const requestedTargetHz = Number(config.targetHz);
    this.targetHz = Number.isFinite(requestedTargetHz) && requestedTargetHz > 0
      ? Math.round(requestedTargetHz)
      : this.cfgTargetHz;

    const mode = resolveMode(config.mode, MODE_AR);
    const blend = resolveBlend(config.blend, mode === MODE_AR ? BLEND_ADDITIVE : BLEND_ALPHA);
    const device = resolveDevice(config.device, DEVICE_ANDROID_XR);
    const viewCount = clamp(Math.trunc(finiteOr(Number(config.viewCount), 1)), 1, 2);

    this.mode = mode;
    this.blend = blend;
    this.device = device;
    this.viewCount = viewCount;
    this.defaultYaw = finiteOr(Number(config.yaw), 0);
    this.defaultPitch = finiteOr(Number(config.pitch), 0);
    this.defaultEye = [
      finiteOr(Number(config.eyeX), 0),
      finiteOr(Number(config.eyeY), 1.6),
      finiteOr(Number(config.eyeZ), 0),
    ];

    this.size = {
      input: IN_WORDS,
      out: OUT_WORDS,
      inst: maxInstances * INSTANCE_STRIDE,
      draws: maxDraws * DRAW_STRIDE,
      events: maxEvents * EVENT_STRIDE,
      env: ENV_WORDS,
      materials: MAX_MATERIALS * MATERIAL_STRIDE,
      scratch: 1024,
    };
    this.at = {};
    for (const key of Object.keys(this.size)) this.at[key] = alloc(this.size[key]);
    for (const key of Object.keys(this.size)) {
      new Uint8Array(e.memory.buffer, this.at[key], this.size[key] * 4).fill(0);
    }
    this._buffer = null;
    this.#refreshViews();

    // One boot frame establishes mesh/material revision counts and environment.
    this.#writeInput({
      dt: 1 / this.targetHz,
      timeSec: 0,
      pointerX: 0.5,
      pointerY: 0.5,
      pointerDown: false,
      mode,
      blend,
      device,
      yaw: this.defaultYaw,
      pitch: this.defaultPitch,
      eyeX: this.defaultEye[0],
      eyeY: this.defaultEye[1],
      eyeZ: this.defaultEye[2],
      beat: NO_BEAT,
      viewCount,
    });
    const bootStart = nowMs();
    e.bxr_frame(
      this.h,
      this.at.input, this.size.input,
      this.at.out, this.size.out,
      this.at.inst, this.size.inst,
      this.at.draws, this.size.draws,
      this.at.events, this.size.events,
      this.at.env, this.size.env,
    );
    const bootElapsedUs = Math.max(0, (nowMs() - bootStart) * 1000);
    this.#refreshViews();

    const bootOut = this.out;
    this.meshCount = bootOut[OUT_MESH_COUNT] >>> 0;
    this.materialCount = Math.min(bootOut[OUT_MATERIAL_COUNT] >>> 0, MAX_MATERIALS);
    this.meshRevision = bootOut[OUT_MESH_REV] >>> 0;
    this.materialRevision = bootOut[OUT_MATERIAL_REV] >>> 0;
    this.streamRevision = bootOut[OUT_STREAM_REV] >>> 0;

    // Copy the material table.
    e.bxr_copy_materials(this.h, this.at.materials, this.size.materials);
    this.#refreshViews();
    const materialFloats = new Float32Array(this.materialsView);
    this.materials = parseMaterialTable(materialFloats, this.materialCount);
    this.materialTable = materialFloats;

    // Extract every mesh geometry through bxr_mesh_info + bxr_copy_mesh.
    const meshes = [];
    for (let id = 0; id < this.meshCount; id += 1) {
      this.#refreshViews();
      this.scratch[MESH_VERTEX_ROOM] = 0;
      e.bxr_mesh_info(this.h, id, this.at.scratch, MESH_INFO_WORDS);
      this.#refreshViews();
      const vertexCount = this.scratch[0] >>> 0;
      const indexCount = this.scratch[1] >>> 0;
      const revision = this.scratch[2] >>> 0;
      const vertexRoom = this.scratch[3] >>> 0;
      const indexRoom = this.scratch[4] >>> 0;
      if (!indexCount || !vertexCount) {
        meshes[id] = parseMeshCopy(new Float32Array(0), new Uint32Array(0), {
          id, vertexCount: 0, indexCount: 0, revision, vertexRoom, indexRoom,
        });
        continue;
      }
      const vertexWords = vertexCount * VERTEX_STRIDE;
      const vertexPtr = alloc(vertexWords);
      const indexPtr = alloc(indexCount);
      e.bxr_copy_mesh(this.h, id, vertexPtr, vertexWords, indexPtr, indexCount);
      this.#refreshViews();
      const vertices = new Float32Array(e.memory.buffer, vertexPtr, vertexWords).slice();
      const indices = new Uint32Array(e.memory.buffer, indexPtr, indexCount).slice();
      try {
        e.blood_free(vertexPtr, vertexWords * 4);
        e.blood_free(indexPtr, indexCount * 4);
      } catch { /* temp mesh buffers stay with the instance if the allocator refuses */ }
      meshes[id] = parseMeshCopy(vertices, indices, {
        id, vertexCount, indexCount, revision, vertexRoom, indexRoom,
      });
    }
    this.meshes = meshes;

    // Environment / clear color + flags from the boot frame.
    const env = this.env;
    const skyTop = [
      finiteOr(env[ENV_SKY_TOP], 0),
      finiteOr(env[ENV_SKY_TOP + 1], 0),
      finiteOr(env[ENV_SKY_TOP + 2], 0),
    ];
    const additive = blend === BLEND_ADDITIVE || mode === MODE_AR;
    this.clearColor = additive ? [0, 0, 0, 1] : [
      clamp01(skyTop[0]),
      clamp01(skyTop[1]),
      clamp01(skyTop[2]),
      1,
    ];
    this.clearColorHex = '#000000';
    this.flags = parseConfigFlags(wants, mode, blend, device, this.targetHz, viewCount);
    this.config = Object.freeze({
      abiVersion: ABI_VERSION,
      version: ABI_VERSION,
      maxInstances: this.maxInstances,
      maxDraws: this.maxDraws,
      maxEvents: this.maxEvents,
      wants: this.wants,
      targetHz: this.targetHz,
      abiTargetHz: this.cfgTargetHz,
      meshCount: this.meshCount,
      materialCount: this.materialCount,
      clearColor: Object.freeze([...this.clearColor]),
      clearColorHex: this.clearColorHex,
      flags: this.flags,
      mode,
      blend,
      device,
      viewCount,
    });

    // Baseline after all load-time allocations and mesh extraction.
    const pages = e.memory.buffer.byteLength / 65536;
    this.initialPages = pages;
    this.baselinePages = pages;
    this.memoryPages = pages;
    this.maxMemoryPages = pages;
    this.memoryGrowthPages = 0;
    this.frameGrowthPages = 0;
    this.zeroMemoryGrowth = true;

    // Parse the boot frame into a usable initial draw list.
    const bootFrame = this.#parseFrame({ elapsedUs: bootElapsedUs, timeSec: 0, dt: 1 / this.targetHz, mode, pointerX: 0.5, pointerY: 0.5, pointerDown: false, isBoot: true });
    this.bootFrame = bootFrame;
    this.lastFrame = bootFrame;
    this.lastInstances = bootFrame.instances;
    this.lastFrameUs = bootFrame.frameUs;
  }

  #refreshViews() {
    const buffer = this.e.memory.buffer;
    if (buffer === this._buffer) return;
    this._buffer = buffer;
    const { at, size } = this;
    this.input = new Float32Array(buffer, at.input, size.input);
    this.inst = new Float32Array(buffer, at.inst, size.inst);
    this.instU32 = new Uint32Array(buffer, at.inst, size.inst);
    this.env = new Float32Array(buffer, at.env, size.env);
    this.materialsView = new Float32Array(buffer, at.materials, size.materials);
    this.out = new Uint32Array(buffer, at.out, size.out);
    this.draws = new Uint32Array(buffer, at.draws, size.draws);
    this.events = new Uint32Array(buffer, at.events, size.events);
    this.scratch = new Uint32Array(buffer, at.scratch, size.scratch);
  }

  #writeInput({
    dt,
    timeSec,
    pointerX,
    pointerY,
    pointerDown,
    mode,
    blend,
    device,
    yaw,
    pitch,
    eyeX,
    eyeY,
    eyeZ,
    beat,
    viewCount,
  }) {
    this.#refreshViews();
    const input = this.input;
    // Worlds and hosts share writable memory. Clear unused hand joints,
    // button flags and reserved words before publishing the next input.
    input.fill(0);
    input[IN_TIME] = finiteOr(timeSec, 0);
    input[IN_DT] = finiteOr(dt, 1 / this.targetHz);
    input[IN_VIEW_COUNT] = viewCount;
    input[IN_MODE] = mode;
    input[IN_DEVICE] = device;
    input[IN_REFRESH_HZ] = this.targetHz;
    input[IN_BLEND] = blend;
    input[IN_BEAT] = finiteOr(beat, NO_BEAT);

    const ex = finiteOr(eyeX, 0);
    const ey = finiteOr(eyeY, 1.6);
    const ez = finiteOr(eyeZ, 0);
    const quat = quatYawPitch(finiteOr(yaw, 0), finiteOr(pitch, 0), QUAT_SCRATCH);
    input[IN_HEAD] = ex;
    input[IN_HEAD + 1] = ey;
    input[IN_HEAD + 2] = ez;
    input[IN_HEAD + 3] = quat[0];
    input[IN_HEAD + 4] = quat[1];
    input[IN_HEAD + 5] = quat[2];
    input[IN_HEAD + 6] = quat[3];

    writeView(VIEW_SCRATCH_LEFT, ex, ey, ez, quat);
    input.set(VIEW_SCRATCH_LEFT, IN_VIEWS);
    input.set(CAMERA_PROJECTION, IN_VIEWS + 16);
    writeView(VIEW_SCRATCH_RIGHT, ex + 0.032, ey, ez, quat);
    input.set(VIEW_SCRATCH_RIGHT, IN_VIEWS + VIEW_STRIDE);
    input.set(CAMERA_PROJECTION, IN_VIEWS + VIEW_STRIDE + 16);

    // Desktop cursor (NDC -1..1), buttons, and transient pointer for clicks.
    const px = clamp01(finiteOr(pointerX, 0.5));
    const py = clamp01(finiteOr(pointerY, 0.5));
    const ndcX = px * 2 - 1;
    const ndcY = 1 - py * 2;
    const desk = IN_DESKTOP;
    input[desk + DESK_X] = ndcX;
    input[desk + DESK_Y] = ndcY;
    input[desk + DESK_BUTTONS] = pointerDown ? 1 : 0;

    // Pointer ray pose: use the projection's half-view to build a world ray.
    const projF = CAMERA_PROJECTION[5] || 1.4;
    const aspect = 16 / 10;
    const halfWide = (ndcX * aspect) / projF;
    const halfHigh = ndcY / projF;
    const rot = quatToMatrix(quat, QUAT_MATRIX_SCRATCH);
    const dirX = rot[0] * halfWide + rot[1] * halfHigh - rot[2];
    const dirY = rot[3] * halfWide + rot[4] * halfHigh - rot[5];
    const dirZ = rot[6] * halfWide + rot[7] * halfHigh - rot[8];
    const dirLen = Math.hypot(dirX, dirY, dirZ) || 1;
    const nx = dirX / dirLen;
    const ny = dirY / dirLen;
    const nz = dirZ / dirLen;
    const pq = writeQuatFromTo(POINTER_QUAT_SCRATCH, 0, 0, -1, nx, ny, nz);
    const ptr = IN_POINTERS;
    input[ptr] = pointerDown ? POINTER_LEFT : POINTER_NONE;
    input[ptr + 1] = ex + nx * 1.5;
    input[ptr + 2] = ey + ny * 1.5;
    input[ptr + 3] = ez + nz * 1.5;
    input[ptr + 4] = pq[0];
    input[ptr + 5] = pq[1];
    input[ptr + 6] = pq[2];
    input[ptr + 7] = pq[3];
  }

  #parseFrame({ elapsedUs, timeSec, dt, mode, pointerX, pointerY, pointerDown, isBoot }) {
    this.#refreshViews();
    const out = this.out;
    const drawCount = Math.min(out[OUT_DRAWS] >>> 0, this.maxDraws);
    const reportedInstances = Math.min(out[OUT_INSTANCES] >>> 0, this.maxInstances);
    const eventCount = Math.min(out[OUT_EVENTS] >>> 0, this.maxEvents);
    const meshCount = out[OUT_MESH_COUNT] >>> 0;
    const materialCount = out[OUT_MATERIAL_COUNT] >>> 0;
    const triangles = out[OUT_TRIANGLES] >>> 0;

    const drawCalls = [];
    const instances = [];
    const instFloats = this.inst;
    const instWords = this.instU32;
    const materialList = this.materials;

    for (let d = 0; d < drawCount; d += 1) {
      const base = d * DRAW_STRIDE;
      const meshId = this.draws[base + DRAW_MESH] >>> 0;
      const materialId = this.draws[base + DRAW_MATERIAL] >>> 0;
      const first = this.draws[base + DRAW_FIRST] >>> 0;
      const count = this.draws[base + DRAW_COUNT] >>> 0;
      const record = { index: d, meshId, materialId, first, count };
      drawCalls.push(record);
      const end = Math.min(first + count, reportedInstances, this.maxInstances);
      for (let i = first; i < end; i += 1) {
        const at = i * INSTANCE_STRIDE;
        const packed = instWords[at + INST_COLOR] >>> 0;
        const cr = packed & 255;
        const cg = (packed >>> 8) & 255;
        const cb = (packed >>> 16) & 255;
        const ca = (packed >>> 24) & 255;
        const p0 = finiteOr(instFloats[at + INST_POS], 0);
        const p1 = finiteOr(instFloats[at + INST_POS + 1], 0);
        const p2 = finiteOr(instFloats[at + INST_POS + 2], 0);
        let qx = instFloats[at + INST_ROT];
        let qy = instFloats[at + INST_ROT + 1];
        let qz = instFloats[at + INST_ROT + 2];
        let qw = instFloats[at + INST_ROT + 3];
        if (!Number.isFinite(qx) || !Number.isFinite(qy) || !Number.isFinite(qz) || !Number.isFinite(qw)
          || (qx * qx + qy * qy + qz * qz + qw * qw) < 1e-16) {
          qx = 0; qy = 0; qz = 0; qw = 1;
        }
        const sx = Math.abs(finiteOr(instFloats[at + INST_SCALE], 1));
        const sy = Math.abs(finiteOr(instFloats[at + INST_SCALE + 1], 1));
        const sz = Math.abs(finiteOr(instFloats[at + INST_SCALE + 2], 1));
        const param = finiteOr(instFloats[at + INST_PARAM], 0);
        const position = [p0, p1, p2];
        const rotation = [qx, qy, qz, qw];
        const scale = [sx, sy, sz];
        instances.push({
          index: instances.length,
          localIndex: i - first,
          drawIndex: d,
          meshId,
          materialId,
          position,
          rotation,
          scale,
          transform: { position, rotation, scale },
          param,
          color: [cr / 255, cg / 255, cb / 255, ca / 255],
          colorBytes: [cr, cg, cb, ca],
          colorPacked: packed,
          colorHex: `#${HEX_BYTE[cr]}${HEX_BYTE[cg]}${HEX_BYTE[cb]}`,
          material: materialList[materialId] || null,
          mesh: this.meshes[meshId] || null,
        });
      }
    }

    const eventRecords = [];
    const events = this.events;
    for (let i = 0; i < eventCount; i += 1) {
      const base = i * EVENT_STRIDE;
      const payload = new Array(EVENT_STRIDE - 1);
      for (let k = 1; k < EVENT_STRIDE; k += 1) payload[k - 1] = events[base + k];
      eventRecords.push({
        index: i,
        kind: events[base] >>> 0,
        payload,
      });
    }

    const pages = this.e.memory.buffer.byteLength / 65536;
    const prevPages = this.memoryPages || this.baselinePages || pages;
    const frameGrowthPages = isBoot ? 0 : pages - prevPages;
    const memoryGrowthPages = pages - (this.baselinePages || this.initialPages || pages);
    this.memoryPages = pages;
    if (pages > this.maxMemoryPages) this.maxMemoryPages = pages;
    this.memoryGrowthPages = memoryGrowthPages;
    this.frameGrowthPages = frameGrowthPages;
    this.zeroMemoryGrowth = memoryGrowthPages === 0;

    const us = Math.max(0, finiteOr(elapsedUs, 0));
    const outputSnapshot = new Array(OUT_WORDS);
    for (let i = 0; i < OUT_WORDS; i += 1) outputSnapshot[i] = out[i];
    const envView = this.env;
    const envSnapshot = new Array(ENV_WORDS);
    for (let i = 0; i < ENV_WORDS; i += 1) envSnapshot[i] = envView[i];
    const result = {
      frame: this.frameCount,
      isBoot,
      timeSec: finiteOr(timeSec, 0),
      dt: finiteOr(dt, 1 / this.targetHz),
      mode,
      pointerX,
      pointerY,
      pointerDown: Boolean(pointerDown),
      elapsedUs: us,
      frameUs: us,
      frameTimeUs: us,
      timeUs: us,
      latencyUs: us,
      draws: drawCount,
      drawCount,
      drawCalls,
      instances,
      instanceCount: instances.length,
      reportedInstances,
      events: eventCount,
      eventCount,
      eventRecords,
      triangles,
      triangleCount: triangles,
      meshCount,
      materialCount,
      meshRevision: out[OUT_MESH_REV] >>> 0,
      materialRevision: out[OUT_MATERIAL_REV] >>> 0,
      entities: out[OUT_ENTITIES] >>> 0,
      culled: out[OUT_CULLED] >>> 0,
      pointed: out[OUT_POINTED] >>> 0,
      output: outputSnapshot,
      env: envSnapshot,
      memoryPages: pages,
      wasmMemoryPages: pages,
      wasmPages: pages,
      pages,
      growthPages: memoryGrowthPages,
      memoryGrowthPages,
      memoryPageGrowth: memoryGrowthPages,
      frameGrowthPages,
      pageGrowthPages: frameGrowthPages,
      zeroGrowth: memoryGrowthPages === 0,
      zeroMemoryGrowth: memoryGrowthPages === 0,
      memoryBytes: pages * 65536,
    };

    if (!isBoot) {
      this.frameCount += 1;
      this.framesStepped += 1;
      this.totalFrameUs += us;
      if (us > this.maxFrameUs) this.maxFrameUs = us;
      this.meanFrameUs = this.totalFrameUs / this.framesStepped;
      this.lastFrameUs = us;
    }
    this.timeSec = finiteOr(timeSec, this.timeSec) + (isBoot ? 0 : finiteOr(dt, 1 / this.targetHz));
    this.lastFrame = result;
    this.lastInstances = instances;
    return result;
  }

  /**
   * Steps one real bxr.abi frame: writes the input record into WASM linear
   * memory, calls `bxr_frame`, measures exact microseconds with performance.now(),
   * parses emitted draws/instances, and verifies WASM memory growth.
   */
  stepFrame(input = {}) {
    if (this.disposed) throw new Error('BloodXrWasmSession: session has been disposed');
    if (!this.e || !this.h) throw new Error('BloodXrWasmSession: session is not booted');

    const { dt, timeSec, pointerX = 0.5, pointerY = 0.5, pointerDown = false } = input;
    const down = Boolean(pointerDown);

    const stepDt = finiteOr(Number(dt), 1 / this.targetHz);
    const stepTime = finiteOr(Number(timeSec), this.timeSec);
    const stepMode = resolveMode(input.mode ?? this.mode, this.mode);
    const blend = resolveBlend(input.blend, this.blend);
    const device = resolveDevice(input.device, this.device);
    const viewCount = clamp(Math.trunc(finiteOr(Number(input.viewCount), this.viewCount)), 1, 2);
    const yaw = finiteOr(Number(input.yaw), this.defaultYaw);
    const pitch = finiteOr(Number(input.pitch), this.defaultPitch);
    const eyeX = finiteOr(Number(input.eyeX), this.defaultEye[0]);
    const eyeY = finiteOr(Number(input.eyeY), this.defaultEye[1]);
    const eyeZ = finiteOr(Number(input.eyeZ), this.defaultEye[2]);
    const beat = finiteOr(Number(input.beat), NO_BEAT);

    this.#writeInput({
      dt: stepDt,
      timeSec: stepTime,
      pointerX,
      pointerY,
      pointerDown: down,
      mode: stepMode,
      blend,
      device,
      yaw,
      pitch,
      eyeX,
      eyeY,
      eyeZ,
      beat,
      viewCount,
    });

    const t0 = nowMs();
    this.e.bxr_frame(
      this.h,
      this.at.input, this.size.input,
      this.at.out, this.size.out,
      this.at.inst, this.size.inst,
      this.at.draws, this.size.draws,
      this.at.events, this.size.events,
      this.at.env, this.size.env,
    );
    const t1 = nowMs();
    const elapsedUs = Math.max(0, (t1 - t0) * 1000);

    return this.#parseFrame({
      elapsedUs,
      timeSec: stepTime,
      dt: stepDt,
      mode: stepMode,
      pointerX,
      pointerY,
      pointerDown: down,
      isBoot: false,
    });
  }

  /** Linear WASM memory (or null when not booted). */
  get memory() {
    return this.e && this.e.memory ? this.e.memory : null;
  }

  /** Raw linear WASM memory buffer (or null when not booted). */
  get buffer() {
    return this.memory ? this.memory.buffer : null;
  }

  /** Latest parsed instances emitted by the most recent frame. */
  get instances() {
    return this.lastInstances;
  }

  /** Alias matching the host `Experience.free()` naming. */
  free() {
    return this.dispose();
  }

  /** Releases the WASM world state through `bxr_free`. Safe to call twice. */
  dispose() {
    if (this.disposed) return false;
    this.disposed = true;
    let freed = false;
    try {
      if (this.e && typeof this.e.bxr_free === 'function' && this.h !== null && this.h !== undefined) {
        this.e.bxr_free(this.h);
        freed = true;
      }
    } catch (error) {
      this.disposeError = error;
    }
    this.freed = freed;
    this.h = null;
    return freed;
  }
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 6. DOM / style utilities for the mountable live stage
 * ───────────────────────────────────────────────────────────────────────────── */

const STYLE_ELEMENT_ID = 'live-wasm-runner-styles';
const MOUNTED_RUNNERS = new WeakMap();
const FALLBACK_DIMMING = DIMMING_LUT;

function ensureStyles(doc) {
  if (!doc) return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(STYLE_ELEMENT_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = STYLE_ELEMENT_ID;
  if (typeof style.setAttribute === 'function') style.setAttribute('id', STYLE_ELEMENT_ID);
  style.textContent = `
.lwr-root{--lwr-accent:#ff2e58;--lwr-ink:#eef2ff;--lwr-dim:#8b93a7;position:relative;display:flex;flex-direction:column;gap:12px;padding:16px;border-radius:18px;background:radial-gradient(circle at 20% 0%,rgba(255,46,88,.12),transparent 45%),radial-gradient(circle at 85% 10%,rgba(56,189,248,.10),transparent 42%),#030407;color:var(--lwr-ink);font-family:"Inter",system-ui,-apple-system,"Segoe UI",sans-serif;border:1px solid rgba(255,255,255,.09);box-shadow:0 24px 80px rgba(0,0,0,.55);overflow:hidden}
.lwr-root *{box-sizing:border-box}
.lwr-header{display:flex;align-items:center;justify-content:space-between;gap:12px;flex-wrap:wrap}
.lwr-brand{display:flex;align-items:center;gap:10px;min-width:0}
.lwr-badge{font:600 11px/1.2 ui-monospace,SFMono-Regular,Menlo,monospace;letter-spacing:.12em;text-transform:uppercase;color:var(--lwr-accent);padding:5px 8px;border-radius:999px;border:1px solid color-mix(in srgb,var(--lwr-accent) 45%,transparent);background:rgba(255,255,255,.03);white-space:nowrap}
.lwr-title{margin:0;font-size:18px;line-height:1.2;font-weight:650;letter-spacing:-.01em}
.lwr-status{font:500 12px/1.3 ui-monospace,SFMono-Regular,Menlo,monospace;color:var(--lwr-dim);white-space:nowrap;overflow:hidden;text-overflow:ellipsis;max-width:100%}
.lwr-worlds{display:flex;gap:8px;overflow-x:auto;padding:2px 2px 6px;scrollbar-width:thin}
.lwr-world-btn{flex:0 0 auto;display:inline-flex;align-items:center;gap:7px;padding:7px 11px;border-radius:10px;border:1px solid rgba(255,255,255,.10);background:rgba(255,255,255,.035);color:#cbd5e1;font:600 12px/1.2 inherit;cursor:pointer;transition:border-color .15s,background .15s,color .15s,transform .15s}
.lwr-world-btn:hover{border-color:rgba(255,255,255,.24);color:#fff;transform:translateY(-1px)}
.lwr-world-btn.is-active{border-color:var(--lwr-accent);color:#fff;background:color-mix(in srgb,var(--lwr-accent) 16%,rgba(255,255,255,.04));box-shadow:0 0 0 1px color-mix(in srgb,var(--lwr-accent) 40%,transparent) inset}
.lwr-world-btn:focus-visible,.lwr-btn:focus-visible,.lwr-canvas:focus-visible{outline:2px solid var(--lwr-accent);outline-offset:2px}
.lwr-world-dot{width:7px;height:7px;border-radius:50%;background:var(--world-accent,#fff);box-shadow:0 0 10px var(--world-accent,#fff)}
.lwr-world-hz{font:500 10px/1 ui-monospace,SFMono-Regular,Menlo,monospace;color:var(--lwr-dim)}
.lwr-stage{position:relative;border-radius:14px;overflow:hidden;background:#000000;border:1px solid rgba(255,255,255,.08);aspect-ratio:16/10;min-height:240px}
.lwr-canvas{display:block;width:100%;height:100%;background:#000000;cursor:grab;touch-action:none}
.lwr-canvas:active{cursor:grabbing}
.lwr-overlay{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;padding:20px;text-align:center;background:rgba(0,0,0,.72);color:#f5f7ff;font:500 13px/1.45 ui-monospace,SFMono-Regular,Menlo,monospace;backdrop-filter:blur(4px);pointer-events:none}
.lwr-overlay[hidden]{display:none}
.lwr-overlay.is-error{color:#ffd5dd;background:rgba(20,0,5,.82)}
.lwr-overlay.is-error strong{display:block;color:#ff5c7a;font-size:14px;margin-bottom:6px}
.lwr-loading{position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);padding:8px 12px;border-radius:999px;border:1px solid rgba(255,255,255,.16);background:rgba(0,0,0,.7);color:#e2e8f0;font:500 12px/1.2 ui-monospace,SFMono-Regular,Menlo,monospace;pointer-events:none}
.lwr-loading[hidden]{display:none}
.lwr-hud{position:absolute;left:10px;right:10px;bottom:10px;display:flex;gap:6px;flex-wrap:wrap;pointer-events:none}
.lwr-stat{display:flex;align-items:baseline;gap:6px;padding:5px 8px;border-radius:8px;border:1px solid rgba(255,255,255,.10);background:rgba(3,6,12,.72);backdrop-filter:blur(4px);font:500 10px/1.2 ui-monospace,SFMono-Regular,Menlo,monospace;color:var(--lwr-dim);white-space:nowrap}
.lwr-stat-value{color:#f8fafc;font-weight:650}
.lwr-stat-value.is-hot{color:var(--lwr-accent)}
.lwr-hint{position:absolute;left:10px;top:10px;padding:4px 8px;border-radius:8px;background:rgba(3,6,12,.6);color:#94a3b8;font:500 10px/1.3 ui-monospace,SFMono-Regular,Menlo,monospace;pointer-events:none}
.lwr-controls{display:flex;align-items:center;gap:8px;flex-wrap:wrap}
.lwr-btn{appearance:none;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.04);color:#e2e8f0;border-radius:10px;padding:8px 12px;font:600 12px/1.2 inherit;cursor:pointer;transition:border-color .15s,background .15s,color .15s}
.lwr-btn:hover{border-color:rgba(255,255,255,.30);background:rgba(255,255,255,.08)}
.lwr-btn.is-active,.lwr-btn[aria-pressed="true"]{border-color:var(--lwr-accent);color:#fff;background:color-mix(in srgb,var(--lwr-accent) 18%,rgba(255,255,255,.04))}
.lwr-dimming{display:flex;align-items:center;gap:8px;margin-left:auto;padding:5px 10px;border-radius:10px;border:1px solid rgba(255,255,255,.10);background:rgba(255,255,255,.03);font:600 11px/1.2 inherit;color:#cbd5e1}
.lwr-dimming input{accent-color:var(--lwr-accent);width:110px;cursor:pointer}
.lwr-dim-value{font:600 11px/1 ui-monospace,SFMono-Regular,Menlo,monospace;color:var(--lwr-accent);min-width:52px;text-align:right}
@media (max-width:640px){.lwr-root{padding:10px;gap:8px}.lwr-title{font-size:15px}.lwr-dimming{margin-left:0}.lwr-hint,.lwr-hud{display:none}}
@media (prefers-reduced-motion:reduce){.lwr-root *{transition:none!important;animation:none!important}}
`;
  const parent = doc.head || doc.body || doc.documentElement || null;
  if (parent && typeof parent.appendChild === 'function') parent.appendChild(style);
  return style;
}

function makeElement(doc, tag, attributes = {}, text = null) {
  const el = doc.createElement(tag);
  if (attributes) {
    for (const [key, value] of Object.entries(attributes)) {
      if (value === null || value === undefined) continue;
      if (key === 'class') {
        el.className = String(value);
        if (typeof el.setAttribute === 'function') el.setAttribute('class', String(value));
      } else if (key === 'text') {
        el.textContent = String(value);
      } else if (key === 'value') {
        el.value = String(value);
        if (typeof el.setAttribute === 'function') el.setAttribute('value', String(value));
      } else if (key === 'hidden') {
        el.hidden = Boolean(value);
        if (typeof el.setAttribute === 'function') el.setAttribute('hidden', '');
      } else if (key === 'aria-pressed' || key === 'aria-selected' || key === 'aria-label' || key === 'role' || key.startsWith('data-') || key === 'type' || key === 'tabindex' || key === 'min' || key === 'max' || key === 'step') {
        if (typeof el.setAttribute === 'function') el.setAttribute(key, String(value));
        if (key === 'tabindex') el.tabIndex = Number(value) || 0;
      } else {
        el[key] = value;
      }
    }
  }
  if (text !== null && text !== undefined) el.textContent = String(text);
  return el;
}

function setText(el, value) {
  if (!el) return;
  const next = String(value);
  if (el.textContent !== next) el.textContent = next;
}

function setHidden(el, hidden) {
  if (!el) return;
  el.hidden = Boolean(hidden);
  if (typeof el.setAttribute === 'function' && typeof el.removeAttribute === 'function') {
    if (hidden) el.setAttribute('hidden', '');
    else el.removeAttribute('hidden');
  }
}

function toggleClass(el, token, force) {
  if (!el) return;
  if (el.classList && typeof el.classList.toggle === 'function') {
    el.classList.toggle(token, Boolean(force));
    return;
  }
  const current = new Set(String(el.className || '').split(/\s+/).filter(Boolean));
  if (force) current.add(token);
  else current.delete(token);
  el.className = [...current].join(' ');
}

function setAttr(el, name, value) {
  if (!el || typeof el.setAttribute !== 'function') return;
  if (value === null || value === undefined) {
    if (typeof el.removeAttribute === 'function') el.removeAttribute(name);
    return;
  }
  el.setAttribute(name, String(value));
}

function setCssVar(el, name, value) {
  if (!el) return;
  if (el.style && typeof el.style.setProperty === 'function') {
    try { el.style.setProperty(name, value); } catch { /* ignore */ }
  }
}

function prefersReducedMotion(win) {
  try {
    if (win && typeof win.matchMedia === 'function') {
      return Boolean(win.matchMedia('(prefers-reduced-motion: reduce)').matches);
    }
  } catch { /* ignore */ }
  return false;
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 7. Canvas 2D additive-optics renderer (prisms + mesh wireframe + glow)
 * ───────────────────────────────────────────────────────────────────────────── */

function drawStageBackdrop(ctx, width, height, accent, hasSession, error) {
  // Pure obsidian additive-optics clear — #000000 is transparent light.
  ctx.globalCompositeOperation = 'source-over';
  ctx.globalAlpha = 1;
  ctx.fillStyle = '#000000';
  ctx.fillRect(0, 0, width, height);

  ctx.globalCompositeOperation = 'lighter';
  // Faint perspective stage floor grid for depth.
  const gridAlpha = hasSession ? 0.075 : 0.035;
  ctx.lineWidth = 1;
  ctx.strokeStyle = rgbaString(accent.r, accent.g, accent.b, gridAlpha);
  const horizon = height * 0.62;
  if (typeof ctx.beginPath === 'function') {
    ctx.beginPath();
    for (let i = 0; i <= 10; i += 1) {
      const t = i / 10;
      const x = width * (0.08 + t * 0.84);
      if (typeof ctx.moveTo === 'function') ctx.moveTo(width * 0.5 + (x - width * 0.5) * 0.16, horizon);
      if (typeof ctx.lineTo === 'function') ctx.lineTo(x, height);
    }
    for (let row = 0; row < 5; row += 1) {
      const t = row / 4;
      const y = horizon + (height - horizon) * t * t;
      if (typeof ctx.moveTo === 'function') ctx.moveTo(width * 0.04, y);
      if (typeof ctx.lineTo === 'function') ctx.lineTo(width * 0.96, y);
    }
    if (typeof ctx.stroke === 'function') ctx.stroke();
  }
  // Soft accent halo at the stage core.
  if (typeof ctx.createRadialGradient === 'function') {
    const halo = ctx.createRadialGradient(width / 2, height * 0.44, 0, width / 2, height * 0.44, Math.max(width, height) * 0.55);
    if (halo && typeof halo.addColorStop === 'function') {
      halo.addColorStop(0, rgbaString(accent.r, accent.g, accent.b, hasSession ? 0.07 : 0.03));
      halo.addColorStop(0.6, rgbaString(accent.r * 0.6, accent.g * 0.6, accent.b, 0.025));
      halo.addColorStop(1, rgbaString(0, 0, 0, 0));
      ctx.fillStyle = halo;
      ctx.fillRect(0, 0, width, height);
    }
  }
  return { horizon };
}

function drawProjectedInstance(ctx, projected, mesh, camera, options) {
  const { x, y, radius } = projected;
  const dim = options.dimScale;
  const r = clamp01(projected.color[0] * dim + 0.015);
  const g = clamp01(projected.color[1] * dim + 0.015);
  const b = clamp01(projected.color[2] * dim + 0.015);
  const alpha = clamp01((projected.alpha ?? 1) * (0.55 + 0.45 * dim));
  if (!(radius > 0.3)) return;

  // 1) Additive volumetric halo.
  const glowRadius = clamp(radius * 2.5 + 4, 5, 240);
  if (typeof ctx.createRadialGradient === 'function') {
    const grad = ctx.createRadialGradient(x, y, 0, x, y, glowRadius);
    if (grad && typeof grad.addColorStop === 'function') {
      grad.addColorStop(0, rgbaString(r, g, b, 0.5 * alpha));
      grad.addColorStop(0.34, rgbaString(r * 0.85, g * 0.92, b * 1.05, 0.2 * alpha));
      grad.addColorStop(1, rgbaString(r * 0.4, g * 0.4, b * 0.6, 0));
      ctx.fillStyle = grad;
      if (typeof ctx.beginPath === 'function') ctx.beginPath();
      if (typeof ctx.arc === 'function') ctx.arc(x, y, glowRadius, 0, TAU);
      if (typeof ctx.fill === 'function') ctx.fill();
    }
  } else if (typeof ctx.arc === 'function') {
    ctx.fillStyle = rgbaString(r, g, b, 0.18 * alpha);
    if (typeof ctx.beginPath === 'function') ctx.beginPath();
    ctx.arc(x, y, glowRadius, 0, TAU);
    if (typeof ctx.fill === 'function') ctx.fill();
  }

  // 2) Faceted prism body derived from the real mesh triangles (low-poly meshes).
  const meshForFill = mesh;
  if (meshForFill && meshForFill.vertices && meshForFill.vertices.length && meshForFill.vertices.length / VERTEX_STRIDE <= 48 && meshForFill.indices.length >= 3) {
    const rotation = quatToMatrix(projected.rotation);
    const [sx, sy, sz] = projected.scale;
    const [px, py, pz] = projected.position;
    const vertexCount = meshForFill.vertexCount;
    const projectedVerts = new Array(vertexCount);
    const verts = meshForFill.vertices;
    for (let i = 0; i < vertexCount; i += 1) {
      const base = i * VERTEX_STRIDE;
      const vx = verts[base] * sx;
      const vy = verts[base + 1] * sy;
      const vz = verts[base + 2] * sz;
      const wx = rotation[0] * vx + rotation[1] * vy + rotation[2] * vz + px;
      const wy = rotation[3] * vx + rotation[4] * vy + rotation[5] * vz + py;
      const wz = rotation[6] * vx + rotation[7] * vy + rotation[8] * vz + pz;
      projectedVerts[i] = camera.project(wx, wy, wz);
    }
    const indices = meshForFill.indices;
    for (let t = 0; t + 2 < indices.length; t += 3) {
      const p0 = projectedVerts[indices[t]];
      const p1 = projectedVerts[indices[t + 1]];
      const p2 = projectedVerts[indices[t + 2]];
      if (!p0 || !p1 || !p2) continue;
      if (typeof ctx.beginPath !== 'function') break;
      ctx.beginPath();
      if (typeof ctx.moveTo === 'function') ctx.moveTo(p0.x, p0.y);
      if (typeof ctx.lineTo === 'function') {
        ctx.lineTo(p1.x, p1.y);
        ctx.lineTo(p2.x, p2.y);
      }
      if (typeof ctx.closePath === 'function') ctx.closePath();
      ctx.fillStyle = rgbaString(r, g, b, 0.055 * alpha);
      if (typeof ctx.fill === 'function') ctx.fill();
    }
  } else {
    // 3) Luminous prism silhouette for larger / distant meshes.
    const sides = 6;
    const rot = (projected.param || 0) * TAU * 0.25 + (projected.rotation?.[3] || 0);
    const bodyR = Math.max(2, radius * 0.82);
    ctx.fillStyle = rgbaString(r * 0.9, g * 0.95, b * 1.05, 0.16 * alpha);
    ctx.strokeStyle = rgbaString(r, g, b, 0.82 * alpha);
    ctx.lineWidth = clamp(bodyR * 0.08, 0.8, 2.4);
    if (typeof ctx.beginPath === 'function') {
      ctx.beginPath();
      for (let i = 0; i < sides; i += 1) {
        const a = rot + (i / sides) * TAU;
        const px = x + Math.cos(a) * bodyR;
        const py = y + Math.sin(a) * bodyR * 0.86;
        if (i === 0) {
          if (typeof ctx.moveTo === 'function') ctx.moveTo(px, py);
        } else if (typeof ctx.lineTo === 'function') {
          ctx.lineTo(px, py);
        }
      }
      if (typeof ctx.closePath === 'function') ctx.closePath();
      if (typeof ctx.fill === 'function') ctx.fill();
      if (typeof ctx.stroke === 'function') ctx.stroke();
    }
  }

  // 4) Specular rim glow — bright offset highlight + thin outer rim.
  const rimR = Math.max(2.2, radius);
  const highlightR = Math.max(1.2, rimR * 0.5);
  const hx = x - rimR * 0.24;
  const hy = y - rimR * 0.28;
  if (typeof ctx.createRadialGradient === 'function') {
    const spec = ctx.createRadialGradient(hx, hy, 0, hx, hy, highlightR);
    if (spec && typeof spec.addColorStop === 'function') {
      spec.addColorStop(0, rgbaString(1, 1, 1, 0.78 * alpha));
      spec.addColorStop(0.35, rgbaString(r * 0.6 + 0.4, g * 0.6 + 0.4, b * 0.6 + 0.4, 0.34 * alpha));
      spec.addColorStop(1, rgbaString(r, g, b, 0));
      ctx.fillStyle = spec;
      if (typeof ctx.beginPath === 'function') ctx.beginPath();
      if (typeof ctx.arc === 'function') ctx.arc(hx, hy, highlightR, 0, TAU);
      if (typeof ctx.fill === 'function') ctx.fill();
    }
  }
  ctx.strokeStyle = rgbaString(r * 0.5 + 0.5, g * 0.5 + 0.5, b * 0.5 + 0.5, 0.62 * alpha);
  ctx.lineWidth = clamp(rimR * 0.06, 0.7, 1.8);
  if (typeof ctx.beginPath === 'function') ctx.beginPath();
  if (typeof ctx.arc === 'function') ctx.arc(x, y, rimR, -Math.PI * 0.85, -Math.PI * 0.15);
  if (typeof ctx.stroke === 'function') ctx.stroke();

  // 5) Real WASM mesh wireframe when enabled.
  if (options.wireframe && mesh && mesh.vertices && mesh.vertices.length && mesh.edges && mesh.edges.length) {
    const rotation = quatToMatrix(projected.rotation);
    const [sx, sy, sz] = projected.scale;
    const [px, py, pz] = projected.position;
    const verts = mesh.vertices;
    const edges = mesh.edges;
    const maxEdges = Math.min(edges.length / 2, Math.max(10, Math.round(48 + radius * 0.25)));
    ctx.strokeStyle = rgbaString(r * 0.45 + 0.55, g * 0.45 + 0.55, b * 0.45 + 0.55, 0.72 * alpha);
    ctx.lineWidth = clamp(0.7 + radius * 0.012, 0.7, 1.9);
    if (typeof ctx.beginPath === 'function') {
      ctx.beginPath();
      let drew = false;
      for (let e = 0; e < maxEdges; e += 1) {
        const ia = edges[e * 2];
        const ib = edges[e * 2 + 1];
        const ba = ia * VERTEX_STRIDE;
        const bb = ib * VERTEX_STRIDE;
        const vax = verts[ba] * sx;
        const vay = verts[ba + 1] * sy;
        const vaz = verts[ba + 2] * sz;
        const vbx = verts[bb] * sx;
        const vby = verts[bb + 1] * sy;
        const vbz = verts[bb + 2] * sz;
        const wax = rotation[0] * vax + rotation[1] * vay + rotation[2] * vaz + px;
        const way = rotation[3] * vax + rotation[4] * vay + rotation[5] * vaz + py;
        const waz = rotation[6] * vax + rotation[7] * vay + rotation[8] * vaz + pz;
        const wbx = rotation[0] * vbx + rotation[1] * vby + rotation[2] * vbz + px;
        const wby = rotation[3] * vbx + rotation[4] * vby + rotation[5] * vbz + py;
        const wbz = rotation[6] * vbx + rotation[7] * vby + rotation[8] * vbz + pz;
        const a = camera.project(wax, way, waz);
        const b = camera.project(wbx, wby, wbz);
        if (!a || !b) continue;
        if (typeof ctx.moveTo === 'function') ctx.moveTo(a.x, a.y);
        if (typeof ctx.lineTo === 'function') ctx.lineTo(b.x, b.y);
        drew = true;
      }
      if (drew && typeof ctx.stroke === 'function') ctx.stroke();
    }
  }
}

function drawErrorOrLoading(ctx, width, height, text, accent) {
  ctx.globalCompositeOperation = 'lighter';
  ctx.fillStyle = rgbaString(1, 1, 1, 0.72);
  ctx.font = '500 14px ui-monospace, SFMono-Regular, Menlo, monospace';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  if (typeof ctx.fillText === 'function') ctx.fillText(text, width / 2, height / 2);
  ctx.strokeStyle = rgbaString(accent.r, accent.g, accent.b, 0.35);
  ctx.lineWidth = 1.5;
  if (typeof ctx.beginPath === 'function') ctx.beginPath();
  if (typeof ctx.arc === 'function') ctx.arc(width / 2, height / 2 - 34, 18, 0, TAU);
  if (typeof ctx.stroke === 'function') ctx.stroke();
}

function drawPointerReticle(ctx, px, py, down, accent) {
  const r = down ? 16 : 11;
  ctx.strokeStyle = rgbaString(accent.r, accent.g, accent.b, down ? 0.95 : 0.6);
  ctx.lineWidth = down ? 2 : 1.2;
  if (typeof ctx.beginPath === 'function') ctx.beginPath();
  if (typeof ctx.arc === 'function') ctx.arc(px, py, r, 0, TAU);
  if (typeof ctx.moveTo === 'function' && typeof ctx.lineTo === 'function') {
    ctx.moveTo(px - r - 5, py);
    ctx.lineTo(px - r + 2, py);
    ctx.moveTo(px + r - 2, py);
    ctx.lineTo(px + r + 5, py);
    ctx.moveTo(px, py - r - 5);
    ctx.lineTo(px, py - r + 2);
    ctx.moveTo(px, py + r - 2);
    ctx.lineTo(px, py + r + 5);
  }
  if (typeof ctx.stroke === 'function') ctx.stroke();
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 8. mountLiveWasmRunner — interactive live WASM stage
 * ───────────────────────────────────────────────────────────────────────────── */

/**
 * Mounts the full interactive live bxr.abi v1 WASM runner into `containerEl`.
 *
 * @param {HTMLElement} containerEl
 * @param {object} [options]
 * @returns {{ loadWorld: Function, setPlaying: Function, resetCamera: Function, getTelemetry: Function, destroy: Function } | null}
 */
export function mountLiveWasmRunner(containerEl, options = {}) {
  if (!containerEl || typeof containerEl !== 'object' || typeof containerEl.appendChild !== 'function') return null;
  const doc = containerEl.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;
  const win = doc.defaultView || (typeof window !== 'undefined' ? window : globalThis);
  const opts = options && typeof options === 'object' ? options : {};

  const previous = MOUNTED_RUNNERS.get(containerEl);
  if (previous && typeof previous.destroy === 'function' && !previous.disposed) previous.destroy();

  const worldById = LIVE_WASM_WORLD_BY_ID;
  const requested = opts.initialWorld ?? opts.world ?? opts.worldId ?? LIVE_WASM_WORLDS[0].id;
  const requestedWorldId = typeof requested === 'string' ? requested : requested?.id;
  const initialWorld = worldById[requestedWorldId] || LIVE_WASM_WORLDS[0];
  const logicalWidth = Math.max(160, Math.trunc(finiteOr(Number(opts.width), 960)));
  const logicalHeight = Math.max(100, Math.trunc(finiteOr(Number(opts.height), 540)));
  const dpr = clamp(finiteOr(Number(opts.dpr ?? win?.devicePixelRatio), 1), 1, 3);
  const reducedMotion = prefersReducedMotion(win);
  const shouldAutoStart = typeof opts.autoStart === 'boolean' ? opts.autoStart : !reducedMotion;
  const DEFAULT_VIEW = Object.freeze({
    yaw: finiteOr(Number(opts.initialYaw), 0),
    pitch: finiteOr(Number(opts.initialPitch), 0),
    zoom: 1,
  });

  ensureStyles(doc);

  const state = {
    world: initialWorld,
    loadedWorldId: null,
    session: null,
    loading: false,
    loaded: false,
    error: null,
    visible: true,
    playing: shouldAutoStart,
    paused: !shouldAutoStart,
    wireframe: Boolean(opts.wireframe),
    dimming: clamp(Math.trunc(finiteOr(Number(opts.dimming), initialWorld.defaultDimming)), 0, 5),
    yaw: DEFAULT_VIEW.yaw,
    pitch: DEFAULT_VIEW.pitch,
    zoom: DEFAULT_VIEW.zoom,
    centerY: WORLD_CENTER_Y[initialWorld.id] ?? 1.0,
    pointer: { x: 0.5, y: 0.5, down: false, inside: false },
    dragging: false,
    dragLast: { x: 0, y: 0 },
    clickUntil: 0,
    timeSec: 0,
    stepCount: 0,
    lastFrame: null,
    instances: [],
    projected: [],
    lastLatencyUs: 0,
    lastDraws: 0,
    lastInstances: 0,
    lastTriangles: 0,
    memoryPages: 0,
    memoryGrowthPages: 0,
    zeroGrowth: true,
    fps: 0,
    lastRafMs: null,
    rafId: null,
    rafScheduled: false,
    loadToken: 0,
    pendingFetch: null,
    destroyed: false,
  };

  // ── Build DOM scaffold ────────────────────────────────────────────────────
  const rootEl = makeElement(doc, 'div', {
    class: 'lwr-root',
    'data-lwr-root': '',
    'data-world': initialWorld.id,
    'data-playing': String(state.playing),
    role: 'region',
    'aria-label': 'Live Blood XR WASM runner',
  });
  setCssVar(rootEl, '--lwr-accent', initialWorld.accent);

  const headerEl = makeElement(doc, 'div', { class: 'lwr-header' });
  const brandEl = makeElement(doc, 'div', { class: 'lwr-brand' });
  const badgeEl = makeElement(doc, 'span', { class: 'lwr-badge', 'data-lwr-badge': '' }, `LIVE WASM · ${ABI_LABEL}`);
  const titleEl = makeElement(doc, 'h2', { class: 'lwr-title', 'data-lwr-title': '' }, initialWorld.title);
  brandEl.appendChild(badgeEl);
  brandEl.appendChild(titleEl);
  const statusEl = makeElement(doc, 'span', { class: 'lwr-status', 'data-lwr-status': '' }, `Loading ${initialWorld.wasmPath}…`);
  if (statusEl.setAttribute) statusEl.setAttribute('role', 'status');
  headerEl.appendChild(brandEl);
  headerEl.appendChild(statusEl);

  const worldsEl = makeElement(doc, 'div', {
    class: 'lwr-worlds',
    'data-lwr-worlds': '',
    role: 'tablist',
    'aria-label': 'Blood XR WASM worlds',
  });
  const worldButtons = new Map();
  for (const world of LIVE_WASM_WORLDS) {
    const button = makeElement(doc, 'button', {
      class: 'lwr-world-btn',
      type: 'button',
      'data-world-id': world.id,
      'data-world': world.id,
      'data-lwr-world': world.id,
      role: 'tab',
      'aria-selected': world.id === initialWorld.id ? 'true' : 'false',
      'aria-label': `Select ${world.title} — ${world.category}, ${world.targetHz} Hz`,
    });
    setCssVar(button, '--world-accent', world.accent);
    const dot = makeElement(doc, 'span', { class: 'lwr-world-dot', 'aria-hidden': 'true' });
    const name = makeElement(doc, 'span', { class: 'lwr-world-name' }, world.title);
    const hz = makeElement(doc, 'span', { class: 'lwr-world-hz' }, `${world.targetHz} Hz`);
    button.appendChild(dot);
    button.appendChild(name);
    button.appendChild(hz);
    button.title = `${world.title} — ${world.category} · ${world.targetHz} Hz · ${world.wasmPath}`;
    worldsEl.appendChild(button);
    worldButtons.set(world.id, button);
  }

  const stageEl = makeElement(doc, 'div', { class: 'lwr-stage', 'data-lwr-stage': '' });
  const canvas = makeElement(doc, 'canvas', {
    class: 'lwr-canvas',
    'data-lwr-canvas': '',
    tabindex: '0',
    role: 'img',
    'aria-label': 'Live Blood XR WASM canvas — drag to orbit in 6DoF, click to interact, scroll to zoom',
  });
  canvas.width = Math.round(logicalWidth * dpr);
  canvas.height = Math.round(logicalHeight * dpr);
  let ctx = null;
  try {
    ctx = typeof canvas.getContext === 'function' ? canvas.getContext('2d') : null;
  } catch { ctx = null; }

  const hintEl = makeElement(doc, 'div', { class: 'lwr-hint', 'data-lwr-hint': '' }, 'Drag to orbit · Click to interact · Scroll to zoom · Space pause · W wireframe');
  const loadingEl = makeElement(doc, 'div', { class: 'lwr-loading', 'data-lwr-loading': '' }, `Compiling ${initialWorld.wasmPath}…`);
  const errorEl = makeElement(doc, 'div', { class: 'lwr-overlay lwr-overlay-error is-error', 'data-lwr-error': '', role: 'alert', hidden: true });
  const errorTitleEl = makeElement(doc, 'strong', {}, 'Live WASM unavailable');
  const errorDetailEl = makeElement(doc, 'span', { 'data-lwr-error-detail': '' }, '');
  errorEl.appendChild(errorTitleEl);
  errorEl.appendChild(errorDetailEl);
  setHidden(errorEl, true);

  const hudEl = makeElement(doc, 'div', { class: 'lwr-hud', 'data-lwr-hud': '' });
  function statBlock(label, key, initial) {
    const wrap = makeElement(doc, 'div', { class: 'lwr-stat', 'data-hud': key, 'data-lwr-stat': key });
    const labelEl = makeElement(doc, 'span', {}, label);
    const valueEl = makeElement(doc, 'span', { class: 'lwr-stat-value', 'data-hud-value': key, 'data-lwr-hud-value': key }, initial);
    wrap.appendChild(labelEl);
    wrap.appendChild(valueEl);
    hudEl.appendChild(wrap);
    return valueEl;
  }
  const latencyEl = statBlock('LATENCY', 'latency', '— µs');
  const fpsEl = statBlock('RENDER', 'fps', '0.0 FPS');
  const instancesEl = statBlock('DRAWS', 'instances', '0 instances · 0 draws');
  const memoryEl = statBlock('WASM MEMORY', 'memory', '0 pages · +0 growth');

  stageEl.appendChild(canvas);
  stageEl.appendChild(hintEl);
  stageEl.appendChild(loadingEl);
  stageEl.appendChild(errorEl);
  stageEl.appendChild(hudEl);

  const controlsEl = makeElement(doc, 'div', { class: 'lwr-controls', 'data-lwr-controls': '' });
  const pauseBtn = makeElement(doc, 'button', {
    class: 'lwr-btn', type: 'button', 'data-control': 'pause', 'data-lwr-action': 'pause',
    'aria-label': 'Pause live WASM simulation',
  }, shouldAutoStart ? 'Pause' : 'Play');
  const resetBtn = makeElement(doc, 'button', {
    class: 'lwr-btn', type: 'button', 'data-control': 'reset', 'data-lwr-action': 'reset',
    'aria-label': 'Reset camera orbit',
  }, 'Reset');
  const wireBtn = makeElement(doc, 'button', {
    class: 'lwr-btn', type: 'button', 'data-control': 'wireframe', 'data-lwr-action': 'wireframe',
    'aria-pressed': state.wireframe ? 'true' : 'false',
    'aria-label': 'Toggle mesh wireframe overlay',
  }, 'Wireframe');
  if (state.wireframe) toggleClass(wireBtn, 'is-active', true);
  const dimWrap = makeElement(doc, 'label', { class: 'lwr-dimming', 'data-control': 'dimming-wrap' });
  const dimLabel = makeElement(doc, 'span', {}, 'Dimming');
  const dimInput = makeElement(doc, 'input', {
    type: 'range', min: '0', max: '5', step: '1', value: String(state.dimming),
    'data-control': 'dimming', 'data-lwr-action': 'dimming',
    'aria-label': 'Electrochromic dimming preview level 0 to 5',
  });
  dimInput.value = String(state.dimming);
  const dimValueEl = makeElement(doc, 'span', { class: 'lwr-dim-value', 'data-lwr-dimming-value': '' }, `Dim ${state.dimming} · 100%`);
  dimWrap.appendChild(dimLabel);
  dimWrap.appendChild(dimInput);
  dimWrap.appendChild(dimValueEl);
  controlsEl.appendChild(pauseBtn);
  controlsEl.appendChild(resetBtn);
  controlsEl.appendChild(wireBtn);
  controlsEl.appendChild(dimWrap);

  rootEl.appendChild(headerEl);
  rootEl.appendChild(worldsEl);
  rootEl.appendChild(stageEl);
  rootEl.appendChild(controlsEl);
  containerEl.appendChild(rootEl);

  // ── Style / DOM sync ──────────────────────────────────────────────────────
  function syncWorldChrome() {
    const world = state.world;
    setCssVar(rootEl, '--lwr-accent', world.accent);
    setAttr(rootEl, 'data-world', world.id);
    setText(titleEl, world.title);
    for (const [id, button] of worldButtons) {
      const active = id === world.id;
      toggleClass(button, 'is-active', active);
      setAttr(button, 'aria-selected', active ? 'true' : 'false');
    }
  }

  function syncHud() {
    const latency = state.lastLatencyUs;
    setText(latencyEl, state.loaded || state.stepCount > 0 || state.lastLatencyUs > 0 ? `${latency.toFixed(1)} µs` : '— µs');
    setText(fpsEl, `${state.fps.toFixed(1)} FPS`);
    setText(instancesEl, `${state.lastInstances} instances · ${state.lastDraws} draws`);
    const growth = state.memoryGrowthPages;
    const growthText = growth >= 0 ? `+${growth}` : `${growth}`;
    const pagesText = state.memoryPages > 0 ? `${state.memoryPages} pages` : '0 pages';
    setText(memoryEl, `${pagesText} · ${growthText} growth`);
    if (memoryEl && memoryEl.classList) {
      toggleClass(memoryEl, 'is-hot', state.memoryPages > 0 && growth === 0);
    }
    setText(dimValueEl, `Dim ${state.dimming} · ${Math.round((FALLBACK_DIMMING[state.dimming] ?? 1) * 100)}%`);
    setAttr(rootEl, 'data-playing', String(state.playing && !state.paused));
    setAttr(rootEl, 'data-loaded', String(Boolean(state.loaded)));
    setAttr(rootEl, 'data-world', state.world.id);
    setAttr(rootEl, 'data-dim', state.dimming);
    setAttr(rootEl, 'data-wireframe', state.wireframe ? 'true' : 'false');
    if (pauseBtn) {
      setText(pauseBtn, state.paused ? 'Play' : 'Pause');
      setAttr(pauseBtn, 'aria-label', state.paused ? 'Resume live WASM simulation' : 'Pause live WASM simulation');
    }
    if (wireBtn) setAttr(wireBtn, 'aria-pressed', state.wireframe ? 'true' : 'false');
    if (dimInput && String(dimInput.value) !== String(state.dimming)) dimInput.value = String(state.dimming);

    let status;
    if (state.loading) status = `Compiling ${state.world.wasmPath}…`;
    else if (state.error) status = `Error · ${state.error}`;
    else if (state.loaded) {
      status = `${state.world.title} · ${state.world.targetHz} Hz · ${ABI_LABEL}${state.paused ? ' · paused' : ''}`;
    } else status = `Idle · ${state.world.wasmPath}`;
    setText(statusEl, status);

    setText(loadingEl, `Compiling ${state.world.wasmPath}…`);
    setHidden(loadingEl, !state.loading);
    setHidden(errorEl, !state.error);
    if (state.error) {
      setText(errorDetailEl, `${state.error} — serve site/ over HTTP so ./xr/*.wasm can load.`);
    } else {
      setText(errorDetailEl, '');
    }
    if (state.error) toggleClass(errorEl, 'is-error', true);
  }

  // ── Canvas rendering ──────────────────────────────────────────────────────
  function renderFrame() {
    const width = logicalWidth;
    const height = logicalHeight;
    const accentHex = state.world.accent || '#ff2e58';
    const accent = hexToRgb(accentHex, [1, 0.18, 0.34]);
    if (!ctx) return null;

    if (typeof ctx.setTransform === 'function') {
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }
    if (typeof ctx.save === 'function') ctx.save();
    drawStageBackdrop(ctx, width, height, accent, Boolean(state.session), state.error);

    const fovDeg = DEFAULT_FOV_DEG / clamp(state.zoom, 0.45, 3.2);
    const cameraOpts = {
      width,
      height,
      yaw: state.yaw,
      pitch: state.pitch,
      fovDeg,
      eyeX: 0,
      eyeY: state.centerY,
      eyeZ: 0,
      near: 0.05,
    };
    const projected = projectInstancesInternal(state.instances, cameraOpts);
    state.projected = projected;
    const camera = buildProjector(cameraOpts);
    const dimScale = FALLBACK_DIMMING[state.dimming] ?? 1;

    ctx.globalCompositeOperation = 'lighter';
    ctx.shadowBlur = 0;
    // Dense racks have many overlapping lights. Bound their glow without losing the mesh.
    const drawOptions = { wireframe: state.wireframe, dimScale };
    if (state.world.id === 'aura-synth') ctx.globalCompositeOperation = 'source-over';
    for (let i = 0; i < projected.length; i += 1) {
      const p = projected[i];
      if (!p.visible && !state.wireframe) continue;
      if (p.x < -p.radius - 40 || p.x > width + p.radius + 40 || p.y < -p.radius - 40 || p.y > height + p.radius + 40) continue;
      const mesh = state.session && state.session.meshes ? state.session.meshes[p.meshId] : p.mesh;
      drawProjectedInstance(ctx, p, mesh, camera, drawOptions);
    }

    if (!state.session && (state.error || state.loading)) {
      drawErrorOrLoading(
        ctx,
        width,
        height,
        state.error ? 'WASM stream unavailable' : `Compiling ${state.world.wasmPath}…`,
        accent,
      );
    }

    if (state.pointer.inside || state.pointer.down || state.dragging) {
      drawPointerReticle(ctx, state.pointer.x * width, state.pointer.y * height, state.pointer.down || state.dragging, accent);
    }

    ctx.globalCompositeOperation = 'source-over';
    ctx.globalAlpha = 1;
    if (typeof ctx.restore === 'function') ctx.restore();
    syncHud();
    return projected;
  }

  // ── Frame stepping ────────────────────────────────────────────────────────
  function applyFrame(frame) {
    if (!frame) return;
    state.lastFrame = frame;
    state.instances = Array.isArray(frame.instances) ? frame.instances : [];
    state.lastLatencyUs = finiteOr(frame.frameUs ?? frame.elapsedUs ?? frame.latencyUs, 0);
    state.lastDraws = finiteOr(frame.draws ?? frame.drawCount, 0);
    state.lastInstances = finiteOr(frame.instanceCount, state.instances.length);
    state.lastTriangles = finiteOr(frame.triangles ?? frame.triangleCount, 0);
    state.memoryPages = finiteOr(frame.memoryPages ?? frame.wasmMemoryPages, state.memoryPages);
    state.memoryGrowthPages = finiteOr(frame.memoryGrowthPages ?? frame.growthPages, 0);
    state.zeroGrowth = state.memoryGrowthPages === 0;
  }

  function advance(dtSeconds) {
    if (!state.session || state.session.disposed || state.destroyed) return null;
    const dt = clamp(finiteOr(dtSeconds, 1 / 60), 0, 0.1);
    state.timeSec += dt;
    const now = nowMs();
    const pointerDown = state.pointer.down || now < state.clickUntil;
    let frame;
    try {
      frame = state.session.stepFrame({
        dt,
        timeSec: state.timeSec,
        pointerX: state.pointer.x,
        pointerY: state.pointer.y,
        pointerDown,
        mode: 'ar',
        yaw: state.yaw,
        pitch: state.pitch,
        eyeX: 0,
        eyeY: state.centerY,
        eyeZ: 0,
      });
    } catch (error) {
      state.error = error && error.message ? error.message : String(error);
      state.playing = false;
      state.paused = true;
      syncHud();
      return null;
    }
    state.stepCount += 1;
    applyFrame(frame);
    return frame;
  }

  function step(dtSeconds) {
    if (state.destroyed) return null;
    const frame = advance(dtSeconds);
    renderFrame();
    return frame;
  }

  function scheduleLoop() {
    if (state.destroyed || state.paused || !state.visible || doc.hidden || state.rafId !== null || state.rafScheduled) return;
    const raf = (win && typeof win.requestAnimationFrame === 'function')
      ? win.requestAnimationFrame.bind(win)
      : (typeof globalThis.requestAnimationFrame === 'function' ? globalThis.requestAnimationFrame.bind(globalThis) : null);
    if (!raf) return;
    state.rafScheduled = true;
    let id = null;
    try {
      id = raf(onAnimationFrame);
    } finally {
      state.rafScheduled = false;
    }
    if (state.rafId === null && !state.destroyed && !state.paused) state.rafId = id;
  }

  function cancelLoop() {
    if (state.rafId === null) return;
    const craf = (win && typeof win.cancelAnimationFrame === 'function')
      ? win.cancelAnimationFrame.bind(win)
      : (typeof globalThis.cancelAnimationFrame === 'function' ? globalThis.cancelAnimationFrame.bind(globalThis) : null);
    if (craf) {
      try { craf(state.rafId); } catch { /* ignore */ }
    }
    state.rafId = null;
  }

  function onAnimationFrame(timestamp) {
    state.rafId = null;
    if (state.destroyed || state.paused || !state.visible || doc.hidden) return;
    const t = Number.isFinite(timestamp) ? timestamp : nowMs();
    let dt = 1 / 60;
    if (state.lastRafMs !== null) {
      const deltaSec = (t - state.lastRafMs) / 1000;
      if (deltaSec > 0) {
        dt = clamp(deltaSec, 1 / 240, 0.1);
        const instFps = 1 / deltaSec;
        state.fps = state.fps > 0 ? state.fps * 0.85 + instFps * 0.15 : instFps;
      }
    } else if (state.fps === 0) {
      state.fps = 1 / dt;
    }
    state.lastRafMs = t;
    advance(dt);
    renderFrame();
    scheduleLoop();
  }

  // ── WASM loading ──────────────────────────────────────────────────────────
  // Per-mount compiled module cache keyed by world.wasmPath: revisiting a world
  // skips both fetch and WebAssembly compilation.
  const compiledModuleCache = new Map();

  function resolveWasmUrl(world) {
    if (opts.wasmUrls && opts.wasmUrls[world.id]) return opts.wasmUrls[world.id];
    if (opts.wasmBase) return `${String(opts.wasmBase).replace(/\/+$/, '')}/${world.id}.wasm`;
    if (opts.baseUrl) return `${String(opts.baseUrl).replace(/\/+$/, '')}/${world.wasmPath.replace(/^\.\//, '')}`;
    return world.wasmPath;
  }

  async function fetchWorldBytes(world, signal) {
    // Test / offline overrides first.
    if (typeof opts.wasmLoader === 'function') {
      const provided = await opts.wasmLoader(world, resolveWasmUrl(world));
      if (provided !== null && provided !== undefined) return toUint8Array(provided);
    }
    if (typeof opts.loadWasm === 'function') {
      const provided = await opts.loadWasm(world, resolveWasmUrl(world));
      if (provided !== null && provided !== undefined) return toUint8Array(provided);
    }
    if (opts.wasmBytes) {
      let provided = opts.wasmBytes;
      if (typeof provided === 'function') provided = await provided(world, resolveWasmUrl(world));
      else if (typeof provided === 'object' && !(provided instanceof ArrayBuffer) && !ArrayBuffer.isView(provided)) {
        provided = provided[world.id];
      }
      if (provided !== null && provided !== undefined) return toUint8Array(provided);
    }
    const url = resolveWasmUrl(world);
    const fetchImpl = opts.fetch || opts.fetchFn || (win && typeof win.fetch === 'function' ? win.fetch.bind(win) : null)
      || (typeof globalThis.fetch === 'function' ? globalThis.fetch.bind(globalThis) : null);
    if (typeof fetchImpl !== 'function') {
      throw new Error('fetch() is unavailable in this environment');
    }
    const response = await fetchImpl(url, { signal });
    if (response === null || response === undefined) throw new Error(`empty response for ${url}`);
    if (typeof response === 'object' && response.ok === false) {
      throw new Error(`HTTP ${response.status ?? 'error'} for ${url}`);
    }
    if (response instanceof ArrayBuffer || ArrayBuffer.isView(response)) return toUint8Array(response);
    let data;
    if (typeof response.arrayBuffer === 'function') data = await response.arrayBuffer();
    else if (typeof response.bytes === 'function') data = await response.bytes();
    else if (response.body !== undefined) data = response.body;
    else data = response;
    return toUint8Array(data);
  }

  function toUint8Array(data) {
    if (data instanceof Uint8Array) return data;
    if (data instanceof ArrayBuffer) return new Uint8Array(data);
    if (ArrayBuffer.isView(data)) return new Uint8Array(data.buffer, data.byteOffset, data.byteLength);
    if (data && typeof data.length === 'number') return Uint8Array.from(data);
    throw new Error('unsupported WASM byte payload');
  }

  async function loadWorld(worldOrId) {
    if (state.destroyed) return null;
    const target = worldOrId === undefined ? state.world.id : worldOrId;
    const def = typeof target === 'string' ? worldById[target] : worldById[target?.id];
    if (!def) return null;
    const token = ++state.loadToken;
    state.pendingFetch?.abort();
    state.pendingFetch = null;

    // Dispose the old world before booting the replacement.
    if (state.session) {
      const old = state.session;
      state.session = null;
      try { old.dispose(); } catch { /* ignore */ }
    }

    state.loading = true;
    state.loaded = false;
    state.loadedWorldId = null;
    state.error = null;
    state.world = def;
    state.instances = [];
    state.projected = [];
    state.lastFrame = null;
    state.lastLatencyUs = 0;
    state.lastDraws = 0;
    state.lastInstances = 0;
    state.lastTriangles = 0;
    state.memoryPages = 0;
    state.memoryGrowthPages = 0;
    state.zeroGrowth = true;
    state.stepCount = 0;
    state.timeSec = 0;
    state.centerY = WORLD_CENTER_Y[def.id] ?? 1.0;
    state.dimming = clamp(Math.trunc(finiteOr(Number(opts.dimming), def.defaultDimming)), 0, 5);
    state.yaw = DEFAULT_VIEW.yaw;
    state.pitch = DEFAULT_VIEW.pitch;
    state.zoom = DEFAULT_VIEW.zoom;
    syncWorldChrome();
    syncHud();
    renderFrame();

    try {
      const cacheKey = def.wasmPath;
      let module = compiledModuleCache.get(cacheKey) || null;
      if (!module) {
        state.pendingFetch = new AbortController();
        const bytes = await fetchWorldBytes(def, state.pendingFetch.signal);
        if (state.destroyed || token !== state.loadToken) return null;
        module = await BloodXrWasmSession.compileModule(bytes);
        if (state.destroyed || token !== state.loadToken) return null;
        compiledModuleCache.set(cacheKey, module);
        BloodXrWasmSession.cacheModule(cacheKey, module);
      }
      const session = await BloodXrWasmSession.loadFromBytes(module, {
        mode: 'ar',
        blend: 'additive',
        device: 'android_xr',
        targetHz: def.targetHz,
        ...(opts.sessionConfig || {}),
        wasmPath: cacheKey,
      });
      if (state.destroyed || token !== state.loadToken) {
        session.dispose();
        return null;
      }
      state.session = session;
      state.loading = false;
      state.loaded = true;
      state.loadedWorldId = def.id;
      state.error = null;
      if (session.lastFrame || session.bootFrame) {
        applyFrame(session.lastFrame || session.bootFrame);
      }
      state.lastRafMs = null;
      syncWorldChrome();
      syncHud();
      renderFrame();
      // Only the winning load can update the page's selection and share link.
      opts.onWorldReady?.(def);
      return session;
    } catch (error) {
      if (state.destroyed || token !== state.loadToken) return null;
      state.loading = false;
      state.loaded = false;
      state.loadedWorldId = null;
      state.error = error && error.message ? error.message : String(error);
      syncHud();
      renderFrame();
      return null;
    } finally {
      if (token === state.loadToken) state.pendingFetch = null;
    }
  }

  // ── Controls / events ─────────────────────────────────────────────────────
  const cleanups = [];
  function on(target, type, handler, listenerOptions) {
    if (!target || typeof target.addEventListener !== 'function') return;
    target.addEventListener(type, handler, listenerOptions);
    cleanups.push(() => {
      if (typeof target.removeEventListener === 'function') target.removeEventListener(type, handler, listenerOptions);
    });
  }

  function setPlaying(playing) {
    if (state.destroyed) return false;
    const next = Boolean(playing);
    state.playing = next;
    state.paused = !next;
    if (next) {
      state.lastRafMs = null;
      scheduleLoop();
    } else {
      cancelLoop();
      state.lastRafMs = null;
    }
    syncHud();
    return state.playing;
  }

  function resetCamera() {
    if (state.destroyed) return null;
    state.yaw = DEFAULT_VIEW.yaw;
    state.pitch = DEFAULT_VIEW.pitch;
    state.zoom = DEFAULT_VIEW.zoom;
    state.pointer.x = 0.5;
    state.pointer.y = 0.5;
    state.pointer.down = false;
    state.dragging = false;
    state.clickUntil = 0;
    renderFrame();
    return { yaw: state.yaw, pitch: state.pitch, zoom: state.zoom };
  }

  function setWireframe(enabled) {
    state.wireframe = enabled === undefined ? !state.wireframe : Boolean(enabled);
    toggleClass(wireBtn, 'is-active', state.wireframe);
    setAttr(wireBtn, 'aria-pressed', state.wireframe ? 'true' : 'false');
    renderFrame();
    return state.wireframe;
  }

  function setDimming(level) {
    const parsed = Number(level);
    state.dimming = clamp(Math.trunc(finiteOr(parsed, state.dimming)), 0, 5);
    if (dimInput) dimInput.value = String(state.dimming);
    syncHud();
    renderFrame();
    return state.dimming;
  }

  function eventPoint(event) {
    if (event && event.touches && event.touches.length) {
      const touch = event.touches[0];
      return { x: finiteOr(Number(touch.clientX), 0), y: finiteOr(Number(touch.clientY), 0) };
    }
    if (event && event.changedTouches && event.changedTouches.length) {
      const touch = event.changedTouches[0];
      return { x: finiteOr(Number(touch.clientX), 0), y: finiteOr(Number(touch.clientY), 0) };
    }
    return { x: finiteOr(Number(event?.clientX), 0), y: finiteOr(Number(event?.clientY), 0) };
  }

  function updatePointerFromEvent(event) {
    const point = eventPoint(event);
    let rect = null;
    if (typeof canvas.getBoundingClientRect === 'function') {
      try { rect = canvas.getBoundingClientRect(); } catch { rect = null; }
    }
    const rectW = rect && Number(rect.width) > 0 ? Number(rect.width) : logicalWidth;
    const rectH = rect && Number(rect.height) > 0 ? Number(rect.height) : logicalHeight;
    const left = rect && Number.isFinite(Number(rect.left)) ? Number(rect.left) : 0;
    const top = rect && Number.isFinite(Number(rect.top)) ? Number(rect.top) : 0;
    state.pointer.x = clamp01((point.x - left) / rectW);
    state.pointer.y = clamp01((point.y - top) / rectH);
    return point;
  }

  function onPointerDown(event) {
    if (state.destroyed) return;
    if (event && Number(event.button) > 0) return;
    const point = updatePointerFromEvent(event);
    state.pointer.inside = true;
    state.pointer.down = true;
    state.dragging = true;
    state.dragLast.x = point.x;
    state.dragLast.y = point.y;
    state.clickUntil = 0;
    const pointerId = event?.pointerId;
    if (pointerId !== undefined && typeof canvas.setPointerCapture === 'function') {
      try { canvas.setPointerCapture(pointerId); } catch { /* ignore */ }
    }
    if (typeof event?.preventDefault === 'function') event.preventDefault();
    if (typeof canvas.focus === 'function') {
      try { canvas.focus(); } catch { /* ignore */ }
    }
    renderFrame();
  }

  function onPointerMove(event) {
    if (state.destroyed) return;
    // Window listeners only finish a drag that left this canvas. Ignore bubbled moves.
    if (event?.currentTarget === win && (!state.dragging || event.target === canvas)) return;
    state.pointer.inside = true;
    const point = updatePointerFromEvent(event);
    if (state.dragging && state.pointer.down) {
      const dx = point.x - state.dragLast.x;
      const dy = point.y - state.dragLast.y;
      state.dragLast.x = point.x;
      state.dragLast.y = point.y;
      if (dx !== 0 || dy !== 0) {
        // 6DoF orbit: horizontal drag yaws, vertical drag pitches (clamped).
        state.yaw -= dx * 0.0065;
        state.pitch = clamp(state.pitch + dy * 0.0052, -1.25, 1.25);
      }
      if (typeof event?.preventDefault === 'function') event.preventDefault();
    }
    // The scheduled frame already paints the newest pointer position.
    if (state.rafId === null && state.visible && !doc.hidden) renderFrame();
  }

  function onPointerUp(event) {
    if (state.destroyed) return;
    if (!state.pointer.down && !state.dragging) return;
    updatePointerFromEvent(event);
    state.pointer.down = false;
    state.dragging = false;
    // Keep the click visible to bxr_frame for a couple of frames.
    state.clickUntil = event?.type?.endsWith('cancel') ? 0 : nowMs() + 120;
    const pointerId = event?.pointerId;
    if (pointerId !== undefined && typeof canvas.releasePointerCapture === 'function') {
      try { canvas.releasePointerCapture(pointerId); } catch { /* ignore */ }
    }
    if (typeof event?.preventDefault === 'function') event.preventDefault();
    renderFrame();
  }

  function onPointerLeave() {
    if (state.dragging) return;
    state.pointer.inside = false;
    if (!state.destroyed) renderFrame();
  }

  function onWheel(event) {
    if (state.destroyed) return;
    const delta = finiteOr(Number(event?.deltaY), 0);
    if (delta === 0) return;
    state.zoom = clamp(state.zoom * (delta < 0 ? 1.1 : 0.9), 0.5, 3);
    if (typeof event?.preventDefault === 'function') event.preventDefault();
    renderFrame();
  }

  function onKeyDown(event) {
    if (state.destroyed || !event) return;
    const key = String(event.key ?? '');
    if (key === ' ' || key === 'Spacebar' || key === 'Space') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      setPlaying(state.paused);
    } else if (key === 'r' || key === 'R') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      resetCamera();
    } else if (key === 'w' || key === 'W') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      setWireframe(!state.wireframe);
    } else if (key === 'ArrowLeft' || key === 'ArrowRight' || key === 'ArrowUp' || key === 'ArrowDown') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      if (key === 'ArrowLeft') state.yaw -= 0.08;
      if (key === 'ArrowRight') state.yaw += 0.08;
      if (key === 'ArrowUp') state.pitch = clamp(state.pitch - 0.06, -1.25, 1.25);
      if (key === 'ArrowDown') state.pitch = clamp(state.pitch + 0.06, -1.25, 1.25);
      renderFrame();
    } else if (key === '+' || key === '=') {
      state.zoom = clamp(state.zoom * 1.1, 0.5, 3);
      renderFrame();
    } else if (key === '-' || key === '_') {
      state.zoom = clamp(state.zoom * 0.9, 0.5, 3);
      renderFrame();
    }
  }

  // Custom touch fallbacks for environments without Pointer Events.
  function onTouchStart(event) {
    onPointerDown(event);
  }
  function onTouchMove(event) {
    if (state.dragging && state.pointer.down) {
      updatePointerFromEvent(event);
      const point = eventPoint(event);
      const dx = point.x - state.dragLast.x;
      const dy = point.y - state.dragLast.y;
      state.dragLast.x = point.x;
      state.dragLast.y = point.y;
      if (dx !== 0 || dy !== 0) {
        state.yaw -= dx * 0.008;
        state.pitch = clamp(state.pitch + dy * 0.006, -1.25, 1.25);
      }
      if (typeof event?.preventDefault === 'function') event.preventDefault();
    }
  }
  function onTouchEnd(event) {
    onPointerUp(event);
  }

  function syncVisibility() {
    state.lastRafMs = null;
    if (state.visible && !doc.hidden) scheduleLoop();
    else {
      cancelLoop();
      state.dragging = state.pointer.down = state.pointer.inside = false;
      state.clickUntil = 0;
    }
  }
  on(doc, 'visibilitychange', syncVisibility);
  if (win?.IntersectionObserver) {
    const observer = new win.IntersectionObserver((entries) => {
      state.visible = entries.at(-1).isIntersecting;
      syncVisibility();
    });
    observer.observe(canvas);
    cleanups.push(() => observer.disconnect());
  }

  // World selector buttons.
  for (const [id, button] of worldButtons) {
    on(button, 'click', () => {
      if (state.destroyed || (id === state.world.id && !state.error)) return;
      loadWorld(id);
    });
  }
  on(pauseBtn, 'click', () => setPlaying(state.paused));
  on(resetBtn, 'click', resetCamera);
  on(wireBtn, 'click', () => setWireframe(!state.wireframe));

  const onDimInput = (event) => {
    const raw = event?.target?.value ?? event?.currentTarget?.value ?? dimInput.value;
    setDimming(raw);
  };
  on(dimInput, 'input', onDimInput);
  on(dimInput, 'change', onDimInput);

  on(canvas, 'pointerdown', onPointerDown);
  on(canvas, 'pointermove', onPointerMove);
  on(canvas, 'pointerup', onPointerUp);
  on(canvas, 'pointercancel', onPointerUp);
  on(canvas, 'pointerleave', onPointerLeave);
  on(canvas, 'wheel', onWheel, { passive: false });
  on(canvas, 'keydown', onKeyDown);
  if (win && typeof win.addEventListener === 'function') {
    on(win, 'pointermove', onPointerMove);
    on(win, 'pointerup', onPointerUp);
    on(win, 'pointercancel', onPointerUp);
  }
  const hasPointerEvents = win && typeof win.PointerEvent !== 'undefined';
  if (!hasPointerEvents) {
    on(canvas, 'touchstart', onTouchStart, { passive: false });
    on(canvas, 'touchmove', onTouchMove, { passive: false });
    on(canvas, 'touchend', onTouchEnd);
    on(canvas, 'touchcancel', onTouchEnd);
  }

  // ── Telemetry & controller ────────────────────────────────────────────────
  function getTelemetry() {
    const session = state.session;
    return {
      worldId: state.world.id,
      world: state.world,
      title: state.world.title,
      wasmPath: state.world.wasmPath,
      targetHz: state.world.targetHz,
      loaded: state.loaded,
      loading: state.loading,
      error: state.error,
      playing: state.playing,
      paused: state.paused,
      disposed: state.destroyed,
      destroyed: state.destroyed,
      latencyUs: state.lastLatencyUs,
      frameUs: state.lastLatencyUs,
      lastFrameUs: state.lastLatencyUs,
      meanFrameUs: session ? session.meanFrameUs : 0,
      maxFrameUs: session ? session.maxFrameUs : 0,
      bootFrameUs: session && session.bootFrame ? session.bootFrame.frameUs : 0,
      fps: state.fps,
      draws: state.lastDraws,
      drawCount: state.lastDraws,
      instances: state.lastInstances,
      instanceCount: state.lastInstances,
      activeInstances: state.lastInstances,
      triangles: state.lastTriangles,
      projected: state.projected.length,
      visibleInstances: state.projected.reduce((sum, item) => sum + (item.visible ? 1 : 0), 0),
      frames: state.stepCount,
      frameCount: state.stepCount,
      stepCount: state.stepCount,
      timeSec: state.timeSec,
      memoryPages: state.memoryPages,
      wasmMemoryPages: state.memoryPages,
      memoryGrowthPages: state.memoryGrowthPages,
      zeroGrowth: state.memoryGrowthPages === 0,
      zeroMemoryGrowth: state.memoryGrowthPages === 0,
      meshCount: session ? session.meshCount : 0,
      materialCount: session ? session.materialCount : 0,
      yaw: state.yaw,
      pitch: state.pitch,
      zoom: state.zoom,
      centerY: state.centerY,
      dimming: state.dimming,
      dimmingScale: FALLBACK_DIMMING[state.dimming] ?? 1,
      wireframe: state.wireframe,
      pointerX: state.pointer.x,
      pointerY: state.pointer.y,
      pointerDown: state.pointer.down,
      abi: ABI_LABEL,
      lastFrame: state.lastFrame,
    };
  }

  function destroy() {
    if (state.destroyed) return false;
    state.destroyed = true;
    state.loadToken += 1;
    state.pendingFetch?.abort();
    state.pendingFetch = null;
    cancelLoop();
    for (const cleanup of cleanups.splice(0)) {
      try { cleanup(); } catch { /* ignore */ }
    }
    if (state.session) {
      try { state.session.dispose(); } catch { /* ignore */ }
      state.session = null;
    }
    state.loaded = false;
    state.playing = false;
    state.paused = true;
    if (typeof rootEl.remove === 'function') {
      try { rootEl.remove(); } catch { /* ignore */ }
    } else if (rootEl.parentNode && typeof rootEl.parentNode.removeChild === 'function') {
      try { rootEl.parentNode.removeChild(rootEl); } catch { /* ignore */ }
    }
    if (MOUNTED_RUNNERS.get(containerEl) === controller) MOUNTED_RUNNERS.delete(containerEl);
    return true;
  }

  const controller = {
    loadWorld,
    setPlaying,
    resetCamera,
    getTelemetry,
    destroy,
    // Handy extras for tests / host integration.
    render: renderFrame,
    step,
    start: () => setPlaying(true),
    stop: () => setPlaying(false),
    setWireframe,
    setDimming,
    resize(width, height) {
      if (state.destroyed) return null;
      const w = Math.max(160, Math.trunc(finiteOr(Number(width), logicalWidth)));
      const h = Math.max(100, Math.trunc(finiteOr(Number(height), logicalHeight)));
      canvas.width = Math.round(w * dpr);
      canvas.height = Math.round(h * dpr);
      renderFrame();
      return { width: w, height: h };
    },
    canvas,
    ctx,
    rootEl,
    elements: {
      root: rootEl,
      rootEl,
      header: headerEl,
      title: titleEl,
      status: statusEl,
      worlds: worldsEl,
      worldButtons,
      stage: stageEl,
      canvas,
      hint: hintEl,
      loading: loadingEl,
      error: errorEl,
      errorDetail: errorDetailEl,
      hud: hudEl,
      latency: latencyEl,
      fps: fpsEl,
      instances: instancesEl,
      memory: memoryEl,
      controls: controlsEl,
      pauseBtn,
      resetBtn,
      wireBtn,
      dimInput,
      dimValue: dimValueEl,
    },
    ready: null,
    moduleCache: compiledModuleCache,
    get disposed() { return state.destroyed; },
    get world() { return state.world; },
    get session() { return state.session; },
  };

  MOUNTED_RUNNERS.set(containerEl, controller);

  // Initial paint, loop, and real WASM fetch.
  syncWorldChrome();
  syncHud();
  renderFrame();
  if (shouldAutoStart) scheduleLoop();
  if (opts.autoLoad !== false) {
    controller.ready = loadWorld(initialWorld.id);
  } else {
    controller.ready = Promise.resolve(null);
  }
  return controller;
}

export default mountLiveWasmRunner;
