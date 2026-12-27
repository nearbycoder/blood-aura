// Blood Aura — Unified Interactive Labs Hub (Wave 10 · W10-09).
//
// Organizes and dynamically mounts every Wave 4–16 showcase lab without
// shipping their code in the initial page load. The 24 lab modules are NEVER
// statically imported here: each one is resolved through an injectable loader
// (defaulting to a native dynamic `import(spec)`) only when the user selects a
// lab, follows a `#lab=<id>` deep link, or tabs through the keyboard rail.
//
// Public surface:
//   - LAB_CATEGORIES, LAB_CATALOG (deeply frozen)
//   - filterLabs(catalog, { category, query })
//   - resolveLabById(id, catalog)
//   - parseLabHash(hash)
//   - ensureLabsHubStyles(doc)
//   - mountLabsHub(containerEl, options) -> controller API

/* ── Catalog ─────────────────────────────────────────────────────────────── */

export const LAB_CATEGORY_ALL = 'all';

export const LAB_CATEGORIES = Object.freeze([
  'XR Worlds',
  'Audio & Cinema',
  'Gaming',
  'Voice & AI',
  'Productivity',
  'Ecosystem',
  'Hardware',
]);

const LAB_DEFINITIONS = [
  {
    id: 'bloodxr-arcade',
    title: 'Blood XR Arcade',
    category: 'XR Worlds',
    modulePath: './bloodxr-arcade.js',
    mountExport: 'mountBloodXrArcade',
    description: 'Playable WebXR micro-arcade with live WASM probes, world filtering and 120Hz pointer input.',
    tags: ['webxr', 'wasm', 'arcade', 'worlds', 'gl'],
  },
  {
    id: 'live-wasm-runner',
    title: 'Live WASM Runner',
    category: 'XR Worlds',
    modulePath: './live-wasm-runner.js',
    mountExport: 'mountLiveWasmRunner',
    description: 'Edit, compile and execute Blood WASM sandboxes live with fuel metering and instant output.',
    tags: ['webxr', 'wasm', 'sandbox', 'compiler', 'code'],
  },
  {
    id: 'wasm-bench-charts',
    title: 'WASM Bench Charts',
    category: 'XR Worlds',
    modulePath: './wasm-bench-charts.js',
    mountExport: 'mountWasmBenchCharts',
    description: 'Benchmark Blood WASM kernels with frame-time, FPS and memory charts rendered in real time.',
    tags: ['webxr', 'wasm', 'benchmark', 'charts', 'performance'],
  },
  {
    id: 'watch-party',
    title: 'Watch Party Sync',
    category: 'Audio & Cinema',
    modulePath: './watch-party-demo.js',
    mountExport: 'mountWatchPartyDemo',
    description: 'Frame-synced co-watching with reactive emoji bursts, host controls and playback drift repair.',
    tags: ['cinema', 'sync', 'party', 'video', 'social'],
  },
  {
    id: 'audio-visualizer',
    title: 'Spatial Audio Visualizer',
    category: 'Audio & Cinema',
    modulePath: './audio-visualizer.js',
    mountExport: 'mountAudioVisualizer',
    description: 'Inspect spatial audio buses with live FFT spectra, EQ curves and a 3D sound-field stage.',
    tags: ['audio', 'fft', 'eq', 'visualizer', 'spatial'],
  },
  {
    id: 'trackir-cockpit',
    title: 'TrackIR Cockpit',
    category: 'Gaming',
    modulePath: './trackir-cockpit-demo.js',
    mountExport: 'mountTrackIrCockpitDemo',
    description: '6DoF head-tracked flight cockpit with deadzones, smoothing filters and a live instrument HUD.',
    tags: ['gaming', 'headtracking', 'cockpit', '6dof', 'flight'],
  },
  {
    id: 'retro-crt',
    title: 'Retro CRT Shader Lab',
    category: 'Gaming',
    modulePath: './retro-crt-demo.js',
    mountExport: 'mountRetroCrtDemo',
    description: 'Tune CRT scanlines, aperture grille, bloom and curvature while playing retro arcade systems.',
    tags: ['gaming', 'retro', 'crt', 'shader', 'arcade'],
  },
  {
    id: 'interpreter',
    title: 'Real-Time Interpreter',
    category: 'Voice & AI',
    modulePath: './interpreter-demo.js',
    mountExport: 'mountInterpreterDemo',
    description: 'On-device voice-to-voice translation with a latency waterfall, barge-in and language routing.',
    tags: ['voice', 'ai', 'translation', 'neutts', 'speech'],
  },
  {
    id: 'agent-planner',
    title: 'Agentic Task Planner',
    category: 'Voice & AI',
    modulePath: './agent-planner-demo.js',
    mountExport: 'mountAgentPlannerDemo',
    description: 'Plan multi-step voice agent workflows with dry-run previews, risk gates, rollback and undo.',
    tags: ['voice', 'ai', 'agent', 'planner', 'workflow'],
  },
  {
    id: 'plugin-marketplace',
    title: 'Plugin Marketplace',
    category: 'Voice & AI',
    modulePath: './plugin-marketplace.js',
    mountExport: 'mountPluginMarketplace',
    description: 'Browse, review and install sandboxed Blood Aura skills and plugins with permission prompts.',
    tags: ['voice', 'ai', 'plugins', 'marketplace', 'extensions'],
  },
  {
    id: 'multimonitor-desk',
    title: 'Multi-Monitor Desk',
    category: 'Productivity',
    modulePath: './multimonitor-desk-demo.js',
    mountExport: 'mountMultiMonitorDeskDemo',
    description: 'Arrange five floating remote displays with layout presets, focus routing and SSH terminals.',
    tags: ['productivity', 'desk', 'monitors', 'remote', 'ssh'],
  },
  {
    id: 'dev-cockpit',
    title: 'Spatial Dev Cockpit',
    category: 'Productivity',
    modulePath: './dev-cockpit-demo.js',
    mountExport: 'mountDevCockpitDemo',
    description: 'Diffs, terminals, GitHub cards and build telemetry float around you in a 6DoF developer cockpit.',
    tags: ['productivity', 'developer', 'github', 'ssh', 'code'],
  },
  {
    id: 'template-gallery',
    title: 'Spatial Template Gallery',
    category: 'Productivity',
    modulePath: './template-gallery.js',
    mountExport: 'mountTemplateGallery',
    description: 'Preview launch-ready spatial workspace templates and scaffold a layout with one tap.',
    tags: ['productivity', 'templates', 'workspace', 'gallery'],
  },
  {
    id: 'travel-mode',
    title: 'Travel Mode Stabilizer',
    category: 'Ecosystem',
    modulePath: './travel-mode-demo.js',
    mountExport: 'mountTravelModeDemo',
    description: 'Damp in-flight turbulence with 3DoF stabilization and ambient-lux OLED auto-dimming.',
    tags: ['ecosystem', 'travel', 'flight', 'stabilizer', 'dimming'],
  },
  {
    id: 'smarthome-calibration',
    title: 'Smart Home 6DoF',
    category: 'Ecosystem',
    modulePath: './smarthome-calibration-demo.js',
    mountExport: 'mountSmartHomeCalibrationDemo',
    description: 'Calibrate lights, locks and scenes with spatial anchors, gestures and room-aware controls.',
    tags: ['ecosystem', 'smarthome', 'iot', '6dof', 'calibration'],
  },
  {
    id: 'fitness-lifestyle',
    title: 'Fitness & Lifestyle HUD',
    category: 'Ecosystem',
    modulePath: './fitness-lifestyle-demo.js',
    mountExport: 'mountFitnessLifestyleDemo',
    description: 'Spatial workout coaching, recipe guidance and weather-transit glances for everyday wear.',
    tags: ['ecosystem', 'fitness', 'lifestyle', 'hud', 'health'],
  },
  {
    id: 'optics-accessibility',
    title: 'Optics & Accessibility Lab',
    category: 'Hardware',
    modulePath: './optics-accessibility-lab.js',
    mountExport: 'mountOpticsAccessibilityLab',
    description: 'Run optical calibration, lux dimming and accessible HUD contrast checks on Aura hardware.',
    tags: ['hardware', 'optics', 'accessibility', 'calibration', 'contrast'],
  },
  {
    id: 'puck-companion',
    title: 'Puck Companion',
    category: 'Hardware',
    modulePath: './puck-companion-web.js',
    mountExport: 'mountPuckCompanionWeb',
    description: 'Monitor Compute Puck battery, thermals and PD budgets from a companion control surface.',
    tags: ['hardware', 'puck', 'battery', 'power', 'telemetry'],
  },
  {
    id: 'globe-earth',
    title: '3D Globe & Earth Explorer',
    category: 'XR Worlds',
    modulePath: './globe-earth-lab.js',
    mountExport: 'mountGlobeEarthLab',
    description: 'Fly across a GPU-tessellated 3D Earth with terrain, atmosphere, orbital paths and time-of-day lighting.',
    tags: ['webxr', 'globe', 'earth', 'geospatial', 'terrain'],
  },
  {
    id: 'modular-synth',
    title: 'Modular Synth Studio',
    category: 'Audio & Cinema',
    modulePath: './modular-synth-lab.js',
    mountExport: 'mountModularSynthLab',
    description: 'Patch virtual oscillators, filters, envelopes and sequencers into a live modular synthesizer rack.',
    tags: ['audio', 'synth', 'modular', 'music', 'sequencer'],
  },
  {
    id: 'voxel-sculpt',
    title: 'Voxel Sculpt Studio',
    category: 'XR Worlds',
    modulePath: './voxel-sculpt-lab.js',
    mountExport: 'mountVoxelSculptLab',
    description: 'Carve, paint and remesh voxel sculptures in 3D with symmetric brushes and live material previews.',
    tags: ['webxr', 'voxel', 'sculpt', '3d', 'modeling'],
  },
  {
    id: 'mindmap-notes',
    title: 'Spatial Mindmap Notes',
    category: 'Productivity',
    modulePath: './mindmap-notes-lab.js',
    mountExport: 'mountMindMapNotesLab',
    description: 'Grow linked spatial notes into a navigable mindmap with live search, tags and markdown export.',
    tags: ['productivity', 'notes', 'mindmap', 'markdown', 'knowledge'],
  },
  {
    id: 'copresence-room',
    title: 'Co-Presence Sync Room',
    category: 'Voice & AI',
    modulePath: './copresence-room-lab.js',
    mountExport: 'mountCopresenceRoomLab',
    description: 'Share a spatial room with synced avatars, presence cursors and low-latency companion state.',
    tags: ['companion', 'sync', 'presence', 'multiplayer', 'room'],
  },
  {
    id: 'perf-profiler',
    title: 'Frame Profiler Lab',
    category: 'Hardware',
    modulePath: './perf-profiler-lab.js',
    mountExport: 'mountPerfProfilerLab',
    description: 'Profile frame budgets, GPU passes and thermal headroom with flame charts and live counters.',
    tags: ['hardware', 'performance', 'profiler', 'gpu', 'thermals'],
  },
];

