// Wave 13 — in-process performance regression gate tests.
//
// Verifies the exported runner covers all four real-engine hot paths with
// deterministic sample counts, formats a human-readable table, honours the
// --json / --strict / --help CLI flags, and detects synthetic SLA failures.
import test, { before } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readdirSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  DEFAULT_PERF_SLAS,
  PERF_GATE_CONSTANTS,
  assessWasmTiming,
  formatPerfReport,
  runPerfRegressionGate,
} from '../tools/perf-regression-gate.mjs';

const root = fileURLToPath(new URL('..', import.meta.url));
const toolPath = resolve(root, 'tools/perf-regression-gate.mjs');

let report = null;

before(async () => {
  report = await runPerfRegressionGate();
});

function getCase(result, id) {
  const match = result.cases.find((entry) => entry.id === id);
  assert.ok(match, `missing case ${id}`);
  return match;
}

test('default gate runs all four real-engine workloads and passes every SLA', () => {
  assert.equal(report.gate, 'blood-aura-perf-regression-gate');
  assert.equal(report.pass, true);
  assert.equal(report.summary.count, 4);
  assert.equal(report.summary.passed, 4);
  assert.equal(report.summary.failed, 0);
  assert.deepEqual(report.summary.failures, []);
  assert.deepEqual(
    report.cases.map((entry) => entry.id),
    ['protocol-commands', 'voice-parser', 'workspace-layout', 'wasm-steady-state'],
  );

  for (const entry of report.cases) {
    assert.equal(entry.pass, true, `${entry.id} should pass`);
    assert.equal(entry.error, undefined, `${entry.id} should not error`);
    assert.equal(entry.checks.sla, true, `${entry.id} SLA check`);
    assert.equal(entry.sla.passed, true, `${entry.id} SLA verdict`);
    assert.equal(entry.sla.metric, 'p99');
    assert.ok(entry.stats.count > 0, `${entry.id} should collect samples`);
    assert.ok(entry.stats.p50Us <= entry.stats.p95Us, `${entry.id} p50 <= p95`);
    assert.ok(entry.stats.p95Us <= entry.stats.p99Us, `${entry.id} p95 <= p99`);
    assert.ok(entry.stats.p99Us <= entry.stats.maxUs, `${entry.id} p99 <= max`);
    assert.ok(entry.stats.p99Us < entry.sla.limitUs, `${entry.id} p99 below SLA`);
  }
});

test('protocol command benchmark covers all 24 commands across 500 ops', () => {
  const commands = getCase(report, 'protocol-commands');
  assert.equal(commands.unit, 'ms');
  assert.equal(commands.workload.count, 500);
  assert.equal(commands.workload.commands, 24);
  assert.equal(commands.coverage.commands, 24);
  assert.equal(commands.coverage.allCommandsCovered, true);
  assert.equal(Object.keys(commands.coverage.opsByCommand).length, 24);
  for (const [name, count] of Object.entries(commands.coverage.opsByCommand)) {
    assert.ok(count > 0, `command ${name} should be exercised`);
  }
  assert.equal(commands.stats.count, 500);
  assert.equal(commands.sla.limitUs, DEFAULT_PERF_SLAS.commandP99Ms * 1000);
  assert.equal(commands.sla.limitMs ?? commands.sla.limit, DEFAULT_PERF_SLAS.commandP99Ms);
});

test('voice parser benchmark parses 500 prompts within its SLA', () => {
  const voice = getCase(report, 'voice-parser');
  assert.equal(voice.unit, 'ms');
  assert.equal(voice.workload.count, 500);
  assert.equal(voice.stats.count, 500);
  assert.ok(voice.coverage.totalToolCalls >= voice.coverage.prompts);
  assert.equal(voice.sla.limitUs, DEFAULT_PERF_SLAS.voiceP99Ms * 1000);
  assert.equal(voice.sla.limit, DEFAULT_PERF_SLAS.voiceP99Ms);
});

test('workspace benchmark arranges 12 floating panels across all 6 layouts for 200 ops', () => {
  const layout = getCase(report, 'workspace-layout');
  assert.equal(layout.unit, 'ms');
  assert.equal(layout.workload.count, 200);
  assert.equal(layout.workload.panels, 12);
  assert.equal(layout.workload.layouts, 6);
  assert.equal(layout.coverage.panels, 12);
  assert.equal(layout.coverage.layouts, 6);
  assert.equal(layout.coverage.allLayoutsCovered, true);
  assert.equal(Object.keys(layout.coverage.opsByLayout).length, 6);
  for (const [name, count] of Object.entries(layout.coverage.opsByLayout)) {
    assert.ok(count > 0, `layout ${name} should be exercised`);
  }
  assert.equal(layout.stats.count, 200);
  assert.equal(layout.sla.limitUs, DEFAULT_PERF_SLAS.layoutP99Ms * 1000);
  assert.equal(layout.sla.limit, DEFAULT_PERF_SLAS.layoutP99Ms);
});

