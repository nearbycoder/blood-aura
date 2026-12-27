// Blood Aura — Interactive 9-Language Live Face-to-Face Interpreter &
// Offline Airplane-Mode NLU Demo tests.
// Covers module hygiene, language matrix, deterministic language detection,
// offline phrasebook, offline translation, offline spatial NLU parsing,
// rendered markup, scoped CSS, style injection and mount lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  DEVICE_NAME,
  INTERPRETER_DEMO_STYLE_ID,
  NEUTTS_TTFA_MS,
  OFFLINE_TRANSLATE_LATENCY_MS,
  OFFLINE_NLU_EXECUTION_MS,
  TTFA_WAVEFORM_BARS,
  INTERPRETER_TABS,
  INTERPRETER_LANGUAGES,
  INTERPRETER_LANGUAGE_IDS,
  LANGUAGE_BY_ID,
  OFFLINE_PROTOCOL_ALIASES,
  PHRASEBOOK_CATEGORIES,
  OFFLINE_PHRASEBOOK,
  PHRASEBOOK_BY_ID,
  INTERPRETER_QUICK_PHRASES,
  INTERPRETER_NLU_SAMPLES,
  INTERPRETER_DEMO_CSS,
  resolveLanguageId,
  getLanguage,
  detectLanguage,
  findPhraseEntry,
  phrasesByCategory,
  translateOffline,
  parseOfflineSpatialIntent,
  createWaveformBars,
  buildInterpreterMarkup,
  ensureInterpreterStyles,
  mountInterpreterDemo,
} from '../site/js/interpreter-demo.js';
import { SpatialWorld } from '../site/js/world.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/interpreter-demo.js');
const jsSource = readFileSync(JS_PATH, 'utf8');

const REQUIRED_VOICES = {
  en: 'amelia',
  de: 'jonas',
  es: 'lucia',
  fr: 'camille',
  it: 'giulia',
  ja: 'haruka',
  ko: 'minji',
  pt: 'rafael',
  zh: 'wei',
};

function createMockDocument() {
  const headChildren = [];
  const listeners = new Map();
  const doc = {
    head: {
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        className: '',
        innerHTML: '',
        attrs: {},
        style: { setProperty() {} },
        classList: { toggle() {} },
        setAttribute(key, value) { this.attrs[key] = value; },
        getAttribute(key) { return this.attrs[key] ?? null; },
        removeAttribute(key) { delete this.attrs[key]; },
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    _headChildren: headChildren,
    _listeners: listeners,
  };
  return doc;
}

function createMockContainer(doc) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector() { return null; },
    querySelectorAll() { return []; },
    _listeners: listeners,
  };
}

function createFakeWorld() {
  const calls = [];
  return {
    calls,
    execute(name, args, meta) {
      calls.push({ name, args: { ...args }, meta: { ...meta } });
      return { ok: true, message: `${name} ok`, result: { echoed: name, args } };
    },
  };
}

// ---------------------------------------------------------------------------
// 1. File presence, syntax & pure-module hygiene
// ---------------------------------------------------------------------------

test('module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/interpreter-demo.js exists');
  assert.ok(statSync(JS_PATH).size > 30000, 'module is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.doesNotMatch(jsSource, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(jsSource, /^document\.|^window\./m);
  assert.equal(typeof translateOffline, 'function');
  assert.equal(typeof parseOfflineSpatialIntent, 'function');
  assert.equal(typeof mountInterpreterDemo, 'function');
  assert.match(jsSource, /export function mountInterpreterDemo\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
});

