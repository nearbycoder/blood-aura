// Blood Aura — Wave 15 LAN Co-Presence Room Lab.
//
// Zero-dependency ES module showcasing the four Wave 15 co-presence pillars:
//   1. LAN Co-Presence Avatar Sync — a top-down 3D room radar with 4 movable
//      peers over a 2D LAN mesh.
//   2. 3D Voice Spatializer — constant-power L/R Bose open-ear meters that
//      track listener yaw, peer azimuth and inverse-distance rolloff.
//   3. CRDT Shared Whiteboard — deterministic LWW stroke merge, with an
//      Out-of-Order Packet Replay that proves convergence across replicas.
//   4. 16-Headset Fleet Sync — 6-digit PIN join badge and deterministic
//      earliest-join host failover.
//
// Pure helpers (`computeSpatialAudioPan`, `mergeCrdtStrokes`,
// `simulateHostMigration`, `buildCopresenceRoomLabMarkup`, ...) are safe to
// import from Node tests and SSR: no DOM access happens at import time.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const COPRESENCE_LAB_STYLE_ID = 'copresence-room-lab-styles';
export const COPRESENCE_ROOM_HALF = 4; // metres, room spans -4..+4 on X and Z.
export const COPRESENCE_DEFAULT_PIN = '482917';
export const COPRESENCE_MAX_HEADSETS = 16;

export const SPATIALIZER_DEFAULTS = Object.freeze({
  referenceDistance: 1,
  maxDistance: 8,
  rolloffFactor: 0.45,
});

export const DEFAULT_COPRESENCE_PEERS = Object.freeze([
  Object.freeze({
    id: 'peer-nova',
    name: 'Nova',
    device: 'XREAL One Pro',
    x: -2.4,
    z: 1.8,
    color: '#ff2e58',
    joinedAt: 1000,
    isHost: true,
    online: true,
  }),
  Object.freeze({
    id: 'peer-kite',
    name: 'Kite',
    device: 'XREAL One',
    x: 2.6,
    z: 2.4,
    color: '#48d7ff',
    joinedAt: 2000,
    isHost: false,
    online: true,
  }),
  Object.freeze({
    id: 'peer-mira',
    name: 'Mira',
    device: 'XREAL One Pro',
    x: 3.0,
    z: -1.8,
    color: '#ffb648',
    joinedAt: 3000,
    isHost: false,
    online: true,
  }),
  Object.freeze({
    id: 'peer-orin',
    name: 'Orin',
    device: 'XREAL Air 2 Ultra',
    x: -2.0,
    z: -2.5,
    color: '#b48cff',
    joinedAt: 4000,
    isHost: false,
    online: true,
  }),
]);

/* ── Numeric / string helpers ──────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const round = (value, places = 2) => {
  const factor = 10 ** places;
  const rounded = Math.round((value + Number.EPSILON) * factor) / factor;
  return rounded === 0 ? 0 : rounded;
};

const finiteNumber = (value, fallback = 0) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

const clone = (value) => {
  if (value === null || typeof value !== 'object') return value;
  return JSON.parse(JSON.stringify(value));
};

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

function setAttr(el, key, value) {
  if (!el || typeof el.setAttribute !== 'function') return;
  try { el.setAttribute(key, String(value)); } catch { /* ignore */ }
}

function attr(el, key) {
  if (!el || typeof el.getAttribute !== 'function') return null;
  try { return el.getAttribute(key); } catch { return null; }
}

const compareStrings = (a, b) => (a < b ? -1 : a > b ? 1 : 0);

/* ── 1. Pure spatializer ───────────────────────────────────────────────────── */

/**
 * Compute constant-power stereo gains for a LAN peer relative to a listener
 * standing at the room origin and facing `listenerYawDeg` (0° = +Z/up on the
 * radar, clockwise positive).
 *
 *  - The peer is rotated into listener-local space, then pan is sin(azimuth)
 *    where azimuth is 0° straight ahead and ±90° hard left/right.
 *  - Constant-power panning: L = cos(θ), R = sin(θ), θ = (pan + 1)·π/4, so
 *    L² + R² = 1 before distance attenuation (equal-power centre = 0.707).
 *  - Inverse-distance rolloff is anchored at `referenceDistance` and clamped
 *    between 0 and 1, mirroring Web Audio's inverse distance model.
 *
 * @param {number} listenerYawDeg
 * @param {number} peerX
 * @param {number} peerZ
 * @param {{referenceDistance?: number, maxDistance?: number, rolloffFactor?: number}} [options]
 */
export function computeSpatialAudioPan(listenerYawDeg, peerX, peerZ, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const yawDeg = finiteNumber(listenerYawDeg, 0);
  const x = finiteNumber(peerX, 0);
  const z = finiteNumber(peerZ, 0);
  const referenceDistance = Math.max(0.01, finiteNumber(opts.referenceDistance, SPATIALIZER_DEFAULTS.referenceDistance));
  const maxDistance = Math.max(referenceDistance, finiteNumber(opts.maxDistance, SPATIALIZER_DEFAULTS.maxDistance));
  const rolloffFactor = Math.max(0, finiteNumber(opts.rolloffFactor, SPATIALIZER_DEFAULTS.rolloffFactor));

  const yawRad = (yawDeg * Math.PI) / 180;
  const cosYaw = Math.cos(yawRad);
  const sinYaw = Math.sin(yawRad);

  // Into listener-local coordinates: +z = forward, +x = right.
  const relRight = x * cosYaw - z * sinYaw;
  const relForward = x * sinYaw + z * cosYaw;
  const rawDistance = Math.hypot(x, z);
  const horizontal = Math.hypot(relRight, relForward);

  const azimuthRad = horizontal < 1e-12 ? 0 : Math.atan2(relRight, relForward);
  const azimuthDeg = horizontal < 1e-12 ? 0 : (azimuthRad * 180) / Math.PI;
  const pan = horizontal < 1e-12 ? 0 : clamp(relRight / horizontal, -1, 1);

  const distance = clamp(rawDistance, 0, maxDistance);
  const effectiveDistance = Math.max(distance, referenceDistance);
  const gain = clamp(1 / (1 + rolloffFactor * (effectiveDistance - referenceDistance)), 0, 1);

  const theta = ((pan + 1) * Math.PI) / 4;
  const gainL = Math.cos(theta) * gain;
  const gainR = Math.sin(theta) * gain;

  return {
    listenerYawDeg: ((yawDeg % 360) + 360) % 360,
    azimuthDeg: round(azimuthDeg, 3),
    azimuthRad,
    pan: round(pan, 4),
    distance: round(distance, 4),
    gain: round(gain, 4),
    gainL: round(gainL, 4),
    gainR: round(gainR, 4),
    gainLeft: round(gainL, 4),
    gainRight: round(gainR, 4),
    gainDb: round(20 * Math.log10(Math.max(gain, 1e-4)), 2),
    channelPower: round(Math.hypot(gainL, gainR), 4),
  };
}

/* ── 2. Pure CRDT stroke merge ─────────────────────────────────────────────── */

function normalizeStroke(raw) {
  if (!raw || typeof raw !== 'object') return null;
  const id = raw.id === null || raw.id === undefined ? '' : String(raw.id);
  if (!id) return null;
  const pointsInput = Array.isArray(raw.points) ? raw.points : [];
  const points = [];
  for (const point of pointsInput) {
    if (Array.isArray(point)) {
      points.push({ x: round(finiteNumber(point[0], 0), 2), y: round(finiteNumber(point[1], 0), 2) });
    } else if (point && typeof point === 'object') {
      points.push({ x: round(finiteNumber(point.x, 0), 2), y: round(finiteNumber(point.y, 0), 2) });
    }
  }
  const updatedAt = finiteNumber(raw.updatedAt ?? raw.clock ?? raw.lamport ?? raw.timestamp, 0);
  const peerIdRaw = raw.peerId ?? raw.authorId ?? raw.author ?? raw.clientId;
  const peerId = peerIdRaw === null || peerIdRaw === undefined ? 'peer' : String(peerIdRaw);
  const color = typeof raw.color === 'string' && raw.color ? raw.color : '#ff2e58';
  const width = round(clamp(finiteNumber(raw.width, 3), 1, 24), 2);
  return {
    id,
    peerId,
    updatedAt: round(updatedAt, 4),
    color,
    width,
    points,
  };
}

