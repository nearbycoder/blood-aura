// Blood Aura — Wave 14 Spatial Mind-Map + Wikilink Markdown Notes Vault Lab.
// Zero-dependency ES module. Pure graph/layout/Markdown helpers are exported for
// tests and `mountMindMapNotesLab(containerEl, options)` mounts the interactive
// SVG mind-map stage + Markdown note card viewer on the GitHub Pages site.
// No DOM access happens at import time.

/* ─────────────────────────────────────────────────────────────────────────────
   1. Preset graphs (frozen) — rich Markdown notes with [[wikilinks]]
   ───────────────────────────────────────────────────────────────────────────── */

const RAW_PRESETS = [
  {
    id: 'aura-os-architecture',
    title: 'XREAL Aura OS Architecture',
    subtitle: 'Hardware → Spatial OS → Voice → Blood XR',
    nodes: [
      {
        id: 'aura-os',
        label: 'XREAL Aura OS',
        note: `# XREAL Aura OS

Spatial operating system for the Aura glasses and the Reality Elite compute puck.

- [x] Boot Android XR subspace before the first frame
- [ ] Confirm the 8.3 ms frame budget at 120 Hz
- [x] Route every input through the [[24-Tool Command Bus]]

Start with [[Optics & X1S Pipeline]], then trace how the [[Spatial Window Manager]] keeps unlimited panels responsive on the [[Reality Elite Puck]]. Voice becomes action through [[NeuTTS Voice Engine]] and the [[Blood XR Runtime]].`,
      },
      {
        id: 'optics',
        label: 'Optics & X1S Pipeline',
        note: `# Optics & X1S Pipeline

Dual Sony Micro-OLED panels at 1050 nits peak and 32 PPD, paired with the X1S co-processor.

- [x] Reproject anchors in ~3 ms motion-to-photon
- [ ] Tune additive black levels for transparent UI
- [ ] Validate the 54° × 34° comfort cone

The [[Electrochromic Dimmer]] trades passthrough for cinema blackout, while [[X1S Reprojection]] keeps panels locked to the world during head motion.`,
      },
      {
        id: 'electrochromic',
        label: 'Electrochromic Dimmer',
        note: `# Electrochromic Dimmer

Five-step film that tunes real-world light from clear passthrough to full blackout.

- [x] Map level 0 to clear passthrough
- [ ] Map level 5 to cinema blackout
- [ ] Blend dimming with ambient lux readings

Used by the [[Optics & X1S Pipeline]] whenever media enters focus mode.`,
      },
      {
        id: 'reprojection',
        label: 'X1S Reprojection',
        note: `# X1S Reprojection

Late-stage pose reprojection anchored in the [[Optics & X1S Pipeline]].

- [x] Hold 120 Hz on pinned windows
- [ ] Drop off-FOV content to hibernated LOD
- [x] Keep motion-to-photon under 3 ms

Checklist owner: [[XREAL Aura OS]] performance team.`,
      },
      {
        id: 'puck',
        label: 'Reality Elite Puck',
        note: `# Reality Elite Puck

48 TOPS NPU, 12–16 GB RAM and active cooling inside the 265 g battery puck.

- [x] Reserve 5 FULL-rate resident panels
- [x] Allow 3 REDUCED-rate resident panels
- [ ] Keep 12+ apps open via hibernation

Hibernation is coordinated with the [[Spatial Window Manager]] and the [[Blood XR Runtime]].`,
      },
      {
        id: 'thermal',
        label: 'Thermal LOD Hibernation',
        note: `# Thermal LOD Hibernation

Off-FOV windows freeze at 0 Hz so the [[Reality Elite Puck]] stays cool.

- [x] Mark off-FOV windows HIBERNATED
- [ ] Rehydrate pinned panels first
- [ ] Alert when skin temperature rises

Pairs with [[Off-FOV Hibernation]] in the window manager.`,
      },
      {
        id: 'spatial',
        label: 'Spatial Window Manager',
        note: `# Spatial Window Manager

Unlimited floating windows with a bounded resident render budget.

- [x] Re-solve placement on structural change
- [ ] Respect world-pinned panels
- [x] Snapshot layout before each command

Drives the [[Six Layout Solvers]] and [[Off-FOV Hibernation]]. Open issues roll up to [[XREAL Aura OS]].`,
      },
      {
        id: 'layouts',
        label: 'Six Layout Solvers',
        note: `# Six Layout Solvers

Pure-math ergonomic presets from focused panel to 270° cockpit wall.

- [x] Focus, duo and trio presets
- [ ] Cockpit, cinema and wall presets
- [ ] Clamp to the 1.0–4.5 m radius band

All six feed the [[Spatial Window Manager]] command surface.`,
      },
      {
        id: 'hibernation',
        label: 'Off-FOV Hibernation',
        note: `# Off-FOV Hibernation

Freeze windows outside the comfort cone instead of closing them.

- [x] Drop render LOD to 0 Hz
- [ ] Keep app state warm in memory
- [ ] Resume within one frame

Thermal policy lives in [[Thermal LOD Hibernation]] and placement in the [[Spatial Window Manager]].`,
      },
      {
        id: 'voice',
        label: 'NeuTTS Voice Engine',
        note: `# NeuTTS Voice Engine

On-device voice-to-voice loop with streaming PCM and low-latency barge-in.

- [x] Run Mini 1 model locally on the NPU
- [ ] Trim voice round-trip under 250 ms
- [ ] Duck media during spoken replies

Cloud reasoning flows through [[OpenAI Subscription PKCE]], audio transport through [[Streaming PCM Audio]].`,
      },
      {
        id: 'pkce',
        label: 'OpenAI Subscription PKCE',
        note: `# OpenAI Subscription PKCE

Device-code PKCE login that keeps tokens scoped to the puck.

- [x] Store refresh tokens in Android Keystore
- [ ] Support silent token refresh
- [ ] Expire sessions on factory reset

Requested by [[NeuTTS Voice Engine]] for subscription-backed reasoning.`,
      },
      {
        id: 'pcm',
        label: 'Streaming PCM Audio',
        note: `# Streaming PCM Audio

Chunked 24 kHz PCM pipeline between the microphone and [[NeuTTS Voice Engine]].

- [x] Echo cancellation before VAD
- [ ] 20 ms jitter buffer
- [ ] Barge-in cancels playback

Latency targets are tracked from [[XREAL Aura OS]].`,
      },
      {
        id: 'protocol',
        label: '24-Tool Command Bus',
        note: `# 24-Tool Command Bus

Single typed command surface shared by spatial input, voice and OpenAI tools.

- [x] Mirror the OpenAI tool schema
- [ ] Validate every payload before dispatch
- [x] Log command results for replay

Exposes [[OpenAI Tool Schema]] and dispatches into the [[Blood XR Runtime]].`,
      },
      {
        id: 'schema',
        label: 'OpenAI Tool Schema',
        note: `# OpenAI Tool Schema

Merged JSON schema for all 24 spatial commands on the [[24-Tool Command Bus]].

- [x] Enumerate windows, layout, hardware and media
- [ ] Reject unknown fields
- [ ] Version the schema as 1.0.0`,
      },
      {
        id: 'blood-xr',
        label: 'Blood XR Runtime',
        note: `# Blood XR Runtime

Native rendering and simulation engine behind spatial scenes.

- [x] Allocate WASM plane workers
- [ ] Stream textures on demand
- [x] Feed telemetry to the [[XREAL Aura OS]]

Commands arrive through the [[24-Tool Command Bus]]; simulation runs on the [[WASM Worker Pool]].`,
      },
      {
        id: 'wasm',
        label: 'WASM Worker Pool',
        note: `# WASM Worker Pool

Parallel WebAssembly workers for physics, culling and pose prediction.

- [x] Pool four workers by default
- [ ] Recycle workers after idle timeout
- [ ] Keep frame slices under 4 ms

Driven by the [[Blood XR Runtime]] inside the spatial shell.`,
      },
    ],
    edges: [
      { from: 'aura-os', to: 'optics' },
      { from: 'aura-os', to: 'puck' },
      { from: 'aura-os', to: 'spatial' },
      { from: 'aura-os', to: 'voice' },
      { from: 'aura-os', to: 'protocol' },
      { from: 'aura-os', to: 'blood-xr' },
      { from: 'optics', to: 'electrochromic' },
      { from: 'optics', to: 'reprojection' },
      { from: 'puck', to: 'thermal' },
      { from: 'spatial', to: 'layouts' },
      { from: 'spatial', to: 'hibernation' },
      { from: 'voice', to: 'pkce' },
      { from: 'voice', to: 'pcm' },
      { from: 'protocol', to: 'schema' },
      { from: 'blood-xr', to: 'wasm' },
    ],
  },
  {
    id: 'product-launch-sprint',
    title: 'Product Launch Sprint',
    subtitle: 'Six-week countdown to public launch',
    nodes: [
      {
        id: 'launch',
        label: 'Product Launch Sprint',
        note: `# Product Launch Sprint

Six-week countdown from feature freeze to public launch.

- [x] Lock launch date with leadership
- [ ] Freeze scope by week three
- [ ] Run launch-day go/no-go review

Track the workstreams: [[Positioning & Messaging]], [[Build & QA]], [[Launch Assets]], [[Rollout Plan]] and the [[Metrics Dashboard]].`,
      },
      {
        id: 'positioning',
        label: 'Positioning & Messaging',
        note: `# Positioning & Messaging

One-sentence value prop plus three proof points for the launch.

- [x] Draft the hero headline
- [ ] Validate with five beta customers
- [ ] Lock the demo script for [[Launch Assets]]

Success criteria live in the [[Metrics Dashboard]].`,
      },
      {
        id: 'build',
        label: 'Build & QA',
        note: `# Build & QA

Ship a release candidate that clears the quality bar.

- [x] Green main branch for three days
- [ ] Zero P0 bugs at [[Feature Freeze]]
- [ ] Store review approved before [[Rollout Plan]]

Open risks are triaged in [[Crash Triage]] and signed off in [[Store Submission]].`,
      },
      {
        id: 'feature-freeze',
        label: 'Feature Freeze',
        note: `# Feature Freeze

No new scope after week three of the sprint.

- [x] Tag release branch
- [ ] Move non-blockers to the fast-follow list
- [ ] Notify [[Build & QA]] and [[Positioning & Messaging]]`,
      },
      {
        id: 'triage',
        label: 'Crash Triage',
        note: `# Crash Triage

Daily 15-minute review of crash clusters before launch.

- [x] Set alert threshold at 0.5% crash-free sessions lost
- [ ] Assign an owner to every P0
- [ ] Verify hotfix pipeline into [[Build & QA]]`,
      },
      {
        id: 'submission',
        label: 'Store Submission',
        note: `# Store Submission

App store listing, screenshots and privacy labels.

- [x] Complete data-safety form
- [ ] Upload five screenshots from [[Demo Reel]]
- [ ] Schedule release with [[Rollout Plan]]`,
      },
      {
        id: 'assets',
        label: 'Launch Assets',
        note: `# Launch Assets

Everything the marketing and sales teams need on launch day.

- [x] 60-second hero video storyboard
- [ ] Final cut of the [[Demo Reel]]
- [ ] Publish [[Press Kit]] and [[Landing Page]]

Messaging comes from [[Positioning & Messaging]]; timing from [[Rollout Plan]].`,
      },
      {
        id: 'demo-reel',
        label: 'Demo Reel',
        note: `# Demo Reel

60-second product highlight captured on real hardware.

- [x] Script three wow moments
- [ ] Capture B-roll for [[Press Kit]]
- [ ] Export 16:9, 1:1 and 9:16 cuts

Embedded on the [[Landing Page]] and in [[Store Submission]].`,
      },
      {
        id: 'press-kit',
        label: 'Press Kit',
        note: `# Press Kit

Logos, founder bios, screenshots and the fact sheet.

- [x] Collect approved logo lockups
- [ ] Write two-paragraph boilerplate
- [ ] Link the [[Demo Reel]] and [[Metrics Dashboard]]`,
      },
      {
        id: 'landing-page',
        label: 'Landing Page',
        note: `# Landing Page

Public launch page with waitlist handoff and pricing.

- [x] Draft above-the-fold copy
- [ ] Add [[Demo Reel]] embed
- [ ] Wire signup form to the CRM

Copy follows [[Positioning & Messaging]] and links the [[Press Kit]].`,
      },
      {
        id: 'rollout',
        label: 'Rollout Plan',
        note: `# Rollout Plan

Staged rollout from beta cohort to general availability.

- [x] Pick launch-day owner and channel
- [ ] Invite the [[Beta Cohort]] first
- [ ] Run the [[Launch Day Runbook]]

Go/no-go depends on [[Build & QA]] and the [[Metrics Dashboard]].`,
      },
      {
        id: 'beta',
        label: 'Beta Cohort',
        note: `# Beta Cohort

150 invited users who validate the launch build.

- [x] Recruit 150 testers
- [ ] Collect NPS after week one
- [ ] Feed top issues into [[Crash Triage]]`,
      },
      {
        id: 'runbook',
        label: 'Launch Day Runbook',
        note: `# Launch Day Runbook

Hour-by-hour checklist for the [[Rollout Plan]].

- [ ] 08:00 status check with [[Build & QA]]
- [ ] 09:00 publish [[Landing Page]]
- [ ] 10:00 send announcement to [[Beta Cohort]]
- [ ] 12:00 review live [[Metrics Dashboard]] with [[Support Macros]]`,
      },
      {
        id: 'support',
        label: 'Support Macros',
        note: `# Support Macros

Canned replies for the top ten launch questions.

- [x] Draft billing and refund macros
- [ ] Draft outage status macro
- [ ] Route escalations per [[Launch Day Runbook]]`,
      },
      {
        id: 'metrics',
        label: 'Metrics Dashboard',
        note: `# Metrics Dashboard

Single live view of activation, retention and launch health.

- [x] Define north-star activation event
- [ ] Wire [[Activation Funnel]]
- [ ] Ship [[Retention Cohorts]] chart

Referenced by [[Positioning & Messaging]], [[Rollout Plan]] and [[Launch Day Runbook]].`,
      },
      {
        id: 'funnel',
        label: 'Activation Funnel',
        note: `# Activation Funnel

Signup to first key action in five tracked steps.

- [x] Instrument signup event
- [ ] Define first-value action
- [ ] Add drop-off alerts to [[Metrics Dashboard]]`,
      },
      {
        id: 'retention',
        label: 'Retention Cohorts',
        note: `# Retention Cohorts

Weekly cohorts tracked for day 1, day 7 and day 28 retention.

- [x] Backfill four weeks of pilot data
- [ ] Compare beta against [[Activation Funnel]]
- [ ] Publish weekly digest from [[Metrics Dashboard]]`,
      },
    ],
    edges: [
      { from: 'launch', to: 'positioning' },
      { from: 'launch', to: 'build' },
      { from: 'launch', to: 'assets' },
      { from: 'launch', to: 'rollout' },
      { from: 'launch', to: 'metrics' },
      { from: 'build', to: 'feature-freeze' },
      { from: 'build', to: 'triage' },
      { from: 'build', to: 'submission' },
      { from: 'assets', to: 'demo-reel' },
      { from: 'assets', to: 'press-kit' },
      { from: 'assets', to: 'landing-page' },
      { from: 'rollout', to: 'beta' },
      { from: 'rollout', to: 'runbook' },
      { from: 'rollout', to: 'support' },
      { from: 'metrics', to: 'funnel' },
      { from: 'metrics', to: 'retention' },
    ],
  },
  {
    id: 'trip-to-tokyo',
    title: 'Trip to Tokyo',
    subtitle: 'Ten-day spring itinerary and field notes',
    nodes: [
      {
        id: 'tokyo',
        label: 'Trip to Tokyo',
        note: `# Trip to Tokyo

Ten days in spring: late March to early April, cherry blossom season.

- [x] Book flights and confirm dates
- [ ] Reserve [[Tea Ceremony]] slot
- [ ] Load [[Suica Card]] into phone wallet
- [ ] Check the weather for [[Packing List]]

Plan the days around [[Neighborhoods]], [[Food & Reservations]] and [[Flights & Suica]]. Save room for the [[Kamakura Day Trip]] and the [[Hakone Onsen]] overnight.`,
      },
      {
        id: 'flights',
        label: 'Flights & Suica',
        note: `# Flights & Suica

Arrival logistics from Haneda to the hotel and daily transit.

- [x] Book direct return flights
- [ ] Reserve seats on the monorail
- [ ] Set up [[Suica Card]] on both phones

Keep the [[Airport Transfer]] plan and [[Pocket Wi-Fi]] details offline.`,
      },
      {
        id: 'suica',
        label: 'Suica Card',
        note: `# Suica Card

Tap-to-ride transit card for trains, buses and convenience stores.

- [x] Add Suica to Apple Wallet
- [ ] Top up 5000 yen before arrival
- [ ] Keep a cash backup for rural buses

Works on the [[Airport Transfer]] and all [[Neighborhoods]] day trips.`,
      },
      {
        id: 'transfer',
        label: 'Airport Transfer',
        note: `# Airport Transfer

Haneda to Shinjuku on the airport limousine bus.

- [x] Compare monorail vs limousine bus
- [ ] Book the 16:20 limousine seat
- [ ] Save the hotel map pin offline

Backup plan uses the [[Suica Card]] on the Yamanote line.`,
      },
      {
        id: 'wifi',
        label: 'Pocket Wi-Fi',
        note: `# Pocket Wi-Fi

Pick up eSIM at the airport and keep a hotspot as backup.

- [x] Buy 10-day eSIM
- [ ] Test hotspot before leaving home
- [ ] Share connection details with travel partner

Shared with the [[Flights & Suica]] folder.`,
      },
      {
        id: 'neighborhoods',
        label: 'Neighborhoods',
        note: `# Neighborhoods

Four areas that balance iconic streets with quiet local blocks.

- [x] Group [[Shibuya]] and [[Yanaka]] as a full-day pair
- [ ] Keep [[Shimokitazawa]] for vintage shopping
- [ ] Visit [[Asakusa]] early before crowds

Evening plans connect to [[Food & Reservations]].`,
      },
      {
        id: 'shibuya',
        label: 'Shibuya',
        note: `# Shibuya

Neon crossings, rooftop views and late-night ramen.

- [x] Book Shibuya Sky sunset slot
- [ ] Find the quieter backstreet coffee bar
- [ ] Walk to Harajuku on Sunday

Dinner belongs in [[Ramen Shortlist]].`,
      },
      {
        id: 'yanaka',
        label: 'Yanaka',
        note: `# Yanaka

Old Tokyo lanes, temples and a slower morning pace.

- [x] Map the Yanaka Ginza shopping street
- [ ] Visit the cemetery cherry blossoms at sunrise
- [ ] Stop for [[Depachika Sweets]] on the way home

Paired with [[Shibuya]] on the neighborhood plan.`,
      },
      {
        id: 'shimokitazawa',
        label: 'Shimokitazawa',
        note: `# Shimokitazawa

Vintage shops, tiny live houses and curry counters.

- [x] Shortlist five vintage stores
- [ ] Check second-hand vinyl at Disc Shop Zero
- [ ] Book a live house ticket for Friday

Leave the evening free for spontaneous ramen in [[Ramen Shortlist]].`,
      },
      {
        id: 'asakusa',
        label: 'Asakusa',
        note: `# Asakusa

Senso-ji, Nakamise snacks and the Sumida river walk.

- [x] Arrive before 08:00 for quiet photos
- [ ] Take the water bus to Odaiba
- [ ] Meet the [[Tea Ceremony]] host nearby

Snacks count toward the [[Food & Reservations]] budget.`,
      },
      {
        id: 'food',
        label: 'Food & Reservations',
        note: `# Food & Reservations

Reserve the splurge meals early and keep the rest flexible.

- [x] Book one kaiseki dinner
- [ ] Reserve [[Tea Ceremony]] for day four
- [ ] Build the [[Ramen Shortlist]]

Daily budget is tracked in [[Budget & Day Trips]].`,
      },
      {
        id: 'ramen',
        label: 'Ramen Shortlist',
        note: `# Ramen Shortlist

Six bowls ranked by queue length and broth style.

- [x] Add two tsukemen shops
- [ ] Try a Michelin-listed shoyu bowl
- [ ] Note cash-only shops near [[Shibuya]]

Eat before 11:30 to avoid the longest lines.`,
      },
      {
        id: 'sweets',
        label: 'Depachika Sweets',
        note: `# Depachika Sweets

Basement food halls for gifts and train snacks.

- [x] Shortlist matcha and mochi counters
- [ ] Buy wrapped yuzu cakes for the office
- [ ] Visit Isetan after [[Yanaka]]

Keeps well for the trip home.`,
      },
      {
        id: 'tea',
        label: 'Tea Ceremony',
        note: `# Tea Ceremony

Private matcha ceremony in a machiya townhouse.

- [x] Choose the 90-minute experience
- [ ] Confirm vegetarian kaiseki pairing
- [ ] Arrive 15 minutes early from [[Asakusa]]

Reservation sits under [[Food & Reservations]].`,
      },
      {
        id: 'packing',
        label: 'Packing List',
        note: `# Packing List

Carry-on only for ten days with one laundry stop.

- [x] Lightweight rain jacket
- [ ] Pack [[Tech Pouch]] chargers and adapters
- [ ] Two pairs of broken-in walking shoes
- [ ] Foldable umbrella for spring showers

Weather notes live with the [[Trip to Tokyo]] plan.`,
      },
      {
        id: 'tech',
        label: 'Tech Pouch',
        note: `# Tech Pouch

Chargers, adapters and camera gear for the trip.

- [x] 65 W USB-C charger and Type A adapter
- [ ] Two power banks under 100 Wh
- [ ] Spare camera batteries and SD cards

Packing root is [[Packing List]].`,
      },
      {
        id: 'rain',
        label: 'Rain Layer',
        note: `# Rain Layer

Compact shell and packable umbrella for April showers.

- [x] Waterproof shell with hood
- [ ] Test spray before departure
- [ ] Add to the [[Packing List]]`,
      },
      {
        id: 'budget',
        label: 'Budget & Day Trips',
        note: `# Budget & Day Trips

Daily spend target plus two out-of-city adventures.

- [x] Set 18000 yen daily budget
- [ ] Book the [[Hakone Onsen]] ryokan
- [ ] Plan the [[Kamakura Day Trip]] train times

Both trips start from [[Flights & Suica]] transit hubs.`,
      },
      {
        id: 'hakone',
        label: 'Hakone Onsen',
        note: `# Hakone Onsen

One-night ryokan stay with a private open-air bath.

- [x] Shortlist three ryokans with mountain views
- [ ] Reserve the ropeway and lake cruise pass
- [ ] Budget from [[Budget & Day Trips]]`,
      },
      {
        id: 'kamakura',
        label: 'Kamakura Day Trip',
        note: `# Kamakura Day Trip

Great Buddha, bamboo temple and a seaside walk.

- [x] Check the Enoden line timetable
- [ ] Keep the day lightly scheduled
- [ ] Use [[Suica Card]] for local trains

Returns to the [[Trip to Tokyo]] plan by evening.`,
      },
    ],
    edges: [
      { from: 'tokyo', to: 'flights' },
      { from: 'tokyo', to: 'neighborhoods' },
      { from: 'tokyo', to: 'food' },
      { from: 'tokyo', to: 'packing' },
      { from: 'tokyo', to: 'budget' },
      { from: 'flights', to: 'suica' },
      { from: 'flights', to: 'transfer' },
      { from: 'flights', to: 'wifi' },
      { from: 'neighborhoods', to: 'shibuya' },
      { from: 'neighborhoods', to: 'yanaka' },
      { from: 'neighborhoods', to: 'shimokitazawa' },
      { from: 'neighborhoods', to: 'asakusa' },
      { from: 'food', to: 'ramen' },
      { from: 'food', to: 'sweets' },
      { from: 'food', to: 'tea' },
      { from: 'packing', to: 'tech' },
      { from: 'packing', to: 'rain' },
      { from: 'budget', to: 'hakone' },
      { from: 'budget', to: 'kamakura' },
    ],
  },
];

