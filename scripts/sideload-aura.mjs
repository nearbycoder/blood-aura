#!/usr/bin/env node
// Blood Aura · Guided XREAL Aura Compute Puck ADB sideload helper.
// Zero external dependencies — pure Node 20+ ESM.
//
// Installs the Blood Aura APK on a connected arm64-v8a Android XR device,
// grants runtime + XR permissions, optionally pushes local NeuTTS models to
// the app's filesDir/neutts, launches MainActivity, and can stream logcat.

import { spawnSync } from 'node:child_process';
import {
  accessSync,
  closeSync,
  constants,
  existsSync,
  openSync,
  readdirSync,
  readFileSync,
  readSync,
  statSync,
} from 'node:fs';
import { homedir } from 'node:os';
import { delimiter, join, posix, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

export const root = resolve(fileURLToPath(new URL('..', import.meta.url)));

export const PACKAGE = 'com.bloodaura.app';
export const ACTIVITY = 'com.bloodaura.app/.MainActivity';
export const DEFAULT_APK = join(root, 'android', 'app', 'build', 'outputs', 'apk', 'debug', 'app-debug.apk');
export const DEFAULT_MODELS_DIR = join(root, 'dist', 'neutts');

export const PERMISSIONS = [
  'android.permission.RECORD_AUDIO',
  'android.permission.CAMERA',
  'android.permission.HAND_TRACKING',
  'android.permission.BLUETOOTH_CONNECT',
];

export const LOGCAT_FILTER = [
  'BloodAura:V',
  'AuraXrSession:V',
  'AuraPlatform:V',
  'BloodAuraNeuTTS:V',
  'NeuTts:V',
  'AndroidRuntime:E',
  '*:S',
];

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

function requireValue(argv, index, flag) {
  const value = argv[index + 1];
  if (!value || value.startsWith('-')) {
    throw new CliError(`${flag} requires a value.`, 2);
  }
  return value;
}

function validateWireless(value) {
  const trimmed = String(value).trim();
  const match = trimmed.match(/^(.+):(\d+)$/);
  if (!match || !match[1] || Number(match[2]) < 1 || Number(match[2]) > 65535) {
    throw new CliError(
      `Invalid --wireless value "${value}". Expected <ip:port> from Android Wireless debugging (for example 192.168.1.42:5555).`,
      2,
    );
  }
  return trimmed;
}

export function parseArgs(argv) {
  const opts = {
    help: false,
    dryRun: false,
    json: false,
    wireless: null,
    apk: null,
    pushModels: null,
    logs: false,
    serial: null,
  };

  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i];
    if (arg === '--help' || arg === '-h') {
      opts.help = true;
    } else if (arg === '--dry-run') {
      opts.dryRun = true;
    } else if (arg === '--json') {
      opts.json = true;
    } else if (arg === '--logs') {
      opts.logs = true;
    } else if (arg === '--wireless') {
      opts.wireless = validateWireless(requireValue(argv, i, '--wireless'));
      i += 1;
    } else if (arg.startsWith('--wireless=')) {
      opts.wireless = validateWireless(arg.slice('--wireless='.length));
    } else if (arg === '--apk') {
      opts.apk = requireValue(argv, i, '--apk');
      i += 1;
    } else if (arg.startsWith('--apk=')) {
      opts.apk = arg.slice('--apk='.length);
      if (!opts.apk) throw new CliError('--apk requires a path.', 2);
    } else if (arg === '--push-models') {
      opts.pushModels = requireValue(argv, i, '--push-models');
      i += 1;
    } else if (arg.startsWith('--push-models=')) {
      opts.pushModels = arg.slice('--push-models='.length);
      if (!opts.pushModels) throw new CliError('--push-models requires a directory.', 2);
    } else if (arg === '--serial') {
      opts.serial = requireValue(argv, i, '--serial');
      i += 1;
    } else if (arg.startsWith('--serial=')) {
      opts.serial = arg.slice('--serial='.length);
      if (!opts.serial) throw new CliError('--serial requires a device serial.', 2);
    } else {
      throw new CliError(`Unknown option: ${arg}`, 2);
    }
  }
  return opts;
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

