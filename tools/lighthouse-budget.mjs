#!/usr/bin/env node
// Blood Aura — static Lighthouse-style performance, accessibility and
// best-practices budget gate for `site/`.
//
// Zero dependencies, no headless Chrome: every bundle budget is measured with
// `node:zlib` gzip, and every accessibility/security rule is checked by a small
// HTML tag scanner over the emitted static site.
//
//   node tools/lighthouse-budget.mjs
//   node tools/lighthouse-budget.mjs --json
//   node tools/lighthouse-budget.mjs --strict
//
// Also exported for tests:
//   DEFAULT_BUDGETS, auditSiteBudgets({ siteDir, budgets }) ->
//   { ok, score, categories, checks, warnings, errors, metrics }

import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { gzipLength as gzipSize } from './xr-size.mjs';
import { extname, join, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

export const REPO_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));

const KiB = 1024;

/** Default gzip budgets for the static Blood Aura site (sizes in bytes). */
export const DEFAULT_BUDGETS = Object.freeze({
  indexHtmlGzipBytes: 45 * KiB,
  cssFileGzipBytes: 25 * KiB,
  jsFileGzipBytes: 45 * KiB,
  wasmTotalGzipBytes: 1050 * KiB,
  wasmExpectedCount: 12,
  maxRenderBlockingExternalScripts: 0,
});

const CATEGORY_WEIGHTS = Object.freeze({
  performance: 0.4,
  accessibility: 0.35,
  bestPractices: 0.25,
});

const VOID_TAGS = new Set([
  'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta',
  'param', 'source', 'track', 'wbr',
]);

const SECRET_PATTERNS = [
  { id: 'openai-key', re: /\bsk-(?:proj-|ant-|live-|test-)?[A-Za-z0-9_-]{20,}\b/g },
  { id: 'google-api-key', re: /\bAIza[0-9A-Za-z_-]{30,}\b/g },
  { id: 'github-token', re: /\b(?:gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})\b/g },
  { id: 'aws-access-key', re: /\bAKIA[0-9A-Z]{16}\b/g },
  { id: 'stripe-key', re: /\b(?:sk|pk)_(?:live|test)_[A-Za-z0-9]{16,}\b/g },
  { id: 'slack-token', re: /\bxox[baprs]-[A-Za-z0-9-]{10,}\b/g },
  { id: 'private-key', re: /-----BEGIN (?:RSA |EC |OPENSSH |DSA )?PRIVATE KEY-----/g },
  { id: 'jwt', re: /\beyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b/g },
  {
    id: 'generic-secret',
    re: /\b(?:api[_-]?key|apikey|secret[_-]?key|access[_-]?token|auth[_-]?token|bearer[_-]?token|client[_-]?secret|token|secret|password|passwd)\b\s*[:=]\s*(["'`])([A-Za-z0-9_\-./+=!@#$%^&*]{12,})\1/gi,
    valueGroup: 2,
  },
];

const PLACEHOLDER_RE = /^(?:your|example|placeholder|changeme|change_me|redacted|dummy|demo|sample|xxx+|\.\.\.|<[^>]*>|\$\{.*\}|process\.env|import\.meta\.env)/i;

const TEXT_EXTENSIONS = new Set([
  '.html', '.htm', '.js', '.mjs', '.css', '.json', '.svg', '.txt', '.xml',
  '.webmanifest', '.map',
]);

function normalizeBudgets(input = {}) {
  const b = { ...DEFAULT_BUDGETS };
  const pick = (...keys) => {
    for (const key of keys) {
      const value = input[key];
      if (typeof value === 'number' && Number.isFinite(value) && value >= 0) return value;
    }
    return undefined;
  };
  const set = (canonical, keys) => {
    const value = pick(...keys);
    if (value !== undefined) b[canonical] = value;
  };
  set('indexHtmlGzipBytes', ['indexHtmlGzipBytes', 'indexHtmlGzip', 'indexHtml', 'htmlGzipBytes']);
  set('cssFileGzipBytes', ['cssFileGzipBytes', 'cssGzipBytes', 'cssFileGzip', 'cssGzip']);
  set('jsFileGzipBytes', ['jsFileGzipBytes', 'jsGzipBytes', 'jsFileGzip', 'jsGzip']);
  set('wasmTotalGzipBytes', ['wasmTotalGzipBytes', 'wasmGzipBytes', 'wasmTotalGzip', 'wasmTotal']);
  set('wasmExpectedCount', ['wasmExpectedCount', 'expectedWasmCount', 'wasmCount']);
  set('maxRenderBlockingExternalScripts', [
    'maxRenderBlockingExternalScripts',
    'renderBlockingExternalScripts',
    'renderBlockingExternalScriptsAllowed',
  ]);
  return b;
}

function walkFiles(dir) {
  const out = [];
  if (!existsSync(dir)) return out;
  const visit = (current) => {
    let entries;
    try {
      entries = readdirSync(current, { withFileTypes: true });
    } catch {
      return;
    }
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const entry of entries) {
      const full = join(current, entry.name);
      if (entry.isDirectory()) {
        visit(full);
      } else if (entry.isFile()) {
        out.push(full);
      } else if (entry.isSymbolicLink()) {
        try {
          if (statSync(full).isFile()) out.push(full);
        } catch {
          // Broken symlink: ignore.
        }
      }
    }
  };
  visit(dir);
  return out;
}

