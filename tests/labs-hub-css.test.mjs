// Blood Aura — Labs Hub stylesheet contract tests.
// Validates structural CSS integrity, required component selectors, accessible
// focus + reduced-motion coverage, responsive breakpoints, token reuse, and
// zero external imports or dangling local url(...) references.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const CSS_PATH = join(ROOT, 'site/styles/labs-hub.css');
const TOKENS_PATH = join(ROOT, 'site/styles/tokens.css');

const css = readFileSync(CSS_PATH, 'utf8');
const tokensCss = readFileSync(TOKENS_PATH, 'utf8');

function stripCommentsAndStrings(source) {
  let out = '';
  let i = 0;
  let quote = null;
  while (i < source.length) {
    const ch = source[i];
    const next = source[i + 1];
    if (quote) {
      if (ch === '\\') {
        i += 2;
        continue;
      }
      if (ch === quote) {
        quote = null;
        out += ch;
      }
      i += 1;
      continue;
    }
    if (ch === '/' && next === '*') {
      i += 2;
      while (i < source.length && !(source[i] === '*' && source[i + 1] === '/')) {
        if (source[i] === '\n') out += '\n';
        i += 1;
      }
      i += 2;
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      out += ch;
      i += 1;
      continue;
    }
    out += ch;
    i += 1;
  }
  return out;
}

function scanBalance(source) {
  const cleaned = stripCommentsAndStrings(source);
  let braces = 0;
  let parens = 0;
  let brackets = 0;
  let minBraces = 0;
  let minParens = 0;
  let minBrackets = 0;
  let line = 1;
  const firstNegative = {};
  for (let i = 0; i < cleaned.length; i += 1) {
    const ch = cleaned[i];
    if (ch === '\n') line += 1;
    if (ch === '{') braces += 1;
    if (ch === '}') braces -= 1;
    if (ch === '(') parens += 1;
    if (ch === ')') parens -= 1;
    if (ch === '[') brackets += 1;
    if (ch === ']') brackets -= 1;
    if (braces < minBraces) minBraces = braces;
    if (parens < minParens) minParens = parens;
    if (brackets < minBrackets) minBrackets = brackets;
    if (braces < 0 && firstNegative.braces === undefined) firstNegative.braces = line;
    if (parens < 0 && firstNegative.parens === undefined) firstNegative.parens = line;
  }
  return { braces, parens, brackets, minBraces, minParens, minBrackets, firstNegative };
}

function extractUrlRefs(source) {
  const cleaned = stripCommentsAndStrings(source);
  const refs = [];
  const re = /url\(\s*([^)]*)\)/gi;
  let match;
  while ((match = re.exec(cleaned)) !== null) {
    refs.push(match[1].trim());
  }
  return refs;
}

function hasRule(source, selectorPattern) {
  return new RegExp(`(?:^|[\\s,}])${selectorPattern.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}(?=[\\s,{:.#\\[]|$)`, 'm').test(
    stripCommentsAndStrings(source),
  );
}

/* ── 1. File presence & basic hygiene ─────────────────────────────────────── */

test('labs-hub.css exists and is a substantial stylesheet', () => {
  assert.ok(existsSync(CSS_PATH), 'site/styles/labs-hub.css exists');
  assert.ok(statSync(CSS_PATH).size > 1000, `stylesheet is substantial (${statSync(CSS_PATH).size} bytes)`);
  assert.ok(css.length > 12000, `stylesheet has broad coverage (${css.length} chars)`);
  assert.doesNotMatch(css, /lorem ipsum|\bTODO\b|\bFIXME\b/i, 'no placeholder leftovers');
  assert.ok(tokensCss.includes('--crimson'), 'tokens.css remains the source of design tokens');
});

