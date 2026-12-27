// Blood Aura — Interactive Watch Party Sync & Sports Quad-Box Simulator.
// Standalone, mountable web module for the GitHub Pages site:
//   `mountWatchPartyDemo(containerEl)` renders 4 synced XREAL Aura viewers with
//   live drift-ms meters, 0.97×–1.03× playback-rate nudge pills, floating
//   reaction bursts and a clickable 4-Box Sports Multiview audio-solo switcher.
// Pure simulation helpers (`createWatchPartySim`, `computeSyncNudge`,
// `SPORTS_FEEDS`, …) are exported for Node tests and headless hosts. No DOM
// access happens at import time.

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const round = (value, places = 2) => {
  const f = 10 ** places;
  const rounded = Math.round(value * f) / f;
  return rounded === 0 ? 0 : rounded;
};
const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

// ─────────────────────────────────────────────────────────────────────────────
// 1. Constants & Sports Multiview feed catalog
// ─────────────────────────────────────────────────────────────────────────────

export const RATE_MIN = 0.97;
export const RATE_MAX = 1.03;
export const RATE_STEP = 0.01;
export const RATE_MAX_OFFSET = round(RATE_MAX - 1, 2); // 0.03 -> 3 steps

/** Playable nudge pills rendered on every viewer card (0.97× through 1.03×). */
export const RATE_PILLS = Object.freeze([0.97, 0.98, 0.99, 1.0, 1.01, 1.02, 1.03]);

/** Drift inside ±15 ms counts as locked; no rate change is applied. */
export const SYNC_DEADBAND_MS = 15;
/** |drift| at or beyond 600 ms requests the maximum ±3% rate offset. */
export const SYNC_FULL_DRIFT_MS = 600;
/** Drift beyond ±1500 ms triggers an immediate keyframe snap-resync. */
export const RESYNC_SNAP_MS = 1500;
/** Floating reaction bursts live for 2.2 s before being pruned. */
export const REACTION_TTL_MS = 2200;
export const MAX_ACTIVE_REACTIONS = 24;
export const REACTION_EMOJIS = Object.freeze(['🔥', '👏', '😱', '🎉', '⚡', '💯', '🙌', '💥']);
/** Non-solo multiview boxes are attenuated to -60 dB (full mute). */
export const MULTIVIEW_MUTE_DB = -60;

export const DEVICE_NAME = 'XREAL Aura';

/** Four Aura viewers sharing one synchronized watch-party clock. */
export const VIEWER_DEFS = Object.freeze([
  Object.freeze({ id: 'maya', name: 'Maya', seat: 'Couch', color: '#ff2e58', initialDriftMs: 84, latencyMs: 18 }),
  Object.freeze({ id: 'dev', name: 'Dev', seat: 'Kitchen', color: '#38bdf8', initialDriftMs: -212, latencyMs: 42 }),
  Object.freeze({ id: 'rin', name: 'Rin', seat: 'Patio', color: '#f5c451', initialDriftMs: 248, latencyMs: 27 }),
  Object.freeze({ id: 'cole', name: 'Cole', seat: 'Train', color: '#2dffb3', initialDriftMs: -6, latencyMs: 61 }),
]);

/** 4-Box Sports Multiview channels. Every box is one live feed in the quad-view. */
export const SPORTS_FEEDS = Object.freeze([
  Object.freeze({
    id: 'football',
    slot: 1,
    channel: 'Aura Sports 1',
    league: 'CHAMPIONS FINAL',
    event: 'Northside FC vs Riviera United',
    matchup: 'Northside FC vs Riviera United',
    score: '2 – 1',
    clock: "78' · 2nd Half",
    icon: '⚽',
    accent: '#ff2e58',
    commentary: 'Main commentary · spatial 5.1',
    crowdDb: -12,
  }),
  Object.freeze({
    id: 'basketball',
    slot: 2,
    channel: 'Aura Sports 2',
    league: 'COURTSIDE GAME 7',
    event: 'Harbor City vs Metro Kings',
    matchup: 'Harbor City vs Metro Kings',
    score: '104 – 101',
    clock: 'Q4 · 01:42',
    icon: '🏀',
    accent: '#ffb347',
    commentary: 'Courtside mic · arena feed',
    crowdDb: -10,
  }),
  Object.freeze({
    id: 'motorsport',
    slot: 3,
    channel: 'Aura Sports 3',
    league: 'MONACO GRAND PRIX',
    event: 'Lap 54/78 · Verstappen +1.8s',
    matchup: 'Verstappen leads Norris',
    score: 'LAP 54',
    clock: '54/78 · +1.8s',
    icon: '🏎️',
    accent: '#38bdf8',
    commentary: 'Pit radio · onboard mix',
    crowdDb: -16,
  }),
  Object.freeze({
    id: 'tennis',
    slot: 4,
    channel: 'Aura Sports 4',
    league: 'CENTRE COURT SEMIS',
    event: 'Alcaraz vs Sinner · Set 2',
    matchup: 'Alcaraz vs Sinner',
    score: '6-4 3-5',
    clock: 'Set 2 · 3-5',
    icon: '🎾',
    accent: '#2dffb3',
    commentary: 'Umpire + net mic · clean feed',
    crowdDb: -18,
  }),
]);

const FEED_BY_ID = new Map(SPORTS_FEEDS.map((feed) => [feed.id, feed]));

// ─────────────────────────────────────────────────────────────────────────────
// 2. Pure helpers
// ─────────────────────────────────────────────────────────────────────────────

/** Clamp a playback rate into 0.97×–1.03× and snap it to the 0.01 grid. */
export function normalizePlaybackRate(rate, fallback = 1) {
  const snap = (value) => round(clamp(clamp(value, RATE_MIN, RATE_MAX) + 1e-9, RATE_MIN, RATE_MAX), 2);
  const n = finiteNumber(rate, NaN);
  if (!Number.isFinite(n)) return snap(finiteNumber(fallback, 1));
  return snap(n);
}

/** Format a rate as an on-screen pill label, e.g. `0.99×`. */
export function formatRate(rate) {
  return `${normalizePlaybackRate(rate, 1).toFixed(2)}×`;
}

/** Format a signed drift value in milliseconds, e.g. `+84 ms`, `-212 ms`, `0 ms`. */
export function formatDriftMs(driftMs) {
  const n = round(finiteNumber(driftMs, 0), 1);
  if (n === 0) return '0 ms';
  return `${n > 0 ? '+' : ''}${n} ms`;
}

/**
 * Compute the edge playback-rate nudge for a viewer's drift relative to host.
 *
 * Convention: `driftMs > 0` means the viewer is AHEAD of the host clock, so
 * their playback slows down (rate < 1.00×); `driftMs < 0` means BEHIND, so
 * playback speeds up (rate > 1.00×). Drift within ±15 ms holds 1.00×.
 * The requested offset scales linearly to ±3% at 600 ms and is quantised
 * upward onto the 0.01× pill grid so any drift outside the deadband always
 * receives a corrective step (never a no-op).
 *
 * @param {number} driftMs
 * @param {{deadbandMs?: number, fullDriftMs?: number}} [options]
 */
