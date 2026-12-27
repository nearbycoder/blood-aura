// Blood Aura — OpenAI Voice Tool & Spatial Plugin Marketplace test suite.
// Covers catalog integrity, identifier regex & 24-command collision checks,
// filtering, manifest/parameter validation, OpenAI Responses API schema export,
// safe install CLI generation, dry-run voice simulation, and mock-DOM mount.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import mountPluginMarketplaceDefault, {
  FEATURED_PLUGINS,
  PLUGIN_CATEGORIES,
  PLUGIN_RISK_TIERS,
  PLUGIN_PERMISSIONS,
  PLUGIN_PERMISSION_DESCRIPTIONS,
  PLUGIN_LIMITS,
  CORE_COMMANDS,
  RESERVED_TOOL_NAMES,
  TOOL_NAME_REGEX,
  PLUGIN_ID_REGEX,
  PARAM_NAME_REGEX,
  SAMPLE_VALID_MANIFEST,
  SAMPLE_INVALID_MANIFEST,
  PLUGIN_MARKETPLACE_STYLE_ID,
  PLUGIN_MARKETPLACE_CSS,
  filterPlugins,
  validatePluginManifest,
  validateToolArguments,
  exportOpenAiFunctionSchema,
  exportOpenAiToolsFromManifest,
  buildPluginInstallCommand,
  simulateVoiceTrigger,
  buildPluginMarketplaceMarkup,
  ensurePluginMarketplaceStyles,
  mountPluginMarketplace,
} from '../site/js/plugin-marketplace.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const JS_PATH = join(ROOT, 'site', 'js', 'plugin-marketplace.js');
const source = readFileSync(JS_PATH, 'utf8');

/* ── Headless DOM mocks ───────────────────────────────────────────────────── */

function createMockDocument() {
  const headChildren = [];
  const doc = {
    head: {
      appendChild(el) {
        headChildren.push(el);
        el.parentNode = doc.head;
        return el;
      },
    },
    createElement(tag) {
      return {
        tagName: String(tag).toUpperCase(),
        id: '',
        textContent: '',
        className: '',
        innerHTML: '',
        style: {},
        attrs: {},
        setAttribute(key, value) { this.attrs[key] = String(value); },
        getAttribute(key) { return this.attrs[key] ?? null; },
        removeAttribute(key) { delete this.attrs[key]; },
      };
    },
    getElementById(id) {
      return headChildren.find((el) => el.id === id) || null;
    },
    _headChildren: headChildren,
  };
  return doc;
}

function makeMockElement(attrs = {}, initial = {}) {
  const listeners = new Map();
  const el = {
    innerHTML: '',
    textContent: '',
    value: '',
    hidden: false,
    attrs: { ...attrs },
    style: {},
    setAttribute(key, value) { this.attrs[key] = String(value); },
    getAttribute(key) { return Object.prototype.hasOwnProperty.call(this.attrs, key) ? this.attrs[key] : null; },
    removeAttribute(key) { delete this.attrs[key]; },
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    closest(selector) {
      const match = /^\[([^\]]+)\]$/.exec(selector);
      if (!match) return null;
      return this.getAttribute(match[1]) !== null ? this : null;
    },
    _listeners: listeners,
  };
  Object.assign(el, initial);
  return el;
}

function createSimpleContainer(doc) {
  const listeners = new Map();
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    querySelector() { return null; },
    querySelectorAll() { return []; },
    dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    listenerCount(type) {
      return (listeners.get(type) || []).length;
    },
  };
}

function createRichContainer(doc) {
  const listeners = new Map();
  const panelCatalog = makeMockElement({ 'data-pm-panel': 'catalog' });
  const panelSandbox = makeMockElement({ 'data-pm-panel': 'sandbox' });
  const refs = {
    '[data-pm-root]': makeMockElement({ 'data-pm-root': '' }),
    '[data-pm-region="tabs"]': makeMockElement({ 'data-pm-region': 'tabs' }),
    '[data-pm-region="categories"]': makeMockElement({ 'data-pm-region': 'categories' }),
    '[data-pm-region="count"]': makeMockElement({ 'data-pm-region': 'count' }),
    '[data-pm-region="cards"]': makeMockElement({ 'data-pm-region': 'cards' }),
    '[data-pm-region="inspector"]': makeMockElement({ 'data-pm-region': 'inspector' }),
    '[data-pm-region="voice-output"]': makeMockElement({ 'data-pm-region': 'voice-output' }),
    '[data-pm-region="manifest-result"]': makeMockElement({ 'data-pm-region': 'manifest-result' }),
    '[data-pm-input="query"]': makeMockElement({ 'data-pm-input': 'query' }),
    '[data-pm-input="maxRisk"]': makeMockElement({ 'data-pm-input': 'maxRisk' }, { value: 'all' }),
    '[data-pm-input="manifest"]': makeMockElement({ 'data-pm-input': 'manifest' }),
    '[data-pm-input="voice-phrase"]': makeMockElement({ 'data-pm-input': 'voice-phrase' }),
  };
  return {
    innerHTML: '',
    ownerDocument: doc || null,
    refs,
    panels: [panelCatalog, panelSandbox],
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, []);
      listeners.get(type).push(fn);
    },
    removeEventListener(type, fn) {
      const list = listeners.get(type) || [];
      const index = list.indexOf(fn);
      if (index >= 0) list.splice(index, 1);
    },
    querySelector(selector) {
      return refs[selector] || null;
    },
    querySelectorAll(selector) {
      if (selector === '[data-pm-panel]') return this.panels;
      return [];
    },
    dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn(event);
    },
    listenerCount(type) {
      return (listeners.get(type) || []).length;
    },
  };
}

/* ── Module hygiene & exports ─────────────────────────────────────────────── */

