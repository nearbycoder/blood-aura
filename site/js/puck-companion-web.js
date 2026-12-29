// Blood Aura — Compute Puck Companion Remote Simulator & Mobile-First LAN Companion.
//
// Standalone, zero-dependency ES module powering both the interactive Compute
// Puck Companion Remote Simulator (embeddable in Labs Hub) and the standalone
// mobile-first LAN Companion Remote (`remote.html`).
//
// Pure protocol & pairing helpers (`validateLanHost`, `validatePairingPin`,
// `buildRemoteEnvelope`, `validateBeamUrl`, `createCompanionSessionController`,
// `clampTrackpadDelta`, `stepTrackpadInertia`, `buildPuckCompanionMarkup`, ...)
// are safe to import from Node tests and SSR: no DOM access happens at import
// time.
//
// Wire envelopes mirror the Android LAN companion control messages
// (`LanRemoteControlProtocol.kt` TrackpadDelta / KeyboardText /
// ExecuteAuraCommand / BeamUrl + QuickControl / ping):
//   { type, sessionId, seq, timestampMs, payload }
// with canonical, deterministic key ordering and payload field names.

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. Constants & catalogs
 * ───────────────────────────────────────────────────────────────────────────── */

export const PUCK_COMPANION_STYLE_ID = 'puck-companion-web-styles';

export const PACKET_LOG_LIMIT = 40;
export const PAIRING_PIN_LENGTH = 6;
export const MAX_REMOTE_TEXT_LENGTH = 4096;
export const MAX_KEY_CODE = 0xffff;
export const MAX_BEAM_URL_LENGTH = 2048;
export const MAX_BEAM_TITLE_LENGTH = 512;
export const MAX_COMMAND_JSON_LENGTH = 16384;
export const MAX_DELTA = 100000;

export const SESSION_STATES = Object.freeze({
  DISCONNECTED: 'DISCONNECTED',
  PAIRING: 'PAIRING',
  PAIRED_DEMO: 'PAIRED_DEMO',
  PAIRED_LAN: 'PAIRED_LAN',
});

export const REMOTE_ENVELOPE_TYPES = Object.freeze([
  'trackpad_delta',
  'keyboard_text',
  'execute_aura_command',
  'beam_url',
  'quick_control',
  'ping',
]);

export const QUICK_CONTROL_TYPES = Object.freeze([
  'dimming',
  'volume',
  'refresh_rate',
  'mode',
  'voice',
]);

export const SUPPORTED_REFRESH_RATES = Object.freeze([72, 90, 120]);
export const QUICK_DIMMING_MIN = 0;
export const QUICK_DIMMING_MAX = 5;
export const BOSE_VOLUME_MIN = 0;
export const BOSE_VOLUME_MAX = 100;
export const DEFAULT_DIMMING = 2;
export const DEFAULT_VOLUME = 70;
export const DEFAULT_REFRESH_RATE = 90;

export const TAP_KINDS = Object.freeze([
  'none',
  'tap',
  'double_tap',
  'long_press',
  'right_click',
  'two_finger_tap',
]);

export const KEY_MODIFIERS = Object.freeze(['shift', 'ctrl', 'alt', 'meta', 'fn']);

export const TRACKPAD_DELTA_LIMIT = 512;
export const TRACKPAD_SCROLL_LIMIT = 512;
export const TRACKPAD_MAX_FINGERS = 5;
export const TRACKPAD_INERTIA_TAU_MS = 180;
export const TRACKPAD_INERTIA_MIN_SPEED = 18;
export const TRACKPAD_INERTIA_START_SPEED = 90;
export const TRACKPAD_INERTIA_MAX_VELOCITY = 4000;

export const DEMO_SESSION_ID = 'demo-loopback';
export const DEMO_HOST = 'localhost';
export const DOUBLE_TAP_WINDOW_MS = 320;
export const LONG_PRESS_MS = 500;
export const TAP_MOVE_THRESHOLD = 10;

/** The five Blood Aura spatial experience presets (mirrors shared aura_commands.json). */
export const SPATIAL_MODES = Object.freeze([
  Object.freeze({
    id: 'command_center',
    label: 'Command Center',
    glyph: '◈',
    dimming: 2,
    refreshRateHz: 90,
    accent: '#ff4b5f',
    blurb: 'Panoramic multi-app arc',
  }),
  Object.freeze({
    id: 'imax_cinema',
    label: 'IMAX Cinema',
    glyph: '▣',
    dimming: 5,
    refreshRateHz: 90,
    accent: '#f59e0b',
    blurb: 'Max dimming theater screen',
  }),
  Object.freeze({
    id: 'hyper_gaming',
    label: 'Hyper Gaming',
    glyph: '◉',
    dimming: 4,
    refreshRateHz: 120,
    accent: '#38bdf8',
    blurb: '120Hz low-latency rig',
  }),
  Object.freeze({
    id: 'focus_pod',
    label: 'Focus Pod',
    glyph: '◎',
    dimming: 3,
    refreshRateHz: 90,
    accent: '#a78bfa',
    blurb: 'Pinned primary workspace',
  }),
  Object.freeze({
    id: 'spatial_party',
    label: 'Spatial Sandbox',
    glyph: '✦',
    dimming: 1,
    refreshRateHz: 90,
    accent: '#34d399',
    blurb: 'Mixed-reality passthrough',
  }),
]);

export const SPATIAL_MODE_ORDER = Object.freeze(SPATIAL_MODES.map((mode) => mode.id));
export const DEFAULT_MODE_ID = 'command_center';

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. Small numeric / string helpers
 * ───────────────────────────────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const round2 = (value) => {
  const rounded = Math.round((value + Number.EPSILON) * 100) / 100;
  return rounded === 0 ? 0 : rounded;
};

const finiteNumber = (value, fallback) => {
  if (typeof value === 'number') return Number.isFinite(value) ? value : fallback;
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : fallback;
  }
  return fallback;
};

const clampInt = (value, min, max, fallback = min) =>
  clamp(Math.round(finiteNumber(value, fallback)), min, max);

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

