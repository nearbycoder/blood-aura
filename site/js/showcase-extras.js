// Blood Aura — Showcase Extras
// Standalone web module: "Why Blood Aura?" comparison matrix, interactive
// XREAL Aura battery & thermal estimator, and developer FAQ accordion.
//
// Pure data + math helpers are exported for Node tests; DOM mounting is done
// exclusively through mountShowcaseExtras(containerEl).

/* ── Battery / hardware constants ─────────────────────────────────────────── */

export const BATTERY_SPEC = Object.freeze({
  mah: 4455,
  wh: 34.84,
  voltage: 7.82, // 34.84 Wh / 4.455 Ah
  usableFactor: 0.88, // voltage cutoff + thermal reserve
  usableWh: 34.84 * 0.88,
  thermalBudgetW: 11.5, // sustained Compute Puck cooling envelope
  ramTiersGb: [12, 16],
});

export const REFRESH_RATES = [72, 90, 120];

export const VOICE_ACTIVITY_LEVELS = [
  { id: 'off', label: 'Off', watts: 0, ramGb: 0, blurb: 'Voice stack asleep' },
  { id: 'listening', label: 'Listening', watts: 0.45, ramGb: 0.85, blurb: '4-mic VAD standby' },
  { id: 'speaking', label: 'Speaking', watts: 1.45, ramGb: 1.55, blurb: 'NeuTTS streaming + tools' },
];

export const DIMMING_LABELS = [
  'Clear passthrough',
  'Party tint',
  'Command tint',
  'Focus tint',
  'Gaming tint',
  'IMAX blackout',
];

export const DEFAULT_ESTIMATOR = Object.freeze({
  activeApps: 6,
  refreshHz: 90,
  brightnessPct: 70,
  dimming: 2,
  voiceActivity: 'listening',
  ramTierGb: 12,
});

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const round = (value, places = 2) => {
  const factor = 10 ** places;
  return Math.round((value + Number.EPSILON) * factor) / factor;
};

function normalizeRefresh(hz) {
  const n = Number(hz);
  if (!Number.isFinite(n)) return DEFAULT_ESTIMATOR.refreshHz;
  return REFRESH_RATES.reduce((best, candidate) =>
    Math.abs(candidate - n) < Math.abs(best - n) ? candidate : best,
  REFRESH_RATES[0]);
}

function voiceLevel(id) {
  return VOICE_ACTIVITY_LEVELS.find((v) => v.id === id) || VOICE_ACTIVITY_LEVELS[1];
}

/**
 * Estimate runtime, RAM usage and thermal headroom for the XREAL Aura Compute
 * Puck (4,455 mAh / 34.84 Wh) under a given spatial workload.
 *
 * @param {Partial<typeof DEFAULT_ESTIMATOR>} [input]
 */