/** Deterministic total order over two versions of a stroke. */
function compareStrokeVersions(a, b) {
  if (a.updatedAt !== b.updatedAt) return a.updatedAt - b.updatedAt;
  const peerOrder = compareStrings(a.peerId, b.peerId);
  if (peerOrder !== 0) return peerOrder;
  return compareStrings(JSON.stringify(a), JSON.stringify(b));
}

/**
 * Merge two stroke sets with a deterministic Last-Write-Wins register per
 * stroke id. The merge is commutative, associative and idempotent: argument
 * order never changes the winning stroke, duplicate deliveries collapse, and
 * the result is sorted by stroke id for stable rendering.
 *
 * Version order: higher `updatedAt`/`clock` wins, then lexicographically higher
 * `peerId`, then the canonical JSON payload (total order, no ties).
 *
 * @param {object[]} localStrokes
 * @param {object[]} remoteStrokes
 * @returns {object[]}
 */
export function mergeCrdtStrokes(localStrokes, remoteStrokes) {
  const byId = new Map();
  for (const list of [localStrokes, remoteStrokes]) {
    if (!Array.isArray(list)) continue;
    for (const raw of list) {
      const stroke = normalizeStroke(raw);
      if (!stroke) continue;
      const existing = byId.get(stroke.id);
      if (!existing || compareStrokeVersions(stroke, existing) > 0) {
        byId.set(stroke.id, stroke);
      }
    }
  }
  return Array.from(byId.values()).sort((a, b) => compareStrings(a.id, b.id));
}

/* ── 3. Pure host migration ────────────────────────────────────────────────── */

function normalizeMember(raw, index) {
  if (!raw || typeof raw !== 'object') return null;
  const id = raw.id === null || raw.id === undefined ? '' : String(raw.id);
  if (!id) return null;
  const joinedAt = finiteNumber(raw.joinedAt ?? raw.joined ?? index * 1000, index * 1000);
  return {
    id,
    name: typeof raw.name === 'string' && raw.name ? raw.name : id,
    device: typeof raw.device === 'string' && raw.device ? raw.device : 'XREAL Headset',
    color: typeof raw.color === 'string' && raw.color ? raw.color : '#ff2e58',
    x: finiteNumber(raw.x, 0),
    z: finiteNumber(raw.z, 0),
    joinedAt,
    isHost: Boolean(raw.isHost),
    online: raw.online !== false,
  };
}

const byEarliestJoin = (a, b) => (a.joinedAt - b.joinedAt) || compareStrings(a.id, b.id);

/**
 * Deterministically fail over LAN room host duties. If the current host is
 * online it stays host; if it is offline the earliest-joined remaining online
 * member is promoted (ties break by member id). Never mutates its input.
 *
 * @param {{id: string, name?: string, joinedAt?: number, isHost?: boolean, online?: boolean}[]} members
 */
export function simulateHostMigration(members) {
  if (!Array.isArray(members)) {
    return {
      hostId: null,
      previousHostId: null,
      promotedId: null,
      migrated: false,
      members: [],
      candidates: [],
    };
  }
  const list = members
    .map((member, index) => normalizeMember(member, index))
    .filter(Boolean);

  const flaggedHosts = list.filter((m) => m.isHost).sort(byEarliestJoin);
  const currentHost = flaggedHosts[0] || null;
  const previousHostId = currentHost ? currentHost.id : null;

  // No host flag at all: elect the earliest online member without a failover.
  if (!currentHost) {
    const online = list.filter((m) => m.online).sort(byEarliestJoin);
    const elected = online[0] || null;
    const hostId = elected ? elected.id : null;
    const updated = list
      .map((m) => ({ ...m, isHost: Boolean(elected && m.id === elected.id) }))
      .sort(byEarliestJoin);
    return {
      hostId,
      previousHostId: null,
      promotedId: null,
      migrated: false,
      candidates: online.map((m) => m.id),
      members: updated,
    };
  }

  if (currentHost.online) {
    const updated = list
      .map((m) => ({ ...m, isHost: m.id === currentHost.id }))
      .sort(byEarliestJoin);
    return {
      hostId: currentHost.id,
      previousHostId,
      promotedId: null,
      migrated: false,
      candidates: [],
      members: updated,
    };
  }

  const candidates = list
    .filter((m) => m.online && m.id !== currentHost.id)
    .sort(byEarliestJoin);
  const promoted = candidates[0] || null;
  const hostId = promoted ? promoted.id : null;
  const updated = list
    .map((m) => ({ ...m, isHost: Boolean(promoted && m.id === promoted.id) }))
    .sort(byEarliestJoin);

  return {
    hostId,
    previousHostId,
    promotedId: hostId,
    migrated: Boolean(promoted),
    candidates: candidates.map((m) => m.id),
    members: updated,
  };
}

/* ── Default demo strokes ──────────────────────────────────────────────────── */

function defaultLocalStrokes() {
  return [
    {
      id: 'stroke-shared-1',
      peerId: 'local-aura',
      updatedAt: 2,
      color: '#ff2e58',
      width: 4,
      points: [
        [34, 118], [66, 84], [100, 96], [132, 58],
      ],
    },
    {
      id: 'stroke-local-2',
      peerId: 'local-aura',
      updatedAt: 3,
      color: '#ff7a92',
      width: 3,
      points: [
        [188, 48], [214, 72], [248, 54], [282, 86],
      ],
    },
  ];
}

function defaultRemoteStrokes() {
  return [
    {
      id: 'stroke-shared-1',
      peerId: 'remote-kite',
      updatedAt: 5,
      color: '#48d7ff',
      width: 4,
      points: [
        [34, 118], [62, 60], [102, 108], [138, 66], [166, 104],
      ],
    },
    {
      id: 'stroke-remote-3',
      peerId: 'remote-kite',
      updatedAt: 4,
      color: '#ffb648',
      width: 3,
      points: [
        [202, 134], [232, 112], [258, 138], [296, 110], [322, 128],
      ],
    },
  ];
}

export function createInitialCopresenceState(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const peersInput = Array.isArray(opts.peers) && opts.peers.length
    ? opts.peers
    : DEFAULT_COPRESENCE_PEERS;
  const peers = peersInput
    .map((peer, index) => normalizeMember(peer, index))
    .filter(Boolean)
    .map((peer, index) => ({
      ...peer,
      x: round(clamp(peer.x, -COPRESENCE_ROOM_HALF, COPRESENCE_ROOM_HALF), 3),
      z: round(clamp(peer.z, -COPRESENCE_ROOM_HALF, COPRESENCE_ROOM_HALF), 3),
      joinedAt: finiteNumber(peer.joinedAt, (index + 1) * 1000),
    }));
  // Ensure exactly one host flag when peers arrive without one.
  if (peers.length && !peers.some((p) => p.isHost)) {
    peers.sort(byEarliestJoin);
    peers[0].isHost = true;
  }
  const host = peers.find((p) => p.isHost) || null;
  const pinRaw = opts.pin === undefined || opts.pin === null ? COPRESENCE_DEFAULT_PIN : String(opts.pin);
  const pin = /^\d{6}$/.test(pinRaw) ? pinRaw : COPRESENCE_DEFAULT_PIN;
  const listenerYawDeg = round(finiteNumber(opts.listenerYawDeg, 0), 2);

  const localStrokes = mergeCrdtStrokes(
    Array.isArray(opts.localStrokes) ? opts.localStrokes : defaultLocalStrokes(),
    [],
  );
  const remoteStrokes = mergeCrdtStrokes(
    Array.isArray(opts.remoteStrokes) ? opts.remoteStrokes : defaultRemoteStrokes(),
    [],
  );
  const mergedStrokes = mergeCrdtStrokes(localStrokes, remoteStrokes);

  let selectedPeerId = null;
  if (typeof opts.selectedPeerId === 'string' && peers.some((p) => p.id === opts.selectedPeerId)) {
    selectedPeerId = opts.selectedPeerId;
  } else {
    const nonHostOnline = peers.find((p) => p.online && !p.isHost);
    const anyOnline = peers.find((p) => p.online);
    selectedPeerId = (nonHostOnline || anyOnline || peers[0])?.id ?? null;
  }

  return {
    peers,
    listenerYawDeg,
    pin,
    selectedPeerId,
    localStrokes,
    remoteStrokes,
    mergedStrokes,
    converged: true,
    replayVerified: false,
    reorderCount: 0,
    lastReorderOrder: [],
    hostId: host ? host.id : null,
    previousHostId: host ? host.id : null,
    migrationCount: 0,
    lastMigration: null,
    strokeSeq: 3,
    clockSeed: 6,
  };
}

