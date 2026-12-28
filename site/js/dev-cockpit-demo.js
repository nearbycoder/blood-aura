// Blood Aura — Interactive Spatial Dev Cockpit (SSH Terminal, Diff Reviewer & Invisible Teleprompter Lab).
//
// Standalone, zero-dependency ES module for the Blood Aura marketing site.
// Pure engines (`parseAnsiLine`, `runSimulatedShellCommand`, `parseUnifiedDiff`,
// `stepTeleprompter`, `alignVoiceWords`, ...) are safe to import from Node tests
// and SSR: no DOM access happens at import time. `mountDevCockpitDemo(containerEl,
// options)` renders an obsidian-glass, three-tab developer lab:
//   1. Spatial SSH Terminal  — interactive prompt, quick command chips, ANSI color
//      output on a pure `#000000` additive-optics transparent background.
//   2. Git Diff Reviewer     — real Blood Aura unified diff sample, hunk navigation
//      and click-to-toggle inline review notes with a live counter.
//   3. Invisible Teleprompter — narrow 18° eye-contact column, WPM slider (80–240),
//      Play/Pause and a "Simulate Voice Sync" word tracker that snaps forward when
//      spoken words match the upcoming script.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const DEV_COCKPIT_STYLE_ID = 'dev-cockpit-demo-styles';

export const TAB_IDS = Object.freeze(['terminal', 'diff', 'prompter']);

export const TAB_LABELS = Object.freeze({
  terminal: 'Spatial SSH',
  diff: 'Diff Reviewer',
  prompter: 'Invisible Teleprompter',
});

export const BLOOD_VERSION = '0.0.25';
export const BLOOD_PROTOCOL_VERSION = '1.0.0';
export const BLOOD_PACKAGE_VERSION = '0.1.0';

export const DEFAULT_USER = 'dev';
export const DEFAULT_HOST = 'aura-puck';
export const DEFAULT_CWD = '~/blood-aura';
export const DEFAULT_BRANCH = 'wave-8/dev-cockpit';

export const SHELL_COMMANDS = Object.freeze([
  'help',
  'blood --version',
  'bench',
  'git status',
  'gh pr list',
  'doctor',
  'clear',
  'uname -a',
  'uptime',
]);

export const TELEPROMPTER_COLUMN_DEG = 18;
export const WPM_MIN = 80;
export const WPM_MAX = 240;
export const DEFAULT_WPM = 150;
export const WPM_STEP = 5;
export const VOICE_LOOKAHEAD_WORDS = 8;
export const MAX_TERMINAL_ENTRIES = 60;

export const TELEPROMPTER_SCRIPT = [
  'Welcome to Blood Aura, the spatial OS for XREAL Aura.',
  'Your apps float in a seventy degree field of view, pinned exactly where you leave them.',
  'Say a word, and NeuTTS answers in forty seven milliseconds.',
  'Game at one hundred twenty hertz.',
  'Watch IMAX in pure black.',
  'Build anything, because the whole stack is open source under MIT.',
].join(' ');

/* ── Tiny shared helpers ──────────────────────────────────────────────────── */

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));

const finiteNumber = (value, fallback) => {
  if (value === null || value === undefined || value === '') return fallback;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : fallback;
};

const nonNegInt = (value) => {
  const n = finiteNumber(value, 0);
  return n > 0 ? Math.floor(n) : 0;
};

const escapeHtml = (value) => String(value ?? '').replace(/[&<>"']/g, (ch) => (
  {
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] || ch
));

const truncateText = (value, max = 34) => {
  const text = String(value ?? '').replace(/\s+/g, ' ').trim();
  if (text.length <= max) return text;
  return `${text.slice(0, Math.max(0, max - 1)).trimEnd()}…`;
};

/* ── 1. ANSI SGR parser (safe, HTML-escaped) ──────────────────────────────── */

/** Palette used for ANSI foreground codes 30–37 and bright 90–97. */
export const ANSI_PALETTE = Object.freeze({
  black: '#5b6478',
  red: '#ff4d6d',
  green: '#3ddc97',
  yellow: '#ffd166',
  blue: '#5aa2ff',
  magenta: '#c77dff',
  cyan: '#2ee6f6',
  white: '#e8ecf5',
  brightBlack: '#8b93a7',
  brightRed: '#ff8095',
  brightGreen: '#72f2bd',
  brightYellow: '#ffe08a',
  brightBlue: '#8fc1ff',
  brightMagenta: '#dba5ff',
  brightCyan: '#7af0fb',
  brightWhite: '#ffffff',
});

/** Soft additive-optics background tints for ANSI background codes 40–47 / 100–107. */
export const ANSI_BACKGROUNDS = Object.freeze({
  black: 'rgba(91, 100, 120, 0.22)',
  red: 'rgba(255, 77, 109, 0.22)',
  green: 'rgba(61, 220, 151, 0.20)',
  yellow: 'rgba(255, 209, 102, 0.20)',
  blue: 'rgba(90, 162, 255, 0.22)',
  magenta: 'rgba(199, 125, 255, 0.22)',
  cyan: 'rgba(46, 230, 246, 0.20)',
  white: 'rgba(232, 236, 245, 0.20)',
  brightBlack: 'rgba(139, 147, 167, 0.24)',
  brightRed: 'rgba(255, 128, 149, 0.26)',
  brightGreen: 'rgba(114, 242, 189, 0.24)',
  brightYellow: 'rgba(255, 224, 138, 0.24)',
  brightBlue: 'rgba(143, 193, 255, 0.26)',
  brightMagenta: 'rgba(219, 165, 255, 0.26)',
  brightCyan: 'rgba(122, 240, 251, 0.24)',
  brightWhite: 'rgba(255, 255, 255, 0.26)',
});

const FG_CODES = Object.freeze({
  30: 'black',
  31: 'red',
  32: 'green',
  33: 'yellow',
  34: 'blue',
  35: 'magenta',
  36: 'cyan',
  37: 'white',
  90: 'brightBlack',
  91: 'brightRed',
  92: 'brightGreen',
  93: 'brightYellow',
  94: 'brightBlue',
  95: 'brightMagenta',
  96: 'brightCyan',
  97: 'brightWhite',
});

const BG_CODES = Object.freeze({
  40: 'black',
  41: 'red',
  42: 'green',
  43: 'yellow',
  44: 'blue',
  45: 'magenta',
  46: 'cyan',
  47: 'white',
  100: 'brightBlack',
  101: 'brightRed',
  102: 'brightGreen',
  103: 'brightYellow',
  104: 'brightBlue',
  105: 'brightMagenta',
  106: 'brightCyan',
  107: 'brightWhite',
});

const ANSI_TOKEN_NAMES = [
  'black', 'red', 'green', 'yellow', 'blue', 'magenta', 'cyan', 'white',
  'brightBlack', 'brightRed', 'brightGreen', 'brightYellow', 'brightBlue', 'brightMagenta', 'brightCyan', 'brightWhite',
];

const emptyAnsiStyle = () => ({
  fg: null,
  bg: null,
  bold: false,
  dim: false,
  italic: false,
  underline: false,
  strike: false,
});

const ansiStyleKey = (style) => [
  style.fg || '', style.bg || '', style.bold ? 'b' : '', style.dim ? 'd' : '',
  style.italic ? 'i' : '', style.underline ? 'u' : '', style.strike ? 's' : '',
].join('|');

const ansiBaseColor = (token) => {
  if (!token) return null;
  if (token.startsWith('#')) return token;
  return ANSI_PALETTE[token] || null;
};

const ansiBaseBackground = (token) => {
  if (!token) return null;
  if (token.startsWith('#')) return token;
  return ANSI_BACKGROUNDS[token] || null;
};

function xterm256ToHex(index) {
  const n = clamp(Math.floor(finiteNumber(index, 0)), 0, 255);
  if (n < 16) {
    const token = ANSI_TOKEN_NAMES[n];
    return ANSI_PALETTE[token] || ANSI_PALETTE.white;
  }
  if (n < 232) {
    const v = n - 16;
    const r = Math.floor(v / 36);
    const g = Math.floor((v % 36) / 6);
    const b = v % 6;
    const step = (c) => (c === 0 ? 0 : 55 + c * 40);
    const hex = (c) => step(c).toString(16).padStart(2, '0');
    return `#${hex(r)}${hex(g)}${hex(b)}`;
  }
  const gray = 8 + (n - 232) * 10;
  const hex = clamp(gray, 0, 255).toString(16).padStart(2, '0');
  return `#${hex}${hex}${hex}`;
}

function applySgrCodes(style, params) {
  const codes = params.length === 0 ? [0] : params;
  for (let i = 0; i < codes.length; i += 1) {
    const code = codes[i];
    if (code === 0) {
      Object.assign(style, emptyAnsiStyle());
    } else if (code === 1) {
      style.bold = true;
    } else if (code === 2) {
      style.dim = true;
    } else if (code === 3) {
      style.italic = true;
    } else if (code === 4) {
      style.underline = true;
    } else if (code === 9) {
      style.strike = true;
    } else if (code === 22) {
      style.bold = false;
      style.dim = false;
    } else if (code === 23) {
      style.italic = false;
    } else if (code === 24) {
      style.underline = false;
    } else if (code === 29) {
      style.strike = false;
    } else if (code === 39) {
      style.fg = null;
    } else if (code === 49) {
      style.bg = null;
    } else if (FG_CODES[code]) {
      style.fg = FG_CODES[code];
    } else if (BG_CODES[code]) {
      style.bg = BG_CODES[code];
    } else if (code === 38 || code === 48) {
      const target = code === 38 ? 'fg' : 'bg';
      const mode = codes[i + 1];
      if (mode === 5 && i + 2 < codes.length) {
        const idx = clamp(Math.floor(finiteNumber(codes[i + 2], 0)), 0, 255);
        style[target] = xterm256ToHex(idx);
        i += 2;
      } else if (mode === 2 && i + 4 < codes.length) {
        const channel = (v) => clamp(Math.round(finiteNumber(v, 0)), 0, 255).toString(16).padStart(2, '0');
        style[target] = `#${channel(codes[i + 2])}${channel(codes[i + 3])}${channel(codes[i + 4])}`;
        i += 4;
      } else {
        i += 1;
      }
    }
  }
}

function buildAnsiSpan(text, style) {
  const fg = style.fg || null;
  const bg = style.bg || null;
  const classes = ['dc-ansi'];
  const decls = [];
  if (fg) {
    classes.push(`dc-ansi-fg-${fg.startsWith('#') ? 'rgb' : fg}`);
    const color = ansiBaseColor(fg);
    if (color) decls.push(`color:${color}`);
  }
  if (bg) {
    classes.push(`dc-ansi-bg-${bg.startsWith('#') ? 'rgb' : bg}`);
    const background = ansiBaseBackground(bg);
    if (background) decls.push(`background-color:${background}`);
  }
  if (style.bold) {
    classes.push('dc-ansi-bold');
    decls.push('font-weight:700');
  }
  if (style.dim) {
    classes.push('dc-ansi-dim');
    decls.push('opacity:0.62');
  }
  if (style.italic) {
    classes.push('dc-ansi-italic');
    decls.push('font-style:italic');
  }
  const decorations = [];
  if (style.underline) {
    classes.push('dc-ansi-underline');
    decorations.push('underline');
  }
  if (style.strike) {
    classes.push('dc-ansi-strike');
    decorations.push('line-through');
  }
  if (decorations.length) decls.push(`text-decoration:${decorations.join(' ')}`);
  const styled = classes.length > 1 || decls.length > 0;
  const escaped = escapeHtml(text);
  const className = classes.join(' ');
  const html = styled
    ? `<span class="${className}"${decls.length ? ` style="${decls.join(';')}"` : ''}>${escaped}</span>`
    : escaped;
  return {
    text,
    escaped,
    fg,
    bg,
    bold: Boolean(style.bold),
    dim: Boolean(style.dim),
    italic: Boolean(style.italic),
    underline: Boolean(style.underline),
    strike: Boolean(style.strike),
    color: ansiBaseColor(fg),
    background: ansiBaseBackground(bg),
    className,
    html,
    styled,
  };
}

/**
 * Parse one line containing ANSI SGR escape sequences into structured spans.
 *
 * Returns `{ spans, text, plain, html, hasAnsi, styled }`.
 *   - `spans[i].text` is decoded plain text; `spans[i].html` / top-level `html`
 *     are HTML-escaped (raw `<script>` in the input can never become markup).
 *   - Colors only ever come from the fixed ANSI palette or validated 24-bit RGB,
 *     so escape sequences cannot inject arbitrary CSS.
 *   - Non-SGR CSI sequences (cursor moves, erase-line, ...) are stripped.
 */
export function parseAnsiLine(raw) {
  const input = typeof raw === 'string' ? raw : (raw === null || raw === undefined ? '' : String(raw));
  const collected = [];
  const style = emptyAnsiStyle();
  let hasAnsi = false;
  let buffer = '';
  let index = 0;

  const flush = () => {
    if (!buffer) return;
    const key = ansiStyleKey(style);
    const previous = collected[collected.length - 1];
    if (previous && previous.key === key) {
      previous.text += buffer;
    } else {
      collected.push({ key, text: buffer, style: { ...style } });
    }
    buffer = '';
  };

  while (index < input.length) {
    const ch = input[index];
    if (ch !== '\x1b') {
      buffer += ch;
      index += 1;
      continue;
    }
    // Escape sequence at `index`.
    const next = input[index + 1];
    if (next === '[') {
      // CSI: parameter bytes 0x30–0x3F, intermediate 0x20–0x2F, final 0x40–0x7E.
      let cursor = index + 2;
      while (cursor < input.length && input.charCodeAt(cursor) >= 0x30 && input.charCodeAt(cursor) <= 0x3f) {
        cursor += 1;
      }
      const paramEnd = cursor;
      while (cursor < input.length && input.charCodeAt(cursor) >= 0x20 && input.charCodeAt(cursor) <= 0x2f) {
        cursor += 1;
      }
      if (cursor < input.length && input.charCodeAt(cursor) >= 0x40 && input.charCodeAt(cursor) <= 0x7e) {
        const finalByte = input[cursor];
        hasAnsi = true;
        if (finalByte === 'm') {
          const paramText = input.slice(index + 2, paramEnd);
          const params = paramText === ''
            ? [0]
            : paramText.split(';').map((part) => {
              if (part === '') return 0;
              const n = Number(part);
              return Number.isFinite(n) ? n : 0;
            });
          if (buffer) flush();
          applySgrCodes(style, params);
        }
        // Other CSI sequences (erase, cursor movement) are dropped.
        index = cursor + 1;
        continue;
      }
    } else if (next === ']') {
      // OSC sequence: terminated by BEL (\x07) or ST (ESC \). Drop it.
      let cursor = index + 2;
      let closed = false;
      while (cursor < input.length) {
        if (input[cursor] === '\x07') {
          cursor += 1;
          closed = true;
          break;
        }
        if (input[cursor] === '\x1b' && input[cursor + 1] === '\\') {
          cursor += 2;
          closed = true;
          break;
        }
        cursor += 1;
      }
      if (closed) {
        hasAnsi = true;
        index = cursor;
        continue;
      }
    }
    // Lone ESC or malformed sequence: drop the ESC byte.
    hasAnsi = true;
    index += 1;
  }
  flush();

  const spans = collected.map((entry) => buildAnsiSpan(entry.text, entry.style));
  const text = spans.map((span) => span.text).join('');
  return {
    raw: input,
    spans,
    text,
    plain: text,
    html: spans.map((span) => span.html).join(''),
    hasAnsi,
    styled: spans.some((span) => span.styled),
  };
}

