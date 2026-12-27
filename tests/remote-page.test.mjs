// Blood Aura — remote.html (Compute Puck LAN Companion Web Remote) test suite.
// Covers: HTML5 document structure, mobile PWA / social meta tags, stylesheet and
// asset wiring, Compute Puck remote mount contract, service worker registration,
// LAN security explainer content, QR/deep-link cheatsheet, accessible landmarks,
// and valid relative paths. Uses only node:test and node built-ins.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SITE = join(ROOT, 'site');
const html = readFileSync(join(SITE, 'remote.html'), 'utf8');

const stripComments = (source) => source.replace(/<!--[\s\S]*?-->/g, '');

// ═══════════════════════════════════════════════════════════════════════════
// 1. Document structure & mobile PWA meta tags
// ═══════════════════════════════════════════════════════════════════════════

test('remote.html is a valid HTML5 document with a mobile viewport', () => {
  assert.match(html, /^<!doctype html>/i);
  assert.match(html, /<html lang="en"/);
  assert.match(html, /<meta charset="utf-8"\s*\/?>/i);
  assert.match(html, /<meta name="viewport" content="width=device-width, initial-scale=1,\s*viewport-fit=cover"\s*\/?>/);
  assert.match(html, /<title>Blood Aura — Compute Puck LAN Companion Remote<\/title>/);
  assert.match(html, /<meta name="description" content="[^"]*Compute Puck[^"]*"/);
  assert.match(html, /<\/html>\s*$/i);

  const openBody = (html.match(/<body\b/g) || []).length;
  const closeBody = (html.match(/<\/body>/g) || []).length;
  const openHtml = (html.match(/<html\b/g) || []).length;
  const closeHtml = (html.match(/<\/html>/g) || []).length;
  assert.equal(openBody, 1);
  assert.equal(closeBody, 1);
  assert.equal(openHtml, 1);
  assert.equal(closeHtml, 1);
});

test('mobile PWA and installability meta tags are present', () => {
  assert.match(html, /<meta name="theme-color" content="#dc2626"\s*\/?>/);
  assert.match(html, /<meta name="apple-mobile-web-app-capable" content="yes"\s*\/?>/);
  assert.match(html, /<meta name="apple-mobile-web-app-status-bar-style" content="black-translucent"\s*\/?>/);
  assert.match(html, /<meta name="apple-mobile-web-app-title" content="Aura Remote"\s*\/?>/);
  assert.match(html, /<link rel="manifest" href="\.\/manifest\.webmanifest"\s*\/?>/);
  assert.match(html, /<link rel="icon" type="image\/svg\+xml" href="\.\/assets\/icon\.svg"\s*\/?>/);
  assert.match(html, /<link rel="apple-touch-icon" href="\.\/assets\/icon\.svg"\s*\/?>/);
  assert.match(html, /<meta name="color-scheme" content="dark"\s*\/?>/);
});

test('Open Graph and Twitter card metadata point at the remote page and OG card', () => {
  assert.match(html, /<meta property="og:type" content="website"\s*\/?>/);
  assert.match(html, /<meta property="og:title" content="[^"]*Compute Puck[^"]*"\s*\/?>/);
  assert.match(html, /<meta property="og:description" content="[^"]*PWA[^"]*"\s*\/?>/);
  assert.match(html, /<meta property="og:url" content="https:\/\/nearbycoder\.github\.io\/blood-aura\/remote\.html"\s*\/?>/);
  assert.match(html, /<meta property="og:image" content="https:\/\/nearbycoder\.github\.io\/blood-aura\/assets\/og-card\.svg"\s*\/?>/);
  assert.match(html, /<meta name="twitter:card" content="summary_large_image"\s*\/?>/);
  assert.match(html, /<meta name="twitter:image" content="[^"]*assets\/og-card\.svg"\s*\/?>/);
  assert.ok(html.includes('./assets/og-card.svg'), 'references local OG card asset');
});

// ═══════════════════════════════════════════════════════════════════════════
// 2. Stylesheets, scripts & Compute Puck mount wiring
// ═══════════════════════════════════════════════════════════════════════════

