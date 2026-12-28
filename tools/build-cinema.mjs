// Builds the standalone Blood Aura IMAX Cinema stage (Blood XR 0.0.25):
//   xr-engine/cinema/ -> dist/aura-cinema.wasm (wasm32-unknown-unknown), copied to site/xr/aura-cinema.wasm.
//
// Blood only admits workspace members inside a workspace's own root, and the shared repo
// workspace.blood must not be modified. So this script stages a temporary workspace whose root is the
// common ancestor of xr-engine/cinema and vendor/blood-xr/engine/*, keeping the package's
// ../../vendor/blood-xr/engine/* dependency paths intact.
import { spawnSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

export const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
const BLOOD = process.env.BLOOD_BIN || join(homedir(), '.blood/bin/blood');
const ENGINE_SRC = join(root, 'vendor/blood-xr/engine');
const PACKAGE_SRC = join(root, 'xr-engine/cinema');

const TOOL_PATH = [
  '/usr/lib/llvm-19/bin',
  '/opt/homebrew/opt/lld/bin',
  '/opt/homebrew/opt/lld@22/bin',
  '/usr/local/opt/lld/bin',
  join(homedir(), '.blood/bin'),
  process.env.PATH ?? '',
].join(delimiter);

function run(command, args, cwd) {
  const result = spawnSync(command, args, {
    cwd,
    env: { ...process.env, PATH: TOOL_PATH, NO_COLOR: '1' },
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

/** Stages a throwaway workspace holding the engine and the cinema package at the same relative paths. */
function stageWorkspace() {
  const at = mkdtempSync(join(tmpdir(), 'aura-cinema-'));
  const skip = (from) => from.includes('/.blood') || from.endsWith('.DS_Store');
  mkdirSync(join(at, 'vendor/blood-xr'), { recursive: true });
  mkdirSync(join(at, 'xr-engine'), { recursive: true });
  cpSync(ENGINE_SRC, join(at, 'vendor/blood-xr/engine'), { recursive: true, filter: (from) => !skip(from) });
  cpSync(PACKAGE_SRC, join(at, 'xr-engine/cinema'), {
    recursive: true,
    filter: (from) => !skip(from) && !from.includes('/.workspace') && !from.endsWith('package.lock'),
  });
  writeFileSync(join(at, 'workspace.blood'), [
    'Workspace {',
    '    members: ["vendor/blood-xr/engine/*", "xr-engine/cinema"]',
    '    toolchain: "0.0.25"',
    '}',
    '',
  ].join('\n'));
  const lock = join(root, 'package.lock');
  if (existsSync(lock)) cpSync(lock, join(at, 'package.lock'));
  else run(BLOOD, ['pkg', 'lock'], at);
  return at;
}

/** Compiles xr-engine/cinema to dist/aura-cinema.wasm and publishes site/xr/aura-cinema.wasm. */
export function buildCinema() {
  const dist = join(root, 'dist');
  const siteXr = join(root, 'site/xr');
  mkdirSync(dist, { recursive: true });
  mkdirSync(siteXr, { recursive: true });
  const wasm = join(dist, 'aura-cinema.wasm');
  const siteWasm = join(siteXr, 'aura-cinema.wasm');
  const staged = stageWorkspace();
  try {
    console.log(run(BLOOD, ['build', 'xr-engine/cinema', '--target', 'wasm32-unknown-unknown', '--emit', 'cdylib', '--db', '.blood', '-o', wasm], staged));
  } finally {
    rmSync(staged, { recursive: true, force: true });
  }
  const sizes = sizeReport('Blood Aura Cinema wasm', wasm);
  cpSync(wasm, siteWasm);
  console.log(`Published ${siteWasm}`);
  return { wasm, siteWasm, ...sizes };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    buildCinema();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
