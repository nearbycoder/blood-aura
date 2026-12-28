#!/usr/bin/env node
// Blood Aura environment health checker.
// Zero external dependencies — pure Node 20+ ESM.
//
// Usage:
//   node scripts/doctor.mjs [--json] [--strict] [--no-color]
//
// Default exit code is 0 even when checks fail so the report can be consumed
// interactively; pass --strict to exit 1 when any required check fails.

import { spawnSync } from 'node:child_process';
import { accessSync, constants, existsSync, openSync, readFileSync, readSync, closeSync, readdirSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const root = resolve(fileURLToPath(new URL('..', import.meta.url)));

const ANSI = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  dim: '\x1b[2m',
  red: '\x1b[31m',
  green: '\x1b[32m',
  yellow: '\x1b[33m',
};

const STATUS_LABEL = {
  pass: '✓ PASS',
  warn: '! WARN',
  fail: '✗ FAIL',
};

const STATUS_COLOR = {
  pass: ANSI.green,
  warn: ANSI.yellow,
  fail: ANSI.red,
};

export function parseArgs(argv) {
  const opts = {
    help: false,
    json: false,
    strict: false,
    color: undefined,
  };

  for (const arg of argv) {
    if (arg === '--help' || arg === '-h') opts.help = true;
    else if (arg === '--json') opts.json = true;
    else if (arg === '--strict') opts.strict = true;
    else if (arg === '--no-color') opts.color = false;
    else if (arg === '--color') opts.color = true;
    else throw new CliError(`Unknown option: ${arg}`);
  }
  return opts;
}

export class CliError extends Error {
  constructor(message, exitCode = 2) {
    super(message);
    this.name = 'CliError';
    this.exitCode = exitCode;
  }
}

function envHomedir(env) {
  return env.HOME || env.USERPROFILE || homedir();
}

function isExecutable(file) {
  try {
    if (!statSync(file).isFile()) return false;
    accessSync(file, constants.X_OK);
    return true;
  } catch {
    return false;
  }
}

function findOnPath(name, env = process.env) {
  const pathValue = env.PATH || env.Path || '';
  for (const dir of pathValue.split(delimiter)) {
    if (!dir) continue;
    const candidate = join(dir, name);
    if (isExecutable(candidate)) return candidate;
  }
  return null;
}

function run(command, args, env = process.env, timeout = 15000) {
  const result = spawnSync(command, args, {
    encoding: 'utf8',
    env: { ...env, NO_COLOR: '1' },
    timeout,
  });
  const stdout = result.stdout ?? '';
  const stderr = result.stderr ?? '';
  return {
    ok: !result.error && result.status === 0,
    status: result.status,
    stdout,
    stderr,
    output: `${stdout}${stderr}`.trim(),
    error: result.error,
  };
}

function parseVersion(text) {
  const match = String(text).match(/(\d+)(?:\.(\d+))?(?:\.(\d+))?/);
  if (!match) return null;
  return [Number(match[1]), Number(match[2] ?? 0), Number(match[3] ?? 0)];
}

function compareVersions(a, b) {
  for (let i = 0; i < 3; i += 1) {
    if ((a[i] ?? 0) !== (b[i] ?? 0)) return (a[i] ?? 0) - (b[i] ?? 0);
  }
  return 0;
}

function readMagic(file, bytes = 8) {
  const fd = openSync(file, 'r');
  try {
    const buffer = Buffer.alloc(bytes);
    const read = readSync(fd, buffer, 0, bytes, 0);
    return buffer.subarray(0, read);
  } finally {
    closeSync(fd);
  }
}

function sdkRootCandidates(env) {
  const home = envHomedir(env);
  const defaults =
    process.platform === 'darwin'
      ? [join(home, 'Library/Android/sdk')]
      : [join(home, 'Android/Sdk')];
  const raw = [env.ANDROID_HOME, env.ANDROID_SDK_ROOT, ...defaults].filter(Boolean);
  const seen = new Set();
  const out = [];
  for (const value of raw) {
    const abs = resolve(value);
    if (seen.has(abs)) continue;
    seen.add(abs);
    out.push(abs);
  }
  return out;
}

function findExistingSdkRoot(env) {
  for (const candidate of sdkRootCandidates(env)) {
    try {
      if (statSync(candidate).isDirectory()) return candidate;
    } catch {
      // keep looking
    }
  }
  return null;
}

function checkNode(env) {
  const versionText = process.versions.node;
  const version = parseVersion(versionText) ?? [0, 0, 0];
  const ok = version[0] >= 20;
  return {
    id: 'node',
    name: 'Node.js',
    required: true,
    status: ok ? 'pass' : 'fail',
    version: versionText,
    detail: ok ? `v${versionText} (>= 20 required)` : `v${versionText} found — Node.js 20+ required`,
    fix: ok
      ? undefined
      : 'curl -o- https://raw.githubusercontent.com/nvm-sh/nvm/v0.40.1/install.sh | bash && . "$HOME/.nvm/nvm.sh" && nvm install 20 && nvm use 20',
  };
}