export function snapshotCopresenceState(state) {
  const peers = state.peers.map((peer) => ({ ...peer }));
  const spatial = peers.map((peer) => ({
    peerId: peer.id,
    ...computeSpatialAudioPan(state.listenerYawDeg, peer.x, peer.z),
  }));
  const selectedPeer = peers.find((p) => p.id === state.selectedPeerId) || null;
  const selectedSpatial = selectedPeer
    ? computeSpatialAudioPan(state.listenerYawDeg, selectedPeer.x, selectedPeer.z)
    : null;

  return {
    peers,
    listenerYawDeg: state.listenerYawDeg,
    pin: state.pin,
    selectedPeerId: selectedPeer ? selectedPeer.id : null,
    selectedPeer: selectedPeer ? { ...selectedPeer } : null,
    selectedSpatial,
    spatial,
    localStrokes: clone(state.localStrokes),
    remoteStrokes: clone(state.remoteStrokes),
    mergedStrokes: clone(state.mergedStrokes),
    mergedCount: state.mergedStrokes.length,
    converged: state.converged,
    replayVerified: state.replayVerified,
    reorderCount: state.reorderCount,
    lastReorderOrder: [...state.lastReorderOrder],
    hostId: state.hostId,
    previousHostId: state.previousHostId,
    migrationCount: state.migrationCount,
    lastMigration: state.lastMigration
      ? {
        hostId: state.lastMigration.hostId,
        previousHostId: state.lastMigration.previousHostId,
        promotedId: state.lastMigration.promotedId,
        migrated: state.lastMigration.migrated,
        candidates: [...state.lastMigration.candidates],
      }
      : null,
    headsetFleetCapacity: COPRESENCE_MAX_HEADSETS,
    destroyed: Boolean(state.destroyed),
  };
}

/* ── 4. Markup + styles ────────────────────────────────────────────────────── */

function svgPoint(peer) {
  const cx = 200 + (peer.x / COPRESENCE_ROOM_HALF) * 150;
  const cy = 200 - (peer.z / COPRESENCE_ROOM_HALF) * 150;
  return { cx: round(cx, 1), cy: round(cy, 1) };
}

function strokePath(stroke) {
  if (!stroke.points.length) return '';
  return stroke.points.map((p) => `${round(p.x, 1)},${round(p.y, 1)}`).join(' ');
}

function pinDisplay(pin) {
  const value = String(pin || COPRESENCE_DEFAULT_PIN);
  return `${value.slice(0, 3)} ${value.slice(3)}`;
}

function formatSigned(value, places = 2) {
  const fixed = Number(value).toFixed(places);
  return Number(value) > 0 ? `+${fixed}` : fixed;
}

function panLabel(pan) {
  if (Math.abs(pan) < 0.04) return 'Center';
  return `${pan < 0 ? 'Left' : 'Right'} ${Math.round(Math.abs(pan) * 100)}%`;
}

function renderRadarSvg(snapshot) {
  const yaw = snapshot.listenerYawDeg;
  const selectedId = snapshot.selectedPeerId;

  const peerNodes = snapshot.peers.map((peer) => {
    const { cx, cy } = svgPoint(peer);
    const selected = peer.id === selectedId;
    const offline = !peer.online;
    const classes = [
      'cop-peer',
      selected ? 'is-selected' : '',
      peer.isHost ? 'is-host' : '',
      offline ? 'is-offline' : '',
    ].filter(Boolean).join(' ');
    const ring = selected ? `<circle cx="${cx}" cy="${cy}" r="23" class="cop-peer-halo" />` : '';
    const hostBadge = peer.isHost
      ? `<text x="${cx}" y="${round(cy - 24, 1)}" text-anchor="middle" class="cop-host-glyph">★ HOST</text>`
      : '';
    const status = offline ? 'offline' : (peer.isHost ? 'host' : peer.device.split(' ')[1] || 'peer');
    return `
      <g class="${classes}" data-cop-peer="${escapeHtml(peer.id)}" role="button" tabindex="0"
         aria-label="Select ${escapeHtml(peer.name)}, ${offline ? 'offline' : 'online'}${peer.isHost ? ', host' : ''}">
        ${ring}
        ${hostBadge}
        <circle cx="${cx}" cy="${cy}" r="14" fill="${escapeHtml(peer.color)}" class="cop-peer-dot" />
        <circle cx="${cx}" cy="${cy}" r="14" fill="none" class="cop-peer-stroke" />
        <text x="${cx}" y="${round(cy + 34, 1)}" text-anchor="middle" class="cop-peer-name">${escapeHtml(peer.name)}</text>
        <text x="${cx}" y="${round(cy + 48, 1)}" text-anchor="middle" class="cop-peer-meta">${escapeHtml(status)}</text>
      </g>`;
  }).join('');

  const rings = [50, 100, 150].map((radius) => (
    `<circle cx="200" cy="200" r="${radius}" class="cop-ring" />`
  )).join('');

  // Listener facing cone rotates with yaw; 0° points toward +Z (top of radar).
  const conePath = 'M200 200 L168 118 A92 92 0 0 1 232 118 Z';

  return `
    <svg class="cop-radar-svg" viewBox="0 0 400 400" role="img"
         aria-label="Top-down LAN room radar with ${snapshot.peers.length} peers and listener yaw ${round(yaw, 1)} degrees">
      <defs>
        <radialGradient id="cop-radar-bg" cx="50%" cy="50%" r="70%">
          <stop offset="0%" stop-color="#1b0a14" />
          <stop offset="100%" stop-color="#07070c" />
        </radialGradient>
        <linearGradient id="cop-cone-grad" x1="0" y1="0" x2="0" y2="1">
          <stop offset="0%" stop-color="#ff2e58" stop-opacity="0.34" />
          <stop offset="100%" stop-color="#ff2e58" stop-opacity="0.02" />
        </linearGradient>
      </defs>
      <rect x="20" y="20" width="360" height="360" rx="30" fill="url(#cop-radar-bg)" class="cop-room-floor" />
      <g class="cop-grid">
        <line x1="125" y1="25" x2="125" y2="375" />
        <line x1="200" y1="25" x2="200" y2="375" />
        <line x1="275" y1="25" x2="275" y2="375" />
        <line x1="25" y1="125" x2="375" y2="125" />
        <line x1="25" y1="200" x2="375" y2="200" />
        <line x1="25" y1="275" x2="375" y2="275" />
      </g>
      ${rings}
      <g transform="rotate(${round(yaw, 2)} 200 200)">
        <path d="${conePath}" fill="url(#cop-cone-grad)" />
        <line x1="200" y1="200" x2="200" y2="88" class="cop-listener-ray" />
        <polygon points="200,74 190,96 210,96" class="cop-listener-arrow" />
      </g>
      <circle cx="200" cy="200" r="17" class="cop-listener-body" />
      <text x="200" y="205" text-anchor="middle" class="cop-listener-label">YOU</text>
      <text x="200" y="368" text-anchor="middle" class="cop-room-caption">LAN ROOM · 8 × 8 m · ${escapeHtml(snapshot.pin.slice(0, 3))} ${escapeHtml(snapshot.pin.slice(3))} · ${COPRESENCE_MAX_HEADSETS} HEADSET FLEET</text>
      ${peerNodes}
    </svg>`;
}