export function computeSyncNudge(driftMs, options = {}) {
  const deadbandMs = Math.max(0, finiteNumber(options.deadbandMs, SYNC_DEADBAND_MS));
  const fullDriftMs = Math.max(RATE_STEP, finiteNumber(options.fullDriftMs, SYNC_FULL_DRIFT_MS));
  const drift = round(finiteNumber(driftMs, 0), 2);
  const absDriftMs = Math.abs(drift);
  const base = {
    driftMs: drift,
    absDriftMs,
    deadbandMs,
    fullDriftMs,
  };

  if (absDriftMs <= deadbandMs) {
    return {
      ...base,
      rate: 1,
      playbackRate: 1,
      offset: 0,
      magnitude: 0,
      steps: 0,
      direction: 'synced',
      status: 'synced',
      action: 'hold',
      clamped: false,
      correctionMsPerSec: 0,
      label: '1.00×',
    };
  }

  const ahead = drift > 0;
  const rawOffset = (absDriftMs / fullDriftMs) * RATE_MAX_OFFSET;
  const maxSteps = Math.round(RATE_MAX_OFFSET / RATE_STEP);
  const steps = clamp(Math.ceil((rawOffset - 1e-9) / RATE_STEP), 1, maxSteps);
  const magnitude = round(steps * RATE_STEP, 2);
  const offset = round(ahead ? -magnitude : magnitude, 2);
  const rate = clamp(round(1 + offset, 2), RATE_MIN, RATE_MAX);
  const direction = ahead ? 'ahead' : 'behind';

  return {
    ...base,
    rate,
    playbackRate: rate,
    offset: round(rate - 1, 2),
    magnitude,
    steps,
    direction,
    status: direction,
    action: ahead ? 'slow' : 'speed',
    clamped: magnitude >= RATE_MAX_OFFSET - 1e-9,
    correctionMsPerSec: round(offset * 1000, 1),
    label: `${rate.toFixed(2)}×`,
  };
}

/**
 * Audio gain map for the 4-Box Sports Multiview: exactly one feed is audible
 * at 0 dB (the solo box); the other three are muted at -60 dB.
 * Unknown solo ids fall back to the first feed.
 */
export function multiviewAudioGains(audioSoloId) {
  const soloId = FEED_BY_ID.has(audioSoloId) ? audioSoloId : SPORTS_FEEDS[0].id;
  return SPORTS_FEEDS.map((feed) => {
    const solo = feed.id === soloId;
    return {
      feedId: feed.id,
      channel: feed.channel,
      solo,
      muted: !solo,
      gain: solo ? 1 : 0,
      gainDb: solo ? 0 : MULTIVIEW_MUTE_DB,
    };
  });
}

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

// ─────────────────────────────────────────────────────────────────────────────
// 3. Watch party simulation (pure, deterministic, no DOM)
// ─────────────────────────────────────────────────────────────────────────────

/**
 * Create a deterministic 4-viewer watch-party simulation.
 *
 * @param {{
 *   seed?: number,
 *   jitterMs?: number,
 *   autoSync?: boolean,
 *   reactionTtlMs?: number,
 *   viewers?: Array<{id?: string, name?: string, seat?: string, color?: string, driftMs?: number, initialDriftMs?: number, playbackRate?: number, latencyMs?: number}>,
 *   initialDriftsMs?: Record<string, number>,
 * }} [options]
 */