export const LAB_CATALOG = Object.freeze(
  LAB_DEFINITIONS.map((entry) =>
    Object.freeze({
      id: entry.id,
      title: entry.title,
      category: entry.category,
      modulePath: entry.modulePath,
      mountExport: entry.mountExport,
      description: entry.description,
      tags: Object.freeze([...entry.tags]),
    }),
  ),
);

/* ── Styles ──────────────────────────────────────────────────────────────── */

export const LABS_HUB_STYLE_ID = 'labs-hub-styles';

export const LABS_HUB_CSS = `
.labs-hub {
  --lh-bg: rgba(8, 10, 18, 0.94);
  --lh-panel: rgba(18, 22, 38, 0.82);
  --lh-panel-strong: rgba(24, 29, 48, 0.95);
  --lh-border: rgba(148, 163, 184, 0.2);
  --lh-text: #f5f7ff;
  --lh-muted: #9aa6c4;
  --lh-accent: #ff2e58;
  --lh-accent-soft: rgba(255, 46, 88, 0.16);
  --lh-cyan: #38bdf8;
  --lh-green: #2dffb3;
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 18px;
  border: 1px solid var(--lh-border);
  border-radius: 22px;
  background:
    radial-gradient(circle at 12% 0%, rgba(255, 46, 88, 0.14), transparent 42%),
    radial-gradient(circle at 88% 8%, rgba(56, 189, 248, 0.12), transparent 40%),
    var(--lh-bg);
  color: var(--lh-text);
  font-family: "Inter", "Segoe UI", system-ui, -apple-system, sans-serif;
  line-height: 1.4;
  outline: none;
}
.labs-hub *,
.labs-hub *::before,
.labs-hub *::after { box-sizing: border-box; }
.labs-hub:focus-visible { box-shadow: 0 0 0 2px var(--lh-cyan); }
.labs-hub__header {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
}
.labs-hub__eyebrow {
  margin: 0 0 4px;
  color: var(--lh-accent);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.16em;
  text-transform: uppercase;
}
.labs-hub__title {
  margin: 0;
  font-size: clamp(20px, 2.6vw, 30px);
  font-weight: 800;
  letter-spacing: -0.02em;
}
.labs-hub__lede {
  margin: 4px 0 0;
  color: var(--lh-muted);
  font-size: 13px;
}
.labs-hub__search {
  position: relative;
  display: flex;
  align-items: center;
  flex: 1 1 240px;
  max-width: 360px;
  padding: 0 14px;
  border: 1px solid var(--lh-border);
  border-radius: 999px;
  background: rgba(5, 7, 14, 0.78);
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}
.labs-hub__search:focus-within {
  border-color: var(--lh-cyan);
  box-shadow: 0 0 0 3px rgba(56, 189, 248, 0.18);
}
.labs-hub__search-input {
  width: 100%;
  padding: 10px 0;
  border: 0;
  background: transparent;
  color: var(--lh-text);
  font: inherit;
  font-size: 13px;
  outline: none;
}
.labs-hub__search-input::placeholder { color: #6f7a99; }
.labs-hub__pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.labs-hub__pill {
  padding: 7px 12px;
  border: 1px solid var(--lh-border);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.03);
  color: var(--lh-muted);
  font: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  transition: background 0.16s ease, color 0.16s ease, border-color 0.16s ease;
}
.labs-hub__pill:hover { color: var(--lh-text); border-color: rgba(148, 163, 184, 0.45); }
.labs-hub__pill.is-active {
  border-color: rgba(255, 46, 88, 0.72);
  background: var(--lh-accent-soft);
  color: #ffdbe2;
}
.labs-hub__pill:focus-visible,
.labs-hub__lab:focus-visible,
.labs-hub__btn:focus-visible {
  outline: 2px solid var(--lh-cyan);
  outline-offset: 2px;
}
.labs-hub__body {
  display: grid;
  grid-template-columns: minmax(232px, 310px) minmax(0, 1fr);
  gap: 14px;
  align-items: start;
}
.labs-hub__rail-scroll {
  max-height: min(72vh, 760px);
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: rgba(255, 46, 88, 0.45) transparent;
  padding-right: 4px;
}
.labs-hub__lab-rail {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.labs-hub__lab {
  display: flex;
  flex-direction: column;
  gap: 5px;
  width: 100%;
  padding: 11px 12px;
  border: 1px solid var(--lh-border);
  border-radius: 14px;
  background: var(--lh-panel);
  color: var(--lh-text);
  font: inherit;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.16s ease, transform 0.16s ease, background 0.16s ease;
}
.labs-hub__lab:hover {
  border-color: rgba(56, 189, 248, 0.55);
  background: var(--lh-panel-strong);
  transform: translateY(-1px);
}
.labs-hub__lab.is-active {
  border-color: rgba(255, 46, 88, 0.78);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.16), rgba(56, 189, 248, 0.08));
  box-shadow: inset 3px 0 0 var(--lh-accent);
}
.labs-hub__lab.is-error { border-color: rgba(248, 113, 113, 0.72); }
.labs-hub__lab-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.labs-hub__lab-title {
  font-size: 13px;
  font-weight: 700;
  letter-spacing: -0.01em;
}
.labs-hub__lab-category {
  color: var(--lh-cyan);
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
}
.labs-hub__lab-desc {
  margin: 0;
  color: var(--lh-muted);
  font-size: 11px;
  line-height: 1.35;
}
.labs-hub__badges { display: inline-flex; flex-wrap: wrap; gap: 4px; }
.labs-hub__badge {
  padding: 2px 7px;
  border-radius: 999px;
  border: 1px solid transparent;
  font-size: 9px;
  font-weight: 800;
  letter-spacing: 0.06em;
  text-transform: uppercase;
  white-space: nowrap;
}
.labs-hub__badge--active {
  border-color: rgba(255, 46, 88, 0.65);
  background: rgba(255, 46, 88, 0.2);
  color: #ffd3dc;
}
.labs-hub__badge--loaded {
  border-color: rgba(45, 255, 179, 0.5);
  background: rgba(45, 255, 179, 0.12);
  color: #8cffd6;
}
.labs-hub__badge--loading {
  border-color: rgba(56, 189, 248, 0.5);
  background: rgba(56, 189, 248, 0.12);
  color: #a9e5ff;
}
.labs-hub__badge--error {
  border-color: rgba(248, 113, 113, 0.6);
  background: rgba(248, 113, 113, 0.16);
  color: #fecaca;
}
.labs-hub__empty {
  padding: 20px 14px;
  border: 1px dashed var(--lh-border);
  border-radius: 14px;
  text-align: center;
  color: var(--lh-muted);
  font-size: 12px;
}
.labs-hub__empty-title { margin: 0 0 4px; color: var(--lh-text); font-weight: 700; }
.labs-hub__empty-hint { margin: 0 0 10px; }
.labs-hub__btn {
  padding: 8px 14px;
  border: 1px solid rgba(255, 46, 88, 0.66);
  border-radius: 999px;
  background: var(--lh-accent-soft);
  color: #ffdbe2;
  font: inherit;
  font-size: 12px;
  font-weight: 700;
  cursor: pointer;
}
.labs-hub__btn:hover { background: rgba(255, 46, 88, 0.28); }
.labs-hub__stage-wrap {
  min-width: 0;
  border: 1px solid var(--lh-border);
  border-radius: 16px;
  background: rgba(5, 7, 14, 0.62);
  overflow: hidden;
}
.labs-hub__stage-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 11px 14px;
  border-bottom: 1px solid var(--lh-border);
  background: rgba(255, 255, 255, 0.025);
}
.labs-hub__stage-meta { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.labs-hub__stage-category {
  color: var(--lh-cyan);
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.12em;
  text-transform: uppercase;
}
.labs-hub__stage-title { margin: 0; font-size: 15px; font-weight: 800; }
.labs-hub__stage-desc { margin: 0; color: var(--lh-muted); font-size: 11px; }
.labs-hub__stage-hint { margin: 0; color: var(--lh-muted); font-size: 12px; }
.labs-hub__stage-file {
  color: var(--lh-muted);
  font-family: "JetBrains Mono", "SFMono-Regular", ui-monospace, monospace;
  font-size: 10px;
}
.labs-hub__stage {
  position: relative;
  min-height: 300px;
  padding: 14px;
  overflow: auto;
}
.labs-hub__idle,
.labs-hub__loading,
.labs-hub__error {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 260px;
  padding: 24px;
  text-align: center;
}
.labs-hub__idle-title,
.labs-hub__loading-title,
.labs-hub__error-title { margin: 0; font-size: 15px; font-weight: 800; }
.labs-hub__idle-text,
.labs-hub__loading-text,
.labs-hub__error-text { margin: 0; max-width: 480px; color: var(--lh-muted); font-size: 12px; }
.labs-hub__error {
  border: 1px solid rgba(248, 113, 113, 0.42);
  border-radius: 14px;
  background: rgba(127, 29, 29, 0.16);
}
.labs-hub__error-text {
  font-family: "JetBrains Mono", "SFMono-Regular", ui-monospace, monospace;
  color: #fecaca;
  word-break: break-word;
}
.labs-hub__spinner {
  width: 26px;
  height: 26px;
  border: 3px solid rgba(148, 163, 184, 0.24);
  border-top-color: var(--lh-accent);
  border-radius: 50%;
  animation: labs-hub-spin 0.8s linear infinite;
}
@keyframes labs-hub-spin { to { transform: rotate(360deg); } }
@media (max-width: 760px) {
  .labs-hub { padding: 12px; border-radius: 16px; }
  .labs-hub__body { grid-template-columns: 1fr; }
  .labs-hub__rail-scroll { max-height: 42vh; }
  .labs-hub__stage { padding: 10px; }
}
@media (prefers-reduced-motion: reduce) {
  .labs-hub__spinner { animation: none; }
  .labs-hub__lab,
  .labs-hub__pill,
  .labs-hub__btn { transition: none; }
}
`;

