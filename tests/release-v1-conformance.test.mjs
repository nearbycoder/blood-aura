// Blood Aura v1.1.0 — Release Conformance Gate.
// The grand-finale gate verifying every major deliverable of the 200-subagent
// expansion and the Wave 13–17 v1.1.0 release exists, parses cleanly, and
// satisfies its invariants:
//   1. Version & zero-dependency supply chain
//   2. All 12 compiled Blood 0.0.26 WASM XR worlds
//   3. Android 7-module multi-module + R8 + Wave 12/17 runtime coordinators
//   4. C++20 performance & Vulkan engine headers (10 headers)
//   5. Multi-page web showcase, 24 labs (18 + 6 Wave 16), offline PWA assets
//   6. Protocol parity & CI / release workflows
//   7. Complete v1.0.0 + v1.1.0 documentation suite and perf/reel tooling

import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const repoRoot = path.resolve(__dirname, '..');

const readText = (rel) => fs.readFileSync(path.join(repoRoot, rel), 'utf8');
const exists = (rel) => fs.existsSync(path.join(repoRoot, rel));
const statOf = (rel) => fs.statSync(path.join(repoRoot, rel));

function walkFiles(dir, predicate = () => true) {
  const results = [];
  if (!fs.existsSync(dir)) return results;
  const stack = [dir];
  while (stack.length > 0) {
    const current = stack.pop();
    for (const entry of fs.readdirSync(current, { withFileTypes: true })) {
      const full = path.join(current, entry.name);
      if (entry.isDirectory()) {
        stack.push(full);
      } else if (entry.isFile() && predicate(full)) {
        results.push(full);
      }
    }
  }
  return results.sort();
}

function findByName(rootRel, name) {
  const root = path.join(repoRoot, rootRel);
  return walkFiles(root, (full) => path.basename(full) === name)[0] ?? null;
}

function assertNonEmptyFile(rel) {
  assert.ok(exists(rel), `${rel} must exist`);
  const stat = statOf(rel);
  assert.ok(stat.isFile(), `${rel} must be a file`);
  assert.ok(stat.size > 0, `${rel} must be non-empty`);
  return readText(rel);
}

function assertPopulatedDoc(rel, minBytes = 200) {
  const text = assertNonEmptyFile(rel);
  const trimmed = text.trim();
  assert.ok(
    trimmed.length >= minBytes,
    `${rel} must be populated (>= ${minBytes} bytes, got ${trimmed.length})`,
  );
  return text;
}

// ---------------------------------------------------------------------------
// 1. Version & Zero-Dependency Supply Chain
// ---------------------------------------------------------------------------

test('package.json parses cleanly with v1.0.0+ semver, MIT license, and zero runtime dependencies', () => {
  const pkg = JSON.parse(readText('package.json'));
  assert.equal(typeof pkg, 'object');
  assert.equal(pkg.license, 'MIT', 'license must be MIT');

  const semver = /^(\d+)\.(\d+)\.(\d+)(?:[-+][0-9A-Za-z.-]+)?$/;
  const match = semver.exec(String(pkg.version ?? ''));
  assert.ok(match, `version must be valid semver, got ${JSON.stringify(pkg.version)}`);
  const [major, minor, patch] = match.slice(1, 4).map(Number);
  assert.ok(
    major >= 1 && minor >= 0 && patch >= 0,
    `version must be >= 1.0.0, got ${pkg.version}`,
  );

  const deps = pkg.dependencies ?? {};
  assert.equal(
    Object.keys(deps).length,
    0,
    `runtime dependencies must be empty/absent, got ${JSON.stringify(deps)}`,
  );
});

test('package.json declares verify:all, bench:xr, preflight, and doctor scripts', () => {
  const pkg = JSON.parse(readText('package.json'));
  const scripts = pkg.scripts ?? {};
  for (const name of ['verify:all', 'bench:xr', 'preflight', 'doctor']) {
    assert.equal(
      typeof scripts[name],
      'string',
      `scripts.${name} must be declared`,
    );
    assert.ok(
      scripts[name].trim().length > 0,
      `scripts.${name} must not be empty`,
    );
  }
});

