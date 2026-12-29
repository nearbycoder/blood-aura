#!/usr/bin/env node
// Blood Aura — Release Readiness Preflight Runner (zero dependencies).
//
// Runs every release gate programmatically in-process:
//   1. Site Verification            (tools/verify-site.mjs)
//   2. Lighthouse Budget Gate       (tools/lighthouse-budget.mjs, score >= 95)
//   3. Security & Supply-Chain      (tools/security-audit-cli.mjs, Grade A+ / ok)
//   4. Repo Manifest Freshness      (tools/generate-site-manifest.mjs, >= 12 WASM worlds)
//   5. Bundle Size Budget Gate      (tools/bundle-size-analyzer.mjs)
//   6. Performance Regression Gate  (tools/perf-regression-gate.mjs, skipped with --fast)
//   7. All-12-WASM Benchmark Gate   (tools/bench-all-xr.mjs, skipped with --fast)
//
// Usage:
//   node scripts/release-preflight.mjs [--json] [--fast]
//   node scripts/release-preflight.mjs --help
//
// Exports:
//   runReleasePreflight({ root, runBench, runPerf }) -> {
//     ok, passedCount, totalCount, durationMs,
//     gates: [{ id, label, ok, summary, durationMs }]
//   }
//   formatPreflightReport(result) -> string

import { readFileSync } from 'node:fs';
import { performance } from 'node:perf_hooks';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { REPO_ROOT } from '../tools/verify-site.mjs';
import { verifySite } from '../tools/verify-site.mjs';
import { auditSiteBudgets } from '../tools/lighthouse-budget.mjs';
import { runSecurityAudit } from '../tools/security-audit-cli.mjs';
import { checkSiteStats } from '../tools/generate-site-manifest.mjs';
import { analyzeSiteBundles } from '../tools/bundle-size-analyzer.mjs';
import { runPerfRegressionGate } from '../tools/perf-regression-gate.mjs';
import { benchAllXr } from '../tools/bench-all-xr.mjs';
import { DEFAULT_FRAMES } from '../tools/benchmark-stats.mjs';

const SITE_BUDGET_MIN_SCORE = 95;
const MIN_WASM_WORLDS = 12;
const EXPECTED_COMMANDS = 24;
const EXPECTED_MODES = 5;
const EXPECTED_ANDROID_MODULES = 8;
const { version: RELEASE_VERSION } = JSON.parse(readFileSync(join(REPO_ROOT, 'package.json'), 'utf8'));

const formatMs = (ms) => `${ms.toFixed(0)}ms`;

async function runGate(id, label, fn) {
  const started = performance.now();
  try {
    const { ok, summary } = await fn();
    return {
      id,
      label,
      ok: Boolean(ok),
      summary: String(summary ?? ''),
      durationMs: performance.now() - started,
    };
  } catch (error) {
    return {
      id,
      label,
      ok: false,
      summary: `error: ${error?.message || String(error)}`,
      durationMs: performance.now() - started,
    };
  }
}

/**
 * Run all release readiness gates in-process.
 *
 * @param {{ root?: string, runBench?: boolean, runPerf?: boolean }} [options]
 */