const toPosix = (value) => value.split(sep).join('/');
const relPath = (base, file) => toPosix(relative(base, file));
const fmtKB = (bytes) => `${(bytes / 1000).toFixed(1)} KB`;
const roundKB = (bytes) => Number((bytes / 1000).toFixed(1));

function decodeHtmlEntities(value) {
  return String(value)
    .replace(/&#x([0-9a-f]+);?/gi, (match, hex) => {
      try {
        return String.fromCodePoint(parseInt(hex, 16));
      } catch {
        return match;
      }
    })
    .replace(/&#(\d+);?/g, (match, dec) => {
      try {
        return String.fromCodePoint(Number(dec));
      } catch {
        return match;
      }
    })
    .replace(/&(colon|tab|newline);/gi, (match, name) => {
      const map = { colon: ':', tab: '\t', newline: '\n' };
      return map[name.toLowerCase()] ?? match;
    })
    .replace(/&amp;/gi, '&');
}

function parseAttrs(attrText) {
  const attrs = {};
  const re = /([^\s"'<>/=]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+)))?/g;
  let match;
  while ((match = re.exec(attrText))) {
    const name = match[1].toLowerCase();
    if (!(name in attrs)) {
      attrs[name] = decodeHtmlEntities(match[2] ?? match[3] ?? match[4] ?? '');
    }
  }
  return attrs;
}

function stripNonMarkup(html) {
  return html
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(
      /<(script|style|template)\b((?:"[^"]*"|'[^']*'|[^'">])*)>[\s\S]*?<\/\1\s*>/gi,
      '',
    )
    .replace(/<!\[CDATA\[[\s\S]*?\]\]>/g, '');
}

function analyzeMarkup(html) {
  const cleaned = stripNonMarkup(html);
  const tags = [];
  const tagRe = /<(\/?)([a-zA-Z][a-zA-Z0-9:-]*)((?:"[^"]*"|'[^']*'|[^'">])*)>/g;
  let match;
  while ((match = tagRe.exec(cleaned))) {
    const closing = match[1] === '/';
    const name = match[2].toLowerCase();
    let attrText = match[3] || '';
    const selfClosing = !closing && /\/\s*$/.test(attrText);
    if (selfClosing) attrText = attrText.replace(/\/\s*$/, '');
    tags.push({
      closing,
      name,
      attrs: closing ? {} : parseAttrs(attrText),
      selfClosing,
      start: match.index,
      end: tagRe.lastIndex,
    });
  }

  const stack = [];
  const svgs = [];
  for (const tag of tags) {
    if (tag.closing) {
      let idx = -1;
      for (let i = stack.length - 1; i >= 0; i--) {
        if (stack[i].name === tag.name) {
          idx = i;
          break;
        }
      }
      if (idx >= 0) {
        for (let i = stack.length - 1; i >= idx; i--) {
          const node = stack[i];
          if (node.svg && node.svg.innerEnd == null) node.svg.innerEnd = tag.start;
        }
        stack.length = idx;
      }
      continue;
    }
    const ancestorHidden = stack.some((node) => node.hidden);
    const selfHidden = (tag.attrs['aria-hidden'] || '').trim().toLowerCase() === 'true';
    const hidden = ancestorHidden || selfHidden;
    let svg = null;
    if (tag.name === 'svg') {
      svg = {
        attrs: tag.attrs,
        hidden,
        innerStart: tag.end,
        innerEnd: tag.selfClosing ? tag.end : null,
      };
      svgs.push(svg);
    }
    if (!tag.selfClosing && !VOID_TAGS.has(tag.name)) {
      stack.push({ name: tag.name, hidden, svg });
    }
  }
  for (const node of stack) {
    if (node.svg && node.svg.innerEnd == null) node.svg.innerEnd = cleaned.length;
  }
  return { cleaned, tags, svgs };
}

function extractTitle(cleaned) {
  const headMatch = /<head\b[^>]*>([\s\S]*?)<\/head\s*>/i.exec(cleaned);
  const scope = headMatch ? headMatch[1] : cleaned;
  const titleMatch = /<title\b[^>]*>([\s\S]*?)<\/title\s*>/i.exec(scope);
  if (!titleMatch) return '';
  return decodeHtmlEntities(titleMatch[1].replace(/<[^>]*>/g, '')).trim();
}

function extractScriptTags(html) {
  const source = html.replace(/<!--[\s\S]*?-->/g, '');
  const re = /<script\b((?:"[^"]*"|'[^']*'|[^'">])*)>/gi;
  const out = [];
  let match;
  while ((match = re.exec(source))) out.push(parseAttrs(match[1] || ''));
  return out;
}

function lineNumberAt(text, index) {
  let line = 1;
  for (let i = 0; i < index && i < text.length; i++) {
    if (text.charCodeAt(i) === 10) line++;
  }
  return line;
}

function redactSecret(value) {
  const text = String(value);
  if (text.length <= 8) return `${text.slice(0, 1)}…`;
  return `${text.slice(0, 4)}…${text.slice(-2)}`;
}