test('package.json is v1.1.0+ with perf:gate and analyze:bundles scripts and zero runtime dependencies', () => {
  const pkg = JSON.parse(readText('package.json'));
  const semver = /^(\d+)\.(\d+)\.(\d+)(?:[-+][0-9A-Za-z.-]+)?$/;
  const match = semver.exec(String(pkg.version ?? ''));
  assert.ok(match, `version must be valid semver, got ${JSON.stringify(pkg.version)}`);
  const [major, minor] = match.slice(1, 3).map(Number);
  assert.ok(
    major > 1 || (major === 1 && minor >= 1),
    `v1.1.0 version must be >= 1.1.0, got ${pkg.version}`,
  );

  const deps = pkg.dependencies ?? {};
  assert.equal(
    Object.keys(deps).length,
    0,
    `runtime dependencies must be empty/absent, got ${JSON.stringify(deps)}`,
  );

  const scripts = pkg.scripts ?? {};
  for (const name of ['perf:gate', 'analyze:bundles']) {
    assert.equal(
      typeof scripts[name],
      'string',
      `scripts.${name} must be declared`,
    );
    assert.ok(
      scripts[name].trim().length > 0,
      `scripts.${name} must not be empty`,
    );
  }
});

// ---------------------------------------------------------------------------
// 2. All 12 Compiled Blood 0.0.26 WASM XR Worlds
// ---------------------------------------------------------------------------

const WASM_WORLDS_V1 = [
  'blood-aura.wasm',
  'aura-pulse.wasm',
  'aura-cinema.wasm',
  'aura-zen.wasm',
  'aura-solar.wasm',
  'aura-beats.wasm',
  'aura-whiteboard.wasm',
  'aura-tabletop.wasm',
  'aura-cyberdeck.wasm',
];

const WASM_WORLDS_V11 = [
  'aura-earth.wasm',
  'aura-synth.wasm',
  'aura-studio3d.wasm',
];

const WASM_WORLDS = [...WASM_WORLDS_V1, ...WASM_WORLDS_V11];

test('all 12 Blood 0.0.26 WASM XR worlds are declared for conformance', () => {
  assert.equal(WASM_WORLDS_V1.length, 9);
  assert.equal(WASM_WORLDS_V11.length, 3);
  assert.equal(WASM_WORLDS.length, 12);
  assert.equal(new Set(WASM_WORLDS).size, 12);
  for (const world of WASM_WORLDS) {
    assert.ok(exists(path.join('site', 'xr', world)), `site/xr/${world} must exist`);
  }
});

const WASM_MAGIC = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
const MIN_WASM_BYTES = 50 * 1024;

for (const world of WASM_WORLDS) {
  test(`compiled WASM world site/xr/${world} has valid v1 header and size > 50 KB`, () => {
    const rel = path.join('site', 'xr', world);
    assert.ok(exists(rel), `${rel} must exist`);
    const stat = statOf(rel);
    assert.ok(
      stat.size > MIN_WASM_BYTES,
      `${rel} must be larger than 50 KB, got ${stat.size} bytes`,
    );
    const buffer = fs.readFileSync(path.join(repoRoot, rel));
    assert.ok(
      buffer.length >= WASM_MAGIC.length,
      `${rel} is too small to contain a WASM header`,
    );
    assert.deepEqual(
      buffer.subarray(0, 8),
      WASM_MAGIC,
      `${rel} must start with valid WebAssembly magic + version 1`,
    );
  });
}

// ---------------------------------------------------------------------------
// 3. Android 8-Module Multi-Module & R8 Completeness
// ---------------------------------------------------------------------------

const ANDROID_MODULES = [
  'app',
  'core-ui',
  'core-xr',
  'feature-workspace',
  'feature-openai',
  'feature-voice',
  'native-neutts',
  'native-bloodxr',
];

for (const mod of ANDROID_MODULES) {
  test(`android/${mod} has build.gradle.kts, R8 rules, and Kotlin tests`, () => {
    const gradleRel = path.join('android', mod, 'build.gradle.kts');
    const gradle = assertNonEmptyFile(gradleRel);
    assert.ok(
      gradle.includes('plugins') || gradle.includes('android') || gradle.includes('kotlin'),
      `${gradleRel} must look like a Gradle Kotlin DSL module build script`,
    );

    const moduleDir = path.join(repoRoot, 'android', mod);
    const proFiles = walkFiles(moduleDir, (full) => full.endsWith('.pro')).filter(
      (full) => !full.includes(`${path.sep}build${path.sep}`),
    );
    assert.ok(
      proFiles.length > 0,
      `android/${mod} must ship R8/ProGuard .pro rules`,
    );
    for (const proFile of proFiles) {
      const content = fs.readFileSync(proFile, 'utf8');
      assert.ok(
        content.trim().length > 0,
        `${path.relative(repoRoot, proFile)} must not be empty`,
      );
      assert.ok(
        /^\s*-\w+/m.test(content),
        `${path.relative(repoRoot, proFile)} must contain R8/ProGuard directives`,
      );
    }

    const testDir = path.join(moduleDir, 'src', 'test');
    const kotlinTests = walkFiles(testDir, (full) => full.endsWith('.kt'));
    assert.ok(
      kotlinTests.length > 0,
      `android/${mod} must contain Kotlin unit tests under src/test`,
    );
  });
}