test('module is standalone and zero-dependency (no imports)', () => {
  assert.doesNotMatch(jsSource, /^\s*import\s+/m, 'no import statements');
  assert.doesNotMatch(jsSource, /require\s*\(/, 'no CommonJS require');
});

test('constants match the Blood Aura NeuTTS Mini 1 + offline NLU spec', () => {
  assert.equal(DEVICE_NAME, 'XREAL Aura');
  assert.equal(NEUTTS_TTFA_MS, 47);
  assert.equal(OFFLINE_NLU_EXECUTION_MS, 0.4);
  assert.ok(OFFLINE_TRANSLATE_LATENCY_MS > 0 && OFFLINE_TRANSLATE_LATENCY_MS < NEUTTS_TTFA_MS);
  assert.equal(TTFA_WAVEFORM_BARS, 28);
  assert.deepEqual([...INTERPRETER_TABS], ['interpreter', 'nlu']);
  assert.equal(INTERPRETER_DEMO_STYLE_ID, 'interpreter-demo-styles');
});

// ---------------------------------------------------------------------------
// 2. Language matrix
// ---------------------------------------------------------------------------

test('INTERPRETER_LANGUAGES exposes all 9 languages in canonical order', () => {
  assert.equal(INTERPRETER_LANGUAGES.length, 9);
  assert.deepEqual(INTERPRETER_LANGUAGE_IDS, ['en', 'de', 'es', 'fr', 'it', 'ja', 'ko', 'pt', 'zh']);
  assert.deepEqual(INTERPRETER_LANGUAGE_IDS, [...new Set(INTERPRETER_LANGUAGE_IDS)]);
});

test('every language record is frozen with native name, locale, flag and badge', () => {
  for (const lang of INTERPRETER_LANGUAGES) {
    assert.ok(Object.isFrozen(lang), `${lang.id} is frozen`);
    assert.ok(lang.id && lang.name && lang.nativeName, `${lang.id} has names`);
    assert.ok(lang.locale && lang.locale.toLowerCase().startsWith(lang.id), `${lang.id} locale`);
    assert.ok(lang.flag && /\p{Regional_Indicator}{2}/u.test(lang.flag), `${lang.id} flag`);
    assert.equal(lang.badge.length, 2);
    assert.equal(lang.tag, lang.badge);
    assert.equal(lang.badge, lang.id.toUpperCase());
    assert.equal(lang.protocolLocale, lang.id);
  }
  assert.equal(LANGUAGE_BY_ID.ja.nativeName, '日本語');
  assert.equal(LANGUAGE_BY_ID.de.nativeName, 'Deutsch');
  assert.equal(LANGUAGE_BY_ID.zh.flag, '🇨🇳');
});

test('each language maps to the exact required NeuTTS Mini 1 default voice', () => {
  for (const lang of INTERPRETER_LANGUAGES) {
    assert.equal(lang.voiceId, REQUIRED_VOICES[lang.id], `${lang.id} voice`);
    assert.ok(lang.voiceName && typeof lang.voiceName === 'string');
  }
  const voiceIds = INTERPRETER_LANGUAGES.map((lang) => lang.voiceId);
  assert.deepEqual(voiceIds, ['amelia', 'jonas', 'lucia', 'camille', 'giulia', 'haruka', 'minji', 'rafael', 'wei']);
  assert.equal(new Set(voiceIds).size, 9);
});

test('resolveLanguageId and getLanguage accept ids, aliases, locales and native names', () => {
  assert.equal(resolveLanguageId('en'), 'en');
  assert.equal(resolveLanguageId('English'), 'en');
  assert.equal(resolveLanguageId('Français'), 'fr');
  assert.equal(resolveLanguageId('pt-BR'), 'pt');
  assert.equal(resolveLanguageId('jp'), 'ja');
  assert.equal(resolveLanguageId('Mandarin'), 'zh');
  assert.equal(resolveLanguageId('Deutsch'), 'de');
  assert.equal(resolveLanguageId('Español'), 'es');
  assert.equal(resolveLanguageId('Italiano'), 'it');
  assert.equal(resolveLanguageId('한국어'), 'ko');
  assert.equal(resolveLanguageId('nope'), null);
  assert.equal(resolveLanguageId(null), null);
  assert.equal(getLanguage('ja').voiceId, 'haruka');
  assert.equal(getLanguage('unknown'), null);
});

// ---------------------------------------------------------------------------
// 3. detectLanguage
// ---------------------------------------------------------------------------

test('detectLanguage identifies all 9 languages from representative phrases', () => {
  const samples = {
    en: 'Hello, where is the gate?',
    de: 'Wo ist das Gate?',
    es: '¿Dónde está la puerta de embarque?',
    fr: "Où est la porte d'embarquement ?",
    it: "Dov'è il gate?",
    ja: '搭乗口はどこですか？',
    ko: '탑승구가 어디예요?',
    pt: 'Onde fica o portão de embarque?',
    zh: '登机口在哪里？',
  };
  for (const [lang, text] of Object.entries(samples)) {
    assert.equal(detectLanguage(text), lang, `${lang}: ${text}`);
  }
});

test('detectLanguage uses scripts to separate Japanese, Korean and Chinese', () => {
  assert.equal(detectLanguage('こんにちは世界'), 'ja');
  assert.equal(detectLanguage('カタカナ'), 'ja');
  assert.equal(detectLanguage('日本語のテスト'), 'ja');
  assert.equal(detectLanguage('안녕하세요 세계'), 'ko');
  assert.equal(detectLanguage('你好世界'), 'zh');
  assert.equal(detectLanguage('请给我水'), 'zh');
  // Kana wins over Han even when most characters are kanji.
  assert.equal(detectLanguage('東京タワーはどこですか'), 'ja');
});

test('detectLanguage uses diacritics for German, Spanish, French, Italian and Portuguese', () => {
  assert.equal(detectLanguage('Grüße'), 'de');
  assert.equal(detectLanguage('¿Cómo estás?'), 'es');
  assert.equal(detectLanguage('Où est la gare ?'), 'fr');
  assert.equal(detectLanguage('Perché no?'), 'it');
  assert.equal(detectLanguage('Olá, obrigado'), 'pt');
  assert.equal(detectLanguage('Não sei'), 'pt');
});

test('detectLanguage uses function words for accented-free Latin phrases', () => {
  assert.equal(detectLanguage('Where is the hotel'), 'en');
  assert.equal(detectLanguage('Wie geht es dir'), 'de');
  assert.equal(detectLanguage('Donde esta el bano'), 'es');
  assert.equal(detectLanguage('Comment allez vous'), 'fr');
  assert.equal(detectLanguage('Come stai'), 'it');
  assert.equal(detectLanguage('Onde fica o banheiro'), 'pt');
});

test('detectLanguage handles empty, punctuation-only and unknown input safely', () => {
  assert.equal(detectLanguage(''), 'en');
  assert.equal(detectLanguage('   '), 'en');
  assert.equal(detectLanguage(null), 'en');
  assert.equal(detectLanguage(undefined), 'en');
  assert.equal(detectLanguage('12345 !!!'), 'en');
});

test('detectLanguage is deterministic across repeated calls', () => {
  const text = 'Switch to IMAX Cinema and dim lenses to 5';
  for (let i = 0; i < 10; i += 1) assert.equal(detectLanguage(text), 'en');
  for (let i = 0; i < 10; i += 1) assert.equal(detectLanguage('¿Dónde está el baño?'), 'es');
});

// ---------------------------------------------------------------------------
// 4. Offline phrasebook & translateOffline
// ---------------------------------------------------------------------------

test('OFFLINE_PHRASEBOOK has rich coverage across all five categories', () => {
  assert.ok(OFFLINE_PHRASEBOOK.length >= 20);
  assert.equal(OFFLINE_PHRASEBOOK.length, 20);
  const categoryIds = PHRASEBOOK_CATEGORIES.map((c) => c.id);
  assert.deepEqual(categoryIds, ['greetings', 'travel', 'dining', 'xr', 'directions']);
  for (const category of categoryIds) {
    const entries = phrasesByCategory(category);
    assert.ok(entries.length >= 4, `${category} has at least 4 phrases`);
    assert.ok(entries.every((entry) => entry.category === category));
  }
  assert.equal(phrasesByCategory().length, OFFLINE_PHRASEBOOK.length);
  assert.equal(new Set(OFFLINE_PHRASEBOOK.map((entry) => entry.id)).size, OFFLINE_PHRASEBOOK.length);
});

test('every phrasebook entry has all 9 non-empty language translations', () => {
  for (const entry of OFFLINE_PHRASEBOOK) {
    assert.ok(Object.isFrozen(entry));
    assert.ok(Object.isFrozen(entry.translations));
    assert.equal(PHRASEBOOK_BY_ID[entry.id], entry);
    assert.equal(Object.keys(entry.translations).length, 9);
    for (const lang of INTERPRETER_LANGUAGE_IDS) {
      assert.ok(typeof entry.translations[lang] === 'string' && entry.translations[lang].trim().length > 0, `${entry.id}.${lang}`);
    }
  }
});

test('every phrasebook entry includes romanization for Japanese, Korean and Chinese', () => {
  for (const entry of OFFLINE_PHRASEBOOK) {
    for (const lang of ['ja', 'ko', 'zh']) {
      assert.ok(typeof entry.romanizations[lang] === 'string' && entry.romanizations[lang].trim().length > 0, `${entry.id}.${lang} romanization`);
    }
  }
});

test('findPhraseEntry matches case, punctuation and diacritic variants', () => {
  assert.equal(findPhraseEntry('hello', 'en').id, 'hello');
  assert.equal(findPhraseEntry('  Hello! ', 'en').id, 'hello');
  assert.equal(findPhraseEntry('¿Cómo estás?', 'es').id, 'how-are-you');
  assert.equal(findPhraseEntry('como estas', 'es').id, 'how-are-you');
  assert.equal(findPhraseEntry('Gracias', 'es').id, 'thank-you');
  assert.equal(findPhraseEntry('こんにちは', 'ja').id, 'hello');
  assert.equal(findPhraseEntry('totally unknown sentence', 'en'), null);
});

test('translateOffline returns the complete result shape for a phrasebook hit', () => {
  const result = translateOffline('Hello', 'en', 'ja');
  assert.equal(result.translated, 'こんにちは');
  assert.equal(result.romanization, 'Konnichiwa');
  assert.equal(result.voiceId, 'haruka');
  assert.equal(result.latencyMs, OFFLINE_TRANSLATE_LATENCY_MS);
  assert.equal(result.source, 'offline-phrasebook');
  assert.equal(result.fromLang, 'en');
  assert.equal(result.toLang, 'ja');
  assert.equal(result.phraseId, 'hello');
  assert.equal(result.category, 'greetings');
  assert.equal(result.ttfaMs, 47);
  assert.equal(result.targetLanguage.voiceName, 'Haruka');
});

test('translateOffline translates Japanese back to English from the phrasebook', () => {
  const result = translateOffline('こんにちは', 'ja', 'en');
  assert.equal(result.translated, 'Hello');
  assert.equal(result.romanization, '');
  assert.equal(result.voiceId, 'amelia');
  assert.equal(result.source, 'offline-phrasebook');
});

test('translateOffline picks the target default voice for every target language', () => {
  for (const lang of INTERPRETER_LANGUAGES) {
    const result = translateOffline('Hello', 'en', lang.id);
    assert.equal(result.voiceId, REQUIRED_VOICES[lang.id], `${lang.id} voice`);
    assert.equal(result.toLang, lang.id);
    assert.ok(result.translated.length > 0);
  }
});

test('translateOffline handles all 81 language pairs for the hello phrase', () => {
  for (const from of INTERPRETER_LANGUAGE_IDS) {
    for (const to of INTERPRETER_LANGUAGE_IDS) {
      const source = PHRASEBOOK_BY_ID.hello.translations[from];
      const result = translateOffline(source, from, to);
      assert.equal(result.translated, PHRASEBOOK_BY_ID.hello.translations[to], `${from}->${to}`);
      assert.equal(result.voiceId, REQUIRED_VOICES[to]);
      assert.equal(result.source, from === to ? 'same-language' : 'offline-phrasebook');
    }
  }
});

test('translateOffline same-language returns source untouched', () => {
  const result = translateOffline('Where is the gate?', 'en', 'en');
  assert.equal(result.translated, 'Where is the gate?');
  assert.equal(result.source, 'same-language');
  assert.equal(result.romanization, '');
  assert.equal(result.voiceId, 'amelia');
});

test('translateOffline empty input returns an empty result with source empty', () => {
  const result = translateOffline('   ', 'en', 'fr');
  assert.equal(result.translated, '');
  assert.equal(result.romanization, '');
  assert.equal(result.voiceId, 'camille');
  assert.equal(result.latencyMs, OFFLINE_TRANSLATE_LATENCY_MS);
  assert.equal(result.source, 'empty');
});

test('translateOffline unknown custom text passes through offline', () => {
  const result = translateOffline('quantum flux capacitor', 'en', 'de');
  assert.equal(result.translated, 'quantum flux capacitor');
  assert.equal(result.source, 'offline-passthrough');
  assert.equal(result.romanization, '');
  assert.equal(result.voiceId, 'jonas');
});

test('translateOffline substitutes known phrase fragments for custom sentences', () => {
  const result = translateOffline('Hello, thank you!', 'en', 'de');
  assert.equal(result.translated, 'Hallo, Danke!');
  assert.equal(result.source, 'offline-glossary');
  assert.equal(result.phraseHits, 2);
  const result2 = translateOffline('Merci, au revoir', 'fr', 'es');
  assert.equal(result2.source, 'offline-glossary');
  assert.equal(result2.translated, 'Gracias, Adiós');
});

test('translateOffline accepts language aliases and native names', () => {
  const result = translateOffline('Hello', 'English', 'Français');
  assert.equal(result.translated, 'Bonjour');
  assert.equal(result.voiceId, 'camille');
  assert.equal(result.fromLang, 'en');
  assert.equal(result.toLang, 'fr');
});

test('translateOffline falls back safely on unknown or missing language arguments', () => {
  const result = translateOffline('Hello', 'xx', 'yy');
  assert.equal(result.fromLang, 'en');
  assert.equal(result.toLang, 'en');
  assert.equal(result.translated, 'Hello');
  assert.equal(result.source, 'same-language');

  const detected = translateOffline('Hola', undefined, 'de');
  assert.equal(detected.fromLang, 'es');
  assert.equal(detected.toLang, 'de');
  assert.equal(detected.translated, 'Hallo');
});

test('translateOffline romanization is populated only for CJK targets', () => {
  for (const lang of ['ja', 'ko', 'zh']) {
    const result = translateOffline('Thank you', 'en', lang);
    assert.ok(result.romanization.length > 0, `${lang} romanization`);
    assert.equal(result.source, 'offline-phrasebook');
  }
  for (const lang of ['en', 'de', 'es', 'fr', 'it', 'pt']) {
    const result = translateOffline('Thank you', 'en', lang);
    assert.equal(result.romanization, '', `${lang} has no romanization`);
  }
});

// ---------------------------------------------------------------------------
// 5. parseOfflineSpatialIntent
// ---------------------------------------------------------------------------

test('parseOfflineSpatialIntent handles empty input safely', () => {
  for (const input of ['', '   ', null, undefined]) {
    const result = parseOfflineSpatialIntent(input);
    assert.equal(result.ok, false);
    assert.deepEqual(result.commands, []);
    assert.equal(result.latencyMs, 0.4);
    assert.equal(result.source, 'offline-nlu-local');
  }
});

test('parseOfflineSpatialIntent returns a complete 0.4 ms local result shape', () => {
  const result = parseOfflineSpatialIntent('Switch to IMAX Cinema');
  assert.equal(result.ok, true);
  assert.equal(result.latencyMs, OFFLINE_NLU_EXECUTION_MS);
  assert.equal(result.latencyMs, 0.4);
  assert.equal(result.source, 'offline-nlu-local');
  assert.equal(result.utterance, 'Switch to IMAX Cinema');
  assert.equal(result.commandCount, 1);
  const cmd = result.commands[0];
  assert.equal(cmd.name, 'switch_mode');
  assert.deepEqual(cmd.args, { mode: 'imax_cinema' });
  assert.deepEqual(cmd.arguments, cmd.args);
  assert.equal(cmd.protocolCommand, 'switch_mode');
  assert.ok(cmd.confidence >= 0.9 && cmd.confidence <= 1);
  assert.ok(cmd.matched.length > 0);
  assert.equal(typeof cmd.index, 'number');
});

test('parseOfflineSpatialIntent maps every natural mode phrase to switch_mode', () => {
  const cases = [
    ['command center', 'command_center'],
    ['Switch to IMAX Cinema', 'imax_cinema'],
    ['cinema mode', 'imax_cinema'],
    ['movie mode', 'imax_cinema'],
    ['Hyper Gaming mode', 'hyper_gaming'],
    ['focus pod', 'focus_pod'],
    ['spatial sandbox', 'spatial_party'],
  ];
  for (const [utterance, mode] of cases) {
    const result = parseOfflineSpatialIntent(utterance);
    const cmd = result.commands.find((c) => c.name === 'switch_mode');
    assert.ok(cmd, utterance);
    assert.equal(cmd.args.mode, mode, utterance);
  }
});

test('parseOfflineSpatialIntent parses explicit numeric and word dimming levels', () => {
  const cases = [
    ['dim to 5', 5],
    ['dim lenses to level 3', 3],
    ['set electrochromic dimming to 0', 0],
    ['tint to four', 4],
    ['dimming level one', 1],
    ['darken to two', 2],
  ];
  for (const [utterance, level] of cases) {
    const result = parseOfflineSpatialIntent(utterance);
    const cmd = result.commands.find((c) => c.name === 'set_electrochromic_dimming');
    assert.ok(cmd, utterance);
    assert.deepEqual(cmd.args, { level }, utterance);
  }
});

test('parseOfflineSpatialIntent handles auto dimming, blackout and clear lenses', () => {
  assert.deepEqual(
    parseOfflineSpatialIntent('enable auto dimming').commands[0].args,
    { auto: true },
  );
  assert.deepEqual(
    parseOfflineSpatialIntent('blackout the lenses').commands[0].args,
    { level: 5 },
  );
  assert.deepEqual(
    parseOfflineSpatialIntent('full passthrough').commands[0].args,
    { level: 0 },
  );
  assert.deepEqual(
    parseOfflineSpatialIntent('dim the lenses').commands[0].args,
    { level: 3 },
  );
});

test('parseOfflineSpatialIntent opens a single known app with protocol args', () => {
  const result = parseOfflineSpatialIntent('Open Discord');
  assert.equal(result.commands.length, 1);
  const cmd = result.commands[0];
  assert.equal(cmd.name, 'open_app');
  assert.deepEqual(cmd.args, { target: 'discord', kind: 'android_app', slot: 'auto' });

  const gaming = parseOfflineSpatialIntent('open Blood Hunt');
  assert.equal(gaming.commands[0].name, 'open_app');
  assert.equal(gaming.commands[0].args.target, 'bloodhunt');
  assert.equal(gaming.commands[0].args.kind, 'blood_xr_world');
  const launch = parseOfflineSpatialIntent('Launch Blood Hunt');
  assert.equal(launch.commands.length, 1);
  assert.equal(launch.commands[0].name, 'launch_blood_xr_world');
  assert.equal(launch.commands[0].args.worldId, 'blood-hunt');

  const video = parseOfflineSpatialIntent('open YouTube');
  assert.equal(video.commands[0].args.target, 'youtube');
  assert.equal(video.commands[0].args.kind, 'media_player');
});

test('parseOfflineSpatialIntent parses the signature compound app + gaming cockpit sentence', () => {
  const result = parseOfflineSpatialIntent('Open Discord, Steam Link, and Blood Hunt in a gaming cockpit');
  assert.equal(result.ok, true);
  const names = result.commands.map((cmd) => cmd.name);
  assert.deepEqual(names, ['open_app', 'open_app', 'open_app', 'arrange_workspace']);
  assert.deepEqual(result.commands.slice(0, 3).map((cmd) => cmd.args.target), ['discord', 'steamlink', 'bloodhunt']);
  assert.deepEqual(result.commands[3].args, { layout: 'gaming_cockpit' });
});

test('parseOfflineSpatialIntent has a generic open_app fallback for unknown apps and URLs', () => {
  const netflix = parseOfflineSpatialIntent('open Netflix');
  assert.equal(netflix.commands.length, 1);
  assert.equal(netflix.commands[0].name, 'open_app');
  assert.equal(netflix.commands[0].args.target, 'netflix');
  assert.equal(netflix.commands[0].args.kind, 'android_app');

  const url = parseOfflineSpatialIntent('open example.com/docs');
  assert.equal(url.commands[0].name, 'open_app');
  assert.equal(url.commands[0].args.target, 'example.com/docs');
  assert.equal(url.commands[0].args.kind, 'web_panel');
});

test('parseOfflineSpatialIntent maps all six workspace layouts', () => {
  const cases = [
    ['panoramic arc', 'panoramic_arc'],
    ['cinema hero layout', 'cinema_hero'],
    ['tiered wall', 'tiered_wall'],
    ['carousel ring', 'carousel_ring'],
    ['gaming cockpit', 'gaming_cockpit'],
    ['stacked focus', 'stacked_focus'],
  ];
  for (const [utterance, layout] of cases) {
    const result = parseOfflineSpatialIntent(utterance);
    const cmd = result.commands.find((c) => c.name === 'arrange_workspace');
    assert.ok(cmd, utterance);
    assert.equal(cmd.args.layout, layout, utterance);
  }
  const defaultArrange = parseOfflineSpatialIntent('arrange my workspace');
  assert.equal(defaultArrange.commands[0].name, 'arrange_workspace');
  assert.equal(defaultArrange.commands[0].args.layout, 'panoramic_arc');
});

test('parseOfflineSpatialIntent parses refresh rates 72, 90 and 120 Hz', () => {
  assert.deepEqual(parseOfflineSpatialIntent('set refresh rate to 120Hz').commands[0].args, { hz: 120 });
  assert.deepEqual(parseOfflineSpatialIntent('switch to 90 hz').commands[0].args, { hz: 90 });
  assert.deepEqual(parseOfflineSpatialIntent('turn on battery saver').commands[0].args, { hz: 72 });
  assert.deepEqual(parseOfflineSpatialIntent('set refresh rate to 120').commands[0].args, { hz: 120 });
  assert.equal(parseOfflineSpatialIntent('turn on battery saver').commands[0].name, 'set_refresh_rate');
});

test('parseOfflineSpatialIntent parses audio volume, mute, EQ and spatial anchors', () => {
  const volume = parseOfflineSpatialIntent('set volume to 40');
  assert.equal(volume.commands[0].name, 'audio_control');
  assert.deepEqual(volume.commands[0].args, { volumePercent: 40 });

  const mute = parseOfflineSpatialIntent('mute');
  assert.equal(mute.commands[0].name, 'audio_control');
  assert.deepEqual(mute.commands[0].args, { mute: true });

  const unmute = parseOfflineSpatialIntent('unmute audio');
  assert.deepEqual(unmute.commands[0].args, { mute: false });

  const eq = parseOfflineSpatialIntent('switch to cinema bass EQ');
  assert.equal(eq.commands[0].name, 'audio_control');
  assert.deepEqual(eq.commands[0].args, { eqPreset: 'cinema_bass' });

  const anchors = parseOfflineSpatialIntent('turn off spatial anchors');
  assert.deepEqual(anchors.commands[0].args, { spatialAnchorAudio: false });

  const clamp = parseOfflineSpatialIntent('volume 250');
  assert.deepEqual(clamp.commands[0].args, { volumePercent: 100 });
});

test('parseOfflineSpatialIntent emits recenter_workspace and aliases it to recenter_space', () => {
  const result = parseOfflineSpatialIntent('Recenter my workspace');
  assert.equal(result.commands[0].name, 'recenter_workspace');
  assert.equal(result.commands[0].protocolCommand, 'recenter_space');
  assert.deepEqual(result.commands[0].args, { includePinned: false });
  assert.equal(OFFLINE_PROTOCOL_ALIASES.recenter_workspace, 'recenter_space');

  const pinned = parseOfflineSpatialIntent('recentre everything with pinned anchors');
  assert.equal(pinned.commands[0].name, 'recenter_workspace');
  assert.equal(pinned.commands[0].args.includePinned, true);

  const reset = parseOfflineSpatialIntent('reset my view');
  assert.equal(reset.commands[0].name, 'recenter_workspace');
});

test('parseOfflineSpatialIntent emits close_window for apps, focused window and close-all', () => {
  const app = parseOfflineSpatialIntent('close Discord');
  assert.equal(app.commands[0].name, 'close_window');
  assert.equal(app.commands[0].protocolCommand, 'close_app');
  assert.deepEqual(app.commands[0].args, { titleMatch: 'Discord' });

  const all = parseOfflineSpatialIntent('close all windows');
  assert.equal(all.commands[0].name, 'close_window');
  assert.equal(all.commands[0].protocolCommand, 'close_app');
  assert.deepEqual(all.commands[0].args, { closeAll: true });

  const focused = parseOfflineSpatialIntent('dismiss this window');
  assert.equal(focused.commands[0].name, 'close_window');
  assert.deepEqual(focused.commands[0].args, {});
  assert.equal(OFFLINE_PROTOCOL_ALIASES.close_window, 'close_app');
});

test('parseOfflineSpatialIntent parses the canonical "cinema mode and dim to 5" compound', () => {
  const result = parseOfflineSpatialIntent('cinema mode and dim to 5');
  assert.equal(result.ok, true);
  assert.equal(result.commands.length, 2);
  assert.equal(result.commands[0].name, 'switch_mode');
  assert.deepEqual(result.commands[0].args, { mode: 'imax_cinema' });
  assert.equal(result.commands[1].name, 'set_electrochromic_dimming');
  assert.deepEqual(result.commands[1].args, { level: 5 });
  assert.equal(result.latencyMs, 0.4);
});

test('parseOfflineSpatialIntent preserves spoken order across compound commands', () => {
  const result = parseOfflineSpatialIntent('Set refresh rate to 120Hz and switch to Hyper Gaming, then dim to 4');
  assert.deepEqual(result.commands.map((cmd) => cmd.name), [
    'set_refresh_rate',
    'switch_mode',
    'set_electrochromic_dimming',
  ]);
  assert.deepEqual(result.commands.map((cmd) => cmd.args), [
    { hz: 120 },
    { mode: 'hyper_gaming' },
    { level: 4 },
  ]);
});

test('parseOfflineSpatialIntent supports multi-command open, layout and recenter sentences', () => {
  const result = parseOfflineSpatialIntent('Open YouTube and Chrome in a tiered wall, then recenter workspace');
  const names = result.commands.map((cmd) => cmd.name);
  assert.deepEqual(names, ['open_app', 'open_app', 'arrange_workspace', 'recenter_workspace']);
  assert.deepEqual(result.commands.slice(0, 2).map((cmd) => cmd.args.target), ['youtube', 'chrome']);
  assert.equal(result.commands[2].args.layout, 'tiered_wall');
});

test('parseOfflineSpatialIntent parses brightness, focus, pin, theme, hands, media and capture', () => {
  assert.deepEqual(parseOfflineSpatialIntent('set brightness to 80%').commands[0].args, { percent: 80 });

  const focus = parseOfflineSpatialIntent('focus Discord');
  assert.equal(focus.commands[0].name, 'focus_window');
  assert.deepEqual(focus.commands[0].args, { titleMatch: 'Discord' });

  const pin = parseOfflineSpatialIntent('pin Discord to my head');
  assert.equal(pin.commands[0].name, 'pin_window');
  assert.deepEqual(pin.commands[0].args, { titleMatch: 'Discord', anchorMode: 'head_hud' });

  const theme = parseOfflineSpatialIntent('change theme to Prism Cyan');
  assert.equal(theme.commands[0].name, 'customize_theme');
  assert.deepEqual(theme.commands[0].args, { preset: 'prism_cyan' });

  const hands = parseOfflineSpatialIntent('turn off hand rays');
  assert.equal(hands.commands[0].name, 'toggle_hand_rays');
  assert.deepEqual(hands.commands[0].args, { raysVisible: false });

  const pause = parseOfflineSpatialIntent('pause');
  assert.equal(pause.commands[0].name, 'media_control');
  assert.deepEqual(pause.commands[0].args, { action: 'pause' });

  const seek = parseOfflineSpatialIntent('skip forward 30 seconds');
  assert.equal(seek.commands[0].name, 'media_control');
  assert.deepEqual(seek.commands[0].args, { action: 'seek_forward', seconds: 30 });

  const list = parseOfflineSpatialIntent('list open windows');
  assert.equal(list.commands[0].name, 'list_open_windows');
  assert.deepEqual(list.commands[0].args, {});

  const photo = parseOfflineSpatialIntent('take a spatial photo');
  assert.equal(photo.commands[0].name, 'capture_spatial_moment');
  assert.deepEqual(photo.commands[0].args, { kind: 'photo' });

  const clip = parseOfflineSpatialIntent('capture a 15s spatial clip');
  assert.equal(clip.commands[0].name, 'capture_spatial_moment');
  assert.deepEqual(clip.commands[0].args, { kind: 'clip_15s' });
});

test('parseOfflineSpatialIntent launches Blood XR worlds with worldId and immersive flag', () => {
  const full = parseOfflineSpatialIntent('Launch Blood Hunt world');
  assert.equal(full.commands[0].name, 'launch_blood_xr_world');
  assert.deepEqual(full.commands[0].args, { worldId: 'blood-hunt', immersive: true });
  const bounded = parseOfflineSpatialIntent('Enter Aura Hub in a bounded container');
  assert.equal(bounded.commands[0].name, 'launch_blood_xr_world');
  assert.equal(bounded.commands[0].args.worldId, 'aura-hub');
  assert.equal(bounded.commands[0].args.immersive, false);
});

test('parseOfflineSpatialIntent does not double-fire media play for open app commands', () => {
  const result = parseOfflineSpatialIntent('open Spotify and close Discord');
  assert.deepEqual(result.commands.map((cmd) => cmd.name), ['open_app', 'close_window']);
  const play = parseOfflineSpatialIntent('play Blood Hunt');
  assert.ok(play.commands.every((cmd) => cmd.name !== 'media_control'));
});

test('parseOfflineSpatialIntent returns ok false for unrecognized utterances', () => {
  const result = parseOfflineSpatialIntent('the quick brown fox jumps over the lazy dog');
  assert.equal(result.ok, false);
  assert.deepEqual(result.commands, []);
  assert.equal(result.latencyMs, 0.4);
  assert.equal(result.commandCount, 0);
});

test('parseOfflineSpatialIntent handles combined volume+mute and multi-clause audio safely', () => {
  const result = parseOfflineSpatialIntent('Set volume to 40 and mute');
  assert.equal(result.commands.length, 2);
  assert.ok(result.commands.every((cmd) => cmd.name === 'audio_control'));
  assert.deepEqual(result.commands.map((cmd) => cmd.args), [{ volumePercent: 40 }, { mute: true }]);
});

// ---------------------------------------------------------------------------
// 6. Pure UI helpers, markup, CSS & style injection
// ---------------------------------------------------------------------------

test('createWaveformBars is deterministic, bounded and correctly sized', () => {
  const a = createWaveformBars('hello');
  const b = createWaveformBars('hello');
  const c = createWaveformBars('goodbye');
  assert.deepEqual(a, b);
  assert.notDeepEqual(a, c);
  assert.equal(a.length, TTFA_WAVEFORM_BARS);
  assert.ok(a.every((v) => typeof v === 'number' && v >= 0.18 && v <= 1));
  assert.equal(createWaveformBars('x', 4).length, 4);
  assert.equal(createWaveformBars('x', 999).length, 64);
});

test('buildInterpreterMarkup renders both tabs, language selects, HUD and waveform', () => {
  const html = buildInterpreterMarkup({
    tab: 'interpreter',
    wearerLang: 'en',
    guestLang: 'ja',
    wearerText: 'Hello',
    result: translateOffline('Hello', 'en', 'ja'),
  });
  assert.match(html, /data-int-tab="interpreter"/);
  assert.match(html, /data-int-tab="nlu"/);
  assert.match(html, /data-int-panel="interpreter"/);
  assert.match(html, /data-int-panel="nlu"/);
  assert.match(html, /data-int-lang="wearer"/);
  assert.match(html, /data-int-lang="guest"/);
  assert.match(html, /data-int-action="swap"/);
  assert.match(html, /data-int-sample="hello"/);
  assert.match(html, /data-int-hud/);
  assert.match(html, /Hello/);
  assert.match(html, /こんにちは/);
  assert.match(html, /Konnichiwa/);
  assert.match(html, /Haruka/);
  assert.match(html, /haruka/);
  assert.match(html, /47 ms TTFA/);
  assert.match(html, /int-wave-bar/);
  assert.equal((html.match(/class="int-wave-bar"/g) || []).length, TTFA_WAVEFORM_BARS);
  assert.match(html, /Airplane Mode/);
  assert.match(html, /NeuTTS Mini 1/);
});

test('buildInterpreterMarkup renders options for all 9 languages and 6 quick phrases', () => {
  const html = buildInterpreterMarkup({ tab: 'nlu', wearerLang: 'de', guestLang: 'zh' });
  for (const lang of INTERPRETER_LANGUAGES) {
    assert.ok(html.includes(`value="${lang.id}"`), `option for ${lang.id}`);
  }
  assert.equal((html.match(/data-int-sample="/g) || []).length, INTERPRETER_QUICK_PHRASES.length);
  assert.equal((html.match(/data-int-nlu-sample="/g) || []).length, INTERPRETER_NLU_SAMPLES.length);
  assert.match(html, /data-int-panel="nlu" role="tabpanel"/);
  assert.match(html, /is-hidden/);
  assert.match(html, /aria-selected="true"/);
});

test('buildInterpreterMarkup renders offline NLU command badges, JSON and executions', () => {
  const parsed = parseOfflineSpatialIntent('cinema mode and dim to 5');
  const nluResult = {
    ...parsed,
    executions: [
      { name: 'switch_mode', protocolCommand: 'switch_mode', ok: true, message: 'Switched to IMAX Cinema.' },
      { name: 'set_electrochromic_dimming', protocolCommand: 'set_electrochromic_dimming', ok: true, message: 'Dimmed to 5.' },
    ],
  };
  const html = buildInterpreterMarkup({
    tab: 'nlu',
    nluInput: parsed.utterance,
    nluResult,
    airplaneMode: true,
  });
  assert.match(html, /data-int-command="switch_mode"/);
  assert.match(html, /data-int-command="set_electrochromic_dimming"/);
  assert.match(html, /OFFLINE NLU/);
  assert.match(html, /0\.4 ms/);
  assert.match(html, /int-json/);
  assert.match(html, /Switched to IMAX Cinema\./);
  assert.match(html, /int-exec-list/);
});

test('buildInterpreterMarkup escapes user-supplied HTML in phrases and inputs', () => {
  const evil = '<img src=x onerror=alert(1)>';
  const html = buildInterpreterMarkup({
    tab: 'interpreter',
    wearerLang: 'en',
    guestLang: 'de',
    wearerText: evil,
    result: translateOffline(evil, 'en', 'de'),
  });
  assert.ok(!html.includes('<img src=x'));
  assert.ok(html.includes('&lt;img src=x onerror=alert(1)&gt;'));
  const nluHtml = buildInterpreterMarkup({
    tab: 'nlu',
    nluInput: '<script>alert(1)</script>',
    nluResult: { ...parseOfflineSpatialIntent(''), executions: [] },
  });
  assert.ok(!nluHtml.includes('<script>alert(1)</script>'));
});

test('INTERPRETER_DEMO_CSS is scoped, balanced, dark-glass additive-optics and reduced-motion aware', () => {
  assert.ok(INTERPRETER_DEMO_CSS.length > 2000);
  assert.match(INTERPRETER_DEMO_CSS, /\.int-widget/);
  assert.equal((INTERPRETER_DEMO_CSS.match(/\{/g) || []).length, (INTERPRETER_DEMO_CSS.match(/\}/g) || []).length);
  assert.match(INTERPRETER_DEMO_CSS, /prefers-reduced-motion/);
  assert.match(INTERPRETER_DEMO_CSS, /@media \(max-width: 860px\)/);
  assert.doesNotMatch(INTERPRETER_DEMO_CSS, /@import|url\s*\(/);
  assert.match(INTERPRETER_DEMO_CSS, /#ff2e58/);
  assert.match(INTERPRETER_DEMO_CSS, /#38bdf8/);
});

test('ensureInterpreterStyles injects the stylesheet once per document', () => {
  const doc = createMockDocument();
  const first = ensureInterpreterStyles(doc);
  assert.ok(first);
  assert.equal(first.id, INTERPRETER_DEMO_STYLE_ID);
  assert.equal(first.textContent, INTERPRETER_DEMO_CSS);
  assert.equal(doc._headChildren.length, 1);
  const second = ensureInterpreterStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1);
  assert.equal(ensureInterpreterStyles(null), null);
  assert.equal(ensureInterpreterStyles({}), null);
});

// ---------------------------------------------------------------------------
// 7. mountInterpreterDemo lifecycle & world integration
// ---------------------------------------------------------------------------

test('mountInterpreterDemo returns null for missing or unresolvable containers', () => {
  assert.equal(mountInterpreterDemo(null), null);
  assert.equal(mountInterpreterDemo(undefined), null);
  assert.equal(mountInterpreterDemo('#missing'), null);
  assert.equal(mountInterpreterDemo(''), null);
  assert.equal(mountInterpreterDemo(42), null);
  assert.equal(mountInterpreterDemo({}), null);
});

test('mountInterpreterDemo renders markup, injects styles and exposes the required API', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, { wearerLang: 'en', guestLang: 'ja' });
  assert.ok(demo);
  assert.equal(typeof demo.setLanguages, 'function');
  assert.equal(typeof demo.swapLanguages, 'function');
  assert.equal(typeof demo.translatePhrase, 'function');
  assert.equal(typeof demo.runOfflineCommand, 'function');
  assert.equal(typeof demo.setTab, 'function');
  assert.equal(typeof demo.getState, 'function');
  assert.equal(typeof demo.destroy, 'function');
  assert.match(container.innerHTML, /int-widget/);
  assert.match(container.innerHTML, /9-Language Live Interpreter/);
  assert.equal(doc._headChildren.length, 1);
  assert.equal(doc._headChildren[0].id, INTERPRETER_DEMO_STYLE_ID);
  assert.equal(demo.getState().wearerLang, 'en');
  assert.equal(demo.getState().guestLang, 'ja');
  assert.equal(demo.getState().airplaneMode, true);
  assert.equal(demo.getState().result.translated, 'こんにちは');
  demo.destroy();
});

test('controller setLanguages updates languages, phrase text and translation', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  const state = demo.setLanguages('es', 'fr');
  assert.equal(state.wearerLang, 'es');
  assert.equal(state.guestLang, 'fr');
  assert.equal(state.wearerText, 'Hola');
  assert.equal(state.result.translated, 'Bonjour');
  assert.equal(state.result.voiceId, 'camille');
  assert.equal(state.result.romanization, '');
  demo.destroy();
});

test('controller setLanguages accepts an object payload and ignores invalid languages', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  let state = demo.setLanguages({ wearerLang: 'de', guestLang: 'zh' });
  assert.equal(state.wearerLang, 'de');
  assert.equal(state.guestLang, 'zh');
  assert.equal(state.wearerText, 'Hallo');
  assert.equal(state.result.translated, '你好');
  assert.ok(state.result.romanization.length > 0);

  state = demo.setLanguages('xx', 'yy');
  assert.equal(state.wearerLang, 'de');
  assert.equal(state.guestLang, 'zh');
  demo.destroy();
});

test('controller swapLanguages reverses direction and phrase text', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, { wearerLang: 'en', guestLang: 'ja' });
  assert.equal(demo.getState().result.translated, 'こんにちは');
  const swapped = demo.swapLanguages();
  assert.equal(swapped.wearerLang, 'ja');
  assert.equal(swapped.guestLang, 'en');
  assert.equal(swapped.wearerText, 'こんにちは');
  assert.equal(swapped.result.translated, 'Hello');
  assert.equal(swapped.result.voiceId, 'amelia');
  const back = demo.swapLanguages();
  assert.equal(back.wearerLang, 'en');
  assert.equal(back.guestLang, 'ja');
  assert.equal(back.result.translated, 'こんにちは');
  demo.destroy();
});

test('controller translatePhrase updates custom text, detection and clears phraseId', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  const result = demo.translatePhrase('Where is the gate?');
  assert.equal(result.translated, '搭乗口はどこですか？');
  assert.ok(result.romanization.startsWith('Tōjōguchi'));
  assert.equal(result.source, 'offline-phrasebook');
  let state = demo.getState();
  assert.equal(state.wearerText, 'Where is the gate?');
  assert.equal(state.phraseId, 'where-is-gate');
  assert.equal(state.detectedLang, 'en');

  const custom = demo.translatePhrase('Hello, thank you!', 'en', 'de');
  assert.equal(custom.translated, 'Hallo, Danke!');
  assert.equal(custom.source, 'offline-glossary');
  state = demo.getState();
  assert.equal(state.wearerLang, 'en');
  assert.equal(state.guestLang, 'de');
  assert.equal(state.phraseId, null);
  assert.ok(state.translateCount >= 2);
  demo.destroy();
});

test('controller translatePhrase supports object payloads and returns isolated clones', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  const first = demo.translatePhrase({ text: 'Thank you', fromLang: 'en', toLang: 'ko' });
  assert.equal(first.translated, '감사합니다');
  assert.equal(first.voiceId, 'minji');
  first.translated = 'MUTATED';
  assert.notEqual(demo.getState().result.translated, 'MUTATED');
  assert.equal(demo.getState().result.translated, '감사합니다');
  demo.destroy();
});

test('controller setTab switches tabs, accepts aliases and rejects unknown tabs', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  assert.equal(demo.getState().tab, 'interpreter');
  assert.equal(demo.setTab('nlu'), 'nlu');
  assert.equal(demo.getState().tab, 'nlu');
  assert.equal(demo.setTab('offline'), 'nlu');
  assert.equal(demo.setTab('live'), 'interpreter');
  assert.equal(demo.getState().tab, 'interpreter');
  assert.equal(demo.setTab('bogus'), null);
  assert.equal(demo.getState().tab, 'interpreter');
  demo.destroy();
});

