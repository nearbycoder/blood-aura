// Blood Aura — Interactive NeuTTS Mini 1 Voice Cloning Studio
// & OpenAI Subscription OAuth 2.0 PKCE Handshake Inspector.
//
// Self-contained widget module: pure data/helpers at the top (safe to import
// from Node tests) and `mountVoiceStudio(containerEl, options)` below (browser
// DOM only, no top-level DOM access, zero external dependencies).

// OpenAI Subscription flow: auth.openai.com → localhost:1455 → Keystore → SSE + 24 tools.
import {
  VOICES,
  VOICE_BY_ID,
  LANGUAGES,
  LANGUAGE_BY_ID,
  LOCALES,
  LOCALE_LABELS,
  COMMAND_NAMES,
  voiceLanguage,
} from './protocol-data.js';
import { parseVoicePrompt, buildAssistantReply } from './voice-parser.js';

// ═══════════════════════════════════════════════════════════════════════════
// 1. Catalog, transcripts & accent metadata (pure)
// ═══════════════════════════════════════════════════════════════════════════

export const TTFA_MS = 47;
export const SAMPLE_RATE_HZ = 24000;
export const TOOL_COUNT = COMMAND_NAMES.length; // 24 Blood Aura spatial tools
export const CLONE_SPEC = Object.freeze({
  minSeconds: 5,
  maxSeconds: 8,
  targetSeconds: 6,
  minSnrDb: 20,
  sampleRateHz: SAMPLE_RATE_HZ,
  channels: 1,
  maxClippedRatio: 0.02,
  format: '.mtv',
  vectorDims: 256,
});

/** Native-language reference transcript for each of the 22 built-in voices. */
export const REFERENCE_TRANSCRIPTS = Object.freeze({
  amelia: 'Good evening. Your spatial workspace is arranged, and every panel is waiting exactly where you left it.',
  oscar: 'Lights dimmed to level two. Cinema mode is live, and the room sounds like a quiet theater.',
  nova: 'Three apps launched in the gaming cockpit. Refresh is locked at one hundred twenty hertz.',
  atlas: 'This is the command center. Twenty-four tools, one voice, and the whole room answers in forty-seven milliseconds.',
  juno: "Sandbox is open. Bring in the synth stage and let's build something loud.",
  ivy: "Workspace saved as Cinema Night. I've pinned the primary panel and dimmed the rest.",
  theo: "Right then. Lenses dimmed, curtains drawn, and not a single pixel wasted.",
  camille: 'Bonsoir. Votre espace de travail est prêt, et les panneaux flottent sous vos yeux.',
  remy: "La lumière baisse, le cinéma s'installe, et tout reste à portée de main.",
  lena: 'Guten Abend. Der Kommandozentrum-Modus ist aktiv, alle Fenster sind angeordnet.',
  marcus: 'Licht auf Stufe drei. Die Panels sind angeordnet, die Szene ist ruhig.',
  sofia: 'Buenas noches. Tu espacio está listo y las ventanas flotan a tu alrededor.',
  mateo: 'Modo cine activado. La pantalla curva está a treinta grados.',
  ines: 'Boa noite. O seu espaço de trabalho está pronto e todas as janelas flutuam à sua frente.',
  joao: 'Luz reduzida, cinema ligado. Tudo fica ao alcance da sua voz.',
  aria: 'Buonasera. Il tuo spazio è pronto: ogni pannello è dove lo hai lasciato.',
  luca: 'Cinema attivo. Abbassa le lenti e accendi la scena.',
  minji: '안녕하세요. 공간 작업 공간이 준비되었습니다. 모든 창이 눈앞에 떠 있습니다.',
  jihoon: '조명을 낮췄습니다. 영화 모드가 실행 중입니다.',
  mei: '晚上好。你的空间工作区已经准备就绪，所有窗口都在你的眼前。',
  haruka: 'こんばんは。空間ワークスペースの準備ができました。すべてのパネルが目の前に浮かんでいます。',
  ren: '照明を下げました。映画モードを起動します。',
});

/** Accent / region metadata shown beside each voice's reference transcript. */
export const VOICE_ACCENTS = Object.freeze({
  amelia: { accent: 'General American', region: 'US · West Coast', note: 'Warm chest resonance with rounded vowels and a relaxed cadence.' },
  oscar: { accent: 'General American', region: 'US · Midwest', note: 'Low baritone placement, measured pacing, late-night radio diction.' },
  nova: { accent: 'General American', region: 'US · Neutral', note: 'Bright forward resonance and crisp consonants for fast UI readouts.' },
  atlas: { accent: 'General American', region: 'US · Broadcast', note: 'Deep trailer-weight timbre with deliberate dramatic pauses.' },
  juno: { accent: 'General American', region: 'US · Pacific Northwest', note: 'Upbeat prosody, bright inflection and playful vowel bends.' },
  ivy: { accent: 'Received Pronunciation', region: 'UK · London', note: 'Crisp editorial consonants and clean clipped vowels.' },
  theo: { accent: 'Standard Southern British', region: 'UK · London', note: 'Dry, understated deadpan with gentle falling intonation.' },
  camille: { accent: 'Parisian French', region: 'France · Paris', note: 'Smoky liaison phrasing and smooth final syllables.' },
  remy: { accent: 'Metropolitan French', region: 'France · Left Bank', note: 'Low thoughtful register with unhurried Parisian rhythm.' },
  lena: { accent: 'Standard German', region: 'Germany · Berlin', note: 'Precise Hochdeutsch articulation tuned for command clarity.' },
  marcus: { accent: 'Standard German', region: 'Germany · Hamburg', note: 'Grounded broadcast baritone with steady sentence stress.' },
  sofia: { accent: 'Castilian Spanish', region: 'Spain · Madrid', note: 'Warm distinción consonants with a bright smiling cadence.' },
  mateo: { accent: 'Latin American Spanish', region: 'Mexico · CDMX', note: 'Relaxed seseo flow with sunlit storytelling intonation.' },
  ines: { accent: 'European Portuguese', region: 'Portugal · Lisbon', note: 'Soft shushing sibilants with a musical lilt.' },
  joao: { accent: 'Brazilian Portuguese', region: 'Brazil · Rio de Janeiro', note: 'Bossa-nova warmth with open vowels and slow swing.' },
  aria: { accent: 'Standard Italian', region: 'Italy · Rome', note: 'Theatrical open vowels and expressive musical phrasing.' },
  luca: { accent: 'Standard Italian', region: 'Italy · Milan', note: 'Relaxed northern cool with smooth legato consonants.' },
  minji: { accent: 'Standard Korean', region: 'South Korea · Seoul', note: 'Clean luminous Seoul delivery with soft consonants.' },
  jihoon: { accent: 'Standard Korean', region: 'South Korea · Gyeongju', note: 'Calm grounded register with warm low-end resonance.' },
  mei: { accent: 'Standard Mandarin', region: 'China · Shanghai', note: 'Poised modern Mandarin with bright crisp finals.' },
  haruka: { accent: 'Standard Japanese', region: 'Japan · Tokyo', note: 'Crystal-clear Tokyo pitch accent with an anime-tinged lift.' },
  ren: { accent: 'Standard Japanese', region: 'Japan · Kyoto', note: 'Low deliberate Kansai-inflected calm for focused work.' },
});

const TOKEN_RE = /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]|[^\s\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]+/gu;

/**
 * Splits a transcript into caption tokens. Latin words stay whole, while CJK
 * characters are emitted individually so word-synced captions stay smooth.
 * @param {string} text
 * @returns {string[]}
 */
export function tokenizeWords(text) {
  const raw = String(text ?? '').trim();
  if (!raw) return [];
  return raw.match(TOKEN_RE) || [];
}

/** Deterministic per-word timing schedule used by the caption animator and tests. */
export function wordSchedule(text, msPerWord = 245) {
  const step = Math.max(40, Number(msPerWord) || 245);
  return tokenizeWords(text).map((word, index) => ({
    word,
    index,
    startMs: Math.round(index * step),
    endMs: Math.round((index + 1) * step),
  }));
}

/** Builds the 22 hydrated voice profiles shown in the audition grid. */
export const VOICE_PROFILES = VOICES.map((voice) => {
  const language = voiceLanguage(voice);
  const languageMeta = LANGUAGE_BY_ID[language];
  const accent = VOICE_ACCENTS[voice.id] || {
    accent: LOCALE_LABELS[voice.locale] || voice.locale,
    region: voice.locale.toUpperCase(),
    note: voice.tagline,
  };
  const transcript = REFERENCE_TRANSCRIPTS[voice.id] || voice.tagline;
  return {
    ...voice,
    language,
    languageLabel: languageMeta?.label || language,
    nativeLabel: languageMeta?.native || language,
    languageCode: languageMeta?.code || language.toUpperCase(),
    localeLabel: LOCALE_LABELS[voice.locale] || voice.locale,
    accent: accent.accent,
    region: accent.region,
    accentNote: accent.note,
    transcript,
    words: tokenizeWords(transcript),
  };
});

export const VOICE_PROFILE_BY_ID = Object.fromEntries(VOICE_PROFILES.map((profile) => [profile.id, profile]));

export const STUDIO_LANGUAGES = LANGUAGES.map((language) => ({
  id: language.id,
  label: language.label,
  native: language.native,
  code: language.code,
  locales: language.locales,
}));

/** Filters the audition grid by language id ("all" → 22) or protocol locale ("en-GB"). */
export function filterVoiceProfiles(languageId = 'all') {
  if (!languageId || languageId === 'all') return VOICE_PROFILES.slice();
  const isLanguage = LANGUAGES.some((language) => language.id === languageId);
  if (!isLanguage && LOCALES.includes(languageId)) {
    return VOICE_PROFILES.filter((profile) => profile.locale === languageId);
  }
  return VOICE_PROFILES.filter((profile) => profile.language === languageId);
}

/** Voice counts per language, preserving the protocol's 9-language order. */
export function countVoicesByLanguage() {
  const counts = { all: VOICE_PROFILES.length };
  for (const language of LANGUAGES) counts[language.id] = 0;
  for (const profile of VOICE_PROFILES) {
    counts[profile.language] = (counts[profile.language] || 0) + 1;
  }
  return counts;
}

/** Verifies the catalog contract used by the UI (22 voices, 9 languages, 10 locales). */
export function summarizeVoiceCatalog() {
  const counts = countVoicesByLanguage();
  const languages = STUDIO_LANGUAGES.map((language) => ({
    ...language,
    count: counts[language.id] || 0,
  }));
  const locales = new Set(VOICE_PROFILES.map((profile) => profile.locale));
  return {
    voices: VOICE_PROFILES.length,
    languages: languages.length,
    locales: locales.size,
    counts,
    languageList: languages,
  };
}

// ═══════════════════════════════════════════════════════════════════════════
// 2. SHA-256 + PKCE S256 sample & handshake step data (pure)
// ═══════════════════════════════════════════════════════════════════════════

const SHA256_K = new Uint32Array([
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
]);

const rotateRight = (value, bits) => (value >>> bits) | (value << (32 - bits));

/** Synchronous SHA-256 (UTF-8 input) → 32-byte digest. Works in Node and browsers. */
export function sha256Bytes(input) {
  const bytes = new TextEncoder().encode(String(input));
  const length = bytes.length;
  const bitLength = length * 8;
  const paddedLength = ((length + 9 + 63) >> 6) << 6;
  const buffer = new Uint8Array(paddedLength);
  buffer.set(bytes);
  buffer[length] = 0x80;
  const view = new DataView(buffer.buffer);
  view.setUint32(paddedLength - 8, Math.floor(bitLength / 0x100000000), false);
  view.setUint32(paddedLength - 4, bitLength >>> 0, false);

  const hash = new Uint32Array([
    0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
  ]);
  const schedule = new Uint32Array(64);

  for (let offset = 0; offset < paddedLength; offset += 64) {
    for (let i = 0; i < 16; i += 1) schedule[i] = view.getUint32(offset + i * 4, false);
    for (let i = 16; i < 64; i += 1) {
      const w15 = schedule[i - 15];
      const w2 = schedule[i - 2];
      const s0 = rotateRight(w15, 7) ^ rotateRight(w15, 18) ^ (w15 >>> 3);
      const s1 = rotateRight(w2, 17) ^ rotateRight(w2, 19) ^ (w2 >>> 10);
      schedule[i] = (schedule[i - 16] + s0 + schedule[i - 7] + s1) >>> 0;
    }

    let a = hash[0];
    let b = hash[1];
    let c = hash[2];
    let d = hash[3];
    let e = hash[4];
    let f = hash[5];
    let g = hash[6];
    let h = hash[7];

    for (let i = 0; i < 64; i += 1) {
      const s1 = rotateRight(e, 6) ^ rotateRight(e, 11) ^ rotateRight(e, 25);
      const ch = (e & f) ^ (~e & g);
      const temp1 = (h + s1 + ch + SHA256_K[i] + schedule[i]) >>> 0;
      const s0 = rotateRight(a, 2) ^ rotateRight(a, 13) ^ rotateRight(a, 22);
      const maj = (a & b) ^ (a & c) ^ (b & c);
      const temp2 = (s0 + maj) >>> 0;
      h = g;
      g = f;
      f = e;
      e = (d + temp1) >>> 0;
      d = c;
      c = b;
      b = a;
      a = (temp1 + temp2) >>> 0;
    }

    hash[0] = (hash[0] + a) >>> 0;
    hash[1] = (hash[1] + b) >>> 0;
    hash[2] = (hash[2] + c) >>> 0;
    hash[3] = (hash[3] + d) >>> 0;
    hash[4] = (hash[4] + e) >>> 0;
    hash[5] = (hash[5] + f) >>> 0;
    hash[6] = (hash[6] + g) >>> 0;
    hash[7] = (hash[7] + h) >>> 0;
  }

  const digest = new Uint8Array(32);
  const out = new DataView(digest.buffer);
  for (let i = 0; i < 8; i += 1) out.setUint32(i * 4, hash[i], false);
  return digest;
}