export function createWatchPartySim(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const jitterMs = clamp(finiteNumber(opts.jitterMs, 4), 0, 30);
  const reactionTtlMs = clamp(finiteNumber(opts.reactionTtlMs, REACTION_TTL_MS), 200, 10000);
  const resyncSnapMs = RESYNC_SNAP_MS;
  let rngState = (finiteNumber(opts.seed, 0x5eed1234) >>> 0) || 1;
  const rng = () => {
    rngState = (Math.imul(rngState, 1664525) + 1013904223) >>> 0;
    return rngState / 4294967296;
  };

  const overridesById = new Map();
  if (Array.isArray(opts.viewers)) {
    for (const raw of opts.viewers) {
      if (raw && typeof raw === 'object' && typeof raw.id === 'string') overridesById.set(raw.id, raw);
    }
  }
  const driftsOverride = opts.initialDriftsMs && typeof opts.initialDriftsMs === 'object' ? opts.initialDriftsMs : {};

  const viewers = VIEWER_DEFS.map((def) => {
    const override = overridesById.get(def.id) || {};
    const driftInput = override.driftMs ?? override.initialDriftMs
      ?? driftsOverride[def.id] ?? def.initialDriftMs;
    const driftMs = round(finiteNumber(driftInput, def.initialDriftMs), 2);
    const nudge = computeSyncNudge(driftMs);
    const hasRate = override.playbackRate !== undefined && override.playbackRate !== null;
    const playbackRate = hasRate ? normalizePlaybackRate(override.playbackRate, nudge.rate) : nudge.rate;
    return {
      id: def.id,
      name: typeof override.name === 'string' && override.name.trim() ? override.name.trim() : def.name,
      seat: typeof override.seat === 'string' && override.seat.trim() ? override.seat.trim() : def.seat,
      color: typeof override.color === 'string' && override.color.trim() ? override.color.trim() : def.color,
      device: DEVICE_NAME,
      latencyMs: Math.max(0, Math.round(finiteNumber(override.latencyMs, def.latencyMs))),
      driftMs,
      playbackRate,
      direction: nudge.direction,
      lastNudge: nudge,
      reactionsSent: 0,
      snaps: 0,
      lastSnapAtMs: null,
    };
  });

  let nextReactionId = 1;

  const sim = {
    timeMs: 0,
    autoSync: Boolean(opts.autoSync),
    jitterMs,
    reactionTtlMs,
    resyncSnapMs,
    viewers,
    reactions: [],
    multiview: {
      audioSoloId: SPORTS_FEEDS[0].id,
      focusedId: SPORTS_FEEDS[0].id,
      feedIds: SPORTS_FEEDS.map((feed) => feed.id),
    },
    stats: {
      ticks: 0,
      nudges: 0,
      snaps: 0,
      reactions: 0,
    },

    getViewer(viewerId) {
      return viewers.find((viewer) => viewer.id === viewerId) || null;
    },

    /** Advance host clock, drift physics, auto-sync nudges and reaction ages. */
    step(dtMs = 250) {
      const dt = clamp(finiteNumber(dtMs, 0), 0, 60000);
      if (dt <= 0) return sim.snapshot();
      sim.timeMs = round(sim.timeMs + dt, 2);
      sim.stats.ticks += 1;
      const jitterScale = Math.min(1, dt / 250);

      for (const viewer of viewers) {
        viewer.driftMs += (viewer.playbackRate - 1) * dt;
        if (jitterMs > 0) viewer.driftMs += (rng() - 0.5) * 2 * jitterMs * jitterScale;

        if (Math.abs(viewer.driftMs) >= resyncSnapMs) {
          viewer.driftMs = (rng() - 0.5) * 2 * Math.min(2, jitterMs);
          viewer.snaps += 1;
          viewer.lastSnapAtMs = sim.timeMs;
          sim.stats.snaps += 1;
        }
        viewer.driftMs = round(viewer.driftMs, 2);
      }

      for (const viewer of viewers) {
        const nudge = computeSyncNudge(viewer.driftMs);
        viewer.direction = nudge.direction;
        if (sim.autoSync) {
          if (viewer.playbackRate !== nudge.rate) sim.stats.nudges += 1;
          viewer.playbackRate = nudge.rate;
          viewer.lastNudge = nudge;
        }
      }

      for (const reaction of sim.reactions) reaction.ageMs = round(reaction.ageMs + dt, 2);
      for (let i = sim.reactions.length - 1; i >= 0; i -= 1) {
        if (sim.reactions[i].ageMs >= sim.reactions[i].ttlMs) sim.reactions.splice(i, 1);
      }
      return sim.snapshot();
    },

    /** Apply one computed sync nudge to a single viewer. Returns the nudge or null. */
    applyNudge(viewerId) {
      const viewer = sim.getViewer(viewerId);
      if (!viewer) return null;
      const nudge = computeSyncNudge(viewer.driftMs);
      if (viewer.playbackRate !== nudge.rate) sim.stats.nudges += 1;
      viewer.playbackRate = nudge.rate;
      viewer.direction = nudge.direction;
      viewer.lastNudge = { ...nudge };
      return nudge;
    },

    /** Apply computed sync nudges to all 4 viewers. */
    nudgeAll() {
      return viewers.map((viewer) => sim.applyNudge(viewer.id));
    },

    /** Manually set a viewer's playback rate (clamped to 0.97×–1.03×). */
    setPlaybackRate(viewerId, rate) {
      const viewer = sim.getViewer(viewerId);
      if (!viewer) return null;
      const next = normalizePlaybackRate(rate, viewer.playbackRate);
      if (viewer.playbackRate !== next) sim.stats.nudges += 1;
      viewer.playbackRate = next;
      return viewer;
    },

    /** Toggle continuous auto-sync; enabling immediately applies nudges. */
    setAutoSync(enabled) {
      sim.autoSync = Boolean(enabled);
      if (sim.autoSync) sim.nudgeAll();
      return sim.autoSync;
    },

    /** Solo one multiview feed's audio (all other boxes mute). Invalid ids are ignored. */
    soloAudio(feedId) {
      const feed = FEED_BY_ID.get(feedId);
      if (!feed) return null;
      sim.multiview.audioSoloId = feed.id;
      sim.multiview.focusedId = feed.id;
      return feed;
    },

    /** Current per-feed audio gain map for the 4-box multiview. */
    audioGains() {
      return multiviewAudioGains(sim.multiview.audioSoloId);
    },

    /** Spawn a floating reaction burst from one viewer. */
    sendReaction(viewerId, emoji) {
      const viewer = sim.getViewer(viewerId);
      if (!viewer) return null;
      const viewerIndex = viewers.indexOf(viewer);
      const idNumber = nextReactionId;
      nextReactionId += 1;
      let glyph = typeof emoji === 'string' ? emoji.trim() : '';
      if (!glyph) glyph = REACTION_EMOJIS[(viewerIndex + idNumber) % REACTION_EMOJIS.length];
      glyph = glyph.slice(0, 16);
      const reaction = {
        id: `react-${idNumber}`,
        viewerId: viewer.id,
        viewerName: viewer.name,
        color: viewer.color,
        emoji: glyph,
        xPercent: 10 + viewerIndex * 20 + ((idNumber * 5) % 15),
        tiltDeg: -12 + ((idNumber * 7) % 25),
        ageMs: 0,
        ttlMs: reactionTtlMs,
        bornAtMs: sim.timeMs,
      };
      sim.reactions.push(reaction);
      if (sim.reactions.length > MAX_ACTIVE_REACTIONS) {
        sim.reactions.splice(0, sim.reactions.length - MAX_ACTIVE_REACTIONS);
      }
      viewer.reactionsSent += 1;
      sim.stats.reactions += 1;
      return reaction;
    },

    /** Compact derived stats for the live header and tests. */
    summary() {
      const absDrifts = viewers.map((viewer) => Math.abs(viewer.driftMs));
      const maxAbsDriftMs = absDrifts.length ? Math.max(...absDrifts) : 0;
      const avgAbsDriftMs = absDrifts.length ? absDrifts.reduce((a, b) => a + b, 0) / absDrifts.length : 0;
      const syncedCount = viewers.filter((viewer) => Math.abs(viewer.driftMs) <= SYNC_DEADBAND_MS).length;
      return {
        timeMs: sim.timeMs,
        autoSync: sim.autoSync,
        viewerCount: viewers.length,
        syncedCount,
        maxAbsDriftMs: round(maxAbsDriftMs, 2),
        avgAbsDriftMs: round(avgAbsDriftMs, 2),
        activeReactions: sim.reactions.length,
        audioSoloId: sim.multiview.audioSoloId,
        stats: { ...sim.stats },
      };
    },

    /** Deep, JSON-safe copy of the entire simulation state. */
    snapshot() {
      return {
        timeMs: sim.timeMs,
        autoSync: sim.autoSync,
        viewers: viewers.map((viewer) => ({
          ...viewer,
          lastNudge: viewer.lastNudge ? { ...viewer.lastNudge } : null,
        })),
        multiview: {
          audioSoloId: sim.multiview.audioSoloId,
          focusedId: sim.multiview.focusedId,
          feedIds: [...sim.multiview.feedIds],
        },
        reactions: sim.reactions.map((reaction) => ({ ...reaction })),
        stats: { ...sim.stats },
      };
    },
  };

  return sim;
}

// ─────────────────────────────────────────────────────────────────────────────
// 4. Markup & styles (self-contained; injected once per document)
// ─────────────────────────────────────────────────────────────────────────────

export const WATCH_PARTY_STYLE_ID = 'watch-party-demo-styles';

function renderRatePills(viewer) {
  return RATE_PILLS.map((rate) => {
    const active = Math.abs(rate - viewer.playbackRate) < 0.005;
    return `<button type="button" class="wp-pill${active ? ' is-active' : ''}" data-wp-action="set-rate" data-wp-viewer="${escapeHtml(viewer.id)}" data-wp-rate="${rate.toFixed(2)}" aria-pressed="${active}" aria-label="Set ${escapeHtml(viewer.name)} playback rate to ${rate.toFixed(2)}×">${rate.toFixed(2)}×</button>`;
  }).join('');
}

function renderReactionButtons(viewer) {
  return REACTION_EMOJIS.slice(0, 4).map((emoji) => (
    `<button type="button" class="wp-react-btn" data-wp-action="react" data-wp-viewer="${escapeHtml(viewer.id)}" data-wp-emoji="${emoji}" aria-label="${escapeHtml(viewer.name)} sends ${emoji}">${emoji}</button>`
  )).join('');
}

