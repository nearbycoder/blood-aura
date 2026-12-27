// Blood Aura — 60-Second Interactive Guided Tour.
// Zero-dependency ES module: exports frozen TOUR_STEPS, a pure tour state
// controller (`createTourController`) safe for Node/SSR, and a mountable
// obsidian-glass overlay (`mountOnboardingTour`) for the GitHub Pages site.
// No DOM access happens at import time.

export const TOUR_STORAGE_KEY = 'blood-aura-tour-completed';
export const TOUR_STYLE_ID = 'blood-aura-tour-styles';
export const TOUR_TOTAL_SECONDS = 60;

const deepFreeze = (value) => {
  if (!value || typeof value !== 'object' || Object.isFrozen(value)) return value;
  Object.freeze(value);
  for (const key of Object.keys(value)) deepFreeze(value[key]);
  return value;
};

// ---------------------------------------------------------------------------
// 1. The seven-step, 60-second Blood Aura story
// ---------------------------------------------------------------------------

export const TOUR_STEPS = deepFreeze([
  {
    id: 'aura-optics-fov',
    order: 1,
    kicker: '01 · XREAL Aura Optics',
    title: 'XREAL Aura Optics & 70° FOV',
    target: '#playground',
    durationSec: 8,
    metric: '70° FOV · 1920×1200 ×2',
    summary:
      'Dual Sony Micro-OLED panels fill a 70° diagonal window at 32 PPD with additive light. Meet the live spatial simulator and start in Everyday Horizon with lenses dimmed to 1.',
    description:
      'Dual Sony Micro-OLED panels fill a 70° diagonal window at 32 PPD with additive light. Meet the live spatial simulator and start in Everyday Horizon with lenses dimmed to 1.',
    demoAction: 'Switch to Everyday Horizon and dim lenses to 1',
    demo: { type: 'simulator', preset: 'everyday_horizon', mode: 'Everyday Horizon', dimming: 1 },
  },
  {
    id: 'imax-cinema',
    order: 2,
    kicker: '02 · IMAX Private Cinema',
    title: 'IMAX 200" Private Cinema',
    target: '#sim-shell',
    durationSec: 9,
    metric: '200" screen · dim 5/5',
    summary:
      'One ultra-wide curved screen bent around your eyes, electrochromic lenses at full blackout and Bose spatial audio carrying the room. Say the word and the whole stage becomes a theater.',
    description:
      'One ultra-wide curved screen bent around your eyes, electrochromic lenses at full blackout and Bose spatial audio carrying the room. Say the word and the whole stage becomes a theater.',
    demoAction: 'Switch to IMAX Cinema and dim lenses to 5',
    demo: {
      type: 'voice-command',
      command: 'Switch to IMAX Cinema and dim lenses to 5',
      mode: 'imax_cinema',
      dimming: 5,
      screenInches: 200,
    },
  },
  {
    id: 'hyper-gaming',
    order: 3,
    kicker: '03 · 120Hz Hyper Gaming',
    title: '120Hz Hyper Gaming Cockpit',
    target: '#gaming-hud',
    durationSec: 9,
    metric: '120 Hz · 3 ms X1S',
    summary:
      'A 120Hz low-latency cockpit with USB-C DP-In console feeds, cloud streaming and native Blood XR 3D games. Chat, store and game panels lock into a controller-friendly arc.',
    description:
      'A 120Hz low-latency cockpit with USB-C DP-In console feeds, cloud streaming and native Blood XR 3D games. Chat, store and game panels lock into a controller-friendly arc.',
    demoAction: 'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit',
    demo: {
      type: 'voice-command',
      command: 'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit',
      mode: 'hyper_gaming',
      layout: 'gaming_cockpit',
      apps: ['Discord', 'Steam Link', 'Blood Hunt'],
      refreshHz: 120,
    },
  },
  {
    id: 'neutts-voice',
    order: 4,
    kicker: '04 · On-Device Voice',
    title: 'NeuTTS Mini 1 On-Device Voice',
    target: '#voice-console',
    durationSec: 8,
    metric: '47 ms TTFA · 22 voices',
    summary:
      'Your OpenAI Subscription drives 24 spatial tools through OAuth PKCE with no API keys, then NeuTTS Mini 1 answers locally in about 47 ms across 22 voices and 9 languages.',
    description:
      'Your OpenAI Subscription drives 24 spatial tools through OAuth PKCE with no API keys, then NeuTTS Mini 1 answers locally in about 47 ms across 22 voices and 9 languages.',
    demoAction: 'Highlight 47ms TTFA, 22 voices, 9 languages & OpenAI PKCE',
    demo: {
      type: 'voice-highlight',
      engine: 'NeuTTS Mini 1',
      ttfaMs: 47,
      voices: 22,
      languages: 9,
      auth: 'OpenAI OAuth PKCE',
      apiKeysRequired: false,
    },
  },
  {
    id: 'additive-optics',
    order: 5,
    kicker: '05 · Additive Optics',
    title: 'Additive Optics & Electrochromic Dimming',
    target: '#optics-demo',
    durationSec: 9,
    metric: '#000000 transparent · dim 0–5',
    summary:
      'Additive Micro-OLED light renders pure #000000 as fully transparent, so UI is built from luminous rims and glass. Five electrochromic film levels tune the real world from clear passthrough (0) to cinema blackout (5).',
    description:
      'Additive Micro-OLED light renders pure #000000 as fully transparent, so UI is built from luminous rims and glass. Five electrochromic film levels tune the real world from clear passthrough (0) to cinema blackout (5).',
    demoAction: 'Showcase #000000 transparent black + 0–5 dimming',
    demo: {
      type: 'optics',
      additive: true,
      transparentBlack: '#000000',
      dimmingRange: [0, 5],
    },
  },
  {
    id: 'blood-xr-wasm',
    order: 6,
    kicker: '06 · Blood XR Engine',
    title: '9 Compiled Blood 0.0.22 WASM Worlds',
    target: '#blood-xr',
    durationSec: 9,
    metric: '9 worlds · 649.7 KB gz · zero-alloc',
    summary:
      'Nine Blood 0.0.22 worlds compile from one source to WebAssembly and native android-arm64. The whole 649.7 KB gzipped fleet runs zero-allocation 120Hz frame loops inside the browser.',
    description:
      'Nine Blood 0.0.22 worlds compile from one source to WebAssembly and native android-arm64. The whole 649.7 KB gzipped fleet runs zero-allocation 120Hz frame loops inside the browser.',
    demoAction: 'Preview 649.7 KB gz zero-alloc 120Hz WASM fleet',
    demo: {
      type: 'wasm-preview',
      engine: 'Blood 0.0.22',
      worlds: 9,
      bundleGzipKb: 649.7,
      allocationsPerFrame: 0,
      refreshHz: 120,
    },
  },
  {
    id: 'spatial-labs-mit',
    order: 7,
    kicker: '07 · Labs & Open Source',
    title: '18 Interactive Spatial Labs & Open Source MIT',
    target: '#open-source',
    durationSec: 8,
    metric: '18 labs · MIT licensed',
    summary:
      'Eighteen interactive spatial labs — cinema, gaming, gestures, voice, architecture, travel, smart home and more — and the entire stack is open source under MIT. Jump into the Playable Arcade, try Remote, or read the Docs.',
    description:
      'Eighteen interactive spatial labs — cinema, gaming, gestures, voice, architecture, travel, smart home and more — and the entire stack is open source under MIT. Jump into the Playable Arcade, try Remote, or read the Docs.',
    demoAction: 'CTA to Playable Arcade / Remote / Docs',
    demo: {
      type: 'cta',
      ctas: [
        { id: 'arcade', label: 'Playable Arcade', href: '#blood-xr' },
        { id: 'remote', label: 'Remote', href: '#labs' },
        { id: 'docs', label: 'Docs', href: 'https://github.com/nearbycoder/blood-aura/tree/main/docs' },
      ],
    },
    cta: [
      { id: 'arcade', label: 'Playable Arcade', href: '#blood-xr' },
      { id: 'remote', label: 'Remote', href: '#labs' },
      { id: 'docs', label: 'Docs', href: 'https://github.com/nearbycoder/blood-aura/tree/main/docs' },
    ],
  },
]);