export function calculateBatteryEstimate(input = {}) {
  const src = input && typeof input === 'object' ? input : {};
  const activeApps = clamp(Math.round(Number.isFinite(Number(src.activeApps)) ? Number(src.activeApps) : DEFAULT_ESTIMATOR.activeApps), 1, 16);
  const refreshHz = normalizeRefresh(src.refreshHz ?? DEFAULT_ESTIMATOR.refreshHz);
  const brightnessPct = clamp(Number.isFinite(Number(src.brightnessPct)) ? Number(src.brightnessPct) : DEFAULT_ESTIMATOR.brightnessPct, 20, 100);
  const dimming = clamp(Math.round(Number.isFinite(Number(src.dimming)) ? Number(src.dimming) : DEFAULT_ESTIMATOR.dimming), 0, 5);
  const voice = voiceLevel(src.voiceActivity ?? DEFAULT_ESTIMATOR.voiceActivity);
  const requestedTier = Number(src.ramTierGb);
  const ramTierGb = BATTERY_SPEC.ramTiersGb.includes(requestedTier) ? requestedTier : DEFAULT_ESTIMATOR.ramTierGb;

  // Power model (watts), calibrated to real mixed-use spatial sessions.
  const refreshScale = (refreshHz / 90) ** 1.5;
  const baseW = 4.2; // Snapdragon Reality Elite + X1S + active cooling + radios
  const displayW = 0.35 + (brightnessPct / 100) * 2.15; // dual Micro-OLED + optics
  const refreshW = 0.55 * refreshScale; // compositor + display scan-out
  const appsW = activeApps * (0.2 + 0.03 * refreshScale); // per-app CPU/GPU slice
  const dimW = dimming * 0.07; // electrochromic film drive
  const voiceW = voice.watts;

  const totalW = baseW + displayW + refreshW + appsW + dimW + voiceW;
  const runtimeHours = BATTERY_SPEC.usableWh / totalW;
  const runtimeMinutes = Math.max(1, Math.round(runtimeHours * 60));
  const hours = Math.floor(runtimeMinutes / 60);
  const minutes = runtimeMinutes % 60;

  // RAM footprint out of 12 / 16 GB.
  const ramGb = 2.6 + activeApps * 0.42 + voice.ramGb;
  const ramPct = clamp(Math.round((ramGb / ramTierGb) * 100), 0, 100);

  // Thermal model: compute-heavy load against the active-cooling envelope.
  const computeW = baseW * 0.75 + appsW + voiceW + refreshW * 0.6;
  const thermalLoadW = computeW + displayW * 0.15;
  const thermalLoadPct = clamp(Math.round((thermalLoadW / BATTERY_SPEC.thermalBudgetW) * 100), 0, 100);
  const thermalHeadroomPct = 100 - thermalLoadPct;
  const estTempC = Math.round(32 + (thermalLoadPct / 100) * 26);

  let thermalTone = 'cool';
  let thermalLabel = 'Cool · full clocks';
  if (thermalLoadPct >= 85) {
    thermalTone = 'critical';
    thermalLabel = 'Throttle risk';
  } else if (thermalLoadPct >= 68) {
    thermalTone = 'hot';
    thermalLabel = 'Warm · fans ramp';
  } else if (thermalLoadPct >= 45) {
    thermalTone = 'warm';
    thermalLabel = 'Balanced';
  }

  return {
    input: { activeApps, refreshHz, brightnessPct, dimming, voiceActivity: voice.id, ramTierGb },
    totalW: round(totalW, 2),
    breakdown: {
      baseW: round(baseW, 2),
      displayW: round(displayW, 2),
      refreshW: round(refreshW, 2),
      appsW: round(appsW, 2),
      dimW: round(dimW, 2),
      voiceW: round(voiceW, 2),
    },
    batteryMah: BATTERY_SPEC.mah,
    batteryWh: BATTERY_SPEC.wh,
    usableWh: round(BATTERY_SPEC.usableWh, 2),
    runtimeHours: round(runtimeHours, 2),
    runtimeMinutes,
    runtimeLabel: `${hours}h ${String(minutes).padStart(2, '0')}m`,
    ramGb: round(ramGb, 1),
    ramTierGb,
    ramPct,
    ramLabel: `${round(ramGb, 1).toFixed(1)} / ${ramTierGb} GB`,
    thermal: {
      loadW: round(thermalLoadW, 2),
      budgetW: BATTERY_SPEC.thermalBudgetW,
      loadPct: thermalLoadPct,
      headroomPct: thermalHeadroomPct,
      headroomLabel: `${thermalHeadroomPct}% headroom`,
      estTempC,
      tempLabel: `${estTempC}°C est.`,
      tone: thermalTone,
      label: thermalLabel,
    },
  };
}

/* ── Comparison matrix data ───────────────────────────────────────────────── */

export const COMPARISON_COLUMNS = [
  { id: 'bloodAura', label: 'Blood Aura', tag: 'Open Source · MIT' },
  { id: 'stock', label: 'Stock Android XR Launcher', tag: 'Baseline system shell' },
  { id: 'closed', label: 'Closed Smart-Glass Apps', tag: 'Vendor silos' },
];