test('controller setAirplaneMode toggles the offline badge state', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  assert.equal(demo.getState().airplaneMode, true);
  assert.equal(demo.setAirplaneMode(false), false);
  assert.equal(demo.getState().airplaneMode, false);
  assert.equal(demo.setAirplaneMode(true), true);
  assert.equal(demo.getState().airplaneMode, true);
  demo.destroy();
});

test('controller runOfflineCommand parses commands without a world and marks them simulated', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  const result = demo.runOfflineCommand('cinema mode and dim to 5');
  assert.equal(result.ok, true);
  assert.equal(result.latencyMs, 0.4);
  assert.equal(result.worldAttached, false);
  assert.equal(result.commands.length, 2);
  assert.equal(result.executions.length, 2);
  assert.ok(result.executions.every((exec) => exec.ok === true && exec.simulated === true));
  const state = demo.getState();
  assert.equal(state.tab, 'nlu');
  assert.equal(state.nluRunCount, 1);
  assert.equal(state.nluHistory.length, 1);
  assert.equal(state.nluHistory[0].commandCount, 2);
  demo.destroy();
});

test('controller runOfflineCommand executes parsed commands through a supplied world', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const world = createFakeWorld();
  const demo = mountInterpreterDemo(container, { world });
  const result = demo.runOfflineCommand('Open Discord, Steam Link, and Blood Hunt in a gaming cockpit');
  assert.equal(result.worldAttached, true);
  assert.equal(world.calls.length, 4);
  assert.deepEqual(world.calls.map((call) => call.name), [
    'open_app', 'open_app', 'open_app', 'arrange_workspace',
  ]);
  assert.deepEqual(world.calls[3].args, { layout: 'gaming_cockpit' });
  assert.ok(world.calls.every((call) => call.meta.source === 'offline-nlu'));
  assert.ok(result.executions.every((exec) => exec.ok === true && exec.simulated === false));
  demo.destroy();
});