test('module exists, is substantial, and passes node --check', () => {
  assert.ok(existsSync(JS_PATH));
  assert.ok(statSync(JS_PATH).size > 30_000, 'module should be substantial');
  const result = spawnSync(process.execPath, ['--check', JS_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || 'syntax check failed');
  assert.doesNotMatch(source, /lorem ipsum|\bTODO\b|\bFIXME\b/i);
  assert.doesNotMatch(source, /^document\.|^window\./m);
  assert.doesNotMatch(source, /@import\s+url/);
});

test('module exports all required constants, helpers, and mount function', () => {
  assert.equal(typeof FEATURED_PLUGINS, 'object');
  assert.ok(Array.isArray(FEATURED_PLUGINS));
  assert.ok(Array.isArray(PLUGIN_CATEGORIES));
  assert.ok(Array.isArray(PLUGIN_RISK_TIERS));
  assert.ok(Array.isArray(PLUGIN_PERMISSIONS));
  assert.ok(Array.isArray(CORE_COMMANDS));
  assert.equal(typeof filterPlugins, 'function');
  assert.equal(typeof validatePluginManifest, 'function');
  assert.equal(typeof exportOpenAiFunctionSchema, 'function');
  assert.equal(typeof buildPluginInstallCommand, 'function');
  assert.equal(typeof simulateVoiceTrigger, 'function');
  assert.equal(typeof mountPluginMarketplace, 'function');
  assert.equal(mountPluginMarketplaceDefault, mountPluginMarketplace);
  assert.match(source, /export function mountPluginMarketplace\s*\(\s*containerEl\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.match(source, /export const FEATURED_PLUGINS\s*=\s*Object\.freeze/);
  assert.match(source, /export const PLUGIN_CATEGORIES\s*=\s*Object\.freeze/);
  assert.match(source, /export function filterPlugins\s*\(\s*plugins\s*,\s*options\s*=\s*\{\}\s*\)/);
  assert.match(source, /export function validatePluginManifest\s*\(\s*manifest\s*\)/);
  assert.match(source, /export function exportOpenAiFunctionSchema\s*\(\s*plugin\s*\)/);
  assert.match(source, /export function buildPluginInstallCommand\s*\(\s*plugin\s*\)/);
});

test('constants mirror registry limits, permissions, and 24 core commands', () => {
  assert.equal(PLUGIN_CATEGORIES.length, 6);
  assert.deepEqual(PLUGIN_CATEGORIES, [
    'Smart Home',
    'Developer',
    'Gaming',
    'Media',
    'Travel',
    'Productivity',
  ]);
  assert.ok(Object.isFrozen(PLUGIN_CATEGORIES));
  assert.deepEqual(PLUGIN_RISK_TIERS, ['low', 'medium', 'confirm-gated']);
  assert.equal(CORE_COMMANDS.length, 24);
  assert.equal(RESERVED_TOOL_NAMES, CORE_COMMANDS);
  assert.ok(CORE_COMMANDS.includes('open_app'));
  assert.ok(CORE_COMMANDS.includes('capture_spatial_moment'));
  for (const permission of ['WORKSPACE_READ', 'WORKSPACE_WRITE', 'MEDIA_CONTROL', 'NETWORK_LOCAL', 'NOTIFICATION_POST']) {
    assert.ok(PLUGIN_PERMISSIONS.includes(permission), `missing permission ${permission}`);
    assert.equal(typeof PLUGIN_PERMISSION_DESCRIPTIONS[permission], 'string');
  }
  // Native Android registry permissions stay accepted too.
  for (const permission of ['NETWORK_LAN', 'AUDIO_NOTIFY', 'CLIPBOARD_READ', 'SMART_HOME']) {
    assert.ok(PLUGIN_PERMISSIONS.includes(permission));
  }
  assert.equal(PLUGIN_LIMITS.maxToolsPerPlugin, 64);
  assert.equal(PLUGIN_LIMITS.maxParamsPerTool, 32);
  assert.equal(PLUGIN_LIMITS.maxDescriptionLength, 512);
  assert.equal(PLUGIN_LIMITS.minTimeoutMs, 1);
  assert.equal(PLUGIN_LIMITS.maxTimeoutMs, 60_000);
  assert.equal(TOOL_NAME_REGEX.source, '^[a-z][a-z0-9_]{2,47}$');
  assert.equal(PLUGIN_ID_REGEX.source, TOOL_NAME_REGEX.source);
  assert.equal(PARAM_NAME_REGEX.source, '^[a-zA-Z_][a-zA-Z0-9_]{0,63}$');
  assert.equal(PLUGIN_MARKETPLACE_STYLE_ID, 'plugin-marketplace-styles');
  assert.ok(PLUGIN_MARKETPLACE_CSS.includes('.pm-shell'));
});

/* ── Catalog integrity ────────────────────────────────────────────────────── */

test('FEATURED_PLUGINS ships 10 frozen MIT plugins across every category and risk tier', () => {
  assert.equal(FEATURED_PLUGINS.length, 10);
  assert.ok(Object.isFrozen(FEATURED_PLUGINS));
  const expectedNames = [
    'Home Assistant Matter Bridge',
    'GitHub PR Voice Reviewer',
    'OBS & Stream Deck Trigger',
    'Plex / Jellyfin Cinema Pilot',
    'Flightradar24 Boarding Radar',
    'Obsidian Daily Vault Sync',
    'Spotify & Spatial Audio DJ',
    'Linear & Jira Issue Triage',
    'Docker & Kubernetes Pod Watch',
    'Pomodoro Focus Automator',
  ];
  assert.deepEqual(FEATURED_PLUGINS.map((plugin) => plugin.name).sort(), expectedNames.slice().sort());

  const seenCategories = new Set();
  const seenRisks = new Set();
  const seenIds = new Set();
  const seenTools = new Set();

  for (const plugin of FEATURED_PLUGINS) {
    assert.ok(Object.isFrozen(plugin));
    assert.ok(Object.isFrozen(plugin.permissions));
    assert.ok(Object.isFrozen(plugin.voiceExamples));
    assert.ok(Object.isFrozen(plugin.parameters));
    assert.ok(Object.isFrozen(plugin.parameters.properties));

    assert.equal(typeof plugin.id, 'string');
    assert.match(plugin.id, TOOL_NAME_REGEX);
    assert.ok(PLUGIN_ID_REGEX.test(plugin.id));
    assert.ok(!seenIds.has(plugin.id), `duplicate id ${plugin.id}`);
    seenIds.add(plugin.id);

    assert.equal(typeof plugin.name, 'string');
    assert.ok(plugin.name.trim().length > 0);
    assert.equal(typeof plugin.author, 'string');
    assert.ok(plugin.author.trim().length > 0);
    assert.match(plugin.version, /^\d+\.\d+\.\d+$/);
    assert.equal(plugin.license, 'MIT');
    assert.ok(PLUGIN_CATEGORIES.includes(plugin.category));
    seenCategories.add(plugin.category);
    assert.equal(typeof plugin.summary, 'string');
    assert.ok(plugin.summary.length > 20);

    assert.ok(Array.isArray(plugin.voiceExamples));
    assert.ok(plugin.voiceExamples.length >= 2 && plugin.voiceExamples.length <= 3);
    for (const phrase of plugin.voiceExamples) {
      assert.equal(typeof phrase, 'string');
      assert.ok(phrase.trim().length > 3);
    }

    assert.ok(Array.isArray(plugin.permissions));
    assert.ok(plugin.permissions.length > 0);
    for (const permission of plugin.permissions) {
      assert.ok(PLUGIN_PERMISSIONS.includes(permission), `${plugin.id} has unknown permission ${permission}`);
    }

    assert.ok(PLUGIN_RISK_TIERS.includes(plugin.riskTier));
    seenRisks.add(plugin.riskTier);

    assert.equal(typeof plugin.toolName, 'string');
    assert.match(plugin.toolName, TOOL_NAME_REGEX);
    assert.ok(!CORE_COMMANDS.includes(plugin.toolName), `${plugin.toolName} shadows a core command`);
    assert.ok(!seenTools.has(plugin.toolName), `duplicate toolName ${plugin.toolName}`);
    seenTools.add(plugin.toolName);

    assert.equal(plugin.parameters.type, 'object');
    assert.ok(plugin.parameters.properties && typeof plugin.parameters.properties === 'object');
    assert.ok(Array.isArray(plugin.parameters.required));
    for (const requiredName of plugin.parameters.required) {
      assert.ok(Object.prototype.hasOwnProperty.call(plugin.parameters.properties, requiredName));
    }

    assert.equal(typeof plugin.manifestJson, 'string');
    const parsed = JSON.parse(plugin.manifestJson);
    assert.equal(parsed.schemaVersion, 1);
    assert.equal(parsed.pluginId, plugin.id);
    assert.equal(parsed.version, plugin.version);
    assert.equal(parsed.author, plugin.author);
    assert.equal(parsed.displayName, plugin.name);
    assert.deepEqual(parsed.permissions, [...plugin.permissions]);
    assert.equal(parsed.tools.length, 1);
    assert.equal(parsed.tools[0].name, plugin.toolName);
    assert.equal(parsed.tools[0].description, plugin.summary);
    assert.equal(parsed.tools[0].requiresUserConfirmation, plugin.riskTier === 'confirm-gated');
    assert.deepEqual(parsed.tools[0].parameters, plugin.parameters);
    assert.ok(plugin.permissions.includes(parsed.tools[0].requiredPermission));

    const pluginValidation = validatePluginManifest(plugin);
    assert.equal(pluginValidation.valid, true, `${plugin.id}: ${pluginValidation.errors.join('; ')}`);
    assert.deepEqual(pluginValidation.errors, []);
    const manifestValidation = validatePluginManifest(plugin.manifestJson);
    assert.equal(manifestValidation.valid, true, `${plugin.id}: ${manifestValidation.errors.join('; ')}`);
  }

  assert.deepEqual([...seenCategories].sort(), [...PLUGIN_CATEGORIES].sort());
  assert.deepEqual([...seenRisks].sort(), [...PLUGIN_RISK_TIERS].sort());
});

test('manifestJson parses and every featured plugin exports an OpenAI function tool', () => {
  for (const plugin of FEATURED_PLUGINS) {
    const tool = exportOpenAiFunctionSchema(plugin);
    assert.deepEqual(Object.keys(tool), ['type', 'name', 'description', 'parameters']);
    assert.equal(tool.type, 'function');
    assert.equal(tool.name, plugin.toolName);
    assert.equal(tool.description, plugin.summary);
    assert.deepEqual(tool.parameters, plugin.parameters);
    assert.notEqual(tool.parameters, plugin.parameters, 'schema export must be a clone');
  }
});

/* ── Filtering ─────────────────────────────────────────────────────────────── */

test('filterPlugins filters by category, risk ceiling, and multi-token query', () => {
  assert.equal(filterPlugins(FEATURED_PLUGINS, {}).length, 10);
  assert.equal(filterPlugins(FEATURED_PLUGINS, { category: 'all' }).length, 10);
  assert.equal(filterPlugins(FEATURED_PLUGINS, { category: 'ALL' }).length, 10);
  assert.equal(filterPlugins(FEATURED_PLUGINS, { category: '' }).length, 10);

  const developer = filterPlugins(FEATURED_PLUGINS, { category: 'Developer' });
  assert.deepEqual(developer.map((p) => p.id).sort(), [
    'docker_kubernetes_pod_watch',
    'github_pr_voice_reviewer',
  ]);
  const developerLower = filterPlugins(FEATURED_PLUGINS, { category: 'developer' });
  assert.deepEqual(developerLower.map((p) => p.id), developer.map((p) => p.id));
  assert.deepEqual(filterPlugins(FEATURED_PLUGINS, { category: 'Unknown' }), []);

  const smartHome = filterPlugins(FEATURED_PLUGINS, { category: 'Smart Home' });
  assert.deepEqual(smartHome.map((p) => p.id), ['home_assistant_matter_bridge']);

  const low = filterPlugins(FEATURED_PLUGINS, { maxRisk: 'low' });
  assert.equal(low.length, 4);
  assert.ok(low.every((p) => p.riskTier === 'low'));

  const medium = filterPlugins(FEATURED_PLUGINS, { maxRisk: 'medium' });
  assert.equal(medium.length, 7);
  assert.ok(medium.every((p) => p.riskTier === 'low' || p.riskTier === 'medium'));
  assert.ok(!medium.some((p) => p.riskTier === 'confirm-gated'));

  const gated = filterPlugins(FEATURED_PLUGINS, { maxRisk: 'confirm-gated' });
  assert.equal(gated.length, 10);
  assert.equal(filterPlugins(FEATURED_PLUGINS, { maxRisk: 'all' }).length, 10);
  assert.deepEqual(filterPlugins(FEATURED_PLUGINS, { maxRisk: 'extreme' }), []);

  const queryResult = filterPlugins(FEATURED_PLUGINS, { query: 'github PR' });
  assert.deepEqual(queryResult.map((p) => p.id), ['github_pr_voice_reviewer']);

  const permissionQuery = filterPlugins(FEATURED_PLUGINS, { query: 'MEDIA_CONTROL' });
  assert.ok(permissionQuery.length >= 4);
  assert.ok(permissionQuery.every((p) => p.permissions.includes('MEDIA_CONTROL')));

  const combined = filterPlugins(FEATURED_PLUGINS, {
    category: 'Developer',
    query: 'kubernetes',
    maxRisk: 'confirm-gated',
  });
  assert.deepEqual(combined.map((p) => p.id), ['docker_kubernetes_pod_watch']);

  const emptyQuery = filterPlugins(FEATURED_PLUGINS, { query: 'zzzz-no-match' });
  assert.deepEqual(emptyQuery, []);

  // Search also matches voice examples and JSON schema text.
  assert.deepEqual(
    filterPlugins(FEATURED_PLUGINS, { query: 'boardroom' }),
    [],
  );
  assert.ok(filterPlugins(FEATURED_PLUGINS, { query: 'thermostat' }).some((p) => p.id === 'home_assistant_matter_bridge'));
  assert.ok(filterPlugins(FEATURED_PLUGINS, { query: 'pullNumber' }).some((p) => p.id === 'github_pr_voice_reviewer'));
  assert.equal(filterPlugins(FEATURED_PLUGINS, null).length, 10);
});

/* ── Manifest validation ───────────────────────────────────────────────────── */

function cloneManifest(plugin = FEATURED_PLUGINS[0]) {
  return JSON.parse(plugin.manifestJson);
}

test('validatePluginManifest accepts valid manifest objects and JSON strings', () => {
  const manifest = cloneManifest();
  const fromObject = validatePluginManifest(manifest);
  assert.equal(fromObject.valid, true);
  assert.equal(fromObject.isValid, true);
  assert.equal(fromObject.ok, true);
  assert.deepEqual(fromObject.errors, []);
  assert.ok(Object.isFrozen(fromObject));
  assert.ok(Object.isFrozen(fromObject.errors));
  assert.deepEqual(Object.keys(fromObject), ['valid', 'errors']);

  const fromString = validatePluginManifest(JSON.stringify(manifest));
  assert.equal(fromString.valid, true);

  // schemaVersion defaults to 1 when omitted (mirrors Kotlin data class default).
  const noVersion = cloneManifest();
  delete noVersion.schemaVersion;
  assert.equal(validatePluginManifest(noVersion).valid, true);

  // Empty permissions are allowed.
  const noPerms = cloneManifest();
  noPerms.permissions = [];
  delete noPerms.tools[0].requiredPermission;
  assert.equal(validatePluginManifest(noPerms).valid, true);

  // Kotlin-style ToolParamSpec arrays are also accepted.
  const knative = {
    schemaVersion: 1,
    pluginId: 'com_example_home',
    version: '1.0.0',
    author: 'Example',
    displayName: 'Home Lights',
    permissions: ['NETWORK_LAN', 'SMART_HOME'],
    tools: [
      {
        name: 'plugin_home_set_light',
        description: 'Set a room light to on or off.',
        requiresUserConfirmation: true,
        timeoutMs: 5000,
        requiredPermission: 'SMART_HOME',
        parameters: [
          { name: 'room', type: 'STRING', description: 'Room name', required: true, maxLength: 40 },
          { name: 'on', type: 'BOOLEAN', description: 'True to turn on', required: true },
          { name: 'mode', type: 'ENUM', enumValues: ['day', 'night'], required: false },
          { name: 'tags', type: 'ARRAY', itemType: 'STRING', minItems: 0, maxItems: 4 },
        ],
      },
    ],
  };
  const knativeResult = validatePluginManifest(knative);
  assert.equal(knativeResult.valid, true, knativeResult.errors.join('; '));
});

test('validatePluginManifest rejects malformed JSON, blank strings, and non-objects', () => {
  assert.equal(validatePluginManifest('').valid, false);
  assert.match(validatePluginManifest('   ').errors[0], /blank/i);
  const badJson = validatePluginManifest('{not json');
  assert.equal(badJson.valid, false);
  assert.match(badJson.errors[0], /Invalid plugin manifest JSON/);
  for (const bad of [null, undefined, 42, true, [], '[]']) {
    const result = validatePluginManifest(bad);
    assert.equal(result.valid, false);
    assert.ok(result.errors.length > 0);
  }
});

test('validatePluginManifest strictly enforces identifier regexes and core collisions', () => {
  const cases = [
    ['Uppercase', false],
    ['ab', false],
    ['1abc', false],
    ['has-dash', false],
    ['has.dot', false],
    ['a'.repeat(49), false],
    ['abc', true],
    ['a' + 'b'.repeat(47), true],
    ['valid_id_123', true],
  ];
  for (const [pluginId, expected] of cases) {
    const manifest = cloneManifest();
    manifest.pluginId = pluginId;
    const result = validatePluginManifest(manifest);
    assert.equal(result.valid, expected, `pluginId ${pluginId}: ${result.errors.join('; ')}`);
    if (!expected) assert.ok(result.errors.some((error) => /Invalid pluginId/.test(error)));
  }

  for (const toolName of ['ab', 'BadName', '1tool', 'tool-name', 'a'.repeat(49)]) {
    const manifest = cloneManifest();
    manifest.tools[0].name = toolName;
    const result = validatePluginManifest(manifest);
    assert.equal(result.valid, false, `${toolName} should be rejected`);
    assert.ok(result.errors.some((error) => /Invalid tool name/.test(error)));
  }

  for (const coreName of CORE_COMMANDS) {
    const manifest = cloneManifest();
    manifest.tools[0].name = coreName;
    const result = validatePluginManifest(manifest);
    assert.equal(result.valid, false, `${coreName} should be reserved`);
    assert.ok(
      result.errors.some((error) => error.includes('reserved for a Blood Aura core command')),
      result.errors.join('; '),
    );
  }

  const dupTools = cloneManifest();
  dupTools.tools.push({ ...dupTools.tools[0] });
  const dupResult = validatePluginManifest(dupTools);
  assert.equal(dupResult.valid, false);
  assert.ok(dupResult.errors.some((error) => /Duplicate tool name/.test(error)));
});

test('validatePluginManifest validates manifest metadata, permissions, timeouts, and unknown fields', () => {
  const badVersion = cloneManifest();
  badVersion.version = '   ';
  assert.ok(validatePluginManifest(badVersion).errors.some((e) => /version must not be blank/.test(e)));

  const badAuthor = cloneManifest();
  badAuthor.author = '';
  assert.ok(validatePluginManifest(badAuthor).errors.some((e) => /author must not be blank/.test(e)));

  const longName = cloneManifest();
  longName.displayName = 'x'.repeat(81);
  assert.ok(validatePluginManifest(longName).errors.some((e) => /displayName is too long/.test(e)));

  const badSchema = cloneManifest();
  badSchema.schemaVersion = 2;
  assert.ok(validatePluginManifest(badSchema).errors.some((e) => /Unsupported manifest schemaVersion/.test(e)));

  const unknownField = cloneManifest();
  unknownField.sneaky = true;
  assert.ok(validatePluginManifest(unknownField).errors.some((e) => /Unknown manifest field 'sneaky'/.test(e)));

  const badPermissions = cloneManifest();
  badPermissions.permissions.push('ROOT_ACCESS');
  const badPermResult = validatePluginManifest(badPermissions);
  assert.equal(badPermResult.valid, false);
  assert.ok(badPermResult.errors.some((e) => /Unknown permission 'ROOT_ACCESS'/.test(e)));

  const nonStringPermission = cloneManifest();
  nonStringPermission.permissions = [42];
  assert.ok(validatePluginManifest(nonStringPermission).errors.some((e) => /must be a string/.test(e)));

  const duplicatePermission = cloneManifest();
  duplicatePermission.permissions = ['SMART_HOME', 'SMART_HOME'];
  assert.ok(validatePluginManifest(duplicatePermission).errors.some((e) => /Duplicate permission/.test(e)));

  const permissionNotArray = cloneManifest();
  permissionNotArray.permissions = 'SMART_HOME';
  assert.ok(validatePluginManifest(permissionNotArray).errors.some((e) => /permissions must be an array/.test(e)));

  const undeclaredPermission = cloneManifest();
  undeclaredPermission.tools[0].requiredPermission = 'WORKSPACE_WRITE';
  assert.ok(
    validatePluginManifest(undeclaredPermission).errors.some((e) => /not declared in manifest permissions/.test(e)),
  );

  const badPermissionName = cloneManifest();
  badPermissionName.tools[0].requiredPermission = 'IMAGINARY';
  assert.ok(validatePluginManifest(badPermissionName).errors.some((e) => /requiredPermission 'IMAGINARY' is invalid/.test(e)));

  for (const timeout of [0, -1, 60_001, 1.5, '5000', null]) {
    const manifest = cloneManifest();
    manifest.tools[0].timeoutMs = timeout;
    assert.ok(
      validatePluginManifest(manifest).errors.some((e) => /timeoutMs/.test(e)),
      `timeout ${String(timeout)} should be rejected`,
    );
  }

  const badDescriptionBlank = cloneManifest();
  badDescriptionBlank.tools[0].description = '   ';
  assert.ok(validatePluginManifest(badDescriptionBlank).errors.some((e) => /non-blank description/.test(e)));

  const badDescriptionLong = cloneManifest();
  badDescriptionLong.tools[0].description = 'x'.repeat(513);
  assert.ok(validatePluginManifest(badDescriptionLong).errors.some((e) => /description exceeds 512/.test(e)));

  const badConfirmFlag = cloneManifest();
  badConfirmFlag.tools[0].requiresUserConfirmation = 'yes';
  assert.ok(validatePluginManifest(badConfirmFlag).errors.some((e) => /requiresUserConfirmation must be a boolean/.test(e)));

  const noTools = cloneManifest();
  noTools.tools = [];
  assert.ok(validatePluginManifest(noTools).errors.some((e) => /at least one tool/.test(e)));

  const missingTools = cloneManifest();
  delete missingTools.tools;
  assert.ok(validatePluginManifest(missingTools).errors.some((e) => /at least one tool/.test(e)));

  const unknownToolField = cloneManifest();
  unknownToolField.tools[0].networkHost = 'evil.example';
  assert.ok(validatePluginManifest(unknownToolField).errors.some((e) => /Unknown field 'networkHost'/.test(e)));

  const tooManyTools = cloneManifest();
  for (let i = 0; i < 64; i += 1) {
    tooManyTools.tools.push({
      ...tooManyTools.tools[0],
      name: `extra_tool_${String(i).padStart(2, '0')}`,
    });
  }
  assert.ok(validatePluginManifest(tooManyTools).errors.some((e) => /maximum is 64/.test(e)));
});

test('validatePluginManifest strictly validates JSON Schema parameters', () => {
  const mutate = (fn) => {
    const manifest = cloneManifest();
    fn(manifest.tools[0].parameters);
    return validatePluginManifest(manifest);
  };

  assert.ok(mutate((p) => { p.type = 'array'; }).errors.some((e) => /type must be 'object'/.test(e)));
  assert.ok(mutate((p) => { p.bogusKeyword = true; }).errors.some((e) => /Unsupported JSON Schema keyword/.test(e)));
  assert.ok(mutate((p) => { p.properties.action.type = 'float'; }).errors.some((e) => /\.type must be one of/.test(e)));
  assert.ok(mutate((p) => { p.properties['bad-name'] = { type: 'string' }; }).errors.some((e) => /Invalid parameter name/.test(e)));
  assert.ok(mutate((p) => { p.properties.__proto__x = { type: 'string' }; delete p.properties.__proto__x; p.properties.constructor = { type: 'string' }; }).errors.some((e) => /Invalid parameter name 'constructor'/.test(e)));
  assert.ok(mutate((p) => { p.required = ['action', 'action']; }).errors.some((e) => /duplicate 'action'/.test(e)));
  assert.ok(mutate((p) => { p.required.push('ghost'); }).errors.some((e) => /unknown property 'ghost'/.test(e)));
  assert.ok(mutate((p) => { p.required = 'action'; }).errors.some((e) => /required must be an array/.test(e)));
  assert.ok(mutate((p) => { p.properties.action.enum = []; }).errors.some((e) => /enum must be a non-empty array/.test(e)));
  assert.ok(mutate((p) => { p.properties.action.enum = ['turn_on', 'turn_on']; }).errors.some((e) => /duplicate value/.test(e)));
  assert.ok(mutate((p) => { p.properties.action.enum = ['turn_on', 5]; }).errors.some((e) => /must be a string for type string/.test(e)));
  assert.ok(mutate((p) => { p.properties.brightness.minimum = 100; p.properties.brightness.maximum = 0; }).errors.some((e) => /minimum must not exceed maximum/.test(e)));
  assert.ok(mutate((p) => { p.properties.brightness.minimum = Number.NaN; }).errors.some((e) => /minimum must be a finite number/.test(e)));
  assert.ok(mutate((p) => { p.properties.entity.maxLength = 0; }).errors.some((e) => /maxLength must be positive/.test(e)));
  assert.ok(mutate((p) => { p.properties.entity.maxLength = -5; }).errors.some((e) => /maxLength must be a non-negative integer/.test(e)));
  assert.ok(mutate((p) => { p.properties.entity.pattern = '['; }).errors.some((e) => /not a valid regular expression/.test(e)));
  assert.ok(mutate((p) => { p.properties.entity.pattern = 42; }).errors.some((e) => /pattern must be a string/.test(e)));
  assert.ok(mutate((p) => { p.additionalProperties = 'no'; }).errors.some((e) => /additionalProperties must be a boolean/.test(e)));
  assert.ok(mutate((p) => { p.properties.list = { type: 'array' }; }).errors.some((e) => /items is required for array schema/.test(e)));
  assert.ok(mutate((p) => { p.properties.list = { type: 'array', items: { type: 'array', items: { type: 'string' } } }; }).errors.some((e) => /nested array items/.test(e)));
  assert.ok(mutate((p) => { p.properties.list = { type: 'array', items: { type: 'string' }, minItems: 5, maxItems: 2 }; }).errors.some((e) => /minItems must not exceed maxItems/.test(e)));
  assert.ok(mutate((p) => { p.properties.list = { type: 'array', items: { type: 'string' }, minItems: -1 }; }).errors.some((e) => /minItems must be a non-negative integer/.test(e)));
  assert.ok(mutate((p) => { p.properties.flag = { type: 'boolean', minimum: 1 }; }).errors.some((e) => /minimum is not valid for type boolean/.test(e)));
  assert.ok(mutate((p) => { p.properties.entity.description = 'x'.repeat(513); }).errors.some((e) => /description exceeds 512/.test(e)));
  assert.ok(mutate((p) => { for (let i = 0; i < 35; i += 1) p.properties[`extra_${i}`] = { type: 'string' }; }).errors.some((e) => /maximum is 32/.test(e)));

  // Valid schema with string pattern, array, nested object and enum stays valid.
  const validManifest = cloneManifest();
  validManifest.tools[0].parameters = {
    type: 'object',
    properties: {
      query: { type: 'string', minLength: 1, maxLength: 80, pattern: '^[a-z0-9 ]+$' },
      tags: { type: 'array', items: { type: 'string', enum: ['a', 'b'] }, minItems: 0, maxItems: 3 },
      config: {
        type: 'object',
        properties: { retries: { type: 'integer', minimum: 0, maximum: 5 } },
        required: ['retries'],
        additionalProperties: false,
      },
      level: { type: 'number', minimum: 0, maximum: 1 },
      enabled: { type: 'boolean' },
    },
    required: ['query'],
    additionalProperties: false,
  };
  const validResult = validatePluginManifest(validManifest);
  assert.equal(validResult.valid, true, validResult.errors.join('; '));
});

test('validatePluginManifest validates Kotlin ToolParamSpec arrays', () => {
  const baseSpec = () => ({
    schemaVersion: 1,
    pluginId: 'param_spec_demo',
    version: '1.0.0',
    author: 'Tester',
    displayName: 'Param Spec Demo',
    permissions: ['WORKSPACE_READ'],
    tools: [{ name: 'param_spec_tool', description: 'Testing specs.', parameters: [] }],
  });

  const goodSpec = () => {
    const manifest = baseSpec();
    manifest.tools[0].parameters = [
      { name: 'text', type: 'STRING', description: 'Text', required: true, maxLength: 10, regex: '^[a-z]+$' },
      { name: 'count', type: 'INTEGER', min: 0, max: 5 },
      { name: 'ratio', type: 'NUMBER', min: 0, max: 1 },
      { name: 'flag', type: 'BOOLEAN' },
      { name: 'mode', type: 'ENUM', enumValues: ['a', 'b'] },
      { name: 'tags', type: 'ARRAY', itemType: 'ENUM', enumValues: ['x', 'y'], minItems: 0, maxItems: 2 },
    ];
    return manifest;
  };
  assert.equal(validatePluginManifest(goodSpec()).valid, true);

  const bads = [
    (m) => { m.tools[0].parameters[0].unknown = 1; },
    (m) => { m.tools[0].parameters.push({ name: 'text', type: 'STRING' }); },
    (m) => { m.tools[0].parameters.push({ name: '1bad', type: 'STRING' }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'FLOAT' }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'ENUM', enumValues: [] }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'ENUM', enumValues: ['a', 'a'] }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'ARRAY', itemType: 'ARRAY' }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'INTEGER', min: 5, max: 1 }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'INTEGER', min: Number.POSITIVE_INFINITY }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'STRING', maxLength: 0 }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'STRING', regex: '[' }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'ARRAY', minItems: 3, maxItems: 1 }); },
    (m) => { m.tools[0].parameters.push({ name: 'bad', type: 'STRING', required: 'yes' }); },
  ];
  for (const mutate of bads) {
    const manifest = goodSpec();
    mutate(manifest);
    assert.equal(validatePluginManifest(manifest).valid, false, mutate.toString());
  }
});