function envHomedir(env) {
  return env.HOME || env.USERPROFILE || homedir();
}

function sdkRoots(env) {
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

export function findAdb(env = process.env) {
  if (env.ADB) {
    const candidate = resolve(env.ADB);
    return isExecutable(candidate) ? candidate : null;
  }
  for (const sdk of sdkRoots(env)) {
    const candidate = join(sdk, 'platform-tools', 'adb');
    if (isExecutable(candidate)) return candidate;
  }
  return findOnPath('adb', env);
}

function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  if (bytes >= 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  if (bytes >= 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  if (bytes >= 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${bytes} B`;
}

function shellQuote(value) {
  const text = String(value);
  if (/^[A-Za-z0-9_@%+=:,./-]+$/.test(text)) return text;
  return `'${text.replace(/'/g, `'\\''`)}'`;
}

function displayCommand(parts) {
  return parts.map(shellQuote).join(' ');
}

function adbBaseArgs(target) {
  return target ? ['-s', target] : [];
}

export function collectModelFiles(modelsDir) {
  const rootDir = resolve(modelsDir);
  const files = [];

  const walk = (dir, relParts) => {
    const entries = readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name));
    for (const entry of entries) {
      const abs = join(dir, entry.name);
      const nextParts = [...relParts, entry.name];
      if (entry.isDirectory()) {
        walk(abs, nextParts);
      } else if (entry.isFile()) {
        const localRel = nextParts.join('/');
        let remoteRel = localRel;
        if (nextParts.length === 1 && /\.mtv$/i.test(entry.name)) {
          remoteRel = `voices/${entry.name}`;
        }
        files.push({
          source: abs,
          relative: localRel,
          remoteRelative: remoteRel,
          size: statSync(abs).size,
        });
      }
    }
  };

  walk(rootDir, []);
  return files.sort((a, b) => a.remoteRelative.localeCompare(b.remoteRelative));
}

export function buildPushPlan(modelsDir) {
  const rootDir = resolve(modelsDir);
  const exists = existsSync(rootDir);
  let isDirectory = false;
  try {
    isDirectory = exists && statSync(rootDir).isDirectory();
  } catch {
    isDirectory = false;
  }
  const files = isDirectory ? collectModelFiles(rootDir) : [];
  const dirs = new Set(['files/neutts']);
  for (const file of files) {
    const relDir = posix.dirname(`files/neutts/${file.remoteRelative}`);
    dirs.add(relDir);
  }
  return {
    rootDir,
    exists,
    isDirectory,
    files,
    dirs: [...dirs].sort((a, b) => a.length - b.length || a.localeCompare(b)),
    totalBytes: files.reduce((sum, file) => sum + file.size, 0),
  };
}

function pushCommandsFor(target, pushPlan) {
  const base = ['adb', ...adbBaseArgs(target)];
  const commands = [];
  if (pushPlan.isDirectory) {
    commands.push({
      label: 'Create model directories',
      command: displayCommand([
        ...base,
        'shell',
        'run-as',
        PACKAGE,
        'sh',
        '-c',
        `mkdir -p ${pushPlan.dirs.map(shellQuote).join(' ')}`,
      ]),
    });
    for (const file of pushPlan.files) {
      const remotePath = `files/neutts/${file.remoteRelative}`;
      commands.push({
        label: `Push ${file.remoteRelative} (${formatBytes(file.size)})`,
        command:
          displayCommand([
            ...base,
            'shell',
            'run-as',
            PACKAGE,
            'sh',
            '-c',
            `cat > ${shellQuote(remotePath)}`,
          ]) + ` < ${shellQuote(file.source)}`,
      });
    }
  } else {
    commands.push({
      label: 'Create files/neutts/voices (run after setup-neutts creates the models directory)',
      command: displayCommand([
        ...base,
        'shell',
        'run-as',
        PACKAGE,
        'sh',
        '-c',
        'mkdir -p files/neutts/voices',
      ]),
    });
  }
  return commands;
}