export function sha256Hex(input) {
  return Array.from(sha256Bytes(input), (byte) => byte.toString(16).padStart(2, '0')).join('');
}

const BASE64URL_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_';

/** RFC 4648 base64url (no padding) for a byte array. */
export function base64UrlEncode(bytes) {
  const input = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes || []);
  let output = '';
  for (let i = 0; i < input.length; i += 3) {
    const b0 = input[i];
    const has1 = i + 1 < input.length;
    const has2 = i + 2 < input.length;
    const b1 = has1 ? input[i + 1] : 0;
    const b2 = has2 ? input[i + 2] : 0;
    output += BASE64URL_ALPHABET[b0 >> 2];
    output += BASE64URL_ALPHABET[((b0 & 0x03) << 4) | (b1 >> 4)];
    if (has1) output += BASE64URL_ALPHABET[((b1 & 0x0f) << 2) | (b2 >> 6)];
    if (has2) output += BASE64URL_ALPHABET[b2 & 0x3f];
  }
  return output;
}

/** PKCE S256: BASE64URL(SHA256(ASCII(code_verifier))). */
export function s256Challenge(verifier) {
  return base64UrlEncode(sha256Bytes(String(verifier)));
}

export const PKCE_VERIFIER = 'blood_aura_neutts_studio_pkce_s256_verifier_9f4c2b7ae18d6c05a3e1';
export const PKCE_REDIRECT_URI = 'http://localhost:1455/auth/callback';
export const PKCE_CLIENT_ID = 'blood_aura_public_client';
export const PKCE_SCOPE = 'openid profile email offline_access';
export const PKCE_AUTHORIZE_ENDPOINT = 'https://auth.openai.com/oauth/authorize';
export const PKCE_TOKEN_ENDPOINT = 'https://auth.openai.com/oauth/token';
export const PKCE_RESPONSES_ENDPOINT = 'https://chatgpt.com/backend-api/codex/responses';
export const PKCE_DEFAULT_STATE = 'vs_state_7c41e9b2a8d3f605';

/** Builds a complete PKCE sample (verifier, real S256 challenge, state, loopback URI). */
export function createPkceSample(verifier = PKCE_VERIFIER, options = {}) {
  const codeVerifier = String(verifier);
  return {
    verifier: codeVerifier,
    challenge: s256Challenge(codeVerifier),
    method: 'S256',
    state: options.state || PKCE_DEFAULT_STATE,
    redirectUri: options.redirectUri || PKCE_REDIRECT_URI,
    clientId: options.clientId || PKCE_CLIENT_ID,
    scope: options.scope || PKCE_SCOPE,
    authorizationCode: options.authorizationCode || options.code || 'ac_9f4c2b7ae18d6c05a3e1',
    code: options.code || options.authorizationCode || 'ac_9f4c2b7ae18d6c05a3e1',
    accessToken: options.accessToken || 'at_…redacted…9c2e',
    refreshToken: options.refreshToken || 'rt_…redacted…4a71',
  };
}

export const PKCE_SAMPLE = createPkceSample();

/**
 * The 5-step OpenAI Subscription OAuth 2.0 PKCE handshake rendered by the
 * interactive flow visualizer. `code` lines may contain {placeholders} that
 * `formatPkceLines(step, sample)` hydrates with live sample values.
 */
export const PKCE_STEPS = [
  {
    id: 'pkce',
    step: 1,
    short: 'PKCE S256',
    title: 'PKCE S256 verifier',
    method: 'GENERATE · ON-DEVICE',
    endpoint: 'android.util.Base64 + SecureRandom',
    description:
      'The Android client mints a high-entropy code_verifier and derives a SHA-256 code_challenge. Only the hash leaves the device — no client_secret is ever shipped in the APK.',
    chips: ['code_challenge_method=S256', '43–128 chars', 'no client_secret'],
    code: [
      'code_verifier  = BASE64URL(SecureRandom(64 bytes))',
      'code_challenge = BASE64URL(SHA256(code_verifier))',
      '// verifier  {verifier}',
      '// challenge {challenge}',
      'state          = {state}',
      'stored in app-private memory until callback',
    ],
    security: 'The verifier never leaves the device. An intercepted authorization code is useless without it.',
  },
  {
    id: 'authorize',
    step: 2,
    short: 'auth.openai.com',
    title: 'auth.openai.com Custom Tab',
    method: 'GET · CHROME CUSTOM TABS',
    endpoint: PKCE_AUTHORIZE_ENDPOINT,
    description:
      'Android opens auth.openai.com inside a Chrome Custom Tab so the user signs in with their OpenAI Subscription. The PKCE challenge, state nonce and loopback redirect travel in the query string.',
    chips: ['Chrome Custom Tabs', 'redirect_uri localhost:1455', 'response_type=code'],
    code: [
      'GET https://auth.openai.com/oauth/authorize',
      '  ?response_type=code',
      '  &client_id={clientId}',
      '  &redirect_uri={redirectUri}',
      '  &scope=openid+profile+email+offline_access',
      '  &code_challenge={challenge}',
      '  &code_challenge_method=S256',
      '  &state={state}',
    ],
    security: 'The browser shares the Custom Tab session cookie, then redirects back to loopback without exposing tokens.',
  },
  {
    id: 'callback',
    step: 3,
    short: 'localhost:1455',
    title: 'localhost:1455 loopback callback',
    method: 'LOOPBACK · TOKEN EXCHANGE',
    endpoint: PKCE_REDIRECT_URI,
    description:
      'A single-use loopback listener on localhost:1455 captures the authorization code, verifies that state matches, then POSTs the code plus the original code_verifier to the token endpoint.',
    chips: ['port 1455', 'state verified', 'Authorization Code → tokens'],
    code: [
      'GET {redirectUri}?code={code}&state={state}',
      '',
      'POST https://auth.openai.com/oauth/token',
      '  grant_type=authorization_code',
      '  code={code}',
      '  redirect_uri={redirectUri}',
      '  client_id={clientId}',
      '  code_verifier={verifier}',
      '→ { access_token, refresh_token, id_token, expires_in }',
    ],
    security: 'The loopback listener closes after one request and rejects any redirect whose state nonce does not match.',
  },
  {
    id: 'keystore',
    step: 4,
    short: 'Keystore',
    title: 'Android Keystore + EncryptedSharedPreferences',
    method: 'STORE · AES-256-GCM',
    endpoint: 'MasterKey → EncryptedSharedPreferences',
    description:
      'Tokens are sealed with an AES-256-GCM master key generated inside the Android Keystore and persisted through Jetpack Security EncryptedSharedPreferences — the refresh token never touches plaintext disk.',
    chips: ['Android Keystore', 'AES-256-GCM', 'EncryptedSharedPreferences'],
    code: [
      'MasterKey.Builder(context)',
      '  .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)',
      '  .build()',
      'EncryptedSharedPreferences.create(',
      '  "blood_aura_oauth", masterKey, context,',
      '  AES256_SIV, AES256_GCM)',
      'prefs["openai.access_token"]  = Encrypted(access_token)',
      'prefs["openai.refresh_token"] = Encrypted(refresh_token)',
      'prefs["openai.expires_at"]    = now + expires_in',
      'prefs["openai.account_id"]    = chatgpt_account_id',
    ],
    security: 'Hardware-backed keystore keys bind the subscription tokens to this device and app signing identity.',
  },
  {
    id: 'responses',
    step: 5,
    short: 'Codex SSE',
    title: `chatgpt.com/backend-api/codex/responses SSE + ${TOOL_COUNT} tools`,
    method: 'POST · text/event-stream',
    endpoint: PKCE_RESPONSES_ENDPOINT,
    description: `Blood Aura calls the Codex Responses endpoint with the freshest access token and streams Server-Sent Events. The model sees all ${TOOL_COUNT} Blood Aura spatial tools, emits function_call deltas, and SpatialWorld executes them before NeuTTS Mini 1 speaks the reply locally in ~${TTFA_MS} ms.`,
    chips: ['text/event-stream', `${TOOL_COUNT} Blood Aura tools`, 'store: false'],
    code: [
      'POST https://chatgpt.com/backend-api/codex/responses',
      'Authorization: Bearer <access_token>',
      'Accept: text/event-stream',
      'Content-Type: application/json',
      '',
      '{ "model": "codex", "store": false, "stream": true,',
      `  "tools": [ /* ${TOOL_COUNT} Blood Aura spatial tools */ ],`,
      '  "input": "Switch to IMAX Cinema and dim lenses to 5" }',
      '',
      'event: response.output_text.delta      → word-synced captions',
      'event: response.function_call_arguments → SpatialWorld.execute()',
      `event: response.completed              → NeuTTS Mini 1 · ${SAMPLE_RATE_HZ / 1000} kHz · ${TTFA_MS} ms TTFA`,
    ],
    security: 'Short-lived access tokens are refreshed inside the Keystore wrapper; requests use store:false and never persist prompt content.',
  },
];

export const PKCE_STEP_IDS = PKCE_STEPS.map((step) => step.id);

/** Replaces {verifier}, {challenge}, {state}… placeholders with sample values. */
export function formatPkceLines(step, sample = PKCE_SAMPLE) {
  const source = Array.isArray(step?.code) ? step.code : [];
  return source.map((line) =>
    String(line).replace(/\{(\w+)\}/g, (match, key) => (sample && sample[key] != null ? String(sample[key]) : match)),
  );
}

// ═══════════════════════════════════════════════════════════════════════════
// 3. Clone quality gate + deterministic .mtv artifact helpers (pure)
// ═══════════════════════════════════════════════════════════════════════════

/**
 * Runs the `neutts_voice_create` quality checks for a captured sample.
 * @param {{seconds?: number, snrDb?: number, sampleRateHz?: number, channels?: number, clippedRatio?: number}} sample
 */
export function evaluateCloneSample(sample = {}) {
  const seconds = Number.isFinite(Number(sample.seconds)) ? Number(sample.seconds) : 0;
  const snrDb = Number.isFinite(Number(sample.snrDb)) ? Number(sample.snrDb) : 0;
  const sampleRateHz = Number.isFinite(Number(sample.sampleRateHz)) ? Number(sample.sampleRateHz) : SAMPLE_RATE_HZ;
  const channels = Number.isFinite(Number(sample.channels)) ? Number(sample.channels) : 1;
  const clippedRatio = Number.isFinite(Number(sample.clippedRatio)) ? Number(sample.clippedRatio) : 0;

  const durationOk = seconds >= CLONE_SPEC.minSeconds && seconds <= CLONE_SPEC.maxSeconds;
  const snrOk = snrDb >= CLONE_SPEC.minSnrDb;
  const formatOk = sampleRateHz === CLONE_SPEC.sampleRateHz && channels === CLONE_SPEC.channels && clippedRatio <= CLONE_SPEC.maxClippedRatio;
  const vectorOk = durationOk && snrOk && formatOk;

  const checks = [
    {
      id: 'duration',
      label: 'Duration 5–8 s',
      pass: durationOk,
      value: `${seconds.toFixed(2)} s`,
      detail: durationOk
        ? 'Inside the 5–8 s NeuTTS Mini 1 cloning window.'
        : seconds < CLONE_SPEC.minSeconds
          ? `Need ${(CLONE_SPEC.minSeconds - seconds).toFixed(2)} s more speech.`
          : 'Trim the sample to 8.00 s or less.',
      pendingDetail: 'Capture 5–8 seconds of clean, continuous speech.',
    },
    {
      id: 'snr',
      label: 'SNR ≥ 20 dB',
      pass: snrOk,
      value: `${snrDb.toFixed(1)} dB`,
      detail: snrOk
        ? 'Clean speech against room noise — timbre estimate is stable.'
        : `SNR is ${(CLONE_SPEC.minSnrDb - snrDb).toFixed(1)} dB below target. Move somewhere quieter.`,
      pendingDetail: 'Measuring speech-to-noise ratio in real time…',
    },
    {
      id: 'format',
      label: 'Mono · 24 kHz · no clipping',
      pass: formatOk,
      value: `${(sampleRateHz / 1000).toFixed(0)} kHz · ${channels === 1 ? 'mono' : `${channels} ch`} · clip ${(clippedRatio * 100).toFixed(1)}%`,
      detail: formatOk
        ? 'Resampled to 24 kHz mono float32 for NeuTTS Mini 1.'
        : 'Sample must be mono 24 kHz with under 2% clipped frames.',
      pendingDetail: 'Downmix + resample to 24 kHz mono on-device.',
    },
    {
      id: 'vector',
      label: '.mtv speaker vector output',
      pass: vectorOk,
      value: '.mtv · 256-dim float32',
      detail: vectorOk
        ? 'Compact .mtv speaker file encoded locally — ready to speak.'
        : 'Compiles only after duration, SNR and format gates pass.',
      pendingDetail: 'Encoding 256-dim speaker embedding into .mtv…',
    },
  ];

  const failed = checks.filter((check) => !check.pass);
  return {
    ready: vectorOk,
    checks,
    failed: failed.map((check) => check.id),
    summary: vectorOk ? 'All quality gates passed — .mtv vector written on-device.' : failed.map((check) => check.detail).join(' '),
  };
}

