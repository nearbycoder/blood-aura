import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const __dirname = dirname(fileURLToPath(import.meta.url));
const root = join(__dirname, '..');
const read = (rel) => readFileSync(join(root, rel), 'utf8');

const OG_CARD = 'site/assets/og-card.svg';
const ROBOTS = 'site/robots.txt';
const SITEMAP = 'site/sitemap.xml';
const BASE = 'https://nearbycoder.github.io/blood-aura/';

function assertBalancedXmlTags(xml, label) {
  const cleaned = xml
    .replace(/<\?[\s\S]*?\?>/g, '')
    .replace(/<!--[\s\S]*?-->/g, '');
  const tagRe = /<(\/?)([A-Za-z_][\w:.-]*)((?:\s+[^<>]*?)?)(\/?)>/g;
  const stack = [];
  let match;
  while ((match = tagRe.exec(cleaned))) {
    const [, closing, name, , selfClosing] = match;
    if (selfClosing === '/') {
      assert.ok(!closing, `${label}: self-closing tag cannot be closing (${name})`);
      continue;
    }
    if (closing === '/') {
      const open = stack.pop();
      assert.equal(open, name, `${label}: mismatched closing </${name}> (expected </${open}>)`);
    } else {
      stack.push(name);
    }
  }
  assert.deepEqual(stack, [], `${label}: unclosed tags remaining`);
}

function extractSvgText(svg) {
  return [...svg.matchAll(/<text\b[^>]*>([\s\S]*?)<\/text>/g)]
    .map((m) => m[1].replace(/<[^>]+>/g, ''))
    .join('\n');
}

test('og-card.svg exists and is a self-contained 1200x630 SVG', () => {
  const svg = read(OG_CARD);
  assert.match(svg, /^\s*<svg\b/, 'starts with an <svg> root');
  assert.match(svg, /viewBox="0 0 1200 630"/, 'has exact 1200x630 viewBox');
  assert.match(svg, /xmlns="http:\/\/www\.w3\.org\/2000\/svg"/, 'declares SVG namespace');
  assert.doesNotMatch(svg, /<script\b/i, 'contains no scripts');
  assert.doesNotMatch(svg, /\bon[a-z]+\s*=/i, 'contains no inline event handlers');

  // Only the SVG namespace declaration may contain a URL; no external fetches.
  const withoutXmlns = svg.replace(/\sxmlns(?::[a-z]+)?="[^"]*"/gi, '');
  assert.doesNotMatch(withoutXmlns, /https?:\/\//i, 'contains zero external URLs');
  assert.doesNotMatch(withoutXmlns, /(?:xlink:)?href\s*=/i, 'contains no external references');
  assert.doesNotMatch(withoutXmlns, /<image\b/i, 'contains no embedded or external images');
  assert.doesNotMatch(withoutXmlns, /@import|url\(\s*['"]?https?:/i, 'contains no external font/CSS fetches');
  assert.doesNotMatch(withoutXmlns, /<foreignObject\b/i, 'contains no foreignObject HTML');
});

test('og-card.svg has valid balanced XML tags', () => {
  const svg = read(OG_CARD);
  assertBalancedXmlTags(svg, 'og-card.svg');
  assert.match(svg, /<\/svg>\s*$/, 'closes the root svg element');
});

test('og-card.svg contains Blood Aura branding and spec pills', () => {
  const svg = read(OG_CARD);
  const text = extractSvgText(svg);
  for (const needle of [
    'BLOOD AURA',
    'Open-Source Android XR Spatial OS for XREAL Aura',
    '70° FOV · 120Hz Micro-OLED',
    'NeuTTS Mini 1 · 47ms Voice',
    '12 Blood 0.0.28 WASM Worlds',
    'MIT License',
  ]) {
    assert.ok(text.includes(needle), `og-card.svg text includes: ${needle}`);
  }
  assert.match(svg, /#04060b/i, 'uses the obsidian #04060b background');
  assert.match(svg, /fill="url\(#bg\)"/, 'renders the obsidian gradient backdrop');
});

test('robots.txt allows crawling and points at the canonical sitemap', () => {
  const robots = read(ROBOTS);
  assert.match(robots, /^User-agent:\s*\*\s*$/m, 'has User-agent: *');
  assert.match(robots, /^Allow:\s*\/\s*$/m, 'has Allow: /');
  assert.match(robots, /^Sitemap:\s*https:\/\/nearbycoder\.github\.io\/blood-aura\/sitemap\.xml\s*$/m,
    'references the exact sitemap URL');
  assert.doesNotMatch(robots, /^Disallow:\s*\/\s*$/m, 'does not block crawling');
});

test('sitemap.xml is valid XML with all canonical HTTPS URLs', () => {
  const xml = read(SITEMAP);
  assert.match(xml, /^<\?xml version="1\.0" encoding="UTF-8"\?>/, 'has XML declaration');
  assert.match(xml, /<urlset\s+xmlns="http:\/\/www\.sitemaps\.org\/schemas\/sitemap\/0\.9">/, 'uses sitemap 0.9 namespace');
  assertBalancedXmlTags(xml, 'sitemap.xml');

  const urls = [...xml.matchAll(/<url>([\s\S]*?)<\/url>/g)].map((m) => m[1]);
  const locs = urls.map((block) => {
    const loc = block.match(/<loc>([^<]+)<\/loc>/);
    assert.ok(loc, 'every <url> has a <loc>');
    return loc[1].trim();
  });

  const expected = [
    `${BASE}`,
    `${BASE}arcade.html`,
    `${BASE}docs.html`,
    `${BASE}remote.html`,
  ];
  assert.equal(locs.length, expected.length, 'lists exactly 4 URLs');
  assert.deepEqual(new Set(locs), new Set(expected), 'lists all 4 canonical URLs');

  for (const block of urls) {
    assert.match(block, /<changefreq>(always|hourly|daily|weekly|monthly|yearly|never)<\/changefreq>/, 'has valid changefreq');
    const priority = block.match(/<priority>([^<]+)<\/priority>/);
    assert.ok(priority, 'has priority');
    const value = Number(priority[1]);
    assert.ok(value >= 0 && value <= 1, 'priority is within 0.0-1.0');
  }

  for (const loc of locs) {
    assert.ok(loc.startsWith(BASE), `URL under canonical base: ${loc}`);
    assert.ok(loc.startsWith('https://'), `HTTPS URL: ${loc}`);
  }
  assert.doesNotMatch(xml, /<loc>http:\/\//, 'no insecure http locations');
});
