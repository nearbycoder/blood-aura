import { execFileSync } from 'node:child_process';
import { cpSync, existsSync, mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { homedir, tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const repo = fileURLToPath(new URL('..', import.meta.url));

// The real CLI refreshes the engine sources, replaces site/xr/host and writes to dist.
// Give each suite a clean workspace so parallel readers always see the committed site.
export function buildTestWorld(t, name, { allowPrebuilt = false } = {}) {
  const stage = name === 'xr';
  const file = stage ? 'blood-aura.wasm' : `aura-${name}.wasm`;
  const blood = process.env.BLOOD_BIN || join(homedir(), '.blood/bin/blood');
  if (allowPrebuilt && (process.env.CI || !existsSync(blood))) {
    const siteWasmPath = join(repo, 'site/xr', file);
    return { siteWasmPath, wasmBytes: readFileSync(siteWasmPath), hasBloodCompiler: false };
  }

  const root = mkdtempSync(join(tmpdir(), `test-aura-${name}-`));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const copy = path => cpSync(join(repo, path), join(root, path), {
    recursive: true, filter: from => basename(from) !== '.blood',
  });
  const script = `tools/build-${name}.mjs`;
  for (const path of [script, 'tools/xr-size.mjs', 'tools/blood-workspace.mjs', 'workspace.blood', 'package.lock', 'vendor/blood-xr/engine']) {
    copy(path);
  }
  if (stage) copy('vendor/blood-xr/host');
  const source = stage ? 'xr-engine' : `xr-engine/${name}`;
  // Builders populate their own engine/ directories. Don't seed them from previous builds.
  for (const entry of readdirSync(join(repo, source), { withFileTypes: true })) {
    if (entry.isFile()) copy(join(source, entry.name));
  }

  const buildOutput = execFileSync(process.execPath, [join(root, script)], {
    cwd: root, encoding: 'utf8', env: { ...process.env, NO_COLOR: '1' },
  });
  const wasmPath = join(root, 'dist', file);
  const siteWasmPath = join(root, 'site/xr', file);
  return {
    root, buildOutput, wasmPath, siteWasmPath, hasBloodCompiler: true,
    wasmBytes: readFileSync(siteWasmPath),
  };
}
