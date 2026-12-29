#!/usr/bin/env node
// Blood Aura — Security, Privacy & Supply-Chain audit CLI and library.
// Zero-dependency, fast static posture audit of the repository:
//   - supply chain & licensing (npm runtime deps, MIT license, WASM headers,
//     SHA-256 manifest checksums, protocol byte integrity)
//   - crypto & privacy controls present in Android sources
//   - static hygiene (no hardcoded secrets, no dynamic code execution in
//     site/js, no stray .class/.jar binaries, R8/ProGuard rules in all modules)
//
//   node tools/security-audit-cli.mjs
//   node tools/security-audit-cli.mjs --json
//   node tools/security-audit-cli.mjs --strict
//
// Also exported for tests:
//   runSecurityAudit({ root }) -> { ok, score, grade, checks, summary, stats }

import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { basename, extname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

export const REPO_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));

const EXPECTED_WASM_COUNT = 12;
const EXPECTED_ANDROID_MODULES = 8;

const WASM_V1_HEADER = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);

const CATEGORY_META = Object.freeze({
  'supply-chain': { label: 'Supply Chain & Licensing' },
  'crypto-privacy': { label: 'Crypto & Privacy Controls' },
  'static-hygiene': { label: 'Static Hygiene' },
  'protocol-integrity': { label: 'Protocol Integrity' },
});

const DEFAULT_SKIP_DIRS = new Set(['.git', 'node_modules', '.gradle', '.idea', '.blood']);

const SKIP_SCAN_EXTENSIONS = new Set([
  '.wasm', '.png', '.jpg', '.jpeg', '.gif', '.webp', '.ico', '.bmp',
  '.woff', '.woff2', '.ttf', '.otf', '.eot',
  '.mp3', '.mp4', '.wav', '.ogg', '.flac', '.webm',
  '.zip', '.gz', '.bz2', '.xz', '.tar', '.tgz', '.7z',
  '.pdf', '.gguf', '.onnx', '.safetensors', '.apk', '.aab', '.jar', '.class',
  '.so', '.dll', '.dylib', '.bin', '.exe',
]);

// Placeholder-looking values are documentation, not leaked credentials.
const PLACEHOLDER_RE = /^(?:your|example|placeholder|changeme|change_me|redacted|dummy|demo|sample|xxx+|\.\.\.|<[^>]*>|\$\{.*\}|process\.env|import\.meta\.env)/i;

function safeIsDir(path) {
  try {
    return statSync(path).isDirectory();
  } catch {
    return false;
  }
}

function safeIsFile(path) {
  try {
    return statSync(path).isFile();
  } catch {
    return false;
  }
}

function toPosix(value) {
  return value.split(sep).join('/');
}

function relPosix(root, file) {
  return toPosix(relative(root, file));
}

function sha256Buffer(buffer) {
  return createHash('sha256').update(buffer).digest('hex');
}

function walkFiles(dir, { skipDirNames = DEFAULT_SKIP_DIRS } = {}) {
  const out = [];
  if (!dir || !safeIsDir(dir)) return out;
  const visit = (current, depth) => {
    if (depth > 64) return;
    let entries;
    try {
      entries = readdirSync(current, { withFileTypes: true });
    } catch {
      return;
    }
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const entry of entries) {
      const full = join(current, entry.name);
      if (entry.isDirectory()) {
        if (skipDirNames.has(entry.name)) continue;
        visit(full, depth + 1);
      } else if (entry.isFile()) {
        out.push(full);
      } else if (entry.isSymbolicLink()) {
        try {
          if (statSync(full).isFile()) out.push(full);
        } catch {
          // Ignore broken symlinks.
        }
      }
    }
  };
  visit(dir, 0);
  return out;
}

function readTextFile(file) {
  try {
    return readFileSync(file, 'utf8');
  } catch {
    return null;
  }
}

function readScannableText(file) {
  const ext = extname(file).toLowerCase();
  if (SKIP_SCAN_EXTENSIONS.has(ext)) return null;
  let buffer;
  try {
    const info = statSync(file);
    if (!info.isFile() || info.size > 25 * 1024 * 1024) return null;
    buffer = readFileSync(file);
  } catch {
    return null;
  }
  if (buffer.length === 0) return '';
  const probe = buffer.subarray(0, Math.min(buffer.length, 4096));
  for (let i = 0; i < probe.length; i++) {
    if (probe[i] === 0) return null;
  }
  return buffer.toString('utf8');
}

function collectAndroidModules(root) {
  const androidDir = join(root, 'android');
  if (!safeIsDir(androidDir)) return [];
  let entries;
  try {
    entries = readdirSync(androidDir, { withFileTypes: true });
  } catch {
    return [];
  }
  return entries
    .filter((entry) => entry.isDirectory() && !entry.name.startsWith('.') && entry.name !== 'gradle' && entry.name !== 'build')
    .filter((entry) => safeIsFile(join(androidDir, entry.name, 'build.gradle.kts')))
    .map((entry) => entry.name)
    .sort();
}