function deepFreeze(value) {
  if (!value || typeof value !== 'object' || Object.isFrozen(value)) return value;
  Object.freeze(value);
  for (const key of Object.keys(value)) deepFreeze(value[key]);
  return value;
}

const PRESET_INDEX = {};
for (const preset of RAW_PRESETS) PRESET_INDEX[preset.id] = deepFreeze(preset);

export const MINDMAP_PRESETS = Object.freeze(PRESET_INDEX);
export const MINDMAP_PRESET_IDS = Object.freeze(RAW_PRESETS.map((preset) => preset.id));
export const MINDMAP_PRESET_LIST = Object.freeze(RAW_PRESETS.map((preset) => MINDMAP_PRESETS[preset.id]));
export const DEFAULT_MINDMAP_PRESET_ID = 'aura-os-architecture';

/** Resolve a preset by id, or pass through an already-loaded preset object. */
export function getMindmapPreset(presetOrId) {
  if (presetOrId && typeof presetOrId === 'object') {
    if (typeof presetOrId.id === 'string' && MINDMAP_PRESETS[presetOrId.id]) {
      return MINDMAP_PRESETS[presetOrId.id];
    }
    return presetOrId;
  }
  if (typeof presetOrId !== 'string') return null;
  return MINDMAP_PRESETS[presetOrId] ?? null;
}