export function checkBlood(env) {
  const home = envHomedir(env);
  const expected = join(home, '.blood/bin/blood');
  const candidates = [];
  if (env.BLOOD_BIN) candidates.push(resolve(env.BLOOD_BIN));
  candidates.push(expected);
  const fromPath = findOnPath('blood', env);
  if (fromPath) candidates.push(fromPath);

  const executable = candidates.find((candidate) => isExecutable(candidate));
  if (!executable) {
    return {
      id: 'blood',
      name: 'Blood compiler',
      required: true,
      status: 'fail',
      path: expected,
      detail: `not found (expected ${expected} or \`blood\` on PATH)`,
      fix: 'curl -fsSLO https://github.com/anomalyco/blood/raw/HEAD/tools/install/install.sh && sh install.sh && export PATH="$HOME/.blood/bin:$PATH"',
    };
  }

  const result = run(executable, ['--version'], env);
  if (!result.ok) {
    return {
      id: 'blood',
      name: 'Blood compiler',
      required: true,
      status: 'fail',
      path: executable,
      detail: `failed to run \`${executable} --version\`: ${result.output || result.error?.message || 'unknown error'}`,
      fix: 'curl -fsSLO https://github.com/anomalyco/blood/raw/HEAD/tools/install/install.sh && sh install.sh && export PATH="$HOME/.blood/bin:$PATH"',
    };
  }
  const firstLine = result.output.split(/\r?\n/)[0]?.trim() ?? 'blood';
  const versionMatch = firstLine.match(/blood\s+(\S+)/i);
  return {
    id: 'blood',
    name: 'Blood compiler',
    required: true,
    status: 'pass',
    version: versionMatch?.[1] ?? undefined,
    path: executable,
    detail: firstLine,
  };
}

function jdkFix() {
  if (process.platform === 'darwin') {
    return 'brew install --cask temurin@21 && export JAVA_HOME="$(/usr/libexec/java_home -v 21)" && export PATH="$JAVA_HOME/bin:$PATH"';
  }
  return 'sudo apt-get update && sudo apt-get install -y openjdk-21-jdk && export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")" && export PATH="$JAVA_HOME/bin:$PATH"';
}

export function checkJdk(env) {
  const javacCandidates = [];
  const javaCandidates = [];
  if (env.JAVA_HOME) {
    javacCandidates.push(join(env.JAVA_HOME, 'bin', 'javac'));
    javaCandidates.push(join(env.JAVA_HOME, 'bin', 'java'));
  }
  const pathJavac = findOnPath('javac', env);
  if (pathJavac) javacCandidates.push(pathJavac);
  const pathJava = findOnPath('java', env);
  if (pathJava) javaCandidates.push(pathJava);

  const javac = javacCandidates.find(isExecutable);
  const java = javaCandidates.find(isExecutable);

  if (!javac) {
    if (java) {
      const javaResult = run(java, ['-version'], env);
      const javaVersion = parseVersion(javaResult.output);
      return {
        id: 'jdk',
        name: 'JDK 21',
        required: true,
        status: 'fail',
        path: java,
        detail: `JRE found (${javaResult.output.split(/\r?\n/)[0] || 'java'}) but \`javac\` is missing — a full JDK 21 is required`,
        fix: jdkFix(),
      };
    }
    return {
      id: 'jdk',
      name: 'JDK 21',
      required: true,
      status: 'fail',
      detail: 'javac not found (set JAVA_HOME to a JDK 21 install or add it to PATH)',
      fix: jdkFix(),
    };
  }

  const result = run(javac, ['-version'], env);
  if (!result.ok) {
    return {
      id: 'jdk',
      name: 'JDK 21',
      required: true,
      status: 'fail',
      path: javac,
      detail: `failed to run \`${javac} -version\`: ${result.output || result.error?.message || 'unknown error'}`,
      fix: jdkFix(),
    };
  }

  const versionText = result.output.split(/\r?\n/)[0]?.trim() ?? '';
  const parsed = parseVersion(versionText.replace(/^javac\s+/i, ''));
  const major = parsed?.[0] ?? 0;
  const ok = major >= 21;
  return {
    id: 'jdk',
    name: 'JDK 21',
    required: true,
    status: ok ? 'pass' : 'fail',
    version: parsed ? parsed.join('.') : undefined,
    path: javac,
    detail: ok
      ? `${versionText} (JDK 21+ required)`
      : `${versionText || 'unknown version'} found — JDK 21+ is required`,
    fix: ok ? undefined : jdkFix(),
  };
}

function sdkInstallFix(sdkRoot, packages = ['platforms;android-36', 'build-tools;36.0.0', 'platform-tools']) {
  const prefix = sdkRoot ? `export ANDROID_HOME="${sdkRoot}"` : 'export ANDROID_HOME="$HOME/Android/Sdk"';
  const pkgArgs = packages.map((pkg) => `"${pkg}"`).join(' ');
  return [
    prefix,
    '# Install Android command-line tools if missing: https://developer.android.com/studio#command-tools',
    '"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ' + pkgArgs,
    'echo "sdk.dir=$ANDROID_HOME" > android/local.properties',
  ].join('\n');
}

