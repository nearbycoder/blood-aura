#!/usr/bin/env node
// Blood Aura · Guided NeuTTS Mini 1 model setup.
// Zero external dependencies — pure Node 20+ ESM.
//
// Downloads the gated neuphonic/neutts-mini-1 Q8_0 GGUF weights using the
// caller's HF_TOKEN environment variable (never hardcoded, printed, or saved),
// fetches stock .mtv voices from Neuphonic's public GitHub repo, verifies GGUF
// magic + SHA256SUMS, and prints instructions for installing neutts.aar.

import { createHash, randomUUID } from 'node:crypto';
import { closeSync, createReadStream, createWriteStream, existsSync, openSync, readSync, statSync } from 'node:fs';
import { mkdir, rename, rm } from 'node:fs/promises';
import { Readable } from 'node:stream';
import { pipeline } from 'node:stream/promises';
import { homedir } from 'node:os';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const root = resolve(fileURLToPath(new URL('..', import.meta.url)));

export const HF_REPO = 'neuphonic/neutts-mini-1';
export const HF_REVISION = 'main';
export const HF_RESOLVE_BASE = `https://huggingface.co/${HF_REPO}/resolve/${HF_REVISION}`;
// Keep the runtime and .mtv references aligned with the catalog transcripts.
export const NEUTTS_REVISION = '508ae30ef672c0c523365d1671fbbd29851ada4d';
export const VOICE_DOWNLOAD_BASE = `https://raw.githubusercontent.com/neuphonic/neutts/${NEUTTS_REVISION}/neutts/voices`;
export const HF_MODEL_PAGE = `https://huggingface.co/${HF_REPO}`;
export const DEFAULT_OUT_DIR = join(root, 'dist', 'neutts');
export const NEUTTS_AAR_PATH = join(root, 'android', 'native-neutts', 'libs', 'neutts.aar');

export const NEUTTS_BUILD_STEPS = [
  'neutts_src="$(mktemp -d)"',
  'git clone https://github.com/neuphonic/neutts.git "$neutts_src"',
  `git -C "$neutts_src" checkout --detach ${NEUTTS_REVISION}`,
  'git -C "$neutts_src" submodule update --init --recursive',
  'export ANDROID_NDK="${ANDROID_NDK:-${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.0.13004108}}"',
  '(cd "$neutts_src/runtime" && NEUTTS_TELEMETRY_DEFAULT=-1 NEUTTS_TELEMETRY_URL="" scripts/build_android.sh --abi arm64-v8a,x86_64)',
  'mkdir -p android/native-neutts/libs',
  'cp "$neutts_src/runtime/dist/android/neutts.aar" android/native-neutts/libs/neutts.aar',
];

export const MODEL_FILES = [
  {
    id: 'backbone',
    fileName: 'neutts-backbone-q8_0.gguf',
    remotePath: 'neutts-backbone-q8_0.gguf',
    kind: 'gguf',
    approxBytes: 54_083_840,
    optional: false,
  },
  {
    id: 'decoder',
    fileName: 'neutts-decoder-q8_0.gguf',
    remotePath: 'neutts-decoder-q8_0.gguf',
    kind: 'gguf',
    approxBytes: 24_452_704,
    optional: false,
  },
  {
    id: 'encoder',
    fileName: 'neutts-voice-encoder-q8_0.gguf',
    remotePath: 'neutts-voice-encoder-q8_0.gguf',
    kind: 'gguf',
    approxBytes: 49_207_712,
    optional: true,
    skipFlag: '--no-encoder',
  },
];

export const JAPANESE_DICTIONARY_FILES = [
  'char.bin',
  'matrix.bin',
  'sys.dic',
  'unk.dic',
  'left-id.def',
  'right-id.def',
  'pos-id.def',
  'rewrite.def',
  'COPYING',
];

