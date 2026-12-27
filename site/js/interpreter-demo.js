// Blood Aura — Interactive 9-Language Live Face-to-Face Interpreter &
// Offline Airplane-Mode NLU Demo.
//
// Standalone, zero-dependency ES module for the Blood Aura marketing site.
// Pure helpers (`INTERPRETER_LANGUAGES`, `detectLanguage`,
// `OFFLINE_PHRASEBOOK`, `translateOffline`, `parseOfflineSpatialIntent`, ...)
// are safe to import from Node tests and headless hosts: no DOM access happens
// at import time. `mountInterpreterDemo(containerEl, { world })` renders an
// obsidian-glass additive-optics widget with two tabs:
//   1. 9-Language Live Interpreter — dual-line HUD subtitles, romanization,
//      local NeuTTS Mini 1 voice badge and a simulated 47 ms TTFA waveform.
//   2. Airplane-Mode Offline NLU — natural spatial commands parsed locally in
//      0.4 ms into protocol command badges, optionally executed live through
//      the supplied `world.execute(...)`.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const DEVICE_NAME = 'XREAL Aura';
export const INTERPRETER_DEMO_STYLE_ID = 'interpreter-demo-styles';
export const STYLE_ELEMENT_ID = INTERPRETER_DEMO_STYLE_ID;

/** NeuTTS Mini 1 time-to-first-audio on Snapdragon Reality Elite (CPU). */
export const NEUTTS_TTFA_MS = 47;
/** Offline on-device translation lookup + fragment pass. */
export const OFFLINE_TRANSLATE_LATENCY_MS = 8.4;
/** Offline spatial NLU execution budget. */
export const OFFLINE_NLU_EXECUTION_MS = 0.4;
/** Number of bars drawn in the simulated TTFA waveform. */
export const TTFA_WAVEFORM_BARS = 28;

export const INTERPRETER_TABS = Object.freeze(['interpreter', 'nlu']);

/** Nine languages, ten locales — matches the NeuTTS Mini 1 built-in matrix. */
export const INTERPRETER_LANGUAGES = Object.freeze([
  Object.freeze({
    id: 'en',
    name: 'English',
    nativeName: 'English',
    locale: 'en-US',
    protocolLocale: 'en',
    voiceId: 'amelia',
    voiceName: 'Amelia',
    flag: '🇺🇸',
    badge: 'EN',
    tag: 'EN',
    accent: '#ff2e58',
  }),
  Object.freeze({
    id: 'de',
    name: 'German',
    nativeName: 'Deutsch',
    locale: 'de-DE',
    protocolLocale: 'de',
    voiceId: 'jonas',
    voiceName: 'Jonas',
    flag: '🇩🇪',
    badge: 'DE',
    tag: 'DE',
    accent: '#f5c451',
  }),
  Object.freeze({
    id: 'es',
    name: 'Spanish',
    nativeName: 'Español',
    locale: 'es-ES',
    protocolLocale: 'es',
    voiceId: 'lucia',
    voiceName: 'Lucía',
    flag: '🇪🇸',
    badge: 'ES',
    tag: 'ES',
    accent: '#ffb347',
  }),
  Object.freeze({
    id: 'fr',
    name: 'French',
    nativeName: 'Français',
    locale: 'fr-FR',
    protocolLocale: 'fr',
    voiceId: 'camille',
    voiceName: 'Camille',
    flag: '🇫🇷',
    badge: 'FR',
    tag: 'FR',
    accent: '#a78bfa',
  }),
  Object.freeze({
    id: 'it',
    name: 'Italian',
    nativeName: 'Italiano',
    locale: 'it-IT',
    protocolLocale: 'it',
    voiceId: 'giulia',
    voiceName: 'Giulia',
    flag: '🇮🇹',
    badge: 'IT',
    tag: 'IT',
    accent: '#2dffb3',
  }),
  Object.freeze({
    id: 'ja',
    name: 'Japanese',
    nativeName: '日本語',
    locale: 'ja-JP',
    protocolLocale: 'ja',
    voiceId: 'haruka',
    voiceName: 'Haruka',
    flag: '🇯🇵',
    badge: 'JA',
    tag: 'JA',
    accent: '#ff6b8b',
  }),
  Object.freeze({
    id: 'ko',
    name: 'Korean',
    nativeName: '한국어',
    locale: 'ko-KR',
    protocolLocale: 'ko',
    voiceId: 'minji',
    voiceName: 'Minji',
    flag: '🇰🇷',
    badge: 'KO',
    tag: 'KO',
    accent: '#38bdf8',
  }),
  Object.freeze({
    id: 'pt',
    name: 'Portuguese',
    nativeName: 'Português',
    locale: 'pt-BR',
    protocolLocale: 'pt',
    voiceId: 'rafael',
    voiceName: 'Rafael',
    flag: '🇧🇷',
    badge: 'PT',
    tag: 'PT',
    accent: '#34d399',
  }),
  Object.freeze({
    id: 'zh',
    name: 'Chinese',
    nativeName: '中文',
    locale: 'zh-CN',
    protocolLocale: 'zh',
    voiceId: 'wei',
    voiceName: 'Wei',
    flag: '🇨🇳',
    badge: 'ZH',
    tag: 'ZH',
    accent: '#facc15',
  }),
]);

export const LANGUAGE_BY_ID = Object.freeze(
  Object.fromEntries(INTERPRETER_LANGUAGES.map((language) => [language.id, language])),
);
export const INTERPRETER_LANGUAGE_IDS = Object.freeze(INTERPRETER_LANGUAGES.map((language) => language.id));

const LANGUAGE_ALIASES = Object.freeze({
  en: 'en',
  'en us': 'en',
  'en-us': 'en',
  'en gb': 'en',
  'en-gb': 'en',
  english: 'en',
  american: 'en',
  british: 'en',
  de: 'de',
  'de de': 'de',
  'de-de': 'de',
  german: 'de',
  deutsch: 'de',
  es: 'es',
  'es-es': 'es',
  spanish: 'es',
  espanol: 'es',
  castellano: 'es',
  fr: 'fr',
  'fr-fr': 'fr',
  french: 'fr',
  francais: 'fr',
  it: 'it',
  'it-it': 'it',
  italian: 'it',
  italiano: 'it',
  ja: 'ja',
  jp: 'ja',
  'ja-jp': 'ja',
  japanese: 'ja',
  nihongo: 'ja',
  ko: 'ko',
  kr: 'ko',
  'ko-kr': 'ko',
  korean: 'ko',
  hangul: 'ko',
  pt: 'pt',
  'pt-br': 'pt',
  'pt-pt': 'pt',
  portuguese: 'pt',
  portugues: 'pt',
  zh: 'zh',
  cn: 'zh',
  'zh-cn': 'zh',
  'zh-tw': 'zh',
  chinese: 'zh',
  mandarin: 'zh',
  putonghua: 'zh',
});

function stripDiacritics(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/ß/g, 'ss')
    .replace(/œ/g, 'oe')
    .replace(/æ/g, 'ae');
}

/** Resolve a loose language id / name / native name / locale to a 2-letter id. */
export function resolveLanguageId(input) {
  if (input == null) return null;
  const raw = String(input).trim();
  if (!raw) return null;
  if (LANGUAGE_BY_ID[raw]) return raw;
  const slashed = raw.toLowerCase().replace(/_/g, '-');
  if (LANGUAGE_BY_ID[slashed]) return slashed;
  const norm = stripDiacritics(raw).toLowerCase().replace(/[_-]+/g, ' ').replace(/\s+/g, ' ').trim();
  if (LANGUAGE_ALIASES[norm]) return LANGUAGE_ALIASES[norm];
  const hit = INTERPRETER_LANGUAGES.find((language) =>
    stripDiacritics(language.nativeName).toLowerCase() === norm ||
    language.name.toLowerCase() === norm ||
    language.locale.toLowerCase() === raw.toLowerCase(),
  );
  return hit ? hit.id : null;
}

/** Return the frozen language record for an id/alias, or null. */
export function getLanguage(input) {
  const id = resolveLanguageId(input);
  return id ? LANGUAGE_BY_ID[id] : null;
}

/* ── 1. Deterministic 9-language script + diacritic + function-word detector ─ */

const LANGUAGE_WORD_SETS = Object.freeze({
  en: new Set([
    'the', 'and', 'is', 'are', 'what', 'where', 'how', 'hello', 'hi', 'thanks', 'thank', 'please',
    'you', 'this', 'that', 'with', 'from', 'have', 'good', 'morning', 'evening', 'open', 'close',
    'switch', 'dim', 'flight', 'gate', 'water', 'menu', 'left', 'right', 'straight', 'hotel',
    'restroom', 'bathroom', 'table', 'for', 'two', 'check', 'my', 'your', 'can', 'see', 'to',
    'of', 'in', 'on', 'it', 'we', 'they', 'want', 'need', 'time', 'boarding', 'passport', 'delayed',
    'recenter', 'workspace', 'volume', 'mute', 'brightness', 'lenses', 'cinema', 'gaming',
  ]),
  de: new Set([
    'der', 'die', 'das', 'und', 'ist', 'nicht', 'ich', 'du', 'wir', 'mit', 'fur', 'auf', 'ein',
    'eine', 'einen', 'wie', 'wo', 'danke', 'bitte', 'hallo', 'guten', 'tag', 'geht', 'dir', 'mein',
    'meine', 'flug', 'verspatung', 'wasser', 'rechnung', 'offne', 'wechsle', 'zentriere', 'nachste',
    'links', 'geradeaus', 'hotel', 'gate', 'immer', 'nur', 'auch', 'sehr', 'kann', 'mussen',
  ]),
  es: new Set([
    'los', 'las', 'que', 'por', 'para', 'con', 'no', 'esta', 'estas', 'hola', 'gracias', 'donde',
    'como', 'buenos', 'dias', 'abre', 'cambia', 'cual', 'hora', 'vuelo', 'retrasado', 'agua',
    'cuenta', 'lentes', 'nivel', 'cinco', 'gira', 'izquierda', 'esquina', 'sigue', 'recto', 'hotel',
    'bano', 'servicios', 'puedo', 'ver', 'mesa', 'dos', 'favor', 'atenuar', 'puerta', 'embarque',
    'donde', 'estan', 'tengo', 'quiero', 'necesito', 'cuanto', 'lejos', 'mi', 'tu', 'su',
  ]),
  fr: new Set([
    'les', 'des', 'et', 'est', 'une', 'je', 'tu', 'vous', 'nous', 'avec', 'pour', 'pas', 'dans',
    'bonjour', 'merci', 'ou', 'comment', 'allez', 'ouvre', 'ouvrir', 'passer', 'attenuer',
    'lentilles', 'niveau', 'cinq', 'tournez', 'gauche', 'coin', 'tout', 'droit', 'hotel',
    'toilettes', 'passe', 'voir', 'carte', 'eau', 'addition', 'combien', 'loin', 'quelle', 'heure',
    'embarquement', 'porte', 'mon', 'vol', 'retarde', 'passeport', 'ici', 'voici', 's il', 'vous',
    'plait', 'suivant', 'prochain', 'puis', 'aussi',
  ]),
  it: new Set([
    'il', 'lo', 'gli', 'che', 'di', 'per', 'con', 'non', 'sono', 'ciao', 'grazie', 'dove', 'come',
    'buongiorno', 'apri', 'passa', 'tutto', 'dritto', 'dov', 'stai', 'tavolo', 'due', 'favore',
    'acqua', 'conto', 'attenua', 'lenti', 'livello', 'cinque', 'gira', 'sinistra', 'prossimo',
    'angolo', 'vai', 'sempre', 'hotel', 'bagno', 'posso', 'vedere', 'menu', 'volo', 'ritardo',
    'passaporto', 'ecco', 'quanto', 'dista', 'ora', 'imbarco', 'porta', 'mio', 'mia', 'dove',
    'quale', 'questo', 'questa', 'anche', 'molto', 'perche', 'no', 'si', 'bene', 'prego', 'scusi',
    'cosa', 'quando',
  ]),
  pt: new Set([
    'os', 'as', 'que', 'em', 'um', 'uma', 'para', 'com', 'nao', 'ola', 'obrigado', 'obrigada',
    'onde', 'como', 'bom', 'dia', 'abrir', 'mude', 'voce', 'esta', 'fica', 'portao', 'embarque',
    'horas', 'voo', 'atrasado', 'aqui', 'passaporte', 'mesa', 'dois', 'favor', 'cardapio', 'agua',
    'conta', 'escurecer', 'lentes', 'nivel', 'cinco', 'vire', 'esquerda', 'proxima', 'esquina',
    'siga', 'frente', 'hotel', 'banheiro', 'distancia', 'quanto', 'longe', 'meu', 'minha', 'seu',
    'sua', 'tambem', 'muito', 'obrigada',
  ]),
});

const DETECT_ORDER = Object.freeze(['en', 'de', 'es', 'fr', 'it', 'pt']);

function diacriticSignal(raw, lang) {
  const count = (re) => (raw.match(re) || []).length;
  if (lang === 'en') return 0;
  if (lang === 'de') return count(/[äöüß]/gi) * 1.6;
  if (lang === 'es') return count(/[ñ¿¡]/g) * 2.6 + count(/[áéíóú]/gi) * 0.3;
  if (lang === 'fr') return count(/[œçëïÿ]/gi) * 2.1 + count(/[àâéèêîôûù]/gi) * 0.32;
  if (lang === 'it') return count(/[ìò]/gi) * 1.2 + count(/[àèéù]/gi) * 0.16;
  if (lang === 'pt') return count(/[ãõ]/gi) * 2.4 + count(/ç/gi) * 0.45 + count(/[áâíóú]/gi) * 0.32;
  return 0;
}