export const COMPARISON_ROWS = [
  {
    axis: 'Unlimited Floating Apps',
    bloodAura: { status: 'yes', text: 'Unlimited Android apps, web panels, DP-In feeds & Blood XR worlds — 12+ live, rest parked in a 360° carousel ring.' },
    stock: { status: 'partial', text: 'A handful of system-managed panels; extras are parked or closed off-screen.' },
    closed: { status: 'no', text: 'Two or three fixed app slots tied to the vendor store.' },
  },
  {
    axis: 'Additive-Optics Black=Transparent UI',
    bloodAura: { status: 'yes', text: 'Pure #000000 adds zero light. Only luminous rims and floating glass exist over the real room.' },
    stock: { status: 'partial', text: 'System surfaces lean on dimmed backdrops that still occlude reality.' },
    closed: { status: 'no', text: 'Opaque vendor cards with baked drop shadows and dark slabs.' },
  },
  {
    axis: '5-Level Auto Electrochromic Dimming',
    bloodAura: { status: 'yes', text: 'Auto + manual levels 0–5 coupled to modes, voice commands and gaze comfort.' },
    stock: { status: 'partial', text: 'Basic brightness or manual shade; no mode-aware electrochromic coupling.' },
    closed: { status: 'partial', text: 'Fixed tint or manual shade behind a closed API.' },
  },
  {
    axis: '120Hz DP-In Gaming Cockpit',
    bloodAura: { status: 'yes', text: '120 Hz Hyper Gaming lock, USB-C DP Alt Mode input, Bluetooth gamepad and floating HUD.' },
    stock: { status: 'partial', text: 'A flat generic window; no dedicated DP-In cockpit or gamepad HUD.' },
    closed: { status: 'no', text: 'Locked to vendor-approved games and store titles.' },
  },
  {
    axis: 'Local 47ms NeuTTS Mini 1 Voice',
    bloodAura: { status: 'yes', text: 'On-device NeuTTS Mini 1 (~80 MB Q8_0), 24 kHz streaming, ~47 ms TTFA, 22 voices across 9 languages.' },
    stock: { status: 'no', text: 'Cloud text-to-speech only; no local neural voice model.' },
    closed: { status: 'partial', text: 'Vendor cloud voice that needs a network round-trip.' },
  },
  {
    axis: '5-Second On-Device Voice Cloning',
    bloodAura: { status: 'yes', text: '5–8 s clone from the 4-mic array becomes a local .mtv voice that never leaves the puck.' },
    stock: { status: 'no', text: 'Not supported by the base launcher.' },
    closed: { status: 'partial', text: 'Cloud cloning that uploads your voice sample to vendor servers.' },
  },
  {
    axis: 'OpenAI Subscription PKCE Login',
    bloodAura: { status: 'yes', text: 'RFC 7636 OAuth 2.0 PKCE in a Custom Tab; tokens sealed in Android Keystore EncryptedSharedPreferences.' },
    stock: { status: 'no', text: 'No ChatGPT-subscription OAuth or spatial tool-calling bridge.' },
    closed: { status: 'no', text: 'Proprietary account or metered API billing only.' },
  },
  {
    axis: 'Native Blood XR Engine (<100KB gz)',
    bloodAura: { status: 'yes', text: 'Blood XR 0.0.22: native <100 KB gzipped WASM stage + ARM64 OpenXR library for live 3D worlds.' },
    stock: { status: 'no', text: 'No custom 3D world engine or scriptable scene pipeline.' },
    closed: { status: 'no', text: 'Closed engine with a curated handful of vendor scenes.' },
  },
  {
    axis: 'Zero Telemetry / Privacy LED Respect',
    bloodAura: { status: 'yes', text: 'No analytics, crash upload or ad SDKs in the MIT source. Camera/mic LEDs respected by hardware.' },
    stock: { status: 'partial', text: 'OS diagnostics and Google services telemetry by default.' },
    closed: { status: 'no', text: 'Usage telemetry, ad IDs and account-linked analytics baked in.' },
  },
  {
    axis: '100% MIT Open Source',
    bloodAura: { status: 'yes', text: 'Every layer — shell, protocol, voice, engine, site — is MIT licensed. Fork it, audit it, ship it.' },
    stock: { status: 'no', text: 'Proprietary Android XR / XREAL layers above AOSP.' },
    closed: { status: 'no', text: 'Closed-source EULA with no audit or redistribution rights.' },
  },
];

/* ── Developer FAQ data ───────────────────────────────────────────────────── */