function renderSpatializer(snapshot) {
  const spatial = snapshot.selectedSpatial || computeSpatialAudioPan(snapshot.listenerYawDeg, 0, 0);
  const peer = snapshot.selectedPeer;
  const leftPct = clamp(Math.round(spatial.gainL * 100), 0, 100);
  const rightPct = clamp(Math.round(spatial.gainR * 100), 0, 100);
  const panPct = clamp(((spatial.pan + 1) / 2) * 100, 0, 100);
  return `
    <section class="cop-card cop-spatial-card" aria-label="Bose open-ear voice spatializer">
      <header class="cop-card-head">
        <div>
          <p class="cop-kicker">3D VOICE SPATIALIZER</p>
          <h3>Bose Open-Ear Stereo Bus</h3>
        </div>
        <span class="cop-chip">${peer ? escapeHtml(peer.name) : 'No peer'}</span>
      </header>
      <div class="cop-meter-grid">
        <div class="cop-meter-row">
          <span class="cop-meter-tag">L</span>
          <div class="cop-meter-track"><span class="cop-meter-fill cop-meter-l" style="width:${leftPct}%"></span></div>
          <span class="cop-meter-value" data-cop-gain-l>${spatial.gainL.toFixed(2)}</span>
        </div>
        <div class="cop-meter-row">
          <span class="cop-meter-tag">R</span>
          <div class="cop-meter-track"><span class="cop-meter-fill cop-meter-r" style="width:${rightPct}%"></span></div>
          <span class="cop-meter-value" data-cop-gain-r>${spatial.gainR.toFixed(2)}</span>
        </div>
      </div>
      <div class="cop-balance">
        <span class="cop-balance-label">L</span>
        <div class="cop-balance-track">
          <span class="cop-balance-center"></span>
          <span class="cop-balance-dot" style="left:${panPct.toFixed(1)}%" data-cop-pan-dot></span>
        </div>
        <span class="cop-balance-label">R</span>
      </div>
      <div class="cop-spatial-stats">
        <div><span class="cop-stat-label">PAN</span><strong data-cop-pan>${formatSigned(spatial.pan)} · ${panLabel(spatial.pan)}</strong></div>
        <div><span class="cop-stat-label">AZIMUTH</span><strong data-cop-azimuth>${formatSigned(spatial.azimuthDeg, 1)}°</strong></div>
        <div><span class="cop-stat-label">DISTANCE</span><strong data-cop-distance>${spatial.distance.toFixed(2)} m</strong></div>
        <div><span class="cop-stat-label">ROLLOFF</span><strong data-cop-gain>${spatial.gainDb.toFixed(1)} dB</strong></div>
      </div>
      <label class="cop-yaw-control">
        <span>Listener yaw <strong data-cop-yaw-value>${formatSigned(snapshot.listenerYawDeg, 0)}°</strong></span>
        <input type="range" min="-180" max="180" step="5" value="${round(snapshot.listenerYawDeg, 0)}"
               data-cop-yaw aria-label="Listener yaw in degrees" />
      </label>
      <p class="cop-note">Constant-power L/R (L² + R² = 1 at 1 m) · inverse-distance rolloff · ${peer ? `${escapeHtml(peer.name)} is ${spatial.distance.toFixed(2)} m away` : 'select a peer'}.</p>
    </section>`;
}

function renderWhiteboard(snapshot) {
  const strokeSvg = snapshot.mergedStrokes.map((stroke) => {
    const points = strokePath(stroke);
    if (!points) return '';
    return `<polyline points="${points}" fill="none" stroke="${escapeHtml(stroke.color)}"
      stroke-width="${round(stroke.width, 1)}" stroke-linecap="round" stroke-linejoin="round"
      class="cop-stroke" data-cop-stroke="${escapeHtml(stroke.id)}" />`;
  }).join('');
  const localOnly = snapshot.localStrokes.length;
  const remoteOnly = snapshot.remoteStrokes.length;
  const orderText = snapshot.lastReorderOrder.length
    ? snapshot.lastReorderOrder.join(' → ')
    : 'not replayed yet';
  const convergenceBadge = snapshot.replayVerified
    ? `<span class="cop-ok" data-cop-convergence>✓ Converged after out-of-order replay</span>`
    : `<span class="cop-pending" data-cop-convergence>Ready · press Replay to prove convergence</span>`;

  return `
    <section class="cop-card cop-crdt-card" aria-label="CRDT shared whiteboard">
      <header class="cop-card-head">
        <div>
          <p class="cop-kicker">CRDT SHARED WHITEBOARD</p>
          <h3>LWW Stroke Merge · Deterministic</h3>
        </div>
        <span class="cop-chip">${snapshot.mergedStrokes.length} strokes</span>
      </header>
      <div class="cop-board-wrap">
        <svg class="cop-board" viewBox="0 0 360 180" role="img"
             aria-label="Shared whiteboard showing ${snapshot.mergedStrokes.length} merged CRDT strokes">
          <defs>
            <pattern id="cop-board-grid" width="20" height="20" patternUnits="userSpaceOnUse">
              <path d="M20 0H0V20" fill="none" stroke="rgba(255,255,255,0.05)" stroke-width="1" />
            </pattern>
          </defs>
          <rect x="0" y="0" width="360" height="180" rx="14" fill="#0b0b12" />
          <rect x="0" y="0" width="360" height="180" rx="14" fill="url(#cop-board-grid)" />
          ${strokeSvg}
        </svg>
      </div>
      <div class="cop-crdt-meta">
        <span>Local replica: <strong>${localOnly}</strong> strokes</span>
        <span>Remote replica: <strong>${remoteOnly}</strong> strokes</span>
        <span>Merged: <strong data-cop-merged-count>${snapshot.mergedStrokes.length}</strong></span>
      </div>
      <div class="cop-crdt-actions">
        <button type="button" class="cop-btn cop-btn-primary" data-cop-action="reorder">Out-of-Order Packet Replay</button>
        <button type="button" class="cop-btn" data-cop-action="add-local">Add Local Stroke</button>
        <button type="button" class="cop-btn" data-cop-action="add-remote">Add Remote Stroke</button>
      </div>
      <div class="cop-delivery-log">
        <span class="cop-log-label">Replay #${snapshot.reorderCount} delivery order</span>
        <code data-cop-order>${escapeHtml(orderText)}</code>
      </div>
      <div class="cop-convergence-row">${convergenceBadge}</div>
      <p class="cop-note">Conflict on <code>stroke-shared-1</code>: remote clock 5 beats local clock 2. Merge is commutative, associative and idempotent.</p>
    </section>`;
}