function hashString(input) {
  let hash = 0x811c9dc5;
  const text = String(input ?? '');
  for (let i = 0; i < text.length; i += 1) {
    hash ^= text.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return (hash >>> 0).toString(16).padStart(8, '0');
}

function parseBoolean(value, fallback = false) {
  if (typeof value === 'boolean') return value;
  if (typeof value === 'number') return value !== 0;
  if (typeof value === 'string') {
    const normalized = value.trim().toLowerCase();
    if (normalized === 'true' || normalized === '1' || normalized === 'on' || normalized === 'start') return true;
    if (normalized === 'false' || normalized === '0' || normalized === 'off' || normalized === 'stop') return false;
  }
  return fallback;
}

function cloneEntry(entry) {
  if (!entry || typeof entry !== 'object') return null;
  return {
    ...entry,
    envelope: entry.envelope
      ? JSON.parse(JSON.stringify(entry.envelope))
      : null,
  };
}

function safeCall(fn, ...args) {
  if (typeof fn !== 'function') return undefined;
  try {
    return fn(...args);
  } catch {
    return undefined;
  }
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. Pure protocol & pairing helpers
 * ───────────────────────────────────────────────────────────────────────────── */

const IPV4_PATTERN = /^(?:\d{1,3}\.){3}\d{1,3}$/;
const HOST_FORBIDDEN_PATTERN = /[\s/\\:@?#%\[\]\u0000-\u001f\u007f]/;
const MDNS_LABEL_PATTERN = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;

/**
 * Validates a LAN companion host. Accepts ONLY:
 *  - RFC-1918 private IPv4: 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16
 *  - loopback 127.0.0.1 or `localhost`
 *  - `.local` mDNS hostnames (e.g. `aura.local`, `puck-1.local`)
 *
 * Rejects public IPs, wildcard 0.0.0.0, schemes, ports, credentials, paths,
 * query fragments, IPv6, leading-zero octets and path traversal.
 */
export function validateLanHost(host) {
  if (typeof host !== 'string') return false;
  const trimmed = host.trim();
  if (!trimmed || trimmed.length > 253) return false;
  if (HOST_FORBIDDEN_PATTERN.test(trimmed)) return false;
  if (trimmed.includes('..')) return false;

  const lower = trimmed.toLowerCase();
  if (lower === 'localhost') return true;

  if (lower.endsWith('.local')) {
    const labels = lower.split('.');
    if (labels.length < 2) return false;
    const prefix = labels.slice(0, -1);
    if (prefix.length === 0) return false;
    return prefix.every((label) => MDNS_LABEL_PATTERN.test(label));
  }

  if (!IPV4_PATTERN.test(lower)) return false;
  const rawParts = lower.split('.');
  const octets = [];
  for (const part of rawParts) {
    if (part.length === 0 || part.length > 3) return false;
    if (part.length > 1 && part[0] === '0') return false;
    if (!/^\d+$/.test(part)) return false;
    const value = Number(part);
    if (!Number.isInteger(value) || value < 0 || value > 255) return false;
    octets.push(value);
  }
  const [a, b, c, d] = octets;
  if (a === 10) return true;
  if (a === 172 && b >= 16 && b <= 31) return true;
  if (a === 192 && b === 168) return true;
  if (a === 127 && b === 0 && c === 0 && d === 1) return true;
  return false;
}

/** Exact 6 ASCII digits (`0`-`9`). No trimming, no Unicode digits, no numbers. */
export function validatePairingPin(pin) {
  if (typeof pin !== 'string' || pin.length !== PAIRING_PIN_LENGTH) return false;
  for (let i = 0; i < pin.length; i += 1) {
    const code = pin.charCodeAt(i);
    if (code < 48 || code > 57) return false;
  }
  return true;
}

const ALLOWED_BEAM_PROTOCOLS = Object.freeze(['http:', 'https:', 'bloodaura:']);
const BEAM_PREFIX_PATTERN = /^(?:https?:\/\/[^/\\]|bloodaura:\/\/[^/\\])/i;

/**
 * Validates URLs beamed from the companion to Aura. Blocks `javascript:`,
 * `data:`, `file:` and every other scheme; allows `https://`, `http://` and
 * `bloodaura://` with a non-empty host.
 */
export function validateBeamUrl(url) {
  if (typeof url !== 'string') return false;
  const trimmed = url.trim();
  if (!trimmed || trimmed.length > MAX_BEAM_URL_LENGTH) return false;
  if (/[\s\u0000-\u001f\u007f]/.test(trimmed)) return false;
  const lower = trimmed.toLowerCase();
  if (lower.startsWith('javascript:') || lower.startsWith('data:') || lower.startsWith('file:')) {
    return false;
  }
  if (!BEAM_PREFIX_PATTERN.test(trimmed)) return false;
  let parsed;
  try {
    parsed = new URL(trimmed);
  } catch {
    return false;
  }
  const protocol = String(parsed.protocol || '').toLowerCase();
  if (!ALLOWED_BEAM_PROTOCOLS.includes(protocol)) return false;
  if (!parsed.hostname) return false;
  return true;
}

export function normalizeTapKind(kind) {
  if (kind === null || kind === undefined) return 'none';
  const normalized = String(kind).trim().toLowerCase().replace(/[-\s]+/g, '_');
  return TAP_KINDS.includes(normalized) ? normalized : 'none';
}

export function normalizeModifiers(modifiers) {
  let raw = [];
  if (Array.isArray(modifiers)) raw = modifiers;
  else if (typeof modifiers === 'string') raw = modifiers.split(/[\s,]+/);
  const set = new Set();
  for (const item of raw) {
    const normalized = String(item ?? '').trim().toLowerCase();
    if (KEY_MODIFIERS.includes(normalized)) set.add(normalized);
  }
  return KEY_MODIFIERS.filter((modifier) => set.has(modifier));
}

/**
 * Clamps and rounds a trackpad delta payload to safe wire limits. Always
 * returns a complete `TrackpadDelta` payload with canonical key order.
 */
export function clampTrackpadDelta(delta = {}, limits = {}) {
  const source = delta && typeof delta === 'object' ? delta : {};
  const deltaLimit = clamp(finiteNumber(limits.delta, TRACKPAD_DELTA_LIMIT), 0, MAX_DELTA);
  const scrollLimit = clamp(finiteNumber(limits.scroll, TRACKPAD_SCROLL_LIMIT), 0, MAX_DELTA);
  const dx = round2(clamp(finiteNumber(source.dx, 0), -deltaLimit, deltaLimit));
  const dy = round2(clamp(finiteNumber(source.dy, 0), -deltaLimit, deltaLimit));
  const scrollDx = round2(clamp(finiteNumber(source.scrollDx, 0), -scrollLimit, scrollLimit));
  const scrollDy = round2(clamp(finiteNumber(source.scrollDy, 0), -scrollLimit, scrollLimit));
  const fingers = clampInt(source.fingers, 1, TRACKPAD_MAX_FINGERS, 1);
  const tapKind = normalizeTapKind(source.tapKind);
  return { dx, dy, scrollDx, scrollDy, fingers, tapKind };
}

export function resolveSpatialMode(modeRef) {
  if (modeRef && typeof modeRef === 'object' && typeof modeRef.id === 'string') {
    modeRef = modeRef.id;
  }
  if (typeof modeRef !== 'string') return null;
  const normalized = modeRef.trim().toLowerCase().replace(/[-\s]+/g, '_');
  if (!normalized) return null;
  return SPATIAL_MODES.find((mode) => (
    mode.id === normalized
    || mode.label.toLowerCase().replace(/[-\s]+/g, '_') === normalized
  )) || null;
}

export function supportsRefreshRate(hz) {
  const value = finiteNumber(hz, NaN);
  return SUPPORTED_REFRESH_RATES.includes(value);
}

function normalizeCommandObject(command) {
  let obj = command;
  if (typeof command === 'string') {
    try {
      obj = JSON.parse(command);
    } catch {
      throw new RangeError('execute_aura_command commandJson must be valid JSON');
    }
  }
  if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
    throw new RangeError('execute_aura_command requires a command object');
  }
  const name = typeof obj.name === 'string' ? obj.name.trim() : '';
  if (!name) throw new RangeError('execute_aura_command requires a command name');
  let parameters = obj.parameters;
  if (parameters === undefined || parameters === null) parameters = obj.params ?? {};
  if (typeof parameters !== 'object' || Array.isArray(parameters) || parameters === null) {
    throw new RangeError('execute_aura_command parameters must be an object');
  }
  return { name, parameters };
}

function normalizeQuickControl(control) {
  if (typeof control !== 'string') throw new RangeError('quick_control control must be a string');
  const normalized = control.trim().toLowerCase().replace(/[-\s]+/g, '_');
  if (!QUICK_CONTROL_TYPES.includes(normalized)) {
    throw new RangeError(`Unknown quick_control control: ${control}`);
  }
  return normalized;
}

function normalizeQuickValue(control, value) {
  switch (control) {
    case 'dimming':
      return clampInt(value, QUICK_DIMMING_MIN, QUICK_DIMMING_MAX, QUICK_DIMMING_MIN);
    case 'volume':
      return clampInt(value, BOSE_VOLUME_MIN, BOSE_VOLUME_MAX, BOSE_VOLUME_MIN);
    case 'refresh_rate': {
      const hz = finiteNumber(value, NaN);
      if (!SUPPORTED_REFRESH_RATES.includes(hz)) {
        throw new RangeError(`refresh_rate must be one of ${SUPPORTED_REFRESH_RATES.join(', ')}`);
      }
      return hz;
    }
    case 'mode': {
      const mode = resolveSpatialMode(value);
      if (!mode) throw new RangeError(`Unknown spatial mode: ${value}`);
      return mode.id;
    }
    case 'voice':
      return parseBoolean(value, false);
    default:
      throw new RangeError(`Unknown quick_control control: ${control}`);
  }
}

/**
 * Produces canonical, ordered payload objects for each remote envelope type.
 * Mirrors the Android protocol data classes field-for-field.
 */
export function canonicalizeRemotePayload(type, payload) {
  switch (type) {
    case 'trackpad_delta': {
      return clampTrackpadDelta(payload || {}, { delta: MAX_DELTA, scroll: MAX_DELTA });
    }
    case 'keyboard_text': {
      const source = payload && typeof payload === 'object' ? payload : {};
      let text = source.text === undefined || source.text === null ? '' : String(source.text);
      text = text.slice(0, MAX_REMOTE_TEXT_LENGTH);
      const keyCode = clampInt(source.keyCode, 0, MAX_KEY_CODE, 0);
      const modifiers = normalizeModifiers(source.modifiers);
      if (text.length === 0 && keyCode === 0) {
        throw new RangeError('keyboard_text requires non-empty text or a keyCode');
      }
      return { text, keyCode, modifiers };
    }
    case 'execute_aura_command': {
      const source = payload && typeof payload === 'object' ? payload : {};
      let command;
      if (source.commandJson !== undefined) command = source.commandJson;
      else if (source.command !== undefined) command = source.command;
      else if (typeof payload === 'string') command = payload;
      else throw new RangeError('execute_aura_command requires commandJson or command');
      const normalized = normalizeCommandObject(command);
      const commandJson = JSON.stringify({ name: normalized.name, parameters: normalized.parameters });
      if (commandJson.length > MAX_COMMAND_JSON_LENGTH) {
        throw new RangeError('execute_aura_command commandJson is too large');
      }
      return { commandJson };
    }
    case 'beam_url': {
      const source = payload && typeof payload === 'object' ? payload : {};
      const url = typeof source.url === 'string' ? source.url.trim() : '';
      if (!validateBeamUrl(url)) throw new RangeError('Invalid beam URL');
      const title = typeof source.title === 'string'
        ? source.title.slice(0, MAX_BEAM_TITLE_LENGTH)
        : '';
      return { url, title };
    }
    case 'quick_control': {
      const source = payload && typeof payload === 'object' ? payload : {};
      const control = normalizeQuickControl(source.control);
      const value = normalizeQuickValue(control, source.value);
      return { control, value };
    }
    case 'ping': {
      const source = payload && typeof payload === 'object' ? payload : {};
      const clientSeq = clampInt(source.clientSeq, 0, Number.MAX_SAFE_INTEGER, 0);
      const sentAtMs = clampInt(source.sentAtMs, 0, Number.MAX_SAFE_INTEGER, 0);
      return { clientSeq, sentAtMs };
    }
    default:
      throw new RangeError(`Unknown remote envelope type: ${type}`);
  }
}

/**
 * Builds canonical wire JSON for a companion remote control envelope.
 * Canonical key order: `type, sessionId, seq, timestampMs, payload`.
 *
 * @param {string} type one of REMOTE_ENVELOPE_TYPES
 * @param {object} payload type-specific message payload
 * @param {{ sessionId: string, seq: number, timestampMs: number }} meta
 * @returns {string} canonical JSON string
 */
export function buildRemoteEnvelope(type, payload = {}, meta = {}) {
  if (!REMOTE_ENVELOPE_TYPES.includes(type)) {
    throw new RangeError(`Unknown remote envelope type: ${type}`);
  }
  const info = meta && typeof meta === 'object' ? meta : {};
  const sessionId = typeof info.sessionId === 'string' ? info.sessionId.trim() : '';
  if (!sessionId) throw new TypeError('Envelope sessionId is required');
  const seq = finiteNumber(info.seq, NaN);
  if (!Number.isInteger(seq) || seq < 0 || seq > Number.MAX_SAFE_INTEGER) {
    throw new RangeError('Envelope seq must be a non-negative integer');
  }
  const timestampMs = finiteNumber(info.timestampMs, NaN);
  if (!Number.isFinite(timestampMs) || timestampMs < 0) {
    throw new RangeError('Envelope timestampMs must be a non-negative finite number');
  }
  const normalizedPayload = canonicalizeRemotePayload(type, payload);
  const envelope = {
    type,
    sessionId,
    seq,
    timestampMs: Math.floor(timestampMs),
    payload: normalizedPayload,
  };
  return JSON.stringify(envelope);
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. Trackpad inertia model
 * ───────────────────────────────────────────────────────────────────────────── */

export function createInertiaState(initial = {}) {
  const source = initial && typeof initial === 'object' ? initial : {};
  const maxV = TRACKPAD_INERTIA_MAX_VELOCITY;
  const vx = clamp(finiteNumber(source.vx, 0), -maxV, maxV);
  const vy = clamp(finiteNumber(source.vy, 0), -maxV, maxV);
  const scrollVx = clamp(finiteNumber(source.scrollVx, 0), -maxV, maxV);
  const scrollVy = clamp(finiteNumber(source.scrollVy, 0), -maxV, maxV);
  const speed = Math.hypot(vx, vy);
  const scrollSpeed = Math.hypot(scrollVx, scrollVy);
  const active = Boolean(source.active)
    && (speed >= TRACKPAD_INERTIA_MIN_SPEED || scrollSpeed >= TRACKPAD_INERTIA_MIN_SPEED);
  return { vx, vy, scrollVx, scrollVy, active };
}

/**
 * Advances a trackpad inertia state by `dtMs` milliseconds with exponential
 * decay. Returns the next inertia state plus the displacement for this step.
 */
export function stepTrackpadInertia(state, dtMs) {
  const current = createInertiaState(state || {});
  const dt = clamp(finiteNumber(dtMs, 0), 0, 250);
  const speed = Math.hypot(current.vx, current.vy);
  const scrollSpeed = Math.hypot(current.scrollVx, current.scrollVy);
  const activeBefore = current.active
    && dt > 0
    && (speed >= TRACKPAD_INERTIA_MIN_SPEED || scrollSpeed >= TRACKPAD_INERTIA_MIN_SPEED);
  if (!activeBefore) {
    const idle = createInertiaState({ active: false });
    return { inertia: idle, delta: { dx: 0, dy: 0, scrollDx: 0, scrollDy: 0 }, active: false };
  }
  const dtSec = dt / 1000;
  const delta = {
    dx: current.vx * dtSec,
    dy: current.vy * dtSec,
    scrollDx: current.scrollVx * dtSec,
    scrollDy: current.scrollVy * dtSec,
  };
  const decay = Math.exp(-dt / TRACKPAD_INERTIA_TAU_MS);
  const next = {
    vx: current.vx * decay,
    vy: current.vy * decay,
    scrollVx: current.scrollVx * decay,
    scrollVy: current.scrollVy * decay,
  };
  const nextSpeed = Math.hypot(next.vx, next.vy);
  const nextScroll = Math.hypot(next.scrollVx, next.scrollVy);
  const active = nextSpeed >= TRACKPAD_INERTIA_MIN_SPEED || nextScroll >= TRACKPAD_INERTIA_MIN_SPEED;
  if (!active) {
    next.vx = 0;
    next.vy = 0;
    next.scrollVx = 0;
    next.scrollVy = 0;
  }
  return {
    inertia: { ...next, active },
    delta,
    active,
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 5. Session controller
 * ───────────────────────────────────────────────────────────────────────────── */

function defaultMode() {
  return SPATIAL_MODES[0];
}

/**
 * Creates the companion session controller managing:
 *  - connection state DISCONNECTED -> PAIRING -> PAIRED_DEMO | PAIRED_LAN
 *  - monotonic per-session envelope sequence numbers & timestamps
 *  - trackpad delta clamping, taps and inertia decay
 *  - quick controls: dimming 0..5, volume 0..100, refresh 72|90|120, 5 modes, voice
 *  - a live JSON packet log capped at 40 entries (newest first)
 *
 * `transport` is optional and only used for LAN sessions:
 *   `{ send(jsonString, envelope), close?() }`
 * Demo sessions always use the built-in zero-hardware loopback.
 */
export function createCompanionSessionController(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const transport = opts.transport && typeof opts.transport === 'object' ? opts.transport : null;
  const nowFn = typeof opts.now === 'function' ? opts.now : () => Date.now();
  const onStateChange = typeof opts.onStateChange === 'function' ? opts.onStateChange : null;
  const onPacket = typeof opts.onPacket === 'function' ? opts.onPacket : null;
  const logLimit = clampInt(opts.packetLogLimit, 1, PACKET_LOG_LIMIT, PACKET_LOG_LIMIT);

  let connection = SESSION_STATES.DISCONNECTED;
  let host = '';
  let pin = '';
  let sessionId = null;
  let transportMode = null;
  let seq = 0;
  let pairingNonce = 0;
  let totalSent = 0;
  let lastError = null;
  let packets = [];
  let nextPacketId = 1;

  let mode = defaultMode();
  let dimming = mode.dimming;
  let volume = DEFAULT_VOLUME;
  let refreshRateHz = DEFAULT_REFRESH_RATE;
  let voiceActive = false;
  let inertia = createInertiaState({ active: false });

  function readNowMs() {
    const value = finiteNumber(safeCall(nowFn), Date.now());
    return Math.max(0, Math.floor(value));
  }

  function isPairedState() {
    return connection === SESSION_STATES.PAIRED_DEMO || connection === SESSION_STATES.PAIRED_LAN;
  }

  function buildState() {
    const currentMode = resolveSpatialMode(mode.id) || defaultMode();
    return {
      connection,
      paired: isPairedState(),
      demo: connection === SESSION_STATES.PAIRED_DEMO,
      lan: connection === SESSION_STATES.PAIRED_LAN,
      pairing: connection === SESSION_STATES.PAIRING,
      host,
      pin,
      sessionId,
      transport: transportMode,
      seq,
      dimming,
      volume,
      refreshRateHz,
      refreshRate: refreshRateHz,
      modeId: currentMode.id,
      modeLabel: currentMode.label,
      mode: currentMode,
      voiceActive,
      inertia: {
        ...inertia,
        speed: round2(Math.hypot(inertia.vx, inertia.vy)),
      },
      packets: packets.map((entry) => cloneEntry(entry)),
      packetLog: packets.map((entry) => cloneEntry(entry)),
      packetCount: packets.length,
      packetLimit: logLimit,
      totalPacketsSent: totalSent,
      lastPacket: packets.length > 0 ? cloneEntry(packets[0]) : null,
      lastError,
    };
  }

  function notifyStateChange(previous, detail = {}) {
    if (!onStateChange) return;
    safeCall(onStateChange, buildState(), previous, connection, detail);
  }

  function setConnection(next, detail = {}) {
    const previous = connection;
    connection = next;
    if (previous !== next) notifyStateChange(previous, detail);
  }

  function resetControls() {
    mode = defaultMode();
    dimming = mode.dimming;
    volume = DEFAULT_VOLUME;
    refreshRateHz = DEFAULT_REFRESH_RATE;
    voiceActive = false;
    inertia = createInertiaState({ active: false });
  }

  function resetDraftSession() {
    sessionId = null;
    seq = 0;
    totalSent = 0;
    lastError = null;
    resetControls();
  }

  function appendPacket(entry) {
    packets.unshift(entry);
    if (packets.length > logLimit) packets.length = logLimit;
  }

  function sendEnvelope(type, payloadOrFactory) {
    if (!isPairedState()) return null;
    const timestampMs = readNowMs();
    const nextSeq = seq + 1;
    const payload = typeof payloadOrFactory === 'function'
      ? payloadOrFactory(nextSeq, timestampMs)
      : payloadOrFactory;
    let json;
    try {
      json = buildRemoteEnvelope(type, payload, {
        sessionId: sessionId || '',
        seq: nextSeq,
        timestampMs,
      });
    } catch (error) {
      lastError = error && error.message ? error.message : String(error);
      return null;
    }
    const envelope = JSON.parse(json);
    seq = nextSeq;
    const usesTransport = transportMode === 'lan'
      && transport !== null
      && typeof transport.send === 'function';
    const entry = {
      id: nextPacketId++,
      direction: 'out',
      type,
      seq: nextSeq,
      timestampMs,
      sessionId: sessionId || '',
      json,
      envelope,
      transport: transportMode || 'loopback',
      delivered: true,
      loopback: !usesTransport,
    };
    if (usesTransport) {
      try {
        const result = transport.send(json, JSON.parse(json));
        if (result && typeof result.then === 'function') {
          result.catch((error) => {
            lastError = error && error.message ? error.message : String(error);
          });
        }
      } catch (error) {
        entry.delivered = false;
        entry.error = error && error.message ? error.message : String(error);
        lastError = entry.error;
      }
    }
    if (entry.delivered && !usesTransport) lastError = null;
    totalSent += 1;
    appendPacket(entry);
    const copy = cloneEntry(entry);
    if (onPacket) safeCall(onPacket, cloneEntry(copy));
    return copy;
  }

  /* ── Pairing lifecycle ─────────────────────────────────────────────────── */

  function fail(error) {
    lastError = error;
    return { ok: false, error, connection, host };
  }

  function pairDemo() {
    resetDraftSession();
    host = DEMO_HOST;
    pin = '';
    transportMode = 'demo';
    sessionId = DEMO_SESSION_ID;
    setConnection(SESSION_STATES.PAIRING, { mode: 'demo', host });
    setConnection(SESSION_STATES.PAIRED_DEMO, { mode: 'demo', sessionId });
    lastError = null;
    return {
      ok: true,
      connection,
      host,
      sessionId,
      mode: 'demo',
    };
  }

  function beginPairing(hostOrOptions, maybePin) {
    let rawHost = hostOrOptions;
    let rawPin = maybePin;
    if (hostOrOptions && typeof hostOrOptions === 'object') {
      rawHost = hostOrOptions.host;
      rawPin = hostOrOptions.pin;
    }
    if (!validateLanHost(rawHost)) return fail('invalid_host');
    if (!validatePairingPin(rawPin)) return fail('invalid_pin');
    resetDraftSession();
    host = rawHost.trim().toLowerCase();
    pin = rawPin;
    transportMode = 'lan';
    setConnection(SESSION_STATES.PAIRING, { mode: 'lan', host });
    lastError = null;
    return { ok: true, connection, host, mode: 'lan' };
  }

  function completePairingLan() {
    if (connection !== SESSION_STATES.PAIRING || transportMode !== 'lan') {
      return fail('not_pairing');
    }
    pairingNonce += 1;
    const timestampMs = readNowMs();
    const pendingPin = pin;
    sessionId = `lan-${hashString(`${host}|${pendingPin}|${timestampMs}|${pairingNonce}`)}`;
    seq = 0;
    pin = '';
    setConnection(SESSION_STATES.PAIRED_LAN, { mode: 'lan', host, sessionId });
    lastError = null;
    return { ok: true, connection, host, sessionId, mode: 'lan' };
  }

  function pairLan(hostOrOptions, maybePin) {
    const started = beginPairing(hostOrOptions, maybePin);
    if (!started.ok) return started;
    return completePairingLan();
  }

  function completePairingDemo() {
    if (connection !== SESSION_STATES.PAIRING) return fail('not_pairing');
    host = host || DEMO_HOST;
    transportMode = 'demo';
    pin = '';
    sessionId = DEMO_SESSION_ID;
    seq = 0;
    setConnection(SESSION_STATES.PAIRED_DEMO, { mode: 'demo', sessionId });
    lastError = null;
    return { ok: true, connection, host, sessionId, mode: 'demo' };
  }

  function disconnect() {
    const previous = connection;
    const wasActive = previous !== SESSION_STATES.DISCONNECTED;
    if (wasActive && transport && typeof transport.close === 'function') {
      try { transport.close(); } catch { /* ignore transport teardown errors */ }
    }
    sessionId = null;
    host = '';
    pin = '';
    transportMode = null;
    seq = 0;
    lastError = null;
    resetControls();
    setConnection(SESSION_STATES.DISCONNECTED, { previous });
    return { ok: true, connection: SESSION_STATES.DISCONNECTED, host: '', sessionId: null };
  }

  /* ── Quick controls ─────────────────────────────────────────────────────── */

  function applyMode(modeId) {
    const resolved = resolveSpatialMode(modeId);
    if (!resolved) return null;
    mode = resolved;
    dimming = resolved.dimming;
    refreshRateHz = resolved.refreshRateHz;
    return resolved;
  }

  function sendQuickControl(control, value) {
    if (!isPairedState()) return null;
    let normalizedControl;
    let normalizedValue;
    try {
      normalizedControl = normalizeQuickControl(control);
      normalizedValue = normalizeQuickValue(normalizedControl, value);
    } catch (error) {
      lastError = error && error.message ? error.message : String(error);
      return null;
    }
    switch (normalizedControl) {
      case 'dimming':
        dimming = normalizedValue;
        break;
      case 'volume':
        volume = normalizedValue;
        break;
      case 'refresh_rate':
        refreshRateHz = normalizedValue;
        break;
      case 'mode':
        applyMode(normalizedValue);
        break;
      case 'voice':
        voiceActive = normalizedValue;
        break;
      default:
        break;
    }
    return sendEnvelope('quick_control', { control: normalizedControl, value: normalizedValue });
  }

  function setDimming(level) {
    return sendQuickControl('dimming', level);
  }

  function setVolume(percent) {
    return sendQuickControl('volume', percent);
  }

  function setRefreshRate(hz) {
    return sendQuickControl('refresh_rate', hz);
  }

  function setMode(modeId) {
    return sendQuickControl('mode', modeId);
  }

  function setVoiceOrb(active) {
    return sendQuickControl('voice', Boolean(active));
  }

  function toggleVoiceOrb() {
    return sendQuickControl('voice', !voiceActive);
  }

  /* ── Input, keyboard, commands, beam, ping ──────────────────────────────── */

  function emitTrackpadDelta(delta = {}) {
    if (!isPairedState()) return null;
    const payload = clampTrackpadDelta(delta);
    if (
      payload.dx === 0
      && payload.dy === 0
      && payload.scrollDx === 0
      && payload.scrollDy === 0
      && payload.tapKind === 'none'
    ) {
      return null;
    }
    return sendEnvelope('trackpad_delta', payload);
  }

  function trackpadTap(kind = 'tap', tapOptions = {}) {
    const tapKind = normalizeTapKind(kind);
    if (tapKind === 'none') return null;
    const info = tapOptions && typeof tapOptions === 'object' ? tapOptions : {};
    const defaultFingers = tapKind === 'two_finger_tap' ? 2 : 1;
    return sendEnvelope('trackpad_delta', {
      dx: 0,
      dy: 0,
      scrollDx: 0,
      scrollDy: 0,
      fingers: info.fingers ?? defaultFingers,
      tapKind,
    });
  }

  function setInertiaVelocity(velocity = {}) {
    if (!isPairedState()) {
      inertia = createInertiaState({ active: false });
      return false;
    }
    const source = velocity && typeof velocity === 'object' ? velocity : {};
    const next = createInertiaState({
      vx: source.vx,
      vy: source.vy,
      scrollVx: source.scrollVx,
      scrollVy: source.scrollVy,
      active: true,
    });
    inertia = next;
    return next.active;
  }

  function stopInertia() {
    inertia = createInertiaState({ active: false });
    return true;
  }

  function stepInertia(dtMs) {
    if (!isPairedState()) {
      stopInertia();
      return null;
    }
    const result = stepTrackpadInertia(inertia, dtMs);
    inertia = result.inertia;
    if (!result.delta) return null;
    const { dx, dy, scrollDx, scrollDy } = result.delta;
    if (
      Math.abs(dx) < 0.005
      && Math.abs(dy) < 0.005
      && Math.abs(scrollDx) < 0.005
      && Math.abs(scrollDy) < 0.005
    ) {
      return null;
    }
    return sendEnvelope('trackpad_delta', {
      dx,
      dy,
      scrollDx,
      scrollDy,
      fingers: Math.abs(scrollDx) + Math.abs(scrollDy) > 0 ? 2 : 1,
      tapKind: 'none',
    });
  }

  function sendKeyboardText(input, maybeOptions) {
    if (!isPairedState()) return null;
    let text = '';
    let keyCode = 0;
    let modifiers = [];
    if (input && typeof input === 'object') {
      text = input.text ?? '';
      keyCode = input.keyCode ?? 0;
      modifiers = input.modifiers ?? [];
    } else {
      text = input ?? '';
      if (maybeOptions && typeof maybeOptions === 'object') {
        keyCode = maybeOptions.keyCode ?? 0;
        modifiers = maybeOptions.modifiers ?? [];
      }
    }
    const textValue = String(text).slice(0, MAX_REMOTE_TEXT_LENGTH);
    const keyValue = clampInt(keyCode, 0, MAX_KEY_CODE, 0);
    if (textValue.length === 0 && keyValue === 0) return null;
    return sendEnvelope('keyboard_text', {
      text: textValue,
      keyCode: keyValue,
      modifiers: normalizeModifiers(modifiers),
    });
  }

  function executeAuraCommand(command) {
    if (!isPairedState()) return null;
    return sendEnvelope('execute_aura_command', { command });
  }

  function beamUrl(urlOrOptions, maybeTitle = '') {
    if (!isPairedState()) return null;
    let url = urlOrOptions;
    let title = maybeTitle;
    if (urlOrOptions && typeof urlOrOptions === 'object') {
      url = urlOrOptions.url;
      title = urlOrOptions.title ?? '';
    }
    if (!validateBeamUrl(url)) {
      lastError = 'invalid_url';
      return null;
    }
    return sendEnvelope('beam_url', {
      url: String(url).trim(),
      title: typeof title === 'string' ? title : '',
    });
  }

  function ping() {
    if (!isPairedState()) return null;
    return sendEnvelope('ping', (clientSeq, sentAtMs) => ({ clientSeq, sentAtMs }));
  }

  function receivePacket(raw) {
    let json = null;
    let envelope = null;
    try {
      if (typeof raw === 'string') {
        json = raw;
        envelope = JSON.parse(raw);
      } else if (raw && typeof raw === 'object') {
        envelope = JSON.parse(JSON.stringify(raw));
        json = JSON.stringify(envelope);
      }
    } catch {
      lastError = 'invalid_packet_json';
      return null;
    }
    if (!envelope || typeof envelope !== 'object' || !REMOTE_ENVELOPE_TYPES.includes(envelope.type)) {
      lastError = 'invalid_packet_type';
      return null;
    }
    const entry = {
      id: nextPacketId++,
      direction: 'in',
      type: envelope.type,
      seq: Number.isFinite(Number(envelope.seq)) ? Number(envelope.seq) : 0,
      timestampMs: Number.isFinite(Number(envelope.timestampMs)) ? Math.floor(Number(envelope.timestampMs)) : 0,
      sessionId: typeof envelope.sessionId === 'string' ? envelope.sessionId : '',
      json,
      envelope,
      transport: transportMode || 'loopback',
      delivered: true,
      loopback: true,
    };
    appendPacket(entry);
    const copy = cloneEntry(entry);
    if (onPacket) safeCall(onPacket, cloneEntry(copy));
    return copy;
  }

  function clearPacketLog() {
    packets = [];
    return true;
  }

  return {
    getState: buildState,
    pairDemo,
    beginPairing,
    completePairingLan,
    completePairingDemo,
    pairLan,
    disconnect,
    sendQuickControl,
    setDimming,
    setVolume,
    setRefreshRate,
    setMode,
    setVoiceOrb,
    toggleVoiceOrb,
    emitTrackpadDelta,
    trackpadTap,
    setInertiaVelocity,
    stopInertia,
    stepInertia,
    sendKeyboardText,
    executeAuraCommand,
    beamUrl,
    ping,
    receivePacket,
    clearPacketLog,
  };
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 6. Markup, canvas rendering and styles
 * ───────────────────────────────────────────────────────────────────────────── */

const PUCK_TOUCHPAD_DEFAULT_WIDTH = 640;
const PUCK_TOUCHPAD_DEFAULT_HEIGHT = 300;

function buildPacketLogItems(packets) {
  if (!Array.isArray(packets) || packets.length === 0) {
    return '<li class="pcw-packet-empty">No packets yet — pair to start streaming wire JSON.</li>';
  }
  return packets.map((entry) => {
    const direction = entry && entry.direction === 'in' ? 'RX' : 'TX';
    const seq = escapeHtml(entry?.seq ?? 0);
    const type = escapeHtml(entry?.type ?? 'packet');
    const timestampMs = escapeHtml(entry?.timestampMs ?? 0);
    const payload = escapeHtml(JSON.stringify(entry?.envelope?.payload ?? {}));
    const cls = entry && entry.direction === 'in' ? ' pcw-packet-in' : '';
    const failed = entry && entry.delivered === false ? ' pcw-packet-failed' : '';
    return `<li class="pcw-packet-item${cls}${failed}" data-pcw-packet-seq="${seq}">`
      + `<span class="pcw-packet-dir">${direction}</span>`
      + `<span class="pcw-packet-type">${type}</span>`
      + `<span class="pcw-packet-seq">#${seq}</span>`
      + `<span class="pcw-packet-time">${timestampMs}</span>`
      + `<code class="pcw-packet-payload">${payload}</code>`
      + '</li>';
  }).join('');
}

/**
 * Builds the obsidian-glass handheld Compute Puck companion markup. All
 * interpolated values are escaped; safe for SSR and Node tests.
 */
export function buildPuckCompanionMarkup(state = {}) {
  const source = state && typeof state === 'object' ? state : {};
  const connection = Object.values(SESSION_STATES).includes(source.connection)
    ? source.connection
    : SESSION_STATES.DISCONNECTED;
  const paired = connection === SESSION_STATES.PAIRED_DEMO || connection === SESSION_STATES.PAIRED_LAN;
  const mode = resolveSpatialMode(source.modeId) || defaultMode();
  const dimming = clampInt(source.dimming, QUICK_DIMMING_MIN, QUICK_DIMMING_MAX, mode.dimming);
  const volume = clampInt(source.volume, BOSE_VOLUME_MIN, BOSE_VOLUME_MAX, DEFAULT_VOLUME);
  const refreshRateHz = SUPPORTED_REFRESH_RATES.includes(Number(source.refreshRateHz))
    ? Number(source.refreshRateHz)
    : DEFAULT_REFRESH_RATE;
  const voiceActive = Boolean(source.voiceActive);
  const host = typeof source.host === 'string' && source.host ? source.host : '';
  const pin = typeof source.pin === 'string' ? source.pin : '';
  const sessionId = typeof source.sessionId === 'string' && source.sessionId ? source.sessionId : '—';
  const notice = typeof source.notice === 'string' && source.notice
    ? source.notice
    : 'Pair with Aura on your Wi-Fi — or tap Demo Loopback Mode to test every control with zero hardware.';
  const noticeTone = typeof source.noticeTone === 'string' ? source.noticeTone : 'info';
  const packets = Array.isArray(source.packets) ? source.packets : [];
  const lastEnvelope = packets.length > 0 && packets[0] && packets[0].envelope
    ? JSON.stringify(packets[0].envelope, null, 2)
    : 'Awaiting first packet…';
  const pips = Array.from({ length: QUICK_DIMMING_MAX + 1 }, (_, index) => (
    `<span class="pcw-pip${index < dimming ? ' is-active' : ''}" data-pcw-pip="${index}"></span>`
  )).join('');
  const refreshButtons = SUPPORTED_REFRESH_RATES.map((hz) => {
    const active = hz === refreshRateHz;
    return `<button type="button" class="pcw-pill${active ? ' is-active' : ''}" data-pcw-action="set-refresh" data-pcw-refresh="${hz}" aria-pressed="${active}">${hz} Hz</button>`;
  }).join('');
  const modeButtons = SPATIAL_MODES.map((item) => {
    const active = item.id === mode.id;
    return `<button type="button" class="pcw-mode${active ? ' is-active' : ''}" data-pcw-action="set-mode" data-pcw-mode="${item.id}" aria-pressed="${active}" style="--pcw-accent:${item.accent}">`
      + `<span class="pcw-mode-glyph" aria-hidden="true">${item.glyph}</span>`
      + `<span class="pcw-mode-copy"><strong>${escapeHtml(item.label)}</strong>`
      + `<small>Dim ${item.dimming} · ${item.refreshRateHz} Hz</small></span>`
      + '</button>';
  }).join('');

  return `<div class="pcw-demo" data-pcw-root data-connection="${escapeHtml(connection)}">
  <div class="pcw-puck">
    <header class="pcw-head">
      <div class="pcw-brand">
        <span class="pcw-mark" aria-hidden="true">◈</span>
        <div>
          <p class="pcw-kicker">COMPUTE PUCK · LAN COMPANION</p>
          <h2 class="pcw-title">Remote Simulator</h2>
        </div>
      </div>
      <span class="pcw-status" data-pcw-connection data-state="${escapeHtml(connection)}">${escapeHtml(connection)}</span>
    </header>

    <section class="pcw-pair" aria-label="LAN pairing">
      <div class="pcw-pair-grid">
        <label class="pcw-field">
          <span>LAN host</span>
          <input data-pcw-input="host" type="text" inputmode="url" autocomplete="off" spellcheck="false" placeholder="aura.local or 192.168.1.42" value="${escapeHtml(host)}">
        </label>
        <label class="pcw-field pcw-field-pin">
          <span>6-digit PIN</span>
          <input data-pcw-input="pin" type="text" inputmode="numeric" maxlength="6" autocomplete="one-time-code" placeholder="000000" value="${escapeHtml(pin)}">
        </label>
      </div>
      <div class="pcw-pair-actions">
        <button type="button" class="pcw-btn pcw-btn-primary" data-pcw-action="pair-lan">Pair over LAN</button>
        <button type="button" class="pcw-btn pcw-btn-demo" data-pcw-action="pair-demo">⚡ Demo Loopback Mode</button>
        <button type="button" class="pcw-btn pcw-btn-ghost" data-pcw-action="disconnect"${paired ? '' : ' disabled aria-disabled="true"'}>Disconnect</button>
      </div>
      <p class="pcw-notice" data-pcw-notice data-tone="${escapeHtml(noticeTone)}" aria-live="polite">${escapeHtml(notice)}</p>
    </section>

    <section class="pcw-pad-wrap" aria-label="Capacitive touchpad">
      <div class="pcw-pad-head">
        <span>Capacitive Touchpad</span>
        <span class="pcw-pad-hint" data-pcw-gesture-label>Tap · Drag · 2-finger scroll</span>
      </div>
      <canvas class="pcw-pad" data-pcw-canvas width="640" height="300" tabindex="0" aria-label="Compute Puck capacitive touchpad"></canvas>
      <div class="pcw-pad-meta">
        <span>1F pointer → TrackpadDelta</span>
        <span>2F scroll → TrackpadDelta</span>
        <span data-pcw-inertia-state>inertia idle</span>
      </div>
    </section>

    <section class="pcw-grid">
      <div class="pcw-card pcw-card-inputs">
        <h3>Quick Type + Beam</h3>
        <div class="pcw-row">
          <input data-pcw-input="keyboard" type="text" placeholder="Type to Aura…" aria-label="Keyboard text" autocomplete="off">
          <button type="button" class="pcw-btn" data-pcw-action="send-keyboard">Send</button>
        </div>
        <div class="pcw-row">
          <input data-pcw-input="beam-url" type="url" placeholder="https://… or bloodaura://…" aria-label="Beam URL" autocomplete="off">
          <button type="button" class="pcw-btn" data-pcw-action="beam-url">Beam</button>
        </div>
      </div>

      <div class="pcw-card pcw-card-dimmer">
        <div class="pcw-card-head">
          <h3>Electrochromic Dimmer</h3>
          <output data-pcw-dimming-out>${dimming} / ${QUICK_DIMMING_MAX}</output>
        </div>
        <input data-pcw-input="dimming" type="range" min="${QUICK_DIMMING_MIN}" max="${QUICK_DIMMING_MAX}" step="1" value="${dimming}" aria-label="Electrochromic dimming level">
        <div class="pcw-pips" data-pcw-dimming-pips aria-hidden="true">${pips}</div>
      </div>

      <div class="pcw-card pcw-card-volume">
        <div class="pcw-card-head">
          <h3>Bose Open-Ear Volume</h3>
          <output data-pcw-volume-out>${volume}%</output>
        </div>
        <input data-pcw-input="volume" type="range" min="${BOSE_VOLUME_MIN}" max="${BOSE_VOLUME_MAX}" step="1" value="${volume}" aria-label="Bose open-ear volume">
        <div class="pcw-meter" aria-hidden="true"><span data-pcw-volume-bar style="width:${volume}%"></span></div>
      </div>

      <div class="pcw-card pcw-card-voice">
        <h3>NeuTTS Voice Orb</h3>
        <button type="button" class="pcw-orb${voiceActive ? ' is-active' : ''}" data-pcw-action="voice-orb" aria-pressed="${voiceActive}">
          <span class="pcw-orb-core" aria-hidden="true"></span>
          <span class="pcw-orb-label" data-pcw-voice-label>${voiceActive ? 'Listening… release to stop' : 'Hold to Talk'}</span>
        </button>
      </div>
    </section>

    <section class="pcw-section">
      <h3>Display Refresh</h3>
      <div class="pcw-pills" data-pcw-refresh-group>${refreshButtons}</div>
    </section>

    <section class="pcw-section">
      <h3>Spatial Modes</h3>
      <div class="pcw-modes">${modeButtons}</div>
    </section>

    <section class="pcw-inspector" aria-label="Live wire protocol inspector">
      <div class="pcw-inspector-head">
        <h3>Wire Protocol Inspector</h3>
        <span class="pcw-packet-count" data-pcw-packet-count>${packets.length} / ${PACKET_LOG_LIMIT}</span>
        <button type="button" class="pcw-btn pcw-btn-ghost pcw-btn-small" data-pcw-action="clear-log">Clear</button>
      </div>
      <pre class="pcw-packet-json" data-pcw-packet-json>${escapeHtml(lastEnvelope)}</pre>
      <ol class="pcw-packet-list" data-pcw-packet-list>${buildPacketLogItems(packets)}</ol>
    </section>

    <footer class="pcw-foot">
      <span>bloodaura.lan.remote · canonical wire JSON</span>
      <span data-pcw-session>session: ${escapeHtml(sessionId)}${paired && source.transport ? ` · ${escapeHtml(source.transport)}` : ''}</span>
    </footer>
  </div>
</div>`;
}

function roundedRect(ctx, x, y, w, h, r) {
  const radius = Math.max(0, Math.min(r, w / 2, h / 2));
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.lineTo(x + w - radius, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + radius);
  ctx.lineTo(x + w, y + h - radius);
  ctx.quadraticCurveTo(x + w, y + h, x + w - radius, y + h);
  ctx.lineTo(x + radius, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - radius);
  ctx.lineTo(x, y + radius);
  ctx.quadraticCurveTo(x, y, x + radius, y);
  ctx.closePath();
}

/**
 * Draws the obsidian capacitive touchpad surface with pointer blobs and
 * inertia glow. Safe to call with any 2D context; returns false on error.
 */
export function drawPuckTouchpad(ctx, model = {}) {
  if (!ctx || typeof ctx !== 'object') return false;
  const info = model && typeof model === 'object' ? model : {};
  const width = clamp(Math.round(finiteNumber(info.width, PUCK_TOUCHPAD_DEFAULT_WIDTH)), 160, 4096);
  const height = clamp(Math.round(finiteNumber(info.height, PUCK_TOUCHPAD_DEFAULT_HEIGHT)), 120, 4096);
  const pointers = Array.isArray(info.pointers) ? info.pointers : [];
  const inertiaActive = Boolean(info.inertiaActive);
  const reducedMotion = Boolean(info.reducedMotion);
  const pulse = clamp(finiteNumber(info.pulse, 0), 0, 1);
  const accent = typeof info.accent === 'string' && info.accent ? info.accent : '#ff2e55';
  try {
    ctx.clearRect(0, 0, width, height);
    ctx.save();
    roundedRect(ctx, 1, 1, width - 2, height - 2, Math.min(28, height * 0.12));
    ctx.clip();

    const bg = typeof ctx.createLinearGradient === 'function'
      ? ctx.createLinearGradient(0, 0, 0, height)
      : null;
    if (bg && typeof bg.addColorStop === 'function') {
      bg.addColorStop(0, '#0b0c15');
      bg.addColorStop(0.55, '#070812');
      bg.addColorStop(1, '#03040a');
      ctx.fillStyle = bg;
    } else {
      ctx.fillStyle = '#070812';
    }
    ctx.fillRect(0, 0, width, height);

    const glowStrength = inertiaActive ? 0.3 + pulse * 0.18 : 0.16;
    if (typeof ctx.createRadialGradient === 'function') {
      const glow = ctx.createRadialGradient(width / 2, height / 2, 10, width / 2, height / 2, Math.max(width, height) * 0.62);
      if (glow && typeof glow.addColorStop === 'function') {
        glow.addColorStop(0, `rgba(255, 46, 85, ${glowStrength.toFixed(3)})`);
        glow.addColorStop(0.5, 'rgba(120, 20, 40, 0.08)');
        glow.addColorStop(1, 'rgba(0, 0, 0, 0)');
        ctx.fillStyle = glow;
        ctx.fillRect(0, 0, width, height);
      }
    }

    // Circuit grid.
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.045)';
    ctx.lineWidth = 1;
    const gridStep = Math.max(26, Math.round(width / 18));
    for (let x = gridStep; x < width; x += gridStep) {
      ctx.beginPath();
      ctx.moveTo(x, 0);
      ctx.lineTo(x, height);
      ctx.stroke();
    }
    for (let y = gridStep; y < height; y += gridStep) {
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(width, y);
      ctx.stroke();
    }

    // Capacitive rings.
    const cx = width / 2;
    const cy = height / 2;
    for (let i = 1; i <= 3; i += 1) {
      const radius = Math.min(width, height) * (0.1 + i * 0.095);
      ctx.beginPath();
      ctx.arc(cx, cy, radius, 0, Math.PI * 2);
      ctx.strokeStyle = i === 2 ? 'rgba(255, 46, 85, 0.22)' : 'rgba(255, 255, 255, 0.08)';
      ctx.lineWidth = i === 2 ? 1.5 : 1;
      ctx.stroke();
    }
    ctx.beginPath();
    ctx.moveTo(cx - 14, cy);
    ctx.lineTo(cx + 14, cy);
    ctx.moveTo(cx, cy - 14);
    ctx.lineTo(cx, cy + 14);
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.18)';
    ctx.stroke();

    // Pointer blobs.
    for (const pointer of pointers) {
      const u = clamp(finiteNumber(pointer?.u, 0.5), 0, 1);
      const v = clamp(finiteNumber(pointer?.v, 0.5), 0, 1);
      const px = u * width;
      const py = v * height;
      const pulseRadius = reducedMotion ? 0 : Math.sin(pulse * Math.PI * 2) * 3;
      const halo = typeof ctx.createRadialGradient === 'function'
        ? ctx.createRadialGradient(px, py, 2, px, py, 40 + pulseRadius)
        : null;
      if (halo && typeof halo.addColorStop === 'function') {
        halo.addColorStop(0, 'rgba(255, 92, 122, 0.55)');
        halo.addColorStop(0.45, 'rgba(255, 46, 85, 0.16)');
        halo.addColorStop(1, 'rgba(255, 46, 85, 0)');
        ctx.fillStyle = halo;
      } else {
        ctx.fillStyle = 'rgba(255, 46, 85, 0.25)';
      }
      ctx.beginPath();
      ctx.arc(px, py, 38 + pulseRadius, 0, Math.PI * 2);
      ctx.fill();
      ctx.beginPath();
      ctx.arc(px, py, 9, 0, Math.PI * 2);
      ctx.fillStyle = '#ffdfe6';
      ctx.fill();
      ctx.strokeStyle = accent;
      ctx.lineWidth = 2;
      ctx.stroke();
    }

    // Center engraving.
    ctx.fillStyle = 'rgba(255, 255, 255, 0.55)';
    ctx.font = `600 ${Math.max(10, Math.round(height * 0.042))}px ui-monospace, SFMono-Regular, Menlo, monospace`;
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillText('CAPACITIVE TOUCHPAD', cx, height - Math.max(20, height * 0.09));
    ctx.fillStyle = inertiaActive ? 'rgba(255, 120, 145, 0.9)' : 'rgba(255, 255, 255, 0.28)';
    ctx.font = `500 ${Math.max(9, Math.round(height * 0.034))}px ui-monospace, SFMono-Regular, Menlo, monospace`;
    ctx.fillText(
      inertiaActive ? 'INERTIA GLIDE ACTIVE' : pointers.length > 1 ? 'TWO-FINGER SCROLL' : pointers.length === 1 ? 'TRACKING' : 'TAP · DRAG · SCROLL',
      cx,
      Math.max(16, height * 0.1),
    );

    ctx.restore();
    ctx.strokeStyle = 'rgba(255, 255, 255, 0.1)';
    ctx.lineWidth = 1.5;
    roundedRect(ctx, 1, 1, width - 2, height - 2, Math.min(28, height * 0.12));
    ctx.stroke();
    return true;
  } catch {
    return false;
  }
}

export const PUCK_COMPANION_CSS = `
.pcw-demo {
  --pcw-bg: #05060b;
  --pcw-panel: rgba(18, 20, 32, 0.72);
  --pcw-panel-2: rgba(25, 27, 43, 0.58);
  --pcw-line: rgba(255, 255, 255, 0.09);
  --pcw-line-soft: rgba(255, 255, 255, 0.055);
  --pcw-text: #f5f6fb;
  --pcw-muted: #979bb2;
  --pcw-accent: #ff2e55;
  --pcw-accent-soft: rgba(255, 46, 85, 0.16);
  --pcw-ok: #34d399;
  --pcw-warn: #fbbf24;
  --pcw-radius: 22px;
  color: var(--pcw-text);
  font-family: "Inter", "SF Pro Display", system-ui, -apple-system, "Segoe UI", sans-serif;
  box-sizing: border-box;
  width: 100%;
  max-width: 1040px;
  margin: 0 auto;
  padding: 12px;
  background:
    radial-gradient(900px 480px at 50% -10%, rgba(255, 46, 85, 0.16), transparent 62%),
    radial-gradient(700px 420px at 100% 110%, rgba(56, 189, 248, 0.1), transparent 64%),
    var(--pcw-bg);
  border-radius: 30px;
  -webkit-tap-highlight-color: transparent;
}
.pcw-demo *, .pcw-demo *::before, .pcw-demo *::after { box-sizing: border-box; }
.pcw-demo button, .pcw-demo input { font: inherit; color: inherit; }
.pcw-puck {
  position: relative;
  display: grid;
  gap: 14px;
  padding: 18px;
  border-radius: var(--pcw-radius);
  border: 1px solid var(--pcw-line);
  background:
    linear-gradient(160deg, rgba(255, 255, 255, 0.075), rgba(255, 255, 255, 0.012) 38%, rgba(0, 0, 0, 0.35)),
    var(--pcw-panel);
  box-shadow:
    0 30px 80px rgba(0, 0, 0, 0.55),
    inset 0 1px 0 rgba(255, 255, 255, 0.11),
    inset 0 -1px 0 rgba(255, 255, 255, 0.03);
  backdrop-filter: blur(18px) saturate(1.2);
}
.pcw-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.pcw-brand { display: flex; align-items: center; gap: 12px; min-width: 0; }
.pcw-mark {
  display: grid;
  place-items: center;
  width: 44px;
  height: 44px;
  flex: 0 0 auto;
  border-radius: 14px;
  color: #fff;
  font-size: 22px;
  background: radial-gradient(circle at 32% 24%, #ff8098, #ff2e55 55%, #7d0f26);
  box-shadow: 0 10px 28px rgba(255, 46, 85, 0.4), inset 0 1px 0 rgba(255, 255, 255, 0.4);
}
.pcw-kicker {
  margin: 0;
  font-size: 10px;
  letter-spacing: 0.18em;
  font-weight: 700;
  color: var(--pcw-accent);
  text-transform: uppercase;
}
.pcw-title { margin: 2px 0 0; font-size: clamp(20px, 4vw, 26px); letter-spacing: -0.02em; font-weight: 700; }
.pcw-status {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 7px 12px;
  border-radius: 999px;
  border: 1px solid var(--pcw-line);
  background: rgba(255, 255, 255, 0.045);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  letter-spacing: 0.08em;
  font-weight: 700;
  color: var(--pcw-muted);
  white-space: nowrap;
}
.pcw-status::before {
  content: "";
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: currentColor;
  box-shadow: 0 0 10px currentColor;
}
.pcw-status[data-state="PAIRING"] { color: var(--pcw-warn); border-color: rgba(251, 191, 36, 0.35); }
.pcw-status[data-state="PAIRED_DEMO"] { color: #7dd3fc; border-color: rgba(125, 211, 252, 0.35); background: rgba(56, 189, 248, 0.1); }
.pcw-status[data-state="PAIRED_LAN"] { color: var(--pcw-ok); border-color: rgba(52, 211, 153, 0.35); background: rgba(52, 211, 153, 0.1); }

.pcw-pair {
  display: grid;
  gap: 10px;
  padding: 12px;
  border-radius: 16px;
  border: 1px solid var(--pcw-line-soft);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.035), rgba(0, 0, 0, 0.16));
}
.pcw-pair-grid { display: grid; grid-template-columns: minmax(0, 1.7fr) minmax(0, 1fr); gap: 10px; }
.pcw-field { display: grid; gap: 5px; min-width: 0; }
.pcw-field > span { font-size: 10px; font-weight: 700; letter-spacing: 0.12em; text-transform: uppercase; color: var(--pcw-muted); }
.pcw-demo input[type="text"],
.pcw-demo input[type="url"],
.pcw-demo input[type="password"] {
  width: 100%;
  min-height: 44px;
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid var(--pcw-line);
  background: rgba(5, 6, 12, 0.72);
  color: var(--pcw-text);
  outline: none;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}
.pcw-field-pin input { text-align: center; letter-spacing: 0.32em; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-weight: 700; }
.pcw-demo input:focus-visible { border-color: rgba(255, 46, 85, 0.7); box-shadow: 0 0 0 3px rgba(255, 46, 85, 0.2); }
.pcw-demo input::placeholder { color: rgba(151, 155, 178, 0.62); }
.pcw-pair-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.pcw-btn {
  min-height: 42px;
  padding: 9px 14px;
  border-radius: 12px;
  border: 1px solid var(--pcw-line);
  background: rgba(255, 255, 255, 0.07);
  color: var(--pcw-text);
  font-size: 13px;
  font-weight: 650;
  cursor: pointer;
  transition: transform 0.12s ease, background 0.16s ease, border-color 0.16s ease, opacity 0.16s ease;
}
.pcw-btn:hover { background: rgba(255, 255, 255, 0.12); }
.pcw-btn:active { transform: scale(0.975); }
.pcw-btn:focus-visible, .pcw-pill:focus-visible, .pcw-mode:focus-visible, .pcw-orb:focus-visible { outline: 2px solid var(--pcw-accent); outline-offset: 2px; }
.pcw-btn[disabled] { opacity: 0.42; cursor: not-allowed; }
.pcw-btn-primary { border-color: rgba(255, 46, 85, 0.5); background: linear-gradient(180deg, #ff4769, #d81b42); box-shadow: 0 10px 24px rgba(255, 46, 85, 0.25); }
.pcw-btn-primary:hover { background: linear-gradient(180deg, #ff5878, #e11d48); }
.pcw-btn-demo { border-color: rgba(125, 211, 252, 0.4); background: rgba(56, 189, 248, 0.12); color: #c9f0ff; }
.pcw-btn-ghost { background: transparent; color: var(--pcw-muted); }
.pcw-btn-small { min-height: 30px; padding: 5px 10px; font-size: 11px; border-radius: 9px; }
.pcw-notice { margin: 0; font-size: 12px; line-height: 1.45; color: var(--pcw-muted); min-height: 17px; }
.pcw-notice[data-tone="error"] { color: #ff8fa3; }
.pcw-notice[data-tone="success"] { color: #6ee7b7; }
.pcw-notice[data-tone="info"] { color: #a5c8ff; }

.pcw-pad-wrap {
  display: grid;
  gap: 8px;
  padding: 12px;
  border-radius: 18px;
  border: 1px solid var(--pcw-line-soft);
  background: rgba(0, 0, 0, 0.24);
}
.pcw-pad-head { display: flex; justify-content: space-between; gap: 10px; align-items: baseline; flex-wrap: wrap; font-size: 12px; font-weight: 650; }
.pcw-pad-hint { font-size: 11px; color: var(--pcw-muted); font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.pcw-pad {
  display: block;
  width: 100%;
  height: clamp(190px, 34vw, 300px);
  border-radius: 18px;
  background: #070812;
  touch-action: none;
  cursor: crosshair;
  user-select: none;
}
.pcw-pad-meta { display: flex; justify-content: space-between; gap: 8px; flex-wrap: wrap; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 10px; color: var(--pcw-muted); }

.pcw-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.pcw-card {
  display: grid;
  gap: 10px;
  align-content: start;
  padding: 13px;
  border-radius: 16px;
  border: 1px solid var(--pcw-line-soft);
  background: var(--pcw-panel-2);
}
.pcw-card h3, .pcw-section h3, .pcw-inspector h3 {
  margin: 0;
  font-size: 11px;
  letter-spacing: 0.11em;
  text-transform: uppercase;
  color: var(--pcw-muted);
  font-weight: 700;
}
.pcw-card-inputs { grid-column: 1 / -1; }
.pcw-row { display: flex; gap: 8px; align-items: stretch; }
.pcw-row input { flex: 1 1 auto; min-width: 0; }
.pcw-row .pcw-btn { flex: 0 0 auto; }
.pcw-card-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.pcw-card output { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 13px; font-weight: 700; color: var(--pcw-text); }
.pcw-demo input[type="range"] {
  width: 100%;
  height: 28px;
  accent-color: var(--pcw-accent);
  cursor: pointer;
  background: transparent;
}
.pcw-pips { display: grid; grid-template-columns: repeat(6, 1fr); gap: 5px; }
.pcw-pip { height: 7px; border-radius: 999px; background: rgba(255, 255, 255, 0.09); transition: background 0.16s ease, box-shadow 0.16s ease; }
.pcw-pip.is-active { background: linear-gradient(90deg, #ff2e55, #ff8098); box-shadow: 0 0 12px rgba(255, 46, 85, 0.45); }
.pcw-meter { height: 7px; border-radius: 999px; background: rgba(255, 255, 255, 0.08); overflow: hidden; }
.pcw-meter span { display: block; height: 100%; border-radius: inherit; background: linear-gradient(90deg, #38bdf8, #34d399); transition: width 0.16s ease; }
.pcw-card-voice { align-content: space-between; }
.pcw-orb {
  position: relative;
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 58px;
  padding: 10px 14px;
  border-radius: 999px;
  border: 1px solid rgba(255, 46, 85, 0.35);
  background: radial-gradient(circle at 22% 50%, rgba(255, 46, 85, 0.24), rgba(20, 10, 18, 0.85) 62%);
  cursor: pointer;
  touch-action: none;
  user-select: none;
  color: #ffe3e9;
  font-weight: 700;
  font-size: 13px;
  transition: box-shadow 0.16s ease, border-color 0.16s ease, transform 0.12s ease;
}
.pcw-orb:active { transform: scale(0.985); }
.pcw-orb-core {
  width: 28px;
  height: 28px;
  flex: 0 0 auto;
  border-radius: 50%;
  background: radial-gradient(circle at 35% 30%, #fff, #ff6b86 45%, #c1123a);
  box-shadow: 0 0 18px rgba(255, 46, 85, 0.55);
}
.pcw-orb.is-active { border-color: #ff8098; box-shadow: 0 0 0 3px rgba(255, 46, 85, 0.2), 0 0 34px rgba(255, 46, 85, 0.4); }
.pcw-orb.is-active .pcw-orb-core { animation: pcw-orb-pulse 0.9s ease-in-out infinite; }

.pcw-section { display: grid; gap: 8px; }
.pcw-pills { display: flex; gap: 8px; flex-wrap: wrap; }
.pcw-pill {
  flex: 1 1 90px;
  min-height: 40px;
  padding: 8px 14px;
  border-radius: 999px;
  border: 1px solid var(--pcw-line);
  background: rgba(255, 255, 255, 0.045);
  color: var(--pcw-muted);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
  transition: background 0.16s ease, color 0.16s ease, border-color 0.16s ease;
}
.pcw-pill.is-active { color: #fff; border-color: rgba(52, 211, 153, 0.55); background: rgba(52, 211, 153, 0.16); box-shadow: inset 0 0 18px rgba(52, 211, 153, 0.12); }
.pcw-modes { display: grid; grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 8px; }
.pcw-mode {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 62px;
  padding: 9px 10px;
  text-align: left;
  border-radius: 14px;
  border: 1px solid var(--pcw-line);
  background: rgba(255, 255, 255, 0.04);
  cursor: pointer;
  transition: background 0.16s ease, border-color 0.16s ease, transform 0.12s ease;
}
.pcw-mode:hover { background: rgba(255, 255, 255, 0.075); }
.pcw-mode:active { transform: scale(0.985); }
.pcw-mode.is-active { border-color: color-mix(in srgb, var(--pcw-accent, #ff2e55) 70%, white 10%); background: linear-gradient(160deg, color-mix(in srgb, var(--pcw-accent, #ff2e55) 24%, transparent), rgba(255, 255, 255, 0.05)); box-shadow: 0 10px 24px rgba(0, 0, 0, 0.3), inset 0 0 22px color-mix(in srgb, var(--pcw-accent, #ff2e55) 15%, transparent); }
.pcw-mode-glyph { font-size: 18px; color: var(--pcw-accent, #ff2e55); flex: 0 0 auto; }
.pcw-mode-copy { display: grid; gap: 2px; min-width: 0; }
.pcw-mode-copy strong { font-size: 12px; line-height: 1.15; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.pcw-mode-copy small { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 9px; color: var(--pcw-muted); white-space: nowrap; }

.pcw-inspector {
  display: grid;
  gap: 8px;
  padding: 13px;
  border-radius: 16px;
  border: 1px solid var(--pcw-line-soft);
  background: rgba(0, 0, 0, 0.34);
}
.pcw-inspector-head { display: flex; align-items: center; gap: 8px; }
.pcw-inspector-head h3 { flex: 1 1 auto; }
.pcw-packet-count { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 10px; color: var(--pcw-muted); }
.pcw-packet-json {
  margin: 0;
  max-height: 190px;
  overflow: auto;
  padding: 11px 12px;
  border-radius: 12px;
  border: 1px solid var(--pcw-line-soft);
  background: #05060c;
  color: #ffd5de;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-word;
}
.pcw-packet-list { list-style: none; margin: 0; padding: 0; display: grid; gap: 5px; max-height: 220px; overflow: auto; }
.pcw-packet-item {
  display: grid;
  grid-template-columns: 30px minmax(0, 1fr) auto auto;
  gap: 4px 8px;
  align-items: center;
  padding: 7px 9px;
  border-radius: 9px;
  border: 1px solid var(--pcw-line-soft);
  background: rgba(255, 255, 255, 0.03);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 10px;
}
.pcw-packet-item.pcw-packet-in { border-color: rgba(52, 211, 153, 0.3); }
.pcw-packet-item.pcw-packet-failed { border-color: rgba(255, 46, 85, 0.45); }
.pcw-packet-dir { font-weight: 800; color: var(--pcw-accent); }
.pcw-packet-in .pcw-packet-dir { color: var(--pcw-ok); }
.pcw-packet-type { color: var(--pcw-text); font-weight: 700; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pcw-packet-seq, .pcw-packet-time { color: var(--pcw-muted); }
.pcw-packet-payload { grid-column: 1 / -1; color: #9fc4ff; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.pcw-packet-empty { padding: 12px; border-radius: 10px; border: 1px dashed var(--pcw-line); color: var(--pcw-muted); font-size: 12px; text-align: center; }
.pcw-foot {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 9px;
  letter-spacing: 0.06em;
  color: rgba(151, 155, 178, 0.72);
  text-transform: uppercase;
}

@keyframes pcw-orb-pulse {
  0%, 100% { transform: scale(1); box-shadow: 0 0 18px rgba(255, 46, 85, 0.55); }
  50% { transform: scale(1.14); box-shadow: 0 0 30px rgba(255, 46, 85, 0.9); }
}

@media (max-width: 760px) {
  .pcw-demo { padding: 8px; border-radius: 22px; }
  .pcw-puck { padding: 13px; gap: 11px; border-radius: 18px; }
  .pcw-pair-grid { grid-template-columns: 1fr; }
  .pcw-grid { grid-template-columns: 1fr; }
  .pcw-modes { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .pcw-mode:last-child { grid-column: 1 / -1; }
  .pcw-pair-actions .pcw-btn { flex: 1 1 140px; }
  .pcw-pad-meta span:nth-child(2) { display: none; }
  .pcw-packet-item { grid-template-columns: 30px minmax(0, 1fr) auto; }
  .pcw-packet-time { display: none; }
}
@media (max-width: 420px) {
  .pcw-modes { grid-template-columns: 1fr; }
  .pcw-mode:last-child { grid-column: auto; }
  .pcw-title { font-size: 19px; }
  .pcw-mark { width: 38px; height: 38px; font-size: 19px; }
  .pcw-row { flex-wrap: wrap; }
  .pcw-row .pcw-btn { flex: 1 1 100%; }
}
@media (prefers-reduced-motion: reduce) {
  .pcw-demo *, .pcw-demo *::before, .pcw-demo *::after {
    animation: none !important;
    transition: none !important;
    scroll-behavior: auto !important;
  }
}
`;

export function ensurePuckCompanionStyles(doc, fallbackParent) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(PUCK_COMPANION_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = PUCK_COMPANION_STYLE_ID;
    style.setAttribute?.('data-pcw-styles', '');
    style.textContent = PUCK_COMPANION_CSS;
    const target = doc.head || doc.documentElement || fallbackParent || doc.body;
    if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 7. Interactive mount
 * ───────────────────────────────────────────────────────────────────────────── */

const mountedInstances = new WeakMap();

/**
 * Mounts the interactive Compute Puck Companion Remote inside `containerEl`.
 * Works as an embeddable Labs Hub simulator and as the standalone mobile-first
 * LAN remote: pair over LAN or tap "Demo Loopback Mode" to test every control
 * with zero hardware.
 *
 * @param {HTMLElement|string} containerEl
 * @param {object} [options]
 * @returns {object|null} controller `{ pairDemo, disconnect, sendQuickControl, beamUrl, getState, destroy, ... }`
 */
export function mountPuckCompanionWeb(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try { target = document.querySelector(containerEl); } catch { target = null; }
  }
  if (!target || typeof target !== 'object') return null;
  if (!('innerHTML' in target) && typeof target.appendChild !== 'function') return null;

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountedInstances.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try { previous.destroy(); } catch { /* ignore stale instance teardown */ }
  }

  const win = opts.window
    || (doc.defaultView && typeof doc.defaultView === 'object' ? doc.defaultView : null)
    || (typeof window !== 'undefined' ? window : null);

  ensurePuckCompanionStyles(doc, target);

  const clockNow = typeof opts.now === 'function'
    ? () => finiteNumber(opts.now(), 0)
    : win && win.performance && typeof win.performance.now === 'function'
      ? () => finiteNumber(win.performance.now(), Date.now())
      : typeof performance !== 'undefined' && typeof performance.now === 'function'
        ? () => performance.now()
        : () => Date.now();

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
    if (typeof opts.reducedMotion === 'boolean') return opts.reducedMotion;
    try {
      const mq = win && typeof win.matchMedia === 'function'
        ? win.matchMedia('(prefers-reduced-motion: reduce)')
        : null;
      return Boolean(mq && mq.matches);
    } catch {
      return false;
    }
  }
  const reducedMotion = prefersReducedMotion();

  let destroyed = false;
  let notice = typeof opts.notice === 'string' && opts.notice
    ? opts.notice
    : 'Pair with Aura on your Wi-Fi — or tap Demo Loopback Mode to test every control with zero hardware.';
  let noticeTone = 'info';
  let draftHost = typeof opts.initialHost === 'string' ? opts.initialHost : '';
  let draftPin = typeof opts.initialPin === 'string' ? opts.initialPin : '';
  let draftKeyboard = '';
  let draftBeamUrl = '';
  let gestureLabel = 'Tap · Drag · 2-finger scroll';
  let pulse = 0;

  const sessionController = createCompanionSessionController({
    transport: opts.transport,
    now: () => Math.floor(clockNow()),
    packetLogLimit: opts.packetLogLimit,
    onStateChange: (nextState) => {
      if (destroyed) return;
      if (!nextState || !nextState.paired) cancelActiveTouchActivity();
      render();
    },
    onPacket: () => {
      if (!destroyed) render();
    },
  });

  /* ── Markup & refs ─────────────────────────────────────────────────────── */
  const initialSnapshot = sessionController.getState();
  if ('innerHTML' in target) {
    target.innerHTML = buildPuckCompanionMarkup({
      ...initialSnapshot,
      host: initialSnapshot.host || draftHost,
      pin: initialSnapshot.pin || draftPin,
      notice,
      noticeTone,
    });
  }
  const q = (sel) => (typeof target.querySelector === 'function' ? target.querySelector(sel) : null);
  const qa = (sel) => (typeof target.querySelectorAll === 'function' ? Array.from(target.querySelectorAll(sel)) : []);

  const refs = {
    root: q('[data-pcw-root]'),
    connection: q('[data-pcw-connection]'),
    notice: q('[data-pcw-notice]'),
    hostInput: q('[data-pcw-input="host"]'),
    pinInput: q('[data-pcw-input="pin"]'),
    keyboardInput: q('[data-pcw-input="keyboard"]'),
    beamInput: q('[data-pcw-input="beam-url"]'),
    dimmingInput: q('[data-pcw-input="dimming"]'),
    dimmingOut: q('[data-pcw-dimming-out]'),
    pips: qa('[data-pcw-pip]'),
    volumeInput: q('[data-pcw-input="volume"]'),
    volumeOut: q('[data-pcw-volume-out]'),
    volumeBar: q('[data-pcw-volume-bar]'),
    voiceOrb: q('[data-pcw-action="voice-orb"]'),
    voiceLabel: q('[data-pcw-voice-label]'),
    refreshBtns: qa('[data-pcw-action="set-refresh"]').map((el) => ({
      el,
      hz: Number(el.getAttribute('data-pcw-refresh')),
    })),
    modeBtns: qa('[data-pcw-action="set-mode"]').map((el) => ({
      el,
      id: el.getAttribute('data-pcw-mode'),
    })),
    packetCount: q('[data-pcw-packet-count]'),
    packetJson: q('[data-pcw-packet-json]'),
    packetList: q('[data-pcw-packet-list]'),
    session: q('[data-pcw-session]'),
    inertiaState: q('[data-pcw-inertia-state]'),
    gestureLabel: q('[data-pcw-gesture-label]'),
    disconnectBtn: q('[data-pcw-action="disconnect"]'),
    canvas: q('[data-pcw-canvas]'),
  };
  const canvas = refs.canvas;
  let ctx = null;
  if (canvas && typeof canvas.getContext === 'function') {
    try { ctx = canvas.getContext('2d'); } catch { ctx = null; }
  }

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

  /* ── DOM update helpers ────────────────────────────────────────────────── */
  function setText(el, text) {
    if (!el) return;
    try { el.textContent = String(text); } catch { /* ignore */ }
  }
  function setAttr(el, name, value) {
    if (!el || typeof el.setAttribute !== 'function') return;
    try { el.setAttribute(name, String(value)); } catch { /* ignore */ }
  }
  function toggleClass(el, name, force) {
    if (!el) return;
    if (el.classList && typeof el.classList.toggle === 'function') {
      try { el.classList.toggle(name, Boolean(force)); return; } catch { /* ignore */ }
    }
    if (el.classList && typeof el.classList.add === 'function' && force) {
      try { el.classList.add(name); } catch { /* ignore */ }
    }
  }
  function setInputValue(el, value) {
    if (!el || !('value' in el)) return;
    if (doc.activeElement && doc.activeElement === el) return;
    const text = String(value ?? '');
    if (String(el.value ?? '') === text) return;
    try { el.value = text; } catch { /* ignore */ }
  }

  /* ── Canvas sizing / drawing ───────────────────────────────────────────── */
  const dpr = clamp(finiteNumber(opts.devicePixelRatio, finiteNumber(win && win.devicePixelRatio, 1)), 1, 4);
  let cssWidth = PUCK_TOUCHPAD_DEFAULT_WIDTH;
  let cssHeight = PUCK_TOUCHPAD_DEFAULT_HEIGHT;

  function resizeCanvas() {
    if (!canvas) return false;
    let rect = null;
    if (typeof canvas.getBoundingClientRect === 'function') {
      try { rect = canvas.getBoundingClientRect(); } catch { rect = null; }
    }
    const rectWidth = rect ? finiteNumber(rect.width, 0) : 0;
    const rectHeight = rect ? finiteNumber(rect.height, 0) : 0;
    const rawWidth = rectWidth > 0
      ? rectWidth
      : finiteNumber(canvas.clientWidth, 0) > 0
        ? finiteNumber(canvas.clientWidth, PUCK_TOUCHPAD_DEFAULT_WIDTH)
        : PUCK_TOUCHPAD_DEFAULT_WIDTH;
    const rawHeight = rectHeight > 0
      ? rectHeight
      : finiteNumber(canvas.clientHeight, 0) > 0
        ? finiteNumber(canvas.clientHeight, PUCK_TOUCHPAD_DEFAULT_HEIGHT)
        : Math.max(160, rawWidth * 0.46);
    cssWidth = clamp(Math.round(rawWidth), 200, 1600);
    cssHeight = clamp(Math.round(rawHeight), 120, 900);
    const nextWidth = Math.round(cssWidth * dpr);
    const nextHeight = Math.round(cssHeight * dpr);
    const changed = canvas.width !== nextWidth || canvas.height !== nextHeight;
    try {
      canvas.width = nextWidth;
      canvas.height = nextHeight;
    } catch { /* ignore */ }
    return changed;
  }

  function renderCanvas() {
    if (!canvas || !ctx) return;
    const state = sessionController.getState();
    try {
      drawPuckTouchpad(ctx, {
        width: finiteNumber(canvas.width, Math.round(cssWidth * dpr)),
        height: finiteNumber(canvas.height, Math.round(cssHeight * dpr)),
        pointers: Array.from(pointers.values()).map((point) => ({ u: point.u, v: point.v })),
        inertiaActive: Boolean(state.inertia && state.inertia.active),
        reducedMotion,
        pulse,
        accent: state.mode && state.mode.accent ? state.mode.accent : '#ff2e55',
      });
    } catch { /* ignore canvas errors */ }
  }

  /* ── Render ────────────────────────────────────────────────────────────── */
  function render() {
    if (destroyed) return;
    const state = sessionController.getState();
    const activeCanvas = refs.canvas;

    if (refs.root) setAttr(refs.root, 'data-connection', state.connection);
    if (refs.connection) {
      setText(refs.connection, state.connection);
      setAttr(refs.connection, 'data-state', state.connection);
    }
    toggleClass(refs.connection, 'is-paired', state.paired);
    toggleClass(refs.connection, 'is-demo', state.demo);
    toggleClass(refs.connection, 'is-lan', state.lan);

    if (refs.notice) {
      setText(refs.notice, notice);
      setAttr(refs.notice, 'data-tone', noticeTone);
    }
    if (refs.disconnectBtn) {
      const disabled = !state.paired && !state.pairing;
      try { refs.disconnectBtn.disabled = disabled; } catch { /* ignore */ }
      setAttr(refs.disconnectBtn, 'aria-disabled', disabled ? 'true' : 'false');
    }

    setInputValue(refs.hostInput, state.paired ? state.host : draftHost);
    setInputValue(refs.pinInput, state.paired ? '' : draftPin);
    setInputValue(refs.dimmingInput, state.dimming);
    setInputValue(refs.volumeInput, state.volume);
    setInputValue(refs.keyboardInput, draftKeyboard);

    setText(refs.dimmingOut, `${state.dimming} / ${QUICK_DIMMING_MAX}`);
    setText(refs.volumeOut, `${state.volume}%`);
    if (refs.volumeBar && refs.volumeBar.style) {
      try { refs.volumeBar.style.width = `${state.volume}%`; } catch { /* ignore */ }
    }
    for (const pip of refs.pips) {
      const index = Number(pip.getAttribute ? pip.getAttribute('data-pcw-pip') : NaN);
      toggleClass(pip, 'is-active', Number.isFinite(index) && index < state.dimming);
    }
    for (const btn of refs.refreshBtns) {
      const active = btn.hz === state.refreshRateHz;
      toggleClass(btn.el, 'is-active', active);
      setAttr(btn.el, 'aria-pressed', active ? 'true' : 'false');
    }
    for (const btn of refs.modeBtns) {
      const active = btn.id === state.modeId;
      toggleClass(btn.el, 'is-active', active);
      setAttr(btn.el, 'aria-pressed', active ? 'true' : 'false');
    }
    if (refs.voiceOrb) {
      toggleClass(refs.voiceOrb, 'is-active', state.voiceActive);
      setAttr(refs.voiceOrb, 'aria-pressed', state.voiceActive ? 'true' : 'false');
    }
    setText(refs.voiceLabel, state.voiceActive ? 'Listening… release to stop' : 'Hold to Talk');
    setText(refs.inertiaState, state.inertia && state.inertia.active
      ? `inertia ${Math.round(state.inertia.speed)} px/s`
      : 'inertia idle');
    setText(refs.gestureLabel, gestureLabel);
    setText(refs.packetCount, `${state.packetCount} / ${PACKET_LOG_LIMIT}`);
    if (refs.packetJson) {
      const latest = state.packets[0];
      setText(refs.packetJson, latest && latest.envelope
        ? JSON.stringify(latest.envelope, null, 2)
        : 'Awaiting first packet…');
    }
    if (refs.packetList) {
      try { refs.packetList.innerHTML = buildPacketLogItems(state.packets); } catch { /* ignore */ }
    }
    if (refs.session) {
      setText(refs.session, `session: ${state.sessionId || '—'}${state.transport ? ` · ${state.transport}` : ''}`);
    }
    if (activeCanvas) renderCanvas();
    if (typeof opts.onChange === 'function') {
      safeCall(opts.onChange, { ...state, destroyed, notice, noticeTone });
    }
  }

  /* ── Notices ───────────────────────────────────────────────────────────── */
  function setNotice(text, tone = 'info') {
    notice = text;
    noticeTone = tone;
  }

  function pairErrorNotice(error) {
    if (error === 'invalid_host') {
      setNotice('Enter a private LAN host: 10.x, 172.16–31.x, 192.168.x, 127.0.0.1, localhost or *.local.', 'error');
    } else if (error === 'invalid_pin') {
      setNotice('Pairing PIN must be exactly 6 digits.', 'error');
    } else if (error === 'not_pairing') {
      setNotice('Start pairing with a valid host and PIN first.', 'error');
    } else {
      setNotice('Pairing failed. Check the host and 6-digit PIN.', 'error');
    }
  }

  /* ── Controller actions ────────────────────────────────────────────────── */
  function pairDemo() {
    if (destroyed) return null;
    const result = sessionController.pairDemo();
    draftHost = DEMO_HOST;
    draftPin = '';
    setNotice('Demo Loopback Mode active — every control logs canonical wire JSON locally.', 'success');
    render();
    return result;
  }

  function pairLanFromUi() {
    if (destroyed) return null;
    const result = sessionController.pairLan({ host: draftHost, pin: draftPin });
    if (!result.ok) {
      pairErrorNotice(result.error);
    } else {
      draftHost = result.host;
      draftPin = '';
      setNotice(`Paired over LAN with ${result.host} · session ${result.sessionId}.`, 'success');
    }
    render();
    return result;
  }

  function disconnect() {
    if (destroyed) return null;
    const result = sessionController.disconnect();
    draftPin = '';
    setNotice('Disconnected. Demo Loopback Mode is one tap away.', 'info');
    render();
    return result;
  }

  function sendQuickControl(control, value) {
    if (destroyed) return null;
    const entry = sessionController.sendQuickControl(control, value);
    if (!entry && !sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
    }
    render();
    return entry;
  }

  function setDimming(level) {
    return sendQuickControl('dimming', level);
  }

  function setVolume(percent) {
    return sendQuickControl('volume', percent);
  }

  function setRefreshRate(hz) {
    return sendQuickControl('refresh_rate', hz);
  }

  function setMode(modeId) {
    return sendQuickControl('mode', modeId);
  }

  function setVoiceOrb(active) {
    if (destroyed) return null;
    if (!sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
      render();
      return null;
    }
    const entry = sessionController.setVoiceOrb(Boolean(active));
    if (entry) {
      setNotice(active ? 'NeuTTS Voice Orb listening…' : 'NeuTTS Voice Orb released.', 'info');
    }
    render();
    return entry;
  }

  function toggleVoiceOrb() {
    if (destroyed) return null;
    if (!sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
      render();
      return null;
    }
    return setVoiceOrb(!sessionController.getState().voiceActive);
  }

  function sendKeyboardText(input, maybeOptions) {
    if (destroyed) return null;
    let text = input;
    let options = maybeOptions;
    if (text === undefined) text = draftKeyboard;
    if (text && typeof text === 'object') {
      options = text;
    }
    if (!sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
      render();
      return null;
    }
    const entry = sessionController.sendKeyboardText(text, options);
    if (entry) {
      draftKeyboard = '';
      setInputValue(refs.keyboardInput, '');
      if (refs.keyboardInput) {
        try { refs.keyboardInput.value = ''; } catch { /* ignore */ }
      }
      setNotice(`Sent keyboard_text · seq #${entry.seq}`, 'info');
    } else {
      setNotice('Enter text or a keyCode to send.', 'error');
    }
    render();
    return entry;
  }

  function beamUrl(urlOrOptions, maybeTitle = '') {
    if (destroyed) return null;
    let url = urlOrOptions;
    let title = maybeTitle;
    if (url === undefined) url = draftBeamUrl;
    if (url && typeof url === 'object') {
      title = url.title ?? '';
      url = url.url;
    }
    if (!sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
      render();
      return null;
    }
    const entry = sessionController.beamUrl(url, title);
    if (entry) {
      draftBeamUrl = '';
      if (refs.beamInput) {
        try { refs.beamInput.value = ''; } catch { /* ignore */ }
      }
      setNotice(`Beamed ${entry.envelope.payload.url}`, 'success');
    } else {
      setNotice('Blocked unsafe URL. Use https://, http:// or bloodaura:// with a host.', 'error');
    }
    render();
    return entry;
  }

  function executeAuraCommand(command) {
    if (destroyed) return null;
    const entry = sessionController.executeAuraCommand(command);
    render();
    return entry;
  }

  function emitTrackpadDelta(delta) {
    if (destroyed) return null;
    if (!sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode to transmit touchpad packets.', 'error');
      render();
      return null;
    }
    const entry = sessionController.emitTrackpadDelta(delta);
    render();
    return entry;
  }

  function trackpadTap(kind, tapOptions) {
    if (destroyed) return null;
    if (!sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode to transmit touchpad packets.', 'error');
      render();
      return null;
    }
    const entry = sessionController.trackpadTap(kind, tapOptions);
    render();
    return entry;
  }

  function stepInertia(dtMs) {
    if (destroyed) return null;
    const entry = sessionController.stepInertia(dtMs);
    render();
    return entry;
  }

  function stopInertia() {
    sessionController.stopInertia();
    if (!destroyed) render();
    return true;
  }

  function setInertiaVelocity(velocity) {
    const active = sessionController.setInertiaVelocity(velocity);
    if (active && raf) startInertiaLoop();
    if (!destroyed) render();
    return active;
  }

  function ping() {
    if (destroyed) return null;
    const entry = sessionController.ping();
    render();
    return entry;
  }

  function clearPacketLog() {
    if (destroyed) return false;
    sessionController.clearPacketLog();
    render();
    return true;
  }

  /* ── Touchpad gesture engine ───────────────────────────────────────────── */
  const pointers = new Map();
  let gestureMoved = 0;
  let gestureMaxPointers = 0;
  let gestureVelocity = { vx: 0, vy: 0 };
  let lastTapAt = -Infinity;
  let inertiaRaf = null;
  let inertiaLastTs = null;
  let orbPointerHandled = false;

  function pointFromEvent(event) {
    let rect = null;
    if (canvas && typeof canvas.getBoundingClientRect === 'function') {
      try { rect = canvas.getBoundingClientRect(); } catch { rect = null; }
    }
    const left = rect && Number.isFinite(rect.left) ? rect.left : 0;
    const top = rect && Number.isFinite(rect.top) ? rect.top : 0;
    const width = rect && Number.isFinite(rect.width) && rect.width > 0 ? rect.width : cssWidth;
    const height = rect && Number.isFinite(rect.height) && rect.height > 0 ? rect.height : cssHeight;
    const ev = event && typeof event === 'object' ? event : {};
    const clientX = finiteNumber(ev.clientX, left + width / 2);
    const clientY = finiteNumber(ev.clientY, top + height / 2);
    const x = clamp(clientX - left, 0, width);
    const y = clamp(clientY - top, 0, height);
    return {
      x,
      y,
      u: width > 0 ? clamp(x / width, 0, 1) : 0.5,
      v: height > 0 ? clamp(y / height, 0, 1) : 0.5,
    };
  }

  function pointerIdOf(event) {
    if (event && event.pointerId !== undefined && event.pointerId !== null) return event.pointerId;
    return 1;
  }

  function requirePairedForGesture() {
    if (sessionController.getState().paired) return true;
    setNotice('Pair over LAN or start Demo Loopback Mode to transmit touchpad packets.', 'error');
    render();
    return false;
  }

  function stopInertiaLoop() {
    if (inertiaRaf !== null && caf) {
      try { caf(inertiaRaf); } catch { /* ignore */ }
    }
    inertiaRaf = null;
    inertiaLastTs = null;
  }

  function inertiaFrame(timestamp) {
    inertiaRaf = null;
    if (destroyed) return;
    const ts = Number.isFinite(timestamp) ? timestamp : clockNow();
    const dtMs = inertiaLastTs === null ? 1000 / 60 : clamp(ts - inertiaLastTs, 1, 50);
    inertiaLastTs = ts;
    pulse = (pulse + dtMs / 1600) % 1;
    const entry = sessionController.stepInertia(dtMs);
    if (entry) gestureLabel = `inertia glide · Δ ${Math.round(finiteNumber(entry.envelope.payload.dx, 0))}, ${Math.round(finiteNumber(entry.envelope.payload.dy, 0))}`;
    render();
    if (destroyed) return;
    const active = Boolean(sessionController.getState().inertia && sessionController.getState().inertia.active);
    if (active && raf) {
      inertiaRaf = raf(inertiaFrame);
    } else {
      inertiaLastTs = null;
      if (!active) {
        gestureLabel = 'Tap · Drag · 2-finger scroll';
        if (!destroyed) render();
      }
    }
  }

  function startInertiaLoop() {
    if (destroyed || !raf) return false;
    if (inertiaRaf !== null) return true;
    inertiaLastTs = null;
    inertiaRaf = raf(inertiaFrame);
    return true;
  }

  function resetGestureTracking() {
    for (const id of pointers.keys()) {
      if (canvas && typeof canvas.releasePointerCapture === 'function') {
        try { canvas.releasePointerCapture(id); } catch { /* ignore */ }
      }
    }
    pointers.clear();
    gestureMoved = 0;
    gestureMaxPointers = 0;
    gestureVelocity = { vx: 0, vy: 0 };
    lastTapAt = -Infinity;
    gestureLabel = 'Tap · Drag · 2-finger scroll';
  }

  function cancelActiveTouchActivity() {
    stopInertiaLoop();
    resetGestureTracking();
    sessionController.stopInertia();
  }

  function finishGesture(nowMs, cancelled = false) {
    if (cancelled) {
      resetGestureTracking();
      render();
      return;
    }
    if (pointers.size > 0) return;
    const duration = nowMs - gestureStartTime;
    if (gestureMoved < TAP_MOVE_THRESHOLD && duration < LONG_PRESS_MS) {
      let tapKind = 'tap';
      if (gestureMaxPointers >= 2) {
        tapKind = 'two_finger_tap';
      } else if (nowMs - lastTapAt <= DOUBLE_TAP_WINDOW_MS) {
        tapKind = 'double_tap';
        lastTapAt = -Infinity;
      } else {
        lastTapAt = nowMs;
      }
      gestureLabel = tapKind === 'double_tap' ? 'double tap' : tapKind === 'two_finger_tap' ? 'two-finger tap' : 'tap';
      trackpadTap(tapKind);
    } else if (gestureMoved < TAP_MOVE_THRESHOLD && duration >= LONG_PRESS_MS) {
      gestureLabel = 'long press';
      trackpadTap('long_press');
    } else if (gestureMaxPointers === 1) {
      const speed = Math.hypot(gestureVelocity.vx, gestureVelocity.vy);
      if (speed >= TRACKPAD_INERTIA_START_SPEED) {
        sessionController.setInertiaVelocity({
          vx: clamp(gestureVelocity.vx, -TRACKPAD_INERTIA_MAX_VELOCITY, TRACKPAD_INERTIA_MAX_VELOCITY),
          vy: clamp(gestureVelocity.vy, -TRACKPAD_INERTIA_MAX_VELOCITY, TRACKPAD_INERTIA_MAX_VELOCITY),
        });
        gestureLabel = `inertia ${Math.round(speed)} px/s`;
        startInertiaLoop();
        render();
      } else {
        gestureLabel = 'drag end';
        render();
      }
    } else {
      gestureLabel = 'scroll end';
      render();
    }
    gestureMoved = 0;
    gestureMaxPointers = 0;
    gestureVelocity = { vx: 0, vy: 0 };
  }

  let gestureStartTime = 0;

  function handlePointerDown(event) {
    if (destroyed) return;
    if (!requirePairedForGesture()) return;
    if (canvas && typeof canvas.setPointerCapture === 'function') {
      try { canvas.setPointerCapture(pointerIdOf(event)); } catch { /* ignore */ }
    }
    const nowMs = clockNow();
    const point = pointFromEvent(event);
    const id = pointerIdOf(event);
    sessionController.stopInertia();
    stopInertiaLoop();
    if (pointers.size === 0) {
      gestureStartTime = nowMs;
      gestureMoved = 0;
      gestureMaxPointers = 0;
      gestureVelocity = { vx: 0, vy: 0 };
      gestureLabel = 'touch down';
    }
    pointers.set(id, {
      ...point,
      startT: nowMs,
      lastT: nowMs,
    });
    gestureMaxPointers = Math.max(gestureMaxPointers, pointers.size);
    try { event?.preventDefault?.(); } catch { /* ignore */ }
    render();
  }

  function handlePointerMove(event) {
    if (destroyed) return;
    if (!sessionController.getState().paired) return;
    const id = pointerIdOf(event);
    const tracked = pointers.get(id);
    if (!tracked) return;
    const nowMs = clockNow();
    const next = pointFromEvent(event);
    const dtMs = Math.max(1, nowMs - tracked.lastT);
    const dx = next.x - tracked.x;
    const dy = next.y - tracked.y;
    const moved = Math.hypot(dx, dy);
    if (moved <= 0) return;
    const fingers = pointers.size >= 2 ? 2 : 1;
    pointers.set(id, { ...tracked, x: next.x, y: next.y, u: next.u, v: next.v, lastT: nowMs });
    gestureMoved += moved;
    try { event?.preventDefault?.(); } catch { /* ignore */ }
    if (fingers === 1) {
      const instVx = clamp((dx / dtMs) * 1000, -TRACKPAD_INERTIA_MAX_VELOCITY, TRACKPAD_INERTIA_MAX_VELOCITY);
      const instVy = clamp((dy / dtMs) * 1000, -TRACKPAD_INERTIA_MAX_VELOCITY, TRACKPAD_INERTIA_MAX_VELOCITY);
      gestureVelocity = {
        vx: gestureVelocity.vx * 0.55 + instVx * 0.45,
        vy: gestureVelocity.vy * 0.55 + instVy * 0.45,
      };
      gestureLabel = `drag ${Math.round(dx)}, ${Math.round(dy)}`;
      emitTrackpadDelta({ dx, dy, fingers: 1, tapKind: 'none' });
    } else {
      gestureVelocity = { vx: 0, vy: 0 };
      gestureLabel = `2F scroll ${Math.round(dx)}, ${Math.round(dy)}`;
      emitTrackpadDelta({ dx: 0, dy: 0, scrollDx: dx, scrollDy: dy, fingers: 2, tapKind: 'none' });
    }
  }

  function handlePointerUp(event) {
    if (destroyed) return;
    const id = pointerIdOf(event);
    if (!pointers.has(id)) return;
    if (canvas && typeof canvas.releasePointerCapture === 'function') {
      try { canvas.releasePointerCapture(id); } catch { /* ignore */ }
    }
    pointers.delete(id);
    try { event?.preventDefault?.(); } catch { /* ignore */ }
    finishGesture(clockNow(), false);
  }

  function handlePointerCancel(event) {
    if (destroyed) return;
    const id = pointerIdOf(event);
    if (!pointers.has(id)) return;
    pointers.delete(id);
    finishGesture(clockNow(), true);
  }

  function handleContextMenu(event) {
    if (destroyed) return;
    try { event?.preventDefault?.(); } catch { /* ignore */ }
    if (!requirePairedForGesture()) return;
    gestureLabel = 'right click';
    trackpadTap('right_click');
  }

  /* ── Input/action handlers (delegated) ─────────────────────────────────── */
  function resetInputsAfterPair() {
    if (refs.pinInput) {
      try { refs.pinInput.value = ''; } catch { /* ignore */ }
    }
  }

  function findClosest(targetNode, selector) {
    if (!targetNode || typeof targetNode.closest !== 'function') return null;
    try { return targetNode.closest(selector); } catch { return null; }
  }

  function readAttr(node, name) {
    if (!node || typeof node.getAttribute !== 'function') return null;
    try { return node.getAttribute(name); } catch { return null; }
  }

  function handleClick(event) {
    if (destroyed) return;
    const actionNode = findClosest(event && event.target, '[data-pcw-action]');
    if (!actionNode) return;
    const action = readAttr(actionNode, 'data-pcw-action');
    try { event?.preventDefault?.(); } catch { /* ignore */ }
    switch (action) {
      case 'pair-demo': {
        pairDemo();
        break;
      }
      case 'pair-lan': {
        const result = pairLanFromUi();
        if (result && result.ok) resetInputsAfterPair();
        break;
      }
      case 'disconnect': {
        disconnect();
        break;
      }
      case 'send-keyboard': {
        sendKeyboardText();
        break;
      }
      case 'beam-url': {
        beamUrl();
        break;
      }
      case 'set-refresh': {
        const hz = Number(readAttr(actionNode, 'data-pcw-refresh'));
        const entry = sendQuickControl('refresh_rate', hz);
        if (entry) setNotice(`Display refresh set to ${entry.envelope.payload.value} Hz · seq #${entry.seq}`, 'info');
        else if (!sessionController.getState().paired) { /* notice already set */ }
        else setNotice('Refresh rate must be 72, 90 or 120 Hz.', 'error');
        render();
        break;
      }
      case 'set-mode': {
        const modeId = readAttr(actionNode, 'data-pcw-mode');
        const entry = sendQuickControl('mode', modeId);
        if (entry) {
          const mode = resolveSpatialMode(modeId);
          setNotice(`${mode ? mode.label : modeId} engaged · dim ${sessionController.getState().dimming} · ${sessionController.getState().refreshRateHz} Hz`, 'info');
        } else if (sessionController.getState().paired) {
          setNotice('Unknown spatial mode.', 'error');
        }
        render();
        break;
      }
      case 'voice-orb': {
        if (orbPointerHandled) {
          orbPointerHandled = false;
          break;
        }
        toggleVoiceOrb();
        break;
      }
      case 'clear-log': {
        clearPacketLog();
        break;
      }
      default:
        break;
    }
  }

  function handleFieldInput(event) {
    if (destroyed) return;
    const field = findClosest(event && event.target, '[data-pcw-input]');
    if (!field) return;
    const name = readAttr(field, 'data-pcw-input');
    let value = event && event.target && 'value' in event.target ? event.target.value : field.value;
    if (value === undefined || value === null) value = '';
    switch (name) {
      case 'host':
        draftHost = String(value);
        break;
      case 'pin':
        draftPin = String(value).slice(0, 12);
        break;
      case 'keyboard':
        draftKeyboard = String(value);
        break;
      case 'beam-url':
        draftBeamUrl = String(value);
        break;
      case 'dimming': {
        const entry = sessionController.setDimming(Number(value));
        if (entry) setNotice(`Electrochromic dimmer → level ${entry.envelope.payload.value}`, 'info');
        else if (!sessionController.getState().paired) setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
        render();
        break;
      }
      case 'volume': {
        const entry = sessionController.setVolume(Number(value));
        if (entry) setNotice(`Bose open-ear volume → ${entry.envelope.payload.value}%`, 'info');
        else if (!sessionController.getState().paired) setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
        render();
        break;
      }
      default:
        break;
    }
  }

  function handleKeyDown(event) {
    if (destroyed) return;
    const field = findClosest(event && event.target, '[data-pcw-input]');
    const key = event && typeof event.key === 'string' ? event.key : '';
    if (key !== 'Enter' || !field) return;
    const name = readAttr(field, 'data-pcw-input');
    if (name === 'host' || name === 'pin') {
      try { event.preventDefault?.(); } catch { /* ignore */ }
      const result = pairLanFromUi();
      if (result && result.ok) resetInputsAfterPair();
    } else if (name === 'keyboard') {
      try { event.preventDefault?.(); } catch { /* ignore */ }
      sendKeyboardText();
    } else if (name === 'beam-url') {
      try { event.preventDefault?.(); } catch { /* ignore */ }
      beamUrl();
    }
  }

  function handleVoicePointerDown(event) {
    if (destroyed) return;
    orbPointerHandled = true;
    try { event?.preventDefault?.(); } catch { /* ignore */ }
    if (!sessionController.getState().paired) {
      setNotice('Pair over LAN or start Demo Loopback Mode first.', 'error');
      render();
      return;
    }
    if (refs.voiceOrb && typeof refs.voiceOrb.setPointerCapture === 'function') {
      try { refs.voiceOrb.setPointerCapture(pointerIdOf(event)); } catch { /* ignore */ }
    }
    setVoiceOrb(true);
  }

  function handleVoicePointerUp() {
    if (destroyed) return;
    if (!sessionController.getState().voiceActive) return;
    setVoiceOrb(false);
  }

  /* ── Wire events ───────────────────────────────────────────────────────── */
  listen(target, 'click', handleClick);
  listen(target, 'input', handleFieldInput);
  listen(target, 'change', handleFieldInput);
  listen(target, 'keydown', handleKeyDown);
  listen(canvas, 'pointerdown', handlePointerDown);
  listen(canvas, 'pointermove', handlePointerMove);
  listen(canvas, 'pointerup', handlePointerUp);
  listen(canvas, 'pointercancel', handlePointerCancel);
  listen(canvas, 'contextmenu', handleContextMenu);
  listen(refs.voiceOrb, 'pointerdown', handleVoicePointerDown);
  listen(refs.voiceOrb, 'pointerup', handleVoicePointerUp);
  listen(refs.voiceOrb, 'pointercancel', handleVoicePointerUp);
  listen(refs.voiceOrb, 'pointerleave', handleVoicePointerUp);
  listen(refs.voiceOrb, 'lostpointercapture', handleVoicePointerUp);
  listen(win, 'resize', () => {
    if (destroyed) return;
    resizeCanvas();
    render();
  });
  listen(doc, 'visibilitychange', () => {
    if (destroyed) return;
    if (doc.hidden) {
      cancelActiveTouchActivity();
      render();
    }
  });

  /* ── Controller object ─────────────────────────────────────────────────── */
  const controller = {
    containerEl: target,
    rootEl: refs.root,
    canvas,
    elements: refs,

    get destroyed() { return destroyed; },

    pairDemo,
    pairLan() { return pairLanFromUi(); },
    disconnect,
    sendQuickControl,
    setDimming,
    setVolume,
    setRefreshRate,
    setMode,
    setVoiceOrb,
    toggleVoiceOrb,
    sendKeyboardText,
    executeAuraCommand,
    beamUrl,
    emitTrackpadDelta,
    trackpadTap,
    setInertiaVelocity,
    stepInertia,
    stopInertia,
    ping,
    clearPacketLog,
    getState() {
      return {
        ...sessionController.getState(),
        destroyed,
        notice,
        noticeTone,
      };
    },
    render() {
      if (destroyed) return null;
      render();
      return controller.getState();
    },
    resize() {
      if (destroyed) return false;
      const changed = resizeCanvas();
      render();
      return changed;
    },
    destroy,
  };

  function destroy() {
    if (destroyed) return false;
    destroyed = true;
    stopInertiaLoop();
    sessionController.stopInertia();
    if (sessionController.getState().paired || sessionController.getState().pairing) {
      sessionController.disconnect();
    }
    for (const dispose of disposers.splice(0)) {
      try { dispose(); } catch { /* ignore */ }
    }
    pointers.clear();
    if ('innerHTML' in target) target.innerHTML = '';
    if (mountedInstances.get(target) === controller) mountedInstances.delete(target);
    return true;
  }

  mountedInstances.set(target, controller);

  resizeCanvas();
  render();

  if (opts.autoPairDemo === true) pairDemo();

  return controller;
}

export default mountPuckCompanionWeb;
