#!/usr/bin/env node
// Blood Aura — v1.0.0 Release Readiness Preflight Runner (zero dependencies).
//
// Runs every release gate programmatically in-process:
//   1. Site Verification            (tools/verify-site.mjs)
//   2. Lighthouse Budget Gate       (tools/lighthouse-budget.mjs, score >= 95)
//   3. Security & Supply-Chain      (tools/security-audit-cli.mjs, Grade A+ / ok)
//   4. Repo Manifest Freshness      (tools/generate-site-manifest.mjs)
//   5. All-9-WASM Benchmark Gate    (tools/bench-all-xr.mjs, optional via --fast)
//
// Usage:
//   node scripts/release-preflight.mjs [--json] [--fast]
//   node scripts/release-preflight.mjs --help
//
// Exports:
//   runReleasePreflight({ root, runBench }) -> {
//     ok, passedCount, totalCount, durationMs,
//     gates: [{ id, label, ok, summary, durationMs }]
//   }
//   formatPreflightReport(result) -> string

import { performance } from 'node:perf_hooks';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { REPO_ROOT } from '../tools/verify-site.mjs';
import { verifySite } from '../tools/verify-site.mjs';
import { auditSiteBudgets } from '../tools/lighthouse-budget.mjs';
import { runSecurityAudit } from '../tools/security-audit-cli.mjs';
import { collectSiteStats } from '../tools/generate-site-manifest.mjs';
import { benchAllXr } from '../tools/bench-all-xr.mjs';

const SITE_BUDGET_MIN_SCORE = 95;
const BENCH_FRAMES = 30;
const EXPECTED_WASM_WORLDS = 9;
const EXPECTED_COMMANDS = 24;
const EXPECTED_MODES = 5;
const EXPECTED_ANDROID_MODULES = 7;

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
 * @param {{ root?: string, runBench?: boolean }} [options]
 */
export async function runReleasePreflight({ root = REPO_ROOT, runBench = true } = {}) {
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
      const stats = collectSiteStats({ root: rootDir });
      const problems = [];
      if (stats.wasmWorldsCount !== EXPECTED_WASM_WORLDS) {
        problems.push(`WASM worlds ${stats.wasmWorldsCount}/${EXPECTED_WASM_WORLDS}`);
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

  // 5. Optional All-9-WASM Benchmark Gate
  if (runBench) {
    gates.push(
      await runGate('wasm-bench', 'All-9-WASM Benchmark Gate', async () => {
        // Retry once on failure to absorb a one-off cold-start/GC timing spike.
        let report = await benchAllXr({ frames: BENCH_FRAMES, root: rootDir });
        if (!report.pass) {
          report = await benchAllXr({ frames: BENCH_FRAMES, root: rootDir });
        }
        const count = report.summary?.count ?? 0;
        const passed = report.summary?.passed ?? 0;
        const ok = Boolean(report.pass) && count === EXPECTED_WASM_WORLDS && passed === EXPECTED_WASM_WORLDS;
        const worst = report.summary?.worstP99;
        const worstText = worst ? ` · worst p99 ${worst.name} ${Math.round(worst.p99Us)}µs (${worst.budgetPct}%)` : '';
        return {
          ok,
          summary: `${passed}/${count} binaries within budget${worstText}${ok ? '' : ` — requires ${EXPECTED_WASM_WORLDS}/${EXPECTED_WASM_WORLDS}`}`,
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
  lines.push('Blood Aura — v1.0.0 Release Readiness Preflight');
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
      ? 'Verdict: READY FOR V1.0.0 RELEASE'
      : 'Verdict: BLOCKED — resolve failing gates before tagging v1.0.0',
  );
  return lines.join('\n');
}

const HELP = `Blood Aura — v1.0.0 Release Readiness Preflight Runner (zero dependencies)

Usage:
  node scripts/release-preflight.mjs [options]

Options:
  --fast       Skip the all-9-WASM benchmark gate (faster, no 30-frame bench)
  --json       Print the structured result as JSON
  -h, --help   Show this help

Gates:
  Site Verification            tools/verify-site.mjs
  Lighthouse Budget Gate       tools/lighthouse-budget.mjs (score >= 95)
  Security & Supply-Chain      tools/security-audit-cli.mjs (Grade A+ / ok)
  Repo Manifest Freshness      9 WASM worlds · 24 commands · 5 modes · 7 Android modules
  All-9-WASM Benchmark Gate    tools/bench-all-xr.mjs (frames=30, skipped with --fast)

Exit codes: 0 = ready for v1.0.0 release, 1 = blocked, 2 = bad usage.`;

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
    const result = await runReleasePreflight({ runBench: !options.fast });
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