export const TOUR_STEP_BY_ID = deepFreeze(
  Object.fromEntries(TOUR_STEPS.map((step) => [step.id, step])),
);

// ---------------------------------------------------------------------------
// 2. Safe completion persistence (SSR / Node / private browsing)
// ---------------------------------------------------------------------------

export function getSafeStorage(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  if (opts.storage !== undefined && opts.storage !== null) {
    if (typeof opts.storage.getItem === 'function' && typeof opts.storage.setItem === 'function') {
      return opts.storage;
    }
    return null;
  }
  const win = opts.window || opts.win;
  if (win) {
    try {
      const storage = win.localStorage;
      if (storage && typeof storage.getItem === 'function' && typeof storage.setItem === 'function') {
        return storage;
      }
    } catch {
      // Private browsing or sandboxed iframe can throw on localStorage access.
    }
    return null;
  }
  try {
    if (typeof window !== 'undefined' && window.localStorage && typeof window.localStorage.getItem === 'function') {
      return window.localStorage;
    }
  } catch {
    // Private browsing or sandboxed iframe can throw on localStorage access.
  }
  try {
    // In Node, `localStorage` is an experimental accessor that warns on read.
    // Only use a plain value descriptor (e.g. a fake injected by a test).
    const descriptor = typeof globalThis !== 'undefined'
      ? Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
      : null;
    if (descriptor && 'value' in descriptor && descriptor.value
      && typeof descriptor.value.getItem === 'function'
      && typeof descriptor.value.setItem === 'function') {
      return descriptor.value;
    }
  } catch {
    // Ignore inaccessible globals.
  }
  return null;
}

export function readTourCompleted(storage) {
  try {
    if (!storage || typeof storage.getItem !== 'function') return false;
    const value = storage.getItem(TOUR_STORAGE_KEY);
    return value === 'true' || value === '1';
  } catch {
    return false;
  }
}

export function writeTourCompleted(storage, completed = true) {
  try {
    if (!storage) return false;
    if (completed) {
      if (typeof storage.setItem !== 'function') return false;
      storage.setItem(TOUR_STORAGE_KEY, 'true');
    } else if (typeof storage.removeItem === 'function') {
      storage.removeItem(TOUR_STORAGE_KEY);
    } else if (typeof storage.setItem === 'function') {
      storage.setItem(TOUR_STORAGE_KEY, 'false');
    } else {
      return false;
    }
    return true;
  } catch {
    return false;
  }
}

export const isTourCompleted = (storage) => readTourCompleted(storage);
export const markTourCompleted = (storage) => writeTourCompleted(storage, true);
export const clearTourCompletion = (storage) => writeTourCompleted(storage, false);

// ---------------------------------------------------------------------------
// 3. Pure tour state controller
// ---------------------------------------------------------------------------

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