export function checkAndroidSdk(env) {
  const sdkRoot = findExistingSdkRoot(env);
  if (!sdkRoot) {
    return {
      id: 'android-sdk',
      name: 'Android SDK 36',
      required: true,
      status: 'fail',
      path: sdkRootCandidates(env)[0],
      detail: 'Android SDK not found (set ANDROID_HOME or ANDROID_SDK_ROOT)',
      fix: sdkInstallFix(null),
    };
  }

  const platformDir = join(sdkRoot, 'platforms', 'android-36');
  const androidJar = join(platformDir, 'android.jar');
  if (!existsSync(platformDir) || !existsSync(androidJar)) {
    return {
      id: 'android-sdk',
      name: 'Android SDK 36',
      required: true,
      status: 'fail',
      path: sdkRoot,
      detail: existsSync(platformDir)
        ? `platforms/android-36 is incomplete (android.jar missing under ${sdkRoot})`
        : `platforms/android-36 not installed under ${sdkRoot}`,
      fix: sdkInstallFix(sdkRoot, ['platforms;android-36', 'build-tools;36.0.0']),
    };
  }

  let jarSize = 0;
  try {
    jarSize = statSync(androidJar).size;
  } catch {
    jarSize = 0;
  }
  return {
    id: 'android-sdk',
    name: 'Android SDK 36',
    required: true,
    status: 'pass',
    version: '36',
    path: sdkRoot,
    detail: `platforms/android-36 found at ${sdkRoot} (android.jar ${Math.round(jarSize / 1024)} KB)`,
  };
}

function ndkVersionFromDir(dir) {
  const propsPath = join(dir, 'source.properties');
  if (existsSync(propsPath)) {
    try {
      const props = readFileSync(propsPath, 'utf8');
      const match = props.match(/^\s*Pkg\.Revision\s*=\s*(.+?)\s*$/m);
      if (match) return match[1].trim();
    } catch {
      // fall through to folder-name parsing
    }
  }
  const base = dir.split(/[\\/]/).pop() ?? '';
  const dotted = base.match(/^(\d+(?:\.\d+)+)/);
  if (dotted) return dotted[1];
  const rMatch = base.match(/ndk-r(\d+)/i);
  if (rMatch) return rMatch[1];
  return null;
}

function ndkMajor(version) {
  const parsed = parseVersion(version);
  return parsed ? parsed[0] : 0;
}

function findNdkCandidates(env) {
  const candidates = [];
  if (env.ANDROID_NDK_HOME) candidates.push({ path: resolve(env.ANDROID_NDK_HOME), fromEnv: 'ANDROID_NDK_HOME' });
  if (env.ANDROID_NDK_ROOT) candidates.push({ path: resolve(env.ANDROID_NDK_ROOT), fromEnv: 'ANDROID_NDK_ROOT' });

  const sdkRoots = [];
  const existingSdk = findExistingSdkRoot(env);
  if (existingSdk) sdkRoots.push(existingSdk);
  for (const candidate of sdkRootCandidates(env)) {
    if (!sdkRoots.includes(candidate)) sdkRoots.push(candidate);
  }

  for (const sdk of sdkRoots) {
    const ndkDir = join(sdk, 'ndk');
    if (!existsSync(ndkDir)) continue;
    let entries = [];
    try {
      entries = readdirSync(ndkDir, { withFileTypes: true })
        .filter((entry) => entry.isDirectory())
        .map((entry) => join(ndkDir, entry.name))
        .sort((a, b) => compareVersions(parseVersion(b.split(/[\\/]/).pop()) ?? [0, 0, 0], parseVersion(a.split(/[\\/]/).pop()) ?? [0, 0, 0]));
    } catch {
      entries = [];
    }
    for (const entry of entries) {
      candidates.push({ path: entry, fromEnv: `SDK (${sdk})` });
    }
  }
  return candidates;
}

function ndkFix(env, sdkRoot) {
  const sdk = sdkRoot || findExistingSdkRoot(env);
  const version = '28.2.13676358';
  const lines = [];
  if (sdk) lines.push(`export ANDROID_HOME="${sdk}"`);
  else lines.push('export ANDROID_HOME="$HOME/Android/Sdk"');
  lines.push('"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "ndk;' + version + '"');
  lines.push(`export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/${version}"`);
  return lines.join('\n');
}

export function checkNdk(env) {
  const candidates = findNdkCandidates(env);
  const evaluated = [];
  for (const candidate of candidates) {
    if (!existsSync(candidate.path)) {
      evaluated.push({ ...candidate, exists: false });
      continue;
    }
    let isDir = false;
    try {
      isDir = statSync(candidate.path).isDirectory();
    } catch {
      isDir = false;
    }
    if (!isDir) {
      evaluated.push({ ...candidate, exists: false });
      continue;
    }
    const version = ndkVersionFromDir(candidate.path);
    evaluated.push({ ...candidate, exists: true, version, major: version ? ndkMajor(version) : 0 });
  }

  const valid = evaluated.find((item) => item.exists && (item.major ?? 0) >= 28);
  if (valid) {
    return {
      id: 'ndk',
      name: 'Android NDK r28+',
      required: true,
      status: 'pass',
      version: valid.version ?? undefined,
      path: valid.path,
      detail: `NDK ${valid.version ?? 'r28+'} at ${valid.path}`,
    };
  }

  const tooOld = evaluated.find((item) => item.exists && item.version);
  const missingEnv = evaluated.find((item) => !item.exists && item.fromEnv === 'ANDROID_NDK_HOME');
  const sdkRoot = findExistingSdkRoot(env);

  if (tooOld) {
    return {
      id: 'ndk',
      name: 'Android NDK r28+',
      required: true,
      status: 'fail',
      version: tooOld.version,
      path: tooOld.path,
      detail: `NDK r${tooOld.major} (${tooOld.version}) at ${tooOld.path} — NDK r28+ is required`,
      fix: ndkFix(env, sdkRoot),
    };
  }
  if (missingEnv) {
    return {
      id: 'ndk',
      name: 'Android NDK r28+',
      required: true,
      status: 'fail',
      path: missingEnv.path,
      detail: `ANDROID_NDK_HOME points to a missing directory: ${missingEnv.path}`,
      fix: ndkFix(env, sdkRoot),
    };
  }
  if (evaluated.length > 0) {
    return {
      id: 'ndk',
      name: 'Android NDK r28+',
      required: true,
      status: 'fail',
      detail: `NDK found at ${evaluated[0].path} but its revision could not be determined`,
      fix: ndkFix(env, sdkRoot),
    };
  }
  return {
    id: 'ndk',
    name: 'Android NDK r28+',
    required: true,
    status: 'fail',
    detail: 'Android NDK r28+ not found (set ANDROID_NDK_HOME or install ndk;28.x via sdkmanager)',
    fix: ndkFix(env, sdkRoot),
  };
}