/* ── 2. Simulated Blood Aura dev shell ────────────────────────────────────── */

const CONTROL_SEQUENCE_RE = /\x1b\[[0-9;?]*[ -/]*[@-~]|\x1b\][^\x07\x1b]*(?:\x07|\x1b\\)?|\x1b/g;

function sanitizeInline(value, maxLength = 96) {
  return String(value ?? '')
    .replace(CONTROL_SEQUENCE_RE, '')
    .replace(/[\x00-\x1f\x7f]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, maxLength);
}

function normalizeShellState(state) {
  const source = state && typeof state === 'object' ? state : {};
  const uptimeRaw = finiteNumber(source.uptimeSec, 13620);
  return {
    cwd: typeof source.cwd === 'string' && source.cwd.trim() ? source.cwd.trim() : DEFAULT_CWD,
    user: typeof source.user === 'string' && source.user.trim() ? source.user.trim() : DEFAULT_USER,
    host: typeof source.host === 'string' && source.host.trim() ? source.host.trim() : DEFAULT_HOST,
    branch: typeof source.branch === 'string' && source.branch.trim() ? source.branch.trim() : DEFAULT_BRANCH,
    version: typeof source.version === 'string' && source.version.trim() ? source.version.trim() : BLOOD_VERSION,
    protocol: typeof source.protocol === 'string' && source.protocol.trim() ? source.protocol.trim() : BLOOD_PROTOCOL_VERSION,
    dirty: source.dirty !== false,
    uptimeSec: Math.max(0, Math.floor(uptimeRaw)),
  };
}

/** Shell prompt for a normalized or raw terminal state (`dev@aura-puck:~/blood-aura$`). */
export function buildShellPrompt(state) {
  const s = normalizeShellState(state);
  return `${s.user}@${s.host}:${s.cwd}$`;
}

export function formatUptime(totalSeconds) {
  const total = Math.max(0, Math.floor(finiteNumber(totalSeconds, 0)));
  const days = Math.floor(total / 86400);
  const hours = Math.floor((total % 86400) / 3600);
  const minutes = Math.floor((total % 3600) / 60);
  const hoursText = String(hours).padStart(2, '0');
  const minutesText = String(minutes).padStart(2, '0');
  if (days > 0) return `${days} day${days === 1 ? '' : 's'}, ${hoursText}:${minutesText}`;
  return `${hours}:${minutesText}`;
}

function buildShellResult({ command, name, args, prompt, exitCode, clear, rawLines, nextState }) {
  const parsedLines = rawLines.map((raw) => {
    const parsed = parseAnsiLine(raw);
    return {
      raw,
      html: parsed.html,
      plain: parsed.text,
      spans: parsed.spans,
    };
  });
  const output = parsedLines.map((line) => line.raw).join('\n');
  const plain = parsedLines.map((line) => line.plain).join('\n');
  const html = parsedLines.map((line) => line.html).join('\n');
  return {
    command,
    name,
    args,
    prompt,
    cwd: nextState.cwd,
    exitCode,
    ok: exitCode === 0,
    clear: Boolean(clear),
    lines: parsedLines,
    output,
    plain,
    html,
    nextState,
  };
}

const C = {
  reset: '\x1b[0m',
  bold: '\x1b[1m',
  dim: '\x1b[90m',
  red: '\x1b[31m',
  green: '\x1b[32m',
  yellow: '\x1b[33m',
  magenta: '\x1b[35m',
  cyan: '\x1b[36m',
  brightRed: '\x1b[91m',
  brightCyan: '\x1b[96m',
};

const HELP_ROWS = Object.freeze([
  ['help', 'List the simulated dev-shell commands'],
  ['blood --version', 'Print Blood CLI, Blood XR and protocol versions'],
  ['bench', 'Show XREAL Aura headset and runtime budgets'],
  ['git status', 'Inspect the working tree of this checkout'],
  ['gh pr list', 'List open Blood Aura pull requests'],
  ['doctor', 'Check node, protocol, WASM and NeuTTS readiness'],
  ['uname -a', 'Describe the Aura compute puck kernel'],
  ['uptime', 'Show puck uptime and load average'],
  ['clear', 'Clear the terminal scrollback'],
]);

/**
 * Run one deterministic command in the simulated Blood Aura dev shell.
 *
 * Pure: `state` is never mutated. Returns `{ command, name, args, prompt, cwd,
 * exitCode, ok, clear, lines, output, plain, html, nextState }` where each line
 * is `{ raw, html, plain, spans }` (ANSI colored, HTML-escaped).
 */
export function runSimulatedShellCommand(cmd, state) {
  const shell = normalizeShellState(state);
  const prompt = buildShellPrompt(shell);
  const nextState = { ...shell };

  const collapsed = String(cmd ?? '')
    .replace(/\r?\n/g, ' ')
    .replace(/\t/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  const tokens = collapsed ? collapsed.split(' ') : [];
  const name = (tokens[0] || '').toLowerCase();
  const args = tokens.slice(1);
  const argLower = args.map((arg) => arg.toLowerCase());
  const finish = (exitCode, rawLines, extra = {}) => buildShellResult({
    command: collapsed,
    name,
    args,
    prompt,
    exitCode,
    clear: Boolean(extra.clear),
    rawLines,
    nextState,
  });

  if (!collapsed) return finish(0, []);

  if (name === 'help' && args.length === 0) {
    const width = Math.max(...HELP_ROWS.map(([command]) => command.length)) + 2;
    return finish(0, [
      `${C.bold}${C.brightRed}Blood Aura${C.reset} ${C.bold}Spatial Dev Shell${C.reset} ${C.dim}·${C.reset} ${C.cyan}${HELP_ROWS.length} commands${C.reset}`,
      `${C.dim}──────────────────────────────────────────────────────────────${C.reset}`,
      ...HELP_ROWS.map(([command, description]) => (
        `${C.brightCyan}${command.padEnd(width)}${C.reset}${C.dim}${description}${C.reset}`
      )),
      `${C.dim}Tip:${C.reset} ${C.cyan}blood --version${C.reset} ${C.dim}·${C.reset} ${C.cyan}bench${C.reset} ${C.dim}·${C.reset} ${C.cyan}gh pr list${C.reset} ${C.dim}·${C.reset} ${C.cyan}doctor${C.reset}`,
    ]);
  }

  if (name === 'blood') {
    if (argLower.length === 1 && (argLower[0] === '--version' || argLower[0] === '-v' || argLower[0] === 'version')) {
      return finish(0, [
        `${C.bold}${C.brightRed}blood${C.reset} ${C.bold}${shell.version}${C.reset} ${C.dim}·${C.reset} Blood Aura CLI ${C.dim}(open source · MIT)${C.reset}`,
        `${C.cyan}Blood XR${C.reset} 1.0.0 ${C.dim}·${C.reset} ${C.cyan}protocol${C.reset} ${shell.protocol} ${C.dim}·${C.reset} ${C.cyan}24${C.reset} spatial tools ${C.dim}·${C.reset} ${C.cyan}9${C.reset} languages`,
        `${C.dim}XREAL Aura · Android XR · arm64-v8a · additive #000000 optics${C.reset}`,
      ]);
    }
    return finish(1, [
      `${C.red}blood: unsupported arguments:${C.reset} ${C.bold}${sanitizeInline(args.join(' ') || '(none)')}${C.reset}`,
      `${C.dim}Usage: blood --version${C.reset}`,
    ]);
  }

  if (name === 'bench' && args.length === 0) {
    return finish(0, [
      `${C.bold}blood bench${C.reset} ${C.dim}·${C.reset} XREAL Aura ${C.dim}·${C.reset} Snapdragon Reality Elite · X1S co-processor`,
      `${C.dim}budget                                  result     notes${C.reset}`,
      `${C.green}PASS${C.reset}  optics field of view                 ${C.bold}70°${C.reset}        ${C.dim}1920×1200 / eye · 1050 nits${C.reset}`,
      `${C.green}PASS${C.reset}  display refresh                      ${C.bold}120 Hz${C.reset}     ${C.dim}3 ms X1S motion-to-photon${C.reset}`,
      `${C.green}PASS${C.reset}  NeuTTS Mini 1 first audio token      ${C.bold}47 ms${C.reset}      ${C.dim}Q8_0 · 24 kHz · 22 voices${C.reset}`,
      `${C.green}PASS${C.reset}  spatial commands                     ${C.bold}24 / 24${C.reset}    ${C.dim}protocol ${shell.protocol}${C.reset}`,
      `${C.green}PASS${C.reset}  voice barge-in                      ${C.bold}< 10 ms${C.reset}    ${C.dim}full duplex streaming${C.reset}`,
      `${C.cyan}0 regressions${C.reset} ${C.dim}·${C.reset} 5 budgets within target ${C.dim}· simulated on-device run${C.reset}`,
    ]);
  }

  if (name === 'git' && argLower.length === 1 && argLower[0] === 'status') {
    const lines = [
      `${C.bold}On branch ${sanitizeInline(shell.branch)}${C.reset}`,
      shell.dirty
        ? `${C.dim}Your branch is ahead of 'origin/main' by 3 commits.${C.reset}`
        : `${C.dim}Your branch is up to date with 'origin/main'.${C.reset}`,
      '',
    ];
    if (shell.dirty) {
      lines.push(
        `${C.bold}Changes not staged for commit:${C.reset}`,
        `  ${C.red}modified:   site/index.html${C.reset}`,
        `  ${C.red}modified:   site/js/protocol-data.js${C.reset}`,
        `  ${C.red}modified:   site/js/voice-parser.js${C.reset}`,
        '',
        `${C.bold}Untracked files:${C.reset}`,
        `  ${C.red}site/js/dev-cockpit-demo.js${C.reset}`,
        `  ${C.red}tests/dev-cockpit-demo.test.mjs${C.reset}`,
        '',
        `${C.dim}3 modified · 2 untracked · 0 staged for commit${C.reset}`,
      );
    } else {
      lines.push(`${C.green}nothing to commit, working tree clean${C.reset}`);
    }
    return finish(0, lines);
  }

  if (name === 'gh' && argLower.length === 2 && argLower[0] === 'pr' && argLower[1] === 'list') {
    return finish(0, [
      `${C.dim}Showing 3 of 3 open pull requests in nearbycoder/blood-aura${C.reset}`,
      '',
      `${C.cyan}#119${C.reset}  feat(wave-8): Spatial Dev Cockpit — SSH, diff review, teleprompter  ${C.bold}W8-19${C.reset}  ${C.green}OPEN${C.reset}`,
      `${C.cyan}#118${C.reset}  feat(wave-8): Aura cyberdeck & spatial whiteboard labs              ${C.bold}W8-12${C.reset}  ${C.green}OPEN${C.reset}`,
      `${C.cyan}#117${C.reset}  fix(voice): NeuTTS barge-in under 10 ms on XREAL Aura                ${C.bold}W7-04${C.reset}  ${C.green}OPEN${C.reset}`,
      '',
      `${C.dim}3 open · 0 draft · review requested from @nearbycoder${C.reset}`,
    ]);
  }

  if (name === 'doctor' && args.length === 0) {
    return finish(0, [
      `${C.bold}${C.brightRed}Blood Aura doctor${C.reset} ${C.dim}·${C.reset} runtime & site readiness`,
      `${C.green}✓${C.reset} node runtime        ${C.dim}>= 20 · ES modules enabled${C.reset}`,
      `${C.green}✓${C.reset} protocol mirror     ${C.dim}24 spatial commands · 5 modes${C.reset}`,
      `${C.green}✓${C.reset} blood-aura.wasm     ${C.dim}Blood XR 1.0.0 · verified${C.reset}`,
      `${C.green}✓${C.reset} NeuTTS Mini 1       ${C.dim}Q8_0 · 22 voices · 9 languages${C.reset}`,
      `${C.green}✓${C.reset} Optics profile      ${C.dim}70° FOV · 1920×1200 · 120 Hz${C.reset}`,
      `${C.green}✓${C.reset} Site build          ${C.dim}${shell.version} · verify-site ready${C.reset}`,
      `${C.dim}6 passed · 0 failed · 0 skipped — simulated checks, no device attached${C.reset}`,
    ]);
  }

  if (name === 'uname' && args.length === 1 && argLower[0] === '-a') {
    return finish(0, [
      `Linux aura-puck 6.1.75-android14-11-xr #1 SMP PREEMPT_DYNAMIC aarch64 Android ${C.dim}(XREAL Aura · Android XR)${C.reset}`,
    ]);
  }

  if (name === 'uptime' && args.length === 0) {
    return finish(0, [
      ` 09:41:07 up  ${formatUptime(shell.uptimeSec)},  1 user,  load average: 0.42, 0.31, 0.27`,
    ]);
  }

  if (name === 'clear' && args.length === 0) {
    return finish(0, [], { clear: true });
  }

  const safe = sanitizeInline(collapsed);
  return finish(127, [
    `${C.red}blood: command not found: ${safe}${C.reset}`,
    `${C.dim}Type 'help' to list the simulated dev-shell commands.${C.reset}`,
  ]);
}

/* ── 3. Unified diff parser ───────────────────────────────────────────────── */

const HUNK_HEADER_RE = /^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)$/;

function normalizeDiffPath(rawPath, prefix) {
  let value = String(rawPath ?? '').trim().split('\t')[0].trim();
  if (!value) return null;
  if (value === '/dev/null') return value;
  if (value.startsWith('"') && value.endsWith('"')) value = value.slice(1, -1);
  if (prefix && value.startsWith(prefix)) value = value.slice(prefix.length);
  return value;
}

const emptyDiffStats = () => ({
  files: 0,
  hunks: 0,
  additions: 0,
  deletions: 0,
  context: 0,
  notes: 0,
  changedLines: 0,
  binaryFiles: 0,
});

/**
 * Parse a unified git diff (single- or multi-file) into structured rows.
 *
 * Returns `{ files, hunks, stats }`:
 *   - `files[i]`: `{ index, path, oldPath, newPath, status, binary, hunks, additions, deletions, context }`
 *   - `hunks[j]`: `{ index, fileIndex, file, header, oldStart, oldCount, newStart,
 *                   newCount, section, rows, additions, deletions, context, notes }`
 *   - `rows[k]`: `{ index, id, type: 'add'|'del'|'context'|'note', text, oldLine, newLine }`
 *   - `stats`: `{ files, hunks, additions, deletions, context, notes, changedLines, binaryFiles }`
 */