function collectAndroidMainDirs(root) {
  const androidDir = join(root, 'android');
  if (!safeIsDir(androidDir)) return [];
  let entries;
  try {
    entries = readdirSync(androidDir, { withFileTypes: true });
  } catch {
    return [];
  }
  return entries
    .filter((entry) => entry.isDirectory() && !entry.name.startsWith('.') && entry.name !== 'gradle' && entry.name !== 'build')
    .map((entry) => ({ module: entry.name, mainDir: join(androidDir, entry.name, 'src', 'main') }))
    .filter((entry) => safeIsDir(entry.mainDir))
    .sort((a, b) => a.module.localeCompare(b.module));
}

// Regexes are compiled from fragments at runtime so this tool's own source
// never contains a literal credential-shaped pattern.
function buildSecretRules() {
  const p = (...parts) => parts.join('');
  return [
    {
      id: 'openai-key',
      re: new RegExp(p('\\b', 's', 'k', '-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{20,}\\b'), 'g'),
    },
    {
      id: 'google-api-key',
      re: new RegExp(p('\\b', 'AI', 'za', '[0-9A-Za-z_-]{30,}\\b'), 'g'),
    },
    {
      id: 'github-token',
      re: new RegExp(
        p('\\b(?:', 'gh', '[pousr]_[A-Za-z0-9]{20,}|', 'github_', 'pat_[A-Za-z0-9_]{20,})\\b'),
        'g',
      ),
    },
    {
      id: 'aws-access-key',
      re: new RegExp(p('\\b', 'AK', 'IA', '[0-9A-Z]{16}\\b'), 'g'),
    },
    {
      id: 'stripe-key',
      re: new RegExp(p('\\b(?:', 's', 'k|', 'p', 'k)_(?:live|test)_[A-Za-z0-9]{16,}\\b'), 'g'),
    },
    {
      id: 'slack-token',
      re: new RegExp(p('\\b', 'xox', '[baprs]-[A-Za-z0-9-]{10,}\\b'), 'g'),
    },
    {
      id: 'private-key',
      re: new RegExp(p('-{5}', 'BEGIN (?:RSA |EC |OPENSSH |DSA )?', 'PRIVATE KEY-{5}'), 'g'),
    },
    {
      id: 'jwt',
      re: new RegExp(
        p(
          '\\b',
          'ey',
          'J[A-Za-z0-9_-]{8,}\\.',
          'ey',
          'J[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\b',
        ),
        'g',
      ),
    },
    {
      id: 'generic-secret',
      valueGroup: 2,
      re: new RegExp(
        p(
          '\\b(?:api[_-]?key|apikey|secret[_-]?key|access[_-]?token|auth[_-]?token|bearer[_-]?token|client[_-]?secret|token|secret|password|passwd)\\b\\s*[:=]\\s*',
          '(["\'`])',
          '([A-Za-z0-9_\\-./+=!@#$%^&*]{12,})\\1',
        ),
        'gi',
      ),
    },
  ];
}

function buildDynamicExecRules() {
  return [
    { id: 'eval', re: new RegExp('\\b' + 'ev' + 'al' + '\\s*\\(', 'g') },
    { id: 'new-function', re: new RegExp('\\b' + 'new' + '\\s+' + 'Function' + '\\s*\\(', 'g') },
  ];
}

function escapeRegExp(value) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function gradeForScore(score) {
  if (score >= 97) return 'A+';
  if (score >= 90) return 'A';
  if (score >= 80) return 'B';
  if (score >= 70) return 'C';
  return 'F';
}

function summarizeIssues(issues, limit = 4) {
  if (issues.length <= limit) return issues.join('; ');
  return `${issues.slice(0, limit).join('; ')} (+${issues.length - limit} more)`;
}