test('android/settings.gradle.kts includes all 8 modules', () => {
  const settings = assertNonEmptyFile('android/settings.gradle.kts');
  for (const mod of ANDROID_MODULES) {
    assert.ok(
      settings.includes(`":${mod}"`) || settings.includes(`':${mod}'`),
      `settings.gradle.kts must include :${mod}`,
    );
  }
});

test('android/app ships Wave 12 runtime coordinators', () => {
  const appMain = path.join('android', 'app', 'src', 'main', 'kotlin');
  const expected = [
    'AuraSubsystemRegistry.kt',
    'AuraCommandRouter.kt',
    'AuraEcosystemCoordinator.kt',
    'AuraDiagnosticsState.kt',
    'AuraWorldsLauncher.kt',
  ];

  for (const file of expected) {
    const found = findByName(appMain, file);
    assert.ok(found, `expected Wave 12 coordinator ${file} under android/app/src/main/kotlin`);
    const content = fs.readFileSync(found, 'utf8');
    assert.ok(content.trim().length > 0, `${file} must not be empty`);
    assert.ok(
      content.includes('package ') && /(class|object|interface|fun|val|data\s+class)\b/.test(content),
      `${file} must contain valid Kotlin declarations`,
    );
  }

  const launcher = findByName(appMain, 'AuraWorldsLauncher.kt');
  assert.ok(
    launcher && path.basename(path.dirname(launcher)) === 'xr',
    'AuraWorldsLauncher.kt must live in the xr/ package directory',
  );
});

test('android/app ships the Wave 17 v1.1.0 AuraExpansionV11Coordinator', () => {
  const rel = path.join(
    'android',
    'app',
    'src',
    'main',
    'kotlin',
    'com',
    'bloodaura',
    'app',
    'AuraExpansionV11Coordinator.kt',
  );
  const content = assertNonEmptyFile(rel);
  assert.ok(content.includes('package '), `${rel} must declare a Kotlin package`);
  assert.ok(
    /(class|object|interface|fun|val|data\s+class)\b/.test(content),
    `${rel} must contain valid Kotlin declarations`,
  );
});

// ---------------------------------------------------------------------------
// 4. C++20 Performance & Vulkan Engine Headers (6 original + 4 Wave 13 perf)
// ---------------------------------------------------------------------------

const CPP_HEADERS = [
  'bxr_instance_culler.hpp',
  'bxr_mesh_batcher.hpp',
  'bxr_lod_selector.hpp',
  'bxr_abi_validator.hpp',
  'xr_multilayer_compositor.hpp',
  'xr_staging_ring.hpp',
];

const CPP_PERF_HEADERS_V11 = [
  'bxr_simd_culler.hpp',
  'xr_pose_predictor.hpp',
  'xr_glass_sorter.hpp',
  'neutts_audio_ring.hpp',
];

const ALL_CPP_HEADERS = [...CPP_HEADERS, ...CPP_PERF_HEADERS_V11];

function findCppHeader(header) {
  const root = path.join(repoRoot, 'android');
  return (
    walkFiles(
      root,
      (full) =>
        path.basename(full) === header &&
        full.split(path.sep).includes('cpp'),
    )[0] ?? null
  );
}

test('all 10 C++20 headers are tracked (6 original + 4 Wave 13 perf headers)', () => {
  assert.equal(CPP_HEADERS.length, 6);
  assert.equal(CPP_PERF_HEADERS_V11.length, 4);
  assert.equal(ALL_CPP_HEADERS.length, 10);
  assert.equal(new Set(ALL_CPP_HEADERS).size, 10);
});