function cmakeCandidates(env) {
  const candidates = [];
  const sdkRoots = [];
  const existing = findExistingSdkRoot(env);
  if (existing) sdkRoots.push(existing);
  for (const candidate of sdkRootCandidates(env)) {
    if (!sdkRoots.includes(candidate)) sdkRoots.push(candidate);
  }
  for (const sdk of sdkRoots) {
    const cmakeDir = join(sdk, 'cmake');
    if (!existsSync(cmakeDir)) continue;
    try {
      const versions = readdirSync(cmakeDir, { withFileTypes: true })
        .filter((entry) => entry.isDirectory())
        .map((entry) => entry.name)
        .sort((a, b) => compareVersions(parseVersion(b) ?? [0, 0, 0], parseVersion(a) ?? [0, 0, 0]));
      for (const version of versions) {
        const bin = join(cmakeDir, version, 'bin', 'cmake');
        if (isExecutable(bin)) candidates.push(bin);
      }
    } catch {
      // ignore unreadable SDK cmake dir
    }
  }
  const pathCmake = findOnPath('cmake', env);
  if (pathCmake) candidates.push(pathCmake);
  return [...new Set(candidates)];
}

function cmakeFix(env) {
  const sdk = findExistingSdkRoot(env);
  const lines = [];
  if (sdk) lines.push(`export ANDROID_HOME="${sdk}"`);
  else lines.push('export ANDROID_HOME="$HOME/Android/Sdk"');
  lines.push('"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "cmake;3.22.1"');
  lines.push('export PATH="$ANDROID_HOME/cmake/3.22.1/bin:$PATH"');
  return lines.join('\n');
}

export function checkCmake(env) {
  const candidates = cmakeCandidates(env);
  const min = [3, 22, 1];
  const evaluated = [];
  for (const candidate of candidates) {
    const result = run(candidate, ['--version'], env);
    if (!result.ok) continue;
    const firstLine = result.output.split(/\r?\n/)[0]?.trim() ?? '';
    const version = parseVersion(firstLine.replace(/cmake version/i, ''));
    if (!version) continue;
    evaluated.push({ path: candidate, version, line: firstLine });
  }
  const valid = evaluated.find((item) => compareVersions(item.version, min) >= 0);
  if (valid) {
    const exact = valid.version.join('.') === '3.22.1';
    return {
      id: 'cmake',
      name: 'CMake 3.22.1',
      required: true,
      status: 'pass',
      version: valid.version.join('.'),
      path: valid.path,
      detail: `${valid.line} at ${valid.path}${exact ? '' : ' (>= 3.22.1)'}`,
    };
  }
  if (evaluated.length > 0) {
    const found = evaluated[0];
    return {
      id: 'cmake',
      name: 'CMake 3.22.1',
      required: true,
      status: 'fail',
      version: found.version.join('.'),
      path: found.path,
      detail: `CMake ${found.version.join('.')} found at ${found.path} — 3.22.1+ is required`,
      fix: cmakeFix(env),
    };
  }
  return {
    id: 'cmake',
    name: 'CMake 3.22.1',
    required: true,
    status: 'fail',
    detail: 'CMake not found (install Android SDK cmake;3.22.1 or CMake >= 3.22.1)',
    fix: cmakeFix(env),
  };
}

function adbCandidates(env) {
  const candidates = [];
  if (env.ADB) candidates.push(resolve(env.ADB));
  const sdkRoots = [];
  const existing = findExistingSdkRoot(env);
  if (existing) sdkRoots.push(existing);
  for (const candidate of sdkRootCandidates(env)) {
    if (!sdkRoots.includes(candidate)) sdkRoots.push(candidate);
  }
  for (const sdk of sdkRoots) {
    const candidate = join(sdk, 'platform-tools', 'adb');
    if (isExecutable(candidate)) candidates.push(candidate);
  }
  const fromPath = findOnPath('adb', env);
  if (fromPath) candidates.push(fromPath);
  return [...new Set(candidates)];
}

function adbFix(env) {
  const sdk = findExistingSdkRoot(env);
  const lines = [];
  if (sdk) lines.push(`export ANDROID_HOME="${sdk}"`);
  else lines.push('export ANDROID_HOME="$HOME/Android/Sdk"');
  lines.push('"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platform-tools"');
  lines.push('export PATH="$ANDROID_HOME/platform-tools:$PATH"');
  return lines.join('\n');
}

