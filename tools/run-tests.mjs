// Keep tests that assert wall-clock limits out of the parallel worker pool.
import { spawnSync } from 'node:child_process';
import { readdirSync } from 'node:fs';
import { availableParallelism } from 'node:os';

const compilerFree = process.argv.includes('--ci');
const sourceBuilds = new Set([
  'xr-engine', 'aura-beats', 'aura-cinema', 'aura-cyberdeck', 'aura-pulse', 'aura-solar',
  'aura-tabletop', 'aura-whiteboard', 'aura-zen',
]);
const timed = new Set([
  'bench-all-xr', 'perf-regression-gate', 'release-preflight',
  // These suites also time real work, including the five-second soak limit,
  // individual frames, cold vs cached loads, pane sorting and stereo culling.
  'wasm-soak-stress', 'live-wasm-runner', 'wasm-worker-pool', 'cpp-glass-sorter', 'cpp-simd-culler',
]);
const benchmarks = [];
const tests = [];
for (const file of readdirSync('tests').sort()) {
  if (!file.endsWith('.test.mjs')) continue;
  const name = file.slice(0, -'.test.mjs'.length);
  if (compilerFree && sourceBuilds.has(name)) continue;
  (timed.has(name) ? benchmarks : tests).push('tests/' + file);
}

function run(files, concurrency) {
  const result = spawnSync(process.execPath, ['--test', '--test-concurrency=' + concurrency, ...files], { stdio: 'inherit' });
  if (result.error) throw result.error;
  if (result.status !== 0) process.exitCode = result.status ?? 1;
}

run(benchmarks, 1);
run(tests, Math.min(6, availableParallelism()));