test('validatePluginManifest validates plugin-shaped objects too', () => {
  const plugin = FEATURED_PLUGINS[1];
  assert.equal(validatePluginManifest(plugin).valid, true);

  const badId = { ...plugin, id: 'Bad-ID' };
  assert.ok(validatePluginManifest(badId).errors.some((e) => /Invalid pluginId/.test(e)));

  const coreShadow = { ...plugin, toolName: 'media_control' };
  assert.ok(validatePluginManifest(coreShadow).errors.some((e) => /reserved for a Blood Aura core command/.test(e)));

  const badRisk = { ...plugin, riskTier: 'critical' };
  assert.ok(validatePluginManifest(badRisk).errors.some((e) => /Invalid riskTier/.test(e)));

  const badCategory = { ...plugin, category: 'Finance' };
  assert.ok(validatePluginManifest(badCategory).errors.some((e) => /Invalid category/.test(e)));

  const badPermissions = { ...plugin, permissions: ['NOPE'] };
  assert.ok(validatePluginManifest(badPermissions).errors.some((e) => /Unknown permission 'NOPE'/.test(e)));

  const unknownField = { ...plugin, malicious: true };
  assert.ok(validatePluginManifest(unknownField).errors.some((e) => /Unknown plugin field 'malicious'/.test(e)));

  const badManifestJson = { ...plugin, manifestJson: 123 };
  assert.ok(validatePluginManifest(badManifestJson).errors.some((e) => /manifestJson must be a string/.test(e)));
});