function collectSecretHits(siteDir, textFiles) {
  const hits = [];
  const seen = new Set();
  for (const file of textFiles) {
    let text;
    try {
      const info = statSync(file);
      if (info.size > 5 * 1024 * 1024) continue;
      text = readFileSync(file, 'utf8');
    } catch {
      continue;
    }
    const rel = relPath(siteDir, file);
    for (const pattern of SECRET_PATTERNS) {
      for (const match of text.matchAll(pattern.re)) {
        const rawValue = pattern.valueGroup ? match[pattern.valueGroup] : match[0];
        if (!rawValue) continue;
        if (pattern.valueGroup && PLACEHOLDER_RE.test(rawValue)) continue;
        if (pattern.valueGroup && /^(.)\1+$/.test(rawValue)) continue;
        const line = lineNumberAt(text, match.index ?? 0);
        const key = `${rel}:${match.index}:${pattern.id}`;
        if (seen.has(key)) continue;
        seen.add(key);
        hits.push({
          file: rel,
          line,
          id: pattern.id,
          value: redactSecret(rawValue),
        });
      }
    }
  }
  return hits;
}

function makeCheck({ id, category, ok, status, label, detail, penalty, extra = {} }) {
  const check = {
    id,
    category,
    ok,
    status,
    label,
    detail,
    penalty,
    message: detail ? `${label} — ${detail}` : label,
    ...extra,
  };
  Object.defineProperty(check, 'toString', {
    enumerable: false,
    value: () => check.message,
  });
  return check;
}

function makeCategory(score, checks) {
  const category = {
    score,
    passed: checks.filter((check) => check.status === 'pass').length,
    warnings: checks.filter((check) => check.status === 'warn').length,
    failed: checks.filter((check) => check.status === 'fail').length,
    checks: checks.map((check) => check.id),
  };
  Object.defineProperty(category, 'valueOf', {
    enumerable: false,
    value: () => score,
  });
  Object.defineProperty(category, 'toString', {
    enumerable: false,
    value: () => String(score),
  });
  return category;
}

/**
 * Audit the static site against Lighthouse-style budgets.
 *
 * @param {{ siteDir?: string, budgets?: Partial<typeof DEFAULT_BUDGETS> }} [options]
 */
