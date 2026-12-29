// Blood Aura — Architecture Explorer & 24-Tool Protocol Explorer tests.
// Validates JS syntax, the 6-layer stack data (including verbatim source excerpts),
// the exact 24-command OpenAI tool schema mirror, every example payload against the
// live SpatialWorld simulator, search/filter behaviour, and CSS validity.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  PROTOCOL_SCHEMA_VERSION,
  LAYERS,
  COMMAND_SCHEMAS,
  COMMAND_BY_NAME,
  COMMAND_NAMES,
  COMMAND_CATEGORIES,
  COMMAND_CATEGORY_IDS,
  EXAMPLE_PAYLOADS,
  normalizeSearchText,
  filterCommands,
  buildToolSchema,
  buildExampleCall,
  executeExample,
  categoryCounts,
  mountArchitectureExplorer,
} from '../site/js/architecture-explorer.js';
import { SpatialWorld } from '../site/js/world.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site/js/architecture-explorer.js');
const CSS_PATH = join(ROOT, 'site/styles/architecture-explorer.css');
const PROTOCOL_PATH = join(ROOT, 'shared/protocol/aura_commands.json');

const canonicalProtocol = JSON.parse(readFileSync(PROTOCOL_PATH, 'utf8'));

const EXPECTED_LAYER_NAMES = [
  'XREAL Aura Optics & X1S',
  'Snapdragon Reality Elite Puck',
  'Jetpack XR Spatial OS',
  'Local NeuTTS Mini 1 JNI',
  'OpenAI Subscription PKCE',
  'Blood XR 0.0.26 Engine',
];

const EXPECTED_CATEGORIES = [
  'windows',
  'layout',
  'workspace',
  'hardware',
  'media',
  'audio',
  'blood_xr',
  'gaming',
  'voice',
  'input',
  'ui',
];

function checkSchemaValue(value, schema, label) {
  if (!schema) return;
  if (schema.type === 'string') {
    assert.equal(typeof value, 'string', `${label} must be a string`);
    if (schema.enum) assert.ok(schema.enum.includes(value), `${label} "${value}" must be in enum`);
  } else if (schema.type === 'boolean') {
    assert.equal(typeof value, 'boolean', `${label} must be a boolean`);
  } else if (schema.type === 'integer' || schema.type === 'number') {
    assert.equal(typeof value, 'number', `${label} must be a number`);
    assert.ok(Number.isFinite(value), `${label} must be finite`);
    if (schema.type === 'integer') assert.ok(Number.isInteger(value), `${label} must be an integer`);
    if (typeof schema.minimum === 'number') assert.ok(value >= schema.minimum, `${label} must be >= ${schema.minimum}`);
    if (typeof schema.maximum === 'number') assert.ok(value <= schema.maximum, `${label} must be <= ${schema.maximum}`);
    if (schema.enum) assert.ok(schema.enum.includes(value), `${label} must be in enum`);
  } else if (schema.type === 'object') {
    assert.equal(typeof value, 'object', `${label} must be an object`);
  }
}

function inspectCss(css) {
  let line = 1;
  let i = 0;
  let quote = null;
  let braces = 0;
  let parens = 0;
  let brackets = 0;
  let maxBraces = 0;
  let commentCount = 0;

  while (i < css.length) {
    const ch = css[i];
    const next = css[i + 1];
    if (ch === '\n') line += 1;
    if (quote) {
      if (ch === '\\') {
        i += 2;
        continue;
      }
      if (ch === quote) quote = null;
      i += 1;
      continue;
    }
    if (ch === '/' && next === '*') {
      const end = css.indexOf('*/', i + 2);
      assert.notEqual(end, -1, `unclosed CSS comment near line ${line}`);
      commentCount += 1;
      line += (css.slice(i, end + 2).match(/\n/g) || []).length;
      i = end + 2;
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      i += 1;
      continue;
    }
    if (ch === '{') {
      braces += 1;
      maxBraces = Math.max(maxBraces, braces);
    } else if (ch === '}') {
      braces -= 1;
      assert.ok(braces >= 0, `unexpected "}" at line ${line}`);
    } else if (ch === '(') {
      parens += 1;
    } else if (ch === ')') {
      parens -= 1;
      assert.ok(parens >= 0, `unexpected ")" at line ${line}`);
    } else if (ch === '[') {
      brackets += 1;
    } else if (ch === ']') {
      brackets -= 1;
      assert.ok(brackets >= 0, `unexpected "]" at line ${line}`);
    }
    i += 1;
  }

  assert.equal(quote, null, 'CSS has no unclosed string');
  assert.equal(braces, 0, 'CSS braces are balanced');
  assert.equal(parens, 0, 'CSS parentheses are balanced');
  assert.equal(brackets, 0, 'CSS brackets are balanced');
  assert.ok(maxBraces >= 2, 'CSS includes nested rules (e.g. media queries)');
  return { commentCount, lineCount: line };
}