for (const header of ALL_CPP_HEADERS) {
  test(`C++20 header ${header} exists under an android cpp root`, () => {
    const found = findCppHeader(header);
    assert.ok(found, `${header} must exist under an android/**/src/main/cpp/ tree`);
    const content = fs.readFileSync(found, 'utf8');
    assert.ok(content.trim().length > 0, `${header} must not be empty`);
    assert.ok(content.includes('C++20'), `${header} must document its C++20 contract`);
    const hasPragmaOnce = /^\s*#pragma\s+once\b/m.test(content);
    const hasGuard = /^\s*#ifndef\s+\w+/m.test(content);
    assert.ok(
      hasPragmaOnce || hasGuard,
      `${header} must use #pragma once or an include guard`,
    );
  });
}

// ---------------------------------------------------------------------------
// 5. Multi-Page Web Showcase, 18 Labs & Offline PWA
// ---------------------------------------------------------------------------

const SITE_REQUIRED_FILES = [
  'site/index.html',
  'site/arcade.html',
  'site/docs.html',
  'site/remote.html',
  'site/manifest.webmanifest',
  'site/sw.js',
  'site/assets/og-card.svg',
  'site/assets/site-stats.json',
  'site/robots.txt',
  'site/sitemap.xml',
  'site/styles/labs-hub.css',
];

for (const rel of SITE_REQUIRED_FILES) {
  test(`${rel} exists and is populated`, () => {
    const text = assertNonEmptyFile(rel);
    assert.ok(text.trim().length > 0, `${rel} must have content`);
  });
}