function renderViewerCard(viewer) {
  return `
      <article class="wp-viewer" data-wp-viewer="${escapeHtml(viewer.id)}" data-sync-state="${escapeHtml(viewer.direction || 'synced')}" style="--wp-viewer-color:${escapeHtml(viewer.color)}">
        <div class="wp-viewer-top">
          <span class="wp-avatar" aria-hidden="true">${escapeHtml(viewer.name.slice(0, 1).toUpperCase())}</span>
          <div class="wp-viewer-id">
            <strong>${escapeHtml(viewer.name)}</strong>
            <span class="wp-seat">${escapeHtml(viewer.seat)} · ${DEVICE_NAME}</span>
          </div>
          <span class="wp-sync-badge" data-wp-sync-badge>${viewer.direction === 'synced' ? 'IN SYNC' : viewer.direction === 'ahead' ? 'AHEAD' : 'BEHIND'}</span>
        </div>
        <div class="wp-drift">
          <div class="wp-drift-row">
            <span>Drift vs host</span>
            <b data-wp-drift>${escapeHtml(formatDriftMs(viewer.driftMs))}</b>
          </div>
          <div class="wp-drift-track" data-wp-drift-track role="meter" aria-label="${escapeHtml(viewer.name)} drift from host clock" aria-valuemin="-1500" aria-valuemax="1500" aria-valuenow="${Math.round(viewer.driftMs)}">
            <span class="wp-drift-zero" aria-hidden="true"></span>
            <span class="wp-drift-fill" data-wp-drift-fill aria-hidden="true"></span>
          </div>
          <div class="wp-drift-scale" aria-hidden="true"><span>−1500 ms behind</span><span>0</span><span>+1500 ms ahead</span></div>
        </div>
        <div class="wp-rate-row">
          <span class="wp-rate-label">Playback rate</span>
          <b data-wp-rate>${escapeHtml(formatRate(viewer.playbackRate))}</b>
        </div>
        <div class="wp-pills" role="group" aria-label="${escapeHtml(viewer.name)} playback rate nudge pills">
          ${renderRatePills(viewer)}
        </div>
        <div class="wp-reacts" role="group" aria-label="${escapeHtml(viewer.name)} quick reactions">
          <span class="wp-reacts-label">React</span>
          ${renderReactionButtons(viewer)}
        </div>
      </article>`;
}

function renderFeedBox(feed, soloId) {
  const solo = feed.id === soloId;
  return `
        <button type="button" class="wp-feed${solo ? ' is-solo' : ' is-muted'}" data-wp-action="solo-audio" data-wp-feed="${escapeHtml(feed.id)}" aria-pressed="${solo}" style="--wp-feed-accent:${escapeHtml(feed.accent)}" aria-label="${escapeHtml(feed.channel)}: ${escapeHtml(feed.event)}. ${solo ? 'Audio solo active' : 'Muted — activate audio solo'}">
          <span class="wp-feed-top">
            <span class="wp-feed-channel"><i class="wp-live-dot" aria-hidden="true"></i>${escapeHtml(feed.channel)}</span>
            <span class="wp-feed-tag" data-wp-feed-tag>${solo ? 'AUDIO SOLO' : 'MUTED'}</span>
          </span>
          <span class="wp-feed-art">
            <span class="wp-feed-icon" aria-hidden="true">${feed.icon}</span>
            <span class="wp-feed-league">${escapeHtml(feed.league)}</span>
          </span>
          <span class="wp-feed-score">${escapeHtml(feed.score)}</span>
          <span class="wp-feed-matchup">${escapeHtml(feed.matchup)}</span>
          <span class="wp-feed-bottom">
            <span class="wp-feed-clock">${escapeHtml(feed.clock)}</span>
            <span class="wp-feed-audio">
              <span class="wp-feed-wave" aria-hidden="true"><i></i><i></i><i></i><i></i></span>
              <span class="wp-feed-level" data-wp-feed-level>${solo ? '0 dB' : `${MULTIVIEW_MUTE_DB} dB`}</span>
            </span>
          </span>
          <span class="wp-feed-commentary">${escapeHtml(feed.commentary)}</span>
        </button>`;
}

/**
 * Pure HTML renderer for the full watch-party demo shell. Used by the mount
 * class and directly testable in Node. Expects a sim from `createWatchPartySim`
 * (or a snapshot-compatible object).
 */
export function buildWatchPartyMarkup(sim) {
  const soloId = sim?.multiview?.audioSoloId || SPORTS_FEEDS[0].id;
  const soloFeed = FEED_BY_ID.get(soloId) || SPORTS_FEEDS[0];
  const viewers = Array.isArray(sim?.viewers) ? sim.viewers : [];
  const autoSync = Boolean(sim?.autoSync);
  return `
  <section class="wp-demo" data-wp-root aria-label="Interactive Watch Party Sync and Sports Multiview simulator">
    <header class="wp-head">
      <div class="wp-head-copy">
        <span class="wp-kicker">WAVE 4 · SOCIAL XR</span>
        <h3 class="wp-title">Watch Party Sync <em>&amp;</em> Sports Quad-Box</h3>
        <p class="wp-sub">Four XREAL Aura viewers share one match clock. Edge playback nudges (0.97×–1.03×) pull every headset back inside a ±15 ms lock window while reaction bursts stay in sync.</p>
      </div>
      <div class="wp-head-actions">
        <span class="wp-clock" data-wp-clock>0.0s</span>
        <button type="button" class="wp-toggle${autoSync ? ' is-on' : ''}" data-wp-action="toggle-sync" aria-pressed="${autoSync}">
          <span class="wp-toggle-dot" aria-hidden="true"></span>
          <span class="wp-toggle-copy">Auto-Sync <b data-wp-toggle-label>${autoSync ? 'ON' : 'OFF'}</b></span>
        </button>
        <button type="button" class="wp-btn" data-wp-action="nudge-all">Nudge All</button>
      </div>
    </header>
    <div class="wp-summary" data-wp-sync-summary>4/4 locked · max 0 ms drift</div>
    <div class="wp-stage">
      <div class="wp-viewers" data-wp-viewers>
        ${viewers.map(renderViewerCard).join('')}
      </div>
      <div class="wp-reactions" data-wp-reactions aria-live="polite" aria-label="Floating reaction bursts"></div>
    </div>
    <section class="wp-multiview" aria-label="4-Box Sports Multiview audio solo switcher">
      <div class="wp-mv-head">
        <div>
          <span class="wp-kicker">4-BOX SPORTS MULTIVIEW</span>
          <h4 class="wp-mv-title">Audio Solo Switcher</h4>
        </div>
        <p class="wp-mv-status" data-wp-audio-status>Audio solo: ${escapeHtml(soloFeed.channel)} · ${escapeHtml(soloFeed.event)} — other 3 boxes muted</p>
      </div>
      <div class="wp-mv-grid" role="group" aria-label="Sports multiview feeds — tap a box to solo its audio">
        ${SPORTS_FEEDS.map((feed) => renderFeedBox(feed, soloId)).join('')}
      </div>
    </section>
  </section>`;
}