export function createTourController(steps = TOUR_STEPS, options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const list = Array.isArray(steps) && steps.length > 0 ? steps.slice() : TOUR_STEPS;
  const total = list.length;
  const fallbackDuration = TOUR_TOTAL_SECONDS / total;
  const durations = list.map((step) => {
    const value = Number(step && step.durationSec);
    return Number.isFinite(value) && value > 0 ? value : fallbackDuration;
  });
  const elapsedBefore = [];
  let runningTotal = 0;
  for (let i = 0; i < total; i += 1) {
    elapsedBefore.push(runningTotal);
    runningTotal += durations[i];
  }
  const totalDurationSec = runningTotal;

  const now = typeof opts.now === 'function' ? opts.now : () => Date.now();
  const setTimeoutFn = typeof opts.setTimeout === 'function'
    ? opts.setTimeout
    : (fn, ms) => setTimeout(fn, ms);
  const clearTimeoutFn = typeof opts.clearTimeout === 'function'
    ? opts.clearTimeout
    : (handle) => clearTimeout(handle);
  const persist = opts.persist !== false;
  const initialAutoPlay = Boolean(opts.autoPlay);
  const storage = opts.storage !== undefined ? getSafeStorage({ storage: opts.storage }) : getSafeStorage(opts);

  let index = 0;
  let active = false;
  let started = false;
  let completed = false;
  let skipped = false;
  let autoPlay = initialAutoPlay;
  let destroyed = false;
  let timerArmed = false;
  let timerHandle = null;

  const getStep = (i) => list[clamp(i, 0, total - 1)];

  const resolveDelay = (i) => {
    const override = opts.autoPlayMs;
    if (typeof override === 'function') {
      const value = Number(override(list[i], i));
      return Number.isFinite(value) && value >= 0 ? value : null;
    }
    if (override !== undefined) {
      const value = Number(override);
      return Number.isFinite(value) && value >= 0 ? value : null;
    }
    return durations[i] * 1000;
  };

  const clearAutoTimer = () => {
    if (!timerArmed) return;
    timerArmed = false;
    const handle = timerHandle;
    timerHandle = null;
    try {
      clearTimeoutFn(handle);
    } catch {
      // Timers from a torn-down window can throw; nothing left to clean up.
    }
  };

  const scheduleAutoTimer = () => {
    clearAutoTimer();
    if (destroyed || !active || !autoPlay || completed || skipped) return;
    if (index < 0 || index >= total) return;
    const delay = resolveDelay(index);
    if (delay === null || delay < 0) return;
    timerArmed = true;
    timerHandle = setTimeoutFn(() => {
      timerArmed = false;
      timerHandle = null;
      if (destroyed || !active || !autoPlay || completed || skipped) return;
      next();
    }, delay);
  };

  function getState() {
    const step = getStep(index);
    const elapsed = completed ? totalDurationSec : elapsedBefore[index];
    const remaining = Math.max(0, totalDurationSec - elapsed);
    let progress = totalDurationSec > 0 ? Math.round((elapsed / totalDurationSec) * 100) : 0;
    if (completed) progress = 100;
    progress = clamp(progress, 0, 100);
    return {
      index,
      stepIndex: index,
      stepNumber: index + 1,
      total,
      totalSteps: total,
      step,
      active,
      started,
      running: active,
      completed,
      skipped,
      autoPlay,
      first: index === 0,
      last: index === total - 1,
      progress,
      progressPct: progress,
      progressPercent: progress,
      progressRatio: progress / 100,
      elapsedSec: Math.round(elapsed * 10) / 10,
      remainingSec: Math.round(remaining * 10) / 10,
      totalDurationSec,
      stepDurationSec: durations[index],
      now: now(),
      persisted: persist && readTourCompleted(storage),
      destroyed,
    };
  }

  function emitChange() {
    if (typeof opts.onChange === 'function') opts.onChange(getState());
  }

  function emitStepEnter(i) {
    const step = list[i];
    if (typeof opts.onStepEnter === 'function') opts.onStepEnter(step, i);
  }

  function start() {
    if (destroyed) return getState();
    if (active && index === 0) return getState();
    index = 0;
    active = true;
    started = true;
    completed = false;
    skipped = false;
    clearAutoTimer();
    scheduleAutoTimer();
    emitChange();
    emitStepEnter(0);
    return getState();
  }

  function next() {
    if (destroyed) return getState();
    if (!active) return getState();
    if (index >= total - 1) return complete();
    index += 1;
    clearAutoTimer();
    scheduleAutoTimer();
    emitChange();
    emitStepEnter(index);
    return getState();
  }

  function prev() {
    if (destroyed) return getState();
    if (!active || index <= 0) return getState();
    index -= 1;
    clearAutoTimer();
    scheduleAutoTimer();
    emitChange();
    emitStepEnter(index);
    return getState();
  }

  function goTo(target) {
    if (destroyed) return getState();
    const numeric = typeof target === 'number' ? target : Number(target);
    if (!Number.isFinite(numeric)) return getState();
    const nextIndex = clamp(Math.trunc(numeric), 0, total - 1);
    if (!active) {
      index = nextIndex;
      completed = false;
      skipped = false;
      emitChange();
      return getState();
    }
    if (nextIndex === index) return getState();
    index = nextIndex;
    clearAutoTimer();
    scheduleAutoTimer();
    emitChange();
    emitStepEnter(index);
    return getState();
  }

  function skip() {
    if (destroyed) return getState();
    if (!active && !started) return getState();
    const wasActive = active;
    clearAutoTimer();
    active = false;
    if (wasActive && !completed) skipped = true;
    emitChange();
    if (wasActive && typeof opts.onSkip === 'function') opts.onSkip(getState());
    return getState();
  }

  function complete() {
    if (destroyed) return getState();
    clearAutoTimer();
    index = total - 1;
    started = true;
    active = false;
    completed = true;
    skipped = false;
    autoPlay = false;
    if (persist) writeTourCompleted(storage, true);
    emitChange();
    if (typeof opts.onComplete === 'function') opts.onComplete(getState());
    return getState();
  }

  function toggleAutoPlay(force) {
    if (destroyed) return getState();
    autoPlay = typeof force === 'boolean' ? force : !autoPlay;
    if (active) {
      if (autoPlay) scheduleAutoTimer();
      else clearAutoTimer();
    }
    emitChange();
    return getState();
  }

  function reset() {
    if (destroyed) return getState();
    clearAutoTimer();
    index = 0;
    active = false;
    started = false;
    completed = false;
    skipped = false;
    autoPlay = initialAutoPlay;
    if (persist) writeTourCompleted(storage, false);
    emitChange();
    return getState();
  }

  function destroy() {
    if (destroyed) return getState();
    clearAutoTimer();
    destroyed = true;
    active = false;
    return getState();
  }

  return {
    start,
    next,
    prev,
    goTo,
    skip,
    complete,
    reset,
    toggleAutoPlay,
    destroy,
    getState,
    get steps() {
      return list.slice();
    },
  };
}

// ---------------------------------------------------------------------------
// 4. Obsidian-glass overlay, key navigation & live announcements
// ---------------------------------------------------------------------------