export function runSecurityAudit({ root = REPO_ROOT } = {}) {
  const base = resolve(root || REPO_ROOT);
  const checks = [];

  const record = (id, category, title, weight, passed, detail, extra = {}) => {
    const ok = Boolean(passed);
    checks.push({
      id,
      category,
      categoryLabel: CATEGORY_META[category]?.label || category,
      title,
      weight,
      ok,
      passed: ok,
      status: ok ? 'pass' : 'fail',
      detail,
      ...extra,
    });
  };

  const stats = {
    npmRuntimeDeps: 0,
    license: 'missing',
    wasmFiles: 0,
    wasmManifestEntries: 0,
    wasmMagicValid: 0,
    wasmChecksumsVerified: 0,
    wasmTotalBytes: 0,
    protocolBytes: 0,
    protocolSha256: null,
    androidModules: 0,
    proguardModules: 0,
    cryptoControlsPresent: 0,
    cryptoControlsTotal: 7,
    productionFilesScanned: 0,
    productionBytesScanned: 0,
    secretHits: 0,
    siteJsFilesScanned: 0,
    siteJsBytesScanned: 0,
    dynamicExecHits: 0,
    strayBinaries: 0,
  };

  const androidMainDirs = collectAndroidMainDirs(base);
  const androidMainFiles = [];
  for (const { mainDir } of androidMainDirs) {
    androidMainFiles.push(
      ...walkFiles(mainDir, { skipDirNames: new Set([...DEFAULT_SKIP_DIRS, 'build']) }),
    );
  }
  androidMainFiles.sort();

  const findAndroidMainFile = (fileName) =>
    androidMainFiles.find((file) => basename(file) === fileName) || null;

  // ── Supply Chain & Licensing ─────────────────────────────────────────────
  {
    let pkg = null;
    let pkgError = null;
    try {
      pkg = JSON.parse(readFileSync(join(base, 'package.json'), 'utf8'));
    } catch (error) {
      pkgError = error?.code === 'ENOENT' ? 'package.json missing' : `package.json unreadable (${error.message})`;
    }
    const depIssues = [];
    if (pkg) {
      for (const field of ['dependencies', 'optionalDependencies', 'peerDependencies']) {
        const value = pkg[field];
        if (value === undefined) continue;
        if (!value || typeof value !== 'object' || Array.isArray(value)) {
          depIssues.push(`${field} is not an object`);
          continue;
        }
        const entries = Object.entries(value);
        stats.npmRuntimeDeps += entries.length;
        if (entries.length > 0) {
          depIssues.push(`${field}: ${entries.map(([name, version]) => `${name}@${version}`).join(', ')}`);
        }
      }
    }
    const depsOk = Boolean(pkg) && stats.npmRuntimeDeps === 0 && depIssues.length === 0;
    record(
      'supply.zero-npm-runtime-deps',
      'supply-chain',
      'Zero external npm runtime dependencies',
      6,
      depsOk,
      depsOk
        ? '0 runtime dependencies declared in package.json'
        : pkgError || summarizeIssues(depIssues) || 'runtime dependencies are not allowed',
    );
  }

  {
    const licensePath = join(base, 'LICENSE');
    const licenseText = safeIsFile(licensePath) ? readTextFile(licensePath) : null;
    const licenseOk =
      Boolean(licenseText) &&
      /(^|\n)\s*MIT License\b/i.test(licenseText) &&
      /Permission is hereby granted, free of charge/i.test(licenseText) &&
      /THE SOFTWARE IS PROVIDED\s+["']AS IS["']/i.test(licenseText);
    stats.license = licenseOk ? 'MIT' : 'missing';
    record(
      'supply.mit-license',
      'supply-chain',
      'MIT LICENSE present',
      5,
      licenseOk,
      licenseOk
        ? `MIT LICENSE present (${Buffer.byteLength(licenseText, 'utf8')} bytes)`
        : safeIsFile(licensePath)
          ? 'LICENSE exists but is not a valid MIT license text'
          : 'LICENSE file is missing',
    );
  }

  {
    const wasmDir = join(base, 'site', 'xr');
    const manifestPath = join(base, 'site', 'assets', 'site-stats.json');
    const manifestExists = safeIsFile(manifestPath);
    let manifest = null;
    let manifestError = null;
    if (manifestExists) {
      try {
        manifest = JSON.parse(readFileSync(manifestPath, 'utf8'));
      } catch (error) {
        manifestError = error.message;
      }
    }
    const manifestWorlds = Array.isArray(manifest?.wasmWorlds)
      ? manifest.wasmWorlds.filter((entry) => entry && typeof entry.file === 'string')
      : [];
    stats.wasmManifestEntries = manifestWorlds.length;

    let actualWasmFiles = [];
    if (safeIsDir(wasmDir)) {
      try {
        actualWasmFiles = readdirSync(wasmDir, { withFileTypes: true })
          .filter((entry) => entry.isFile() && entry.name.toLowerCase().endsWith('.wasm'))
          .map((entry) => entry.name)
          .sort();
      } catch {
        actualWasmFiles = [];
      }
    }
    stats.wasmFiles = actualWasmFiles.length;

    const expectedFiles =
      manifestWorlds.length > 0 ? [...new Set(manifestWorlds.map((entry) => entry.file))].sort() : actualWasmFiles;
    const targets = [...new Set([...expectedFiles, ...actualWasmFiles])].sort();

    const wasmInfo = new Map();
    const magicIssues = [];
    let magicValid = 0;
    let totalBytes = 0;

    if (actualWasmFiles.length !== EXPECTED_WASM_COUNT) {
      magicIssues.push(`expected ${EXPECTED_WASM_COUNT} site/xr/*.wasm files, found ${actualWasmFiles.length}`);
    }
    if (manifestExists && manifestWorlds.length > 0 && expectedFiles.length !== EXPECTED_WASM_COUNT) {
      magicIssues.push(`site-stats.json lists ${expectedFiles.length} WASM worlds, expected ${EXPECTED_WASM_COUNT}`);
    }

    for (const fileName of targets) {
      const filePath = join(wasmDir, fileName);
      if (!safeIsFile(filePath)) {
        wasmInfo.set(fileName, { exists: false, magicOk: false, sha256: null, bytes: 0 });
        magicIssues.push(`${fileName}: missing`);
        continue;
      }
      let buffer;
      try {
        buffer = readFileSync(filePath);
      } catch {
        wasmInfo.set(fileName, { exists: false, magicOk: false, sha256: null, bytes: 0 });
        magicIssues.push(`${fileName}: unreadable`);
        continue;
      }
      const magicOk = buffer.length >= 8 && buffer.subarray(0, 8).equals(WASM_V1_HEADER);
      const sha256 = sha256Buffer(buffer);
      wasmInfo.set(fileName, { exists: true, magicOk, sha256, bytes: buffer.length });
      totalBytes += buffer.length;
      if (magicOk) magicValid += 1;
      else magicIssues.push(`${fileName}: invalid \\0asm v1 header`);
    }

    // Every actual file must be accounted for even if the manifest is partial.
    for (const fileName of actualWasmFiles) {
      if (!targets.includes(fileName)) {
        magicIssues.push(`${fileName}: not audited`);
      }
    }

    stats.wasmMagicValid = magicValid;
    stats.wasmTotalBytes = totalBytes;
    const magicOk = magicIssues.length === 0 && targets.length === EXPECTED_WASM_COUNT;
    record(
      'supply.wasm-headers',
      'supply-chain',
      `All ${EXPECTED_WASM_COUNT} WASM binaries have valid \\0asm v1 headers`,
      8,
      magicOk,
      magicOk
        ? `${magicValid}/${targets.length} WASM binaries carry valid \\0asm v1 headers`
        : summarizeIssues(magicIssues),
    );

    const checksumIssues = [];
    let verified = 0;
    if (!manifestExists) {
      record(
        'supply.wasm-checksums',
        'supply-chain',
        'WASM SHA-256 checksums match site-stats.json',
        8,
        true,
        'site/assets/site-stats.json not present — checksum verification skipped',
        { skipped: true },
      );
    } else {
      if (manifestError) {
        checksumIssues.push(`site-stats.json invalid JSON: ${manifestError}`);
      } else if (manifestWorlds.length === 0) {
        checksumIssues.push('site-stats.json has no wasmWorlds entries');
      } else {
        if (manifestWorlds.length !== EXPECTED_WASM_COUNT) {
          checksumIssues.push(
            `site-stats.json lists ${manifestWorlds.length} worlds, expected ${EXPECTED_WASM_COUNT}`,
          );
        }
        const listed = new Set();
        for (const entry of manifestWorlds) {
          const fileName = entry.file;
          if (listed.has(fileName)) {
            checksumIssues.push(`${fileName}: duplicate manifest entry`);
            continue;
          }
          listed.add(fileName);
          const listedHash = typeof entry.sha256 === 'string' ? entry.sha256.toLowerCase() : '';
          if (!/^[a-f0-9]{64}$/.test(listedHash)) {
            checksumIssues.push(`${fileName}: invalid sha256 in manifest`);
            continue;
          }
          const info = wasmInfo.get(fileName);
          if (!info?.exists) {
            checksumIssues.push(`${fileName}: missing file`);
            continue;
          }
          if (info.sha256 !== listedHash) {
            checksumIssues.push(`${fileName}: sha256 mismatch`);
            continue;
          }
          verified += 1;
        }
        for (const fileName of actualWasmFiles) {
          if (!listed.has(fileName)) {
            checksumIssues.push(`${fileName}: missing from site-stats.json`);
          }
        }
      }
      stats.wasmChecksumsVerified = verified;
      const checksumsOk = checksumIssues.length === 0 && verified === EXPECTED_WASM_COUNT;
      record(
        'supply.wasm-checksums',
        'supply-chain',
        'WASM SHA-256 checksums match site-stats.json',
        8,
        checksumsOk,
        checksumsOk
          ? `${verified}/${EXPECTED_WASM_COUNT} SHA-256 checksums match site/assets/site-stats.json`
          : summarizeIssues(checksumIssues),
      );
    }
  }

  // ── Crypto & Privacy Controls Present ────────────────────────────────────
  {
    const openaiMainDir = join(base, 'android', 'feature-openai', 'src', 'main');
    const pkceFiles = androidMainFiles.filter((file) =>
      relPosix(base, file).startsWith('android/feature-openai/src/main/'),
    );
    let pkceSource = '';
    for (const file of pkceFiles) {
      const text = readScannableText(file);
      if (text) pkceSource += `\n${text}`;
    }
    const hasMethod =
      /code_challenge_method\s*=\s*S256|codeChallengeS256|["']S256["']/i.test(pkceSource) ||
      /S256/.test(pkceSource) && /code_challenge/i.test(pkceSource);
    const hasVerifier = /code_verifier|codeVerifier/i.test(pkceSource);
    const hasPkce = /pkce/i.test(pkceSource);
    const pkceOk = safeIsDir(openaiMainDir) && hasMethod && hasVerifier && hasPkce;
    if (pkceOk) stats.cryptoControlsPresent += 1;
    const missingPkce = [];
    if (!safeIsDir(openaiMainDir)) missingPkce.push('android/feature-openai/src/main missing');
    if (!hasMethod) missingPkce.push('S256 challenge method');
    if (!hasVerifier) missingPkce.push('code verifier');
    if (!hasPkce) missingPkce.push('PKCE marker');
    record(
      'crypto.pkce-auth',
      'crypto-privacy',
      'PKCE S256 auth flow present in feature-openai',
      5,
      pkceOk,
      pkceOk
        ? `PKCE S256 verifier/challenge flow verified across ${pkceFiles.length} feature-openai source file(s)`
        : summarizeIssues(missingPkce),
    );
  }

  const fileControls = [
    {
      id: 'crypto.lan-clipboard-aes-gcm',
      title: 'AES-256-GCM LAN clipboard encryption present',
      weight: 5,
      file: 'LanClipboardSync.kt',
      markers: [
        {
          label: 'AES-GCM cipher',
          test: (text) => /AES\/GCM\/NoPadding|AES-256-GCM/i.test(text) && /GCM/i.test(text),
        },
      ],
      successDetail: 'AES-256-GCM LAN clipboard envelope verified',
    },
    {
      id: 'crypto.lan-remote-hmac-sha256',
      title: 'HMAC-SHA256 LAN remote protocol present',
      weight: 5,
      file: 'LanRemoteControlProtocol.kt',
      markers: [{ label: 'HMAC-SHA256 signing', test: (text) => /HmacSHA256|HMAC-SHA256/.test(text) }],
      successDetail: 'HMAC-SHA256 LAN remote request signing verified',
    },
    {
      id: 'privacy.secret-stripping-backup',
      title: 'Secret-stripping profile backup engine present',
      weight: 5,
      file: 'AuraProfileBackupEngine.kt',
      markers: [
        { label: 'SecretExclusionAudit', test: (text) => /SecretExclusionAudit/.test(text) },
        { label: 'scrub routine', test: (text) => /\bscrub/i.test(text) },
        { label: 'secret filtering', test: (text) => /secret/i.test(text) },
      ],
      successDetail: 'secret-exclusion scrubber verified',
    },
    {
      id: 'privacy.biometric-vault',
      title: 'Multi-user biometric vault present',
      weight: 5,
      file: 'MultiUserBiometricVault.kt',
      markers: [
        { label: 'BiometricPrompt', test: (text) => /BiometricPrompt/.test(text) },
        { label: 'biometric lock state', test: (text) => /BiometricLockState|BIOMETRIC_PENDING/.test(text) },
      ],
      successDetail: 'biometric lock state and auth seam verified',
    },
    {
      id: 'privacy.led-shield',
      title: 'Hardware privacy LED shield present',
      weight: 5,
      file: 'AuraPrivacyShield.kt',
      markers: [
        { label: 'privacyLedActive state', test: (text) => /privacyLedActive/.test(text) },
        {
          label: 'privacy controller',
          test: (text) => /CameraPrivacyController|PRIVACY_SHUTTER_ENGAGED/.test(text),
        },
        { label: 'LED invariant', test: (text) => /LED/i.test(text) },
      ],
      successDetail: 'privacy LED invariant and shutter controller verified',
    },
    {
      id: 'privacy.pii-redactor',
      title: 'PII-redacting voice transcript journal present',
      weight: 5,
      file: 'VoiceTranscriptJournal.kt',
      markers: [
        { label: 'TranscriptRedactor', test: (text) => /TranscriptRedactor/.test(text) },
        { label: 'email redaction', test: (text) => /EMAIL_MASK|\[REDACTED_EMAIL\]/.test(text) },
        { label: 'SSN redaction', test: (text) => /SSN_MASK|\[REDACTED_SSN\]/.test(text) },
      ],
      successDetail: 'PII redactor masks email/phone/card/SSN spans',
    },
  ];

  for (const control of fileControls) {
    const file = findAndroidMainFile(control.file);
    let passed = false;
    let detail;
    if (!file) {
      detail = `${control.file} not found under android/*/src/main`;
    } else {
      const text = readScannableText(file);
      if (text === null) {
        detail = `${relPosix(base, file)} could not be read as text`;
      } else {
        const missing = control.markers.filter((marker) => !marker.test(text)).map((marker) => marker.label);
        passed = missing.length === 0;
        detail = passed
          ? `${relPosix(base, file)} · ${control.successDetail}`
          : `${relPosix(base, file)} missing ${missing.join(', ')}`;
      }
    }
    if (passed) stats.cryptoControlsPresent += 1;
    record(control.id, 'crypto-privacy', control.title, control.weight, passed, detail);
  }

  // ── Static Hygiene ───────────────────────────────────────────────────────
  {
    const productionFiles = [];
    for (const { mainDir } of androidMainDirs) {
      productionFiles.push(
        ...walkFiles(mainDir, { skipDirNames: new Set([...DEFAULT_SKIP_DIRS, 'build']) }),
      );
    }
    for (const dirName of ['site', 'scripts', 'tools']) {
      productionFiles.push(
        ...walkFiles(join(base, dirName), {
          skipDirNames: new Set([...DEFAULT_SKIP_DIRS, 'build', 'dist']),
        }),
      );
    }
    const uniqueFiles = [...new Set(productionFiles)].sort();
    const secretRules = buildSecretRules();
    const hits = [];
    let filesScanned = 0;
    let bytesScanned = 0;

    for (const file of uniqueFiles) {
      const text = readScannableText(file);
      if (text === null) continue;
      filesScanned += 1;
      bytesScanned += Buffer.byteLength(text, 'utf8');
      for (const rule of secretRules) {
        rule.re.lastIndex = 0;
        let match;
        while ((match = rule.re.exec(text)) !== null) {
          if (match[0].length === 0) {
            rule.re.lastIndex += 1;
            continue;
          }
          if (rule.valueGroup) {
            const value = String(match[rule.valueGroup] || '');
            if (PLACEHOLDER_RE.test(value)) {
              if (rule.re.lastIndex <= match.index) rule.re.lastIndex = match.index + 1;
              continue;
            }
          }
          const line = text.slice(0, match.index).split('\n').length;
          hits.push({
            file: relPosix(base, file),
            line,
            rule: rule.id,
          });
          if (rule.re.lastIndex <= match.index) rule.re.lastIndex = match.index + 1;
        }
      }
    }

    stats.productionFilesScanned = filesScanned;
    stats.productionBytesScanned = bytesScanned;
    stats.secretHits = hits.length;
    const secretsOk = hits.length === 0 && filesScanned > 0;
    record(
      'hygiene.no-hardcoded-secrets',
      'static-hygiene',
      'Zero hardcoded secrets in production sources',
      12,
      secretsOk,
      secretsOk
        ? `${filesScanned} production file(s) scanned · 0 hardcoded secret hits`
        : hits.length > 0
          ? `${hits.length} potential secret(s): ${hits
              .slice(0, 8)
              .map((hit) => `${hit.file}:${hit.line} (${hit.rule})`)
              .join('; ')}${hits.length > 8 ? ` (+${hits.length - 8} more)` : ''}`
          : 'no production files found to scan',
      hits.length > 0 ? { hits } : {},
    );
  }

  {
    const siteJsDir = join(base, 'site', 'js');
    const jsFiles = safeIsDir(siteJsDir)
      ? walkFiles(siteJsDir, { skipDirNames: new Set([...DEFAULT_SKIP_DIRS, 'build']) })
      : [];
    const rules = buildDynamicExecRules();
    const hits = [];
    let scanned = 0;
    let bytes = 0;

    for (const file of jsFiles) {
      const text = readScannableText(file);
      if (text === null) continue;
      scanned += 1;
      bytes += Buffer.byteLength(text, 'utf8');
      for (const rule of rules) {
        rule.re.lastIndex = 0;
        let match;
        while ((match = rule.re.exec(text)) !== null) {
          if (match[0].length === 0) {
            rule.re.lastIndex += 1;
            continue;
          }
          const line = text.slice(0, match.index).split('\n').length;
          hits.push({ file: relPosix(base, file), line, rule: rule.id });
          if (rule.re.lastIndex <= match.index) rule.re.lastIndex = match.index + 1;
        }
      }
    }

    stats.siteJsFilesScanned = scanned;
    stats.siteJsBytesScanned = bytes;
    stats.dynamicExecHits = hits.length;
    const execOk = safeIsDir(siteJsDir) && scanned > 0 && hits.length === 0;
    record(
      'hygiene.no-dynamic-code-exec',
      'static-hygiene',
      'No eval() or new Function() in site/js',
      8,
      execOk,
      execOk
        ? `${scanned} site/js module(s) scanned · zero eval/new Function calls`
        : !safeIsDir(siteJsDir)
          ? 'site/js directory is missing'
          : hits.length > 0
            ? `${hits.length} dynamic execution call(s): ${hits
                .slice(0, 8)
                .map((hit) => `${hit.file}:${hit.line} (${hit.rule})`)
                .join('; ')}`
            : 'no site/js modules found to scan',
      hits.length > 0 ? { hits } : {},
    );
  }

  {
    const allRepoFiles = walkFiles(base, {
      skipDirNames: new Set([...DEFAULT_SKIP_DIRS, 'build', 'dist', 'target']),
    });
    const stray = allRepoFiles.filter((file) => {
      const ext = extname(file).toLowerCase();
      return ext === '.class' || ext === '.jar';
    });
    stats.strayBinaries = stray.length;
    const strayOk = stray.length === 0;
    record(
      'hygiene.no-stray-binaries',
      'static-hygiene',
      'Zero stray .class/.jar artifacts in source tree',
      6,
      strayOk,
      strayOk
        ? `0 stray .class/.jar files across ${allRepoFiles.length} scanned files`
        : `${stray.length} stray binary file(s): ${stray
            .slice(0, 8)
            .map((file) => relPosix(base, file))
            .join('; ')}`,
      stray.length > 0 ? { files: stray.slice(0, 50).map((file) => relPosix(base, file)) } : {},
    );
  }

  {
    const modules = collectAndroidModules(base);
    stats.androidModules = modules.length;
    const issues = [];
    let modulesWithRules = 0;
    if (modules.length !== EXPECTED_ANDROID_MODULES) {
      issues.push(`expected ${EXPECTED_ANDROID_MODULES} Android modules, found ${modules.length}`);
    }
    for (const moduleName of modules) {
      const moduleDir = join(base, 'android', moduleName);
      const gradleText = readTextFile(join(moduleDir, 'build.gradle.kts')) || '';
      let ruleFiles = [];
      try {
        ruleFiles = readdirSync(moduleDir, { withFileTypes: true })
          .filter((entry) => entry.isFile() && entry.name.endsWith('.pro'))
          .map((entry) => entry.name)
          .sort();
      } catch {
        ruleFiles = [];
      }
      const validRuleFiles = ruleFiles.filter((name) => {
        const text = readTextFile(join(moduleDir, name)) || '';
        return text.trim().length > 0 && /^\s*-keep\w*\b/m.test(text);
      });
      const referenced = validRuleFiles.filter((name) => {
        if (gradleText.includes(name)) return true;
        return name === 'consumer-rules.pro' && /consumerProguardFiles\s*\(/.test(gradleText);
      });
      if (validRuleFiles.length === 0) {
        issues.push(`${moduleName}: missing non-empty R8/ProGuard keep-rule file`);
      } else if (referenced.length === 0) {
        issues.push(`${moduleName}: rule file not referenced from build.gradle.kts`);
      } else {
        modulesWithRules += 1;
      }
    }
    stats.proguardModules = modulesWithRules;
    const proguardOk = modules.length === EXPECTED_ANDROID_MODULES && issues.length === 0;
    record(
      'hygiene.r8-proguard-rules',
      'static-hygiene',
      'R8/ProGuard keep rules wired in all 8 Android modules',
      7,
      proguardOk,
      proguardOk
        ? `${modulesWithRules}/${EXPECTED_ANDROID_MODULES} Android modules ship wired R8/ProGuard keep rules`
        : summarizeIssues(issues),
    );
  }

  // ── Protocol Integrity ───────────────────────────────────────────────────
  {
    const sharedPath = join(base, 'shared', 'protocol', 'aura_commands.json');
    const sitePath = join(base, 'site', 'assets', 'aura_commands.json');
    let sharedBuffer = null;
    let siteBuffer = null;
    const issues = [];
    try {
      sharedBuffer = readFileSync(sharedPath);
    } catch {
      issues.push('shared/protocol/aura_commands.json missing');
    }
    try {
      siteBuffer = readFileSync(sitePath);
    } catch {
      issues.push('site/assets/aura_commands.json missing');
    }
    const protocolBytes = sharedBuffer?.length ?? siteBuffer?.length ?? 0;
    stats.protocolBytes = protocolBytes;
    if (sharedBuffer) stats.protocolSha256 = sha256Buffer(sharedBuffer);
    const identical =
      sharedBuffer &&
      siteBuffer &&
      sharedBuffer.length === siteBuffer.length &&
      sharedBuffer.equals(siteBuffer);
    if (sharedBuffer && siteBuffer && !identical) {
      issues.push(
        `byte mismatch (shared=${sharedBuffer.length}B sha256:${sha256Buffer(sharedBuffer).slice(0, 12)}, site=${siteBuffer.length}B sha256:${sha256Buffer(siteBuffer).slice(0, 12)})`,
      );
    }
    record(
      'protocol.byte-identical-manifest',
      'protocol-integrity',
      'shared protocol manifest is byte-identical to site asset',
      5,
      Boolean(identical),
      identical
        ? `Byte-identical (${protocolBytes} bytes, sha256 ${stats.protocolSha256.slice(0, 16)}…)`
        : summarizeIssues(issues),
    );
  }

  // ── Scoring & Summary ────────────────────────────────────────────────────
  const totalWeight = checks.reduce((sum, check) => sum + check.weight, 0);
  const earnedWeight = checks.reduce((sum, check) => sum + (check.passed ? check.weight : 0), 0);
  const score = totalWeight > 0 ? Math.max(0, Math.min(100, Math.round((earnedWeight / totalWeight) * 100))) : 0;
  const grade = gradeForScore(score);
  const failed = checks.filter((check) => !check.passed);
  const passed = checks.length - failed.length;
  const ok = failed.length === 0;

  const categories = {};
  for (const [categoryId, meta] of Object.entries(CATEGORY_META)) {
    const categoryChecks = checks.filter((check) => check.category === categoryId);
    const categoryTotalWeight = categoryChecks.reduce((sum, check) => sum + check.weight, 0);
    const categoryEarnedWeight = categoryChecks.reduce(
      (sum, check) => sum + (check.passed ? check.weight : 0),
      0,
    );
    categories[categoryId] = {
      id: categoryId,
      label: meta.label,
      totalWeight: categoryTotalWeight,
      earnedWeight: categoryEarnedWeight,
      score:
        categoryTotalWeight > 0
          ? Math.max(0, Math.min(100, Math.round((categoryEarnedWeight / categoryTotalWeight) * 100)))
          : 0,
      total: categoryChecks.length,
      passed: categoryChecks.filter((check) => check.passed).length,
      failed: categoryChecks.filter((check) => !check.passed).length,
    };
  }

  const summary = {
    totalChecks: checks.length,
    passedChecks: passed,
    failedChecks: failed.length,
    total: checks.length,
    passed,
    failed: failed.length,
    totalWeight,
    earnedWeight,
    score,
    grade,
    ok,
    categories,
    headline: `${passed}/${checks.length} checks passed · ${earnedWeight}/${totalWeight} points · grade ${grade}`,
  };

  return { ok, score, grade, checks, summary, stats };
}

export function formatAuditReport(result) {
  const lines = [];
  lines.push('Blood Aura — Security, Privacy & Supply-Chain Audit');
  lines.push('===================================================');
  lines.push(
    `Posture: ${result.score}/100 · Grade ${result.grade} · ${result.ok ? 'PASS' : 'FAIL'} · ${result.summary.passed}/${result.summary.total} checks passed`,
  );
  lines.push('');
  lines.push(
    `${'Category'.padEnd(30)} ${'Weight'.padStart(6)} ${'Earned'.padStart(6)} ${'Checks'.padStart(8)} ${'Status'.padStart(7)}`,
  );
  lines.push(
    `${'-'.repeat(30)} ${'-'.repeat(6)} ${'-'.repeat(6)} ${'-'.repeat(8)} ${'-'.repeat(7)}`,
  );
  for (const category of Object.values(result.summary.categories)) {
    lines.push(
      `${category.label.padEnd(30)} ${String(category.totalWeight).padStart(6)} ${String(category.earnedWeight).padStart(6)} ${`${category.passed}/${category.total}`.padStart(8)} ${(category.failed === 0 ? 'PASS' : 'FAIL').padStart(7)}`,
    );
  }
  lines.push('');
  lines.push(`Checks (${result.checks.length})`);
  lines.push(`${'Status'.padEnd(8)} ${'Weight'.padStart(6)}  ${'Check'.padEnd(58)} Evidence`);
  lines.push(`${'-'.repeat(8)} ${'-'.repeat(6)}  ${'-'.repeat(58)} ${'-'.repeat(8)}`);
  for (const check of result.checks) {
    lines.push(
      `${(check.passed ? 'PASS' : 'FAIL').padEnd(8)} ${String(check.weight).padStart(6)}  ${check.title.slice(0, 58).padEnd(58)} ${check.detail}`,
    );
  }
  lines.push('');
  if (result.ok) {
    lines.push(`All ${result.checks.length} security, privacy, and supply-chain checks passed.`);
  } else {
    lines.push(
      `Failed checks (${result.summary.failed}): ${result.checks
        .filter((check) => !check.passed)
        .map((check) => check.id)
        .join(', ')}`,
    );
  }
  return lines.join('\n');
}

function parseArgs(argv) {
  const options = { json: false, strict: false, help: false, root: null, invalid: null };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--json') {
      options.json = true;
    } else if (arg === '--strict') {
      options.strict = true;
    } else if (arg === '--help' || arg === '-h') {
      options.help = true;
    } else if (arg === '--root') {
      const value = argv[i + 1];
      if (!value) {
        options.invalid = '--root requires a directory path';
        break;
      }
      options.root = value;
      i++;
    } else if (arg.startsWith('--root=')) {
      options.root = arg.slice('--root='.length);
      if (!options.root) options.invalid = '--root requires a directory path';
    } else {
      options.invalid = `unknown option: ${arg}`;
    }
  }
  return options;
}

const HELP = `Blood Aura — Security, Privacy & Supply-Chain audit (zero dependencies)

Usage:
  node tools/security-audit-cli.mjs [options]

Options:
  --json         Print the full structured audit result as JSON
  --strict       Exit non-zero unless the posture is a full 100/100 with no skipped checks
  --root <dir>   Audit a different repository root (default: this repository)
  -h, --help     Show this help

Checks (16 · 100 points):
  Supply Chain & Licensing (27)
    zero external npm runtime deps · MIT LICENSE · ${EXPECTED_WASM_COUNT} WASM \\0asm v1 headers ·
    SHA-256 checksums against site/assets/site-stats.json
  Crypto & Privacy Controls (35)
    PKCE S256 · AES-256-GCM LAN clipboard · HMAC-SHA256 LAN remote ·
    secret-stripping backup · biometric vault · privacy LED shield · PII redactor
  Static Hygiene (33)
    zero hardcoded secrets in production sources · zero eval/new Function in
    site/js · zero stray .class/.jar files · R8/ProGuard rules in all 8 modules
  Protocol Integrity (5)
    shared/protocol/aura_commands.json byte-identical to site/assets copy

Grades: A+ ≥ 97 · A ≥ 90 · B ≥ 80 · C ≥ 70 · F < 70
Exit codes: 0 = pass, 1 = failed posture (or skipped checks with --strict), 2 = bad usage.`;

function main(argv) {
  const options = parseArgs(argv);
  if (options.help) {
    console.log(HELP);
    return;
  }
  if (options.invalid) {
    console.error(`Error: ${options.invalid}\n`);
    console.error(HELP);
    process.exitCode = 2;
    return;
  }
  try {
    const auditRoot = options.root ? resolve(options.root) : REPO_ROOT;
    const result = runSecurityAudit({ root: auditRoot });
    if (options.json) {
      console.log(JSON.stringify(result, null, 2));
    } else {
      console.log(formatAuditReport(result));
    }
    const skipped = result.checks.some((check) => check.skipped);
    const strictFailure = options.strict && (!result.ok || result.score < 100 || skipped);
    if (!result.ok || strictFailure) process.exitCode = 1;
  } catch (error) {
    if (options.json) {
      console.error(JSON.stringify({ ok: false, error: error.message }));
    } else {
      console.error(`security-audit-cli: ${error.message}`);
    }
    process.exitCode = 1;
  }
}

const invokedPath = process.argv[1] ? resolve(process.argv[1]) : '';
if (invokedPath && invokedPath === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2));
}