export const FAQ_ITEMS = [
  {
    question: 'Does Blood Aura run on XREAL Aura — and other Android XR headsets?',
    answer:
      'Blood Aura is engineered around XREAL Aura: Android XR with Jetpack XR, the X1S spatial co-processor, dual Sony Micro-OLED panels, 5-level electrochromic dimming, 26-joint hand tracking and the Snapdragon Reality Elite Compute Puck. The core is standard Android XR + OpenXR, so other headsets can build and run it with reduced hardware features (dimming, DP-In, hand-tracking fidelity) degrading gracefully.',
  },
  {
    question: 'How does OpenAI Subscription PKCE login differ from an API key?',
    answer:
      'Sign in with your ChatGPT subscription through RFC 7636 OAuth 2.0 PKCE in an Android Custom Tab. Tokens arrive on the 127.0.0.1:1455 loopback (or bloodaura://auth/callback), the access/refresh tokens are sealed in Android Keystore EncryptedSharedPreferences, and tool calls stream to the subscription Responses endpoint under your plan quota. No API key or per-token billing is needed. A bring-your-own API key fallback (sk-…) is one tap away if your plan lacks Codex/Responses access.',
  },
  {
    question: 'What is NeuTTS Mini 1\u2019s license — and does voice run offline?',
    answer:
      'NeuTTS Mini 1 (neuphonic/neutts-mini-1) is published under the NeuTTS Open License 1.1 and is gated on Hugging Face. You accept the license, paste a Hugging Face read token once to download the ~80 MB Q8_0 GGUF weights, and the token is never persisted or sent anywhere else. After download, synthesis, the 22 stock voices across 9 languages and 5–8 s voice cloning run 100% on-device at ~47 ms time-to-first-audio. Only the OpenAI tool-calling turn touches the network.',
  },
  {
    question: 'How do I sideload the Blood Aura APK on my XREAL Aura?',
    answer:
      'Enable Developer options and USB debugging on the Compute Puck, connect it over USB-C, then run adb install -r app-debug.apk. To build from source: git clone https://github.com/nearbycoder/blood-aura.git, cd android, ./gradlew :app:assembleDebug, then adb install the APK from app/build/outputs. Grant RECORD_AUDIO when prompted and ensure an Android SpeechRecognizer service is available for voice input.',
  },
  {
    question: 'What are Blood XR custom worlds — and can I build my own?',
    answer:
      'Blood XR (bloodxr.com, Blood 0.0.22) powers native 3D worlds such as Blood Hunt, Veinshot, Mechanic VR, Bloodmart, Hold My Beer, Interior Designer VR and Velour Hair Studio. It compiles from one codebase to a <100 KB gzipped WebAssembly stage and an ARM64 OpenXR JNI library. Worlds are scripted scenes you can add to the catalog, launch with open_app, and arrange like any other floating panel through the 24-command spatial protocol.',
  },
  {
    question: 'Which XREAL Aura hardware features does Blood Aura actually exploit?',
    answer:
      'Blood Aura targets the 70° additive-optics field of view, 1920×1200-per-eye Micro-OLED at 72/90/120 Hz, 1050 nits brightness, 5-level auto electrochromic dimming, X1S ~3 ms reprojection, Snapdragon Reality Elite 48 TOPS NPU with 12/16 GB RAM, the 4,455 mAh (34.84 Wh) Puck and USB-C DP Alt Mode video in. Inputs cover 26-joint bare hands, the Puck capacitive touchpad, 4-mic beamforming voice, Bose spatial speakers and Bluetooth gamepads.',
  },
  {
    question: 'Is Blood Aura really zero-telemetry — and how are the camera and mic treated?',
    answer:
      'The MIT source ships no analytics, crash upload, ad IDs or third-party tracking SDKs. Camera frames stay on-device for SLAM and hand tracking, and the hardware privacy LED is respected. The 4-mic array opens only while you hold a voice turn, use push-to-talk or record a 5–8 s clone; there is no always-listening upload. OpenAI requests are sent only when you start a turn, and OAuth tokens stay inside Android Keystore.',
  },
  {
    question: 'How do I contribute, report a bug, or fork Blood Aura?',
    answer:
      'The repo is github.com/nearbycoder/blood-aura under MIT — fork it, audit it and ship your own build. Run npm test for protocol, XR engine and site suites, plus cd android && ./gradlew test for Android modules. Open issues or PRs for bugs and features; high-impact areas include Blood XR world manifests, new voice tools, additive-optics accessibility, translations and battery tuning.',
  },
];

/* ── Rendering ────────────────────────────────────────────────────────────── */

export function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  })[ch]);
}

const STATUS_GLYPH = {
  yes: { glyph: '✓', label: 'Yes' },
  partial: { glyph: '◐', label: 'Partial' },
  no: { glyph: '✕', label: 'No' },
};

function renderCell(cell) {
  const meta = STATUS_GLYPH[cell.status] || STATUS_GLYPH.no;
  return `
    <span class="sx-cell" data-status="${escapeHtml(cell.status)}">
      <span class="sx-cell-mark" aria-hidden="true">${meta.glyph}</span>
      <span class="sx-cell-copy">
        <span class="sx-sr-only">${meta.label}: </span>${escapeHtml(cell.text)}
      </span>
    </span>`;
}