function resolvePaths(opts) {
  const cwd = process.cwd();
  const apkPath = resolve(cwd, opts.apk || DEFAULT_APK);
  const modelsDir = opts.pushModels ? resolve(cwd, opts.pushModels) : null;
  return { apkPath, modelsDir };
}

function apkStatus(apkPath) {
  if (!existsSync(apkPath)) {
    return { exists: false, size: 0, valid: false, note: 'not found — build with: cd android && gradle :app:assembleDebug' };
  }
  let size = 0;
  try {
    size = statSync(apkPath).size;
  } catch {
    size = 0;
  }
  let magicOk = false;
  try {
    const fd = openSync(apkPath, 'r');
    try {
      const magic = Buffer.alloc(2);
      const read = readSync(fd, magic, 0, 2, 0);
      magicOk = read === 2 && magic[0] === 0x50 && magic[1] === 0x4b;
    } finally {
      closeSync(fd);
    }
  } catch {
    magicOk = false;
  }
  return {
    exists: true,
    size,
    valid: size > 0 && magicOk,
    note: size > 0 && magicOk ? `found (${formatBytes(size)})` : 'exists but is not a valid APK/ZIP archive',
  };
}

export function buildDryRunPlan(opts, env = process.env) {
  const adb = findAdb(env);
  const adbDisplay = adb || 'adb';
  const target = opts.serial || opts.wireless || env.ANDROID_SERIAL || null;
  const base = [adbDisplay, ...adbBaseArgs(target)];
  const { apkPath, modelsDir } = resolvePaths(opts);
  const apk = apkStatus(apkPath);
  const pushPlan = modelsDir ? buildPushPlan(modelsDir) : null;

  const commands = [];
  if (opts.wireless) {
    commands.push({
      label: `Connect to Aura over Wireless debugging`,
      command: displayCommand([adbDisplay, 'connect', opts.wireless]),
    });
  }
  commands.push({
    label: 'Verify connected device is arm64-v8a',
    command: displayCommand([...base, 'shell', 'getprop', 'ro.product.cpu.abi']),
  });
  commands.push({
    label: 'Install Blood Aura APK',
    command: displayCommand([...base, 'install', '-r', apkPath]),
  });
  for (const permission of PERMISSIONS) {
    commands.push({
      label: `Grant ${permission}`,
      command: displayCommand([...base, 'shell', 'pm', 'grant', PACKAGE, permission]),
    });
  }
  if (pushPlan) {
    commands.push(...pushCommandsFor(target, pushPlan));
  }
  commands.push({
    label: 'Launch MainActivity',
    command: displayCommand([...base, 'shell', 'am', 'start', '-n', ACTIVITY]),
  });
  if (opts.logs) {
    commands.push({
      label: 'Stream filtered logcat',
      command: displayCommand([...base, 'logcat', '-v', 'time', ...LOGCAT_FILTER]),
    });
  }

  return {
    dryRun: true,
    adb,
    adbDisplay,
    target,
    wireless: opts.wireless,
    apk: { path: apkPath, ...apk },
    pushModels: pushPlan
      ? {
          dir: pushPlan.rootDir,
          remoteDir: `/data/user/0/${PACKAGE}/files/neutts`,
          exists: pushPlan.exists,
          files: pushPlan.files.length,
          totalBytes: pushPlan.totalBytes,
        }
      : null,
    logs: opts.logs,
    commands,
  };
}