export async function runReleasePreflight({
  root = REPO_ROOT,
  runBench = true,
  runPerf = runBench,
} = {}) {
  const rootDir = resolve(root);
  const started = performance.now();
  const gates = [];

  // 1. Site Verification
  gates.push(
    await runGate('site-verify', 'Site Verification', async () => {
      const result = await verifySite({ root: rootDir, quiet: true });
      const failed = result.errors?.length ?? 0;
      return {
        ok: result.ok,
        summary: result.ok
          ? `${result.total} checks passed`
          : `${failed} of ${result.total} checks failed${failed && result.errors?.[0] ? ` — ${result.errors[0].label}` : ''}`,
      };
    }),
  );

  // 2. Lighthouse Performance / Accessibility / Best-Practices Budget Gate
  gates.push(
    await runGate('lighthouse-budget', 'Lighthouse Budget Gate', async () => {
      const result = auditSiteBudgets({ siteDir: join(rootDir, 'site') });
      const ok = Boolean(result.ok) && result.score >= SITE_BUDGET_MIN_SCORE;
      const cats = result.categories || {};
      const perf = cats.performance?.score ?? '?';
      const a11y = cats.accessibility?.score ?? '?';
      const bp = cats.bestPractices?.score ?? '?';
      return {
        ok,
        summary: `score ${result.score}/100 (perf ${perf} · a11y ${a11y} · best-practices ${bp})${ok ? '' : ` — requires >= ${SITE_BUDGET_MIN_SCORE}`}`,
      };
    }),
  );

  // 3. Security & Supply-Chain Audit
  gates.push(
    await runGate('security-audit', 'Security & Supply-Chain Audit', async () => {
      const result = runSecurityAudit({ root: rootDir });
      const ok = Boolean(result.ok) && result.grade === 'A+';
      const passed = result.summary?.passed ?? result.summary?.passedChecks ?? 0;
      const total = result.summary?.total ?? result.summary?.totalChecks ?? result.checks?.length ?? 0;
      return {
        ok,
        summary: `grade ${result.grade} · ${result.score}/100 · ${passed}/${total} checks${ok ? '' : ' — requires Grade A+ / ok'}`,
      };
    }),
  );

  // 4. Repo Manifest Freshness
  gates.push(
    await runGate('manifest-freshness', 'Repo Manifest Freshness', async () => {
      const { ok: fresh, stats, reason } = checkSiteStats({ root: rootDir });
      if (!fresh) return { ok: false, summary: reason };
      const problems = [];
      if (stats.wasmWorldsCount < MIN_WASM_WORLDS) {
        problems.push(`WASM worlds ${stats.wasmWorldsCount} (requires >= ${MIN_WASM_WORLDS})`);
      }
      if (stats.commandsCount !== EXPECTED_COMMANDS) {
        problems.push(`commands ${stats.commandsCount}/${EXPECTED_COMMANDS}`);
      }
      if (stats.modesCount !== EXPECTED_MODES) {
        problems.push(`modes ${stats.modesCount}/${EXPECTED_MODES}`);
      }
      if (stats.androidModules !== EXPECTED_ANDROID_MODULES) {
        problems.push(`Android modules ${stats.androidModules}/${EXPECTED_ANDROID_MODULES}`);
      }
      const ok = problems.length === 0;
      return {
        ok,
        summary: ok
          ? `${stats.wasmWorldsCount} WASM worlds · ${stats.commandsCount} commands · ${stats.modesCount} modes · ${stats.androidModules} Android modules`
          : `mismatch: ${problems.join(', ')}`,
      };
    }),
  );

  // 5. Bundle Size Budget Gate
  gates.push(
    await runGate('bundle-size', 'Bundle Size Budget Gate', async () => {
      const report = analyzeSiteBundles({ root: rootDir });
      const total = report.checks?.length ?? 0;
      const passed = report.checks?.filter((check) => check.ok).length ?? 0;
      const ok = Boolean(report.ok) && total > 0;
      const gzipKb = ((report.totals?.gzipBytes ?? 0) / 1000).toFixed(1);
      const failure = report.failures?.[0]?.message;
      return {
        ok,
        summary: `${passed}/${total} gzip budget checks passed · ${report.wasmCount} WASM worlds · ${gzipKb} KB text/WASM gzip${ok ? '' : ` — ${failure || 'budget check failed'}`}`,
      };
    }),
  );

  // 6. Performance Regression Gate (optional via --fast)
  if (runPerf) {
    gates.push(
      await runGate('perf-regression', 'Performance Regression Gate', async () => {
        const report = await runPerfRegressionGate({ root: rootDir });
        const count = report.summary?.count ?? 0;
        const passed = report.summary?.passed ?? 0;
        const wasmBinaries = report.workload?.wasmBinaries ?? 0;
        const ok =
          Boolean(report.pass) &&
          count > 0 &&
          passed === count &&
          wasmBinaries >= MIN_WASM_WORLDS;
        // A slow workload must not hide a second failure in a damaged release binary.
        const failure = report.summary.failures.join(' · ');
        const growth = report.cases.find(entry => entry.id === 'wasm-steady-state')?.memory?.zeroMemoryGrowth
          ? ' (+0 page growth)' : '';
        return {
          ok,
          summary: `${passed}/${count} workloads within p99 SLA · ${wasmBinaries} WASM worlds${growth}${ok ? '' : ` — ${failure || `requires >= ${MIN_WASM_WORLDS} WASM worlds`}`}`,
        };
      }),
    );
  }

  // 7. Optional All-12-WASM Benchmark Gate
  if (runBench) {
    gates.push(
      await runGate('wasm-bench', 'All-12-WASM Benchmark Gate', async () => {
        const report = await benchAllXr({ root: rootDir });
        const count = report.summary?.count ?? 0;
        const passed = report.summary?.passed ?? 0;
        const ok =
          Boolean(report.pass) &&
          count >= MIN_WASM_WORLDS &&
          passed === count;
        const worst = report.summary?.worstP99;
        const worstText = worst ? ` · worst p99 ${worst.name} ${Math.round(worst.p99Us)}µs (${worst.budgetPct}%)` : '';
        const reason = report.binaries
          .filter(binary => !binary.pass)
          .map(binary => {
            const why = binary.error || Object.keys(binary.checks).filter(key => !binary.checks[key]).join(', ');
            return `${binary.name} failed ${why}`;
          })
          .join(' · ') || `requires >= ${MIN_WASM_WORLDS} WASM worlds`;
        return {
          ok,
          summary: `${passed}/${count} binaries within budget · ${report.workload.frames} frames each${worstText}${ok ? '' : ` — ${reason}`}`,
        };
      }),
    );
  }

  const passedCount = gates.filter((gate) => gate.ok).length;
  const totalCount = gates.length;
  return {
    ok: passedCount === totalCount,
    passedCount,
    totalCount,
    durationMs: performance.now() - started,
    gates,
  };
}