test('WASM steady-state benchmark steps all 12 compiled binaries for 1000 frames each with +0 page growth', () => {
  const wasm = getCase(report, 'wasm-steady-state');
  const onDisk = readdirSync(resolve(root, 'site/xr'))
    .filter((entry) => entry.endsWith('.wasm'))
    .map((entry) => entry.replace(/\.wasm$/, ''))
    .sort();
  assert.equal(onDisk.length, 12);
  assert.equal(PERF_GATE_CONSTANTS.WASM_BINARY_COUNT, 12);
  assert.equal(wasm.unit, 'µs');
  assert.equal(wasm.workload.binaries, 12);
  assert.equal(wasm.workload.framesPerBinary, 1000);
  assert.equal(wasm.stats.count, 12 * 1000);
  assert.equal(wasm.binaries.length, 12);
  assert.deepEqual(
    wasm.binaries.map((entry) => entry.name),
    onDisk,
    'WASM benchmark should cover every compiled binary',
  );
  assert.equal(wasm.sla.limitUs, DEFAULT_PERF_SLAS.wasmP99Us);
  assert.equal(wasm.sla.limitUs, 6000);
  assert.equal(wasm.memory.zeroMemoryGrowth, true);
  assert.equal(wasm.memory.growthPages, 0);
  assert.equal(wasm.checks.sla, true);
  assert.equal(wasm.checks.zeroMemoryGrowth, true);
  assert.equal(wasm.checks.renders, true);

  for (const binary of wasm.binaries) {
    assert.equal(binary.pass, true, `${binary.name} should pass`);
    assert.equal(binary.stats.count, 1000, `${binary.name} should sample 1000 frames`);
    assert.equal(binary.checks.sla, true);
    assert.ok(binary.slowFrames.every(frame => frame.elapsedUs >= binary.sla.limitUs));
    assert.equal(binary.checks.zeroMemoryGrowth, true);
    assert.equal(binary.checks.renders, true);
    assert.equal(binary.memory.growthPages, 0, `${binary.name} grew memory`);
    assert.equal(binary.memory.afterWarmupPages, binary.memory.finalPages);
    assert.equal(binary.memory.zeroMemoryGrowth, true);
    assert.ok(binary.stats.p99Us < DEFAULT_PERF_SLAS.wasmP99Us, `${binary.name} p99 under SLA`);
  }
});

test('WASM p99 distinguishes isolated stalls from sustained misses and retains every slow frame', () => {
  const limit = DEFAULT_PERF_SLAS.wasmP99Us;
  const samples = Array(1000).fill(25);
  samples[9] = 27_603;
  const isolated = assessWasmTiming(samples, limit);
  assert.equal(isolated.stats.p99Us, 25);
  assert.equal(isolated.stats.maxUs, 27_603);
  assert.equal(isolated.sla.passed, true);
  assert.deepEqual(isolated.slowFrames, [{ frame: 10, elapsedUs: 27_603 }]);
  samples.fill(limit, 990);
  const sustained = assessWasmTiming(samples, limit);
  assert.equal(sustained.stats.p99Us, limit);
  assert.equal(sustained.sla.passed, false);
  assert.equal(sustained.slowFrames.length, 11);
  assert.deepEqual(sustained.slowFrames.at(-1), { frame: 1000, elapsedUs: limit });
});

