// Builds Aura Synth, the Blood XR 3D modular patch-cable spatial synthesizer, as a self-contained
// Blood workspace:
//   xr-engine/synth -> dist/aura-synth.wasm (wasm32-unknown-unknown), copied to site/xr/aura-synth.wasm.
// The root workspace.blood is left untouched; Aura Synth keeps its own workspace.blood and the
// build refreshes its engine/ copies from vendor/blood-xr/engine so paths resolve inside xr-engine/synth.
import { spawnSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, readFileSync, renameSync, rmSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

export const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
const BLOOD = process.env.BLOOD_BIN || join(homedir(), '.blood/bin/blood');
const SYNTH_SRC = join(root, 'xr-engine/synth');
const ENGINE_SRC = join(root, 'vendor/blood-xr/engine');
const ENGINE_DST = join(SYNTH_SRC, 'engine');
const ENGINE_PACKAGES = ['abi', 'geo', 'input', 'world'];

const TOOL_PATH = [
  '/usr/lib/llvm-19/bin',
  '/opt/homebrew/opt/lld/bin',
  '/opt/homebrew/opt/lld@22/bin',
  '/usr/local/opt/lld/bin',
  join(homedir(), '.blood/bin'),
  process.env.PATH ?? '',
].join(delimiter);

function env(extra = {}) {
  return { ...process.env, PATH: TOOL_PATH, NO_COLOR: '1', ...extra };
}

function run(command, args, options = {}) {
  const result = spawnSync(command, args, {
    cwd: options.cwd ?? root,
    env: env(options.env),
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  if (result.error) throw result.error;
  const text = `${result.stdout ?? ''}${result.stderr ?? ''}`.trim();
  if (result.status !== 0) {
    throw new Error(`${command} ${args.join(' ')} failed (${result.status}):\n${text}`);
  }
  return text;
}

/** Refreshes the engine packages Aura Synth depends on so its workspace resolves them locally. */
function syncEngine() {
  rmSync(ENGINE_DST, { recursive: true, force: true });
  mkdirSync(ENGINE_DST, { recursive: true });
  for (const pkg of ENGINE_PACKAGES) {
    cpSync(join(ENGINE_SRC, pkg), join(ENGINE_DST, pkg), {
      recursive: true,
      filter: (from) => !from.endsWith('.DS_Store') && !from.endsWith('_tests.blood'),
    });
  }
}

function sizeReport(label, file) {
  const bytes = statSync(file).size;
  const raw = readFileSync(file);
  const gzip = gzipSync(raw).length;
  const kb = (n) => `${(n / 1024).toFixed(1)} KB`;
  console.log(`${label}: ${file}`);
  console.log(`  uncompressed: ${bytes} bytes (${kb(bytes)})`);
  console.log(`  gzipped:      ${gzip} bytes (${kb(gzip)})`);
  return { bytes, gzip };
}

/** Compiles Aura Synth to dist/aura-synth.wasm and publishes it to site/xr/. */
export function buildSynth() {
  syncEngine();
  if (!existsSync(join(SYNTH_SRC, 'package.lock'))) {
    run(BLOOD, ['pkg', 'lock', '--offline'], { cwd: SYNTH_SRC });
  }
  const dist = join(root, 'dist');
  const siteXr = join(root, 'site/xr');
  mkdirSync(dist, { recursive: true });
  mkdirSync(siteXr, { recursive: true });
  const wasm = join(dist, 'aura-synth.wasm');
  const log = run(
    BLOOD,
    ['build', '.', '--target', 'wasm32-unknown-unknown', '--emit', 'cdylib', '-o', wasm],
    { cwd: SYNTH_SRC },
  );
  if (log) console.log(log);
  const sizes = sizeReport('Aura Synth XR wasm', wasm);
  const siteWasm = join(siteXr, 'aura-synth.wasm');
  const tmpWasm = `${siteWasm}.${process.pid}.tmp`;
  cpSync(wasm, tmpWasm);
  renameSync(tmpWasm, siteWasm);
  console.log(`Published ${siteWasm}`);
  return { wasm, siteWasm, ...sizes };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    buildSynth();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