function tokenizeWords(raw) {
  const tokens = stripDiacritics(raw)
    .toLowerCase()
    .replace(/[’‘]/g, "'")
    .replace(/[^a-z']+/g, ' ')
    .split(/\s+/)
    .filter(Boolean);
  const out = [];
  for (const token of tokens) {
    if (token.includes("'")) {
      for (const part of token.split("'")) if (part) out.push(part);
    } else {
      out.push(token);
    }
  }
  return out;
}

/**
 * Deterministic language detector across all nine NeuTTS languages.
 * Script detection handles Japanese kana, Korean Hangul and Han-only Chinese.
 * Latin languages score unique diacritics plus high-signal function words.
 * Returns a 2-letter language id (`en` when no signal is found).
 */
export function detectLanguage(text) {
  const raw = String(text ?? '');
  if (!raw.trim()) return 'en';
  if (/[\u3040-\u309f\u30a0-\u30ff]/.test(raw)) return 'ja';
  if (/[\uac00-\ud7af\u1100-\u11ff\u3130-\u318f]/.test(raw)) return 'ko';
  if (/[\u4e00-\u9fff\u3400-\u4dbf]/.test(raw)) return 'zh';

  const tokens = tokenizeWords(raw);
  let bestLang = 'en';
  let bestScore = 0;
  for (const lang of DETECT_ORDER) {
    const words = LANGUAGE_WORD_SETS[lang];
    let score = diacriticSignal(raw, lang);
    for (const token of tokens) {
      if (words.has(token)) score += 1;
    }
    // Small tie-break preference for English when a term is shared.
    if (lang === 'en' && score > 0) score += 0.05;
    if (score > bestScore + 1e-9) {
      bestScore = score;
      bestLang = lang;
    }
  }
  return bestScore > 0 ? bestLang : 'en';
}

/* ── 2. Built-in offline phrasebook (all 9 languages) ─────────────────────── */

function phrase(id, category, icon, translations, romanizations = {}) {
  return Object.freeze({
    id,
    category,
    icon,
    translations: Object.freeze({ ...translations }),
    romanizations: Object.freeze({ ...romanizations }),
  });
}

export const PHRASEBOOK_CATEGORIES = Object.freeze([
  Object.freeze({ id: 'greetings', label: 'Greetings', icon: '👋' }),
  Object.freeze({ id: 'travel', label: 'Travel & Airport', icon: '✈️' }),
  Object.freeze({ id: 'dining', label: 'Dining', icon: '🍽️' }),
  Object.freeze({ id: 'xr', label: 'XR Demo', icon: '🥽' }),
  Object.freeze({ id: 'directions', label: 'Directions', icon: '🧭' }),
]);

/** 20 built-in phrase quads/pairs covering greetings, airport, dining, XR, directions. */
export const OFFLINE_PHRASEBOOK = Object.freeze([
  phrase('hello', 'greetings', '👋', {
    en: 'Hello',
    de: 'Hallo',
    es: 'Hola',
    fr: 'Bonjour',
    it: 'Ciao',
    ja: 'こんにちは',
    ko: '안녕하세요',
    pt: 'Olá',
    zh: '你好',
  }, { ja: 'Konnichiwa', ko: 'Annyeonghaseyo', zh: 'Nǐ hǎo' }),
  phrase('thank-you', 'greetings', '🙏', {
    en: 'Thank you',
    de: 'Danke',
    es: 'Gracias',
    fr: 'Merci',
    it: 'Grazie',
    ja: 'ありがとうございます',
    ko: '감사합니다',
    pt: 'Obrigado',
    zh: '谢谢',
  }, { ja: 'Arigatō gozaimasu', ko: 'Gamsahamnida', zh: 'Xièxie' }),
  phrase('how-are-you', 'greetings', '😊', {
    en: 'How are you?',
    de: 'Wie geht es dir?',
    es: '¿Cómo estás?',
    fr: 'Comment allez-vous ?',
    it: 'Come stai?',
    ja: 'お元気ですか？',
    ko: '어떻게 지내세요?',
    pt: 'Como você está?',
    zh: '你好吗？',
  }, { ja: 'O-genki desu ka?', ko: 'Eotteoke jinaeseyo?', zh: 'Nǐ hǎo ma?' }),
  phrase('goodbye', 'greetings', '👋', {
    en: 'Goodbye',
    de: 'Auf Wiedersehen',
    es: 'Adiós',
    fr: 'Au revoir',
    it: 'Arrivederci',
    ja: 'さようなら',
    ko: '안녕히 가세요',
    pt: 'Até logo',
    zh: '再见',
  }, { ja: 'Sayōnara', ko: 'Annyeonghi gaseyo', zh: 'Zàijiàn' }),
  phrase('where-is-gate', 'travel', '🛫', {
    en: 'Where is the gate?',
    de: 'Wo ist das Gate?',
    es: '¿Dónde está la puerta de embarque?',
    fr: "Où est la porte d'embarquement ?",
    it: "Dov'è il gate?",
    ja: '搭乗口はどこですか？',
    ko: '탑승구가 어디예요?',
    pt: 'Onde fica o portão de embarque?',
    zh: '登机口在哪里？',
  }, { ja: 'Tōjōguchi wa doko desu ka?', ko: 'Tapseunggu-ga eodiyeyo?', zh: 'Dēngjīkǒu zài nǎlǐ?' }),
  phrase('boarding-time', 'travel', '🕒', {
    en: 'What time is boarding?',
    de: 'Wann ist das Boarding?',
    es: '¿A qué hora es el abordaje?',
    fr: "À quelle heure est l'embarquement ?",
    it: "A che ora è l'imbarco?",
    ja: '搭乗時間は何時ですか？',
    ko: '탑승 시간은 몇 시예요?',
    pt: 'Que horas é o embarque?',
    zh: '几点开始登机？',
  }, { ja: 'Tōjō jikan wa nanji desu ka?', ko: 'Tapseung sigan-eun myeot siyeyo?', zh: 'Jǐ diǎn kāishǐ dēngjī?' }),
  phrase('flight-delayed', 'travel', '⚠️', {
    en: 'My flight is delayed',
    de: 'Mein Flug hat Verspätung',
    es: 'Mi vuelo está retrasado',
    fr: 'Mon vol est retardé',
    it: 'Il mio volo è in ritardo',
    ja: '飛行機が遅れています',
    ko: '비행기가 지연됐어요',
    pt: 'Meu voo está atrasado',
    zh: '我的航班延误了',
  }, { ja: 'Hikōki ga okurete imasu', ko: 'Bihaenggi-ga jiyeon-dwaesseoyo', zh: 'Wǒ de hángbān yánwù le' }),
  phrase('passport', 'travel', '🛂', {
    en: 'Here is my passport',
    de: 'Hier ist mein Reisepass',
    es: 'Aquí está mi pasaporte',
    fr: 'Voici mon passeport',
    it: 'Ecco il mio passaporto',
    ja: 'パスポートはこちらです',
    ko: '여권 여기 있습니다',
    pt: 'Aqui está o meu passaporte',
    zh: '这是我的护照',
  }, { ja: 'Pasupōto wa kochira desu', ko: 'Yeogwon yeogi itseumnida', zh: 'Zhè shì wǒ de hùzhào' }),
  phrase('table-for-two', 'dining', '🍽️', {
    en: 'Table for two, please',
    de: 'Einen Tisch für zwei, bitte',
    es: 'Una mesa para dos, por favor',
    fr: "Une table pour deux, s'il vous plaît",
    it: 'Un tavolo per due, per favore',
    ja: '二人用の席をお願いします',
    ko: '두 명 자리 부탁드려요',
    pt: 'Uma mesa para dois, por favor',
    zh: '请给我们一张两人桌',
  }, { ja: 'Futari-yō no seki o onegaishimasu', ko: 'Du myeong jari butakdeuryeoyo', zh: 'Qǐng gěi wǒmen yī zhāng liǎng rén zhuō' }),
  phrase('menu', 'dining', '📋', {
    en: 'Can I see the menu?',
    de: 'Kann ich die Speisekarte sehen?',
    es: '¿Puedo ver el menú?',
    fr: 'Puis-je voir la carte ?',
    it: 'Posso vedere il menù?',
    ja: 'メニューを見せてもらえますか？',
    ko: '메뉴판 좀 보여 주세요',
    pt: 'Posso ver o cardápio?',
    zh: '可以看一下菜单吗？',
  }, { ja: 'Menyū o misete moraemasu ka?', ko: 'Menyupan jom boyeo juseyo', zh: 'Kěyǐ kàn yīxià càidān ma?' }),
  phrase('water', 'dining', '💧', {
    en: 'Water, please',
    de: 'Wasser, bitte',
    es: 'Agua, por favor',
    fr: "De l'eau, s'il vous plaît",
    it: 'Acqua, per favore',
    ja: 'お水をください',
    ko: '물 주세요',
    pt: 'Água, por favor',
    zh: '请给我水',
  }, { ja: 'O-mizu o kudasai', ko: 'Mul juseyo', zh: 'Qǐng gěi wǒ shuǐ' }),
  phrase('check', 'dining', '🧾', {
    en: 'The check, please',
    de: 'Die Rechnung, bitte',
    es: 'La cuenta, por favor',
    fr: "L'addition, s'il vous plaît",
    it: 'Il conto, per favore',
    ja: 'お会計をお願いします',
    ko: '계산서 주세요',
    pt: 'A conta, por favor',
    zh: '请结账',
  }, { ja: 'O-kaikei o onegaishimasu', ko: 'Gyesanseo juseyo', zh: 'Qǐng jiézhàng' }),
  phrase('switch-to-cinema', 'xr', '🎬', {
    en: 'Switch to IMAX Cinema',
    de: 'Wechsle zu IMAX Kino',
    es: 'Cambia a Cine IMAX',
    fr: 'Passer au cinéma IMAX',
    it: 'Passa al cinema IMAX',
    ja: 'IMAXシネマに切り替えて',
    ko: 'IMAX 시네마로 전환해 줘',
    pt: 'Mudar para Cinema IMAX',
    zh: '切换到IMAX影院',
  }, { ja: 'IMAX shinema ni kirikaete', ko: 'IMAX sinema-ro jeonhwanhae jwo', zh: 'Qiēhuàn dào IMAX yǐngyuàn' }),
  phrase('dim-lenses', 'xr', '🕶️', {
    en: 'Dim the lenses to level five',
    de: 'Dimme die Gläser auf Stufe fünf',
    es: 'Atenúa las lentes al nivel cinco',
    fr: 'Atténuer les verres au niveau cinq',
    it: 'Attenua le lenti al livello cinque',
    ja: 'レンズをレベル5まで暗くして',
    ko: '렌즈를 5단계로 어둡게 해 줘',
    pt: 'Escurecer as lentes para o nível cinco',
    zh: '把镜片调暗到五级',
  }, { ja: 'Renzu o reberu go made kuraku shite', ko: 'Renzu-reul 5-dangyero eodupge hae jwo', zh: 'Bǎ jìngpiàn tiáo àn dào wǔ jí' }),
  phrase('open-apps', 'xr', '🚀', {
    en: 'Open Discord and Blood Hunt',
    de: 'Öffne Discord und Blood Hunt',
    es: 'Abre Discord y Blood Hunt',
    fr: 'Ouvre Discord et Blood Hunt',
    it: 'Apri Discord e Blood Hunt',
    ja: 'DiscordとBlood Huntを開いて',
    ko: 'Discord와 Blood Hunt를 열어 줘',
    pt: 'Abrir Discord e Blood Hunt',
    zh: '打开Discord和Blood Hunt',
  }, { ja: 'Discord to Blood Hunt o hiraite', ko: 'Discord-wa Blood Hunt-reul yeoreo jwo', zh: 'Dǎkāi Discord hé Blood Hunt' }),
  phrase('recenter', 'xr', '🎯', {
    en: 'Recenter my workspace',
    de: 'Zentriere meinen Arbeitsbereich neu',
    es: 'Recentra mi espacio de trabajo',
    fr: 'Recentrer mon espace de travail',
    it: 'Ricentra la mia area di lavoro',
    ja: 'ワークスペースを中央に戻して',
    ko: '작업 공간을 중앙으로 맞춰 줘',
    pt: 'Recentralizar minha área de trabalho',
    zh: '将工作区重新居中',
  }, { ja: 'Wākusupēsu o chūō ni modoshite', ko: 'Jageop gonggan-eul jungang-euro matchwo jwo', zh: 'Jiāng gōngzuòqū chóngxīn jūzhōng' }),
  phrase('where-is-bathroom', 'directions', '🚻', {
    en: 'Where is the restroom?',
    de: 'Wo ist die Toilette?',
    es: '¿Dónde está el baño?',
    fr: 'Où sont les toilettes ?',
    it: "Dov'è il bagno?",
    ja: 'トイレはどこですか？',
    ko: '화장실이 어디예요?',
    pt: 'Onde fica o banheiro?',
    zh: '洗手间在哪里？',
  }, { ja: 'Toire wa doko desu ka?', ko: 'Hwajangsil-i eodiyeyo?', zh: 'Xǐshǒujiān zài nǎlǐ?' }),
  phrase('turn-left', 'directions', '⬅️', {
    en: 'Turn left at the next corner',
    de: 'Biegen Sie an der nächsten Ecke links ab',
    es: 'Gira a la izquierda en la próxima esquina',
    fr: 'Tournez à gauche au prochain coin',
    it: 'Svolta a sinistra al prossimo angolo',
    ja: '次の角を左に曲がってください',
    ko: '다음 모퉁이에서 왼쪽으로 도세요',
    pt: 'Vire à esquerda na próxima esquina',
    zh: '在下一个路口左转',
  }, { ja: 'Tsugi no kado o hidari ni magatte kudasai', ko: 'Daeum motung-ieseo oenjjog-euro doseyo', zh: 'Zài xià yīgè lùkǒu zuǒzhuǎn' }),
  phrase('straight-ahead', 'directions', '⬆️', {
    en: 'Go straight ahead',
    de: 'Gehen Sie geradeaus',
    es: 'Sigue derecho',
    fr: 'Allez tout droit',
    it: 'Vai sempre dritto',
    ja: 'まっすぐ進んでください',
    ko: '똑바로 가세요',
    pt: 'Siga em frente',
    zh: '一直往前走',
  }, { ja: 'Massugu susunde kudasai', ko: 'Ttokbaro gaseyo', zh: 'Yīzhí wǎng qián zǒu' }),
  phrase('how-far', 'directions', '📍', {
    en: 'How far is the hotel?',
    de: 'Wie weit ist das Hotel?',
    es: '¿Qué tan lejos está el hotel?',
    fr: "À quelle distance est l'hôtel ?",
    it: "Quanto dista l'hotel?",
    ja: 'ホテルまでどのくらいですか？',
    ko: '호텔까지 얼마나 멀어요?',
    pt: 'Qual é a distância do hotel?',
    zh: '酒店有多远？',
  }, { ja: 'Hoteru made dono kurai desu ka?', ko: 'Hotel-kkaji eolmana meoreoyo?', zh: 'Jiǔdiàn yǒu duō yuǎn?' }),
]);

export const PHRASEBOOK_BY_ID = Object.freeze(
  Object.fromEntries(OFFLINE_PHRASEBOOK.map((entry) => [entry.id, entry])),
);

function normalizeLookup(text) {
  return stripDiacritics(String(text ?? ''))
    .toLowerCase()
    .replace(/[’‘]/g, "'")
    .replace(/[“”]/g, '"')
    .replace(/[^\p{L}\p{N}']+/gu, ' ')
    .replace(/'/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

const PHRASE_LOOKUP = new Map();
for (const entry of OFFLINE_PHRASEBOOK) {
  for (const lang of INTERPRETER_LANGUAGE_IDS) {
    const key = `${lang}:${normalizeLookup(entry.translations[lang])}`;
    if (!PHRASE_LOOKUP.has(key)) PHRASE_LOOKUP.set(key, entry);
  }
}

/** Find the phrasebook entry matching `text` in a source language, or null. */
export function findPhraseEntry(text, lang = detectLanguage(text)) {
  const from = resolveLanguageId(lang) || detectLanguage(text);
  const key = `${from}:${normalizeLookup(text)}`;
  return PHRASE_LOOKUP.get(key) || null;
}

/** Return every phrasebook entry in a category (or all entries when omitted). */
export function phrasesByCategory(category) {
  if (!category) return OFFLINE_PHRASEBOOK.slice();
  return OFFLINE_PHRASEBOOK.filter((entry) => entry.category === category);
}

function escapeRegExp(value) {
  return String(value).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function translateByFragments(text, fromLang, toLang) {
  let working = String(text ?? '');
  let hits = 0;
  const entries = [...OFFLINE_PHRASEBOOK].sort(
    (a, b) => b.translations[fromLang].length - a.translations[fromLang].length,
  );
  for (const entry of entries) {
    const source = entry.translations[fromLang];
    const target = entry.translations[toLang];
    if (!source || !target) continue;
    const re = new RegExp(escapeRegExp(source), 'giu');
    working = working.replace(re, () => {
      hits += 1;
      return target;
    });
  }
  return { translated: working.replace(/\s+/g, ' ').trim(), hits };
}

/**
 * Translate a phrase entirely on-device (airplane-mode safe).
 * Returns `{ translated, romanization, voiceId, latencyMs, source, fromLang, toLang }`.
 * `source` is one of `offline-phrasebook`, `offline-glossary`,
 * `offline-passthrough`, `same-language` or `empty`.
 */
export function translateOffline(text, fromLang, toLang) {
  const sourceText = String(text ?? '').trim();
  const from = resolveLanguageId(fromLang) || detectLanguage(sourceText);
  const to = resolveLanguageId(toLang) || 'en';
  const targetLanguage = LANGUAGE_BY_ID[to];
  const base = {
    translated: '',
    romanization: '',
    voiceId: targetLanguage.voiceId,
    latencyMs: OFFLINE_TRANSLATE_LATENCY_MS,
    source: 'empty',
    fromLang: from,
    toLang: to,
    targetLanguage: {
      id: targetLanguage.id,
      nativeName: targetLanguage.nativeName,
      locale: targetLanguage.locale,
      flag: targetLanguage.flag,
      voiceId: targetLanguage.voiceId,
      voiceName: targetLanguage.voiceName,
    },
    ttfaMs: NEUTTS_TTFA_MS,
  };

  if (!sourceText) return base;

  if (from === to) {
    return {
      ...base,
      translated: sourceText,
      source: 'same-language',
    };
  }

  const entry = findPhraseEntry(sourceText, from);
  if (entry) {
    const translated = entry.translations[to] || sourceText;
    return {
      ...base,
      translated,
      romanization: entry.romanizations[to] || '',
      source: 'offline-phrasebook',
      phraseId: entry.id,
      category: entry.category,
    };
  }

  const fragments = translateByFragments(sourceText, from, to);
  if (fragments.hits > 0) {
    return {
      ...base,
      translated: fragments.translated,
      source: 'offline-glossary',
      phraseHits: fragments.hits,
    };
  }

  return {
    ...base,
    translated: sourceText,
    source: 'offline-passthrough',
  };
}

/* ── 3. Offline spatial NLU → Blood Aura protocol commands ─────────────────── */

/** Prompt-facing aliases that map onto the exact simulator protocol names. */
export const OFFLINE_PROTOCOL_ALIASES = Object.freeze({
  recenter_workspace: 'recenter_space',
  close_window: 'close_app',
});

const NUMBER_WORDS = Object.freeze({
  zero: 0,
  one: 1,
  two: 2,
  three: 3,
  four: 4,
  five: 5,
});

const OFFLINE_APP_TARGETS = Object.freeze([
  { target: 'youtube', kind: 'media_player', title: 'YouTube Cinema', aliases: ['youtube cinema', 'youtube', 'yt'] },
  { target: 'plex', kind: 'media_player', title: 'Plex', aliases: ['plex media', 'plex cinema', 'plex'] },
  { target: 'spotify', kind: 'android_app', title: 'Spotify', aliases: ['spotify music', 'spotify'] },
  { target: 'discord', kind: 'android_app', title: 'Discord', aliases: ['discord'] },
  { target: 'chrome', kind: 'web_panel', title: 'Chrome', aliases: ['google chrome', 'chrome browser', 'chrome', 'browser'] },
  { target: 'vscode', kind: 'web_panel', title: 'VS Code Web', aliases: ['vs code web', 'vs code', 'vscode'] },
  { target: 'notes', kind: 'android_app', title: 'Notes', aliases: ['notes'] },
  { target: 'terminal', kind: 'web_panel', title: 'Terminal', aliases: ['terminal'] },
  { target: 'steamlink', kind: 'android_app', title: 'Steam Link', aliases: ['steam link', 'steamlink', 'steam remote play', 'steam'] },
  { target: 'dpin', kind: 'dp_in_stream', title: 'DP-In Console', aliases: ['dp-in console', 'dp in console', 'dp-in', 'dp in', 'external display', 'nintendo switch', 'steam deck', 'ps5'] },
  { target: 'bloodhunt', kind: 'blood_xr_world', title: 'Blood Hunt', aliases: ['blood hunt xr', 'blood hunt', 'bloodhunt'] },
  { target: 'veinshot', kind: 'blood_xr_world', title: 'Veinshot', aliases: ['vein shot', 'veinshot'] },
  { target: 'mechanicvr', kind: 'blood_xr_world', title: 'Mechanic VR', aliases: ['mechanic vr', 'mechanicvr'] },
  { target: 'bloodmart', kind: 'blood_xr_world', title: 'BloodMart', aliases: ['blood mart', 'bloodmart'] },
  { target: 'holdmybeer', kind: 'blood_xr_world', title: 'Hold My Beer', aliases: ['hold my beer', 'holdmybeer'] },
  { target: 'interiordesigner', kind: 'blood_xr_world', title: 'Interior Designer VR', aliases: ['interior designer vr', 'interior designer', 'interiordesigner'] },
  { target: 'velour', kind: 'blood_xr_world', title: 'Velour Hair Studio', aliases: ['velour hair studio', 'velour studio', 'velour'] },
  { target: 'aurahub', kind: 'blood_xr_world', title: 'Aura Hub', aliases: ['aura hub', 'aurahub'] },
]);

const APP_ALIAS_INDEX = OFFLINE_APP_TARGETS.flatMap((app) =>
  app.aliases.map((alias) => ({ app, alias: alias.toLowerCase() })),
).sort((a, b) => b.alias.length - a.alias.length || a.alias.localeCompare(b.alias));

const MODE_PATTERNS = Object.freeze([
  { id: 'command_center', re: /\b(?:command\s+cent(?:er|re)|control\s+center|productivity\s+mode)\b/ },
  { id: 'imax_cinema', re: /\b(?:imax(?:\s+cinema)?|cinema\s+mode|movie\s+(?:mode|theater|theatre)|theater\s+mode|theatre\s+mode|cinema(?!\s+(?:hero|bass|layout|ring|arc)))\b/ },
  { id: 'hyper_gaming', re: /\b(?:hyper\s+gaming(?:\s+mode)?|gaming\s+mode|game\s+mode|gamer\s+mode|gaming(?!\s+(?:cockpit|layout|profile|eq|footsteps)))\b/ },
  { id: 'focus_pod', re: /\b(?:focus\s+pod|focus\s+mode|deep\s+focus)\b/ },
  { id: 'spatial_party', re: /\b(?:spatial\s+(?:sandbox|party)(?:\s+mode)?|sandbox\s+mode|mixed\s+reality\s+mode)\b/ },
]);

const LAYOUT_PATTERNS = Object.freeze([
  { id: 'panoramic_arc', re: /\b(?:panoramic\s+arc|panoramic(?:\s+layout)?|arc\s+layout)\b/ },
  { id: 'cinema_hero', re: /\b(?:cinema\s+hero|cinema\s+layout|hero\s+screen\s+layout)\b/ },
  { id: 'tiered_wall', re: /\b(?:tiered\s+wall|wall\s+layout|multi[\s-]?row\s+wall)\b/ },
  { id: 'carousel_ring', re: /\b(?:carousel\s+ring|360(?:\s*(?:°|deg(?:rees?)?))?\s*(?:carousel|ring)?|carousel|ring\s+layout)\b/ },
  { id: 'gaming_cockpit', re: /\b(?:gaming\s+cockpit|cockpit\s+layout|gaming\s+layout)\b/ },
  { id: 'stacked_focus', re: /\b(?:stacked\s+focus|stack\s+layout|focus\s+layout)\b/ },
]);

const THEME_PATTERNS = Object.freeze([
  { id: 'blood_crimson', re: /\b(?:blood\s+crimson|blood\s+theme|crimson\s+theme)\b/ },
  { id: 'prism_cyan', re: /\b(?:prism\s+cyan|cyan\s+theme)\b/ },
  { id: 'obsidian_gold', re: /\b(?:obsidian\s+gold|gold\s+theme)\b/ },
  { id: 'pure_minimal', re: /\b(?:pure\s+minimal|minimal\s+theme)\b/ },
  { id: 'neon_arcade', re: /\b(?:neon\s+arcade|arcade\s+theme)\b/ },
]);

const EQ_PATTERNS = Object.freeze([
  { id: 'bose_spatial', re: /\b(?:bose\s+spatial|open[\s-]?ear|spatial\s+eq)\b/ },
  { id: 'cinema_bass', re: /\b(?:cinema\s+bass|imax\s+bass|imax\s+sub\s+punch|bass\s+boost)\b/ },
  { id: 'gaming_footsteps', re: /\b(?:gaming\s+footsteps|footsteps?\s+eq|fps\s+eq)\b/ },
  { id: 'voice_clarity', re: /\b(?:voice\s+clarity|voice\s+eq|vocal\s+eq)\b/ },
]);

function normalizeNluText(raw) {
  return stripDiacritics(String(raw ?? ''))
    .replace(/[’‘]/g, "'")
    .replace(/[“”]/g, '"')
    .toLowerCase()
    .replace(/\s+/g, ' ')
    .trim();
}

function splitClauses(text) {
  const clauses = [];
  const boundary = /\s+(?:and|then|also|plus|after that)\s+|[,;.!?]+/g;
  const pushPiece = (rawPiece, at) => {
    const piece = rawPiece.trim();
    if (!piece) return;
    const offset = rawPiece.search(/\S/);
    clauses.push({ text: piece, index: at + Math.max(0, offset) });
  };
  let start = 0;
  let match;
  while ((match = boundary.exec(text))) {
    pushPiece(text.slice(start, match.index), start);
    start = match.index + match[0].length;
  }
  pushPiece(text.slice(start), start);
  return clauses;
}

function parseNumberToken(token) {
  if (token == null) return null;
  const clean = String(token).trim().toLowerCase();
  if (/^\d+$/.test(clean)) return Number(clean);
  if (clean in NUMBER_WORDS) return NUMBER_WORDS[clean];
  return null;
}

function protocolNameFor(name) {
  return OFFLINE_PROTOCOL_ALIASES[name] || name;
}

function makeOfflineCommand(name, args, index, matched, confidence = 0.98) {
  const safeArgs = { ...args };
  return {
    name,
    args: { ...safeArgs },
    arguments: { ...safeArgs },
    protocolCommand: protocolNameFor(name),
    protocol: protocolNameFor(name),
    confidence,
    index: Math.max(0, Math.round(index)),
    matched: String(matched ?? '').trim(),
  };
}

function findMatches(text, re) {
  const flags = re.flags.includes('g') ? re.flags : `${re.flags}g`;
  const globalRe = new RegExp(re.source, flags);
  const hits = [];
  let match;
  while ((match = globalRe.exec(text))) {
    hits.push({ index: match.index, text: match[0], groups: match.slice(1) });
    if (match[0].length === 0) globalRe.lastIndex += 1;
  }
  return hits;
}

function findAppMentions(text) {
  const normalized = text.replace(/[^a-z0-9]+/g, (match) => ' '.repeat(match.length));
  const raw = [];
  for (const { app, alias } of APP_ALIAS_INDEX) {
    const re = new RegExp(`(^|[^a-z0-9])(${escapeRegExp(alias)})(?=$|[^a-z0-9])`, 'g');
    let match;
    while ((match = re.exec(normalized))) {
      const start = match.index + match[1].length;
      raw.push({ app, alias, index: start, end: start + alias.length });
      if (match[0].length === 0) re.lastIndex += 1;
    }
  }
  raw.sort((a, b) => b.alias.length - a.alias.length || a.index - b.index);
  const accepted = [];
  for (const item of raw) {
    if (accepted.some((other) => item.index < other.end && item.end > other.index)) continue;
    accepted.push(item);
  }
  accepted.sort((a, b) => a.index - b.index);
  return accepted;
}

function findVerbMatches(text) {
  const verbs = [];
  const groups = [
    { type: 'close', re: /\b(?:close|dismiss|shut(?:\s+down)?|kill|remove|exit|get rid of)\b/g },
    { type: 'pin', re: /\b(?:pin|anchor)\b/g },
    { type: 'focus', re: /\b(?:focus(?: on)?|bring to the front|pull up)\b/g },
    { type: 'open', re: /\b(?:open|launch|spawn|start|fire up|put up|summon|load)\b/g },
  ];
  for (const group of groups) {
    let match;
    while ((match = group.re.exec(text))) {
      verbs.push({ type: group.type, index: match.index, end: match.index + match[0].length, text: match[0] });
      if (match[0].length === 0) group.re.lastIndex += 1;
    }
  }
  verbs.sort((a, b) => a.index - b.index || b.text.length - a.text.length);
  return verbs;
}

function verbForMention(mention, verbs, text) {
  let best = null;
  for (const verb of verbs) {
    if (verb.end > mention.index) break;
    if (verb.index > mention.index) continue;
    const between = text.slice(verb.end, mention.index);
    if (/[.;!?]/.test(between)) continue;
    // A verb that belongs to a different clause does not govern this mention.
    if (/\b(?:and|then)\b/.test(between) && verb.type !== 'open') continue;
    best = verb;
  }
  return best;
}

function detectClauseCommands(clause, text) {
  const found = [];
  const lower = clause.text;
  const at = clause.index;

  // switch_mode
  for (const mode of MODE_PATTERNS) {
    const hit = findMatches(lower, mode.re)[0];
    if (hit) found.push(makeOfflineCommand('switch_mode', { mode: mode.id }, at + hit.index, lower, 0.99));
  }

  // arrange_workspace
  let layoutHit = null;
  for (const layout of LAYOUT_PATTERNS) {
    const hit = findMatches(lower, layout.re)[0];
    if (hit && (!layoutHit || hit.index < layoutHit.index)) {
      layoutHit = { id: layout.id, index: hit.index, text: hit.text };
    }
  }
  if (!layoutHit && /\b(?:arrange|rearrange|organize|organise|tidy)\b/.test(lower) && /\b(?:workspace|windows|panels|apps|layout|screen)\b/.test(lower)) {
    layoutHit = { id: 'panoramic_arc', index: 0, text: 'arrange workspace' };
  }
  if (layoutHit) {
    found.push(makeOfflineCommand('arrange_workspace', { layout: layoutHit.id }, at + layoutHit.index, layoutHit.text, 0.97));
  }

  // set_electrochromic_dimming
  if (/\b(?:dim|dimming|tint|darken|electrochromic|blackout|opaque|(?:clear\s+|full\s+)?passthrough|transparent|auto\s+dim)/.test(lower)) {
    const auto = /\b(?:auto(?:\s+dim(?:ming)?)?|adaptive\s+dim(?:ming)?)\b/.exec(lower);
    if (auto) {
      found.push(makeOfflineCommand('set_electrochromic_dimming', { auto: true }, at + auto.index, lower, 0.98));
    } else {
      const levelRe = /\b(?:dim|dimming|tint|darken|level)\b[^,;]{0,32}?\b(?:to|at|level|=)?\s*([0-5]|zero|one|two|three|four|five)\b/;
      const levelHit = levelRe.exec(lower);
      let level = levelHit ? parseNumberToken(levelHit[1]) : null;
      let matched = levelHit ? levelHit[0] : lower;
      if (level == null) {
        if (/\b(?:blackout|max(?:imum)?\s+dim|fully\s+dim|opaque|darkest)\b/.test(lower)) level = 5;
        else if (/\b(?:clear\s+(?:lenses|passthrough)|full\s+passthrough|transparent|see[\s-]?through)\b/.test(lower)) level = 0;
        else if (/\b(?:slightly|a\s+little|soft\s+dim)\b/.test(lower)) level = 2;
        else if (/\b(?:dim|tint|darken|electrochromic)\b/.test(lower)) level = 3;
      }
      if (level != null) {
        level = Math.max(0, Math.min(5, Math.round(level)));
        found.push(makeOfflineCommand('set_electrochromic_dimming', { level }, at, matched, 0.98));
      }
    }
  }

  // set_refresh_rate
  let refreshHz = null;
  let refreshIndex = 0;
  let refreshMatched = '';
  const hzRe = /\b(72|90|120)\s*(?:hz|hertz)\b/.exec(lower);
  if (hzRe) {
    refreshHz = Number(hzRe[1]);
    refreshIndex = hzRe.index;
    refreshMatched = hzRe[0];
  } else if (
    /\b(?:refresh|frame\s+rate|fps)\b/.test(lower) ||
    /\b(?:battery\s+saver|balanced|max(?:imum)?\s+refresh|hyper\s+refresh)\b/.test(lower)
  ) {
    const numeric = /\b(?:refresh(?:\s+rate)?|frame\s+rate|fps)\b[^\d]{0,18}(\d{2,3})\b/.exec(lower);
    if (numeric && [72, 90, 120].includes(Number(numeric[1]))) {
      refreshHz = Number(numeric[1]);
      refreshIndex = numeric.index;
      refreshMatched = numeric[0];
    } else if (/\b(?:battery\s+saver|saver)\b/.test(lower)) {
      refreshHz = 72;
      refreshIndex = lower.search(/\b(?:battery\s+saver|saver)\b/);
      refreshMatched = 'battery saver';
    } else if (/\b(?:balanced)\b/.test(lower)) {
      refreshHz = 90;
      refreshIndex = lower.search(/\bbalanced\b/);
      refreshMatched = 'balanced';
    } else if (/\b(?:max(?:imum)?\s+refresh|hyper\s+refresh)\b/.test(lower)) {
      refreshHz = 120;
      refreshIndex = lower.search(/\b(?:max(?:imum)?\s+refresh|hyper\s+refresh)\b/);
      refreshMatched = 'max refresh';
    }
  }
  if (refreshHz != null) {
    found.push(makeOfflineCommand('set_refresh_rate', { hz: refreshHz }, at + refreshIndex, refreshMatched, 0.98));
  }

  // set_display_brightness
  const brightnessHit = /\b(?:brightness|nits)\b[^\d]{0,18}(\d{1,3})\s*%?|\b(\d{1,3})\s*%\s*brightness\b/.exec(lower);
  if (brightnessHit) {
    const rawPercent = Number(brightnessHit[1] ?? brightnessHit[2]);
    if (Number.isFinite(rawPercent)) {
      const percent = Math.max(5, Math.min(100, Math.round(rawPercent)));
      found.push(makeOfflineCommand('set_display_brightness', { percent }, at + brightnessHit.index, brightnessHit[0], 0.96));
    }
  }

  // audio_control
  const audioArgs = {};
  let audioIndex = -1;
  const volumeHit = /\b(?:volume|vol)\b[^\d]{0,14}(\d{1,3})\s*%?|\b(\d{1,3})\s*%\s*(?:volume|audio)\b/.exec(lower);
  if (volumeHit) {
    const rawVol = Number(volumeHit[1] ?? volumeHit[2]);
    if (Number.isFinite(rawVol)) {
      audioArgs.volumePercent = Math.max(0, Math.min(100, Math.round(rawVol)));
      audioIndex = audioIndex < 0 ? volumeHit.index : audioIndex;
    }
  }
  if (/\bunmute\b/.test(lower)) {
    audioArgs.mute = false;
    audioIndex = audioIndex < 0 ? lower.search(/\bunmute\b/) : audioIndex;
  } else if (/\bmute\b/.test(lower)) {
    audioArgs.mute = true;
    audioIndex = audioIndex < 0 ? lower.search(/\bmute\b/) : audioIndex;
  }
  for (const eq of EQ_PATTERNS) {
    const hit = findMatches(lower, eq.re)[0];
    if (hit) {
      audioArgs.eqPreset = eq.id;
      audioIndex = audioIndex < 0 ? hit.index : audioIndex;
      break;
    }
  }
  if (/\b(?:spatial\s+anchors?|window\s+spatial(?:ization|ization)?)\b/.test(lower)) {
    const off = /\b(?:off|disable|hide)\b/.test(lower);
    audioArgs.spatialAnchorAudio = !off;
    audioIndex = audioIndex < 0 ? lower.search(/\b(?:spatial\s+anchors?|window\s+spatial)/) : audioIndex;
  }
  if (Object.keys(audioArgs).length) {
    found.push(makeOfflineCommand('audio_control', audioArgs, at + Math.max(0, audioIndex), lower, 0.97));
  }

  // recenter_workspace
  if (/\b(?:recenter|recentre|re-center|re-centre)\b/.test(lower) || /\b(?:reset|center|centre|align)\s+(?:my\s+|the\s+)?(?:workspace|space|view|stage|origin|everything|all\s+(?:apps|panels|windows)|to\s+my\s+head)\b/.test(lower)) {
    const hit = /\b(?:recenter|recentre|re-center|re-centre)\b/.exec(lower)
      || /\b(?:reset|center|centre|align)\s+(?:my\s+|the\s+)?(?:workspace|space|view|stage|origin|everything|all\s+(?:apps|panels|windows)|to\s+my\s+head)\b/.exec(lower);
    const includePinned = /\b(?:pinned|all\s+anchors?|with\s+anchors?)\b/.test(lower);
    found.push(makeOfflineCommand('recenter_workspace', { includePinned }, at + (hit ? hit.index : 0), hit ? hit[0] : lower, 0.99));
  }

  // customize_theme
  for (const theme of THEME_PATTERNS) {
    const hit = findMatches(lower, theme.re)[0];
    if (hit) {
      found.push(makeOfflineCommand('customize_theme', { preset: theme.id }, at + hit.index, hit.text, 0.96));
      break;
    }
  }

  // toggle_hand_rays
  if (/\b(?:hand\s+rays?|hand\s+beam)\b/.test(lower)) {
    const off = /\b(?:off|disable|hide|turn\s+off)\b/.test(lower);
    found.push(makeOfflineCommand('toggle_hand_rays', { raysVisible: !off }, at + lower.search(/\b(?:hand\s+rays?|hand\s+beam)\b/), lower, 0.95));
  }

  // media_control
  const mediaPatterns = [
    { action: 'pause', re: /\bpause(?:\s+playback|\s+the\s+(?:movie|video|music|track))?\b/ },
    { action: 'play', re: /\b(?:resume\s+playback|play\s+(?:the\s+)?(?:movie|video|music|track))\b/ },
    { action: 'next', re: /\b(?:next\s+(?:track|title|song)|skip\s+(?:track|song))\b/ },
    { action: 'previous', re: /\b(?:previous\s+(?:track|title|song)|go\s+back\s+a\s+track)\b/ },
    { action: 'toggle_subtitles', re: /\b(?:spatial\s+)?(?:subtitles?|captions?)\s+(?:on|off|toggle)\b/ },
    { action: 'toggle_ambient_glow', re: /\bambient\s+(?:glow|backlight)\s+(?:on|off|toggle)\b/ },
  ];
  for (const media of mediaPatterns) {
    const hit = media.re.exec(lower);
    if (hit) {
      const args = { action: media.action };
      if (media.action === 'toggle_subtitles' || media.action === 'toggle_ambient_glow') {
        if (/\boff\b/.test(hit[0])) {
          // World protocol toggles; keep the explicit action for deterministic execution.
          args.action = media.action;
        }
      }
      found.push(makeOfflineCommand('media_control', args, at + hit.index, hit[0], 0.93));
      break;
    }
  }
  const seekHit = /\bskip\s+(forward|back|backward)\s+(\d{1,3})\s*(?:s|sec|secs|seconds?)\b/.exec(lower);
  if (seekHit) {
    const seconds = Math.max(1, Math.min(3600, Number(seekHit[2])));
    found.push(makeOfflineCommand(
      'media_control',
      { action: seekHit[1] === 'forward' ? 'seek_forward' : 'seek_back', seconds },
      at + seekHit.index,
      seekHit[0],
      0.94,
    ));
  }

  // list_open_windows
  if (/\b(?:list|show|what(?:'s| is)?)\s+(?:my\s+|the\s+)?(?:open\s+)?(?:windows|panels|apps)\b/.test(lower)) {
    const hit = /\b(?:list|show|what(?:'s| is)?)\s+(?:my\s+|the\s+)?(?:open\s+)?(?:windows|panels|apps)\b/.exec(lower);
    found.push(makeOfflineCommand('list_open_windows', {}, at + hit.index, hit[0], 0.95));
  }

  // capture_spatial_moment
  if (/\b(?:capture|take)\s+(?:a\s+)?(?:spatial\s+)?(?:photo|screenshot|picture)\b/.test(lower)) {
    const hit = /\b(?:capture|take)\s+(?:a\s+)?(?:spatial\s+)?(?:photo|screenshot|picture)\b/.exec(lower);
    found.push(makeOfflineCommand('capture_spatial_moment', { kind: 'photo' }, at + hit.index, hit[0], 0.95));
  } else if (/\b(?:capture|record|take)\s+(?:a\s+)?(?:15[\s-]?s(?:ec(?:ond)?)?\s+)?(?:spatial\s+)?(?:clip|video)\b/.test(lower)) {
    const hit = /\b(?:capture|record|take)\s+(?:a\s+)?(?:15[\s-]?s(?:ec(?:ond)?)?\s+)?(?:spatial\s+)?(?:clip|video)\b/.exec(lower);
    found.push(makeOfflineCommand('capture_spatial_moment', { kind: 'clip_15s' }, at + hit.index, hit[0], 0.94));
  }

  // launch_blood_xr_world
  const worldHit = /\b(?:launch|enter|jump\s+into|immerse\s+(?:me\s+)?in)\s+(?:the\s+)?(blood\s+hunt|veinshot|mechanic\s+vr|blood\s*mart|hold\s+my\s+beer|interior\s+designer|velour(?:\s+hair\s+studio)?|aura\s+hub)\b(?:\s+world)?/.exec(lower);
  if (worldHit) {
    const worldId = worldHit[1]
      .replace(/\s+/g, '-')
      .replace('mechanic-vr', 'mechanic-vr')
      .replace('velour', 'velour-hair-studio')
      .replace('aura-hub', 'aura-hub');
    const normalizedWorld = worldId === 'blood-hunt' || worldId === 'veinshot' || worldId === 'mechanic-vr' || worldId === 'blood-mart'
      ? (worldId === 'blood-mart' ? 'bloodmart' : worldId)
      : ({ 'hold-my-beer': 'hold-my-beer', 'interior-designer': 'interior-designer-vr', 'velour-hair-studio': 'velour-hair-studio', 'aura-hub': 'aura-hub' }[worldId] || worldId);
    const finalWorld = ({
      'mechanic-vr': 'mechanic-vr',
      'blood-hunt': 'blood-hunt',
      veinshot: 'veinshot',
      bloodmart: 'bloodmart',
      'hold-my-beer': 'hold-my-beer',
      'interior-designer-vr': 'interior-designer-vr',
      'velour-hair-studio': 'velour-hair-studio',
      'aura-hub': 'aura-hub',
    })[normalizedWorld] || normalizedWorld;
    const immersive = !/\b(?:bounded|window(?:ed)?\s+container)\b/.test(lower);
    found.push(makeOfflineCommand('launch_blood_xr_world', { worldId: finalWorld, immersive }, at + worldHit.index, worldHit[0], 0.95));
  }

  return found;
}

function parseAppCommands(text) {
  const commands = [];
  const mentions = findAppMentions(text);
  const verbs = findVerbMatches(text);
  const consumedWorldStarts = [];
  for (const mention of mentions) {
    // "launch Blood Hunt world" maps to launch_blood_xr_world below.
    const around = text.slice(Math.max(0, mention.index - 16), mention.index);
    if (/\b(?:launch|enter|immerse|jump\s+into)\b/.test(around)) {
      consumedWorldStarts.push(mention.index);
    }
  }

  for (const mention of mentions) {
    if (consumedWorldStarts.includes(mention.index)) continue;
    const verb = verbForMention(mention, verbs, text);
    if (!verb) continue;
    const { app } = mention;
    if (verb.type === 'open') {
      commands.push(makeOfflineCommand(
        'open_app',
        { target: app.target, kind: app.kind, slot: 'auto' },
        mention.index,
        app.title,
        0.98,
      ));
    } else if (verb.type === 'close') {
      commands.push(makeOfflineCommand(
        'close_window',
        { titleMatch: app.title },
        mention.index,
        `close ${app.title}`,
        0.97,
      ));
    } else if (verb.type === 'focus') {
      commands.push(makeOfflineCommand(
        'focus_window',
        { titleMatch: app.title },
        mention.index,
        `focus ${app.title}`,
        0.96,
      ));
    } else if (verb.type === 'pin') {
      const anchorMode = /\bhead\b/.test(text) ? 'head_hud' : /\bbody\b/.test(text) ? 'body_follow' : 'world_6dof';
      commands.push(makeOfflineCommand(
        'pin_window',
        { titleMatch: app.title, anchorMode },
        mention.index,
        `pin ${app.title}`,
        0.94,
      ));
    }
  }

  // Generic "open Netflix" / "open example.com" fallback when no catalog app matched.
  const openRe = /\b(?:open|launch|start|fire up|summon)\s+([a-z0-9][a-z0-9 ._:/-]{1,34}?)(?=\s+(?:and|then|in|into|on|at|with|for)\b|[,;!?]|\.(?:\s|$)|$)/g;
  let match;
  while ((match = openRe.exec(text))) {
    const rawTarget = match[1].trim().replace(/[.\s]+$/, '').replace(/\s+(?:app|application)$/, '').trim();
    if (!rawTarget || /^(?:the|a|an|up|it|this|that|windows?|panels?|apps?)$/.test(rawTarget)) continue;
    const beforeVerb = text.slice(Math.max(0, match.index - 12), match.index);
    if (/\b(?:list|show|what(?:'s| is)?)\s+$/.test(beforeVerb)) continue;
    const targetStart = match.index + match[0].indexOf(match[1]);
    const targetEnd = targetStart + match[1].length;
    const overlaps = mentions.some((mention) => targetStart < mention.end && targetEnd > mention.index);
    if (overlaps) continue;
    if (/\b(?:blood\s+hunt|veinshot|mechanic|velour|aura\s+hub|blood\s*mart|hold\s+my\s+beer|interior\s+designer)\b/.test(rawTarget)) continue;
    const looksLikeUrl = /^https?:\/\//.test(rawTarget) || /^[\w-]+(\.[\w-]+)+(\/\S*)?$/.test(rawTarget);
    commands.push(makeOfflineCommand(
      'open_app',
      { target: rawTarget, kind: looksLikeUrl ? 'web_panel' : 'android_app', slot: 'auto' },
      targetStart,
      rawTarget,
      0.88,
    ));
  }

  return commands;
}

function parseCloseAllClause(clause) {
  const lower = clause.text;
  const hit = /\b(?:close|dismiss|shut(?:\s+down)?|kill|remove|clear)\s+(?:all|every(?:thing)?)\b(?:\s+(?:of\s+)?(?:the\s+|my\s+)?(?:apps?|windows?|panels?))?/.exec(lower);
  if (!hit) return null;
  return makeOfflineCommand('close_window', { closeAll: true }, clause.index + hit.index, hit[0], 0.98);
}

/**
 * Parse a natural-language spatial utterance entirely offline into Blood Aura
 * protocol commands. Compound sentences (`"cinema mode and dim to 5"`) yield
 * multiple commands in spoken order with `latencyMs: 0.4`.
 *
 * Each command carries `name`, `args` / `arguments`, `protocolCommand`
 * (the exact simulator protocol id) and confidence metadata.
 */
export function parseOfflineSpatialIntent(utterance) {
  const original = String(utterance ?? '').trim();
  const text = normalizeNluText(original);
  if (!text) {
    return {
      utterance: original,
      text: '',
      ok: false,
      commands: [],
      latencyMs: OFFLINE_NLU_EXECUTION_MS,
      source: 'offline-nlu-local',
    };
  }

  const clauses = splitClauses(text);
  const commands = [];

  for (const clause of clauses) {
    const closeAll = parseCloseAllClause(clause);
    if (closeAll) commands.push(closeAll);
    for (const cmd of detectClauseCommands(clause, text)) commands.push(cmd);
  }

  commands.push(...parseAppCommands(text));

  // If an utterance contains only "close this/current/focused window".
  if (!commands.some((cmd) => cmd.name === 'close_window') && /\b(?:close|dismiss|kill)\s+(?:this|the\s+current|the\s+focused|current|focused)?\s*(?:window|panel)\b/.test(text)) {
    const hit = /\b(?:close|dismiss|kill)\s+(?:this|the\s+current|the\s+focused|current|focused)?\s*(?:window|panel)\b/.exec(text);
    commands.push(makeOfflineCommand('close_window', {}, hit.index, hit[0], 0.92));
  }

  // Deduplicate identical commands produced by overlapping clauses while keeping order.
  const seen = new Set();
  const deduped = [];
  for (const cmd of commands) {
    const key = `${cmd.name}:${JSON.stringify(cmd.args)}`;
    if (seen.has(key)) continue;
    seen.add(key);
    deduped.push(cmd);
  }

  deduped.sort((a, b) => a.index - b.index);

  return {
    utterance: original,
    text,
    ok: deduped.length > 0,
    commands: deduped,
    latencyMs: OFFLINE_NLU_EXECUTION_MS,
    source: 'offline-nlu-local',
    commandCount: deduped.length,
  };
}

/* ── 4. Pure UI helpers & waveform ─────────────────────────────────────────── */

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

function hashString(value) {
  let hash = 0x811c9dc5;
  const str = String(value ?? '');
  for (let i = 0; i < str.length; i += 1) {
    hash ^= str.charCodeAt(i);
    hash = Math.imul(hash, 0x01000193);
  }
  return hash >>> 0;
}

/** Deterministic waveform bar heights (0.18–1.0) for the 47 ms TTFA visualiser. */
export function createWaveformBars(seed = 'neuTTS', count = TTFA_WAVEFORM_BARS) {
  const total = Math.max(1, Math.min(64, Math.round(Number(count) || TTFA_WAVEFORM_BARS)));
  const base = hashString(seed);
  const bars = [];
  for (let i = 0; i < total; i += 1) {
    let x = (base ^ Math.imul(i + 1, 0x9e3779b1)) >>> 0;
    x = Math.imul(x ^ (x >>> 15), 0x85ebca6b) >>> 0;
    x ^= x >>> 13;
    x = Math.imul(x, 0xc2b2ae35) >>> 0;
    x ^= x >>> 16;
    const unit = (x >>> 0) / 4294967296;
    const envelope = 0.55 + 0.45 * Math.sin(((i + 0.5) / total) * Math.PI);
    bars.push(Math.max(0.18, Math.min(1, (0.28 + unit * 0.72) * envelope)));
  }
  return bars;
}

const QUICK_PHRASE_IDS = Object.freeze([
  'hello', 'thank-you', 'where-is-gate', 'table-for-two', 'switch-to-cinema', 'where-is-bathroom',
]);

const QUICK_NLU_SAMPLES = Object.freeze([
  'Switch to IMAX Cinema and dim lenses to 5',
  'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit',
  'Recenter workspace and dim to 3',
  'Set volume to 40 and mute',
  'Set refresh rate to 120Hz and switch to Hyper Gaming',
  'Change theme to Prism Cyan and list open windows',
]);

export const INTERPRETER_QUICK_PHRASES = QUICK_PHRASE_IDS;
export const INTERPRETER_NLU_SAMPLES = QUICK_NLU_SAMPLES;

function renderLanguageOptions(selectedId) {
  return INTERPRETER_LANGUAGES.map((language) => (
    `<option value="${language.id}"${language.id === selectedId ? ' selected' : ''}>` +
    `${language.flag} ${escapeHtml(language.nativeName)} · ${language.badge}</option>`
  )).join('');
}

function renderWaveformBars(seed) {
  const bars = createWaveformBars(seed);
  return bars.map((height, index) => (
    `<span class="int-wave-bar" style="--int-bar-h:${height.toFixed(3)};--int-bar-i:${index}"></span>`
  )).join('');
}

function renderSourceBadge(source) {
  switch (source) {
    case 'offline-phrasebook': return 'OFFLINE PHRASEBOOK';
    case 'offline-glossary': return 'OFFLINE GLOSSARY';
    case 'offline-passthrough': return 'OFFLINE PASSTHROUGH';
    case 'same-language': return 'SAME LANGUAGE';
    case 'empty': return 'WAITING FOR SPEECH';
    default: return 'OFFLINE';
  }
}

/**
 * Build the pure HTML markup for the interpreter widget from a state snapshot.
 */
export function buildInterpreterMarkup(state = {}) {
  const wearerLang = getLanguage(state.wearerLang) || LANGUAGE_BY_ID.en;
  const guestLang = getLanguage(state.guestLang) || LANGUAGE_BY_ID.ja;
  const tab = state.tab === 'nlu' ? 'nlu' : 'interpreter';
  const airplaneMode = state.airplaneMode !== false;
  const result = state.result || translateOffline(state.wearerText || 'Hello', wearerLang.id, guestLang.id);
  const wearerText = state.wearerText != null ? String(state.wearerText) : '';
  const romanization = result.romanization || '';
  const resultSource = result.source || 'offline-phrasebook';
  const nluResult = state.nluResult || null;
  const nluSamples = QUICK_NLU_SAMPLES;

  const quickPhrases = QUICK_PHRASE_IDS
    .map((id) => PHRASEBOOK_BY_ID[id])
    .filter(Boolean)
    .map((entry) => {
      const label = entry.translations[wearerLang.id] || entry.translations.en;
      const active = state.phraseId === entry.id;
      return `<button type="button" class="int-chip${active ? ' is-active' : ''}" data-int-sample="${entry.id}">${entry.icon} ${escapeHtml(label)}</button>`;
    }).join('');

  const nluChips = nluSamples
    .map((sample, index) => (
      `<button type="button" class="int-chip int-chip-nlu" data-int-nlu-sample="${index}">${escapeHtml(sample)}</button>`
    )).join('');

  let nluOutput = '<div class="int-nlu-empty">Type or tap a spatial command. Offline NLU parses into protocol JSON in <b>0.4 ms</b> with no network.</div>';
  if (nluResult) {
    const commands = Array.isArray(nluResult.commands) ? nluResult.commands : [];
    const executions = Array.isArray(nluResult.executions) ? nluResult.executions : [];
    const badges = commands.length
      ? commands.map((cmd) => (
        `<span class="int-cmd-badge" data-int-command="${escapeHtml(cmd.name)}">` +
        `<b>${escapeHtml(cmd.name)}</b>` +
        `<code>${escapeHtml(JSON.stringify(cmd.args))}</code>` +
        `<em>${Number(cmd.confidence ?? 0).toFixed(2)}</em>` +
        '</span>'
      )).join('')
      : '<span class="int-cmd-badge int-cmd-badge-miss"><b>no_match</b><code>Try “Switch to IMAX Cinema and dim to 5”</code></span>';
    const executionRows = executions.length
      ? executions.map((exec) => (
        `<li class="${exec.ok === false ? 'is-error' : 'is-ok'}">` +
        `<span>${exec.ok === false ? '✕' : '✓'}</span> ` +
        `<b>${escapeHtml(exec.name)}</b>` +
        `${exec.ok === false ? '' : exec.simulated ? ' · parsed locally' : ` → ${escapeHtml(exec.protocolCommand || exec.name)}`}` +
        ` <small>${escapeHtml(exec.message || '')}</small></li>`
      )).join('')
      : '';
    const publicPayload = {
      utterance: nluResult.utterance,
      latencyMs: nluResult.latencyMs,
      source: nluResult.source,
      commands: commands.map((cmd) => ({
        name: cmd.name,
        protocolCommand: cmd.protocolCommand,
        args: cmd.args,
        confidence: cmd.confidence,
      })),
    };
    nluOutput = [
      '<div class="int-nlu-status">',
      `<span class="int-badge int-badge-offline">${airplaneMode ? '✈ OFFLINE NLU' : '⚡ LOCAL NLU'} · ${Number(nluResult.latencyMs ?? OFFLINE_NLU_EXECUTION_MS).toFixed(1)} ms</span>`,
      `<span class="int-nlu-count">${commands.length} command${commands.length === 1 ? '' : 's'} parsed</span>`,
      '</div>',
      `<div class="int-command-badges">${badges}</div>`,
      `<pre class="int-json" aria-label="Parsed protocol JSON">${escapeHtml(JSON.stringify(publicPayload, null, 2))}</pre>`,
      executionRows ? `<ul class="int-exec-list">${executionRows}</ul>` : '',
    ].join('');
  }

  return [
    '<div class="int-widget" data-int-root>',
    '  <header class="int-head">',
    '    <div class="int-brand">',
    '      <span class="int-orb" aria-hidden="true"><i></i></span>',
    '      <div>',
    '        <span class="int-kicker">XREAL AURA · NeuTTS Mini 1 · ADDITIVE-OPTICS HUD</span>',
    '        <h3 class="int-title">Live 9-Language Interpreter &amp; Airplane-Mode NLU</h3>',
    '      </div>',
    '    </div>',
    '    <div class="int-head-badges">',
    `      <span class="int-badge int-badge-ttfa">${NEUTTS_TTFA_MS} ms TTFA</span>`,
    `      <span class="int-badge int-badge-airplane${airplaneMode ? ' is-on' : ''}" data-int-airplane-badge>${airplaneMode ? '✈ Airplane Mode · Offline' : '☁ Online · Local Ready'}</span>`,
    '    </div>',
    '  </header>',
    '  <div class="int-tabs" role="tablist" aria-label="Interpreter demo modes">',
    `    <button type="button" class="int-tab${tab === 'interpreter' ? ' is-active' : ''}" role="tab" id="int-tab-interpreter" data-int-tab="interpreter" aria-selected="${tab === 'interpreter' ? 'true' : 'false'}" aria-controls="int-panel-interpreter">🌐 9-Language Live Interpreter</button>`,
    `    <button type="button" class="int-tab${tab === 'nlu' ? ' is-active' : ''}" role="tab" id="int-tab-nlu" data-int-tab="nlu" aria-selected="${tab === 'nlu' ? 'true' : 'false'}" aria-controls="int-panel-nlu">✈️ Airplane-Mode Offline NLU</button>`,
    '  </div>',
    `  <section class="int-panel${tab === 'interpreter' ? '' : ' is-hidden'}" id="int-panel-interpreter" data-int-panel="interpreter" role="tabpanel" aria-labelledby="int-tab-interpreter"${tab === 'interpreter' ? '' : ' hidden'}>`,
    '    <div class="int-lang-bar">',
    '      <label class="int-lang-field">',
    '        <span>Wearer speaks</span>',
    `        <select class="int-select" data-int-lang="wearer" aria-label="Wearer language">${renderLanguageOptions(wearerLang.id)}</select>`,
    '      </label>',
    '      <button type="button" class="int-swap" data-int-action="swap" aria-label="Swap wearer and guest languages" title="Swap languages">⇄</button>',
    '      <label class="int-lang-field">',
    '        <span>Guest hears</span>',
    `        <select class="int-select" data-int-lang="guest" aria-label="Guest language">${renderLanguageOptions(guestLang.id)}</select>`,
    '      </label>',
    '      <div class="int-voice-meta">',
    `        <span class="int-voice-badge" data-int-voice-badge>NeuTTS · ${escapeHtml(guestLang.voiceName)} <em>${escapeHtml(guestLang.voiceId)}</em></span>`,
    `        <span class="int-lang-tag">${guestLang.flag} ${escapeHtml(guestLang.locale)} · ${guestLang.badge}</span>`,
    '      </div>',
    '    </div>',
    '    <div class="int-phrase-row">',
    `<div class="int-chips" data-int-phrase-chips>${quickPhrases}</div>`,
    '    </div>',
    '    <form class="int-input-row" data-int-form="translate" autocomplete="off">',
    `      <input class="int-input" type="text" data-int-input="wearer" value="${escapeHtml(wearerText)}" placeholder="Speak or type anything…" aria-label="Phrase to translate" />`,
    '      <button type="submit" class="int-primary" data-int-action="translate">Translate locally</button>',
    '    </form>',
    '    <div class="int-hud-stage" data-int-hud aria-live="polite">',
    '      <div class="int-hud-beam" aria-hidden="true"></div>',
    '      <div class="int-hud-card int-hud-source">',
    `        <span class="int-hud-tag">WEARER · ${wearerLang.flag} ${wearerLang.badge} · ${escapeHtml(wearerLang.nativeName)}</span>`,
    `        <p class="int-hud-text" lang="${wearerLang.id}">${escapeHtml(wearerText || '—')}</p>`,
    '      </div>',
    '      <div class="int-hud-arrow" aria-hidden="true">⇄</div>',
    '      <div class="int-hud-card int-hud-target">',
    `        <span class="int-hud-tag">GUEST · ${guestLang.flag} ${guestLang.badge} · ${escapeHtml(guestLang.nativeName)}</span>`,
    `        <p class="int-hud-text int-hud-translation" lang="${guestLang.id}" data-int-translation>${escapeHtml(result.translated || '—')}</p>`,
    `        <p class="int-hud-roman${romanization ? '' : ' is-empty'}" data-int-romanization>${escapeHtml(romanization || 'Native script · no romanization needed')}</p>`,
    '        <div class="int-voice-row">',
    `          <span class="int-voice-chip">🔊 ${NEUTTS_TTFA_MS} ms TTFA · ${escapeHtml(guestLang.voiceName)}</span>`,
    '          <span class="int-source-chip" data-int-source>',
    renderSourceBadge(resultSource),
    '          </span>',
    '          <span class="int-latency-chip">',
    `${Number(result.latencyMs ?? OFFLINE_TRANSLATE_LATENCY_MS).toFixed(1)} ms · local`,
    '          </span>',
    '        </div>',
    `        <div class="int-wave" role="img" aria-label="Simulated ${NEUTTS_TTFA_MS} millisecond NeuTTS TTFA waveform">${renderWaveformBars(result.translated || wearerText || 'aura')}</div>`,
    '      </div>',
    '    </div>',
    '    <p class="int-footnote">Script + diacritic + function-word detector · <b data-int-detected>Detected: ' + (state.detectedLang || detectLanguage(wearerText)).toUpperCase() + '</b> · 100% on-device phrasebook, zero cloud.</p>',
    '  </section>',
    `  <section class="int-panel${tab === 'nlu' ? '' : ' is-hidden'}" id="int-panel-nlu" data-int-panel="nlu" role="tabpanel" aria-labelledby="int-tab-nlu"${tab === 'nlu' ? '' : ' hidden'}>`,
    '    <div class="int-airplane-bar">',
    '      <div class="int-airplane-copy">',
    '        <strong>Airplane Mode Offline NLU</strong>',
    '        <span>Local intent parser · 0.4 ms execution · zero network, zero API keys.</span>',
    '      </div>',
    `      <button type="button" class="int-toggle${airplaneMode ? ' is-on' : ''}" data-int-action="toggle-airplane" aria-pressed="${airplaneMode ? 'true' : 'false'}">`,
    '        <span class="int-toggle-dot" aria-hidden="true"></span>',
    '        <span data-int-airplane-label>Airplane Mode: ' + (airplaneMode ? 'ON' : 'OFF') + '</span>',
    '      </button>',
    '    </div>',
    `    <div class="int-chips int-chips-nlu">${nluChips}</div>`,
    '    <form class="int-input-row" data-int-form="nlu" autocomplete="off">',
    `      <input class="int-input" type="text" data-int-input="nlu" value="${escapeHtml(state.nluInput || 'Switch to IMAX Cinema and dim lenses to 5')}" placeholder="Say: Switch to IMAX Cinema and dim to 5" aria-label="Offline spatial command" />`,
    '      <button type="submit" class="int-primary int-primary-cyan" data-int-action="run-nlu">Parse offline</button>',
    '    </form>',
    `    <div class="int-nlu-output" data-int-nlu-output aria-live="polite">${nluOutput}</div>`,
    '    <p class="int-footnote">Compound sentences split into ordered protocol calls · parsed badges show exact args · live <code>world.execute()</code> wiring when a simulator world is attached.</p>',
    '  </section>',
    '</div>',
  ].join('\n');
}

/* ── 5. Scoped CSS (injected once) ─────────────────────────────────────────── */

export const INTERPRETER_DEMO_CSS = `
.int-widget {
  --int-bg: #07070d;
  --int-bg-2: #0c0c18;
  --int-panel: rgba(13, 14, 27, 0.78);
  --int-line: rgba(255, 255, 255, 0.09);
  --int-line-strong: rgba(255, 255, 255, 0.16);
  --int-ink: #f8f6fb;
  --int-muted: #a7a3b6;
  --int-dim: #77738a;
  --int-crimson: #ff2e58;
  --int-crimson-soft: #ff6b8b;
  --int-cyan: #38bdf8;
  --int-cyan-soft: #8bdcff;
  --int-gold: #f5c451;
  --int-mint: #2dffb3;
  position: relative;
  overflow: hidden;
  border-radius: 22px;
  border: 1px solid var(--int-line-strong);
  background:
    radial-gradient(1100px 420px at 10% -12%, rgba(255, 46, 88, 0.2), transparent 60%),
    radial-gradient(900px 420px at 96% 0%, rgba(56, 189, 248, 0.16), transparent 58%),
    linear-gradient(155deg, rgba(10, 10, 19, 0.96), rgba(5, 5, 11, 0.98));
  color: var(--int-ink);
  font-family: Inter, ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.5), inset 0 1px 0 rgba(255, 255, 255, 0.06);
  isolation: isolate;
}
.int-widget::before {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image:
    linear-gradient(rgba(255, 255, 255, 0.025) 1px, transparent 1px),
    linear-gradient(90deg, rgba(255, 255, 255, 0.025) 1px, transparent 1px);
  background-size: 42px 42px;
  mask-image: linear-gradient(180deg, rgba(0, 0, 0, 0.8), transparent 78%);
  z-index: -1;
}
.int-widget *, .int-widget *::before, .int-widget *::after { box-sizing: border-box; }
.int-head {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  align-items: center;
  justify-content: space-between;
  padding: 20px 22px 16px;
  border-bottom: 1px solid var(--int-line);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.035), transparent);
}
.int-brand { display: flex; align-items: center; gap: 14px; min-width: 0; }
.int-orb {
  position: relative;
  width: 42px;
  height: 42px;
  flex: 0 0 42px;
  border-radius: 50%;
  background: radial-gradient(circle at 35% 30%, #ffd7e1, #ff2e58 40%, #6d0a22 78%, #12040a);
  box-shadow: 0 0 24px rgba(255, 46, 88, 0.55), inset 0 0 10px rgba(255, 255, 255, 0.35);
}
.int-orb::after {
  content: "";
  position: absolute;
  inset: -6px;
  border-radius: 50%;
  border: 1px solid rgba(255, 46, 88, 0.35);
  animation: int-orb-pulse 2.6s ease-in-out infinite;
}
.int-orb i {
  position: absolute;
  inset: 12px;
  border-radius: 50%;
  background: radial-gradient(circle, #fff 0%, #8bdcff 55%, transparent 72%);
  opacity: 0.85;
}
.int-kicker {
  display: block;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.16em;
  color: var(--int-cyan-soft);
  text-transform: uppercase;
  margin-bottom: 4px;
}
.int-title { margin: 0; font-size: clamp(17px, 2.2vw, 23px); line-height: 1.2; letter-spacing: -0.02em; }
.int-head-badges { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.int-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 999px;
  border: 1px solid var(--int-line-strong);
  background: rgba(255, 255, 255, 0.04);
  color: var(--int-ink);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.04em;
  white-space: nowrap;
}
.int-badge-ttfa { border-color: rgba(255, 46, 88, 0.45); color: #ffc2cf; background: rgba(255, 46, 88, 0.12); }
.int-badge-airplane { border-color: rgba(255, 255, 255, 0.14); color: var(--int-muted); }
.int-badge-airplane.is-on { border-color: rgba(56, 189, 248, 0.5); color: #c7efff; background: rgba(56, 189, 248, 0.13); }
.int-badge-offline { border-color: rgba(45, 255, 179, 0.42); color: #c8ffea; background: rgba(45, 255, 179, 0.1); }
.int-tabs {
  display: flex;
  gap: 8px;
  padding: 12px 22px 0;
  border-bottom: 1px solid var(--int-line);
  background: rgba(5, 5, 11, 0.4);
}
.int-tab {
  appearance: none;
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 12px 12px 0 0;
  background: transparent;
  color: var(--int-muted);
  font: inherit;
  font-size: 13px;
  font-weight: 700;
  padding: 11px 16px 12px;
  cursor: pointer;
  transition: color 0.18s ease, background 0.18s ease, border-color 0.18s ease;
}
.int-tab:hover { color: var(--int-ink); background: rgba(255, 255, 255, 0.04); }
.int-tab.is-active {
  color: var(--int-ink);
  border-color: var(--int-line-strong);
  background: linear-gradient(180deg, rgba(255, 46, 88, 0.16), rgba(13, 14, 27, 0.9));
  box-shadow: inset 0 1px 0 rgba(255, 255, 255, 0.08);
}
.int-panel { padding: 20px 22px 22px; display: flex; flex-direction: column; gap: 14px; }
.int-panel.is-hidden, .int-panel[hidden] { display: none; }
.int-lang-bar {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr) auto;
  gap: 12px;
  align-items: end;
}
.int-lang-field { display: flex; flex-direction: column; gap: 6px; min-width: 0; }
.int-lang-field > span {
  font-size: 10px;
  font-weight: 800;
  letter-spacing: 0.14em;
  text-transform: uppercase;
  color: var(--int-muted);
}
.int-select {
  width: 100%;
  appearance: none;
  border: 1px solid var(--int-line-strong);
  border-radius: 12px;
  padding: 11px 34px 11px 12px;
  color: var(--int-ink);
  background:
    linear-gradient(45deg, transparent 50%, var(--int-muted) 50%) calc(100% - 17px) 50% / 6px 6px no-repeat,
    linear-gradient(135deg, var(--int-muted) 50%, transparent 50%) calc(100% - 11px) 50% / 6px 6px no-repeat,
    rgba(255, 255, 255, 0.045);
  font: inherit;
  font-size: 14px;
  font-weight: 650;
  cursor: pointer;
}
.int-select:focus-visible, .int-input:focus-visible, .int-tab:focus-visible, .int-chip:focus-visible, .int-primary:focus-visible, .int-swap:focus-visible, .int-toggle:focus-visible {
  outline: 2px solid var(--int-cyan);
  outline-offset: 2px;
}
.int-swap {
  width: 42px;
  height: 42px;
  border-radius: 50%;
  border: 1px solid var(--int-line-strong);
  background: linear-gradient(145deg, rgba(255, 46, 88, 0.22), rgba(56, 189, 248, 0.16));
  color: var(--int-ink);
  font-size: 18px;
  cursor: pointer;
  transition: transform 0.18s ease, box-shadow 0.18s ease;
}
.int-swap:hover { transform: rotate(180deg); box-shadow: 0 0 20px rgba(56, 189, 248, 0.28); }
.int-voice-meta { display: flex; flex-direction: column; align-items: flex-end; gap: 5px; }
.int-voice-badge {
  display: inline-flex;
  align-items: baseline;
  gap: 6px;
  padding: 8px 11px;
  border-radius: 12px;
  border: 1px solid rgba(255, 46, 88, 0.35);
  background: rgba(255, 46, 88, 0.1);
  font-size: 12px;
  font-weight: 700;
  white-space: nowrap;
}
.int-voice-badge em { font-style: normal; font-size: 10px; color: var(--int-crimson-soft); letter-spacing: 0.06em; text-transform: uppercase; }
.int-lang-tag { font-size: 10px; color: var(--int-dim); letter-spacing: 0.06em; }
.int-chips { display: flex; flex-wrap: wrap; gap: 7px; }
.int-chip {
  appearance: none;
  border: 1px solid var(--int-line);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.035);
  color: var(--int-muted);
  font: inherit;
  font-size: 12px;
  padding: 7px 11px;
  cursor: pointer;
  transition: color 0.16s ease, border-color 0.16s ease, background 0.16s ease;
  text-align: left;
}
.int-chip:hover { color: var(--int-ink); border-color: rgba(255, 255, 255, 0.22); background: rgba(255, 255, 255, 0.07); }
.int-chip.is-active { color: #ffd9e1; border-color: rgba(255, 46, 88, 0.55); background: rgba(255, 46, 88, 0.15); }
.int-chip-nlu { color: #bde9ff; border-color: rgba(56, 189, 248, 0.22); }
.int-input-row { display: flex; gap: 10px; align-items: stretch; }
.int-input {
  flex: 1 1 auto;
  min-width: 0;
  border: 1px solid var(--int-line-strong);
  border-radius: 12px;
  padding: 12px 14px;
  background: rgba(4, 4, 10, 0.7);
  color: var(--int-ink);
  font: inherit;
  font-size: 14px;
}
.int-input::placeholder { color: var(--int-dim); }
.int-primary {
  appearance: none;
  border: 1px solid rgba(255, 46, 88, 0.7);
  border-radius: 12px;
  padding: 12px 16px;
  background: linear-gradient(145deg, #ff2e58, #b3123a);
  color: #fff;
  font: inherit;
  font-size: 13px;
  font-weight: 800;
  cursor: pointer;
  white-space: nowrap;
  box-shadow: 0 8px 22px rgba(255, 46, 88, 0.28);
  transition: transform 0.16s ease, box-shadow 0.16s ease;
}
.int-primary:hover { transform: translateY(-1px); box-shadow: 0 10px 28px rgba(255, 46, 88, 0.38); }
.int-primary-cyan { border-color: rgba(56, 189, 248, 0.7); background: linear-gradient(145deg, #38bdf8, #0b6b9c); box-shadow: 0 8px 22px rgba(56, 189, 248, 0.25); }
.int-hud-stage {
  position: relative;
  display: grid;
  grid-template-columns: minmax(0, 1fr) 30px minmax(0, 1.25fr);
  gap: 10px;
  align-items: stretch;
  padding: 16px;
  border-radius: 18px;
  border: 1px solid rgba(255, 255, 255, 0.11);
  background:
    radial-gradient(600px 200px at 80% 30%, rgba(56, 189, 248, 0.12), transparent 70%),
    linear-gradient(160deg, rgba(20, 21, 40, 0.72), rgba(8, 8, 16, 0.92));
  overflow: hidden;
}
.int-hud-beam {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: linear-gradient(105deg, transparent 30%, rgba(255, 255, 255, 0.06) 48%, transparent 62%);
  transform: translateX(-60%);
  animation: int-beam 5.2s ease-in-out infinite;
}
.int-hud-card {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 14px;
  border-radius: 13px;
  border: 1px solid var(--int-line);
  background: rgba(7, 7, 14, 0.62);
  min-width: 0;
}
.int-hud-target { border-color: rgba(56, 189, 248, 0.26); box-shadow: inset 0 0 36px rgba(56, 189, 248, 0.06); }
.int-hud-arrow {
  display: grid;
  place-items: center;
  font-size: 18px;
  color: var(--int-crimson-soft);
  text-shadow: 0 0 14px rgba(255, 46, 88, 0.6);
}
.int-hud-tag { font-size: 10px; font-weight: 800; letter-spacing: 0.12em; color: var(--int-muted); text-transform: uppercase; }
.int-hud-text { margin: 0; font-size: clamp(18px, 2.5vw, 26px); line-height: 1.25; letter-spacing: -0.02em; font-weight: 700; overflow-wrap: anywhere; }
.int-hud-translation { color: #fff; text-shadow: 0 0 24px rgba(56, 189, 248, 0.25); }
.int-hud-roman { margin: -2px 0 0; font-size: 13px; color: var(--int-cyan-soft); font-style: italic; overflow-wrap: anywhere; }
.int-hud-roman.is-empty { color: var(--int-dim); font-style: normal; font-size: 11px; }
.int-voice-row { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin-top: 2px; }
.int-voice-chip, .int-source-chip, .int-latency-chip {
  display: inline-flex;
  align-items: center;
  padding: 4px 8px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 700;
  letter-spacing: 0.04em;
  border: 1px solid var(--int-line);
  background: rgba(255, 255, 255, 0.035);
  color: var(--int-muted);
}
.int-voice-chip { border-color: rgba(255, 46, 88, 0.34); color: #ffd0da; background: rgba(255, 46, 88, 0.1); }
.int-source-chip { border-color: rgba(45, 255, 179, 0.28); color: #b8ffe9; }
.int-latency-chip { border-color: rgba(56, 189, 248, 0.28); color: #c4ecff; }
.int-wave {
  display: flex;
  align-items: center;
  gap: 2px;
  height: 34px;
  margin-top: 2px;
  padding: 5px 8px;
  border-radius: 9px;
  background: rgba(0, 0, 0, 0.32);
  border: 1px solid rgba(255, 255, 255, 0.06);
  overflow: hidden;
}
.int-wave-bar {
  flex: 1 1 0;
  min-width: 2px;
  height: calc(var(--int-bar-h, 0.5) * 100%);
  border-radius: 2px;
  background: linear-gradient(180deg, #ff6b8b, #38bdf8);
  transform-origin: center;
  animation: int-wave-pulse 1.1s ease-in-out infinite alternate;
  animation-delay: calc(var(--int-bar-i, 0) * -32ms);
  opacity: 0.9;
}
.int-footnote { margin: 0; font-size: 11px; line-height: 1.55; color: var(--int-dim); }
.int-footnote b { color: var(--int-muted); }
.int-footnote code { color: var(--int-cyan-soft); font-size: 11px; }
.int-airplane-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  align-items: center;
  justify-content: space-between;
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid rgba(56, 189, 248, 0.22);
  background: linear-gradient(140deg, rgba(56, 189, 248, 0.09), rgba(255, 46, 88, 0.06));
}
.int-airplane-copy { display: flex; flex-direction: column; gap: 3px; }
.int-airplane-copy strong { font-size: 13px; letter-spacing: -0.01em; }
.int-airplane-copy span { font-size: 11px; color: var(--int-muted); }
.int-toggle {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  border: 1px solid var(--int-line-strong);
  border-radius: 999px;
  background: rgba(0, 0, 0, 0.32);
  color: var(--int-muted);
  font: inherit;
  font-size: 12px;
  font-weight: 750;
  padding: 8px 12px 8px 9px;
  cursor: pointer;
  transition: border-color 0.16s ease, color 0.16s ease, background 0.16s ease;
}
.int-toggle-dot { width: 14px; height: 14px; border-radius: 50%; background: #4b4759; box-shadow: inset 0 1px 2px rgba(0, 0, 0, 0.5); transition: background 0.16s ease, box-shadow 0.16s ease; }
.int-toggle.is-on { color: #d6f4ff; border-color: rgba(56, 189, 248, 0.55); background: rgba(56, 189, 248, 0.14); }
.int-toggle.is-on .int-toggle-dot { background: var(--int-cyan); box-shadow: 0 0 12px rgba(56, 189, 248, 0.8); }
.int-chips-nlu { gap: 6px; }
.int-nlu-output { display: flex; flex-direction: column; gap: 10px; min-height: 92px; padding: 14px; border-radius: 16px; border: 1px solid var(--int-line); background: rgba(4, 4, 10, 0.62); }
.int-nlu-empty { font-size: 13px; color: var(--int-muted); line-height: 1.5; }
.int-nlu-empty b { color: var(--int-mint); }
.int-nlu-status { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.int-nlu-count { font-size: 11px; color: var(--int-muted); letter-spacing: 0.04em; }
.int-command-badges { display: flex; flex-wrap: wrap; gap: 7px; }
.int-cmd-badge {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 6px 9px;
  border-radius: 10px;
  border: 1px solid rgba(255, 46, 88, 0.38);
  background: rgba(255, 46, 88, 0.1);
  font-size: 11px;
  max-width: 100%;
  flex-wrap: wrap;
}
.int-cmd-badge b { color: #ffd4dd; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11px; }
.int-cmd-badge code { color: #c8ecff; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 10px; overflow-wrap: anywhere; }
.int-cmd-badge em { font-style: normal; color: var(--int-dim); font-size: 9px; }
.int-cmd-badge-miss { border-color: rgba(255, 255, 255, 0.14); background: rgba(255, 255, 255, 0.03); }
.int-json {
  margin: 0;
  padding: 11px 12px;
  border-radius: 11px;
  border: 1px solid rgba(255, 255, 255, 0.08);
  background: rgba(0, 0, 0, 0.42);
  color: #b9f4e2;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 11px;
  line-height: 1.55;
  overflow: auto;
  max-height: 220px;
  white-space: pre;
}
.int-exec-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
.int-exec-list li { display: flex; flex-wrap: wrap; gap: 6px; align-items: baseline; font-size: 12px; color: var(--int-muted); }
.int-exec-list li.is-ok > span { color: var(--int-mint); }
.int-exec-list li.is-error > span { color: var(--int-crimson); }
.int-exec-list b { color: var(--int-ink); font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 11px; }
.int-exec-list small { color: var(--int-dim); font-size: 11px; }
@keyframes int-wave-pulse {
  from { transform: scaleY(0.55); opacity: 0.65; }
  to { transform: scaleY(1); opacity: 1; }
}
@keyframes int-orb-pulse {
  0%, 100% { opacity: 0.65; transform: scale(0.94); }
  50% { opacity: 0.15; transform: scale(1.12); }
}
@keyframes int-beam {
  0%, 55% { transform: translateX(-75%); opacity: 0; }
  70% { opacity: 0.7; }
  100% { transform: translateX(75%); opacity: 0; }
}
@media (max-width: 860px) {
  .int-lang-bar { grid-template-columns: minmax(0, 1fr) auto minmax(0, 1fr); }
  .int-voice-meta { grid-column: 1 / -1; flex-direction: row; align-items: center; justify-content: space-between; }
  .int-hud-stage { grid-template-columns: 1fr; }
  .int-hud-arrow { transform: rotate(90deg); }
}
@media (max-width: 560px) {
  .int-head, .int-panel { padding-left: 14px; padding-right: 14px; }
  .int-tabs { padding-left: 14px; padding-right: 14px; }
  .int-tab { flex: 1 1 auto; font-size: 12px; padding: 10px 10px 11px; }
  .int-input-row { flex-direction: column; }
  .int-lang-bar { grid-template-columns: 1fr; }
  .int-swap { justify-self: center; }
  .int-voice-meta { flex-direction: column; align-items: flex-start; }
}
@media (prefers-reduced-motion: reduce) {
  .int-wave-bar, .int-orb::after, .int-hud-beam { animation: none; }
  .int-swap, .int-primary, .int-toggle, .int-chip, .int-tab { transition: none; }
}
`;

/** Inject the demo stylesheet once per document. Safe no-op without a DOM. */
export function ensureInterpreterStyles(doc) {
  if (!doc || !doc.head || typeof doc.createElement !== 'function') return null;
  if (typeof doc.getElementById === 'function') {
    const existing = doc.getElementById(INTERPRETER_DEMO_STYLE_ID);
    if (existing) return existing;
  }
  const style = doc.createElement('style');
  style.id = INTERPRETER_DEMO_STYLE_ID;
  style.textContent = INTERPRETER_DEMO_CSS;
  doc.head.appendChild(style);
  return style;
}

/* ── 6. Mountable interactive controller ───────────────────────────────────── */

const mountedInstances = new WeakMap();

function clone(value) {
  if (value === undefined) return undefined;
  return JSON.parse(JSON.stringify(value));
}

function resolveInitialText(phraseId, lang) {
  const entry = PHRASEBOOK_BY_ID[phraseId];
  if (entry && entry.translations[lang]) return entry.translations[lang];
  return 'Hello';
}

class InterpreterDemo {
  constructor(container, options = {}) {
    const opts = options && typeof options === 'object' ? options : {};
    this.container = container;
    this.options = opts;
    this.world = opts.world && typeof opts.world.execute === 'function' ? opts.world : null;
    this._destroyed = false;
    this._doc = container.ownerDocument || (typeof document !== 'undefined' ? document : null);
    ensureInterpreterStyles(this._doc);

    const wearerLang = resolveLanguageId(opts.wearerLang ?? opts.wearer) || 'en';
    let guestLang = resolveLanguageId(opts.guestLang ?? opts.guest) || 'ja';
    const phraseId = PHRASEBOOK_BY_ID[opts.phraseId] ? opts.phraseId : 'hello';
    const wearerText = opts.wearerText != null
      ? String(opts.wearerText)
      : resolveInitialText(phraseId, wearerLang);
    const result = translateOffline(wearerText, wearerLang, guestLang);
    const matchedPhrase = findPhraseEntry(wearerText, wearerLang);
    if (!matchedPhrase && opts.wearerText != null) {
      // Keep the caller's initial phrase id only when the text still matches it.
      guestLang = guestLang || 'ja';
    }

    this.state = {
      tab: opts.tab === 'nlu' ? 'nlu' : 'interpreter',
      wearerLang,
      guestLang,
      phraseId: opts.wearerText != null && !matchedPhrase ? null : (matchedPhrase ? matchedPhrase.id : phraseId),
      wearerText,
      detectedLang: detectLanguage(wearerText),
      result,
      airplaneMode: opts.airplaneMode !== false,
      nluInput: opts.nluInput != null ? String(opts.nluInput) : QUICK_NLU_SAMPLES[0],
      nluResult: null,
      nluHistory: [],
      nluRunCount: 0,
      translateCount: 0,
    };

    this._onClick = (event) => this._handleClick(event);
    this._onChange = (event) => this._handleChange(event);
    this._onInput = (event) => this._handleInput(event);
    this._onSubmit = (event) => this._handleSubmit(event);
    this._onKeydown = (event) => this._handleKeydown(event);

    container.innerHTML = buildInterpreterMarkup(this.getState());
    if (typeof container.addEventListener === 'function') {
      container.addEventListener('click', this._onClick);
      container.addEventListener('change', this._onChange);
      container.addEventListener('input', this._onInput);
      container.addEventListener('submit', this._onSubmit);
      container.addEventListener('keydown', this._onKeydown);
    }
    this._cacheRefs();
    this._render();
  }

  _cacheRefs() {
    const root = this.container;
    const q = (sel) => {
      if (!root || typeof root.querySelector !== 'function') return null;
      try { return root.querySelector(sel); } catch { return null; }
    };
    this.el = {
      tabButtons: [],
      panels: [],
      carries: [],
      wearerSelect: q('[data-int-lang="wearer"]'),
      guestSelect: q('[data-int-lang="guest"]'),
      phraseChips: q('[data-int-phrase-chips]'),
      wearerInput: q('[data-int-input="wearer"]'),
      hud: q('[data-int-hud]'),
      translation: q('[data-int-translation]'),
      romanization: q('[data-int-romanization]'),
      sourceChip: q('[data-int-source]'),
      voiceBadge: q('[data-int-voice-badge]'),
      detected: q('[data-int-detected]'),
      airplaneBadge: q('[data-int-airplane-badge]'),
      airplaneToggle: q('[data-int-action="toggle-airplane"]'),
      airplaneLabel: q('[data-int-airplane-label]'),
      nluInput: q('[data-int-input="nlu"]'),
      nluOutput: q('[data-int-nlu-output]'),
    };
    for (const tab of INTERPRETER_TABS) {
      this.el.tabButtons.push(q(`[data-int-tab="${tab}"]`));
      this.el.panels.push(q(`[data-int-panel="${tab}"]`));
    }
    this.el.tabButtons = this.el.tabButtons.filter(Boolean);
    this.el.panels = this.el.panels.filter(Boolean);
  }

  _isInteractiveElement(node) {
    return Boolean(node && this.container && typeof this.container.contains === 'function' && this.container.contains(node));
  }

  _handleClick(event) {
    if (this._destroyed || !event || !event.target) return;
    const target = event.target;
    const closest = typeof target.closest === 'function' ? target.closest('[data-int-action],[data-int-tab],[data-int-sample],[data-int-nlu-sample]') : null;
    if (!closest) return;
    if (this._isInteractiveElement(closest) && !this.container.contains(closest)) return;

    const tab = closest.getAttribute('data-int-tab');
    if (tab) {
      event.preventDefault?.();
      this.setTab(tab);
      return;
    }
    const sample = closest.getAttribute('data-int-sample');
    if (sample) {
      event.preventDefault?.();
      this._loadPhrase(sample);
      return;
    }
    const nluSample = closest.getAttribute('data-int-nlu-sample');
    if (nluSample != null) {
      event.preventDefault?.();
      const sampleText = QUICK_NLU_SAMPLES[Number(nluSample)] || QUICK_NLU_SAMPLES[0];
      this.runOfflineCommand(sampleText);
      return;
    }
    const action = closest.getAttribute('data-int-action');
    if (!action) return;
    event.preventDefault?.();
    if (action === 'swap') this.swapLanguages();
    else if (action === 'translate') this.translatePhrase(this.state.wearerText);
    else if (action === 'toggle-airplane') this.setAirplaneMode(!this.state.airplaneMode);
    else if (action === 'run-nlu') this.runOfflineCommand(this.state.nluInput);
  }

  _handleChange(event) {
    if (this._destroyed || !event || !event.target) return;
    const langRole = event.target.getAttribute?.('data-int-lang');
    const value = event.target.value;
    if (langRole === 'wearer') this.setLanguages({ wearerLang: value, guestLang: this.state.guestLang });
    else if (langRole === 'guest') this.setLanguages({ wearerLang: this.state.wearerLang, guestLang: value });
  }

  _handleInput(event) {
    if (this._destroyed || !event || !event.target) return;
    const target = event.target;
    if (target.getAttribute?.('data-int-input') === 'wearer') {
      this.state.wearerText = String(target.value ?? '');
      this.state.phraseId = null;
      this.state.detectedLang = detectLanguage(this.state.wearerText);
      if (this.el.detected) this.el.detected.textContent = `Detected: ${this.state.detectedLang.toUpperCase()}`;
    } else if (target.getAttribute?.('data-int-input') === 'nlu') {
      this.state.nluInput = String(target.value ?? '');
    }
  }

  _handleSubmit(event) {
    if (this._destroyed || !event) return;
    const form = event.target;
    const kind = form && form.getAttribute ? form.getAttribute('data-int-form') : null;
    if (kind === 'translate') {
      event.preventDefault?.();
      this.translatePhrase(this.state.wearerText);
    } else if (kind === 'nlu') {
      event.preventDefault?.();
      this.runOfflineCommand(this.state.nluInput);
    }
  }

  _handleKeydown(event) {
    if (this._destroyed || !event) return;
    if (event.key === 'Enter' && event.target && event.target.getAttribute) {
      const kind = event.target.getAttribute('data-int-input');
      if (kind === 'wearer') {
        event.preventDefault?.();
        this.translatePhrase(event.target.value ?? this.state.wearerText);
      } else if (kind === 'nlu') {
        event.preventDefault?.();
        this.runOfflineCommand(event.target.value ?? this.state.nluInput);
      }
    }
  }

  _syncDom() {
    const state = this.state;
    const result = state.result || {};
    const wearerLang = getLanguage(state.wearerLang) || LANGUAGE_BY_ID.en;
    const guestLang = getLanguage(state.guestLang) || LANGUAGE_BY_ID.ja;
    const el = this.el || {};

    for (const button of el.tabButtons || []) {
      const isActive = button.getAttribute('data-int-tab') === state.tab;
      button.classList?.toggle?.('is-active', isActive);
      button.setAttribute?.('aria-selected', isActive ? 'true' : 'false');
    }
    for (const panel of el.panels || []) {
      const hidden = panel.getAttribute('data-int-panel') !== state.tab;
      panel.classList?.toggle?.('is-hidden', hidden);
      if (hidden) panel.setAttribute?.('hidden', '');
      else panel.removeAttribute?.('hidden');
    }
    if (el.wearerSelect) el.wearerSelect.value = state.wearerLang;
    if (el.guestSelect) el.guestSelect.value = state.guestLang;
    if (el.wearerInput && el.wearerInput.value !== state.wearerText) el.wearerInput.value = state.wearerText;
    if (el.nluInput && el.nluInput.value !== state.nluInput) el.nluInput.value = state.nluInput;

    if (el.phraseChips && typeof el.phraseChips.innerHTML === 'string') {
      el.phraseChips.innerHTML = QUICK_PHRASE_IDS
        .map((id) => PHRASEBOOK_BY_ID[id])
        .filter(Boolean)
        .map((entry) => {
          const label = entry.translations[state.wearerLang] || entry.translations.en;
          const active = state.phraseId === entry.id;
          return `<button type="button" class="int-chip${active ? ' is-active' : ''}" data-int-sample="${entry.id}">${entry.icon} ${escapeHtml(label)}</button>`;
        }).join('');
    }

    if (el.translation) el.translation.textContent = result.translated || '—';
    if (el.romanization) {
      const roman = result.romanization || '';
      el.romanization.textContent = roman || 'Native script · no romanization needed';
      el.romanization.classList?.toggle?.('is-empty', !roman);
    }
    if (el.sourceChip) el.sourceChip.textContent = renderSourceBadge(result.source);
    if (el.voiceBadge) el.voiceBadge.innerHTML = `NeuTTS · ${escapeHtml(guestLang.voiceName)} <em>${escapeHtml(guestLang.voiceId)}</em>`;
    if (el.detected) el.detected.textContent = `Detected: ${(state.detectedLang || detectLanguage(state.wearerText)).toUpperCase()}`;
    if (el.hud) {
      el.hud.innerHTML = [
        '<div class="int-hud-beam" aria-hidden="true"></div>',
        '<div class="int-hud-card int-hud-source">',
        `<span class="int-hud-tag">WEARER · ${wearerLang.flag} ${wearerLang.badge} · ${escapeHtml(wearerLang.nativeName)}</span>`,
        `<p class="int-hud-text" lang="${wearerLang.id}">${escapeHtml(state.wearerText || '—')}</p>`,
        '</div>',
        '<div class="int-hud-arrow" aria-hidden="true">⇄</div>',
        '<div class="int-hud-card int-hud-target">',
        `<span class="int-hud-tag">GUEST · ${guestLang.flag} ${guestLang.badge} · ${escapeHtml(guestLang.nativeName)}</span>`,
        `<p class="int-hud-text int-hud-translation" lang="${guestLang.id}">${escapeHtml(result.translated || '—')}</p>`,
        `<p class="int-hud-roman${result.romanization ? '' : ' is-empty'}">${escapeHtml(result.romanization || 'Native script · no romanization needed')}</p>`,
        '<div class="int-voice-row">',
        `<span class="int-voice-chip">🔊 ${NEUTTS_TTFA_MS} ms TTFA · ${escapeHtml(guestLang.voiceName)}</span>`,
        `<span class="int-source-chip">${escapeHtml(renderSourceBadge(result.source))}</span>`,
        `<span class="int-latency-chip">${Number(result.latencyMs ?? OFFLINE_TRANSLATE_LATENCY_MS).toFixed(1)} ms · local</span>`,
        '</div>',
        `<div class="int-wave" role="img" aria-label="Simulated ${NEUTTS_TTFA_MS} millisecond NeuTTS TTFA waveform">${renderWaveformBars(result.translated || state.wearerText || 'aura')}</div>`,
        '</div>',
      ].join('');
    }

    if (el.airplaneBadge) {
      el.airplaneBadge.textContent = state.airplaneMode ? '✈ Airplane Mode · Offline' : '☁ Online · Local Ready';
      el.airplaneBadge.classList?.toggle?.('is-on', state.airplaneMode);
    }
    if (el.airplaneToggle) {
      el.airplaneToggle.classList?.toggle?.('is-on', state.airplaneMode);
      el.airplaneToggle.setAttribute?.('aria-pressed', state.airplaneMode ? 'true' : 'false');
    }
    if (el.airplaneLabel) el.airplaneLabel.textContent = `Airplane Mode: ${state.airplaneMode ? 'ON' : 'OFF'}`;

    if (el.nluOutput) {
      const nluResult = state.nluResult;
      if (!nluResult) {
        el.nluOutput.innerHTML = '<div class="int-nlu-empty">Type or tap a spatial command. Offline NLU parses into protocol JSON in <b>0.4 ms</b> with no network.</div>';
      } else {
        const commands = Array.isArray(nluResult.commands) ? nluResult.commands : [];
        const executions = Array.isArray(nluResult.executions) ? nluResult.executions : [];
        const badges = commands.length
          ? commands.map((cmd) => (
            `<span class="int-cmd-badge" data-int-command="${escapeHtml(cmd.name)}">` +
            `<b>${escapeHtml(cmd.name)}</b>` +
            `<code>${escapeHtml(JSON.stringify(cmd.args))}</code>` +
            `<em>${Number(cmd.confidence ?? 0).toFixed(2)}</em>` +
            '</span>'
          )).join('')
          : '<span class="int-cmd-badge int-cmd-badge-miss"><b>no_match</b><code>Try “Switch to IMAX Cinema and dim to 5”</code></span>';
        const execRows = executions.length
          ? `<ul class="int-exec-list">${executions.map((exec) => (
            `<li class="${exec.ok === false ? 'is-error' : 'is-ok'}">` +
            `<span>${exec.ok === false ? '✕' : '✓'}</span> ` +
            `<b>${escapeHtml(exec.name)}</b> ` +
            `<small>${escapeHtml(exec.message || '')}</small></li>`
          )).join('')}</ul>`
          : '';
        const publicPayload = {
          utterance: nluResult.utterance,
          latencyMs: nluResult.latencyMs,
          source: nluResult.source,
          commands: commands.map((cmd) => ({
            name: cmd.name,
            protocolCommand: cmd.protocolCommand,
            args: cmd.args,
            confidence: cmd.confidence,
          })),
        };
        el.nluOutput.innerHTML = [
          '<div class="int-nlu-status">',
          `<span class="int-badge int-badge-offline">${state.airplaneMode ? '✈ OFFLINE NLU' : '⚡ LOCAL NLU'} · ${Number(nluResult.latencyMs ?? OFFLINE_NLU_EXECUTION_MS).toFixed(1)} ms</span>`,
          `<span class="int-nlu-count">${commands.length} command${commands.length === 1 ? '' : 's'} parsed</span>`,
          '</div>',
          `<div class="int-command-badges">${badges}</div>`,
          `<pre class="int-json" aria-label="Parsed protocol JSON">${escapeHtml(JSON.stringify(publicPayload, null, 2))}</pre>`,
          execRows,
        ].join('');
      }
    }
  }

  _render() {
    if (this._destroyed) return;
    try { this._syncDom(); } catch { /* headless mock DOM */ }
  }

  _executeCommands(parsed) {
    const executions = [];
    for (const command of parsed.commands) {
      const protocolCommand = command.protocolCommand || protocolNameFor(command.name);
      if (!this.world) {
        executions.push({
          name: command.name,
          protocolCommand,
          ok: true,
          simulated: true,
          message: 'Parsed locally · no world attached.',
          result: null,
        });
        continue;
      }
      let record;
      try {
        record = this.world.execute(protocolCommand, { ...command.args }, { source: 'offline-nlu' });
      } catch (error) {
        record = { ok: false, message: error instanceof Error ? error.message : String(error), result: null };
      }
      const ok = record ? record.ok !== false : true;
      executions.push({
        name: command.name,
        protocolCommand,
        ok,
        simulated: false,
        message: record?.message || (ok ? `${protocolCommand} complete.` : `${protocolCommand} rejected.`),
        result: record?.result ?? null,
      });
    }
    return executions;
  }

  _loadPhrase(phraseId) {
    if (this._destroyed) return null;
    const entry = PHRASEBOOK_BY_ID[phraseId];
    if (!entry) return null;
    const text = entry.translations[this.state.wearerLang] || entry.translations.en;
    return this.translatePhrase(text, this.state.wearerLang, this.state.guestLang);
  }

  setLanguages(wearerLang, guestLang) {
    if (this._destroyed) return null;
    let nextWearer = wearerLang;
    let nextGuest = guestLang;
    if (wearerLang && typeof wearerLang === 'object') {
      const payload = wearerLang;
      nextWearer = payload.wearerLang ?? payload.wearer ?? payload.from ?? this.state.wearerLang;
      nextGuest = payload.guestLang ?? payload.guest ?? payload.to ?? this.state.guestLang;
    }
    const resolvedWearer = resolveLanguageId(nextWearer);
    const resolvedGuest = resolveLanguageId(nextGuest);
    if (resolvedWearer) this.state.wearerLang = resolvedWearer;
    if (resolvedGuest) this.state.guestLang = resolvedGuest;

    const phraseEntry = this.state.phraseId ? PHRASEBOOK_BY_ID[this.state.phraseId] : findPhraseEntry(this.state.wearerText, this.state.wearerLang);
    if (phraseEntry) {
      this.state.phraseId = phraseEntry.id;
      this.state.wearerText = phraseEntry.translations[this.state.wearerLang];
    }
    this.state.detectedLang = detectLanguage(this.state.wearerText);
    this.state.result = translateOffline(this.state.wearerText, this.state.wearerLang, this.state.guestLang);
    this.state.translateCount += 1;
    this._render();
    return this.getState();
  }

  swapLanguages() {
    if (this._destroyed) return null;
    const previousResult = this.state.result || {};
    const oldWearer = this.state.wearerLang;
    const oldGuest = this.state.guestLang;
    this.state.wearerLang = oldGuest;
    this.state.guestLang = oldWearer;

    const phraseEntry = this.state.phraseId ? PHRASEBOOK_BY_ID[this.state.phraseId] : null;
    if (phraseEntry) {
      this.state.wearerText = phraseEntry.translations[this.state.wearerLang];
    } else if (previousResult.translated) {
      this.state.wearerText = previousResult.translated;
    }
    this.state.detectedLang = detectLanguage(this.state.wearerText);
    this.state.result = translateOffline(this.state.wearerText, this.state.wearerLang, this.state.guestLang);
    this.state.translateCount += 1;
    this._render();
    return this.getState();
  }

  translatePhrase(text, fromLang, toLang) {
    if (this._destroyed) return null;
    let sourceText = text;
    let from = fromLang;
    let to = toLang;
    if (text && typeof text === 'object') {
      sourceText = text.text ?? text.phrase ?? text.wearerText ?? this.state.wearerText;
      from = text.fromLang ?? text.wearerLang ?? text.from;
      to = text.toLang ?? text.guestLang ?? text.to;
    }
    if (sourceText === undefined || sourceText === null) sourceText = this.state.wearerText;
    const resolvedFrom = resolveLanguageId(from) || this.state.wearerLang;
    const resolvedTo = resolveLanguageId(to) || this.state.guestLang;
    this.state.wearerLang = resolvedFrom;
    this.state.guestLang = resolvedTo;
    this.state.wearerText = String(sourceText ?? '').trim();
    this.state.detectedLang = detectLanguage(this.state.wearerText);
    const entry = findPhraseEntry(this.state.wearerText, resolvedFrom);
    this.state.phraseId = entry ? entry.id : null;
    const result = translateOffline(this.state.wearerText, resolvedFrom, resolvedTo);
    this.state.result = result;
    this.state.translateCount += 1;
    this._render();
    return clone(result);
  }

  setTab(tab) {
    if (this._destroyed) return null;
    const raw = String(tab ?? '').toLowerCase();
    const next = INTERPRETER_TABS.includes(raw)
      ? raw
      : (raw === 'live' || raw === 'interpreter' || raw === 'translate') ? 'interpreter'
        : (raw === 'offline' || raw === 'airplane' || raw === 'nlu' || raw === 'commands') ? 'nlu'
          : null;
    if (!next) return null;
    this.state.tab = next;
    this._render();
    return next;
  }

  setAirplaneMode(enabled) {
    if (this._destroyed) return null;
    this.state.airplaneMode = Boolean(enabled);
    this._render();
    return this.state.airplaneMode;
  }

  runOfflineCommand(utterance) {
    if (this._destroyed) return null;
    if (utterance !== undefined && utterance !== null) this.state.nluInput = String(utterance);
    const parsed = parseOfflineSpatialIntent(this.state.nluInput);
    const executions = this._executeCommands(parsed);
    const nluResult = {
      ...parsed,
      executions,
      airplaneMode: this.state.airplaneMode,
      worldAttached: Boolean(this.world),
    };
    this.state.nluResult = nluResult;
    this.state.nluRunCount += 1;
    this.state.tab = 'nlu';
    this.state.nluHistory.push({
      utterance: parsed.utterance,
      commandCount: parsed.commands.length,
      latencyMs: parsed.latencyMs,
      ok: parsed.ok,
    });
    if (this.state.nluHistory.length > 8) this.state.nluHistory.splice(0, this.state.nluHistory.length - 8);
    this._render();
    return clone(nluResult);
  }

  getState() {
    const state = this.state;
    return {
      tab: state.tab,
      wearerLang: state.wearerLang,
      guestLang: state.guestLang,
      wearerLanguage: clone(getLanguage(state.wearerLang)),
      guestLanguage: clone(getLanguage(state.guestLang)),
      phraseId: state.phraseId,
      wearerText: state.wearerText,
      detectedLang: state.detectedLang,
      result: clone(state.result),
      airplaneMode: state.airplaneMode,
      nluInput: state.nluInput,
      nluResult: clone(state.nluResult),
      nluHistory: clone(state.nluHistory),
      nluRunCount: state.nluRunCount,
      translateCount: state.translateCount,
      destroyed: this._destroyed,
    };
  }

  destroy() {
    if (this._destroyed) return false;
    this._destroyed = true;
    const c = this.container;
    if (c && typeof c.removeEventListener === 'function') {
      c.removeEventListener('click', this._onClick);
      c.removeEventListener('change', this._onChange);
      c.removeEventListener('input', this._onInput);
      c.removeEventListener('submit', this._onSubmit);
      c.removeEventListener('keydown', this._onKeydown);
    }
    if (mountedInstances.get(c) === this._controller) mountedInstances.delete(c);
    this.el = {};
    if (c) c.innerHTML = '';
    return true;
  }
}

/**
 * Mount the Interactive 9-Language Live Face-to-Face Interpreter &
 * Offline Airplane-Mode NLU Demo into a container element (or selector).
 *
 * @param {HTMLElement|string} containerEl
 * @param {{ world?: { execute: Function }, wearerLang?: string, guestLang?: string, airplaneMode?: boolean, ... }} [options]
 * @returns {object|null} controller with `{ setLanguages, swapLanguages, translatePhrase, runOfflineCommand, setTab, getState, destroy, ... }`
 */
export function mountInterpreterDemo(containerEl, options = {}) {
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
    try { previous.destroy(); } catch { /* ignore stale teardown */ }
  }

  const instance = new InterpreterDemo(target, opts);
  const controller = {
    containerEl: target,
    get rootEl() { return target && typeof target.querySelector === 'function' ? target.querySelector('[data-int-root]') : null; },
    get destroyed() { return instance._destroyed; },
    get world() { return instance.world; },
    get state() { return instance.getState(); },
    setLanguages: (wearerLang, guestLang) => instance.setLanguages(wearerLang, guestLang),
    swapLanguages: () => instance.swapLanguages(),
    translatePhrase: (text, fromLang, toLang) => instance.translatePhrase(text, fromLang, toLang),
    loadPhrase: (phraseId) => instance._loadPhrase(phraseId),
    runOfflineCommand: (utterance) => instance.runOfflineCommand(utterance),
    setTab: (tab) => instance.setTab(tab),
    setAirplaneMode: (enabled) => instance.setAirplaneMode(enabled),
    getState: () => instance.getState(),
    destroy: () => instance.destroy(),
    _nodes: instance.el,
  };
  instance._controller = controller;
  mountedInstances.set(target, controller);
  return controller;
}

export default mountInterpreterDemo;