test('formatPerfReport renders a human-readable table with percentiles, SLAs, memory and verdicts', () => {
  const text = formatPerfReport(report);
  assert.match(text, /# Blood Aura — Performance Regression Gate/);
  assert.match(
    text,
    /\| Case \| Workload \| Samples \| Mean \| p50 \| p95 \| p99 \| SLA \(p99\) \| Memory \| Verdict \|/,
  );
  assert.match(text, /Blood XR WASM steady-state per binary/);
  assert.match(text, /\| Binary \| Target \| Samples \| Mean \(µs\) \| p50 \(µs\) \| p95 \(µs\) \| p99 \(µs\) \| Max \(µs\) \| At or above limit \| Pages \| Growth \| Verdict \|/);
  assert.match(text, /Verdict: PASS — 4\/4 workloads within SLA with zero WASM page growth\./);

  for (const label of [
    'SpatialWorld.execute()',
    'parseVoicePrompt()',
    'Workspace re-arrangement',
    'Blood XR WASM steady-state',
  ]) {
    assert.ok(text.includes(`| ${label} |`), `table should include ${label}`);
  }
  for (const binary of getCase(report, 'wasm-steady-state').binaries) {
    assert.ok(text.includes(`| ${binary.name} |`), `binary table should include ${binary.name}`);
  }
  assert.ok(text.includes('| +0 |'), 'binary rows should report zero page growth');
  assert.ok(text.includes(`${DEFAULT_PERF_SLAS.wasmP99Us} µs`), 'WASM SLA should be shown in microseconds');
  assert.ok(text.includes(`${DEFAULT_PERF_SLAS.commandP99Ms} ms`), 'command SLA should be shown in milliseconds');
});

test('CLI --json --strict emits valid structured JSON and exits zero on pass', () => {
  const result = spawnSync(process.execPath, [toolPath, '--json', '--strict'], {
    cwd: root,
    encoding: 'utf8',
    env: { ...process.env, NO_COLOR: '1' },
  });
  assert.equal(result.status, 0, `CLI failed\n${result.stderr}\n${result.stdout}`);
  const parsed = JSON.parse(result.stdout);
  assert.equal(parsed.gate, 'blood-aura-perf-regression-gate');
  assert.equal(parsed.pass, true);
  assert.equal(parsed.summary.count, 4);
  assert.equal(parsed.summary.failed, 0);
  assert.equal(parsed.cases.length, 4);
  assert.equal(parsed.cases.find((entry) => entry.id === 'protocol-commands').coverage.allCommandsCovered, true);
  assert.equal(parsed.cases.find((entry) => entry.id === 'wasm-steady-state').binaries.length, 12);
  assert.equal(parsed.cases.find((entry) => entry.id === 'wasm-steady-state').memory.growthPages, 0);
});

test('CLI --help prints usage and flag documentation without running the gate', () => {
  const result = spawnSync(process.execPath, [toolPath, '--help'], {
    cwd: root,
    encoding: 'utf8',
  });
  assert.equal(result.status, 0, `--help should exit 0, stderr: ${result.stderr}`);
  assert.match(result.stdout, /Usage:/);
  assert.match(result.stdout, /--json/);
  assert.match(result.stdout, /--strict/);
  assert.match(result.stdout, /--help/);
  assert.match(result.stdout, /p99 < 4\.0 ms/);
  assert.match(result.stdout, /p99 < 6,000 µs/);
  assert.match(result.stdout, /1000 frames each/);
  assert.ok(!result.stdout.includes('| Case |'), '--help should not execute the benchmark report');
});

test('synthetic SLA failures mark the gate failed and render failure diagnostics', async () => {
  const synthetic = await runPerfRegressionGate({
    commandOps: 48,
    voicePrompts: 16,
    layoutOps: 12,
    wasmFrames: 3,
    warmup: { command: 0, voice: 0, layout: 0, wasm: 2 },
    slas: {
      commandP99Ms: 0.000001,
      voiceP99Ms: 0.000001,
      layoutP99Ms: 0.000001,
      wasmP99Us: 0.001,
    },
  });

  assert.equal(synthetic.pass, false);
  assert.equal(synthetic.summary.passed, 0);
  assert.equal(synthetic.summary.failed, 4);
  assert.ok(synthetic.summary.failures.length >= 4, 'should explain every SLA failure');

  for (const id of ['protocol-commands', 'voice-parser', 'workspace-layout', 'wasm-steady-state']) {
    const entry = getCase(synthetic, id);
    assert.equal(entry.pass, false, `${id} should fail synthetic SLA`);
    assert.equal(entry.sla.passed, false, `${id} SLA should be marked failed`);
    assert.equal(entry.checks.sla, false, `${id} checks.sla should be false`);
    assert.ok(
      synthetic.summary.failures.some((line) => line.includes(id)),
      `failure list should mention ${id}`,
    );
  }

  const wasm = getCase(synthetic, 'wasm-steady-state');
  assert.equal(wasm.binaries.length, 12);
  for (const binary of wasm.binaries) {
    assert.equal(binary.pass, false, `${binary.name} should fail synthetic SLA`);
    assert.equal(binary.checks.sla, false);
    assert.ok(binary.stats.p99Us >= binary.sla.limitUs);
  }

  const text = formatPerfReport(synthetic);
  assert.match(text, /Verdict: FAIL — 0\/4 workloads failed the performance regression gate\./);
  assert.match(text, /Failures:/);
  assert.match(text, /protocol-commands: p99 .* exceeds SLA/);
  assert.match(text, /wasm-steady-state: p99 .* exceeds SLA/);
});