// ─────────────────────────────────────────────────────────────────────────────
// 1. JS syntax & public exports
// ─────────────────────────────────────────────────────────────────────────────

test('architecture-explorer.js passes node --check and exports the public API', () => {
  const check = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(check.status, 0, `node --check failed:\n${check.stderr}`);

  assert.equal(PROTOCOL_SCHEMA_VERSION, '1.0.0');
  for (const name of [
    'mountArchitectureExplorer',
    'filterCommands',
    'buildToolSchema',
    'buildExampleCall',
    'executeExample',
    'normalizeSearchText',
    'categoryCounts',
  ]) {
    assert.equal(typeof { mountArchitectureExplorer, filterCommands, buildToolSchema, buildExampleCall, executeExample, normalizeSearchText, categoryCounts }[name], 'function', `${name} is exported`);
  }
  assert.equal(mountArchitectureExplorer(null), null);
  assert.equal(mountArchitectureExplorer(undefined), null);
});

// ─────────────────────────────────────────────────────────────────────────────
// 2. Six-layer system architecture
// ─────────────────────────────────────────────────────────────────────────────

test('all 6 system layers expose latency budgets, memory footprints, exact repo paths and real code excerpts', () => {
  assert.equal(LAYERS.length, 6);
  assert.deepEqual(LAYERS.map((layer) => layer.name), EXPECTED_LAYER_NAMES);
  assert.deepEqual(LAYERS.map((layer) => layer.order), [1, 2, 3, 4, 5, 6]);

  const ids = new Set();
  for (const layer of LAYERS) {
    assert.match(layer.id, /^[a-z0-9-]+$/);
    assert.ok(!ids.has(layer.id), `duplicate layer id ${layer.id}`);
    ids.add(layer.id);

    for (const field of ['kicker', 'shortMetric', 'summary', 'description', 'latencyBudget', 'memoryFootprint']) {
      assert.equal(typeof layer[field], 'string', `${layer.name}.${field} is a string`);
      assert.ok(layer[field].trim().length >= 2, `${layer.name}.${field} has content`);
    }
    assert.ok(Array.isArray(layer.metrics) && layer.metrics.length === 4, `${layer.name} has 4 metrics`);
    for (const metric of layer.metrics) {
      assert.ok(metric.label && metric.value, `${layer.name} metric is populated`);
    }

    assert.ok(Array.isArray(layer.paths) && layer.paths.length >= 3, `${layer.name} lists exact repo paths`);
    for (const repoPath of layer.paths) {
      assert.ok(!repoPath.startsWith('/'), `${repoPath} is repo-relative`);
      assert.ok(!repoPath.includes('\\'), `${repoPath} uses forward slashes`);
      assert.ok(existsSync(join(ROOT, repoPath)), `${layer.name} path exists: ${repoPath}`);
    }

    assert.ok(layer.excerpt && typeof layer.excerpt === 'object', `${layer.name} has an excerpt`);
    const { path, code, language, lines } = layer.excerpt;
    assert.ok(layer.paths.includes(path), `${layer.name} excerpt path is listed in paths`);
    assert.ok(language && lines, `${layer.name} excerpt has language + line range`);
    assert.ok(code.length > 80, `${layer.name} excerpt has real code`);
    const source = readFileSync(join(ROOT, path), 'utf8');
    assert.ok(source.includes(code), `${layer.name} excerpt is verbatim from ${path}`);
  }
});

// ─────────────────────────────────────────────────────────────────────────────
// 3. Exact 24-command protocol schema
// ─────────────────────────────────────────────────────────────────────────────

test('embedded schema mirrors shared/protocol/aura_commands.json exactly for all 24 commands', () => {
  assert.equal(canonicalProtocol.commands.length, 24);
  assert.equal(COMMAND_SCHEMAS.length, 24);
  assert.deepEqual(COMMAND_SCHEMAS, canonicalProtocol.commands, 'schema matches canonical JSON exactly');
  assert.deepEqual(COMMAND_NAMES, canonicalProtocol.commands.map((command) => command.name));
  assert.deepEqual(COMMAND_CATEGORY_IDS, EXPECTED_CATEGORIES);
  assert.equal(COMMAND_CATEGORIES.length, 11);
  assert.deepEqual(COMMAND_CATEGORIES.map((category) => category.id), EXPECTED_CATEGORIES);

  for (const command of canonicalProtocol.commands) {
    assert.ok(EXPECTED_CATEGORIES.includes(command.category), `${command.name} category is valid`);
    assert.deepEqual(COMMAND_BY_NAME[command.name], command);
    assert.equal(typeof command.parameters, 'object');
    assert.equal(command.parameters.type, 'object');

    const tool = buildToolSchema(command.name);
    assert.deepEqual(tool, {
      type: 'function',
      name: command.name,
      description: command.description,
      parameters: command.parameters,
    });
    assert.deepEqual(Object.keys(tool), ['type', 'name', 'description', 'parameters']);
    assert.equal(buildToolSchema('not_a_real_command'), null);
  }
});