export function checkAdb(env) {
  const candidates = adbCandidates(env);
  if (!candidates.length) {
    return {
      id: 'adb',
      name: 'ADB',
      required: true,
      status: 'fail',
      detail: 'adb not found (install Android SDK platform-tools)',
      fix: adbFix(env),
    };
  }
  const adb = candidates[0];
  const result = run(adb, ['version'], env);
  if (!result.ok) {
    return {
      id: 'adb',
      name: 'ADB',
      required: true,
      status: 'fail',
      path: adb,
      detail: `failed to run \`${adb} version\`: ${result.output || result.error?.message || 'unknown error'}`,
      fix: adbFix(env),
    };
  }
  const firstLine = result.output.split(/\r?\n/)[0]?.trim() ?? '';
  const versionMatch = firstLine.match(/version\s+([0-9.]+)/i);
  return {
    id: 'adb',
    name: 'ADB',
    required: true,
    status: 'pass',
    version: versionMatch?.[1] ?? undefined,
    path: adb,
    detail: `${firstLine} at ${adb}`,
  };
}

const XR_WASM_WORLDS = [
  'blood-aura.wasm',
  'aura-pulse.wasm',
  'aura-cinema.wasm',
  'aura-zen.wasm',
  'aura-solar.wasm',
  'aura-beats.wasm',
  'aura-whiteboard.wasm',
  'aura-tabletop.wasm',
  'aura-cyberdeck.wasm',
];

export function checkWasm() {
  const dir = join(root, 'site', 'xr');
  const total = XR_WASM_WORLDS.length;
  const valid = [];
  const missing = [];
  const invalid = [];
  let totalSize = 0;
  let version = null;

  for (const name of XR_WASM_WORLDS) {
    const file = join(dir, name);
    if (!existsSync(file)) {
      missing.push(name);
      continue;
    }
    let size = 0;
    let magic;
    try {
      size = statSync(file).size;
      magic = readMagic(file, 8);
    } catch (error) {
      invalid.push(`${name} (${error.message})`);
      continue;
    }
    const validMagic =
      magic.length >= 8 &&
      magic[0] === 0x00 &&
      magic[1] === 0x61 &&
      magic[2] === 0x73 &&
      magic[3] === 0x6d;
    if (!validMagic || size <= 8) {
      invalid.push(`${name} (missing \\0asm magic)`);
      continue;
    }
    const binaryVersion = magic.readUInt32LE(4);
    version = version ?? binaryVersion;
    totalSize += size;
    valid.push({ name, size, version: binaryVersion });
  }

  const ready = valid.length;
  if (missing.length > 0 || invalid.length > 0 || ready !== total) {
    const problems = [
      missing.length > 0 ? `missing: ${missing.join(', ')}` : null,
      invalid.length > 0 ? `invalid: ${invalid.join(', ')}` : null,
    ].filter(Boolean);
    return {
      id: 'wasm',
      name: 'Compiled Blood XR WASM',
      required: true,
      status: 'fail',
      path: dir,
      detail: `${ready}/${total} ready · site/xr/*.wasm — ${problems.join(' · ')}`,
      fix: 'npm run build:xr',
    };
  }

  const versionLabel = new Set(valid.map((item) => item.version)).size === 1 ? `v${version}` : 'mixed versions';
  return {
    id: 'wasm',
    name: 'Compiled Blood XR WASM',
    required: true,
    status: 'pass',
    version: String(version),
    path: dir,
    detail: `${ready}/${total} ready · ${valid.length} valid WebAssembly ${versionLabel} binaries · ${(totalSize / 1024).toFixed(1)} KB · site/xr/*.wasm`,
  };
}

const PWA_DELIVERABLES = [
  'manifest.webmanifest',
  'sw.js',
  'arcade.html',
  'docs.html',
  'remote.html',
];

export function checkPwa() {
  const dir = join(root, 'site');
  const missing = [];
  const empty = [];
  const invalid = [];
  for (const name of PWA_DELIVERABLES) {
    const file = join(dir, name);
    if (!existsSync(file)) {
      missing.push(name);
      continue;
    }
    let size = 0;
    try {
      size = statSync(file).size;
    } catch {
      size = 0;
    }
    if (size <= 0) {
      empty.push(name);
      continue;
    }
    if (name.endsWith('.webmanifest') || name.endsWith('.json')) {
      try {
        JSON.parse(readFileSync(file, 'utf8'));
      } catch (error) {
        invalid.push(`${name} (${error.message})`);
      }
    }
  }
  const ready = PWA_DELIVERABLES.length - missing.length - empty.length - invalid.length;
  if (missing.length || empty.length || invalid.length) {
    const problems = [
      missing.length ? `missing: ${missing.join(', ')}` : null,
      empty.length ? `empty: ${empty.join(', ')}` : null,
      invalid.length ? `invalid: ${invalid.join(', ')}` : null,
    ].filter(Boolean);
    return {
      id: 'pwa',
      name: 'Multi-page PWA deliverables',
      required: true,
      status: 'fail',
      path: dir,
      detail: `${ready}/${PWA_DELIVERABLES.length} ready · ${problems.join(' · ')}`,
      fix: 'git checkout -- site/manifest.webmanifest site/sw.js site/arcade.html site/docs.html site/remote.html',
    };
  }
  return {
    id: 'pwa',
    name: 'Multi-page PWA deliverables',
    required: true,
    status: 'pass',
    path: dir,
    detail: `${ready}/${PWA_DELIVERABLES.length} ready · ${PWA_DELIVERABLES.join(', ')}`,
  };
}

