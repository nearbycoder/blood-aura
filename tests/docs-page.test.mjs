// Blood Aura — Architecture & Developer Documentation Hub (site/docs.html) tests.
// Verifies head metadata, accessible landmarks, all 13 docs guides linked to real
// Markdown files, copyable CLI commands, the 24-command protocol explorer and
// clean, well-formed HTML structure.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SITE = join(ROOT, 'site');
const DOCS = join(ROOT, 'docs');
const html = readFileSync(join(SITE, 'docs.html'), 'utf8');
const protocol = JSON.parse(readFileSync(join(SITE, 'assets', 'aura_commands.json'), 'utf8'));
const packageJson = JSON.parse(readFileSync(join(ROOT, 'package.json'), 'utf8'));

const docFiles = readdirSync(DOCS).filter((name) => name.endsWith('.md')).sort();
const cards = Array.from(html.matchAll(/<article\b[^>]*data-doc-card[^>]*>[\s\S]*?<\/article>/g)).map((m) => m[0]);
const cardDocs = cards.map((card) => /data-doc="([^"]+)"/.exec(card)?.[1]);
const cardCategories = cards.map((card) => /data-category="([^"]+)"/.exec(card)?.[1]);
const docLinks = Array.from(html.matchAll(/https:\/\/github\.com\/nearbycoder\/blood-aura\/blob\/main\/docs\/([A-Za-z0-9_.-]+\.md)/g)).map((m) => m[1]);

const CLI_COMMANDS = [
  'npm test',
  'node tools/bench-all-xr.mjs',
  'node scripts/doctor.mjs',
  'node scripts/dev-bloodxr.mjs',
];

function idsIn(source) {
  return Array.from(source.matchAll(/<[a-zA-Z][^>]*\bid="([^"]+)"/g)).map((m) => m[1]);
}

function stripRawTextAndComments(source) {
  return source
    .replace(/<!--[\s\S]*?-->/g, '')
    .replace(/<(script|style)\b[^>]*>[\s\S]*?<\/\1>/gi, (match, tag) => `<${tag}></${tag}>`);
}

// ═══════════════════════════════════════════════════════════════════════════
// 1. Document head, metadata and asset wiring
// ═══════════════════════════════════════════════════════════════════════════