const TOUR_CSS = `
#blood-aura-tour {
  position: fixed;
  inset: 0;
  z-index: 2147483000;
  pointer-events: none;
  color: #f6f4f8;
  font-family: Inter, ui-sans-serif, system-ui, -apple-system, "Segoe UI", sans-serif;
  -webkit-font-smoothing: antialiased;
}
#blood-aura-tour[hidden] { display: none !important; }
.ba-tour-spotlight {
  position: fixed;
  box-sizing: border-box;
  border-radius: 18px;
  border: 2px solid rgba(255, 46, 88, 0.95);
  box-shadow:
    0 0 0 9999px rgba(3, 4, 9, 0.72),
    0 0 26px rgba(255, 46, 88, 0.6),
    inset 0 0 18px rgba(255, 46, 88, 0.2);
  transition: left 260ms cubic-bezier(0.22, 1, 0.36, 1), top 260ms cubic-bezier(0.22, 1, 0.36, 1),
    width 260ms cubic-bezier(0.22, 1, 0.36, 1), height 260ms cubic-bezier(0.22, 1, 0.36, 1),
    opacity 180ms ease;
  pointer-events: none;
}
.ba-tour-spotlight[hidden] { display: none !important; }
.ba-tour-card {
  position: fixed;
  left: 50%;
  top: 50%;
  width: min(390px, calc(100vw - 24px));
  max-height: calc(100vh - 24px);
  overflow: auto;
  box-sizing: border-box;
  padding: 18px 18px 14px;
  border-radius: 20px;
  background:
    radial-gradient(120% 90% at 100% 0%, rgba(255, 46, 88, 0.18), transparent 55%),
    linear-gradient(160deg, rgba(20, 16, 27, 0.96), rgba(7, 8, 13, 0.97));
  border: 1px solid rgba(255, 255, 255, 0.13);
  box-shadow:
    0 24px 70px rgba(0, 0, 0, 0.62),
    0 0 0 1px rgba(255, 46, 88, 0.16),
    inset 0 1px 0 rgba(255, 255, 255, 0.08);
  -webkit-backdrop-filter: blur(22px) saturate(140%);
  backdrop-filter: blur(22px) saturate(140%);
  transform: translate(-50%, -50%);
  pointer-events: auto;
  transition: left 260ms cubic-bezier(0.22, 1, 0.36, 1), top 260ms cubic-bezier(0.22, 1, 0.36, 1),
    opacity 180ms ease;
}
.ba-tour-card.ba-tour-card-centered {
  left: 50% !important;
  top: 50% !important;
  transform: translate(-50%, -50%) !important;
}
.ba-tour-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}
.ba-tour-brand,
.ba-tour-kicker,
.ba-tour-counter,
.ba-tour-demo-label {
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.14em;
  text-transform: uppercase;
}
.ba-tour-kicker { color: #ff8aa3; }
.ba-tour-brand { color: #a7acb8; }
.ba-tour-counter {
  padding: 3px 8px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.08);
  border: 1px solid rgba(255, 255, 255, 0.1);
  color: #f6f4f8;
  letter-spacing: 0.08em;
}
.ba-tour-title {
  margin: 0 0 8px;
  font-size: 21px;
  line-height: 1.14;
  letter-spacing: -0.02em;
  color: #ffffff;
}
.ba-tour-summary {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.5;
  color: #c9ccd6;
}
.ba-tour-demo {
  margin: 0 0 12px;
  padding: 9px 11px;
  border-radius: 12px;
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.13), rgba(56, 189, 248, 0.08));
  border: 1px solid rgba(255, 46, 88, 0.28);
}
.ba-tour-demo-label {
  display: block;
  margin-bottom: 3px;
  color: #ff6b88;
  letter-spacing: 0.12em;
}
.ba-tour-demo-text {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.42;
  color: #f3eef2;
}
.ba-tour-ctas {
  display: flex;
  flex-wrap: wrap;
  gap: 7px;
  margin: 0 0 12px;
}
.ba-tour-ctas:empty { display: none; }
.ba-tour-cta-link {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 10px;
  border-radius: 999px;
  border: 1px solid rgba(255, 255, 255, 0.18);
  background: rgba(255, 255, 255, 0.07);
  color: #ffffff;
  font-size: 11.5px;
  font-weight: 650;
  text-decoration: none;
  transition: background 150ms ease, border-color 150ms ease, transform 150ms ease;
}
.ba-tour-cta-link:hover,
.ba-tour-cta-link:focus-visible {
  background: rgba(255, 46, 88, 0.22);
  border-color: rgba(255, 46, 88, 0.55);
  transform: translateY(-1px);
}
.ba-tour-progress {
  height: 4px;
  margin: 0 0 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.1);
  overflow: hidden;
}
.ba-tour-progress-fill {
  display: block;
  height: 100%;
  width: 0%;
  border-radius: inherit;
  background: linear-gradient(90deg, #ff2e58, #ff8aa3 55%, #38bdf8);
  box-shadow: 0 0 12px rgba(255, 46, 88, 0.65);
  transition: width 320ms cubic-bezier(0.22, 1, 0.36, 1);
}
.ba-tour-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
  font-size: 10.5px;
  color: #8f95a3;
}
.ba-tour-metric {
  color: #f5c451;
  font-weight: 650;
  letter-spacing: 0.02em;
}
.ba-tour-dots {
  display: flex;
  align-items: center;
  gap: 7px;
  margin: 0 0 14px;
}
.ba-tour-dot {
  width: 8px;
  height: 8px;
  padding: 0;
  border: 0;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.22);
  cursor: pointer;
  transition: width 200ms ease, background 200ms ease, box-shadow 200ms ease;
}
.ba-tour-dot:hover { background: rgba(255, 255, 255, 0.45); }
.ba-tour-dot.is-active,
.ba-tour-dot[aria-current="step"] {
  width: 22px;
  background: linear-gradient(90deg, #ff2e58, #ff8aa3);
  box-shadow: 0 0 10px rgba(255, 46, 88, 0.65);
}
.ba-tour-controls {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}
.ba-tour-btn {
  appearance: none;
  border: 1px solid rgba(255, 255, 255, 0.15);
  background: rgba(255, 255, 255, 0.07);
  color: #f6f4f8;
  padding: 8px 11px;
  border-radius: 11px;
  font-size: 12px;
  font-weight: 650;
  line-height: 1;
  cursor: pointer;
  transition: background 150ms ease, border-color 150ms ease, transform 150ms ease, opacity 150ms ease;
}
.ba-tour-btn:hover:not(:disabled),
.ba-tour-btn:focus-visible {
  background: rgba(255, 255, 255, 0.14);
  border-color: rgba(255, 255, 255, 0.3);
  transform: translateY(-1px);
}
.ba-tour-btn:focus-visible,
.ba-tour-dot:focus-visible,
.ba-tour-cta-link:focus-visible {
  outline: 2px solid #38bdf8;
  outline-offset: 2px;
}
.ba-tour-btn:disabled,
.ba-tour-btn[aria-disabled="true"] {
  opacity: 0.38;
  cursor: not-allowed;
  transform: none;
}
.ba-tour-btn-next {
  margin-left: auto;
  background: linear-gradient(135deg, #ff2e58, #d81b46);
  border-color: rgba(255, 138, 163, 0.55);
  box-shadow: 0 8px 22px rgba(255, 46, 88, 0.32);
}
.ba-tour-btn-next:hover:not(:disabled) {
  background: linear-gradient(135deg, #ff4268, #e6224f);
  border-color: rgba(255, 180, 195, 0.7);
}
.ba-tour-btn-auto.is-active,
.ba-tour-btn-auto[aria-pressed="true"] {
  background: rgba(56, 189, 248, 0.18);
  border-color: rgba(56, 189, 248, 0.55);
  color: #c8efff;
}
.ba-tour-btn-skip {
  background: transparent;
  border-color: transparent;
  color: #9aa0ad;
}
.ba-tour-btn-skip:hover { color: #ffffff; background: rgba(255, 255, 255, 0.08); }
.ba-tour-live {
  position: fixed;
  width: 1px;
  height: 1px;
  margin: -1px;
  padding: 0;
  border: 0;
  overflow: hidden;
  clip: rect(0 0 0 0);
  clip-path: inset(50%);
  white-space: nowrap;
  pointer-events: none;
}
@media (max-width: 520px) {
  .ba-tour-card { padding: 15px 14px 12px; border-radius: 17px; }
  .ba-tour-title { font-size: 18px; }
  .ba-tour-btn { padding: 8px 9px; font-size: 11.5px; }
}
@media (prefers-reduced-motion: reduce) {
  #blood-aura-tour *,
  #blood-aura-tour *::before,
  #blood-aura-tour *::after {
    transition-duration: 0.01ms !important;
    animation-duration: 0.01ms !important;
  }
}
`;