export const WATCH_PARTY_CSS = `
.wp-demo {
  --wp-bg: #07070e;
  --wp-panel: rgba(13, 14, 25, 0.86);
  --wp-line: rgba(255, 255, 255, 0.1);
  --wp-ink: var(--ink, #f8f6fb);
  --wp-muted: var(--muted, #a39fb0);
  --wp-crimson: #ff2e58;
  --wp-cyan: #38bdf8;
  --wp-gold: #f5c451;
  --wp-mint: #2dffb3;
  position: relative;
  isolation: isolate;
  overflow: hidden;
  margin: clamp(24px, 4vw, 48px) 0;
  padding: clamp(16px, 3vw, 34px);
  color: var(--wp-ink);
  font-family: var(--font-ui, "Inter", system-ui, sans-serif);
  border-radius: var(--radius-xl, 34px);
  border: 1px solid var(--wp-line);
  background:
    radial-gradient(110% 80% at 0% 0%, rgba(255, 46, 88, 0.13), transparent 50%),
    radial-gradient(100% 80% at 100% 0%, rgba(56, 189, 248, 0.11), transparent 54%),
    linear-gradient(180deg, rgba(13, 14, 25, 0.94), rgba(5, 5, 10, 0.97));
  box-shadow: 0 30px 90px rgba(0, 0, 0, 0.5), inset 0 1px 0 rgba(255, 255, 255, 0.06);
}
.wp-demo *, .wp-demo *::before, .wp-demo *::after { box-sizing: border-box; }
.wp-demo button { font: inherit; color: inherit; cursor: pointer; }
.wp-demo button:focus-visible { outline: 2px solid var(--wp-gold); outline-offset: 2px; }
.wp-demo ::selection { background: rgba(255, 46, 88, 0.35); color: #fff; }
.wp-kicker {
  display: inline-block;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.18em;
  color: var(--wp-cyan);
}
.wp-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
}
.wp-head-copy { max-width: 660px; }
.wp-title {
  margin: 8px 0 8px;
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: clamp(24px, 3.4vw, 38px);
  line-height: 1.04;
  letter-spacing: -0.02em;
}
.wp-title em { color: var(--wp-crimson); font-style: normal; }
.wp-sub { margin: 0; color: var(--wp-muted); font-size: 14px; line-height: 1.55; max-width: 60ch; }
.wp-head-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.wp-clock {
  padding: 8px 12px;
  border-radius: 999px;
  border: 1px solid var(--wp-line);
  background: rgba(255, 255, 255, 0.03);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 12px;
  color: var(--wp-muted);
}
.wp-toggle, .wp-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-height: 38px;
  padding: 8px 14px;
  border-radius: 999px;
  border: 1px solid var(--wp-line);
  background: rgba(255, 255, 255, 0.04);
  font-size: 13px;
  font-weight: 600;
  transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease;
}
.wp-toggle:hover, .wp-btn:hover { border-color: rgba(255, 255, 255, 0.28); transform: translateY(-1px); }
.wp-toggle.is-on { border-color: rgba(45, 255, 179, 0.45); background: rgba(45, 255, 179, 0.1); }
.wp-toggle-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: var(--wp-muted);
  box-shadow: 0 0 0 4px rgba(255, 255, 255, 0.05);
}
.wp-toggle.is-on .wp-toggle-dot {
  background: var(--wp-mint);
  box-shadow: 0 0 0 4px rgba(45, 255, 179, 0.16), 0 0 14px rgba(45, 255, 179, 0.8);
  animation: wp-pulse 1.8s ease-in-out infinite;
}
.wp-toggle b { font-family: var(--font-mono, ui-monospace, monospace); font-size: 11px; letter-spacing: 0.08em; }
.wp-summary {
  margin: 16px 0 14px;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 11px;
  letter-spacing: 0.06em;
  color: var(--wp-muted);
}
.wp-stage { position: relative; }
.wp-viewers {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}
.wp-viewer {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px;
  border-radius: 20px;
  border: 1px solid var(--wp-line);
  background:
    linear-gradient(180deg, rgba(255, 255, 255, 0.045), rgba(255, 255, 255, 0.012)),
    rgba(8, 8, 17, 0.82);
  transition: border-color 0.2s ease, box-shadow 0.2s ease;
}
.wp-viewer::before {
  content: "";
  position: absolute;
  inset: 0 0 auto 0;
  height: 2px;
  border-radius: 20px 20px 0 0;
  background: var(--wp-viewer-color, var(--wp-cyan));
  opacity: 0.85;
}
.wp-viewer.is-ahead { border-color: rgba(255, 46, 88, 0.34); }
.wp-viewer.is-behind { border-color: rgba(56, 189, 248, 0.34); }
.wp-viewer.is-synced { border-color: rgba(45, 255, 179, 0.34); }
.wp-viewer-top { display: flex; align-items: center; gap: 9px; }
.wp-avatar {
  display: grid;
  place-items: center;
  flex: 0 0 auto;
  width: 32px;
  height: 32px;
  border-radius: 50%;
  background: color-mix(in srgb, var(--wp-viewer-color, #38bdf8) 22%, transparent);
  border: 1px solid var(--wp-viewer-color, #38bdf8);
  color: var(--wp-viewer-color, #38bdf8);
  font-weight: 800;
  font-size: 13px;
}
.wp-viewer-id { min-width: 0; flex: 1; display: flex; flex-direction: column; line-height: 1.2; }
.wp-viewer-id strong { font-size: 14px; }
.wp-seat { font-size: 10px; color: var(--wp-muted); white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.wp-sync-badge {
  flex: 0 0 auto;
  padding: 4px 7px;
  border-radius: 999px;
  border: 1px solid var(--wp-line);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.08em;
  color: var(--wp-muted);
}
.wp-viewer.is-synced .wp-sync-badge { color: var(--wp-mint); border-color: rgba(45, 255, 179, 0.4); background: rgba(45, 255, 179, 0.08); }
.wp-viewer.is-ahead .wp-sync-badge { color: #ff8aa3; border-color: rgba(255, 46, 88, 0.4); background: rgba(255, 46, 88, 0.08); }
.wp-viewer.is-behind .wp-sync-badge { color: var(--wp-cyan); border-color: rgba(56, 189, 248, 0.4); background: rgba(56, 189, 248, 0.08); }
.wp-drift-row { display: flex; align-items: baseline; justify-content: space-between; gap: 8px; font-size: 11px; color: var(--wp-muted); }
.wp-drift-row b { font-family: var(--font-mono, ui-monospace, monospace); font-size: 13px; color: var(--wp-ink); }
.wp-drift-track {
  position: relative;
  height: 8px;
  margin-top: 6px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.07);
  overflow: hidden;
}
.wp-drift-zero {
  position: absolute;
  left: 50%;
  top: 0;
  bottom: 0;
  width: 1px;
  background: rgba(255, 255, 255, 0.35);
}
.wp-drift-fill {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 50%;
  width: 0;
  border-radius: 999px;
  background: linear-gradient(90deg, var(--wp-cyan), var(--wp-gold));
  transition: width 0.16s linear, left 0.16s linear, background 0.2s ease;
}
.wp-viewer.is-ahead .wp-drift-fill { background: linear-gradient(90deg, var(--wp-gold), var(--wp-crimson)); }
.wp-viewer.is-synced .wp-drift-fill { background: var(--wp-mint); }
.wp-drift-scale {
  display: flex;
  justify-content: space-between;
  margin-top: 4px;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 8px;
  color: rgba(163, 159, 176, 0.72);
}
.wp-rate-row { display: flex; align-items: baseline; justify-content: space-between; font-size: 11px; color: var(--wp-muted); }
.wp-rate-row b { font-family: var(--font-mono, ui-monospace, monospace); font-size: 15px; color: var(--wp-viewer-color, var(--wp-cyan)); }
.wp-pills { display: flex; flex-wrap: wrap; gap: 4px; }
.wp-pill {
  flex: 1 1 auto;
  min-width: 0;
  padding: 5px 2px;
  border-radius: 8px;
  border: 1px solid var(--wp-line);
  background: rgba(255, 255, 255, 0.03);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9.5px;
  line-height: 1.1;
  color: var(--wp-muted);
  transition: background 0.16s ease, color 0.16s ease, border-color 0.16s ease, transform 0.16s ease;
}
.wp-pill:hover { border-color: var(--wp-viewer-color, var(--wp-cyan)); color: var(--wp-ink); transform: translateY(-1px); }
.wp-pill.is-active {
  background: var(--wp-viewer-color, var(--wp-cyan));
  border-color: var(--wp-viewer-color, var(--wp-cyan));
  color: #080811;
  font-weight: 800;
  box-shadow: 0 0 14px color-mix(in srgb, var(--wp-viewer-color, #38bdf8) 45%, transparent);
}
.wp-reacts { display: flex; align-items: center; gap: 5px; padding-top: 2px; }
.wp-reacts-label {
  margin-right: auto;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.1em;
  text-transform: uppercase;
  color: var(--wp-muted);
}
.wp-react-btn {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border-radius: 50%;
  border: 1px solid var(--wp-line);
  background: rgba(255, 255, 255, 0.04);
  font-size: 14px;
  transition: transform 0.16s ease, border-color 0.16s ease, background 0.16s ease;
}
.wp-react-btn:hover { transform: translateY(-2px) scale(1.08); border-color: var(--wp-viewer-color, var(--wp-cyan)); background: rgba(255, 255, 255, 0.09); }
.wp-reactions {
  position: absolute;
  inset: 0;
  z-index: 5;
  overflow: hidden;
  pointer-events: none;
}
.wp-burst {
  position: absolute;
  left: var(--wp-burst-x, 50%);
  bottom: 6%;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
  will-change: transform, opacity;
  animation: wp-burst-float 2.2s cubic-bezier(0.16, 0.84, 0.28, 1) forwards;
}
.wp-burst-emoji {
  font-size: 34px;
  line-height: 1;
  filter: drop-shadow(0 6px 14px rgba(0, 0, 0, 0.55));
}
.wp-burst-name {
  padding: 2px 7px;
  border-radius: 999px;
  border: 1px solid var(--wp-burst-color, #38bdf8);
  background: rgba(5, 5, 10, 0.82);
  color: var(--wp-burst-color, #38bdf8);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9px;
  letter-spacing: 0.06em;
  text-transform: uppercase;
  white-space: nowrap;
}
.wp-multiview {
  margin-top: 22px;
  padding-top: 20px;
  border-top: 1px solid var(--wp-line);
}
.wp-mv-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 10px 20px;
  margin-bottom: 14px;
}
.wp-mv-title {
  margin: 6px 0 0;
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: clamp(18px, 2.2vw, 24px);
  letter-spacing: -0.01em;
}
.wp-mv-status {
  margin: 0;
  font-size: 12px;
  color: var(--wp-muted);
}
.wp-mv-status::before {
  content: "";
  display: inline-block;
  width: 7px;
  height: 7px;
  margin-right: 7px;
  border-radius: 50%;
  background: var(--wp-mint);
  box-shadow: 0 0 10px rgba(45, 255, 179, 0.8);
}
.wp-mv-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}
.wp-feed {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px;
  text-align: left;
  border-radius: 18px;
  border: 1px solid var(--wp-line);
  background:
    radial-gradient(120% 90% at 100% 0%, color-mix(in srgb, var(--wp-feed-accent, #38bdf8) 18%, transparent), transparent 58%),
    linear-gradient(180deg, rgba(255, 255, 255, 0.04), rgba(255, 255, 255, 0.012)),
    rgba(8, 8, 17, 0.86);
  overflow: hidden;
  transition: border-color 0.18s ease, opacity 0.18s ease, transform 0.18s ease, box-shadow 0.18s ease;
}
.wp-feed:hover { transform: translateY(-2px); opacity: 1; border-color: var(--wp-feed-accent, var(--wp-cyan)); }
.wp-feed.is-solo {
  border-color: var(--wp-feed-accent, var(--wp-cyan));
  box-shadow: 0 0 0 1px var(--wp-feed-accent, var(--wp-cyan)), 0 18px 44px rgba(0, 0, 0, 0.45), inset 0 0 38px color-mix(in srgb, var(--wp-feed-accent, #38bdf8) 10%, transparent);
}
.wp-feed.is-muted { opacity: 0.64; }
.wp-feed-top { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.wp-feed-channel {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 10px;
  letter-spacing: 0.08em;
  color: var(--wp-muted);
  text-transform: uppercase;
}
.wp-live-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--wp-crimson);
  box-shadow: 0 0 8px rgba(255, 46, 88, 0.8);
  animation: wp-pulse 1.4s ease-in-out infinite;
}
.wp-feed-tag {
  padding: 3px 7px;
  border-radius: 999px;
  border: 1px solid var(--wp-line);
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 8.5px;
  letter-spacing: 0.1em;
  color: var(--wp-muted);
}
.wp-feed.is-solo .wp-feed-tag {
  border-color: var(--wp-feed-accent, var(--wp-cyan));
  background: var(--wp-feed-accent, var(--wp-cyan));
  color: #06060c;
  font-weight: 800;
}
.wp-feed-art { display: flex; align-items: center; gap: 10px; }
.wp-feed-icon {
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  flex: 0 0 auto;
  border-radius: 12px;
  border: 1px solid color-mix(in srgb, var(--wp-feed-accent, #38bdf8) 55%, transparent);
  background: color-mix(in srgb, var(--wp-feed-accent, #38bdf8) 16%, transparent);
  font-size: 22px;
}
.wp-feed-league {
  font-family: var(--font-mono, ui-monospace, monospace);
  font-size: 9.5px;
  letter-spacing: 0.12em;
  color: var(--wp-feed-accent, var(--wp-cyan));
}
.wp-feed-score {
  font-family: var(--font-display, "Syne", system-ui, sans-serif);
  font-size: clamp(20px, 2.4vw, 27px);
  font-weight: 800;
  line-height: 1;
  letter-spacing: -0.01em;
}
.wp-feed-matchup { font-size: 12px; color: var(--wp-muted); }
.wp-feed-bottom { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.wp-feed-clock { font-family: var(--font-mono, ui-monospace, monospace); font-size: 10px; color: var(--wp-muted); }
.wp-feed-audio { display: inline-flex; align-items: center; gap: 6px; color: var(--wp-feed-accent, var(--wp-cyan)); }
.wp-feed-wave { display: inline-flex; align-items: flex-end; gap: 2px; height: 14px; }
.wp-feed-wave i {
  display: block;
  width: 3px;
  height: 100%;
  border-radius: 2px;
  background: currentColor;
  transform-origin: bottom;
  animation: wp-wave 0.9s ease-in-out infinite;
}
.wp-feed-wave i:nth-child(2) { animation-delay: -0.22s; }
.wp-feed-wave i:nth-child(3) { animation-delay: -0.44s; }
.wp-feed-wave i:nth-child(4) { animation-delay: -0.66s; }
.wp-feed.is-muted .wp-feed-wave i { animation-play-state: paused; opacity: 0.3; transform: scaleY(0.3); }
.wp-feed-level { font-family: var(--font-mono, ui-monospace, monospace); font-size: 9.5px; }
.wp-feed-commentary {
  font-size: 10.5px;
  color: rgba(163, 159, 176, 0.82);
  padding-top: 7px;
  border-top: 1px dashed rgba(255, 255, 255, 0.08);
}
@keyframes wp-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.45; }
}
@keyframes wp-wave {
  0%, 100% { transform: scaleY(0.35); }
  50% { transform: scaleY(1); }
}
@keyframes wp-burst-float {
  0% { opacity: 0; transform: translate3d(-50%, 0, 0) scale(0.55) rotate(var(--wp-burst-tilt, 0deg)); }
  12% { opacity: 1; transform: translate3d(-50%, -18px, 0) scale(1.1) rotate(var(--wp-burst-tilt, 0deg)); }
  70% { opacity: 1; }
  100% { opacity: 0; transform: translate3d(-50%, -170px, 0) scale(1.35) rotate(var(--wp-burst-tilt, 0deg)); }
}
@keyframes wp-burst-fade {
  0% { opacity: 0; }
  10% { opacity: 1; }
  80% { opacity: 1; }
  100% { opacity: 0; }
}
@media (max-width: 1080px) {
  .wp-viewers { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 640px) {
  .wp-viewers { grid-template-columns: 1fr; }
  .wp-mv-grid { grid-template-columns: 1fr; }
  .wp-head-actions { width: 100%; }
  .wp-drift-scale span:nth-child(2) { display: none; }
}
@media (prefers-reduced-motion: reduce) {
  .wp-toggle.is-on .wp-toggle-dot,
  .wp-live-dot,
  .wp-feed-wave i { animation: none; }
  .wp-pill, .wp-feed, .wp-toggle, .wp-btn, .wp-react-btn, .wp-drift-fill { transition: none; }
  .wp-burst { animation: wp-burst-fade 2.2s linear forwards; }
}
`;