/* ─────────────────────────────────────────────────────────────────────────────
   2. Pure graph / layout / Markdown / Mermaid engines
   ───────────────────────────────────────────────────────────────────────────── */

const TWO_PI = Math.PI * 2;
const RADIAL_RING_GAP = 150;

function finiteOr(value, fallback) {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback;
}

function normalizeId(value) {
  if (value === null || value === undefined) return '';
  return String(value).trim();
}

function nodeIdAt(node, index) {
  return normalizeId(node && node.id) || `node-${index}`;
}

function edgeEnds(edge) {
  if (Array.isArray(edge)) return [edge[0], edge[1]];
  if (!edge || typeof edge !== 'object') return [null, null];
  return [
    edge.from ?? edge.source ?? edge.parent ?? edge.start ?? null,
    edge.to ?? edge.target ?? edge.child ?? edge.end ?? null,
  ];
}

function buildEndpointIndex(ids) {
  const index = new Map();
  ids.forEach((id, i) => {
    if (!index.has(id)) index.set(id, i);
  });
  return index;
}

/**
 * Deterministic Fruchterman–Reingold force-directed layout step. Pure: returns
 * cloned nodes with finite, non-overlapping coordinates and never mutates input.
 */
export function stepForceLayout(nodes, edges = [], iterations = 90) {
  const input = Array.isArray(nodes) ? nodes : [];
  const n = input.length;
  if (n === 0) return [];

  const ids = input.map((node, i) => nodeIdAt(node, i));
  const index = buildEndpointIndex(ids);

  const placed = input.map((node, i) => {
    const providedX = finiteOr(node && node.x, NaN);
    const providedY = finiteOr(node && node.y, NaN);
    if (Number.isFinite(providedX) && Number.isFinite(providedY)) {
      return { ...node, id: ids[i], x: providedX, y: providedY };
    }
    const angle = (TWO_PI * i) / n - Math.PI / 2;
    const radius = 80 + (i % 4) * 50;
    return {
      ...node,
      id: ids[i],
      x: Math.cos(angle) * radius,
      y: Math.sin(angle) * radius,
    };
  });

  if (n === 1) {
    return [{ ...placed[0], x: 0, y: 0 }];
  }

  const links = [];
  for (const edge of Array.isArray(edges) ? edges : []) {
    const [rawA, rawB] = edgeEnds(edge);
    let a = index.has(normalizeId(rawA)) ? index.get(normalizeId(rawA)) : -1;
    let b = index.has(normalizeId(rawB)) ? index.get(normalizeId(rawB)) : -1;
    if (a < 0 && Number.isInteger(rawA) && rawA >= 0 && rawA < n) a = rawA;
    if (b < 0 && Number.isInteger(rawB) && rawB >= 0 && rawB < n) b = rawB;
    if (a < 0 || b < 0 || a === b) continue;
    links.push({ a, b });
  }

  const rawIterations = Number.isFinite(iterations) ? Math.floor(iterations) : 90;
  const steps = Math.max(0, Math.min(400, rawIterations));
  const k = 96;
  const dispX = new Float64Array(n);
  const dispY = new Float64Array(n);

  for (let step = 0; step < steps; step += 1) {
    dispX.fill(0);
    dispY.fill(0);

    // Pairwise repulsion.
    for (let i = 0; i < n; i += 1) {
      for (let j = i + 1; j < n; j += 1) {
        let dx = placed[i].x - placed[j].x;
        let dy = placed[i].y - placed[j].y;
        let dist = Math.hypot(dx, dy);
        if (!Number.isFinite(dist) || dist < 1e-6) {
          const angle = (i * 2.399963229728653 + j * 0.713 + step * 0.0) % TWO_PI;
          dx = Math.cos(angle) * 0.05;
          dy = Math.sin(angle) * 0.05;
          dist = 0.05;
        }
        const repulsion = (k * k) / dist;
        const ux = dx / dist;
        const uy = dy / dist;
        dispX[i] += ux * repulsion;
        dispY[i] += uy * repulsion;
        dispX[j] -= ux * repulsion;
        dispY[j] -= uy * repulsion;
      }
    }

    // Edge springs.
    for (const link of links) {
      const dx = placed[link.a].x - placed[link.b].x;
      const dy = placed[link.a].y - placed[link.b].y;
      const dist = Math.hypot(dx, dy) || 1e-6;
      const attraction = (dist * dist) / k;
      const ux = dx / dist;
      const uy = dy / dist;
      dispX[link.a] -= ux * attraction;
      dispY[link.a] -= uy * attraction;
      dispX[link.b] += ux * attraction;
      dispY[link.b] += uy * attraction;
    }

    // Gravity toward the origin.
    for (let i = 0; i < n; i += 1) {
      dispX[i] -= placed[i].x * 0.014;
      dispY[i] -= placed[i].y * 0.014;
    }

    const temperature = 38 * (1 - step / Math.max(1, steps)) + 0.6;
    for (let i = 0; i < n; i += 1) {
      const magnitude = Math.hypot(dispX[i], dispY[i]);
      if (magnitude > 1e-9 && Number.isFinite(magnitude)) {
        const scale = Math.min(magnitude, temperature) / magnitude;
        placed[i].x += dispX[i] * scale;
        placed[i].y += dispY[i] * scale;
      }
      if (!Number.isFinite(placed[i].x) || !Number.isFinite(placed[i].y)) {
        const angle = (TWO_PI * i) / n;
        placed[i].x = Math.cos(angle) * (90 + i * 7);
        placed[i].y = Math.sin(angle) * (90 + i * 7);
      }
    }
  }

  // Final deterministic overlap resolution so no two nodes share a position.
  const minSeparation = 34;
  for (let pass = 0; pass < 16; pass += 1) {
    let moved = false;
    for (let i = 0; i < n; i += 1) {
      for (let j = i + 1; j < n; j += 1) {
        let dx = placed[i].x - placed[j].x;
        let dy = placed[i].y - placed[j].y;
        let dist = Math.hypot(dx, dy);
        if (!Number.isFinite(dist) || dist < 1e-6) {
          const angle = (i * 1.7 + j * 0.9) % TWO_PI;
          dx = Math.cos(angle);
          dy = Math.sin(angle);
          dist = 1;
        }
        if (dist < minSeparation) {
          const push = (minSeparation - dist) / 2 + 0.5;
          const ux = dx / dist;
          const uy = dy / dist;
          placed[i].x += ux * push;
          placed[i].y += uy * push;
          placed[j].x -= ux * push;
          placed[j].y -= uy * push;
          moved = true;
        }
      }
    }
    if (!moved) break;
  }

  return placed.map((node) => ({
    ...node,
    x: finiteOr(node.x, 0),
    y: finiteOr(node.y, 0),
  }));
}

