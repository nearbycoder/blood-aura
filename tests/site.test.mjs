// Blood Aura — Workstream D site & live simulator test suite.
// Covers: HTML structure, local asset integrity, JS syntax, protocol mirror,
// all 24 spatial commands, all 5 modes, the natural-language voice parser,
// verify-site and the zero-dependency preview server.

import test from 'node:test';
import assert from 'node:assert/strict';
import { cpSync, existsSync, mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { SpatialWorld } from '../site/js/world.js';
import { parseVoicePrompt, buildAssistantReply, normalizePrompt, findAppMentions } from '../site/js/voice-parser.js';
import {
  PROTOCOL_VERSION,
  MODES,
  MODE_BY_ID,
  COMMANDS,
  COMMAND_NAMES,
  THEMES,
  THEME_LIST,
  VOICES,
  VOICE_BY_ID,
  LANGUAGES,
  LOCALES,
  APPS,
  APP_BY_ID,
  BLOOD_XR_WORLDS,
  WORLD_BY_ID,
  ARRANGE_LAYOUTS,
  VOICE_PROMPTS,
  voiceLanguage,
  voicesForLanguage,
  resolveLocaleCode,
  resolveVoiceId,
} from '../site/js/protocol-data.js';
import { clientSyntaxErrors, verifySite, REQUIRED_FILES, REQUIRED_IDS, KEY_MARKERS } from '../tools/verify-site.mjs';
import { BLOODXR_ARCADE_WORLDS } from '../site/js/bloodxr-arcade.js';
import { HERO_MODES, applyHeroMode } from '../site/js/home.js';
import { createStaticServer } from '../tools/serve-site.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SITE = join(ROOT, 'site');
const html = readFileSync(join(SITE, 'index.html'), 'utf8');
const protocol = JSON.parse(readFileSync(join(ROOT, 'shared', 'protocol', 'aura_commands.json'), 'utf8'));
const packageJson = JSON.parse(readFileSync(join(ROOT, 'package.json'), 'utf8'));
const readSite = (rel) => readFileSync(join(SITE, rel), 'utf8');

const DEMO_PROMPTS = [
  'Switch to IMAX Cinema and dim lenses to 5',
  'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit',
  'Arrange all apps in a 360 carousel ring',
  'Switch voice to Amelia and change theme to Prism Cyan',
  'Launch Blood Hunt world and make the scene a crimson nebula',
  'Save this workspace as Cinema Night, then recenter my space',
];

const namesOf = (calls) => calls.map((call) => call.name);
const callFor = (calls, name) => calls.find((call) => call.name === name);

function fresh(options = {}) {
  return new SpatialWorld(options);
}

function runPrompt(world, text) {
  const { toolCalls } = parseVoicePrompt(text);
  const results = toolCalls.map((call) => world.execute(call.name, call.arguments, { source: 'voice' }));
  return { toolCalls, results };
}

// ═══════════════════════════════════════════════════════════════════════════
// 1. HTML structure & content
// ═══════════════════════════════════════════════════════════════════════════

test('index.html declares a complete, crawlable document head', () => {
  assert.match(html, /^<!doctype html>/i);
  assert.match(html, /<html lang="en" data-aura-theme="blood_crimson">/);
  assert.match(html, /<meta charset="utf-8"/i);
  assert.match(html, /name="viewport" content="width=device-width, initial-scale=1/);
  assert.match(html, /<title>Blood Aura — The Open-Source Spatial OS for XREAL Aura<\/title>/);
  assert.match(html, /name="description" content="[^"]*XREAL Aura[^"]*Blood XR[^"]*optional ChatGPT and NeuTTS Mini 1/);
  assert.match(html, /name="theme-color" content="#05050a"/);
  assert.match(html, /<link rel="icon" type="image\/svg\+xml" href="\.\/assets\/icon\.svg"/);
  assert.match(html, /property="og:title"/);
  assert.match(html, /property="og:description"/);
  assert.match(html, /property="og:url" content="https:\/\/nearbycoder\.github\.io\/blood-aura\/"/);
  assert.match(html, /name="twitter:card"/);

  const ldMatch = /<script type="application\/ld\+json">([\s\S]*?)<\/script>/.exec(html);
  assert.ok(ldMatch, 'JSON-LD block exists');
  const ld = JSON.parse(ldMatch[1]);
  assert.equal(ld['@type'], 'SoftwareApplication');
  assert.equal(ld.name, 'Blood Aura');
  assert.equal(ld.operatingSystem, 'Android XR');
  assert.equal(ld.codeRepository, 'https://github.com/nearbycoder/blood-aura');
  assert.equal(ld.offers.price, '0');
  assert.ok(Array.isArray(ld.featureList) && ld.featureList.length >= 4);

  // Local stylesheets and module entry
  for (const css of ['tokens.css', 'base.css', 'site.css', 'simulator.css', 'home.css']) {
    assert.ok(html.includes(`href="./styles/${css}"`), `links styles/${css}`);
  }
  assert.ok(html.includes('<script type="module" src="./js/site.js"></script>'));
  assert.match(html, /fonts\.googleapis\.com\/css2\?family=Inter[^"]*Syne|fonts\.googleapis\.com\/css2\?family=[^"]*Syne[^"]*Inter/);
  for (const font of ['Archivo', 'Inter', 'JetBrains+Mono', 'Syne']) {
    assert.ok(html.includes(font), `font family requested: ${font}`);
  }
});

test('navigation has brand, primary links, GitHub CTA and Try it live button', () => {
  assert.match(html, /<header class="site-nav" id="site-nav">/);
  assert.match(html, /id="nav-toggle"[^>]*aria-controls="nav-links"/);
  assert.match(html, /<nav class="nav-links" id="nav-links"/);
  const navLinks = /<nav class="nav-links" id="nav-links"[\s\S]*?<\/nav>/.exec(html)[0];
  for (const [label, href] of [
    ['Features', '#feature-atlas'],
    ['Simulator', '#playground'],
    ['Voice', '#voice'],
    ['Worlds', '#blood-xr'],
    ['Hardware', '#aura'],
    ['Arcade', './arcade.html'],
    ['Docs', './docs.html'],
  ]) {
    assert.ok(navLinks.includes(`href="${href}"`), `nav link ${label}`);
  }
  const navBlock = /<header class="site-nav" id="site-nav">[\s\S]*?<\/header>/.exec(html)[0];
  assert.ok(navBlock.includes('https://github.com/nearbycoder/blood-aura'));
  assert.match(navBlock, /data-launch-live/);
  assert.ok(navBlock.includes('src="./assets/icon.svg"'));
  assert.ok(navBlock.includes('aria-label="Toggle navigation menu"'));
});

test('hero is a live room with a headline, two calls to action and all five modes', () => {
  const hero = /<section class="hero" id="top"[\s\S]*?<\/section>/.exec(html)[0];
  assert.equal((html.match(/<h1\b/g) || []).length, 1, 'exactly one h1');
  assert.match(hero, /<h1 id="hero-title">Your room is the screen<\/h1>/);
  for (const phrase of ['open-source', 'spatial OS', '<strong>XREAL Aura</strong>', 'bare hands', 'by voice']) {
    assert.ok(hero.includes(phrase), `hero says ${phrase}`);
  }
  assert.ok(hero.includes('id="hero-canvas"') && hero.includes('id="hero-status"'));
  assert.match(hero, /<button type="button" class="btn btn-primary btn-lg" data-launch-live>/);
  assert.ok(hero.includes('href="#open-source"'));
  const heroModes = [...hero.matchAll(/data-hero-set="([^"]+)"/g)].map((match) => match[1]);
  assert.deepEqual([...heroModes].sort(), protocol.modes.map((mode) => mode.id).sort());
  assert.deepEqual(Object.keys(HERO_MODES).sort(), [...heroModes].sort(), 'home.js frames every hero mode');
});

test('applyHeroMode switches the room, lifts panels clear of the headline and rejects unknown modes', () => {
  for (const mode of Object.keys(HERO_MODES)) {
    const world = fresh();
    const plain = fresh();
    plain.execute('switch_mode', { mode });
    assert.equal(applyHeroMode(world, mode), true);
    assert.equal(world.mode, mode);
    const framed = world.windows.find((win) => win.id === world.focusId);
    const before = plain.windows.find((win) => win.id === plain.focusId);
    assert.ok(framed.y > before.y, `${mode} lifts the focused panel`);
    if (HERO_MODES[mode].dimming != null) assert.equal(world.dimming, HERO_MODES[mode].dimming);
  }
  const world = fresh();
  assert.equal(applyHeroMode(world, 'nope'), false);
  assert.equal(world.mode, 'command_center');
});

test('feature explorer covers all eight areas, each with a real clip and eight features', () => {
  const xp = /<div class="xp" id="xp">[\s\S]*?<\/section>/.exec(html)[0];
  const tabs = [...xp.matchAll(/role="tab" id="[^"]+" aria-controls="([^"]+)"/g)].map((match) => match[1]);
  const panels = xp.split('<article class="xp-panel"').slice(1);
  assert.equal(tabs.length, 8);
  assert.equal(panels.length, 8);
  panels.forEach((panel, index) => {
    assert.ok(panel.includes(`id="${tabs[index]}"`), `tab ${tabs[index]} controls its panel`);
    assert.equal((panel.match(/<li>/g) || []).length, 8, `${tabs[index]} lists eight features`);
    const clip = /data-src="\.\/([^"]+)"/.exec(panel)[1];
    assert.ok(existsSync(join(SITE, clip)), `${clip} exists`);
  });
});

test('films, labs hub and all six deep-dive benches have mount points', () => {
  const films = /<section class="band films" id="films"[\s\S]*?<\/section>/.exec(html)[0];
  assert.ok(films.includes('id="demo-reel-mount"') && films.includes('./media/blood-aura-demo-reel.mp4'));
  assert.ok(films.includes('id="feature-atlas-mount"') && films.includes('id="video-library"'));
  const tabs = /id="bench-tabs">([\s\S]*?)<\/div>/.exec(html)[1];
  const siteJs = readSite('js/site.js');
  for (const [panel, mount] of [
    ['labs', 'experience-demos-mount'], ['gestures', 'gesture-lab-mount'], ['voice-studio', 'voice-studio-mount'],
    ['architecture', 'architecture-explorer-mount'], ['benchmarks', 'bench-charts-home-mount'], ['compare', 'showcase-extras-mount'],
  ]) {
    assert.ok(tabs.includes(`aria-controls="${panel}"`), `bench tab ${panel}`);
    assert.match(html, new RegExp(`role="tabpanel" id="${panel}"[^>]*><div id="${mount}"`));
    assert.ok(siteJs.includes(`'${mount}'`), `site.js mounts ${mount}`);
  }
});

test('hero viewport markup and simulator stage include every HUD, mode, gesture, inspector and radial control', () => {
  for (const id of REQUIRED_IDS) {
    assert.ok(html.includes(`id="${id}"`), `required DOM id #${id}`);
  }
  // Five spatial mode buttons in the deck and in the radial menu
  for (const mode of protocol.modes) {
    const inDeck = new RegExp(`id="mode-buttons"[\\s\\S]*?data-mode="${mode.id}"`).test(html);
    assert.ok(inDeck, `deck mode button ${mode.id}`);
    assert.ok((html.match(new RegExp(`data-mode="${mode.id}"`, 'g')) || []).length >= 2, `mode ${mode.id} appears in deck and radial menu`);
  }
  const modeButtons = /<div class="mode-buttons" id="mode-buttons"[\s\S]*?<\/div>/.exec(html)[0];
  assert.equal((modeButtons.match(/data-mode="/g) || []).length, 5);
  assert.ok(modeButtons.includes('Command Center') && modeButtons.includes('IMAX Cinema') && modeButtons.includes('Hyper Gaming') && modeButtons.includes('Focus Pod') && modeButtons.includes('Spatial Sandbox'));

  // Dimming slider 0–5
  assert.match(html, /<input type="range" id="dim-slider"[^>]*min="0"[^>]*max="5"[^>]*step="1"[^>]*value="2"/);
  // Refresh 72/90/120
  for (const hz of [72, 90, 120]) assert.ok(html.includes(`data-hz="${hz}"`), `refresh rate button ${hz}`);
  // Theme dots 5 presets matching protocol enum
  for (const theme of Object.keys(THEMES)) assert.ok(html.includes(`data-theme="${theme}"`), `theme button ${theme}`);
  // Hand gesture bar: required five + recenter
  const gestureBar = /<div class="gesture-bar" id="gesture-bar"[\s\S]*?<\/div>\s*<\/div>/.exec(html)[0];
  for (const gesture of ['radial', 'pinch', 'curve', 'park', 'puck', 'recenter']) {
    assert.ok(gestureBar.includes(`data-gesture="${gesture}"`), `gesture button ${gesture}`);
  }
  for (const label of ['Left Palm-Up', 'Pinch &amp; Grab', 'Two-Hand Curve', 'Wrist Flick Park', 'Puck Touchpad', 'Recenter Space']) {
    assert.ok(gestureBar.includes(label), `gesture label ${label}`);
  }
  // Radial wheel controls
  const radial = /<div class="radial-menu" id="radial-menu"[\s\S]*?<p class="radial-hint"/.exec(html)[0];
  for (const action of ['voice', 'dim-minus', 'dim-plus', 'recenter', 'xr']) {
    assert.ok(radial.includes(`data-radial="${action}"`), `radial action ${action}`);
  }
  assert.ok(radial.includes('data-radial-close'));
  // Inspector
  for (const id of ['insp-width', 'insp-curve', 'insp-depth']) {
    assert.match(html, new RegExp(`<input type="range" id="${id}"[^>]*disabled`));
  }
  // Native Blood XR loader wiring
  assert.match(html, /id="btn-load-xr"[^>]*data-xr-wasm="\.\/xr\/blood-aura\.wasm"/);
});

test('voice console markup exposes six demo prompts, command form, payload inspector and clone progress', () => {
  const consoleBlock = /<div class="voice-console" id="voice-console"[\s\S]*?<p class="sim-footnote">/.exec(html)[0];
  assert.ok(consoleBlock.includes('OpenAI Subscription') && consoleBlock.includes('NeuTTS Mini 1'));
  const promptChips = [...consoleBlock.matchAll(/data-prompt="([^"]+)"/g)].map((match) => match[1]);
  assert.equal(promptChips.length, 6);
  assert.deepEqual(promptChips, DEMO_PROMPTS);
  assert.ok(consoleBlock.includes('type="submit"') && consoleBlock.includes('id="voice-form"'));
  assert.match(consoleBlock, /<input id="voice-input"[^>]*maxlength="240"/);
  assert.ok(consoleBlock.includes('id="voice-payload"'));
  assert.ok(consoleBlock.includes('id="voice-copy"'));
  assert.ok(consoleBlock.includes('id="voice-audio-toggle"'));
  assert.ok(consoleBlock.includes('id="voice-clone"'));
  assert.ok(consoleBlock.includes('47 ms'));
  assert.ok(consoleBlock.includes('24 spatial tools'));
});

test('XREAL Aura hardware section contains every real Aura specification and the additive-optics toggle', () => {
  for (const marker of KEY_MARKERS) {
    assert.ok(html.toLowerCase().includes(marker.toLowerCase()), `marker present: ${marker}`);
  }
  const hardware = /<section class="band hardware white" id="aura"[\s\S]*?<\/section>/.exec(html)[0];
  for (const spec of [
    'Sony Micro-OLED', '1920×1200', '32 PPD', '1050 nits', '100% sRGB', '72 / 90 / 120 Hz',
    '70°', 'X Prism', 'additive', '54° × 34°', '18°–42°',
    '5-level', 'Electrochromic', 'IMAX Cinema blackout',
    'X1S', '~3 ms', '62–95 g',
    '48 TOPS', 'Snapdragon Reality Elite', '12 / 16 GB', '256 / 512 GB UFS 4.0', '4,455 mAh', '34.84 Wh', '57W PD', '265 g', 'Wi-Fi 6E',
    '26-joint', 'SLAM', 'RGB', 'privacy LED', 'Capacitive touchpad', 'fingerprint', 'BT 5.3',
    'Bose', '4-mic', 'Per-window audio anchors',
    'USB-C DP Alt Mode', 'Steam Deck', 'Switch', 'PS5', '120 Hz',
  ]) {
    assert.ok(hardware.includes(spec), `hardware spec present: ${spec}`);
  }
  assert.match(hardware, /id="optics-demo"[^>]*data-mode="additive"/);
  assert.equal((hardware.match(/class="optics-btn[^"]*"[^>]*data-optics-mode=/g) || []).length, 2);
  assert.ok(hardware.includes('data-optics-mode="additive"') && hardware.includes('data-optics-mode="vr"'));
  assert.equal((hardware.match(/<li class="spec">/g) || []).length, 8, '8 hardware specs');
});

test('voice architecture section shows the 6-stage pipeline, 22-voice matrix and 5–8s clone workflow', () => {
  const voiceSection = /<section class="band voice-section red" id="voice"[\s\S]*?<\/section>/.exec(html)[0];
  for (const stage of [
    'Voice orb', 'Android recognition', 'Optional ChatGPT', '24 spatial tools',
    'Local NeuTTS Mini 1', 'Speech and captions',
  ]) {
    assert.ok(voiceSection.includes(stage), `pipeline stage ${stage}`);
  }
  assert.equal((voiceSection.match(/class="pipe"/g) || []).length, 6);
  for (const detail of ['OAuth PKCE', 'offline Android voice', 'may need a network connection', '22 built-in voices',
    '9 languages', '5–8 seconds', '47 ms TTFA target', 'no recording', 'optional NeuTTS build']) {
    assert.ok(voiceSection.toLowerCase().includes(detail.toLowerCase()), `voice detail present: ${detail}`);
  }
  assert.ok(voiceSection.includes('id="voice-langs"') && voiceSection.includes('id="voice-grid"'));
  assert.equal((voiceSection.match(/class="clone-s"/g) || []).length, 3, '3 clone workflow steps');
  assert.ok(voiceSection.includes('id="clone-demo-btn"'));
  assert.ok(voiceSection.includes('.mtv'));
});

test('the public WASM sizes agree with the generated manifest in decimal KB', () => {
  const { wasmWorlds, totalGzipBytes } = JSON.parse(readSite('assets/site-stats.json'));
  const stage = wasmWorlds.find(world => world.id === 'blood-aura');
  const label = bytes => `${(bytes / 1000).toFixed(1)} KB`;
  for (const page of ['index.html', 'js/architecture-explorer.js', 'js/renderer.js']) {
    assert.ok(readSite(page).includes(label(stage.gzipBytes)), `${page} stage size`);
  }
  for (const page of ['index.html', 'arcade.html', 'js/onboarding-tour.js', 'js/feature-atlas.js']) {
    assert.ok(readSite(page).includes(label(totalGzipBytes)), `${page} total size`);
  }
});

test('Blood XR section shows bloodxr.com, engine stats, all twelve WASM worlds and seven titles', () => {
  const xr = /<section class="band xr-section" id="blood-xr"[\s\S]*?<\/section>/.exec(html)[0];
  assert.ok(xr.includes('href="https://bloodxr.com/"'));
  assert.ok(xr.includes('href="https://github.com/nearbycoder/blood-xr"'));
  for (const stat of ['WebAssembly', 'android-arm64', 'Runtime dependencies', 'Single-source', 'Live AI scene editing', 'mutate_xr_scene', 'Blood']) {
    assert.ok(xr.includes(stat), `Blood XR stat/feature: ${stat}`);
  }
  const cards = [...xr.matchAll(/data-launch-world="([^"]+)"/g)].map((match) => match[1]);
  assert.deepEqual(cards, [
    'blood-hunt', 'veinshot', 'mechanic-vr', 'bloodmart', 'hold-my-beer', 'interior-designer-vr', 'velour-hair-studio',
  ]);
  for (const title of ['Blood Hunt', 'Veinshot', 'Mechanic VR', 'BloodMart', 'Hold My Beer', 'Interior Designer VR', 'Velour Hair Studio']) {
    assert.ok(xr.includes(`<h3>${title}</h3>`), `world card title ${title}`);
  }
  const wasmWorlds = [...xr.matchAll(/href="\.\/arcade\.html\?world=([^"]+)"/g)].map((match) => match[1]);
  assert.deepEqual([...wasmWorlds].sort(), BLOODXR_ARCADE_WORLDS.map((world) => world.id).sort());
  for (const world of BLOODXR_ARCADE_WORLDS) {
    const card = xr.slice(xr.indexOf(`?world=${world.id}"`)).split('</li>')[0];
    assert.ok(card.includes(`<i>${world.targetHz} Hz</i>`), `${world.id} refresh rate matches the arcade`);
  }
  assert.ok(xr.includes('WebXR') || html.includes('WebXR'));
});

test('quick start uses the checked-in worlds and the same Android build and voice settings as the app', () => {
  const steps = new Map([...html.matchAll(/<pre class="code-block" id="(cmd-[^"]+)"[^>]*><code>([\s\S]*?)<\/code>/g)]
    .map(([, id, body]) => [id, body.replaceAll('&amp;', '&').trim()]));
  assert.deepEqual(steps.get('cmd-clone')?.split('\n'), [
    'git clone https://github.com/nearbycoder/blood-aura.git', 'cd blood-aura', 'npm run serve:site',
  ]);
  assert.ok(packageJson.scripts['serve:site']);
  assert.ok(existsSync(join(SITE, 'xr/blood-aura.wasm')));
  assert.equal(steps.get('cmd-android'),
    'gradle -p android :app:assembleDebug &&\nadb install -r android/app/build/outputs/apk/debug/app-debug.apk');
  const voice = readFileSync(join(ROOT, 'android/feature-voice/src/main/kotlin/com/bloodaura/voice/VoiceSettingsUi.kt'), 'utf8');
  const settings = readFileSync(join(ROOT, 'android/feature-workspace/src/main/kotlin/com/bloodaura/workspace/ui/SettingsSheet.kt'), 'utf8');
  for (const [id, label] of [['cmd-shortcut', 'Workspace shortcuts'], ['cmd-sample', 'Play sample'], ['cmd-openai', 'Sign in with ChatGPT']]) {
    const step = steps.get(id);
    assert.ok(step?.startsWith('Settings → Voice and account → '), id);
    assert.ok(settings.includes('"Voice and account"') && voice.includes('"' + label + '"') && step.includes(label), label);
  }
  assert.match(steps.get('cmd-shortcut'), /Open Solar → Run/);
  assert.doesNotMatch(html + readSite('js/showcase-extras.js'), /\.\/gradlew|neutts-mini-1-gguf|com\.bloodaura\/files|Settings → Voice →/);
});

test('open source section lists full quick start, architecture layers, MIT license and repo/issues links', () => {
  const oss = /<section class="band oss-section" id="open-source"[\s\S]*?<\/section>\s*<\/main>/.exec(html)[0];
  assert.equal((oss.match(/class="qs-step"/g) || []).length, 5, '5 quick-start steps');
  for (const fragment of [
    'Node.js 22', 'JDK 21', 'Gradle 8.11.1', 'Android SDK 36', 'NDK 28.0.13004108', 'CMake 3.22.1',
    'offline Android voice', 'neutts.aar', 'docs/VOICE_AND_OPENAI.md', 'Use an API key instead',
  ]) {
    assert.ok(oss.includes(fragment), `quick start fragment: ${fragment}`);
  }
  for (const id of ['cmd-clone', 'cmd-android', 'cmd-shortcut', 'cmd-sample', 'cmd-openai']) {
    assert.ok(oss.includes(`id="${id}"`), `code block ${id}`);
    assert.ok(oss.includes(`data-copy-target="#${id}"`), `copy button for ${id}`);
  }
  assert.equal((oss.match(/class="layer"/g) || []).length, 5, '5 architecture layers');
  for (const layer of ['L5 · Experience', 'L4 · Spatial Shell', 'L3 · Voice Agent', 'L2 · XR Engine', 'L1 · Hardware']) {
    assert.ok(oss.includes(layer), `architecture layer ${layer}`);
  }
  assert.ok(oss.includes('MIT'));
  assert.ok(oss.includes('href="https://github.com/nearbycoder/blood-aura"'));
  assert.ok(oss.includes('href="https://github.com/nearbycoder/blood-aura/issues"'));
  assert.ok(html.includes('class="site-footer red"'));
  assert.ok(html.includes('Not affiliated with or endorsed by XREAL'));
  assert.ok(html.includes('id="nav-toggle"'));
});

test('all in-page links resolve, ids are unique and the only local asset references exist', () => {
  const ids = [...html.matchAll(/\sid="([^"]+)"/g)].map((match) => match[1]);
  assert.equal(new Set(ids).size, ids.length, 'ids are unique');
  for (const match of html.matchAll(/\shref="(#[^"]+)"/g)) {
    const target = match[1].slice(1);
    if (!target) continue;
    assert.ok(ids.includes(target), `anchor target #${target} exists`);
  }
  const refs = [...html.matchAll(/\s(?:href|src)="([^"]+)"/g)].map((match) => match[1]);
  let localCount = 0;
  for (const ref of refs) {
    if (!ref || ref.startsWith('#') || /^(?:[a-z][a-z0-9+.-]*:|\/\/)/i.test(ref)) continue;
    const clean = ref.split('#')[0].split('?')[0];
    if (!clean) continue;
    const target = join(SITE, clean.replace(/^\.\//, ''));
    assert.ok(existsSync(target) && statSync(target).isFile(), `local reference resolves: ${ref}`);
    localCount += 1;
  }
  assert.ok(localCount >= 8, `checked ${localCount} local references`);
  assert.ok(existsSync(join(SITE, '.nojekyll')));
  assert.equal(statSync(join(SITE, '.nojekyll')).size, 0, '.nojekyll is empty');
});

// ═══════════════════════════════════════════════════════════════════════════
// 2. Assets, stylesheets & module syntax
// ═══════════════════════════════════════════════════════════════════════════

test('brand icon and protocol JSON are exact copies of canonical sources', () => {
  assert.equal(readFileSync(join(SITE, 'assets', 'icon.svg'), 'utf8'), readFileSync(join(ROOT, 'assets', 'icon.svg'), 'utf8'));
  const bundled = JSON.parse(readSite('assets/aura_commands.json'));
  assert.deepEqual(bundled, protocol);
  assert.equal(PROTOCOL_VERSION, protocol.schemaVersion);
});

test('every required site file exists and is populated', () => {
  for (const rel of REQUIRED_FILES) {
    const file = join(SITE, rel);
    assert.ok(existsSync(file), `exists: site/${rel}`);
    const size = statSync(file).size;
    if (rel === '.nojekyll') assert.equal(size, 0);
    else assert.ok(size > 100, `site/${rel} has content (${size} bytes)`);
  }
});

test('stylesheets define the obsidian + crimson/cyan design system and all five runtime themes', () => {
  const tokens = readSite('styles/tokens.css');
  const base = readSite('styles/base.css');
  const site = readSite('styles/site.css');
  const sim = readSite('styles/simulator.css');
  for (const [name, css, minBytes] of [['tokens.css', tokens, 3000], ['base.css', base, 8000], ['site.css', site, 10000], ['simulator.css', sim, 10000]]) {
    assert.ok(css.length > minBytes, `${name} has substantial styling (${css.length} bytes)`);
  }
  assert.ok(tokens.includes('--void: #05050a'));
  assert.ok(tokens.includes('--crimson: #ff2e58'));
  assert.ok(tokens.includes('--cyan: #38bdf8'));
  for (const font of ['"Syne"', '"Space Grotesk"', '"Inter"', '"JetBrains Mono"']) assert.ok(tokens.includes(font), `font token ${font}`);
  for (const theme of ['prism_cyan', 'obsidian_gold', 'pure_minimal', 'neon_arcade']) {
    assert.ok(tokens.includes(`:root[data-aura-theme="${theme}"]`), `theme tokens for ${theme}`);
  }
  assert.ok(tokens.includes(':root[data-aura-theme="prism_cyan"]') && tokens.includes('--accent: #38bdf8'));
  assert.ok(base.includes('prefers-reduced-motion'), 'reduced motion support');
  assert.ok(base.includes('.skip-link'), 'skip link styles');
  assert.ok(base.includes(':focus-visible'), 'visible focus styles');
  assert.ok(site.includes('.optics-bench[data-mode="vr"]'), 'optics VR state styles');
  assert.ok(site.includes('.world-card') && site.includes('.art-blood-hunt') && site.includes('.art-velour-hair-studio'));
  assert.ok(sim.includes('.radial-wheel') && sim.includes('.voice-console') && sim.includes('.dim-slider') && sim.includes('.gaming-hud'));
  // No local url() references may be broken
  for (const [name, css] of [['tokens.css', tokens], ['base.css', base], ['site.css', site], ['simulator.css', sim]]) {
    for (const match of css.matchAll(/url\(\s*(['"]?)([^'")]+)\1\s*\)/g)) {
      const ref = match[2].trim();
      if (!ref || ref.startsWith('data:') || ref.startsWith('#') || /^https?:/.test(ref)) continue;
      assert.ok(existsSync(resolve(SITE, 'styles', ref.split(/[?#]/)[0])), `${name} url(${ref}) resolves`);
    }
  }
});

test('client syntax checks keep module scopes separate and never link or evaluate code', () => {
  const errors = clientSyntaxErrors({
    'first.js': 'export default 1; throw new Error("must never run");',
    'bad-return.js': 'return false;',
    'second.js': 'import answer from "./unresolved.js"; export default await answer;',
    'bad-export.js': 'export const missing = ;',
  });
  assert.equal(errors.length, 2);
  assert.match(errors[0], /^bad-return\.js: .+/);
  assert.match(errors[1], /^bad-export\.js: .+/);
});

test('all simulator modules parse and export the expected classes', () => {
  const modules = ['protocol-data.js', 'world.js', 'voice-parser.js', 'renderer.js', 'simulator.js', 'voice-console.js', 'site.js'];
  const sources = Object.fromEntries(modules.map(file => [file, readSite(`js/${file}`)]));
  assert.deepEqual(clientSyntaxErrors(sources), []);
  const simulator = readSite('js/simulator.js');
  assert.match(simulator, /export class SpatialStage/);
  assert.match(simulator, /export class PlaygroundUI/);
  assert.match(readSite('js/renderer.js'), /export class SpatialRenderer/);
  assert.match(readSite('js/voice-console.js'), /export class VoiceConsole/);
  assert.match(readSite('js/world.js'), /export class SpatialWorld/);
  assert.match(readSite('js/voice-parser.js'), /export function parseVoicePrompt/);
  assert.match(readSite('js/voice-parser.js'), /export function buildAssistantReply/);
  const siteJs = readSite('js/site.js');
  assert.ok(siteJs.includes("from './world.js'") && siteJs.includes("from './simulator.js'") && siteJs.includes("from './voice-console.js'"));
  // No placeholder leftovers
  for (const file of ['index.html', ...modules.map((name) => `js/${name}`)]) {
    assert.doesNotMatch(readSite(file), /lorem ipsum|\bTODO\b|\bFIXME\b/i, `${file} has no placeholder text`);
  }
});

test('stage, canvas, renderer and voice console controllers are wired to the real protocol commands', () => {
  const simulator = readSite('js/simulator.js');
  const siteJs = readSite('js/site.js');
  const consoleJs = readSite('js/voice-console.js');
  const renderer = readSite('js/renderer.js');

  // Real-time 3D manipulation hooks
  for (const fn of ['onPointerMove', 'onPointerDown', 'onWheel', 'onDoubleClick', 'onKeyDown', 'hitTest', 'updateWindow', 'togglePin', 'parkWindow', 'unparkWindow']) {
    assert.ok(simulator.includes(fn) || renderer.includes(fn), `interaction hook ${fn}`);
  }
  for (const command of ['switch_mode', 'set_refresh_rate', 'customize_theme', 'launch_blood_xr_world', 'set_electrochromic_dimming', 'recenter_space', 'focus_window', 'pin_window', 'close_app', 'open_app']) {
    assert.ok(simulator.includes(`'${command}'`), `simulator issues ${command}`);
  }
  const player = readSite('js/world-player.js');
  assert.ok(simulator.includes('mountWorldPlayer'));
  assert.ok(player.includes("import('../xr/host/run.js')"));
  assert.ok(player.includes("isSessionSupported('immersive-vr')"));
  assert.ok(player.includes('WebAssembly.validate'));
  assert.ok(simulator.includes('xr/blood-aura.wasm'));

  // Voice console loop
  assert.ok(consoleJs.includes('parseVoicePrompt') && consoleJs.includes('buildAssistantReply'));
  assert.ok(consoleJs.includes('tool_calls') && consoleJs.includes('call_aura_'));
  assert.ok(consoleJs.includes('speechSynthesis') && consoleJs.includes('SpeechSynthesisUtterance'));
  assert.ok(consoleJs.includes('ttfa_ms: 47'));
  assert.ok(consoleJs.includes('tool_calls_dispatched') && consoleJs.includes('speaking'));

  // Marketing bootstraps: hero mirror, matrix, optics toggle, launch-world cards
  assert.ok(siteJs.includes("getElementById('hero-canvas')") || siteJs.includes("$('hero-canvas')"));
  for (const marker of ['voice-langs', 'voice-grid', 'optics-demo', 'launch-world', 'data-copy-target', 'IntersectionObserver']) {
    assert.ok(siteJs.includes(marker), `site.js wires ${marker}`);
  }
  assert.ok(renderer.includes('drawXrBackdrop') && renderer.includes('drawRoom') && renderer.includes('drawPanel') && renderer.includes('drawParked'));
});

// ═══════════════════════════════════════════════════════════════════════════
// 3. Protocol mirror & client catalogs
// ═══════════════════════════════════════════════════════════════════════════

test('protocol-data.js mirrors all 24 commands and 5 modes from shared JSON', () => {
  assert.equal(COMMANDS.length, 24);
  assert.deepEqual(COMMAND_NAMES, protocol.commands.map((command) => command.name));
  for (const command of protocol.commands) {
    const local = COMMANDS.find((entry) => entry.name === command.name);
    assert.ok(local, `command ${command.name} present`);
    assert.equal(local.category, command.category);
    assert.ok(local.description.length > 10);
  }
  assert.equal(MODES.length, 5);
  for (const mode of protocol.modes) {
    const local = MODE_BY_ID[mode.id];
    assert.ok(local, `mode ${mode.id} present`);
    assert.equal(local.label, mode.label);
    assert.equal(local.defaultDimming, mode.defaultDimming);
    assert.equal(local.targetRefreshHz, mode.targetRefreshHz);
    assert.equal(local.curvatureDeg, mode.curvatureDeg);
    assert.ok(local.description.length > 10);
  }
  assert.deepEqual(MODES.map((mode) => mode.id), ['command_center', 'imax_cinema', 'hyper_gaming', 'focus_pod', 'spatial_party']);
});

test('theme presets cover the customize_theme enum and expose the five expected palettes', () => {
  const enumValues = protocol.commands.find((command) => command.name === 'customize_theme').parameters.properties.preset.enum;
  assert.equal(THEME_LIST.length, 5);
  assert.deepEqual(Object.keys(THEMES), enumValues);
  for (const theme of THEME_LIST) {
    assert.match(theme.primary, /^#[0-9a-f]{6}$/i);
    assert.match(theme.secondary, /^#[0-9a-f]{6}$/i);
    assert.ok(theme.label.length > 3);
  }
  assert.equal(THEMES.blood_crimson.primary, '#ff2e58');
  assert.equal(THEMES.prism_cyan.primary, '#38bdf8');
});

test('NeuTTS Mini 1 catalog exposes 22 unique voices across 9 languages and 10 locales', () => {
  assert.equal(VOICES.length, 22);
  assert.equal(new Set(VOICES.map((voice) => voice.id)).size, 22);
  assert.equal(LANGUAGES.length, 9);
  assert.equal(LOCALES.length, 10);
  assert.equal(voicesForLanguage('all').length, 22);
  let total = 0;
  for (const language of LANGUAGES) {
    const list = voicesForLanguage(language.id);
    total += list.length;
    assert.ok(list.length >= 1, `language ${language.id} has at least one voice`);
    for (const voice of list) {
      assert.ok(LOCALES.includes(voice.locale), `voice ${voice.id} locale ${voice.locale} valid`);
      assert.ok(language.locales.includes(voice.locale), `voice ${voice.id} belongs to language ${language.id}`);
      assert.equal(voiceLanguage(voice), language.id);
      assert.ok(voice.style.length > 2 && voice.tagline.length > 8);
      assert.ok(voice.pitch > 0.5 && voice.pitch < 1.6);
    }
  }
  assert.equal(total, 22);
  for (const locale of LOCALES) {
    assert.ok(VOICES.some((voice) => voice.locale === locale), `locale ${locale} covered by at least one voice`);
  }
  for (const id of ['amelia', 'oscar', 'camille', 'haruka']) {
    assert.ok(VOICE_BY_ID[id], `protocol example voice ${id} exists`);
  }
  assert.equal(resolveVoiceId('Sofía'), 'sofia');
  assert.equal(resolveVoiceId('JOÃO'), 'joao');
  assert.equal(resolveVoiceId('not-a-voice'), null);
  assert.equal(resolveLocaleCode('British English'), 'en-GB');
  assert.equal(resolveLocaleCode('japanese'), 'ja');
  assert.equal(resolveLocaleCode('français'), 'fr');
  assert.equal(resolveLocaleCode('klingon'), null);
});

test('app catalog and Blood XR worlds cover every required title and platform', () => {
  assert.ok(APPS.length >= 16);
  assert.equal(new Set(APPS.map((app) => app.id)).size, APPS.length);
  const requiredApps = ['youtube', 'plex', 'steamlink', 'dpin', 'discord', 'chrome', 'spotify', 'vscode', 'notes', 'terminal', 'bloodhunt', 'veinshot', 'mechanicvr'];
  for (const id of requiredApps) {
    assert.ok(APP_BY_ID[id], `app ${id} present`);
    assert.ok(APP_BY_ID[id].description.length > 10);
    assert.ok(APP_BY_ID[id].aliases.length >= 1);
  }
  assert.ok(APPS.filter((app) => app.dock).length >= 10, 'dock populated');
  assert.ok(APPS.some((app) => app.id === 'dpin' && app.kind === 'dp_in_stream'));
  assert.ok(APPS.some((app) => app.id === 'youtube' && app.kind === 'media_player'));
  const worldIds = ['blood-hunt', 'veinshot', 'mechanic-vr', 'bloodmart', 'hold-my-beer', 'interior-designer-vr', 'velour-hair-studio'];
  for (const id of worldIds) {
    const world = WORLD_BY_ID[id];
    assert.ok(world, `Blood XR world ${id}`);
    assert.ok(APP_BY_ID[world.appId], `world ${id} maps to an app`);
    assert.equal(APP_BY_ID[world.appId].kind, 'blood_xr_world');
    assert.equal(APP_BY_ID[world.appId].worldId, id);
    assert.ok(world.genre && world.description && world.backdrop);
  }
  assert.equal(BLOOD_XR_WORLDS.filter((world) => !world.bundled).length, 8, '7 demos + Aura Hub foyer');
  assert.equal(ARRANGE_LAYOUTS.length, 6);
  assert.deepEqual(VOICE_PROMPTS.slice(0, 6), DEMO_PROMPTS);
});

// ═══════════════════════════════════════════════════════════════════════════
// 4. Spatial world state machine — all 24 protocol commands
// ═══════════════════════════════════════════════════════════════════════════

test('default seeded world floats three panels in Command Center at 90Hz / dim 2', () => {
  const world = fresh();
  assert.equal(world.mode, 'command_center');
  assert.equal(world.layout, 'panoramic_arc');
  assert.equal(world.dimming, 2);
  assert.equal(world.refreshHz, 90);
  assert.equal(world.theme, 'blood_crimson');
  assert.equal(world.windows.length, 3);
  assert.deepEqual(world.windows.map((win) => win.appId), ['youtube', 'discord', 'bloodhunt']);
  const focused = world.windows.find((win) => win.id === world.focusId);
  assert.equal(focused.appId, 'youtube');
  assert.ok(Math.abs(focused.x) < 0.25, 'focused panel sits in the centre sweet spot');
  for (const win of world.windows) {
    for (const key of ['x', 'y', 'z', 'w', 'h', 'curve', 'aspect']) assert.ok(Number.isFinite(win[key]), `${win.title}.${key} finite`);
    assert.ok(win.z > 1 && win.z < 4.5);
    assert.ok(win.w >= 0.35 && win.w <= 4.0);
  }
  assert.equal(world.xr.worldId, null);
  assert.equal(world.xr.backdrop, 'passthrough_clear');
  assert.equal(world.history.length, 0);
});

test('all 24 protocol commands are implemented and succeed through execute()', () => {
  const world = fresh();
  const results = [];
  const call = (name, args = {}) => {
    const result = world.execute(name, args);
    results.push(result);
    assert.equal(result.ok, true, `${name} should succeed: ${result.message}`);
    assert.ok(result.message.length > 5);
    return result;
  };
  call('open_app', { target: 'spotify' });
  call('close_app', { titleMatch: 'Spotify' });
  call('focus_window', { titleMatch: 'Discord' });
  call('arrange_workspace', { layout: 'tiered_wall' });
  call('move_resize_window', { windowId: 'youtube', scale: 1.1, curveDeg: 30 });
  call('pin_window', { windowId: 'discord', anchorMode: 'world_6dof' });
  call('switch_mode', { mode: 'imax_cinema' });
  call('set_electrochromic_dimming', { level: 4 });
  call('set_refresh_rate', { hz: 120 });
  call('set_display_brightness', { percent: 100 });
  call('media_control', { action: 'play' });
  call('audio_control', { volumePercent: 75, eqPreset: 'cinema_bass' });
  call('launch_blood_xr_world', { worldId: 'blood-hunt', immersive: true });
  call('mutate_xr_scene', { backdrop: 'crimson_nebula', gridIntensity: 0.7, accentColorHex: '#38bdf8', ambientParticles: false });
  call('gaming_profile', { lowLatencyMode: true, fpsOverlay: true, crosshairHud: true, dpInEnabled: true });
  call('set_voice_persona', { voiceId: 'haruka', language: 'ja', speechRate: 1.1 });
  call('start_voice_clone', { voiceName: 'Midnight', language: 'fr' });
  call('save_workspace_snapshot', { name: 'Everything' });
  call('load_workspace_snapshot', { name: 'Everything' });
  call('recenter_space', { includePinned: true });
  call('toggle_hand_rays', { raysVisible: false, palmMenuHand: 'right', puckTouchpadMode: 'scroll_wheel' });
  call('customize_theme', { preset: 'neon_arcade', borderGlow: 0.9, panelOpacity: 0.7 });
  call('list_open_windows', {});
  call('capture_spatial_moment', { kind: 'clip_15s' });

  const invoked = new Set(results.map((result) => result.name));
  assert.equal(invoked.size, 24, 'all 24 distinct commands were exercised');
  assert.deepEqual([...invoked].sort(), [...COMMAND_NAMES].sort());
  assert.equal(world.history.length, 24);
  assert.equal(world.history.every((entry) => entry.ok), true);
  assert.ok(world.seq >= 24);
});

test('unknown or invalid commands fail gracefully without throwing or mutating', () => {
  const world = fresh();
  const before = JSON.stringify(world.windows);
  const unknown = world.execute('launch_missiles', { target: 'moon' });
  assert.equal(unknown.ok, false);
  assert.match(unknown.message, /Unknown protocol command/);
  assert.equal(world.execute('switch_mode', { mode: 'warp_drive' }).ok, false);
  assert.equal(world.execute('set_refresh_rate', { hz: 144 }).ok, false);
  assert.equal(world.execute('set_refresh_rate', { hz: 'fast' }).ok, false);
  assert.equal(world.execute('close_app', { titleMatch: 'Nonexistent App' }).ok, false);
  assert.equal(world.execute('close_app', { windowId: 'panel-999' }).ok, false);
  assert.equal(world.execute('arrange_workspace', { layout: 'spiral_galaxy' }).ok, false);
  assert.equal(world.execute('customize_theme', { preset: 'vaporwave' }).ok, false);
  assert.equal(world.execute('pin_window', { windowId: 'youtube', anchorMode: 'ceiling_fan' }).ok, false);
  assert.equal(world.execute('set_electrochromic_dimming', { level: 'dark' }).ok, false);
  assert.equal(world.execute('set_display_brightness', { percent: 'bright' }).ok, false);
  assert.equal(world.execute('capture_spatial_moment', { kind: 'hologram' }).ok, false);
  assert.equal(world.execute('load_workspace_snapshot', { name: 'Missing' }).ok, false);
  assert.equal(world.execute('open_app', { target: '' }).ok, false);
  assert.equal(world.execute('audio_control', { eqPreset: 'metal' }).ok, false);
  assert.equal(world.execute('media_control', { action: 'rewind' }).ok, false);
  assert.equal(world.execute('gaming_profile', {}).ok, false);
  assert.equal(JSON.stringify(world.windows), before, 'windows untouched by failed commands');
  assert.equal(world.lastResult.ok, false);
  assert.ok(world.lastResult.error.length > 3);
});

test('open_app resolves catalog apps, aliases, URLs and arbitrary Android apps; spawns without limit', () => {
  const world = fresh({ seed: false });
  const first = world.execute('open_app', { target: 'YouTube' });
  assert.equal(first.ok, true);
  assert.equal(world.windows.length, 1);
  assert.equal(world.windows[0].appId, 'youtube');
  assert.equal(world.focusId, world.windows[0].id);

  // alias resolution
  const plex = world.execute('open_app', { target: 'Luxury media server', kind: 'media_player' }); // synthetic unknown
  assert.equal(plex.ok, true);
  assert.equal(world.windows.length, 2);

  const vs = world.execute('open_app', { target: 'vs code' });
  assert.equal(world.windows[2].appId, 'vscode');
  const dpin = world.execute('open_app', { target: 'dp_in' });
  assert.equal(world.windows[3].appId, 'dpin');
  assert.equal(world.windows[3].kind, 'dp_in_stream');
  const hub = world.execute('open_app', { target: 'aura hub' });
  assert.equal(world.windows[4].appId, 'aurahub');
  assert.equal(world.windows[4].kind, 'blood_xr_world');

  // web URL
  const web = world.execute('open_app', { target: 'https://bloodxr.com/docs', kind: 'web_panel' });
  assert.equal(web.ok, true);
  const webWin = world.windows.find((win) => win.url === 'https://bloodxr.com/docs');
  assert.ok(webWin, 'URL panel created');
  assert.equal(webWin.kind, 'web_panel');
  assert.equal(webWin.screen, 'chrome');
  assert.equal(webWin.title, 'bloodxr.com');

  // arbitrary Android app
  const calc = world.execute('open_app', { target: 'calculator' });
  assert.equal(calc.ok, true);
  const calcWin = world.windows.find((win) => win.appId === 'calculator');
  assert.ok(calcWin && calcWin.kind === 'android_app' && calcWin.title === 'Calculator');

  // explicit slots
  const left = world.execute('open_app', { target: 'discord', slot: 'left' });
  assert.equal(left.ok, true);
  assert.ok(left.result.window.x < -0.8 && left.result.window.x > -1.4, 'slot left places panel to the left');
  assert.equal(world.windows.find((win) => win.id === left.result.window.id).manual, true);
  const right = world.execute('open_app', { target: 'discord', slot: 'right' });
  assert.ok(right.result.window.x > 0.8);
  assert.equal(world.execute('open_app', { target: 'discord', slot: 'ceiling' }).ok, false);
  assert.equal(world.execute('open_app', { target: 'discord', kind: 'hologram' }).ok, false);

  // unlimited spawns (duplicates allowed)
  const base = world.windows.length;
  for (let i = 0; i < 36; i += 1) {
    const app = APPS[i % APPS.length];
    const result = world.execute('open_app', { target: app.id });
    assert.equal(result.ok, true);
  }
  assert.equal(world.windows.length, base + 36);
  assert.equal(new Set(world.windows.map((win) => win.id)).size, world.windows.length, 'unique window ids');
  for (const win of world.windows) {
    assert.ok(Number.isFinite(win.x) && Number.isFinite(win.y) && Number.isFinite(win.z) && Number.isFinite(win.w));
    assert.ok(win.z > 0.5, `${win.title} remains in front of the camera`);
  }
});

test('close_app handles focused panel, title match, and closeAll while respecting pinned anchors', () => {
  const world = fresh();
  const firstClose = world.execute('close_app', { titleMatch: 'Discord' });
  assert.equal(firstClose.ok, true);
  assert.equal(firstClose.result.closed, 1);
  assert.deepEqual(world.windows.map((win) => win.appId), ['youtube', 'bloodhunt']);

  // explicit unmatched title must not fall back to the focused panel
  const unmatched = world.execute('close_app', { titleMatch: 'TikTok' });
  assert.equal(unmatched.ok, false);
  assert.equal(world.windows.length, 2);

  // pinned panel stays through closeAll
  world.execute('pin_window', { windowId: 'youtube', anchorMode: 'world_6dof' });
  const closeAll = world.execute('close_app', { closeAll: true });
  assert.equal(closeAll.ok, true);
  assert.equal(closeAll.result.closed, 1);
  assert.deepEqual(world.windows.map((win) => win.appId), ['youtube']);
  assert.equal(world.focusId, world.windows[0].id);
  const again = world.execute('close_app', { closeAll: true });
  assert.equal(again.ok, true);
  assert.equal(again.result.closed, 0);
  assert.match(again.message, /pinned/i);

  // empty args closes the focused panel
  world.execute('pin_window', { windowId: 'youtube', anchorMode: 'world_6dof' }); // unpin
  world.execute('open_app', { target: 'spotify' });
  const focused = world.execute('close_app', {});
  assert.equal(focused.ok, true);
  assert.equal(world.windows.some((win) => win.appId === 'spotify'), false);
});

test('focus_window pulls a panel into the centre, handles parked panels and respects pinned anchors', () => {
  const world = fresh();
  const result = world.execute('focus_window', { titleMatch: 'Blood Hunt' });
  assert.equal(result.ok, true);
  const bh = world.windows.find((win) => win.appId === 'bloodhunt');
  assert.equal(world.focusId, bh.id);
  assert.ok(Math.abs(bh.x) < 0.2, 'focused panel moved to the centre of the panoramic arc');
  assert.ok(Math.abs(bh.y) < 0.1);

  // app alias lookup
  const byId = world.execute('focus_window', { titleMatch: 'discord' });
  assert.equal(byId.ok, true);
  const discord = world.windows.find((win) => win.appId === 'discord');
  assert.equal(world.focusId, discord.id);

  // parked panel returns from the orbital dock on focus
  world.parkWindow(discord.id);
  assert.equal(discord.parked, true);
  const restored = world.execute('focus_window', { windowId: discord.id });
  assert.equal(restored.ok, true);
  assert.equal(discord.parked, false);
  assert.equal(world.focusId, discord.id);

  // pinned panel keeps its anchor position
  world.execute('pin_window', { windowId: 'youtube', anchorMode: 'world_6dof' });
  const yt = world.windows.find((win) => win.appId === 'youtube');
  const anchor = { x: yt.x, y: yt.y, z: yt.z };
  const focusPinned = world.execute('focus_window', { windowId: 'youtube' });
  assert.equal(focusPinned.ok, true);
  assert.deepEqual({ x: yt.x, y: yt.y, z: yt.z }, anchor);
  assert.equal(world.execute('focus_window', { titleMatch: 'TikTok' }).ok, false);
});

test('arrange_workspace supports all six layouts and honours curvature, radius and pinned anchors', () => {
  const world = fresh();
  world.execute('open_app', { target: 'plex' });
  world.execute('open_app', { target: 'spotify' });
  world.execute('open_app', { target: 'chrome' });
  assert.equal(world.windows.length, 6);

  const seen = new Set();
  for (const layout of ARRANGE_LAYOUTS) {
    const result = world.execute('arrange_workspace', { layout: layout.id });
    assert.equal(result.ok, true, `${layout.id}: ${result.message}`);
    assert.equal(world.layout, layout.id);
    assert.equal(result.result.arranged, 6);
    for (const win of world.windows) {
      assert.ok(Number.isFinite(win.x) && Number.isFinite(win.y) && Number.isFinite(win.z) && Number.isFinite(win.w));
    }
    seen.add(world.windows.map((win) => `${win.x.toFixed(2)},${win.y.toFixed(2)},${win.z.toFixed(2)}`).join('|'));
  }
  assert.equal(seen.size, 6, 'each layout produces a distinct spatial arrangement');

  // Carousel ring genuinely distributes panels around 360° (some behind the user)
  world.execute('arrange_workspace', { layout: 'carousel_ring' });
  assert.ok(world.windows.some((win) => win.z < 0), 'ring wraps behind the user');
  assert.ok(world.windows.every((win) => Math.hypot(win.x, win.z) > 1.8 && Math.hypot(win.x, win.z) < 2.8), 'ring radius ≈ 2.3m');

  // Curvature + radius overrides
  const curved = world.execute('arrange_workspace', { layout: 'panoramic_arc', curvatureDeg: 38, radiusMeters: 3.2 });
  assert.equal(curved.ok, true);
  for (const win of world.windows) {
    assert.equal(win.curve, 38);
    assert.ok(win.z <= 4.8 && win.z >= 1);
  }
  assert.equal(world.execute('arrange_workspace', { layout: 'panoramic_arc', radiusMeters: 'wide' }).ok, false);
  assert.equal(world.execute('arrange_workspace', { layout: 'panoramic_arc', curvatureDeg: 'curvy' }).ok, false);

  // Pinned panels are left untouched unless includePinned (recenter) is requested
  world.execute('arrange_workspace', { layout: 'panoramic_arc' });
  const discord = world.windows.find((win) => win.appId === 'discord');
  world.execute('pin_window', { windowId: discord.id, anchorMode: 'world_6dof' });
  const anchor = { x: discord.x, y: discord.y, z: discord.z };
  const pinnedArrange = world.execute('arrange_workspace', { layout: 'gaming_cockpit' });
  assert.equal(pinnedArrange.ok, true);
  assert.equal(pinnedArrange.result.arranged, 5);
  assert.equal(pinnedArrange.result.skipped, 1);
  assert.deepEqual({ x: discord.x, y: discord.y, z: discord.z }, anchor);
  assert.match(pinnedArrange.message, /pinned kept anchored/i);

  const recentered = world.execute('recenter_space', { includePinned: true });
  assert.equal(recentered.ok, true);
  assert.ok(discord.x !== anchor.x || discord.z !== anchor.z, 'included pinned anchor moved by recenter');
});

test('switch_mode applies every mode preset: dimming, refresh rate, curvature, layout and ensures its apps', () => {
  const world = fresh();

  const imax = world.execute('switch_mode', { mode: 'imax_cinema' });
  assert.equal(imax.ok, true);
  assert.equal(world.mode, 'imax_cinema');
  assert.equal(world.dimming, 5, 'IMAX auto-dims lenses to level 5');
  assert.equal(world.refreshHz, 90);
  assert.equal(world.layout, 'cinema_hero');
  const hero = world.windows.find((win) => win.id === world.focusId);
  assert.equal(hero.appId, 'youtube');
  assert.ok(hero.w >= 2.4 && hero.curve === 42, 'cinema hero is curved 42° and ultra-wide');
  assert.ok(world.windows.every((win) => win.curve === 42), 'mode curvature applied to all panels');

  const gaming = world.execute('switch_mode', { mode: 'hyper_gaming' });
  assert.equal(gaming.ok, true);
  assert.equal(world.mode, 'hyper_gaming');
  assert.equal(world.dimming, 4);
  assert.equal(world.refreshHz, 120);
  assert.equal(world.layout, 'gaming_cockpit');
  assert.ok(world.windows.some((win) => win.appId === 'dpin' && win.kind === 'dp_in_stream'), 'DP-In console added');
  assert.ok(world.windows.some((win) => win.appId === 'steamlink'), 'Steam Link added');
  assert.equal(world.windows.find((win) => win.id === world.focusId).appId, 'dpin', 'DP-In console is main cockpit feed');
  assert.ok(world.windows.every((win) => win.curve === 30));

  const focusPod = world.execute('switch_mode', { mode: 'focus_pod' });
  assert.equal(focusPod.ok, true);
  assert.equal(world.dimming, 3);
  assert.equal(world.refreshHz, 90);
  assert.equal(world.layout, 'stacked_focus');
  const primary = world.windows.find((win) => win.id === world.focusId);
  assert.ok(Math.abs(primary.x) < 0.01 && primary.w >= 1.4, 'primary panel centre stage');

  const party = world.execute('switch_mode', { mode: 'spatial_party' });
  assert.equal(party.ok, true);
  assert.equal(world.mode, 'spatial_party');
  assert.equal(world.dimming, 1);
  assert.equal(world.refreshHz, 90);
  assert.equal(world.layout, 'panoramic_arc');
  assert.equal(world.xr.worldId, 'blood-hunt');
  assert.equal(world.xr.immersive, true);
  assert.equal(world.xr.backdrop, 'crimson_nebula');
  assert.ok(world.windows.some((win) => win.kind === 'blood_xr_world'));

  const command = world.execute('switch_mode', { mode: 'command_center' });
  assert.equal(command.ok, true);
  assert.equal(world.mode, 'command_center');
  assert.equal(world.dimming, 2);
  assert.equal(world.refreshHz, 90);
  assert.equal(world.layout, 'panoramic_arc');

  // Empty world: modes can bootstrap their own apps
  const blank = fresh({ seed: false });
  assert.equal(blank.execute('switch_mode', { mode: 'imax_cinema' }).ok, true);
  assert.equal(blank.windows.length, 1);
  assert.equal(blank.windows[0].appId, 'youtube');
  const blank2 = fresh({ seed: false });
  blank2.execute('switch_mode', { mode: 'hyper_gaming' });
  assert.deepEqual(blank2.windows.map((win) => win.appId), ['dpin', 'steamlink']);
  const blank3 = fresh({ seed: false });
  blank3.execute('switch_mode', { mode: 'focus_pod' });
  assert.equal(blank3.windows.length, 0);
  assert.equal(blank3.layout, 'stacked_focus');
});

test('set_electrochromic_dimming, set_refresh_rate and set_display_brightness control the optics hardware model', () => {
  const world = fresh();
  for (let level = 0; level <= 5; level += 1) {
    const result = world.execute('set_electrochromic_dimming', { level });
    assert.equal(result.ok, true);
    assert.equal(world.dimming, level);
    assert.equal(world.autoDimming, false);
    assert.equal(result.result.level, level);
  }
  assert.equal(world.execute('set_electrochromic_dimming', { level: 9 }).result.level, 5, 'clamped to 5');
  assert.equal(world.execute('set_electrochromic_dimming', { level: -4 }).result.level, 0, 'clamped to 0');
  world.execute('switch_mode', { mode: 'focus_pod' });
  world.execute('set_electrochromic_dimming', { level: 0 });
  const auto = world.execute('set_electrochromic_dimming', { auto: true });
  assert.equal(auto.ok, true);
  assert.equal(world.autoDimming, true);
  assert.equal(world.dimming, MODE_BY_ID.focus_pod.defaultDimming, 'auto dimming follows the active mode preset');
  const query = world.execute('set_electrochromic_dimming', {});
  assert.equal(query.ok, true);
  assert.equal(query.result.level, 3);

  for (const hz of [72, 90, 120, 120, 72, 90]) {
    const result = world.execute('set_refresh_rate', { hz });
    assert.equal(result.ok, true);
    assert.equal(world.refreshHz, hz);
  }
  for (const [percent, expected, nits] of [[100, 100, 1050], [50, 50, 525], [1, 5, 53], [999, 100, 1050], [80, 80, 840]]) {
    const result = world.execute('set_display_brightness', { percent });
    assert.equal(result.ok, true);
    assert.equal(world.brightness, expected);
    assert.equal(result.result.nits, nits);
  }
  assert.equal(world.execute('set_display_brightness', {}).ok, false);
});

test('move_resize_window, pin_window and recenter_space respect bounds, anchors and direct helpers', () => {
  const world = fresh();
  const ytBefore = world.windows.find((win) => win.appId === 'youtube').w;
  const move = world.execute('move_resize_window', { windowId: 'youtube', x: -1.5, y: 0.3, z: 2.6, scale: 1.25, curveDeg: 35 });
  assert.equal(move.ok, true);
  const yt = world.windows.find((win) => win.appId === 'youtube');
  assert.equal(yt.x, -1.5);
  assert.equal(yt.y, 0.3);
  assert.equal(yt.z, 2.6);
  assert.equal(yt.curve, 35);
  assert.equal(yt.w, +(ytBefore * 1.25).toFixed(4));
  assert.equal(yt.manual, true);
  assert.equal(world.execute('move_resize_window', { windowId: 'panel-404', scale: 2 }).ok, false);

  const clamped = world.execute('move_resize_window', { windowId: 'discord', z: 99, scale: 50 });
  assert.equal(clamped.ok, true);
  const discord = world.windows.find((win) => win.appId === 'discord');
  assert.equal(discord.z, 5.0);
  assert.ok(discord.w <= 4.0);

  // 'focused' and app-id targets resolve
  world.setFocus(discord.id);
  const focusedMove = world.execute('move_resize_window', { windowId: 'focused', curveDeg: 12 });
  assert.equal(focusedMove.ok, true);
  assert.equal(discord.curve, 12);

  // pins: world 6DoF, head HUD, body follow + toggling + unpin hint
  const moveByApp = world.execute('move_resize_window', { windowId: 'discord', x: 0.4, scale: 1.0 });
  assert.equal(moveByApp.ok, true);
  assert.equal(discord.x, 0.4);
  assert.equal(world.execute('pin_window', { windowId: 'youtube', anchorMode: 'head_hud' }).ok, true);
  assert.equal(yt.pinned, true);
  assert.equal(yt.anchorMode, 'head_hud');
  assert.equal(world.execute('pin_window', { windowId: 'youtube', anchorMode: 'body_follow' }).ok, true);
  assert.equal(yt.pinned, true);
  assert.equal(yt.anchorMode, 'body_follow');
  const unpinnedByToggle = world.execute('pin_window', { windowId: 'youtube', anchorMode: 'body_follow' });
  assert.equal(unpinnedByToggle.result.pinned, false);
  assert.equal(yt.pinned, false);
  world.execute('pin_window', { windowId: 'youtube', anchorMode: 'world_6dof' });
  const unpinByHint = world.execute('pin_window', { windowId: 'youtube', anchorMode: 'world_6dof', unpin: true });
  assert.equal(unpinByHint.result.pinned, false);

  // recenter re-arranges manual panels and bumps recenterToken
  world.execute('pin_window', { windowId: 'youtube', anchorMode: 'world_6dof' });
  const tokenBefore = world.recenterToken;
  const recentered = world.execute('recenter_space', { includePinned: false });
  assert.equal(recentered.ok, true);
  assert.equal(world.recenterToken, tokenBefore + 1);
  assert.equal(recentered.result.panels, 2, 'pinned panel excluded');
  assert.equal(yt.manual, true, 'pinned panel stays anchored as-is');
  assert.ok(Math.abs(yt.x - 0.4) > 0.1, 'pinned panel was not moved by recenter');
  assert.equal(discord.manual, false, 'free manual panel returned to the layout');

  // direct manipulation helpers used by the pointer stage
  const moved = world.updateWindow(discord.id, { x: 0.9, y: 0.2, w: 0.8, curve: 15 });
  assert.equal(moved.manual, true);
  assert.equal(moved.w, 0.8);
  assert.equal(world.updateWindow('panel-404', { x: 1 }), null);
  assert.equal(world.togglePin(discord.id).pinned, true);
  assert.equal(world.togglePin(discord.id).pinned, false);
  assert.equal(world.setFocus(discord.id), true);
  assert.equal(world.focusId, discord.id);
});

test('park, unpark and close helpers manage the orbital dock and focus handoff', () => {
  const world = fresh();
  const yt = world.windows.find((win) => win.appId === 'youtube');
  const parked = world.parkWindow();
  assert.equal(parked.id, yt.id);
  assert.equal(yt.parked, true);
  assert.notEqual(world.focusId, yt.id, 'focus hands off to the next free panel');
  const restored = world.unparkWindow(yt.id);
  assert.equal(restored.id, yt.id);
  assert.equal(yt.parked, false);
  assert.equal(world.focusId, yt.id);
  assert.equal(world.unparkWindow(yt.id), null, 'already floating');
  assert.equal(world.parkWindow('panel-404'), null);

  // pinned panels are unpinned when wrist-flick parked
  world.togglePin(yt.id);
  assert.equal(yt.pinned, true);
  world.parkWindow(yt.id);
  assert.equal(yt.parked, true);
  assert.equal(yt.pinned, false);

  const closed = world.closeWindow(world.windows.find((win) => win.appId === 'discord').id);
  assert.equal(closed.appId, 'discord');
  assert.equal(world.closeWindow('panel-404'), null);
});

test('media_control, audio_control, gaming_profile and toggle_hand_rays cover their full parameter sets', () => {
  const world = fresh();
  const play = world.execute('media_control', { action: 'play' });
  assert.equal(play.ok, true);
  assert.equal(world.media.playing, true);
  const pause = world.execute('media_control', { action: 'pause' });
  assert.equal(pause.result.playing, false);
  assert.equal(world.execute('media_control', { action: 'toggle' }).result.playing, true);
  const next = world.execute('media_control', { action: 'next' });
  assert.equal(next.result.trackIndex, 1);
  assert.equal(next.result.position, 0);
  assert.equal(world.execute('media_control', { action: 'previous' }).result.trackIndex, 0);
  world.execute('media_control', { action: 'seek_forward', seconds: 30 });
  assert.equal(world.media.position, 30);
  world.execute('media_control', { action: 'seek_back', seconds: 45 });
  assert.equal(world.media.position, 0);
  world.execute('media_control', { action: 'seek_forward', seconds: 9999 });
  assert.equal(world.media.position, world.media.duration);
  assert.equal(world.execute('media_control', { action: 'toggle_subtitles' }).result.subtitles, false);
  assert.equal(world.execute('media_control', { action: 'toggle_ambient_glow' }).result.ambientGlow, false);
  assert.equal(world.execute('media_control', { action: 'explode' }).ok, false);

  const audio = world.execute('audio_control', { volumePercent: 140, mute: true, eqPreset: 'gaming_footsteps', spatialAnchorAudio: false });
  assert.equal(audio.ok, true);
  assert.equal(world.audio.volumePercent, 100);
  assert.equal(world.audio.muted, true);
  assert.equal(world.audio.eqPreset, 'gaming_footsteps');
  assert.equal(world.audio.spatialAnchorAudio, false);
  assert.equal(world.execute('audio_control', { volumePercent: -5, mute: false }).result.volumePercent, 0);
  assert.equal(world.execute('audio_control', {}).ok, false);
  assert.equal(world.execute('audio_control', { spatialAnchorAudio: 'yes' }).ok, false);

  const gaming = world.execute('gaming_profile', { dpInEnabled: false, lowLatencyMode: true, fpsOverlay: false, crosshairHud: false });
  assert.equal(gaming.ok, true);
  assert.deepEqual(world.gaming, { dpInEnabled: false, lowLatencyMode: true, fpsOverlay: false, crosshairHud: false });
  assert.equal(world.execute('gaming_profile', { fpsOverlay: 'on' }).ok, false);

  const hidden = world.execute('toggle_hand_rays', { raysVisible: false, palmMenuHand: 'both', puckTouchpadMode: 'scroll_wheel' });
  assert.equal(hidden.ok, true);
  assert.deepEqual(world.hands, { raysVisible: false, palmMenuHand: 'both', puckTouchpadMode: 'scroll_wheel' });
  const toggled = world.execute('toggle_hand_rays', {});
  assert.equal(toggled.result.raysVisible, true);
  world.execute('toggle_hand_rays', {});
  assert.equal(world.hands.raysVisible, false);
  assert.equal(world.execute('toggle_hand_rays', { palmMenuHand: 'third' }).ok, false);
  assert.equal(world.execute('toggle_hand_rays', { puckTouchpadMode: 'joystick' }).ok, false);
});

test('launch_blood_xr_world launches all seven worlds, reuses open windows and drives the Blood XR scene', () => {
  const world = fresh();
  const ids = ['blood-hunt', 'veinshot', 'mechanic-vr', 'bloodmart', 'hold-my-beer', 'interior-designer-vr', 'velour-hair-studio'];
  for (const id of ids) {
    const before = world.windows.length;
    const result = world.execute('launch_blood_xr_world', { worldId: id, immersive: true });
    assert.equal(result.ok, true, `${id}: ${result.message}`);
    assert.equal(world.xr.worldId, id);
    assert.equal(world.xr.immersive, true);
    assert.equal(world.xr.backdrop, WORLD_BY_ID[id].backdrop);
    assert.equal(world.xr.accentColorHex, WORLD_BY_ID[id].color);
    assert.ok(result.result.windowId);
    assert.equal(world.focusId, result.result.windowId);
    assert.equal(world.windows.some((win) => win.worldId === id), true);
    if (id === 'blood-hunt') assert.equal(world.windows.length, before, 'existing Blood Hunt panel is reused');
  }
  // relaunching the same world does not duplicate its window
  world.execute('arrange_workspace', { layout: 'panoramic_arc' });
  const count = world.windows.length;
  const relaunch = world.execute('launch_blood_xr_world', { worldId: 'blood-hunt', immersive: true });
  assert.equal(relaunch.ok, true);
  assert.equal(relaunch.result.created, false);
  assert.equal(world.windows.length, count);

  // bounded spatial container variant
  const bounded = world.execute('launch_blood_xr_world', { worldId: 'aura hub', immersive: false });
  assert.equal(bounded.ok, true);
  assert.equal(bounded.result.immersive, false);
  assert.equal(world.xr.worldId, 'aura-hub');
  assert.match(bounded.message, /bounded Spatial Container/);

  assert.equal(world.execute('launch_blood_xr_world', { worldId: 'pac-man' }).ok, false);
  assert.equal(world.execute('launch_blood_xr_world', {}).ok, false);
});

test('mutate_xr_scene live-edits backdrop, accent, grid and particles and boots Aura Hub when needed', () => {
  const world = fresh();
  const first = world.execute('mutate_xr_scene', { backdrop: 'crimson_nebula', gridIntensity: 0.8, accentColorHex: '#38BDF8', ambientParticles: true });
  assert.equal(first.ok, true);
  assert.equal(world.xr.worldId, 'aura-hub', 'editing a scene with no active world activates the Aura Hub stage');
  assert.equal(world.xr.immersive, true);
  assert.equal(world.xr.backdrop, 'crimson_nebula');
  assert.equal(world.xr.gridIntensity, 0.8);
  assert.equal(world.xr.accentColorHex, '#38bdf8');
  assert.equal(world.xr.ambientParticles, true);
  assert.equal(first.result.activatedStage, true);

  world.execute('launch_blood_xr_world', { worldId: 'mechanic-vr', immersive: true });
  const second = world.execute('mutate_xr_scene', { backdrop: 'cyber_deck', gridIntensity: 9, ambientParticles: false });
  assert.equal(second.ok, true);
  assert.equal(world.xr.worldId, 'mechanic-vr', 'existing world stays active');
  assert.equal(world.xr.backdrop, 'cyber_deck');
  assert.equal(world.xr.gridIntensity, 1);
  assert.equal(world.xr.ambientParticles, false);
  assert.equal(second.result.activatedStage, false);

  assert.equal(world.execute('mutate_xr_scene', {}).ok, false);
  assert.equal(world.execute('mutate_xr_scene', { accentColorHex: 'crimson' }).ok, false);
  assert.equal(world.execute('mutate_xr_scene', { backdrop: 'lava_lamp' }).ok, false);
  assert.equal(world.execute('mutate_xr_scene', { gridIntensity: 'dense' }).ok, false);
  assert.equal(world.execute('mutate_xr_scene', { ambientParticles: 'yes' }).ok, false);
});

test('set_voice_persona supports all 22 voices, language aliases, rate clamping and spatial captions', () => {
  const world = fresh();
  for (const voice of VOICES) {
    const result = world.execute('set_voice_persona', { voiceId: voice.id });
    assert.equal(result.ok, true, `${voice.id}: ${result.message}`);
    assert.equal(world.voice.voiceId, voice.id);
    assert.equal(world.voice.language, voice.locale);
    assert.equal(result.result.voiceName, voice.name);
  }
  // by display name (accent-insensitive)
  assert.equal(world.execute('set_voice_persona', { voiceId: 'Sofía' }).result.voiceId, 'sofia');
  assert.equal(world.voice.language, 'es');
  assert.equal(world.execute('set_voice_persona', { voiceId: 'camille' }).result.language, 'fr');

  // language aliases override the voice's default locale
  const british = world.execute('set_voice_persona', { language: 'British English' });
  assert.equal(british.ok, true);
  assert.equal(world.voice.language, 'en-GB');
  assert.equal(world.execute('set_voice_persona', { language: 'ja' }).result.language, 'ja');
  assert.equal(world.execute('set_voice_persona', { language: 'Klingon' }).ok, false);

  // rate clamps 0.75–1.5, captions toggle
  assert.equal(world.execute('set_voice_persona', { speechRate: 3 }).result.speechRate, 1.5);
  assert.equal(world.execute('set_voice_persona', { speechRate: 0.1 }).result.speechRate, 0.75);
  assert.equal(world.execute('set_voice_persona', { speechRate: 1.2 }).result.speechRate, 1.2);
  assert.equal(world.execute('set_voice_persona', { spatialCaptions: false }).result.spatialCaptions, false);
  assert.equal(world.voice.spatialCaptions, false);
  assert.equal(world.execute('set_voice_persona', { voiceId: 'jarvis' }).ok, false);
  assert.equal(world.execute('set_voice_persona', {}).ok, false);
});

test('start_voice_clone records the 5–8s clone request with language and local .mtv metadata', () => {
  const world = fresh();
  const result = world.execute('start_voice_clone', { voiceName: 'Midnight', language: 'French' });
  assert.equal(result.ok, true);
  assert.equal(world.voice.clone.name, 'Midnight');
  assert.equal(world.voice.clone.language, 'fr');
  assert.equal(world.voice.clone.format, '.mtv');
  assert.equal(world.voice.clone.model, 'NeuTTS Mini 1');
  assert.equal(world.voice.clone.status, 'recording');
  assert.ok(world.voice.clone.sampleSeconds >= 5 && world.voice.clone.sampleSeconds <= 8);
  assert.equal(world.voice.clone.id, 'clone-midnight');
  assert.match(result.message, /5–8s/);

  const unnamed = world.execute('start_voice_clone', {});
  assert.equal(unnamed.ok, false);
  assert.equal(world.execute('start_voice_clone', { voiceName: '   ' }).ok, false);
  assert.equal(world.execute('start_voice_clone', { voiceName: 'Test', language: 'Elvish' }).ok, false);
});

test('save/load workspace snapshots restore the complete spatial state', () => {
  const world = fresh();
  world.execute('open_app', { target: 'spotify' });
  world.execute('switch_mode', { mode: 'imax_cinema' });
  world.execute('set_electrochromic_dimming', { level: 4 });
  world.execute('customize_theme', { preset: 'prism_cyan', borderGlow: 0.9 });
  world.execute('set_voice_persona', { voiceId: 'haruka' });
  world.execute('launch_blood_xr_world', { worldId: 'veinshot', immersive: true });
  world.execute('pin_window', { windowId: 'youtube', anchorMode: 'head_hud' });
  world.execute('move_resize_window', { windowId: 'spotify', x: 0.7, curveDeg: 20 });

  const saved = world.execute('save_workspace_snapshot', { name: 'Cinema Night' });
  assert.equal(saved.ok, true);
  assert.equal(world.snapshots.has('Cinema Night'), true);
  const snapshot = JSON.parse(JSON.stringify(world.windows));
  const stateBefore = {
    mode: world.mode,
    layout: world.layout,
    dimming: world.dimming,
    refreshHz: world.refreshHz,
    brightness: world.brightness,
    theme: world.theme,
    borderGlow: world.borderGlow,
    focusId: world.focusId,
    xr: { ...world.xr },
    voice: { ...world.voice },
    gaming: { ...world.gaming },
    hands: { ...world.hands },
    audio: { ...world.audio },
    media: { ...world.media },
  };

  // Wreck the state thoroughly.
  world.execute('switch_mode', { mode: 'hyper_gaming' });
  world.execute('close_app', { closeAll: true });
  world.execute('set_electrochromic_dimming', { level: 0 });
  world.execute('customize_theme', { preset: 'neon_arcade', borderGlow: 0.2, panelOpacity: 0.5 });
  world.execute('set_voice_persona', { voiceId: 'oscar' });
  world.execute('mutate_xr_scene', { backdrop: 'midway' });
  assert.equal(world.execute('mutate_xr_scene', { backdrop: 'cyber_deck', gridIntensity: 0.2 }).ok, true);

  const loaded = world.execute('load_workspace_snapshot', { name: 'cinema night' });
  assert.equal(loaded.ok, true, loaded.message);
  assert.equal(world.mode, stateBefore.mode);
  assert.equal(world.layout, stateBefore.layout);
  assert.equal(world.dimming, stateBefore.dimming);
  assert.equal(world.refreshHz, stateBefore.refreshHz);
  assert.equal(world.brightness, stateBefore.brightness);
  assert.equal(world.theme, stateBefore.theme);
  assert.equal(world.borderGlow, stateBefore.borderGlow);
  assert.equal(world.focusId, stateBefore.focusId);
  assert.deepEqual(world.xr, stateBefore.xr);
  assert.deepEqual(world.voice, stateBefore.voice);
  assert.deepEqual(world.gaming, stateBefore.gaming);
  assert.deepEqual(world.hands, stateBefore.hands);
  assert.deepEqual(world.audio, stateBefore.audio);
  assert.deepEqual(world.media, stateBefore.media);
  assert.deepEqual(JSON.parse(JSON.stringify(world.windows)), snapshot);
  assert.equal(world.windows.find((win) => win.appId === 'youtube').pinned, true);
  assert.equal(world.windows.find((win) => win.appId === 'youtube').anchorMode, 'head_hud');

  // Overwriting with same name (case-insensitive) replaces the snapshot; new windows get fresh ids.
  world.execute('open_app', { target: 'discord' });
  world.execute('save_workspace_snapshot', { name: 'cinema night' });
  assert.equal([...world.snapshots.keys()].filter((key) => key.toLowerCase() === 'cinema night').length, 1);
  assert.equal(world.execute('save_workspace_snapshot', {}).ok, false);
  assert.equal(world.execute('load_workspace_snapshot', {}).ok, false);
  assert.match(world.execute('load_workspace_snapshot', { name: 'Nope' }).message, /No saved workspace/);
});

test('list_open_windows and capture_spatial_moment report accurate inventory and capture telemetry', () => {
  const world = fresh();
  const listed = world.execute('list_open_windows', {});
  assert.equal(listed.ok, true);
  assert.equal(listed.result.count, 3);
  assert.equal(listed.result.focusId, world.focusId);
  assert.equal(listed.result.mode, 'command_center');
  assert.equal(listed.result.layout, 'panoramic_arc');
  assert.equal(listed.result.refreshHz, 90);
  assert.equal(listed.result.windows.length, 3);
  const first = listed.result.windows[0];
  for (const key of ['id', 'title', 'appId', 'kind', 'x', 'y', 'z', 'widthMeters', 'heightMeters', 'aspectRatio', 'curveDeg', 'pinned', 'anchorMode', 'parked', 'focused']) {
    assert.ok(key in first, `window brief has ${key}`);
  }
  assert.equal(first.focused, true);

  world.parkWindow(world.focusId);
  const afterPark = world.execute('list_open_windows', {});
  assert.equal(afterPark.result.windows.filter((win) => win.parked).length, 1);
  assert.match(afterPark.message, /1 parked/);

  const empty = fresh({ seed: false });
  const emptyList = empty.execute('list_open_windows', {});
  assert.equal(emptyList.ok, true);
  assert.equal(emptyList.result.count, 0);
  assert.match(emptyList.message, /No floating panels/);

  const photo = world.execute('capture_spatial_moment', { kind: 'photo' });
  assert.equal(photo.ok, true);
  assert.equal(photo.result.filename, 'blood-aura-photo-001.png');
  assert.equal(world.captureCount, 1);
  const clip = world.execute('capture_spatial_moment', { kind: 'clip_15s' });
  assert.equal(clip.result.filename, 'blood-aura-clip-002.mp4');
  assert.equal(world.captureCount, 2);
  assert.equal(world.lastCapture.kind, 'clip_15s');
  assert.match(clip.message, /15-second spatial clip/);
  assert.match(photo.message, /privacy LED on/);
  assert.equal(world.execute('capture_spatial_moment', { kind: 'photo' }).result.filename, 'blood-aura-photo-003.png');
});

test('recenter_space and customize_theme behave across presets, glow and opacity bounds', () => {
  const world = fresh();
  world.execute('move_resize_window', { windowId: 'discord', x: 2.2, y: 0.9, z: 3.4, curveDeg: 50 });
  const token = world.recenterToken;
  const recentered = world.execute('recenter_space', {});
  assert.equal(recentered.ok, true);
  assert.equal(world.recenterToken, token + 1);
  assert.equal(recentered.result.panels, 3);
  const discord = world.windows.find((win) => win.appId === 'discord');
  assert.ok(discord.manual === false && discord.x < 1.3 && discord.z < 2.6, 'manual panel returned to the arc');

  for (const preset of Object.keys(THEMES)) {
    const result = world.execute('customize_theme', { preset });
    assert.equal(result.ok, true);
    assert.equal(world.theme, preset);
  }
  const custom = world.execute('customize_theme', { preset: 'pure_minimal', borderGlow: 5, panelOpacity: 0.1 });
  assert.equal(custom.ok, true);
  assert.equal(world.borderGlow, 1);
  assert.equal(world.panelOpacity, 0.4);
  const upper = world.execute('customize_theme', { borderGlow: 0.35, panelOpacity: 5 });
  assert.equal(world.borderGlow, 0.35);
  assert.equal(world.panelOpacity, 1);
  assert.equal(world.execute('customize_theme', {}).ok, false);
  assert.equal(world.execute('customize_theme', { borderGlow: 'bright' }).ok, false);
});

// ═══════════════════════════════════════════════════════════════════════════
// 5. Natural-language voice parser
// ═══════════════════════════════════════════════════════════════════════════

test('the six featured voice prompts map to the exact expected protocol tool calls', () => {
  // 1 — IMAX + dimming
  let calls = parseVoicePrompt(DEMO_PROMPTS[0]).toolCalls;
  assert.deepEqual(namesOf(calls), ['switch_mode', 'set_electrochromic_dimming']);
  assert.deepEqual(calls[0].arguments, { mode: 'imax_cinema' });
  assert.deepEqual(calls[1].arguments, { level: 5 });

  // 2 — multi-app open + gaming cockpit layout
  calls = parseVoicePrompt(DEMO_PROMPTS[1]).toolCalls;
  assert.deepEqual(namesOf(calls), ['open_app', 'open_app', 'open_app', 'arrange_workspace']);
  assert.deepEqual(calls.slice(0, 3).map((call) => call.arguments.target), ['discord', 'steamlink', 'bloodhunt']);
  assert.deepEqual(calls.slice(0, 3).map((call) => call.arguments.kind), ['android_app', 'android_app', 'blood_xr_world']);
  assert.deepEqual(calls[3].arguments, { layout: 'gaming_cockpit' });

  // 3 — 360 carousel
  calls = parseVoicePrompt(DEMO_PROMPTS[2]).toolCalls;
  assert.deepEqual(calls, [{ name: 'arrange_workspace', arguments: { layout: 'carousel_ring' } }]);

  // 4 — voice + theme
  calls = parseVoicePrompt(DEMO_PROMPTS[3]).toolCalls;
  assert.deepEqual(namesOf(calls), ['set_voice_persona', 'customize_theme']);
  assert.deepEqual(calls[0].arguments, { voiceId: 'amelia' });
  assert.deepEqual(calls[1].arguments, { preset: 'prism_cyan' });

  // 5 — Blood XR launch + live scene mutation
  calls = parseVoicePrompt(DEMO_PROMPTS[4]).toolCalls;
  assert.deepEqual(namesOf(calls), ['launch_blood_xr_world', 'mutate_xr_scene']);
  assert.deepEqual(calls[0].arguments, { worldId: 'blood-hunt', immersive: true });
  assert.deepEqual(calls[1].arguments, { backdrop: 'crimson_nebula' });

  // 6 — snapshot + recenter
  calls = parseVoicePrompt(DEMO_PROMPTS[5]).toolCalls;
  assert.deepEqual(namesOf(calls), ['save_workspace_snapshot', 'recenter_space']);
  assert.deepEqual(calls[0].arguments, { name: 'Cinema Night' });
  assert.deepEqual(calls[1].arguments, { includePinned: false });
});

test('running each featured prompt against a fresh world produces the expected spatial mutations and reply', () => {
  // 1
  let world = fresh();
  let run = runPrompt(world, DEMO_PROMPTS[0]);
  assert.equal(run.results.every((result) => result.ok), true);
  assert.equal(world.mode, 'imax_cinema');
  assert.equal(world.dimming, 5);
  assert.equal(world.layout, 'cinema_hero');
  let reply = buildAssistantReply(run.toolCalls, run.results, world);
  assert.match(reply, /IMAX Cinema engaged/);
  assert.match(reply, /full cinema blackout/i);

  // 2
  world = fresh();
  run = runPrompt(world, DEMO_PROMPTS[1]);
  assert.equal(run.results.every((result) => result.ok), true);
  assert.equal(world.layout, 'gaming_cockpit');
  assert.equal(world.windows.length, 6);
  for (const id of ['discord', 'steamlink', 'bloodhunt']) assert.ok(world.windows.some((win) => win.appId === id), `opened ${id}`);
  // main cockpit screen is a gameplay feed
  const main = world.windows.find((win) => win.id === world.focusId);
  assert.ok(['blood_xr_world', 'dp_in_stream'].includes(main.kind));
  reply = buildAssistantReply(run.toolCalls, run.results, world);
  assert.match(reply, /Opening Discord, Steam Link and Blood Hunt/);
  assert.match(reply, /gaming cockpit/i);

  // 3
  world = fresh();
  run = runPrompt(world, DEMO_PROMPTS[2]);
  assert.equal(run.results.every((result) => result.ok), true);
  assert.equal(world.layout, 'carousel_ring');
  assert.ok(world.windows.some((win) => win.z < 0), '360° ring');
  reply = buildAssistantReply(run.toolCalls, run.results, world);
  assert.match(reply, /360° carousel ring/);

  // 4
  world = fresh();
  run = runPrompt(world, DEMO_PROMPTS[3]);
  assert.equal(run.results.every((result) => result.ok), true);
  assert.equal(world.voice.voiceId, 'amelia');
  assert.equal(world.theme, 'prism_cyan');
  reply = buildAssistantReply(run.toolCalls, run.results, world);
  assert.match(reply, /Voice switched to Amelia/);
  assert.match(reply, /Theme switched to Prism Cyan/);

  // 5
  world = fresh();
  run = runPrompt(world, DEMO_PROMPTS[4]);
  assert.equal(run.results.every((result) => result.ok), true);
  assert.equal(world.xr.worldId, 'blood-hunt');
  assert.equal(world.xr.immersive, true);
  assert.equal(world.xr.backdrop, 'crimson_nebula');
  assert.equal(world.xr.accentColorHex, '#ff2e58');
  assert.equal(world.windows.filter((win) => win.appId === 'bloodhunt').length, 1, 'existing Blood Hunt window reused');
  reply = buildAssistantReply(run.toolCalls, run.results, world);
  assert.match(reply, /Blood Hunt is live in Full Space immersion/);
  assert.match(reply, /Crimson Nebula/);

  // 6
  world = fresh();
  run = runPrompt(world, DEMO_PROMPTS[5]);
  assert.equal(run.results.every((result) => result.ok), true);
  assert.ok(world.snapshots.has('Cinema Night'));
  assert.equal(world.recenterToken, 1);
  reply = buildAssistantReply(run.toolCalls, run.results, world);
  assert.match(reply, /Saved workspace “Cinema Night”/);
  assert.match(reply, /Recentered the spatial origin/);

  // Saved "Cinema Night" works right away
  world.execute('switch_mode', { mode: 'hyper_gaming' });
  const loaded = world.execute('load_workspace_snapshot', { name: 'Cinema Night' });
  assert.equal(loaded.ok, true);
  assert.equal(world.mode, 'command_center');
});

test('all 24 protocol commands are reachable through natural language', () => {
  const utterances = [
    'Open YouTube and Discord',
    'Close Discord',
    'Focus Spotify',
    'Arrange all apps in a tiered wall',
    'Make YouTube bigger and curve it to 35 degrees',
    'Pin Discord to a head HUD',
    'Switch to Hyper Gaming',
    'Dim the lenses to 4',
    'Set refresh rate to 120',
    'Set brightness to 80',
    'Play and seek forward 10 seconds',
    'Set volume to 60 and cinema bass',
    'Launch Veinshot world',
    'Make the scene a cyber deck with grid 70% and particles on',
    'Enable low latency and show the FPS overlay and crosshair',
    'Switch voice to Camille and speak in French',
    'Clone my voice as Midnight',
    'Save this workspace as Studio Night',
    'Load workspace Studio Night',
    'Recenter everything including pinned anchors',
    'Show hand rays',
    'Change theme to Obsidian Gold and glow to 80%',
    'List open windows',
    'Take a photo',
  ];
  const reached = new Set();
  for (const utterance of utterances) {
    for (const call of parseVoicePrompt(utterance).toolCalls) {
      reached.add(call.name);
      assert.ok(COMMAND_NAMES.includes(call.name), `emitted command is in protocol: ${call.name}`);
    }
  }
  assert.deepEqual([...reached].sort(), [...COMMAND_NAMES].sort());
  // Every one of those utterances must also execute cleanly on a seeded world (or fail gracefully on missing panels).
  const world = fresh();
  for (const utterance of utterances) {
    const { toolCalls } = parseVoicePrompt(utterance);
    assert.ok(toolCalls.length >= 1, `utterance produced a call: ${utterance}`);
    for (const call of toolCalls) world.execute(call.name, call.arguments, { source: 'voice' });
  }
});

test('parser understands app scoping, aliases, synthetic apps, URLs and focus/close/focus-window nuances', () => {
  assert.deepEqual(namesOf(parseVoicePrompt('Open YouTube, Discord, and Spotify').toolCalls), ['open_app', 'open_app', 'open_app']);
  assert.deepEqual(parseVoicePrompt('Open YouTube, Discord, and Spotify').toolCalls.map((call) => call.arguments.target), ['youtube', 'discord', 'spotify']);

  // close and open in the same sentence keep their own scopes
  let calls = parseVoicePrompt('Open Spotify and close Discord').toolCalls;
  assert.deepEqual(namesOf(calls), ['close_app', 'open_app']);
  assert.deepEqual(calls[0].arguments, { titleMatch: 'Discord' });
  assert.equal(calls[1].arguments.target, 'spotify');

  calls = parseVoicePrompt('Close Discord and open Spotify').toolCalls;
  assert.deepEqual(calls.map((call) => call.name), ['close_app', 'open_app']);
  assert.equal(calls[1].arguments.target, 'spotify');

  assert.deepEqual(parseVoicePrompt('Close all windows').toolCalls, [{ name: 'close_app', arguments: { closeAll: true } }]);
  assert.deepEqual(parseVoicePrompt('Close it').toolCalls, [{ name: 'close_app', arguments: {} }]);
  assert.deepEqual(parseVoicePrompt('Focus Spotify').toolCalls, [{ name: 'focus_window', arguments: { titleMatch: 'Spotify' } }]);

  // "Switch to YouTube Cinema" is a focus action, never the IMAX mode
  calls = parseVoicePrompt('Switch to YouTube Cinema').toolCalls;
  assert.deepEqual(namesOf(calls), ['focus_window']);
  assert.equal(calls[0].arguments.titleMatch, 'YouTube Cinema');

  // aliases and punctuation
  assert.equal(parseVoicePrompt('Open VS Code').toolCalls[0].arguments.target, 'vscode');
  assert.equal(parseVoicePrompt('Open DP-In Console').toolCalls[0].arguments.target, 'dpin');
  assert.equal(parseVoicePrompt('Open DP-In Console').toolCalls[0].arguments.kind, 'dp_in_stream');
  assert.equal(parseVoicePrompt('Open Aura Hub').toolCalls[0].arguments.target, 'aurahub');
  assert.equal(parseVoicePrompt('Play Blood Hunt').toolCalls.length, 1);
  assert.equal(parseVoicePrompt('Play Blood Hunt').toolCalls[0].name, 'open_app');
  assert.equal(parseVoicePrompt('Bring up YouTube').toolCalls[0].name, 'open_app');

  // unknown Android app and web URLs fall through to synthetic panels
  calls = parseVoicePrompt('Open a calculator and dim the lenses to 3').toolCalls;
  assert.deepEqual(namesOf(calls), ['open_app', 'set_electrochromic_dimming']);
  assert.deepEqual(calls[0].arguments, { target: 'calculator', kind: 'android_app', slot: 'auto' });
  assert.deepEqual(calls[1].arguments, { level: 3 });
  calls = parseVoicePrompt('Open github.com').toolCalls;
  assert.deepEqual(calls[0].arguments, { target: 'github.com', kind: 'web_panel', slot: 'auto' });
  calls = parseVoicePrompt('Open https://bloodxr.com/demo').toolCalls;
  assert.deepEqual(calls[0].arguments, { target: 'https://bloodxr.com/demo', kind: 'web_panel', slot: 'auto' });
  const world = fresh();
  const opened = world.execute('open_app', parseVoicePrompt('Open github.com').toolCalls[0].arguments);
  assert.equal(opened.ok, true);
  assert.ok(world.windows.some((win) => win.url === 'https://github.com/' && win.kind === 'web_panel'));
});

test('parser handles panel transforms (pin, unpin, resize, curve, move) for all anchor and direction modes', () => {
  assert.deepEqual(parseVoicePrompt('Pin Discord to a head HUD').toolCalls, [{ name: 'pin_window', arguments: { windowId: 'discord', anchorMode: 'head_hud' } }]);
  assert.deepEqual(parseVoicePrompt('Pin YouTube to a body follow anchor').toolCalls, [{ name: 'pin_window', arguments: { windowId: 'youtube', anchorMode: 'body_follow' } }]);
  assert.deepEqual(parseVoicePrompt('Pin this panel to 6DoF').toolCalls, [{ name: 'pin_window', arguments: { windowId: 'focused', anchorMode: 'world_6dof' } }]);
  assert.deepEqual(parseVoicePrompt('Unpin Discord').toolCalls[0].arguments, { windowId: 'discord', anchorMode: 'world_6dof', unpin: true });

  assert.deepEqual(parseVoicePrompt('Make YouTube bigger').toolCalls, [{ name: 'move_resize_window', arguments: { windowId: 'youtube', scale: 1.25 } }]);
  assert.deepEqual(parseVoicePrompt('Shrink the Spotify panel').toolCalls, [{ name: 'move_resize_window', arguments: { windowId: 'spotify', scale: 0.8 } }]);
  assert.deepEqual(parseVoicePrompt('Double the size of the Spotify panel').toolCalls, [{ name: 'move_resize_window', arguments: { windowId: 'spotify', scale: 2 } }]);
  assert.deepEqual(parseVoicePrompt('Resize Spotify to 1.5x').toolCalls, [{ name: 'move_resize_window', arguments: { windowId: 'spotify', scale: 1.5 } }]);
  assert.deepEqual(parseVoicePrompt('Curve the YouTube screen to 40 degrees').toolCalls, [{ name: 'move_resize_window', arguments: { windowId: 'youtube', curveDeg: 40 } }]);
  assert.deepEqual(parseVoicePrompt('Flatten the screen').toolCalls, [{ name: 'move_resize_window', arguments: { windowId: 'focused', curveDeg: 0 } }]);
  const move = parseVoicePrompt('Move Spotify to the left and closer').toolCalls[0];
  assert.equal(move.name, 'move_resize_window');
  assert.deepEqual(move.arguments, { windowId: 'spotify', x: -1.15, z: 1.6 });
  const down = parseVoicePrompt('Push the Discord panel back and to the right').toolCalls[0];
  assert.deepEqual(down.arguments, { windowId: 'discord', x: 1.15, z: 3.0 });

  // Execution: "Open Discord and pin it" opens then pins the new focused panel
  const world = fresh();
  const run = runPrompt(world, 'Open Discord and pin it to 6DoF');
  assert.deepEqual(namesOf(run.toolCalls), ['open_app', 'pin_window']);
  assert.equal(run.results.every((result) => result.ok), true);
  const newest = world.windows[world.windows.length - 1];
  assert.equal(newest.appId, 'discord');
  assert.equal(newest.pinned, true);

  const ytBefore = world.windows.find((win) => win.appId === 'youtube');
  const widthBefore = ytBefore.w;
  const run2 = runPrompt(world, 'Curve the YouTube screen to 40 degrees and make it bigger');
  assert.equal(run2.results.every((result) => result.ok), true);
  assert.deepEqual(namesOf(run2.toolCalls), ['move_resize_window']);
  assert.deepEqual(run2.toolCalls[0].arguments, { windowId: 'youtube', scale: 1.25, curveDeg: 40 });
  const yt = world.windows.find((win) => win.appId === 'youtube');
  assert.equal(yt.curve, 40);
  assert.ok(Math.abs(yt.w - widthBefore * 1.25) < 0.01, 'bigger scales the panel by 1.25×');
  const reply = buildAssistantReply(run2.toolCalls, run2.results, world);
  assert.match(reply, /Adjusted YouTube Cinema/);
  assert.match(reply, /40° curve/);
});

test('parser covers hardware, media, audio, gaming, voice, theme, scene, snapshot, hand, list and capture intents', () => {
  // hardware / display
  assert.deepEqual(parseVoicePrompt('Switch to IMAX Cinema and dim lenses to 5').toolCalls[1].arguments, { level: 5 });
  assert.deepEqual(parseVoicePrompt('Auto dim the lenses').toolCalls, [{ name: 'set_electrochromic_dimming', arguments: { auto: true } }]);
  assert.deepEqual(parseVoicePrompt('Blackout the lenses').toolCalls, [{ name: 'set_electrochromic_dimming', arguments: { level: 5 } }]);
  assert.deepEqual(parseVoicePrompt('Clear passthrough').toolCalls[0], { name: 'set_electrochromic_dimming', arguments: { level: 0 } });
  assert.deepEqual(parseVoicePrompt('Set refresh rate to 72').toolCalls, [{ name: 'set_refresh_rate', arguments: { hz: 72 } }]);
  assert.deepEqual(parseVoicePrompt('120 Hz please').toolCalls, [{ name: 'set_refresh_rate', arguments: { hz: 120 } }]);
  assert.deepEqual(parseVoicePrompt('Set brightness to 80').toolCalls, [{ name: 'set_display_brightness', arguments: { percent: 80 } }]);
  assert.deepEqual(parseVoicePrompt('Max brightness').toolCalls, [{ name: 'set_display_brightness', arguments: { percent: 100 } }]);

  // media
  assert.deepEqual(parseVoicePrompt('Play').toolCalls, [{ name: 'media_control', arguments: { action: 'play' } }]);
  assert.deepEqual(parseVoicePrompt('Pause').toolCalls, [{ name: 'media_control', arguments: { action: 'pause' } }]);
  assert.deepEqual(parseVoicePrompt('Next track').toolCalls, [{ name: 'media_control', arguments: { action: 'next' } }]);
  assert.deepEqual(parseVoicePrompt('Previous track').toolCalls, [{ name: 'media_control', arguments: { action: 'previous' } }]);
  assert.deepEqual(parseVoicePrompt('Seek forward 30 seconds').toolCalls, [{ name: 'media_control', arguments: { action: 'seek_forward', seconds: 30 } }]);
  assert.deepEqual(parseVoicePrompt('Seek back 15s').toolCalls, [{ name: 'media_control', arguments: { action: 'seek_back', seconds: 15 } }]);
  assert.deepEqual(parseVoicePrompt('Toggle subtitles').toolCalls, [{ name: 'media_control', arguments: { action: 'toggle_subtitles' } }]);
  assert.deepEqual(parseVoicePrompt('Turn off ambient glow').toolCalls, [{ name: 'media_control', arguments: { action: 'toggle_ambient_glow' } }]);
  assert.deepEqual(parseVoicePrompt('Open Spotify and play').toolCalls.map((call) => call.name), ['open_app', 'media_control']);

  // audio
  assert.deepEqual(parseVoicePrompt('Set volume to 60').toolCalls, [{ name: 'audio_control', arguments: { volumePercent: 60 } }]);
  assert.deepEqual(parseVoicePrompt('Mute').toolCalls, [{ name: 'audio_control', arguments: { mute: true } }]);
  assert.deepEqual(parseVoicePrompt('Unmute').toolCalls, [{ name: 'audio_control', arguments: { mute: false } }]);
  assert.deepEqual(parseVoicePrompt('Switch to cinema bass').toolCalls, [{ name: 'audio_control', arguments: { eqPreset: 'cinema_bass' } }]);
  assert.deepEqual(parseVoicePrompt('Use gaming footsteps EQ').toolCalls, [{ name: 'audio_control', arguments: { eqPreset: 'gaming_footsteps' } }]);
  assert.deepEqual(parseVoicePrompt('Turn off spatial anchor audio').toolCalls, [{ name: 'audio_control', arguments: { spatialAnchorAudio: false } }]);

  // gaming
  assert.deepEqual(parseVoicePrompt('Enable low latency mode and show the FPS overlay and crosshair').toolCalls, [
    { name: 'gaming_profile', arguments: { fpsOverlay: true, crosshairHud: true, lowLatencyMode: true } },
  ]);
  assert.deepEqual(parseVoicePrompt('Disable crosshair and turn off FPS overlay').toolCalls, [
    { name: 'gaming_profile', arguments: { fpsOverlay: false, crosshairHud: false } },
  ]);
  assert.deepEqual(parseVoicePrompt('Enable DP-In passthrough').toolCalls, [{ name: 'gaming_profile', arguments: { dpInEnabled: true } }]);

  // voice persona + captions + rate + clone
  assert.deepEqual(parseVoicePrompt('Turn off spatial captions').toolCalls, [{ name: 'set_voice_persona', arguments: { spatialCaptions: false } }]);
  assert.deepEqual(parseVoicePrompt('Speak French').toolCalls, [{ name: 'set_voice_persona', arguments: { language: 'fr' } }]);
  assert.deepEqual(parseVoicePrompt('Set speech rate to 1.2').toolCalls, [{ name: 'set_voice_persona', arguments: { speechRate: 1.2 } }]);
  assert.deepEqual(parseVoicePrompt('Switch to Haruka and speak Japanese').toolCalls, [{ name: 'set_voice_persona', arguments: { language: 'ja', voiceId: 'haruka' } }]);
  assert.deepEqual(parseVoicePrompt('Clone my voice as Midnight').toolCalls, [{ name: 'start_voice_clone', arguments: { voiceName: 'Midnight' } }]);
  assert.deepEqual(parseVoicePrompt('Clone my voice as Midnight and speak in French').toolCalls, [{ name: 'start_voice_clone', arguments: { voiceName: 'Midnight', language: 'fr' } }]);
  assert.deepEqual(parseVoicePrompt('Clone my voice as Amelia').toolCalls, [{ name: 'start_voice_clone', arguments: { voiceName: 'Amelia' } }]);

  // theme + glow + opacity
  assert.deepEqual(parseVoicePrompt('Change theme to Obsidian Gold and glow to 80%').toolCalls, [{ name: 'customize_theme', arguments: { preset: 'obsidian_gold', borderGlow: 0.8 } }]);
  assert.deepEqual(parseVoicePrompt('Set panel opacity to 0.8').toolCalls, [{ name: 'customize_theme', arguments: { panelOpacity: 0.8 } }]);
  assert.deepEqual(parseVoicePrompt('Use the Neon Arcade theme').toolCalls, [{ name: 'customize_theme', arguments: { preset: 'neon_arcade' } }]);

  // scene mutation
  assert.deepEqual(parseVoicePrompt('Make the scene a cyber deck with grid 70% and particles off').toolCalls, [
    { name: 'mutate_xr_scene', arguments: { backdrop: 'cyber_deck', gridIntensity: 0.7, ambientParticles: false } },
  ]);
  assert.deepEqual(parseVoicePrompt('Make the scene a crimson nebula with cyan accent').toolCalls, [
    { name: 'mutate_xr_scene', arguments: { backdrop: 'crimson_nebula', accentColorHex: '#38bdf8' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Switch the backdrop to midnight cinema').toolCalls, [
    { name: 'mutate_xr_scene', arguments: { backdrop: 'midnight_cinema' } },
  ]);

  // snapshots
  assert.deepEqual(parseVoicePrompt('Load workspace Studio Night').toolCalls, [{ name: 'load_workspace_snapshot', arguments: { name: 'Studio Night' } }]);
  assert.deepEqual(parseVoicePrompt('Restore the saved workspace called Studio Night').toolCalls, [{ name: 'load_workspace_snapshot', arguments: { name: 'Studio Night' } }]);
  assert.deepEqual(parseVoicePrompt('Save this workspace as Work Mode 2').toolCalls, [{ name: 'save_workspace_snapshot', arguments: { name: 'Work Mode 2' } }]);

  // recenter + hands
  assert.deepEqual(parseVoicePrompt('Recenter my view').toolCalls, [{ name: 'recenter_space', arguments: { includePinned: false } }]);
  assert.deepEqual(parseVoicePrompt('Recenter everything including pinned anchors').toolCalls, [{ name: 'recenter_space', arguments: { includePinned: true } }]);
  assert.deepEqual(parseVoicePrompt('Show hand rays').toolCalls, [{ name: 'toggle_hand_rays', arguments: { raysVisible: true } }]);
  assert.deepEqual(parseVoicePrompt('Hide hand rays').toolCalls, [{ name: 'toggle_hand_rays', arguments: { raysVisible: false } }]);
  assert.deepEqual(parseVoicePrompt('Toggle hand rays').toolCalls, [{ name: 'toggle_hand_rays', arguments: {} }]);
  assert.deepEqual(parseVoicePrompt('Use my right hand for the palm menu and switch the puck to scroll wheel').toolCalls, [
    { name: 'toggle_hand_rays', arguments: { palmMenuHand: 'right', puckTouchpadMode: 'scroll_wheel' } },
  ]);

  // list + capture
  assert.deepEqual(parseVoicePrompt("What's open?").toolCalls, [{ name: 'list_open_windows', arguments: {} }]);
  assert.deepEqual(parseVoicePrompt('List open windows').toolCalls, [{ name: 'list_open_windows', arguments: {} }]);
  assert.deepEqual(parseVoicePrompt('Take a photo').toolCalls, [{ name: 'capture_spatial_moment', arguments: { kind: 'photo' } }]);
  assert.deepEqual(parseVoicePrompt('Capture a 15 second clip').toolCalls, [{ name: 'capture_spatial_moment', arguments: { kind: 'clip_15s' } }]);
  assert.deepEqual(parseVoicePrompt('Record a 15-second clip').toolCalls, [{ name: 'capture_spatial_moment', arguments: { kind: 'clip_15s' } }]);
});

test('parser handles all five mode phrasings, empty input and unknown text gracefully', () => {
  assert.deepEqual(parseVoicePrompt('Switch to Command Center').toolCalls, [{ name: 'switch_mode', arguments: { mode: 'command_center' } }]);
  assert.deepEqual(parseVoicePrompt('Switch to IMAX Cinema').toolCalls, [{ name: 'switch_mode', arguments: { mode: 'imax_cinema' } }]);
  assert.deepEqual(parseVoicePrompt('Go into Hyper Gaming').toolCalls, [{ name: 'switch_mode', arguments: { mode: 'hyper_gaming' } }]);
  assert.deepEqual(parseVoicePrompt('Take me to Focus Pod').toolCalls, [{ name: 'switch_mode', arguments: { mode: 'focus_pod' } }]);
  assert.deepEqual(parseVoicePrompt('Switch to Spatial Sandbox').toolCalls, [{ name: 'switch_mode', arguments: { mode: 'spatial_party' } }]);
  assert.deepEqual(parseVoicePrompt('Switch to the spatial party mode').toolCalls, [{ name: 'switch_mode', arguments: { mode: 'spatial_party' } }]);
  assert.deepEqual(parseVoicePrompt('Make it a movie mode').toolCalls, [{ name: 'switch_mode', arguments: { mode: 'imax_cinema' } }]);

  for (const empty of ['', '   ', null, undefined]) {
    const parsed = parseVoicePrompt(empty);
    assert.deepEqual(parsed.toolCalls, []);
  }
  assert.deepEqual(parseVoicePrompt('Let there be light').toolCalls, []);
  const fallback = buildAssistantReply([], [], fresh());
  assert.match(fallback, /didn't catch a spatial tool call/);
  assert.match(fallback, /IMAX Cinema/);
  assert.equal(normalizePrompt('  Open   YOU-TUBE  '), 'open you-tube');
  assert.equal(findAppMentions('Open Steam Link and YouTube').length, 2);
});

test('parser + world round-trip: save, mutate and restore via natural language', () => {
  const world = fresh();
  runPrompt(world, 'Open Discord, Steam Link, and Blood Hunt in a gaming cockpit');
  runPrompt(world, 'Save this workspace as Gaming Night');
  const windowsSnapshot = JSON.stringify(world.windows);
  const layoutBefore = world.layout;
  assert.equal(layoutBefore, 'gaming_cockpit');

  runPrompt(world, 'Switch to Focus Pod');
  runPrompt(world, 'Change theme to Obsidian Gold and dim lenses to 2');
  runPrompt(world, 'Close Discord');
  assert.notEqual(JSON.stringify(world.windows), windowsSnapshot);

  const restored = runPrompt(world, 'Load workspace Gaming Night');
  assert.equal(restored.results.every((result) => result.ok), true);
  assert.equal(world.layout, 'gaming_cockpit');
  assert.equal(world.mode, 'command_center');
  assert.equal(JSON.stringify(world.windows), windowsSnapshot);

  // Unknown workspace yields a helpful failure reply, not a crash
  const failed = runPrompt(world, 'Load workspace Does Not Exist');
  assert.equal(failed.results[0].ok, false);
  const reply = buildAssistantReply(failed.toolCalls, failed.results, world);
  assert.match(reply, /bounced/);
  assert.match(reply, /No saved workspace/);
});

test('buildAssistantReply handles grouped opens, >4 calls, failures and arbitrary call names', () => {
  const world = fresh();
  const calls = [
    { name: 'open_app', arguments: { target: 'youtube' } },
    { name: 'open_app', arguments: { target: 'plex' } },
    { name: 'open_app', arguments: { target: 'spotify' } },
    { name: 'unknown_tool', arguments: {} },
  ];
  const results = calls.map((call) => world.execute(call.name, call.arguments));
  const reply = buildAssistantReply(calls, results, world);
  assert.match(reply, /Opening YouTube Cinema, Plex and Spotify/);
  assert.match(reply, /bounced/);
  assert.match(reply, /Unknown protocol command/);

  const many = [];
  const manyResults = [];
  for (const text of ['Dim lenses to 3', 'Set refresh rate to 120', 'Set brightness to 70', 'Take a photo', 'Show hand rays']) {
    const { toolCalls } = parseVoicePrompt(text);
    many.push(...toolCalls);
    manyResults.push(...toolCalls.map((call) => world.execute(call.name, call.arguments)));
  }
  const summary = buildAssistantReply(many, manyResults, world);
  assert.match(summary, /Plus \d+ more adjustments?\.$/);
  assert.ok(summary.length < 520);
});

// ═══════════════════════════════════════════════════════════════════════════
// 6. verify-site, preview server & package scripts
// ═══════════════════════════════════════════════════════════════════════════

test('verify-site passes every check with complete protocol coverage', async () => {
  const result = await verifySite({ quiet: true });
  assert.equal(result.ok, true, `verify-site failures: ${result.errors.map((error) => `${error.label} (${error.detail})`).join('; ')}`);
  assert.equal(result.errors.length, 0);
  assert.ok(result.checks.length >= 50, `ran ${result.checks.length} checks`);
  assert.ok(result.checks.every((check) => check.ok));
  assert.equal(result.stats.commands, 24);
  assert.equal(result.stats.modes, 5);
  assert.equal(result.stats.voices, 22);
  assert.equal(result.stats.languages, 9);
  assert.equal(result.stats.worlds, 7);
  assert.ok(result.stats.localRefs >= 8);
  assert.ok(result.stats.jsImports >= 10);
});

test('verify-site detects broken references, duplicate ids and missing protocol coverage', async () => {
  const temp = mkdtempSync(join(tmpdir(), 'blood-aura-verify-'));
  try {
    // Build a minimal broken site by copying the real site with targeted sabotage.
    const siteCopy = join(temp, 'site');
    cpSync(SITE, siteCopy, { recursive: true });
    writeFileSync(join(siteCopy, 'sw.js'), 'export default 42;');
    writeFileSync(join(siteCopy, 'js', 'broken-module.js'), 'export class {}');
    const indexPath = join(siteCopy, 'index.html');
    let brokenHtml = readFileSync(indexPath, 'utf8');
    brokenHtml = brokenHtml.replace('./styles/tokens.css', './styles/does-not-exist.css');
    brokenHtml = brokenHtml.replace('href="#playground"', 'href="#missing-anchor"');
    brokenHtml = brokenHtml.replace('</body>', '<div id="duplicate-id"></div><div id="duplicate-id"></div></body>');
    writeFileSync(indexPath, brokenHtml);

    const result = await verifySite({ root: temp, siteDir: siteCopy, quiet: true });
    assert.equal(result.ok, false);
    const labels = result.errors.map((error) => `${error.label} ${error.detail}`).join('\n');
    assert.match(labels, /local asset references resolve|does-not-exist/);
    assert.match(labels, /in-page anchor links resolve|missing-anchor/);
    assert.match(labels, /HTML ids are unique|duplicate-id/);
    assert.match(labels, /site\/sw\.js.*classic script/);
    assert.match(labels, /broken-module\.js: .+/);
    // Canonical copies live outside the temp root, so those checks should skip rather than error.
    assert.ok(!labels.includes('site/assets/icon.svg matches'));
  } finally {
    rmSync(temp, { recursive: true, force: true });
  }
});

test('serve-site serves the real site with correct MIME types, HEAD support and path containment', async () => {
  const server = createStaticServer({ root: SITE });
  await new Promise((resolveReady, rejectReady) => {
    server.once('error', rejectReady);
    server.listen(0, '127.0.0.1', resolveReady);
  });
  const { port } = server.address();
  const base = `http://127.0.0.1:${port}`;
  try {
    const home = await fetch(`${base}/`);
    assert.equal(home.status, 200);
    assert.match(home.headers.get('content-type'), /text\/html/);
    assert.equal(home.headers.get('x-content-type-options'), 'nosniff');
    assert.equal(home.headers.get('cache-control'), 'no-cache');
    const homeText = await home.text();
    assert.ok(homeText.includes('Your room is the screen'));
    assert.ok(homeText.includes('./js/site.js'));

    const head = await fetch(`${base}/index.html`, { method: 'HEAD' });
    assert.equal(head.status, 200);
    assert.match(head.headers.get('content-type'), /text\/html/);
    assert.equal(await head.text(), '');

    const expectations = [
      ['/styles/simulator.css', /text\/css/],
      ['/styles/tokens.css', /text\/css/],
      ['/js/simulator.js', /javascript/],
      ['/js/voice-parser.js', /javascript/],
      ['/assets/icon.svg', /image\/svg\+xml/],
      ['/assets/aura_commands.json', /application\/json/],
    ];
    for (const [path, mime] of expectations) {
      const response = await fetch(`${base}${path}`);
      assert.equal(response.status, 200, `${path} status`);
      assert.match(response.headers.get('content-type'), mime, `${path} MIME`);
      assert.ok((await response.arrayBuffer()).byteLength > 100);
    }

    // Optional built XR engine (generated by tools/build-xr.mjs)
    const wasmResponse = await fetch(`${base}/xr/blood-aura.wasm`);
    if (existsSync(join(SITE, 'xr', 'blood-aura.wasm'))) {
      assert.equal(wasmResponse.status, 200);
      assert.match(wasmResponse.headers.get('content-type'), /application\/wasm/);
      const buffer = await wasmResponse.arrayBuffer();
      assert.ok(buffer.byteLength > 1024);
      assert.equal(WebAssembly.validate(buffer), true, 'served Blood XR wasm validates');
    } else {
      assert.equal(wasmResponse.status, 404);
    }

    // Not found, traversal and method guards
    const missing = await fetch(`${base}/no-such-page.html`);
    assert.equal(missing.status, 404);
    assert.match(missing.headers.get('content-type'), /text\/html/);
    assert.ok((await missing.text()).includes('404'));

    const traversal = await fetch(`${base}/..%2f..%2fpackage.json`);
    assert.ok([403, 404].includes(traversal.status), `traversal rejected (${traversal.status})`);
    const leaked = await traversal.text();
    assert.equal(leaked.includes('"build:xr"'), false, 'package.json was not leaked');

    const post = await fetch(`${base}/`, { method: 'POST' });
    assert.equal(post.status, 405);
    assert.equal(post.headers.get('allow'), 'GET, HEAD');
  } finally {
    await new Promise((done) => server.close(done));
  }
});

test('package.json wires site scripts to the files in this workstream', () => {
  assert.equal(packageJson.scripts['test:site'], 'node --test tests/site.test.mjs');
  assert.equal(packageJson.scripts['serve:site'], 'node tools/serve-site.mjs');
  assert.ok(packageJson.scripts['build:site'].includes('tools/verify-site.mjs'));
  assert.match(packageJson.homepage, /nearbycoder\.github\.io\/blood-aura/);
  assert.equal(packageJson.license, 'MIT');
});

test('simulator and arcade expose the twelve Android worlds with their original preview images', () => {
  const source = readFileSync(join(ROOT, 'android/core-xr/src/main/kotlin/com/bloodaura/core/protocol/AuraEnums.kt'), 'utf8');
  const native = [...source.split('val WORLDS: List<World> = listOf(')[1].split('    )')[0]
    .matchAll(/World\("([^"]+)", "([^"]+)", "([^"]+)", "[^"]+", "([^"]+)"\)/g)];
  const bundled = BLOOD_XR_WORLDS.filter((world) => world.bundled);
  assert.equal(native.length, 12);
  assert.deepEqual(bundled.map((w) => w.id).sort(), BLOODXR_ARCADE_WORLDS.map((w) => w.id).sort());
  for (const [, id, title, description, color] of native) {
    const entry = WORLD_BY_ID[id];
    assert.deepEqual([entry.title, entry.description, entry.color], [title, description, color]);
    assert.equal(APP_BY_ID[entry.appId].worldId, id);
    const webp = readFileSync(join(SITE, 'assets/worlds', id + '.webp'));
    assert.deepEqual(webp, readFileSync(join(ROOT, 'android/feature-workspace/src/main/res/drawable-nodpi', 'world_' + id.replaceAll('-', '_') + '.webp')));
    const world = fresh();
    for (const [prompt, immersive] of [['step inside ' + title, true], ['open ' + title, false], ['launch ' + id, true]]) {
      const expected = { worldId: id, immersive };
      const { toolCalls } = parseVoicePrompt(prompt);
      assert.deepEqual(toolCalls, [{ name: 'launch_blood_xr_world', arguments: expected }], prompt);
      const result = world.execute(toolCalls[0].name, toolCalls[0].arguments);
      assert.equal(result.ok, true, result.message);
      assert.equal(world.windows.find((w) => w.id === world.focusId).worldId, id);
    }
    assert.equal(world.windows.filter((w) => w.worldId === id).length, 1);
  }
});

test('world aliases respect app, mode, scene and per-clause commands', () => {
  for (const [alias, id] of Object.entries({
    globe: 'aura-earth', 'zen garden': 'aura-zen', chess: 'aura-tabletop', 'studio 3d': 'aura-studio3d',
    synth: 'aura-synth', 'modular synth': 'aura-synth', 'solar system': 'aura-solar',
  })) {
    assert.deepEqual(parseVoicePrompt('open ' + alias).toolCalls, [
      { name: 'launch_blood_xr_world', arguments: { worldId: id, immersive: false } },
    ]);
  }
  assert.deepEqual(parseVoicePrompt('step inside Aura Synth and close Aura Earth').toolCalls.map((c) => c.name), ['close_app', 'launch_blood_xr_world']);
  assert.equal(parseVoicePrompt('open Google Earth').toolCalls[0].arguments.target, 'google earth');
  assert.deepEqual(namesOf(parseVoicePrompt('switch to cinema mode').toolCalls), ['switch_mode']);
  assert.deepEqual(namesOf(parseVoicePrompt('set the scene to cyber deck').toolCalls), ['mutate_xr_scene']);
  assert.deepEqual(namesOf(parseVoicePrompt('close Aura Cyberdeck').toolCalls), ['close_app']);
  assert.deepEqual(namesOf(parseVoicePrompt('focus Aura Solar').toolCalls), ['focus_window']);
});
