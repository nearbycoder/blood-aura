// Blood Aura — Agent 13: Interactive NeuTTS Mini 1 Voice Studio tests.
// Covers: JS syntax, exported helpers, 22 voices / 9 languages catalog,
// clone quality gate + .mtv artifact, OpenAI PKCE step data with real S256
// verification, and CSS file validity / token hygiene / responsive rules.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { VOICES, LANGUAGES, LOCALES, COMMAND_NAMES } from '../site/js/protocol-data.js';
import {
  TTFA_MS,
  SAMPLE_RATE_HZ,
  TOOL_COUNT,
  CLONE_SPEC,
  REFERENCE_TRANSCRIPTS,
  VOICE_ACCENTS,
  VOICE_PROFILES,
  VOICE_PROFILE_BY_ID,
  STUDIO_LANGUAGES,
  filterVoiceProfiles,
  countVoicesByLanguage,
  summarizeVoiceCatalog,
  tokenizeWords,
  wordSchedule,
  sha256Bytes,
  sha256Hex,
  base64UrlEncode,
  s256Challenge,
  PKCE_VERIFIER,
  PKCE_REDIRECT_URI,
  PKCE_SAMPLE,
  PKCE_STEPS,
  PKCE_STEP_IDS,
  createPkceSample,
  formatPkceLines,
  evaluateCloneSample,
  buildCloneArtifact,
  formatArtifactCode,
  sanitizeCloneName,
  slugify,
  clampNumber,
  formatDuration,
  mountVoiceStudio,
} from '../site/js/voice-studio.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'voice-studio.js');
const CSS_PATH = join(ROOT, 'site', 'styles', 'voice-studio.css');
const TOKENS_PATH = join(ROOT, 'site', 'styles', 'tokens.css');
const TEST_PATH = join(ROOT, 'tests', 'voice-studio.test.mjs');

const jsSource = readFileSync(JS_PATH, 'utf8');
const cssSource = readFileSync(CSS_PATH, 'utf8');
const tokensSource = readFileSync(TOKENS_PATH, 'utf8');

// ═══════════════════════════════════════════════════════════════════════════
// 1. File ownership & JS syntax
// ═══════════════════════════════════════════════════════════════════════════

test('all three owned files exist and are substantive', () => {
  for (const file of [JS_PATH, CSS_PATH, TEST_PATH]) {
    assert.ok(existsSync(file), `missing ${file}`);
    assert.ok(statSync(file).size > 1000, `${file} is unexpectedly small`);
  }
  assert.ok(jsSource.length > 20000, 'voice-studio.js should contain the full widget');
  assert.ok(cssSource.length > 8000, 'voice-studio.css should contain full styling');
});

test('voice-studio.js passes node --check syntax validation', () => {
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || result.stdout);
});