const PROGUARD_RULES = [
  'app/proguard-rules.pro',
  'core-ui/consumer-rules.pro',
  'core-xr/consumer-rules.pro',
  'feature-openai/consumer-rules.pro',
  'feature-voice/consumer-rules.pro',
  'feature-workspace/consumer-rules.pro',
  'native-bloodxr/consumer-rules.pro',
  'native-neutts/consumer-rules.pro',
];

function isProguardRuleFile(file) {
  try {
    if (statSync(file).size <= 0) return false;
    const text = readFileSync(file, 'utf8');
    return /^\s*-(?:keep|dontwarn|dontnote|keepattributes|assumenosideeffects)/m.test(text);
  } catch {
    return false;
  }
}

export function checkProguard() {
  const dir = join(root, 'android');
  const missing = [];
  const invalid = [];
  for (const rel of PROGUARD_RULES) {
    const file = join(dir, ...rel.split('/'));
    if (!existsSync(file)) {
      missing.push(rel);
    } else if (!isProguardRuleFile(file)) {
      invalid.push(rel);
    }
  }
  const ready = PROGUARD_RULES.length - missing.length - invalid.length;
  if (missing.length || invalid.length) {
    const problems = [
      missing.length ? `missing: ${missing.join(', ')}` : null,
      invalid.length ? `invalid/empty: ${invalid.join(', ')}` : null,
    ].filter(Boolean);
    return {
      id: 'proguard',
      name: 'Android R8/ProGuard rules',
      required: true,
      status: 'fail',
      path: dir,
      detail: `${ready}/${PROGUARD_RULES.length} ready · ${problems.join(' · ')}`,
      fix: 'git checkout -- android/app/proguard-rules.pro android/core-ui/consumer-rules.pro android/core-xr/consumer-rules.pro android/feature-openai/consumer-rules.pro android/feature-voice/consumer-rules.pro android/feature-workspace/consumer-rules.pro android/native-bloodxr/consumer-rules.pro android/native-neutts/consumer-rules.pro',
    };
  }
  return {
    id: 'proguard',
    name: 'Android R8/ProGuard rules',
    required: true,
    status: 'pass',
    path: dir,
    detail: `${ready}/${PROGUARD_RULES.length} rule files ready · android/app/proguard-rules.pro + 6 consumer-rules.pro`,
  };
}

export function checkSiteStats() {
  const file = join(root, 'site', 'assets', 'site-stats.json');
  if (!existsSync(file)) {
    return {
      id: 'site-stats',
      name: 'Site stats manifest',
      required: true,
      status: 'fail',
      path: file,
      detail: 'site/assets/site-stats.json is missing',
      fix: 'npm run stats:generate',
    };
  }
  let data;
  let size = 0;
  try {
    size = statSync(file).size;
    data = JSON.parse(readFileSync(file, 'utf8'));
  } catch (error) {
    return {
      id: 'site-stats',
      name: 'Site stats manifest',
      required: true,
      status: 'fail',
      path: file,
      detail: `site/assets/site-stats.json is not valid JSON: ${error.message}`,
      fix: 'npm run stats:generate',
    };
  }
  const isObject = data !== null && typeof data === 'object' && !Array.isArray(data);
  if (!isObject) {
    return {
      id: 'site-stats',
      name: 'Site stats manifest',
      required: true,
      status: 'fail',
      path: file,
      detail: 'site/assets/site-stats.json must contain a JSON object',
      fix: 'npm run stats:generate',
    };
  }
  const generatedAt = typeof data.generatedAt === 'string' ? data.generatedAt : undefined;
  const schema = data.schemaVersion != null ? `schema ${data.schemaVersion}` : 'no schemaVersion';
  return {
    id: 'site-stats',
    name: 'Site stats manifest',
    required: true,
    status: 'pass',
    ...(typeof data.schemaVersion === 'string' ? { version: data.schemaVersion } : {}),
    path: file,
    detail: `valid JSON · ${schema}${generatedAt ? ` · generated ${generatedAt}` : ''} · ${size} bytes · site/assets/site-stats.json`,
  };
}

export function checkGxx(env = process.env) {
  const candidates = [];
  if (env.GXX) candidates.push(resolve(env.GXX));
  const fromPath = findOnPath('g++', env);
  if (fromPath) candidates.push(fromPath);
  const gxx = candidates.find(isExecutable);
  if (!gxx) {
    return {
      id: 'gxx',
      name: 'C++20 compiler (g++, optional)',
      required: false,
      status: 'warn',
      detail: 'g++ not found on PATH — C++20 header audit cannot compile locally (skipped)',
      fix: 'sudo apt-get update && sudo apt-get install -y g++',
    };
  }
  const result = run(gxx, ['--version'], env);
  if (!result.ok) {
    return {
      id: 'gxx',
      name: 'C++20 compiler (g++, optional)',
      required: false,
      status: 'warn',
      path: gxx,
      detail: `failed to run \`${gxx} --version\`: ${result.output || result.error?.message || 'unknown error'}`,
      fix: 'sudo apt-get update && sudo apt-get install -y g++',
    };
  }
  const firstLine = result.output.split(/\r?\n/)[0]?.trim() ?? 'g++';
  const version = parseVersion(firstLine);
  const major = version?.[0] ?? 0;
  const supportsCxx20 = major >= 10;
  return {
    id: 'gxx',
    name: 'C++20 compiler (g++, optional)',
    required: false,
    status: supportsCxx20 ? 'pass' : 'warn',
    ...(version ? { version: version.join('.') } : {}),
    path: gxx,
    detail: supportsCxx20
      ? `${firstLine} at ${gxx} · C++20 header audit ready`
      : `${firstLine} at ${gxx} — GCC 10+ recommended for C++20 header audit`,
    ...(supportsCxx20
      ? {}
      : { fix: 'sudo apt-get update && sudo apt-get install -y g++' }),
  };
}