// ─────────────────────────────────────────────────────────────────────────────
// 4. Example payloads & live simulator execution
// ─────────────────────────────────────────────────────────────────────────────

test('every command has a schema-valid example payload and runs live against SpatialWorld', () => {
  const payloadNames = Object.keys(EXAMPLE_PAYLOADS);
  assert.equal(payloadNames.length, 24);
  assert.deepEqual(payloadNames, COMMAND_NAMES);

  for (const command of COMMAND_SCHEMAS) {
    const payload = EXAMPLE_PAYLOADS[command.name];
    assert.equal(typeof payload, 'object', `${command.name} example payload is an object`);
    assert.ok(payload !== null && !Array.isArray(payload), `${command.name} example payload is a plain object`);

    const properties = command.parameters.properties || {};
    const required = command.parameters.required || [];
    for (const key of Object.keys(payload)) {
      assert.ok(Object.hasOwn(properties, key), `${command.name}.${key} exists in schema properties`);
    }
    for (const key of required) {
      assert.ok(Object.hasOwn(payload, key), `${command.name} example includes required "${key}"`);
    }
    for (const [key, value] of Object.entries(payload)) {
      checkSchemaValue(value, properties[key], `${command.name}.${key}`);
    }

    const call = buildExampleCall(command.name);
    assert.deepEqual(call, { name: command.name, arguments: payload });
    call.arguments.__mutated = true;
    assert.deepEqual(EXAMPLE_PAYLOADS[command.name], payload, `${command.name} example payload is cloned, not shared`);
    assert.equal(buildExampleCall('not_a_real_command'), null);
  }

  // Execute every example against a fresh SpatialWorld (load needs a saved snapshot first).
  for (const command of COMMAND_SCHEMAS) {
    const world = new SpatialWorld();
    if (command.name === 'load_workspace_snapshot') {
      const saved = world.execute(
        'save_workspace_snapshot',
        { name: EXAMPLE_PAYLOADS.load_workspace_snapshot.name },
        { source: 'test-setup' },
      );
      assert.equal(saved.ok, true, 'test setup saves the snapshot example first');
    }
    const record = executeExample(world, command.name, EXAMPLE_PAYLOADS[command.name]);
    assert.equal(record.ok, true, `${command.name} example failed: ${record.message}`);
    assert.equal(record.name, command.name);
    assert.equal(record.source, 'architecture-explorer');
    assert.deepEqual(record.args, EXAMPLE_PAYLOADS[command.name]);
  }
});

test('executeExample fires the exact payload at world.execute and handles missing worlds', () => {
  const calls = [];
  const fakeWorld = {
    execute(name, args, meta) {
      calls.push({ name, args, meta });
      return {
        ok: true,
        seq: 7,
        name,
        args,
        meta,
        message: `stub ${name}`,
        result: { stub: true },
        source: meta.source,
      };
    },
  };

  const record = executeExample(fakeWorld, 'open_app', EXAMPLE_PAYLOADS.open_app);
  assert.equal(record.ok, true);
  assert.equal(calls.length, 1);
  assert.equal(calls[0].name, 'open_app');
  assert.deepEqual(calls[0].args, { target: 'vscode', kind: 'web_panel', slot: 'auto' });
  assert.deepEqual(calls[0].meta, { source: 'architecture-explorer' });
  assert.notEqual(calls[0].args, EXAMPLE_PAYLOADS.open_app, 'arguments are cloned before dispatch');

  const missing = executeExample(null, 'open_app');
  assert.equal(missing.ok, false);
  assert.equal(missing.error, 'missing-world');
  assert.match(missing.message, /world simulator/i);

  assert.throws(() => executeExample(fakeWorld, 'not_a_command'), /Unknown Blood Aura command/);
});

// ─────────────────────────────────────────────────────────────────────────────
// 5. Search & category filtering
// ─────────────────────────────────────────────────────────────────────────────