function renderComparison() {
  const head = COMPARISON_COLUMNS.map((col) => `
    <th scope="col" class="sx-col sx-col-${escapeHtml(col.id)}" data-col="${escapeHtml(col.id)}">
      <span class="sx-col-label">${escapeHtml(col.label)}</span>
      <span class="sx-col-tag">${escapeHtml(col.tag)}</span>
    </th>`).join('');

  const body = COMPARISON_ROWS.map((row) => `
    <tr>
      <th scope="row" class="sx-axis">${escapeHtml(row.axis)}</th>
      <td data-col="bloodAura">${renderCell(row.bloodAura)}</td>
      <td data-col="stock">${renderCell(row.stock)}</td>
      <td data-col="closed">${renderCell(row.closed)}</td>
    </tr>`).join('');

  return `
    <article class="sx-block sx-compare" id="sx-compare" aria-labelledby="sx-compare-title">
      <header class="sx-head">
        <span class="micro-label">Comparison Matrix · 10 Axes</span>
        <h2 id="sx-compare-title">Why <span class="grad-text">Blood Aura?</span></h2>
        <p class="sx-lede">How the open-source spatial OS compares with the stock Android XR launcher and closed smart-glass apps — feature by feature, with nothing hidden behind a vendor SDK.</p>
      </header>
      <div class="sx-table-wrap" role="region" aria-label="Blood Aura feature comparison matrix" tabindex="0">
        <table class="sx-table">
          <caption class="sx-sr-only">Feature comparison of Blood Aura against Stock Android XR Launcher and Closed Smart-Glass Apps across 10 axes.</caption>
          <thead><tr><th scope="col" class="sx-axis sx-axis-head">Capability</th>${head}</tr></thead>
          <tbody>${body}</tbody>
        </table>
      </div>
      <p class="sx-footnote">Comparison reflects Blood Aura v0.1.0 design targets and stock Android XR / closed-app behavior as shipped at publish time.</p>
    </article>`;
}