export const VOICES = [
  { id: 'amelia', name: 'Amelia', language: 'en', gender: 'female', fileName: 'amelia.mtv', transcript: 'It is part of the National Underground Railroad Network', description: 'Warm American female narrator' },
  { id: 'oscar', name: 'Oscar', language: 'en', gender: 'male', fileName: 'oscar.mtv', transcript: 'Bitcoin mining can be done with graphics cards', description: 'Calm American male narrator' },
  { id: 'jonas', name: 'Jonas', language: 'de', gender: 'male', fileName: 'jonas.mtv', transcript: 'jeden, vom König bis zum einfachen Bürger.', description: 'Clear German male voice' },
  { id: 'lena', name: 'Lena', language: 'de', gender: 'female', fileName: 'lena.mtv', transcript: 'Partikeln – Neutronen und Protonen.', description: 'Bright German female voice' },
  { id: 'felix', name: 'Felix', language: 'de', gender: 'male', fileName: 'felix.mtv', transcript: 'Man darf gespannt sein, was aus der Tastatur werden wird, wenn etwas', description: 'Conversational German male voice' },
  { id: 'lucia', name: 'Lucía', language: 'es', gender: 'female', fileName: 'lucia.mtv', transcript: 'en las aves que todavía las asemejan a los dinosaurios.', description: 'Expressive Spanish female voice' },
  { id: 'carmen', name: 'Carmen', language: 'es', gender: 'female', fileName: 'carmen.mtv', transcript: 'Un ejemplo es visitar, tomar fotografías', description: 'Natural Spanish female voice' },
  { id: 'diego', name: 'Diego', language: 'es', gender: 'male', fileName: 'diego.mtv', transcript: 'Sus adeptos se proponen adoptar ciertas formas de vida', description: 'Steady Spanish male voice' },
  { id: 'camille', name: 'Camille', language: 'fr', gender: 'female', fileName: 'camille.mtv', transcript: 'Il peut être tiré en fil fin, qui peut être tordu', description: 'Soft French female voice' },
  { id: 'chloe', name: 'Chloé', language: 'fr', gender: 'female', fileName: 'chloe.mtv', transcript: 'Il peut être tiré en fil fin, qui peut être tordu et tressé.', description: 'Lively French female voice' },
  { id: 'louis', name: 'Louis', language: 'fr', gender: 'male', fileName: 'louis.mtv', transcript: 'très vivante des penchants spirituels de Muhammad.', description: 'Mellow French male voice' },
  { id: 'giulia', name: 'Giulia', language: 'it', gender: 'female', fileName: 'giulia.mtv', transcript: 'Il termine acaro è usato formalmente dagli entomologi', description: 'Clear Italian female voice' },
  { id: 'marco', name: 'Marco', language: 'it', gender: 'male', fileName: 'marco.mtv', transcript: 'gli studenti possono accedere alle informazioni in qualsiasi momento.', description: 'Friendly Italian male voice' },
  { id: 'haruka', name: 'Haruka', language: 'ja', gender: 'female', fileName: 'haruka.mtv', transcript: 'この共鳴では、磁場と電波の作用で', description: 'Gentle Japanese female voice' },
  { id: 'kenji', name: 'Kenji', language: 'ja', gender: 'male', fileName: 'kenji.mtv', transcript: '昆虫という呼称を正式な意味で使用しています。', description: 'Calm Japanese male voice' },
  { id: 'minji', name: 'Minji', language: 'ko', gender: 'female', fileName: 'minji.mtv', transcript: '잠수함은 물밑에서 움직이도록 설계된 배이며,', description: 'Bright Korean female voice' },
  { id: 'junho', name: 'Junho', language: 'ko', gender: 'male', fileName: 'junho.mtv', transcript: '이십 세기의 연구에 따르면 숨겨지거나 나타나는 두 가지 유전적', description: 'Warm Korean male voice' },
  { id: 'rafael', name: 'Rafael', language: 'pt', gender: 'male', fileName: 'rafael.mtv', transcript: 'quilômetros de espessura no lado visível', description: 'Clear Brazilian Portuguese male voice' },
  { id: 'beatriz', name: 'Beatriz', language: 'pt', gender: 'female', fileName: 'beatriz.mtv', transcript: 'pode decidir que criar um bebê não é do interesse deles,', description: 'Natural Brazilian Portuguese female voice' },
  { id: 'wei', name: 'Wei', language: 'zh', gender: 'male', fileName: 'wei.mtv', transcript: '原子如此微小,以至于这句话末尾的句号处可以', description: 'Clear Mandarin male voice' },
  { id: 'mei', name: 'Mei', language: 'zh', gender: 'female', fileName: 'mei.mtv', transcript: '薄墙不可能长时间抵抗得住一次坚决的', description: 'Warm Mandarin female voice' },
  { id: 'hao', name: 'Hao', language: 'zh', gender: 'male', fileName: 'hao.mtv', transcript: '土耳其三面环海：西面是爱琴海，北面是黑海', description: 'Steady Mandarin male voice' },
];

export const VOICES_BY_ID = new Map(VOICES.map((voice) => [voice.id, voice]));
export const LANGUAGES = [...new Set(VOICES.map((voice) => voice.language))];

function colorsEnabled() {
  if (process.env.NO_COLOR && process.env.NO_COLOR !== '') return false;
  if (process.env.FORCE_COLOR === '0') return false;
  return true;
}