export function ensureTourStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  let existing = null;
  try {
    existing = typeof doc.getElementById === 'function' ? doc.getElementById(TOUR_STYLE_ID) : null;
  } catch {
    existing = null;
  }
  if (existing) return existing;
  const parent = doc.head || doc.body || doc.documentElement || null;
  if (!parent || typeof parent.appendChild !== 'function') return null;
  const style = doc.createElement('style');
  style.id = TOUR_STYLE_ID;
  if (typeof style.setAttribute === 'function') style.setAttribute('id', TOUR_STYLE_ID);
  style.textContent = TOUR_CSS;
  try {
    parent.appendChild(style);
  } catch {
    return null;
  }
  return style;
}

const setAttr = (el, name, value) => {
  if (!el) return;
  if (typeof el.setAttribute === 'function') {
    try { el.setAttribute(name, String(value)); return; } catch { /* fall through */ }
  }
  try { el[name] = value; } catch { /* ignore */ }
};

const removeAttr = (el, name) => {
  if (!el) return;
  if (typeof el.removeAttribute === 'function') {
    try { el.removeAttribute(name); return; } catch { /* fall through */ }
  }
  try { delete el[name]; } catch { /* ignore */ }
};

const addClass = (el, name) => {
  if (!el) return;
  if (el.classList && typeof el.classList.add === 'function') {
    el.classList.add(name);
    return;
  }
  const current = String(el.className || '').split(/\s+/).filter(Boolean);
  if (!current.includes(name)) current.push(name);
  el.className = current.join(' ');
};

const removeClass = (el, name) => {
  if (!el) return;
  if (el.classList && typeof el.classList.remove === 'function') {
    el.classList.remove(name);
    return;
  }
  el.className = String(el.className || '').split(/\s+/).filter((item) => item && item !== name).join(' ');
};

const setHidden = (el, hidden) => {
  if (!el) return;
  try { el.hidden = Boolean(hidden); } catch { /* ignore */ }
  if (hidden) {
    setAttr(el, 'hidden', '');
  } else {
    removeAttr(el, 'hidden');
  }
};

const setStyle = (el, prop, value) => {
  if (!el) return;
  if (!el.style) {
    try { el.style = {}; } catch { return; }
  }
  try {
    if (typeof el.style.setProperty === 'function') el.style.setProperty(prop, String(value));
    else el.style[prop] = String(value);
  } catch {
    try { el.style[prop] = String(value); } catch { /* ignore */ }
  }
};

const listen = (target, type, handler, options) => {
  if (!target) return () => {};
  if (typeof target.addEventListener === 'function') {
    try { target.addEventListener(type, handler, options); } catch { target.addEventListener(type, handler); }
    return () => {
      if (typeof target.removeEventListener === 'function') {
        try { target.removeEventListener(type, handler, options); } catch { target.removeEventListener(type, handler); }
      }
    };
  }
  const key = `on${type}`;
  target[key] = handler;
  return () => { if (target[key] === handler) target[key] = null; };
};

const clearChildren = (el) => {
  if (!el) return;
  try { el.textContent = ''; } catch { /* ignore */ }
  while (el.firstChild && typeof el.removeChild === 'function') {
    try { el.removeChild(el.firstChild); } catch { break; }
  }
  if (Array.isArray(el.children)) el.children.length = 0;
};

const finiteNumber = (value, fallback) => {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
};

const rectValue = (rect, key, altKey) => {
  if (!rect) return 0;
  if (rect[key] !== undefined) return finiteNumber(rect[key], 0);
  if (altKey && rect[altKey] !== undefined) return finiteNumber(rect[altKey], 0);
  return 0;
};