function renderEstimator() {
  const refreshButtons = REFRESH_RATES.map((hz) => `
    <button type="button" class="sx-seg-btn" data-refresh="${hz}" aria-pressed="${hz === DEFAULT_ESTIMATOR.refreshHz ? 'true' : 'false'}">
      <b>${hz}</b><span>Hz</span>
    </button>`).join('');

  const voiceButtons = VOICE_ACTIVITY_LEVELS.map((level) => `
    <button type="button" class="sx-seg-btn sx-voice-btn" data-voice="${escapeHtml(level.id)}" aria-pressed="${level.id === DEFAULT_ESTIMATOR.voiceActivity ? 'true' : 'false'}" title="${escapeHtml(level.blurb)}">
      <b>${escapeHtml(level.label)}</b>
    </button>`).join('');

  const ramButtons = BATTERY_SPEC.ramTiersGb.map((gb) => `
    <button type="button" class="sx-seg-btn" data-ram="${gb}" aria-pressed="${gb === DEFAULT_ESTIMATOR.ramTierGb ? 'true' : 'false'}">
      <b>${gb}</b><span>GB</span>
    </button>`).join('');

  return `
    <article class="sx-block sx-estimator" id="sx-estimator" aria-labelledby="sx-estimator-title">
      <header class="sx-head">
        <span class="micro-label">XREAL Aura · Batteries &amp; Thermals</span>
        <h2 id="sx-estimator-title">Battery &amp; thermal <span class="grad-text">estimator.</span></h2>
        <p class="sx-lede">Model your spatial workload against the Compute Puck\u2019s <strong>4,455 mAh (34.84 Wh)</strong> battery, 12/16 GB RAM and active-cooling envelope.</p>
      </header>

      <div class="sx-est-layout">
        <form class="sx-controls" id="sx-controls" aria-label="Battery estimator inputs" onsubmit="return false">
          <div class="sx-control">
            <label class="sx-control-head" for="sx-apps">
              <span>Active Floating Apps</span>
              <output id="sx-apps-out" for="sx-apps">${DEFAULT_ESTIMATOR.activeApps}</output>
            </label>
            <input type="range" id="sx-apps" class="sx-range" min="1" max="16" step="1" value="${DEFAULT_ESTIMATOR.activeApps}" />
            <div class="sx-range-scale"><span>1</span><span>8</span><span>16</span></div>
          </div>

          <div class="sx-control">
            <span class="sx-control-head" id="sx-refresh-label"><span>Refresh Rate</span><output id="sx-refresh-out">${DEFAULT_ESTIMATOR.refreshHz} Hz</output></span>
            <div class="sx-seg" role="group" aria-labelledby="sx-refresh-label">${refreshButtons}</div>
          </div>

          <div class="sx-control">
            <label class="sx-control-head" for="sx-brightness">
              <span>Micro-OLED Brightness</span>
              <output id="sx-brightness-out" for="sx-brightness">${DEFAULT_ESTIMATOR.brightnessPct}%</output>
            </label>
            <input type="range" id="sx-brightness" class="sx-range" min="20" max="100" step="1" value="${DEFAULT_ESTIMATOR.brightnessPct}" />
            <div class="sx-range-scale"><span>20%</span><span>60%</span><span>100%</span></div>
          </div>

          <div class="sx-control">
            <label class="sx-control-head" for="sx-dimming">
              <span>Electrochromic Dimming</span>
              <output id="sx-dimming-out" for="sx-dimming">Level ${DEFAULT_ESTIMATOR.dimming} · ${DIMMING_LABELS[DEFAULT_ESTIMATOR.dimming]}</output>
            </label>
            <input type="range" id="sx-dimming" class="sx-range" min="0" max="5" step="1" value="${DEFAULT_ESTIMATOR.dimming}" />
            <div class="sx-range-scale"><span>0 Clear</span><span>3</span><span>5 Blackout</span></div>
          </div>

          <div class="sx-control">
            <span class="sx-control-head" id="sx-voice-label"><span>Local NeuTTS Voice Activity</span><output id="sx-voice-out">${VOICE_ACTIVITY_LEVELS[1].blurb}</output></span>
            <div class="sx-seg sx-seg-3" role="group" aria-labelledby="sx-voice-label">${voiceButtons}</div>
          </div>

          <div class="sx-control sx-control-compact">
            <span class="sx-control-head" id="sx-ram-label"><span>Compute Puck RAM</span><output id="sx-ram-tier-out">${DEFAULT_ESTIMATOR.ramTierGb} GB</output></span>
            <div class="sx-seg" role="group" aria-labelledby="sx-ram-label">${ramButtons}</div>
          </div>
        </form>

        <div class="sx-results" id="sx-results" data-tone="warm" aria-live="polite">
          <div class="sx-runtime-card">
            <span class="sx-result-label">Estimated Mixed-Use Runtime</span>
            <strong class="sx-runtime" id="sx-runtime">—</strong>
            <div class="sx-runtime-meta">
              <span id="sx-power">— W draw</span>
              <span id="sx-usable">${BATTERY_SPEC.usableWh.toFixed(1)} Wh usable of ${BATTERY_SPEC.wh} Wh</span>
            </div>
            <div class="sx-breakdown" id="sx-breakdown"></div>
          </div>

          <div class="sx-gauge-card">
            <div class="sx-gauge-head">
              <span class="sx-result-label">Estimated RAM Usage</span>
              <output class="sx-gauge-value" id="sx-ram">—</output>
            </div>
            <div class="sx-meter" role="meter" aria-label="Estimated RAM usage" aria-valuemin="0" aria-valuemax="100" aria-valuenow="0" id="sx-ram-meter">
              <span class="sx-meter-fill sx-meter-ram" id="sx-ram-bar"></span>
            </div>
            <p class="sx-gauge-sub" id="sx-ram-sub">—</p>
          </div>

          <div class="sx-gauge-card">
            <div class="sx-gauge-head">
              <span class="sx-result-label">Thermal Headroom</span>
              <output class="sx-gauge-value" id="sx-thermal-temp">—</output>
            </div>
            <div class="sx-meter" role="meter" aria-label="Thermal headroom" aria-valuemin="0" aria-valuemax="100" aria-valuenow="0" id="sx-thermal-meter">
              <span class="sx-meter-fill sx-meter-thermal" id="sx-thermal-bar"></span>
            </div>
            <div class="sx-gauge-foot">
              <span class="sx-thermal-label" id="sx-thermal-label">—</span>
              <span class="sx-gauge-sub" id="sx-thermal-load">—</span>
            </div>
          </div>

          <p class="sx-footnote sx-est-note">Estimates use an 88% usable-capacity factor for voltage cutoff and thermal reserve. Actual runtime varies with signal strength, audio volume, ambient temperature and app mix.</p>
        </div>
      </div>
    </article>`;
}