test('module imports in Node without a DOM and has no top-level DOM access', () => {
  assert.equal(typeof globalThis.document, 'undefined');
  assert.equal(typeof globalThis.window, 'undefined');
  assert.match(jsSource, /export function mountVoiceStudio\(/);
  assert.match(jsSource, /export default mountVoiceStudio/);
});

test('mountVoiceStudio is defensive about missing/invalid containers', () => {
  assert.equal(typeof mountVoiceStudio, 'function');
  assert.equal(mountVoiceStudio(null), null);
  assert.equal(mountVoiceStudio(undefined), null);
  assert.equal(mountVoiceStudio({}), null);
  assert.equal(mountVoiceStudio('not-an-element'), null);
});

test('source references all protocol integration markers', () => {
  for (const marker of [
    'NeuTTS Mini 1',
    '47 ms',
    '47',
    '24 kHz',
    '5–8 s',
    '.mtv',
    'neutts_voice_create',
    'auth.openai.com',
    'localhost:1455',
    'EncryptedSharedPreferences',
    'chatgpt.com/backend-api/codex/responses',
    'PKCE',
    'S256',
    '24 tools',
    '22',
    '9 languages',
    'Web Speech',
    'getUserMedia',
    'set_voice_persona',
  ]) {
    assert.ok(jsSource.includes(marker), `voice-studio.js should mention "${marker}"`);
  }
  assert.equal(TTFA_MS, 47);
  assert.equal(SAMPLE_RATE_HZ, 24000);
  assert.equal(TOOL_COUNT, 24);
  assert.equal(COMMAND_NAMES.length, 24);
});

// ═══════════════════════════════════════════════════════════════════════════
// 2. 22 voices / 9 languages coverage
// ═══════════════════════════════════════════════════════════════════════════

test('all 22 built-in voices are hydrated into profiles', () => {
  assert.equal(VOICES.length, 22);
  assert.equal(VOICE_PROFILES.length, 22);
  const ids = new Set(VOICE_PROFILES.map((profile) => profile.id));
  assert.equal(ids.size, 22, 'voice ids must be unique');
  for (const voice of VOICES) {
    const profile = VOICE_PROFILE_BY_ID[voice.id];
    assert.ok(profile, `missing profile for ${voice.id}`);
    assert.equal(profile.name, voice.name);
    assert.equal(profile.locale, voice.locale);
    assert.equal(profile.style, voice.style);
  }
});

test('reference transcripts and accent metadata cover all 22 voices', () => {
  assert.deepEqual(Object.keys(REFERENCE_TRANSCRIPTS).sort(), VOICES.map((v) => v.id).sort());
  assert.deepEqual(Object.keys(VOICE_ACCENTS).sort(), VOICES.map((v) => v.id).sort());
  for (const voice of VOICES) {
    const profile = VOICE_PROFILE_BY_ID[voice.id];
    const transcript = REFERENCE_TRANSCRIPTS[voice.id];
    assert.equal(typeof transcript, 'string');
    assert.ok(transcript.trim().length >= 20, `${voice.id} transcript is too short`);
    assert.equal(profile.transcript, transcript);
    assert.ok(profile.words.length >= 4, `${voice.id} should tokenize into at least 4 tokens`);
    assert.equal(profile.words.join(' ').replace(/\s+/g, ''), transcript.replace(/\s+/g, ''), `${voice.id} transcript words must reassemble`);
    assert.ok(profile.accent.length >= 3);
    assert.ok(profile.accentNote.length >= 12);
    assert.ok(profile.region.length >= 3);
    assert.ok(LOCALES.includes(profile.locale), `${voice.id} locale must be in protocol LOCALES`);
  }
  assert.match(REFERENCE_TRANSCRIPTS.minji, /[\uAC00-\uD7A3]/);
  assert.match(REFERENCE_TRANSCRIPTS.jihoon, /[\uAC00-\uD7A3]/);
  assert.match(REFERENCE_TRANSCRIPTS.mei, /[\u4E00-\u9FFF]/);
  assert.match(REFERENCE_TRANSCRIPTS.haruka, /[\u3040-\u30FF]/);
  assert.match(REFERENCE_TRANSCRIPTS.ren, /[\u4E00-\u9FFF]/);
  assert.match(REFERENCE_TRANSCRIPTS.camille, /prêt/);
  assert.match(REFERENCE_TRANSCRIPTS.lena, /Kommandozentrum/);
});

test('all 9 languages are represented across 10 locales', () => {
  assert.equal(LANGUAGES.length, 9);
  assert.equal(STUDIO_LANGUAGES.length, 9);
  const summary = summarizeVoiceCatalog();
  assert.equal(summary.voices, 22);
  assert.equal(summary.languages, 9);
  assert.equal(summary.locales, 10);

  const counts = countVoicesByLanguage();
  assert.equal(counts.all, 22);
  assert.equal(counts.en, 7, 'English includes 5 US + 2 UK voices');
  assert.equal(counts.fr, 2);
  assert.equal(counts.de, 2);
  assert.equal(counts.es, 2);
  assert.equal(counts.pt, 2);
  assert.equal(counts.it, 2);
  assert.equal(counts.ko, 2);
  assert.equal(counts.zh, 1);
  assert.equal(counts.ja, 2);
  const sum = STUDIO_LANGUAGES.reduce((total, language) => total + counts[language.id], 0);
  assert.equal(sum, 22, 'language counts must sum to 22 voices');
  for (const language of LANGUAGES) {
    assert.ok(counts[language.id] >= 1, `${language.label} needs at least one voice`);
    assert.ok(filterVoiceProfiles(language.id).length >= 1);
    for (const profile of filterVoiceProfiles(language.id)) {
      assert.equal(profile.language, language.id);
      assert.equal(profile.languageCode, language.code);
    }
  }
});

test('voice filters partition the catalog correctly', () => {
  assert.equal(filterVoiceProfiles().length, 22);
  assert.equal(filterVoiceProfiles('all').length, 22);
  assert.equal(filterVoiceProfiles('en').length, 7);
  assert.equal(filterVoiceProfiles('en').filter((p) => p.locale === 'en-GB').length, 2);
  assert.equal(filterVoiceProfiles('ja').length, 2);
  assert.equal(filterVoiceProfiles('zh').length, 1);
  assert.equal(filterVoiceProfiles('zh')[0].id, 'mei');
  assert.deepEqual(
    filterVoiceProfiles('en-GB').map((p) => p.id),
    ['ivy', 'theo'],
    'locale-specific filtering works via voiceLanguage',
  );
  assert.deepEqual(filterVoiceProfiles('unknown-language'), []);
  assert.equal(new Set(Object.values(countVoicesByLanguage()).slice(1)).size > 0, true);
});

test('tokenizeWords keeps Latin words whole and splits CJK into characters', () => {
  assert.deepEqual(tokenizeWords('Good evening. Your workspace is ready.'), ['Good', 'evening.', 'Your', 'workspace', 'is', 'ready.']);
  const zh = tokenizeWords('晚上好。空间工作区已经就绪。');
  assert.ok(zh.length >= 10, 'Chinese should be split per character');
  assert.equal(zh.join(''), '晚上好。空间工作区已经就绪。');
  const ja = tokenizeWords('こんばんは。空間ワークスペース。');
  assert.ok(ja.length >= 10);
  assert.equal(ja.join(''), 'こんばんは。空間ワークスペース。');
  assert.deepEqual(tokenizeWords(''), []);
  assert.deepEqual(tokenizeWords('   '), []);
  assert.deepEqual(tokenizeWords(null), []);
});

test('wordSchedule produces monotonic deterministic caption timings', () => {
  const schedule = wordSchedule('one two three', 200);
  assert.equal(schedule.length, 3);
  assert.deepEqual(schedule[0], { word: 'one', index: 0, startMs: 0, endMs: 200 });
  assert.equal(schedule[1].startMs, 200);
  assert.equal(schedule[2].endMs, 600);
  for (let i = 1; i < schedule.length; i += 1) {
    assert.ok(schedule[i].startMs > schedule[i - 1].startMs);
  }
  assert.deepEqual(wordSchedule(''), []);
  assert.equal(wordSchedule('a b', 10)[1].endMs > 40, true, 'minimum step is enforced');
});

// ═══════════════════════════════════════════════════════════════════════════
// 3. Clone Lab quality gate & .mtv artifacts
// ═══════════════════════════════════════════════════════════════════════════

test('CLONE_SPEC encodes the 5–8 s on-device .mtv requirements', () => {
  assert.equal(CLONE_SPEC.minSeconds, 5);
  assert.equal(CLONE_SPEC.maxSeconds, 8);
  assert.equal(CLONE_SPEC.targetSeconds, 6);
  assert.equal(CLONE_SPEC.minSnrDb, 20);
  assert.equal(CLONE_SPEC.sampleRateHz, 24000);
  assert.equal(CLONE_SPEC.format, '.mtv');
  assert.equal(CLONE_SPEC.vectorDims, 256);
});

test('evaluateCloneSample accepts only 5–8 s clean 24 kHz mono samples', () => {
  const good = evaluateCloneSample({ seconds: 6, snrDb: 27.4 });
  assert.equal(good.ready, true);
  assert.equal(good.failed.length, 0);
  assert.deepEqual(good.checks.map((c) => c.id), ['duration', 'snr', 'format', 'vector']);
  assert.ok(good.checks.every((check) => check.pass));

  // Inclusive boundaries
  assert.equal(evaluateCloneSample({ seconds: 5, snrDb: 20 }).ready, true);
  assert.equal(evaluateCloneSample({ seconds: 8, snrDb: 20 }).ready, true);

  // Duration failures
  const tooShort = evaluateCloneSample({ seconds: 4.2, snrDb: 28 });
  assert.equal(tooShort.ready, false);
  assert.deepEqual(tooShort.failed, ['duration', 'vector']);
  assert.match(tooShort.summary, /0\.80 s more speech/);
  const tooLong = evaluateCloneSample({ seconds: 8.5, snrDb: 28 });
  assert.equal(tooLong.ready, false);
  assert.deepEqual(tooLong.failed, ['duration', 'vector']);

  // SNR failure
  const noisy = evaluateCloneSample({ seconds: 6, snrDb: 12.5 });
  assert.equal(noisy.ready, false);
  assert.deepEqual(noisy.failed, ['snr', 'vector']);

  // Format failures
  const wrongRate = evaluateCloneSample({ seconds: 6, snrDb: 28, sampleRateHz: 44100 });
  assert.equal(wrongRate.ready, false);
  assert.deepEqual(wrongRate.failed, ['format', 'vector']);
  const stereo = evaluateCloneSample({ seconds: 6, snrDb: 28, channels: 2 });
  assert.equal(stereo.ready, false);
  const clipped = evaluateCloneSample({ seconds: 6, snrDb: 28, clippedRatio: 0.12 });
  assert.equal(clipped.ready, false);

  // Empty defaults never pass
  const empty = evaluateCloneSample();
  assert.equal(empty.ready, false);
  assert.equal(empty.checks.find((check) => check.id === 'duration').pass, false);
  assert.equal(empty.checks.find((check) => check.id === 'snr').pass, false);
  assert.equal(empty.checks.find((check) => check.id === 'vector').pass, false);
});

test('buildCloneArtifact is deterministic and produces a valid .mtv descriptor', () => {
  const a = buildCloneArtifact({ name: 'Midnight', seconds: 6, snrDb: 27.4 });
  const b = buildCloneArtifact({ name: 'Midnight', seconds: 6, snrDb: 27.4 });
  const c = buildCloneArtifact({ name: 'Midnight', seconds: 6, snrDb: 27.4, createdAt: 1700000000000 });
  assert.deepEqual(a, b, 'same inputs must produce the same artifact');
  assert.equal(c.createdAt, 1700000000000);

  assert.equal(a.id, 'clone-midnight');
  assert.equal(a.name, 'Midnight');
  assert.equal(a.format, '.mtv');
  assert.equal(a.file, 'clone-midnight.mtv');
  assert.equal(a.model, 'NeuTTS Mini 1');
  assert.equal(a.status, 'ready');
  assert.equal(a.vectorDims, 256);
  assert.equal(a.sampleSeconds, 6);
  assert.equal(a.snrDb, 27.4);
  assert.equal(a.vectorPreview.length, 8);
  assert.ok(a.vectorPreview.every((n) => typeof n === 'number' && n >= -0.25 && n <= 0.25));
  assert.match(a.signature, /^[0-9a-f]{12}$/);
  assert.ok(a.bytes > 140000 && a.bytes < 220000);
  assert.notEqual(a.signature, buildCloneArtifact({ name: 'Midnight', seconds: 6, snrDb: 31 }).signature);
  assert.notEqual(a.signature, buildCloneArtifact({ name: 'Ember', seconds: 6, snrDb: 27.4 }).signature);
});

test('clone name sanitization, slugify and artifact formatting behave safely', () => {
  assert.equal(sanitizeCloneName('  Midnight   Runner  '), 'Midnight Runner');
  assert.equal(sanitizeCloneName(''), 'Midnight');
  assert.equal(sanitizeCloneName('   '), 'Midnight');
  assert.equal(sanitizeCloneName('x'.repeat(50)).length, 32);
  assert.equal(slugify('Renée  Lune!'), 'renee-lune');
  assert.equal(slugify('<script>'), 'script');
  assert.equal(slugify(''), '');
  assert.equal(formatDuration(6), '6.0s');
  assert.equal(formatDuration('5.25'), '5.3s');
  assert.equal(clampNumber(9, 0, 5), 5);
  assert.equal(clampNumber(-2, 0, 5), 0);

  const clone = buildCloneArtifact({ name: 'Midnight', seconds: 6, snrDb: 27.4 });
  const code = formatArtifactCode(clone);
  assert.match(code, /NeuTTS Mini 1 speaker vector/);
  assert.match(code, /clone-midnight\.mtv/);
  assert.match(code, /256 × float32/);
  assert.match(code, /27\.4 dB/);
  assert.match(code, /24 kHz mono/);
  assert.ok(code.includes(clone.signature));
  assert.equal(formatArtifactCode(null), '.mtv not compiled yet.');
});

// ═══════════════════════════════════════════════════════════════════════════
// 4. PKCE S256 math + 5-step handshake data
// ═══════════════════════════════════════════════════════════════════════════

test('SHA-256 and base64url match Node crypto and RFC 7636 vectors', () => {
  assert.equal(sha256Hex('abc'), 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad');
  assert.equal(sha256Hex(''), 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855');
  assert.equal(sha256Hex('Blood Aura — NeuTTS Mini 1'), createHash('sha256').update('Blood Aura — NeuTTS Mini 1').digest('hex'));
  assert.equal(sha256Bytes('abc').length, 32);
  assert.equal(base64UrlEncode(new Uint8Array([0xfb, 0xff, 0x00])), '-_8A');
  assert.equal(base64UrlEncode(new Uint8Array([0])), 'AA');

  // RFC 7636 appendix B test vector
  const verifier = 'dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk';
  assert.equal(s256Challenge(verifier), 'E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM');
  assert.equal(
    s256Challenge(verifier),
    createHash('sha256').update(verifier).digest('base64url'),
  );
});

test('PKCE sample has a valid verifier, real S256 challenge and loopback redirect', () => {
  assert.match(PKCE_VERIFIER, /^[A-Za-z0-9\-._~]{43,128}$/);
  assert.ok(PKCE_VERIFIER.length >= 43 && PKCE_VERIFIER.length <= 128);
  assert.equal(PKCE_SAMPLE.verifier, PKCE_VERIFIER);
  assert.equal(PKCE_SAMPLE.method, 'S256');
  assert.equal(PKCE_SAMPLE.challenge, createHash('sha256').update(PKCE_VERIFIER).digest('base64url'));
  assert.equal(PKCE_SAMPLE.challenge, s256Challenge(PKCE_VERIFIER));
  assert.match(PKCE_SAMPLE.challenge, /^[A-Za-z0-9_-]{43}$/, 'S256 challenge is 32 bytes base64url without padding');
  assert.ok(!PKCE_SAMPLE.challenge.includes('='));
  assert.ok(PKCE_SAMPLE.state.length >= 8);
  assert.equal(PKCE_SAMPLE.redirectUri, 'http://localhost:1455/auth/callback');
  const redirect = new URL(PKCE_SAMPLE.redirectUri);
  assert.equal(redirect.hostname, 'localhost');
  assert.equal(redirect.port, '1455');
  assert.equal(redirect.pathname, '/auth/callback');
  assert.match(PKCE_SAMPLE.scope, /offline_access/);
  assert.ok(PKCE_SAMPLE.clientId.length > 5);

  const custom = createPkceSample('another-verifier-value-for-tests-1234567890');
  assert.equal(custom.challenge, createHash('sha256').update('another-verifier-value-for-tests-1234567890').digest('base64url'));
  assert.notEqual(custom.challenge, PKCE_SAMPLE.challenge);
});

test('PKCE handshake has the exact 5-step sequence in order', () => {
  assert.equal(PKCE_STEPS.length, 5);
  assert.deepEqual(PKCE_STEP_IDS, ['pkce', 'authorize', 'callback', 'keystore', 'responses']);
  assert.deepEqual(PKCE_STEPS.map((step) => step.step), [1, 2, 3, 4, 5]);
  for (const step of PKCE_STEPS) {
    assert.ok(step.title.length > 5);
    assert.ok(step.short.length > 2);
    assert.ok(step.method.length > 3);
    assert.ok(step.endpoint.length > 3);
    assert.ok(step.description.length > 40);
    assert.ok(Array.isArray(step.chips) && step.chips.length >= 3);
    assert.ok(Array.isArray(step.code) && step.code.length >= 6);
    assert.ok(step.security.length > 20);
  }
});

test('PKCE step content covers the full OpenAI Subscription flow', () => {
  const byId = Object.fromEntries(PKCE_STEPS.map((step) => [step.id, step]));
  const textOf = (step) => [step.title, step.description, step.endpoint, step.method, ...step.code, ...step.chips, step.security].join('\n');

  assert.match(textOf(byId.pkce), /code_verifier/);
  assert.match(textOf(byId.pkce), /code_challenge/);
  assert.match(textOf(byId.pkce), /S256/);
  assert.match(textOf(byId.pkce), /SecureRandom/);

  assert.match(byId.authorize.endpoint, /^https:\/\/auth\.openai\.com\/oauth\/authorize$/);
  assert.match(textOf(byId.authorize), /code_challenge_method=S256/);
  assert.match(textOf(byId.authorize), /redirect_uri localhost:1455|redirect_uri=\{redirectUri\}/);
  assert.match(textOf(byId.authorize), /Custom Tabs/);

  assert.match(byId.callback.endpoint, /localhost:1455\/auth\/callback/);
  assert.match(textOf(byId.callback), /code_verifier/);
  assert.match(textOf(byId.callback), /oauth\/token/);
  assert.match(textOf(byId.callback), /grant_type=authorization_code/);

  assert.match(textOf(byId.keystore), /Android Keystore/);
  assert.match(textOf(byId.keystore), /EncryptedSharedPreferences/);
  assert.match(textOf(byId.keystore), /AES-256-GCM/);
  assert.match(textOf(byId.keystore), /refresh_token/);
  assert.match(textOf(byId.keystore), /access_token/);

  assert.match(byId.responses.endpoint, /^https:\/\/chatgpt\.com\/backend-api\/codex\/responses$/);
  assert.match(textOf(byId.responses), /text\/event-stream/);
  assert.match(textOf(byId.responses), /24 Blood Aura spatial tools/);
  assert.match(textOf(byId.responses), /response\.output_text\.delta/);
  assert.match(textOf(byId.responses), /SpatialWorld\.execute/);
  assert.match(textOf(byId.responses), /24/);
  assert.match(textOf(byId.responses), /47 ms/);
  assert.match(textOf(byId.responses), /24 kHz/);
  assert.ok(PKCE_STEPS[4].title.includes('SSE + 24 tools'));
});

test('formatPkceLines hydrates placeholders with the live sample', () => {
  assert.equal(formatPkceLines({ code: ['x'] }).length, 1);
  assert.deepEqual(formatPkceLines({ code: [] }), []);
  assert.deepEqual(formatPkceLines({}, PKCE_SAMPLE), []);

  const sample = createPkceSample('test-verifier-1234567890-abcdefghijklmnopqrstuvwxyz');
  const authorize = formatPkceLines(PKCE_STEPS[1], sample);
  const joined = authorize.join('\n');
  assert.ok(joined.includes(sample.challenge));
  assert.ok(joined.includes(sample.redirectUri));
  assert.ok(joined.includes(sample.clientId));
  assert.ok(joined.includes(sample.state));
  assert.ok(!joined.includes('{challenge}'));
  assert.ok(!joined.includes('{redirectUri}'));

  const callback = formatPkceLines(PKCE_STEPS[2], sample).join('\n');
  assert.ok(callback.includes(sample.verifier));
  assert.ok(callback.includes(sample.authorizationCode));
  assert.ok(!callback.includes('{code}'));
  assert.ok(!callback.includes('{verifier}'));

  const first = formatPkceLines(PKCE_STEPS[0], sample).join('\n');
  assert.ok(first.includes(sample.verifier));
  assert.ok(first.includes(sample.challenge));

  // Missing keys stay as placeholders rather than "undefined"
  assert.match(formatPkceLines({ code: ['k={unknown}'] }, sample)[0], /\{unknown\}/);

  // Every rendered step hydrates cleanly with the default sample
  for (const step of PKCE_STEPS) {
    const rendered = formatPkceLines(step, PKCE_SAMPLE).join('\n');
    assert.ok(!/\{(verifier|challenge|state|redirectUri|clientId|code)\}/.test(rendered), `unhydrated placeholder in ${step.id}`);
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 5. CSS validity, tokens & responsiveness
// ═══════════════════════════════════════════════════════════════════════════

const stripCssComments = (css) => css.replace(/\/\*[\s\S]*?\*\//g, '');

test('voice-studio.css has balanced comments, braces and parentheses', () => {
  const opens = (cssSource.match(/\/\*/g) || []).length;
  const closes = (cssSource.match(/\*\//g) || []).length;
  assert.equal(opens, closes, 'unbalanced CSS comments');
  assert.ok(opens > 0, 'expected section comments');

  const stripped = stripCssComments(cssSource);
  let depth = 0;
  let parens = 0;
  let minDepth = 0;
  for (const ch of stripped) {
    if (ch === '{') depth += 1;
    if (ch === '}') depth -= 1;
    if (ch === '(') parens += 1;
    if (ch === ')') parens -= 1;
    minDepth = Math.min(minDepth, depth);
  }
  assert.equal(depth, 0, 'CSS braces must balance');
  assert.equal(minDepth, 0, 'CSS must never close a block it did not open');
  assert.equal(parens, 0, 'CSS parentheses must balance');
});

test('every CSS variable used in voice-studio.css is defined in tokens.css or locally', () => {
  const tokenDefs = new Set([...tokensSource.matchAll(/(--[a-z0-9-]+)\s*:/gi)].map((m) => m[1]));
  const localDefs = new Set([...cssSource.matchAll(/(--[a-z0-9-]+)\s*:/gi)].map((m) => m[1]));
  const used = new Set([...stripCssComments(cssSource).matchAll(/var\(\s*(--[a-z0-9-]+)/gi)].map((m) => m[1]));
  assert.ok(used.size > 25, 'should lean on the shared design tokens');
  const missing = [...used].filter((name) => !tokenDefs.has(name) && !localDefs.has(name));
  assert.deepEqual(missing, [], `undefined CSS variables: ${missing.join(', ')}`);
  for (const core of ['--accent', '--accent-rgb', '--accent-2', '--accent-2-rgb', '--font-mono', '--font-display', '--void', '--panel']) {
    assert.ok(used.has(core), `voice-studio.css should use ${core}`);
  }
});

test('voice-studio.css targets the widget classes and states rendered by the JS', () => {
  for (const cls of [
    '.vs-shell', '.vs-head', '.vs-tabs', '.vs-tab', '.vs-panel', '.vs-aurora', '.vs-grad', '.vs-spec',
    '.vs-lang-chip', '.vs-voice-grid', '.vs-voice-tile', '.vs-voice-avatar', '.vs-stage-card', '.vs-play',
    '.vs-ttfa-track', '.vs-ttfa-fill', '.vs-wave', '.vs-caption', '.vs-transcript', '.vs-word',
    '.vs-switch', '.vs-clone-grid', '.vs-clone-wave', '.vs-timer-fill', '.vs-checks', '.vs-check',
    '.vs-mtv', '.vs-code', '.vs-sim-test', '.vs-test-out', '.vs-pkce-flow', '.vs-pkce-node',
    '.vs-pkce-progress', '.vs-pkce-body', '.vs-pkce-detail', '.vs-pkce-aside', '.vs-artifact-list',
    '.vs-trace', '.vs-btn', '.vs-chip', '.vs-pill',
  ]) {
    assert.ok(cssSource.includes(cls), `CSS missing selector ${cls}`);
    assert.ok(jsSource.includes(cls.slice(1)), `JS missing class ${cls.slice(1)}`);
  }
  for (const state of ['.is-active', '.is-playing', '.is-spoken', '.is-pass', '.is-fail', '.is-pending', '.is-done', '.is-current', '.is-upcoming']) {
    assert.ok(cssSource.includes(state), `CSS missing state ${state}`);
    assert.ok(jsSource.includes(state.slice(1)), `JS missing state ${state.slice(1)}`);
  }
  assert.match(cssSource, /\[hidden\]\s*\{\s*display:\s*none\s*!important;/);
});

test('voice-studio.css is responsive, accessible and overflow-safe down to 320px', () => {
  const mediaQueries = [...cssSource.matchAll(/@media\s*\(max-width:\s*(\d+)px\)/g)].map((m) => Number(m[1]));
  assert.ok(mediaQueries.length >= 4, 'expected multiple responsive breakpoints');
  assert.ok(mediaQueries.includes(1020));
  assert.ok(mediaQueries.includes(900));
  assert.ok(mediaQueries.includes(720));
  assert.ok(mediaQueries.includes(480));
  assert.ok(Math.max(...mediaQueries) <= 1440);

  // Grids collapse to a single column on small screens
  assert.match(cssSource, /\.vs-audition-grid\s*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\)/);
  assert.match(cssSource, /\.vs-clone-grid\s*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\)/);
  assert.match(cssSource, /\.vs-pkce-body\s*\{[^}]*grid-template-columns:\s*minmax\(0,\s*1fr\)/);
  assert.match(cssSource, /\.vs-voice-grid\s*\{[^}]*minmax\(min\(100%,/);

  // Overflow guards: never fixed-width > viewport, no 100vw traps, code wraps
  assert.ok(!/width\s*:\s*100vw/.test(cssSource), 'avoid 100vw widths');
  const minWidths = [...cssSource.matchAll(/(?<![a-z-])min-width\s*:\s*(\d+(?:\.\d+)?)px/g)].map((m) => Number(m[1]));
  for (const value of minWidths) assert.ok(value <= 320, `fixed min-width ${value}px would overflow 320px viewports`);
  assert.match(cssSource, /\.vs-shell\s*\{[^}]*overflow:\s*hidden/);
  assert.match(cssSource, /\.vs-shell\s*\{[^}]*max-width:\s*100%/);
  assert.match(cssSource, /overflow-wrap:\s*anywhere/);
  assert.match(cssSource, /\.vs-code\s*\{[^}]*white-space:\s*pre-wrap/);
  assert.match(cssSource, /\.vs-break\s*\{[^}]*word-break:\s*break-all/);

  // Accessibility & motion
  assert.match(cssSource, /:focus-visible/);
  assert.match(cssSource, /@media\s*\(prefers-reduced-motion:\s*reduce\)/);
  assert.match(cssSource, /@keyframes vs-pulse/);
  assert.match(cssSource, /@keyframes vs-ttfa-sheen/);
  assert.match(cssSource, /@keyframes vs-eq/);

  // No external asset requests or imports — self-contained module
  assert.ok(!/@import\b/.test(stripCssComments(cssSource)));
  assert.ok(!/url\(\s*['"]?https?:/i.test(cssSource));
});

test('JS markup escapes dynamic text and uses accessible semantics', () => {
  assert.match(jsSource, /const escapeHtml =/);
  assert.match(jsSource, /role="tablist"/);
  assert.match(jsSource, /role="tab"/);
  assert.match(jsSource, /role="tabpanel"/);
  assert.match(jsSource, /aria-live="polite"/);
  assert.match(jsSource, /aria-pressed=/);
  assert.match(jsSource, /aria-selected=/);
  assert.match(jsSource, /aria-label=/);
  assert.match(jsSource, /type="button"/);
  assert.match(jsSource, /type="checkbox"/);
  assert.match(jsSource, /type="text"/);
  // Callbacks are optional and guarded
  assert.match(jsSource, /typeof fn !== 'function'/);
  assert.match(jsSource, /typeof world\.execute === 'function'/);
});