test('docs.html declares a complete HTML5 head with OpenGraph, Twitter and PWA wiring', () => {
  assert.match(html, /^<!doctype html>/i);
  assert.match(html, /<html lang="en" data-aura-theme="blood_crimson">/);
  assert.match(html, /<meta charset="utf-8"\s*\/?>/i);
  assert.match(html, /<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"\s*\/?>/);
  assert.match(html, /<title>Blood Aura — Architecture &amp; Developer Documentation Hub<\/title>/);
  assert.match(html, /<meta name="description" content="[^"]*NeuTTS[^"]*Blood XR[^"]*"/);
  assert.match(html, /<meta name="theme-color" content="#05050a"/);
  assert.match(html, /<meta name="color-scheme" content="dark"/);

  // Favicon, Apple touch icon, manifest
  assert.match(html, /<link rel="icon" type="image\/svg\+xml" href="\.\/assets\/icon\.svg"\s*\/?>/);
  assert.match(html, /<link rel="apple-touch-icon" href="\.\/assets\/icon\.svg"\s*\/?>/);
  assert.match(html, /<link rel="manifest" href="\.\/manifest\.webmanifest"\s*\/?>/);

  // Required stylesheets
  for (const css of ['tokens.css', 'base.css', 'labs-hub.css']) {
    assert.match(html, new RegExp(`<link rel="stylesheet" href="\\./styles/${css.replace('.', '\\.')}"\\s*\\/?>`), `links ${css}`);
  }
  assert.ok(existsSync(join(SITE, 'styles', 'tokens.css')));
  assert.ok(existsSync(join(SITE, 'styles', 'base.css')));
  assert.ok(existsSync(join(SITE, 'styles', 'architecture-explorer.css')));

  // OpenGraph and Twitter cards using the OG card asset
  assert.match(html, /<meta property="og:type" content="website"/);
  assert.match(html, /<meta property="og:site_name" content="Blood Aura"/);
  assert.match(html, /<meta property="og:title" content="Blood Aura — Architecture &amp; Developer Documentation Hub"/);
  assert.match(html, /<meta property="og:description" content="[^"]+"/);
  assert.match(html, /<meta property="og:url" content="https:\/\/nearbycoder\.github\.io\/blood-aura\/docs\.html"/);
  assert.match(html, /<meta property="og:image" content="https:\/\/nearbycoder\.github\.io\/blood-aura\/assets\/og-card\.svg"/);
  assert.match(html, /<meta name="twitter:card" content="summary_large_image"/);
  assert.match(html, /<meta name="twitter:title" content="[^"]+"/);
  assert.match(html, /<meta name="twitter:description" content="[^"]+"/);
  assert.match(html, /<meta name="twitter:image" content="https:\/\/nearbycoder\.github\.io\/blood-aura\/assets\/og-card\.svg"/);

  // Valid JSON-LD
  const ldMatch = /<script type="application\/ld\+json">([\s\S]*?)<\/script>/.exec(html);
  assert.ok(ldMatch, 'JSON-LD block exists');
  const ld = JSON.parse(ldMatch[1]);
  assert.equal(ld['@type'], 'TechArticle');
  assert.equal(ld.url, 'https://nearbycoder.github.io/blood-aura/docs.html');
  assert.equal(ld.codeRepository, 'https://github.com/nearbycoder/blood-aura');
});

// ═══════════════════════════════════════════════════════════════════════════
// 2. Accessible landmarks and navigation
// ═══════════════════════════════════════════════════════════════════════════

test('docs.html provides accessible landmarks, skip link and top navigation', () => {
  assert.match(html, /<a class="skip-link" href="#main">[^<]+<\/a>/);
  assert.match(html, /<header class="docs-nav[^"]*" id="site-header">/);
  assert.match(html, /<nav class="docs-nav-links" aria-label="Primary navigation">/);
  assert.match(html, /<main id="main"[^>]*>/);
  assert.match(html, /<footer class="docs-footer[^"]*"[^>]*>/);
  assert.match(html, /<nav class="docs-footer-links" aria-label="Footer navigation">/);

  // Primary navigation targets
  for (const href of ['./index.html', './arcade.html', './remote.html', './docs.html']) {
    assert.ok(html.includes(`href="${href}"`), `links ${href}`);
  }
  assert.match(html, /<a href="\.\/docs\.html" aria-current="page">[^<]+<\/a>/);
  assert.match(html, /href="https:\/\/github\.com\/nearbycoder\/blood-aura"/);
  assert.match(html, /aria-label="Blood Aura on GitHub — MIT licensed"/);

  // Exactly one header/main/footer landmark
  assert.equal((html.match(/<header\b/g) || []).length, 1);
  assert.equal((html.match(/<main\b/g) || []).length, 1);
  assert.equal((html.match(/<footer\b/g) || []).length, 1);
  assert.equal((html.match(/<nav\b/g) || []).length, 2);

  // Section headings are referenced by aria-labelledby
  for (const id of ['docs-title', 'docs-quickstart-title', 'docs-guides-title', 'docs-architecture-title']) {
    assert.ok(html.includes(`id="${id}"`), `heading ${id} exists`);
    assert.ok(new RegExp(`aria-labelledby="${id}"`).test(html), `aria-labelledby ${id}`);
  }

  // Every in-page anchor resolves to an existing id
  const ids = new Set(idsIn(html));
  for (const [, anchor] of html.matchAll(/href="#([^"]+)"/g)) {
    assert.ok(ids.has(anchor), `anchor #${anchor} resolves`);
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 3. Documentation library covers all 13 real Markdown guides
// ═══════════════════════════════════════════════════════════════════════════

test('all docs guides have cards linked to real Markdown files on GitHub', () => {
  assert.ok(docFiles.length >= 14, 'repository docs/ holds at least 14 markdown guides');
  assert.equal(cards.length, docFiles.length, 'docs.html renders a guide card for every doc');
  assert.deepEqual([...cardDocs].sort(), docFiles);
  assert.equal(new Set(cardDocs).size, docFiles.length, 'no duplicate guide cards');

  // Every GitHub docs link in the page points to a real file in docs/
  assert.ok(docLinks.length >= docFiles.length);
  for (const file of docLinks) {
    assert.ok(docFiles.includes(file), `docs/${file} exists in docs/`);
    assert.ok(existsSync(join(DOCS, file)), `docs/${file} exists on disk`);
  }

  // Every card carries a distinct source link matching its data-doc
  for (const card of cards) {
    const file = /data-doc="([^"]+)"/.exec(card)?.[1];
    const title = /<h3>([^<]+)<\/h3>/.exec(card)?.[1];
    const summary = /<p class="docs-card-summary">([\s\S]*?)<\/p>/.exec(card)?.[1] || '';
    const specs = Array.from(card.matchAll(/<li>([^<]+)<\/li>/g)).map((m) => m[1]);
    assert.ok(title && title.length > 8, `card ${file} has title`);
    assert.ok(summary.replace(/<[^>]+>/g, '').trim().length > 80, `card ${file} has an executive summary`);
    assert.ok(specs.length >= 3, `card ${file} lists key specs`);
    assert.ok(card.includes(`href="https://github.com/nearbycoder/blood-aura/blob/main/docs/${file}"`), `card ${file} links to GitHub source`);
    assert.match(card, /target="_blank" rel="noopener noreferrer"/);
  }

  // Spot-check the major subject areas are represented
  const haystack = html.toLowerCase();
  for (const keyword of [
    'xreal aura',
    'neutts',
    'openai',
    'blood xr',
    'vulkan/openxr',
    'imax cinema',
    'spatial audio',
    'sim cockpit',
    'gestures',
    'remote desktop',
    'privacy',
    'roadmap',
  ]) {
    assert.ok(haystack.includes(keyword), `covers ${keyword}`);
  }
});

// ═══════════════════════════════════════════════════════════════════════════
// 4. Copyable CLI quick-start commands
// ═══════════════════════════════════════════════════════════════════════════

test('CLI quick-start includes copy buttons for all required commands', () => {
  for (const command of CLI_COMMANDS) {
    assert.ok(html.includes(`<code>${command}</code>`), `displays ${command}`);
    assert.ok(html.includes(`data-copy="${command}"`), `copy button for ${command}`);
    assert.ok(html.includes(`aria-label="Copy command: ${command}"`), `accessible label for ${command}`);
  }

  const copyButtons = Array.from(html.matchAll(/<button\b[^>]*data-copy="[^"]+"[^>]*>/g)).map((m) => m[0]);
  assert.equal(copyButtons.length, 4);
  for (const button of copyButtons) {
    assert.match(button, /type="button"/);
  }

  // The backing project files and npm script referenced by the commands exist
  assert.ok(existsSync(join(ROOT, 'tools', 'bench-all-xr.mjs')));
  assert.ok(existsSync(join(ROOT, 'scripts', 'doctor.mjs')));
  assert.ok(existsSync(join(ROOT, 'scripts', 'dev-bloodxr.mjs')));
  assert.ok(packageJson.scripts && typeof packageJson.scripts.test === 'string');

  assert.match(html, /id="copy-status"[^>]*role="status"[^>]*aria-live="polite"/);
});

// ═══════════════════════════════════════════════════════════════════════════
// 5. Search and category filtering
// ═══════════════════════════════════════════════════════════════════════════

test('search and category filters cover every guide category', () => {
  assert.match(html, /<input id="docs-search"[^>]*type="search"/);
  assert.match(html, /<label[^>]*for="docs-search"/);
  assert.match(html, /id="docs-count"[^>]*role="status"[^>]*aria-live="polite"/);
  assert.match(html, /id="docs-empty"[^>]*hidden/);

  const filters = Array.from(html.matchAll(/data-category-filter="([^"]+)"/g)).map((m) => m[1]);
  assert.ok(filters.includes('all'));
  assert.equal(new Set(filters).size, filters.length, 'category filters are unique');

  for (const category of cardCategories) {
    assert.ok(category && filters.includes(category), `filter exists for card category ${category}`);
  }
  for (const category of filters) {
    assert.ok(category === 'all' || cardCategories.includes(category), `filter ${category} matches a card`);
  }

  for (const card of cards) {
    assert.match(card, /data-search="[^"]{40,}"/, 'card has search index text');
  }

  // Filter buttons expose pressed state and the inline module handles interaction
  assert.match(html, /data-category-filter="all" aria-pressed="true"/);
  assert.match(html, /<label class="docs-sr-only" for="docs-search">Search Blood Aura documentation<\/label>/);
  assert.match(html, /aria-label="Search and filter documentation"/);
  assert.match(html, /aria-label="Filter documentation by category"/);
  assert.match(html, /addEventListener\('input', applyFilters\)/);
  assert.match(html, /activeCategory = button\.dataset\.categoryFilter/);
  assert.match(html, /card\.hidden = !show/);
  assert.match(html, /data-copy/);
  assert.match(html, /navigator\.clipboard/);
});

// ═══════════════════════════════════════════════════════════════════════════
// 6. Interactive 24-command protocol explorer
// ═══════════════════════════════════════════════════════════════════════════

test('embeds the architecture explorer and loads aura_commands.json with fallback summary', () => {
  assert.match(html, /id="docs-arch-mount"/);
  assert.match(html, /from '\.\/js\/architecture-explorer\.js'/);
  assert.match(html, /import \{ mountArchitectureExplorer \}/);
  assert.match(html, /mountArchitectureExplorer\(mountEl\)/);
  assert.match(html, /fetch\('\.\/assets\/aura_commands\.json'/);
  assert.ok(existsSync(join(SITE, 'js', 'architecture-explorer.js')));
  assert.ok(existsSync(join(SITE, 'assets', 'aura_commands.json')));

  assert.equal(protocol.schemaVersion, '1.0.0');
  assert.equal(protocol.commands.length, 24);
  assert.equal(protocol.modes.length, 5);
  assert.equal(new Set(protocol.commands.map((command) => command.name)).size, 24);

  // Fallback summary lists every protocol command
  const fallbackMatch = /<details class="docs-fallback" id="docs-arch-fallback"[\s\S]*?<\/details>/.exec(html);
  assert.ok(fallbackMatch, 'fallback summary exists');
  const fallbackChips = Array.from(fallbackMatch[0].matchAll(/<li>([^<]+)<\/li>/g)).map((m) => m[1]);
  assert.equal(fallbackChips.length, 24);
  assert.deepEqual(fallbackChips, protocol.commands.map((command) => command.name));
  assert.match(fallbackMatch[0], /<noscript>/);

  // Successful init hides the fallback and reports protocol metadata
  assert.match(html, /fallbackEl\.hidden = true/);
  assert.match(html, /commandCount !== 24/);
  assert.match(html, /data-protocol-fallback/);
  assert.match(html, /id="docs-protocol-meta"[^>]*role="status"/);
});

// ═══════════════════════════════════════════════════════════════════════════
// 7. Clean HTML and inline module syntax
// ═══════════════════════════════════════════════════════════════════════════

test('docs.html has clean, balanced HTML structure with no duplicate ids or placeholders', () => {
  const ids = idsIn(html);
  const duplicates = ids.filter((id, index) => ids.indexOf(id) !== index);
  assert.deepEqual(duplicates, [], 'no duplicate ids');

  // No placeholder copy or inline event handlers
  assert.doesNotMatch(html, /\b(TODO|FIXME|TBD|lorem ipsum)\b/i);
  assert.doesNotMatch(html, /\son(?:click|change|submit|load)=/i);

  // External links opened in new tabs are safe
  for (const tag of Array.from(html.matchAll(/<a\b[^>]*target="_blank"[^>]*>/g)).map((m) => m[0])) {
    assert.match(tag, /rel="noopener noreferrer"/);
  }

  // Balanced tag check (void elements and raw script/style bodies excluded)
  const voidElements = new Set(['area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input', 'link', 'meta', 'param', 'source', 'track', 'wbr']);
  const cleaned = stripRawTextAndComments(html);
  const stack = [];
  for (const match of cleaned.matchAll(/<(\/?)([a-zA-Z][\w-]*)([^>]*)>/g)) {
    const closing = match[1] === '/';
    const tag = match[2].toLowerCase();
    const attrs = match[3];
    if (tag === '!doctype' || voidElements.has(tag)) continue;
    if (!closing && /\/\s*$/.test(attrs)) continue;
    if (closing) {
      const open = stack.pop();
      assert.equal(open, tag, `closing </${tag}> matches open <${open}>`);
    } else {
      stack.push(tag);
    }
  }
  assert.deepEqual(stack, [], 'all tags are closed');

  // Inline module script parses as valid ES module syntax
  const moduleMatch = /<script type="module">([\s\S]*?)<\/script>/.exec(html);
  assert.ok(moduleMatch, 'inline module script exists');
  const dir = mkdtempSync(join(tmpdir(), 'blood-aura-docs-'));
  try {
    const file = join(dir, 'docs-inline.mjs');
    writeFileSync(file, moduleMatch[1]);
    execFileSync(process.execPath, ['--check', file], { stdio: 'pipe' });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