/**
 * Deterministic radial tree layout. Root sits at the origin, children fan out
 * in sectors on rings spaced by depth. Supports cycles and multiple roots.
 */
export function applyRadialLayout(nodes, edges = []) {
  const input = Array.isArray(nodes) ? nodes : [];
  const n = input.length;
  if (n === 0) return [];

  const ids = input.map((node, i) => nodeIdAt(node, i));
  const index = buildEndpointIndex(ids);

  const children = Array.from({ length: n }, () => []);
  const indegree = new Int32Array(n);
  const seenEdges = new Set();

  for (const edge of Array.isArray(edges) ? edges : []) {
    const [rawA, rawB] = edgeEnds(edge);
    let a = index.has(normalizeId(rawA)) ? index.get(normalizeId(rawA)) : -1;
    let b = index.has(normalizeId(rawB)) ? index.get(normalizeId(rawB)) : -1;
    if (a < 0 && Number.isInteger(rawA) && rawA >= 0 && rawA < n) a = rawA;
    if (b < 0 && Number.isInteger(rawB) && rawB >= 0 && rawB < n) b = rawB;
    if (a < 0 || b < 0 || a === b) continue;
    const key = `${a}>${b}`;
    if (seenEdges.has(key)) continue;
    seenEdges.add(key);
    children[a].push(b);
    indegree[b] += 1;
  }

  // Build a spanning forest (BFS) from every indegree-zero root, then any
  // remaining unvisited node (cycle components) becomes an extra root.
  const treeChildren = Array.from({ length: n }, () => []);
  const assigned = new Uint8Array(n);
  const depthOut = new Int32Array(n).fill(-1);
  const components = [];

  function grow(root) {
    const comp = [];
    const queue = [root];
    assigned[root] = 1;
    depthOut[root] = 0;
    while (queue.length) {
      const current = queue.shift();
      comp.push(current);
      for (const child of children[current]) {
        if (assigned[child]) continue;
        assigned[child] = 1;
        depthOut[child] = depthOut[current] + 1;
        treeChildren[current].push(child);
        queue.push(child);
      }
    }
    return comp;
  }

  for (let i = 0; i < n; i += 1) {
    if (indegree[i] === 0 && !assigned[i]) {
      const comp = grow(i);
      components.push({ root: i, nodes: comp });
    }
  }
  for (let i = 0; i < n; i += 1) {
    if (!assigned[i]) {
      const comp = grow(i);
      components.push({ root: i, nodes: comp });
    }
  }

  const weights = new Int32Array(n).fill(0);
  function measure(i) {
    let total = 1;
    for (const child of treeChildren[i]) total += measure(child);
    weights[i] = total;
    return total;
  }
  for (const component of components) measure(component.root);

  const positions = new Array(n);
  function place(i, centerAngle, angularSpan, depth, levelOffset) {
    const radius = (depth + levelOffset) * RADIAL_RING_GAP;
    const rawX = Math.cos(centerAngle) * radius;
    const rawY = Math.sin(centerAngle) * radius;
    positions[i] = {
      x: Math.abs(rawX) < 1e-9 ? 0 : rawX,
      y: Math.abs(rawY) < 1e-9 ? 0 : rawY,
      depth: depthOut[i],
    };
    const kids = treeChildren[i];
    if (!kids.length) return;
    const totalWeight = kids.reduce((sum, child) => sum + Math.max(1, weights[child]), 0);
    let cursor = centerAngle - angularSpan / 2;
    for (const child of kids) {
      const fraction = Math.max(1, weights[child]) / totalWeight;
      const childSpan = angularSpan * fraction;
      const childCenter = cursor + childSpan / 2;
      place(child, childCenter, childSpan, depth + 1, levelOffset);
      cursor += childSpan;
    }
  }

  if (components.length === 1) {
    const root = components[0].root;
    place(root, -Math.PI / 2, TWO_PI, 0, 0);
  } else {
    const totalWeight = components.reduce((sum, component) => sum + Math.max(1, weights[component.root]), 0);
    let cursor = -Math.PI / 2;
    for (const component of components) {
      const fraction = Math.max(1, weights[component.root]) / totalWeight;
      const span = TWO_PI * fraction;
      const centerAngle = cursor + span / 2;
      place(component.root, centerAngle, span * 0.92, 0, 1);
      cursor += span;
    }
  }

  return input.map((node, i) => {
    const pos = positions[i] || { x: 0, y: 0, depth: 0 };
    return {
      ...node,
      id: ids[i],
      x: finiteOr(pos.x, 0),
      y: finiteOr(pos.y, 0),
      depth: Number.isInteger(pos.depth) ? pos.depth : 0,
    };
  });
}

/** Extract unique `[[wikilink]]` targets from Markdown (alias/heading stripped). */
export function extractWikilinks(markdown) {
  if (typeof markdown !== 'string' || !markdown) return [];
  const links = [];
  const seen = new Set();
  const pattern = /\[\[([^\[\]\n]+)\]\]/g;
  let match;
  while ((match = pattern.exec(markdown)) !== null) {
    const inner = match[1];
    const target = inner.split('|')[0].split('#')[0].trim();
    if (!target) continue;
    const key = target.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    links.push(target);
  }
  return links;
}

/** Toggle `- [ ]` ↔ `- [x]` on a single 0-based Markdown line. */
export function toggleChecklistLine(markdown, lineIdx) {
  if (typeof markdown !== 'string') return '';
  if (!Number.isInteger(lineIdx) || lineIdx < 0) return markdown;
  const lines = markdown.split('\n');
  if (lineIdx >= lines.length) return markdown;
  const line = lines[lineIdx];
  const match = /^(\s*(?:[-*+]|\d+[.)])\s+\[)([ xX])(\].*)$/.exec(line);
  if (!match) return markdown;
  const next = match[2] === ' ' ? 'x' : ' ';
  lines[lineIdx] = `${match[1]}${next}${match[3]}`;
  return lines.join('\n');
}