function renderFaq() {
  const items = FAQ_ITEMS.map((item, i) => `
    <details class="sx-faq-item"${i === 0 ? ' open' : ''}>
      <summary class="sx-faq-q">
        <span class="sx-faq-no">${String(i + 1).padStart(2, '0')}</span>
        <span class="sx-faq-title">${escapeHtml(item.question)}</span>
        <span class="sx-faq-chevron" aria-hidden="true">+</span>
      </summary>
      <div class="sx-faq-a"><p>${escapeHtml(item.answer)}</p></div>
    </details>`).join('');

  return `
    <article class="sx-block sx-faq" id="sx-faq" aria-labelledby="sx-faq-title">
      <header class="sx-head">
        <span class="micro-label">Developer FAQ · 8 Answers</span>
        <h2 id="sx-faq-title">Questions, <span class="grad-text">answered.</span></h2>
        <p class="sx-lede">The practical details on compatibility, model licensing, sideloading, Blood XR worlds and contributing.</p>
      </header>
      <div class="sx-faq-list">${items}</div>
    </article>`;
}

export function buildShowcaseMarkup() {
  return `
    <div class="sx-shell">
      ${renderComparison()}
      ${renderEstimator()}
      ${renderFaq()}
    </div>`;
}

/**
 * Mount the showcase extras module into a container element.
 * @param {HTMLElement | null | undefined} containerEl
 * @returns {{ update: () => object, getState: () => object, destroy: () => void, element: HTMLElement } | null}
 */