export function auditSiteBudgets(options = {}) {
  const siteDir = resolve(options.siteDir || join(REPO_ROOT, 'site'));
  const budgets = normalizeBudgets(options.budgets || {});
  const checks = [];

  const record = (category, id, ok, label, detail = '', opts = {}) => {
    const { penalty, warnOnly = false, ...extra } = opts;
    const status = ok ? 'pass' : warnOnly ? 'warn' : 'fail';
    const resolvedPenalty = penalty ?? (status === 'warn' ? 2 : 10);
    const check = makeCheck({
      id,
      category,
      ok: status !== 'fail',
      status,
      label,
      detail,
      penalty: status === 'pass' ? 0 : resolvedPenalty,
      extra,
    });
    checks.push(check);
    return check;
  };

  const allFiles = walkFiles(siteDir);
  const htmlFiles = allFiles.filter((file) => ['.html', '.htm'].includes(extname(file).toLowerCase()));
  const cssFiles = allFiles.filter((file) => extname(file).toLowerCase() === '.css');
  const jsFiles = allFiles.filter((file) => extname(file).toLowerCase() === '.js');
  const textFiles = allFiles.filter((file) => TEXT_EXTENSIONS.has(extname(file).toLowerCase()));

  // ── Performance: bundle budgets ──────────────────────────────────────────
  const indexPath = join(siteDir, 'index.html');
  const indexExists = existsSync(indexPath) && statSync(indexPath).isFile();
  let indexHtmlGzipBytes = 0;
  if (indexExists) {
    indexHtmlGzipBytes = gzipSize(readFileSync(indexPath));
    const ok = indexHtmlGzipBytes <= budgets.indexHtmlGzipBytes;
    record(
      'performance',
      'index-html-gzip-budget',
      ok,
      `index.html gzipped ≤ ${fmtKB(budgets.indexHtmlGzipBytes)}`,
      ok
        ? `site/index.html is ${fmtKB(indexHtmlGzipBytes)} gzipped`
        : `site/index.html is ${fmtKB(indexHtmlGzipBytes)} gzipped — oversized by ${fmtKB(indexHtmlGzipBytes - budgets.indexHtmlGzipBytes)}`,
      {
        penalty: 15,
        bytes: indexHtmlGzipBytes,
        limit: budgets.indexHtmlGzipBytes,
      },
    );
  } else {
    record(
      'performance',
      'index-html-gzip-budget',
      false,
      `index.html gzipped ≤ ${fmtKB(budgets.indexHtmlGzipBytes)}`,
      'site/index.html is missing',
      { penalty: 15, bytes: 0, limit: budgets.indexHtmlGzipBytes },
    );
  }

  const cssMeasurements = cssFiles.map((file) => {
    const raw = readFileSync(file);
    return {
      file,
      rel: relPath(siteDir, file),
      rawBytes: raw.length,
      gzipBytes: gzipSize(raw),
    };
  });
  const cssViolations = cssMeasurements.filter((m) => m.gzipBytes > budgets.cssFileGzipBytes);
  let cssMax = null;
  for (const m of cssMeasurements) {
    if (!cssMax || m.gzipBytes > cssMax.gzipBytes) cssMax = m;
  }
  record(
    'performance',
    'css-gzip-budget',
    cssViolations.length === 0,
    `Individual CSS files gzipped ≤ ${fmtKB(budgets.cssFileGzipBytes)}`,
    cssViolations.length
      ? `${cssViolations.length} oversized CSS file(s): ${cssViolations
          .map((m) => `${m.rel} ${fmtKB(m.gzipBytes)} > ${fmtKB(budgets.cssFileGzipBytes)}`)
          .join('; ')}`
      : `${cssFiles.length} CSS file(s) · largest ${cssMax ? `${cssMax.rel} ${fmtKB(cssMax.gzipBytes)}` : 'none'}`,
    {
      penalty: 10,
      bytes: cssMax ? cssMax.gzipBytes : 0,
      limit: budgets.cssFileGzipBytes,
      violations: cssViolations.map((m) => ({
        file: m.rel,
        gzipBytes: m.gzipBytes,
        limit: budgets.cssFileGzipBytes,
      })),
    },
  );

  const jsMeasurements = jsFiles.map((file) => {
    const raw = readFileSync(file);
    return {
      file,
      rel: relPath(siteDir, file),
      rawBytes: raw.length,
      gzipBytes: gzipSize(raw),
    };
  });
  const jsViolations = jsMeasurements.filter((m) => m.gzipBytes > budgets.jsFileGzipBytes);
  let jsMax = null;
  for (const m of jsMeasurements) {
    if (!jsMax || m.gzipBytes > jsMax.gzipBytes) jsMax = m;
  }
  record(
    'performance',
    'js-gzip-budget',
    jsViolations.length === 0,
    `Individual client JS files gzipped ≤ ${fmtKB(budgets.jsFileGzipBytes)}`,
    jsViolations.length
      ? `${jsViolations.length} oversized JS file(s): ${jsViolations
          .map((m) => `${m.rel} ${fmtKB(m.gzipBytes)} > ${fmtKB(budgets.jsFileGzipBytes)}`)
          .join('; ')}`
      : `${jsFiles.length} JS file(s) · largest ${jsMax ? `${jsMax.rel} ${fmtKB(jsMax.gzipBytes)}` : 'none'}`,
    {
      penalty: 10,
      bytes: jsMax ? jsMax.gzipBytes : 0,
      limit: budgets.jsFileGzipBytes,
      violations: jsViolations.map((m) => ({
        file: m.rel,
        gzipBytes: m.gzipBytes,
        limit: budgets.jsFileGzipBytes,
      })),
    },
  );

  // The 9 Blood XR world binaries live directly in site/xr/*.wasm. Nested
  // vendor decoders (e.g. basis_transcoder.wasm) are intentionally excluded.
  const xrDir = join(siteDir, 'xr');
  const xrExists = existsSync(xrDir) && statSync(xrDir).isDirectory();
  let wasmFilePaths = [];
  if (xrExists) {
    try {
      wasmFilePaths = readdirSync(xrDir, { withFileTypes: true })
        .filter((entry) => entry.isFile() && entry.name.toLowerCase().endsWith('.wasm'))
        .map((entry) => join(xrDir, entry.name))
        .sort((a, b) => a.localeCompare(b));
    } catch {
      wasmFilePaths = [];
    }
  }
  const wasmMeasurements = wasmFilePaths.map((file) => {
    const raw = readFileSync(file);
    return {
      file,
      rel: relPath(siteDir, file),
      rawBytes: raw.length,
      gzipBytes: gzipSize(raw),
    };
  });
  const wasmCount = wasmMeasurements.length;
  const wasmTotalGzipBytes = wasmMeasurements.reduce((sum, m) => sum + m.gzipBytes, 0);

  if (xrExists) {
    const countOk = wasmCount === budgets.wasmExpectedCount;
    record(
      'performance',
      'wasm-count',
      countOk,
      `${budgets.wasmExpectedCount} WASM binaries shipped in site/xr/`,
      countOk
        ? `${wasmCount} WASM binaries found`
        : `expected ${budgets.wasmExpectedCount} WASM binaries, found ${wasmCount}`,
      { penalty: 10, count: wasmCount, expected: budgets.wasmExpectedCount },
    );
  } else {
    record(
      'performance',
      'wasm-count',
      true,
      `${budgets.wasmExpectedCount} WASM binaries shipped in site/xr/`,
      'no site/xr/ directory — skipped',
      { penalty: 10, count: 0, expected: budgets.wasmExpectedCount, skipped: true },
    );
  }
  const wasmOk = wasmTotalGzipBytes <= budgets.wasmTotalGzipBytes;
  record(
    'performance',
    'wasm-total-gzip-budget',
    wasmOk,
    `Total WASM binaries gzipped ≤ ${fmtKB(budgets.wasmTotalGzipBytes)}`,
    wasmOk
      ? `${wasmCount} binary(ies) total ${fmtKB(wasmTotalGzipBytes)} gzipped`
      : `${wasmCount} binary(ies) total ${fmtKB(wasmTotalGzipBytes)} gzipped — oversized by ${fmtKB(wasmTotalGzipBytes - budgets.wasmTotalGzipBytes)}`,
    {
      penalty: 20,
      bytes: wasmTotalGzipBytes,
      limit: budgets.wasmTotalGzipBytes,
      count: wasmCount,
    },
  );

  // ── Parse every HTML page once ───────────────────────────────────────────
  const pages = htmlFiles.map((file) => {
    const html = readFileSync(file, 'utf8');
    return {
      file,
      rel: relPath(siteDir, file),
      html,
      ...analyzeMarkup(html),
    };
  });

  // Render-blocking external CDN scripts (raw HTML scan before script removal).
  const renderBlockingExternalScripts = [];
  for (const page of pages) {
    for (const attrs of extractScriptTags(page.html)) {
      const src = (attrs.src || '').trim();
      if (!/^(?:https?:)?\/\//i.test(src)) continue;
      const deferred =
        'async' in attrs ||
        'defer' in attrs ||
        (attrs.type || '').trim().toLowerCase() === 'module';
      if (!deferred) {
        renderBlockingExternalScripts.push({ file: page.rel, src });
      }
    }
  }
  const renderBlockingOk =
    renderBlockingExternalScripts.length <= budgets.maxRenderBlockingExternalScripts;
  record(
    'performance',
    'render-blocking-external-scripts',
    renderBlockingOk,
    'Zero render-blocking external CDN <script> tags',
    renderBlockingOk
      ? `${pages.length} HTML page(s) scanned · none found`
      : `${renderBlockingExternalScripts.length} render-blocking external script(s): ${renderBlockingExternalScripts
          .map((item) => `${item.file}: <script src="${item.src}">`)
          .join('; ')}`,
    {
      penalty: 15,
      count: renderBlockingExternalScripts.length,
      limit: budgets.maxRenderBlockingExternalScripts,
      violations: renderBlockingExternalScripts,
    },
  );

  // ── Accessibility checks across HTML pages ───────────────────────────────
  const langViolations = [];
  const viewportViolations = [];
  const titleViolations = [];
  const descriptionViolations = [];
  const mainViolations = [];
  const imgViolations = [];
  const svgViolations = [];
  let imageCount = 0;
  let visibleSvgCount = 0;
  let totalSvgCount = 0;

  for (const page of pages) {
    const htmlTag = page.tags.find((tag) => !tag.closing && tag.name === 'html');
    const lang = htmlTag ? (htmlTag.attrs.lang || '').trim() : '';
    if (!htmlTag) {
      langViolations.push(`${page.rel}: missing <html> element`);
    } else if (!/^en(?:-[a-z0-9]+)*$/i.test(lang)) {
      langViolations.push(
        lang
          ? `${page.rel}: <html> lang="${lang}" (expected "en")`
          : `${page.rel}: <html> missing lang="en"`,
      );
    }

    const metaTags = page.tags.filter((tag) => !tag.closing && tag.name === 'meta');
    const hasViewport = metaTags.some(
      (tag) => (tag.attrs.name || '').trim().toLowerCase() === 'viewport',
    );
    if (!hasViewport) viewportViolations.push(`${page.rel}: missing <meta name="viewport">`);

    const title = extractTitle(page.cleaned);
    if (!title) titleViolations.push(`${page.rel}: missing or empty <title>`);

    const descMeta = metaTags.find(
      (tag) => (tag.attrs.name || '').trim().toLowerCase() === 'description',
    );
    if (!descMeta || !(descMeta.attrs.content || '').trim()) {
      descriptionViolations.push(
        descMeta
          ? `${page.rel}: empty <meta name="description">`
          : `${page.rel}: missing <meta name="description">`,
      );
    }

    const hasMain = page.tags.some((tag) => !tag.closing && tag.name === 'main');
    if (!hasMain) mainViolations.push(`${page.rel}: missing <main> landmark`);

    for (const tag of page.tags) {
      if (tag.closing) continue;
      if (tag.name === 'img') {
        imageCount++;
        if (!('alt' in tag.attrs)) {
          imgViolations.push(
            `${page.rel}: <img src="${tag.attrs.src || '(no src)'}"> missing alt attribute`,
          );
        }
      }
    }

    for (const svg of page.svgs) {
      totalSvgCount++;
      if (svg.hidden) continue;
      visibleSvgCount++;
      const role = (svg.attrs.role || '').trim().toLowerCase();
      const ariaLabel = (svg.attrs['aria-label'] || '').trim();
      const inner =
        svg.innerEnd != null && svg.innerEnd >= svg.innerStart
          ? page.cleaned.slice(svg.innerStart, svg.innerEnd)
          : '';
      const titleMatch = /<title\b[^>]*>([\s\S]*?)<\/title\s*>/i.exec(inner);
      const hasTitle = Boolean(titleMatch && titleMatch[1].replace(/<[^>]*>/g, '').trim());
      if (role !== 'img' && !ariaLabel && !hasTitle) {
        svgViolations.push(
          `${page.rel}: <svg> missing aria-hidden="true" or accessible name (role="img", <title>, or aria-label)`,
        );
      }
    }
  }

  record(
    'accessibility',
    'html-lang',
    langViolations.length === 0,
    'Every page declares <html lang="en">',
    langViolations.length
      ? langViolations.join('; ')
      : `${pages.length} page(s) declare English language`,
    { penalty: 15, violations: langViolations },
  );
  record(
    'accessibility',
    'meta-viewport',
    viewportViolations.length === 0,
    'Every page has <meta name="viewport">',
    viewportViolations.length
      ? viewportViolations.join('; ')
      : `${pages.length} page(s) include responsive viewport metadata`,
    { penalty: 5, violations: viewportViolations },
  );
  record(
    'accessibility',
    'document-title',
    titleViolations.length === 0,
    'Every page has a non-empty <title>',
    titleViolations.length ? titleViolations.join('; ') : `${pages.length} page(s) have a title`,
    { penalty: 10, violations: titleViolations },
  );
  record(
    'accessibility',
    'meta-description',
    descriptionViolations.length === 0,
    'Every page has <meta name="description">',
    descriptionViolations.length
      ? descriptionViolations.join('; ')
      : `${pages.length} page(s) have a non-empty meta description`,
    { penalty: 5, violations: descriptionViolations },
  );
  record(
    'accessibility',
    'img-alt',
    imgViolations.length === 0,
    'Every <img> has an alt attribute',
    imgViolations.length
      ? imgViolations.join('; ')
      : `${imageCount} image(s) checked · all have alt`,
    { penalty: 10, images: imageCount, violations: imgViolations },
  );
  record(
    'accessibility',
    'svg-accessible',
    svgViolations.length === 0,
    'Visible <svg> elements have role="img", <title>, or aria-label',
    svgViolations.length
      ? svgViolations.join('; ')
      : `${totalSvgCount} SVG(s) checked · ${visibleSvgCount} visible labelled, ${totalSvgCount - visibleSvgCount} aria-hidden`,
    { penalty: 10, totalSvgs: totalSvgCount, visibleSvgs: visibleSvgCount, violations: svgViolations },
  );
  record(
    'accessibility',
    'main-landmark',
    mainViolations.length === 0,
    'Every page has a <main> landmark',
    mainViolations.length ? mainViolations.join('; ') : `${pages.length} page(s) include <main>`,
    { penalty: 10, violations: mainViolations },
  );

  const stylesDir = join(siteDir, 'styles');
  const styleCssFiles = cssFiles.filter((file) => file === stylesDir || file.startsWith(stylesDir + sep));
  const reducedMotionFiles = [];
  for (const file of styleCssFiles) {
    const text = readFileSync(file, 'utf8');
    if (/@media[^{}]*prefers-reduced-motion/i.test(text)) {
      reducedMotionFiles.push(relPath(siteDir, file));
    }
  }
  const reducedMotionOk = reducedMotionFiles.length > 0;
  record(
    'accessibility',
    'reduced-motion',
    reducedMotionOk,
    'Reduced-motion @media (prefers-reduced-motion) present in site/styles/',
    reducedMotionOk
      ? `found in ${reducedMotionFiles.length} stylesheet(s): ${reducedMotionFiles.join(', ')}`
      : 'no @media (prefers-reduced-motion) rule found in site/styles/',
    { penalty: 5, files: reducedMotionFiles },
  );

  // ── Security & best practices ────────────────────────────────────────────
  const javascriptHrefViolations = [];
  const blankTargetViolations = [];
  let externalBlankTargetLinks = 0;

  for (const page of pages) {
    for (const tag of page.tags) {
      if (tag.closing) continue;
      for (const [attrName, attrValue] of Object.entries(tag.attrs)) {
        if (attrName !== 'href' && attrName !== 'xlink:href') continue;
        const normalized = String(attrValue)
          .replace(/[\u0000-\u0020\u007f]+/g, '')
          .toLowerCase();
        if (/^(?:javascript|vbscript):/.test(normalized)) {
          const preview = String(attrValue).slice(0, 60);
          javascriptHrefViolations.push(
            `${page.rel}: <${tag.name}> href="${preview}" uses an inline script URL`,
          );
        }
      }
      if (tag.name === 'a' || tag.name === 'area') {
        const target = (tag.attrs.target || '').trim().toLowerCase();
        const href = (tag.attrs.href || '').trim();
        if (target === '_blank' && /^(?:https?:)?\/\//i.test(href)) {
          externalBlankTargetLinks++;
          const relTokens = (tag.attrs.rel || '')
            .trim()
            .toLowerCase()
            .split(/\s+/)
            .filter(Boolean);
          const safe =
            relTokens.includes('noopener') || relTokens.includes('noreferrer');
          if (!safe) {
            blankTargetViolations.push(
              `${page.rel}: target="_blank" link ${href} missing rel="noopener" (or noreferrer)`,
            );
          }
        }
      }
    }
  }

  record(
    'bestPractices',
    'no-javascript-hrefs',
    javascriptHrefViolations.length === 0,
    'Zero inline javascript: hrefs',
    javascriptHrefViolations.length
      ? javascriptHrefViolations.join('; ')
      : `${pages.length} page(s) scanned · no javascript: hrefs`,
    { penalty: 20, violations: javascriptHrefViolations },
  );

  const secretHits = collectSecretHits(siteDir, textFiles);
  record(
    'bestPractices',
    'no-hardcoded-secrets',
    secretHits.length === 0,
    'Zero hardcoded API keys or tokens',
    secretHits.length
      ? `${secretHits.length} potential secret(s): ${secretHits
          .map(
            (hit) =>
              `${hit.file}:${hit.line} ${hit.id} (${hit.value})`,
          )
          .join('; ')}`
      : `${textFiles.length} text asset(s) scanned · no API keys or tokens`,
    { penalty: 25, hits: secretHits },
  );

  record(
    'bestPractices',
    'external-blank-rel',
    blankTargetViolations.length === 0,
    'External target="_blank" links include rel="noopener" or noreferrer',
    blankTargetViolations.length
      ? blankTargetViolations.join('; ')
      : `${externalBlankTargetLinks} external target="_blank" link(s) checked · all safe`,
    { penalty: 10, links: externalBlankTargetLinks, violations: blankTargetViolations },
  );

  const nojekyllPath = join(siteDir, '.nojekyll');
  const nojekyllOk = existsSync(nojekyllPath) && statSync(nojekyllPath).isFile();
  record(
    'bestPractices',
    'nojekyll',
    nojekyllOk,
    '.nojekyll present for GitHub Pages',
    nojekyllOk ? 'site/.nojekyll present' : 'site/.nojekyll is missing',
    { penalty: 5 },
  );

  // ── Scoring ──────────────────────────────────────────────────────────────
  const categoryNames = ['performance', 'accessibility', 'bestPractices'];
  const categories = {};
  for (const category of categoryNames) {
    const categoryChecks = checks.filter((check) => check.category === category);
    const penalty = categoryChecks.reduce((sum, check) => sum + check.penalty, 0);
    const score = Math.max(0, Math.min(100, Math.round(100 - penalty)));
    categories[category] = makeCategory(score, categoryChecks);
  }
  const weighted = categoryNames.reduce(
    (sum, category) => sum + categories[category].score * CATEGORY_WEIGHTS[category],
    0,
  );
  const score = Math.max(0, Math.min(100, Math.round(weighted)));

  const errors = checks.filter((check) => check.status === 'fail');
  const warnings = checks.filter((check) => check.status === 'warn');
  const ok = errors.length === 0;

  const cssTotalGzipBytes = cssMeasurements.reduce((sum, m) => sum + m.gzipBytes, 0);
  const jsTotalGzipBytes = jsMeasurements.reduce((sum, m) => sum + m.gzipBytes, 0);

  const metrics = {
    htmlPages: pages.length,
    indexHtmlExists: indexExists,
    indexHtmlGzipBytes,
    indexHtmlGzipKB: roundKB(indexHtmlGzipBytes),
    indexHtmlGzipLimitKB: roundKB(budgets.indexHtmlGzipBytes),
    cssFiles: cssMeasurements.length,
    cssMaxGzipBytes: cssMax ? cssMax.gzipBytes : 0,
    cssMaxGzipFile: cssMax ? cssMax.rel : null,
    cssTotalGzipBytes,
    cssGzipLimitKB: roundKB(budgets.cssFileGzipBytes),
    jsFiles: jsMeasurements.length,
    jsMaxGzipBytes: jsMax ? jsMax.gzipBytes : 0,
    jsMaxGzipFile: jsMax ? jsMax.rel : null,
    jsTotalGzipBytes,
    jsGzipLimitKB: roundKB(budgets.jsFileGzipBytes),
    wasmCount,
    wasmFiles: wasmMeasurements.map((m) => m.rel),
    wasmTotalGzipBytes,
    wasmTotalGzipKB: roundKB(wasmTotalGzipBytes),
    wasmTotalGzipLimitKB: roundKB(budgets.wasmTotalGzipBytes),
    totalGzipBytes:
      indexHtmlGzipBytes + cssTotalGzipBytes + jsTotalGzipBytes + wasmTotalGzipBytes,
    images: imageCount,
    svgs: totalSvgCount,
    visibleSvgs: visibleSvgCount,
    externalBlankTargetLinks,
    renderBlockingExternalScripts: renderBlockingExternalScripts.length,
    javascriptHrefs: javascriptHrefViolations.length,
    secretHits: secretHits.length,
    budgets: {
      indexHtmlGzipBytes: budgets.indexHtmlGzipBytes,
      cssFileGzipBytes: budgets.cssFileGzipBytes,
      jsFileGzipBytes: budgets.jsFileGzipBytes,
      wasmTotalGzipBytes: budgets.wasmTotalGzipBytes,
      wasmExpectedCount: budgets.wasmExpectedCount,
      maxRenderBlockingExternalScripts: budgets.maxRenderBlockingExternalScripts,
    },
  };

  return { ok, score, categories, checks, warnings, errors, metrics };
}

function displaySitePath(siteDir) {
  const abs = resolve(siteDir);
  const rel = relative(REPO_ROOT, abs);
  if (rel && !rel.startsWith('..') && !rel.includes(`..${sep}`)) {
    return toPosix(rel);
  }
  return toPosix(abs);
}

function printReport(result, siteDir) {
  const labelWidth = 16;
  const lines = [];
  lines.push(`Blood Aura Lighthouse Budget Gate — ${displaySitePath(siteDir)}`);
  lines.push('');
  lines.push(
    `${'Category'.padEnd(labelWidth)}  ${'Score'.padStart(7)}  ${'Pass'.padStart(4)}  ${'Warn'.padStart(4)}  ${'Fail'.padStart(4)}`,
  );
  lines.push(
    `${'-'.repeat(labelWidth)}  ${'-'.repeat(7)}  ${'-'.repeat(4)}  ${'-'.repeat(4)}  ${'-'.repeat(4)}`,
  );
  const categoryRows = [
    ['performance', 'Performance'],
    ['accessibility', 'Accessibility'],
    ['bestPractices', 'Best Practices'],
  ];
  for (const [key, label] of categoryRows) {
    const category = result.categories[key];
    lines.push(
      `${label.padEnd(labelWidth)}  ${`${category.score}/100`.padStart(7)}  ${String(category.passed).padStart(4)}  ${String(category.warnings).padStart(4)}  ${String(category.failed).padStart(4)}`,
    );
  }
  lines.push(
    `${'Overall'.padEnd(labelWidth)}  ${`${result.score}/100`.padStart(7)}  ${String(result.checks.filter((c) => c.status === 'pass').length).padStart(4)}  ${String(result.warnings.length).padStart(4)}  ${String(result.errors.length).padStart(4)}`,
  );
  lines.push('');
  lines.push('Budgets');
  lines.push(
    `  index.html gzip     ${fmtKB(result.metrics.indexHtmlGzipBytes).padStart(9)} / ${fmtKB(result.metrics.budgets.indexHtmlGzipBytes)}`,
  );
  lines.push(
    `  CSS max file gzip   ${fmtKB(result.metrics.cssMaxGzipBytes).padStart(9)} / ${fmtKB(result.metrics.budgets.cssFileGzipBytes)}  (${result.metrics.cssFiles} file(s))`,
  );
  lines.push(
    `  JS max file gzip    ${fmtKB(result.metrics.jsMaxGzipBytes).padStart(9)} / ${fmtKB(result.metrics.budgets.jsFileGzipBytes)}  (${result.metrics.jsFiles} file(s))`,
  );
  lines.push(
    `  WASM total gzip     ${fmtKB(result.metrics.wasmTotalGzipBytes).padStart(9)} / ${fmtKB(result.metrics.budgets.wasmTotalGzipBytes)}  (${result.metrics.wasmCount} binaries)`,
  );
  lines.push(
    `  Total gzip          ${fmtKB(result.metrics.totalGzipBytes).padStart(9)}`,
  );
  lines.push('');
  if (result.warnings.length) {
    lines.push(`Warnings (${result.warnings.length})`);
    for (const warning of result.warnings) {
      lines.push(`  ! ${warning.message}`);
    }
    lines.push('');
  }
  if (result.errors.length) {
    lines.push(`Errors (${result.errors.length})`);
    for (const error of result.errors) {
      lines.push(`  ✗ [${error.id}] ${error.message}`);
    }
  } else {
    lines.push(`✓ All ${result.checks.length} checks passed — score ${result.score}/100.`);
  }
  console.log(lines.join('\n'));
}

function parseArgs(argv) {
  const options = { json: false, strict: false, help: false, siteDir: undefined, invalid: null };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--json') {
      options.json = true;
    } else if (arg === '--strict') {
      options.strict = true;
    } else if (arg === '--help' || arg === '-h') {
      options.help = true;
    } else if (arg === '--site') {
      const value = argv[i + 1];
      if (!value) {
        options.invalid = '--site requires a directory path';
        break;
      }
      options.siteDir = value;
      i++;
    } else if (arg.startsWith('--site=')) {
      options.siteDir = arg.slice('--site='.length);
      if (!options.siteDir) options.invalid = '--site requires a directory path';
    } else {
      options.invalid = `unknown option: ${arg}`;
    }
  }
  return options;
}