/** Sanitize a label for Mermaid output: collapse lines and escape syntax chars. */
export function escapeMermaidLabel(value) {
  return String(value ?? '')
    .replace(/\r\n?/g, '\n')
    .split('\n')
    .map((line) => line.trim())
    .join(' ')
    .replace(/\s+/g, ' ')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;')
    .replace(/\(/g, '&#40;')
    .replace(/\)/g, '&#41;')
    .replace(/\[/g, '&#91;')
    .replace(/\]/g, '&#93;')
    .replace(/\{/g, '&#123;')
    .replace(/\}/g, '&#125;')
    .replace(/`/g, '&#96;')
    .replace(/\\/g, '/')
    .replace(/\|/g, '&#124;')
    .trim();
}

/**
 * Export the current graph as Mermaid source. Tree-shaped graphs use native
 * `mindmap` indentation; graphs with shared parents or multiple roots fall back
 * to a `flowchart TD` so every edge is preserved.
 */
export function exportMindMapMermaid(nodes, edges = []) {
  const input = Array.isArray(nodes) ? nodes : [];
  if (input.length === 0) return 'mindmap\n  root((Empty mind map))';

  const ids = input.map((node, i) => nodeIdAt(node, i));
  const index = buildEndpointIndex(ids);
  const nodeMap = new Map();
  input.forEach((node, i) => nodeMap.set(ids[i], node));

  const children = new Map();
  const parentOf = new Map();
  const edgeList = [];
  let multiParent = false;

  for (const edge of Array.isArray(edges) ? edges : []) {
    const [rawA, rawB] = edgeEnds(edge);
    let a = index.has(normalizeId(rawA)) ? index.get(normalizeId(rawA)) : -1;
    let b = index.has(normalizeId(rawB)) ? index.get(normalizeId(rawB)) : -1;
    if (a < 0 && Number.isInteger(rawA) && rawA >= 0 && rawA < input.length) a = rawA;
    if (b < 0 && Number.isInteger(rawB) && rawB >= 0 && rawB < input.length) b = rawB;
    if (a < 0 || b < 0 || a === b) continue;
    const fromId = ids[a];
    const toId = ids[b];
    if (parentOf.has(toId) && parentOf.get(toId) !== fromId) {
      multiParent = true;
    }
    const duplicate = edgeList.some((item) => item.fromId === fromId && item.toId === toId);
    if (duplicate) continue;
    parentOf.set(toId, fromId);
    if (!children.has(fromId)) children.set(fromId, []);
    children.get(fromId).push(toId);
    const edgeLabel = edge && typeof edge === 'object' && !Array.isArray(edge) && edge.label
      ? String(edge.label)
      : '';
    edgeList.push({ fromId, toId, label: edgeLabel });
  }

  const roots = ids.filter((id) => !parentOf.has(id));
  let reachable = 0;
  const visited = new Set();
  if (roots.length === 1) {
    const stack = [roots[0]];
    while (stack.length) {
      const id = stack.pop();
      if (visited.has(id)) continue;
      visited.add(id);
      reachable += 1;
      for (const child of children.get(id) || []) stack.push(child);
    }
  }
  const isTree = !multiParent && roots.length === 1 && edgeList.length === input.length - 1 && reachable === input.length;

  if (isTree) {
    const lines = ['mindmap'];
    const walk = (id, depth) => {
      const node = nodeMap.get(id) || {};
      const label = escapeMermaidLabel(node.label ?? id) || escapeMermaidLabel(id);
      lines.push(`${'  '.repeat(depth + 1)}${label}`);
      for (const child of children.get(id) || []) walk(child, depth + 1);
    };
    walk(roots[0], 0);
    return lines.join('\n');
  }

  const alias = new Map();
  ids.forEach((id, i) => alias.set(id, `n${i}`));
  const lines = ['flowchart TD'];
  ids.forEach((id, i) => {
    const node = nodeMap.get(id) || {};
    const label = escapeMermaidLabel(node.label ?? id) || escapeMermaidLabel(id);
    lines.push(`  ${alias.get(id)}["${label}"]`);
  });
  for (const edge of edgeList) {
    const from = alias.get(edge.fromId);
    const to = alias.get(edge.toId);
    if (edge.label) {
      lines.push(`  ${from} -->|"${escapeMermaidLabel(edge.label)}"| ${to}`);
    } else {
      lines.push(`  ${from} --> ${to}`);
    }
  }
  return lines.join('\n');
}

/* ─────────────────────────────────────────────────────────────────────────────
   3. Scoped styles
   ───────────────────────────────────────────────────────────────────────────── */

export const MINDMAP_NOTES_LAB_STYLE_ID = 'mindmap-notes-lab-styles';

export const MINDMAP_NOTES_LAB_CSS = `
.mmn { --mmn-bg: #070a12; --mmn-panel: #0e1422; --mmn-panel-2: #121a2c; --mmn-line: rgba(148, 163, 184, 0.24); --mmn-text: #e8eefc; --mmn-muted: #93a1bd; --mmn-accent: #ff4d6d; --mmn-accent-2: #5ad1ff; color: var(--mmn-text); font-family: Inter, ui-sans-serif, system-ui, -apple-system, sans-serif; background: radial-gradient(120% 100% at 15% 0%, #151d33 0%, var(--mmn-bg) 58%); border: 1px solid var(--mmn-line); border-radius: 18px; padding: 18px; display: flex; flex-direction: column; gap: 14px; }
.mmn *, .mmn *::before, .mmn *::after { box-sizing: border-box; }
.mmn-header { display: flex; flex-wrap: wrap; gap: 12px; align-items: flex-end; justify-content: space-between; }
.mmn-title { margin: 0; font-size: 19px; letter-spacing: -0.01em; }
.mmn-sub { margin: 4px 0 0; color: var(--mmn-muted); font-size: 12px; }
.mmn-toolbar { display: flex; flex-wrap: wrap; gap: 10px; align-items: flex-end; }
.mmn-select-wrap { display: flex; flex-direction: column; gap: 4px; font-size: 10px; letter-spacing: 0.08em; text-transform: uppercase; color: var(--mmn-muted); }
.mmn-select { background: var(--mmn-panel); color: var(--mmn-text); border: 1px solid var(--mmn-line); border-radius: 9px; padding: 7px 10px; font-size: 12px; min-width: 200px; }
.mmn-toggle { display: inline-flex; background: var(--mmn-panel); border: 1px solid var(--mmn-line); border-radius: 10px; padding: 3px; gap: 3px; }
.mmn-toggle-btn { background: transparent; color: var(--mmn-muted); border: 0; border-radius: 7px; padding: 7px 12px; font-size: 12px; font-weight: 600; cursor: pointer; }
.mmn-toggle-btn.is-active { background: linear-gradient(135deg, rgba(255, 77, 109, 0.24), rgba(90, 209, 255, 0.18)); color: var(--mmn-text); }
.mmn-body { display: grid; grid-template-columns: minmax(0, 1.55fr) minmax(280px, 1fr); gap: 14px; align-items: start; }
.mmn-stage-panel { background: linear-gradient(180deg, rgba(18, 26, 44, 0.92), rgba(10, 15, 26, 0.92)); border: 1px solid var(--mmn-line); border-radius: 14px; padding: 12px; min-width: 0; }
.mmn-stage-meta { display: flex; flex-wrap: wrap; gap: 8px; justify-content: space-between; color: var(--mmn-muted); font-size: 11px; margin-bottom: 8px; }
.mmn-stage { width: 100%; min-height: 430px; display: flex; align-items: center; justify-content: center; overflow: auto; border-radius: 10px; background-image: radial-gradient(rgba(148, 163, 184, 0.14) 1px, transparent 1px); background-size: 22px 22px; }
.mmn-svg { width: 100%; height: 440px; display: block; }
.mmn-edge { stroke: rgba(148, 163, 184, 0.42); stroke-width: 1.6; }
.mmn-node { cursor: pointer; outline: none; }
.mmn-node-dot { fill: #18223a; stroke: rgba(148, 163, 184, 0.48); stroke-width: 1.8; transition: fill 120ms ease, stroke 120ms ease; }
.mmn-node.is-root .mmn-node-dot { fill: #2a1220; stroke: var(--mmn-accent); stroke-width: 2.4; }
.mmn-node.is-selected .mmn-node-dot { fill: #2c1a3a; stroke: var(--mmn-accent-2); stroke-width: 3; filter: drop-shadow(0 0 10px rgba(90, 209, 255, 0.45)); }
.mmn-node:hover .mmn-node-dot, .mmn-node:focus-visible .mmn-node-dot { stroke: #f8fafc; }
.mmn-node-label { fill: var(--mmn-text); font-size: 11px; font-weight: 600; pointer-events: none; paint-order: stroke; stroke: #070a12; stroke-width: 3px; }
.mmn-collapse { cursor: pointer; }
.mmn-collapse circle { fill: #0e1422; stroke: var(--mmn-accent-2); stroke-width: 1.5; }
.mmn-collapse text { fill: var(--mmn-text); font-size: 11px; font-weight: 700; text-anchor: middle; dominant-baseline: central; pointer-events: none; }
.mmn-side { display: flex; flex-direction: column; gap: 14px; min-width: 0; }
.mmn-card { background: var(--mmn-panel); border: 1px solid var(--mmn-line); border-radius: 14px; padding: 14px; min-width: 0; }
.mmn-card-head { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; justify-content: space-between; margin-bottom: 8px; }
.mmn-card-title { margin: 0; font-size: 15px; }
.mmn-card-kicker { color: var(--mmn-accent-2); font-size: 10px; letter-spacing: 0.1em; text-transform: uppercase; }
.mmn-note-meta { color: var(--mmn-muted); font-size: 11px; margin: 0 0 10px; }
.mmn-btn { background: var(--mmn-panel-2); color: var(--mmn-text); border: 1px solid var(--mmn-line); border-radius: 8px; padding: 6px 10px; font-size: 11px; font-weight: 600; cursor: pointer; }
.mmn-btn:hover { border-color: var(--mmn-accent-2); }
.mmn-btn-primary { background: linear-gradient(135deg, #ff4d6d, #d72655); border-color: transparent; }
.mmn-note-body { display: flex; flex-direction: column; gap: 6px; font-size: 13px; line-height: 1.5; }
.mmn-md-heading { margin: 4px 0 2px; font-size: 14px; color: var(--mmn-text); }
.mmn-note-body p { margin: 0; color: #cdd7ec; }
.mmn-note-body ul { margin: 2px 0; padding-left: 18px; }
.mmn-note-body code { background: rgba(148, 163, 184, 0.16); border-radius: 4px; padding: 1px 5px; font-size: 12px; }
.mmn-checklist { display: flex; flex-direction: column; gap: 4px; }
.mmn-check-row { display: flex; gap: 8px; align-items: flex-start; cursor: pointer; color: #dbe5f7; }
.mmn-check-row input { margin: 3px 0 0; accent-color: var(--mmn-accent); cursor: pointer; }
.mmn-check-row input:checked + span { color: var(--mmn-muted); text-decoration: line-through; }
.mmn-wikilink { display: inline; background: rgba(90, 209, 255, 0.12); color: var(--mmn-accent-2); border: 1px solid rgba(90, 209, 255, 0.32); border-radius: 5px; padding: 0 5px; font: inherit; font-weight: 600; cursor: pointer; }
.mmn-wikilink:hover { background: rgba(90, 209, 255, 0.24); }
.mmn-add-form { margin-top: 14px; padding-top: 12px; border-top: 1px solid var(--mmn-line); display: flex; flex-direction: column; gap: 7px; }
.mmn-add-label { font-size: 11px; color: var(--mmn-muted); }
.mmn-add-row { display: flex; gap: 8px; }
.mmn-input { flex: 1; min-width: 0; background: var(--mmn-bg); color: var(--mmn-text); border: 1px solid var(--mmn-line); border-radius: 8px; padding: 7px 9px; font-size: 12px; }
.mmn-input:focus { outline: 2px solid rgba(90, 209, 255, 0.45); outline-offset: 1px; }
.mmn-mermaid { margin: 0; padding: 10px; max-height: 210px; overflow: auto; background: #05070d; border: 1px solid var(--mmn-line); border-radius: 9px; color: #c8f5df; font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11px; line-height: 1.45; white-space: pre; }
.mmn-empty { color: var(--mmn-muted); font-size: 12px; }
.mmn-destroyed { opacity: 0.4; }
@media (max-width: 860px) { .mmn-body { grid-template-columns: 1fr; } .mmn-svg { height: 360px; } }
@media (prefers-reduced-motion: reduce) { .mmn-node-dot { transition: none; } }
`;

/** Inject the scoped lab stylesheet into a document head exactly once. */
export function ensureMindMapNotesLabStyles(doc) {
  if (!doc || typeof doc.createElement !== 'function') return null;
  const head = doc.head || doc.documentElement || null;
  if (!head || typeof head.appendChild !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(MINDMAP_NOTES_LAB_STYLE_ID);
    if (existing) return existing;
  }
  if (Array.isArray(head.children)) {
    const existing = head.children.find((child) => child && child.id === MINDMAP_NOTES_LAB_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = MINDMAP_NOTES_LAB_STYLE_ID;
  style.textContent = MINDMAP_NOTES_LAB_CSS;
  head.appendChild(style);
  return style;
}

/* ─────────────────────────────────────────────────────────────────────────────
   4. Markdown + SVG rendering helpers
   ───────────────────────────────────────────────────────────────────────────── */

function escapeHtml(value) {
  return String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');
}

function renderInline(text) {
  const source = String(text ?? '');
  const parts = source.split(/(`[^`]+`)/g);
  return parts
    .map((part) => {
      if (/^`[^`]+`$/.test(part)) return `<code>${escapeHtml(part.slice(1, -1))}</code>`;
      let out = escapeHtml(part);
      out = out.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>');
      out = out.replace(/\[\[([^\[\]]+)\]\]/g, (whole, inner) => {
        const pieces = inner.split('|');
        const targetPart = pieces[0] || '';
        const target = targetPart.split('#')[0].trim();
        if (!target) return whole;
        const label = (pieces.length > 1 ? pieces.slice(1).join('|') : targetPart).trim() || target;
        return `<button type="button" class="mmn-wikilink" data-mmn-wikilink="${target}">${label}</button>`;
      });
      return out;
    })
    .join('');
}

function renderMarkdown(markdown) {
  const lines = String(markdown ?? '').split('\n');
  const html = [];
  let listOpen = false;
  let checklistOpen = false;

  const closeLists = () => {
    if (listOpen) {
      html.push('</ul>');
      listOpen = false;
    }
    if (checklistOpen) {
      html.push('</div>');
      checklistOpen = false;
    }
  };

  lines.forEach((line, lineIdx) => {
    const trimmed = line.trim();
    if (!trimmed) {
      closeLists();
      return;
    }
    const heading = /^(#{1,6})\s+(.*)$/.exec(trimmed);
    if (heading) {
      closeLists();
      const level = Math.min(4, Math.max(3, heading[1].length));
      html.push(`<h${level} class="mmn-md-heading">${renderInline(heading[2])}</h${level}>`);
      return;
    }
    const check = /^\s*[-*+]\s+\[([ xX])\]\s*(.*)$/.exec(line);
    if (check) {
      if (listOpen) {
        html.push('</ul>');
        listOpen = false;
      }
      if (!checklistOpen) {
        html.push('<div class="mmn-checklist">');
        checklistOpen = true;
      }
      const checked = check[1].toLowerCase() === 'x';
      html.push(
        `<label class="mmn-check-row"><input type="checkbox" data-mmn-check-line="${lineIdx}"${checked ? ' checked' : ''} aria-label="Toggle checklist item ${lineIdx + 1}" /><span>${renderInline(check[2])}</span></label>`,
      );
      return;
    }
    const bullet = /^\s*[-*+]\s+(.*)$/.exec(line);
    if (bullet) {
      if (checklistOpen) {
        html.push('</div>');
        checklistOpen = false;
      }
      if (!listOpen) {
        html.push('<ul>');
        listOpen = true;
      }
      html.push(`<li>${renderInline(bullet[1])}</li>`);
      return;
    }
    const quote = /^\s*>\s?(.*)$/.exec(line);
    if (quote) {
      closeLists();
      html.push(`<blockquote class="mmn-md-quote">${renderInline(quote[1])}</blockquote>`);
      return;
    }
    closeLists();
    html.push(`<p>${renderInline(trimmed)}</p>`);
  });

  closeLists();
  return html.join('');
}

function truncateLabel(label, max = 20) {
  const text = String(label ?? '').trim();
  if (text.length <= max) return text;
  return `${text.slice(0, Math.max(1, max - 1))}…`;
}

function renderSvg(displayNodes, displayEdges, state) {
  if (!displayNodes.length) {
    return '<div class="mmn-empty">Select a preset to render the mind map.</div>';
  }
  const childIds = new Set(displayEdges.map((edge) => edge.from));
  const rootId = state.nodes.length ? state.nodes[0].id : displayNodes[0].id;
  const xs = displayNodes.map((node) => finiteOr(node.x, 0));
  const ys = displayNodes.map((node) => finiteOr(node.y, 0));
  const minX = Math.min(...xs);
  const maxX = Math.max(...xs);
  const minY = Math.min(...ys);
  const maxY = Math.max(...ys);
  const pad = 96;
  const width = Math.max(340, maxX - minX + pad * 2);
  const height = Math.max(280, maxY - minY + pad * 2);
  const positionById = new Map(displayNodes.map((node) => [node.id, node]));

  const edgesMarkup = displayEdges
    .map((edge) => {
      const from = positionById.get(edge.from);
      const to = positionById.get(edge.to);
      if (!from || !to) return '';
      const x1 = finiteOr(from.x, 0);
      const y1 = finiteOr(from.y, 0);
      const x2 = finiteOr(to.x, 0);
      const y2 = finiteOr(to.y, 0);
      const midX = (x1 + x2) / 2;
      const midY = (y1 + y2) / 2;
      const label = edge.label
        ? `<text class="mmn-edge-label" x="${midX.toFixed(1)}" y="${(midY - 5).toFixed(1)}" text-anchor="middle">${escapeHtml(edge.label)}</text>`
        : '';
      return `<g class="mmn-edge-group"><line class="mmn-edge" x1="${x1.toFixed(1)}" y1="${y1.toFixed(1)}" x2="${x2.toFixed(1)}" y2="${y2.toFixed(1)}" />${label}</g>`;
    })
    .join('');

  const nodesMarkup = displayNodes
    .map((node) => {
      const x = finiteOr(node.x, 0);
      const y = finiteOr(node.y, 0);
      const isRoot = node.id === rootId;
      const selected = node.id === state.selectedNodeId;
      const hasChildren = childIds.has(node.id);
      const collapsed = state.collapsed.has(node.id);
      const radius = isRoot ? 25 : 19;
      const classes = ['mmn-node', isRoot ? 'is-root' : '', selected ? 'is-selected' : '', collapsed ? 'is-collapsed' : '']
        .filter(Boolean)
        .join(' ');
      const label = truncateLabel(node.label ?? node.id, isRoot ? 18 : 20);
      const collapseMarkup = hasChildren
        ? `<g class="mmn-collapse" data-mmn-collapse="${escapeHtml(node.id)}"><circle cx="${radius - 4}" cy="${-radius + 3}" r="9" /><text x="${radius - 4}" y="${-radius + 3}">${collapsed ? '+' : '−'}</text></g>`
        : '';
      return `<g class="${classes}" data-mmn-node="${escapeHtml(node.id)}" transform="translate(${x.toFixed(1)} ${y.toFixed(1)})" tabindex="0" role="button" aria-label="${escapeHtml(node.label ?? node.id)}"><circle class="mmn-node-dot" r="${radius}" /><text class="mmn-node-label" text-anchor="middle" y="${radius + 15}">${escapeHtml(label)}</text>${collapseMarkup}</g>`;
    })
    .join('');

  return `<svg class="mmn-svg" viewBox="${(minX - pad).toFixed(1)} ${(minY - pad).toFixed(1)} ${width.toFixed(1)} ${height.toFixed(1)}" preserveAspectRatio="xMidYMid meet" role="img" aria-label="Spatial mind map">${edgesMarkup}${nodesMarkup}</svg>`;
}

/* ─────────────────────────────────────────────────────────────────────────────
   5. Interactive mount
   ───────────────────────────────────────────────────────────────────────────── */

function cloneGraphFromPreset(preset) {
  const nodes = [];
  const rawNodes = Array.isArray(preset && preset.nodes) ? preset.nodes : [];
  rawNodes.forEach((raw, i) => {
    const id = normalizeId(raw && raw.id) || `node-${i}`;
    nodes.push({
      id,
      label: normalizeId(raw && raw.label) || id,
      note: String((raw && (raw.note ?? raw.markdown)) ?? ''),
    });
  });
  const idSet = new Set(nodes.map((node) => node.id));
  const edges = [];
  const seenEdges = new Set();
  for (const rawEdge of Array.isArray(preset && preset.edges) ? preset.edges : []) {
    const [rawFrom, rawTo] = edgeEnds(rawEdge);
    const from = normalizeId(rawFrom);
    const to = normalizeId(rawTo);
    if (!idSet.has(from) || !idSet.has(to) || from === to) continue;
    const key = `${from}>${to}`;
    if (seenEdges.has(key)) continue;
    seenEdges.add(key);
    const edge = { from, to };
    if (rawEdge && typeof rawEdge === 'object' && rawEdge.label) edge.label = String(rawEdge.label);
    edges.push(edge);
  }
  return { nodes, edges };
}

function makeSlug(label) {
  const slug = String(label ?? '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '');
  return slug || 'node';
}

function attrFromElement(el, attr) {
  if (!el) return null;
  if (typeof el.getAttribute === 'function') {
    const value = el.getAttribute(attr);
    if (value !== null && value !== undefined) return value;
  }
  if (el.dataset) {
    const camel = attr.replace(/^data-/, '').replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
    if (Object.prototype.hasOwnProperty.call(el.dataset, camel)) return el.dataset[camel];
  }
  const prop = attr.replace(/^data-/, '');
  if (Object.prototype.hasOwnProperty.call(el, prop)) return el[prop];
  return null;
}

function closestWithAttr(target, attr) {
  let el = target;
  let guard = 0;
  while (el && guard < 60) {
    if (typeof el.closest === 'function') {
      try {
        const found = el.closest(`[${attr}]`);
        if (found) return found;
      } catch {
        // fall through to attribute probing
      }
    }
    const direct = attrFromElement(el, attr);
    if (direct !== null && direct !== undefined) return el;
    el = el.parentNode || el.parentElement || null;
    guard += 1;
  }
  return null;
}

function resolveEndpoint(labelOrId, nodes) {
  const needle = normalizeId(labelOrId).toLowerCase();
  if (!needle) return null;
  const direct = nodes.find((node) => node.id.toLowerCase() === needle);
  if (direct) return direct;
  return nodes.find((node) => node.label.toLowerCase() === needle) || null;
}

function noopController() {
  return {
    loadPreset: () => false,
    selectNode: () => false,
    addChildNode: () => null,
    toggleCollapse: () => false,
    exportMermaid: () => '',
    getState: () => ({ mounted: false }),
    destroy: () => {},
  };
}

/**
 * Mount the interactive Spatial Mind-Map + Wikilink Notes Lab.
 * @param {HTMLElement|string} containerEl
 * @param {{preset?: string, layout?: 'radial'|'force'}} [options]
 */
export function mountMindMapNotesLab(containerEl, options = {}) {
  let container = containerEl;
  if (typeof container === 'string') {
    const doc = typeof document !== 'undefined' ? document : null;
    container = doc && typeof doc.querySelector === 'function' ? doc.querySelector(container) : null;
  }
  if (!container || typeof container !== 'object') return noopController();

  const doc = container.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (doc) ensureMindMapNotesLabStyles(doc);

  let destroyed = false;
  let renderCount = 0;

  const initialPresetId = typeof options.preset === 'string' && MINDMAP_PRESETS[options.preset]
    ? options.preset
    : DEFAULT_MINDMAP_PRESET_ID;
  const initialPreset = MINDMAP_PRESETS[initialPresetId];

  const state = {
    presetId: initialPreset.id,
    presetTitle: initialPreset.title,
    nodes: [],
    edges: [],
    selectedNodeId: null,
    collapsed: new Set(),
    layoutMode: options.layout === 'force' ? 'force' : 'radial',
    displayNodes: [],
    displayEdges: [],
    copyStatus: '',
  };

  function applyPresetData(preset) {
    const graph = cloneGraphFromPreset(preset);
    state.presetId = typeof preset.id === 'string' && preset.id ? preset.id : 'custom';
    state.presetTitle = String(preset.title || 'Custom mind map');
    state.nodes = graph.nodes;
    state.edges = graph.edges;
    state.collapsed = new Set();
    state.selectedNodeId = graph.nodes.length ? graph.nodes[0].id : null;
    state.copyStatus = '';
    recomputeLayout();
  }

  function childMap() {
    const map = new Map();
    for (const edge of state.edges) {
      if (!map.has(edge.from)) map.set(edge.from, []);
      map.get(edge.from).push(edge.to);
    }
    return map;
  }

  function hiddenNodeIds() {
    const hidden = new Set();
    const map = childMap();
    const stack = [];
    for (const id of state.collapsed) {
      for (const child of map.get(id) || []) stack.push(child);
    }
    while (stack.length) {
      const id = stack.pop();
      if (hidden.has(id)) continue;
      hidden.add(id);
      for (const child of map.get(id) || []) stack.push(child);
    }
    return hidden;
  }

  function visibleGraph() {
    const hidden = hiddenNodeIds();
    const visibleNodes = state.nodes.filter((node) => !hidden.has(node.id));
    const visibleIds = new Set(visibleNodes.map((node) => node.id));
    const visibleEdges = state.edges.filter((edge) => visibleIds.has(edge.from) && visibleIds.has(edge.to));
    return { visibleNodes, visibleEdges, hidden };
  }

  function recomputeLayout() {
    const { visibleNodes, visibleEdges } = visibleGraph();
    if (!visibleNodes.length) {
      state.displayNodes = [];
      state.displayEdges = [];
      return;
    }
    const laidOut = state.layoutMode === 'radial'
      ? applyRadialLayout(visibleNodes, visibleEdges)
      : stepForceLayout(visibleNodes, visibleEdges, 110);
    state.displayNodes = laidOut;
    state.displayEdges = visibleEdges.map((edge) => ({ ...edge }));
  }

  function selectedNode() {
    return state.nodes.find((node) => node.id === state.selectedNodeId) || state.nodes[0] || null;
  }

  function ensureVisible(nodeId) {
    // Uncollapse any ancestor whose collapse hides this node.
    const parents = new Map();
    for (const edge of state.edges) {
      if (!parents.has(edge.to)) parents.set(edge.to, []);
      parents.get(edge.to).push(edge.from);
    }
    let changed = false;
    const stack = parents.get(nodeId) ? [...parents.get(nodeId)] : [];
    const seen = new Set();
    while (stack.length) {
      const ancestor = stack.pop();
      if (seen.has(ancestor)) continue;
      seen.add(ancestor);
      if (state.collapsed.has(ancestor)) {
        state.collapsed.delete(ancestor);
        changed = true;
      }
      for (const next of parents.get(ancestor) || []) stack.push(next);
    }
    return changed;
  }

  function buildMarkup() {
    const visible = visibleGraph();
    const node = selectedNode();
    const childIds = new Set(state.edges.map((edge) => edge.from));
    const hasChildren = Boolean(node && childIds.has(node.id));
    const isCollapsed = Boolean(node && state.collapsed.has(node.id));
    const parentEdge = node ? state.edges.find((edge) => edge.to === node.id) : null;
    const parentNode = parentEdge ? state.nodes.find((item) => item.id === parentEdge.from) : null;
    const mermaid = exportMindMapMermaid(state.nodes, state.edges);
    const presetOptions = MINDMAP_PRESET_LIST.map(
      (preset) => `<option value="${escapeHtml(preset.id)}"${preset.id === state.presetId ? ' selected' : ''}>${escapeHtml(preset.title)}</option>`,
    ).join('');

    const collapseButton = hasChildren
      ? `<button type="button" class="mmn-btn" data-mmn-collapse="${escapeHtml(node.id)}">${isCollapsed ? 'Expand subtree' : 'Collapse subtree'}</button>`
      : '';

    const noteMarkup = node
      ? renderMarkdown(node.note)
      : '<p class="mmn-empty">No node selected.</p>';

    const addForm = node
      ? `<form class="mmn-add-form" data-mmn-add-form>
          <label class="mmn-add-label" for="mmn-new-label-${renderCount}">Add child to <strong>${escapeHtml(node.label)}</strong></label>
          <div class="mmn-add-row">
            <input id="mmn-new-label-${renderCount}" class="mmn-input" data-mmn-new-label type="text" placeholder="New node label" autocomplete="off" />
            <button type="submit" class="mmn-btn mmn-btn-primary">Add node</button>
          </div>
        </form>`
      : '';

    return `
<div class="mmn" data-mmn-root>
  <header class="mmn-header">
    <div>
      <h2 class="mmn-title">Spatial Mind-Map &amp; Wikilink Notes</h2>
      <p class="mmn-sub">Wave 14 · interactive Spatial Mind-Map + Markdown Vault</p>
    </div>
    <div class="mmn-toolbar">
      <label class="mmn-select-wrap">
        <span>Preset</span>
        <select class="mmn-select" data-mmn-preset>
          ${presetOptions}
        </select>
      </label>
      <div class="mmn-toggle" role="group" aria-label="Mind-map layout">
        <button type="button" class="mmn-toggle-btn${state.layoutMode === 'radial' ? ' is-active' : ''}" data-mmn-layout="radial">Radial</button>
        <button type="button" class="mmn-toggle-btn${state.layoutMode === 'force' ? ' is-active' : ''}" data-mmn-layout="force">Force</button>
      </div>
    </div>
  </header>
  <div class="mmn-body">
    <section class="mmn-stage-panel" aria-label="Mind-map graph">
      <div class="mmn-stage-meta">
        <span>${escapeHtml(state.presetTitle)} · ${visible.visibleNodes.length} of ${state.nodes.length} nodes</span>
        <span>${state.layoutMode === 'radial' ? 'Radial tree layout' : 'Force-directed layout'}</span>
      </div>
      <div class="mmn-stage" data-mmn-stage>
        ${renderSvg(state.displayNodes, state.displayEdges, state)}
      </div>
    </section>
    <aside class="mmn-side">
      <section class="mmn-note-card mmn-card" data-mmn-note-card>
        <span class="mmn-card-kicker">Markdown note</span>
        <div class="mmn-card-head">
          <h3 class="mmn-card-title">${escapeHtml(node ? node.label : 'No note')}</h3>
          ${collapseButton}
        </div>
        <p class="mmn-note-meta">${node ? `Node ID: ${escapeHtml(node.id)}${parentNode ? ` · parent: ${escapeHtml(parentNode.label)}` : ' · root'}` : ''}</p>
        <div class="mmn-note-body" data-mmn-note-body>
          ${noteMarkup}
        </div>
        ${addForm}
      </section>
      <section class="mmn-mermaid-card mmn-card">
        <div class="mmn-card-head">
          <h3 class="mmn-card-title">Mermaid export preview</h3>
          <button type="button" class="mmn-btn" data-mmn-copy>Copy</button>
        </div>
        <pre class="mmn-mermaid" data-mmn-mermaid>${escapeHtml(mermaid)}</pre>
      </section>
    </aside>
  </div>
</div>`;
  }

  function render() {
    if (destroyed) return;
    renderCount += 1;
    try {
      container.innerHTML = buildMarkup();
    } catch {
      // read-only mock hosts cannot be rendered
    }
  }

  function loadPreset(presetOrId) {
    if (destroyed) return false;
    const preset = getMindmapPreset(presetOrId);
    if (!preset || !Array.isArray(preset.nodes)) return false;
    applyPresetData(preset);
    render();
    return true;
  }

  function selectNode(nodeId) {
    if (destroyed) return false;
    const id = normalizeId(nodeId);
    if (!state.nodes.some((node) => node.id === id)) return false;
    const uncollapsed = ensureVisible(id);
    if (uncollapsed) recomputeLayout();
    state.selectedNodeId = id;
    render();
    return true;
  }

  function addChildNode(parentId, label) {
    if (destroyed) return null;
    const cleanLabel = normalizeId(label);
    if (!cleanLabel) return null;
    let parent = state.nodes.find((node) => node.id === normalizeId(parentId));
    if (!parent) parent = selectedNode();
    if (!parent) return null;
    const base = makeSlug(cleanLabel);
    const existing = new Set(state.nodes.map((node) => node.id));
    let id = base;
    let suffix = 2;
    while (existing.has(id)) {
      id = `${base}-${suffix}`;
      suffix += 1;
    }
    const newNode = {
      id,
      label: cleanLabel,
      note: `# ${cleanLabel}\n\n- [ ] Add a note for this node\n\nParent: [[${parent.label}]]`,
    };
    state.nodes.push(newNode);
    state.edges.push({ from: parent.id, to: id });
    state.collapsed.delete(parent.id);
    ensureVisible(parent.id);
    state.selectedNodeId = id;
    recomputeLayout();
    render();
    return { ...newNode };
  }

  function toggleCollapse(nodeId) {
    if (destroyed) return false;
    const id = normalizeId(nodeId);
    if (!state.nodes.some((node) => node.id === id)) return false;
    const hasChildren = state.edges.some((edge) => edge.from === id);
    if (!hasChildren) return false;
    if (state.collapsed.has(id)) {
      state.collapsed.delete(id);
    } else {
      state.collapsed.add(id);
    }
    const { hidden } = visibleGraph();
    if (state.selectedNodeId && hidden.has(state.selectedNodeId)) {
      state.selectedNodeId = id;
    }
    recomputeLayout();
    render();
    return state.collapsed.has(id);
  }

  function toggleChecklist(lineIdx) {
    if (destroyed) return false;
    const node = selectedNode();
    if (!node) return false;
    const next = toggleChecklistLine(node.note, lineIdx);
    if (next === node.note) return false;
    node.note = next;
    render();
    return true;
  }

  function setLayout(mode) {
    if (destroyed) return false;
    const next = mode === 'force' ? 'force' : mode === 'radial' ? 'radial' : null;
    if (!next) return false;
    if (state.layoutMode === next) return true;
    state.layoutMode = next;
    recomputeLayout();
    render();
    return true;
  }

  function followWikilink(target) {
    const node = resolveEndpoint(target, state.nodes);
    if (!node) return false;
    return selectNode(node.id);
  }

  function exportMermaid() {
    return exportMindMapMermaid(state.nodes, state.edges);
  }

  function getState() {
    const { hidden } = visibleGraph();
    const node = selectedNode();
    return {
      mounted: true,
      presetId: state.presetId,
      presetTitle: state.presetTitle,
      selectedNodeId: state.selectedNodeId,
      selectedLabel: node ? node.label : null,
      layoutMode: state.layoutMode,
      collapsed: [...state.collapsed],
      nodes: state.nodes.map((item) => ({ ...item })),
      edges: state.edges.map((item) => ({ ...item })),
      visibleNodeIds: state.nodes.filter((item) => !hidden.has(item.id)).map((item) => item.id),
      note: node ? node.note : '',
      mermaid: exportMermaid(),
    };
  }

  const listeners = [];

  const listen = (target, type, handler) => {
    if (!target || typeof target.addEventListener !== 'function') return;
    target.addEventListener(type, handler);
    listeners.push({ target, type, handler });
  };

  const findInput = (formEl) => {
    if (formEl && typeof formEl.querySelector === 'function') {
      try {
        const found = formEl.querySelector('[data-mmn-new-label]');
        if (found) return found;
      } catch {
        // ignore
      }
    }
    if (typeof container.querySelector === 'function') {
      try {
        return container.querySelector('[data-mmn-new-label]');
      } catch {
        return null;
      }
    }
    return null;
  };

  const onClick = (event) => {
    if (destroyed) return;
    const target = event ? event.target : null;

    const collapseEl = closestWithAttr(target, 'data-mmn-collapse');
    if (collapseEl) {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      toggleCollapse(attrFromElement(collapseEl, 'data-mmn-collapse'));
      return;
    }
    const layoutEl = closestWithAttr(target, 'data-mmn-layout');
    if (layoutEl) {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      setLayout(attrFromElement(layoutEl, 'data-mmn-layout'));
      return;
    }
    const wikilinkEl = closestWithAttr(target, 'data-mmn-wikilink');
    if (wikilinkEl) {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      followWikilink(attrFromElement(wikilinkEl, 'data-mmn-wikilink'));
      return;
    }
    const copyEl = closestWithAttr(target, 'data-mmn-copy');
    if (copyEl) {
      const text = exportMermaid();
      try {
        if (typeof navigator !== 'undefined' && navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
          navigator.clipboard.writeText(text);
        }
      } catch {
        // clipboard is optional
      }
      state.copyStatus = 'copied';
      return;
    }
    const checkRow = closestWithAttr(target, 'data-mmn-check-line');
    if (checkRow && typeof checkRow.closest === 'function') {
      // Clicking the checkbox itself relies on the change event; clicking the
      // rendered row outside an input still toggles the corresponding line.
      const tag = String(checkRow.tagName || '').toUpperCase();
      if (tag !== 'INPUT') {
        const idx = Number(attrFromElement(checkRow, 'data-mmn-check-line'));
        if (Number.isInteger(idx)) toggleChecklist(idx);
      }
      return;
    }
    const nodeEl = closestWithAttr(target, 'data-mmn-node');
    if (nodeEl) {
      selectNode(attrFromElement(nodeEl, 'data-mmn-node'));
    }
  };

  const onChange = (event) => {
    if (destroyed) return;
    const target = event ? event.target : null;
    const presetEl = closestWithAttr(target, 'data-mmn-preset');
    if (presetEl) {
      const value = presetEl.value ?? attrFromElement(presetEl, 'data-mmn-preset');
      if (value) loadPreset(String(value));
      return;
    }
    const checkEl = closestWithAttr(target, 'data-mmn-check-line');
    if (checkEl) {
      const idx = Number(attrFromElement(checkEl, 'data-mmn-check-line'));
      if (Number.isInteger(idx)) toggleChecklist(idx);
    }
  };

  const onSubmit = (event) => {
    if (destroyed) return;
    if (typeof event.preventDefault === 'function') event.preventDefault();
    const target = event ? event.target : null;
    const formEl = closestWithAttr(target, 'data-mmn-add-form');
    const input = findInput(formEl);
    const value = input ? String(input.value ?? '') : '';
    if (!value.trim()) return;
    addChildNode(state.selectedNodeId, value);
  };

  listen(container, 'click', onClick);
  listen(container, 'change', onChange);
  listen(container, 'submit', onSubmit);

  applyPresetData(initialPreset);
  render();

  function destroy() {
    if (destroyed) return;
    destroyed = true;
    for (const { target, type, handler } of listeners) {
      if (target && typeof target.removeEventListener === 'function') {
        target.removeEventListener(type, handler);
      }
    }
    listeners.length = 0;
    try {
      container.innerHTML = '';
    } catch {
      // ignore read-only hosts
    }
    if (container.classList && typeof container.classList.add === 'function') {
      container.classList.add('mmn-destroyed');
    }
  }

  return {
    loadPreset,
    selectNode,
    addChildNode,
    toggleCollapse,
    exportMermaid,
    getState,
    destroy,
  };
}

export default mountMindMapNotesLab;