test('stylesheets are linked in architectural order', () => {
  for (const stylesheet of [
    './styles/tokens.css',
    './styles/base.css',
    './styles/labs-hub.css',
  ]) {
    assert.ok(html.includes(`href="${stylesheet}"`), `links ${stylesheet}`);
  }
  assert.ok(html.indexOf('./styles/tokens.css') < html.indexOf('./styles/base.css'));
  assert.ok(html.indexOf('./styles/base.css') < html.indexOf('./styles/labs-hub.css'));
});

test('mounts #puck-remote-mount through mountPuckCompanionWeb from puck-companion-web.js', () => {
  assert.match(html, /id="puck-remote-mount"/);
  assert.match(html, /import \{ mountPuckCompanionWeb \} from '\.\/js\/puck-companion-web\.js';/);
  assert.match(html, /mountPuckCompanionWeb\(\s*mountEl/);
  assert.ok(html.includes("getElementById('puck-remote-mount')"));
  assert.match(html, /<script type="module">/);
  assert.match(html, /demoLoopback:\s*true/);
  assert.match(html, /__puckRemoteHandle/);
});

test('connection status badge defaults to Demo Loopback and supports LAN Paired', () => {
  assert.match(html, /id="remote-connection-badge"/);
  assert.match(html, /role="status"/);
  assert.match(html, /aria-live="polite"/);
  assert.match(html, />Demo Loopback</);
  assert.ok(html.includes('LAN Paired'), 'supports LAN Paired status label');
  assert.match(html, /data-connection="demo"/);
});

test('registers ./sw.js service worker for offline home-screen installation', () => {
  assert.match(html, /'serviceWorker' in navigator/);
  assert.match(html, /navigator\.serviceWorker\.register\('\.\/sw\.js'/);
  assert.match(html, /scope:\s*'\.\/'/);
});

// ═══════════════════════════════════════════════════════════════════════════
// 3. LAN security explainer & beam cheatsheet
// ═══════════════════════════════════════════════════════════════════════════

test('LAN security explainer documents PIN, HMAC-SHA256, RFC-1918 guard and zero cloud relay', () => {
  const securityBlock = /<section class="remote-card" id="remote-security"[\s\S]*?<\/section>/.exec(html);
  assert.ok(securityBlock, 'security section exists');
  const text = securityBlock[0];

  assert.match(text, /6-digit/);
  assert.match(text, /90s/);
  assert.match(text, /90 seconds/);
  assert.match(text, /pairing PIN/i);
  assert.match(text, /HMAC-SHA256/);
  assert.match(text, /signed envelopes/i);
  assert.match(text, /RFC-1918/);
  assert.match(text, /LAN-only/i);
  assert.match(text, /10\.0\.0\.0\/8/);
  assert.match(text, /172\.16\.0\.0\/12/);
  assert.match(text, /192\.168\.0\.0\/16/);
  assert.match(text, /zero cloud relay/i);
  assert.match(text, /no telemetry|no broker/i);
});

test('QR / deep-link beam cheatsheet exposes bloodaura:// links and copy controls', () => {
  const beamBlock = /<section class="remote-card" id="remote-beam"[\s\S]*?<\/section>/.exec(html);
  assert.ok(beamBlock, 'beam section exists');
  const text = beamBlock[0];

  assert.match(text, /QR \/ Deep-Link Beam/i);
  assert.ok(text.includes('href="bloodaura://mode/imax"'));
  assert.ok(text.includes('href="bloodaura://world/aura-solar"'));
  assert.match(text, /data-copy-uri="bloodaura:\/\/mode\/imax"/);
  assert.match(text, /data-copy-uri="bloodaura:\/\/world\/aura-solar"/);
  assert.match(text, /data-beam-uri="bloodaura:\/\/mode\/imax"/);
  assert.match(text, /data-beam-uri="bloodaura:\/\/world\/aura-solar"/);
  assert.match(html, /navigator\.clipboard/);
});

// ═══════════════════════════════════════════════════════════════════════════
// 4. Accessible landmarks, navigation & relative paths
// ═══════════════════════════════════════════════════════════════════════════

test('uses accessible landmarks and skip link', () => {
  assert.match(html, /<a class="skip-link" href="#puck-remote-mount">/);
  assert.match(html, /<header class="remote-header">/);
  assert.match(html, /<nav class="remote-back" aria-label="[^"]+">/);
  assert.match(html, /<main class="remote-main" id="main">/);
  assert.match(html, /<footer class="remote-footer">/);
  for (const landmark of ['header', 'nav', 'main', 'footer']) {
    assert.match(html, new RegExp(`<${landmark}\\b`));
    assert.match(html, new RegExp(`</${landmark}>`));
  }
  assert.match(html, /<section class="remote-intro" aria-labelledby="remote-title">/);
  assert.match(html, /<h1 id="remote-title">/);
});

test('compact header and nav link back to index, arcade and docs', () => {
  const header = /<header class="remote-header">[\s\S]*?<\/header>/.exec(html);
  assert.ok(header);
  assert.ok(header[0].includes('href="./index.html"'));
  assert.ok(header[0].includes('src="./assets/icon.svg"'));

  const nav = /<nav class="remote-back"[\s\S]*?<\/nav>/.exec(html);
  assert.ok(nav);
  for (const target of ['./index.html', './arcade.html', './docs.html']) {
    assert.ok(nav[0].includes(`href="${target}"`), `nav links ${target}`);
  }
});

test('all local href/src references are valid relative paths that stay inside site/', () => {
  const source = stripComments(html);
  const attrRegex = /\b(?:href|src)="([^"]+)"/g;
  const localPaths = [];
  for (const match of source.matchAll(attrRegex)) {
    const value = match[1];
    if (value.startsWith('#')) continue;
    if (/^(?:https?:|mailto:|tel:|data:|bloodaura:)/i.test(value)) continue;
    localPaths.push(value);
  }
  assert.ok(localPaths.length > 0, 'has local references');

  for (const ref of localPaths) {
    assert.ok(ref.startsWith('./'), `local reference is explicitly relative: ${ref}`);
    assert.ok(!ref.startsWith('/'), `no root-absolute reference: ${ref}`);
    assert.ok(!ref.includes('../'), `does not escape site directory: ${ref}`);
    assert.ok(!ref.includes('..\\'), `does not escape with backslash: ${ref}`);
    assert.match(ref, /^\.\/[A-Za-z0-9._~!$&'()*+,;=:@%/-]+(?:[?#].*)?$/, `well-formed relative reference: ${ref}`);
    const resolved = resolve(SITE, ref.split(/[?#]/)[0]);
    assert.ok(resolved.startsWith(SITE + '/'), `reference stays within site/: ${ref}`);
  }

  // Core assets owned by this page or guaranteed to exist in the repo.
  for (const existing of ['./styles/tokens.css', './styles/base.css', './assets/icon.svg']) {
    assert.ok(localPaths.includes(existing), `references ${existing}`);
    assert.ok(existsSync(join(SITE, existing.slice(2))), `${existing} exists on disk`);
  }

  // Intended PWA companion references (relative, not root-absolute).
  for (const expected of [
    './manifest.webmanifest',
    './assets/og-card.svg',
    './styles/labs-hub.css',
    './js/puck-companion-web.js',
    './sw.js',
    './arcade.html',
    './docs.html',
  ]) {
    assert.ok(localPaths.includes(expected) || html.includes(`'${expected}'`), `declares ${expected}`);
  }
});

test('no external runtime script or stylesheet dependencies are required', () => {
  // Scripts must be local modules; only social/meta URLs may be absolute.
  const scriptSrcs = [...html.matchAll(/<script\b[^>]*\bsrc="([^"]+)"/g)].map((m) => m[1]);
  for (const src of scriptSrcs) {
    assert.ok(src.startsWith('./'), `script src is local relative: ${src}`);
  }
  const stylesheets = [...html.matchAll(/<link\b[^>]*rel="stylesheet"[^>]*href="([^"]+)"/g)].map((m) => m[1]);
  assert.ok(stylesheets.length >= 3);
  for (const href of stylesheets) {
    assert.ok(href.startsWith('./styles/'), `stylesheet is local: ${href}`);
  }
  assert.ok(!/fonts\.googleapis\.com/.test(html), 'does not depend on Google Fonts');
});