function dryRunText(plan, log = console.log) {
  log(bold('Blood Aura · XREAL Aura Sideload Helper (dry run)'));
  log('');
  log(`ADB      : ${plan.adb ? plan.adb : 'not found (install Android SDK platform-tools)'}`);
  log(`Target   : ${plan.target ? plan.target : 'auto-detect connected arm64-v8a device'}`);
  if (plan.wireless) log(`Wireless : ${plan.wireless} (adb connect first)`);
  log(`APK      : ${plan.apk.path} (${plan.apk.note})`);
  if (plan.pushModels) {
    const models = plan.pushModels;
    const note = !models.exists
      ? 'directory not found yet — run node scripts/setup-neutts.mjs first'
      : `${models.files} file(s), ${formatBytes(models.totalBytes)}`;
    log(`Models   : ${models.dir} (${note})`);
    log(`Remote   : ${models.remoteDir} (via adb shell run-as ${PACKAGE})`);
  }
  log(`Logcat   : ${plan.logs ? 'enabled' : 'disabled'}`);
  log('');
  log(bold('Planned ADB commands'));
  plan.commands.forEach((entry, index) => {
    log(`  ${index + 1}. # ${entry.label}`);
    log(`     ${entry.command}`);
  });
  log('');
  log('Dry run only: no ADB commands were executed and no device was contacted.');
  if (!plan.adb) {
    log('Install platform-tools or set ANDROID_HOME so adb is available before the real run.');
  }
}

function printHelp() {
  const text = [
    bold('Blood Aura · XREAL Aura Compute Puck Sideload Helper'),
    '',
    'Installs Blood Aura on a connected arm64-v8a XREAL Aura device via ADB,',
    'grants voice/camera/hand-tracking permissions, optionally pushes local NeuTTS',
    'models into the app filesDir/neutts, launches com.bloodaura.app/.MainActivity, and streams logs.',
    '',
    bold('Usage'),
    '  node scripts/sideload-aura.mjs [options]',
    '',
    bold('Options'),
    '  --help, -h               Show this help and exit',
    '  --dry-run                Print every planned ADB command without touching ADB or a device',
    '  --wireless <ip:port>     Connect over Wireless debugging first (adb connect <ip:port>)',
    '  --apk <path>             APK to install (default: android/app/build/outputs/apk/debug/app-debug.apk)',
    '  --push-models <dir>      Push local NeuTTS models (from setup-neutts --out) into filesDir/neutts',
    '  --logs                   Stream filtered logcat after launch (Ctrl+C to stop)',
    '  --serial <id>            Target a specific ADB serial when multiple devices are connected',
    '  --json                   Print a machine-readable dry-run plan / run summary',
    '',
    bold('Environment'),
    '  ANDROID_HOME / ANDROID_SDK_ROOT   Used to locate platform-tools/adb',
    '  ANDROID_SERIAL                    Default device serial (overridden by --serial / --wireless)',
    '  ADB                               Optional explicit path to the adb binary',
    '',
    bold('Push-models notes'),
    '  --push-models requires a debuggable APK (assembleDebug) so `adb shell run-as` works.',
    `  Files are copied under /data/user/0/${PACKAGE}/files/neutts/, matching NeuTtsModelManager.`,
    '  Top-level .mtv files are placed in voices/; GGUF and japanese/ paths are preserved.',
    '',
    bold('Examples'),
    '  node scripts/sideload-aura.mjs --dry-run',
    '  node scripts/sideload-aura.mjs --wireless 192.168.1.42:5555 --logs',
    '  node scripts/sideload-aura.mjs --apk android/app/build/outputs/apk/debug/app-debug.apk --push-models dist/neutts',
    '',
  ].join('\n');
  process.stdout.write(text);
}

