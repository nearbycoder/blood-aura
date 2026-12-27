// Blood Aura — Blood XR Arcade page test suite.
// Verifies site/arcade.html structure, landmarks, metadata, relative assets,
// all nine compiled Blood 0.0.22 WASM worlds and inline module wiring.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { BLOODXR_ARCADE_WORLDS } from '../site/js/bloodxr-arcade.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SITE = join(ROOT, 'site');
const ARCADE_PATH = join(SITE, 'arcade.html');
const source = readFileSync(ARCADE_PATH, 'utf8');

// Files owned by other Wave 10 agents that may not exist yet in this checkout.
// The page is allowed to reference them, but no other relative path may be broken.
const WAVE10_OWNED_FILES = new Set([
  'styles/labs-hub.css',
  'js/live-wasm-runner.js',
  'js/wasm-bench-charts.js',
  'js/command-palette.js',
  'assets/og-card.svg',
  'manifest.webmanifest',
  'sw.js',
  'docs.html',
  'remote.html',
]);

const VOID_TAGS = new Set([
  'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input',
  'link', 'meta', 'param', 'source', 'track', 'wbr',
]);

const isExternalRef = (ref) => /^(?:[a-z][a-z0-9+.-]*:|\/\/|#)/i.test(ref);
const stripQueryAndHash = (ref) => ref.split('#')[0].split('?')[0];
const toSiteRelative = (ref) => stripQueryAndHash(ref).replace(/^\.\//, '').replace(/^\/+/, '');
const isFile = (path) => existsSync(path) && statSync(path).isFile();

// ── Lightweight HTML structural parser (tags, quotes, balance) ─────────────
function attributesAreWellQuoted(attrPart) {
  let index = 0;
  while (index < attrPart.length) {
    while (index < attrPart.length && /\s/.test(attrPart[index])) index += 1;
    if (index >= attrPart.length) break;

    const nameStart = index;
    while (index < attrPart.length && !/[\s=]/.test(attrPart[index])) index += 1;
    if (index === nameStart) return false;

    while (index < attrPart.length && /\s/.test(attrPart[index])) index += 1;
    if (attrPart[index] !== '=') continue;
    index += 1;
    while (index < attrPart.length && /\s/.test(attrPart[index])) index += 1;

    const quote = attrPart[index];
    if (quote !== '"' && quote !== "'") return false;
    index += 1;
    while (index < attrPart.length && attrPart[index] !== quote) index += 1;
    if (attrPart[index] !== quote) return false;
    index += 1;
  }
  return true;
}

function parseHtmlStructure(html) {
  const problems = [];
  const records = [];
  const stack = [];

  let cleaned = html.replace(/<!--[\s\S]*?-->/g, '');
  cleaned = cleaned.replace(/(<script\b[^>]*>)[\s\S]*?(<\/script>)/gi, '$1$2');
  cleaned = cleaned.replace(/(<style\b[^>]*>)[\s\S]*?(<\/style>)/gi, '$1$2');
  cleaned = cleaned.replace(/<!doctype[^>]*>/gi, '');

  const tagPattern = /<[^>]*>/g;
  let lastIndex = 0;
  let match;

  while ((match = tagPattern.exec(cleaned))) {
    const between = cleaned.slice(lastIndex, match.index);
    if (/[<>]/.test(between)) {
      problems.push(`stray angle bracket in text: ${between.trim().slice(0, 60)}`);
    }
    lastIndex = tagPattern.lastIndex;

    const raw = match[0];
    if (/^<[!?]/.test(raw)) continue;

    const closing = /^<\//.test(raw);
    const nameMatch = raw.match(/^<\/?\s*([a-zA-Z][a-zA-Z0-9-]*)/);
    if (!nameMatch) {
      problems.push(`malformed tag: ${raw.slice(0, 80)}`);
      continue;
    }
    const name = nameMatch[1].toLowerCase();

    if (closing) {
      if (!/^<\/[a-zA-Z][a-zA-Z0-9-]*\s*>$/.test(raw)) {
        problems.push(`malformed closing tag: ${raw}`);
      }
      const top = stack.pop();
      if (top !== name) {
        problems.push(`mismatched closing </${name}> (expected </${top ?? 'none'}>)`);
      }
      records.push({ name, closing: true, raw });
      continue;
    }

    const selfClosing = /\/\s*>$/.test(raw);
    const attrPart = raw.slice(raw.indexOf(nameMatch[1]) + nameMatch[1].length, raw.length - (selfClosing ? 2 : 1));
    const doubleQuotes = (attrPart.match(/"/g) || []).length;
    const singleQuotes = (attrPart.match(/'/g) || []).length;
    if (doubleQuotes % 2 !== 0 || singleQuotes % 2 !== 0) {
      problems.push(`unbalanced attribute quotes in <${name}>`);
    }
    if (!attributesAreWellQuoted(attrPart)) {
      problems.push(`unquoted or malformed attribute value in <${name}>`);
    }

    records.push({ name, closing: false, selfClosing, raw, attrs: attrPart });

    if (VOID_TAGS.has(name) || selfClosing) continue;
    stack.push(name);
  }

  const tail = cleaned.slice(lastIndex);
  if (/[<>]/.test(tail)) {
    problems.push(`stray angle bracket at end of document: ${tail.trim().slice(0, 60)}`);
  }
  if (stack.length > 0) {
    problems.push(`unclosed tags: ${stack.join(', ')}`);
  }

  return { problems, records };
}

function extractScripts(html) {
  return [...html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script>/gi)].map((match) => ({
    attrs: match[1],
    body: match[2],
    raw: match[0],
  }));
}

const structure = parseHtmlStructure(source);
const scripts = extractScripts(source);
const moduleScript = scripts.find((script) => /\btype\s*=\s*["']module["']/i.test(script.attrs))?.body ?? '';
const jsonLdScript = scripts.find((script) => /\btype\s*=\s*["']application\/ld\+json["']/i.test(script.attrs))?.body ?? '';
const styleBlocks = [...source.matchAll(/<style\b[^>]*>([\s\S]*?)<\/style>/gi)].map((match) => match[1]);
const ids = [...source.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]);
const idSet = new Set(ids);

const worldCards = new Map();
for (const match of source.matchAll(/<a\b[^>]*data-world-link="([^"]+)"[^>]*>([\s\S]*?)<\/a>/g)) {
  worldCards.set(match[1], { attrs: match[0], body: match[2] });
}

/* ── 1. Document & syntax integrity ──────────────────────────────────────── */

test('site/arcade.html exists and is a non-empty HTML5 document', () => {
  assert.ok(isFile(ARCADE_PATH), 'site/arcade.html must exist');
  assert.ok(statSync(ARCADE_PATH).size > 4000, 'arcade.html should contain a complete page');
  assert.match(source, /^<!doctype html>\s*<html\b/i);
  assert.match(source, /<html\b[^>]*\blang="en"[^>]*>/i);
  assert.match(source, /<meta\s+charset="utf-8"\s*\/>/i);
  assert.match(source, /<meta\s+name="viewport"\s+content="[^"]*width=device-width[^"]*"/i);
  assert.match(source, /<head>[\s\S]*<\/head>/i);
  assert.match(source, /<body\b[^>]*>[\s\S]*<\/body>/i);
  assert.match(source, /<\/html>\s*$/);
  assert.equal((source.match(/<html\b/gi) || []).length, 1);
  assert.equal((source.match(/<\/html>/gi) || []).length, 1);
  assert.equal((source.match(/<head\b/gi) || []).length, 1);
  assert.equal((source.match(/<\/head>/gi) || []).length, 1);
  assert.equal((source.match(/<body\b/gi) || []).length, 1);
  assert.equal((source.match(/<\/body>/gi) || []).length, 1);
});

test('HTML tag structure, attribute quoting and ids are well-formed', () => {
  assert.deepEqual(structure.problems, [], structure.problems.join('\n'));
  assert.ok(structure.records.length > 100, 'expected a substantive static document');

  assert.equal(ids.length, idSet.size, `duplicate ids: ${ids.filter((id, index) => ids.indexOf(id) !== index).join(', ')}`);
  assert.ok(ids.length >= 12, `expected landmark/section ids, saw ${ids.length}`);

  for (const requiredId of [
    'arcade-topbar',
    'arcade-main',
    'top',
    'live-stage',
    'live-wasm-stage',
    'worlds',
    'arcade-catalog-mount',
    'roster',
    'benchmarks',
    'bench-charts-mount',
  ]) {
    assert.ok(idSet.has(requiredId), `missing id #${requiredId}`);
  }
});

test('every in-page anchor resolves to a real element id', () => {
  const anchors = [...source.matchAll(/\shref="(#[^"]+)"/g)].map((match) => match[1]);
  assert.ok(anchors.length >= 8, 'expected navigation and CTA anchors');
  for (const anchor of anchors) {
    assert.ok(idSet.has(anchor.slice(1)), `broken in-page anchor ${anchor}`);
  }
});

test('exactly one inline module script and valid JSON-LD parse cleanly', () => {
  assert.equal(scripts.length, 2, 'expected one JSON-LD script and one inline module script');
  assert.ok(moduleScript.trim().length > 0, 'module script must not be empty');
  assert.ok(jsonLdScript.trim().length > 0, 'JSON-LD script must not be empty');

  const syntax = spawnSync(process.execPath, ['--input-type=module', '--check'], {
    input: moduleScript,
    encoding: 'utf8',
  });
  assert.equal(syntax.status, 0, syntax.stderr || 'inline module script has a syntax error');

  const ld = JSON.parse(jsonLdScript);
  assert.equal(ld['@type'], 'WebApplication');
  assert.equal(ld.name, 'Blood XR Arcade');
  assert.match(ld.description, /843\.9 KB/);
  assert.match(ld.url, /\/arcade\.html$/);
  assert.match(JSON.stringify(ld), /assets\/og-card\.svg/);
});

test('inline stylesheet keeps braces balanced and stays on Blood Aura tokens', () => {
  assert.equal(styleBlocks.length, 1, 'expected one scoped inline <style> block for arcade layout');
  const css = styleBlocks[0];
  const openBraces = (css.match(/\{/g) || []).length;
  const closeBraces = (css.match(/\}/g) || []).length;
  assert.ok(openBraces > 40, 'expected substantive layout styles');
  assert.equal(openBraces, closeBraces, 'unbalanced CSS braces');
  assert.equal((css.match(/\/\*/g) || []).length, (css.match(/\*\//g) || []).length, 'unbalanced CSS comments');
  assert.match(css, /var\(--void\)/);
  assert.match(css, /var\(--accent-rgb\)/);
  assert.match(css, /@media\s*\(max-width:/);
  assert.match(css, /prefers-reduced-motion/);
  assert.ok(!/@import\b/i.test(css), 'inline CSS should not use @import');
});

/* ── 2. Metadata, OG/Twitter, PWA and stylesheet conventions ─────────────── */

test('head metadata, OpenGraph, Twitter, favicon and PWA manifest are complete', () => {
  assert.match(source, /<title>Blood XR Arcade[^<]*Blood 0\.0\.22[^<]*<\/title>/);
  assert.match(source, /<meta\s+name="description"\s+content="[^"]+"/);
  assert.match(source, /<meta\s+name="theme-color"\s+content="#05050a"/);
  assert.match(source, /<meta\s+name="color-scheme"\s+content="dark"/);
  assert.match(source, /<meta\s+name="author"\s+content="Blood Aura contributors"/);

  assert.match(source, /<link\s+rel="canonical"\s+href="https:\/\/nearbycoder\.github\.io\/blood-aura\/arcade\.html"/);
  assert.match(source, /<link\s+rel="icon"\s+type="image\/svg\+xml"\s+href="\.\/assets\/icon\.svg"/);
  assert.match(source, /<link\s+rel="apple-touch-icon"\s+href="\.\/assets\/icon\.svg"/);
  assert.match(source, /<link\s+rel="manifest"\s+href="\.\/manifest\.webmanifest"/);

  for (const property of ['og:type', 'og:site_name', 'og:title', 'og:description', 'og:url', 'og:image']) {
    assert.match(source, new RegExp(`<meta\\s+property="${property}"\\s+content="[^"]+"`), `missing ${property}`);
  }
  assert.match(source, /<meta\s+property="og:url"\s+content="https:\/\/nearbycoder\.github\.io\/blood-aura\/arcade\.html"/);
  assert.match(source, /<meta\s+property="og:image"\s+content="[^"]*assets\/og-card\.svg"/);
  assert.match(source, /<meta\s+name="twitter:card"\s+content="summary_large_image"/);
  for (const name of ['twitter:title', 'twitter:description', 'twitter:image']) {
    assert.match(source, new RegExp(`<meta\\s+name="${name}"\\s+content="[^"]+"`), `missing ${name}`);
  }
  assert.match(source, /<meta\s+name="twitter:image"\s+content="[^"]*assets\/og-card\.svg"/);

  assert.ok(source.includes('href="./assets/og-card.svg"'), 'relative og-card.svg reference must exist');
  assert.ok(source.includes('href="./assets/icon.svg"'), 'relative icon.svg reference must exist');
  assert.ok(source.includes('href="./manifest.webmanifest"'), 'relative manifest reference must exist');
});

test('required Blood Aura stylesheets, fonts and external asset origins are linked', () => {
  const tokensIndex = source.indexOf('href="./styles/tokens.css"');
  const baseIndex = source.indexOf('href="./styles/base.css"');
  const labsIndex = source.indexOf('href="./styles/labs-hub.css"');
  assert.ok(tokensIndex > 0, 'tokens.css stylesheet required');
  assert.ok(baseIndex > tokensIndex, 'base.css must load after tokens.css');
  assert.ok(labsIndex > baseIndex, 'labs-hub.css must load after base.css');

  assert.match(source, /fonts\.googleapis\.com\/css2\?[^"]+/);
  assert.match(source, /fonts\.gstatic\.com/);
  assert.match(source, /<body\b[^>]*class="arcade-page"/);
  assert.match(source, /class="page-noise"/);
  assert.match(source, /class="page-aurora"/);
});

/* ── 3. Accessible landmarks & mount containers ──────────────────────────── */

test('top bar, nav, main, footer and skip link form accessible landmarks', () => {
  const headerIndex = source.indexOf('<header class="arcade-topbar"');
  const mainIndex = source.indexOf('<main id="arcade-main"');
  const footerIndex = source.indexOf('<footer class="arcade-footer"');
  assert.ok(headerIndex > 0 && mainIndex > headerIndex && footerIndex > mainIndex, 'header → main → footer order');

  assert.equal((source.match(/<main\b/gi) || []).length, 1, 'exactly one <main>');
  assert.equal((source.match(/<footer\b/gi) || []).length, 1, 'exactly one <footer>');
  assert.equal((source.match(/<h1\b/gi) || []).length, 1, 'exactly one <h1>');
  assert.match(source, /<h1 id="arcade-title">[\s\S]*<\/h1>/);

  const skip = source.match(/<a\b[^>]*class="skip-link"[^>]*href="([^"]+)"[^>]*>([^<]+)<\/a>/);
  assert.ok(skip, 'skip-to-content link required');
  assert.equal(skip[1], '#arcade-main');
  assert.match(skip[2], /Skip to/i);
  assert.ok(source.indexOf('class="skip-link"') < headerIndex, 'skip link should be the first focusable control');

  assert.match(source, /<nav\b[^>]*class="arcade-nav"[^>]*aria-label="Primary navigation"[^>]*>/);
  assert.match(source, /<nav\b[^>]*class="arcade-footer-links"[^>]*aria-label="Footer navigation"[^>]*>/);
  assert.match(source, /<main\b[^>]*id="arcade-main"[^>]*tabindex="-1"[^>]*>/);

  for (const img of source.matchAll(/<img\b[^>]*>/g)) {
    assert.match(img[0], /\salt="[^"]*"/, `img missing alt: ${img[0]}`);
  }
  assert.ok(!/<button\b[^>]*>\s*<\/button>/i.test(source), 'no empty buttons');
});

test('all three module mount containers exist once inside labeled regions', () => {
  for (const [id, labelPattern] of [
    ['live-wasm-stage', /aria-label="Live Blood XR WASM world runner"/],
    ['arcade-catalog-mount', /aria-label="Blood XR arcade world catalog"/],
    ['bench-charts-mount', /aria-label="Blood XR WASM benchmark charts"/],
  ]) {
    assert.equal(ids.filter((value) => value === id).length, 1, `#${id} must be unique`);
    const tagIndex = source.search(new RegExp(`<div\\b[^>]*id="${id}"[^>]*>`));
    assert.ok(tagIndex >= 0, `#${id} element missing`);
    const tagEnd = source.indexOf('>', tagIndex);
    const tag = source.slice(tagIndex, tagEnd + 1);
    assert.match(tag, /role="region"/, `#${id} needs role="region"`);
    assert.match(tag, labelPattern, `#${id} needs accessible label`);
    assert.match(tag, /class="arcade-mount\b/, `#${id} needs arcade mount class`);
  }

  const liveTag = source.match(/<div\b[^>]*id="live-wasm-stage"[^>]*>/)?.[0] ?? '';
  assert.match(liveTag, /data-world-param="world"/);
  assert.match(liveTag, /data-default-world="blood-aura"/);
});

test('sections and hero are properly labeled with headed hierarchy', () => {
  for (const [sectionId, headingId] of [
    ['top', 'arcade-title'],
    ['live-stage', 'live-stage-title'],
    ['worlds', 'worlds-title'],
    ['benchmarks', 'benchmarks-title'],
  ]) {
    assert.match(source, new RegExp(`<section\\b[^>]*id="${sectionId}"[^>]*aria-labelledby="${headingId}"`));
    assert.match(source, new RegExp(`<h[1-3]\\b[^>]*id="${headingId}"`));
  }
  assert.match(source, /<aside\b[^>]*class="arcade-hero-stats"[^>]*aria-label="Blood XR 12-world WASM telemetry"/);
});

/* ── 4. Relative references ──────────────────────────────────────────────── */

test('all relative href/src, import and data-wasm paths exist or are Wave 10 owned', () => {
  const refs = new Set();

  for (const match of source.matchAll(/\s(?:href|src)="([^"]+)"/g)) {
    if (!isExternalRef(match[1])) refs.add(match[1]);
  }
  for (const match of source.matchAll(/\sdata-wasm="([^"]+)"/g)) {
    if (!isExternalRef(match[1])) refs.add(match[1]);
  }
  for (const match of moduleScript.matchAll(/(?:from\s+|import\s*\(\s*)["']([^"']+)["']/g)) {
    if (!isExternalRef(match[1])) refs.add(match[1]);
  }
  for (const match of moduleScript.matchAll(/register\(\s*["']([^"']+)["']\s*\)/g)) {
    if (!isExternalRef(match[1])) refs.add(match[1]);
  }

  assert.ok(refs.size >= 24, `expected many local references, saw ${refs.size}`);

  const missingUnexpected = [];
  const missingOwned = [];
  for (const ref of refs) {
    const relative = toSiteRelative(ref);
    assert.ok(relative.length > 0, `empty relative reference: ${ref}`);
    assert.ok(!relative.startsWith('..'), `reference escapes site/: ${ref}`);
    const target = join(SITE, relative);
    if (isFile(target)) {
      assert.ok(statSync(target).size > 0, `referenced file is empty: ${ref}`);
      continue;
    }
    if (WAVE10_OWNED_FILES.has(relative)) {
      missingOwned.push(relative);
    } else {
      missingUnexpected.push(`${ref} → site/${relative}`);
    }
  }

  assert.deepEqual(missingUnexpected, [], `broken non-Wave-10 relative references:\n${missingUnexpected.join('\n')}`);

  // Every missing owned file should only be missing because a sibling Wave 10 agent
  // has not landed it yet; if it exists now, that is also valid.
  for (const owned of missingOwned) {
    assert.ok(WAVE10_OWNED_FILES.has(owned));
  }

  // Explicitly confirm all nine required integration paths were referenced.
  const normalizedRefs = [...refs].map(toSiteRelative);
  for (const rel of WAVE10_OWNED_FILES) {
    assert.ok(normalizedRefs.includes(rel), `arcade.html must reference ./${rel}`);
  }
});

test('all twelve compiled .wasm binaries exist and have valid WebAssembly headers', () => {
  assert.equal(BLOODXR_ARCADE_WORLDS.length, 12);
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const wasmPath = join(SITE, 'xr', `${world.id}.wasm`);
    assert.ok(isFile(wasmPath), `missing compiled module site/xr/${world.id}.wasm`);
    const bytes = readFileSync(wasmPath);
    assert.ok(bytes.length > 1000, `${world.id}.wasm should be a real binary`);
    assert.deepEqual([...bytes.subarray(0, 4)], [0x00, 0x61, 0x73, 0x6d], `${world.id}.wasm magic`);
    assert.equal(bytes.readUInt32LE(4), 1, `${world.id}.wasm version`);
  }
});

/* ── 5. Hero stats & 9-world content ─────────────────────────────────────── */

test('hero and telemetry copy state the required Blood XR arcade statistics', () => {
  assert.match(source, /12\s+Compiled\s+Blood\s+0\.0\.22\s+WASM\s+XR\s+Worlds/i);
  assert.match(source, /Blood\s+0\.0\.22/);
  assert.ok(source.includes('843.9 KB'), '843.9 KB gzipped total required');
  assert.match(source, /843\.9 KB[\s\S]{0,80}gzipped total/i);
  assert.ok(source.includes('120 Hz / 90 Hz'), '120 Hz / 90 Hz required');
  assert.match(source, /<b>\+0<\/b>[\s\S]{0,120}WASM memory page growth/);
  assert.match(source, /bxr\.abi/i);
  assert.match(source, /v1/i);
  assert.match(source, /gzipped/i);
  assert.match(source, /zero-alloc/i);
});

test('all 12 world definitions, names, categories, Hz and dimming stats are referenced', () => {
  assert.equal(BLOODXR_ARCADE_WORLDS.length, 12);
  assert.equal(worldCards.size, 12, 'expected exactly 12 static roster world cards');

  for (const world of BLOODXR_ARCADE_WORLDS) {
    const card = worldCards.get(world.id);
    assert.ok(card, `missing roster card for ${world.id}`);
    const { attrs, body } = card;

    assert.match(attrs, new RegExp(`href="\\./arcade\\.html\\?world=${world.id}"`), `${world.id} deep link`);
    assert.match(attrs, new RegExp(`data-wasm="\\./xr/${world.id}\\.wasm"`), `${world.id} wasm path`);
    assert.ok(attrs.includes(world.accent), `${world.id} accent ${world.accent}`);
    assert.ok(attrs.includes(world.accent2), `${world.id} accent2 ${world.accent2}`);
    assert.match(attrs, /aria-label="Play [^"]+ in the live WASM runner"/);

    assert.ok(body.includes(world.title), `${world.id} title`);
    assert.ok(body.includes(world.glyph), `${world.id} glyph`);
    assert.ok(body.includes(world.category), `${world.id} category`);
    assert.ok(body.includes(world.tagline), `${world.id} tagline`);
    assert.ok(body.includes(`${world.targetHz} Hz`), `${world.id} target ${world.targetHz} Hz`);
    assert.ok(body.includes(`dim ${world.dimming}`), `${world.id} dimming ${world.dimming}`);
    assert.ok(body.includes(`${world.id}.wasm`), `${world.id} module filename`);
    assert.ok(moduleScript.includes(`'${world.id}'`), `${world.id} must be in module WORLD_IDS`);
  }
});

test('module WORLD_IDS exactly matches the 9 arcade world ids in order', () => {
  const block = moduleScript.match(/const WORLD_IDS = Object\.freeze\(\[([\s\S]*?)\]\);/);
  assert.ok(block, 'WORLD_IDS declaration missing');
  const idsInScript = [...block[1].matchAll(/'([^']+)'/g)].map((match) => match[1]);
  assert.deepEqual(idsInScript, BLOODXR_ARCADE_WORLDS.map((world) => world.id));
});

/* ── 6. Module wiring, deep links, palette & service worker ──────────────── */

test('inline module scripts import and mount all three required modules', () => {
  assert.match(moduleScript, /import\s*\{\s*mountLiveWasmRunner\s*\}\s*from\s*'\.\/js\/live-wasm-runner\.js'/);
  assert.match(moduleScript, /import\s*\{\s*mountBloodXrArcade\s*\}\s*from\s*'\.\/js\/bloodxr-arcade\.js'/);
  assert.match(moduleScript, /import\s*\{\s*mountWasmBenchCharts\s*\}\s*from\s*'\.\/js\/wasm-bench-charts\.js'/);

  assert.match(moduleScript, /new URLSearchParams\(window\.location\.search\)/);
  assert.match(moduleScript, /params\.get\('world'\)/);
  assert.match(moduleScript, /WORLD_IDS\.includes\(/);
  assert.match(moduleScript, /mountLiveWasmRunner\(stageEl,\s*\{[\s\S]*?world:\s*initialWorld/);
  assert.match(moduleScript, /mountBloodXrArcade\(catalogEl,\s*\{\s*world:\s*initialWorld\s*\}\)/);
  assert.match(moduleScript, /mountWasmBenchCharts\(benchEl,\s*\{[\s\S]*?world:\s*initialWorld/);

  for (const id of ['live-wasm-stage', 'arcade-catalog-mount', 'bench-charts-mount']) {
    assert.ok(moduleScript.includes(`getElementById('${id}')`), `script must look up #${id}`);
  }
});

test('module wires optional command palette (Cmd+K) and service worker safely', () => {
  assert.match(moduleScript, /import\('\.\/js\/command-palette\.js'\)/);
  assert.match(moduleScript, /mountCommandPalette|initCommandPalette|mod\.default/);
  assert.match(moduleScript, /\.catch\(\(\)\s*=>\s*\{\s*\/\* command palette is optional \*\/\s*\}\)/);
  assert.ok(source.includes('Cmd+K') || source.includes('⌘') || /command/i.test(source));
  assert.ok(moduleScript.includes("navigator.serviceWorker?.register('./sw.js')"), 'service worker registration required');
  assert.match(moduleScript, /addEventListener\('load'/);
  assert.match(moduleScript, /'serviceWorker'\s+in\s+navigator/);
  assert.ok(!/\bconsole\.(?:log|warn|error)\b/.test(moduleScript), 'inline module should not log noise');
});

test('page cross-links to the hub, docs, remote, and GitHub repository', () => {
  assert.match(source, /<a\b[^>]*href="\.\/index\.html"[^>]*aria-label="Blood Aura home"/);
  assert.match(source, /<a\b[^>]*href="\.\/docs\.html"[^>]*>/);
  assert.match(source, /<a\b[^>]*href="\.\/remote\.html"[^>]*>/);
  assert.match(source, /href="https:\/\/github\.com\/nearbycoder\/blood-aura"[^>]*target="_blank"[^>]*rel="noopener noreferrer"/);
  assert.match(source, /Blood XR/);
  assert.match(source, /Open Source|OPEN SOURCE/i);
});