export function parseUnifiedDiff(diffText) {
  const source = typeof diffText === 'string' ? diffText : '';
  const lines = source.replace(/\r\n?/g, '\n').split('\n');
  const files = [];
  const allHunks = [];
  let file = null;
  let hunk = null;
  let remOld = 0;
  let remNew = 0;
  let nextOld = 0;
  let nextNew = 0;
  let afterGitHeader = false;
  let expectPlus = false;

  const startFile = (oldPath, newPath, statusHint) => {
    const created = {
      index: files.length,
      path: '',
      oldPath: oldPath ?? null,
      newPath: newPath ?? null,
      status: statusHint || null,
      binary: false,
      hunks: [],
      additions: 0,
      deletions: 0,
      context: 0,
      notes: 0,
    };
    files.push(created);
    return created;
  };

  const pushRow = (target, type, text, oldLine, newLine) => {
    const row = {
      index: target.rows.length,
      id: `${target.index}:${target.rows.length}`,
      type,
      text,
      oldLine,
      newLine,
    };
    target.rows.push(row);
    if (type === 'add') target.additions += 1;
    else if (type === 'del') target.deletions += 1;
    else if (type === 'context') target.context += 1;
    else target.notes += 1;
    return row;
  };

  for (let i = 0; i < lines.length; i += 1) {
    const line = lines[i];

    if (line.startsWith('diff --git ')) {
      hunk = null;
      remOld = 0;
      remNew = 0;
      expectPlus = false;
      const m = /^diff --git a\/(.+?) b\/(.+)$/.exec(line);
      if (m) {
        file = startFile(normalizeDiffPath(m[1], 'a/'), normalizeDiffPath(m[2], 'b/'), null);
      } else {
        const rest = line.slice('diff --git '.length).split(' ');
        const half = Math.max(1, Math.floor(rest.length / 2));
        file = startFile(rest.slice(0, half).join(' '), rest.slice(half).join(' '), null);
      }
      afterGitHeader = true;
      continue;
    }

    // A finished hunk can still absorb a trailing "\ No newline at end of file" note.
    if (hunk && remOld <= 0 && remNew <= 0) {
      if (line.startsWith('\\')) {
        pushRow(hunk, 'note', line.slice(1).trim(), null, null);
        continue;
      }
      hunk = null;
    }

    if (hunk) {
      if (line.startsWith('\\')) {
        pushRow(hunk, 'note', line.slice(1).trim(), null, null);
        continue;
      }
      if (line.startsWith('+')) {
        pushRow(hunk, 'add', line.slice(1), null, nextNew);
        nextNew += 1;
        remNew -= 1;
        continue;
      }
      if (line.startsWith('-')) {
        pushRow(hunk, 'del', line.slice(1), nextOld, null);
        nextOld += 1;
        remOld -= 1;
        continue;
      }
      if (line.startsWith(' ') || line === '') {
        pushRow(hunk, 'context', line.startsWith(' ') ? line.slice(1) : '', nextOld, nextNew);
        nextOld += 1;
        nextNew += 1;
        remOld -= 1;
        remNew -= 1;
        continue;
      }
      // Not a hunk body line: the declared counts were short. Drop the hunk and
      // let the header rules below handle this line.
      hunk = null;
      remOld = 0;
      remNew = 0;
    }

    if (line.startsWith('@@')) {
      const match = HUNK_HEADER_RE.exec(line);
      if (!match) continue;
      if (!file) file = startFile(null, null, null);
      const oldStart = Number(match[1]);
      const oldCount = match[2] === undefined ? 1 : Number(match[2]);
      const newStart = Number(match[3]);
      const newCount = match[4] === undefined ? 1 : Number(match[4]);
      const created = {
        index: allHunks.length,
        fileIndex: file.index,
        file: '',
        oldPath: null,
        newPath: null,
        header: line,
        oldStart,
        oldCount,
        newStart,
        newCount,
        section: match[5].trim(),
        rows: [],
        additions: 0,
        deletions: 0,
        context: 0,
        notes: 0,
      };
      file.hunks.push(created);
      allHunks.push(created);
      hunk = created;
      remOld = oldCount;
      remNew = newCount;
      nextOld = oldStart;
      nextNew = newStart;
      afterGitHeader = false;
      expectPlus = false;
      continue;
    }

    if (line.startsWith('--- ')) {
      const oldPath = normalizeDiffPath(line.slice(4), 'a/');
      if (!file || file.hunks.length > 0 || !afterGitHeader) {
        file = startFile(oldPath, null, null);
      } else {
        file.oldPath = oldPath;
      }
      if (oldPath === '/dev/null' && !file.status) file.status = 'added';
      afterGitHeader = false;
      expectPlus = true;
      continue;
    }

    if (line.startsWith('+++ ')) {
      const newPath = normalizeDiffPath(line.slice(4), 'b/');
      if (!file || file.hunks.length > 0 || !(expectPlus || afterGitHeader)) {
        file = startFile(null, newPath, null);
      } else {
        file.newPath = newPath;
      }
      if (newPath === '/dev/null' && !file.status) file.status = 'deleted';
      if (file.oldPath === '/dev/null') file.status = 'added';
      expectPlus = false;
      afterGitHeader = false;
      continue;
    }

    if (!file) continue;

    if (line.startsWith('new file mode ')) {
      file.status = 'added';
    } else if (line.startsWith('deleted file mode ')) {
      file.status = 'deleted';
    } else if (line.startsWith('rename from ')) {
      const prefix = 'rename from ';
      file.oldPath = normalizeDiffPath(line.slice(prefix.length), null);
      file.status = 'renamed';
    } else if (line.startsWith('rename to ')) {
      const prefix = 'rename to ';
      file.newPath = normalizeDiffPath(line.slice(prefix.length), null);
      file.status = 'renamed';
    } else if (line.startsWith('Binary files ') || line === 'GIT binary patch') {
      file.binary = true;
    }
  }

  const stats = emptyDiffStats();
  for (const entry of files) {
    const oldNull = entry.oldPath === '/dev/null' || entry.oldPath == null;
    const newNull = entry.newPath === '/dev/null' || entry.newPath == null;
    if (!entry.status) {
      if (oldNull && !newNull) entry.status = 'added';
      else if (!oldNull && newNull) entry.status = 'deleted';
      else if (entry.oldPath && entry.newPath && entry.oldPath !== entry.newPath) entry.status = 'renamed';
      else entry.status = 'modified';
    }
    entry.path = (!newNull ? entry.newPath : entry.oldPath) || entry.newPath || entry.oldPath || '';
    for (const entryHunk of entry.hunks) {
      entryHunk.fileIndex = entry.index;
      entryHunk.file = entry.path;
      entryHunk.oldPath = entry.oldPath;
      entryHunk.newPath = entry.newPath;
      entry.additions += entryHunk.additions;
      entry.deletions += entryHunk.deletions;
      entry.context += entryHunk.context;
      entry.notes += entryHunk.notes;
    }
    stats.files += 1;
    stats.hunks += entry.hunks.length;
    stats.additions += entry.additions;
    stats.deletions += entry.deletions;
    stats.context += entry.context;
    stats.notes += entry.notes;
    if (entry.binary) stats.binaryFiles += 1;
  }
  stats.changedLines = stats.additions + stats.deletions;
  return { files, hunks: allHunks, stats };
}

/** Realistic Blood Aura sample PR used by the diff reviewer tab. */
export const SAMPLE_DIFF = `diff --git a/site/js/protocol-data.js b/site/js/protocol-data.js
index 4f2c1ab..9c7e3d2 100644
--- a/site/js/protocol-data.js
+++ b/site/js/protocol-data.js
@@ -187,6 +187,9 @@ export function resolveLocaleCode(input) {
   const aliases = {
     en: 'en',
     'en us': 'en',
+    'en au': 'en',
+    'en ca': 'en',
+    'en nz': 'en',
     'en gb': 'en-GB',
     'en-gb': 'en-GB',
     'en uk': 'en-GB',
@@ -246,5 +249,5 @@ export function resolveVoiceId(input) {
   if (aliases[norm]) return aliases[norm];
   const base = norm.split(/[-\\s]/)[0];
-  if (LOCALES.includes(base) && base !== 'en') return base;
+  if (LOCALES.includes(base) && base !== 'en' && base !== 'en-GB') return base;
   return null;
 }
diff --git a/site/js/voice-parser.js b/site/js/voice-parser.js
index 7b1d4e0..3c9a6f5 100644
--- a/site/js/voice-parser.js
+++ b/site/js/voice-parser.js
@@ -29,5 +29,8 @@ export function normalizePrompt(text) {
   return String(text ?? '')
     .toLowerCase()
     .replace(/[“”]/g, '"')
+    .replace(/\\baura\\s+os\\b/g, 'blood aura')
+    .replace(/\\bopen\\s+teleprompter\\b/g, 'start invisible teleprompter')
+    .replace(/\\beye\\s+contact\\b/g, '18 degree eye-contact column')
     .trim();
 }
diff --git a/tools/verify-site.mjs b/tools/verify-site.mjs
index 55c9f21..aab0417 100755
--- a/tools/verify-site.mjs
+++ b/tools/verify-site.mjs
@@ -55,5 +55,6 @@ export const KEY_MARKERS = [
   'Bose', 'USB-C DP Alt Mode', 'NeuTTS Mini 1', '47 ms', '24 spatial tools', 'OpenAI Subscription',
   'Blood XR', '5-level electrochromic', '22 built-in', '9 languages', '5–8 seconds', 'MIT',
+  'Spatial Dev Cockpit', '18° eye-contact column', 'SSH', 'unified diff',
   'blood-aura.wasm', 'additive', 'Switch to IMAX Cinema and dim lenses to 5',
   'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit', '360 carousel ring', 'Prism Cyan',
 ];
@@ -238,4 +239,6 @@ function checkSite() {
   const jsFiles = readdirSync(jsDir).filter((file) => file.endsWith('.js')).sort();
   stats.jsFiles = jsFiles.length;
   const jsSources = Object.fromEntries(jsFiles.map((file) => [file, read(join(jsDir, file))]));
+  const devCockpit = jsSources['dev-cockpit-demo.js'] || '';
+  record(devCockpit.includes('mountDevCockpitDemo'), 'dev cockpit demo exports a mountable controller');
   for (const file of jsFiles) {
diff --git a/site/js/dev-cockpit-demo.js b/site/js/dev-cockpit-demo.js
new file mode 100644
index 0000000..1a2b3c4
--- /dev/null
+++ b/site/js/dev-cockpit-demo.js
@@ -0,0 +1,8 @@
+// Blood Aura — Interactive Spatial Dev Cockpit (SSH · Diff Reviewer · Teleprompter).
+// Pure engines are exported for Node tests; mountDevCockpitDemo attaches to the DOM.
+export const TELEPROMPTER_COLUMN_DEG = 18;
+export const WPM_MIN = 80;
+export const WPM_MAX = 240;
+export const DEFAULT_WPM = 150;
+export const SAMPLE_SCRIPT = 'Welcome to Blood Aura, the spatial OS for XREAL Aura.';
+export function mountDevCockpitDemo(containerEl, options = {}) {}
`;

export const BLOOD_AURA_SAMPLE_DIFF = SAMPLE_DIFF;

/** Pre-parsed form of `SAMPLE_DIFF` used by the mounted diff reviewer. */
export const SAMPLE_DIFF_PARSED = parseUnifiedDiff(SAMPLE_DIFF);

export function normalizeHunkIndex(value, hunkCount) {
  const count = Math.max(0, Math.floor(finiteNumber(hunkCount, 0)));
  if (count === 0) return 0;
  const raw = Math.floor(finiteNumber(value, 0));
  return ((raw % count) + count) % count;
}

export function buildHunkView(parsed, hunkIndex = 0, comments = []) {
  const hunks = parsed && Array.isArray(parsed.hunks) ? parsed.hunks : [];
  const count = hunks.length;
  const commentList = Array.isArray(comments) ? comments.filter(Boolean) : [];
  if (!count) {
    return {
      hunkIndex: 0,
      hunkCount: 0,
      hunk: null,
      file: null,
      header: '',
      label: 'No hunks',
      hunkStats: '+0 −0',
      rowsHtml: '<p class="dc-diff-empty">No unified diff hunks to review.</p>',
      commentCount: commentList.length,
    };
  }
  const idx = normalizeHunkIndex(hunkIndex, count);
  const hunk = hunks[idx];
  const commentMap = new Map(commentList.map((comment) => [comment.id, comment]));
  return {
    hunkIndex: idx,
    hunkCount: count,
    hunk,
    file: hunk.file,
    header: hunk.header,
    label: `Hunk ${idx + 1} / ${count}`,
    hunkStats: `+${hunk.additions} −${hunk.deletions}`,
    rowsHtml: renderDiffRows(hunk, commentMap),
    commentCount: commentList.length,
  };
}

const DEFAULT_ROW_COMMENTS = Object.freeze({
  add: 'Review note: confirm this addition is covered by node --test.',
  del: 'Review note: check no caller still relies on this line.',
  context: 'Review note: context worth a second look before merge.',
});

function rowCommentText(row) {
  return DEFAULT_ROW_COMMENTS[row && row.type] || DEFAULT_ROW_COMMENTS.context;
}

function rowAnchorLine(row) {
  if (!row) return 0;
  if (row.newLine !== null && row.newLine !== undefined) return row.newLine;
  if (row.oldLine !== null && row.oldLine !== undefined) return row.oldLine;
  return 0;
}

/** Render hunk rows as escaped HTML with inline review threads. */
export function renderDiffRows(hunk, commentMap) {
  if (!hunk || !Array.isArray(hunk.rows)) {
    return '<p class="dc-diff-empty">No diff rows available.</p>';
  }
  const map = commentMap instanceof Map
    ? commentMap
    : new Map((Array.isArray(commentMap) ? commentMap : []).map((comment) => [comment.id, comment]));
  const out = [];
  for (const row of hunk.rows) {
    if (row.type === 'note') {
      out.push(`<div class="dc-diff-note-row" data-dc-note-row>${escapeHtml(row.text)}</div>`);
      continue;
    }
    const note = map.get(row.id);
    const sign = row.type === 'add' ? '+' : (row.type === 'del' ? '−' : ' ');
    const anchor = rowAnchorLine(row);
    const oldLine = row.oldLine === null || row.oldLine === undefined ? '' : String(row.oldLine);
    const newLine = row.newLine === null || row.newLine === undefined ? '' : String(row.newLine);
    out.push(
      `<div class="dc-diff-row is-${row.type}${note ? ' has-comment' : ''}" data-dc-row="${escapeHtml(row.id)}" data-dc-row-type="${row.type}" role="button" tabindex="0" aria-pressed="${note ? 'true' : 'false'}" aria-label="Line ${anchor}, ${row.type}. Toggle inline review note.">`
      + `<span class="dc-ln dc-ln-old" aria-hidden="true">${oldLine}</span>`
      + `<span class="dc-ln dc-ln-new" aria-hidden="true">${newLine}</span>`
      + `<span class="dc-sign" aria-hidden="true">${sign}</span>`
      + `<code class="dc-code">${row.text ? escapeHtml(row.text) : '&nbsp;'}</code>`
      + (note ? '<span class="dc-comment-badge" aria-hidden="true">💬 1</span>' : '')
      + '</div>',
    );
    if (note) {
      out.push(
        `<div class="dc-diff-thread" data-dc-note="${escapeHtml(row.id)}">`
        + '<span class="dc-thread-dot" aria-hidden="true">💬</span>'
        + `<span class="dc-thread-text">${escapeHtml(note.text)}</span>`
        + '</div>',
      );
    }
  }
  return out.join('');
}