/* ── Pure helpers ────────────────────────────────────────────────────────── */

function queryTokens(query) {
  return String(query ?? '')
    .trim()
    .toLowerCase()
    .split(/\s+/)
    .filter(Boolean);
}

function entryHaystack(entry) {
  const tags = Array.isArray(entry.tags) ? entry.tags.join(' ') : entry.tags;
  return [
    entry.id,
    entry.title,
    entry.name,
    entry.category,
    entry.description,
    entry.modulePath,
    entry.mountExport,
    tags,
  ]
    .filter((value) => value !== null && value !== undefined)
    .join(' ')
    .toLowerCase();
}

/**
 * Filter a lab catalog by category and free-text query. Pure and non-mutating.
 * Every whitespace-separated query token must appear in the lab's searchable
 * metadata. An unknown category returns an empty list.
 */
export function filterLabs(catalog, filters = {}) {
  const opts = filters && typeof filters === 'object' ? filters : {};
  const { category = LAB_CATEGORY_ALL, query = '' } = opts;
  const list = Array.isArray(catalog) ? catalog : [];
  const rawCategory = category === null || category === undefined ? '' : String(category).trim();
  const lowerCategory = rawCategory.toLowerCase();
  const categoryFilter =
    !rawCategory ||
    lowerCategory === LAB_CATEGORY_ALL ||
    lowerCategory === 'all labs' ||
    /^all\s+\d+$/.test(lowerCategory)
      ? LAB_CATEGORY_ALL
      : LAB_CATEGORIES.find((name) => name.toLowerCase() === lowerCategory) || rawCategory;
  const tokens = queryTokens(query);

  return list.filter((entry) => {
    if (!entry || typeof entry !== 'object') return false;
    if (categoryFilter !== LAB_CATEGORY_ALL) {
      const entryCategory = String(entry.category || '').trim().toLowerCase();
      if (entryCategory !== categoryFilter.toLowerCase()) return false;
    }
    if (tokens.length === 0) return true;
    const haystack = entryHaystack(entry);
    return tokens.every((token) => haystack.includes(token));
  });
}

