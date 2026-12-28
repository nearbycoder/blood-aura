// Blood Aura — Interactive Spatial Dev Cockpit (SSH, Diff Reviewer & Invisible
// Teleprompter) tests. Covers module hygiene, ANSI parsing, simulated shell
// commands, unified diff parsing, teleprompter pacing & voice alignment,
// rendered markup, scoped CSS injection and mount/controller lifecycle.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  DEV_COCKPIT_STYLE_ID,
  TAB_IDS,
  TAB_LABELS,
  BLOOD_VERSION,
  BLOOD_PROTOCOL_VERSION,
  DEFAULT_CWD,
  DEFAULT_USER,
  DEFAULT_HOST,
  DEFAULT_BRANCH,
  SHELL_COMMANDS,
  TELEPROMPTER_COLUMN_DEG,
  WPM_MIN,
  WPM_MAX,
  DEFAULT_WPM,
  WPM_STEP,
  VOICE_LOOKAHEAD_WORDS,
  MAX_TERMINAL_ENTRIES,
  TELEPROMPTER_SCRIPT,
  ANSI_PALETTE,
  ANSI_BACKGROUNDS,
  SAMPLE_DIFF,
  BLOOD_AURA_SAMPLE_DIFF,
  SAMPLE_DIFF_PARSED,
  DEV_COCKPIT_CSS,
  parseAnsiLine,
  runSimulatedShellCommand,
  buildShellPrompt,
  formatUptime,
  parseUnifiedDiff,
  normalizeHunkIndex,
  buildHunkView,
  renderDiffRows,
  clampWpm,
  normalizeWordToken,
  tokenizeWords,
  normalizeTeleprompterState,
  createTeleprompterState,
  stepTeleprompter,
  alignVoiceWords,
  describePrompterStatus,
  renderPrompterColumn,
  formatWpm,
  normalizeTabId,
  createDevCockpitState,
  renderTerminalHistory,
  buildDevCockpitMarkup,
  ensureDevCockpitStyles,
  prefersReducedMotion,
  mountDevCockpitDemo,
} from '../site/js/dev-cockpit-demo.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/dev-cockpit-demo.js');
const TEST_PATH = join(ROOT, 'tests/dev-cockpit-demo.test.mjs');
const jsSource = readFileSync(JS_PATH, 'utf8');

const approx = (actual, expected, epsilon = 1e-9) => {
  assert.ok(Math.abs(actual - expected) <= epsilon, `expected ${actual} to be within ${epsilon} of ${expected}`);
};

/* ── Mock DOM helpers (no jsdom dependency) ───────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const doc = {
    head: {
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        className: '',
        innerHTML: '',
        attrs: {},
        style: { setProperty() {} },
        setAttribute(name, value) { this.attrs[name] = String(value); },
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
  };
  doc._headChildren = headChildren;
  return doc;
}

function createMockContainer(doc) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const idx = list.indexOf(fn);
      if (idx >= 0) list.splice(idx, 1);
    },
    querySelector() { return null; },
    querySelectorAll() { return []; },
    _listeners: listeners,
  };
}

function createQueuedWindow(extra = {}) {
  const queue = [];
  return {
    queue,
    requestAnimationFrame(fn) {
      queue.push(fn);
      return queue.length;
    },
    cancelAnimationFrame(id) {
      queue[id - 1] = null;
    },
    ...extra,
  };
}

function makeTrigger(attrs) {
  const node = {
    getAttribute(name) {
      return Object.prototype.hasOwnProperty.call(attrs, name) ? attrs[name] : null;
    },
  };
  return {
    closest(selector) {
      return String(selector).includes('data-dc-') ? node : null;
    },
    getAttribute: node.getAttribute.bind(node),
  };
}

function listenerOf(container, type) {
  const list = container._listeners.get(type) || [];
  return list[list.length - 1];
}

/* ═══════════════════════════════════════════════════════════════════════════
   1. Module presence & pure-module hygiene
   ═══════════════════════════════════════════════════════════════════════════ */

test('module exists, is substantial and passes node --check', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/dev-cockpit-demo.js exists');
  assert.ok(statSync(JS_PATH).size > 45000, 'module is substantial');
  assert.ok(statSync(TEST_PATH).size > 10000, 'test file is substantial');
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  assert.doesNotMatch(jsSource, /\bTODO\b|\bFIXME\b|lorem ipsum/i);
});

test('module imports cleanly in Node without touching the DOM', () => {
  assert.equal(typeof globalThis.document, 'undefined');
  assert.doesNotMatch(jsSource, /^document\.|^window\./m, 'no top-level DOM access');
  assert.equal(typeof mountDevCockpitDemo, 'function');
});