function runProcess(adb, args, { input, timeout = 120000, allowFailure = false, maxBuffer = 16 * 1024 * 1024 } = {}) {
  const result = spawnSync(adb, args, {
    encoding: input ? undefined : 'utf8',
    input,
    timeout,
    maxBuffer,
    env: process.env,
  });
  if (result.error && !allowFailure) {
    throw new CliError(`Failed to run adb ${args.join(' ')}: ${result.error.message}`, 1);
  }
  const stdout = input ? result.stdout?.toString('utf8') ?? '' : result.stdout ?? '';
  const stderr = input ? result.stderr?.toString('utf8') ?? '' : result.stderr ?? '';
  const status = result.status;
  if (!allowFailure && status !== 0) {
    throw new CliError(
      `adb ${args.join(' ')} failed (exit ${status}):\n${(stderr || stdout).trim()}`,
      1,
    );
  }
  return {
    status,
    stdout,
    stderr,
    output: `${stdout}${stderr}`.trim(),
    error: result.error,
  };
}

function connectWireless(adb, wireless, log) {
  const result = runProcess(adb, ['connect', wireless], { allowFailure: true, timeout: 30000 });
  const output = result.output;
  if (result.error) {
    throw new CliError(`Unable to run adb connect: ${result.error.message}`, 1);
  }
  if (result.status !== 0 || /failed|unable|cannot|could not|refused/i.test(output)) {
    throw new CliError(
      [
        `Could not connect to ${wireless} over ADB: ${output || 'no response'}`,
        '  1. Enable Developer options → Wireless debugging on the XREAL Aura Compute Puck.',
        `  2. Pair first if needed: adb pair ${wireless}`,
        `  3. Re-run with --wireless <ip:port> using the Wireless debugging IP address and port.`,
      ].join('\n'),
      1,
    );
  }
  log(`✓ ${output || `Connected to ${wireless}`}`);
}

function listDevices(adb) {
  const result = runProcess(adb, ['devices', '-l'], { timeout: 30000 });
  const lines = result.stdout.split(/\r?\n/).slice(1);
  const devices = [];
  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('*')) continue;
    const parts = trimmed.split(/\s+/);
    if (parts.length < 2) continue;
    devices.push({ serial: parts[0], state: parts[1], details: parts.slice(2).join(' ') });
  }
  return devices;
}

function selectDevice(adb, opts, log) {
  const devices = listDevices(adb);
  let serial = opts.serial || opts.wireless || process.env.ANDROID_SERIAL || null;
  if (serial) {
    const found = devices.find((device) => device.serial === serial);
    if (!found) {
      const known = devices.map((device) => device.serial).join(', ') || 'none';
      throw new CliError(
        `Device "${serial}" is not connected (adb devices shows: ${known}).\n` +
          'Check the USB-C cable, authorize the RSA prompt on the Aura, or pass --wireless <ip:port> after enabling Wireless debugging.',
        1,
      );
    }
    if (found.state === 'unauthorized') {
      throw new CliError('Device is unauthorized. Accept the "Allow USB debugging" RSA prompt on the XREAL Aura and retry.', 1);
    }
    if (found.state !== 'device') {
      throw new CliError(`Device "${serial}" is ${found.state}. Reconnect/flip Wireless debugging and retry.`, 1);
    }
    return found;
  }

  const ready = devices.filter((device) => device.state === 'device');
  if (ready.length === 1) return ready[0];
  if (ready.length > 1) {
    throw new CliError(
      `Multiple Android devices connected: ${ready.map((device) => device.serial).join(', ')}. ` +
        'Select one with --serial <id> or --wireless <ip:port>.',
      1,
    );
  }
  const unauthorized = devices.find((device) => device.state === 'unauthorized');
  if (unauthorized) {
    throw new CliError('Device is unauthorized. Accept the "Allow USB debugging" RSA prompt on the XREAL Aura and retry.', 1);
  }
  throw new CliError(
    [
      'No Android device connected.',
      '  • Connect the XREAL Aura Compute Puck over USB-C and enable USB debugging, or',
      '  • Enable Wireless debugging and run: node scripts/sideload-aura.mjs --wireless <ip:port>',
      '  • Run `adb devices -l` to confirm the device is visible.',
    ].join('\n'),
    1,
  );
}