function renderFleet(snapshot) {
  const rows = snapshot.peers.map((peer) => {
    const isHost = peer.isHost;
    const selected = peer.id === snapshot.selectedPeerId;
    const status = !peer.online ? 'Offline' : isHost ? 'Host' : 'Connected';
    return `
      <li class="cop-fleet-row${selected ? ' is-selected' : ''}${!peer.online ? ' is-offline' : ''}">
        <span class="cop-fleet-dot" style="background:${escapeHtml(peer.color)}"></span>
        <span class="cop-fleet-name">${escapeHtml(peer.name)}${isHost ? ' <em>★ host</em>' : ''}</span>
        <span class="cop-fleet-device">${escapeHtml(peer.device)}</span>
        <span class="cop-fleet-status">${status}</span>
      </li>`;
  }).join('');
  const migrationText = snapshot.lastMigration
    ? (snapshot.lastMigration.migrated
      ? `${snapshot.lastMigration.previousHostId} → ${snapshot.lastMigration.hostId}`
      : 'No online failover candidate')
    : 'Host stable';

  return `
    <section class="cop-card cop-fleet-card" aria-label="16-headset fleet sync">
      <header class="cop-card-head">
        <div>
          <p class="cop-kicker">16-HEADSET FLEET SYNC</p>
          <h3>PIN Join &amp; Host Failover</h3>
        </div>
        <div class="cop-pin" data-cop-pin aria-label="Room join PIN ${escapeHtml(pinDisplay(snapshot.pin))}">
          <span class="cop-pin-lock">◆</span>
          <span class="cop-pin-digits">${escapeHtml(pinDisplay(snapshot.pin))}</span>
        </div>
      </header>
      <ul class="cop-fleet-list">${rows}</ul>
      <div class="cop-fleet-footer">
        <div class="cop-host-readout">
          <span class="cop-stat-label">CURRENT HOST</span>
          <strong data-cop-host-id>${escapeHtml(snapshot.hostId || 'none')}</strong>
          <span class="cop-migration-log" data-cop-migration-log>${escapeHtml(migrationText)} · failovers ${snapshot.migrationCount}</span>
        </div>
        <button type="button" class="cop-btn cop-btn-danger" data-cop-action="migrate">Host Failover Demo</button>
      </div>
      <p class="cop-note">6-digit PIN joins up to ${COPRESENCE_MAX_HEADSETS} headsets · earliest-join deterministic failover on host loss.</p>
    </section>`;
}

export function buildCopresenceRoomLabMarkup(snapshot) {
  const s = snapshot;
  return `
  <div class="cop-root" data-cop-root>
    <div class="cop-hero">
      <div>
        <p class="cop-eyebrow">WAVE 15 · LAN CO-PRESENCE</p>
        <h2 class="cop-title">Co-Presence Room Lab</h2>
        <p class="cop-subtitle">Drag the four LAN peers across the room radar, watch Bose open-ear L/R gains update live, then reorder CRDT whiteboard packets to prove deterministic convergence.</p>
      </div>
      <div class="cop-hero-badges">
        <span class="cop-hero-badge">${s.peers.filter((p) => p.online).length}/${s.peers.length} peers online</span>
        <span class="cop-hero-badge cop-hero-pin">PIN ${escapeHtml(pinDisplay(s.pin))}</span>
      </div>
    </div>
    <div class="cop-layout">
      <section class="cop-card cop-radar-card" aria-label="LAN room radar">
        <header class="cop-card-head">
          <div>
            <p class="cop-kicker">LAN AVATAR SYNC · TOP-DOWN RADAR</p>
            <h3>Move Peers · Drag Any Avatar</h3>
          </div>
          <span class="cop-chip">${round(s.listenerYawDeg, 0)}° yaw</span>
        </header>
        <div class="cop-radar-wrap" data-cop-radar>
          ${renderRadarSvg(s)}
        </div>
        <div class="cop-peer-chips">
          ${s.peers.map((peer) => `
            <button type="button" class="cop-peer-chip${peer.id === s.selectedPeerId ? ' is-selected' : ''}${!peer.online ? ' is-offline' : ''}"
                    data-cop-select="${escapeHtml(peer.id)}" aria-pressed="${peer.id === s.selectedPeerId ? 'true' : 'false'}">
              <span class="cop-chip-dot" style="background:${escapeHtml(peer.color)}"></span>
              ${escapeHtml(peer.name)}
            </button>`).join('')}
        </div>
        <p class="cop-note">Drag a peer on the radar (or select it below) to update the voice spatializer meters.</p>
      </section>
      <div class="cop-side">
        ${renderSpatializer(s)}
        ${renderFleet(s)}
      </div>
      ${renderWhiteboard(s)}
    </div>
  </div>`;
}