/* ── OpenAI schema export ──────────────────────────────────────────────────── */

test('exportOpenAiFunctionSchema emits exact Responses API function tool JSON', () => {
  const plugin = FEATURED_PLUGINS[0];
  const schema = exportOpenAiFunctionSchema(plugin);
  assert.deepEqual(schema, {
    type: 'function',
    name: 'home_matter_bridge',
    description: plugin.summary,
    parameters: plugin.parameters,
  });
  assert.ok(!('function' in schema));
  assert.ok(!('strict' in schema));

  // Mutating exported schema must not mutate the frozen catalog.
  schema.parameters.properties.action.enum.push('hacked');
  schema.name = 'changed';
  assert.equal(exportOpenAiFunctionSchema(plugin).name, plugin.toolName);
  assert.ok(!plugin.parameters.properties.action.enum.includes('hacked'));

  const fromManifest = exportOpenAiFunctionSchema(JSON.parse(plugin.manifestJson));
  assert.deepEqual(fromManifest, exportOpenAiFunctionSchema(plugin));

  const withSpecs = {
    pluginId: 'spec_export_demo',
    displayName: 'Spec Export Demo',
    version: '1.0.0',
    author: 'Tester',
    permissions: ['WORKSPACE_READ'],
    tools: [
      {
        name: 'spec_export_tool',
        description: 'Exports ToolParamSpec parameters.',
        parameters: [
          { name: 'query', type: 'STRING', description: 'Search text', required: true, maxLength: 40 },
          { name: 'limit', type: 'INTEGER', min: 1, max: 10 },
          { name: 'tags', type: 'ARRAY', itemType: 'ENUM', enumValues: ['a', 'b'] },
        ],
      },
    ],
  };
  const exported = exportOpenAiFunctionSchema(withSpecs);
  assert.equal(exported.type, 'function');
  assert.equal(exported.name, 'spec_export_tool');
  assert.equal(exported.parameters.type, 'object');
  assert.deepEqual(exported.parameters.required, ['query']);
  assert.deepEqual(exported.parameters.properties.query, {
    description: 'Search text',
    type: 'string',
    maxLength: 40,
  });
  assert.deepEqual(exported.parameters.properties.limit, { type: 'integer', minimum: 1, maximum: 10 });
  assert.deepEqual(exported.parameters.properties.tags, {
    type: 'array',
    items: { type: 'string', enum: ['a', 'b'] },
  });

  assert.throws(() => exportOpenAiFunctionSchema(null), TypeError);
  assert.throws(() => exportOpenAiFunctionSchema({}), TypeError);
  assert.throws(() => exportOpenAiFunctionSchema({ toolName: '' }), TypeError);
});

