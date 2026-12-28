// Builds Blood Aura's Blood XR stage:
//   xr-engine/ -> dist/blood-aura.wasm (wasm32-unknown-unknown), copied with the Blood XR host
//   JS modules into site/xr/ (only site/xr/ is touched inside site/).
//   --android also cross-compiles dist/libblood_aura_xr.so (android-arm64) when ANDROID_NDK_HOME is set.
import { spawnSync } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { delimiter, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gzipSync } from 'node:zlib';

export const root = resolve(fileURLToPath(new URL('..', import.meta.url)));
const BLOOD = process.env.BLOOD_BIN || join(homedir(), '.blood/bin/blood');
const HOST_SRC = join(root, 'vendor/blood-xr/host');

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
    cwd: root,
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

/** Blood workspaces pin their `math` dependency in package.lock at the workspace root. */
function ensureLock() {
  if (!existsSync(join(root, 'package.lock'))) {
    run(BLOOD, ['pkg', 'lock']);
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

/** Compiles xr-engine to dist/blood-aura.wasm and publishes it to site/xr/. */
export function buildWasm() {
  ensureLock();
  const dist = join(root, 'dist');
  const siteXr = join(root, 'site/xr');
  mkdirSync(dist, { recursive: true });
  mkdirSync(siteXr, { recursive: true });
  const wasm = join(dist, 'blood-aura.wasm');
  console.log(run(BLOOD, ['build', 'xr-engine', '--target', 'wasm32-unknown-unknown', '--emit', 'cdylib', '-o', wasm]));
  const sizes = sizeReport('Blood Aura XR wasm', wasm);
  const siteWasm = join(siteXr, 'blood-aura.wasm');
  cpSync(wasm, siteWasm);
  // The host resolves the headset menu relative to xr/host/menu.js. It isn't a playable world.
  const menu = join(dist, 'menu.wasm');
  console.log(run(BLOOD, ['build', 'vendor/blood-xr/engine/menu', '--target', 'wasm32-unknown-unknown', '--emit', 'cdylib', '-o', menu]));
  mkdirSync(join(siteXr, 'dist'), { recursive: true });
  cpSync(menu, join(siteXr, 'dist/menu.wasm'));
  const hostOut = join(siteXr, 'host');
  rmSync(hostOut, { recursive: true, force: true });
  mkdirSync(hostOut, { recursive: true });
  cpSync(HOST_SRC, hostOut, {
    recursive: true,
    filter: (from) => !from.endsWith('.test.mjs') && !from.endsWith('.DS_Store'),
  });
  console.log(`Published ${siteWasm} and Blood XR host modules to ${hostOut}`);
  return { wasm, siteWasm, hostOut, ...sizes };
}

/** Cross-compiles xr-engine for XREAL Aura (Android arm64) using the NDK when available. */
export function buildAndroid() {
  ensureLock();
  const ndk = process.env.ANDROID_NDK_HOME;
  if (!ndk || !existsSync(ndk)) {
    console.log('Skipping Android build: ANDROID_NDK_HOME is not set.');
    return null;
  }
  const prebuilt = join(ndk, 'toolchains/llvm/prebuilt');
  const platforms = existsSync(prebuilt) ? readdirSync(prebuilt) : [];
  if (!platforms.length) throw new Error(`No LLVM toolchain under ${prebuilt}`);
  const clang = join(prebuilt, platforms[0], 'bin/clang');
  const dist = join(root, 'dist');
  mkdirSync(dist, { recursive: true });
  const library = join(dist, 'libblood_aura_xr.so');
  console.log(run(BLOOD, ['build', 'xr-engine', '--target', 'android-arm64', '--emit', 'cdylib', '-o', library], {
    env: {
      BLOOD_CC: join(root, 'vendor/blood-xr/native/cc-android.sh'),
      BXR_NDK_CLANG: clang,
    },
  }));
  const sizes = sizeReport('Blood Aura XR Android arm64', library);
  console.log('The app has its own build of every world: see tools/android-worlds.mjs.');
  return { library, ...sizes };
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try {
    buildWasm();
    if (process.argv.includes('--android')) buildAndroid();
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
}