export const COPRESENCE_LAB_CSS = `
.cop-root { --cop-bg: #07070c; --cop-panel: #0f0f18; --cop-panel-2: #141422; --cop-line: rgba(255,255,255,0.09); --cop-text: #f4f4f8; --cop-muted: #9a9ab0; --cop-crimson: #ff2e58; --cop-cyan: #48d7ff; --cop-amber: #ffb648; color: var(--cop-text); font-family: Inter, ui-sans-serif, system-ui, -apple-system, BlinkMacSystemFont, "Segoe UI", sans-serif; background: radial-gradient(120% 90% at 10% 0%, #1a0a14 0%, #07070c 55%, #050509 100%); border: 1px solid var(--cop-line); border-radius: 24px; padding: 22px; box-sizing: border-box; }
.cop-root *, .cop-root *::before, .cop-root *::after { box-sizing: border-box; }
.cop-hero { display: flex; justify-content: space-between; gap: 18px; flex-wrap: wrap; margin-bottom: 18px; }
.cop-eyebrow { margin: 0 0 6px; font-size: 11px; letter-spacing: 0.18em; font-weight: 700; color: var(--cop-crimson); }
.cop-title { margin: 0; font-size: clamp(24px, 3.2vw, 34px); line-height: 1.05; letter-spacing: -0.02em; }
.cop-subtitle { margin: 8px 0 0; color: var(--cop-muted); font-size: 14px; max-width: 660px; line-height: 1.5; }
.cop-hero-badges { display: flex; align-items: flex-start; gap: 8px; flex-wrap: wrap; }
.cop-hero-badge { border: 1px solid var(--cop-line); background: rgba(255,255,255,0.03); padding: 7px 11px; border-radius: 999px; font-size: 12px; font-weight: 600; color: #d9d9e6; }
.cop-hero-pin { border-color: rgba(255,46,88,0.45); color: #ffd6de; background: rgba(255,46,88,0.12); letter-spacing: 0.08em; }
.cop-layout { display: grid; grid-template-columns: minmax(0, 1.15fr) minmax(0, 0.85fr); gap: 16px; align-items: start; }
.cop-side { display: grid; gap: 16px; }
.cop-crdt-card { grid-column: 1 / -1; }
.cop-card { background: linear-gradient(180deg, rgba(255,255,255,0.035), rgba(255,255,255,0.01)), var(--cop-panel); border: 1px solid var(--cop-line); border-radius: 18px; padding: 16px; min-width: 0; }
.cop-card-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 10px; margin-bottom: 12px; }
.cop-card-head h3 { margin: 3px 0 0; font-size: 16px; letter-spacing: -0.01em; }
.cop-kicker { margin: 0; font-size: 10px; letter-spacing: 0.15em; color: var(--cop-muted); font-weight: 700; }
.cop-chip { font-size: 11px; padding: 5px 9px; border-radius: 999px; border: 1px solid var(--cop-line); color: #d7d7e5; background: rgba(255,255,255,0.04); white-space: nowrap; }
.cop-radar-wrap { position: relative; border-radius: 16px; overflow: hidden; border: 1px solid var(--cop-line); background: #07070c; touch-action: none; cursor: grab; }
.cop-radar-wrap:active { cursor: grabbing; }
.cop-radar-svg { display: block; width: 100%; height: auto; user-select: none; }
.cop-room-floor { stroke: rgba(255,46,88,0.28); stroke-width: 1.5; }
.cop-grid line { stroke: rgba(255,255,255,0.045); stroke-width: 1; }
.cop-ring { fill: none; stroke: rgba(255,255,255,0.07); stroke-width: 1; stroke-dasharray: 4 6; }
.cop-listener-body { fill: #1b1b2a; stroke: rgba(255,255,255,0.35); stroke-width: 1.5; }
.cop-listener-label { fill: #d8d8e8; font-size: 7px; font-weight: 800; letter-spacing: 0.08em; }
.cop-listener-ray { stroke: rgba(255,46,88,0.75); stroke-width: 2; }
.cop-listener-arrow { fill: var(--cop-crimson); }
.cop-room-caption { fill: rgba(255,255,255,0.38); font-size: 7.5px; letter-spacing: 0.12em; font-weight: 700; }
.cop-peer { cursor: pointer; outline: none; }
.cop-peer-dot { transition: transform 120ms ease; }
.cop-peer-stroke { stroke: rgba(0,0,0,0.55); stroke-width: 2.5; }
.cop-peer-halo { fill: rgba(255,255,255,0.07); stroke: rgba(255,255,255,0.6); stroke-width: 1.2; stroke-dasharray: 3 3; }
.cop-peer-name { fill: #f2f2fa; font-size: 10px; font-weight: 700; pointer-events: none; }
.cop-peer-meta { fill: rgba(255,255,255,0.48); font-size: 7.5px; letter-spacing: 0.06em; text-transform: uppercase; pointer-events: none; }
.cop-host-glyph { fill: var(--cop-amber); font-size: 7px; font-weight: 800; letter-spacing: 0.08em; }
.cop-peer.is-offline { opacity: 0.35; }
.cop-peer.is-offline .cop-peer-dot { stroke-dasharray: 3 3; }
.cop-peer.is-selected .cop-peer-dot { stroke: #fff; stroke-width: 1.5; }
.cop-peer-chips { display: flex; flex-wrap: wrap; gap: 7px; margin-top: 10px; }
.cop-peer-chip { display: inline-flex; align-items: center; gap: 6px; border: 1px solid var(--cop-line); background: rgba(255,255,255,0.03); color: #dcdceb; padding: 6px 10px; border-radius: 999px; font-size: 12px; font-weight: 600; cursor: pointer; }
.cop-peer-chip.is-selected { border-color: rgba(255,255,255,0.5); background: rgba(255,255,255,0.1); color: #fff; }
.cop-peer-chip.is-offline { opacity: 0.45; text-decoration: line-through; }
.cop-chip-dot { width: 8px; height: 8px; border-radius: 50%; display: inline-block; }
.cop-meter-grid { display: grid; gap: 9px; }
.cop-meter-row { display: grid; grid-template-columns: 18px minmax(0, 1fr) 42px; align-items: center; gap: 8px; }
.cop-meter-tag { font-size: 11px; font-weight: 800; color: var(--cop-muted); }
.cop-meter-track { height: 10px; border-radius: 999px; background: rgba(255,255,255,0.07); overflow: hidden; }
.cop-meter-fill { display: block; height: 100%; border-radius: 999px; transition: width 150ms ease; }
.cop-meter-l { background: linear-gradient(90deg, #ff2e58, #ff7a92); }
.cop-meter-r { background: linear-gradient(90deg, #1b9fe0, #48d7ff); }
.cop-meter-value { font-variant-numeric: tabular-nums; font-size: 12px; color: #e6e6f2; text-align: right; }
.cop-balance { display: flex; align-items: center; gap: 8px; margin: 13px 0 4px; }
.cop-balance-label { font-size: 10px; font-weight: 800; color: var(--cop-muted); }
.cop-balance-track { position: relative; flex: 1; height: 6px; border-radius: 999px; background: linear-gradient(90deg, rgba(255,46,88,0.35), rgba(255,255,255,0.08) 50%, rgba(72,215,255,0.35)); }
.cop-balance-center { position: absolute; left: 50%; top: -3px; width: 1px; height: 12px; background: rgba(255,255,255,0.35); }
.cop-balance-dot { position: absolute; top: 50%; width: 12px; height: 12px; border-radius: 50%; background: #fff; border: 2px solid var(--cop-crimson); transform: translate(-50%, -50%); transition: left 150ms ease; }
.cop-spatial-stats { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 8px; margin-top: 12px; }
.cop-spatial-stats > div { background: rgba(255,255,255,0.03); border: 1px solid var(--cop-line); border-radius: 10px; padding: 8px; min-width: 0; }
.cop-stat-label { display: block; font-size: 9px; letter-spacing: 0.12em; font-weight: 700; color: var(--cop-muted); margin-bottom: 3px; }
.cop-spatial-stats strong { font-size: 12px; font-variant-numeric: tabular-nums; white-space: nowrap; }
.cop-yaw-control { display: block; margin-top: 13px; font-size: 12px; color: var(--cop-muted); }
.cop-yaw-control strong { color: #f0f0f8; font-variant-numeric: tabular-nums; }
.cop-yaw-control input[type="range"] { width: 100%; margin-top: 6px; accent-color: var(--cop-crimson); }
.cop-note { margin: 10px 0 0; font-size: 11.5px; line-height: 1.5; color: var(--cop-muted); }
.cop-note code { font-size: 11px; color: #ffd6de; background: rgba(255,46,88,0.12); padding: 1px 4px; border-radius: 4px; }
.cop-board-wrap { border: 1px solid var(--cop-line); border-radius: 16px; overflow: hidden; background: #0b0b12; }
.cop-board { display: block; width: 100%; height: auto; }
.cop-stroke { filter: drop-shadow(0 0 4px rgba(255,255,255,0.12)); }
.cop-crdt-meta { display: flex; flex-wrap: wrap; gap: 14px; margin-top: 10px; font-size: 12px; color: var(--cop-muted); }
.cop-crdt-meta strong { color: #f2f2fa; }
.cop-crdt-actions { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 12px; }
.cop-btn { border: 1px solid var(--cop-line); background: rgba(255,255,255,0.05); color: #f0f0f8; padding: 9px 13px; border-radius: 11px; font-size: 12px; font-weight: 700; cursor: pointer; font-family: inherit; }
.cop-btn:hover { background: rgba(255,255,255,0.1); }
.cop-btn-primary { background: linear-gradient(135deg, #ff2e58, #c41e3f); border-color: rgba(255,122,146,0.6); color: #fff; box-shadow: 0 8px 22px rgba(255,46,88,0.25); }
.cop-btn-danger { background: rgba(255,46,88,0.14); border-color: rgba(255,46,88,0.45); color: #ffd6de; }
.cop-delivery-log { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-top: 11px; font-size: 11.5px; color: var(--cop-muted); }
.cop-delivery-log code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; color: #d9e9ff; background: rgba(72,215,255,0.08); border: 1px solid rgba(72,215,255,0.18); padding: 3px 7px; border-radius: 6px; }
.cop-log-label { font-size: 10px; letter-spacing: 0.12em; text-transform: uppercase; font-weight: 700; }
.cop-convergence-row { margin-top: 9px; }
.cop-ok { color: #7cf0b2; font-size: 12px; font-weight: 700; }
.cop-pending { color: var(--cop-amber); font-size: 12px; font-weight: 600; }
.cop-pin { display: inline-flex; align-items: center; gap: 8px; padding: 7px 11px; border-radius: 11px; border: 1px solid rgba(255,46,88,0.45); background: rgba(255,46,88,0.12); }
.cop-pin-lock { color: var(--cop-crimson); font-size: 11px; }
.cop-pin-digits { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 16px; font-weight: 800; letter-spacing: 0.14em; color: #fff; }
.cop-fleet-list { list-style: none; margin: 0; padding: 0; display: grid; gap: 6px; }
.cop-fleet-row { display: grid; grid-template-columns: 10px minmax(0, 1.1fr) minmax(0, 1fr) auto; gap: 8px; align-items: center; padding: 8px 9px; border-radius: 10px; border: 1px solid transparent; background: rgba(255,255,255,0.025); font-size: 12px; }
.cop-fleet-row.is-selected { border-color: rgba(255,255,255,0.22); background: rgba(255,255,255,0.06); }
.cop-fleet-row.is-offline { opacity: 0.45; }
.cop-fleet-dot { width: 8px; height: 8px; border-radius: 50%; }
.cop-fleet-name { font-weight: 700; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.cop-fleet-name em { font-style: normal; color: var(--cop-amber); font-size: 10px; }
.cop-fleet-device { color: var(--cop-muted); font-size: 11px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.cop-fleet-status { font-size: 10px; font-weight: 700; letter-spacing: 0.06em; text-transform: uppercase; color: #bfc0d4; }
.cop-fleet-footer { display: flex; justify-content: space-between; align-items: flex-end; gap: 12px; flex-wrap: wrap; margin-top: 13px; }
.cop-host-readout strong { display: block; font-size: 13px; margin-bottom: 2px; }
.cop-migration-log { font-size: 11px; color: var(--cop-muted); }
@media (max-width: 860px) { .cop-layout { grid-template-columns: minmax(0, 1fr); } .cop-crdt-card { grid-column: auto; } .cop-spatial-stats { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (prefers-reduced-motion: reduce) { .cop-root * { transition: none !important; } }
`;