export function checkProtocol() {
  const file = join(root, 'shared', 'protocol', 'aura_commands.json');
  if (!existsSync(file)) {
    return {
      id: 'protocol',
      name: 'Shared protocol',
      required: true,
      status: 'fail',
      path: file,
      detail: 'shared/protocol/aura_commands.json is missing',
      fix: 'git checkout -- shared/protocol/aura_commands.json',
    };
  }
  let data;
  try {
    data = JSON.parse(readFileSync(file, 'utf8'));
  } catch (error) {
    return {
      id: 'protocol',
      name: 'Shared protocol',
      required: true,
      status: 'fail',
      path: file,
      detail: `shared/protocol/aura_commands.json is not valid JSON: ${error.message}`,
      fix: 'git checkout -- shared/protocol/aura_commands.json',
    };
  }
  const commands = Array.isArray(data.commands) ? data.commands.length : 0;
  const modes = Array.isArray(data.modes) ? data.modes.length : 0;
  const ok = typeof data.schemaVersion === 'string' && commands === 24 && modes === 5;
  if (!ok) {
    return {
      id: 'protocol',
      name: 'Shared protocol',
      required: true,
      status: 'fail',
      path: file,
      detail: `expected schemaVersion + 24 commands + 5 modes, found schema ${data.schemaVersion ?? '?'}, ${commands} commands, ${modes} modes`,
      fix: 'git checkout -- shared/protocol/aura_commands.json',
    };
  }
  return {
    id: 'protocol',
    name: 'Shared protocol',
    required: true,
    status: 'pass',
    version: data.schemaVersion,
    path: file,
    detail: `schema ${data.schemaVersion} · ${commands} commands · ${modes} modes · shared/protocol/aura_commands.json`,
  };
}

export function checkNeuttsAar() {
  const file = join(root, 'android', 'native-neutts', 'libs', 'neutts.aar');
  const fix = [
    'git clone --recurse-submodules https://github.com/neuphonic/neutts.git',
    'export ANDROID_NDK="$ANDROID_NDK_HOME" ANDROID_HOME="$ANDROID_HOME"',
    '(cd neutts/runtime && scripts/build_android.sh)',
    'mkdir -p android/native-neutts/libs',
    'cp neutts/runtime/dist/android/neutts.aar android/native-neutts/libs/neutts.aar',
  ].join('\n');

  if (!existsSync(file)) {
    return {
      id: 'neutts-aar',
      name: 'NeuTTS AAR (optional)',
      required: false,
      status: 'warn',
      path: file,
      detail: 'not installed — deterministic fallback synthesizer will be used (neural voice disabled)',
      fix,
    };
  }
  let size = 0;
  let magic;
  try {
    size = statSync(file).size;
    magic = readMagic(file, 2);
  } catch (error) {
    return {
      id: 'neutts-aar',
      name: 'NeuTTS AAR (optional)',
      required: false,
      status: 'warn',
      path: file,
      detail: `unable to read android/native-neutts/libs/neutts.aar: ${error.message}`,
      fix,
    };
  }
  const isZip = magic.length === 2 && magic[0] === 0x50 && magic[1] === 0x4b;
  if (size === 0 || !isZip) {
    return {
      id: 'neutts-aar',
      name: 'NeuTTS AAR (optional)',
      required: false,
      status: 'warn',
      path: file,
      detail: 'android/native-neutts/libs/neutts.aar is not a valid AAR/ZIP archive',
      fix,
    };
  }
  return {
    id: 'neutts-aar',
    name: 'NeuTTS AAR (optional)',
    required: false,
    status: 'pass',
    path: file,
    detail: `${(size / (1024 * 1024)).toFixed(1)} MB · neural NeuTTS runtime present`,
  };
}

function summarizeChecks(checks) {
  return {
    total: checks.length,
    passed: checks.filter((check) => check.status === 'pass').length,
    warnings: checks.filter((check) => check.status === 'warn').length,
    failed: checks.filter((check) => check.status === 'fail').length,
  };
}

export function runDoctorChecks(env = process.env) {
  const checks = [
    checkNode(env),
    checkBlood(env),
    checkJdk(env),
    checkAndroidSdk(env),
    checkNdk(env),
    checkCmake(env),
    checkAdb(env),
    checkWasm(),
    checkProtocol(),
    checkNeuttsAar(),
  ];
  const extendedChecks = [
    checkPwa(),
    checkProguard(),
    checkSiteStats(),
    checkGxx(env),
  ];

  for (const check of [...checks, ...extendedChecks]) {
    if (check.required && check.status === 'warn') check.status = 'fail';
    if (check.status === 'pass') delete check.fix;
  }

  const summary = summarizeChecks(checks);
  const extendedSummary = summarizeChecks(extendedChecks);
  const ok = summary.failed === 0 && extendedSummary.failed === 0;
  return { project: 'Blood Aura', ok, summary, checks, extendedChecks, extendedSummary };
}