test('all 24 commands are searchable and filterable by the 11 categories', () => {
  assert.equal(normalizeSearchText('  Move_Resize-Window  '), 'move resize window');
  assert.equal(filterCommands({}).length, 24);
  assert.deepEqual(filterCommands({}), COMMAND_SCHEMAS);
  assert.deepEqual(filterCommands(), COMMAND_SCHEMAS);

  // Every category returns only its own commands and the counts sum to 24.
  const counts = categoryCounts();
  assert.equal(counts.all, 24);
  let categorySum = 0;
  for (const category of EXPECTED_CATEGORIES) {
    const hits = filterCommands({ category });
    assert.ok(hits.length > 0, `category "${category}" has commands`);
    assert.ok(hits.every((command) => command.category === category), `category "${category}" is isolated`);
    assert.equal(counts[category], hits.length, `categoryCounts matches "${category}"`);
    categorySum += hits.length;
    assert.deepEqual(filterCommands({ category, query: 'zzzz-no-such-tool' }), []);
    assert.deepEqual(filterCommands({ category, query: 'open_app' }).every((command) => command.category === category), true);
  }
  assert.equal(categorySum, 24);
  assert.equal(filterCommands({ category: 'not-a-category' }).length, 0);

  // Every one of the 24 commands is findable by exact name, spaced name, and category.
  for (const command of COMMAND_SCHEMAS) {
    assert.ok(
      filterCommands({ query: command.name }).some((hit) => hit.name === command.name),
      `search finds ${command.name} by exact name`,
    );
    const spaced = command.name.replace(/_/g, ' ');
    assert.ok(
      filterCommands({ query: spaced }).some((hit) => hit.name === command.name),
      `search finds ${command.name} via "${spaced}"`,
    );
    assert.ok(
      filterCommands({ query: command.category }).some((hit) => hit.name === command.name),
      `search finds ${command.name} by its category`,
    );
  }

  // Keyword, alias, case-insensitive and AND-token behaviour.
  assert.deepEqual(filterCommands({ query: 'volume' }).map((command) => command.name), ['audio_control']);
  assert.deepEqual(filterCommands({ query: 'screenshot' }).map((command) => command.name), ['capture_spatial_moment']);
  assert.deepEqual(filterCommands({ query: 'lens blackout' }).map((command) => command.name), ['set_electrochromic_dimming']);
  assert.deepEqual(filterCommands({ query: 'VOICE SAMPLE' }).map((command) => command.name), ['start_voice_clone']);
  assert.deepEqual(
    filterCommands({ category: 'voice', query: 'clone' }).map((command) => command.name),
    ['set_voice_persona', 'start_voice_clone'],
  );
  assert.deepEqual(filterCommands({ query: 'clone volume' }), []);
  assert.ok(
    filterCommands({ category: 'hardware', query: 'dim' }).some((command) => command.name === 'set_electrochromic_dimming'),
  );
  assert.ok(
    filterCommands({ category: 'windows', query: 'window' }).every((command) => command.category === 'windows'),
  );
});

// ─────────────────────────────────────────────────────────────────────────────
// 6. CSS validity
// ─────────────────────────────────────────────────────────────────────────────

test('architecture-explorer.css is valid, scoped, token-driven and responsive', () => {
  assert.ok(existsSync(CSS_PATH), 'architecture-explorer.css exists');
  const css = readFileSync(CSS_PATH, 'utf8');
  assert.ok(css.length > 3000, 'stylesheet is substantive');

  const info = inspectCss(css);
  assert.ok(info.commentCount >= 4, 'stylesheet has section comments');
  assert.ok(info.lineCount > 200, 'stylesheet has layout rules');

  for (const marker of [
    '.arch-explorer',
    '.arch-glass',
    '.arch-layer-btn',
    '.arch-layer-detail',
    '.arch-budget-grid',
    '.arch-path-list',
    '.arch-command-card',
    '.arch-command-detail',
    '.arch-code',
    '.arch-search-input',
    '.arch-chip',
    '.arch-result',
    '.arch-empty',
    '@keyframes archPulse',
    '@media (max-width: 880px)',
    '@media (max-width: 640px)',
    'prefers-reduced-motion: reduce',
  ]) {
    assert.ok(css.includes(marker), `CSS includes ${marker}`);
  }

  // Uses the shared design tokens instead of a second palette.
  for (const token of ['--font-mono', '--accent', '--accent-rgb', '--accent-2-rgb', '--font-display', '--radius-xl', '--void']) {
    assert.ok(css.includes(`var(${token}`), `CSS consumes tokens.css ${token}`);
  }
  assert.ok(css.includes('rgba(var(--arch-accent-rgb)'), 'accent alpha derives from theme RGB tokens');
  assert.ok(css.includes('rgba(var(--arch-accent2-rgb)'), 'secondary alpha derives from theme RGB tokens');

  // No global leaks, external assets or imports.
  assert.ok(!/@import\b/i.test(css), 'no CSS @import');
  assert.ok(!/url\(\s*["']?https?:/i.test(css), 'no external url() assets');
  assert.ok(!/(^|\})\s*(html|body|\*)\s*\{/m.test(css), 'all selectors are scoped under .arch-explorer');
  assert.ok(css.includes('@media'), 'responsive rules present');
});