test('site/index.html links manifest, arcade, docs, remote and mounts the labs hub', () => {
  const html = readText('site/index.html');

  const hasHref = (target) => {
    const escaped = target.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
    const re = new RegExp(`href\\s*=\\s*["']\\.?/?${escaped}(?:[?#][^"']*)?["']`);
    return re.test(html);
  };

  assert.ok(hasHref('manifest.webmanifest'), 'index.html must link ./manifest.webmanifest');
  assert.ok(/href\s*=\s*["']\.\/manifest\.webmanifest["']/.test(html), 'index.html must use ./manifest.webmanifest link');
  assert.ok(hasHref('arcade.html'), 'index.html must link ./arcade.html');
  assert.ok(hasHref('docs.html'), 'index.html must link ./docs.html');
  assert.ok(hasHref('remote.html'), 'index.html must link ./remote.html');
  assert.ok(
    /id\s*=\s*["']labs-hub-mount["']/.test(html),
    'index.html must include a #labs-hub-mount element',
  );
});

test('PWA manifest and site stats parse cleanly with v1 invariants', () => {
  const manifest = JSON.parse(readText('site/manifest.webmanifest'));
  assert.ok(typeof manifest.name === 'string' && manifest.name.length > 0);
  assert.ok(typeof manifest.start_url === 'string' && manifest.start_url.length > 0);
  assert.ok(typeof manifest.display === 'string' && manifest.display.length > 0);
  assert.ok(Array.isArray(manifest.icons) && manifest.icons.length > 0);

  const stats = JSON.parse(readText('site/assets/site-stats.json'));
  assert.equal(stats.commandsCount, 24, 'site-stats commandsCount must be 24');
  assert.equal(stats.modesCount, 5, 'site-stats modesCount must be 5');
  assert.ok(
    stats.wasmWorldsCount >= 9,
    `site-stats wasmWorldsCount must be >= 9, got ${stats.wasmWorldsCount}`,
  );
  assert.ok(Array.isArray(stats.wasmWorlds), 'site-stats wasmWorlds must be an array');
  assert.equal(
    stats.wasmWorlds.length,
    stats.wasmWorldsCount,
    'site-stats wasmWorlds must list every counted world',
  );
});

test('site/sw.js implements an offline service worker cache', () => {
  const sw = readText('site/sw.js');
  assert.ok(sw.includes('caches'), 'sw.js must use the Cache API');
  assert.ok(/addEventListener\s*\(\s*['"]fetch['"]/.test(sw), 'sw.js must handle fetch events');
  assert.ok(/addEventListener\s*\(\s*['"]install['"]/.test(sw), 'sw.js must handle install events');
});

test('og-card.svg is a valid SVG document', () => {
  const svg = readText('site/assets/og-card.svg');
  assert.ok(/<svg[\s>]/.test(svg), 'og-card.svg must contain an <svg> root');
  assert.ok(svg.includes('</svg>'), 'og-card.svg must be closed');
});

// ---------------------------------------------------------------------------
// 6. Protocol Parity & CI/Release Workflows
// ---------------------------------------------------------------------------

test('shared and site protocol mirrors are identical with 24 commands and 5 modes', () => {
  const shared = JSON.parse(readText('shared/protocol/aura_commands.json'));
  const site = JSON.parse(readText('site/assets/aura_commands.json'));

  assert.deepEqual(site, shared, 'site/assets/aura_commands.json must mirror shared/protocol/aura_commands.json');
  assert.ok(Array.isArray(shared.commands), 'commands must be an array');
  assert.ok(Array.isArray(shared.modes), 'modes must be an array');
  assert.equal(shared.commands.length, 24, 'protocol must define 24 commands');
  assert.equal(shared.modes.length, 5, 'protocol must define 5 modes');
});

for (const workflow of [
  '.github/workflows/android-ci.yml',
  '.github/workflows/pages.yml',
  '.github/workflows/release-apk.yml',
]) {
  test(`${workflow} exists with a jobs pipeline`, () => {
    const yaml = assertNonEmptyFile(workflow);
    assert.ok(/^jobs\s*:/m.test(yaml), `${workflow} must declare jobs`);
    assert.ok(/^on\s*:/m.test(yaml), `${workflow} must declare triggers`);
  });
}

// ---------------------------------------------------------------------------
// 7. Complete v1.0.0 Documentation Suite
// ---------------------------------------------------------------------------

const DOCS = [
  'README.md',
  'CHANGELOG.md',
  'SECURITY.md',
  'CONTRIBUTING.md',
  'docs/RELEASE_NOTES_V1.md',
  'docs/SECURITY_AND_VERIFICATION.md',
  'docs/WEB_SHOWCASE_AND_PWA.md',
  'docs/SWARM_200_ROADMAP.md',
];

for (const doc of DOCS) {
  test(`${doc} exists and is populated`, () => {
    assertPopulatedDoc(doc);
  });
}

test('CHANGELOG.md documents the v1.0.0 release', () => {
  const changelog = readText('CHANGELOG.md');
  assert.ok(changelog.includes('1.0.0'), 'CHANGELOG.md must mention 1.0.0');
});

test('CHANGELOG.md documents the v1.1.0 release', () => {
  const changelog = readText('CHANGELOG.md');
  assert.ok(
    /^##\s+\[?1\.1\.0\]?(?:\s|—|-|$)/m.test(changelog),
    'CHANGELOG.md must contain a ## [1.1.0] release section',
  );
});

// ---------------------------------------------------------------------------
// 8. Blood Aura v1.1.0 — Wave 13–17 Tooling, Docs, Site Media & Labs
// ---------------------------------------------------------------------------

const V11_REQUIRED_FILES = [
  'tools/perf-regression-gate.mjs',
  'tools/bundle-size-analyzer.mjs',
  'tools/capture-demo-clip.mjs',
  'tools/build-demo-reel.mjs',
  'docs/PERFORMANCE_ENGINEERING.md',
  'docs/WORLDS_12_SHOWCASE.md',
  'site/media/blood-aura-demo-reel.mp4',
  'site/media/demo-manifest.json',
  'site/styles/redesign.css',
  'site/js/feature-atlas.js',
];

const WAVE16_LAB_MODULES = [
  'site/js/copresence-room-lab.js',
  'site/js/globe-earth-lab.js',
  'site/js/mindmap-notes-lab.js',
  'site/js/modular-synth-lab.js',
  'site/js/perf-profiler-lab.js',
  'site/js/voxel-sculpt-lab.js',
];

test('v1.1.0 Wave 13–17 tools, docs, demo reel, redesign CSS and feature atlas all exist', () => {
  assert.equal(V11_REQUIRED_FILES.length, 10);
  for (const rel of V11_REQUIRED_FILES) {
    const text = assertNonEmptyFile(rel);
    assert.ok(text.trim().length > 0, `${rel} must have content`);
  }
  const manifest = JSON.parse(readText('site/media/demo-manifest.json'));
  assert.equal(typeof manifest, 'object');
  assert.ok(
    statOf('site/media/blood-aura-demo-reel.mp4').size > 1024,
    'demo reel must be a non-trivial MP4',
  );
});

test('all 6 Wave 16 lab modules exist with matching test files', () => {
  assert.equal(WAVE16_LAB_MODULES.length, 6);
  for (const rel of WAVE16_LAB_MODULES) {
    const text = assertNonEmptyFile(rel);
    assert.ok(text.trim().length > 0, `${rel} must have content`);
    const base = path.basename(rel, '.js');
    const testRel = path.join('tests', `${base}.test.mjs`);
    assert.ok(exists(testRel), `${testRel} must exist for ${rel}`);
  }
});