test('exportOpenAiToolsFromManifest exports every tool and tolerates invalid input', () => {
  const manifest = JSON.parse(FEATURED_PLUGINS[0].manifestJson);
  manifest.tools.push({
    name: 'home_matter_scene',
    description: 'Activate a scene.',
    parameters: { type: 'object', properties: { scene: { type: 'string' } }, required: ['scene'] },
  });
  const tools = exportOpenAiToolsFromManifest(manifest);
  assert.equal(tools.length, 2);
  assert.equal(tools[0].name, 'home_matter_bridge');
  assert.equal(tools[1].name, 'home_matter_scene');
  assert.equal(tools[1].type, 'function');
  assert.deepEqual(exportOpenAiToolsFromManifest('{bad'), []);
  assert.deepEqual(exportOpenAiToolsFromManifest(null), []);
  assert.deepEqual(exportOpenAiToolsFromManifest({}), []);
  assert.equal(exportOpenAiToolsFromManifest(FEATURED_PLUGINS[2]).length, 1);
});

/* ── Argument validation ───────────────────────────────────────────────────── */

test('validateToolArguments enforces types, required fields, enums, bounds, and unknown fields', () => {
  const plugin = FEATURED_PLUGINS[0];
  const good = validateToolArguments(plugin, { action: 'turn_on', entity: 'light.living_room' });
  assert.equal(good.valid, true);

  assert.equal(validateToolArguments(plugin, { entity: 'light.living_room' }).valid, false);
  assert.equal(validateToolArguments(plugin, { action: 'turn_on' }).valid, false);
  assert.equal(validateToolArguments(plugin, { action: 'turn_on', entity: 'x', extra: true }).valid, false);
  assert.equal(validateToolArguments(plugin, { action: 'explode', entity: 'x' }).valid, false);
  assert.equal(validateToolArguments(plugin, { action: 'turn_on', entity: 'x', brightness: 101 }).valid, false);
  assert.equal(validateToolArguments(plugin, { action: 'turn_on', entity: 'x', brightness: 1.5 }).valid, false);
  assert.equal(validateToolArguments(plugin, { action: 'turn_on', entity: 'x', brightness: '50' }).valid, false);
  assert.equal(validateToolArguments(plugin, { action: 'turn_on', entity: 'x', temperature: 40 }).valid, false);
  assert.equal(validateToolArguments(plugin, null).valid, false);

  const customSchema = {
    type: 'object',
    properties: {
      text: { type: 'string', minLength: 2, maxLength: 5, pattern: '^[a-z]+$' },
      tags: { type: 'array', items: { type: 'string' }, minItems: 1, maxItems: 2 },
      nested: {
        type: 'object',
        properties: { count: { type: 'integer', minimum: 0 } },
        required: ['count'],
      },
    },
    required: ['text'],
  };
  assert.equal(validateToolArguments(customSchema, { text: 'abc' }).valid, true);
  assert.equal(validateToolArguments(customSchema, { text: 'a' }).valid, false);
  assert.equal(validateToolArguments(customSchema, { text: 'abcdef' }).valid, false);
  assert.equal(validateToolArguments(customSchema, { text: 'ABC' }).valid, false);
  assert.equal(validateToolArguments(customSchema, { text: 'abc', tags: [] }).valid, false);
  assert.equal(validateToolArguments(customSchema, { text: 'abc', tags: ['a', 'b', 'c'] }).valid, false);
  assert.equal(validateToolArguments(customSchema, { text: 'abc', nested: {} }).valid, false);
  assert.equal(validateToolArguments(customSchema, { text: 'abc', nested: { count: 2 } }).valid, true);
});

/* ── Safe install command ──────────────────────────────────────────────────── */

test('buildPluginInstallCommand generates safe quoted CLI snippets with heredoc manifest', () => {
  for (const plugin of FEATURED_PLUGINS) {
    const command = buildPluginInstallCommand(plugin);
    assert.match(command, /^aura plugin install \\/);
    assert.ok(command.includes('--manifest /dev/stdin'));
    assert.ok(command.includes(`--id '${plugin.id}'`));
    assert.ok(command.includes(`--version '${plugin.version}'`));
    assert.ok(command.includes(`--risk '${plugin.riskTier}'`));
    assert.ok(command.includes(`<<'AURA_PLUGIN_MANIFEST'\n`));
    assert.ok(command.endsWith('\nAURA_PLUGIN_MANIFEST'));
    for (const permission of plugin.permissions) {
      assert.ok(command.includes(`--grant '${permission}'`));
    }
    if (plugin.riskTier === 'confirm-gated') {
      assert.ok(command.includes('--confirm-high-risk'));
      assert.ok(!command.includes('--yes'));
    } else {
      assert.ok(command.includes('--yes'));
      assert.ok(!command.includes('--confirm-high-risk'));
    }
    const heredocBody = command.slice(
      command.indexOf("<<'AURA_PLUGIN_MANIFEST'\n") + "<<'AURA_PLUGIN_MANIFEST'\n".length,
      command.lastIndexOf('\nAURA_PLUGIN_MANIFEST'),
    );
    assert.equal(validatePluginManifest(heredocBody).valid, true);
  }
});

test('buildPluginInstallCommand escapes shell metacharacters and avoids heredoc collisions', () => {
  const malicious = {
    id: "evil'; rm -rf / #",
    toolName: 'safe_tool_name',
    name: 'Evil $(whoami) Plugin',
    author: 'Tester',
    version: "1.0.0'; touch /tmp/pwned",
    riskTier: 'confirm-gated',
    summary: 'Attempts command injection.',
    voiceExamples: ['run evil'],
    permissions: ['WORKSPACE_READ'],
    parameters: { type: 'object', properties: {}, required: [] },
    manifestJson: JSON.stringify({
      schemaVersion: 1,
      pluginId: 'safe_plugin_id',
      version: '1.0.0',
      author: 'Tester',
      displayName: 'AURA_PLUGIN_MANIFEST collision',
      permissions: ['WORKSPACE_READ'],
      tools: [{ name: 'safe_tool_name', description: 'Safe.', parameters: { type: 'object', properties: {} } }],
    }),
  };
  const command = buildPluginInstallCommand(malicious);
  assert.ok(command.includes(`--id 'evil'\\''; rm -rf / #'`));
  assert.ok(command.includes(`--version '1.0.0'\\''; touch /tmp/pwned'`));
  assert.ok(command.includes("<<'AURA_PLUGIN_MANIFEST_'"));
  assert.ok(command.endsWith("\nAURA_PLUGIN_MANIFEST_"));
  assert.ok(!command.includes('\nAURA_PLUGIN_MANIFEST\n'));
  assert.throws(() => buildPluginInstallCommand(null), TypeError);
});

/* ── Voice-trigger dry-run simulation ──────────────────────────────────────── */

test('simulateVoiceTrigger produces deterministic OpenAI function_call dry runs', () => {
  const plugin = FEATURED_PLUGINS[6]; // Spotify & Spatial Audio DJ
  const result = simulateVoiceTrigger(plugin, 'skip this track and turn the volume to 35 percent');
  assert.equal(result.ok, true);
  assert.equal(result.dryRun, true);
  assert.equal(result.status, 'dry-run');
  assert.equal(result.pluginId, plugin.id);
  assert.equal(result.toolName, plugin.toolName);
  assert.equal(result.arguments.action, 'next');
  assert.equal(result.arguments.volume, 35);
  assert.equal(result.validation.valid, true);
  assert.equal(result.requiresConfirmation, false);
  assert.equal(result.confirmationStatus, 'not-required');
  assert.equal(result.permissionGranted, true);
  assert.equal(result.blocked, false);

  assert.equal(result.toolCall.type, 'function_call');
  assert.equal(result.toolCall.name, plugin.toolName);
  assert.match(result.toolCall.call_id, /^call_dryrun_[0-9a-f]{8}$/);
  assert.match(result.toolCall.id, /^fc_dryrun_[0-9a-f]{8}$/);
  const parsedArgs = JSON.parse(result.toolCall.arguments);
  assert.deepEqual(parsedArgs, result.arguments);
  assert.deepEqual(result.functionCall, result.toolCall);
  assert.equal(result.openAiTool.name, plugin.toolName);
  assert.equal(result.requestPreview.tool_choice.name, plugin.toolName);
  assert.equal(result.requestPreview.tools.length, 1);
  assert.equal(result.requestPreview.input, 'skip this track and turn the volume to 35 percent');

  // Deterministic without explicit callId.
  const again = simulateVoiceTrigger(plugin, 'skip this track and turn the volume to 35 percent');
  assert.deepEqual(again.toolCall, result.toolCall);

  // Explicit callId override.
  const customCall = simulateVoiceTrigger(plugin, 'play lo-fi focus beats', { callId: 'call_manual_1' });
  assert.equal(customCall.toolCall.call_id, 'call_manual_1');
  assert.equal(customCall.toolCall.type, 'function_call');

  // Empty phrase falls back to first voice example.
  const fallback = simulateVoiceTrigger(plugin, '');
  assert.equal(fallback.phrase, plugin.voiceExamples[0]);
  assert.equal(fallback.arguments.action, 'play');
  assert.equal(fallback.matchedExampleIndex, 0);
});

