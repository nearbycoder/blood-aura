#!/usr/bin/env node
// Builds every Blood XR world as a native Android library, so the app can run and draw it.
//
//   node tools/android-worlds.mjs                 all worlds, both architectures
//   node tools/android-worlds.mjs --only aura-zen one world
//   node tools/android-worlds.mjs --desktop DIR   for this Linux computer instead, to preview or debug
//   node tools/android-worlds.mjs --check         says whether the checked-in libraries match the sources
//
// arm64-v8a is what glasses and phones run and ships in every build. x86_64 is for the emulator and
// goes into debug builds only. The libraries are checked in, like site/xr/*.wasm, because neither CI
// nor most contributors have the Blood compiler. native-bloodxr/worlds.lock.json records which sources
// they came from.
//
// Needs the Blood compiler and an Android NDK (ANDROID_NDK_HOME, r27 or newer).
import { spawn } from 'node:child_process';
import { createHash } from 'node:crypto';
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { delimiter, dirname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { BLOOD_VERSION, stageBloodWorkspace } from './blood-workspace.mjs';

export const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const ENGINE = 'vendor/blood-xr/engine';
const MODULE = 'android/native-bloodxr';
const LOCK = join(MODULE, 'worlds.lock.json');
const MIN_SDK = 28;
const BLOOD = process.env.BLOOD_BIN || join(homedir(), '.blood/bin/blood');
/** Keeps what the compiler remembers in the throwaway workspace. It would otherwise stay among the person's caches. */
const HERE = ['--db', '.blood', '--frozen'];

/** Every world in this repository: its id, and the folder of its package. */
export const WORLDS = [
  { id: 'blood-aura', source: 'xr-engine' },
  { id: 'aura-pulse', source: 'xr-engine/pulse' },
  { id: 'aura-cinema', source: 'xr-engine/cinema' },
  { id: 'aura-zen', source: 'xr-engine/zen' },
  { id: 'aura-solar', source: 'xr-engine/solar' },
  { id: 'aura-beats', source: 'xr-engine/beats' },
  { id: 'aura-whiteboard', source: 'xr-engine/whiteboard' },
  { id: 'aura-tabletop', source: 'xr-engine/tabletop' },
  { id: 'aura-cyberdeck', source: 'xr-engine/cyberdeck' },
  { id: 'aura-earth', source: 'xr-engine/earth' },
  { id: 'aura-synth', source: 'xr-engine/synth' },
  { id: 'aura-studio3d', source: 'xr-engine/studio3d' },
];

// Blood has no x86_64 Android target. Its Linux output only calls plain libc, so the same code
// compiled for Android instead is right for the emulator.
export const ABIS = {
  'arm64-v8a': { target: 'android-arm64', triple: 'aarch64-linux-android', sourceSet: 'main' },
  x86_64: { target: 'linux-x64', triple: 'x86_64-linux-android', sourceSet: 'debug' },
};

export const libraryName = (id) => `libworld_${id.replaceAll('-', '_')}.so`;
export const libraryPath = (id, abi) => join(MODULE, 'src', ABIS[abi].sourceSet, 'jniLibs', abi, libraryName(id));

const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

/** The package's own Blood files. The root world's folder also holds the other worlds, which aren't its own. */
function sourceFiles(root, folder) {
  return readdirSync(join(root, folder), { withFileTypes: true })
    .filter((entry) => entry.isFile() && entry.name.endsWith('.blood'))
    .filter((entry) => !entry.name.endsWith('_tests.blood') && entry.name !== 'workspace.blood')
    .map((entry) => join(folder, entry.name));
}

function engineFiles(root) {
  return readdirSync(join(root, ENGINE), { recursive: true })
    .map((name) => join(ENGINE, name))
    .filter((name) => name.endsWith('.blood') && !name.endsWith('_tests.blood') && statSync(join(root, name)).isFile());
}

function hashSources(hash, root, names) {
  const files = names.map((name) => name.split(sep).join('/')).sort();
  for (const name of files) hash.update(`${name}\0${sha256(readFileSync(join(root, name)))}\n`);
  return hash;
}

/** Every native world uses the same compiler, locked packages and engine. */
function engineHash(root) {
  return hashSources(createHash('sha256'), root, ['workspace.blood', 'package.lock', ...engineFiles(root)]);
}

export function sourceHash(root, world, engine = engineHash(root)) {
  return hashSources(engine.copy(), root, sourceFiles(root, world.source)).digest('hex');
}

export function readLock(root = ROOT) {
  const path = join(root, LOCK);
  return existsSync(path) ? JSON.parse(readFileSync(path, 'utf8')) : { worlds: {} };
}

/** What is wrong with the checked-in libraries, one sentence each. */
export function check(root = ROOT) {
  const lock = readLock(root);
  const problems = [];
  const engine = engineHash(root);
  for (const world of WORLDS) {
    const entry = lock.worlds[world.id];
    if (!entry) {
      problems.push(`${world.id} has not been built for Android.`);
      continue;
    }
    if (entry.source !== sourceHash(root, world, engine)) problems.push(`${world.id} has changed since its Android libraries were built.`);
    for (const abi of Object.keys(ABIS)) {
      const path = libraryPath(world.id, abi);
      if (!existsSync(join(root, path))) problems.push(`${path} is missing.`);
      else if (sha256(readFileSync(join(root, path))) !== entry.libraries[abi]) problems.push(`${path} is not the one that was built.`);
    }
  }
  return problems;
}

function run(command, args, options = {}) {
  return new Promise((done, failed) => {
    const child = spawn(command, args, { stdio: ['ignore', 'pipe', 'pipe'], ...options });
    let said = '';
    child.stdout.on('data', (text) => { said += text; });
    child.stderr.on('data', (text) => { said += text; });
    child.on('error', failed);
    child.on('close', (code) => (code === 0 ? done(said) : failed(new Error(`${command} ${args.join(' ')} failed (${code}):\n${said}`))));
  });
}

function toolchain() {
  const ndk = process.env.ANDROID_NDK_HOME;
  const prebuilt = ndk && join(ndk, 'toolchains/llvm/prebuilt');
  if (!prebuilt || !existsSync(prebuilt)) throw new Error('Set ANDROID_NDK_HOME to an Android NDK, r27 or newer.');
  return join(prebuilt, readdirSync(prebuilt)[0], 'bin');
}

/** A throwaway workspace with the engine and one world, so nothing is written into the sources. */
function stage(world) {
  const at = mkdtempSync(join(tmpdir(), `${world.id}-`));
  for (const name of [...engineFiles(ROOT), ...sourceFiles(ROOT, world.source)]) {
    const to = join(at, name.startsWith(ENGINE) ? name : join('world', relative(world.source, name)));
    mkdirSync(dirname(to), { recursive: true });
    cpSync(join(ROOT, name), to);
  }
  // Some worlds look for the engine in their own folder and some in vendor/. Here it is in one place.
  const manifest = join(at, 'world/package.blood');
  const text = readFileSync(manifest, 'utf8');
  writeFileSync(manifest, text.replace(/path: "[^"]*engine\/(\w+)"/g, `path: "../${ENGINE}/$1"`));
  stageBloodWorkspace(at, 'world');
  return at;
}

async function build(world, bin) {
  const env = {
    ...process.env,
    NO_COLOR: '1',
    PATH: [bin, process.env.PATH ?? ''].join(delimiter),
    BLOOD_CC: join(ROOT, 'tools/android-cc.sh'),
    BXR_NDK_CLANG: join(bin, 'clang'),
  };
  const at = stage(world);
  const libraries = {};
  try {
    for (const [abi, { target, triple }] of Object.entries(ABIS)) {
      const out = join(at, libraryName(world.id));
      await run(BLOOD, ['build', 'world', '--target', target, '--emit', 'cdylib', ...HERE, '-o', out], {
        cwd: at, env: { ...env, AURA_ANDROID_TRIPLE: `${triple}${MIN_SDK}` },
      });
      await run(join(bin, 'llvm-strip'), ['--strip-unneeded', out]);
      const to = join(ROOT, libraryPath(world.id, abi));
      mkdirSync(dirname(to), { recursive: true });
      cpSync(out, to);
      libraries[abi] = sha256(readFileSync(to));
      console.log(`${libraryPath(world.id, abi)}  ${(statSync(to).size / 1024).toFixed(0)} KB`);
    }
  } finally {
    rmSync(at, { recursive: true, force: true });
  }
  return { source: sourceHash(ROOT, world), libraries };
}

/** Builds worlds that run on this computer, into `folder`. Nothing in the repository changes. */
async function buildForDesktop(worlds, folder) {
  mkdirSync(folder, { recursive: true });
  await inTurn(worlds, async (world) => {
    const at = stage(world);
    try {
      await run(BLOOD, ['build', 'world', '--target', 'linux-x64', '--emit', 'cdylib', ...HERE, '-o', join(folder, libraryName(world.id))], { cwd: at });
    } finally {
      rmSync(at, { recursive: true, force: true });
    }
  });
}

/** Three at a time: each build already uses several cores. */
async function inTurn(items, work) {
  const queue = [...items];
  await Promise.all(Array.from({ length: 3 }, async () => {
    for (let item = queue.shift(); item; item = queue.shift()) await work(item);
  }));
}

async function main(args) {
  if (args.includes('--check')) {
    const problems = check();
    for (const problem of problems) console.error(problem);
    if (problems.length > 0) console.error('Run: node tools/android-worlds.mjs');
    else console.log(`All ${WORLDS.length} worlds match their sources.`);
    process.exitCode = problems.length > 0 ? 1 : 0;
    return;
  }
  const only = args.includes('--only') ? args[args.indexOf('--only') + 1].split(',') : null;
  const wanted = WORLDS.filter((world) => !only || only.includes(world.id));
  if (wanted.length === 0) throw new Error(`No such world. There are: ${WORLDS.map((world) => world.id).join(', ')}`);
  const version = await run(BLOOD, ['--version'], { cwd: ROOT });
  if (version.match(/^blood (\S+)/m)?.[1] !== BLOOD_VERSION) {
    throw new Error(`Expected Blood ${BLOOD_VERSION} from workspace.blood, got ${version.trim()}`);
  }
  if (args.includes('--desktop')) {
    await buildForDesktop(wanted, resolve(args[args.indexOf('--desktop') + 1] ?? 'dist/worlds'));
    return;
  }
  const bin = toolchain();
  const lock = readLock();
  await inTurn(wanted, async (world) => { lock.worlds[world.id] = await build(world, bin); });
  const worlds = Object.fromEntries(WORLDS.filter(({ id }) => lock.worlds[id]).map(({ id }) => [id, lock.worlds[id]]));
  writeFileSync(join(ROOT, LOCK), `${JSON.stringify({ worlds }, null, 2)}\n`);
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