/**
 * Resolve a catalog entry by id. Accepts the catalog as an optional second
 * argument for tests or custom catalogs. Returns null when not found.
 */
export function resolveLabById(id, catalog = LAB_CATALOG) {
  if (typeof id !== 'string') return null;
  const needle = id.trim();
  if (!needle) return null;
  const list = Array.isArray(catalog) ? catalog : [];
  for (const entry of list) {
    if (entry && entry.id === needle) return entry;
  }
  const lower = needle.toLowerCase();
  for (const entry of list) {
    if (entry && typeof entry.id === 'string' && entry.id.toLowerCase() === lower) return entry;
  }
  return null;
}

/** Extract the `lab` value from a `#lab=<id>` (or `#foo=1&lab=<id>`) hash. */
export function parseLabHash(hash) {
  if (typeof hash !== 'string') return null;
  let raw = hash.trim();
  if (raw.startsWith('#')) raw = raw.slice(1);
  if (!raw) return null;

  let value = null;
  try {
    if (typeof URLSearchParams === 'function') {
      const params = new URLSearchParams(raw);
      if (params.has('lab')) value = params.get('lab');
    }
  } catch {
    value = null;
  }
  if (!value) {
    const match = /(?:^|&)lab=([^&]+)/.exec(raw);
    if (match) {
      try {
        value = decodeURIComponent(match[1]);
      } catch {
        value = match[1];
      }
    }
  }
  if (!value) return null;
  const trimmed = String(value).trim();
  return trimmed || null;
}

/* ── DOM / style utilities ──────────────────────────────────────────────── */