function checkAbi(adb, target, log) {
  const result = runProcess(adb, ['-s', target, 'shell', 'getprop', 'ro.product.cpu.abi']);
  let abi = result.stdout.trim();
  if (!abi) {
    const listResult = runProcess(adb, ['-s', target, 'shell', 'getprop', 'ro.product.cpu.abilist']);
    abi = listResult.stdout.trim();
  }
  const values = abi.split(/[,\s]+/).filter(Boolean);
  if (!values.includes('arm64-v8a')) {
    throw new CliError(
      `Target ABI is "${abi || 'unknown'}", but Blood Aura requires arm64-v8a (XREAL Aura Compute Puck).`,
      1,
    );
  }
  log(`✓ Device ABI: arm64-v8a${values.length > 1 ? ` (${values.join(', ')})` : ''}`);
}

function installApk(adb, target, apkPath, log) {
  if (!existsSync(apkPath)) {
    throw new CliError(
      `APK not found: ${apkPath}\nBuild it first: cd android && gradle :app:assembleDebug`,
      1,
    );
  }
  const status = apkStatus(apkPath);
  if (!status.valid) {
    throw new CliError(`APK at ${apkPath} is invalid (${status.note}).`, 1);
  }
  log(`→ Installing ${apkPath} (${formatBytes(status.size)}) ...`);
  const result = runProcess(adb, ['-s', target, 'install', '-r', apkPath], { timeout: 300000 });
  if (/Failure|INSTALL_FAILED|Error:/i.test(result.output)) {
    throw new CliError(`adb install failed:\n${result.output}`, 1);
  }
  log(`✓ Installed ${PACKAGE}`);
}

function grantPermissions(adb, target, log) {
  for (const permission of PERMISSIONS) {
    const result = runProcess(
      adb,
      ['-s', target, 'shell', 'pm', 'grant', PACKAGE, permission],
      { allowFailure: true, timeout: 30000 },
    );
    const output = result.output;
    if (result.status === 0 && !/Error|Exception|denied/i.test(output)) {
      log(`✓ Granted ${permission}`);
    } else {
      log(`! Could not grant ${permission}${output ? `: ${output.split(/\r?\n/)[0]}` : ''} (the app will request it at runtime)`);
    }
  }
}