test('simulateVoiceTrigger handles confirm-gated plugins and permission gates', () => {
  const github = FEATURED_PLUGINS[1];
  const review = simulateVoiceTrigger(github, 'review pull request 482 in blood-aura');
  assert.equal(review.ok, true);
  assert.equal(review.arguments.pullNumber, 482);
  assert.equal(review.arguments.repo, 'nearbycoder/blood-aura');
  assert.equal(review.requiresConfirmation, true);
  assert.equal(review.confirmationRequired, true);
  assert.equal(review.confirmationStatus, 'pending');
  assert.match(review.summary, /explicit user confirmation/);

  const blocked = simulateVoiceTrigger(github, 'approve the latest review', {
    grantedPermissions: ['NETWORK_LOCAL'],
  });
  assert.equal(blocked.permissionGranted, false);
  assert.equal(blocked.blocked, true);
  assert.deepEqual(blocked.missingPermissions.sort(), ['WORKSPACE_READ', 'WORKSPACE_WRITE']);

  const docker = FEATURED_PLUGINS[8];
  const restart = simulateVoiceTrigger(docker, 'restart the checkout pod after confirming');
  assert.equal(restart.ok, true);
  assert.equal(restart.arguments.runtime, 'kubernetes');
  assert.equal(restart.arguments.action, 'restart_pod');
  assert.equal(restart.requiresConfirmation, true);

  const pomodoro = FEATURED_PLUGINS[9];
  const focus = simulateVoiceTrigger(pomodoro, 'start a 25 minute focus pod session');
  assert.equal(focus.ok, true);
  assert.equal(focus.arguments.action, 'start');
  assert.equal(focus.arguments.minutes, 25);
  assert.equal(focus.requiresConfirmation, false);
});

test('simulateVoiceTrigger rejects unknown plugins and invalid provided arguments', () => {
  const unknown = simulateVoiceTrigger(null, 'hello');
  assert.equal(unknown.ok, false);
  assert.equal(unknown.error, 'unknown-plugin');
  assert.equal(unknown.toolCall, null);
  assert.equal(unknown.blocked, true);

  const unknownId = simulateVoiceTrigger('does_not_exist', 'hello');
  assert.equal(unknownId.ok, false);
  assert.equal(unknownId.error, 'unknown-plugin');

  const plugin = FEATURED_PLUGINS[0];
  const badArgs = simulateVoiceTrigger(plugin, 'turn on lights', {
    arguments: { action: 'not_a_real_action', entity: 'light.x' },
  });
  assert.equal(badArgs.ok, false);
  assert.equal(badArgs.error, 'invalid-arguments');
  assert.equal(badArgs.blocked, true);
  assert.ok(badArgs.validation.errors.length > 0);

  // String plugin reference resolves from the catalog.
  const byId = simulateVoiceTrigger('spotify_spatial_audio_dj', 'queue my evening jazz playlist');
  assert.equal(byId.ok, true);
  assert.equal(byId.pluginId, 'spotify_spatial_audio_dj');
  assert.equal(byId.arguments.action, 'queue');
});

/* ── Markup & style helpers ────────────────────────────────────────────────── */

test('buildPluginMarketplaceMarkup renders catalog, inspector, voice simulator, and sandbox', () => {
  const markup = buildPluginMarketplaceMarkup({
    category: 'Developer',
    query: '',
    maxRisk: 'all',
    selectedPluginId: 'github_pr_voice_reviewer',
    activeTab: 'catalog',
    inspectorTab: 'openai',
  });
  assert.ok(markup.includes('Voice Tool &amp; Spatial Plugin Marketplace'));
  assert.ok(markup.includes('data-pm-region="categories"'));
  assert.ok(markup.includes('data-pm-category="Developer"'));
  assert.ok(markup.includes('GitHub PR Voice Reviewer'));
  assert.ok(markup.includes('Docker &amp; Kubernetes Pod Watch'));
  assert.ok(!markup.includes('Home Assistant Matter Bridge'));
  assert.ok(markup.includes('data-pm-input="query"'));
  assert.ok(markup.includes('data-pm-input="maxRisk"'));
  assert.ok(markup.includes('Test Voice Trigger'));
  assert.ok(markup.includes('&quot;name&quot;: &quot;github_pr_review&quot;'));
  assert.ok(markup.includes('Manifest Sandbox'));
  assert.ok(markup.includes('data-pm-input="manifest"'));
  assert.ok(markup.includes('open_app'));
  assert.ok(markup.includes('--confirm-high-risk'));

  const sandboxMarkup = buildPluginMarketplaceMarkup({
    activeTab: 'sandbox',
    manifestResult: { valid: false, errors: ['Bad thing'] },
  });
  assert.ok(sandboxMarkup.includes('data-pm-panel="sandbox"'));
  assert.ok(!sandboxMarkup.includes('data-pm-panel="sandbox" hidden'));
  assert.ok(sandboxMarkup.includes('Invalid manifest'));
  assert.ok(sandboxMarkup.includes('Bad thing'));

  const emptyMarkup = buildPluginMarketplaceMarkup({ query: 'no-such-plugin-anywhere' });
  assert.ok(emptyMarkup.includes('No matching plugins.'));

  const noSelection = buildPluginMarketplaceMarkup({ selectedPluginId: null });
  assert.ok(noSelection.includes('Select a plugin'));
});

test('ensurePluginMarketplaceStyles injects a single style tag and survives throwing documents', () => {
  const doc = createMockDocument();
  const first = ensurePluginMarketplaceStyles(doc);
  assert.equal(first.id, PLUGIN_MARKETPLACE_STYLE_ID);
  assert.equal(first.textContent, PLUGIN_MARKETPLACE_CSS);
  const second = ensurePluginMarketplaceStyles(doc);
  assert.equal(second, first);
  assert.equal(doc._headChildren.length, 1);

  const throwingDoc = {
    createElement() { throw new Error('nope'); },
    head: { appendChild() {} },
  };
  assert.equal(ensurePluginMarketplaceStyles(throwingDoc), null);
  assert.equal(ensurePluginMarketplaceStyles(null), null);
});

/* ── Mount / interaction / destroy ─────────────────────────────────────────── */

test('mountPluginMarketplace returns null for invalid containers', () => {
  assert.equal(mountPluginMarketplace(null), null);
  assert.equal(mountPluginMarketplace(42), null);
  assert.equal(mountPluginMarketplace({}), null);
  assert.equal(mountPluginMarketplace('#missing'), null);
  const doc = createMockDocument();
  assert.equal(mountPluginMarketplace({ innerHTML: '', ownerDocument: { createElement: null } }), null);
  assert.equal(mountPluginMarketplace({ innerHTML: '', ownerDocument: null }, { document: doc }), null);
});

test('mountPluginMarketplace mounts with defaults, required controller API, and style injection', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });
  assert.ok(controller);
  for (const method of ['setCategory', 'setQuery', 'selectPlugin', 'simulateVoiceCall', 'getState', 'destroy']) {
    assert.equal(typeof controller[method], 'function', `missing ${method}`);
  }
  for (const extra of ['setRisk', 'setInspectorTab', 'setActiveTab', 'validateManifestJson', 'refresh']) {
    assert.equal(typeof controller[extra], 'function');
  }
  assert.equal(doc._headChildren.length, 1);
  assert.equal(doc._headChildren[0].id, PLUGIN_MARKETPLACE_STYLE_ID);

  const initial = controller.getState();
  assert.equal(initial.category, 'all');
  assert.equal(initial.query, '');
  assert.equal(initial.maxRisk, 'all');
  assert.equal(initial.activeTab, 'catalog');
  assert.equal(initial.totalCount, 10);
  assert.equal(initial.visibleCount, 10);
  assert.equal(initial.selectedPluginId, 'home_assistant_matter_bridge');
  assert.equal(initial.selectedPlugin.name, 'Home Assistant Matter Bridge');
  assert.equal(initial.destroyed, false);

  assert.ok(container.innerHTML.includes('Voice Tool &amp; Spatial Plugin Marketplace'));
  assert.ok(container.innerHTML.includes('Home Assistant Matter Bridge'));
  assert.ok(container.innerHTML.includes('Pomodoro Focus Automator'));
  assert.ok(container.innerHTML.includes('data-pm-tab="sandbox"'));
  assert.ok(container.innerHTML.includes('data-pm-action="simulate-voice"'));
  assert.ok(container.innerHTML.includes('data-pm-action="validate-manifest"'));

  assert.ok(container.refs['[data-pm-region="cards"]'].innerHTML.includes('home_assistant_matter_bridge'));
  assert.ok(container.refs['[data-pm-region="inspector"]'].innerHTML.includes('home_matter_bridge'));
  assert.equal(controller.getState().selectedPluginId, 'home_assistant_matter_bridge');
});

test('controller setCategory, setQuery, and setRisk filter cards and counts', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });
  const cards = container.refs['[data-pm-region="cards"]'];
  const count = container.refs['[data-pm-region="count"]'];
  const categories = container.refs['[data-pm-region="categories"]'];

  assert.equal(controller.setCategory('Developer'), true);
  assert.equal(controller.getState().category, 'Developer');
  assert.equal(controller.getState().visibleCount, 2);
  assert.ok(cards.innerHTML.includes('GitHub PR Voice Reviewer'));
  assert.ok(cards.innerHTML.includes('Docker &amp; Kubernetes Pod Watch'));
  assert.ok(!cards.innerHTML.includes('Pomodoro Focus Automator'));
  assert.ok(categories.innerHTML.includes('data-pm-category="Developer"'));
  assert.match(count.innerHTML, /Showing 2 of 10/);

  assert.equal(controller.setCategory('gaming'), true);
  assert.equal(controller.getState().category, 'Gaming');
  assert.equal(controller.getState().visibleCount, 1);
  assert.equal(controller.setCategory('Nope'), false);
  assert.equal(controller.getState().category, 'Gaming');
  assert.equal(controller.setCategory('all'), true);
  assert.equal(controller.getState().category, 'all');

  assert.equal(controller.setQuery('kubernetes'), true);
  assert.equal(controller.getState().query, 'kubernetes');
  assert.deepEqual(controller.getState().filteredPluginIds, ['docker_kubernetes_pod_watch']);
  assert.ok(cards.innerHTML.includes('Docker &amp; Kubernetes Pod Watch'));
  assert.ok(!cards.innerHTML.includes('Spotify'));
  assert.equal(container.refs['[data-pm-input="query"]'].value, 'kubernetes');

  assert.equal(controller.setQuery('no-such-thing'), true);
  assert.equal(controller.getState().visibleCount, 0);
  assert.ok(cards.innerHTML.includes('No matching plugins.'));

  assert.equal(controller.setQuery(''), true);
  assert.equal(controller.setQuery('MEDIA_CONTROL'), true);
  assert.equal(controller.getState().visibleCount, 4);
  assert.equal(controller.setQuery(''), true);

  assert.equal(controller.setRisk('low'), true);
  assert.equal(controller.getState().maxRisk, 'low');
  assert.equal(controller.getState().visibleCount, 4);
  assert.ok(controller.getState().filteredPlugins.every((p) => p.riskTier === 'low'));
  assert.equal(container.refs['[data-pm-input="maxRisk"]'].value, 'low');

  assert.equal(controller.setRisk('medium'), true);
  assert.equal(controller.getState().visibleCount, 7);

  assert.equal(controller.setRisk('confirm-gated'), true);
  assert.equal(controller.getState().visibleCount, 10);
  assert.equal(controller.setRisk('nonsense'), false);
  assert.equal(controller.getState().maxRisk, 'confirm-gated');

  // Combined filters.
  assert.equal(controller.setRisk('all'), true);
  assert.equal(controller.setCategory('Developer'), true);
  assert.equal(controller.setQuery('github'), true);
  assert.deepEqual(controller.getState().filteredPluginIds, ['github_pr_voice_reviewer']);
});