test('all required pure engines and mounter are exported with the specified arity', () => {
  assert.equal(typeof parseAnsiLine, 'function');
  assert.equal(typeof runSimulatedShellCommand, 'function');
  assert.equal(typeof parseUnifiedDiff, 'function');
  assert.equal(typeof stepTeleprompter, 'function');
  assert.equal(typeof alignVoiceWords, 'function');
  assert.equal(typeof mountDevCockpitDemo, 'function');
  assert.equal(parseAnsiLine.length, 1);
  assert.equal(runSimulatedShellCommand.length, 2);
  assert.equal(parseUnifiedDiff.length, 1);
  assert.equal(stepTeleprompter.length, 2);
  assert.equal(alignVoiceWords.length, 2);
  assert.match(jsSource, /export function mountDevCockpitDemo\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.match(jsSource, /export function parseAnsiLine\s*\(raw\)/);
  assert.match(jsSource, /export function alignVoiceWords\s*\(\s*state,\s*spokenText\s*\)/);
});

test('exported constants match the product spec', () => {
  assert.deepEqual([...TAB_IDS], ['terminal', 'diff', 'prompter']);
  assert.equal(TAB_LABELS.terminal, 'Spatial SSH');
  assert.equal(TAB_LABELS.diff, 'Diff Reviewer');
  assert.equal(TAB_LABELS.prompter, 'Invisible Teleprompter');
  assert.equal(TELEPROMPTER_COLUMN_DEG, 18);
  assert.equal(WPM_MIN, 80);
  assert.equal(WPM_MAX, 240);
  assert.equal(DEFAULT_WPM, 150);
  assert.equal(WPM_STEP, 5);
  assert.equal(DEV_COCKPIT_STYLE_ID, 'dev-cockpit-demo-styles');
  assert.ok(Object.isFrozen(TAB_IDS));
  assert.ok(Object.isFrozen(SHELL_COMMANDS));
  for (const command of ['help', 'blood --version', 'bench', 'git status', 'gh pr list', 'doctor', 'clear', 'uname -a', 'uptime']) {
    assert.ok(SHELL_COMMANDS.includes(command), `shell supports ${command}`);
  }
  assert.equal(SHELL_COMMANDS.length, 9);
  assert.equal(BLOOD_VERSION, '0.0.25');
  assert.equal(BLOOD_PROTOCOL_VERSION, '1.0.0');
  assert.equal(DEFAULT_CWD, '~/blood-aura');
  assert.equal(DEFAULT_USER, 'dev');
  assert.equal(DEFAULT_HOST, 'aura-puck');
});

test('default teleprompter script is a real Blood Aura presenter script', () => {
  const words = TELEPROMPTER_SCRIPT.split(/\s+/).filter(Boolean);
  assert.ok(words.length >= 40 && words.length <= 80, `script has ${words.length} words`);
  assert.match(TELEPROMPTER_SCRIPT, /Blood Aura/);
  assert.match(TELEPROMPTER_SCRIPT, /forty seven milliseconds/);
  assert.match(TELEPROMPTER_SCRIPT, /seventy degree field of view/);
  assert.match(TELEPROMPTER_SCRIPT, /open source under MIT/);
});

/* ═══════════════════════════════════════════════════════════════════════════
   2. parseAnsiLine — ANSI SGR → structured styled spans (HTML-safe)
   ═══════════════════════════════════════════════════════════════════════════ */

test('parseAnsiLine returns an unstyled span for plain text', () => {
  const parsed = parseAnsiLine('hello world');
  assert.equal(parsed.spans.length, 1);
  assert.equal(parsed.spans[0].text, 'hello world');
  assert.equal(parsed.spans[0].html, 'hello world');
  assert.equal(parsed.spans[0].styled, false);
  assert.equal(parsed.spans[0].fg, null);
  assert.equal(parsed.text, 'hello world');
  assert.equal(parsed.plain, 'hello world');
  assert.equal(parsed.html, 'hello world');
  assert.equal(parsed.hasAnsi, false);
  assert.equal(parsed.styled, false);
});

test('parseAnsiLine parses red SGR with reset into a styled span + trailing plain span', () => {
  const parsed = parseAnsiLine('\x1b[31mred\x1b[0m plain');
  assert.equal(parsed.spans.length, 2);
  assert.equal(parsed.spans[0].text, 'red');
  assert.equal(parsed.spans[0].fg, 'red');
  assert.equal(parsed.spans[0].color, ANSI_PALETTE.red);
  assert.equal(parsed.spans[0].bold, false);
  assert.equal(parsed.spans[0].html, `<span class="dc-ansi dc-ansi-fg-red" style="color:${ANSI_PALETTE.red}">red</span>`);
  assert.equal(parsed.spans[1].text, ' plain');
  assert.equal(parsed.spans[1].styled, false);
  assert.equal(parsed.text, 'red plain');
  assert.equal(parsed.html, `${parsed.spans[0].html} plain`);
  assert.equal(parsed.hasAnsi, true);
  assert.equal(parsed.styled, true);
  assert.equal(parsed.raw, '\x1b[31mred\x1b[0m plain');
});

test('parseAnsiLine combines bold and cyan attributes (1;36m)', () => {
  const parsed = parseAnsiLine('\x1b[1;36mprism\x1b[0m');
  assert.equal(parsed.spans.length, 1);
  const span = parsed.spans[0];
  assert.equal(span.text, 'prism');
  assert.equal(span.bold, true);
  assert.equal(span.fg, 'cyan');
  assert.equal(span.color, ANSI_PALETTE.cyan);
  assert.match(span.className, /dc-ansi-bold/);
  assert.match(span.className, /dc-ansi-fg-cyan/);
  assert.match(span.html, /style="color:#2ee6f6;font-weight:700"/);
});

test('parseAnsiLine splits multiple colors and reset sequences', () => {
  const parsed = parseAnsiLine('\x1b[31ma\x1b[32mb\x1b[34mc\x1b[0md');
  assert.deepEqual(parsed.spans.map((span) => span.text), ['a', 'b', 'c', 'd']);
  assert.deepEqual(parsed.spans.map((span) => span.fg), ['red', 'green', 'blue', null]);
  assert.equal(parsed.text, 'abcd');
  assert.equal(parsed.spans[3].html, 'd');
});

test('parseAnsiLine handles reset attributes 22, 23, 24, 29, 39 and 49', () => {
  const bold = parseAnsiLine('\x1b[1mbold\x1b[22m plain');
  assert.equal(bold.spans[0].bold, true);
  assert.equal(bold.spans[1].bold, false);
  assert.equal(bold.spans[1].styled, false);

  const dim = parseAnsiLine('\x1b[2mobvious\x1b[22mnormal');
  assert.equal(dim.spans[0].dim, true);
  assert.equal(dim.spans[1].dim, false);

  const fgReset = parseAnsiLine('\x1b[31mred\x1b[39mdefault');
  assert.equal(fgReset.spans[0].fg, 'red');
  assert.equal(fgReset.spans[1].fg, null);
  assert.equal(fgReset.spans[1].html, 'default');

  const decorations = parseAnsiLine('\x1b[3;4;9mstyled\x1b[23;24;29mplain');
  assert.equal(decorations.spans[0].italic, true);
  assert.equal(decorations.spans[0].underline, true);
  assert.equal(decorations.spans[0].strike, true);
  assert.equal(decorations.spans[1].italic, false);
  assert.equal(decorations.spans[1].underline, false);
  assert.equal(decorations.spans[1].strike, false);
});

test('parseAnsiLine supports background codes with additive-optics tints', () => {
  const parsed = parseAnsiLine('\x1b[41mwarn\x1b[0m');
  const span = parsed.spans[0];
  assert.equal(span.bg, 'red');
  assert.equal(span.fg, null);
  assert.equal(span.background, ANSI_BACKGROUNDS.red);
  assert.match(span.html, /background-color:rgba\(255, 77, 109, 0\.22\)/);
  assert.match(span.className, /dc-ansi-bg-red/);

  const both = parseAnsiLine('\x1b[32;44mok\x1b[0m');
  assert.equal(both.spans[0].fg, 'green');
  assert.equal(both.spans[0].bg, 'blue');
});

test('parseAnsiLine escapes HTML in styled and unstyled text', () => {
  const parsed = parseAnsiLine('\x1b[31m<script>alert("x") & \'y\'</script>\x1b[0m');
  const span = parsed.spans[0];
  assert.equal(span.text, '<script>alert("x") & \'y\'</script>');
  assert.ok(!span.html.includes('<script>'), 'no raw script tag in html');
  assert.ok(!parsed.html.includes('<script>'), 'no raw script tag in top-level html');
  assert.match(span.html, /&lt;script&gt;alert\(&quot;x&quot;\) &amp; &#39;y&#39;&lt;\/script&gt;/);
  assert.equal(span.escaped, '&lt;script&gt;alert(&quot;x&quot;) &amp; &#39;y&#39;&lt;/script&gt;');

  const plain = parseAnsiLine('<img src=x onerror=alert(1)>');
  assert.equal(plain.html, '&lt;img src=x onerror=alert(1)&gt;');
  assert.ok(!plain.html.includes('<img'));
});

test('parseAnsiLine ignores unknown SGR codes without throwing', () => {
  const parsed = parseAnsiLine('\x1b[99mhi\x1b[0m');
  assert.equal(parsed.spans.length, 1);
  assert.equal(parsed.spans[0].text, 'hi');
  assert.equal(parsed.spans[0].fg, null);
  assert.equal(parsed.spans[0].styled, false);
});

test('parseAnsiLine strips non-SGR CSI sequences (erase / cursor)', () => {
  const parsed = parseAnsiLine('a\x1b[2Kb\x1b[1;1Hc\x1b[?25ld');
  assert.equal(parsed.text, 'abcd');
  assert.equal(parsed.html, 'abcd');
  assert.equal(parsed.hasAnsi, true);
  assert.equal(parsed.styled, false);
  assert.equal(parsed.spans.length, 1);
});

test('parseAnsiLine supports 256-color and 24-bit truecolor safely', () => {
  const indexed = parseAnsiLine('\x1b[38;5;196mX\x1b[0m');
  const icolor = indexed.spans[0].fg;
  assert.match(icolor, /^#[0-9a-f]{6}$/);
  assert.equal(indexed.spans[0].color, icolor);
  assert.match(indexed.spans[0].html, /color:#[0-9a-f]{6}/);

  const truecolor = parseAnsiLine('\x1b[38;2;255;46;88mY\x1b[0m');
  assert.equal(truecolor.spans[0].fg, '#ff2e58');
  assert.equal(truecolor.spans[0].color, '#ff2e58');
  assert.match(truecolor.spans[0].html, /color:#ff2e58/);

  // Out-of-range channel values are clamped to valid hex bytes.
  const clamped = parseAnsiLine('\x1b[38;2;999;0;300mZ\x1b[0m');
  assert.equal(clamped.spans[0].fg, '#ff00ff');
});

test('parseAnsiLine merges adjacent spans that share the same style', () => {
  const merged = parseAnsiLine('\x1b[31ma\x1b[31mb\x1b[1mc\x1b[0m');
  assert.equal(merged.spans.length, 2);
  assert.equal(merged.spans[0].text, 'ab');
  assert.equal(merged.spans[0].fg, 'red');
  assert.equal(merged.spans[1].text, 'c');
  assert.equal(merged.spans[1].bold, true);
});

test('parseAnsiLine handles empty input, numbers and codes-only lines', () => {
  const empty = parseAnsiLine('');
  assert.deepEqual(empty.spans, []);
  assert.equal(empty.text, '');
  assert.equal(empty.html, '');
  assert.equal(empty.hasAnsi, false);

  const numeric = parseAnsiLine(42);
  assert.equal(numeric.text, '42');
  assert.equal(numeric.html, '42');

  const nullish = parseAnsiLine(null);
  assert.equal(nullish.text, '');
  assert.equal(nullish.html, '');

  const codesOnly = parseAnsiLine('\x1b[31m\x1b[0m');
  assert.deepEqual(codesOnly.spans, []);
  assert.equal(codesOnly.text, '');
  assert.equal(codesOnly.hasAnsi, true);
  assert.equal(codesOnly.styled, false);
});

test('parseAnsiLine tolerates malformed and lone ESC sequences', () => {
  const malformed = parseAnsiLine('a\x1bXb\x1b[12');
  assert.ok(!malformed.text.includes('\x1b'));
  assert.ok(!malformed.html.includes('\x1b'));
  assert.equal(malformed.hasAnsi, true);

  const osc = parseAnsiLine('a\x1b]0;title\x07b');
  assert.equal(osc.text, 'ab');
  assert.equal(osc.html, 'ab');
});

/* ═══════════════════════════════════════════════════════════════════════════
   3. runSimulatedShellCommand — deterministic Blood Aura dev shell
   ═══════════════════════════════════════════════════════════════════════════ */

test('runSimulatedShellCommand returns a bare prompt result for empty input', () => {
  const result = runSimulatedShellCommand('   ', { cwd: '~/blood-aura' });
  assert.equal(result.command, '');
  assert.equal(result.exitCode, 0);
  assert.equal(result.ok, true);
  assert.equal(result.clear, false);
  assert.deepEqual(result.lines, []);
  assert.equal(result.output, '');
  assert.equal(result.html, '');
  assert.equal(result.prompt, 'dev@aura-puck:~/blood-aura$');
  assert.equal(result.cwd, '~/blood-aura');
});

test('help lists every supported command with a description', () => {
  const result = runSimulatedShellCommand('help');
  assert.equal(result.exitCode, 0);
  assert.equal(result.lines.length, 12);
  assert.match(result.plain, /Blood Aura Spatial Dev Shell/);
  assert.match(result.plain, /9 commands/);
  for (const command of SHELL_COMMANDS) {
    assert.ok(result.plain.includes(command), `help mentions ${command}`);
  }
  assert.match(result.plain, /List the simulated dev-shell commands/);
  assert.match(result.plain, /Clear the terminal scrollback/);
  assert.match(result.output, /\x1b\[/);
});

test('blood --version prints deterministic CLI, Blood XR and protocol versions', () => {
  const result = runSimulatedShellCommand('blood --version');
  assert.equal(result.exitCode, 0);
  assert.equal(result.name, 'blood');
  assert.deepEqual(result.args, ['--version']);
  assert.equal(result.lines.length, 3);
  assert.match(result.plain, /blood 0\.0\.25 · Blood Aura CLI/);
  assert.match(result.plain, /Blood XR 1\.0\.0 · protocol 1\.0\.0 · 24 spatial tools/);
  assert.match(result.plain, /XREAL Aura · Android XR · arm64-v8a/);
  assert.equal(runSimulatedShellCommand('blood -v').plain, result.plain);
  assert.equal(runSimulatedShellCommand('blood version').plain, result.plain);
  assert.equal(runSimulatedShellCommand('BLOOD --VERSION').plain, result.plain);
});

test('blood with unsupported arguments exits 1 with usage guidance', () => {
  const result = runSimulatedShellCommand('blood --frobnicate');
  assert.equal(result.exitCode, 1);
  assert.equal(result.ok, false);
  assert.match(result.plain, /blood: unsupported arguments: --frobnicate/);
  assert.match(result.plain, /Usage: blood --version/);
});

test('bench reports the real XREAL Aura budgets', () => {
  const result = runSimulatedShellCommand('bench');
  assert.equal(result.exitCode, 0);
  assert.equal(result.lines.length, 8);
  assert.match(result.plain, /XREAL Aura · Snapdragon Reality Elite/);
  assert.match(result.plain, /70°/);
  assert.match(result.plain, /120 Hz/);
  assert.match(result.plain, /47 ms/);
  assert.match(result.plain, /24 \/ 24/);
  assert.match(result.plain, /< 10 ms/);
  assert.equal((result.plain.match(/PASS/g) || []).length, 5);
  assert.match(result.plain, /0 regressions/);
});

test('git status shows branch, modified files and untracked lab files', () => {
  const dirty = runSimulatedShellCommand('git status', { branch: 'wave-8/dev-cockpit' });
  assert.equal(dirty.exitCode, 0);
  assert.equal(dirty.lines.length, 13);
  assert.match(dirty.plain, /On branch wave-8\/dev-cockpit/);
  assert.match(dirty.plain, /modified:   site\/js\/protocol-data\.js/);
  assert.match(dirty.plain, /site\/js\/dev-cockpit-demo\.js/);
  assert.match(dirty.plain, /tests\/dev-cockpit-demo\.test\.mjs/);
  assert.match(dirty.plain, /3 modified · 2 untracked · 0 staged for commit/);

  const clean = runSimulatedShellCommand('git status', { dirty: false });
  assert.equal(clean.exitCode, 0);
  assert.match(clean.plain, /nothing to commit, working tree clean/);
  assert.ok(!clean.plain.includes('Untracked files'));
});

test('gh pr list lists open Blood Aura pull requests including W8-19', () => {
  const result = runSimulatedShellCommand('gh pr list');
  assert.equal(result.exitCode, 0);
  assert.match(result.plain, /Showing 3 of 3 open pull requests/);
  assert.match(result.plain, /#119\s+feat\(wave-8\): Spatial Dev Cockpit/);
  assert.match(result.plain, /W8-19/);
  assert.match(result.plain, /#118/);
  assert.match(result.plain, /#117/);
  assert.match(result.plain, /3 open · 0 draft/);
});

test('doctor checks node, protocol, WASM, NeuTTS, optics and site build', () => {
  const result = runSimulatedShellCommand('doctor');
  assert.equal(result.exitCode, 0);
  assert.equal(result.lines.length, 8);
  assert.equal((result.plain.match(/✓/g) || []).length, 6);
  assert.match(result.plain, /Blood Aura doctor/);
  assert.match(result.plain, /24 spatial commands · 5 modes/);
  assert.match(result.plain, /blood-aura\.wasm/);
  assert.match(result.plain, /NeuTTS Mini 1/);
  assert.match(result.plain, /6 passed · 0 failed · 0 skipped/);
});

test('uname -a and uptime describe the Aura compute puck', () => {
  const uname = runSimulatedShellCommand('uname -a');
  assert.equal(uname.exitCode, 0);
  assert.match(uname.plain, /^Linux aura-puck 6\.1\.75-android14-11-xr/);
  assert.match(uname.plain, /aarch64 Android/);
  assert.match(uname.plain, /XREAL Aura · Android XR/);

  const uptime = runSimulatedShellCommand('uptime');
  assert.equal(uptime.exitCode, 0);
  assert.equal(uptime.lines.length, 1);
  assert.match(uptime.plain, /up  3:47,  1 user,  load average: 0\.42, 0\.31, 0\.27/);

  assert.equal(formatUptime(0), '0:00');
  assert.equal(formatUptime(13620), '3:47');
  assert.equal(formatUptime(90061), '1 day, 01:01');
  assert.equal(formatUptime(2 * 86400 + 5 * 3600 + 7 * 60), '2 days, 05:07');
  assert.match(runSimulatedShellCommand('uptime', { uptimeSec: 2 * 86400 + 3600 + 300 }).plain, /up  2 days, 01:05,/);
});

test('clear wipes scrollback and accepts no extra arguments', () => {
  const clear = runSimulatedShellCommand('clear');
  assert.equal(clear.exitCode, 0);
  assert.equal(clear.clear, true);
  assert.deepEqual(clear.lines, []);
  assert.equal(clear.output, '');
  assert.equal(clear.html, '');

  const bad = runSimulatedShellCommand('clear everything');
  assert.equal(bad.exitCode, 127);
  assert.equal(bad.clear, false);
});

test('unsupported commands exit 127 with a helpful hint', () => {
  const result = runSimulatedShellCommand('rm -rf /');
  assert.equal(result.exitCode, 127);
  assert.equal(result.ok, false);
  assert.equal(result.name, 'rm');
  assert.deepEqual(result.args, ['-rf', '/']);
  assert.match(result.plain, /blood: command not found: rm -rf \//);
  assert.match(result.plain, /Type 'help' to list the simulated dev-shell commands\./);

  const traversal = runSimulatedShellCommand('git push --force');
  assert.equal(traversal.exitCode, 127);
});

test('shell honors custom state and never mutates it', () => {
  const state = Object.freeze({
    cwd: '/work/aura',
    user: 'maya',
    host: 'puck-07',
    branch: 'feat/prompter',
    version: '9.9.9',
    dirty: true,
    uptimeSec: 42,
  });
  const version = runSimulatedShellCommand('blood --version', state);
  assert.equal(version.prompt, 'maya@puck-07:/work/aura$');
  assert.equal(version.cwd, '/work/aura');
  assert.match(version.plain, /blood 9\.9\.9/);
  assert.match(version.plain, /protocol 1\.0\.0/);
  const status = runSimulatedShellCommand('git status', state);
  assert.match(status.plain, /On branch feat\/prompter/);
  assert.match(runSimulatedShellCommand('uptime', state).plain, /up  0:00,/);
});

test('shell output is deterministic across calls', () => {
  for (const command of ['help', 'blood --version', 'bench', 'git status', 'gh pr list', 'doctor', 'uname -a', 'uptime']) {
    const a = runSimulatedShellCommand(command);
    const b = runSimulatedShellCommand(command);
    assert.deepEqual(a, b, `${command} is deterministic`);
  }
});

test('shell ANSI output parses cleanly and every html line is escape-safe', () => {
  const result = runSimulatedShellCommand('doctor');
  for (const line of result.lines) {
    assert.ok(!line.plain.includes('\x1b'), 'plain text has no escape codes');
    assert.ok(!line.html.includes('\x1b'), 'html has no escape codes');
    assert.equal(parseAnsiLine(line.raw).text, line.plain);
  }
  assert.match(result.html, /<span class="dc-ansi/);
  assert.match(result.output, /\x1b\[/);
});

test('hostile unknown commands are stripped of ANSI and HTML-escaped in output', () => {
  const hostile = '\x1b[31m<img src=x onerror=alert(1)>\x1b[0m';
  const result = runSimulatedShellCommand(hostile);
  assert.equal(result.exitCode, 127);
  assert.ok(!result.html.includes('<img'), 'raw img tag never appears');
  assert.ok(!result.html.includes('\x1b'), 'no escape code leaks into html');
  assert.ok(!result.plain.includes('\x1b'), 'no escape code leaks into plain text');
  assert.match(result.html, /&lt;img src=x onerror=alert\(1\)&gt;/);

  const long = runSimulatedShellCommand(`nope ${'x'.repeat(400)}`);
  assert.ok(long.command.length < 500, 'very long command echo is bounded');
});

/* ═══════════════════════════════════════════════════════════════════════════
   4. parseUnifiedDiff — unified git diff parsing
   ═══════════════════════════════════════════════════════════════════════════ */

test('SAMPLE_DIFF parses into the expected Blood Aura PR stats', () => {
  assert.equal(BLOOD_AURA_SAMPLE_DIFF, SAMPLE_DIFF);
  const parsed = SAMPLE_DIFF_PARSED;
  assert.deepEqual(parsed.stats, {
    files: 4,
    hunks: 6,
    additions: 18,
    deletions: 1,
    context: 24,
    notes: 0,
    changedLines: 19,
    binaryFiles: 0,
  });
  assert.equal(parsed.files.length, 4);
  assert.equal(parsed.hunks.length, 6);
});

test('SAMPLE_DIFF_PARSED file metadata is accurate (modified + added)', () => {
  const files = SAMPLE_DIFF_PARSED.files;
  assert.deepEqual(files.map((f) => f.path), [
    'site/js/protocol-data.js',
    'site/js/voice-parser.js',
    'tools/verify-site.mjs',
    'site/js/dev-cockpit-demo.js',
  ]);
  assert.deepEqual(files.map((f) => f.status), ['modified', 'modified', 'modified', 'added']);
  assert.deepEqual(files.map((f) => f.additions), [4, 3, 3, 8]);
  assert.deepEqual(files.map((f) => f.deletions), [1, 0, 0, 0]);
  assert.deepEqual(files.map((f) => f.hunks.length), [2, 1, 2, 1]);
  assert.equal(files[3].oldPath, '/dev/null');
  assert.equal(files[3].newPath, 'site/js/dev-cockpit-demo.js');
  assert.equal(files[0].oldPath, 'site/js/protocol-data.js');
  assert.equal(files[0].newPath, 'site/js/protocol-data.js');
});

test('SAMPLE_DIFF_PARSED hunk headers, ranges and sections are parsed', () => {
  const h = SAMPLE_DIFF_PARSED.hunks;
  assert.deepEqual(h.map((x) => [x.index, x.oldStart, x.oldCount, x.newStart, x.newCount]), [
    [0, 187, 6, 187, 9],
    [1, 246, 5, 249, 5],
    [2, 29, 5, 29, 8],
    [3, 55, 5, 55, 6],
    [4, 238, 4, 239, 6],
    [5, 0, 0, 1, 8],
  ]);
  assert.equal(h[0].section, 'export function resolveLocaleCode(input) {');
  assert.equal(h[1].section, 'export function resolveVoiceId(input) {');
  assert.equal(h[5].section, '');
  assert.equal(h[5].file, 'site/js/dev-cockpit-demo.js');
  assert.equal(h[5].oldPath, '/dev/null');
  assert.equal(h[5].fileIndex, 3);
  assert.match(h[0].header, /^@@ -187,6 \+187,9 @@/);
  assert.equal(h[0].rows.length, 9);
  assert.equal(h[0].additions, 3);
  assert.equal(h[0].deletions, 0);
  assert.equal(h[1].additions, 1);
  assert.equal(h[1].deletions, 1);
  assert.equal(h[1].rows.length, 6);
});

test('diff rows carry correct line numbers for adds, deletions and context', () => {
  const rows = SAMPLE_DIFF_PARSED.hunks[1].rows;
  assert.deepEqual(rows.map((r) => r.type), ['context', 'context', 'del', 'add', 'context', 'context']);
  assert.deepEqual(rows.map((r) => [r.oldLine, r.newLine]), [
    [246, 249],
    [247, 250],
    [248, null],
    [null, 251],
    [249, 252],
    [250, 253],
  ]);
  assert.equal(rows[2].text, "  if (LOCALES.includes(base) && base !== 'en') return base;");
  assert.equal(rows[3].text, "  if (LOCALES.includes(base) && base !== 'en' && base !== 'en-GB') return base;");
  assert.equal(rows[0].text, '  if (aliases[norm]) return aliases[norm];');

  // New-file hunk: every row is an addition on new lines 1..8, oldLine null.
  const newRows = SAMPLE_DIFF_PARSED.hunks[5].rows;
  assert.equal(newRows.length, 8);
  assert.ok(newRows.every((r) => r.type === 'add' && r.oldLine === null));
  assert.deepEqual(newRows.map((r) => r.newLine), [1, 2, 3, 4, 5, 6, 7, 8]);
  assert.equal(newRows[2].text, 'export const TELEPROMPTER_COLUMN_DEG = 18;');
});

test('every parsed row gets a unique stable id and sequential index', () => {
  const ids = new Set();
  for (const hunk of SAMPLE_DIFF_PARSED.hunks) {
    hunk.rows.forEach((row, i) => {
      assert.equal(row.index, i);
      assert.equal(row.id, `${hunk.index}:${i}`);
      assert.ok(!ids.has(row.id));
      ids.add(row.id);
    });
  }
  assert.equal(ids.size, 24 + 18 + 1);
  assert.equal(SAMPLE_DIFF_PARSED.hunks[0].rows[3].id, '0:3');
});

test('parseUnifiedDiff handles a handcrafted multi-file diff with a no-newline note', () => {
  const diff = [
    'diff --git a/src/a.js b/src/a.js',
    'index 1111111..2222222 100644',
    '--- a/src/a.js',
    '+++ b/src/a.js',
    '@@ -10,6 +10,7 @@ function demo() {',
    ' const a = 1;',
    '-const b = 2;',
    '+const b = 3;',
    '+const c = 4;',
    ' return a + b;',
    ' }',
    ' // end',
    'diff --git a/src/new.js b/src/new.js',
    'new file mode 100644',
    'index 0000000..3333333',
    '--- /dev/null',
    '+++ b/src/new.js',
    '@@ -0,0 +1,2 @@',
    '+export const one = 1;',
    '+export const two = 2;',
    '\\ No newline at end of file',
    '',
  ].join('\n');
  const parsed = parseUnifiedDiff(diff);
  assert.equal(parsed.files.length, 2);
  assert.equal(parsed.hunks.length, 2);
  assert.deepEqual(parsed.stats, {
    files: 2,
    hunks: 2,
    additions: 4,
    deletions: 1,
    context: 4,
    notes: 1,
    changedLines: 5,
    binaryFiles: 0,
  });
  const first = parsed.hunks[0];
  assert.deepEqual(first.rows.map((r) => r.type), ['context', 'del', 'add', 'add', 'context', 'context', 'context']);
  assert.deepEqual(first.rows.map((r) => [r.oldLine, r.newLine]), [
    [10, 10], [11, null], [null, 11], [null, 12], [12, 13], [13, 14], [14, 15],
  ]);
  const second = parsed.hunks[1];
  assert.equal(parsed.files[1].status, 'added');
  assert.equal(parsed.files[1].path, 'src/new.js');
  assert.equal(second.rows.length, 3);
  assert.equal(second.rows[2].type, 'note');
  assert.equal(second.rows[2].text, 'No newline at end of file');
  assert.equal(second.rows[2].oldLine, null);
  assert.equal(second.rows[2].newLine, null);
  assert.equal(second.notes, 1);
});

test('a no-newline note in the middle of a hunk does not consume line counts', () => {
  const diff = [
    'diff --git a/f.txt b/f.txt',
    '--- a/f.txt',
    '+++ b/f.txt',
    '@@ -1,2 +1,2 @@',
    '-old',
    '\\ No newline at end of file',
    '+new',
    '\\ No newline at end of file',
    ' tail',
  ].join('\n');
  const parsed = parseUnifiedDiff(diff);
  const hunk = parsed.hunks[0];
  assert.deepEqual(hunk.rows.map((r) => r.type), ['del', 'note', 'add', 'note', 'context']);
  assert.deepEqual(hunk.rows.map((r) => [r.oldLine, r.newLine]), [
    [1, null], [null, null], [null, 1], [null, null], [2, 2],
  ]);
  assert.equal(hunk.additions, 1);
  assert.equal(hunk.deletions, 1);
  assert.equal(hunk.notes, 2);
  assert.equal(hunk.context, 1);
});

test('deleted files with /dev/null are detected as deletions', () => {
  const diff = [
    'diff --git a/old.txt b/old.txt',
    'deleted file mode 100644',
    '--- a/old.txt',
    '+++ /dev/null',
    '@@ -1,2 +0,0 @@',
    '-line one',
    '-line two',
  ].join('\n');
  const parsed = parseUnifiedDiff(diff);
  assert.equal(parsed.files.length, 1);
  const file = parsed.files[0];
  assert.equal(file.status, 'deleted');
  assert.equal(file.oldPath, 'old.txt');
  assert.equal(file.newPath, '/dev/null');
  assert.equal(file.path, 'old.txt');
  assert.equal(file.additions, 0);
  assert.equal(file.deletions, 2);
  assert.equal(parsed.hunks[0].rows.length, 2);
  assert.deepEqual(parsed.hunks[0].rows.map((r) => r.oldLine), [1, 2]);
});

test('renamed files are detected without any hunks', () => {
  const diff = [
    'diff --git a/old/name.js b/new/name.js',
    'similarity index 100%',
    'rename from old/name.js',
    'rename to new/name.js',
  ].join('\n');
  const parsed = parseUnifiedDiff(diff);
  assert.equal(parsed.files.length, 1);
  const file = parsed.files[0];
  assert.equal(file.status, 'renamed');
  assert.equal(file.oldPath, 'old/name.js');
  assert.equal(file.newPath, 'new/name.js');
  assert.equal(file.path, 'new/name.js');
  assert.equal(file.hunks.length, 0);
  assert.equal(parsed.stats.hunks, 0);
  assert.equal(parsed.stats.files, 1);
});

test('binary diffs are flagged and counted without hunks', () => {
  const diff = [
    'diff --git a/assets/puck.png b/assets/puck.png',
    'new file mode 100644',
    'index 0000000..abcdef1',
    'Binary files /dev/null and b/assets/puck.png differ',
  ].join('\n');
  const parsed = parseUnifiedDiff(diff);
  assert.equal(parsed.files.length, 1);
  assert.equal(parsed.files[0].binary, true);
  assert.equal(parsed.files[0].status, 'added');
  assert.equal(parsed.files[0].path, 'assets/puck.png');
  assert.equal(parsed.hunks.length, 0);
  assert.equal(parsed.stats.binaryFiles, 1);
  assert.equal(parsed.stats.files, 1);
  assert.equal(parsed.stats.changedLines, 0);
});

test('parseUnifiedDiff handles plain unified diffs without a diff --git header', () => {
  const diff = [
    '--- a/plain.js',
    '+++ b/plain.js',
    '@@ -1,2 +1,2 @@',
    '-old',
    '+new',
    ' ctx',
  ].join('\n');
  const parsed = parseUnifiedDiff(diff);
  assert.equal(parsed.files.length, 1);
  assert.equal(parsed.files[0].oldPath, 'plain.js');
  assert.equal(parsed.files[0].newPath, 'plain.js');
  assert.equal(parsed.files[0].path, 'plain.js');
  assert.equal(parsed.files[0].status, 'modified');
  assert.equal(parsed.stats.additions, 1);
  assert.equal(parsed.stats.deletions, 1);
  assert.equal(parsed.stats.context, 1);
});

test('parseUnifiedDiff supports omitted hunk counts (default 1) and CRLF input', () => {
  const diff = [
    'diff --git a/x.txt b/x.txt',
    '--- a/x.txt',
    '+++ b/x.txt',
    '@@ -1 +1 @@',
    '-one',
    '+two',
  ].join('\r\n');
  const parsed = parseUnifiedDiff(diff);
  assert.equal(parsed.hunks.length, 1);
  const hunk = parsed.hunks[0];
  assert.equal(hunk.oldCount, 1);
  assert.equal(hunk.newCount, 1);
  assert.equal(hunk.rows.length, 2);
  assert.equal(hunk.rows[0].text, 'one');
  assert.equal(hunk.rows[1].text, 'two');
  assert.equal(parsed.stats.additions, 1);
  assert.equal(parsed.stats.deletions, 1);
});

test('parseUnifiedDiff handles empty lines inside a hunk as context', () => {
  const diff = [
    'diff --git a/blank.txt b/blank.txt',
    '--- a/blank.txt',
    '+++ b/blank.txt',
    '@@ -1,3 +1,3 @@',
    ' first',
    '',
    ' third',
  ].join('\n');
  const parsed = parseUnifiedDiff(diff);
  const hunk = parsed.hunks[0];
  assert.equal(hunk.rows.length, 3);
  assert.equal(hunk.rows[1].type, 'context');
  assert.equal(hunk.rows[1].text, '');
  assert.deepEqual(hunk.rows.map((r) => r.newLine), [1, 2, 3]);
});

test('parseUnifiedDiff returns empty structures for empty or non-string input', () => {
  for (const input of ['', null, undefined, 42, {}, 'not a diff at all']) {
    const parsed = parseUnifiedDiff(input);
    assert.deepEqual(parsed.files, []);
    assert.deepEqual(parsed.hunks, []);
    assert.equal(parsed.stats.files, 0);
    assert.equal(parsed.stats.hunks, 0);
    assert.equal(parsed.stats.additions, 0);
    assert.equal(parsed.stats.deletions, 0);
    assert.equal(parsed.stats.changedLines, 0);
  }
});

test('parseUnifiedDiff tolerates a truncated hunk without throwing', () => {
  const parsed = parseUnifiedDiff('@@ -1,5 +1,5 @@\n only one context line');
  assert.equal(parsed.hunks.length, 1);
  assert.equal(parsed.hunks[0].rows.length, 1);
  assert.equal(parsed.hunks[0].rows[0].type, 'context');
  assert.equal(parsed.stats.context, 1);
});

test('SAMPLE_DIFF is a real Blood Aura sample with concrete PR artefacts', () => {
  assert.match(SAMPLE_DIFF, /resolveLocaleCode/);
  assert.match(SAMPLE_DIFF, /'en au': 'en'/);
  assert.match(SAMPLE_DIFF, /normalizePrompt/);
  assert.match(SAMPLE_DIFF, /start invisible teleprompter/);
  assert.match(SAMPLE_DIFF, /mountDevCockpitDemo/);
  assert.match(SAMPLE_DIFF, /TELEPROMPTER_COLUMN_DEG = 18/);
  assert.match(SAMPLE_DIFF, /\/dev\/null/);
  assert.match(SAMPLE_DIFF, /new file mode 100644/);
});

test('normalizeHunkIndex clamps and wraps cleanly', () => {
  assert.equal(normalizeHunkIndex(0, 6), 0);
  assert.equal(normalizeHunkIndex(5, 6), 5);
  assert.equal(normalizeHunkIndex(6, 6), 0);
  assert.equal(normalizeHunkIndex(-1, 6), 5);
  assert.equal(normalizeHunkIndex(-7, 6), 5);
  assert.equal(normalizeHunkIndex(13, 6), 1);
  assert.equal(normalizeHunkIndex('abc', 6), 0);
  assert.equal(normalizeHunkIndex(3, 0), 0);
});

test('buildHunkView summarizes a hunk and renders escaped rows', () => {
  const view = buildHunkView(SAMPLE_DIFF_PARSED, 0, []);
  assert.equal(view.hunkIndex, 0);
  assert.equal(view.hunkCount, 6);
  assert.equal(view.file, 'site/js/protocol-data.js');
  assert.equal(view.label, 'Hunk 1 / 6');
  assert.equal(view.hunkStats, '+3 −0');
  assert.match(view.rowsHtml, /class="dc-diff-row is-add"/);
  assert.match(view.rowsHtml, /class="dc-diff-row is-context"/);
  const wrapped = buildHunkView(SAMPLE_DIFF_PARSED, 99, []);
  assert.equal(wrapped.hunkIndex, 3);
  assert.equal(wrapped.label, 'Hunk 4 / 6');
  assert.equal(wrapped.file, 'tools/verify-site.mjs');

  const empty = buildHunkView({ hunks: [] }, 0, []);
  assert.equal(empty.hunkCount, 0);
  assert.equal(empty.hunk, null);
  assert.equal(empty.label, 'No hunks');
  assert.match(empty.rowsHtml, /No unified diff hunks/);
});

test('renderDiffRows renders inline review threads and escapes comment text', () => {
  const hunk = SAMPLE_DIFF_PARSED.hunks[0];
  const addRow = hunk.rows.find((r) => r.type === 'add');
  const html = renderDiffRows(hunk, new Map([[addRow.id, { id: addRow.id, text: '<img src=x onerror=alert(1)> & "quote"' }]]));
  assert.match(html, /has-comment/);
  assert.match(html, /aria-pressed="true"/);
  assert.match(html, /dc-comment-badge/);
  assert.match(html, /dc-diff-thread/);
  assert.ok(!html.includes('<img src=x'), 'comment html is escaped');
  assert.match(html, /&lt;img src=x onerror=alert\(1\)&gt; &amp; &quot;quote&quot;/);
  assert.equal((html.match(/data-dc-row="/g) || []).length, hunk.rows.length);
});

/* ═══════════════════════════════════════════════════════════════════════════
   5. Teleprompter engine — stepTeleprompter & alignVoiceWords
   ═══════════════════════════════════════════════════════════════════════════ */

test('createTeleprompterState builds normalized default state', () => {
  const state = createTeleprompterState();
  assert.equal(state.script, TELEPROMPTER_SCRIPT);
  assert.equal(state.words.length, 58);
  assert.equal(state.wordCount, 58);
  assert.equal(state.wpm, DEFAULT_WPM);
  assert.equal(state.playing, true);
  assert.equal(state.position, 0);
  assert.equal(state.wordIndex, 0);
  assert.equal(state.progress, 0);
  assert.equal(state.completed, false);
  assert.equal(state.elapsedSec, 0);
  assert.equal(state.voiceHits, 0);
  assert.equal(state.voiceMisses, 0);
  assert.equal(state.matchedWords, 0);
  assert.equal(state.lastVoiceText, '');
  assert.equal(state.words[0], 'Welcome');
  assert.equal(state.words[1], 'to');
});

test('clampWpm enforces the 80–240 WPM range and falls back on invalid input', () => {
  assert.equal(clampWpm(150), 150);
  assert.equal(clampWpm(150, 120), 150);
  assert.equal(clampWpm(10), 80);
  assert.equal(clampWpm(-50), 80);
  assert.equal(clampWpm(999), 240);
  assert.equal(clampWpm('200'), 200);
  assert.equal(clampWpm('fast', 130), 130);
  assert.equal(clampWpm(null, 160), 160);
  assert.equal(clampWpm(undefined, 90), 90);
  assert.equal(clampWpm(1000, 1000), 240);
  assert.equal(createTeleprompterState({ wpm: 5 }).wpm, 80);
  assert.equal(createTeleprompterState({ wpm: 900 }).wpm, 240);
});

test('stepTeleprompter advances words at the configured WPM', () => {
  const state = createTeleprompterState({ script: 'one two three four five six', wpm: 120, playing: true });
  const next = stepTeleprompter(state, 1);
  approx(next.position, 2);
  assert.equal(next.wordIndex, 2);
  approx(next.progress, 2 / 6);
  approx(next.elapsedSec, 1);
  assert.equal(next.completed, false);
  assert.equal(next.playing, true);
  assert.deepEqual(next.words, ['one', 'two', 'three', 'four', 'five', 'six']);
});

test('stepTeleprompter honors boundary speeds 80 and 240 WPM', () => {
  const fast = stepTeleprompter(createTeleprompterState({ words: ['a', 'b', 'c', 'd', 'e', 'f'], wpm: 240 }), 0.5);
  approx(fast.position, 2);
  assert.equal(fast.wordIndex, 2);

  const slow = stepTeleprompter(createTeleprompterState({ words: ['a', 'b', 'c', 'd', 'e', 'f'], wpm: 80 }), 0.75);
  approx(slow.position, 1);
  assert.equal(slow.wordIndex, 1);

  // Out-of-range WPM values are clamped before stepping.
  const clampedHigh = stepTeleprompter(createTeleprompterState({ words: ['a', 'b', 'c', 'd', 'e', 'f'], wpm: 9999 }), 0.5);
  approx(clampedHigh.position, 2);
  const clampedLow = stepTeleprompter(createTeleprompterState({ words: ['a', 'b', 'c', 'd', 'e', 'f'], wpm: 1 }), 3);
  approx(clampedLow.position, 4);
});

test('stepTeleprompter does not advance while paused or for invalid dt', () => {
  const paused = createTeleprompterState({ script: 'one two three four', wpm: 120, playing: false });
  const still = stepTeleprompter(paused, 5);
  assert.equal(still.position, 0);
  assert.equal(still.elapsedSec, 0);
  assert.equal(still.playing, false);

  const playing = createTeleprompterState({ script: 'one two three four', wpm: 120, playing: true });
  for (const dt of [0, -1, NaN, Infinity, 'abc', null, undefined]) {
    const same = stepTeleprompter(playing, dt);
    assert.equal(same.position, 0, `dt=${String(dt)} does not move`);
    assert.equal(same.elapsedSec, 0);
  }
});

test('stepTeleprompter completes the script and stops playing', () => {
  const state = createTeleprompterState({ script: 'one two three four', wpm: 120 });
  const half = stepTeleprompter(state, 1);
  approx(half.position, 2);
  const done = stepTeleprompter(half, 1);
  assert.equal(done.completed, true);
  assert.equal(done.playing, false);
  assert.equal(done.position, 4);
  assert.equal(done.wordIndex, 4);
  assert.equal(done.progress, 1);
  approx(done.elapsedSec, 2);
  const after = stepTeleprompter(done, 10);
  assert.equal(after.position, 4);
  assert.equal(after.elapsedSec, 2);
  assert.equal(after.completed, true);
});

test('stepTeleprompter only charges elapsed time until the script ends', () => {
  const state = createTeleprompterState({ script: 'one two', wpm: 120 });
  const done = stepTeleprompter(state, 5);
  assert.equal(done.completed, true);
  assert.equal(done.position, 2);
  approx(done.elapsedSec, 1, 1e-9);
  // Partial steps charge only the time actually used.
  const longer = createTeleprompterState({ script: 'one two three four', wpm: 120, playing: true });
  const first = stepTeleprompter(longer, 0.5);
  approx(first.position, 1);
  approx(first.elapsedSec, 0.5);
  approx(first.progress, 0.25);
});

test('empty scripts are complete immediately and never throw', () => {
  const empty = createTeleprompterState({ script: '', wpm: 120 });
  assert.equal(empty.wordCount, 0);
  assert.equal(empty.completed, true);
  assert.equal(empty.playing, false);
  assert.equal(empty.progress, 1);
  assert.equal(empty.wordIndex, 0);
  const stepped = stepTeleprompter(empty, 1);
  assert.equal(stepped.completed, true);
  assert.equal(stepped.position, 0);

  const words = createTeleprompterState({ words: ['alpha', 'beta', 'gamma'], wpm: 180 });
  assert.equal(words.script, 'alpha beta gamma');
  assert.equal(words.wordCount, 3);
  assert.equal(words.words[2], 'gamma');
});

test('stepTeleprompter is pure and preserves voice counters', () => {
  const state = createTeleprompterState({ script: 'one two three four five', wpm: 120, playing: true });
  const snapshot = JSON.parse(JSON.stringify(state));
  Object.freeze(state);
  const next = stepTeleprompter(state, 0.5);
  assert.deepEqual(state, snapshot, 'input state is untouched');
  assert.ok(next !== state);
  approx(next.position, 1);

  const voiced = { ...state, voiceHits: 3, voiceMisses: 2, matchedWords: 2, lastVoiceText: 'one two' };
  const stepped = stepTeleprompter(voiced, 1);
  assert.equal(stepped.voiceHits, 3);
  assert.equal(stepped.voiceMisses, 2);
  assert.equal(stepped.matchedWords, 2);
  assert.equal(stepped.lastVoiceText, 'one two');
});

test('normalizeWordToken and tokenizeWords normalize case, accents and punctuation', () => {
  assert.equal(normalizeWordToken('Blood,'), 'blood');
  assert.equal(normalizeWordToken('AURA!'), 'aura');
  assert.equal(normalizeWordToken('café'), 'cafe');
  assert.equal(normalizeWordToken('“Spatial”'), 'spatial');
  assert.equal(normalizeWordToken('18°'), '18');
  assert.equal(normalizeWordToken('—'), '');
  assert.deepEqual(tokenizeWords('  Welcome,   to BLOOD aura!  '), ['welcome', 'to', 'blood', 'aura']);
  assert.deepEqual(tokenizeWords(''), []);
  assert.deepEqual(tokenizeWords(null), []);
});

test('alignVoiceWords snaps forward when the opening phrase is spoken', () => {
  const base = createTeleprompterState({ wpm: 150, playing: true });
  const aligned = alignVoiceWords(base, 'Welcome to Blood Aura');
  assert.equal(aligned.position, 4);
  assert.equal(aligned.wordIndex, 4);
  assert.equal(aligned.matchedWords, 4);
  assert.equal(aligned.lastDeltaWords, 4);
  assert.equal(aligned.voiceHits, 1);
  assert.equal(aligned.voiceMisses, 0);
  assert.equal(aligned.lastVoiceText, 'Welcome to Blood Aura');
  assert.equal(aligned.lastVoiceText === undefined, false);
  approx(aligned.elapsedSec, (4 * 60) / 150);
  assert.equal(aligned.completed, false);
  assert.equal(aligned.playing, true);
});

test('teleprompter state accepts wordIndex-only callers and array transcripts', () => {
  const indexOnly = normalizeTeleprompterState({ script: 'one two three four five', wpm: 120, playing: true, wordIndex: 3 });
  assert.equal(indexOnly.position, 3);
  assert.equal(indexOnly.wordIndex, 3);
  approx(stepTeleprompter(indexOnly, 0.5).position, 4);
  // The cursor sits on "four" (index 3): a transcript ending in "three four"
  // locks onto its trailing "four" and snaps to index 4.
  const overlap = alignVoiceWords(indexOnly, ['three', 'four']);
  assert.equal(overlap.position, 4);
  assert.equal(overlap.matchedWords, 1);
  assert.equal(alignVoiceWords(indexOnly, ['four', 'five']).position, 5);
  assert.equal(alignVoiceWords(indexOnly, 'one two').position, 3, 'stale words are not matched');
  assert.equal(alignVoiceWords(indexOnly, 'one two').voiceMisses, 1);
  assert.equal(alignVoiceWords(indexOnly, 'five').matchedWords, 1);
});

test('alignVoiceWords ignores case, punctuation and extra whitespace', () => {
  const base = createTeleprompterState({ wpm: 150 });
  const aligned = alignVoiceWords(base, '  WELCOME,   to  BLOOD   AURA!! ');
  assert.equal(aligned.position, 4);
  assert.equal(aligned.matchedWords, 4);
  assert.equal(aligned.voiceHits, 1);
});

test('alignVoiceWords advances on a single next word', () => {
  const state = normalizeTeleprompterState({ ...createTeleprompterState(), position: 2 });
  const aligned = alignVoiceWords(state, 'Blood');
  assert.equal(aligned.position, 3);
  assert.equal(aligned.wordIndex, 3);
  assert.equal(aligned.matchedWords, 1);
  assert.equal(aligned.lastDeltaWords, 1);
  assert.equal(aligned.voiceHits, 1);
});

test('alignVoiceWords matches the trailing transcript that overlaps prior words', () => {
  const state = normalizeTeleprompterState({ ...createTeleprompterState(), position: 3 });
  // Script words 3.. are "Aura, the spatial OS ..."; transcript includes earlier words.
  const aligned = alignVoiceWords(state, 'Welcome to Blood Aura the');
  assert.equal(aligned.position, 5);
  assert.equal(aligned.wordIndex, 5);
  assert.equal(aligned.matchedWords, 2);
  assert.equal(aligned.lastDeltaWords, 2);
  assert.equal(aligned.voiceHits, 1);
});

test('alignVoiceWords skips ahead when the speaker omits upcoming words', () => {
  const base = createTeleprompterState({ wpm: 150, playing: false });
  const skipped = alignVoiceWords(base, 'Blood Aura');
  assert.equal(skipped.position, 4);
  assert.equal(skipped.matchedWords, 2);
  assert.equal(skipped.voiceHits, 1);

  const further = alignVoiceWords(base, 'OS for');
  assert.equal(further.position, 8);
  assert.equal(further.matchedWords, 2);
  assert.equal(further.wordIndex, 8);
});

test('alignVoiceWords only looks ahead within VOICE_LOOKAHEAD_WORDS', () => {
  const words = Array.from({ length: 14 }, (_, i) => `w${i}`);
  const state = createTeleprompterState({ words, wpm: 150 });
  assert.equal(VOICE_LOOKAHEAD_WORDS, 8);
  const near = alignVoiceWords(state, 'w8');
  assert.equal(near.position, 9);
  assert.equal(near.matchedWords, 1);
  const far = alignVoiceWords(state, 'w12');
  assert.equal(far.position, 0);
  assert.equal(far.matchedWords, 0);
  assert.equal(far.voiceMisses, 1);
});

test('alignVoiceWords never rewinds on stale speech', () => {
  const state = normalizeTeleprompterState({ ...createTeleprompterState(), position: 10 });
  const stale = alignVoiceWords(state, 'Welcome to Blood Aura');
  assert.equal(stale.position, 10);
  assert.equal(stale.wordIndex, 10);
  assert.equal(stale.matchedWords, 0);
  assert.equal(stale.voiceHits, 0);
  assert.equal(stale.voiceMisses, 1);
  assert.equal(stale.lastVoiceText, 'Welcome to Blood Aura');
});

test('alignVoiceWords records misses without moving the cursor', () => {
  const base = createTeleprompterState({ wpm: 150, playing: true });
  const missed = alignVoiceWords(base, 'banana split');
  assert.equal(missed.position, 0);
  assert.equal(missed.wordIndex, 0);
  assert.equal(missed.matchedWords, 0);
  assert.equal(missed.lastDeltaWords, 0);
  assert.equal(missed.voiceHits, 0);
  assert.equal(missed.voiceMisses, 1);
  assert.equal(missed.lastVoiceText, 'banana split');
  const missedAgain = alignVoiceWords(missed, 'still wrong');
  assert.equal(missedAgain.voiceMisses, 2);
  assert.equal(missedAgain.position, 0);
});

test('alignVoiceWords ignores empty speech without counting a miss', () => {
  const base = createTeleprompterState({ wpm: 150 });
  for (const empty of ['', '   ', '—', null, undefined]) {
    const same = alignVoiceWords(base, empty);
    assert.equal(same.position, 0);
    assert.equal(same.voiceHits, 0);
    assert.equal(same.voiceMisses, 0);
    assert.equal(same.matchedWords, 0);
    assert.equal(same.lastVoiceText, '');
  }
});

test('alignVoiceWords completes the script when the last words are spoken', () => {
  const base = createTeleprompterState({ script: 'One two three', wpm: 150, playing: true });
  const done = alignVoiceWords(base, 'one two three');
  assert.equal(done.position, 3);
  assert.equal(done.wordIndex, 3);
  assert.equal(done.completed, true);
  assert.equal(done.playing, false);
  assert.equal(done.progress, 1);
  assert.equal(done.voiceHits, 1);
  assert.equal(done.matchedWords, 3);
  approx(done.elapsedSec, (3 * 60) / 150);
  const later = alignVoiceWords(done, 'one two three');
  assert.equal(later.position, 3);
  assert.equal(later.voiceMisses, 1);
});

test('alignVoiceWords supports sequential lock-ons and is pure', () => {
  let state = createTeleprompterState({ wpm: 150, playing: true });
  const snapshot = JSON.parse(JSON.stringify(state));
  Object.freeze(state);
  state = alignVoiceWords(state, 'Welcome to Blood Aura');
  assert.equal(state.voiceHits, 1);
  state = alignVoiceWords(state, 'the spatial OS');
  assert.equal(state.position, 7);
  assert.equal(state.voiceHits, 2);
  assert.equal(state.matchedWords, 3);
  state = alignVoiceWords(state, 'for XREAL Aura');
  assert.equal(state.position, 10);
  assert.equal(state.voiceHits, 3);
  assert.equal(state.voiceMisses, 0);
  assert.ok(state.match === undefined);
  const fresh = createTeleprompterState({ wpm: 150, playing: true });
  assert.deepEqual(fresh, snapshot, 'original state untouched');
});

test('describePrompterStatus summarizes idle, lock, miss and complete states', () => {
  const base = createTeleprompterState({ wpm: 150 });
  assert.equal(describePrompterStatus(base), 'Voice sync idle · word 1 of 58 · 58 words left');

  const locked = alignVoiceWords(base, 'Welcome to Blood Aura');
  assert.equal(describePrompterStatus(locked), 'Voice sync locked 4 words → word 4 of 58');

  const single = alignVoiceWords(normalizeTeleprompterState({ ...base, position: 4 }), 'the');
  assert.equal(describePrompterStatus(single), 'Voice sync locked 1 word → word 5 of 58');

  const missed = alignVoiceWords(base, 'banana split');
  assert.equal(describePrompterStatus(missed), 'Voice sync missed "banana split" · still on word 1');

  const small = createTeleprompterState({ script: 'a b c d e', wpm: 150 });
  const done = alignVoiceWords(small, 'a b c d e');
  assert.equal(describePrompterStatus(done), 'Script complete · 5 words · 1 voice lock');

  const partial = normalizeTeleprompterState({ ...small, position: 2 });
  assert.equal(describePrompterStatus(partial), 'Voice sync idle · word 3 of 5 · 3 words left');
});

test('renderPrompterColumn marks spoken, current and upcoming words and escapes HTML', () => {
  const state = createTeleprompterState({ words: ['One', '<b>two</b>', 'three', 'four', 'five'], wpm: 150 });
  const atTwo = normalizeTeleprompterState({ ...state, position: 2 });
  const html = renderPrompterColumn(atTwo);
  assert.equal((html.match(/class="dc-word /g) || []).length, 5);
  assert.match(html, /class="dc-word is-spoken" data-dc-word="0">One<\/span>/);
  assert.match(html, /class="dc-word is-spoken" data-dc-word="1">/);
  assert.match(html, /class="dc-word is-current" data-dc-word="2" aria-current="true">three<\/span>/);
  assert.match(html, /class="dc-word is-upcoming" data-dc-word="3">four<\/span>/);
  assert.match(html, /class="dc-word is-upcoming" data-dc-word="4">five<\/span>/);
  assert.ok(!html.includes('<b>two</b>'), 'raw HTML words are escaped');
  assert.match(html, /&lt;b&gt;two&lt;\/b&gt;/);

  const done = normalizeTeleprompterState({ ...state, position: 5 });
  const doneHtml = renderPrompterColumn(done);
  assert.equal((doneHtml.match(/is-spoken/g) || []).length, 5);
  assert.ok(!doneHtml.includes('is-current'));

  assert.match(renderPrompterColumn(createTeleprompterState({ script: '' })), /No script loaded/);
});

/* ═══════════════════════════════════════════════════════════════════════════
   6. Markup, state factory, CSS injection
   ═══════════════════════════════════════════════════════════════════════════ */

test('normalizeTabId accepts canonical ids, aliases and rejects unknown values', () => {
  assert.equal(normalizeTabId('terminal'), 'terminal');
  assert.equal(normalizeTabId('SSH'), 'terminal');
  assert.equal(normalizeTabId('diff'), 'diff');
  assert.equal(normalizeTabId('reviewer'), 'diff');
  assert.equal(normalizeTabId('teleprompter'), 'prompter');
  assert.equal(normalizeTabId('  Prompter  '), 'prompter');
  assert.equal(normalizeTabId('settings'), null);
  assert.equal(normalizeTabId(''), null);
  assert.equal(normalizeTabId(null), null);
  assert.equal(normalizeTabId(3), null);
});

test('createDevCockpitState applies defaults, aliases and safety clamps', () => {
  const state = createDevCockpitState();
  assert.equal(state.tab, 'terminal');
  assert.equal(state.terminal.cwd, DEFAULT_CWD);
  assert.equal(state.terminal.user, DEFAULT_USER);
  assert.equal(state.terminal.host, DEFAULT_HOST);
  assert.equal(state.terminal.branch, DEFAULT_BRANCH);
  assert.equal(state.terminal.bannerVisible, true);
  assert.deepEqual(state.terminal.history, []);
  assert.equal(state.terminal.commandsRun, 0);
  assert.equal(state.diff.hunkIndex, 0);
  assert.deepEqual(state.diff.comments, []);
  assert.equal(state.prompter.playing, false);
  assert.equal(state.prompter.wpm, DEFAULT_WPM);
  assert.equal(state.prompter.wordCount, 58);

  const custom = createDevCockpitState({
    tab: 'teleprompter',
    script: 'alpha beta gamma',
    wpm: 999,
    autoPlay: true,
  });
  assert.equal(custom.tab, 'prompter');
  assert.equal(custom.prompter.wpm, 240);
  assert.equal(custom.prompter.playing, true);
  assert.equal(custom.prompter.wordCount, 3);

  const reduced = createDevCockpitState({ autoPlay: true, reducedMotion: true, banner: false });
  assert.equal(reduced.prompter.playing, false);
  assert.equal(reduced.terminal.bannerVisible, false);
  assert.equal(createDevCockpitState({ tab: 'bogus' }).tab, 'terminal');
});

test('buildDevCockpitMarkup renders three tabs, three panels and the active tab', () => {
  const state = createDevCockpitState({ tab: 'terminal' });
  const markup = buildDevCockpitMarkup(state);
  assert.match(markup, /class="dc-demo" data-dc-active-tab="terminal"/);
  assert.equal((markup.match(/data-dc-tab="/g) || []).length, 3);
  assert.equal((markup.match(/data-dc-panel="/g) || []).length, 3);
  assert.match(markup, /data-dc-tab="terminal" aria-selected="true"/);
  assert.match(markup, /data-dc-tab="diff" aria-selected="false"/);
  assert.match(markup, /data-dc-tab="prompter" aria-selected="false"/);
  assert.match(markup, /class="dc-panel dc-panel-terminal is-active" data-dc-panel="terminal"/);
  assert.match(markup, /class="dc-panel dc-panel-diff" data-dc-panel="diff"[^>]* hidden/);
  assert.match(markup, /class="dc-panel dc-panel-prompter" data-dc-panel="prompter"[^>]* hidden/);
  assert.match(markup, /Spatial SSH/);
  assert.match(markup, /Diff Reviewer/);
  assert.match(markup, /Invisible Teleprompter/);

  const prompterMarkup = buildDevCockpitMarkup(createDevCockpitState({ tab: 'diff' }));
  assert.match(prompterMarkup, /data-dc-active-tab="diff"/);
  assert.match(prompterMarkup, /data-dc-panel="diff" role="tabpanel" aria-label="Git diff reviewer">/);
  assert.ok(!prompterMarkup.includes('class="dc-panel dc-panel-terminal is-active"'));
});

test('terminal markup includes every quick command chip and the live prompt', () => {
  const markup = buildDevCockpitMarkup(createDevCockpitState());
  assert.equal((markup.match(/class="dc-chip"/g) || []).length, SHELL_COMMANDS.length);
  for (const command of SHELL_COMMANDS) {
    assert.ok(markup.includes(`data-dc-cmd="${command}"`), `chip for ${command}`);
  }
  assert.match(markup, /data-dc-prompt>dev@aura-puck:~\/blood-aura\$/);
  assert.match(markup, /data-dc-form/);
  assert.match(markup, /data-dc-term-output/);
  assert.match(markup, /data-dc-term-input/);
  assert.match(markup, /SSH ed25519 · additive #000000/);
  assert.match(markup, /#000000<\/code> additive panel/);
  assert.match(markup, /Blood Aura/);
  assert.match(markup, /Type <span class="dc-ansi dc-ansi-fg-cyan" style="color:#2ee6f6">help<\/span> for commands/);
});

test('diff markup shows the first hunk rows, PR stats and inline comment counter', () => {
  const markup = buildDevCockpitMarkup(createDevCockpitState({ tab: 'diff' }));
  assert.match(markup, /PR #119 · feat\(wave-8\): Spatial Dev Cockpit/);
  assert.match(markup, /data-dc-diff-file>site\/js\/protocol-data\.js</);
  assert.match(markup, /data-dc-hunk-label>Hunk 1 \/ 6</);
  assert.match(markup, /data-dc-comment-count>0 comments</);
  assert.match(markup, /data-dc-hunk-stats>\+3 −0</);
  assert.match(markup, /data-dc-row="0:3"/);
  assert.equal((markup.match(/data-dc-row="/g) || []).length, 9);
  assert.match(markup, /\+18</);
  assert.match(markup, /−1</);
  assert.match(markup, /4 files · 6 hunks · \+18 \/ −1 lines across the sample PR · 24 context lines/);
  assert.match(markup, /data-dc-action="diff-prev"/);
  assert.match(markup, /data-dc-action="diff-next"/);

  const commented = createDevCockpitState({ tab: 'diff' });
  commented.diff.comments.push({ id: '0:3', text: 'Nit: add a test.', type: 'add' });
  const withNote = buildDevCockpitMarkup(commented);
  assert.match(withNote, /data-dc-comment-count>1 comment</);
  assert.match(withNote, /class="dc-diff-thread" data-dc-note="0:3"/);
  assert.match(withNote, /Nit: add a test\./);
});

test('teleprompter markup exposes the 18° column, WPM slider and all controls', () => {
  const markup = buildDevCockpitMarkup(createDevCockpitState({ tab: 'prompter' }));
  assert.equal((markup.match(/class="dc-word /g) || []).length, 58);
  assert.match(markup, /Invisible teleprompter 18 degree eye-contact column/);
  assert.match(markup, /18° <span>eye-contact column<\/span>/);
  assert.match(markup, /data-dc-wpm aria-label="Teleprompter pace in words per minute"/);
  assert.match(markup, /type="range" min="80" max="240" step="5" value="150"/);
  assert.match(markup, /data-dc-wpm-out>150</);
  assert.match(markup, /data-dc-action="prompter-toggle" aria-pressed="false"/);
  assert.match(markup, /data-dc-play-label>▶ Play</);
  assert.match(markup, /Simulate Voice Sync/);
  assert.match(markup, /data-dc-action="prompter-reset"/);
  assert.match(markup, /data-dc-word-count>Word 1 of 58</);
  assert.match(markup, /data-dc-voice-status[^>]*>Voice sync idle · word 1 of 58 · 58 words left</);
  assert.match(markup, /data-dc-progress style="width:0\.0%"/);
  assert.match(markup, /80 calm/);
  assert.match(markup, /240 keynote/);

  const playing = createDevCockpitState({ tab: 'prompter', wpm: 240 });
  playing.prompter = normalizeTeleprompterState({ ...playing.prompter, playing: true, position: 2 });
  const playingMarkup = buildDevCockpitMarkup(playing);
  assert.match(playingMarkup, /data-dc-play-label>⏸ Pause</);
  assert.match(playingMarkup, /aria-pressed="true"/);
  assert.match(playingMarkup, /data-dc-wpm-out>240</);
  assert.match(playingMarkup, /data-dc-word-count>Word 3 of 58</);
  assert.match(playingMarkup, /class="dc-word is-current" data-dc-word="2" aria-current="true">Blood<\/span>/);
  assert.match(playingMarkup, /data-dc-progress style="width:3\.4%"/);
});

test('buildDevCockpitMarkup escapes hostile option strings everywhere', () => {
  const state = createDevCockpitState({
    cwd: '~/x"><img src=x onerror=alert(1)>',
    user: '<b>dev</b>',
    host: 'puck<script>',
    script: 'Hello <script>alert(1)</script> world',
    tab: 'terminal',
  });
  state.diff.comments.push({ id: '0:3', text: '<svg onload=alert(1)>', type: 'add' });
  const markup = buildDevCockpitMarkup(state);
  assert.ok(!markup.includes('<script>alert(1)'), 'script text escaped');
  assert.ok(!markup.includes('<img src=x onerror'), 'cwd escaped');
  assert.ok(!markup.includes('<b>dev</b>'), 'user escaped');
  assert.ok(!markup.includes('<svg onload'), 'comment escaped');
  assert.match(markup, /&lt;script&gt;alert\(1\)&lt;\/script&gt;/);
  assert.match(markup, /&lt;b&gt;dev&lt;\/b&gt;/);
  assert.match(markup, /&lt;svg onload=alert\(1\)&gt;/);
});

test('renderTerminalHistory replays banner and command entries with escaping', () => {
  const terminal = {
    cwd: DEFAULT_CWD,
    bannerVisible: true,
    history: [
      { command: '<b>help</b>', prompt: 'dev@aura-puck:~/blood-aura$', exitCode: 0, lines: [{ raw: 'ok', html: 'ok', plain: 'ok' }] },
    ],
  };
  const html = renderTerminalHistory(terminal);
  assert.match(html, /Blood Aura/);
  assert.match(html, /data-dc-term-entry|dc-term-entry/);
  assert.match(html, /&lt;b&gt;help&lt;\/b&gt;/);
  assert.ok(!html.includes('<b>help</b>'));
  assert.match(html, /dc-term-cmd-text/);

  const cleared = renderTerminalHistory({ ...terminal, bannerVisible: false, history: [] });
  assert.ok(!cleared.includes('Blood Aura'));
  assert.match(cleared, /&nbsp;/);
});

test('formatWpm formats integers and decimals cleanly', () => {
  assert.equal(formatWpm(150), '150');
  assert.equal(formatWpm(80), '80');
  assert.equal(formatWpm(240.4), '240');
  assert.equal(formatWpm(132.25), '132.3');
  assert.equal(formatWpm(9999), '240');
  assert.equal(formatWpm(1), '80');
});

test('DEV_COCKPIT_CSS is scoped, additive-optics black, reduced-motion aware and balanced', () => {
  assert.ok(DEV_COCKPIT_CSS.length > 5000);
  assert.ok(DEV_COCKPIT_CSS.includes('.dc-demo {'));
  assert.match(DEV_COCKPIT_CSS, /\.dc-term-screen\s*\{[^}]*background:\s*#000000/);
  assert.match(DEV_COCKPIT_CSS, /\.dc-term-frame\s*\{[^}]*background:\s*var\(--dc-black\)/);
  assert.match(DEV_COCKPIT_CSS, /\.dc-column\s*\{[^}]*max-width:\s*270px/);
  assert.match(DEV_COCKPIT_CSS, /@media \(prefers-reduced-motion: reduce\)/);
  assert.match(DEV_COCKPIT_CSS, /@keyframes dc-panel-in/);
  assert.match(DEV_COCKPIT_CSS, /@keyframes dc-pulse/);
  assert.ok(!DEV_COCKPIT_CSS.includes('${'), 'no unresolved template placeholders');
  const opens = (DEV_COCKPIT_CSS.match(/\{/g) || []).length;
  const closes = (DEV_COCKPIT_CSS.match(/\}/g) || []).length;
  assert.equal(opens, closes, 'CSS braces balance');
  // Every top-level selector block is prefixed with the scoped .dc- namespace.
  const selectors = DEV_COCKPIT_CSS
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .split('}')
    .map((chunk) => chunk.split('{')[0].trim())
    .filter((sel) => sel && !sel.startsWith('@') && !sel.startsWith('from') && !sel.startsWith('to') && !/^\d+%/.test(sel));
  for (const selector of selectors) {
    const parts = selector.split(',').map((part) => part.trim()).filter(Boolean);
    for (const part of parts) {
      if (part.startsWith('0%') || part.startsWith('50%') || part.startsWith('100%')) continue;
      assert.match(part, /^\.dc-/, `selector is scoped: ${part}`);
    }
  }
});

test('ensureDevCockpitStyles is null-safe and injects the stylesheet once per document', () => {
  assert.equal(ensureDevCockpitStyles(null), null);
  assert.equal(ensureDevCockpitStyles(undefined), null);
  assert.equal(ensureDevCockpitStyles({}), null);

  const doc = createMockDocument();
  const first = ensureDevCockpitStyles(doc);
  assert.ok(first);
  assert.equal(first.id, DEV_COCKPIT_STYLE_ID);
  assert.equal(first.textContent, DEV_COCKPIT_CSS);
  assert.equal(doc._headChildren.length, 1);
  const second = ensureDevCockpitStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1);
});

test('prefersReducedMotion reads matchMedia safely', () => {
  assert.equal(prefersReducedMotion(null), false);
  assert.equal(prefersReducedMotion({}), false);
  assert.equal(prefersReducedMotion({ defaultView: { matchMedia: () => ({ matches: true }) } }), true);
  assert.equal(prefersReducedMotion({ defaultView: { matchMedia: () => ({ matches: false }) } }), false);
  assert.equal(prefersReducedMotion({ defaultView: { matchMedia: () => { throw new Error('nope'); } } }), false);
});

/* ═══════════════════════════════════════════════════════════════════════════
   7. mountDevCockpitDemo — interactive controller & lifecycle
   ═══════════════════════════════════════════════════════════════════════════ */

test('mountDevCockpitDemo returns null for missing or unresolvable containers', () => {
  assert.equal(mountDevCockpitDemo(null), null);
  assert.equal(mountDevCockpitDemo(undefined), null);
  assert.equal(mountDevCockpitDemo(''), null);
  assert.equal(mountDevCockpitDemo('#missing'), null, 'selector strings need a real DOM');
  assert.equal(mountDevCockpitDemo(42), null);
});

test('mountDevCockpitDemo works even without a document (headless container)', () => {
  const container = createMockContainer(null);
  const demo = mountDevCockpitDemo(container, { autoPlay: false });
  assert.ok(demo);
  assert.match(container.innerHTML, /class="dc-demo"/);
  assert.equal(demo.getState().tab, 'terminal');
  assert.equal((container._listeners.get('click') || []).length, 1);
  demo.destroy();
  assert.equal(container.innerHTML, '');
});

test('mountDevCockpitDemo wires markup, styles, listeners and the initial state', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountDevCockpitDemo(container, { autoPlay: false });
  assert.ok(demo);
  assert.equal(doc._headChildren.length, 1, 'stylesheet injected into document head');
  assert.match(container.innerHTML, /class="dc-demo" data-dc-active-tab="terminal"/);
  assert.match(container.innerHTML, /data-dc-tab="terminal"/);
  for (const type of ['click', 'submit', 'input', 'change']) {
    assert.equal((container._listeners.get(type) || []).length, 1, `${type} listener attached`);
  }
  const state = demo.getState();
  assert.deepEqual(Object.keys(state).sort(), ['diff', 'prompter', 'tab', 'terminal']);
  assert.equal(state.tab, 'terminal');
  assert.equal(state.terminal.cwd, DEFAULT_CWD);
  assert.equal(state.terminal.history.length, 0);
  assert.equal(state.diff.hunkIndex, 0);
  assert.equal(state.diff.hunkCount, 6);
  assert.equal(state.diff.commentCount, 0);
  assert.equal(state.diff.file, 'site/js/protocol-data.js');
  assert.equal(state.diff.totalAdditions, 18);
  assert.equal(state.diff.totalDeletions, 1);
  assert.equal(state.prompter.wordCount, 58);
  assert.equal(state.prompter.playing, false);
  assert.equal(state.prompter.wpm, 150);

  // getState returns snapshots, not live internal references.
  state.prompter.words.push('mutated');
  state.diff.comments.push({ id: 'x' });
  state.terminal.history.push({ command: 'fake' });
  const fresh = demo.getState();
  assert.equal(fresh.prompter.words.length, 58);
  assert.equal(fresh.diff.comments.length, 0);
  assert.equal(fresh.terminal.history.length, 0);
  demo.destroy();
});

test('controller exposes the required public API', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  for (const method of ['setTab', 'runCommand', 'stepPrompter', 'syncVoice', 'nextHunk', 'getState', 'destroy']) {
    assert.equal(typeof demo[method], 'function', `${method} is a function`);
  }
  demo.destroy();
});

test('setTab switches tabs, accepts aliases and rejects unknown tabs', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  assert.equal(demo.setTab('diff'), 'diff');
  assert.equal(demo.getState().tab, 'diff');
  assert.equal(demo.setTab('teleprompter'), 'prompter');
  assert.equal(demo.getState().tab, 'prompter');
  assert.equal(demo.setTab('ssh'), 'terminal');
  assert.equal(demo.getState().tab, 'terminal');
  assert.equal(demo.setTab('nope'), null);
  assert.equal(demo.getState().tab, 'terminal');
  assert.equal(demo.setTab(null), null);
  demo.destroy();
});

test('runCommand executes shell commands, records history and clears on clear', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false, script: 'one two three four' });
  const version = demo.runCommand('blood --version');
  assert.equal(version.exitCode, 0);
  assert.match(version.plain, /blood 0\.0\.25/);
  assert.equal(demo.getState().terminal.history.length, 1);
  assert.equal(demo.getState().terminal.history[0].command, 'blood --version');
  assert.equal(demo.getState().terminal.commandsRun, 1);
  assert.equal(demo.getState().terminal.lastExitCode, 0);

  const missing = demo.runCommand('sudo make me a sandwich');
  assert.equal(missing.exitCode, 127);
  assert.equal(demo.getState().terminal.lastExitCode, 127);
  assert.equal(demo.getState().terminal.history.length, 2);
  assert.equal(demo.getState().terminal.commandsRun, 2);

  // Empty submits do not pollute history or the run counter.
  const empty = demo.runCommand('   ');
  assert.equal(empty.exitCode, 0);
  assert.equal(demo.getState().terminal.history.length, 2);
  assert.equal(demo.getState().terminal.commandsRun, 2);

  const cleared = demo.runCommand('clear');
  assert.equal(cleared.clear, true);
  assert.equal(demo.getState().terminal.history.length, 0);
  assert.equal(demo.getState().terminal.bannerVisible, false);
  assert.equal(demo.getState().terminal.commandsRun, 2);
  assert.equal(demo.runCommand('uname -a').exitCode, 0);
  assert.equal(demo.getState().terminal.history.length, 1);
  demo.destroy();
});

test('runCommand accepts custom initial terminal state via options', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), {
    cwd: '/work/lab',
    user: 'maya',
    host: 'puck-07',
    branch: 'feat/teleprompter',
    version: '1.2.3',
    autoPlay: false,
  });
  const result = demo.runCommand('blood --version');
  assert.equal(result.prompt, 'maya@puck-07:/work/lab$');
  assert.match(result.plain, /blood 1\.2\.3/);
  assert.equal(demo.getState().terminal.user, 'maya');
  assert.match(demo.runCommand('git status').plain, /On branch feat\/teleprompter/);
  demo.destroy();
});

test('runCommand caps terminal history at MAX_TERMINAL_ENTRIES', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  for (let i = 0; i < MAX_TERMINAL_ENTRIES + 8; i += 1) demo.runCommand('uptime');
  const history = demo.getState().terminal.history;
  assert.equal(history.length, MAX_TERMINAL_ENTRIES);
  assert.equal(demo.getState().terminal.commandsRun, MAX_TERMINAL_ENTRIES + 8);
  demo.destroy();
});

test('nextHunk cycles forward with wraparound and returns focused hunk details', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  const first = demo.nextHunk();
  assert.equal(first.hunkIndex, 1);
  assert.equal(first.index, 1);
  assert.equal(first.hunkCount, 6);
  assert.equal(first.file, 'site/js/protocol-data.js');
  assert.equal(first.header, SAMPLE_DIFF_PARSED.hunks[1].header);
  assert.equal(first.additions, 1);
  assert.equal(first.deletions, 1);
  assert.equal(demo.getState().diff.hunkIndex, 1);
  assert.equal(demo.getState().diff.hunkLabel, 'Hunk 2 / 6');

  for (let i = 0; i < 4; i += 1) demo.nextHunk();
  assert.equal(demo.getState().diff.hunkIndex, 5);
  assert.equal(demo.getState().diff.file, 'site/js/dev-cockpit-demo.js');
  const wrapped = demo.nextHunk();
  assert.equal(wrapped.hunkIndex, 0);
  assert.equal(demo.getState().diff.hunkIndex, 0);
  assert.equal(demo.getState().diff.file, 'site/js/protocol-data.js');

  // Returned rows are snapshots; mutating them cannot corrupt the parsed diff.
  first.rows[0].text = 'mutated';
  assert.notEqual(demo.parsed.hunks[1].rows[0].text, 'mutated');
  demo.destroy();
});

test('prevHunk walks backwards with wraparound', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  const wrapped = demo.prevHunk();
  assert.equal(wrapped.hunkIndex, 5);
  assert.equal(demo.getState().diff.hunkIndex, 5);
  const back = demo.prevHunk();
  assert.equal(back.hunkIndex, 4);
  assert.equal(demo.getState().diff.hunkIndex, 4);
  demo.destroy();
});

test('toggleComment adds and removes inline review notes with a live counter', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  const addRow = SAMPLE_DIFF_PARSED.hunks[0].rows.find((row) => row.type === 'add');
  const added = demo.toggleComment(addRow.id);
  assert.ok(added);
  assert.equal(added.id, addRow.id);
  assert.equal(added.hunkIndex, 0);
  assert.equal(added.file, 'site/js/protocol-data.js');
  assert.equal(added.lineNumber, addRow.newLine);
  assert.equal(added.side, 'new');
  assert.equal(added.text, 'Review note: confirm this addition is covered by node --test.');
  assert.equal(demo.getState().diff.commentCount, 1);
  assert.equal(demo.getState().diff.comments.length, 1);

  const delRow = SAMPLE_DIFF_PARSED.hunks[1].rows.find((row) => row.type === 'del');
  const custom = demo.toggleComment(delRow.id, '  Check the en-GB fallback.  ');
  assert.equal(custom.text, 'Check the en-GB fallback.');
  assert.equal(custom.side, 'old');
  assert.equal(custom.lineNumber, delRow.oldLine);
  assert.equal(demo.getState().diff.commentCount, 2);

  // Note rows and unknown ids cannot be commented.
  assert.equal(demo.toggleComment('999:999'), null);
  assert.equal(demo.getState().diff.commentCount, 2);

  // Toggling the same row removes its note.
  assert.equal(demo.toggleComment(addRow.id), null);
  assert.equal(demo.getState().diff.commentCount, 1);
  assert.equal(demo.getState().diff.comments[0].id, delRow.id);
  demo.destroy();
});

test('stepPrompter manually advances while paused and preserves the paused flag', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), {
    autoPlay: false,
    script: 'one two three four five six seven eight nine ten',
    wpm: 120,
  });
  assert.equal(demo.getState().prompter.playing, false);
  const stepped = demo.stepPrompter(1);
  approx(stepped.position, 2);
  assert.equal(stepped.wordIndex, 2);
  assert.equal(stepped.playing, false);
  assert.equal(demo.getState().prompter.playing, false);
  approx(demo.getState().prompter.elapsedSec, 1);

  const tiny = demo.stepPrompter();
  approx(tiny.position, 2.2);
  const notMoved = demo.stepPrompter(0);
  approx(notMoved.position, 2.2);
  const negative = demo.stepPrompter(-2);
  approx(negative.position, 2.2);

  const done = demo.stepPrompter(100);
  assert.equal(done.completed, true);
  assert.equal(done.position, 10);
  assert.equal(done.playing, false);
  assert.equal(demo.getState().prompter.completed, true);
  demo.destroy();
});

test('syncVoice with no argument simulates the next three script words', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  const first = demo.syncVoice();
  assert.equal(first.position, 3);
  assert.equal(first.wordIndex, 3);
  assert.equal(first.matchedWords, 3);
  assert.equal(first.voiceHits, 1);
  assert.equal(first.lastVoiceText, 'Welcome to Blood');
  assert.equal(first.playing, false);

  const second = demo.syncVoice();
  assert.equal(second.position, 6);
  assert.equal(second.matchedWords, 3);
  assert.equal(second.voiceHits, 2);
  assert.equal(second.lastVoiceText, 'Aura, the spatial');
  assert.match(describePrompterStatus(second), /^Voice sync locked 3 words → word 6 of 58$/);
  demo.destroy();
});

test('syncVoice accepts explicit spoken words and ignores misses', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  const hit = demo.syncVoice('WELCOME, to blood aura!');
  assert.equal(hit.position, 4);
  assert.equal(hit.matchedWords, 4);
  assert.equal(hit.voiceHits, 1);
  assert.equal(hit.voiceMisses, 0);

  const miss = demo.syncVoice('completely unrelated words');
  assert.equal(miss.position, 4);
  assert.equal(miss.matchedWords, 0);
  assert.equal(miss.voiceMisses, 1);
  assert.equal(miss.lastVoiceText, 'completely unrelated words');
  assert.match(describePrompterStatus(miss), /^Voice sync missed "completely unrelated words" · still on word 5$/);

  const empty = demo.syncVoice('');
  assert.equal(empty.position, 4);
  assert.equal(empty.voiceHits, 1);
  assert.equal(empty.voiceMisses, 1);

  const next = demo.syncVoice('the spatial OS');
  assert.equal(next.position, 7);
  assert.equal(next.voiceHits, 2);
  demo.destroy();
});

test('syncVoice completes the script and stops playback at the last word', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), {
    autoPlay: false,
    script: 'Alpha beta gamma delta',
    wpm: 120,
  });
  demo.syncVoice('alpha beta');
  assert.equal(demo.getState().prompter.position, 2);
  const done = demo.syncVoice('gamma delta');
  assert.equal(done.position, 4);
  assert.equal(done.completed, true);
  assert.equal(done.playing, false);
  assert.equal(demo.getState().prompter.completed, true);
  const after = demo.syncVoice();
  assert.equal(after.position, 4);
  assert.equal(after.voiceHits, 2);
  demo.destroy();
});

test('setWpm clamps pace within 80–240 and updates the prompter state', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });
  assert.equal(demo.setWpm(210), 210);
  assert.equal(demo.getState().prompter.wpm, 210);
  assert.equal(demo.setWpm(999), 240);
  assert.equal(demo.setWpm(10), 80);
  assert.equal(demo.setWpm('not-a-number'), 80);
  assert.equal(demo.getState().prompter.wpm, 80);
  assert.equal(demo.setWpm(132.5), 132.5);
  // Changing pace while mid-script keeps progress and playing flag intact.
  demo.stepPrompter(1);
  const before = demo.getState().prompter.position;
  demo.setWpm(200);
  assert.equal(demo.getState().prompter.position, before);
  assert.equal(demo.getState().prompter.playing, false);
  demo.destroy();
});

test('togglePlayback starts and pauses, and resetPrompter restores the script start', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), {
    autoPlay: false,
    script: 'one two three four five six',
    wpm: 120,
  });
  const playing = demo.togglePlayback();
  assert.equal(playing.playing, true);
  assert.equal(demo.getState().prompter.playing, true);
  const paused = demo.togglePlayback();
  assert.equal(paused.playing, false);
  assert.equal(demo.getState().prompter.playing, false);

  demo.syncVoice('one two three');
  assert.equal(demo.getState().prompter.position, 3);
  const reset = demo.resetPrompter();
  assert.equal(reset.position, 0);
  assert.equal(reset.playing, false);
  assert.equal(reset.voiceHits, 0);
  assert.equal(reset.wordCount, 6);
  assert.equal(demo.getState().prompter.position, 0);

  // Playing from a completed script restarts it from the top.
  demo.stepPrompter(99);
  assert.equal(demo.getState().prompter.completed, true);
  const restarted = demo.togglePlayback();
  assert.equal(restarted.position, 0);
  assert.equal(restarted.completed, false);
  assert.equal(restarted.playing, true);
  demo.destroy();
});

test('click delegation handles tabs, chips, actions and diff rows', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountDevCockpitDemo(container, { autoPlay: false });
  const onClick = listenerOf(container, 'click');

  onClick({ target: makeTrigger({ 'data-dc-tab': 'diff' }) });
  assert.equal(demo.getState().tab, 'diff');
  onClick({ target: makeTrigger({ 'data-dc-tab': 'prompter' }) });
  assert.equal(demo.getState().tab, 'prompter');

  onClick({ target: makeTrigger({ 'data-dc-cmd': 'blood --version' }) });
  assert.equal(demo.getState().terminal.history.length, 1);
  assert.equal(demo.getState().terminal.history[0].command, 'blood --version');

  onClick({ target: makeTrigger({ 'data-dc-action': 'prompter-voice' }) });
  assert.equal(demo.getState().prompter.position, 3);
  onClick({ target: makeTrigger({ 'data-dc-action': 'prompter-reset' }) });
  assert.equal(demo.getState().prompter.position, 0);
  onClick({ target: makeTrigger({ 'data-dc-action': 'prompter-toggle' }) });
  assert.equal(demo.getState().prompter.playing, true);
  onClick({ target: makeTrigger({ 'data-dc-action': 'prompter-toggle' }) });
  assert.equal(demo.getState().prompter.playing, false);

  onClick({ target: makeTrigger({ 'data-dc-action': 'diff-next' }) });
  assert.equal(demo.getState().diff.hunkIndex, 1);
  onClick({ target: makeTrigger({ 'data-dc-action': 'diff-prev' }) });
  assert.equal(demo.getState().diff.hunkIndex, 0);

  const row = SAMPLE_DIFF_PARSED.hunks[0].rows[3];
  onClick({ target: makeTrigger({ 'data-dc-row': row.id }) });
  assert.equal(demo.getState().diff.commentCount, 1);
  assert.equal(demo.getState().diff.comments[0].id, row.id);
  onClick({ target: makeTrigger({ 'data-dc-row': row.id }) });
  assert.equal(demo.getState().diff.commentCount, 0);

  // Unrelated actions / targets are ignored safely.
  onClick({ target: makeTrigger({ 'data-dc-action': 'nope' }) });
  onClick({ target: { closest: () => null } });
  onClick({});
  onClick(null);
  assert.equal(demo.getState().tab, 'prompter');
  demo.destroy();
});

test('submit handler reads the command field, runs it and clears the input', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountDevCockpitDemo(container, { autoPlay: false });
  const onSubmit = listenerOf(container, 'submit');
  let prevented = false;
  const result = onSubmit({
    preventDefault() { prevented = true; },
    target: {
      querySelector(selector) {
        return selector === '[data-dc-term-input]' ? { value: 'uname -a' } : null;
      },
    },
  });
  assert.equal(prevented, true);
  assert.equal(result.exitCode, 0);
  assert.match(result.plain, /Linux aura-puck/);
  assert.equal(demo.getState().terminal.history.length, 1);
  assert.equal(demo.getState().terminal.history[0].command, 'uname -a');

  // A submit with no visible input and no event target is a safe no-op.
  const empty = onSubmit({});
  assert.equal(empty.exitCode, 0);
  assert.equal(demo.getState().terminal.commandsRun, 1);
  demo.destroy();
});

test('input/change handler updates WPM from the range slider', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountDevCockpitDemo(container, { autoPlay: false });
  const onInput = listenerOf(container, 'input');
  onInput({ target: { closest: (sel) => (sel === '[data-dc-wpm]' ? { value: '210' } : null) } });
  assert.equal(demo.getState().prompter.wpm, 210);
  onInput({ target: { getAttribute: (name) => (name === 'data-dc-wpm' ? '' : null), value: '90' } });
  assert.equal(demo.getState().prompter.wpm, 90);
  onInput({ target: { closest: () => null } });
  onInput({ target: { getAttribute: () => null } });
  onInput(null);
  assert.equal(demo.getState().prompter.wpm, 90);
  demo.destroy();
});

test('autoPlay animation frame loop advances the prompter and stops on completion', () => {
  const doc = createMockDocument();
  const win = createQueuedWindow();
  win.matchMedia = () => ({ matches: false });
  doc.defaultView = win;
  const container = createMockContainer(doc);
  const demo = mountDevCockpitDemo(container, {
    autoPlay: true,
    script: 'One two three four',
    wpm: 120,
  });
  assert.equal(win.queue.length, 1, 'first frame scheduled immediately');
  assert.equal(demo.getState().prompter.playing, true);

  win.queue[0](0);
  assert.equal(win.queue.length, 2, 'next frame scheduled');
  assert.equal(demo.getState().prompter.position, 0, 'first frame establishes the clock only');

  win.queue[1](1000);
  assert.equal(win.queue.length, 3);
  approx(demo.getState().prompter.position, 2);
  assert.equal(demo.getState().prompter.wordIndex, 2);

  win.queue[2](2000);
  assert.equal(win.queue.length, 3, 'no further frame after completion');
  const done = demo.getState().prompter;
  assert.equal(done.completed, true);
  assert.equal(done.playing, false);
  assert.equal(done.position, 4);
  approx(done.elapsedSec, 2);

  win.queue[2](3000);
  assert.equal(win.queue.length, 3);
  assert.equal(demo.getState().prompter.position, 4);
  demo.destroy();
});

test('destroy cancels a pending animation frame', () => {
  const doc = createMockDocument();
  const win = createQueuedWindow();
  doc.defaultView = win;
  const demo = mountDevCockpitDemo(createMockContainer(doc), {
    autoPlay: true,
    script: 'one two three four five six seven eight',
    wpm: 120,
  });
  assert.equal(win.queue.length, 1);
  win.queue[0](0);
  assert.equal(win.queue.length, 2, 'next frame pending');
  const pending = win.queue[1];
  assert.equal(typeof pending, 'function');
  demo.destroy();
  assert.equal(win.queue[1], null, 'pending frame cancelled');
  // Even if a stale frame callback is invoked manually, it is inert.
  pending(500);
  assert.equal(win.queue.length, 2);
  assert.equal(demo.getState(), null);
});

test('long frame gaps are clamped to one second of prompter progress', () => {
  const doc = createMockDocument();
  const win = createQueuedWindow();
  doc.defaultView = win;
  const demo = mountDevCockpitDemo(createMockContainer(doc), {
    autoPlay: true,
    script: Array.from({ length: 40 }, (_, i) => `w${i}`).join(' '),
    wpm: 120,
  });
  win.queue[0](0);
  win.queue[1](60000);
  approx(demo.getState().prompter.position, 2, 1e-9);
  demo.destroy();
});

test('reduced motion suppresses the frame loop and steps one word per press', () => {
  const doc = createMockDocument();
  const win = createQueuedWindow({
    matchMedia: () => ({ matches: true }),
  });
  doc.defaultView = win;
  const container = createMockContainer(doc);
  const demo = mountDevCockpitDemo(container, {
    autoPlay: true,
    script: 'one two three four',
    wpm: 120,
  });
  assert.equal(demo.reducedMotion, true);
  assert.equal(win.queue.length, 0, 'no rAF scheduled under reduced motion');
  assert.equal(demo.getState().prompter.playing, false);
  const stepped = demo.togglePlayback();
  assert.equal(stepped.position, 1);
  assert.equal(stepped.playing, false);
  assert.equal(win.queue.length, 0);
  const again = demo.togglePlayback();
  assert.equal(again.position, 2);
  assert.equal(win.queue.length, 0);
  demo.setTab('prompter');
  demo.togglePlayback();
  demo.togglePlayback();
  assert.equal(demo.getState().prompter.completed, true);
  assert.equal(win.queue.length, 0);
  demo.destroy();
});

test('mounting twice on one container destroys the previous instance', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const a = mountDevCockpitDemo(container, { autoPlay: false });
  a.runCommand('uptime');
  const b = mountDevCockpitDemo(container, { autoPlay: false, script: 'fresh script' });
  assert.equal(a.getState(), null, 'previous instance is destroyed');
  assert.equal(b.getState().terminal.history.length, 0);
  assert.equal(b.getState().prompter.wordCount, 2);
  assert.equal(doc._headChildren.length, 1, 'stylesheet injected once');
  assert.equal((container._listeners.get('click') || []).length, 1, 'only the new click listener remains');
  b.destroy();
});

test('destroy tears down listeners, markup and controller methods idempotently', () => {
  const doc = createMockDocument();
  const container = createMockContainer(doc);
  const demo = mountDevCockpitDemo(container, { autoPlay: false });
  demo.runCommand('help');
  demo.destroy();
  assert.equal(container.innerHTML, '');
  for (const type of ['click', 'submit', 'input', 'change']) {
    assert.equal((container._listeners.get(type) || []).length, 0, `${type} listener removed`);
  }
  assert.equal(demo.getState(), null);
  assert.equal(demo.setTab('diff'), null);
  assert.equal(demo.runCommand('help'), null);
  assert.equal(demo.stepPrompter(1), null);
  assert.equal(demo.syncVoice('hello'), null);
  assert.equal(demo.nextHunk(), null);
  assert.equal(demo.prevHunk(), null);
  assert.equal(demo.setWpm(120), null);
  assert.equal(demo.togglePlayback(), null);
  assert.equal(demo.resetPrompter(), null);
  assert.equal(demo.toggleComment('0:3'), null);
  demo.destroy();
  demo.destroy();
});

test('end-to-end dev cockpit scenario: version check, review PR and voice-sync talk', () => {
  const doc = createMockDocument();
  const demo = mountDevCockpitDemo(createMockContainer(doc), { autoPlay: false });

  // 1. Terminal: inspect the version, run the doctor, then clear.
  assert.equal(demo.setTab('terminal'), 'terminal');
  assert.match(demo.runCommand('blood --version').plain, /blood 0\.0\.25/);
  assert.match(demo.runCommand('doctor').plain, /6 passed/);
  assert.equal(demo.runCommand('clear').clear, true);
  assert.equal(demo.getState().terminal.history.length, 0);

  // 2. Diff reviewer: walk to the new-file hunk and leave two notes.
  demo.setTab('diff');
  for (let i = 0; i < 5; i += 1) demo.nextHunk();
  assert.equal(demo.getState().diff.file, 'site/js/dev-cockpit-demo.js');
  const rows = SAMPLE_DIFF_PARSED.hunks[5].rows;
  demo.toggleComment(rows[2].id);
  demo.toggleComment(rows[6].id, 'Confirm this is the exported mounter.');
  assert.equal(demo.getState().diff.commentCount, 2);

  // 3. Teleprompter: set pace, start playing, then let voice sync drive.
  demo.setTab('prompter');
  assert.equal(demo.setWpm(180), 180);
  demo.togglePlayback();
  demo.stepPrompter(1); // 180 wpm -> 3 words
  approx(demo.getState().prompter.position, 3);
  const locked = demo.syncVoice('Aura, the spatial OS');
  assert.equal(locked.position, 7);
  assert.equal(locked.voiceHits, 1);
  assert.equal(locked.playing, true);
  demo.togglePlayback();
  assert.equal(demo.getState().prompter.playing, false);
  const snapshot = demo.getState();
  assert.equal(snapshot.tab, 'prompter');
  assert.equal(snapshot.diff.commentCount, 2);
  assert.equal(snapshot.terminal.history.length, 0);
  demo.destroy();
});