function bold(text) {
  return colorsEnabled() ? `\x1b[1m${text}\x1b[0m` : String(text);
}

export class CliError extends Error {
  constructor(message, exitCode = 1) {
    super(message);
    this.name = 'CliError';
    this.exitCode = exitCode;
  }
}

export function parseArgs(argv) {
  const opts = {
    help: false,
    dryRun: false,
    json: false,
    listVoices: false,
    voicesOnly: false,
    voicesMode: 'none', // 'none' | 'all' | 'selected'
    voiceIds: [],
    out: null,
    includeEncoder: true,
    includeJapanese: true,
    force: false,
  };

  const addVoiceIds = (raw) => {
    const ids = String(raw)
      .split(',')
      .map((id) => id.trim().toLowerCase())
      .filter(Boolean);
    if (ids.length === 0) throw new CliError('Expected at least one voice id.', 2);
    for (const id of ids) {
      if (!VOICES_BY_ID.has(id)) {
        throw new CliError(
          `Unknown NeuTTS voice "${id}". Valid voices (${VOICES.length}): ${VOICES.map((voice) => voice.id).join(', ')}`,
          2,
        );
      }
      if (!opts.voiceIds.includes(id)) opts.voiceIds.push(id);
    }
  };

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--help' || arg === '-h') {
      opts.help = true;
    } else if (arg === '--dry-run') {
      opts.dryRun = true;
    } else if (arg === '--json') {
      opts.json = true;
    } else if (arg === '--list-voices') {
      opts.listVoices = true;
    } else if (arg === '--voices-only') {
      opts.voicesOnly = true;
    } else if (arg === '--no-encoder') {
      opts.includeEncoder = false;
    } else if (arg === '--no-japanese') {
      opts.includeJapanese = false;
    } else if (arg === '--force') {
      opts.force = true;
    } else if (arg === '--voices') {
      opts.voicesMode = 'all';
      const next = argv[i + 1];
      if (next && !next.startsWith('-')) {
        addVoiceIds(next);
        opts.voicesMode = 'selected';
        i += 1;
      }
    } else if (arg.startsWith('--voices=')) {
      addVoiceIds(arg.slice('--voices='.length));
      opts.voicesMode = 'selected';
    } else if (arg === '--voice') {
      const value = argv[i + 1];
      if (!value || value.startsWith('-')) {
        throw new CliError('--voice requires a voice id (for example: --voice amelia).', 2);
      }
      addVoiceIds(value);
      opts.voicesMode = 'selected';
      i += 1;
    } else if (arg.startsWith('--voice=')) {
      addVoiceIds(arg.slice('--voice='.length));
      opts.voicesMode = 'selected';
    } else if (arg === '--out') {
      const value = argv[i + 1];
      if (!value || value.startsWith('-')) {
        throw new CliError('--out requires a directory path.', 2);
      }
      opts.out = value;
      i += 1;
    } else if (arg.startsWith('--out=')) {
      const value = arg.slice('--out='.length);
      if (!value) throw new CliError('--out requires a directory path.', 2);
      opts.out = value;
    } else if (arg.startsWith('-')) {
      throw new CliError(`Unknown option: ${arg}`, 2);
    } else {
      // Positional arguments are treated as voice ids for convenience.
      addVoiceIds(arg);
      opts.voicesMode = 'selected';
    }
  }

  return opts;
}

function expandHome(pathValue, env = process.env) {
  if (!pathValue) return pathValue;
  if (pathValue === '~') return env.HOME || env.USERPROFILE || homedir();
  if (pathValue.startsWith('~/')) {
    return join(env.HOME || env.USERPROFILE || homedir(), pathValue.slice(2));
  }
  return pathValue;
}

export function resolveOutDir(opts, env = process.env) {
  if (opts.out) return resolve(expandHome(opts.out, env));
  return DEFAULT_OUT_DIR;
}