test('controller maps prompt aliases to real protocol commands for world execution', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const world = createFakeWorld();
  const demo = mountInterpreterDemo(container, { world });
  demo.runOfflineCommand('close Discord');
  demo.runOfflineCommand('Recenter workspace and dim to 3');
  assert.deepEqual(world.calls.map((call) => call.name), [
    'close_app',
    'recenter_space',
    'set_electrochromic_dimming',
  ]);
  assert.deepEqual(world.calls[0].args, { titleMatch: 'Discord' });
  assert.deepEqual(world.calls[1].args, { includePinned: false });
  assert.deepEqual(world.calls[2].args, { level: 3 });
  demo.destroy();
});

test('controller runOfflineCommand integrates live with the real SpatialWorld simulator', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const world = new SpatialWorld();
  const demo = mountInterpreterDemo(container, { world });

  const result = demo.runOfflineCommand('Switch to IMAX Cinema and dim lenses to 5');
  assert.equal(result.executions.length, 2);
  assert.ok(result.executions.every((exec) => exec.ok === true));
  assert.equal(world.mode, 'imax_cinema');
  assert.equal(world.dimming, 5);

  const openResult = demo.runOfflineCommand('Open Discord, Steam Link, and Blood Hunt in a gaming cockpit');
  assert.ok(openResult.executions.every((exec) => exec.ok === true));
  assert.equal(world.layout, 'gaming_cockpit');
  assert.ok(world.windows.length >= 3);

  const recenter = demo.runOfflineCommand('Recenter my workspace');
  assert.equal(recenter.executions[0].ok, true);
  assert.equal(recenter.executions[0].protocolCommand, 'recenter_space');

  const close = demo.runOfflineCommand('close Discord');
  assert.equal(close.executions[0].ok, true);
  assert.equal(close.executions[0].protocolCommand, 'close_app');
  demo.destroy();
});