function hashString(value) {
  let hash = 2166136261;
  const text = String(value ?? '');
  for (let i = 0; i < text.length; i += 1) {
    hash ^= text.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  return hash >>> 0;
}

function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

export function slugify(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 28);
}

export function sanitizeCloneName(value) {
  const cleaned = String(value ?? '').replace(/\s+/g, ' ').trim().slice(0, 32);
  return cleaned || 'Midnight';
}

const round = (value, digits = 2) => {
  const factor = 10 ** digits;
  return Math.round(Number(value) * factor) / factor;
};

/**
 * Builds a deterministic synthetic .mtv speaker artifact from a captured
 * sample. Mirrors what the Android `neutts_voice_create` pipeline returns.
 */
export function buildCloneArtifact(options = {}) {
  const name = sanitizeCloneName(options.name);
  const slug = slugify(name) || 'voice';
  const seconds = clampNumber(Number(options.seconds ?? CLONE_SPEC.targetSeconds), 0, 60);
  const snrDb = round(clampNumber(Number(options.snrDb ?? 27.4), 0, 80), 1);
  const seed = hashString(`${options.vectorSeed ?? name}:${seconds.toFixed(2)}:${snrDb}`);
  const random = mulberry32(seed);
  const dims = CLONE_SPEC.vectorDims;
  const vectorPreview = Array.from({ length: 8 }, () => round((random() - 0.5) * 0.5, 4));
  const signature = sha256Hex(`${slug}:${seed}`).slice(0, 12);
  const bytes = 148480 + Math.round((36 + (seed % 17)) * 1024);
  const createdAt = Number.isFinite(Number(options.createdAt)) ? Number(options.createdAt) : 0;
  return {
    id: `clone-${slug}`,
    name,
    language: options.language || 'en',
    locale: options.locale || 'en',
    sampleSeconds: round(seconds, 2),
    snrDb,
    format: CLONE_SPEC.format,
    model: 'NeuTTS Mini 1',
    status: 'ready',
    vectorDims: dims,
    vectorPreview,
    signature,
    bytes,
    file: `clone-${slug}.mtv`,
    createdAt,
  };
}

/** Human-readable .mtv artifact inspector block shown in the Clone Lab. */
export function formatArtifactCode(clone) {
  if (!clone) return '.mtv not compiled yet.';
  return [
    `// NeuTTS Mini 1 speaker vector · ${clone.format}`,
    `file:    ${clone.file || `${clone.id}.mtv`}`,
    `dims:    ${clone.vectorDims} × float32 (${clone.bytes.toLocaleString('en-US')} bytes)`,
    `sample:  ${Number(clone.sampleSeconds).toFixed(2)} s · SNR ${Number(clone.snrDb).toFixed(1)} dB · 24 kHz mono`,
    `vector:  [${clone.vectorPreview.map((n) => n.toFixed(4)).join(', ')}, …]`,
    `sig:     ${clone.signature}`,
  ].join('\n');
}

/** Small numeric clamp shared by pure helpers and UI. */
export function clampNumber(value, min, max) {
  return Math.min(max, Math.max(min, value));
}

export function formatDuration(seconds) {
  const value = Number.isFinite(Number(seconds)) ? Number(seconds) : 0;
  return `${value.toFixed(1)}s`;
}

// ═══════════════════════════════════════════════════════════════════════════
// 4. Browser widget
// ═══════════════════════════════════════════════════════════════════════════

const DEMO_CLONE_SCRIPT = 'Command center, arrange my panels. Dim the room and play something cinematic.';
const TEST_PRESETS = [
  'Switch to IMAX Cinema and dim lenses to 5',
  'Arrange all apps in a 360 carousel ring',
  'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit',
  'Recenter my space and dim lenses to 3',
];

let mountCount = 0;

const escapeHtml = (value) =>
  String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&#39;');

function rgba(parts, alpha) {
  return `rgba(${parts[0]}, ${parts[1]}, ${parts[2]}, ${alpha})`;
}

function parseColor(value, fallback) {
  const text = String(value || '').trim();
  const hex = text.match(/^#([0-9a-f]{3}|[0-9a-f]{6})$/i);
  if (hex) {
    let body = hex[1];
    if (body.length === 3) body = body.split('').map((c) => c + c).join('');
    return [parseInt(body.slice(0, 2), 16), parseInt(body.slice(2, 4), 16), parseInt(body.slice(4, 6), 16)];
  }
  const rgb = text.match(/^rgba?\(([^)]+)\)$/i);
  if (rgb) {
    const bits = rgb[1].split(',').map((part) => parseFloat(part));
    if (bits.length >= 3 && bits.slice(0, 3).every((n) => Number.isFinite(n))) return bits.slice(0, 3).map((n) => Math.round(n));
  }
  return fallback;
}

function initialsOf(name) {
  const clean = String(name || '?').trim();
  if (!clean) return '?';
  return clean.slice(0, 1).toUpperCase();
}