function clearElement(el) {
  if (!el) return;
  try {
    if (typeof el.replaceChildren === 'function') {
      el.replaceChildren();
      return;
    }
  } catch {
    /* fall through to manual removal */
  }
  if (typeof el.removeChild === 'function') {
    try {
      while (el.firstChild) el.removeChild(el.firstChild);
    } catch {
      /* ignore */
    }
  }
  try {
    el.innerHTML = '';
  } catch {
    /* ignore */
  }
}

function makeElement(doc, tag, className, text) {
  const el = doc.createElement(tag);
  if (className) el.className = className;
  if (text !== undefined && text !== null) el.textContent = String(text);
  return el;
}

function setAttr(el, name, value) {
  if (!el || typeof el.setAttribute !== 'function') return;
  try {
    el.setAttribute(name, String(value));
  } catch {
    /* ignore */
  }
}

function removeAttr(el, name) {
  if (!el || typeof el.removeAttribute !== 'function') return;
  try {
    el.removeAttribute(name);
  } catch {
    /* ignore */
  }
}

function isTypingTarget(target) {
  if (!target) return false;
  if (target.isContentEditable) return true;
  const tag = target.tagName ? String(target.tagName).toLowerCase() : '';
  if (tag === 'input' || tag === 'textarea' || tag === 'select') return true;
  const editable = typeof target.getAttribute === 'function' ? target.getAttribute('contenteditable') : null;
  return editable !== null && editable !== undefined && editable !== 'false';
}

/** Inject the hub stylesheet once per document. Safe with minimal DOM shims. */
export function ensureLabsHubStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const findExisting = () => {
    try {
      if (typeof doc.getElementById === 'function') {
        const existing = doc.getElementById(LABS_HUB_STYLE_ID);
        if (existing) return existing;
      }
    } catch {
      /* ignore */
    }
    try {
      const head = doc.head;
      if (head && head.children && typeof head.children.length === 'number') {
        for (let i = 0; i < head.children.length; i += 1) {
          const child = head.children[i];
          if (child && child.id === LABS_HUB_STYLE_ID) return child;
        }
      }
    } catch {
      /* ignore */
    }
    return null;
  };

  const existing = findExisting();
  if (existing) return existing;
  const style = doc.createElement('style');
  style.id = LABS_HUB_STYLE_ID;
  style.textContent = LABS_HUB_CSS;
  const head = doc.head || doc.documentElement;
  if (head && typeof head.appendChild === 'function') {
    try {
      head.appendChild(style);
    } catch {
      /* ignore */
    }
  }
  return style;
}

function normalizeUiCategory(value) {
  if (value === null || value === undefined) return LAB_CATEGORY_ALL;
  const raw = String(value).trim();
  if (!raw) return LAB_CATEGORY_ALL;
  const lower = raw.toLowerCase();
  if (lower === LAB_CATEGORY_ALL || lower === 'all labs' || /^all\s+\d+$/.test(lower)) return LAB_CATEGORY_ALL;
  const found = LAB_CATEGORIES.find((name) => name.toLowerCase() === lower);
  return found || LAB_CATEGORY_ALL;
}

/* ── Interactive hub ────────────────────────────────────────────────────── */

/**
 * Mount the lazy-loading Interactive Labs Hub into `containerEl`.
 *
 * Options:
 *   - loader:     (modulePath) => Promise<moduleNamespace> (default dynamic import)
 *   - window:     window-like object for hash deep-linking (defaults to ownerDocument.defaultView)
 *   - labOptions: object forwarded to each lab mount function
 *   - autoSelect: boolean (default true) — select deep-linked / first lab on mount
 *   - initialLabId / labId: preferred initial lab when no valid hash exists
 *   - category / query: initial rail filters
 *   - hash:       override initial hash string
 *
 * Returns `{ selectLab, setCategory, setQuery, getActiveLab, getState, destroy }`.
 */