test('controller reports failed world executions without throwing', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const world = new SpatialWorld();
  const demo = mountInterpreterDemo(container, { world });
  // close_app with a titleMatch for an unopened app still returns a record; unknown command path is covered by fake world below.
  const failingWorld = { execute() { throw new Error('boom'); } };
  const demo2 = mountInterpreterDemo(createMockContainer(createMockDocument()), { world: failingWorld });
  const result = demo2.runOfflineCommand('cinema mode');
  assert.equal(result.executions[0].ok, false);
  assert.match(result.executions[0].message, /boom/);
  demo.destroy();
  demo2.destroy();
});

test('controller nluHistory keeps the latest 8 runs', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  for (let i = 0; i < 11; i += 1) demo.runOfflineCommand(`dim to ${i % 6}`);
  const history = demo.getState().nluHistory;
  assert.equal(history.length, 8);
  assert.equal(history[history.length - 1].utterance, 'dim to 4');
  assert.equal(demo.getState().nluRunCount, 11);
  demo.destroy();
});

test('controller getState returns an isolated snapshot', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  const snap = demo.getState();
  snap.wearerLang = 'zh';
  snap.result.translated = 'MUTATED';
  snap.nluHistory.push({ utterance: 'fake' });
  const fresh = demo.getState();
  assert.equal(fresh.wearerLang, 'en');
  assert.notEqual(fresh.result.translated, 'MUTATED');
  assert.equal(fresh.nluHistory.length, 0);
  demo.destroy();
});