function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  if (bytes >= 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${bytes} B`;
}

function normalizeManifestPath(value) {
  return String(value).trim().replace(/\\/g, '/').replace(/^\.\//, '');
}

export function parseSha256Sums(text) {
  const map = new Map();
  for (const line of String(text).split(/\r?\n/)) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;
    const match = trimmed.match(/^([0-9a-fA-F]{64})\s+\*?(.+?)\s*$/);
    if (!match) continue;
    map.set(normalizeManifestPath(match[2]), match[1].toLowerCase());
  }
  return map;
}

export function findExpectedSha(manifest, file) {
  if (!manifest || manifest.size === 0) return null;
  const candidates = [
    file.remotePath,
    file.fileName,
    file.fileName ? basename(file.fileName) : null,
    basename(file.remotePath),
  ].filter(Boolean);
  for (const candidate of candidates) {
    const hash = manifest.get(normalizeManifestPath(candidate));
    if (hash) return hash;
  }
  return null;
}

export function isGgufFile(file) {
  try {
    const fd = openSync(file, 'r');
    try {
      const header = Buffer.alloc(4);
      const read = readSync(fd, header, 0, 4, 0);
      return read === 4 && header.toString('ascii') === 'GGUF';
    } finally {
      closeSync(fd);
    }
  } catch {
    return false;
  }
}

// Match the Android installer and Mini 1 loader without loading the voice into RAM.
function isMtvFile(file, size) {
  const fd = openSync(file, 'r');
  try {
    const header = Buffer.alloc(16);
    if (readSync(fd, header, 0, 16, 0) !== 16 || header.readUInt32LE(0) !== 0x3156544d) return false;
    const frames = header.readInt32LE(4);
    const width = header.readInt32LE(8);
    const events = header.readInt32LE(12);
    return frames > 0 && width === 512 && events >= frames && size >= 16 + (frames * width + events) * 4;
  } finally {
    closeSync(fd);
  }
}

function structuralCheck(filePath, kind) {
  let size = 0;
  try {
    const info = statSync(filePath);
    if (!info.isFile()) return { ok: false, reason: 'not a regular file' };
    size = info.size;
  } catch {
    return { ok: false, reason: 'missing' };
  }
  if (kind === 'gguf') {
    if (!isGgufFile(filePath)) return { ok: false, reason: 'bad GGUF magic (expected "GGUF")' };
    if (size <= 4) return { ok: false, reason: 'empty GGUF file' };
    return { ok: true, size };
  }
  if (kind === 'mtv') {
    if (!isMtvFile(filePath, size)) return { ok: false, reason: 'invalid MTV1 header or incomplete voice payload' };
    return { ok: true, size };
  }
  if (size === 0) return { ok: false, reason: 'empty file' };
  return { ok: true, size };
}

export async function sha256File(filePath) {
  const hash = createHash('sha256');
  for await (const chunk of createReadStream(filePath)) {
    hash.update(chunk);
  }
  return hash.digest('hex');
}

export function buildPlan({ opts, outDir, env = process.env }) {
  const files = [];

  for (const model of opts.voicesOnly ? [] : MODEL_FILES) {
    if (model.id === 'encoder' && !opts.includeEncoder) continue;
    files.push({
      id: model.id,
      source: 'huggingface',
      kind: model.kind,
      remotePath: model.remotePath,
      fileName: model.fileName,
      url: `${HF_RESOLVE_BASE}/${model.remotePath}`,
      dest: join(outDir, model.fileName),
      approxBytes: model.approxBytes,
      optional: model.optional,
    });
  }

  if (opts.includeJapanese && !opts.voicesOnly) {
    const binaryCount = JAPANESE_DICTIONARY_FILES.filter(name => /\.(bin|dic)$/.test(name)).length;
    const textBytes = 1024 * (JAPANESE_DICTIONARY_FILES.length - binaryCount);
    const approxEach = Math.round((108_000_000 - textBytes) / binaryCount);
    for (const name of JAPANESE_DICTIONARY_FILES) {
      const remotePath = `japanese/${name}`;
      files.push({
        id: `japanese:${name}`,
        source: 'huggingface',
        kind: name === 'COPYING' || name.endsWith('.def') ? 'text' : 'binary',
        remotePath,
        fileName: name,
        url: `${HF_RESOLVE_BASE}/${remotePath}`,
        dest: join(outDir, 'japanese', name),
        approxBytes: name === 'COPYING' || name.endsWith('.def') ? 1024 : approxEach,
        optional: true,
      });
    }
  }

  let voiceIds = [];
  if (opts.voiceIds.length > 0) {
    voiceIds = [...new Set(opts.voiceIds)];
  } else if (opts.voicesOnly || opts.voicesMode === 'all') {
    voiceIds = VOICES.map((voice) => voice.id);
  }

  for (const id of voiceIds) {
    const voice = VOICES_BY_ID.get(id);
    if (!voice) {
      throw new CliError(
        `Unknown NeuTTS voice "${id}". Valid voices (${VOICES.length}): ${VOICES.map((v) => v.id).join(', ')}`,
        2,
      );
    }
    files.push({
      id: `voice:${voice.id}`,
      source: 'github',
      kind: 'mtv',
      voiceId: voice.id,
      remotePath: voice.fileName,
      fileName: voice.fileName,
      url: `${VOICE_DOWNLOAD_BASE}/${voice.fileName}`,
      dest: join(outDir, 'voices', voice.fileName),
      approxBytes: 92_000,
      optional: true,
    });
  }

  const token = opts.voicesOnly ? '' : String(env.HF_TOKEN ?? '').trim();
  return {
    repo: HF_REPO,
    revision: HF_REVISION,
    outDir,
    hfTokenPresent: token.length > 0,
    token,
    files,
    voices: voiceIds,
    manifest: opts.voicesOnly ? null : {
      remotePath: 'SHA256SUMS',
      url: `${HF_RESOLVE_BASE}/SHA256SUMS`,
    },
    aar: {
      path: NEUTTS_AAR_PATH,
      present: existsSync(NEUTTS_AAR_PATH),
    },
  };
}

function printAarInstructions({ outDir, log = console.log } = {}) {
  log('Optional NeuTTS build from the Blood Aura checkout (NDK r28+, CMake 3.22.1+, ANDROID_HOME set)');
  for (const step of NEUTTS_BUILD_STEPS) log('  ' + step);
  log('An installed Android voice handles speech until the native model and voice files are ready.');
  log('For gated model files, review and accept the license at ' + HF_MODEL_PAGE);
  if (outDir) {
    log('');
    log('Next steps:');
    log(`  node scripts/sideload-aura.mjs --apk <app-debug.apk> --push-models "${outDir}"`);
    log('  node scripts/doctor.mjs');
  }
}

export function helpText() {
  return [
    bold('Blood Aura · NeuTTS Mini 1 Setup'),
    '',
    'Guided downloader for the gated neuphonic/neutts-mini-1 Q8_0 GGUF weights and',
    'the 22 built-in .mtv voices. Uses your HF_TOKEN environment variable for gated',
    'Hugging Face files; the token is never hardcoded, printed, or written to disk.',
    '',
    bold('Usage'),
    '  node scripts/setup-neutts.mjs [options] [voice-id ...]',
    '',
    bold('Options'),
    '  --help, -h            Show this help and exit',
    '  --dry-run             Show the download plan, URLs, checks, and AAR steps without network or writes',
    '  --out <dir>           Output directory (default: dist/neutts)',
    '  --voices [id,id...]   Fetch all 22 stock voices, or only the listed voice ids',
    '  --voice <id>          Fetch one stock voice (repeatable; accepts comma-separated ids)',
    '  --list-voices         List all 22 built-in voices across 9 languages and exit',
    '  --voices-only         Download public voices without model files or a token. Use --voice to select one.',
    '  --no-encoder          Skip neutts-voice-encoder-q8_0.gguf (needed for voice cloning)',
    '  --no-japanese         Skip the optional japanese/ dictionary (needed only for Japanese TTS)',
    '  --force               Re-download files even when an existing copy is valid',
    '  --json                Emit a machine-readable plan/result on stdout',
    '',
    bold('Environment'),
    '  HF_TOKEN              Hugging Face read token with access to neuphonic/neutts-mini-1',
    '                        Accept the license first: https://huggingface.co/neuphonic/neutts-mini-1',
    '                        Export it in your shell; it is never saved by this script.',
    '',
    bold('Verification'),
    '  • GGUF files must start with the "GGUF" magic header.',
    '  • Check each MTV1 voice header, frame dimensions and payload length.',
    '  • SHA256SUMS from the Hugging Face repo is verified when reachable; mismatches are rejected.',
    '  • Voice downloads use public raw.githubusercontent.com with no token.',
    '',
    bold('Optional neural runtime'),
    '  Add android/native-neutts/libs/neutts.aar to enable the NeuTTS installer.',
    '  Android speech remains available while the model and voices are being installed.',
    '',
    bold('Examples'),
    '  node scripts/setup-neutts.mjs --dry-run --voices --out dist/neutts',
    '  HF_TOKEN=hf_xxx node scripts/setup-neutts.mjs --out dist/neutts --voices',
    '  HF_TOKEN=hf_xxx node scripts/setup-neutts.mjs --voice amelia --no-japanese',
    '  node scripts/setup-neutts.mjs --list-voices',
    '',
  ].join('\n');
}

function listVoicesText() {
  const idWidth = Math.max('ID'.length, ...VOICES.map((voice) => voice.id.length));
  const nameWidth = Math.max('NAME'.length, ...VOICES.map((voice) => voice.name.length));
  const langWidth = Math.max('LANG'.length, ...VOICES.map((voice) => voice.language.length));
  const genderWidth = Math.max('GENDER'.length, ...VOICES.map((voice) => voice.gender.length));
  const lines = [
    bold(`Blood Aura · NeuTTS Mini 1 stock voices (${VOICES.length} voices · ${LANGUAGES.length} languages)`),
    '',
    `  ${'ID'.padEnd(idWidth)}  ${'NAME'.padEnd(nameWidth)}  ${'LANG'.padEnd(langWidth)}  ${'GENDER'.padEnd(genderWidth)}  FILE`,
    `  ${'─'.repeat(idWidth)}  ${'─'.repeat(nameWidth)}  ${'─'.repeat(langWidth)}  ${'─'.repeat(genderWidth)}  ${'─'.repeat(16)}`,
  ];
  for (const voice of VOICES) {
    lines.push(
      `  ${voice.id.padEnd(idWidth)}  ${voice.name.padEnd(nameWidth)}  ${voice.language.padEnd(langWidth)}  ${voice.gender.padEnd(genderWidth)}  ${voice.fileName}`,
    );
  }
  lines.push('');
  lines.push('Download all 22:  node scripts/setup-neutts.mjs --voices-only');
  lines.push('Download one:     node scripts/setup-neutts.mjs --voices-only --voice amelia');
  lines.push('');
  return lines.join('\n');
}

function dryRunText(plan, log = console.log) {
  const totalApprox = plan.files.reduce((sum, file) => sum + (file.approxBytes ?? 0), 0);
  log(bold('Blood Aura · NeuTTS Mini 1 Setup (dry run)'));
  log('');
  if (plan.manifest) log(`Model repository : ${plan.repo} (${plan.revision}, gated · NeuTTS Open License 1.1)`);
  log(`Output directory : ${plan.outDir}`);
  if (plan.manifest) log(`HF_TOKEN         : ${plan.hfTokenPresent ? 'set (hidden; never printed or saved)' : 'not set — required for gated Hugging Face files'}`);
  log(`Stock voices     : ${plan.voices.length > 0 ? `${plan.voices.length} selected (${plan.voices.join(', ')})` : 'none selected — use --voices (all 22) or --voice <id>'}`);
  log('');
  log(bold(`Planned downloads (${plan.files.length} files, ~${formatBytes(totalApprox)}):`));
  for (const file of plan.files) {
    const tag = file.source === 'huggingface' ? 'HF' : 'GH';
    const relDest = relative(plan.outDir, file.dest) || basename(file.dest);
    log(`  [${tag}] ${file.remotePath} -> ${relDest} (~${formatBytes(file.approxBytes)})`);
  }
  log('');
  if (plan.manifest) log(`SHA-256 manifest : ${plan.manifest.url}`);
  log('Structural checks: GGUF magic header "GGUF" · MTV1 voice header and payload length');
  log(plan.manifest ? 'Only gated downloads use HF_TOKEN. The token is never saved.' : 'Public voices require no Hugging Face token.');
  log('');
  printAarInstructions({ outDir: plan.outDir, log });
  log('');
  log('Dry run only: no files were written and no network requests were made.');
}

function jsonPlan(plan) {
  return {
    dryRun: true,
    repo: plan.repo,
    revision: plan.revision,
    outDir: plan.outDir,
    hfTokenPresent: plan.hfTokenPresent,
    files: plan.files.map((file) => ({
      id: file.id,
      source: file.source,
      kind: file.kind,
      remotePath: file.remotePath,
      url: file.url,
      dest: file.dest,
      approxBytes: file.approxBytes,
      optional: file.optional,
    })),
    voices: plan.voices,
    manifest: plan.manifest,
    verification: plan.manifest ? ['gguf-magic:GGUF', 'mtv-header:MTV1', 'sha256sums:when-reachable'] : ['mtv-header:MTV1'],
    aar: {
      target: NEUTTS_AAR_PATH,
      present: plan.aar.present,
      instructions: NEUTTS_BUILD_STEPS,
    },
  };
}

function authHeaders(url, token) {
  const headers = {
    'User-Agent': 'blood-aura-neutts-setup/0.1 (Node.js)',
  };
  if (token && new URL(url).origin === 'https://huggingface.co') headers.Authorization = `Bearer ${token}`;
  return headers;
}

function licenseError(fileLabel) {
  return new CliError(
    [
      `Hugging Face rejected the request for ${fileLabel} (401/403).`,
      `  1. Accept the NeuTTS Open License 1.1: ${HF_MODEL_PAGE}`,
      '  2. Create a read token: https://huggingface.co/settings/tokens',
      '  3. Export it for this shell only: export HF_TOKEN=hf_...',
      '     (HF_TOKEN is never hardcoded, printed, or saved to disk.)',
    ].join('\n'),
    1,
  );
}

async function fetchWithAuthRedirects(url, token, fetchImpl = fetch) {
  let current = url;
  for (let redirects = 0; redirects < 6; redirects += 1) {
    const response = await fetchImpl(current, {
      headers: authHeaders(current, token),
      redirect: 'manual',
    });
    const isRedirect = [301, 302, 303, 307, 308].includes(response.status);
    if (!isRedirect) return response;
    const location = response.headers?.get?.('location');
    if (!location) return response;
    try {
      await response.body?.cancel?.();
    } catch {
      // ignore body cancellation errors
    }
    const next = new URL(location, current);
    if (next.protocol !== 'https:') throw new Error('Download redirect must use HTTPS');
    current = next.href;
  }
  throw new Error('Too many redirects while contacting Hugging Face');
}

async function fetchManifest(url, token, log) {
  let response;
  try {
    response = await fetchWithAuthRedirects(url, token);
  } catch (error) {
    log(`! Could not reach SHA256SUMS (${error.message}); continuing with structural verification only.`);
    return new Map();
  }
  if (response.status === 401 || response.status === 403) {
    throw licenseError('SHA256SUMS');
  }
  if (!response.ok) {
    log(`! SHA256SUMS unavailable (HTTP ${response.status}); continuing with structural verification only.`);
    return new Map();
  }
  const text = await response.text();
  const manifest = parseSha256Sums(text);
  if (manifest.size === 0) {
    log('! SHA256SUMS was empty or unparseable; continuing with structural verification only.');
  }
  return manifest;
}

async function verifyExisting(file, manifest) {
  const structural = structuralCheck(file.dest, file.kind);
  if (!structural.ok) return { ok: false, reason: structural.reason };
  const expected = findExpectedSha(manifest, file);
  if (expected) {
    const actual = await sha256File(file.dest);
    if (actual.toLowerCase() !== expected.toLowerCase()) {
      return { ok: false, reason: 'SHA-256 mismatch' };
    }
  }
  return { ok: true, size: structural.size };
}

export async function downloadFile({ file, token, manifest, force = false, log = console.log, fetchImpl = fetch }) {
  const existing = !force && existsSync(file.dest) ? await verifyExisting(file, manifest) : null;
  if (existing?.ok) {
    log(`✓ ${file.remotePath} — already present and verified (${formatBytes(existing.size)})`);
    return { status: 'skipped', size: existing.size };
  }
  if (existing && !existing.ok) {
    log(`! ${file.remotePath} — existing file failed verification (${existing.reason}); re-downloading`);
  }

  const url = file.url;
  if (file.source === 'huggingface' && !token) {
    throw new CliError('HF_TOKEN is required for gated Hugging Face downloads. Use --dry-run to preview without a token.', 1);
  }

  log(`↓ Downloading ${file.remotePath} ...`);
  let response;
  try {
    response = await fetchWithAuthRedirects(url, file.source === 'huggingface' ? token : null, fetchImpl);
  } catch (error) {
    throw new CliError(`Download failed for ${file.remotePath}: ${error.message}`, 1);
  }
  if (file.source === 'huggingface' && (response.status === 401 || response.status === 403)) {
    throw licenseError(file.remotePath);
  }
  if (!response.ok) {
    throw new CliError(`Download failed for ${file.remotePath}: HTTP ${response.status} ${response.statusText ?? ''}`.trim(), 1);
  }
  if (!response.body) {
    throw new CliError(`Download failed for ${file.remotePath}: empty response body`, 1);
  }

  await mkdir(dirname(file.dest), { recursive: true });
  const tempFile = `${file.dest}.part-${randomUUID()}`;

  try {
    await pipeline(Readable.fromWeb(response.body), createWriteStream(tempFile));

    const declared = response.headers.get('content-length');
    const encoding = response.headers.get('content-encoding');
    if (declared !== null && (!encoding || encoding === 'identity') && statSync(tempFile).size !== Number(declared)) {
      throw new CliError(`Download length mismatch for ${file.remotePath}.`, 1);
    }
    const structural = structuralCheck(tempFile, file.kind);
    if (!structural.ok) {
      throw new CliError(
        `Downloaded ${file.remotePath} failed validation: ${structural.reason}.`,
        1,
      );
    }

    const expected = findExpectedSha(manifest, file);
    let sha256 = null;
    if (expected) {
      sha256 = await sha256File(tempFile);
      if (sha256.toLowerCase() !== expected.toLowerCase()) {
        throw new CliError(
          `SHA-256 mismatch for ${file.remotePath}: expected ${expected}, got ${sha256}. Refusing to install corrupted file.`,
          1,
        );
      }
    }

    await rename(tempFile, file.dest);
    log(`✓ ${file.remotePath} — downloaded and verified (${formatBytes(structural.size)}${expected ? ', SHA-256 OK' : ''})`);
    return { status: 'downloaded', size: structural.size, sha256 };
  } catch (error) {
    await rm(tempFile, { force: true }).catch(() => {});
    if (error instanceof CliError) throw error;
    throw new CliError(`Failed while downloading ${file.remotePath}: ${error.message}`, 1);
  }
}

async function runSetup(opts, plan, log, jsonMode) {
  const { token } = plan;
  if (!plan.hfTokenPresent && plan.files.some((file) => file.source === 'huggingface')) {
    throw new CliError(
      [
        'HF_TOKEN is not set. The neuphonic/neutts-mini-1 weights are gated on Hugging Face.',
        `  1. Accept the NeuTTS Open License 1.1: ${HF_MODEL_PAGE}`,
        '  2. Create a read token: https://huggingface.co/settings/tokens',
        '  3. Export it for this shell only: export HF_TOKEN=hf_...',
        '     (The token is never hardcoded, printed, or saved to disk.)',
        'Tip: run with --dry-run to preview the plan without a token.',
      ].join('\n'),
      1,
    );
  }

  log('Blood Aura · NeuTTS Mini 1 Setup');
  log(`Output directory: ${plan.outDir}`);
  log(`HF_TOKEN: ${plan.hfTokenPresent ? 'set (hidden; never saved)' : 'not needed'}`);
  log('');

  let manifest = new Map();
  if (plan.files.some((file) => file.source === 'huggingface')) {
    manifest = await fetchManifest(plan.manifest.url, token, log);
    if (manifest.size > 0) log(`✓ Loaded SHA256SUMS manifest (${manifest.size} entries)`);
  }

  const results = [];
  let downloaded = 0;
  let skipped = 0;
  for (const file of plan.files) {
    const result = await downloadFile({
      file,
      token,
      manifest,
      force: opts.force,
      log,
    });
    results.push({
      id: file.id,
      remotePath: file.remotePath,
      dest: file.dest,
      status: result.status,
      size: result.size,
    });
    if (result.status === 'downloaded') downloaded += 1;
    else skipped += 1;
  }

  log('');
  log(`✓ Setup complete — ${downloaded} downloaded, ${skipped} already valid → ${plan.outDir}`);
  log('');
  printAarInstructions({ outDir: plan.outDir, log });

  if (jsonMode) {
    return {
      dryRun: false,
      ok: true,
      repo: plan.repo,
      revision: plan.revision,
      outDir: plan.outDir,
      manifestEntries: manifest.size,
      downloaded,
      skipped,
      files: results,
      aar: { target: NEUTTS_AAR_PATH, present: existsSync(NEUTTS_AAR_PATH) },
    };
  }
  return null;
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (opts.help) {
    process.stdout.write(helpText());
    return 0;
  }

  const jsonMode = opts.json;
  const log = jsonMode ? () => {} : console.log;

  if (opts.listVoices) {
    if (jsonMode) {
      process.stdout.write(
        `${JSON.stringify(
          {
            count: VOICES.length,
            languages: LANGUAGES,
            voices: VOICES,
          },
          null,
          2,
        )}\n`,
      );
    } else {
      process.stdout.write(listVoicesText());
    }
    return 0;
  }

  const outDir = resolveOutDir(opts, process.env);
  const plan = buildPlan({ opts, outDir, env: process.env });

  if (opts.dryRun) {
    if (jsonMode) {
      process.stdout.write(`${JSON.stringify(jsonPlan(plan), null, 2)}\n`);
    } else {
      dryRunText(plan, console.log);
    }
    return 0;
  }

  if (jsonMode) {
    // Route progress / errors to stderr so stdout stays valid JSON.
    const errLog = (...args) => console.error(...args);
    const result = await runSetup(opts, plan, errLog, true);
    process.stdout.write(`${JSON.stringify(result, null, 2)}\n`);
    return 0;
  }

  await runSetup(opts, plan, console.log, false);
  return 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main()
    .then((code) => {
      process.exitCode = code ?? 0;
    })
    .catch((error) => {
      console.error(`✗ ${error.message}`);
      process.exitCode = error.exitCode ?? 1;
    });
}
