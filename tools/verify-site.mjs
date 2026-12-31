#!/usr/bin/env node
// Blood Aura — static site verifier.
// Checks local assets/links, HTML ↔ JS wiring, CSS url() references, JS syntax,
// the bundled protocol copy, all 24 spatial commands and the 5 spatial modes.
//
//   node tools/verify-site.mjs
//
// Also exported for tests: verifySite() -> { ok, checks, errors, stats }

import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { Script } from 'node:vm';
import { BLOOD_VERSION } from './blood-workspace.mjs';

export const REPO_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));

// Keep the VM modules flag local to one parser process and check the same
// sources that were inspected for imports and DOM references.
export function clientSyntaxErrors(sources) {
  const parser = fileURLToPath(new URL('./parse-client-modules.mjs', import.meta.url));
  const result = spawnSync(process.execPath, ['--experimental-vm-modules', parser], {
    input: JSON.stringify(sources),
    encoding: 'utf8',
  });
  if (result.status !== 0) {
    const reason = result.error?.message || result.stderr?.trim() || result.signal || result.status;
    return [`Client module parser failed: ${reason}`];
  }
  return JSON.parse(result.stdout);
}

export const REQUIRED_FILES = [
  'index.html',
  '.nojekyll',
  'assets/icon.svg',
  'assets/aura_commands.json',
  'styles/tokens.css',
  'styles/base.css',
  'styles/site.css',
  'styles/simulator.css',
  'js/protocol-data.js',
  'js/world.js',
  'js/voice-parser.js',
  'js/renderer.js',
  'js/simulator.js',
  'js/voice-console.js',
  'js/site.js',
];

export const REQUIRED_IDS = [
  'playground', 'aura', 'voice', 'blood-xr', 'open-source', 'top',
  'site-nav', 'nav-toggle', 'nav-links',
  'hero-canvas', 'hero-status',
  'sim-shell', 'sim-stage', 'sim-canvas', 'hud-mode-label', 'hud-layout-label', 'hud-refresh', 'hud-dim',
  'hud-brightness', 'hud-panels', 'hud-fps', 'hud-focus', 'hud-toast', 'hud-backend', 'btn-load-xr', 'btn-load-xr-label',
  'gaming-hud', 'gaming-fps', 'gaming-hz', 'gaming-latency', 'gaming-panel-count',
  'sim-captions', 'caption-speaker', 'caption-text', 'radial-menu',
  'mode-buttons', 'dim-slider', 'dim-output', 'dim-label', 'hz-buttons', 'theme-buttons',
  'dock', 'spawn-toggle', 'app-drawer', 'app-drawer-body', 'app-drawer-close', 'gesture-bar',
  'panel-inspector', 'insp-title', 'insp-meta', 'insp-width', 'insp-width-out', 'insp-curve', 'insp-curve-out',
  'insp-depth', 'insp-depth-out', 'insp-focus', 'insp-pin', 'insp-close', 'insp-park',
  'voice-console', 'voice-orb', 'voice-wave', 'voice-prompts', 'voice-form', 'voice-input', 'voice-send',
  'voice-heard', 'voice-reply', 'voice-payload', 'voice-copy', 'voice-audio-toggle', 'voice-latency', 'voice-speaker',
  'voice-clone', 'voice-clone-name', 'voice-clone-bar', 'voice-clone-status', 'voice-status', 'voice-state',
  'optics-demo', 'optics-caption', 'optics-mode-label',
  'voice-langs', 'voice-grid', 'voice-matrix-status', 'clone-demo-btn',
];

export const KEY_MARKERS = [
  '70° FOV', '1920×1200', '1050 nits', '120 Hz', 'X1S', '48 TOPS', '4,455 mAh', '26-joint',
  'Bose', 'USB-C DP Alt Mode', 'NeuTTS Mini 1', '47 ms', '24 spatial tools', 'OpenAI Subscription',
  'Blood XR', '5-level electrochromic', '22 built-in', '9 languages', '5–8 seconds', 'MIT',
  'blood-aura.wasm', 'additive', 'Switch to IMAX Cinema and dim lenses to 5',
  'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit', '360 carousel ring', 'Prism Cyan',
];