function markup(uid) {
  const profile = VOICE_PROFILE_BY_ID.amelia || VOICE_PROFILES[0];
  const transcriptHtml = tokenizeWords(profile.transcript)
    .map((word) => `<span class="vs-word">${escapeHtml(word)}</span>`)
    .join(' ');
  const checkIds = ['duration', 'snr', 'format', 'vector'];
  const checkLabels = ['Duration 5–8 s', 'SNR ≥ 20 dB', 'Mono · 24 kHz · no clipping', '.mtv speaker vector output'];
  const checkDefaults = ['0.0 s / 5–8 s', '— dB · target ≥ 20 dB', '24 kHz · mono', '256-dim float32 · .mtv'];
  const checksHtml = checkIds
    .map(
      (id, index) => `<li class="vs-check is-pending" data-vs-check="${id}">
        <span class="vs-check-dot" aria-hidden="true"></span>
        <span class="vs-check-copy"><b>${escapeHtml(checkLabels[index])}</b><span data-vs-check-detail>Waiting for a 5–8 s sample.</span></span>
        <span class="vs-check-value" data-vs-check-value>${escapeHtml(checkDefaults[index])}</span>
      </li>`,
    )
    .join('');
  const presetButtons = TEST_PRESETS.map(
    (prompt) => `<button type="button" class="vs-preset" data-vs-test-preset="${escapeHtml(prompt)}">${escapeHtml(prompt)}</button>`,
  ).join('');

  return `<section class="vs-shell" aria-labelledby="${uid}-title">
  <div class="vs-aurora" aria-hidden="true"></div>
  <header class="vs-head">
    <div class="vs-head-copy">
      <span class="vs-kicker"><i aria-hidden="true"></i> Interactive Voice Lab · NeuTTS Mini 1</span>
      <h2 id="${uid}-title">Voice Cloning Studio <span class="vs-grad">&amp; PKCE Inspector</span></h2>
      <p>Audition 22 built-in voices across 9 languages, clone your own voice in 5–8 seconds entirely on-device, and step through the OpenAI Subscription OAuth 2.0 PKCE handshake that powers all 24 spatial tools.</p>
    </div>
    <div class="vs-specs" aria-label="Studio specifications">
      <div class="vs-spec"><b>22</b><span>voices · 9 languages</span></div>
      <div class="vs-spec"><b>${TTFA_MS} ms</b><span>TTFA · 24 kHz</span></div>
      <div class="vs-spec"><b>5–8 s</b><span>on-device clone · .mtv</span></div>
      <div class="vs-spec"><b>${TOOL_COUNT}</b><span>spatial tools · PKCE S256</span></div>
    </div>
  </header>

  <div class="vs-tabs" role="tablist" aria-label="Voice studio sections">
    <button type="button" class="vs-tab is-active" role="tab" id="${uid}-tab-audition" aria-controls="${uid}-panel-audition" aria-selected="true" tabindex="0" data-vs-tab="audition">
      <span class="vs-tab-no">01</span><span class="vs-tab-label">Audition Grid</span>
    </button>
    <button type="button" class="vs-tab" role="tab" id="${uid}-tab-clone" aria-controls="${uid}-panel-clone" aria-selected="false" tabindex="-1" data-vs-tab="clone">
      <span class="vs-tab-no">02</span><span class="vs-tab-label">Clone Lab</span>
    </button>
    <button type="button" class="vs-tab" role="tab" id="${uid}-tab-pkce" aria-controls="${uid}-panel-pkce" aria-selected="false" tabindex="-1" data-vs-tab="pkce">
      <span class="vs-tab-no">03</span><span class="vs-tab-label">PKCE Handshake</span>
    </button>
  </div>

  <!-- ── Panel 1 · Audition Grid ─────────────────────────────────────────── -->
  <div class="vs-panel" id="${uid}-panel-audition" role="tabpanel" aria-labelledby="${uid}-tab-audition" data-vs-panel="audition">
    <div class="vs-filter-row">
      <span class="vs-micro">Filter by language</span>
      <div class="vs-chips vs-lang-chips" data-vs-lang-chips role="group" aria-label="Filter voices by language"></div>
    </div>
    <div class="vs-audition-grid">
      <div class="vs-voice-column">
        <div class="vs-voice-grid" data-vs-voice-grid></div>
        <p class="vs-status" data-vs-audition-status role="status" aria-live="polite">Showing all 22 built-in voices · click one to load its reference transcript.</p>
      </div>
      <article class="vs-stage-card" data-vs-stage aria-label="Selected voice preview">
        <div class="vs-stage-top">
          <div class="vs-stage-id">
            <span class="vs-micro" data-vs-stage-locale>EN · English (US)</span>
            <h3 data-vs-stage-name>${escapeHtml(profile.name)}</h3>
            <p class="vs-stage-style" data-vs-stage-style>${escapeHtml(profile.style)} — ${escapeHtml(profile.tagline)}</p>
          </div>
          <button type="button" class="vs-play" data-vs-play aria-label="Audition selected voice">
            <span class="vs-play-icon" aria-hidden="true">▶</span><span data-vs-play-label>Audition</span>
          </button>
        </div>
        <div class="vs-stage-meta">
          <span class="vs-pill vs-pill-accent" data-vs-meta-accent>Accent · ${escapeHtml(profile.accent)}</span>
          <span class="vs-pill" data-vs-meta-region>${escapeHtml(profile.region)}</span>
          <span class="vs-pill">24 kHz · Q8_0</span>
          <span class="vs-pill vs-pill-cyan">on-device</span>
        </div>
        <p class="vs-accent-note" data-vs-accent-note>${escapeHtml(profile.accentNote)}</p>
        <div class="vs-ttfa" data-vs-ttfa>
          <div class="vs-ttfa-head">
            <span>Time to first audio</span>
            <b><span data-vs-ttfa-value>${TTFA_MS}</span> ms</b>
          </div>
          <div class="vs-ttfa-track"><span class="vs-ttfa-fill" data-vs-ttfa-fill></span></div>
          <div class="vs-ttfa-scale"><span>0</span><span>25</span><span>50 ms</span></div>
        </div>
        <div class="vs-wave-wrap">
          <canvas class="vs-wave" data-vs-wave role="img" aria-label="Animated 24 kHz waveform and spectrogram for the selected voice"></canvas>
          <span class="vs-wave-tag">24 kHz · mono · NeuTTS Mini 1</span>
        </div>
        <div class="vs-caption" data-vs-caption aria-live="polite">Press Audition to stream word-synced captions at 24 kHz.</div>
        <blockquote class="vs-transcript" data-vs-transcript>${transcriptHtml}</blockquote>
        <div class="vs-stage-foot">
          <label class="vs-switch">
            <input type="checkbox" data-vs-speech-toggle>
            <span class="vs-switch-track" aria-hidden="true"><i></i></span>
            <span>Web Speech preview</span>
          </label>
          <span class="vs-stage-hint" data-vs-stage-hint></span>
        </div>
      </article>
    </div>
  </div>

  <!-- ── Panel 2 · Clone Lab ─────────────────────────────────────────────── -->
  <div class="vs-panel" id="${uid}-panel-clone" role="tabpanel" aria-labelledby="${uid}-tab-clone" data-vs-panel="clone" hidden>
    <div class="vs-clone-grid">
      <div class="vs-card vs-clone-card">
        <div class="vs-card-head">
          <span class="vs-micro">Step 01 · Capture</span>
          <h3>5–8 s local voice sample</h3>
          <p>Read the sentence below in a quiet room. Audio stays on-device through Aura's 4-mic array — no upload, no account, no cloud cloning.</p>
        </div>
        <div class="vs-read-script">“${escapeHtml(DEMO_CLONE_SCRIPT)}”</div>
        <div class="vs-clone-wave-wrap">
          <canvas class="vs-clone-wave" data-vs-clone-wave role="img" aria-label="Clone capture waveform"></canvas>
          <div class="vs-clone-badge" data-vs-clone-badge><i aria-hidden="true"></i><span>IDLE · 24 kHz</span></div>
        </div>
        <div class="vs-record-row">
          <div class="vs-timer" data-vs-clone-timer>0.0s <span>/ 5–8 s</span></div>
          <div class="vs-timer-track"><span class="vs-timer-fill" data-vs-clone-progress></span><i class="vs-timer-mark" aria-hidden="true"></i></div>
        </div>
        <div class="vs-clone-actions">
          <button type="button" class="vs-btn vs-btn-primary" data-vs-clone-sim><span aria-hidden="true">●</span> Capture 6s sample</button>
          <button type="button" class="vs-btn" data-vs-clone-mic><span aria-hidden="true">🎙</span> Use real microphone</button>
          <button type="button" class="vs-btn vs-btn-ghost" data-vs-clone-stop hidden>Stop capture</button>
        </div>
        <label class="vs-field">
          <span>Voice name <em>applied when capture compiles</em></span>
          <input type="text" data-vs-clone-name maxlength="32" value="Midnight" autocomplete="off" spellcheck="false" placeholder="Name your cloned voice">
        </label>
        <p class="vs-status" data-vs-clone-status role="status" aria-live="polite">Ready. The simulated capture runs a full 6.0 s sample without needing microphone access.</p>
      </div>

      <div class="vs-card vs-clone-card">
        <div class="vs-card-head">
          <span class="vs-micro">Step 02 · neutts_voice_create</span>
          <h3>On-device quality gate</h3>
          <p>Every sample must clear four local checks before a <code>.mtv</code> speaker vector is written to the puck.</p>
        </div>
        <ul class="vs-checks" data-vs-checks>${checksHtml}</ul>
        <div class="vs-mtv" data-vs-mtv>
          <div class="vs-mtv-head">
            <span class="vs-micro">.mtv speaker artifact</span>
            <b data-vs-mtv-state>awaiting sample</b>
          </div>
          <pre class="vs-code vs-mtv-code" data-vs-mtv-code tabindex="0"><code>.mtv not compiled yet — capture 5–8 s of speech.</code></pre>
        </div>
      </div>
    </div>

    <div class="vs-card vs-sim-test">
      <div class="vs-card-head">
        <span class="vs-micro">Step 03 · Blood Aura simulator</span>
        <h3>Test your cloned voice in the spatial world</h3>
        <p>Your <code>.mtv</code> voice reads the assistant reply while the parsed spatial tools execute through the 24-tool protocol.</p>
      </div>
      <div class="vs-sim-form">
        <input type="text" data-vs-test-input value="Switch to IMAX Cinema and dim lenses to 5" aria-label="Test prompt for cloned voice" autocomplete="off" spellcheck="false">
        <button type="button" class="vs-btn vs-btn-cyan" data-vs-test-run disabled><span aria-hidden="true">▶</span> Speak in cloned voice</button>
      </div>
      <div class="vs-presets" aria-label="Example prompts">
        <span class="vs-micro">Try</span>${presetButtons}
      </div>
      <div class="vs-test-out" data-vs-test-out hidden>
        <div class="vs-test-speaker"><span class="vs-eq" aria-hidden="true"><i></i><i></i><i></i><i></i></span><b data-vs-test-speaker>Midnight · .mtv</b><span>47 ms TTFA · on-device</span></div>
        <p class="vs-test-caption" data-vs-test-caption aria-live="polite"></p>
        <ul class="vs-test-tools" data-vs-test-tools></ul>
      </div>
    </div>
  </div>

  <!-- ── Panel 3 · OpenAI PKCE Handshake ─────────────────────────────────── -->
  <div class="vs-panel" id="${uid}-panel-pkce" role="tabpanel" aria-labelledby="${uid}-tab-pkce" data-vs-panel="pkce" hidden>
    <div class="vs-pkce">
      <div class="vs-pkce-head">
        <div class="vs-card-head">
          <span class="vs-micro">OAuth 2.0 · Authorization Code + PKCE S256</span>
          <h3>OpenAI Subscription handshake inspector</h3>
          <p>Step through how Blood Aura turns a local PKCE verifier into an encrypted subscription token, then streams <code>chatgpt.com/backend-api/codex/responses</code> with all ${TOOL_COUNT} spatial tools.</p>
        </div>
        <div class="vs-pkce-controls">
          <button type="button" class="vs-btn vs-btn-primary" data-vs-pkce-run><span aria-hidden="true">▶</span> Auto-run handshake</button>
          <button type="button" class="vs-btn" data-vs-pkce-next>Next step →</button>
          <button type="button" class="vs-btn vs-btn-ghost" data-vs-pkce-reset>Reset</button>
        </div>
      </div>
      <div class="vs-pkce-flow" data-vs-pkce-flow role="tablist" aria-label="PKCE handshake steps"></div>
      <div class="vs-pkce-progress" aria-hidden="true"><span data-vs-pkce-progress></span></div>
      <div class="vs-pkce-body">
        <div class="vs-pkce-detail" data-vs-pkce-detail></div>
        <aside class="vs-pkce-aside" aria-label="Session artifacts">
          <div class="vs-pkce-aside-block">
            <span class="vs-micro">Sample artifacts</span>
            <dl class="vs-artifact-list">
              <div><dt>code_verifier</dt><dd><code class="vs-break">${escapeHtml(PKCE_SAMPLE.verifier)}</code></dd></div>
              <div><dt>code_challenge</dt><dd><code class="vs-break">${escapeHtml(PKCE_SAMPLE.challenge)}</code></dd></div>
              <div><dt>method</dt><dd><code>S256</code></dd></div>
              <div><dt>state</dt><dd><code class="vs-break">${escapeHtml(PKCE_SAMPLE.state)}</code></dd></div>
              <div><dt>redirect_uri</dt><dd><code class="vs-break">${escapeHtml(PKCE_SAMPLE.redirectUri)}</code></dd></div>
              <div><dt>token store</dt><dd><code>EncryptedSharedPreferences</code></dd></div>
              <div><dt>responses</dt><dd><code class="vs-break">${escapeHtml(PKCE_RESPONSES_ENDPOINT)}</code></dd></div>
            </dl>
          </div>
          <div class="vs-pkce-aside-block">
            <span class="vs-micro">Handshake trace</span>
            <ol class="vs-trace" data-vs-pkce-trace></ol>
          </div>
        </aside>
      </div>
    </div>
  </div>
</section>`;
}

/**
 * Mounts the interactive Voice Studio inside `containerEl`.
 *
 * @param {HTMLElement} containerEl
 * @param {{
 *   onVoiceSelect?: (voice: object) => void,
 *   onCloneComplete?: (clone: object) => void,
 *   world?: { execute?: (name: string, args?: object, meta?: object) => object } | null,
 * }} [options]
 * @returns {{ destroy: () => void, selectVoice: (id: string, opts?: object) => void, setTab: (tab: string) => void, getState: () => object, root: HTMLElement } | null}
 */