function colorize(enabled, code, text) {
  return enabled ? `${code}${text}${ANSI.reset}` : text;
}

function stripAnsi(text) {
  return String(text).replace(/\x1b\[[0-9;]*m/g, '');
}

function padVisible(text, width) {
  const visible = stripAnsi(text).length;
  return text + ' '.repeat(Math.max(0, width - visible));
}

export function renderReport(report, { color = true, log = console.log } = {}) {
  const bold = (text) => colorize(color, ANSI.bold, text);
  const dim = (text) => colorize(color, ANSI.dim, text);
  const allChecks = [...report.checks, ...(report.extendedChecks ?? [])];

  log(bold('Blood Aura · Environment Doctor'));
  log('');

  const statusWidth = 8;
  const nameWidth = Math.max(
    'CHECK'.length,
    ...allChecks.map((check) => check.name.length),
  );
  const header = `  ${padVisible('STATUS', statusWidth)}  ${padVisible('CHECK', nameWidth)}  DETAILS`;
  log(bold(header));
  log(dim(`  ${'─'.repeat(statusWidth)}  ${'─'.repeat(nameWidth)}  ${'─'.repeat(40)}`));

  for (const check of allChecks) {
    const label = STATUS_LABEL[check.status] ?? check.status.toUpperCase();
    const colored = colorize(color, STATUS_COLOR[check.status] ?? '', label);
    log(`  ${padVisible(colored, statusWidth)}  ${padVisible(check.name, nameWidth)}  ${check.detail}`);
  }

  log('');
  const summary = summarizeChecks(allChecks);
  const summaryLine = `${summary.passed} passed · ${summary.warnings} warnings · ${summary.failed} failed`;
  log(report.ok ? colorize(color, ANSI.green, `Summary: ${summaryLine}`) : colorize(color, ANSI.red, `Summary: ${summaryLine}`));

  const actionable = allChecks.filter((check) => check.fix);
  if (actionable.length > 0) {
    log('');
    log(bold('Fix commands'));
    for (const check of actionable) {
      log('');
      const badge = check.status === 'fail' ? colorize(color, ANSI.red, check.name) : colorize(color, ANSI.yellow, check.name);
      log(`  ${badge}`);
      for (const line of check.fix.split('\n')) {
        log(`    ${line}`);
      }
    }
  } else {
    log('');
    log(colorize(color, ANSI.green, 'All checks passed — your XREAL Aura development environment is ready.'));
  }
}

export function helpText(opts = {}) {
  const color = shouldColor(opts, process.env);
  const c = (code, text) => (color ? `${code}${text}${ANSI.reset}` : text);
  return [
    `${c(ANSI.bold, 'Blood Aura · Environment Doctor')}`,
    '',
    'Checks the complete Blood Aura / XREAL Aura development environment and prints',
    'actionable copy-paste fix commands for anything missing.',
    '',
    `${c(ANSI.bold, 'Usage')}`,
    '  node scripts/doctor.mjs [options]',
    '',
    `${c(ANSI.bold, 'Options')}`,
    '  --help, -h     Show this help and exit',
    '  --json         Print a machine-readable JSON report (no colors, no table)',
    '  --strict       Exit 1 when any required check fails (default exits 0)',
    '  --no-color     Disable ANSI colors (also honors NO_COLOR=1)',
    '  --color        Force ANSI colors',
    '',
    `${c(ANSI.bold, 'Checks')}`,
    '  Node.js >= 20 · Blood compiler (~/.blood/bin/blood) · JDK 21 ·',
    '  Android SDK 36 · Android NDK r28+ · CMake 3.22.1+ · ADB ·',
    '  all 9 compiled Blood 0.0.25 site/xr/blood-aura.wasm worlds (\\0asm magic, 9/9 ready) ·',
    '  multi-page PWA (manifest.webmanifest, sw.js, arcade.html, docs.html, remote.html) ·',
    '  all 7 Android R8/ProGuard rules (app + 6 consumer-rules.pro) ·',
    '  site/assets/site-stats.json manifest ·',
    '  shared/protocol/aura_commands.json · optional C++20 g++ compiler ·',
    '  optional android/native-neutts/libs/neutts.aar',
    '',
    `${c(ANSI.bold, 'Examples')}`,
    '  node scripts/doctor.mjs',
    '  node scripts/doctor.mjs --json',
    '  node scripts/doctor.mjs --strict',
    '',
  ].join('\n');
}

function shouldColor(opts, env = process.env) {
  if (opts.color === true) return true;
  if (opts.color === false) return false;
  if (env.NO_COLOR !== undefined && env.NO_COLOR !== '') return false;
  if (env.FORCE_COLOR === '0') return false;
  return true;
}

function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (opts.help) {
    process.stdout.write(helpText(opts));
    return 0;
  }

  const report = runDoctorChecks(process.env);
  if (opts.json) {
    process.stdout.write(`${JSON.stringify(report, null, 2)}\n`);
  } else {
    renderReport(report, { color: shouldColor(opts, process.env) });
  }

  if (opts.strict && !report.ok) return 1;
  return 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    process.exitCode = main();
  } catch (error) {
    console.error(`✗ ${error.message}`);
    process.exitCode = error.exitCode ?? 2;
  }
}