export function mountLabsHub(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    target = document.querySelector(containerEl);
  }
  if (!target || typeof target !== 'object' || typeof target.appendChild !== 'function') return null;

  const opts = options && typeof options === 'object' ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const win = opts.window || doc.defaultView || (typeof window !== 'undefined' ? window : null);
  const catalog = Array.isArray(opts.catalog) && opts.catalog.length > 0 ? opts.catalog : LAB_CATALOG;
  const labOptionsBase = opts.labOptions && typeof opts.labOptions === 'object' ? opts.labOptions : {};

  ensureLabsHubStyles(doc);

  /* ── Shell DOM ──────────────────────────────────────────────────────── */

  const root = makeElement(doc, 'section', 'labs-hub');
  setAttr(root, 'data-labs-hub', '');
  setAttr(root, 'aria-label', 'Blood Aura Interactive Labs Hub');
  setAttr(root, 'tabindex', '0');

  const header = makeElement(doc, 'header', 'labs-hub__header');
  const heading = makeElement(doc, 'div', 'labs-hub__heading');
  const eyebrow = makeElement(doc, 'p', 'labs-hub__eyebrow', 'Blood Aura · Wave 4–16 Showcase');
  const title = makeElement(doc, 'h2', 'labs-hub__title', 'Interactive Labs Hub');
  const lede = makeElement(
    doc,
    'p',
    'labs-hub__lede labs-hub__subtitle',
    `${catalog.length} live spatial labs — lazy-loaded on demand with a single active stage.`,
  );
  heading.appendChild(eyebrow);
  heading.appendChild(title);
  heading.appendChild(lede);

  const searchWrap = makeElement(doc, 'div', 'labs-hub__search');
  const searchInput = makeElement(doc, 'input', 'labs-hub__search-input');
  setAttr(searchInput, 'type', 'search');
  setAttr(searchInput, 'data-hub-search', '');
  setAttr(searchInput, 'placeholder', 'Search labs by name, tag or category…');
  setAttr(searchInput, 'aria-label', 'Search interactive labs');
  setAttr(searchInput, 'autocomplete', 'off');
  setAttr(searchInput, 'spellcheck', 'false');
  const initialQuery = opts.query === null || opts.query === undefined ? '' : String(opts.query);
  searchInput.value = initialQuery;
  searchWrap.appendChild(searchInput);
  header.appendChild(heading);
  header.appendChild(searchWrap);

  const pills = makeElement(doc, 'nav', 'labs-hub__pills labs-hub__categories labs-hub__rail');
  setAttr(pills, 'data-hub-pills', '');
  setAttr(pills, 'aria-label', 'Lab categories');

  const body = makeElement(doc, 'div', 'labs-hub__body');
  const railScroll = makeElement(doc, 'div', 'labs-hub__rail-scroll');
  const rail = makeElement(doc, 'aside', 'labs-hub__lab-rail');
  setAttr(rail, 'data-hub-rail', '');
  setAttr(rail, 'aria-label', 'Lab switcher');
  railScroll.appendChild(rail);

  const stageWrap = makeElement(doc, 'div', 'labs-hub__stage-wrap');
  const stageBar = makeElement(doc, 'div', 'labs-hub__stage-bar');
  setAttr(stageBar, 'data-hub-stage-bar', '');
  const stage = makeElement(doc, 'div', 'labs-hub__stage');
  setAttr(stage, 'data-hub-stage', '');
  setAttr(stage, 'role', 'tabpanel');
  const stageId = `labs-hub-stage-${Math.random().toString(36).slice(2, 8)}`;
  try {
    stage.id = stageId;
  } catch {
    /* ignore */
  }
  stageWrap.appendChild(stageBar);
  stageWrap.appendChild(stage);

  body.appendChild(railScroll);
  body.appendChild(stageWrap);
  root.appendChild(header);
  root.appendChild(pills);
  root.appendChild(body);
  target.appendChild(root);

  /* ── State & listener bookkeeping ──────────────────────────────────── */

  const state = {
    category: normalizeUiCategory(opts.category),
    query: initialQuery,
    activeLabId: null,
    status: 'idle', // idle | loading | ready | error
    error: null,
  };

  const loadedIds = new Set();
  const moduleCache = new Map();
  const pillButtons = new Map();
  const railButtons = new Map();
  const disposers = [];
  const railDisposers = [];
  const stageDisposers = [];
  let activeController = null;
  let activePromise = null;
  let mountToken = 0;
  let destroyed = false;

  function attach(el, type, handler, store = disposers) {
    if (!el || typeof el.addEventListener !== 'function') return () => {};
    el.addEventListener(type, handler);
    const off = () => {
      if (typeof el.removeEventListener === 'function') {
        try {
          el.removeEventListener(type, handler);
        } catch {
          /* ignore */
        }
      }
    };
    store.push(off);
    return off;
  }

  function runDisposers(list) {
    while (list.length > 0) {
      const off = list.pop();
      try {
        off();
      } catch {
        /* ignore */
      }
    }
  }

  /* ── Rendering ─────────────────────────────────────────────────────── */

  function getVisibleLabs() {
    return filterLabs(catalog, state);
  }

  function getActiveEntry() {
    return resolveLabById(state.activeLabId, catalog);
  }

  function buildPills() {
    const defs = [
      { value: LAB_CATEGORY_ALL, label: `All ${catalog.length}` },
      ...LAB_CATEGORIES.map((name) => ({ value: name, label: name })),
    ];
    for (const def of defs) {
      const btn = makeElement(doc, 'button', 'labs-hub__pill', def.label);
      setAttr(btn, 'type', 'button');
      setAttr(btn, 'data-hub-category', def.value);
      attach(btn, 'click', () => setCategory(def.value));
      pillButtons.set(def.value, btn);
      pills.appendChild(btn);
    }
    updatePills();
  }

  function updatePills() {
    for (const [value, btn] of pillButtons) {
      const active = state.category === value;
      btn.className = active ? 'labs-hub__pill is-active' : 'labs-hub__pill';
      setAttr(btn, 'aria-pressed', active ? 'true' : 'false');
      if (active) setAttr(btn, 'aria-current', 'true');
      else removeAttr(btn, 'aria-current');
    }
  }

  function makeBadge(label, modifier) {
    return makeElement(doc, 'span', `labs-hub__badge labs-hub__badge--${modifier}`, label);
  }

  function renderRail() {
    const activeEl = doc.activeElement || null;
    const focusInRail = Boolean(
      activeEl && (activeEl === rail || (typeof rail.contains === 'function' && rail.contains(activeEl))),
    );

    runDisposers(railDisposers);
    clearElement(rail);
    railButtons.clear();

    const visible = getVisibleLabs();
    if (visible.length === 0) {
      const empty = makeElement(doc, 'div', 'labs-hub__empty');
      setAttr(empty, 'data-hub-empty', '');
      empty.appendChild(makeElement(doc, 'p', 'labs-hub__empty-title', 'No labs match your filters.'));
      empty.appendChild(
        makeElement(doc, 'p', 'labs-hub__empty-hint', 'Try another keyword or reset the category filter.'),
      );
      const reset = makeElement(doc, 'button', 'labs-hub__btn labs-hub__action', 'Reset filters');
      setAttr(reset, 'type', 'button');
      setAttr(reset, 'data-hub-action', 'reset-filters');
      attach(reset, 'click', () => resetFilters(), railDisposers);
      empty.appendChild(reset);
      rail.appendChild(empty);
      return;
    }

    for (const entry of visible) {
      const isActive = entry.id === state.activeLabId;
      const isLoaded = loadedIds.has(entry.id);
      const isLoading = isActive && state.status === 'loading';
      const isError = isActive && state.status === 'error';

      let className = 'labs-hub__lab';
      if (isActive) className += ' is-active';
      if (isLoaded) className += ' is-loaded';
      if (isError) className += ' is-error';
      const btn = makeElement(doc, 'button', className);
      setAttr(btn, 'type', 'button');
      setAttr(btn, 'role', 'tab');
      setAttr(btn, 'data-lab-id', entry.id);
      setAttr(btn, 'aria-selected', isActive ? 'true' : 'false');
      setAttr(btn, 'aria-controls', stageId);

      const head = makeElement(doc, 'span', 'labs-hub__lab-head');
      head.appendChild(makeElement(doc, 'span', 'labs-hub__lab-title', entry.title));
      const badges = makeElement(doc, 'span', 'labs-hub__badges');
      if (isActive) badges.appendChild(makeBadge('Active', 'active'));
      if (isLoading) badges.appendChild(makeBadge('Loading', 'loading'));
      if (isLoaded) badges.appendChild(makeBadge('Loaded', 'loaded'));
      if (isError) badges.appendChild(makeBadge('Error', 'error'));
      head.appendChild(badges);

      btn.appendChild(head);
      btn.appendChild(makeElement(doc, 'span', 'labs-hub__lab-category', entry.category));
      btn.appendChild(makeElement(doc, 'p', 'labs-hub__lab-desc', entry.description));

      attach(btn, 'click', () => selectLab(entry.id), railDisposers);
      railButtons.set(entry.id, btn);
      rail.appendChild(btn);
    }

    if (focusInRail) {
      const nextFocus =
        railButtons.get(state.activeLabId) || (railButtons.size > 0 ? railButtons.values().next().value : null);
      if (nextFocus && typeof nextFocus.focus === 'function') {
        try {
          nextFocus.focus();
        } catch {
          /* ignore */
        }
      }
    }
  }

  function renderStageBar() {
    clearElement(stageBar);
    const entry = getActiveEntry();
    if (!entry) {
      stageBar.appendChild(makeElement(doc, 'p', 'labs-hub__stage-hint', 'Choose a lab from the rail to launch it.'));
      return;
    }
    const meta = makeElement(doc, 'div', 'labs-hub__stage-meta');
    meta.appendChild(makeElement(doc, 'span', 'labs-hub__stage-category', entry.category));
    meta.appendChild(makeElement(doc, 'h3', 'labs-hub__stage-title', entry.title));
    meta.appendChild(makeElement(doc, 'p', 'labs-hub__stage-desc', entry.description));
    stageBar.appendChild(meta);
    stageBar.appendChild(makeElement(doc, 'code', 'labs-hub__stage-file', entry.modulePath));
  }

  function clearStage() {
    runDisposers(stageDisposers);
    clearElement(stage);
  }

  function setStageState(status) {
    setAttr(stage, 'data-state', status);
    stage.className = status === 'idle' ? 'labs-hub__stage' : `labs-hub__stage is-${status}`;
  }

  function renderStageIdle() {
    clearStage();
    setStageState('idle');
    const idle = makeElement(doc, 'div', 'labs-hub__idle');
    setAttr(idle, 'data-hub-state', 'idle');
    idle.appendChild(makeElement(doc, 'p', 'labs-hub__idle-title', 'Pick a lab to begin'));
    idle.appendChild(
      makeElement(
        doc,
        'p',
        'labs-hub__idle-text',
        'Only the lab you select is imported and mounted. Use ← / → to tab between labs.',
      ),
    );
    stage.appendChild(idle);
  }

  function renderStageLoading(entry) {
    clearStage();
    setStageState('loading');
    const box = makeElement(doc, 'div', 'labs-hub__loading labs-hub__loader');
    setAttr(box, 'data-hub-state', 'loading');
    setAttr(box, 'role', 'status');
    const label = makeElement(doc, 'p', 'labs-hub__loading-title labs-hub__loader-label');
    label.appendChild(makeElement(doc, 'span', 'labs-hub__spinner'));
    label.appendChild(makeElement(doc, 'span', '', `Loading ${entry.title}…`));
    box.appendChild(label);
    box.appendChild(makeElement(doc, 'p', 'labs-hub__loading-text', `Importing ${entry.modulePath} on demand.`));
    for (let i = 0; i < 3; i += 1) {
      box.appendChild(makeElement(doc, 'span', 'labs-hub__shimmer-line'));
    }
    box.appendChild(makeElement(doc, 'div', 'labs-hub__shimmer-card'));
    stage.appendChild(box);
  }

  function renderStageError(entry, message) {
    clearStage();
    setStageState('error');
    const box = makeElement(doc, 'div', 'labs-hub__error');
    setAttr(box, 'data-hub-state', 'error');
    setAttr(box, 'role', 'alert');
    box.appendChild(makeElement(doc, 'p', 'labs-hub__error-title', `Could not load ${entry.title}`));
    box.appendChild(makeElement(doc, 'p', 'labs-hub__error-text', message));
    const retry = makeElement(doc, 'button', 'labs-hub__btn labs-hub__action', 'Retry');
    setAttr(retry, 'type', 'button');
    setAttr(retry, 'data-hub-action', 'retry');
    attach(retry, 'click', () => selectLab(entry.id), stageDisposers);
    box.appendChild(retry);
    stage.appendChild(box);
  }

  /* ── Hash deep-linking ─────────────────────────────────────────────── */

  function readInitialHash() {
    if (typeof opts.hash === 'string') return opts.hash;
    try {
      return win && win.location ? String(win.location.hash || '') : '';
    } catch {
      return '';
    }
  }

  function writeHash(id) {
    if (!win || !win.location) return;
    const nextHash = `#lab=${encodeURIComponent(id)}`;
    try {
      if (String(win.location.hash || '') === nextHash) return;
    } catch {
      /* ignore */
    }
    try {
      if (win.history && typeof win.history.replaceState === 'function') {
        win.history.replaceState(null, '', nextHash);
        return;
      }
    } catch {
      /* fall through to location.hash */
    }
    try {
      win.location.hash = `lab=${encodeURIComponent(id)}`;
    } catch {
      /* ignore */
    }
  }

  function onHashChange() {
    if (destroyed) return;
    let raw = '';
    try {
      raw = win && win.location ? String(win.location.hash || '') : '';
    } catch {
      return;
    }
    const id = parseLabHash(raw);
    if (!id) return;
    const entry = resolveLabById(id, catalog);
    if (!entry) return;
    if (entry.id === state.activeLabId && state.status !== 'error') return;
    selectLab(entry.id);
  }

  /* ── Controller lifecycle ──────────────────────────────────────────── */

  function loadModule(entry) {
    if (moduleCache.has(entry.modulePath)) return Promise.resolve(moduleCache.get(entry.modulePath));
    const loader = typeof opts.loader === 'function' ? opts.loader : (spec) => import(spec);
    return Promise.resolve()
      .then(() => loader(entry.modulePath))
      .then((mod) => {
        if (!mod) throw new Error(`Module ${entry.modulePath} resolved with no exports.`);
        moduleCache.set(entry.modulePath, mod);
        return mod;
      });
  }

  function teardownActive() {
    const controller = activeController;
    activeController = null;
    if (controller && typeof controller.destroy === 'function') {
      try {
        controller.destroy();
      } catch {
        /* a broken teardown must never block the next lab */
      }
    }
    clearStage();
  }

  function selectLab(id, { silentHash = false } = {}) {
    if (destroyed) return Promise.resolve(null);
    const entry = resolveLabById(id, catalog);
    if (!entry) return Promise.resolve(null);

    if (state.activeLabId === entry.id) {
      if (state.status === 'ready') return Promise.resolve(activeController);
      if (state.status === 'loading' && activePromise) return activePromise;
      // status === 'error' falls through so selecting the lab retries it.
    }

    const token = (mountToken += 1);
    teardownActive();
    state.activeLabId = entry.id;
    state.status = 'loading';
    state.error = null;
    if (!silentHash) writeHash(entry.id);
    renderStageBar();
    renderStageLoading(entry);
    renderRail();

    let promise;
    promise = (async () => {
      try {
        const mod = await loadModule(entry);
        if (destroyed || token !== mountToken) return null;

        const mountFn = mod && mod[entry.mountExport];
        if (typeof mountFn !== 'function') {
          throw new Error(`Lab module ${entry.modulePath} does not export ${entry.mountExport}().`);
        }

        clearStage();
        const labOptions = {
          ...labOptionsBase,
          lab: entry,
          hub: api,
        };
        let result = mountFn(stage, labOptions);
        if (result && typeof result.then === 'function') result = await result;
        if (destroyed || token !== mountToken) {
          if (result && typeof result.destroy === 'function') {
            try {
              result.destroy();
            } catch {
              /* ignore stale controller teardown */
            }
          }
          return null;
        }

        activeController = result && typeof result === 'object' ? result : null;
        state.status = 'ready';
        state.error = null;
        loadedIds.add(entry.id);
        setStageState('ready');
        renderStageBar();
        renderRail();
        return activeController;
      } catch (err) {
        if (destroyed || token !== mountToken) return null;
        const message = err && err.message ? String(err.message) : String(err || 'Unknown error');
        state.status = 'error';
        state.error = message;
        activeController = null;
        renderStageError(entry, message);
        renderRail();
        return null;
      } finally {
        if (activePromise === promise) activePromise = null;
      }
    })();

    activePromise = promise;
    return promise;
  }

  function setQuery(value) {
    if (destroyed) return getState();
    const next = value === null || value === undefined ? '' : String(value);
    if (searchInput.value !== next) searchInput.value = next;
    if (state.query !== next) {
      state.query = next;
      renderRail();
    }
    return getState();
  }

  function setCategory(category) {
    if (destroyed) return getState();
    const next = normalizeUiCategory(category);
    if (state.category !== next) {
      state.category = next;
      updatePills();
      renderRail();
    }
    return getState();
  }

  function resetFilters() {
    const changed = state.category !== LAB_CATEGORY_ALL || state.query !== '';
    state.category = LAB_CATEGORY_ALL;
    state.query = '';
    if (searchInput.value !== '') searchInput.value = '';
    updatePills();
    if (changed) renderRail();
  }

  function getActiveLab() {
    return state.activeLabId;
  }

  function getState() {
    const activeEntry = getActiveEntry();
    const visible = getVisibleLabs();
    return {
      category: state.category,
      query: state.query,
      activeLabId: state.activeLabId,
      activeLab: activeEntry,
      status: state.status,
      error: state.error,
      visibleLabIds: visible.map((entry) => entry.id),
      loadedIds: Array.from(loadedIds),
      labCount: catalog.length,
      destroyed,
    };
  }

  function destroy() {
    if (destroyed) return false;
    destroyed = true;
    mountToken += 1;
    activePromise = null;
    teardownActive();
    runDisposers(railDisposers);
    runDisposers(stageDisposers);
    runDisposers(disposers);
    railButtons.clear();
    pillButtons.clear();
    clearElement(root);
    try {
      if (root.parentNode && typeof root.parentNode.removeChild === 'function') {
        root.parentNode.removeChild(root);
      } else if (target && typeof target.removeChild === 'function') {
        target.removeChild(root);
      } else {
        target.innerHTML = '';
      }
    } catch {
      /* ignore */
    }
    state.activeLabId = null;
    state.status = 'idle';
    state.error = null;
    return true;
  }

  const api = {
    selectLab,
    setCategory,
    setQuery,
    getActiveLab,
    getState,
    destroy,
  };

  /* ── Events & initial selection ────────────────────────────────────── */

  buildPills();

  const onSearch = (event) => {
    const fromEvent =
      event && event.target && typeof event.target.value === 'string' ? event.target.value : searchInput.value;
    setQuery(fromEvent);
  };
  attach(searchInput, 'input', onSearch);
  attach(searchInput, 'search', onSearch);

  attach(root, 'keydown', (event) => {
    if (!event || event.defaultPrevented) return;
    if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return;
    if (event.altKey || event.ctrlKey || event.metaKey) return;
    if (isTypingTarget(event.target)) return;
    const visible = getVisibleLabs();
    if (visible.length === 0) return;
    const ids = visible.map((entry) => entry.id);
    const currentIndex = ids.indexOf(state.activeLabId);
    const step = event.key === 'ArrowRight' ? 1 : -1;
    const nextIndex = currentIndex === -1 ? 0 : (currentIndex + step + ids.length) % ids.length;
    if (typeof event.preventDefault === 'function') event.preventDefault();
    if (ids[nextIndex] !== state.activeLabId) selectLab(ids[nextIndex]);
  });

  if (win && typeof win.addEventListener === 'function') {
    attach(win, 'hashchange', onHashChange);
  }

  renderStageBar();
  renderRail();

  const autoSelect = opts.autoSelect !== false;
  const linkedEntry = resolveLabById(parseLabHash(readInitialHash()), catalog);
  const initialEntry =
    linkedEntry ||
    resolveLabById(opts.initialLabId ?? opts.labId ?? opts.lab, catalog) ||
    getVisibleLabs()[0] ||
    null;

  if (autoSelect && initialEntry) {
    // `syncInitialHash: false` keeps the page URL untouched until a visitor picks a lab.
    selectLab(initialEntry.id, { silentHash: opts.syncInitialHash === false && !linkedEntry });
  } else {
    renderStageIdle();
  }

  return api;
}