/** Inject the demo stylesheet once per document. Safe no-op without a DOM. */
export function ensureWatchPartyStyles(doc) {
  if (!doc || !doc.head || typeof doc.createElement !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(WATCH_PARTY_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = WATCH_PARTY_STYLE_ID;
  style.textContent = WATCH_PARTY_CSS;
  doc.head.appendChild(style);
  return style;
}

// ─────────────────────────────────────────────────────────────────────────────
// 5. Mountable interactive controller
// ─────────────────────────────────────────────────────────────────────────────

class WatchPartyDemo {
  constructor(container, options = {}) {
    const opts = options && typeof options === 'object' ? options : {};
    this.container = container;
    this.options = opts;
    this._destroyed = false;
    this._rafId = null;
    this._timer = null;
    this._lastTs = null;
    this._cancelRaf = null;
    this._onClick = (event) => this._handleClick(event);

    this._doc = container.ownerDocument
      || (typeof document !== 'undefined' ? document : null);
    ensureWatchPartyStyles(this._doc);

    this.sim = createWatchPartySim({
      ...opts,
      autoSync: opts.autoSync !== false,
    });

    this.el = {
      toggle: null,
      toggleLabel: null,
      nudgeAll: null,
      clock: null,
      syncSummary: null,
      audioStatus: null,
      reactionLayer: null,
      viewerCards: new Map(),
      feeds: new Map(),
      bursts: new Map(),
    };

    container.innerHTML = buildWatchPartyMarkup(this.sim);
    this._cacheRefs();
    if (typeof container.addEventListener === 'function') {
      container.addEventListener('click', this._onClick);
    }
    this._syncUi();
    if (opts.autoStart !== false) this.start();
  }

  _cacheRefs() {
    const root = this.container;
    const q = (sel) => (typeof root.querySelector === 'function' ? root.querySelector(sel) : null);
    const qa = (scope, sel) => (scope && typeof scope.querySelectorAll === 'function'
      ? Array.from(scope.querySelectorAll(sel))
      : []);

    this.el.toggle = q('[data-wp-action="toggle-sync"]');
    this.el.nudgeAll = q('[data-wp-action="nudge-all"]');
    this.el.clock = q('[data-wp-clock]');
    this.el.syncSummary = q('[data-wp-sync-summary]');
    this.el.audioStatus = q('[data-wp-audio-status]');
    this.el.reactionLayer = q('[data-wp-reactions]');
    if (this.el.toggle) this.el.toggleLabel = this.el.toggle.querySelector('[data-wp-toggle-label]');

    for (const viewer of this.sim.viewers) {
      const card = q(`.wp-viewer[data-wp-viewer="${viewer.id}"]`);
      if (!card) continue;
      const inner = (sel) => (typeof card.querySelector === 'function' ? card.querySelector(sel) : null);
      const pills = qa(card, '[data-wp-action="set-rate"]').map((el) => ({
        el,
        rate: Number(el.getAttribute('data-wp-rate')),
      }));
      this.el.viewerCards.set(viewer.id, {
        card,
        driftValue: inner('[data-wp-drift]'),
        driftTrack: inner('[data-wp-drift-track]'),
        driftFill: inner('[data-wp-drift-fill]'),
        syncBadge: inner('[data-wp-sync-badge]'),
        rateValue: inner('[data-wp-rate]'),
        pills,
      });
    }

    for (const feed of SPORTS_FEEDS) {
      const button = q(`.wp-feed[data-wp-feed="${feed.id}"]`);
      if (!button) continue;
      const inner = (sel) => (typeof button.querySelector === 'function' ? button.querySelector(sel) : null);
      this.el.feeds.set(feed.id, {
        button,
        tag: inner('[data-wp-feed-tag]'),
        level: inner('[data-wp-feed-level]'),
      });
    }
  }

  _handleClick(event) {
    if (this._destroyed) return;
    const target = event && event.target;
    const trigger = target && typeof target.closest === 'function'
      ? target.closest('[data-wp-action]')
      : null;
    if (!trigger || (typeof this.container.contains === 'function' && !this.container.contains(trigger))) return;
    const action = trigger.getAttribute('data-wp-action');
    if (action === 'toggle-sync') {
      this.setAutoSync(!this.sim.autoSync);
    } else if (action === 'nudge-all') {
      this.nudgeAll();
    } else if (action === 'set-rate') {
      this.setManualRate(trigger.getAttribute('data-wp-viewer'), Number(trigger.getAttribute('data-wp-rate')));
    } else if (action === 'react') {
      this.sendReaction(trigger.getAttribute('data-wp-viewer'), trigger.getAttribute('data-wp-emoji'));
    } else if (action === 'solo-audio') {
      this.soloAudio(trigger.getAttribute('data-wp-feed'));
    }
  }

  _createBurstNode(reaction) {
    const doc = this._doc;
    if (!doc || typeof doc.createElement !== 'function') return null;
    const node = doc.createElement('span');
    node.className = 'wp-burst';
    if (typeof node.setAttribute === 'function') {
      node.setAttribute('data-wp-reaction', reaction.id);
      node.setAttribute('aria-label', `${reaction.viewerName} reacted ${reaction.emoji}`);
    }
    if (node.style && typeof node.style.setProperty === 'function') {
      node.style.setProperty('--wp-burst-x', `${reaction.xPercent}%`);
      node.style.setProperty('--wp-burst-color', reaction.color);
      node.style.setProperty('--wp-burst-tilt', `${reaction.tiltDeg}deg`);
    }
    node.innerHTML = `<span class="wp-burst-emoji">${escapeHtml(reaction.emoji)}</span><span class="wp-burst-name">${escapeHtml(reaction.viewerName)}</span>`;
    return node;
  }

  _syncReactionLayer() {
    const layer = this.el.reactionLayer;
    if (!layer) return;
    const activeIds = new Set();
    for (const reaction of this.sim.reactions) {
      activeIds.add(reaction.id);
      if (this.el.bursts.has(reaction.id)) continue;
      const node = this._createBurstNode(reaction);
      if (node && typeof layer.appendChild === 'function') {
        layer.appendChild(node);
        this.el.bursts.set(reaction.id, node);
      }
    }
    for (const [id, node] of Array.from(this.el.bursts.entries())) {
      if (activeIds.has(id)) continue;
      if (node && node.parentNode && typeof node.parentNode.removeChild === 'function') {
        node.parentNode.removeChild(node);
      } else if (node && typeof node.remove === 'function') {
        node.remove();
      }
      this.el.bursts.delete(id);
    }
  }

  _syncUi() {
    if (this._destroyed) return;
    const sim = this.sim;
    const el = this.el;

    if (el.toggle) {
      const on = sim.autoSync;
      el.toggle.setAttribute('aria-pressed', on ? 'true' : 'false');
      if (el.toggle.classList) el.toggle.classList.toggle('is-on', on);
      if (el.toggleLabel) el.toggleLabel.textContent = on ? 'ON' : 'OFF';
    }
    if (el.clock) el.clock.textContent = `${(sim.timeMs / 1000).toFixed(1)}s`;
    if (el.syncSummary) {
      const summary = sim.summary();
      el.syncSummary.textContent = `${summary.syncedCount}/${summary.viewerCount} locked · max ${Math.round(summary.maxAbsDriftMs)} ms drift`;
    }

    for (const viewer of sim.viewers) {
      const refs = el.viewerCards.get(viewer.id);
      if (!refs) continue;
      const nudge = computeSyncNudge(viewer.driftMs);
      const direction = nudge.direction;
      if (refs.card) {
        if (refs.card.classList) {
          refs.card.classList.toggle('is-ahead', direction === 'ahead');
          refs.card.classList.toggle('is-behind', direction === 'behind');
          refs.card.classList.toggle('is-synced', direction === 'synced');
        }
        refs.card.setAttribute('data-sync-state', direction);
      }
      if (refs.driftValue) refs.driftValue.textContent = formatDriftMs(viewer.driftMs);
      if (refs.syncBadge) {
        refs.syncBadge.textContent = direction === 'synced' ? 'IN SYNC' : direction === 'ahead' ? 'AHEAD' : 'BEHIND';
      }
      if (refs.driftTrack) refs.driftTrack.setAttribute('aria-valuenow', String(Math.round(viewer.driftMs)));
      if (refs.driftFill && refs.driftFill.style) {
        const span = clamp(Math.abs(viewer.driftMs) / sim.resyncSnapMs, 0, 1) * 50;
        refs.driftFill.style.width = `${span.toFixed(2)}%`;
        refs.driftFill.style.left = viewer.driftMs >= 0 ? '50%' : `${(50 - span).toFixed(2)}%`;
      }
      if (refs.rateValue) refs.rateValue.textContent = formatRate(viewer.playbackRate);
      for (const pill of refs.pills) {
        const active = Math.abs(pill.rate - viewer.playbackRate) < 0.005;
        if (pill.el.classList) pill.el.classList.toggle('is-active', active);
        pill.el.setAttribute('aria-pressed', active ? 'true' : 'false');
      }
    }

    const soloId = sim.multiview.audioSoloId;
    const soloFeed = FEED_BY_ID.get(soloId) || SPORTS_FEEDS[0];
    for (const feed of SPORTS_FEEDS) {
      const refs = el.feeds.get(feed.id);
      if (!refs) continue;
      const solo = feed.id === soloId;
      if (refs.button) {
        if (refs.button.classList) {
          refs.button.classList.toggle('is-solo', solo);
          refs.button.classList.toggle('is-muted', !solo);
        }
        refs.button.setAttribute('aria-pressed', solo ? 'true' : 'false');
      }
      if (refs.tag) refs.tag.textContent = solo ? 'AUDIO SOLO' : 'MUTED';
      if (refs.level) refs.level.textContent = solo ? '0 dB' : `${MULTIVIEW_MUTE_DB} dB`;
    }
    if (el.audioStatus) {
      el.audioStatus.textContent = `Audio solo: ${soloFeed.channel} · ${soloFeed.event} — other ${SPORTS_FEEDS.length - 1} boxes muted`;
    }

    this._syncReactionLayer();
  }

  // ── Public controller methods ────────────────────────────────────────────

  start() {
    if (this._destroyed) return;
    if (this._rafId != null || this._timer != null) return;
    const view = (this._doc && this._doc.defaultView)
      || (typeof window !== 'undefined' ? window : null);
    if (view && typeof view.requestAnimationFrame === 'function' && typeof view.cancelAnimationFrame === 'function') {
      this._lastTs = null;
      const loop = (ts) => {
        if (this._destroyed) return;
        const dt = this._lastTs == null ? 16 : clamp(ts - this._lastTs, 0, 120);
        this._lastTs = ts;
        this.sim.step(dt);
        this._syncUi();
        this._rafId = view.requestAnimationFrame(loop);
      };
      this._rafId = view.requestAnimationFrame(loop);
      this._cancelRaf = () => {
        if (this._rafId != null) view.cancelAnimationFrame(this._rafId);
        this._rafId = null;
      };
    } else if (typeof setInterval === 'function') {
      this._timer = setInterval(() => {
        if (this._destroyed) return;
        this.sim.step(100);
        this._syncUi();
      }, 100);
    }
  }

  stop() {
    if (this._cancelRaf) {
      this._cancelRaf();
      this._cancelRaf = null;
    }
    this._rafId = null;
    if (this._timer != null) {
      clearInterval(this._timer);
      this._timer = null;
    }
  }

  /** Advance the simulation manually and repaint (useful for tests/headless hosts). */
  step(dtMs = 100) {
    if (this._destroyed) return null;
    const snapshot = this.sim.step(dtMs);
    this._syncUi();
    return snapshot;
  }

  setAutoSync(enabled) {
    if (this._destroyed) return null;
    const next = this.sim.setAutoSync(enabled);
    this._syncUi();
    return next;
  }

  /** Clicking a rate pill clamps the viewer's rate and drops the party to manual mode. */
  setManualRate(viewerId, rate) {
    if (this._destroyed) return null;
    const viewer = this.sim.setPlaybackRate(viewerId, rate);
    if (!viewer) return null;
    this.sim.autoSync = false;
    this._syncUi();
    return viewer.playbackRate;
  }

  nudgeAll() {
    if (this._destroyed) return null;
    const nudges = this.sim.nudgeAll();
    this._syncUi();
    return nudges;
  }

  sendReaction(viewerId, emoji) {
    if (this._destroyed) return null;
    const reaction = this.sim.sendReaction(viewerId, emoji);
    this._syncUi();
    return reaction;
  }

  soloAudio(feedId) {
    if (this._destroyed) return null;
    const feed = this.sim.soloAudio(feedId);
    this._syncUi();
    return feed;
  }

  destroy() {
    if (this._destroyed) return;
    this.stop();
    this._destroyed = true;
    if (typeof this.container.removeEventListener === 'function') {
      this.container.removeEventListener('click', this._onClick);
    }
    this._syncUi = () => {};
    this.el.bursts.clear();
    this.el.viewerCards.clear();
    this.el.feeds.clear();
    this.container.innerHTML = '';
  }
}

/**
 * Mount the Interactive Watch Party Sync & Sports Quad-Box simulator into a
 * container element (or selector string). Returns a controller with `.sim`,
 * `.step()`, `.setAutoSync()`, `.setManualRate()`, `.nudgeAll()`,
 * `.sendReaction()`, `.soloAudio()`, `.start()`, `.stop()` and `.destroy()`.
 * Returns `null` when the container cannot be resolved.
 */
export function mountWatchPartyDemo(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    target = document.querySelector(containerEl);
  }
  if (!target) return null;
  return new WatchPartyDemo(target, options);
}

export default mountWatchPartyDemo;