const HELP = `Blood Aura static Lighthouse-style budget gate (zero dependencies, no Chrome)

Usage:
  node tools/lighthouse-budget.mjs [options]

Options:
  --json         Print the full structured audit result as JSON
  --strict       Exit non-zero on warnings as well as errors
  --site <dir>   Audit a different static site directory (default: site/)
  -h, --help     Show this help

Checks:
  Performance     index.html ≤ ${DEFAULT_BUDGETS.indexHtmlGzipBytes / KiB} KiB gzip, CSS ≤ ${DEFAULT_BUDGETS.cssFileGzipBytes / KiB} KiB each, JS ≤ ${DEFAULT_BUDGETS.jsFileGzipBytes / KiB} KiB each,
                  ${DEFAULT_BUDGETS.wasmExpectedCount} site/xr/*.wasm ≤ ${DEFAULT_BUDGETS.wasmTotalGzipBytes / KiB} KiB gzip total, zero render-blocking
                  external CDN <script> tags.
  Accessibility   lang="en", viewport, title, meta description, img alt, SVG
                  names, <main> landmark, prefers-reduced-motion CSS.
  Best Practices  no javascript: hrefs, no hardcoded API keys/tokens, safe
                  target="_blank" rel="noopener", and site/.nojekyll present.

Exit codes: 0 = pass, 1 = budget failure (or warnings with --strict).`;

function main(argv) {
  const options = parseArgs(argv);
  if (options.help) {
    console.log(HELP);
    return;
  }
  if (options.invalid) {
    console.error(`Error: ${options.invalid}\n`);
    console.error(HELP);
    process.exitCode = 2;
    return;
  }
  const siteDir = options.siteDir ? resolve(options.siteDir) : join(REPO_ROOT, 'site');
  const result = auditSiteBudgets({ siteDir });
  if (options.json) {
    console.log(JSON.stringify(result, null, 2));
  } else {
    printReport(result, siteDir);
  }
  const strictFailure = options.strict && result.warnings.length > 0;
  if (!result.ok || strictFailure) process.exitCode = 1;
}

const invokedPath = process.argv[1] ? resolve(process.argv[1]) : '';
if (invokedPath && invokedPath === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2));
}