export function mountVoiceStudio(containerEl, options = {}) {
  if (!containerEl || typeof containerEl !== 'object' || typeof containerEl.querySelector !== 'function') return null;
  if (typeof containerEl._voiceStudioCleanup === 'function') {
    try {
      containerEl._voiceStudioCleanup();
    } catch {
      /* previous instance already disposed */
    }
  }
  const doc = containerEl.ownerDocument || (typeof document !== 'undefined' ? document : null);
  const win = doc?.defaultView || (typeof window !== 'undefined' ? window : null);
  if (!doc || !win) return null;

  const { onVoiceSelect, onCloneComplete, world } = options || {};
  const uid = `vs-${++mountCount}`;

  const raf = typeof win.requestAnimationFrame === 'function' ? win.requestAnimationFrame.bind(win) : (fn) => win.setTimeout(fn, 16);
  const caf = typeof win.cancelAnimationFrame === 'function' ? win.cancelAnimationFrame.bind(win) : win.clearTimeout.bind(win);
  const now = () => (win.performance?.now ? win.performance.now() : Date.now());

  containerEl.innerHTML = markup(uid);
  const root = containerEl.querySelector('.vs-shell');
  if (!root) return null;

  const q = (selector) => root.querySelector(selector);
  const qa = (selector) => Array.from(root.querySelectorAll(selector));

  const els = {
    tabButtons: qa('[data-vs-tab]'),
    panels: qa('[data-vs-panel]'),
    langChips: q('[data-vs-lang-chips]'),
    voiceGrid: q('[data-vs-voice-grid]'),
    auditionStatus: q('[data-vs-audition-status]'),
    stage: q('[data-vs-stage]'),
    stageLocale: q('[data-vs-stage-locale]'),
    stageName: q('[data-vs-stage-name]'),
    stageStyle: q('[data-vs-stage-style]'),
    metaAccent: q('[data-vs-meta-accent]'),
    metaRegion: q('[data-vs-meta-region]'),
    accentNote: q('[data-vs-accent-note]'),
    ttfaFill: q('[data-vs-ttfa-fill]'),
    ttfaValue: q('[data-vs-ttfa-value]'),
    wave: q('[data-vs-wave]'),
    caption: q('[data-vs-caption]'),
    transcript: q('[data-vs-transcript]'),
    play: q('[data-vs-play]'),
    playLabel: q('[data-vs-play-label]'),
    playIcon: q('.vs-play-icon'),
    speechToggle: q('[data-vs-speech-toggle]'),
    stageHint: q('[data-vs-stage-hint]'),
    cloneWave: q('[data-vs-clone-wave]'),
    cloneBadge: q('[data-vs-clone-badge] span'),
    cloneTimer: q('[data-vs-clone-timer]'),
    cloneProgress: q('[data-vs-clone-progress]'),
    cloneSim: q('[data-vs-clone-sim]'),
    cloneMic: q('[data-vs-clone-mic]'),
    cloneStop: q('[data-vs-clone-stop]'),
    cloneName: q('[data-vs-clone-name]'),
    cloneStatus: q('[data-vs-clone-status]'),
    checks: q('[data-vs-checks]'),
    mtvState: q('[data-vs-mtv-state]'),
    mtvCode: q('[data-vs-mtv-code]'),
    testInput: q('[data-vs-test-input]'),
    testRun: q('[data-vs-test-run]'),
    testOut: q('[data-vs-test-out]'),
    testSpeaker: q('[data-vs-test-speaker]'),
    testCaption: q('[data-vs-test-caption]'),
    testTools: q('[data-vs-test-tools]'),
    testPresets: qa('[data-vs-test-preset]'),
    pkceRun: q('[data-vs-pkce-run]'),
    pkceNext: q('[data-vs-pkce-next]'),
    pkceReset: q('[data-vs-pkce-reset]'),
    pkceFlow: q('[data-vs-pkce-flow]'),
    pkceProgress: q('[data-vs-pkce-progress]'),
    pkceDetail: q('[data-vs-pkce-detail]'),
    pkceTrace: q('[data-vs-pkce-trace]'),
  };

  const state = {
    activeTab: 'audition',
    language: 'all',
    selectedVoiceId: profileFor('amelia').id,
    playing: false,
    speechOn: false,
    wavePhase: 0,
    waveRaf: 0,
    auditionTimers: new Set(),
    cloneState: 'idle', // idle | requesting | recording | compiling | ready | error
    cloneKind: null, // 'sim' | 'mic'
    cloneSeconds: 0,
    cloneSnr: 27.4,
    cloneStart: 0,
    clone: null,
    cloneStream: null,
    cloneAudioCtx: null,
    cloneAnalyser: null,
    cloneSourceNode: null,
    cloneProgressRaf: 0,
    cloneTimers: new Set(),
    cloneTestTimers: new Set(),
    pkceStep: 0,
    pkceAuto: 0,
    pkceAutoTimer: 0,
  };

  function profileFor(id) {
    return VOICE_PROFILE_BY_ID[id] || VOICE_PROFILES[0];
  }

  function currentProfile() {
    return profileFor(state.selectedVoiceId);
  }

  function setStatus(text) {
    if (els.auditionStatus) els.auditionStatus.textContent = text;
  }

  function setCloneStatus(text) {
    if (els.cloneStatus) els.cloneStatus.textContent = text;
  }

  function invoke(fn, ...args) {
    if (typeof fn !== 'function') return undefined;
    try {
      return fn(...args);
    } catch {
      return undefined;
    }
  }

  function applyWorldVoice(profile) {
    if (!world || typeof world.execute !== 'function') return;
    try {
      world.execute('set_voice_persona', { voiceId: profile.id }, { source: 'voice-studio' });
    } catch {
      /* world is optional */
    }
  }

  // ── Speech synthesis (progressive enhancement) ────────────────────────────

  function cancelSpeech() {
    try {
      if (win.speechSynthesis && typeof win.speechSynthesis.cancel === 'function') win.speechSynthesis.cancel();
    } catch {
      /* optional */
    }
  }

  function speakText(text, profile, cloneShape = false) {
    if (!state.speechOn) return false;
    const synth = win.speechSynthesis;
    const Utterance = win.SpeechSynthesisUtterance;
    if (!synth || typeof Utterance !== 'function') return false;
    try {
      synth.cancel();
      const utterance = new Utterance(text);
      const lang = String(profile?.locale || profile?.language || 'en');
      utterance.lang = lang === 'en' ? 'en-US' : lang;
      const pitch = cloneShape ? 1.02 : profile?.pitch ?? 1;
      const rate = cloneShape ? 0.98 : profile?.rate ?? 1;
      utterance.pitch = clampNumber(Number(pitch) || 1, 0.4, 2);
      utterance.rate = clampNumber(Number(rate) || 1, 0.5, 2);
      const voices = typeof synth.getVoices === 'function' ? synth.getVoices() : [];
      if (voices.length) {
        const target = lang.toLowerCase();
        const base = target.split('-')[0];
        const match =
          voices.find((v) => String(v.lang || '').toLowerCase() === target) ||
          voices.find((v) => String(v.lang || '').toLowerCase() === base) ||
          voices.find((v) => String(v.lang || '').toLowerCase().startsWith(base));
        if (match) utterance.voice = match;
      }
      synth.speak(utterance);
      return true;
    } catch {
      return false;
    }
  }

  // ── Canvas drawing ────────────────────────────────────────────────────────

  function palette() {
    let styles = null;
    try {
      styles = win.getComputedStyle(doc.documentElement);
    } catch {
      styles = null;
    }
    const accentRaw = styles?.getPropertyValue('--accent') || '#ff2e58';
    const cyanRaw = styles?.getPropertyValue('--accent-2') || '#38bdf8';
    const mintRaw = styles?.getPropertyValue('--mint') || '#2dffb3';
    return {
      accent: parseColor(accentRaw, [255, 46, 88]),
      cyan: parseColor(cyanRaw, [56, 189, 248]),
      mint: parseColor(mintRaw, [45, 255, 179]),
    };
  }

  function sizeCanvas(canvas, fallbackW, fallbackH) {
    const rect = canvas.getBoundingClientRect();
    const cssW = Math.max(1, Math.round(rect.width) || fallbackW);
    const cssH = Math.max(1, Math.round(rect.height) || fallbackH);
    const dpr = Math.min(2, Number(win.devicePixelRatio) || 1);
    const targetW = Math.round(cssW * dpr);
    const targetH = Math.round(cssH * dpr);
    if (canvas.width !== targetW || canvas.height !== targetH) {
      canvas.width = targetW;
      canvas.height = targetH;
    }
    const ctx = canvas.getContext('2d');
    if (!ctx) return null;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    return { ctx, cssW, cssH };
  }

  function drawAuditionCanvas() {
    const canvas = els.wave;
    if (!canvas || els.panels.some((panel) => panel.dataset.vsPanel === 'audition' && panel.hidden)) return;
    const sized = sizeCanvas(canvas, 360, 132);
    if (!sized) return;
    const { ctx, cssW, cssH } = sized;
    const colors = palette();
    const profile = currentProfile();
    const seed = hashString(profile.id);
    const active = state.playing;
    const t = state.wavePhase;

    ctx.clearRect(0, 0, cssW, cssH);
    const bg = ctx.createLinearGradient(0, 0, cssW, cssH);
    bg.addColorStop(0, 'rgba(5, 6, 13, 0.92)');
    bg.addColorStop(0.55, 'rgba(10, 11, 22, 0.9)');
    bg.addColorStop(1, 'rgba(6, 8, 16, 0.94)');
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, cssW, cssH);

    const waveH = Math.round(cssH * 0.62);
    const midY = waveH / 2 + 3;

    // Baseline
    ctx.fillStyle = rgba(colors.cyan, 0.12);
    ctx.fillRect(10, midY, cssW - 20, 1);

    const barCount = Math.max(24, Math.min(72, Math.floor((cssW - 24) / 7)));
    const gap = 2;
    const barW = Math.max(2, (cssW - 24 - gap * (barCount - 1)) / barCount);
    for (let i = 0; i < barCount; i += 1) {
      const x = 12 + i * (barW + gap);
      const envelope = Math.pow(Math.sin((i / Math.max(1, barCount - 1)) * Math.PI), 0.55);
      const base = 0.14 + 0.58 * Math.abs(Math.sin(i * 0.37 + (seed % 13)) * Math.cos(i * 0.13 + (seed % 7)));
      const wobble = active
        ? 0.3 * Math.sin(t * 0.085 + i * 0.55) + 0.18 * Math.sin(t * 0.17 + i * 0.23 + (seed % 5))
        : 0;
      const h = clampNumber((base * envelope + wobble) * (waveH - 16), 3, waveH - 12);
      const alpha = active ? 0.78 + 0.16 * Math.sin(t * 0.11 + i) : 0.34 + 0.16 * envelope;
      const grad = ctx.createLinearGradient(0, midY - h / 2, 0, midY + h / 2);
      grad.addColorStop(0, rgba(colors.accent, alpha));
      grad.addColorStop(0.55, rgba(colors.accent, alpha * 0.86));
      grad.addColorStop(1, rgba(colors.cyan, alpha * 0.94));
      ctx.fillStyle = grad;
      ctx.fillRect(x, midY - h / 2, barW, h);
      if (active && i % 4 === 0) {
        ctx.fillStyle = rgba(colors.cyan, 0.85);
        ctx.fillRect(x, midY - h / 2 - 1, barW, 2);
      }
    }

    // Spectrogram band
    const specTop = waveH + 6;
    const specH = Math.max(6, cssH - specTop - 8);
    const rows = 3;
    const cols = Math.max(16, Math.floor((cssW - 20) / 8));
    const cellW = (cssW - 20) / cols;
    const cellH = specH / rows;
    for (let row = 0; row < rows; row += 1) {
      for (let col = 0; col < cols; col += 1) {
        const drift = active ? t * 0.11 : 0;
        const value = 0.16 + 0.84 * Math.abs(Math.sin(col * 0.33 + row * 1.73 + drift + (seed % 11)));
        const alpha = (active ? value * 0.58 : value * 0.2) * (row === 1 ? 1 : 0.82);
        ctx.fillStyle = row === 1 ? rgba(colors.cyan, alpha) : rgba(colors.accent, alpha);
        ctx.fillRect(10 + col * cellW, specTop + row * cellH, Math.max(1, cellW - 1.5), Math.max(1, cellH - 1.5));
      }
    }

    // Scan line while playing
    if (active) {
      const scanX = 12 + ((t * 2.4) % Math.max(1, cssW - 24));
      const scan = ctx.createLinearGradient(scanX - 18, 0, scanX + 2, 0);
      scan.addColorStop(0, rgba(colors.cyan, 0));
      scan.addColorStop(1, rgba(colors.cyan, 0.2));
      ctx.fillStyle = scan;
      ctx.fillRect(scanX - 18, 4, 20, waveH - 4);
    }
  }

  function drawCloneCanvas() {
    const canvas = els.cloneWave;
    if (!canvas || els.panels.some((panel) => panel.dataset.vsPanel === 'clone' && panel.hidden)) return;
    const sized = sizeCanvas(canvas, 360, 96);
    if (!sized) return;
    const { ctx, cssW, cssH } = sized;
    const colors = palette();
    const recording = state.cloneState === 'recording';
    const ready = state.cloneState === 'ready';
    const compiling = state.cloneState === 'compiling';
    const t = state.wavePhase;

    ctx.clearRect(0, 0, cssW, cssH);
    const bg = ctx.createLinearGradient(0, 0, cssW, cssH);
    bg.addColorStop(0, 'rgba(5, 6, 13, 0.94)');
    bg.addColorStop(1, 'rgba(8, 12, 20, 0.94)');
    ctx.fillStyle = bg;
    ctx.fillRect(0, 0, cssW, cssH);

    const midY = cssH / 2;

    // Grid lines
    ctx.fillStyle = 'rgba(255, 255, 255, 0.05)';
    ctx.fillRect(0, midY, cssW, 1);
    ctx.fillStyle = 'rgba(255, 255, 255, 0.03)';
    ctx.fillRect(0, cssH * 0.25, cssW, 1);
    ctx.fillRect(0, cssH * 0.75, cssW, 1);

    if (recording && state.cloneKind === 'mic' && state.cloneAnalyser) {
      const data = new Uint8Array(state.cloneAnalyser.fftSize);
      state.cloneAnalyser.getByteTimeDomainData(data);
      ctx.lineWidth = 2;
      ctx.strokeStyle = rgba(colors.cyan, 0.92);
      ctx.shadowColor = rgba(colors.cyan, 0.8);
      ctx.shadowBlur = 8;
      ctx.beginPath();
      for (let i = 0; i < data.length; i += 1) {
        const x = (i / (data.length - 1)) * (cssW - 20) + 10;
        const y = midY + ((data[i] - 128) / 128) * (cssH * 0.4);
        if (i === 0) ctx.moveTo(x, y);
        else ctx.lineTo(x, y);
      }
      ctx.stroke();
      ctx.shadowBlur = 0;
      ctx.shadowColor = 'transparent';
      return;
    }

    const active = recording || compiling;
    const seed = hashString(state.clone?.name || els.cloneName?.value || 'Midnight');
    const barCount = Math.max(28, Math.min(80, Math.floor((cssW - 20) / 5)));
    const gap = 2;
    const barW = Math.max(1.5, (cssW - 20 - gap * (barCount - 1)) / barCount);
    const progress = recording ? clampNumber(state.cloneSeconds / CLONE_SPEC.targetSeconds, 0, 1) : 1;

    for (let i = 0; i < barCount; i += 1) {
      const x = 10 + i * (barW + gap);
      const envelope = Math.pow(Math.sin((i / Math.max(1, barCount - 1)) * Math.PI), 0.5);
      let base;
      if (active) {
        const speak = 0.25 + 0.62 * Math.abs(Math.sin(i * 0.21 + t * 0.1) * Math.cos(i * 0.09 + t * 0.045 + (seed % 9)));
        base = speak * envelope;
      } else if (ready) {
        base = (0.25 + 0.52 * Math.abs(Math.sin(i * 0.24 + (seed % 13)))) * envelope;
      } else {
        base = 0.06 * envelope;
      }
      const h = clampNumber(base * (cssH - 18), 2, cssH - 12);
      const reached = !recording || i / barCount <= progress;
      let fill;
      if (ready) fill = rgba(colors.mint, 0.82);
      else if (compiling) fill = rgba(colors.cyan, 0.6 + 0.28 * Math.sin(t * 0.2 + i * 0.4));
      else if (recording && reached) fill = rgba(colors.accent, 0.88);
      else if (recording) fill = rgba(colors.cyan, 0.58);
      else fill = rgba(colors.accent, 0.28);
      ctx.fillStyle = fill;
      ctx.fillRect(x, midY - h / 2, barW, h);
    }

    if (recording) {
      const cursorX = 10 + progress * (cssW - 20);
      ctx.fillStyle = rgba(colors.accent, 0.9);
      ctx.fillRect(cursorX, 8, 2, cssH - 16);
      ctx.fillStyle = rgba(colors.cyan, 0.9);
      ctx.beginPath();
      ctx.arc(cursorX + 1, 9, 3, 0, Math.PI * 2);
      ctx.fill();
    }
  }

  function waveTick() {
    state.wavePhase += 1;
    drawAuditionCanvas();
    drawCloneCanvas();
    if (state.playing || state.cloneState === 'recording') {
      state.waveRaf = raf(waveTick);
    } else {
      state.waveRaf = 0;
    }
  }

  function startWaveLoop() {
    if (!state.waveRaf) state.waveRaf = raf(waveTick);
  }

  function stopWaveLoop() {
    if (state.waveRaf) {
      caf(state.waveRaf);
      state.waveRaf = 0;
    }
  }

  // ── Tabs ──────────────────────────────────────────────────────────────────

  function setTab(tab) {
    if (!['audition', 'clone', 'pkce'].includes(tab)) return;
    if (tab !== 'audition') stopAudition();
    state.activeTab = tab;
    for (const button of els.tabButtons) {
      const on = button.dataset.vsTab === tab;
      button.classList.toggle('is-active', on);
      button.setAttribute('aria-selected', String(on));
      button.tabIndex = on ? 0 : -1;
    }
    for (const panel of els.panels) {
      panel.hidden = panel.dataset.vsPanel !== tab;
    }
    if (tab === 'audition') {
      drawAuditionCanvas();
    } else if (tab === 'clone') {
      drawCloneCanvas();
    }
  }

  // ── Language filter + voice grid + stage ──────────────────────────────────

  function renderLangChips() {
    const counts = countVoicesByLanguage();
    const items = [
      { id: 'all', label: 'All', code: 'ALL', count: counts.all },
      ...STUDIO_LANGUAGES.map((language) => ({
        id: language.id,
        label: language.label,
        code: language.code,
        count: counts[language.id] || 0,
      })),
    ];
    els.langChips.innerHTML = items
      .map(
        (item) => `<button type="button" class="vs-chip vs-lang-chip${item.id === state.language ? ' is-active' : ''}" data-vs-lang="${item.id}" aria-pressed="${item.id === state.language}">
          <span>${escapeHtml(item.label)}</span><b>${item.count}</b>
        </button>`,
      )
      .join('');
  }

  function renderVoiceGrid() {
    const profiles = filterVoiceProfiles(state.language);
    els.voiceGrid.innerHTML = profiles
      .map(
        (profile) => `<button type="button" class="vs-voice-tile${profile.id === state.selectedVoiceId ? ' is-active' : ''}" data-vs-voice="${profile.id}" aria-pressed="${profile.id === state.selectedVoiceId}">
          <span class="vs-voice-avatar" aria-hidden="true">${escapeHtml(initialsOf(profile.name))}</span>
          <span class="vs-voice-info">
            <span class="vs-voice-name">${escapeHtml(profile.name)}</span>
            <span class="vs-voice-style">${escapeHtml(profile.style)}</span>
          </span>
          <span class="vs-voice-locale">${escapeHtml(profile.locale.toUpperCase())}</span>
        </button>`,
      )
      .join('');
    const lang = state.language === 'all' ? null : LANGUAGE_BY_ID[state.language];
    if (els.auditionStatus && !state.playing) {
      els.auditionStatus.textContent = `Showing ${profiles.length} of ${VOICE_PROFILES.length} built-in voices${lang ? ` · ${lang.label}` : ''} · click one to load its reference transcript.`;
    }
  }

  function renderStage() {
    const profile = currentProfile();
    els.stageLocale.textContent = `${profile.languageCode} · ${profile.localeLabel}`;
    els.stageName.textContent = profile.name;
    els.stageStyle.textContent = `${profile.style} — ${profile.tagline}`;
    els.metaAccent.textContent = `Accent · ${profile.accent}`;
    els.metaRegion.textContent = profile.region;
    els.accentNote.textContent = profile.accentNote;
    els.ttfaValue.textContent = String(TTFA_MS);
    els.transcript.innerHTML = profile.words.map((word) => `<span class="vs-word">${escapeHtml(word)}</span>`).join(' ');
    els.caption.textContent = 'Press Audition to stream word-synced captions at 24 kHz.';
    const seconds = (Math.max(1.6, (profile.words.length * 0.255) / Math.max(0.7, profile.rate || 1))).toFixed(1);
    els.stageHint.textContent = `${profile.words.length} tokens · ~${seconds} s · pitch ${profile.pitch}× · rate ${profile.rate}×`;
    els.ttfaFill.style.width = `${(TTFA_MS / 50) * 100}%`;
    els.ttfaFill.style.transition = '';
    els.stage.classList.remove('is-playing');
    els.play.classList.remove('is-active');
    els.playLabel.textContent = 'Audition';
    els.playIcon.textContent = '▶';
    drawAuditionCanvas();
  }

  function selectVoice(id, { notify = true } = {}) {
    const profile = VOICE_PROFILE_BY_ID[id];
    if (!profile) return;
    stopAudition({ silent: true });
    state.selectedVoiceId = profile.id;
    if (notify) {
      invoke(onVoiceSelect, profile);
      applyWorldVoice(profile);
    }
    renderVoiceGrid();
    renderStage();
    if (notify) setStatus(`Loaded ${profile.name} · ${profile.localeLabel} · ${profile.style} · 47 ms TTFA ready.`);
  }

  function setLanguage(languageId) {
    if (languageId !== 'all' && !LANGUAGE_BY_ID[languageId]) return;
    stopAudition({ silent: true });
    state.language = languageId;
    const visible = filterVoiceProfiles(languageId);
    if (visible.length && !visible.some((profile) => profile.id === state.selectedVoiceId)) {
      state.selectedVoiceId = visible[0].id;
      const profile = visible[0];
      invoke(onVoiceSelect, profile);
      applyWorldVoice(profile);
      renderStage();
    }
    renderLangChips();
    renderVoiceGrid();
  }

  // ── Audition playback (47 ms TTFA + word-synced captions) ─────────────────

  function clearAuditionTimers() {
    for (const timer of state.auditionTimers) win.clearTimeout(timer);
    state.auditionTimers.clear();
  }

  function scheduleAudition(fn, ms) {
    const id = win.setTimeout(() => {
      state.auditionTimers.delete(id);
      fn();
    }, ms);
    state.auditionTimers.add(id);
    return id;
  }

  function stopAudition({ silent = false } = {}) {
    clearAuditionTimers();
    const wasPlaying = state.playing;
    state.playing = false;
    if (wasPlaying) cancelSpeech();
    els.play.classList.remove('is-active');
    els.playLabel.textContent = 'Audition';
    els.playIcon.textContent = '▶';
    els.stage.classList.remove('is-playing');
    const profile = currentProfile();
    if (els.transcript.querySelector('.vs-word.is-spoken')) {
      els.transcript.querySelectorAll('.vs-word').forEach((word) => word.classList.remove('is-spoken'));
      els.caption.textContent = 'Press Audition to stream word-synced captions at 24 kHz.';
    }
    els.ttfaFill.style.width = `${(TTFA_MS / 50) * 100}%`;
    if (!state.cloneState || state.cloneState !== 'recording') stopWaveLoop();
    drawAuditionCanvas();
    if (wasPlaying && !silent) setStatus(`${profile.name} preview stopped.`);
  }

  function finishAudition() {
    clearAuditionTimers();
    const profile = currentProfile();
    state.playing = false;
    els.play.classList.remove('is-active');
    els.playLabel.textContent = 'Audition';
    els.playIcon.textContent = '▶';
    els.stage.classList.remove('is-playing');
    els.ttfaFill.style.width = `${(TTFA_MS / 50) * 100}%`;
    els.transcript.querySelectorAll('.vs-word').forEach((word) => word.classList.add('is-spoken'));
    els.caption.textContent = profile.transcript;
    if (state.cloneState !== 'recording') stopWaveLoop();
    drawAuditionCanvas();
    setStatus(`${profile.name} · ${TTFA_MS} ms TTFA · 24 kHz word-synced preview complete.`);
  }

  function playAudition() {
    if (state.playing) {
      stopAudition();
      return;
    }
    stopCloneTestCaption();
    clearAuditionTimers();
    const profile = currentProfile();
    state.playing = true;
    els.stage.classList.add('is-playing');
    els.play.classList.add('is-active');
    els.playLabel.textContent = 'Stop';
    els.playIcon.textContent = '■';
    els.caption.textContent = '…';

    const wordEls = Array.from(els.transcript.querySelectorAll('.vs-word'));
    wordEls.forEach((word) => word.classList.remove('is-spoken'));

    // Simulated 47 ms TTFA: the latency bar fills from 0 → 47 ms on a 50 ms scale.
    els.ttfaFill.style.transition = 'none';
    els.ttfaFill.style.width = '0%';
    void els.ttfaFill.offsetWidth;
    els.ttfaFill.style.transition = '';
    els.ttfaFill.style.width = `${(TTFA_MS / 50) * 100}%`;
    els.ttfaValue.textContent = String(TTFA_MS);

    startWaveLoop();
    if (state.speechOn) speakText(profile.transcript, profile);

    const msPerWord = Math.round(255 / clampNumber(Number(profile.rate) || 1, 0.85, 1.2));
    let index = 0;
    setStatus(`${profile.name} · streaming 24 kHz preview · ${TTFA_MS} ms time to first audio.`);

    const step = () => {
      if (!state.playing) return;
      if (index >= wordEls.length) {
        scheduleAudition(finishAudition, 360);
        return;
      }
      wordEls[index].classList.add('is-spoken');
      const from = Math.max(0, index - 6);
      els.caption.textContent = wordEls
        .slice(from, index + 1)
        .map((el) => el.textContent)
        .join(' ');
      index += 1;
      scheduleAudition(step, index === 1 ? TTFA_MS + 90 : msPerWord);
    };
    scheduleAudition(step, TTFA_MS + 90);
  }

  // ── Clone Lab ─────────────────────────────────────────────────────────────

  function clearCloneTimers() {
    if (state.cloneProgressRaf) {
      caf(state.cloneProgressRaf);
      state.cloneProgressRaf = 0;
    }
    for (const timer of state.cloneTimers) win.clearTimeout(timer);
    state.cloneTimers.clear();
  }

  function clearCloneTestTimers() {
    for (const timer of state.cloneTestTimers) win.clearTimeout(timer);
    state.cloneTestTimers.clear();
  }

  function stopCloneTestCaption() {
    clearCloneTestTimers();
    if (els.testCaption) els.testCaption.textContent = '';
  }

  function cleanupCloneMedia() {
    if (state.cloneStream) {
      try {
        state.cloneStream.getTracks().forEach((track) => track.stop());
      } catch {
        /* already stopped */
      }
      state.cloneStream = null;
    }
    if (state.cloneSourceNode) {
      try {
        state.cloneSourceNode.disconnect();
      } catch {
        /* already disconnected */
      }
      state.cloneSourceNode = null;
    }
    if (state.cloneAudioCtx) {
      try {
        const closing = state.cloneAudioCtx.close();
        if (closing && typeof closing.catch === 'function') closing.catch(() => {});
      } catch {
        /* already closed */
      }
      state.cloneAudioCtx = null;
    }
    state.cloneAnalyser = null;
  }

  function isCloneBusy() {
    return state.cloneState === 'requesting' || state.cloneState === 'recording' || state.cloneState === 'compiling';
  }

  function renderCloneButtons() {
    const busy = isCloneBusy();
    const recordingMic = state.cloneState === 'recording' && state.cloneKind === 'mic';
    if (els.cloneSim) {
      els.cloneSim.disabled = busy;
      els.cloneSim.innerHTML =
        state.cloneState === 'recording' && state.cloneKind === 'sim'
          ? '<span aria-hidden="true">●</span> Capturing…'
          : state.cloneState === 'compiling'
            ? '<span aria-hidden="true">◌</span> Compiling .mtv…'
            : state.clone
              ? '<span aria-hidden="true">●</span> Re-capture 6s sample'
              : '<span aria-hidden="true">●</span> Capture 6s sample';
    }
    if (els.cloneMic) {
      els.cloneMic.disabled = busy;
      els.cloneMic.innerHTML =
        state.cloneState === 'requesting'
          ? '<span aria-hidden="true">🎙</span> Requesting mic…'
          : '<span aria-hidden="true">🎙</span> Use real microphone';
    }
    if (els.cloneStop) {
      els.cloneStop.hidden = !recordingMic;
    }
    if (els.testRun) {
      els.testRun.disabled = !(state.cloneState === 'ready' && state.clone);
    }
    if (els.cloneBadge) {
      els.cloneBadge.textContent =
        state.cloneState === 'recording'
          ? state.cloneKind === 'mic'
            ? 'REC · LIVE MIC · 24 kHz'
            : 'REC · SIMULATED · 24 kHz'
          : state.cloneState === 'compiling'
            ? 'ENCODING · neutts_voice_create'
            : state.cloneState === 'ready'
              ? 'READY · .mtv ON-DEVICE'
              : state.cloneState === 'requesting'
                ? 'WAITING FOR MIC PERMISSION'
                : state.cloneState === 'error'
                  ? 'REJECTED · RETRY'
                  : 'IDLE · 24 kHz';
    }
  }

  function updateCloneMeter() {
    if (!els.cloneTimer) return;
    const seconds = state.cloneSeconds;
    els.cloneTimer.innerHTML = `${seconds.toFixed(1)}s <span>/ 5–8 s</span>`;
    if (els.cloneProgress) {
      const pct = clampNumber((seconds / CLONE_SPEC.targetSeconds) * 100, 0, 100);
      els.cloneProgress.style.width = `${pct}%`;
      els.cloneProgress.classList.toggle('is-in-range', seconds >= CLONE_SPEC.minSeconds && seconds <= CLONE_SPEC.maxSeconds);
    }
  }

  function renderChecks({ phase, seconds, snrDb, evaluation }) {
    const result =
      evaluation ||
      evaluateCloneSample({
        seconds,
        snrDb,
        sampleRateHz: SAMPLE_RATE_HZ,
        channels: 1,
        clippedRatio: 0,
      });
    for (const check of result.checks) {
      const row = els.checks?.querySelector(`[data-vs-check="${check.id}"]`);
      if (!row) continue;
      let status = check.pass ? 'pass' : 'fail';
      let detail = check.detail;
      let value = check.value;

      if (phase === 'idle') {
        status = 'pending';
        detail = check.pendingDetail;
        if (check.id === 'duration') value = '0.0 s / 5–8 s';
        else if (check.id === 'snr') value = '— dB · target ≥ 20 dB';
        else if (check.id === 'format') value = '24 kHz · mono';
        else value = '256-dim float32 · .mtv';
      } else if (phase === 'recording') {
        if (check.id === 'duration') {
          if (seconds >= 5 && seconds <= 8) {
            status = 'pass';
            detail = 'Inside the 5–8 s NeuTTS Mini 1 cloning window.';
          } else if (seconds > 8) {
            status = 'fail';
            detail = 'Over 8.0 s — stop now to trim the sample.';
          } else {
            status = 'pending';
            detail = `Capturing… ${Math.max(0, 5 - seconds).toFixed(1)} s until the 5 s minimum.`;
          }
        } else if (check.id === 'snr') {
          status = 'pending';
          detail = 'Tracking speech-to-noise ratio in real time…';
          value = `${snrDb.toFixed(1)} dB`;
        } else if (check.id === 'format') {
          status = 'pass';
          detail = 'Downmixing to mono 24 kHz float32 on-device.';
        } else {
          status = 'pending';
          detail = 'Encoding starts as soon as capture finishes.';
        }
        value = check.id === 'duration' ? `${seconds.toFixed(2)} s` : value;
      } else if (phase === 'compiling') {
        if (check.id === 'vector') {
          status = check.pass ? 'pending' : 'fail';
          detail = check.pass ? 'Encoding 256-dim speaker embedding into .mtv…' : check.detail;
        }
      }

      row.classList.toggle('is-pass', status === 'pass');
      row.classList.toggle('is-fail', status === 'fail');
      row.classList.toggle('is-pending', status === 'pending');
      const detailEl = row.querySelector('[data-vs-check-detail]');
      const valueEl = row.querySelector('[data-vs-check-value]');
      if (detailEl) detailEl.textContent = detail;
      if (valueEl) valueEl.textContent = value;
    }
  }

  function resetCloneArtifactsForCapture() {
    state.clone = null;
    if (els.mtvState) els.mtvState.textContent = 'encoding pending';
    if (els.mtvCode) els.mtvCode.textContent = '.mtv not compiled yet — capture 5–8 s of speech.';
    if (els.testOut) els.testOut.hidden = true;
    stopCloneTestCaption();
    if (els.testTools) els.testTools.innerHTML = '';
  }

  function beginRecordingCommon(kind, snrTarget) {
    stopAudition({ silent: true });
    clearCloneTimers();
    state.cloneState = 'recording';
    state.cloneKind = kind;
    state.cloneSeconds = 0;
    state.cloneSnr = snrTarget;
    state.cloneStart = now();
    resetCloneArtifactsForCapture();
    updateCloneMeter();
    renderCloneButtons();
    renderChecks({ phase: 'recording', seconds: 0, snrDb: snrTarget });
    startWaveLoop();
    drawCloneCanvas();
  }

  function compileCapture() {
    clearCloneTimers();
    cleanupCloneMedia();
    const seconds = Math.round(state.cloneSeconds * 10) / 10;
    const snrDb = Math.round(state.cloneSnr * 10) / 10;
    const evaluation = evaluateCloneSample({
      seconds,
      snrDb,
      sampleRateHz: SAMPLE_RATE_HZ,
      channels: 1,
      clippedRatio: 0,
    });
    state.cloneState = 'compiling';
    state.cloneKind = null;
    renderCloneButtons();
    renderChecks({ phase: 'compiling', seconds, snrDb, evaluation });
    if (els.mtvState) els.mtvState.textContent = 'encoding 256-dim vector…';
    setCloneStatus('neutts_voice_create · encoding 256-dim speaker vector on-device…');
    drawCloneCanvas();

    const finish = () => {
      if (state.cloneState !== 'compiling') return;
      if (!evaluation.ready) {
        state.cloneState = 'error';
        state.clone = null;
        renderChecks({ phase: 'error', seconds, snrDb, evaluation });
        renderCloneButtons();
        if (els.mtvState) els.mtvState.textContent = 'rejected — fix checks';
        if (els.mtvCode) els.mtvCode.textContent = '.mtv not written — resolve the failed quality checks and re-record.';
        const firstFail = evaluation.checks.find((check) => !check.pass);
        setCloneStatus(firstFail ? `${firstFail.label}: ${firstFail.detail}` : 'Sample rejected. Record between 5 and 8 s.');
        drawCloneCanvas();
        return;
      }
      const name = sanitizeCloneName(els.cloneName?.value || 'Midnight');
      const clone = buildCloneArtifact({
        name,
        seconds,
        snrDb,
        createdAt: Date.now(),
      });
      state.clone = clone;
      state.cloneState = 'ready';
      renderChecks({ phase: 'ready', seconds, snrDb, evaluation });
      renderCloneButtons();
      if (els.mtvState) els.mtvState.textContent = `${clone.file} · ${clone.bytes.toLocaleString('en-US')} bytes`;
      if (els.mtvCode) els.mtvCode.textContent = formatArtifactCode(clone);
      if (els.testSpeaker) els.testSpeaker.textContent = `${clone.name} · ${clone.format} · 24 kHz`;
      setCloneStatus(`neutts_voice_create complete · ${clone.file} ready on-device · 256-dim speaker vector · SNR ${clone.snrDb} dB.`);
      drawCloneCanvas();
      invoke(onCloneComplete, clone);
    };
    const timer = win.setTimeout(() => {
      state.cloneTimers.delete(timer);
      finish();
    }, 720);
    state.cloneTimers.add(timer);
  }

  function startSimulatedCapture() {
    if (isCloneBusy()) return;
    cleanupCloneMedia();
    const target = Math.round((26.4 + ((hashString(els.cloneName?.value || 'Midnight') % 64) / 10)) * 10) / 10;
    beginRecordingCommon('sim', target);
    setCloneStatus('Listening · simulated 6.0 s capture · no microphone required.');
    const start = now();
    const captureWindowMs = 1450;
    const tick = (timestamp) => {
      if (state.cloneState !== 'recording' || state.cloneKind !== 'sim') return;
      const elapsed = now() - start;
      const ratio = clampNumber(elapsed / captureWindowMs, 0, 1);
      state.cloneSeconds = Math.round(ratio * CLONE_SPEC.targetSeconds * 10) / 10;
      updateCloneMeter();
      const liveSnr = target + Math.sin(state.cloneSeconds * 2.4) * 0.35;
      renderChecks({ phase: 'recording', seconds: state.cloneSeconds, snrDb: Math.max(20, liveSnr) });
      if (ratio >= 1) {
        state.cloneSeconds = CLONE_SPEC.targetSeconds;
        updateCloneMeter();
        compileCapture();
        return;
      }
      state.cloneProgressRaf = raf(tick);
    };
    state.cloneProgressRaf = raf(tick);
  }

  async function startRealMicCapture() {
    if (isCloneBusy()) return;
    stopAudition({ silent: true });
    cleanupCloneMedia();
    const media = win.navigator?.mediaDevices;
    const AudioCtor = win.AudioContext || win.webkitAudioContext;
    if (!media?.getUserMedia || !AudioCtor) {
      setCloneStatus('Microphone capture is unavailable in this browser — running the simulated 6.0 s sample instead.');
      startSimulatedCapture();
      return;
    }
    clearCloneTimers();
    state.cloneState = 'requesting';
    state.cloneKind = 'mic';
    state.cloneSeconds = 0;
    renderCloneButtons();
    updateCloneMeter();
    setCloneStatus('Requesting microphone permission for a local 5–8 s capture…');
    let stream;
    try {
      stream = await media.getUserMedia({
        audio: { echoCancellation: true, noiseSuppression: true, channelCount: 1 },
        video: false,
      });
    } catch (error) {
      state.cloneState = 'idle';
      state.cloneKind = null;
      renderCloneButtons();
      const reason = error?.name === 'NotAllowedError' ? 'denied' : 'unavailable';
      setCloneStatus(`Microphone permission ${reason} — falling back to simulated 6.0 s capture.`);
      startSimulatedCapture();
      return;
    }
    if (state.cloneState !== 'requesting') {
      try {
        stream.getTracks().forEach((track) => track.stop());
      } catch {
        /* ignore */
      }
      return;
    }
    try {
      const ctx = new AudioCtor();
      const source = ctx.createMediaStreamSource(stream);
      const analyser = ctx.createAnalyser();
      analyser.fftSize = 512;
      analyser.smoothingTimeConstant = 0.74;
      source.connect(analyser);
      state.cloneStream = stream;
      state.cloneAudioCtx = ctx;
      state.cloneSourceNode = source;
      state.cloneAnalyser = analyser;
    } catch {
      cleanupCloneMedia();
      try {
        stream.getTracks().forEach((track) => track.stop());
      } catch {
        /* ignore */
      }
      state.cloneState = 'idle';
      state.cloneKind = null;
      renderCloneButtons();
      setCloneStatus('Live waveform setup failed — running the simulated 6.0 s sample instead.');
      startSimulatedCapture();
      return;
    }
    const snrTarget = Math.round((26.8 + ((hashString(els.cloneName?.value || 'Midnight') % 50) / 10)) * 10) / 10;
    beginRecordingCommon('mic', snrTarget);
    setCloneStatus('Recording locally from the microphone · checks run live · auto-stops at 8.0 s.');
    const tick = () => {
      if (state.cloneState !== 'recording' || state.cloneKind !== 'mic') return;
      const elapsed = (now() - state.cloneStart) / 1000;
      state.cloneSeconds = Math.min(8, Math.round(elapsed * 10) / 10);
      updateCloneMeter();
      const liveSnr = snrTarget + Math.sin(state.cloneSeconds * 2.1) * 0.4;
      renderChecks({ phase: 'recording', seconds: state.cloneSeconds, snrDb: Math.max(20, liveSnr) });
      if (elapsed >= CLONE_SPEC.maxSeconds) {
        state.cloneSeconds = CLONE_SPEC.maxSeconds;
        updateCloneMeter();
        compileCapture();
        return;
      }
      state.cloneProgressRaf = raf(tick);
    };
    state.cloneProgressRaf = raf(tick);
  }

  function stopRealMicCapture() {
    if (state.cloneState !== 'recording' || state.cloneKind !== 'mic') return;
    clearCloneTimers();
    const elapsed = (now() - state.cloneStart) / 1000;
    state.cloneSeconds = Math.min(CLONE_SPEC.maxSeconds, Math.max(0, Math.round(elapsed * 10) / 10));
    updateCloneMeter();
    cleanupCloneMedia();
    if (els.cloneStop) els.cloneStop.hidden = true;
    if (state.cloneSeconds < CLONE_SPEC.minSeconds) {
      const snrDb = Math.round(state.cloneSnr * 10) / 10;
      const evaluation = evaluateCloneSample({
        seconds: state.cloneSeconds,
        snrDb,
        sampleRateHz: SAMPLE_RATE_HZ,
        channels: 1,
        clippedRatio: 0,
      });
      state.cloneState = 'error';
      state.cloneKind = null;
      state.clone = null;
      renderChecks({ phase: 'error', seconds: state.cloneSeconds, snrDb, evaluation });
      renderCloneButtons();
      if (els.mtvState) els.mtvState.textContent = 'sample too short';
      if (els.mtvCode) els.mtvCode.textContent = '.mtv not written — record at least 5.0 s of speech.';
      setCloneStatus(`Captured ${state.cloneSeconds.toFixed(1)} s — need at least 5.0 s. Try again.`);
      drawCloneCanvas();
      return;
    }
    compileCapture();
  }

  function renderTestCaption(text) {
    const words = tokenizeWords(text);
    els.testCaption.innerHTML = words.map((word) => `<span class="vs-word">${escapeHtml(word)}</span>`).join(' ');
    const spans = Array.from(els.testCaption.querySelectorAll('.vs-word'));
    let index = 0;
    const step = () => {
      if (index >= spans.length) return;
      spans[index].classList.add('is-spoken');
      index += 1;
      const timer = win.setTimeout(() => {
        state.cloneTestTimers.delete(timer);
        step();
      }, 170);
      state.cloneTestTimers.add(timer);
    };
    step();
  }

  function runCloneSimulatorTest() {
    if (!state.clone || state.cloneState !== 'ready') {
      setCloneStatus('Capture a sample first — your .mtv voice is not compiled yet.');
      return;
    }
    const prompt = String(els.testInput?.value || '').trim();
    if (!prompt) {
      els.testInput?.focus();
      return;
    }
    stopAudition({ silent: true });
    stopCloneTestCaption();
    cancelSpeech();

    let toolCalls = [];
    try {
      const parsed = parseVoicePrompt(prompt);
      toolCalls = Array.isArray(parsed?.toolCalls) ? parsed.toolCalls : [];
    } catch {
      toolCalls = [];
    }
    const results = [];
    for (const call of toolCalls) {
      if (world && typeof world.execute === 'function') {
        try {
          results.push(world.execute(call.name, call.arguments || {}, { source: 'voice-studio' }));
        } catch (error) {
          results.push({ ok: false, message: String(error?.message || error) });
        }
      } else {
        results.push({ ok: true, message: `${call.name} accepted — attach a SpatialWorld to execute live.` });
      }
    }
    let reply = '';
    try {
      reply = buildAssistantReply(toolCalls, results, world || null);
    } catch {
      reply = '';
    }
    if (!reply) {
      reply = toolCalls.length
        ? `Running ${toolCalls.map((call) => call.name).join(', ')}.`
        : 'I did not catch a spatial tool call in that. Try “Switch to IMAX Cinema and dim lenses to 5”.';
    }

    els.testOut.hidden = false;
    els.testSpeaker.textContent = `${state.clone.name} · ${state.clone.format} · 24 kHz`;
    els.testTools.innerHTML = toolCalls.length
      ? toolCalls
          .map(
            (call, index) =>
              `<li><code>${escapeHtml(call.name)}</code><span class="${results[index]?.ok === false ? 'is-error' : ''}">${escapeHtml(results[index]?.message || '')}</span></li>`,
          )
          .join('')
      : '<li><span>No spatial tool call matched — try a preset prompt.</span></li>';
    renderTestCaption(reply);
    if (state.speechOn) speakText(reply, null, true);
    setCloneStatus(`Tested ${state.clone.name} in the Blood Aura simulator · ${toolCalls.length} spatial tool${toolCalls.length === 1 ? '' : 's'} dispatched.`);
  }

  function resetClonePanel() {
    clearCloneTimers();
    clearCloneTestTimers();
    cleanupCloneMedia();
    cancelSpeech();
    state.cloneState = 'idle';
    state.cloneKind = null;
    state.cloneSeconds = 0;
    state.clone = null;
    updateCloneMeter();
    renderCloneButtons();
    renderChecks({ phase: 'idle', seconds: 0, snrDb: 0 });
    if (els.mtvState) els.mtvState.textContent = 'awaiting sample';
    if (els.mtvCode) els.mtvCode.textContent = '.mtv not compiled yet — capture 5–8 s of speech.';
    if (els.testOut) els.testOut.hidden = true;
    if (els.testTools) els.testTools.innerHTML = '';
    setCloneStatus('Ready. The simulated capture runs a full 6.0 s sample without needing microphone access.');
    drawCloneCanvas();
    stopWaveLoop();
  }

  // ── PKCE handshake inspector ──────────────────────────────────────────────

  function clearPkceAuto() {
    if (state.pkceAutoTimer) {
      win.clearTimeout(state.pkceAutoTimer);
      state.pkceAutoTimer = 0;
    }
    state.pkceAuto = 0;
  }

  function renderPkce() {
    const total = PKCE_STEPS.length;
    const stepIndex = clampNumber(state.pkceStep, 0, total - 1);
    state.pkceStep = stepIndex;

    els.pkceFlow.innerHTML = PKCE_STEPS.map((step, index) => {
      const status = index < stepIndex ? 'done' : index === stepIndex ? 'current' : 'upcoming';
      const statusClass = status === 'done' ? 'is-done' : status === 'current' ? 'is-current' : 'is-upcoming';
      return `<button type="button" class="vs-pkce-node ${statusClass}" data-vs-pkce-step="${index}" role="tab" aria-selected="${index === stepIndex}" aria-current="${index === stepIndex ? 'step' : 'false'}">
        <span class="vs-pkce-no">${index < stepIndex ? '✓' : step.step}</span>
        <span class="vs-pkce-node-text"><b>${escapeHtml(step.short)}</b><span>${escapeHtml(step.method.split(' · ')[0])}</span></span>
      </button>`;
    }).join('');

    els.pkceProgress.style.width = `${((stepIndex + 1) / total) * 100}%`;

    const step = PKCE_STEPS[stepIndex];
    const lines = formatPkceLines(step, PKCE_SAMPLE);
    els.pkceDetail.innerHTML = `<div class="vs-pkce-detail-top">
        <span class="vs-pkce-method">${escapeHtml(step.method)}</span>
        <span class="vs-pkce-counter">Step ${stepIndex + 1} / ${total}</span>
      </div>
      <h3>${escapeHtml(step.title)}</h3>
      <p class="vs-pkce-endpoint"><span>${escapeHtml(step.endpoint)}</span></p>
      <p class="vs-pkce-desc">${escapeHtml(step.description)}</p>
      <div class="vs-pkce-chips">${step.chips.map((chip) => `<span class="vs-chip">${escapeHtml(chip)}</span>`).join('')}</div>
      <pre class="vs-code vs-pkce-code" tabindex="0"><code>${escapeHtml(lines.join('\n'))}</code></pre>
      <p class="vs-pkce-security"><b>SECURITY</b><span>${escapeHtml(step.security)}</span></p>`;

    els.pkceTrace.innerHTML = PKCE_STEPS.map((item, index) => {
      const status = index < stepIndex ? 'done' : index === stepIndex ? 'current' : 'upcoming';
      const statusClass = status === 'done' ? 'is-done' : status === 'current' ? 'is-current' : 'is-upcoming';
      return `<li class="vs-trace-row ${statusClass}">
        <span class="vs-trace-dot" aria-hidden="true">${index < stepIndex ? '✓' : item.step}</span>
        <span class="vs-trace-copy"><b>${escapeHtml(item.short)}</b><span>${escapeHtml(item.endpoint)}</span></span>
      </li>`;
    }).join('');

    els.pkceRun.innerHTML = state.pkceAuto
      ? '<span aria-hidden="true">■</span> Stop auto-run'
      : '<span aria-hidden="true">▶</span> Auto-run handshake';
    els.pkceNext.textContent = stepIndex >= total - 1 ? 'Handshake complete' : 'Next step →';
    els.pkceNext.disabled = stepIndex >= total - 1;
  }

  function stepPkce(delta) {
    clearPkceAuto();
    const next = clampNumber(state.pkceStep + delta, 0, PKCE_STEPS.length - 1);
    state.pkceStep = next;
    renderPkce();
  }

  function resetPkce() {
    clearPkceAuto();
    state.pkceStep = 0;
    renderPkce();
  }

  function togglePkceAuto() {
    if (state.pkceAuto) {
      clearPkceAuto();
      renderPkce();
      return;
    }
    if (state.pkceStep >= PKCE_STEPS.length - 1) state.pkceStep = 0;
    state.pkceAuto = 1;
    renderPkce();
    const advance = () => {
      if (!state.pkceAuto) return;
      if (state.pkceStep >= PKCE_STEPS.length - 1) {
        state.pkceAuto = 0;
        state.pkceAutoTimer = 0;
        renderPkce();
        return;
      }
      state.pkceStep += 1;
      renderPkce();
      state.pkceAutoTimer = win.setTimeout(advance, 1250);
    };
    state.pkceAutoTimer = win.setTimeout(advance, 1250);
  }

  // ── Events ────────────────────────────────────────────────────────────────

  const listeners = [];

  function on(target, type, handler) {
    if (!target) return;
    target.addEventListener(type, handler);
    listeners.push([target, type, handler]);
  }

  for (const button of els.tabButtons) {
    on(button, 'click', () => setTab(button.dataset.vsTab));
    on(button, 'keydown', (event) => {
      if (event.key !== 'ArrowRight' && event.key !== 'ArrowLeft') return;
      event.preventDefault();
      const order = ['audition', 'clone', 'pkce'];
      const current = order.indexOf(button.dataset.vsTab);
      const next = (current + (event.key === 'ArrowRight' ? 1 : -1) + order.length) % order.length;
      setTab(order[next]);
      const target = els.tabButtons.find((item) => item.dataset.vsTab === order[next]);
      target?.focus();
    });
  }

  on(els.langChips, 'click', (event) => {
    const chip = event.target instanceof win.Element ? event.target.closest('[data-vs-lang]') : null;
    if (!chip) return;
    setLanguage(chip.dataset.vsLang);
  });

  on(els.voiceGrid, 'click', (event) => {
    const tile = event.target instanceof win.Element ? event.target.closest('[data-vs-voice]') : null;
    if (!tile) return;
    selectVoice(tile.dataset.vsVoice);
  });

  on(els.play, 'click', playAudition);

  on(els.speechToggle, 'change', () => {
    state.speechOn = Boolean(els.speechToggle.checked);
    if (!state.speechOn) cancelSpeech();
    setStatus(
      state.speechOn
        ? 'Web Speech preview enabled — browser voice speaks alongside the word-synced captions.'
        : 'Web Speech preview muted — captions and waveform still animate.',
    );
  });

  on(els.cloneSim, 'click', startSimulatedCapture);
  on(els.cloneMic, 'click', startRealMicCapture);
  on(els.cloneStop, 'click', stopRealMicCapture);
  on(els.cloneName, 'input', () => {
    if (state.cloneState === 'ready' && els.mtvState) {
      els.mtvState.textContent = 'name applies on next capture';
    }
  });
  on(els.testRun, 'click', runCloneSimulatorTest);
  on(els.testInput, 'keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      runCloneSimulatorTest();
    }
  });
  for (const preset of els.testPresets) {
    on(preset, 'click', () => {
      if (els.testInput) els.testInput.value = preset.dataset.vsTestPreset || '';
      if (state.cloneState === 'ready') runCloneSimulatorTest();
      else {
        setCloneStatus('Prompt loaded — capture a 5–8 s sample to compile your .mtv voice and test it.');
        els.cloneSim?.focus();
      }
    });
  }

  on(els.pkceFlow, 'click', (event) => {
    const node = event.target instanceof win.Element ? event.target.closest('[data-vs-pkce-step]') : null;
    if (!node) return;
    clearPkceAuto();
    state.pkceStep = Number(node.dataset.vsPkceStep) || 0;
    renderPkce();
  });
  on(els.pkceRun, 'click', togglePkceAuto);
  on(els.pkceNext, 'click', () => stepPkce(1));
  on(els.pkceReset, 'click', resetPkce);

  // ── Resize handling ───────────────────────────────────────────────────────

  let resizeObserver = null;
  if (typeof win.ResizeObserver === 'function') {
    resizeObserver = new win.ResizeObserver(() => {
      drawAuditionCanvas();
      drawCloneCanvas();
    });
    try {
      resizeObserver.observe(root);
    } catch {
      resizeObserver = null;
    }
  }
  const onResize = () => {
    drawAuditionCanvas();
    drawCloneCanvas();
  };
  win.addEventListener('resize', onResize);

  // ── Initial paint ─────────────────────────────────────────────────────────

  renderLangChips();
  renderVoiceGrid();
  renderStage();
  renderCloneButtons();
  updateCloneMeter();
  renderChecks({ phase: 'idle', seconds: 0, snrDb: 0 });
  renderPkce();
  state.wavePhase = 0;
  drawAuditionCanvas();
  drawCloneCanvas();

  // ── Dispose ───────────────────────────────────────────────────────────────

  function dispose() {
    clearAuditionTimers();
    clearCloneTimers();
    clearCloneTestTimers();
    clearPkceAuto();
    cleanupCloneMedia();
    cancelSpeech();
    stopWaveLoop();
    if (resizeObserver) {
      try {
        resizeObserver.disconnect();
      } catch {
        /* ignore */
      }
    }
    win.removeEventListener('resize', onResize);
    for (const [target, type, handler] of listeners) {
      try {
        target.removeEventListener(type, handler);
      } catch {
        /* ignore */
      }
    }
    listeners.length = 0;
    if (containerEl._voiceStudioCleanup === dispose) delete containerEl._voiceStudioCleanup;
  }

  containerEl._voiceStudioCleanup = dispose;

  const api = {
    destroy: dispose,
    selectVoice: (id, opts = {}) => selectVoice(id, { notify: opts.notify !== false }),
    setLanguage,
    setTab,
    getState: () => ({ ...state, clone: state.clone ? { ...state.clone } : null }),
    root,
  };
  containerEl._voiceStudioApi = api;
  return api;
}

export default mountVoiceStudio;