/* ── 4. Invisible teleprompter engine ─────────────────────────────────────── */

export function clampWpm(value, fallback = DEFAULT_WPM) {
  const fb = clamp(finiteNumber(fallback, DEFAULT_WPM), WPM_MIN, WPM_MAX);
  if (value === null || value === undefined || value === '') return fb;
  const n = typeof value === 'number' ? value : Number(value);
  if (!Number.isFinite(n)) return fb;
  return clamp(n, WPM_MIN, WPM_MAX);
}

/** Normalize one script/spoken word for voice matching ("Aura," -> "aura"). */
export function normalizeWordToken(word) {
  return String(word ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[’']/g, '')
    .replace(/[^a-z0-9]+/g, '');
}

/** Split text into normalized word tokens, dropping empties. */
export function tokenizeWords(text) {
  return String(text ?? '')
    .split(/\s+/)
    .map((word) => normalizeWordToken(word))
    .filter(Boolean);
}

function splitScriptWords(script) {
  return String(script ?? '').split(/\s+/).filter(Boolean);
}

/** Immutable normalizer for teleprompter state; also derives index/progress fields. */
export function normalizeTeleprompterState(input) {
  const source = input && typeof input === 'object' ? input : {};
  let words;
  if (Array.isArray(source.words)) {
    words = source.words.map((word) => String(word)).filter((word) => word.length > 0);
  } else if (typeof source.script === 'string') {
    words = splitScriptWords(source.script);
  } else {
    words = splitScriptWords(TELEPROMPTER_SCRIPT);
  }
  const wordCount = words.length;
  const wpm = clampWpm(source.wpm, DEFAULT_WPM);
  let positionRaw = finiteNumber(source.position, NaN);
  if (!Number.isFinite(positionRaw)) {
    // Accept callers that only know `wordIndex` (integer cursor) instead of `position`.
    positionRaw = finiteNumber(source.wordIndex, 0);
    if (Number.isFinite(positionRaw)) positionRaw = Math.floor(positionRaw);
  }
  let position = clamp(positionRaw, 0, wordCount);
  const reachedEnd = wordCount === 0 || position >= wordCount - 1e-9;
  if (reachedEnd) position = wordCount;
  const playing = !reachedEnd && (source.playing === undefined ? true : Boolean(source.playing));
  const wordIndex = Math.min(wordCount, Math.floor(position + 1e-9));
  const progress = wordCount === 0 ? 1 : clamp(position / wordCount, 0, 1);
  return {
    script: typeof source.script === 'string' ? source.script : words.join(' '),
    words,
    wordCount,
    wpm,
    playing,
    position,
    wordIndex,
    progress,
    completed: reachedEnd,
    elapsedSec: Math.max(0, finiteNumber(source.elapsedSec, 0)),
    voiceHits: nonNegInt(source.voiceHits),
    voiceMisses: nonNegInt(source.voiceMisses),
    matchedWords: nonNegInt(source.matchedWords),
    lastDeltaWords: Math.max(0, finiteNumber(source.lastDeltaWords, 0)),
    lastVoiceText: typeof source.lastVoiceText === 'string' ? source.lastVoiceText : '',
  };
}

/** Create fresh teleprompter state from `{ script | words, wpm, playing }`. */
export function createTeleprompterState(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  return normalizeTeleprompterState({
    script: typeof opts.script === 'string' ? opts.script : undefined,
    words: Array.isArray(opts.words) ? opts.words : undefined,
    wpm: opts.wpm,
    playing: opts.playing,
  });
}

/**
 * Advance the teleprompter by `dtSec` seconds at its WPM (clamped 80–240).
 * Pure and immutable. Paused (`playing: false`) or completed states do not move.
 */
export function stepTeleprompter(state, dtSec) {
  const base = normalizeTeleprompterState(state);
  const dt = Number.isFinite(Number(dtSec)) && Number(dtSec) > 0 ? Number(dtSec) : 0;
  if (!base.playing || base.completed || dt <= 0) return base;
  const wordsPerSec = base.wpm / 60;
  const target = base.position + wordsPerSec * dt;
  const reachedEnd = target >= base.wordCount - 1e-9;
  const nextPosition = reachedEnd ? base.wordCount : target;
  const timeUsed = reachedEnd
    ? Math.min(dt, (base.wordCount - base.position) / wordsPerSec)
    : dt;
  return normalizeTeleprompterState({
    ...base,
    position: nextPosition,
    playing: !reachedEnd,
    elapsedSec: base.elapsedSec + Math.max(0, timeUsed),
  });
}

/**
 * Align a spoken transcript with the upcoming script and snap forward.
 *
 * Takes the longest suffix of `spokenText` that matches a contiguous run of
 * upcoming script words starting at (or up to `VOICE_LOOKAHEAD_WORDS` after)
 * the current word. Never moves backwards; a miss increments `voiceMisses`.
 */
export function alignVoiceWords(state, spokenText) {
  const base = normalizeTeleprompterState(state);
  const rawSpoken = Array.isArray(spokenText)
    ? spokenText.map((part) => String(part ?? '')).join(' ')
    : (typeof spokenText === 'string'
      ? spokenText
      : (spokenText === null || spokenText === undefined ? '' : String(spokenText)));
  const spokenTokens = tokenizeWords(rawSpoken);
  if (!spokenTokens.length) {
    return { ...base, matchedWords: 0, lastDeltaWords: 0 };
  }
  const scriptTokens = base.words.map((word) => normalizeWordToken(word));
  const anchor = base.wordIndex;
  let match = null;
  if (anchor < scriptTokens.length) {
    const maxRun = Math.min(spokenTokens.length, scriptTokens.length - anchor);
    for (let runLength = maxRun; runLength >= 1 && !match; runLength -= 1) {
      const suffixStart = spokenTokens.length - runLength;
      const maxSkip = Math.min(VOICE_LOOKAHEAD_WORDS, scriptTokens.length - anchor - runLength);
      for (let skip = 0; skip <= maxSkip; skip += 1) {
        let ok = true;
        for (let j = 0; j < runLength; j += 1) {
          if (scriptTokens[anchor + skip + j] !== spokenTokens[suffixStart + j]) {
            ok = false;
            break;
          }
        }
        if (ok) {
          match = { runLength, skip, end: anchor + skip + runLength };
          break;
        }
      }
    }
  }
  if (!match) {
    return {
      ...base,
      voiceMisses: base.voiceMisses + 1,
      matchedWords: 0,
      lastDeltaWords: 0,
      lastVoiceText: rawSpoken,
    };
  }
  const nextPosition = Math.min(base.wordCount, match.end);
  const reachedEnd = nextPosition >= base.wordCount - 1e-9;
  const deltaSec = Math.max(0, nextPosition - base.position) * 60 / base.wpm;
  return normalizeTeleprompterState({
    ...base,
    position: reachedEnd ? base.wordCount : nextPosition,
    playing: reachedEnd ? false : base.playing,
    elapsedSec: base.elapsedSec + deltaSec,
    voiceHits: base.voiceHits + 1,
    matchedWords: match.runLength,
    lastDeltaWords: Math.max(0, nextPosition - base.position),
    lastVoiceText: rawSpoken,
  });
}

/** Human-readable voice-sync status line for the prompter HUD. */
export function describePrompterStatus(prompter) {
  const p = normalizeTeleprompterState(prompter);
  if (p.completed) {
    const locks = `${p.voiceHits} voice lock${p.voiceHits === 1 ? '' : 's'}`;
    return `Script complete · ${p.wordCount} words · ${locks}`;
  }
  if (p.matchedWords > 0) {
    return `Voice sync locked ${p.matchedWords} word${p.matchedWords === 1 ? '' : 's'} → word ${p.wordIndex} of ${p.wordCount}`;
  }
  if (p.lastVoiceText) {
    return `Voice sync missed "${truncateText(p.lastVoiceText, 28)}" · still on word ${p.wordIndex + 1}`;
  }
  if (p.voiceHits > 0) {
    return `Voice sync locked ${p.voiceHits}× · word ${p.wordIndex + 1} of ${p.wordCount}`;
  }
  return `Voice sync idle · word ${p.wordIndex + 1} of ${p.wordCount} · ${Math.max(0, p.wordCount - p.wordIndex)} words left`;
}

/** Render the narrow eye-contact column word spans (escaped HTML). */
export function renderPrompterColumn(prompter) {
  const p = normalizeTeleprompterState(prompter);
  if (!p.words.length) return '<span class="dc-word is-upcoming">No script loaded.</span>';
  const current = p.completed ? -1 : p.wordIndex;
  return p.words.map((word, index) => {
    let cls = 'is-upcoming';
    if (p.completed || index < p.wordIndex) cls = 'is-spoken';
    else if (index === current) cls = 'is-current';
    const currentAttr = index === current ? ' aria-current="true"' : '';
    return `<span class="dc-word ${cls}" data-dc-word="${index}"${currentAttr}>${escapeHtml(word)}</span>`;
  }).join(' ');
}

/* ── 5. Markup builders (headless-safe) ───────────────────────────────────── */

const SHELL_BANNER = Object.freeze([
  '\x1b[1;31m◈ Blood Aura\x1b[0m \x1b[1mSpatial Dev Shell\x1b[0m \x1b[90m· XREAL Aura · Android XR\x1b[0m',
  '\x1b[90mSSH ed25519 → aura-puck · 120 Hz · 70° FOV · additive #000000 · 12 ms\x1b[0m',
  'Type \x1b[36mhelp\x1b[0m for commands, or tap a chip below.',
]);

export function normalizeTabId(tab) {
  if (typeof tab !== 'string') return null;
  const key = tab.trim().toLowerCase();
  if (key === 'terminal' || key === 'ssh' || key === 'shell') return 'terminal';
  if (key === 'diff' || key === 'reviewer' || key === 'review' || key === 'git') return 'diff';
  if (key === 'prompter' || key === 'teleprompter' || key === 'prompt') return 'prompter';
  return null;
}

function normalizeTerminalState(input) {
  const source = input && typeof input === 'object' ? input : {};
  const shell = normalizeShellState(source);
  const history = Array.isArray(source.history)
    ? source.history.filter((entry) => entry && typeof entry === 'object').map((entry) => ({
      command: String(entry.command ?? ''),
      prompt: typeof entry.prompt === 'string' ? entry.prompt : buildShellPrompt(shell),
      exitCode: Math.floor(finiteNumber(entry.exitCode, 0)),
      lines: Array.isArray(entry.lines)
        ? entry.lines.map((line) => {
          if (typeof line === 'string') {
            const parsed = parseAnsiLine(line);
            return { raw: line, html: parsed.html, plain: parsed.text };
          }
          const raw = String(line && line.raw !== undefined ? line.raw : '');
          const parsed = parseAnsiLine(raw);
          return {
            raw,
            html: typeof line.html === 'string' ? line.html : parsed.html,
            plain: typeof line.plain === 'string' ? line.plain : parsed.text,
          };
        })
        : [],
    }))
    : [];
  return {
    ...shell,
    bannerVisible: source.bannerVisible !== false,
    history,
    commandsRun: nonNegInt(source.commandsRun),
    lastExitCode: Math.floor(finiteNumber(source.lastExitCode, 0)),
  };
}

export function formatWpm(wpm) {
  const value = clampWpm(wpm, DEFAULT_WPM);
  return Number.isInteger(value) ? String(value) : String(Math.round(value * 10) / 10);
}

/** Build the initial controller state for `buildDevCockpitMarkup` / `mountDevCockpitDemo`. */
export function createDevCockpitState(options = {}) {
  const opts = options && typeof options === 'object' ? options : {};
  const tab = normalizeTabId(opts.tab) || 'terminal';
  const reduced = opts.reducedMotion === true;
  const playing = opts.autoPlay === true && !reduced;
  return {
    tab,
    terminal: {
      cwd: typeof opts.cwd === 'string' && opts.cwd ? opts.cwd : DEFAULT_CWD,
      user: typeof opts.user === 'string' && opts.user ? opts.user : DEFAULT_USER,
      host: typeof opts.host === 'string' && opts.host ? opts.host : DEFAULT_HOST,
      branch: typeof opts.branch === 'string' && opts.branch ? opts.branch : DEFAULT_BRANCH,
      version: typeof opts.version === 'string' && opts.version ? opts.version : BLOOD_VERSION,
      protocol: BLOOD_PROTOCOL_VERSION,
      dirty: opts.dirty !== false,
      bannerVisible: opts.banner !== false,
      history: [],
      commandsRun: 0,
      lastExitCode: 0,
    },
    diff: {
      hunkIndex: 0,
      comments: [],
    },
    prompter: createTeleprompterState({
      script: typeof opts.script === 'string' ? opts.script : TELEPROMPTER_SCRIPT,
      wpm: opts.wpm === undefined ? DEFAULT_WPM : opts.wpm,
      playing,
    }),
  };
}

function renderTerminalLine(raw) {
  const parsed = parseAnsiLine(raw);
  return `<div class="dc-term-line">${parsed.html || '&nbsp;'}</div>`;
}

/** Render banner + history entries for the SSH terminal scrollback. */
export function renderTerminalHistory(terminal) {
  const t = normalizeTerminalState(terminal);
  const out = [];
  if (t.bannerVisible) {
    for (const raw of SHELL_BANNER) out.push(renderTerminalLine(raw));
  }
  for (const entry of t.history) {
    out.push('<div class="dc-term-entry">');
    out.push(
      `<div class="dc-term-cmd"><span class="dc-term-prompt">${escapeHtml(entry.prompt)}</span>`
      + `<span class="dc-term-cmd-text">${escapeHtml(entry.command)}</span></div>`,
    );
    for (const line of entry.lines) {
      out.push(`<div class="dc-term-line">${line.html || '&nbsp;'}</div>`);
    }
    out.push('</div>');
  }
  if (!out.length) {
    out.push('<div class="dc-term-line dc-term-muted">&nbsp;</div>');
  }
  return out.join('');
}

function playButtonLabel(playing, reducedMotion) {
  if (reducedMotion) return '▶ Step word';
  return playing ? '⏸ Pause' : '▶ Play';
}

/**
 * Build the full dev cockpit markup for a given state. All dynamic values are
 * HTML-escaped; safe to call in headless tests.
 */
export function buildDevCockpitMarkup(state, parsedDiff = SAMPLE_DIFF_PARSED) {
  const raw = state && typeof state === 'object' ? state : {};
  const activeTab = normalizeTabId(raw.tab) || 'terminal';
  const terminal = normalizeTerminalState(raw.terminal);
  const prompter = normalizeTeleprompterState(raw.prompter);
  const comments = Array.isArray(raw.diff && raw.diff.comments) ? raw.diff.comments.filter(Boolean) : [];
  const parsed = parsedDiff && Array.isArray(parsedDiff.hunks) ? parsedDiff : SAMPLE_DIFF_PARSED;
  const stats = parsed.stats || emptyDiffStats();
  const diffState = raw.diff && typeof raw.diff === 'object' ? raw.diff : {};
  const view = buildHunkView(parsed, diffState.hunkIndex, comments);
  const prompt = buildShellPrompt(terminal);
  const tabLabel = (id) => TAB_LABELS[id];
  const tabIndex = (id) => String(TAB_IDS.indexOf(id) + 1).padStart(2, '0');
  const commentLabel = `${comments.length} comment${comments.length === 1 ? '' : 's'}`;
  const reducedMotion = raw.reducedMotion === true;
  const wpmText = formatWpm(prompter.wpm);
  const currentWordNumber = prompter.completed ? prompter.wordCount : prompter.wordIndex + 1;
  const progressPct = (prompter.progress * 100).toFixed(1);
  const columnLabel = `Invisible teleprompter ${TELEPROMPTER_COLUMN_DEG} degree eye-contact column`;

  const tabs = TAB_IDS.map((id) => {
    const active = id === activeTab;
    return `<button type="button" role="tab" class="dc-tab${active ? ' is-active' : ''}" data-dc-tab="${id}" aria-selected="${active ? 'true' : 'false'}" aria-label="${escapeHtml(tabLabel(id))}">`
      + `<span class="dc-tab-num" aria-hidden="true">${tabIndex(id)}</span>`
      + `<span class="dc-tab-name">${escapeHtml(tabLabel(id))}</span>`
      + '</button>';
  }).join('');

  const chips = SHELL_COMMANDS.map((command) => (
    `<button type="button" class="dc-chip" data-dc-cmd="${escapeHtml(command)}">${escapeHtml(command)}</button>`
  )).join('');

  const wordsHtml = renderPrompterColumn(prompter);
  const playLabel = playButtonLabel(prompter.playing, reducedMotion);

  return `<div class="dc-demo" data-dc-active-tab="${activeTab}">
  <header class="dc-head">
    <div class="dc-brand">
      <span class="dc-mark" aria-hidden="true"><span class="dc-mark-core"></span></span>
      <div class="dc-brand-copy">
        <p class="dc-kicker">Blood Aura · Developer Lab · Wave 8</p>
        <h3 class="dc-title">Spatial Dev Cockpit</h3>
      </div>
    </div>
    <div class="dc-tabs" role="tablist" aria-label="Developer lab views">${tabs}</div>
  </header>
  <div class="dc-panels">
    <section class="dc-panel dc-panel-terminal${activeTab === 'terminal' ? ' is-active' : ''}" data-dc-panel="terminal" role="tabpanel" aria-label="Spatial SSH terminal"${activeTab === 'terminal' ? '' : ' hidden'}>
      <div class="dc-term-frame">
        <div class="dc-term-bar">
          <span class="dc-dots" aria-hidden="true"><i></i><i></i><i></i></span>
          <span class="dc-term-title">${escapeHtml(terminal.user)}@${escapeHtml(terminal.host)} · ${escapeHtml(terminal.cwd)}</span>
          <span class="dc-term-badge"><span class="dc-live-dot" aria-hidden="true"></span>SSH ed25519 · additive #000000</span>
        </div>
        <div class="dc-term-screen" data-dc-term-output role="log" aria-live="polite" aria-label="Spatial SSH terminal output">${renderTerminalHistory(terminal)}</div>
        <form class="dc-term-form" data-dc-form autocomplete="off">
          <span class="dc-term-prompt" data-dc-prompt>${escapeHtml(prompt)}</span>
          <input class="dc-term-input" type="text" name="command" data-dc-term-input inputmode="text" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="type help…" aria-label="Spatial SSH command">
          <button class="dc-btn dc-btn-run" type="submit">Run ↵</button>
        </form>
        <div class="dc-chips" role="group" aria-label="Quick shell commands">${chips}</div>
      </div>
      <p class="dc-panel-note">Simulated Blood Aura dev shell · pure-black <code>#000000</code> additive panel with ANSI SGR color. Nothing leaves your browser.</p>
    </section>
    <section class="dc-panel dc-panel-diff${activeTab === 'diff' ? ' is-active' : ''}" data-dc-panel="diff" role="tabpanel" aria-label="Git diff reviewer"${activeTab === 'diff' ? '' : ' hidden'}>
      <div class="dc-diff-frame">
        <div class="dc-diff-head">
          <div class="dc-diff-heading">
            <p class="dc-kicker">PR #119 · feat(wave-8): Spatial Dev Cockpit</p>
            <h4 class="dc-diff-title">Unified Diff Reviewer</h4>
          </div>
          <div class="dc-diff-stats">
            <span class="dc-stat dc-stat-add" title="Added lines">+${stats.additions}</span>
            <span class="dc-stat dc-stat-del" title="Deleted lines">−${stats.deletions}</span>
            <span class="dc-stat dc-stat-hunk" data-dc-hunk-label>${escapeHtml(view.label)}</span>
            <span class="dc-stat dc-stat-comment" data-dc-comment-count>${escapeHtml(commentLabel)}</span>
          </div>
        </div>
        <div class="dc-diff-filebar">
          <span class="dc-diff-file" data-dc-diff-file>${escapeHtml(view.file || '—')}</span>
          <span class="dc-diff-hunk-header" data-dc-hunk-header>${escapeHtml(view.header || '')}</span>
          <span class="dc-diff-hunk-stats" data-dc-hunk-stats>${escapeHtml(view.hunkStats)}</span>
        </div>
        <div class="dc-diff-body" data-dc-diff-body>${view.rowsHtml}</div>
        <div class="dc-diff-foot">
          <div class="dc-diff-nav" role="group" aria-label="Diff hunk navigation">
            <button type="button" class="dc-btn dc-btn-ghost" data-dc-action="diff-prev" aria-label="Previous diff hunk">← Prev hunk</button>
            <button type="button" class="dc-btn dc-btn-ghost" data-dc-action="diff-next" aria-label="Next diff hunk">Next hunk →</button>
          </div>
          <span class="dc-hint">Click any diff line to drop or clear an inline review note.</span>
        </div>
      </div>
      <p class="dc-panel-note">${stats.files} files · ${stats.hunks} hunks · +${stats.additions} / −${stats.deletions} lines across the sample PR · ${stats.context} context lines.</p>
    </section>
    <section class="dc-panel dc-panel-prompter${activeTab === 'prompter' ? ' is-active' : ''}" data-dc-panel="prompter" role="tabpanel" aria-label="Invisible teleprompter"${activeTab === 'prompter' ? '' : ' hidden'}>
      <div class="dc-prompter">
        <div class="dc-prompter-copy">
          <p class="dc-kicker">Invisible Teleprompter · gaze-locked presenter view</p>
          <h4 class="dc-prompter-title">Speak through the glass, not at a screen.</h4>
          <p class="dc-prompter-blurb">The script sits in a narrow ${TELEPROMPTER_COLUMN_DEG}° eye-contact column tucked just below the lens, so the audience sees your eyes while every next word stays in peripheral focus.</p>
          <div class="dc-eye-card">
            <div class="dc-eye-visual" aria-hidden="true"><span class="dc-eye-ring"><span class="dc-eye-pip"></span></span></div>
            <div class="dc-eye-copy">
              <strong class="dc-eye-deg">${TELEPROMPTER_COLUMN_DEG}° <span>eye-contact column</span></strong>
              <span class="dc-eye-sub">70° FOV display · gaze stays at camera height while the column scrolls</span>
            </div>
          </div>
          <div class="dc-prompter-controls" role="group" aria-label="Teleprompter controls">
            <button type="button" class="dc-btn dc-btn-primary" data-dc-action="prompter-toggle" aria-pressed="${prompter.playing ? 'true' : 'false'}"><span data-dc-play-label>${escapeHtml(playLabel)}</span></button>
            <button type="button" class="dc-btn" data-dc-action="prompter-voice">🎙 Simulate Voice Sync</button>
            <button type="button" class="dc-btn dc-btn-ghost" data-dc-action="prompter-reset">↺ Reset</button>
          </div>
          <label class="dc-wpm">
            <span class="dc-wpm-head"><span>Pace</span><span><strong data-dc-wpm-out>${escapeHtml(wpmText)}</strong> WPM</span></span>
            <input class="dc-wpm-range" type="range" min="${WPM_MIN}" max="${WPM_MAX}" step="${WPM_STEP}" value="${escapeHtml(wpmText)}" data-dc-wpm aria-label="Teleprompter pace in words per minute" aria-valuetext="${escapeHtml(wpmText)} words per minute">
            <span class="dc-wpm-scale" aria-hidden="true"><span>${WPM_MIN} calm</span><span>${DEFAULT_WPM} natural</span><span>${WPM_MAX} keynote</span></span>
          </label>
        </div>
        <div class="dc-prompter-stage">
          <div class="dc-stage-optics" aria-hidden="true"></div>
          <div class="dc-stage-top">
            <span class="dc-stage-chip"><span class="dc-live-dot" aria-hidden="true"></span>Invisible column</span>
            <span class="dc-stage-readout" data-dc-word-count>Word ${currentWordNumber} of ${prompter.wordCount}</span>
          </div>
          <div class="dc-column" data-dc-prompter-column role="group" aria-label="${escapeHtml(columnLabel)}">${wordsHtml}</div>
          <div class="dc-stage-track"><span class="dc-progress-fill" data-dc-progress style="width:${progressPct}%"></span></div>
          <div class="dc-stage-bottom">
            <span class="dc-voice-status" data-dc-voice-status role="status" aria-live="polite">${escapeHtml(describePrompterStatus(prompter))}</span>
            <span class="dc-stage-pace">${escapeHtml(wpmText)} WPM · ${Math.max(1, Math.round((prompter.wordCount / prompter.wpm) * 60))}s read</span>
          </div>
        </div>
      </div>
      <p class="dc-panel-note">Voice sync snaps forward only when spoken words match the upcoming script · WPM clamped ${WPM_MIN}–${WPM_MAX}.</p>
    </section>
  </div>
  <footer class="dc-foot">
    <span class="dc-foot-brand"><span class="dc-foot-dot" aria-hidden="true"></span>Blood Aura · XREAL Aura · Android XR</span>
    <span class="dc-foot-meta">70° FOV additive optics · 120 Hz · 47 ms NeuTTS · MIT</span>
  </footer>
</div>`;
}

/* ── 6. Scoped styles ─────────────────────────────────────────────────────── */

export const DEV_COCKPIT_CSS = `
.dc-demo {
  --dc-black: #000000;
  --dc-ink: #05060a;
  --dc-panel: rgba(10, 13, 21, 0.86);
  --dc-glass: rgba(17, 22, 34, 0.62);
  --dc-line: rgba(142, 162, 204, 0.16);
  --dc-line-strong: rgba(142, 162, 204, 0.28);
  --dc-text: #e9edf6;
  --dc-muted: #8b93a7;
  --dc-crimson: #ff2e58;
  --dc-crimson-soft: rgba(255, 46, 88, 0.16);
  --dc-cyan: #2ee6f6;
  --dc-cyan-soft: rgba(46, 230, 246, 0.14);
  --dc-green: #3ddc97;
  --dc-amber: #ffd166;
  --dc-mono: "JetBrains Mono", "SFMono-Regular", ui-monospace, Menlo, Consolas, "Liberation Mono", monospace;
  --dc-sans: "Inter", "SF Pro Display", ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, sans-serif;
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 0;
  color: var(--dc-text);
  font-family: var(--dc-sans);
  font-size: 15px;
  line-height: 1.5;
  background:
    radial-gradient(1100px 420px at 8% -10%, rgba(255, 46, 88, 0.16), transparent 62%),
    radial-gradient(900px 380px at 96% 0%, rgba(46, 230, 246, 0.12), transparent 60%),
    linear-gradient(165deg, rgba(13, 16, 25, 0.96), rgba(5, 6, 10, 0.98) 58%, rgba(9, 11, 18, 0.97));
  border: 1px solid var(--dc-line-strong);
  border-radius: 24px;
  overflow: hidden;
  isolation: isolate;
  box-shadow:
    0 30px 80px rgba(0, 0, 0, 0.62),
    0 0 0 1px rgba(255, 255, 255, 0.03) inset,
    0 1px 0 rgba(255, 255, 255, 0.08) inset;
  -webkit-backdrop-filter: blur(18px) saturate(125%);
  backdrop-filter: blur(18px) saturate(125%);
}
.dc-demo *,
.dc-demo *::before,
.dc-demo *::after { box-sizing: border-box; }
.dc-demo [hidden] { display: none !important; }
.dc-demo button,
.dc-demo input { font: inherit; color: inherit; }
.dc-demo button { cursor: pointer; }
.dc-demo code { font-family: var(--dc-mono); }
.dc-demo :focus-visible {
  outline: 2px solid var(--dc-cyan);
  outline-offset: 2px;
}

/* Header */
.dc-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 14px 20px;
  padding: 20px 24px 16px;
  border-bottom: 1px solid var(--dc-line);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.045), rgba(255, 255, 255, 0));
}
.dc-brand { display: flex; align-items: center; gap: 14px; min-width: 0; }
.dc-mark {
  position: relative;
  flex: 0 0 auto;
  width: 42px;
  height: 42px;
  display: grid;
  place-items: center;
  border-radius: 14px;
  background:
    radial-gradient(circle at 32% 28%, rgba(255, 255, 255, 0.35), transparent 42%),
    linear-gradient(140deg, var(--dc-crimson), #a4123a 62%, #211020);
  box-shadow: 0 0 26px rgba(255, 46, 88, 0.42), 0 1px 0 rgba(255, 255, 255, 0.28) inset;
}
.dc-mark::before,
.dc-mark::after {
  content: "";
  position: absolute;
  inset: 9px;
  border: 1px solid rgba(255, 255, 255, 0.72);
  border-radius: 6px;
  transform: rotate(45deg);
}
.dc-mark::after { inset: 15px; border-color: var(--dc-cyan); border-radius: 3px; }
.dc-mark-core { width: 6px; height: 6px; border-radius: 50%; background: #fff; box-shadow: 0 0 12px #fff; }
.dc-brand-copy { min-width: 0; }
.dc-kicker {
  margin: 0 0 2px;
  color: var(--dc-cyan);
  font-family: var(--dc-mono);
  font-size: 10.5px;
  font-weight: 600;
  letter-spacing: 0.14em;
  text-transform: uppercase;
}
.dc-title { margin: 0; font-size: 21px; line-height: 1.15; font-weight: 700; letter-spacing: -0.015em; }

/* Tabs */
.dc-tabs {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
  padding: 4px;
  border: 1px solid var(--dc-line);
  border-radius: 14px;
  background: rgba(0, 0, 0, 0.42);
  box-shadow: 0 1px 0 rgba(255, 255, 255, 0.04) inset;
}
.dc-tab {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 9px 13px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: var(--dc-muted);
  font-size: 13px;
  font-weight: 600;
  white-space: nowrap;
  transition: color 0.18s ease, background 0.18s ease, border-color 0.18s ease, box-shadow 0.18s ease;
}
.dc-tab:hover { color: var(--dc-text); background: rgba(255, 255, 255, 0.05); }
.dc-tab-num { font-family: var(--dc-mono); font-size: 10px; color: var(--dc-cyan); opacity: 0.8; }
.dc-tab.is-active {
  color: #fff;
  border-color: rgba(255, 46, 88, 0.42);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.26), rgba(46, 230, 246, 0.1));
  box-shadow: 0 0 22px rgba(255, 46, 88, 0.18), 0 1px 0 rgba(255, 255, 255, 0.1) inset;
}

/* Panels */
.dc-panels { position: relative; }
.dc-panel { display: none; padding: 20px 24px 6px; }
.dc-panel.is-active { display: block; animation: dc-panel-in 0.28s ease both; }
.dc-panel-note {
  margin: 14px 2px 10px;
  color: var(--dc-muted);
  font-size: 12px;
  line-height: 1.55;
}
.dc-panel-note code { color: var(--dc-cyan); font-size: 11.5px; }

/* Shared buttons / chips */
.dc-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  padding: 9px 14px;
  border: 1px solid var(--dc-line-strong);
  border-radius: 11px;
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.075), rgba(255, 255, 255, 0.025));
  color: var(--dc-text);
  font-size: 12.5px;
  font-weight: 600;
  line-height: 1.2;
  white-space: nowrap;
  transition: border-color 0.18s ease, background 0.18s ease, transform 0.18s ease, box-shadow 0.18s ease;
}
.dc-btn:hover {
  border-color: rgba(46, 230, 246, 0.5);
  background: linear-gradient(180deg, rgba(46, 230, 246, 0.14), rgba(46, 230, 246, 0.04));
  box-shadow: 0 0 18px rgba(46, 230, 246, 0.14);
}
.dc-btn:active { transform: translateY(1px); }
.dc-btn-primary {
  border-color: rgba(255, 46, 88, 0.55);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.36), rgba(255, 46, 88, 0.14));
  box-shadow: 0 0 22px rgba(255, 46, 88, 0.2);
}
.dc-btn-primary:hover {
  border-color: rgba(255, 120, 140, 0.8);
  background: linear-gradient(135deg, rgba(255, 46, 88, 0.5), rgba(255, 46, 88, 0.2));
  box-shadow: 0 0 26px rgba(255, 46, 88, 0.32);
}
.dc-btn-ghost { background: rgba(0, 0, 0, 0.28); }
.dc-btn-run { border-color: rgba(46, 230, 246, 0.42); background: rgba(46, 230, 246, 0.12); color: #dffcff; }

/* Tab 1 — Spatial SSH terminal */
.dc-term-frame {
  position: relative;
  overflow: hidden;
  border: 1px solid var(--dc-line-strong);
  border-radius: 18px;
  background: var(--dc-black);
  box-shadow: 0 22px 50px rgba(0, 0, 0, 0.55), 0 0 0 1px rgba(255, 255, 255, 0.035) inset;
}
.dc-term-frame::before {
  content: "";
  position: absolute;
  inset: 0;
  z-index: 2;
  pointer-events: none;
  border-radius: inherit;
  box-shadow:
    0 0 0 1px rgba(255, 46, 88, 0.2) inset,
    0 0 42px rgba(46, 230, 246, 0.08) inset;
}
.dc-term-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 14px;
  padding: 11px 16px;
  border-bottom: 1px solid rgba(142, 162, 204, 0.14);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.055), rgba(255, 255, 255, 0.012));
  color: var(--dc-muted);
  font-family: var(--dc-mono);
  font-size: 11px;
}
.dc-dots { display: inline-flex; gap: 6px; }
.dc-dots i { width: 10px; height: 10px; border-radius: 50%; background: #ff5f57; box-shadow: 0 0 10px rgba(255, 95, 87, 0.5); }
.dc-dots i:nth-child(2) { background: #febc2e; box-shadow: 0 0 10px rgba(254, 188, 46, 0.45); }
.dc-dots i:nth-child(3) { background: #28c840; box-shadow: 0 0 10px rgba(40, 200, 64, 0.45); }
.dc-term-title { color: #cfd6e6; }
.dc-term-badge {
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: var(--dc-cyan);
  font-size: 10px;
  letter-spacing: 0.06em;
  text-transform: uppercase;
}
.dc-live-dot {
  display: inline-block;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--dc-green);
  box-shadow: 0 0 10px var(--dc-green);
  animation: dc-pulse 2s ease-in-out infinite;
}
.dc-term-screen {
  position: relative;
  min-height: 290px;
  max-height: 410px;
  overflow-y: auto;
  padding: 16px 18px 10px;
  background: #000000;
  color: #e8ecf5;
  font-family: var(--dc-mono);
  font-size: 12.5px;
  line-height: 1.6;
  scrollbar-color: rgba(142, 162, 204, 0.35) transparent;
  scrollbar-width: thin;
}
.dc-term-screen::after {
  content: "";
  position: absolute;
  inset: 0;
  pointer-events: none;
  background: repeating-linear-gradient(180deg, rgba(255, 255, 255, 0.022) 0 1px, transparent 1px 4px);
  mix-blend-mode: screen;
  opacity: 0.5;
}
.dc-term-entry { margin-top: 12px; }
.dc-term-cmd { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 3px; }
.dc-term-prompt { color: var(--dc-crimson); font-weight: 700; }
.dc-term-cmd-text { color: #ffffff; font-weight: 600; }
.dc-term-line { min-height: 1.6em; white-space: pre-wrap; overflow-wrap: anywhere; }
.dc-term-muted { opacity: 0.45; }
.dc-ansi { font-family: inherit; }
.dc-ansi-bold { font-weight: 700; }
.dc-ansi-italic { font-style: italic; }
.dc-ansi-dim { opacity: 0.62; }
.dc-term-form {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 12px 16px;
  border-top: 1px solid rgba(142, 162, 204, 0.14);
  background: #000000;
  font-family: var(--dc-mono);
  font-size: 12.5px;
}
.dc-term-form .dc-term-prompt { flex: 0 0 auto; white-space: nowrap; }
.dc-term-input {
  flex: 1 1 auto;
  min-width: 60px;
  padding: 7px 10px;
  border: 1px solid rgba(142, 162, 204, 0.22);
  border-radius: 9px;
  background: rgba(255, 255, 255, 0.035);
  color: #fff;
  font-family: var(--dc-mono);
  font-size: 12.5px;
  caret-color: var(--dc-cyan);
  transition: border-color 0.18s ease, box-shadow 0.18s ease;
}
.dc-term-input::placeholder { color: rgba(139, 147, 167, 0.65); }
.dc-term-input:focus { outline: none; border-color: rgba(46, 230, 246, 0.65); box-shadow: 0 0 0 3px rgba(46, 230, 246, 0.16); }
.dc-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding: 12px 16px 15px;
  border-top: 1px solid rgba(142, 162, 204, 0.1);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.018), rgba(0, 0, 0, 0));
}
.dc-chip {
  padding: 6px 11px;
  border: 1px solid rgba(142, 162, 204, 0.2);
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.035);
  color: #cfd6e6;
  font-family: var(--dc-mono);
  font-size: 11px;
  line-height: 1.2;
  transition: color 0.16s ease, border-color 0.16s ease, background 0.16s ease, box-shadow 0.16s ease;
}
.dc-chip:hover {
  color: #fff;
  border-color: rgba(46, 230, 246, 0.55);
  background: rgba(46, 230, 246, 0.12);
  box-shadow: 0 0 14px rgba(46, 230, 246, 0.16);
}

/* Tab 2 — Git diff reviewer */
.dc-diff-frame {
  overflow: hidden;
  border: 1px solid var(--dc-line-strong);
  border-radius: 18px;
  background: rgba(0, 0, 0, 0.44);
  box-shadow: 0 22px 50px rgba(0, 0, 0, 0.42);
}
.dc-diff-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px 18px;
  padding: 15px 18px 13px;
  border-bottom: 1px solid var(--dc-line);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.05), rgba(255, 255, 255, 0.012));
}
.dc-diff-heading { min-width: 0; }
.dc-diff-title { margin: 0; font-size: 17px; font-weight: 700; letter-spacing: -0.01em; }
.dc-diff-stats { display: flex; flex-wrap: wrap; align-items: center; gap: 7px; font-family: var(--dc-mono); font-size: 11px; }
.dc-stat {
  display: inline-flex;
  align-items: center;
  padding: 5px 9px;
  border: 1px solid var(--dc-line);
  border-radius: 8px;
  background: rgba(255, 255, 255, 0.035);
  color: #cfd6e6;
  white-space: nowrap;
}
.dc-stat-add { color: var(--dc-green); border-color: rgba(61, 220, 151, 0.32); background: rgba(61, 220, 151, 0.1); }
.dc-stat-del { color: #ff8095; border-color: rgba(255, 128, 149, 0.32); background: rgba(255, 46, 88, 0.1); }
.dc-stat-hunk { color: var(--dc-cyan); border-color: rgba(46, 230, 246, 0.3); background: rgba(46, 230, 246, 0.08); }
.dc-stat-comment { color: var(--dc-amber); border-color: rgba(255, 209, 102, 0.3); background: rgba(255, 209, 102, 0.08); }
.dc-diff-filebar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 12px;
  padding: 9px 18px;
  border-bottom: 1px solid var(--dc-line);
  background: rgba(255, 255, 255, 0.022);
  font-family: var(--dc-mono);
  font-size: 11px;
}
.dc-diff-file { color: #fff; font-weight: 600; }
.dc-diff-hunk-header { color: var(--dc-muted); overflow-wrap: anywhere; }
.dc-diff-hunk-stats { margin-left: auto; color: var(--dc-muted); white-space: nowrap; }
.dc-diff-body { max-height: 360px; overflow-y: auto; padding: 6px 0; scrollbar-color: rgba(142, 162, 204, 0.35) transparent; scrollbar-width: thin; }
.dc-diff-empty { margin: 18px; color: var(--dc-muted); font-size: 13px; }
.dc-diff-row {
  display: grid;
  grid-template-columns: 3.4em 3.4em 1.7em minmax(0, 1fr) auto;
  align-items: start;
  gap: 0;
  padding: 1px 14px 1px 0;
  border-left: 2px solid transparent;
  color: #d8deee;
  font-family: var(--dc-mono);
  font-size: 12px;
  line-height: 1.65;
  cursor: pointer;
  transition: background 0.14s ease, border-color 0.14s ease;
}
.dc-diff-row:hover { background: rgba(46, 230, 246, 0.07); border-left-color: var(--dc-cyan); }
.dc-diff-row.is-add { background: rgba(61, 220, 151, 0.085); color: #d9fbea; }
.dc-diff-row.is-add:hover { background: rgba(61, 220, 151, 0.15); border-left-color: var(--dc-green); }
.dc-diff-row.is-del { background: rgba(255, 46, 88, 0.11); color: #ffe0e6; }
.dc-diff-row.is-del:hover { background: rgba(255, 46, 88, 0.18); border-left-color: var(--dc-crimson); }
.dc-diff-row.has-comment { box-shadow: 0 0 0 1px rgba(255, 209, 102, 0.34) inset; }
.dc-ln {
  padding-right: 9px;
  color: rgba(139, 147, 167, 0.7);
  font-size: 10.5px;
  text-align: right;
  user-select: none;
}
.dc-ln-new { border-right: 1px solid rgba(142, 162, 204, 0.14); }
.dc-sign { text-align: center; color: var(--dc-muted); font-weight: 700; user-select: none; }
.dc-diff-row.is-add .dc-sign { color: var(--dc-green); }
.dc-diff-row.is-del .dc-sign { color: var(--dc-crimson); }
.dc-code { padding: 0 8px; background: transparent; color: inherit; font-size: 12px; white-space: pre-wrap; overflow-wrap: anywhere; }
.dc-comment-badge {
  align-self: center;
  margin-left: 8px;
  padding: 1px 7px;
  border: 1px solid rgba(255, 209, 102, 0.42);
  border-radius: 999px;
  background: rgba(255, 209, 102, 0.14);
  color: var(--dc-amber);
  font-size: 10px;
  line-height: 1.5;
  white-space: nowrap;
}
.dc-diff-thread {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 2px 16px 8px 7.4em;
  padding: 8px 11px;
  border: 1px solid rgba(255, 209, 102, 0.28);
  border-radius: 10px;
  background: rgba(255, 209, 102, 0.075);
  color: #ffeec2;
  font-size: 12px;
  line-height: 1.45;
}
.dc-thread-dot { flex: 0 0 auto; }
.dc-thread-text { overflow-wrap: anywhere; }
.dc-diff-note-row {
  padding: 2px 18px 2px 8.8em;
  color: rgba(139, 147, 167, 0.8);
  font-family: var(--dc-mono);
  font-size: 10.5px;
  font-style: italic;
  white-space: pre-wrap;
}
.dc-diff-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px 16px;
  padding: 12px 16px 14px;
  border-top: 1px solid var(--dc-line);
  background: linear-gradient(180deg, rgba(255, 255, 255, 0.02), rgba(0, 0, 0, 0.16));
}
.dc-diff-nav { display: flex; flex-wrap: wrap; gap: 8px; }
.dc-hint { color: var(--dc-muted); font-size: 11.5px; }

/* Tab 3 — Invisible teleprompter */
.dc-prompter {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(260px, 320px);
  gap: 22px;
  align-items: stretch;
}
.dc-prompter-copy { min-width: 0; padding: 2px 0; }
.dc-prompter-title { margin: 2px 0 8px; font-size: 21px; line-height: 1.18; font-weight: 700; letter-spacing: -0.015em; }
.dc-prompter-blurb { margin: 0 0 15px; max-width: 56ch; color: #b8c0d4; font-size: 13.5px; line-height: 1.62; }
.dc-eye-card {
  display: flex;
  align-items: center;
  gap: 13px;
  margin-bottom: 15px;
  padding: 11px 13px;
  border: 1px solid var(--dc-line);
  border-radius: 14px;
  background: linear-gradient(120deg, rgba(46, 230, 246, 0.08), rgba(255, 46, 88, 0.05));
}
.dc-eye-visual { flex: 0 0 auto; }
.dc-eye-ring {
  position: relative;
  display: grid;
  place-items: center;
  width: 42px;
  height: 42px;
  border-radius: 50%;
  border: 1px solid rgba(46, 230, 246, 0.42);
  background: radial-gradient(circle, rgba(46, 230, 246, 0.2), transparent 68%);
  box-shadow: 0 0 18px rgba(46, 230, 246, 0.16);
}
.dc-eye-ring::before {
  content: "";
  position: absolute;
  inset: 7px 3px;
  border: 1px solid rgba(255, 255, 255, 0.55);
  border-radius: 50%;
}
.dc-eye-pip { width: 8px; height: 8px; border-radius: 50%; background: var(--dc-cyan); box-shadow: 0 0 10px var(--dc-cyan); }
.dc-eye-copy { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.dc-eye-deg { color: #fff; font-family: var(--dc-mono); font-size: 14px; }
.dc-eye-deg span { color: var(--dc-cyan); font-family: var(--dc-sans); font-size: 11px; font-weight: 600; letter-spacing: 0.04em; text-transform: uppercase; }
.dc-eye-sub { color: var(--dc-muted); font-size: 11.5px; line-height: 1.4; }
.dc-prompter-controls { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 16px; }
.dc-wpm { display: flex; flex-direction: column; gap: 7px; padding: 12px 14px; border: 1px solid var(--dc-line); border-radius: 14px; background: rgba(0, 0, 0, 0.3); }
.dc-wpm-head { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; color: var(--dc-muted); font-size: 11.5px; letter-spacing: 0.04em; text-transform: uppercase; }
.dc-wpm-head strong { color: #fff; font-family: var(--dc-mono); font-size: 14px; letter-spacing: 0; }
.dc-wpm-range { width: 100%; height: 22px; margin: 0; accent-color: var(--dc-cyan); cursor: pointer; }
.dc-wpm-scale { display: flex; justify-content: space-between; gap: 8px; color: var(--dc-muted); font-family: var(--dc-mono); font-size: 10px; }
.dc-prompter-stage {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  padding: 14px 14px 13px;
  border: 1px solid rgba(142, 162, 204, 0.24);
  border-radius: 18px;
  background:
    radial-gradient(120% 70% at 50% 0%, rgba(46, 230, 246, 0.1), transparent 58%),
    linear-gradient(180deg, rgba(5, 6, 10, 0.94), rgba(0, 0, 0, 0.98));
  box-shadow: 0 24px 50px rgba(0, 0, 0, 0.5), 0 0 0 1px rgba(255, 255, 255, 0.035) inset;
  overflow: hidden;
}
.dc-stage-optics {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background:
    linear-gradient(90deg, transparent 0, rgba(46, 230, 246, 0.06) 50%, transparent 100%),
    repeating-linear-gradient(180deg, rgba(255, 255, 255, 0.02) 0 1px, transparent 1px 5px);
  opacity: 0.7;
}
.dc-stage-top,
.dc-stage-bottom { position: relative; z-index: 1; display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px 10px; font-family: var(--dc-mono); font-size: 10px; color: var(--dc-muted); }
.dc-stage-chip { display: inline-flex; align-items: center; gap: 6px; padding: 4px 8px; border: 1px solid rgba(46, 230, 246, 0.28); border-radius: 999px; background: rgba(46, 230, 246, 0.08); color: var(--dc-cyan); letter-spacing: 0.06em; text-transform: uppercase; }
.dc-stage-readout { color: #cfd6e6; }
/* 18° eye-contact column: deliberately narrow (min(100%, 270px)) so gaze stays at lens height. */
.dc-column {
  position: relative;
  z-index: 1;
  width: 100%;
  max-width: 270px;
  min-height: 240px;
  max-height: 310px;
  margin: 0 auto;
  padding: 16px 12px;
  overflow-y: auto;
  border: 1px solid rgba(142, 162, 204, 0.16);
  border-radius: 14px;
  background: rgba(0, 0, 0, 0.42);
  box-shadow: 0 0 34px rgba(46, 230, 246, 0.06) inset;
  font-size: 16px;
  font-weight: 500;
  line-height: 1.62;
  letter-spacing: -0.005em;
  text-align: left;
  scrollbar-color: rgba(142, 162, 204, 0.3) transparent;
  scrollbar-width: thin;
  -webkit-mask-image: linear-gradient(180deg, transparent 0, #000 12%, #000 86%, transparent 100%);
  mask-image: linear-gradient(180deg, transparent 0, #000 12%, #000 86%, transparent 100%);
}
.dc-word { display: inline; padding: 1px 2px; border-radius: 5px; transition: color 0.2s ease, background 0.2s ease, box-shadow 0.2s ease; }
.dc-word.is-spoken { color: rgba(232, 236, 245, 0.26); }
.dc-word.is-upcoming { color: rgba(232, 236, 245, 0.72); }
.dc-word.is-current {
  color: #ffffff;
  background: linear-gradient(120deg, rgba(255, 46, 88, 0.42), rgba(46, 230, 246, 0.16));
  box-shadow: 0 0 20px rgba(255, 46, 88, 0.3), 0 0 0 1px rgba(255, 128, 149, 0.34) inset;
}
.dc-stage-track { position: relative; z-index: 1; height: 4px; overflow: hidden; border-radius: 999px; background: rgba(142, 162, 204, 0.16); }
.dc-progress-fill { display: block; height: 100%; border-radius: inherit; background: linear-gradient(90deg, var(--dc-crimson), var(--dc-cyan)); box-shadow: 0 0 12px rgba(46, 230, 246, 0.5); transition: width 0.2s linear; }
.dc-voice-status { color: #d9e0ef; }
.dc-stage-pace { color: var(--dc-muted); white-space: nowrap; }

/* Footer */
.dc-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px 16px;
  padding: 13px 24px 15px;
  border-top: 1px solid var(--dc-line);
  background: rgba(0, 0, 0, 0.32);
  color: var(--dc-muted);
  font-family: var(--dc-mono);
  font-size: 10.5px;
  letter-spacing: 0.03em;
}
.dc-foot-brand { display: inline-flex; align-items: center; gap: 8px; color: #cfd6e6; }
.dc-foot-dot { width: 6px; height: 6px; border-radius: 50%; background: var(--dc-crimson); box-shadow: 0 0 10px var(--dc-crimson); }

@keyframes dc-panel-in {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: translateY(0); }
}
@keyframes dc-pulse {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.38; }
}

@media (max-width: 820px) {
  .dc-demo { font-size: 14px; border-radius: 18px; }
  .dc-head { padding: 16px 16px 13px; }
  .dc-panel { padding: 16px 14px 4px; }
  .dc-prompter { grid-template-columns: minmax(0, 1fr); gap: 16px; }
  .dc-column { max-width: 100%; }
  .dc-term-screen { min-height: 240px; max-height: 340px; padding: 13px 13px 8px; font-size: 11.5px; }
  .dc-term-form { flex-wrap: wrap; padding: 10px 12px; }
  .dc-chips { padding: 10px 12px 13px; }
  .dc-diff-foot { padding: 11px 12px 13px; }
  .dc-diff-row { grid-template-columns: 2.7em 2.7em 1.4em minmax(0, 1fr) auto; }
  .dc-diff-thread { margin-left: 5.9em; }
  .dc-foot { padding: 12px 16px 14px; }
}
@media (max-width: 520px) {
  .dc-tabs { width: 100%; }
  .dc-tab { flex: 1 1 auto; justify-content: center; padding: 8px 9px; font-size: 12px; }
  .dc-tab-num { display: none; }
  .dc-title { font-size: 18px; }
  .dc-term-form .dc-term-prompt { flex-basis: 100%; }
  .dc-diff-row { font-size: 11px; }
  .dc-code { font-size: 11px; }
}
@media (prefers-reduced-motion: reduce) {
  .dc-demo *,
  .dc-demo *::before,
  .dc-demo *::after {
    animation: none !important;
    transition: none !important;
    scroll-behavior: auto !important;
  }
}
`;

/** Inject the scoped stylesheet once per document. Safe no-op without a DOM. */
export function ensureDevCockpitStyles(doc) {
  if (!doc || !doc.head || typeof doc.createElement !== 'function') return null;
  try {
    if (typeof doc.getElementById === 'function') {
      const existing = doc.getElementById(DEV_COCKPIT_STYLE_ID);
      if (existing) return existing;
    }
    const style = doc.createElement('style');
    style.id = DEV_COCKPIT_STYLE_ID;
    if (typeof style.setAttribute === 'function') style.setAttribute('data-dc-styles', '');
    style.textContent = DEV_COCKPIT_CSS;
    doc.head.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/** True when the host document asks for reduced motion. Safe without a DOM. */
export function prefersReducedMotion(doc) {
  try {
    const view = doc && doc.defaultView;
    if (!view || typeof view.matchMedia !== 'function') return false;
    const query = view.matchMedia('(prefers-reduced-motion: reduce)');
    return Boolean(query && query.matches);
  } catch {
    return false;
  }
}

/* ── 7. Mountable interactive controller ──────────────────────────────────── */

const mountedInstances = new WeakMap();

function snapshotPrompter(prompter) {
  return { ...prompter, words: prompter.words.slice() };
}

class DevCockpitDemo {
  constructor(container, options = {}) {
    const opts = options && typeof options === 'object' ? options : {};
    this.container = container;
    this.options = opts;
    this._destroyed = false;
    this._clockRunning = false;
    this._rafId = null;
    this._timer = null;
    this._lastTs = null;
    this._raf = null;
    this._caf = null;

    this._doc = container.ownerDocument
      || (typeof document !== 'undefined' ? document : null);
    this._view = opts.window
      || (this._doc && this._doc.defaultView)
      || (typeof window !== 'undefined' ? window : null);
    this.reducedMotion = typeof opts.reducedMotion === 'boolean'
      ? opts.reducedMotion
      : prefersReducedMotion(this._doc);

    ensureDevCockpitStyles(this._doc);

    this.parsed = parseUnifiedDiff(typeof opts.diff === 'string' ? opts.diff : SAMPLE_DIFF);
    this.state = createDevCockpitState({
      ...opts,
      reducedMotion: this.reducedMotion,
      autoPlay: opts.autoPlay === true,
    });
    this.state.diff.hunkIndex = normalizeHunkIndex(this.state.diff.hunkIndex, this.parsed.hunks.length);

    this._onClick = (event) => this._handleClick(event);
    this._onSubmit = (event) => this._handleSubmit(event);
    this._onInput = (event) => this._handleInput(event);

    this.el = {
      root: null,
      tabs: [],
      panels: [],
      termOutput: null,
      termInput: null,
      termForm: null,
      termPrompt: null,
      diffBody: null,
      hunkLabel: null,
      commentCount: null,
      diffFile: null,
      hunkHeader: null,
      hunkStats: null,
      prompterColumn: null,
      wpmInput: null,
      wpmOut: null,
      playLabel: null,
      playBtn: null,
      voiceStatus: null,
      wordCount: null,
      progressBar: null,
    };

    container.innerHTML = buildDevCockpitMarkup(this.state, this.parsed);
    this._cacheRefs();
    this._attachListeners();
    this._renderAll();
    this._syncClock();
  }

  _cacheRefs() {
    const root = this.container;
    const q = (sel) => (typeof root.querySelector === 'function' ? root.querySelector(sel) : null);
    const qa = (sel) => (typeof root.querySelectorAll === 'function' ? Array.from(root.querySelectorAll(sel)) : []);

    this.el.root = q('.dc-demo');
    this.el.tabs = qa('[data-dc-tab]');
    this.el.panels = qa('[data-dc-panel]');
    this.el.termOutput = q('[data-dc-term-output]');
    this.el.termInput = q('[data-dc-term-input]');
    this.el.termForm = q('[data-dc-form]');
    this.el.termPrompt = q('[data-dc-prompt]');
    this.el.diffBody = q('[data-dc-diff-body]');
    this.el.hunkLabel = q('[data-dc-hunk-label]');
    this.el.commentCount = q('[data-dc-comment-count]');
    this.el.diffFile = q('[data-dc-diff-file]');
    this.el.hunkHeader = q('[data-dc-hunk-header]');
    this.el.hunkStats = q('[data-dc-hunk-stats]');
    this.el.prompterColumn = q('[data-dc-prompter-column]');
    this.el.wpmInput = q('[data-dc-wpm]');
    this.el.wpmOut = q('[data-dc-wpm-out]');
    this.el.playBtn = q('[data-dc-action="prompter-toggle"]');
    this.el.playLabel = q('[data-dc-play-label]');
    this.el.voiceStatus = q('[data-dc-voice-status]');
    this.el.wordCount = q('[data-dc-word-count]');
    this.el.progressBar = q('[data-dc-progress]');
  }

  _attachListeners() {
    if (typeof this.container.addEventListener !== 'function') return;
    this.container.addEventListener('click', this._onClick);
    this.container.addEventListener('submit', this._onSubmit);
    this.container.addEventListener('input', this._onInput);
    this.container.addEventListener('change', this._onInput);
  }

  _detachListeners() {
    if (typeof this.container.removeEventListener !== 'function') return;
    this.container.removeEventListener('click', this._onClick);
    this.container.removeEventListener('submit', this._onSubmit);
    this.container.removeEventListener('input', this._onInput);
    this.container.removeEventListener('change', this._onInput);
  }

  /* ── Event delegation ─────────────────────────────────────────────────── */

  _handleClick(event) {
    if (this._destroyed || !event) return;
    const target = event.target;
    const trigger = target && typeof target.closest === 'function'
      ? target.closest('[data-dc-tab],[data-dc-cmd],[data-dc-action],[data-dc-row]')
      : null;
    if (!trigger || typeof trigger.getAttribute !== 'function') return;
    if (typeof this.container.contains === 'function' && !this.container.contains(trigger)) return;

    const rowId = trigger.getAttribute('data-dc-row');
    if (rowId !== null && rowId !== undefined) {
      this.toggleComment(rowId);
      return;
    }
    const action = trigger.getAttribute('data-dc-action');
    if (action) {
      this._dispatchAction(action);
      return;
    }
    const command = trigger.getAttribute('data-dc-cmd');
    if (command !== null && command !== undefined) {
      this.runCommand(command);
      return;
    }
    const tab = trigger.getAttribute('data-dc-tab');
    if (tab !== null && tab !== undefined) this.setTab(tab);
  }

  _handleSubmit(event) {
    if (this._destroyed) return;
    if (event && typeof event.preventDefault === 'function') event.preventDefault();
    let value = '';
    const input = this.el.termInput;
    if (input && typeof input.value === 'string') {
      value = input.value;
    } else if (event && event.target && typeof event.target.querySelector === 'function') {
      const field = event.target.querySelector('[data-dc-term-input]');
      if (field && typeof field.value === 'string') value = field.value;
    }
    if (input) {
      input.value = '';
      if (typeof input.focus === 'function') input.focus();
    }
    return this.runCommand(value);
  }

  _handleInput(event) {
    if (this._destroyed || !event) return;
    const target = event.target;
    if (!target) return;
    let slider = null;
    if (typeof target.closest === 'function') {
      slider = target.closest('[data-dc-wpm]');
    } else if (typeof target.getAttribute === 'function' && target.getAttribute('data-dc-wpm') !== null) {
      slider = target;
    }
    if (!slider) return;
    this.setWpm(slider.value);
  }

  _dispatchAction(action) {
    if (action === 'prompter-toggle') this.togglePlayback();
    else if (action === 'prompter-voice') this.syncVoice();
    else if (action === 'prompter-reset') this.resetPrompter();
    else if (action === 'diff-next') this.nextHunk();
    else if (action === 'diff-prev') this.prevHunk();
  }

  /* ── Clock ────────────────────────────────────────────────────────────── */

  _resolveClock() {
    const view = this._view;
    const opts = this.options;
    if (typeof opts.requestAnimationFrame === 'function' && typeof opts.cancelAnimationFrame === 'function') {
      return {
        raf: (fn) => opts.requestAnimationFrame(fn),
        caf: (id) => opts.cancelAnimationFrame(id),
        interval: false,
      };
    }
    if (view && typeof view.requestAnimationFrame === 'function' && typeof view.cancelAnimationFrame === 'function') {
      return {
        raf: (fn) => view.requestAnimationFrame(fn),
        caf: (id) => view.cancelAnimationFrame(id),
        interval: false,
      };
    }
    return { raf: null, caf: null, interval: typeof setInterval === 'function' };
  }

  _syncClock() {
    const shouldRun = !this._destroyed
      && !this.reducedMotion
      && this.state.prompter.playing
      && !this.state.prompter.completed;
    if (shouldRun && !this._clockRunning) this._startClock();
    else if (!shouldRun && this._clockRunning) this._stopClock();
  }

  _startClock() {
    if (this._destroyed || this._clockRunning || this.reducedMotion) return;
    if (!this.state.prompter.playing || this.state.prompter.completed) return;
    const clock = this._resolveClock();
    if (clock.raf && clock.caf) {
      this._clockRunning = true;
      this._lastTs = null;
      const loop = (ts) => {
        if (this._destroyed || !this._clockRunning) return;
        const now = finiteNumber(ts, 0);
        const dtMs = this._lastTs === null ? 0 : clamp(now - this._lastTs, 0, 1000);
        this._lastTs = now;
        if (dtMs > 0) {
          this.state.prompter = stepTeleprompter(this.state.prompter, dtMs / 1000);
          this._renderPrompter();
        }
        if (this.state.prompter.completed || !this.state.prompter.playing) {
          this._clockRunning = false;
          this._rafId = null;
          this._lastTs = null;
          this._renderPrompter();
          return;
        }
        this._rafId = clock.raf(loop);
      };
      this._rafId = clock.raf(loop);
    } else if (clock.interval) {
      this._clockRunning = true;
      this._timer = setInterval(() => {
        if (this._destroyed || !this._clockRunning) return;
        this.state.prompter = stepTeleprompter(this.state.prompter, 0.1);
        this._renderPrompter();
        if (this.state.prompter.completed || !this.state.prompter.playing) {
          this._stopClock();
          this._renderPrompter();
        }
      }, 100);
    }
  }

  _stopClock() {
    this._clockRunning = false;
    this._lastTs = null;
    if (this._rafId !== null) {
      const clock = this._resolveClock();
      if (clock.caf) {
        try { clock.caf(this._rafId); } catch { /* ignore */ }
      }
      this._rafId = null;
    }
    if (this._timer !== null) {
      try { clearInterval(this._timer); } catch { /* ignore */ }
      this._timer = null;
    }
  }

  /* ── Rendering ────────────────────────────────────────────────────────── */

  _renderAll() {
    this._syncTabs();
    this._renderTerminal();
    this._renderDiff();
    this._renderPrompter();
  }

  _syncTabs() {
    const active = this.state.tab;
    if (this.el.root && typeof this.el.root.setAttribute === 'function') {
      this.el.root.setAttribute('data-dc-active-tab', active);
    }
    for (const tab of this.el.tabs) {
      const id = tab && typeof tab.getAttribute === 'function' ? tab.getAttribute('data-dc-tab') : null;
      const on = id === active;
      if (tab.classList && typeof tab.classList.toggle === 'function') tab.classList.toggle('is-active', on);
      if (typeof tab.setAttribute === 'function') tab.setAttribute('aria-selected', on ? 'true' : 'false');
    }
    for (const panel of this.el.panels) {
      const id = panel && typeof panel.getAttribute === 'function' ? panel.getAttribute('data-dc-panel') : null;
      const on = id === active;
      if (panel.classList && typeof panel.classList.toggle === 'function') panel.classList.toggle('is-active', on);
      if (on) {
        if (typeof panel.removeAttribute === 'function') panel.removeAttribute('hidden');
      } else if (typeof panel.setAttribute === 'function') {
        panel.setAttribute('hidden', '');
      }
    }
  }

  _renderTerminal() {
    const terminal = this.state.terminal;
    if (this.el.termOutput) {
      this.el.termOutput.innerHTML = renderTerminalHistory(terminal);
      if (typeof this.el.termOutput.scrollHeight === 'number') {
        this.el.termOutput.scrollTop = this.el.termOutput.scrollHeight;
      }
    }
    if (this.el.termPrompt) {
      this.el.termPrompt.textContent = buildShellPrompt(terminal);
    }
  }

  _renderDiff() {
    const view = buildHunkView(this.parsed, this.state.diff.hunkIndex, this.state.diff.comments);
    this.state.diff.hunkIndex = view.hunkIndex;
    if (this.el.diffBody) this.el.diffBody.innerHTML = view.rowsHtml;
    if (this.el.hunkLabel) this.el.hunkLabel.textContent = view.label;
    if (this.el.commentCount) {
      const count = view.commentCount;
      this.el.commentCount.textContent = `${count} comment${count === 1 ? '' : 's'}`;
    }
    if (this.el.diffFile) this.el.diffFile.textContent = view.file || '—';
    if (this.el.hunkHeader) this.el.hunkHeader.textContent = view.header || '';
    if (this.el.hunkStats) this.el.hunkStats.textContent = view.hunkStats;
    if (this.el.diffBody && typeof this.el.diffBody.scrollHeight === 'number') {
      this.el.diffBody.scrollTop = 0;
    }
  }

  _renderPrompter() {
    const p = this.state.prompter;
    if (this.el.prompterColumn) {
      this.el.prompterColumn.innerHTML = renderPrompterColumn(p);
// scroll the current word into view when a real DOM element supports it
      if (typeof this.el.prompterColumn.querySelector === 'function') {
        const current = this.el.prompterColumn.querySelector('.dc-word.is-current');
        if (current && typeof current.offsetTop === 'number' && typeof this.el.prompterColumn.scrollTop === 'number') {
          const top = current.offsetTop || 0;
          this.el.prompterColumn.scrollTop = Math.max(0, top - 110);
        }
      }
    }
    const wpmText = formatWpm(p.wpm);
    if (this.el.wpmOut) this.el.wpmOut.textContent = wpmText;
    if (this.el.wpmInput) {
      const nextVal = String(wpmText);
      if (this.el.wpmInput.value !== nextVal) this.el.wpmInput.value = nextVal;
      if (typeof this.el.wpmInput.setAttribute === 'function') {
        this.el.wpmInput.setAttribute('aria-valuetext', `${wpmText} words per minute`);
      }
    }
    if (this.el.voiceStatus) this.el.voiceStatus.textContent = describePrompterStatus(p);
    if (this.el.wordCount) {
      const shown = p.completed ? p.wordCount : p.wordIndex + 1;
      this.el.wordCount.textContent = `Word ${shown} of ${p.wordCount}`;
    }
    if (this.el.progressBar && this.el.progressBar.style) {
      this.el.progressBar.style.width = `${(p.progress * 100).toFixed(1)}%`;
    }
    if (this.el.playLabel) this.el.playLabel.textContent = playButtonLabel(p.playing, this.reducedMotion);
    if (this.el.playBtn && typeof this.el.playBtn.setAttribute === 'function') {
      this.el.playBtn.setAttribute('aria-pressed', p.playing ? 'true' : 'false');
    }
  }

  /* ── Public controller methods ────────────────────────────────────────── */

  setTab(tab) {
    if (this._destroyed) return null;
    const id = normalizeTabId(tab);
    if (!id) return null;
    this.state.tab = id;
    this._syncTabs();
    this._renderPrompter();
    this._syncClock();
    return id;
  }

  runCommand(cmd) {
    if (this._destroyed) return null;
    const terminal = this.state.terminal;
    const result = runSimulatedShellCommand(cmd, {
      cwd: terminal.cwd,
      user: terminal.user,
      host: terminal.host,
      branch: terminal.branch,
      version: terminal.version,
      protocol: terminal.protocol,
      dirty: terminal.dirty,
      uptimeSec: terminal.uptimeSec,
    });
    terminal.cwd = result.nextState.cwd;
    terminal.lastExitCode = result.exitCode;
    if (result.clear) {
      terminal.bannerVisible = false;
      terminal.history = [];
    } else if (result.command) {
      terminal.commandsRun += 1;
      terminal.history.push({
        command: result.command,
        prompt: result.prompt,
        exitCode: result.exitCode,
        lines: result.lines.map((line) => ({ raw: line.raw, html: line.html, plain: line.plain })),
      });
      if (terminal.history.length > MAX_TERMINAL_ENTRIES) {
        terminal.history.splice(0, terminal.history.length - MAX_TERMINAL_ENTRIES);
      }
    }
    this._renderTerminal();
    return result;
  }

  stepPrompter(dtSec = 0.1) {
    if (this._destroyed) return null;
    const wasPlaying = this.state.prompter.playing;
    const advanced = stepTeleprompter({ ...this.state.prompter, playing: true }, dtSec);
    this.state.prompter = normalizeTeleprompterState({
      ...advanced,
      playing: advanced.completed ? false : wasPlaying,
    });
    this._renderPrompter();
    this._syncClock();
    return snapshotPrompter(this.state.prompter);
  }

  syncVoice(spokenText) {
    if (this._destroyed) return null;
    let text = spokenText;
    if (text === undefined) {
      const p = this.state.prompter;
      if (p.completed) return snapshotPrompter(p);
      const start = Math.min(p.wordIndex, p.words.length);
      text = p.words.slice(start, start + 3).join(' ');
    }
    this.state.prompter = alignVoiceWords(this.state.prompter, text);
    this._renderPrompter();
    this._syncClock();
    return snapshotPrompter(this.state.prompter);
  }

  nextHunk() {
    if (this._destroyed) return null;
    const count = this.parsed.hunks.length;
    if (!count) return null;
    this.state.diff.hunkIndex = (this.state.diff.hunkIndex + 1) % count;
    this._renderDiff();
    return this._focusHunk();
  }

  prevHunk() {
    if (this._destroyed) return null;
    const count = this.parsed.hunks.length;
    if (!count) return null;
    this.state.diff.hunkIndex = (this.state.diff.hunkIndex - 1 + count) % count;
    this._renderDiff();
    return this._focusHunk();
  }

  _focusHunk() {
    const count = this.parsed.hunks.length;
    if (!count) return null;
    const index = normalizeHunkIndex(this.state.diff.hunkIndex, count);
    const hunk = this.parsed.hunks[index];
    return {
      ...hunk,
      index,
      hunkIndex: index,
      hunkCount: count,
      rows: hunk.rows.map((row) => ({ ...row })),
    };
  }

  setWpm(wpm) {
    if (this._destroyed) return null;
    const next = clampWpm(wpm, this.state.prompter.wpm);
    this.state.prompter = normalizeTeleprompterState({ ...this.state.prompter, wpm: next });
    this._renderPrompter();
    return this.state.prompter.wpm;
  }

  togglePlayback() {
    if (this._destroyed) return null;
    let p = this.state.prompter;
    if (p.completed) {
      p = normalizeTeleprompterState({
        ...p,
        position: 0,
        elapsedSec: 0,
        playing: false,
        voiceHits: 0,
        voiceMisses: 0,
        matchedWords: 0,
        lastDeltaWords: 0,
        lastVoiceText: '',
      });
    }
    if (this.reducedMotion) {
      // Reduced-motion presenters step one word per press instead of animating.
      const advanced = stepTeleprompter({ ...p, playing: true }, 60 / p.wpm);
      this.state.prompter = advanced.completed
        ? advanced
        : normalizeTeleprompterState({ ...advanced, playing: false });
      this._renderPrompter();
      return snapshotPrompter(this.state.prompter);
    }
    const nextPlaying = !p.playing;
    this.state.prompter = normalizeTeleprompterState({ ...p, playing: nextPlaying });
    this._syncClock();
    this._renderPrompter();
    return snapshotPrompter(this.state.prompter);
  }

  resetPrompter() {
    if (this._destroyed) return null;
    this.state.prompter = createTeleprompterState({
      script: this.state.prompter.script,
      wpm: this.state.prompter.wpm,
      playing: false,
    });
    this._syncClock();
    this._renderPrompter();
    return snapshotPrompter(this.state.prompter);
  }

  _findRow(rowId) {
    const key = String(rowId ?? '');
    for (const hunk of this.parsed.hunks) {
      for (const row of hunk.rows) {
        if (row.id === key) return { hunk, row };
      }
    }
    return null;
  }

  toggleComment(rowId, text) {
    if (this._destroyed) return null;
    const found = this._findRow(rowId);
    if (!found || found.row.type === 'note') return null;
    const { hunk, row } = found;
    const comments = this.state.diff.comments;
    const existing = comments.findIndex((comment) => comment.id === row.id);
    if (existing >= 0) {
      comments.splice(existing, 1);
      this._renderDiff();
      return null;
    }
    const comment = {
      id: row.id,
      hunkIndex: hunk.index,
      file: hunk.file,
      rowIndex: row.index,
      type: row.type,
      lineNumber: rowAnchorLine(row),
      side: row.type === 'del' ? 'old' : 'new',
      text: typeof text === 'string' && text.trim() ? text.trim() : rowCommentText(row),
    };
    comments.push(comment);
    this._renderDiff();
    return { ...comment };
  }

  getState() {
    if (this._destroyed) return null;
    const terminal = this.state.terminal;
    const diff = this.state.diff;
    const view = buildHunkView(this.parsed, diff.hunkIndex, diff.comments);
    return {
      tab: this.state.tab,
      terminal: {
        cwd: terminal.cwd,
        user: terminal.user,
        host: terminal.host,
        branch: terminal.branch,
        version: terminal.version,
        bannerVisible: terminal.bannerVisible,
        commandsRun: terminal.commandsRun,
        lastExitCode: terminal.lastExitCode,
        history: terminal.history.map((entry) => ({
          command: entry.command,
          prompt: entry.prompt,
          exitCode: entry.exitCode,
          lines: entry.lines.map((line) => ({ ...line })),
        })),
      },
      diff: {
        hunkIndex: view.hunkIndex,
        hunkCount: view.hunkCount,
        hunkLabel: view.label,
        file: view.file,
        header: view.header,
        hunkStats: view.hunkStats,
        commentCount: diff.comments.length,
        comments: diff.comments.map((comment) => ({ ...comment })),
        totalAdditions: this.parsed.stats.additions,
        totalDeletions: this.parsed.stats.deletions,
      },
      prompter: snapshotPrompter(this.state.prompter),
    };
  }

  destroy() {
    if (this._destroyed) return;
    this._stopClock();
    this._destroyed = true;
    this._detachListeners();
    if (mountedInstances.get(this.container) === this) mountedInstances.delete(this.container);
    this.container.innerHTML = '';
    this.el.tabs = [];
    this.el.panels = [];
    this.el.root = null;
    this.el.termOutput = null;
    this.el.diffBody = null;
    this.el.prompterColumn = null;
  }
}

/**
 * Mount the Interactive Spatial Dev Cockpit into a container element (or CSS
 * selector string). Returns a controller:
 *   `{ setTab, runCommand, stepPrompter, syncVoice, nextHunk, getState, destroy,
 *      prevHunk, setWpm, togglePlayback, resetPrompter, toggleComment }`
 * or `null` when the container cannot be resolved. Headless-safe: a minimal
 * container mock with no child elements still updates state and returns results.
 */
export function mountDevCockpitDemo(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try { target = document.querySelector(containerEl); } catch { target = null; }
  }
  if (!target || typeof target !== 'object') return null;

  const previous = mountedInstances.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try { previous.destroy(); } catch { /* ignore stale instance teardown */ }
  }
  const instance = new DevCockpitDemo(target, options);
  mountedInstances.set(target, instance);
  return instance;
}

export default mountDevCockpitDemo;