test('all CSS braces, parentheses, and brackets are balanced', () => {
  const result = scanBalance(css);
  assert.equal(result.minBraces, 0, 'never closes a block before opening it');
  assert.equal(result.minParens, 0, 'never closes a paren before opening it');
  assert.equal(result.minBrackets, 0, 'never closes a bracket before opening it');
  assert.equal(result.braces, 0, `balanced braces across entire file (final ${result.braces})`);
  assert.equal(result.parens, 0, `balanced parentheses across entire file (final ${result.parens})`);
  assert.equal(result.brackets, 0, `balanced brackets across entire file (final ${result.brackets})`);
});

/* ── 2. Required component selectors ──────────────────────────────────────── */

test('labs-hub shell, category rail, search, stage, and shimmer selectors exist', () => {
  const required = [
    '.labs-hub',
    '.labs-hub__header',
    '.labs-hub__title',
    '.labs-hub__rail',
    '.labs-hub__pill',
    '.labs-hub__search',
    '.labs-hub__search-input',
    '.labs-hub__toolbar',
    '.labs-hub__stage-wrap',
    '.labs-hub__stage',
    '.labs-hub__loader',
    '.labs-hub__shimmer-line',
    '.labs-hub__shimmer-card',
    '.labs-hub__spinner',
    '.labs-hub__grid',
    '.labs-hub__card',
  ];
  for (const selector of required) {
    assert.ok(hasRule(css, selector), `stylesheet styles ${selector}`);
  }
  assert.match(css, /data-state=["']loading["']/, 'stage has a loading state');
  assert.match(css, /@keyframes\s+labs-hub-shimmer\b/, 'shimmer keyframes exist');
});

test('cmd-palette modal, combobox, grouped rows, active ring, and kbd selectors exist', () => {
  const required = [
    '.cmd-palette',
    '.cmd-palette__panel',
    '.cmd-palette__input-wrap',
    '.cmd-palette__input',
    '.cmd-palette__list',
    '.cmd-palette__group',
    '.cmd-palette__group-label',
    '.cmd-palette__row',
    '.cmd-palette__row-icon',
    '.cmd-palette__row-keys',
    '.cmd-palette__footer',
    '.cmd-palette__empty',
  ];
  for (const selector of required) {
    assert.ok(hasRule(css, selector), `stylesheet styles ${selector}`);
  }
  assert.match(css, /backdrop-filter:\s*blur\(/, 'palette has backdrop blur');
  assert.match(css, /\.cmd-palette\s+kbd\s*\{/, 'palette styles kbd badges');
  assert.match(css, /\.cmd-palette__row\[aria-selected=["']true["']\]/, 'palette styles active result ring');
  assert.match(css, /input\[role=["']combobox["']\]/, 'palette styles combobox input');
});

test('tour-overlay card, spotlight ring, progress dots, and controls exist', () => {
  const required = [
    '.tour-overlay',
    '.tour-overlay__backdrop',
    '.tour-overlay__spotlight',
    '.tour-overlay__card',
    '.tour-overlay__card-title',
    '.tour-overlay__card-body',
    '.tour-overlay__progress',
    '.tour-overlay__dot',
    '.tour-overlay__controls',
    '.tour-overlay__btn',
    '.tour-overlay__skip',
  ];
  for (const selector of required) {
    assert.ok(hasRule(css, selector), `stylesheet styles ${selector}`);
  }
  assert.match(css, /\.tour-overlay__dot\.is-active/, 'active progress dot is styled');
  assert.match(css, /@keyframes\s+tour-ring-pulse\b/, 'spotlight ring pulses');
});

test('shortcuts-overlay cheat-sheet grid and pressed keycap glow exist', () => {
  const required = [
    '.shortcuts-overlay',
    '.shortcuts-overlay__panel',
    '.shortcuts-overlay__header',
    '.shortcuts-overlay__body',
    '.shortcuts-overlay__grid',
    '.shortcuts-overlay__group',
    '.shortcuts-overlay__row',
    '.shortcuts-overlay__keys',
    '.shortcuts-overlay__keycap',
    '.shortcuts-overlay__footer',
  ];
  for (const selector of required) {
    assert.ok(hasRule(css, selector), `stylesheet styles ${selector}`);
  }
  assert.match(css, /\.shortcuts-overlay__keycap\.is-pressed/, 'pressed keycap state is styled');
  assert.match(
    css,
    /\.shortcuts-overlay__grid[\s\S]{0,180}?\{[\s\S]{0,240}?grid-template-columns:/,
    'cheat sheet uses a grid',
  );
  assert.match(css, /@keyframes\s+shortcuts-key-glow\b/, 'keycap glow animation exists');
});

test('pwa-banner offline toast and 9-WASM cache progress pill exist', () => {
  const required = [
    '.pwa-banner',
    '.pwa-banner__icon',
    '.pwa-banner__title',
    '.pwa-banner__actions',
    '.pwa-banner__btn',
    '.pwa-banner__cache',
    '.pwa-banner__cache-label',
    '.pwa-banner__cache-count',
    '.pwa-banner__cache-track',
    '.pwa-banner__cache-segment',
    '.pwa-banner__cache-bar',
    '.pwa-banner__cache-fill',
  ];
  for (const selector of required) {
    assert.ok(hasRule(css, selector), `stylesheet styles ${selector}`);
  }
  assert.match(css, /\.pwa-banner--offline/, 'offline banner state is styled');
  assert.match(css, /\.pwa-banner__cache-segment\.is-cached/, 'cached WASM segment state is styled');
  assert.match(css, /\.pwa-banner__cache-segment\.is-active/, 'in-flight WASM segment state is styled');
});

test('standalone arcade, docs, and remote page layouts exist', () => {
  const required = [
    '.arcade-page',
    '.arcade-page__hero',
    '.arcade-page__title',
    '.arcade-page__grid',
    '.arcade-page__card',
    '.arcade-page__stage',
    '.docs-page',
    '.docs-page__layout',
    '.docs-page__sidebar',
    '.docs-page__nav-link',
    '.docs-page__main',
    '.docs-page__callout',
    '.remote-page',
    '.remote-page__header',
    '.remote-page__layout',
    '.remote-page__surface',
    '.remote-page__controls',
    '.remote-page__btn',
    '.remote-page__pad',
    '.remote-page__log',
  ];
  for (const selector of required) {
    assert.ok(hasRule(css, selector), `stylesheet styles ${selector}`);
  }
});

test('remote-page enforces mobile-first touch targets >= 44px', () => {
  assert.match(
    css,
    /\.remote-page button,[\s\S]*?min-height:\s*44px;[\s\S]*?min-width:\s*44px;/,
    'remote-page interactive controls declare 44px minimums',
  );
  assert.match(css, /touch-action:\s*manipulation;/, 'remote controls opt into touch manipulation');
  assert.match(css, /\.remote-page__btn,[\s\S]*?min-height:\s*48px;/, 'primary remote buttons are >= 44px tall');
  assert.match(css, /\.remote-page__pad-btn,[\s\S]*?min-width:\s*44px;[\s\S]*?min-height:\s*44px;/, 'D-pad buttons are >= 44px');
});

/* ── 3. Accessibility, responsive, and token contract ─────────────────────── */

test('reduced-motion media query disables non-essential animation and transitions', () => {
  assert.match(css, /@media\s*\(\s*prefers-reduced-motion:\s*reduce\s*\)\s*\{/, 'reduced-motion media query present');
  const reducedStart = css.indexOf('@media (prefers-reduced-motion: reduce)');
  assert.ok(reducedStart >= 0);
  const block = css.slice(reducedStart);
  assert.match(block, /animation-duration:\s*0\.001ms\s*!important;/, 'animations effectively disabled');
  assert.match(block, /animation-iteration-count:\s*1\s*!important;/, 'animations run at most once');
  assert.match(block, /transition-duration:\s*0\.001ms\s*!important;/, 'transitions effectively disabled');
  assert.match(block, /scroll-behavior:\s*auto\s*!important;/, 'smooth scrolling disabled');
  assert.match(block, /\.labs-hub__shimmer-line::after[\s\S]*?display:\s*none;/, 'shimmer sweep hidden');
  assert.match(block, /\.tour-overlay__spotlight[\s\S]*?animation:\s*none;/, 'spotlight pulse disabled');
});

test('responsive mobile breakpoints exist for <= 768px', () => {
  assert.match(css, /@media\s*\(\s*max-width:\s*768px\s*\)\s*\{/, 'max-width: 768px breakpoint present');
  assert.match(css, /@media\s*\(\s*max-width:\s*480px\s*\)\s*\{/, 'small-phone breakpoint present');
  const mobileStart = css.indexOf('@media (max-width: 768px)');
  const mobileEnd = css.indexOf('@media (max-width: 480px)');
  const mobileBlock = css.slice(mobileStart, mobileEnd === -1 ? undefined : mobileEnd);
  assert.match(mobileBlock, /\.labs-hub__grid,[\s\S]*?grid-template-columns:\s*minmax\(0,\s*1fr\);/, 'hub grid collapses to one column');
  assert.match(mobileBlock, /\.docs-page__layout,[\s\S]*?grid-template-columns:\s*minmax\(0,\s*1fr\);/, 'docs layout collapses to one column');
  assert.match(mobileBlock, /\.shortcuts-overlay__grid,[\s\S]*?grid-template-columns:\s*minmax\(0,\s*1fr\);/, 'cheat sheet collapses to one column');
  assert.match(mobileBlock, /\.tour-overlay__card,[\s\S]*?position:\s*fixed;/, 'tour card anchors to viewport on mobile');
});

test('focus-visible accessibility rings use cyan/crimson tokens', () => {
  assert.match(css, /:focus-visible\s*\{[\s\S]*?outline:\s*2px\s+solid\s+var\(--lh-accent2/, 'global focus ring uses cyan');
  assert.match(css, /button:focus-visible,[\s\S]*?outline-color:\s*var\(--lh-accent/, 'button focus ring uses crimson');
  assert.match(css, /--lh-focus:\s*0 0 0 2px[\s\S]*?var\(--lh-accent2/, 'cyan focus shadow token exists');
  assert.match(css, /--lh-focus-crimson:[\s\S]*?var\(--lh-accent,/, 'crimson focus shadow token exists');
});

test('stylesheet reuses Blood Aura design tokens from tokens.css', () => {
  const tokenNames = [
    '--crimson',
    '--cyan',
    '--cyan-soft',
    '--gold',
    '--mint',
    '--amber',
    '--void',
    '--panel',
    '--ink',
    '--muted',
    '--line',
    '--accent',
    '--accent-2',
    '--font-display',
    '--font-grotesk',
    '--font-mono',
    '--font-ui',
    '--radius-sm',
    '--radius-md',
    '--radius-lg',
    '--radius-xl',
    '--ease-out',
    '--container',
    '--nav-h',
    '--gutter',
  ];
  for (const token of tokenNames) {
    assert.ok(tokensCss.includes(`${token}:`), `tokens.css defines ${token}`);
    assert.ok(css.includes(`var(${token}`), `labs-hub.css consumes ${token}`);
  }
});

/* ── 4. Asset hygiene: no external imports or dangling url() refs ─────────── */

test('zero external HTTP @import rules', () => {
  const cleaned = stripCommentsAndStrings(css);
  assert.doesNotMatch(cleaned, /@import\s+(?:url\()?['"]?https?:\/\//i, 'no remote @import');
  assert.doesNotMatch(cleaned, /@import\b/i, 'no @import rules at all');
});

test('zero dangling local url(...) references', () => {
  const refs = extractUrlRefs(css);
  assert.deepEqual(refs, [], 'stylesheet embeds no external asset URLs');
  assert.doesNotMatch(css, /url\s*\(/i, 'no url() token present in source');
  const cleaned = stripCommentsAndStrings(css);
  assert.doesNotMatch(cleaned, /https?:\/\//i, 'no external HTTP references in rules');
});