export const REQUIRED_WORLDS = [
  'blood-hunt', 'veinshot', 'mechanic-vr', 'bloodmart', 'hold-my-beer', 'interior-designer-vr', 'velour-hair-studio',
];

const read = (file) => readFileSync(file, 'utf8');
const isFile = (file) => existsSync(file) && statSync(file).isFile();
const isExternal = (ref) => /^(?:[a-z][a-z0-9+.-]*:|\/\/)/i.test(ref);

/**
 * @param {{root?: string, siteDir?: string, quiet?: boolean, log?: (line: string) => void}} [options]
 */
export async function verifySite(options = {}) {
  const root = resolve(options.root || REPO_ROOT);
  const siteDir = resolve(options.siteDir || join(root, 'site'));
  const log = options.log || ((line) => console.log(line));
  const checks = [];
  const stats = { localRefs: 0, optionalXrRefs: 0, cssRefs: 0, jsImports: 0, commands: 0, modes: 0, voices: 0, languages: 0, worlds: 0, jsFiles: 0, wasmBinaries: 0, htmlPages: 0 };

  const record = (ok, label, detail = '') => {
    checks.push({ ok: Boolean(ok), label, detail });
    if (!options.quiet) log(`${ok ? '  ✓' : '  ✗'} ${label}${detail ? ` — ${detail}` : ''}`);
    return Boolean(ok);
  };
  const heading = (text) => {
    if (!options.quiet) log(`\n${text}`);
  };

  // ── 1. Required files ─────────────────────────────────────────────────────
  heading('Required files');
  for (const rel of REQUIRED_FILES) {
    const file = join(siteDir, rel);
    const exists = isFile(file);
    const size = exists ? statSync(file).size : 0;
    const emptyOk = rel === '.nojekyll';
    const ok = exists && (emptyOk ? size === 0 : size > 0);
    record(ok, `site/${rel}`, exists ? (emptyOk ? 'empty Jekyll bypass marker' : `${size} bytes`) : 'missing');
  }

  // Brand icon copy
  const canonicalIcon = join(root, 'assets', 'icon.svg');
  if (isFile(canonicalIcon)) {
    const same = read(canonicalIcon) === read(join(siteDir, 'assets', 'icon.svg'));
    record(same, 'site/assets/icon.svg matches assets/icon.svg brand mark');
  } else {
    record(false, 'assets/icon.svg source missing');
  }

  // ── 2. Protocol bundle ────────────────────────────────────────────────────
  heading('Shared protocol');
  const canonicalProtocolPath = join(root, 'shared', 'protocol', 'aura_commands.json');
  const bundledProtocolPath = join(siteDir, 'assets', 'aura_commands.json');
  let protocol = null;
  let bundledProtocol = null;
  try {
    bundledProtocol = JSON.parse(read(bundledProtocolPath));
    record(true, 'site/assets/aura_commands.json parses as JSON');
  } catch (error) {
    record(false, 'site/assets/aura_commands.json parses as JSON', error.message);
  }
  if (isFile(canonicalProtocolPath) && bundledProtocol) {
    try {
      protocol = JSON.parse(read(canonicalProtocolPath));
      const same = JSON.stringify(protocol) === JSON.stringify(bundledProtocol);
      record(same, 'site/assets/aura_commands.json is an exact copy of shared/protocol/aura_commands.json');
    } catch (error) {
      record(false, 'shared/protocol/aura_commands.json parses as JSON', error.message);
    }
  } else {
    protocol = bundledProtocol;
  }
  if (!protocol) {
    record(false, 'Protocol JSON available for command checks');
    return finish(checks, stats, options);
  }
  stats.commands = protocol.commands.length;
  stats.modes = protocol.modes.length;
  record(protocol.project === 'Blood Aura' && protocol.schemaVersion === '1.0.0', `Protocol schema ${protocol.project} v${protocol.schemaVersion}`);
  record(protocol.commands.length === 24 && new Set(protocol.commands.map((c) => c.name)).size === 24, `Protocol declares ${protocol.commands.length} unique commands`);
  record(protocol.modes.length === 5, `Protocol declares ${protocol.modes.length} spatial modes`);

  // ── 3. client data module vs protocol ─────────────────────────────────────
  heading('Client protocol mirror (site/js/protocol-data.js)');
  let data = null;
  try {
    data = await import(`${pathToFileURL(join(siteDir, 'js', 'protocol-data.js')).href}?verify=${Date.now()}`);
  } catch (error) {
    record(false, 'site/js/protocol-data.js imports cleanly', error.message);
  }
  if (data) {
    record(true, 'site/js/protocol-data.js imports cleanly');
    const modesMatch =
      data.MODES.length === protocol.modes.length &&
      protocol.modes.every((mode, index) => {
        const local = data.MODES[index];
        return (
          local &&
          local.id === mode.id &&
          local.label === mode.label &&
          local.defaultDimming === mode.defaultDimming &&
          local.targetRefreshHz === mode.targetRefreshHz &&
          local.curvatureDeg === mode.curvatureDeg
        );
      });
    record(modesMatch, 'All 5 modes (id, label, dimming, refresh, curvature) match protocol JSON');

    const commandNames = data.COMMAND_NAMES || [];
    record(
      commandNames.length === 24 && protocol.commands.every((cmd, index) => commandNames[index] === cmd.name),
      'All 24 command names match protocol order',
    );
    const categoriesMatch = protocol.commands.every((cmd) => data.COMMAND_BY_NAME?.[cmd.name]?.category === cmd.category);
    record(categoriesMatch, 'All 24 command categories match protocol JSON');

    const themeEnum = protocol.commands.find((cmd) => cmd.name === 'customize_theme')?.parameters?.properties?.preset?.enum || [];
    record(themeEnum.length === 5 && themeEnum.every((preset) => data.THEMES?.[preset]), 'All 5 theme presets implement the customize_theme enum');

    stats.voices = data.VOICES?.length || 0;
    stats.languages = data.LANGUAGES?.length || 0;
    const voiceIds = new Set((data.VOICES || []).map((voice) => voice.id));
    record(stats.voices === 22 && voiceIds.size === 22, `NeuTTS Mini 1 voice matrix exposes ${stats.voices} unique built-in voices`);
    record(stats.languages === 9, `Language matrix exposes ${stats.languages} languages`);
    record(
      (data.VOICES || []).every((voice) => (data.LOCALES || []).includes(voice.locale)) &&
        (data.LOCALES || []).length === 10 &&
        (data.VOICES || []).every((voice) => data.LANGUAGES.some((language) => language.locales.includes(voice.locale))),
      'Every voice locale maps to a language and the 10 protocol locales are covered',
    );
    const worlds = data.BLOOD_XR_WORLDS || [];
    stats.worlds = REQUIRED_WORLDS.filter((id) => worlds.some((world) => world.id === id && world.appId && data.APPS.some((app) => app.id === world.appId && app.kind === 'blood_xr_world'))).length;
    record(stats.worlds === REQUIRED_WORLDS.length, `All ${REQUIRED_WORLDS.length} simulator demos have app and launch metadata`);
    record((data.APPS || []).length >= 16 && new Set((data.APPS || []).map((app) => app.id)).size === data.APPS.length, `App catalog exposes ${data.APPS?.length || 0} unique spawnable apps`);
    record((data.VOICE_PROMPTS || []).length >= 4, `${data.VOICE_PROMPTS?.length || 0} demo voice prompts available`);
  }

  // ── 4. HTML integrity ────────────────────────────────────────────────────
  heading('HTML integrity & local references');
  const htmlPath = join(siteDir, 'index.html');
  const html = read(htmlPath);
  const idMatches = [...html.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]);
  const ids = new Set(idMatches);
  const duplicates = idMatches.filter((id, index) => idMatches.indexOf(id) !== index);
  record(duplicates.length === 0 && idMatches.length > 0, `All ${idMatches.length} HTML ids are unique`, duplicates.length ? `duplicates: ${[...new Set(duplicates)].join(', ')}` : '');

  const missingIds = REQUIRED_IDS.filter((id) => !ids.has(id));
  record(missingIds.length === 0, `All ${REQUIRED_IDS.length} simulator/voice/nav DOM hooks exist`, missingIds.length ? `missing: ${missingIds.join(', ')}` : '');

  // Local href/src references.
  const brokenRefs = [];
  const anchorRefs = [...html.matchAll(/\shref\s*=\s*["'](#[^"']*)["']/g)].map((match) => match[1]);
  const brokenAnchors = [...new Set(anchorRefs.filter((href) => href.length > 1 && !ids.has(href.slice(1))))];
  record(brokenAnchors.length === 0, `All ${anchorRefs.length} in-page anchor links resolve`, brokenAnchors.length ? `missing: ${brokenAnchors.join(', ')}` : '');

  for (const match of html.matchAll(/\s(?:href|src)\s*=\s*["']([^"']+)["']/g)) {
    const ref = match[1];
    if (!ref || ref.startsWith('#') || isExternal(ref)) continue;
    const clean = ref.split('#')[0].split('?')[0];
    if (!clean) continue;
    const rel = clean.replace(/^\.\//, '').replace(/^\/+/, '');
    const target = resolve(siteDir, rel);
    if (!target.startsWith(siteDir)) {
      brokenRefs.push(`${ref} (escapes site root)`);
      continue;
    }
    stats.localRefs += 1;
    if (rel.startsWith('xr/')) {
      // site/xr is produced by tools/build-xr.mjs and is optional for the static preview.
      if (!isFile(target)) stats.optionalXrRefs += 1;
      continue;
    }
    if (!isFile(target)) brokenRefs.push(ref);
  }
  record(brokenRefs.length === 0, `${stats.localRefs - stats.optionalXrRefs} local asset references resolve on disk`, brokenRefs.length ? `broken: ${brokenRefs.join(', ')}` : stats.optionalXrRefs ? `${stats.optionalXrRefs} optional site/xr artifact(s) not built yet` : '');

  const hasIconLink = /rel="icon"[^>]*href="\.\/assets\/icon\.svg"|href="\.\/assets\/icon\.svg"[^>]*rel="icon"/.test(html);
  record(hasIconLink, 'Favicon uses ./assets/icon.svg');
  const brandImages = (html.match(/src="\.\/assets\/icon\.svg"/g) || []).length;
  record(brandImages >= 2, `Brand mark ./assets/icon.svg used in nav and footer (${brandImages} images)`);

  // DOM ids requested by client scripts must exist in HTML.
  const jsDir = join(siteDir, 'js');
  const jsFiles = readdirSync(jsDir).filter((file) => file.endsWith('.js')).sort();
  stats.jsFiles = jsFiles.length;
  const jsSources = Object.fromEntries(jsFiles.map((file) => [file, read(join(jsDir, file))]));
  const requestedIds = new Set();
  for (const [file, source] of Object.entries(jsSources)) {
    for (const match of source.matchAll(/\$\(\s*['"]([\w-]+)['"]\s*\)/g)) requestedIds.add(`${match[1]}`);
    for (const match of source.matchAll(/getElementById\(\s*['"]([\w-]+)['"]\s*\)/g)) requestedIds.add(`${match[1]}`);
  }
  const orphanIds = [...requestedIds].filter((id) => !ids.has(id));
  record(orphanIds.length === 0, `All ${requestedIds.size} DOM ids requested by scripts exist in index.html`, orphanIds.length ? `missing: ${orphanIds.join(', ')}` : '');

  // Key content markers.
  const lowerHtml = html.toLowerCase();
  const missingMarkers = KEY_MARKERS.filter((marker) => !lowerHtml.includes(marker.toLowerCase()));
  record(missingMarkers.length === 0, `All ${KEY_MARKERS.length} required spec/protocol content markers present`, missingMarkers.length ? `missing: ${missingMarkers.join(' | ')}` : '');

  // JSON-LD validity.
  const ldMatch = /<script\s+type="application\/ld\+json">([\s\S]*?)<\/script>/.exec(html);
  if (ldMatch) {
    let ldOk = false;
    let ldDetail = '';
    try {
      const ld = JSON.parse(ldMatch[1]);
      ldOk = ld['@type'] === 'SoftwareApplication' && /blood-aura/i.test(ld.codeRepository || '');
      ldDetail = ldOk ? ld.name : 'unexpected JSON-LD shape';
    } catch (error) {
      ldDetail = error.message;
    }
    record(ldOk, 'JSON-LD SoftwareApplication metadata is valid JSON', ldOk ? '' : ldDetail);
  } else {
    record(false, 'JSON-LD SoftwareApplication metadata present');
  }

  // ── 5. CSS references ────────────────────────────────────────────────────
  heading('Stylesheets');
  const stylesDir = join(siteDir, 'styles');
  const cssFiles = readdirSync(stylesDir).filter((file) => file.endsWith('.css')).sort();
  const brokenCss = [];
  for (const file of cssFiles) {
    const source = read(join(stylesDir, file));
    for (const match of source.matchAll(/url\(\s*(['"]?)([^'")]+)\1\s*\)/g)) {
      const ref = match[2].trim();
      if (!ref || ref.startsWith('#') || isExternal(ref) || ref.startsWith('data:')) continue;
      stats.cssRefs += 1;
      const clean = ref.split('#')[0].split('?')[0];
      if (!isFile(resolve(stylesDir, clean))) brokenCss.push(`${file}: ${ref}`);
    }
  }
  record(brokenCss.length === 0, `${cssFiles.length} stylesheets · ${stats.cssRefs} local url() references resolve`, brokenCss.length ? `broken: ${brokenCss.join(', ')}` : '');
  for (const file of cssFiles) record(statSync(join(stylesDir, file)).size > 200, `site/styles/${file} populated`, `${statSync(join(stylesDir, file)).size} bytes`);

  // ── 6. Client JS modules ─────────────────────────────────────────────────
  heading('Client JavaScript modules');
  const brokenImports = [];
  for (const [file, source] of Object.entries(jsSources)) {
    for (const match of source.matchAll(/\b(?:from|import)\s*\(?\s*['"](\.[^'"]+)['"]\s*\)?/g)) {
      stats.jsImports += 1;
      const target = resolve(jsDir, match[1].split('?')[0]);
      if (!isFile(target)) brokenImports.push(`${file} → ${match[1]}`);
    }
  }
  record(brokenImports.length === 0, `${stats.jsFiles} JS modules · ${stats.jsImports} relative imports resolve`, brokenImports.length ? `broken: ${brokenImports.join(', ')}` : '');

  const failedSyntax = clientSyntaxErrors(jsSources);
  record(failedSyntax.length === 0, `All ${jsFiles.length} client scripts parse as ES modules`, failedSyntax.join(' ; '));

  // ── 7. Protocol command coverage ─────────────────────────────────────────
  heading('Protocol coverage (24 commands · 5 modes)');
  const allJs = Object.values(jsSources).join('\n');
  const protocolDataSrc = jsSources['protocol-data.js'] || '';
  const worldSrc = jsSources['world.js'] || '';
  const parserSrc = jsSources['voice-parser.js'] || '';
  const notInData = [];
  const notInWorld = [];
  const notInParser = [];
  for (const command of protocol.commands) {
    const name = command.name;
    if (!protocolDataSrc.includes(`name: '${name}'`) && !protocolDataSrc.includes(`"${name}"`)) notInData.push(name);
    if (!worldSrc.includes(`_cmd_${name}(`)) notInWorld.push(name);
    if (!parserSrc.includes(name)) notInParser.push(name);
    if (!allJs.includes(name)) notInData.push(name);
  }
  record(notInData.length === 0, 'All 24 protocol commands listed in client protocol-data.js', notInData.join(', '));
  record(notInWorld.length === 0, 'All 24 protocol commands implemented in world.js (_cmd_*)', notInWorld.join(', '));
  record(notInParser.length === 0, 'All 24 protocol commands referenced by voice-parser.js / client', notInParser.join(', '));

  const modeIssues = [];
  for (const mode of protocol.modes) {
    const dataHit = protocolDataSrc.includes(`id: '${mode.id}'`);
    const worldHit = worldSrc.includes(`${mode.id}:`) || worldSrc.includes(`'${mode.id}'`);
    const htmlHits = (html.match(new RegExp(`data-mode="${mode.id}"`, 'g')) || []).length;
    if (!dataHit || !worldHit || htmlHits < 2) modeIssues.push(`${mode.id} (data:${dataHit ? 'yes' : 'no'} world:${worldHit ? 'yes' : 'no'} html:${htmlHits})`);
  }
  record(modeIssues.length === 0, 'All 5 modes wired in protocol-data.js, world.js presets and simulator buttons', modeIssues.join(', '));

  // Native XR handshake strings
  const xrWasmRef = (html + allJs).includes('xr/blood-aura.wasm');
  record(xrWasmRef, 'The web player references the Blood Aura stage module');
  record(allJs.includes("isSessionSupported('immersive-vr')"), 'The web player checks WebXR immersive-vr support');
  record(allJs.includes('WebAssembly.validate'), 'The site validates WebAssembly modules before use');
  record(/speechSynthesis/.test(allJs), 'Optional Audio On mode uses local browser speech synthesis as a NeuTTS preview');

  // ── 8. Multi-page PWA & 12-world WASM fleet ─────────────────────────────
  heading('Multi-Page PWA & 12-World WASM Fleet');

  const WASM_MAGIC = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
  const REQUIRED_WASM = [
    'blood-aura.wasm',
    'aura-pulse.wasm',
    'aura-cinema.wasm',
    'aura-zen.wasm',
    'aura-solar.wasm',
    'aura-beats.wasm',
    'aura-whiteboard.wasm',
    'aura-tabletop.wasm',
    'aura-cyberdeck.wasm',
    'aura-earth.wasm',
    'aura-synth.wasm',
    'aura-studio3d.wasm',
  ];
  const xrDir = join(siteDir, 'xr');
  const wasmIssues = [];
  for (const file of REQUIRED_WASM) {
    const target = join(xrDir, file);
    if (!isFile(target)) {
      wasmIssues.push(`${file}: missing`);
      continue;
    }
    const header = readFileSync(target).subarray(0, 8);
    if (header.length === 8 && header.equals(WASM_MAGIC)) {
      stats.wasmBinaries += 1;
    } else {
      wasmIssues.push(`${file}: invalid \\0asm header`);
    }
  }
  record(stats.wasmBinaries === REQUIRED_WASM.length && wasmIssues.length === 0, `All ${REQUIRED_WASM.length} compiled Blood ${BLOOD_VERSION} WASM binaries exist with valid \\0asm headers`, wasmIssues.join(' ; '));

  // Demo reel & manifest media bundle
  const mediaDir = join(siteDir, 'media');
  const reelPath = join(mediaDir, 'blood-aura-demo-reel.mp4');
  if (!isFile(reelPath)) {
    record(false, 'site/media/blood-aura-demo-reel.mp4 exists with valid MP4 ftyp header', 'file missing');
  } else {
    const reel = readFileSync(reelPath);
    const ftypOk =
      reel.length >= 16 &&
      reel.readUInt32BE(0) >= 8 &&
      reel.readUInt32BE(0) <= reel.length &&
      reel.subarray(4, 8).toString('latin1') === 'ftyp';
    record(ftypOk, 'site/media/blood-aura-demo-reel.mp4 exists with valid MP4 ftyp header', ftypOk ? `${reel.length} bytes` : 'invalid MP4 container header');
  }

  const manifestPath = join(mediaDir, 'demo-manifest.json');
  if (!isFile(manifestPath)) {
    record(false, 'site/media/demo-manifest.json parses as JSON', 'file missing');
  } else {
    try {
      const manifest = JSON.parse(read(manifestPath));
      const manifestOk =
        manifest &&
        typeof manifest === 'object' &&
        Array.isArray(manifest.clips) &&
        manifest.clips.length > 0 &&
        manifest.masterReel &&
        typeof manifest.masterReel === 'object';
      record(manifestOk, 'site/media/demo-manifest.json parses as JSON', manifestOk ? `${manifest.clips.length} clips · schema v${manifest.schemaVersion ?? '?'}` : 'unexpected manifest shape');
    } catch (error) {
      record(false, 'site/media/demo-manifest.json parses as JSON', error.message);
    }
  }

  const pwaDeliverables = [
    'arcade.html',
    'docs.html',
    'remote.html',
    'manifest.webmanifest',
    'sw.js',
    'robots.txt',
    'sitemap.xml',
    'assets/og-card.svg',
    'assets/site-stats.json',
    'styles/labs-hub.css',
  ];
  const missingPwa = [];
  for (const rel of pwaDeliverables) {
    const target = join(siteDir, rel);
    if (!isFile(target) || statSync(target).size === 0) missingPwa.push(rel);
  }
  record(missingPwa.length === 0, `All ${pwaDeliverables.length} multi-page PWA deliverables exist`, missingPwa.length ? `missing/empty: ${missingPwa.join(', ')}` : '');

  const rootEntries = readdirSync(siteDir);
  stats.htmlPages = rootEntries.filter((entry) => entry.endsWith('.html') && isFile(join(siteDir, entry))).length;
  record(stats.htmlPages >= 4, `Site exposes ${stats.htmlPages} HTML pages`, stats.htmlPages < 4 ? 'expected index, arcade, docs, remote' : '');

  for (const rel of ['manifest.webmanifest', 'assets/site-stats.json']) {
    const target = join(siteDir, rel);
    if (!isFile(target)) {
      record(false, `site/${rel} parses as JSON`, 'file missing');
      continue;
    }
    try {
      JSON.parse(read(target));
      record(true, `site/${rel} parses as JSON`);
    } catch (error) {
      record(false, `site/${rel} parses as JSON`, error.message);
    }
  }

  const swPath = join(siteDir, 'sw.js');
  const swLabel = 'site/sw.js parses as a classic script';
  try {
    // Match serviceWorker.register('./sw.js') with its default worker type.
    new Script(read(swPath), { filename: swPath });
    record(true, swLabel);
  } catch (error) {
    record(false, swLabel, error.message);
  }

  return finish(checks, stats, options);
}

function finish(checks, stats, options) {
  const errors = checks.filter((check) => !check.ok);
  const ok = errors.length === 0;
  if (!options.quiet) {
    console.log('');
    if (ok) {
      console.log(`✓ Blood Aura site verified — ${checks.length} checks passed.`);
      console.log(`  ${stats.localRefs} local references · ${stats.cssRefs} CSS assets · ${stats.jsImports} JS imports · ${stats.commands} commands · ${stats.modes} modes · ${stats.voices} voices · ${stats.languages} languages · ${stats.worlds}/${REQUIRED_WORLDS.length} simulator demos · ${stats.wasmBinaries} compiled Blood XR worlds.`);
      if (stats.optionalXrRefs) console.log(`  Note: ${stats.optionalXrRefs} optional site/xr artifact(s) not built yet (run: npm run build:xr).`);
    } else {
      console.log(`✗ Blood Aura site verification failed — ${errors.length} of ${checks.length} checks failed:`);
      for (const error of errors) console.log(`  ✗ ${error.label}${error.detail ? ` — ${error.detail}` : ''}`);
    }
  }
  return { ok, checks, errors, stats, total: checks.length };
}

const invokedPath = process.argv[1] ? resolve(process.argv[1]) : '';
if (invokedPath && invokedPath === fileURLToPath(import.meta.url)) {
  verifySite().then(
    (result) => {
      if (!result.ok) process.exitCode = 1;
    },
    (error) => {
      console.error(error);
      process.exitCode = 1;
    },
  );
}