test('controller respects initial options for tab, languages, airplane mode and text', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {
    tab: 'nlu',
    wearerLang: 'de',
    guestLang: 'it',
    airplaneMode: false,
    wearerText: 'Hallo',
    nluInput: 'dim to 2',
  });
  const state = demo.getState();
  assert.equal(state.tab, 'nlu');
  assert.equal(state.wearerLang, 'de');
  assert.equal(state.guestLang, 'it');
  assert.equal(state.airplaneMode, false);
  assert.equal(state.wearerText, 'Hallo');
  assert.equal(state.result.translated, 'Ciao');
  assert.equal(state.nluInput, 'dim to 2');
  assert.equal(state.phraseId, 'hello');
  demo.destroy();
});

test('controller destroy clears markup, removes listeners and makes methods inert', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountInterpreterDemo(container, {});
  assert.ok(container._listeners.get('click').length >= 1);
  assert.equal(demo.destroy(), true);
  assert.equal(container.innerHTML, '');
  assert.equal((container._listeners.get('click') || []).length, 0);
  assert.equal((container._listeners.get('change') || []).length, 0);
  assert.equal((container._listeners.get('input') || []).length, 0);
  assert.equal((container._listeners.get('submit') || []).length, 0);
  assert.equal(demo.getState().destroyed, true);
  assert.equal(demo.setLanguages('fr', 'de'), null);
  assert.equal(demo.swapLanguages(), null);
  assert.equal(demo.translatePhrase('Hello'), null);
  assert.equal(demo.runOfflineCommand('dim to 5'), null);
  assert.equal(demo.setTab('nlu'), null);
  assert.equal(demo.setAirplaneMode(false), null);
  assert.equal(demo.destroy(), false);
});

test('re-mounting the same container destroys the previous controller first', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const first = mountInterpreterDemo(container, { wearerLang: 'en', guestLang: 'ja' });
  const firstState = first.getState();
  const second = mountInterpreterDemo(container, { wearerLang: 'fr', guestLang: 'de' });
  assert.equal(first.getState().destroyed, true);
  assert.equal(second.getState().destroyed, false);
  assert.equal(second.getState().wearerLang, 'fr');
  assert.equal(second.getState().guestLang, 'de');
  assert.equal(first.getState().wearerLang, firstState.wearerLang);
  // Only one style node is ever injected per document.
  assert.equal(doc._headChildren.length, 1);
  second.destroy();
});