export function mountOnboardingTour(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const doc = opts.document || opts.doc || (typeof document !== 'undefined' ? document : null);
  const win = opts.window || opts.win || (doc && doc.defaultView) || (typeof window !== 'undefined' ? window : null);

  const userOnStepEnter = typeof opts.onStepEnter === 'function' ? opts.onStepEnter : null;
  const userOnChange = typeof opts.onChange === 'function' ? opts.onChange : null;
  const userOnComplete = typeof opts.onComplete === 'function' ? opts.onComplete : null;
  const userOnSkip = typeof opts.onSkip === 'function' ? opts.onSkip : null;

  let api = null;
  let controller = null;
  let root = null;
  let ring = null;
  let card = null;
  let liveEl = null;
  let titleEl = null;
  let kickerEl = null;
  let counterEl = null;
  let summaryEl = null;
  let demoTextEl = null;
  let metricEl = null;
  let timeEl = null;
  let progressEl = null;
  let progressFillEl = null;
  let ctaEl = null;
  let backBtn = null;
  let autoBtn = null;
  let nextBtn = null;
  let skipBtn = null;
  let dots = [];
  let destroyListeners = [];
  let destroyed = false;
  let renderedIndex = -1;

  const controllerOptions = {
    ...opts,
    onStepEnter(step, index) {
      render();
      const total = controller ? controller.getState().total : TOUR_STEPS.length;
      announce(`Step ${index + 1} of ${total}: ${step.title}. ${step.summary || step.description || ''}`);
      if (userOnStepEnter) userOnStepEnter(step, index);
    },
    onChange(state) {
      if (!destroyed) render();
      if (userOnChange) userOnChange(state);
    },
    onComplete(state) {
      render();
      announce('Tour complete. You are ready to explore Blood Aura.');
      if (userOnComplete) userOnComplete(state);
    },
    onSkip(state) {
      render();
      announce('Guided tour dismissed.');
      if (userOnSkip) userOnSkip(state);
    },
  };

  controller = createTourController(opts.steps || TOUR_STEPS, controllerOptions);

  const announce = (message) => {
    if (!liveEl) return;
    try { liveEl.textContent = message; } catch { /* ignore */ }
  };

  if (!doc || typeof doc.createElement !== 'function') {
    api = {
      start: () => controller.start(),
      next: () => controller.next(),
      prev: () => controller.prev(),
      goTo: (index) => controller.goTo(index),
      stop: () => controller.skip(),
      getState: () => controller.getState(),
      destroy: () => { controller.destroy(); },
    };
    return api;
  }

  ensureTourStyles(doc);

  // --- Build overlay DOM ---------------------------------------------------
  root = doc.createElement('div');
  root.id = 'blood-aura-tour';
  root.className = 'ba-tour';
  setAttr(root, 'role', 'dialog');
  setAttr(root, 'aria-modal', 'false');
  setAttr(root, 'aria-label', 'Blood Aura 60-second guided tour');
  setAttr(root, 'aria-labelledby', 'ba-tour-title');
  setAttr(root, 'data-active', 'false');
  setHidden(root, true);

  ring = doc.createElement('div');
  ring.className = 'ba-tour-spotlight';
  setAttr(ring, 'aria-hidden', 'true');
  setHidden(ring, true);
  root.appendChild(ring);

  card = doc.createElement('div');
  card.className = 'ba-tour-card';
  setAttr(card, 'data-placement', 'center');

  const topRow = doc.createElement('div');
  topRow.className = 'ba-tour-top';
  const brandEl = doc.createElement('span');
  brandEl.className = 'ba-tour-brand';
  brandEl.textContent = 'BLOOD AURA · 60s TOUR';
  counterEl = doc.createElement('span');
  counterEl.className = 'ba-tour-counter';
  counterEl.textContent = `1 / ${TOUR_STEPS.length}`;
  topRow.appendChild(brandEl);
  topRow.appendChild(counterEl);
  card.appendChild(topRow);

  kickerEl = doc.createElement('span');
  kickerEl.className = 'ba-tour-kicker';
  card.appendChild(kickerEl);

  titleEl = doc.createElement('h2');
  titleEl.id = 'ba-tour-title';
  titleEl.className = 'ba-tour-title';
  card.appendChild(titleEl);

  summaryEl = doc.createElement('p');
  summaryEl.className = 'ba-tour-summary';
  card.appendChild(summaryEl);

  const demoBox = doc.createElement('div');
  demoBox.className = 'ba-tour-demo';
  const demoLabel = doc.createElement('span');
  demoLabel.className = 'ba-tour-demo-label';
  demoLabel.textContent = 'Live demo action';
  demoTextEl = doc.createElement('p');
  demoTextEl.className = 'ba-tour-demo-text';
  demoBox.appendChild(demoLabel);
  demoBox.appendChild(demoTextEl);
  card.appendChild(demoBox);

  ctaEl = doc.createElement('div');
  ctaEl.className = 'ba-tour-ctas';
  card.appendChild(ctaEl);

  progressEl = doc.createElement('div');
  progressEl.className = 'ba-tour-progress';
  setAttr(progressEl, 'role', 'progressbar');
  setAttr(progressEl, 'aria-label', 'Tour progress');
  setAttr(progressEl, 'aria-valuemin', '0');
  setAttr(progressEl, 'aria-valuemax', '100');
  setAttr(progressEl, 'aria-valuenow', '0');
  progressFillEl = doc.createElement('span');
  progressFillEl.className = 'ba-tour-progress-fill';
  progressEl.appendChild(progressFillEl);
  card.appendChild(progressEl);

  const metaRow = doc.createElement('div');
  metaRow.className = 'ba-tour-meta';
  metricEl = doc.createElement('span');
  metricEl.className = 'ba-tour-metric';
  timeEl = doc.createElement('span');
  timeEl.className = 'ba-tour-time';
  metaRow.appendChild(metricEl);
  metaRow.appendChild(timeEl);
  card.appendChild(metaRow);

  const dotsWrap = doc.createElement('div');
  dotsWrap.className = 'ba-tour-dots';
  setAttr(dotsWrap, 'role', 'tablist');
  setAttr(dotsWrap, 'aria-label', 'Tour steps');
  const stepList = controller.steps;
  dots = stepList.map((step, i) => {
    const dot = doc.createElement('button');
    dot.type = 'button';
    dot.className = 'ba-tour-dot';
    setAttr(dot, 'aria-label', `Step ${i + 1}: ${step.title}`);
    setAttr(dot, 'title', step.title);
    setAttr(dot, 'data-step-index', String(i));
    listen(dot, 'click', () => controller.goTo(i));
    dotsWrap.appendChild(dot);
    return dot;
  });
  card.appendChild(dotsWrap);

  const controls = doc.createElement('div');
  controls.className = 'ba-tour-controls';

  backBtn = doc.createElement('button');
  backBtn.type = 'button';
  backBtn.className = 'ba-tour-btn ba-tour-btn-back';
  backBtn.textContent = '← Back';
  setAttr(backBtn, 'aria-label', 'Previous tour step');
  listen(backBtn, 'click', () => controller.prev());

  autoBtn = doc.createElement('button');
  autoBtn.type = 'button';
  autoBtn.className = 'ba-tour-btn ba-tour-btn-auto';
  autoBtn.textContent = 'Auto-Play';
  setAttr(autoBtn, 'aria-pressed', 'false');
  setAttr(autoBtn, 'aria-label', 'Toggle auto-play');
  listen(autoBtn, 'click', () => controller.toggleAutoPlay());

  nextBtn = doc.createElement('button');
  nextBtn.type = 'button';
  nextBtn.className = 'ba-tour-btn ba-tour-btn-next';
  nextBtn.textContent = 'Next →';
  setAttr(nextBtn, 'aria-label', 'Next tour step');
  listen(nextBtn, 'click', () => controller.next());

  skipBtn = doc.createElement('button');
  skipBtn.type = 'button';
  skipBtn.className = 'ba-tour-btn ba-tour-btn-skip';
  skipBtn.textContent = 'Skip tour';
  setAttr(skipBtn, 'aria-label', 'Skip guided tour');
  listen(skipBtn, 'click', () => controller.skip());

  controls.appendChild(backBtn);
  controls.appendChild(autoBtn);
  controls.appendChild(nextBtn);
  controls.appendChild(skipBtn);
  card.appendChild(controls);

  root.appendChild(card);

  liveEl = doc.createElement('div');
  liveEl.id = 'blood-aura-tour-live';
  liveEl.className = 'ba-tour-live';
  setAttr(liveEl, 'role', 'status');
  setAttr(liveEl, 'aria-live', 'polite');
  setAttr(liveEl, 'aria-atomic', 'true');

  const parent = opts.container || doc.body || doc.documentElement;
  if (parent && typeof parent.appendChild === 'function') {
    parent.appendChild(root);
    parent.appendChild(liveEl);
  }

  // --- Target highlight & anchored card layout -----------------------------
  const findTarget = (selector) => {
    if (!selector) return null;
    let el = null;
    try {
      if (typeof doc.querySelector === 'function') el = doc.querySelector(selector);
      else if (String(selector).startsWith('#') && typeof doc.getElementById === 'function') {
        el = doc.getElementById(String(selector).slice(1));
      }
    } catch {
      el = null;
    }
    if (!el) return null;
    let rect = null;
    if (typeof el.getBoundingClientRect === 'function') {
      try { rect = el.getBoundingClientRect(); } catch { rect = null; }
    }
    return { el, rect };
  };

  const preferReducedMotion = () => {
    try {
      if (win && typeof win.matchMedia === 'function') {
        return Boolean(win.matchMedia('(prefers-reduced-motion: reduce)').matches);
      }
    } catch { /* ignore */ }
    return false;
  };

  const layoutStep = (step) => {
    if (!step) return { fallback: true, target: null };
    const match = findTarget(step.target);
    let rect = null;
    if (match && match.rect) {
      const width = match.rect.width !== undefined
        ? finiteNumber(match.rect.width, 0)
        : rectValue(match.rect, 'right') - rectValue(match.rect, 'left');
      const height = match.rect.height !== undefined
        ? finiteNumber(match.rect.height, 0)
        : rectValue(match.rect, 'bottom') - rectValue(match.rect, 'top');
      if (width > 0 && height > 0) {
        const left = finiteNumber(match.rect.left, 0);
        const top = finiteNumber(match.rect.top, 0);
        rect = { left, top, width, height, right: left + width, bottom: top + height };
      }
    }

    const vw = finiteNumber(win && win.innerWidth, 1280);
    const vh = finiteNumber(win && win.innerHeight, 800);

    if (!rect) {
      // Graceful fallback: centered floating modal with no spotlight ring.
      setHidden(ring, true);
      addClass(card, 'ba-tour-card-centered');
      setAttr(card, 'data-placement', 'center');
      setAttr(card, 'data-fallback', 'centered');
      removeAttr(card, 'data-target');
      setStyle(card, 'left', '50%');
      setStyle(card, 'top', '50%');
      setStyle(card, 'transform', 'translate(-50%, -50%)');
      return { fallback: true, target: match ? match.el : null };
    }

    const pad = 8;
    setHidden(ring, false);
    setAttr(ring, 'data-target', step.target);
    setStyle(ring, 'left', `${Math.max(4, rect.left - pad)}px`);
    setStyle(ring, 'top', `${Math.max(4, rect.top - pad)}px`);
    setStyle(ring, 'width', `${Math.max(8, rect.width + pad * 2)}px`);
    setStyle(ring, 'height', `${Math.max(8, rect.height + pad * 2)}px`);

    removeClass(card, 'ba-tour-card-centered');
    removeAttr(card, 'data-fallback');
    setAttr(card, 'data-target', step.target);

    const cardW = finiteNumber(card.offsetWidth, 0) || Math.min(390, Math.max(240, vw - 24));
    const cardH = finiteNumber(card.offsetHeight, 0) || 340;
    const margin = 14;

    let left = rect.left + (rect.width - cardW) / 2;
    left = clamp(left, margin, Math.max(margin, vw - cardW - margin));
    let top = rect.bottom + 18;
    let placement = 'below';
    if (top + cardH > vh - margin) {
      const above = rect.top - cardH - 18;
      if (above >= margin) {
        top = above;
        placement = 'above';
      } else {
        top = clamp((vh - cardH) / 2, margin, Math.max(margin, vh - cardH - margin));
        placement = 'center';
      }
    }
    setAttr(card, 'data-placement', placement);
    setStyle(card, 'left', `${Math.round(left)}px`);
    setStyle(card, 'top', `${Math.round(top)}px`);
    setStyle(card, 'transform', 'none');
    return { fallback: false, target: match.el };
  };

  const maybeScrollTarget = (step) => {
    const match = findTarget(step && step.target);
    const el = match && match.el;
    if (!el || !match.rect || typeof el.scrollIntoView !== 'function') return;
    const vw = finiteNumber(win && win.innerWidth, 1280);
    const vh = finiteNumber(win && win.innerHeight, 800);
    const left = finiteNumber(match.rect.left, 0);
    const top = finiteNumber(match.rect.top, 0);
    const width = finiteNumber(match.rect.width, 0);
    const height = finiteNumber(match.rect.height, 0);
    const outOfView = top < 0 || left < 0 || top + height > vh || left + width > vw;
    if (!outOfView) return;
    try {
      el.scrollIntoView({ behavior: preferReducedMotion() ? 'auto' : 'smooth', block: 'center', inline: 'nearest' });
    } catch {
      try { el.scrollIntoView(); } catch { /* ignore */ }
    }
  };

  // --- Render current controller state into the overlay --------------------
  const rebuildCtas = (step) => {
    clearChildren(ctaEl);
    const ctas = Array.isArray(step.cta) ? step.cta : (step.demo && Array.isArray(step.demo.ctas) ? step.demo.ctas : []);
    for (const item of ctas) {
      if (!item || !item.label) continue;
      const link = doc.createElement('a');
      link.className = 'ba-tour-cta-link';
      link.textContent = item.label;
      const href = item.href || '#';
      if (typeof link.setAttribute === 'function') link.setAttribute('href', href);
      link.href = href;
      if (/^https?:\/\//i.test(href)) {
        setAttr(link, 'target', '_blank');
        setAttr(link, 'rel', 'noopener noreferrer');
      }
      ctaEl.appendChild(link);
    }
  };

  function render() {
    if (destroyed || !root) return;
    const state = controller.getState();
    setHidden(root, !state.active);
    setAttr(root, 'data-active', state.active ? 'true' : 'false');
    if (!state.active) {
      setHidden(ring, true);
      return;
    }
    const step = state.step;
    if (!step) return;
    const stepChanged = renderedIndex !== state.index;
    renderedIndex = state.index;

    kickerEl.textContent = step.kicker || `STEP ${state.stepNumber}`;
    counterEl.textContent = `${state.stepNumber} / ${state.total}`;
    titleEl.textContent = step.title || '';
    summaryEl.textContent = step.summary || step.description || '';
    demoTextEl.textContent = step.demoAction || '';
    metricEl.textContent = step.metric || '';
    timeEl.textContent = `~${Math.max(0, Math.round(state.remainingSec))}s left · ${Math.max(1, Math.round(state.stepDurationSec))}s stop`;
    setStyle(progressFillEl, 'width', `${state.progress}%`);
    setAttr(progressEl, 'aria-valuenow', String(state.progress));

    backBtn.disabled = state.index === 0;
    setAttr(backBtn, 'aria-disabled', state.index === 0 ? 'true' : 'false');
    nextBtn.textContent = state.last ? 'Finish ✓' : 'Next →';
    setAttr(nextBtn, 'aria-label', state.last ? 'Finish guided tour' : 'Next tour step');
    autoBtn.textContent = state.autoPlay ? 'Auto-Play: On' : 'Auto-Play';
    setAttr(autoBtn, 'aria-pressed', state.autoPlay ? 'true' : 'false');
    if (state.autoPlay) addClass(autoBtn, 'is-active');
    else removeClass(autoBtn, 'is-active');

    for (let i = 0; i < dots.length; i += 1) {
      const dot = dots[i];
      const isCurrent = i === state.index;
      if (isCurrent) {
        addClass(dot, 'is-active');
        setAttr(dot, 'aria-current', 'step');
        setAttr(dot, 'aria-selected', 'true');
      } else {
        removeClass(dot, 'is-active');
        removeAttr(dot, 'aria-current');
        setAttr(dot, 'aria-selected', 'false');
      }
    }

    rebuildCtas(step);
    if (stepChanged) maybeScrollTarget(step);
    layoutStep(step);
  }

  // --- Keyboard & viewport handlers ----------------------------------------
  const onKeyDown = (event) => {
    if (!event) return;
    const key = event.key;
    if (key !== 'ArrowRight' && key !== 'ArrowLeft' && key !== 'Escape') return;
    const state = controller.getState();
    if (!state.active) return;
    if (event.defaultPrevented) return;
    if (event.metaKey || event.ctrlKey || event.altKey) return;
    const target = event.target;
    const tag = target && target.tagName ? String(target.tagName).toLowerCase() : '';
    if (tag === 'input' || tag === 'textarea' || tag === 'select' || (target && target.isContentEditable)) return;
    if (typeof event.preventDefault === 'function') event.preventDefault();
    if (key === 'ArrowRight') controller.next();
    else if (key === 'ArrowLeft') controller.prev();
    else if (key === 'Escape') controller.skip();
  };

  const onViewportChange = () => {
    if (destroyed) return;
    const state = controller.getState();
    if (state.active) layoutStep(state.step);
  };

  if (opts.keyboard !== false) {
    const keyTarget = typeof doc.addEventListener === 'function'
      ? doc
      : (win && typeof win.addEventListener === 'function' ? win : null);
    if (keyTarget) destroyListeners.push(listen(keyTarget, 'keydown', onKeyDown));
  }
  if (win && typeof win.addEventListener === 'function') {
    destroyListeners.push(listen(win, 'resize', onViewportChange));
    destroyListeners.push(listen(win, 'scroll', onViewportChange, true));
  }

  // --- Public mount API ----------------------------------------------------
  const start = () => {
    const state = controller.start();
    render();
    return state;
  };
  const next = () => {
    const state = controller.next();
    render();
    return state;
  };
  const prev = () => {
    const state = controller.prev();
    render();
    return state;
  };
  const goTo = (index) => {
    const state = controller.goTo(index);
    render();
    return state;
  };
  const stop = () => {
    const state = controller.skip();
    render();
    return state;
  };
  const getState = () => controller.getState();
  const destroy = () => {
    if (destroyed) return controller.getState();
    destroyed = true;
    controller.destroy();
    for (const off of destroyListeners) {
      try { off(); } catch { /* ignore */ }
    }
    destroyListeners = [];
    const parentNode = root && root.parentNode;
    if (parentNode && typeof parentNode.removeChild === 'function') {
      try { parentNode.removeChild(root); } catch { /* ignore */ }
    } else if (parent && typeof parent.removeChild === 'function') {
      try { parent.removeChild(root); } catch { /* ignore */ }
    }
    if (liveEl && liveEl.parentNode && typeof liveEl.parentNode.removeChild === 'function') {
      try { liveEl.parentNode.removeChild(liveEl); } catch { /* ignore */ }
    } else if (parent && typeof parent.removeChild === 'function') {
      try { parent.removeChild(liveEl); } catch { /* ignore */ }
    }
    ring = null;
    card = null;
    liveEl = null;
    root = null;
    return controller.getState();
  };

  render();

  const storageForAutoStart = opts.storage !== undefined ? getSafeStorage({ storage: opts.storage }) : getSafeStorage(opts);
  const alreadyCompleted = readTourCompleted(storageForAutoStart);
  if (opts.autoStart === true && !(alreadyCompleted && opts.respectCompleted !== false)) {
    start();
  }

  api = { start, next, prev, goTo, stop, getState, destroy };
  return api;
}

export default mountOnboardingTour;