test('controller selectPlugin and inspector tabs update inspector markup', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });
  const inspector = container.refs['[data-pm-region="inspector"]'];

  assert.equal(controller.selectPlugin('spotify_spatial_audio_dj'), true);
  assert.equal(controller.getState().selectedPluginId, 'spotify_spatial_audio_dj');
  assert.ok(inspector.innerHTML.includes('Spotify &amp; Spatial Audio DJ'));
  assert.ok(inspector.innerHTML.includes('spotify_spatial_dj'));
  assert.ok(inspector.innerHTML.includes('MEDIA_CONTROL'));
  assert.ok(inspector.innerHTML.includes('data-pm-json-schema'));

  assert.equal(controller.selectPlugin('does_not_exist'), false);
  assert.equal(controller.getState().selectedPluginId, 'spotify_spatial_audio_dj');

  // Selecting the same plugin keeps state stable.
  assert.equal(controller.selectPlugin('spotify_spatial_audio_dj'), true);

  assert.equal(controller.setInspectorTab('openai'), true);
  assert.equal(controller.getState().inspectorTab, 'openai');
  assert.ok(inspector.innerHTML.includes('data-pm-openai-schema'));
  assert.ok(inspector.innerHTML.includes('&quot;name&quot;: &quot;spotify_spatial_dj&quot;'));

  assert.equal(controller.setInspectorTab('manifest'), true);
  assert.ok(inspector.innerHTML.includes('data-pm-manifest-json'));
  assert.ok(inspector.innerHTML.includes('&quot;pluginId&quot;: &quot;spotify_spatial_audio_dj&quot;'));

  assert.equal(controller.setInspectorTab('nope'), false);
  assert.equal(controller.setInspectorTab('schema'), true);

  assert.equal(controller.selectPlugin(null), true);
  assert.equal(controller.getState().selectedPluginId, null);
  assert.ok(inspector.innerHTML.includes('Select a plugin'));

  assert.equal(controller.selectPlugin({ id: 'plex_jellyfin_cinema_pilot' }), true);
  assert.equal(controller.getState().selectedPluginId, 'plex_jellyfin_cinema_pilot');
});

test('controller tabs switch between catalog and manifest sandbox panels', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });

  assert.equal(controller.setActiveTab('sandbox'), true);
  assert.equal(controller.getState().activeTab, 'sandbox');
  assert.equal(container.panels[0].hidden, true);
  assert.equal(container.panels[1].hidden, false);
  assert.ok(container.refs['[data-pm-region="tabs"]'].innerHTML.includes('data-pm-tab="sandbox"'));

  assert.equal(controller.setTab('catalog'), true);
  assert.equal(controller.getState().activeTab, 'catalog');
  assert.equal(container.panels[0].hidden, false);
  assert.equal(container.panels[1].hidden, true);
  assert.equal(controller.setActiveTab('bogus'), false);
});

test('controller simulateVoiceCall runs dry runs using selected plugin or explicit plugin reference', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });
  const voiceOutput = container.refs['[data-pm-region="voice-output"]'];

  controller.selectPlugin('plex_jellyfin_cinema_pilot');
  const plex = controller.simulateVoiceCall('play the next episode of Severance on Plex');
  assert.equal(plex.ok, true);
  assert.equal(plex.pluginId, 'plex_jellyfin_cinema_pilot');
  assert.equal(plex.toolName, 'plex_cinema_pilot');
  assert.equal(plex.arguments.action, 'play');
  assert.equal(plex.requiresConfirmation, false);
  assert.match(plex.toolCall.call_id, /^call_dryrun_/);
  assert.equal(JSON.parse(plex.toolCall.arguments).action, 'play');
  assert.ok(voiceOutput.innerHTML.includes('DRY RUN'));
  assert.ok(voiceOutput.innerHTML.includes('plex_cinema_pilot'));
  assert.ok(voiceOutput.innerHTML.includes('&quot;type&quot;: &quot;function_call&quot;'));
  assert.equal(controller.getState().lastSimulation.toolName, 'plex_cinema_pilot');
  assert.equal(controller.getState().voicePhrase, 'play the next episode of Severance on Plex');

  // Explicit plugin id + phrase signature.
  const github = controller.simulateVoiceCall('github_pr_voice_reviewer', 'review pull request 482 in blood-aura');
  assert.equal(github.ok, true);
  assert.equal(github.pluginId, 'github_pr_voice_reviewer');
  assert.equal(github.requiresConfirmation, true);
  assert.equal(github.confirmationStatus, 'pending');
  assert.equal(github.arguments.pullNumber, 482);
  assert.ok(voiceOutput.innerHTML.includes('Confirmation pending'));

  // Explicit plugin object signature.
  const spotifyObj = FEATURED_PLUGINS[6];
  const spotify = controller.simulateVoiceCall(spotifyObj, 'queue my evening jazz playlist');
  assert.equal(spotify.ok, true);
  assert.equal(spotify.pluginId, spotifyObj.id);
  assert.equal(spotify.arguments.action, 'queue');

  // Permission gate override.
  const blocked = controller.simulateVoiceCall('github_pr_voice_reviewer', 'approve the latest review', {
    grantedPermissions: ['NETWORK_LOCAL'],
  });
  assert.equal(blocked.permissionGranted, false);
  assert.equal(blocked.blocked, true);
  assert.ok(voiceOutput.innerHTML.includes('Missing:'));

  // Empty phrase falls back to selected plugin's first voice example.
  controller.selectPlugin('pomodoro_focus_automator');
  const fallback = controller.simulateVoiceCall();
  assert.equal(fallback.ok, true);
  assert.equal(fallback.pluginId, 'pomodoro_focus_automator');
  assert.equal(fallback.arguments.action, 'start');

  // Unknown phrase still dry-runs selected plugin rather than throwing.
  const custom = controller.simulateVoiceCall('please do the thing with lights');
  assert.equal(custom.ok, true);
  assert.equal(custom.pluginId, 'pomodoro_focus_automator');
  assert.equal(custom.matchedExample, null);
});

test('manifest sandbox validates JSON manifests and reports detailed errors', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });
  const resultEl = container.refs['[data-pm-region="manifest-result"]'];
  const manifestInput = container.refs['[data-pm-input="manifest"]'];

  assert.equal(controller.getState().manifestInput, SAMPLE_VALID_MANIFEST);

  const valid = controller.validateManifestJson(SAMPLE_VALID_MANIFEST);
  assert.equal(valid.valid, true);
  assert.equal(controller.getState().manifestResult.valid, true);
  assert.ok(resultEl.innerHTML.includes('Valid manifest'));
  assert.ok(resultEl.innerHTML.includes('aurora_apply_scene'));
  assert.equal(manifestInput.value, SAMPLE_VALID_MANIFEST);

  const invalid = controller.validateManifestJson(SAMPLE_INVALID_MANIFEST);
  assert.equal(invalid.valid, false);
  assert.equal(controller.getState().manifestResult.valid, false);
  assert.ok(resultEl.innerHTML.includes('Invalid manifest'));
  assert.ok(resultEl.innerHTML.includes('reserved for a Blood Aura core command'));
  assert.ok(invalid.errors.some((e) => /Invalid pluginId/.test(e)));
  assert.ok(invalid.errors.some((e) => /Unknown permission 'FULL_SYSTEM_ACCESS'/.test(e)));

  const brokenJson = controller.validateManifestJson('{ nope');
  assert.equal(brokenJson.valid, false);
  assert.ok(resultEl.innerHTML.includes('Invalid manifest'));
  assert.ok(resultEl.innerHTML.includes('Invalid plugin manifest JSON'));

  const objectResult = controller.validateManifestJson(JSON.parse(SAMPLE_VALID_MANIFEST));
  assert.equal(objectResult.valid, true);
  assert.equal(controller.getState().manifestInput, JSON.stringify(JSON.parse(SAMPLE_VALID_MANIFEST), null, 2));

  assert.equal(controller.setManifestInput('{"sneaky": true}'), true);
  assert.equal(controller.getState().manifestInput, '{"sneaky": true}');
  assert.equal(manifestInput.value, '{"sneaky": true}');
});