export function mountShowcaseExtras(containerEl) {
  if (!containerEl || typeof containerEl !== 'object' || !('innerHTML' in containerEl) || typeof containerEl.querySelector !== 'function') {
    return null;
  }

  containerEl.innerHTML = buildShowcaseMarkup();

  const q = (selector) => containerEl.querySelector(selector);
  const qa = (selector) => Array.from(containerEl.querySelectorAll(selector));

  const state = { ...DEFAULT_ESTIMATOR };

  const els = {
    apps: q('#sx-apps'),
    appsOut: q('#sx-apps-out'),
    brightness: q('#sx-brightness'),
    brightnessOut: q('#sx-brightness-out'),
    dimming: q('#sx-dimming'),
    dimmingOut: q('#sx-dimming-out'),
    refreshOut: q('#sx-refresh-out'),
    voiceOut: q('#sx-voice-out'),
    ramTierOut: q('#sx-ram-tier-out'),
    results: q('#sx-results'),
    runtime: q('#sx-runtime'),
    power: q('#sx-power'),
    usable: q('#sx-usable'),
    breakdown: q('#sx-breakdown'),
    ram: q('#sx-ram'),
    ramSub: q('#sx-ram-sub'),
    ramBar: q('#sx-ram-bar'),
    ramMeter: q('#sx-ram-meter'),
    thermalTemp: q('#sx-thermal-temp'),
    thermalLabel: q('#sx-thermal-label'),
    thermalLoad: q('#sx-thermal-load'),
    thermalBar: q('#sx-thermal-bar'),
    thermalMeter: q('#sx-thermal-meter'),
  };

  function update() {
    const est = calculateBatteryEstimate(state);

    if (els.appsOut) els.appsOut.textContent = String(est.input.activeApps);
    if (els.brightnessOut) els.brightnessOut.textContent = `${est.input.brightnessPct}%`;
    if (els.dimmingOut) els.dimmingOut.textContent = `Level ${est.input.dimming} · ${DIMMING_LABELS[est.input.dimming]}`;
    if (els.refreshOut) els.refreshOut.textContent = `${est.input.refreshHz} Hz`;
    if (els.ramTierOut) els.ramTierOut.textContent = `${est.input.ramTierGb} GB`;
    if (els.voiceOut) els.voiceOut.textContent = voiceLevel(est.input.voiceActivity).blurb;

    if (els.runtime) els.runtime.textContent = est.runtimeLabel;
    if (els.power) els.power.textContent = `${est.totalW.toFixed(2)} W draw`;
    if (els.usable) els.usable.textContent = `${est.usableWh.toFixed(1)} Wh usable of ${est.batteryWh} Wh`;

    if (els.breakdown) {
      els.breakdown.innerHTML = [
        ['Base + X1S', est.breakdown.baseW],
        ['Micro-OLED', est.breakdown.displayW],
        ['Refresh', est.breakdown.refreshW],
        ['Apps', est.breakdown.appsW],
        ['Dimming', est.breakdown.dimW],
        ['Voice', est.breakdown.voiceW],
      ].map(([label, watts]) => `
        <span class="sx-breakdown-chip">
          <i>${escapeHtml(label)}</i>
          <b>${watts.toFixed(2)} W</b>
        </span>`).join('');
    }

    if (els.ram) els.ram.textContent = est.ramLabel;
    if (els.ramSub) els.ramSub.textContent = `${est.ramPct}% of ${est.ramTierGb} GB · ${est.ramTierGb === 12 ? 'base Puck config' : 'max Puck config'}`;
    if (els.ramBar) els.ramBar.style.width = `${est.ramPct}%`;
    if (els.ramMeter) {
      els.ramMeter.setAttribute('aria-valuenow', String(est.ramPct));
      els.ramMeter.setAttribute('aria-valuetext', `${est.ramLabel} (${est.ramPct}%)`);
    }

    if (els.thermalTemp) els.thermalTemp.textContent = est.thermal.tempLabel;
    if (els.thermalLabel) els.thermalLabel.textContent = est.thermal.label;
    if (els.thermalLoad) els.thermalLoad.textContent = `${est.thermal.loadW.toFixed(2)} W load · ${est.thermal.headroomLabel}`;
    if (els.thermalBar) els.thermalBar.style.width = `${est.thermal.headroomPct}%`;
    if (els.thermalMeter) {
      els.thermalMeter.setAttribute('aria-valuenow', String(est.thermal.headroomPct));
      els.thermalMeter.setAttribute('aria-valuetext', `${est.thermal.headroomPct}% headroom, ${est.thermal.tempLabel}`);
    }

    if (els.results) els.results.setAttribute('data-tone', est.thermal.tone);

    qa('[data-refresh]').forEach((btn) => {
      const active = Number(btn.dataset.refresh) === est.input.refreshHz;
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
      btn.classList.toggle('is-active', active);
    });
    qa('[data-voice]').forEach((btn) => {
      const active = btn.dataset.voice === est.input.voiceActivity;
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
      btn.classList.toggle('is-active', active);
    });
    qa('[data-ram]').forEach((btn) => {
      const active = Number(btn.dataset.ram) === est.input.ramTierGb;
      btn.setAttribute('aria-pressed', active ? 'true' : 'false');
      btn.classList.toggle('is-active', active);
    });

    return est;
  }

  const onApps = (event) => {
    state.activeApps = clamp(Math.round(Number(event.target.value) || DEFAULT_ESTIMATOR.activeApps), 1, 16);
    update();
  };
  const onBrightness = (event) => {
    state.brightnessPct = clamp(Number(event.target.value) || DEFAULT_ESTIMATOR.brightnessPct, 20, 100);
    update();
  };
  const onDimming = (event) => {
    state.dimming = clamp(Math.round(Number(event.target.value) || 0), 0, 5);
    update();
  };

  if (els.apps) els.apps.addEventListener('input', onApps);
  if (els.brightness) els.brightness.addEventListener('input', onBrightness);
  if (els.dimming) els.dimming.addEventListener('input', onDimming);

  const clickHandlers = [];
  qa('[data-refresh]').forEach((btn) => {
    const handler = () => {
      state.refreshHz = normalizeRefresh(btn.dataset.refresh);
      update();
    };
    btn.addEventListener('click', handler);
    clickHandlers.push([btn, handler]);
  });
  qa('[data-voice]').forEach((btn) => {
    const handler = () => {
      state.voiceActivity = voiceLevel(btn.dataset.voice).id;
      update();
    };
    btn.addEventListener('click', handler);
    clickHandlers.push([btn, handler]);
  });
  qa('[data-ram]').forEach((btn) => {
    const handler = () => {
      const tier = Number(btn.dataset.ram);
      state.ramTierGb = BATTERY_SPEC.ramTiersGb.includes(tier) ? tier : DEFAULT_ESTIMATOR.ramTierGb;
      update();
    };
    btn.addEventListener('click', handler);
    clickHandlers.push([btn, handler]);
  });

  update();

  return {
    element: containerEl,
    getState: () => ({ ...state }),
    update,
    destroy() {
      if (els.apps) els.apps.removeEventListener('input', onApps);
      if (els.brightness) els.brightness.removeEventListener('input', onBrightness);
      if (els.dimming) els.dimming.removeEventListener('input', onDimming);
      clickHandlers.forEach(([btn, handler]) => btn.removeEventListener('click', handler));
      containerEl.innerHTML = '';
    },
  };
}