function remoteRunAs(adb, target, command, options = {}) {
  return runProcess(
    adb,
    ['-s', target, 'shell', 'run-as', PACKAGE, 'sh', '-c', `'${command.replace(/'/g, `'\\''`)}'`],
    options,
  );
}

function pushModels(adb, target, modelsDir, log) {
  const plan = buildPushPlan(modelsDir);
  if (!plan.exists || !plan.isDirectory) {
    throw new CliError(
      `Models directory not found: ${plan.rootDir}\nRun: node scripts/setup-neutts.mjs --out ${plan.rootDir}`,
      1,
    );
  }
  if (plan.files.length === 0) {
    throw new CliError(
      `No model files found in ${plan.rootDir}.\nRun: node scripts/setup-neutts.mjs --out ${plan.rootDir}`,
      1,
    );
  }

  const runAsCheck = runProcess(
    adb,
    ['-s', target, 'shell', 'run-as', PACKAGE, 'id'],
    { allowFailure: true, timeout: 30000 },
  );
  if (runAsCheck.status !== 0 || /run-as:|not debuggable|unknown package/i.test(runAsCheck.output)) {
    throw new CliError(
      [
        `Cannot write to ${PACKAGE} internal storage: adb run-as failed.`,
        `  ${runAsCheck.output || 'run-as is only available for debuggable APKs.'}`,
        '  Install a debuggable build (cd android && gradle :app:assembleDebug),',
        '  or download the NeuTTS model on-device from Settings → Voice and account → Natural voice.',
      ].join('\n'),
      1,
    );
  }

  const dirs = plan.dirs;
  remoteRunAs(adb, target, `mkdir -p ${dirs.map(shellQuote).join(' ')}`, { timeout: 60000 });

  let pushed = 0;
  for (const file of plan.files) {
    const remotePath = `files/neutts/${file.remoteRelative}`;
    log(`→ Pushing ${file.remoteRelative} (${formatBytes(file.size)}) ...`);
    const data = readFileSync(file.source);
    remoteRunAs(adb, target, `cat > ${shellQuote(remotePath)}`, {
      input: data,
      timeout: 300000,
    });
    pushed += 1;
  }
  log(`✓ Pushed ${pushed} model file(s) (${formatBytes(plan.totalBytes)}) to ${PACKAGE} filesDir/neutts`);
}

function launchActivity(adb, target, log) {
  const result = runProcess(
    adb,
    ['-s', target, 'shell', 'am', 'start', '-n', ACTIVITY],
    { allowFailure: true, timeout: 60000 },
  );
  const output = result.output;
  if (result.error) {
    throw new CliError(`Failed to launch ${ACTIVITY}: ${result.error.message}`, 1);
  }
  if (result.status !== 0 || /^Error:|Exception|does not exist|unable to resolve/i.test(output)) {
    throw new CliError(`Failed to launch ${ACTIVITY}:\n${output}`, 1);
  }
  log(`✓ Launched ${ACTIVITY}`);
  if (output) log(`  ${output.split(/\r?\n/)[0]}`);
}

function streamLogs(adb, target) {
  console.log('Streaming filtered logcat (Ctrl+C to stop) ...');
  const args = ['-s', target, 'logcat', '-v', 'time', ...LOGCAT_FILTER];
  const result = spawnSync(adb, args, { stdio: 'inherit', env: process.env });
  if (result.error) {
    throw new CliError(`Failed to start logcat: ${result.error.message}`, 1);
  }
  return result.status ?? 0;
}

function runSideload(opts) {
  const adb = findAdb(process.env);
  if (!adb) {
    throw new CliError(
      [
        'adb not found.',
        '  Install Android SDK platform-tools and set ANDROID_HOME, or add adb to PATH:',
        '  "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platform-tools"',
      ].join('\n'),
      1,
    );
  }

  if (opts.wireless) {
    connectWireless(adb, opts.wireless, console.log);
  }
  const device = selectDevice(adb, opts, console.log);
  const target = device.serial;
  console.log(`✓ Target device: ${target}${device.details ? ` (${device.details})` : ''}`);

  checkAbi(adb, target, console.log);
  const { apkPath, modelsDir } = resolvePaths(opts);
  installApk(adb, target, apkPath, console.log);
  grantPermissions(adb, target, console.log);
  if (modelsDir) pushModels(adb, target, modelsDir, console.log);
  launchActivity(adb, target, console.log);
  if (opts.logs) streamLogs(adb, target);

  console.log('');
  console.log(`✓ Blood Aura sideload complete on ${target}`);
  return {
    ok: true,
    package: PACKAGE,
    activity: ACTIVITY,
    serial: target,
    apk: apkPath,
    pushModels: modelsDir ? resolve(modelsDir) : null,
    logs: opts.logs,
  };
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  if (opts.help) {
    printHelp();
    return 0;
  }

  if (opts.dryRun) {
    const plan = buildDryRunPlan(opts, process.env);
    if (opts.json) {
      process.stdout.write(`${JSON.stringify(plan, null, 2)}\n`);
    } else {
      dryRunText(plan, console.log);
    }
    return 0;
  }

  try {
    const summary = runSideload(opts);
    if (opts.json) process.stdout.write(`${JSON.stringify(summary, null, 2)}\n`);
    return 0;
  } catch (error) {
    if (opts.json) {
      process.stdout.write(`${JSON.stringify({ ok: false, error: error.message }, null, 2)}\n`);
    }
    throw error;
  }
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