/** Inject the lab stylesheet once per document. Safe no-op without a DOM. */
export function ensureCopresenceLabStyles(doc, target) {
  if (!doc || typeof doc.createElement !== 'function') return false;
  const existing = typeof doc.getElementById === 'function'
    ? doc.getElementById(COPRESENCE_LAB_STYLE_ID)
    : null;
  if (existing) return false;
  try {
    const style = doc.createElement('style');
    style.id = COPRESENCE_LAB_STYLE_ID;
    style.textContent = COPRESENCE_LAB_CSS;
    const parent = doc.head || target || null;
    if (!parent || typeof parent.appendChild !== 'function') return false;
    parent.appendChild(style);
    return true;
  } catch {
    return false;
  }
}

/* ── 5. Mount ──────────────────────────────────────────────────────────────── */

const mountedInstances = new WeakMap();

function createMockableController(target, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountedInstances.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try { previous.destroy(); } catch { /* ignore stale teardown */ }
  }

  const win = opts.window
    || (doc.defaultView && typeof doc.defaultView === 'object' ? doc.defaultView : null)
    || (typeof window !== 'undefined' ? window : null);

  ensureCopresenceLabStyles(doc, target);

  const state = createInitialCopresenceState(opts);
  if (opts.selectedPeerId && state.peers.some((p) => p.id === opts.selectedPeerId)) {
    state.selectedPeerId = opts.selectedPeerId;
  }

  let destroyed = false;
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

  const q = (sel) => {
    if (typeof target.querySelector !== 'function') return null;
    try { return target.querySelector(sel); } catch { return null; }
  };
  const qa = (sel) => {
    if (typeof target.querySelectorAll !== 'function') return [];
    try { return Array.from(target.querySelectorAll(sel)); } catch { return []; }
  };

  function snapshot() {
    return snapshotCopresenceState({ ...state, destroyed });
  }

  function render() {
    if (destroyed) return false;
    const markup = buildCopresenceRoomLabMarkup(snapshot());
    if ('innerHTML' in target) target.innerHTML = markup;
    return true;
  }

  function recomputeStrokes() {
    state.mergedStrokes = mergeCrdtStrokes(state.localStrokes, state.remoteStrokes);
    state.converged = true;
    state.replayVerified = false;
  }

  function findPeer(peerId) {
    return state.peers.find((peer) => peer.id === peerId) || null;
  }

  function selectPeer(peerId) {
    if (destroyed) return null;
    const peer = findPeer(peerId);
    if (!peer) return null;
    state.selectedPeerId = peer.id;
    render();
    return clone({ peer, spatial: computeSpatialAudioPan(state.listenerYawDeg, peer.x, peer.z) });
  }

  function movePeer(peerId, x, z) {
    if (destroyed) return null;
    const peer = findPeer(peerId);
    if (!peer) return null;
    peer.x = round(clamp(finiteNumber(x, peer.x), -COPRESENCE_ROOM_HALF, COPRESENCE_ROOM_HALF), 3);
    peer.z = round(clamp(finiteNumber(z, peer.z), -COPRESENCE_ROOM_HALF, COPRESENCE_ROOM_HALF), 3);
    state.selectedPeerId = peer.id;
    render();
    return {
      ...peer,
      spatial: computeSpatialAudioPan(state.listenerYawDeg, peer.x, peer.z),
    };
  }

  function setListenerYaw(yawDeg) {
    if (destroyed) return null;
    state.listenerYawDeg = round(clamp(finiteNumber(yawDeg, state.listenerYawDeg), -180, 180), 2);
    render();
    return state.listenerYawDeg;
  }

  function addStroke(sideOrStroke = 'local', maybeStroke = null) {
    if (destroyed) return { ok: false, reason: 'destroyed' };
    let side = 'local';
    let input = maybeStroke;
    if (sideOrStroke && typeof sideOrStroke === 'object') {
      input = sideOrStroke;
    } else if (sideOrStroke === 'remote' || sideOrStroke === 'local') {
      side = sideOrStroke;
    } else if (sideOrStroke !== undefined && sideOrStroke !== null) {
      return { ok: false, reason: 'invalid-side' };
    }

    const seq = state.strokeSeq;
    const defaultPoints = side === 'local'
      ? [[40 + (seq * 17) % 140, 40 + (seq * 23) % 90], [80 + (seq * 17) % 140, 60 + (seq * 29) % 90], [120 + (seq * 13) % 140, 46 + (seq * 19) % 100]]
      : [[180 + (seq * 13) % 130, 36 + (seq * 17) % 90], [216 + (seq * 11) % 100, 64 + (seq * 23) % 80], [252 + (seq * 7) % 80, 44 + (seq * 29) % 90]];

    const raw = input && typeof input === 'object'
      ? { ...input }
      : {};
    const candidate = {
      id: raw.id !== undefined && raw.id !== null && String(raw.id)
        ? String(raw.id)
        : `${side}-${seq}`,
      peerId: raw.peerId ?? raw.authorId ?? (side === 'local' ? 'local-aura' : 'remote-kite'),
      updatedAt: raw.updatedAt ?? raw.clock ?? raw.lamport ?? state.clockSeed,
      color: raw.color ?? (side === 'local' ? '#ff2e58' : '#48d7ff'),
      width: raw.width ?? 3,
      points: Array.isArray(raw.points) && raw.points.length ? raw.points : defaultPoints.map((p) => [...p]),
    };
    const normalized = normalizeStroke(candidate);
    if (!normalized) return { ok: false, reason: 'invalid-stroke' };

    state.strokeSeq += 1;
    state.clockSeed = Math.max(state.clockSeed + 1, Math.ceil(normalized.updatedAt) + 1);

    if (side === 'local') {
      state.localStrokes = mergeCrdtStrokes(state.localStrokes, [normalized]);
    } else {
      state.remoteStrokes = mergeCrdtStrokes(state.remoteStrokes, [normalized]);
    }
    recomputeStrokes();
    render();
    return {
      ok: true,
      side,
      stroke: clone(normalized),
      merged: clone(state.mergedStrokes),
      converged: state.converged,
    };
  }

  function simulatePacketReorder() {
    if (destroyed) {
      return { ok: false, reason: 'destroyed', converged: false, order: [], merged: [] };
    }
    const local = state.localStrokes;
    const remote = state.remoteStrokes;

    // Deterministic out-of-order delivery: reverse the remote ids, then rotate
    // by the replay counter so repeated presses show a different permutation.
    const baseOrder = [...remote].sort((a, b) => compareStrings(a.id, b.id)).reverse();
    const rotation = baseOrder.length ? state.reorderCount % baseOrder.length : 0;
    const order = [...baseOrder.slice(rotation), ...baseOrder.slice(0, rotation)];

    let leftReplica = mergeCrdtStrokes(local, []);
    for (const stroke of order) {
      leftReplica = mergeCrdtStrokes(leftReplica, [stroke]);
    }

    let rightReplica = mergeCrdtStrokes(remote, []);
    const localReversed = [...local].sort((a, b) => compareStrings(a.id, b.id)).reverse();
    for (const stroke of localReversed) {
      rightReplica = mergeCrdtStrokes(rightReplica, [stroke]);
    }

    const leftJson = JSON.stringify(leftReplica);
    const rightJson = JSON.stringify(rightReplica);
    const converged = leftJson === rightJson;

    state.mergedStrokes = leftReplica;
    state.converged = converged;
    state.replayVerified = converged;
    state.reorderCount += 1;
    state.lastReorderOrder = order.map((stroke) => stroke.id);
    render();

    return {
      ok: true,
      converged,
      order: [...state.lastReorderOrder],
      merged: clone(leftReplica),
      deliveries: order.length + localReversed.length,
      reorderCount: state.reorderCount,
    };
  }

  function triggerHostMigration() {
    if (destroyed) return { ok: false, reason: 'destroyed' };
    const currentHost = state.peers.find((peer) => peer.isHost);
    if (!currentHost) return { ok: false, reason: 'no-host' };
    if (currentHost.online === false) {
      return { ok: false, reason: 'host-offline' };
    }

    const withHostDropped = state.peers.map((peer) => (
      peer.id === currentHost.id ? { ...peer, online: false } : { ...peer }
    ));
    const result = simulateHostMigration(withHostDropped);

    state.peers = result.members.map((member) => ({
      ...member,
      x: round(clamp(member.x, -COPRESENCE_ROOM_HALF, COPRESENCE_ROOM_HALF), 3),
      z: round(clamp(member.z, -COPRESENCE_ROOM_HALF, COPRESENCE_ROOM_HALF), 3),
    }));
    state.previousHostId = result.previousHostId;
    state.hostId = result.hostId;
    state.lastMigration = {
      hostId: result.hostId,
      previousHostId: result.previousHostId,
      promotedId: result.promotedId,
      migrated: result.migrated,
      candidates: [...result.candidates],
    };

    if (!result.migrated) {
      render();
      return {
        ok: false,
        reason: 'no-online-peers',
        migrated: false,
        hostId: result.hostId,
        previousHostId: result.previousHostId,
        promotedId: result.promotedId,
        members: clone(state.peers),
      };
    }

    state.migrationCount += 1;
    if (state.selectedPeerId === result.previousHostId) {
      state.selectedPeerId = result.promotedId;
    }
    render();
    return {
      ok: true,
      reason: 'migrated',
      migrated: true,
      hostId: result.hostId,
      previousHostId: result.previousHostId,
      promotedId: result.promotedId,
      candidates: [...result.candidates],
      members: clone(state.peers),
      migrationCount: state.migrationCount,
    };
  }

  /* ── Event delegation ────────────────────────────────────────────────── */

  function closestWith(node, attribute) {
    let el = node;
    let depth = 0;
    while (el && depth < 14) {
      if (attr(el, attribute) !== null && attr(el, attribute) !== undefined) return el;
      if (typeof el.closest === 'function') {
        try {
          const hit = el.closest(`[${attribute}]`);
          if (hit) return hit;
        } catch { /* ignore */ }
      }
      el = el.parentNode || el.parentElement || null;
      depth += 1;
    }
    return null;
  }

  let dragPeerId = null;

  function radarPointFromEvent(event) {
    const radar = q('[data-cop-radar]');
    if (!radar || typeof radar.getBoundingClientRect !== 'function') return null;
    const rect = radar.getBoundingClientRect();
    if (!rect || !(rect.width > 0) || !(rect.height > 0)) return null;
    const nx = clamp((event.clientX - rect.left) / rect.width, 0, 1);
    const ny = clamp((event.clientY - rect.top) / rect.height, 0, 1);
    // Match the SVG 400×400 viewBox: room rect spans 20..380 (with padding).
    const roomMin = 20 / 400;
    const roomMax = 380 / 400;
    const ux = clamp((nx - roomMin) / (roomMax - roomMin), 0, 1);
    const uy = clamp((ny - roomMin) / (roomMax - roomMin), 0, 1);
    return {
      x: round((ux * 2 - 1) * COPRESENCE_ROOM_HALF, 3),
      z: round(((1 - uy) * 2 - 1) * COPRESENCE_ROOM_HALF, 3),
    };
  }

  function handleClick(event) {
    if (destroyed) return;
    const targetNode = event && event.target;
    if (!targetNode) return;

    const actionEl = closestWith(targetNode, 'data-cop-action');
    if (actionEl) {
      const action = attr(actionEl, 'data-cop-action');
      if (action === 'reorder') simulatePacketReorder();
      else if (action === 'migrate') triggerHostMigration();
      else if (action === 'add-local') addStroke('local');
      else if (action === 'add-remote') addStroke('remote');
      return;
    }

    const selectEl = closestWith(targetNode, 'data-cop-select') || closestWith(targetNode, 'data-cop-peer');
    if (selectEl) {
      const peerId = attr(selectEl, 'data-cop-select') || attr(selectEl, 'data-cop-peer');
      if (peerId) selectPeer(peerId);
    }
  }

  function handlePointerDown(event) {
    if (destroyed) return;
    const node = event && event.target;
    const peerEl = closestWith(node, 'data-cop-peer');
    if (peerEl) {
      const peerId = attr(peerEl, 'data-cop-peer');
      if (!peerId) return;
      dragPeerId = peerId;
      selectPeer(peerId);
      if (event.pointerId !== undefined && typeof target.setPointerCapture === 'function') {
        try { target.setPointerCapture(event.pointerId); } catch { /* ignore */ }
      }
      if (typeof event.preventDefault === 'function') event.preventDefault();
    }
  }

  function handlePointerMove(event) {
    if (destroyed || !dragPeerId) return;
    const point = radarPointFromEvent(event);
    if (!point) return;
    movePeer(dragPeerId, point.x, point.z);
  }

  function handlePointerUp() {
    dragPeerId = null;
  }

  function handleInput(event) {
    if (destroyed) return;
    const node = event && event.target;
    const yawEl = closestWith(node, 'data-cop-yaw');
    if (yawEl && 'value' in yawEl) setListenerYaw(yawEl.value);
  }

  function handleKeydown(event) {
    if (destroyed) return;
    const key = event && event.key;
    if (key !== 'Enter' && key !== ' ') return;
    const node = event && event.target;
    const peerEl = closestWith(node, 'data-cop-peer');
    if (peerEl) {
      const peerId = attr(peerEl, 'data-cop-peer');
      if (peerId) {
        if (typeof event.preventDefault === 'function') event.preventDefault();
        selectPeer(peerId);
      }
    }
  }

  const controller = {
    movePeer,
    addStroke,
    simulatePacketReorder,
    triggerHostMigration,
    selectPeer,
    setListenerYaw,
    getState: snapshot,
    render,
    destroy() {
      if (destroyed) return false;
      destroyed = true;
      dragPeerId = null;
      for (const dispose of disposers.splice(0)) {
        try { dispose(); } catch { /* ignore */ }
      }
      if ('innerHTML' in target) target.innerHTML = '';
      if (mountedInstances.get(target) === controller) mountedInstances.delete(target);
      return true;
    },
  };

  // Expose non-enumerable debug refs without changing the documented surface.
  try {
    Object.defineProperty(controller, 'containerEl', { value: target, enumerable: false });
    Object.defineProperty(controller, 'destroyed', { get: () => destroyed, enumerable: false });
  } catch { /* ignore */ }

  mountedInstances.set(target, controller);

  listen(target, 'click', handleClick);
  listen(target, 'keydown', handleKeydown);
  listen(target, 'pointerdown', handlePointerDown);
  listen(target, 'pointermove', handlePointerMove);
  listen(target, 'pointerup', handlePointerUp);
  listen(target, 'pointercancel', handlePointerUp);
  listen(target, 'input', handleInput);

  render();
  return controller;
}

/**
 * Mount the Wave 15 Co-Presence Room Lab into `containerEl` (element or CSS
 * selector). Returns a controller with `{ movePeer, addStroke,
 * simulatePacketReorder, triggerHostMigration, getState, destroy }` (plus
 * `selectPeer` / `setListenerYaw` / `render` helpers), or null when no DOM
 * target is available.
 *
 * @param {Element|string} containerEl
 * @param {{listenerYawDeg?: number, peers?: object[], pin?: string,
 *           localStrokes?: object[], remoteStrokes?: object[],
 *           selectedPeerId?: string, window?: Window}} [options]
 */
export function mountCopresenceRoomLab(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try { target = document.querySelector(containerEl); } catch { target = null; }
  }
  if (!target || typeof target !== 'object') return null;
  if (!('innerHTML' in target) && typeof target.appendChild !== 'function') return null;
  return createMockableController(target, options);
}

export default mountCopresenceRoomLab;