/**
 * Format a crisp human-readable preflight report table + verdict.
 *
 * @param {{ ok: boolean, passedCount: number, totalCount: number, durationMs: number, gates: Array<{ id: string, label: string, ok: boolean, summary: string, durationMs: number }> }} result
 */
export function formatPreflightReport(result) {
  const gates = Array.isArray(result.gates) ? result.gates : [];
  const labelWidth = Math.max(6, ...gates.map((gate) => gate.label.length));
  const lines = [];
  lines.push(`Blood Aura — v${RELEASE_VERSION} Release Readiness Preflight`);
  lines.push('===============================================');
  lines.push('');
  lines.push(
    `${'Gate'.padEnd(labelWidth)}  ${'Status'.padEnd(6)}  ${'Time'.padStart(7)}  Summary`,
  );
  lines.push(
    `${'-'.repeat(labelWidth)}  ${'-'.repeat(6)}  ${'-'.repeat(7)}  ${'-'.repeat(30)}`,
  );
  for (const gate of gates) {
    lines.push(
      `${gate.label.padEnd(labelWidth)}  ${(gate.ok ? 'PASS' : 'FAIL').padEnd(6)}  ${formatMs(gate.durationMs || 0).padStart(7)}  ${gate.summary}`,
    );
  }
  lines.push('');
  lines.push(
    `Gates: ${result.passedCount}/${result.totalCount} passed · total time ${formatMs(result.durationMs || 0)}`,
  );
  lines.push(
    result.ok
      ? `Verdict: READY FOR V${RELEASE_VERSION} RELEASE`
      : `Verdict: BLOCKED — resolve failing gates before tagging v${RELEASE_VERSION}`,
  );
  return lines.join('\n');
}

const HELP = `Blood Aura — v${RELEASE_VERSION} Release Readiness Preflight Runner (zero dependencies)

Usage:
  node scripts/release-preflight.mjs [options]

Options:
  --fast       Skip the performance regression gate and all-12-WASM benchmark gate
  --json       Print the structured result as JSON
  -h, --help   Show this help

Gates:
  Site Verification            tools/verify-site.mjs
  Lighthouse Budget Gate       tools/lighthouse-budget.mjs (score >= 95)
  Security & Supply-Chain      tools/security-audit-cli.mjs (Grade A+ / ok)
  Repo Manifest Freshness      >= 12 WASM worlds · 24 commands · 5 modes · 8 Android modules
  Bundle Size Budget Gate      tools/bundle-size-analyzer.mjs (gzip budgets)
  Performance Regression Gate  tools/perf-regression-gate.mjs (p99 SLA + zero page growth, skipped with --fast)
  All-12-WASM Benchmark Gate   tools/bench-all-xr.mjs (frames=${DEFAULT_FRAMES}, skipped with --fast)

Exit codes: 0 = ready for v${RELEASE_VERSION} release, 1 = blocked, 2 = bad usage.`;

function parseArgs(argv) {
  const options = { json: false, fast: false, help: false, invalid: null };
  for (const arg of argv) {
    if (arg === '--json') options.json = true;
    else if (arg === '--fast') options.fast = true;
    else if (arg === '--help' || arg === '-h') options.help = true;
    else options.invalid = `unknown option: ${arg}`;
  }
  return options;
}

async function main(argv = process.argv.slice(2)) {
  const options = parseArgs(argv);
  if (options.help) {
    console.log(HELP);
    return 0;
  }
  if (options.invalid) {
    console.error(`Error: ${options.invalid}\n`);
    console.error(HELP);
    return 2;
  }
  try {
    const result = await runReleasePreflight({
      runBench: !options.fast,
      runPerf: !options.fast,
    });
    if (options.json) {
      console.log(JSON.stringify(result, null, 2));
    } else {
      console.log(formatPreflightReport(result));
    }
    return result.ok ? 0 : 1;
  } catch (error) {
    if (options.json) {
      console.error(JSON.stringify({ ok: false, error: error?.message || String(error) }));
    } else {
      console.error(`release-preflight: ${error?.message || String(error)}`);
    }
    return 1;
  }
}

const invokedPath = process.argv[1] ? resolve(process.argv[1]) : '';
if (invokedPath && invokedPath === fileURLToPath(import.meta.url)) {
  const code = await main();
  process.exitCode = code;
}