test('delegated DOM events drive category pills, cards, tabs, inputs, voice simulation, and sandbox', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });

  // Category pill click.
  container.dispatch('click', {
    target: makeMockElement({ 'data-pm-action': 'set-category', 'data-pm-category': 'Media' }),
  });
  assert.equal(controller.getState().category, 'Media');
  assert.equal(controller.getState().visibleCount, 2);

  // Card click selects plugin.
  container.dispatch('click', { target: makeMockElement({ 'data-pm-plugin': 'spotify_spatial_audio_dj' }) });
  assert.equal(controller.getState().selectedPluginId, 'spotify_spatial_audio_dj');

  // Inspector tab click.
  container.dispatch('click', {
    target: makeMockElement({ 'data-pm-action': 'set-inspector-tab', 'data-pm-inspector-tab': 'openai' }),
  });
  assert.equal(controller.getState().inspectorTab, 'openai');

  // Voice example chip click simulates immediately.
  container.dispatch('click', {
    target: makeMockElement({
      'data-pm-action': 'use-voice-example',
      'data-pm-voice-example': 'skip this track and turn the volume to 35 percent',
    }),
  });
  assert.equal(controller.getState().lastSimulation.arguments.volume, 35);
  assert.equal(controller.getState().lastSimulation.arguments.action, 'next');
  assert.equal(container.refs['[data-pm-input="voice-phrase"]'].value, 'skip this track and turn the volume to 35 percent');

  // Search input event.
  container.dispatch('input', {
    target: makeMockElement({ 'data-pm-input': 'query' }, { value: 'jazz' }),
  });
  assert.equal(controller.getState().query, 'jazz');
  assert.deepEqual(controller.getState().filteredPluginIds, ['spotify_spatial_audio_dj']);

  // Escape clears search.
  const queryInput = makeMockElement({ 'data-pm-input': 'query' }, { value: 'jazz' });
  container.dispatch('keydown', { target: queryInput, key: 'Escape' });
  assert.equal(controller.getState().query, '');
  assert.equal(queryInput.value, '');

  // Risk select change.
  container.dispatch('change', {
    target: makeMockElement({ 'data-pm-input': 'maxRisk' }, { value: 'low' }),
  });
  assert.equal(controller.getState().maxRisk, 'low');
  assert.equal(controller.getState().visibleCount, 2);
  controller.setRisk('all');

  // Voice phrase typing then simulate button click.
  const phraseInput = makeMockElement({ 'data-pm-input': 'voice-phrase' }, { value: 'queue my evening jazz playlist' });
  container.refs['[data-pm-input="voice-phrase"]'].value = 'queue my evening jazz playlist';
  container.dispatch('input', { target: phraseInput });
  assert.equal(controller.getState().voicePhrase, 'queue my evening jazz playlist');
  container.dispatch('click', { target: makeMockElement({ 'data-pm-action': 'simulate-voice' }) });
  assert.equal(controller.getState().lastSimulation.arguments.action, 'queue');

  // Enter key inside voice phrase triggers simulation.
  container.refs['[data-pm-input="voice-phrase"]'].value = 'pause';
  container.dispatch('keydown', {
    target: makeMockElement({ 'data-pm-input': 'voice-phrase' }, { value: 'pause' }),
    key: 'Enter',
    preventDefault() {},
  });
  assert.equal(controller.getState().lastSimulation.arguments.action, 'pause');

  // Close inspector action.
  container.dispatch('click', { target: makeMockElement({ 'data-pm-action': 'close-inspector' }) });
  assert.equal(controller.getState().selectedPluginId, null);

  // Tab switch & manifest sandbox actions.
  container.dispatch('click', { target: makeMockElement({ 'data-pm-tab': 'sandbox' }) });
  assert.equal(controller.getState().activeTab, 'sandbox');
  container.dispatch('click', { target: makeMockElement({ 'data-pm-action': 'load-manifest-invalid' }) });
  assert.equal(controller.getState().manifestInput, SAMPLE_INVALID_MANIFEST);
  assert.equal(container.refs['[data-pm-input="manifest"]'].value, SAMPLE_INVALID_MANIFEST);
  container.dispatch('click', { target: makeMockElement({ 'data-pm-action': 'validate-manifest' }) });
  assert.equal(controller.getState().manifestResult.valid, false);
  assert.ok(container.refs['[data-pm-region="manifest-result"]'].innerHTML.includes('Invalid manifest'));

  container.dispatch('click', { target: makeMockElement({ 'data-pm-action': 'load-manifest-sample' }) });
  assert.equal(controller.getState().manifestInput, SAMPLE_VALID_MANIFEST);
  assert.equal(container.refs['[data-pm-input="manifest"]'].value, SAMPLE_VALID_MANIFEST);
  container.dispatch('click', { target: makeMockElement({ 'data-pm-action': 'validate-manifest' }) });
  assert.equal(controller.getState().manifestResult.valid, true);

  // Copy action is safe in Node (no navigator.clipboard) and records a notice.
  container.dispatch('click', { target: makeMockElement({ 'data-pm-plugin': 'spotify_spatial_audio_dj' }) });
  container.dispatch('click', { target: makeMockElement({ 'data-pm-action': 'copy-install' }) });
  assert.equal(controller.getState().copyNotice, 'Select the command to copy');
  assert.equal(controller.getState().manifestResult.valid, true);
});

test('simple mock containers without query refs still rebuild markup on state changes', () => {
  const doc = createMockDocument();
  const container = createSimpleContainer(doc);
  const controller = mountPluginMarketplace(container, { document: doc });
  assert.ok(controller);
  assert.ok(container.innerHTML.includes('Home Assistant Matter Bridge'));

  controller.setQuery('pod');
  assert.ok(container.innerHTML.includes('Docker &amp; Kubernetes Pod Watch'));
  assert.ok(!container.innerHTML.includes('Spotify &amp; Spatial Audio DJ'));

  controller.setCategory('all');
  controller.setQuery('');
  controller.selectPlugin('spotify_spatial_audio_dj');
  const sim = controller.simulateVoiceCall('play lo-fi focus beats');
  assert.equal(sim.ok, true);
  assert.ok(container.innerHTML.includes('spotify_spatial_dj'));

  controller.setActiveTab('sandbox');
  assert.ok(container.innerHTML.includes('data-pm-panel="sandbox"'));
  assert.ok(!container.innerHTML.includes('data-pm-panel="sandbox" hidden'));
});

test('mounting twice destroys the previous instance and destroy cleans up listeners and DOM', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const first = mountPluginMarketplace(container, { document: doc });
  assert.equal(container.listenerCount('click'), 1);
  const second = mountPluginMarketplace(container, { document: doc });
  assert.equal(first.destroyed, true);
  assert.equal(second.destroyed, false);
  assert.equal(container.listenerCount('click'), 1);
  assert.equal(container.listenerCount('input'), 1);
  assert.equal(container.listenerCount('change'), 1);
  assert.equal(container.listenerCount('keydown'), 1);

  second.setCategory('Travel');
  assert.equal(second.getState().category, 'Travel');
  assert.equal(first.setCategory('Gaming'), false);

  assert.equal(second.destroy(), true);
  assert.equal(second.destroy(), false);
  assert.equal(second.destroyed, true);
  assert.equal(container.innerHTML, '');
  assert.equal(container.listenerCount('click'), 0);
  assert.equal(container.listenerCount('input'), 0);
  assert.equal(container.listenerCount('change'), 0);
  assert.equal(container.listenerCount('keydown'), 0);
  assert.equal(second.setCategory('Media'), false);
  assert.equal(second.setQuery('x'), false);
  assert.equal(second.setRisk('low'), false);
  assert.equal(second.selectPlugin('spotify_spatial_audio_dj'), false);
  assert.equal(second.setInspectorTab('openai'), false);
  assert.equal(second.setActiveTab('sandbox'), false);
  assert.equal(second.setManifestInput('{}'), false);
  assert.equal(second.validateManifestJson(SAMPLE_VALID_MANIFEST), null);
  assert.equal(second.simulateVoiceCall('hello'), null);
  assert.equal(second.refresh(), false);
  assert.equal(second.getState().destroyed, true);

  // Events after destroy do nothing.
  container.dispatch('click', {
    target: makeMockElement({ 'data-pm-action': 'set-category', 'data-pm-category': 'Gaming' }),
  });
  assert.equal(second.getState().category, 'Travel');

  // Remount after destroy works on the same container.
  const third = mountPluginMarketplace(container, { document: doc });
  assert.ok(third);
  assert.equal(third.getState().selectedPluginId, 'home_assistant_matter_bridge');
  third.destroy();
});

test('mount supports initial options, custom plugin lists, and onChange callbacks', () => {
  const doc = createMockDocument();
  const container = createRichContainer(doc);
  const changes = [];
  const customPlugin = {
    id: 'custom_test_plugin',
    name: 'Custom Test Plugin',
    author: 'Tester',
    version: '0.1.0',
    category: 'Productivity',
    summary: 'A custom plugin used to test mount options and filtering.',
    voiceExamples: ['do the custom thing', 'custom status'],
    permissions: ['WORKSPACE_READ'],
    riskTier: 'low',
    toolName: 'custom_test_tool',
    parameters: {
      type: 'object',
      properties: { query: { type: 'string', description: 'Query text', maxLength: 40 } },
      required: ['query'],
    },
    manifestJson: JSON.stringify({
      schemaVersion: 1,
      pluginId: 'custom_test_plugin',
      version: '0.1.0',
      author: 'Tester',
      displayName: 'Custom Test Plugin',
      permissions: ['WORKSPACE_READ'],
      tools: [
        {
          name: 'custom_test_tool',
          description: 'Custom tool.',
          parameters: { type: 'object', properties: { query: { type: 'string' } }, required: ['query'] },
        },
      ],
    }),
  };

  const controller = mountPluginMarketplace(container, {
    document: doc,
    plugins: [customPlugin, FEATURED_PLUGINS[6]],
    initialCategory: 'Media',
    initialQuery: 'spotify',
    initialMaxRisk: 'low',
    selectedPluginId: null,
    activeTab: 'sandbox',
    inspectorTab: 'manifest',
    manifestJson: SAMPLE_VALID_MANIFEST,
    onChange(state) { changes.push(state.category); },
  });
  const state = controller.getState();
  assert.equal(state.totalCount, 2);
  assert.equal(state.category, 'Media');
  assert.equal(state.query, 'spotify');
  assert.equal(state.maxRisk, 'low');
  assert.equal(state.selectedPluginId, null);
  assert.equal(state.activeTab, 'sandbox');
  assert.equal(state.inspectorTab, 'manifest');
  assert.equal(state.visibleCount, 1);
  assert.equal(controller.setCategory('Productivity'), true);
  assert.equal(controller.getState().visibleCount, 0);
  controller.setQuery('');
  assert.equal(controller.getState().visibleCount, 1);
  assert.equal(controller.getState().filteredPluginIds[0], 'custom_test_plugin');
  controller.selectPlugin('custom_test_plugin');
  const sim = controller.simulateVoiceCall('do the custom thing');
  assert.equal(sim.ok, true);
  assert.equal(sim.toolName, 'custom_test_tool');
  assert.ok(changes.includes('Productivity'));
  controller.destroy();
});
