// Blood Aura — OpenAI Voice Tool & Spatial Plugin Marketplace.
//
// Standalone, zero-dependency ES module for the Blood Aura marketing site.
// Pure helpers (`FEATURED_PLUGINS`, `PLUGIN_CATEGORIES`, `filterPlugins`,
// `validatePluginManifest`, `exportOpenAiFunctionSchema`,
// `buildPluginInstallCommand`, `simulateVoiceTrigger`, ...) are safe to import
// from Node tests and SSR: no DOM access happens at import time.
//
// `mountPluginMarketplace(containerEl, options)` renders an interactive
// marketplace with category pills, live search, risk-tier filtering, plugin
// cards with permission badges, a JSON Schema / OpenAI Responses API tool
// inspector + voice-trigger dry-run simulator, and a custom manifest sandbox.

/* ── Constants ─────────────────────────────────────────────────────────────── */

export const PLUGIN_MARKETPLACE_STYLE_ID = 'plugin-marketplace-styles';
export const PLUGIN_SCHEMA_VERSION = 1;

export const TOOL_NAME_REGEX = /^[a-z][a-z0-9_]{2,47}$/;
export const PLUGIN_ID_REGEX = TOOL_NAME_REGEX;
export const PARAM_NAME_REGEX = /^[a-zA-Z_][a-zA-Z0-9_]{0,63}$/;

export const PLUGIN_CATEGORIES = Object.freeze([
  'Smart Home',
  'Developer',
  'Gaming',
  'Media',
  'Travel',
  'Productivity',
]);

export const PLUGIN_RISK_TIERS = Object.freeze(['low', 'medium', 'confirm-gated']);

export const RISK_ORDER = Object.freeze({
  low: 0,
  medium: 1,
  'confirm-gated': 2,
});

export const PLUGIN_LIMITS = Object.freeze({
  maxToolsPerPlugin: 64,
  maxParamsPerTool: 32,
  maxDescriptionLength: 512,
  minTimeoutMs: 1,
  maxTimeoutMs: 60_000,
  defaultTimeoutMs: 5_000,
});

/**
 * Capability names accepted by manifests. Includes the canonical Android
 * `PluginPermission` enum values plus the marketplace's spatial/media aliases
 * so both the native registry and web previews share one strict allowlist.
 */
export const PLUGIN_PERMISSIONS = Object.freeze([
  'WORKSPACE_READ',
  'WORKSPACE_WRITE',
  'MEDIA_CONTROL',
  'NETWORK_LOCAL',
  'NOTIFICATION_POST',
  'SMART_HOME',
  'CLIPBOARD_READ',
  'NETWORK_LAN',
  'AUDIO_NOTIFY',
]);

export const PLUGIN_PERMISSION_DESCRIPTIONS = Object.freeze({
  WORKSPACE_READ: 'Read workspace notes, tickets and local project files.',
  WORKSPACE_WRITE: 'Create, edit or sync local workspace files and notes.',
  MEDIA_CONTROL: 'Control media playback, scenes, volume and spatial audio.',
  NETWORK_LOCAL: 'Talk only to explicitly allowlisted local or HTTPS endpoints.',
  NOTIFICATION_POST: 'Post Aura HUD notifications and spoken check-ins.',
  SMART_HOME: 'Control Matter, Thread and Home Assistant smart-home entities.',
  CLIPBOARD_READ: 'Read text explicitly placed on the clipboard by the user.',
  NETWORK_LAN: 'Legacy LAN bridge capability (Android registry enum).',
  AUDIO_NOTIFY: 'Legacy audio notification capability (Android registry enum).',
});

/** All 24 built-in Blood Aura commands that plugin tools must never shadow. */
export const CORE_COMMANDS = Object.freeze([
  'open_app',
  'close_app',
  'focus_window',
  'arrange_workspace',
  'move_resize_window',
  'pin_window',
  'switch_mode',
  'set_electrochromic_dimming',
  'set_refresh_rate',
  'set_display_brightness',
  'media_control',
  'audio_control',
  'launch_blood_xr_world',
  'mutate_xr_scene',
  'gaming_profile',
  'set_voice_persona',
  'start_voice_clone',
  'save_workspace_snapshot',
  'load_workspace_snapshot',
  'recenter_space',
  'toggle_hand_rays',
  'customize_theme',
  'list_open_windows',
  'capture_spatial_moment',
]);

export const RESERVED_TOOL_NAMES = CORE_COMMANDS;
export const CORE_COMMAND_SET = new Set(CORE_COMMANDS);
export const PLUGIN_PERMISSION_SET = new Set(PLUGIN_PERMISSIONS);

const FORBIDDEN_PROPERTY_NAMES = new Set(['__proto__', 'constructor', 'prototype']);
const ALLOWED_SCHEMA_TYPES = new Set(['string', 'integer', 'number', 'boolean', 'array', 'object']);
const ALLOWED_SCHEMA_KEYWORDS = new Set([
  'type',
  'description',
  'title',
  'properties',
  'required',
  'items',
  'enum',
  'minimum',
  'maximum',
  'minLength',
  'maxLength',
  'pattern',
  'minItems',
  'maxItems',
  'additionalProperties',
  'default',
]);
const ALLOWED_TOOL_FIELDS = new Set([
  'name',
  'description',
  'requiresUserConfirmation',
  'timeoutMs',
  'requiredPermission',
  'parameters',
]);
const ALLOWED_MANIFEST_FIELDS = new Set([
  'schemaVersion',
  'pluginId',
  'version',
  'author',
  'displayName',
  'permissions',
  'tools',
]);
const ALLOWED_PLUGIN_FIELDS = new Set([
  'id',
  'pluginId',
  'name',
  'displayName',
  'author',
  'version',
  'category',
  'summary',
  'description',
  'voiceExamples',
  'permissions',
  'riskTier',
  'toolName',
  'parameters',
  'manifestJson',
  'license',
  'repository',
  'homepage',
  'exampleArguments',
  'requiredPermission',
  'requiresUserConfirmation',
  'timeoutMs',
]);
const ALLOWED_PARAM_SPEC_FIELDS = new Set([
  'name',
  'type',
  'description',
  'required',
  'enumValues',
  'min',
  'max',
  'maxLength',
  'regex',
  'minItems',
  'maxItems',
  'itemType',
]);
const PARAM_SPEC_TYPES = new Set(['STRING', 'INTEGER', 'NUMBER', 'BOOLEAN', 'ENUM', 'ARRAY']);

/* ── Small pure helpers ────────────────────────────────────────────────────── */

const isPlainObject = (value) => {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return false;
  const proto = Object.getPrototypeOf(value);
  return proto === Object.prototype || proto === null;
};

const hasOwn = (object, key) => Object.prototype.hasOwnProperty.call(object, key);

function deepFreeze(value) {
  if (!value || typeof value !== 'object' || Object.isFrozen(value)) return value;
  Object.freeze(value);
  for (const key of Object.keys(value)) deepFreeze(value[key]);
  return value;
}

function cloneJson(value, fallback = null) {
  try {
    return JSON.parse(JSON.stringify(value));
  } catch {
    return fallback;
  }
}

function escapeHtml(value) {
  return String(value ?? '').replace(/[&<>"']/g, (ch) => ({
    '&': '&amp;',
    '<': '&lt;',
    '>': '&gt;',
    '"': '&quot;',
    "'": '&#39;',
  }[ch] ?? ch));
}

function escapeRegex(value) {
  return String(value).replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function normalizeSearchText(value) {
  return String(value ?? '')
    .normalize('NFKD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase();
}

function clamp(value, min, max) {
  let next = value;
  if (typeof min === 'number') next = Math.max(min, next);
  if (typeof max === 'number') next = Math.min(max, next);
  return next;
}

function shellQuote(value) {
  return `'${String(value ?? '').replace(/\0/g, '').replace(/'/g, `'\\''`)}'`;
}

function hashString(text) {
  let hash = 2166136261 >>> 0;
  for (let i = 0; i < text.length; i += 1) {
    hash ^= text.charCodeAt(i);
    hash = Math.imul(hash, 16777619) >>> 0;
  }
  return hash.toString(16).padStart(8, '0');
}

/* ── Curated MIT plugin catalog ────────────────────────────────────────────── */

const RAW_FEATURED_PLUGINS = [
  {
    id: 'home_assistant_matter_bridge',
    name: 'Home Assistant Matter Bridge',
    author: 'Aura Community Labs',
    version: '1.3.0',
    category: 'Smart Home',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/home-assistant-matter-bridge',
    summary: 'Control Matter, Thread and Home Assistant lights, climate, blinds and scenes by voice through your local hub.',
    voiceExamples: [
      'turn on the living room lights',
      'set the bedroom thermostat to 21 degrees',
      'run the cinema night scene',
    ],
    permissions: ['SMART_HOME', 'NETWORK_LOCAL', 'NOTIFICATION_POST'],
    riskTier: 'medium',
    toolName: 'home_matter_bridge',
    parameters: {
      type: 'object',
      properties: {
        action: {
          type: 'string',
          description: 'Matter operation to perform.',
          enum: ['turn_on', 'turn_off', 'set_brightness', 'set_temperature', 'activate_scene'],
        },
        entity: {
          type: 'string',
          description: 'Home Assistant or Matter entity id such as light.living_room.',
          maxLength: 80,
        },
        brightness: {
          type: 'integer',
          description: 'Target brightness from 0 to 100 percent.',
          minimum: 0,
          maximum: 100,
        },
        temperature: {
          type: 'number',
          description: 'Target thermostat temperature in Celsius.',
          minimum: 10,
          maximum: 32,
        },
        scene: {
          type: 'string',
          description: 'Named scene to activate.',
          maxLength: 64,
        },
      },
      required: ['action', 'entity'],
      additionalProperties: false,
    },
    exampleArguments: { action: 'turn_on', entity: 'light.living_room' },
  },
  {
    id: 'github_pr_voice_reviewer',
    name: 'GitHub PR Voice Reviewer',
    author: 'Aura Dev Guild',
    version: '2.1.0',
    category: 'Developer',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/github-pr-voice-reviewer',
    summary: 'Summarize pull requests, inspect diffs, run checks and draft review comments inside a spatial dev panel.',
    voiceExamples: [
      'review pull request 482 in blood-aura',
      'summarize the open PRs assigned to me',
      'approve the latest review with a comment',
    ],
    permissions: ['NETWORK_LOCAL', 'WORKSPACE_READ', 'WORKSPACE_WRITE'],
    riskTier: 'confirm-gated',
    toolName: 'github_pr_review',
    parameters: {
      type: 'object',
      properties: {
        action: {
          type: 'string',
          description: 'Review action to execute.',
          enum: ['summarize', 'review_diff', 'request_changes', 'approve', 'comment'],
        },
        repo: {
          type: 'string',
          description: 'Repository in owner/name form.',
          maxLength: 100,
        },
        pullNumber: {
          type: 'integer',
          description: 'Pull request number.',
          minimum: 1,
          maximum: 999_999,
        },
        comment: {
          type: 'string',
          description: 'Optional review comment text.',
          maxLength: 1_000,
        },
      },
      required: ['action', 'repo', 'pullNumber'],
      additionalProperties: false,
    },
    exampleArguments: { action: 'summarize', repo: 'nearbycoder/blood-aura', pullNumber: 482 },
  },
  {
    id: 'obs_stream_deck_trigger',
    name: 'OBS & Stream Deck Trigger',
    author: 'Spatial Stream Collective',
    version: '1.0.4',
    category: 'Gaming',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/obs-stream-deck-trigger',
    summary: 'Trigger OBS scenes, mute microphones, start replays and fire Stream Deck macros with confirmation-gated live broadcast actions.',
    voiceExamples: [
      'switch OBS to my gaming scene',
      'start the stream replay buffer',
      'mute the microphone for a moment',
    ],
    permissions: ['MEDIA_CONTROL', 'NETWORK_LOCAL', 'NOTIFICATION_POST'],
    riskTier: 'medium',
    toolName: 'obs_stream_trigger',
    parameters: {
      type: 'object',
      properties: {
        command: {
          type: 'string',
          description: 'OBS or Stream Deck command.',
          enum: ['switch_scene', 'toggle_mute', 'start_stream', 'stop_stream', 'save_replay'],
        },
        scene: {
          type: 'string',
          description: 'OBS scene name.',
          maxLength: 80,
        },
        source: {
          type: 'string',
          description: 'Audio source or Stream Deck profile name.',
          maxLength: 80,
        },
      },
      required: ['command'],
      additionalProperties: false,
    },
    exampleArguments: { command: 'switch_scene', scene: 'Gaming Cockpit' },
  },
  {
    id: 'plex_jellyfin_cinema_pilot',
    name: 'Plex / Jellyfin Cinema Pilot',
    author: 'Aura Cinema Guild',
    version: '1.6.2',
    category: 'Media',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/plex-jellyfin-cinema-pilot',
    summary: 'Launch movies and shows on Plex or Jellyfin, resume playback and align IMAX Cinema dimming and subtitles.',
    voiceExamples: [
      'play the next episode of Severance on Plex',
      'resume my movie in IMAX Cinema mode',
      'turn on subtitles for Jellyfin',
    ],
    permissions: ['MEDIA_CONTROL', 'NETWORK_LOCAL'],
    riskTier: 'low',
    toolName: 'plex_cinema_pilot',
    parameters: {
      type: 'object',
      properties: {
        action: {
          type: 'string',
          description: 'Playback command.',
          enum: ['play', 'resume', 'pause', 'seek_forward', 'toggle_subtitles'],
        },
        mediaId: {
          type: 'string',
          description: 'Plex or Jellyfin media identifier.',
          maxLength: 64,
        },
        query: {
          type: 'string',
          description: 'Title or episode search text.',
          maxLength: 120,
        },
        cinemaMode: {
          type: 'boolean',
          description: 'Switch to IMAX Cinema mode and electrochromic dimming.',
        },
      },
      required: ['action'],
      additionalProperties: false,
    },
    exampleArguments: { action: 'play', query: 'Severance next episode', cinemaMode: true },
  },
  {
    id: 'flightradar24_boarding_radar',
    name: 'Flightradar24 Boarding Radar',
    author: 'Open Travel Hacks',
    version: '1.2.0',
    category: 'Travel',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/flightradar24-boarding-radar',
    summary: 'Track live flights overhead, watch gate and delay changes, and surface a spatial boarding radar for your next trip.',
    voiceExamples: [
      'track flight BA286 overhead',
      'is my flight to Tokyo delayed',
      'show arrivals at SFO on my wall',
    ],
    permissions: ['NETWORK_LOCAL', 'NOTIFICATION_POST'],
    riskTier: 'low',
    toolName: 'flight_boarding_radar',
    parameters: {
      type: 'object',
      properties: {
        flightNumber: {
          type: 'string',
          description: 'IATA or ICAO flight number, for example BA286.',
          maxLength: 12,
        },
        airport: {
          type: 'string',
          description: 'Airport IATA code, for example SFO.',
          maxLength: 8,
        },
        mode: {
          type: 'string',
          description: 'Radar display mode.',
          enum: ['overhead', 'arrivals', 'departures', 'flight_status'],
        },
        radiusKm: {
          type: 'number',
          description: 'Overhead radar radius in kilometers.',
          minimum: 0,
          maximum: 500,
        },
      },
      required: ['mode'],
      additionalProperties: false,
    },
    exampleArguments: { flightNumber: 'BA286', mode: 'overhead', radiusKm: 50 },
  },
  {
    id: 'obsidian_daily_vault_sync',
    name: 'Obsidian Daily Vault Sync',
    author: 'Aura Notes Collective',
    version: '1.4.0',
    category: 'Productivity',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/obsidian-daily-vault-sync',
    summary: 'Capture voice notes into your Obsidian vault, sync daily journals and link today\'s tasks from local Markdown files.',
    voiceExamples: [
      'append this to my daily Obsidian note',
      'sync my vault and list today\'s tasks',
      'create a note called travel checklist',
    ],
    permissions: ['WORKSPACE_READ', 'WORKSPACE_WRITE', 'CLIPBOARD_READ'],
    riskTier: 'medium',
    toolName: 'obsidian_vault_sync',
    parameters: {
      type: 'object',
      properties: {
        action: {
          type: 'string',
          description: 'Vault operation to run.',
          enum: ['append_note', 'create_note', 'sync_vault', 'list_tasks'],
        },
        noteTitle: {
          type: 'string',
          description: 'Markdown note title inside the vault.',
          maxLength: 120,
        },
        content: {
          type: 'string',
          description: 'Markdown content to append or create.',
          maxLength: 2_000,
        },
        dailyNote: {
          type: 'boolean',
          description: 'Target today\'s daily journal note.',
        },
      },
      required: ['action'],
      additionalProperties: false,
    },
    exampleArguments: {
      action: 'append_note',
      noteTitle: 'Daily',
      content: 'Ship the Wave 10 plugin marketplace',
      dailyNote: true,
    },
  },
  {
    id: 'spotify_spatial_audio_dj',
    name: 'Spotify & Spatial Audio DJ',
    author: 'Aura Sound Lab',
    version: '2.0.0',
    category: 'Media',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/spotify-spatial-audio-dj',
    summary: 'Search Spotify, queue tracks and steer spatial audio placement, volume and crossfade across Aura head-locked speakers.',
    voiceExamples: [
      'play lo-fi focus beats in the left speaker',
      'skip this track and turn the volume to 35 percent',
      'queue my evening jazz playlist',
    ],
    permissions: ['MEDIA_CONTROL', 'NETWORK_LOCAL'],
    riskTier: 'low',
    toolName: 'spotify_spatial_dj',
    parameters: {
      type: 'object',
      properties: {
        action: {
          type: 'string',
          description: 'Playback or spatial audio action.',
          enum: ['play', 'pause', 'next', 'queue', 'set_volume', 'set_spatial_anchor'],
        },
        query: {
          type: 'string',
          description: 'Track, album or playlist search text.',
          maxLength: 120,
        },
        volume: {
          type: 'integer',
          description: 'Volume percentage from 0 to 100.',
          minimum: 0,
          maximum: 100,
        },
        anchor: {
          type: 'string',
          description: 'Spatial audio anchor position.',
          enum: ['left', 'center', 'right', 'room'],
        },
      },
      required: ['action'],
      additionalProperties: false,
    },
    exampleArguments: {
      action: 'play',
      query: 'lo-fi focus beats',
      volume: 35,
      anchor: 'left',
    },
  },
  {
    id: 'linear_jira_issue_triage',
    name: 'Linear & Jira Issue Triage',
    author: 'Spatial Shipyard',
    version: '1.3.1',
    category: 'Productivity',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/linear-jira-issue-triage',
    summary: 'Triage Linear and Jira issues, assign owners, apply labels and move priority with a confirmation gate before mutating tickets.',
    voiceExamples: [
      'triage my unassigned Linear issues',
      'move issue ENG-214 to in progress',
      'assign the Jira bug to Priya with high priority',
    ],
    permissions: ['WORKSPACE_WRITE', 'WORKSPACE_READ', 'NETWORK_LOCAL'],
    riskTier: 'confirm-gated',
    toolName: 'issue_triage_sync',
    parameters: {
      type: 'object',
      properties: {
        provider: {
          type: 'string',
          description: 'Issue tracker provider.',
          enum: ['linear', 'jira'],
        },
        action: {
          type: 'string',
          description: 'Triage action to execute.',
          enum: ['list', 'assign', 'set_priority', 'transition'],
        },
        issueId: {
          type: 'string',
          description: 'Issue identifier such as ENG-214.',
          maxLength: 32,
        },
        assignee: {
          type: 'string',
          description: 'Team member to assign.',
          maxLength: 80,
        },
        priority: {
          type: 'string',
          description: 'Issue priority.',
          enum: ['urgent', 'high', 'medium', 'low'],
        },
      },
      required: ['provider', 'action'],
      additionalProperties: false,
    },
    exampleArguments: { provider: 'linear', action: 'list' },
  },
  {
    id: 'docker_kubernetes_pod_watch',
    name: 'Docker & Kubernetes Pod Watch',
    author: 'Aura Infra Guild',
    version: '1.5.0',
    category: 'Developer',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/docker-kubernetes-pod-watch',
    summary: 'Watch Docker containers and Kubernetes pods, tail warnings and gate restarts or rollbacks behind explicit confirmation.',
    voiceExamples: [
      'show unhealthy pods in the prod cluster',
      'tail logs for the api deployment',
      'restart the checkout pod after confirming',
    ],
    permissions: ['WORKSPACE_WRITE', 'WORKSPACE_READ', 'NETWORK_LOCAL'],
    riskTier: 'confirm-gated',
    toolName: 'cluster_pod_watch',
    parameters: {
      type: 'object',
      properties: {
        runtime: {
          type: 'string',
          description: 'Container runtime to inspect.',
          enum: ['docker', 'kubernetes'],
        },
        action: {
          type: 'string',
          description: 'Cluster or container action.',
          enum: ['list_pods', 'logs', 'restart_pod', 'rollback'],
        },
        namespace: {
          type: 'string',
          description: 'Kubernetes namespace.',
          maxLength: 63,
        },
        target: {
          type: 'string',
          description: 'Pod, deployment or container target.',
          maxLength: 128,
        },
        tailLines: {
          type: 'integer',
          description: 'Number of log lines to tail.',
          minimum: 1,
          maximum: 5_000,
        },
      },
      required: ['runtime', 'action'],
      additionalProperties: false,
    },
    exampleArguments: { runtime: 'kubernetes', action: 'list_pods', namespace: 'prod' },
  },
  {
    id: 'pomodoro_focus_automator',
    name: 'Pomodoro Focus Automator',
    author: 'Calm Focus Collective',
    version: '1.2.3',
    category: 'Productivity',
    license: 'MIT',
    repository: 'https://github.com/blood-aura/plugins/tree/main/pomodoro-focus-automator',
    summary: 'Start focus pods, dim lens tint, silence notifications and run Pomodoro timers with spoken spatial check-ins.',
    voiceExamples: [
      'start a 25 minute focus pod session',
      'begin a Pomodoro and dim the world',
      'end my focus session and notify me',
    ],
    permissions: ['NOTIFICATION_POST', 'MEDIA_CONTROL'],
    riskTier: 'low',
    toolName: 'pomodoro_focus_flow',
    parameters: {
      type: 'object',
      properties: {
        action: {
          type: 'string',
          description: 'Pomodoro timer action.',
          enum: ['start', 'pause', 'resume', 'stop', 'status'],
        },
        minutes: {
          type: 'integer',
          description: 'Focus session length in minutes.',
          minimum: 5,
          maximum: 120,
        },
        dimmingLevel: {
          type: 'integer',
          description: 'Electrochromic lens dimming level from 0 to 5.',
          minimum: 0,
          maximum: 5,
        },
        notify: {
          type: 'boolean',
          description: 'Post a HUD notification when the session ends.',
        },
      },
      required: ['action'],
      additionalProperties: false,
    },
    exampleArguments: { action: 'start', minutes: 25, dimmingLevel: 5, notify: true },
  },
];

function buildManifestObject(plugin) {
  const tool = {
    name: plugin.toolName,
    description: plugin.summary,
    requiresUserConfirmation: plugin.riskTier === 'confirm-gated',
    timeoutMs: PLUGIN_LIMITS.defaultTimeoutMs,
    parameters: cloneJson(plugin.parameters, { type: 'object', properties: {} }),
  };
  if (Array.isArray(plugin.permissions) && plugin.permissions.length > 0) {
    tool.requiredPermission = plugin.permissions[0];
  }
  return {
    schemaVersion: PLUGIN_SCHEMA_VERSION,
    pluginId: plugin.id,
    version: plugin.version,
    author: plugin.author,
    displayName: plugin.name,
    permissions: plugin.permissions.slice(),
    tools: [tool],
  };
}

export const FEATURED_PLUGINS = Object.freeze(
  RAW_FEATURED_PLUGINS.map((raw) => {
    const manifest = buildManifestObject(raw);
    return deepFreeze({
      ...raw,
      voiceExamples: raw.voiceExamples.slice(),
      permissions: raw.permissions.slice(),
      parameters: cloneJson(raw.parameters),
      exampleArguments: cloneJson(raw.exampleArguments),
      manifestJson: JSON.stringify(manifest, null, 2),
    });
  }),
);

/* ── Filtering ─────────────────────────────────────────────────────────────── */

function pluginHaystack(plugin) {
  return normalizeSearchText([
    plugin.id,
    plugin.pluginId,
    plugin.name,
    plugin.displayName,
    plugin.author,
    plugin.category,
    plugin.summary,
    plugin.description,
    plugin.toolName,
    plugin.riskTier,
    Array.isArray(plugin.permissions) ? plugin.permissions.join(' ') : '',
    Array.isArray(plugin.voiceExamples) ? plugin.voiceExamples.join(' ') : '',
    plugin.parameters ? JSON.stringify(plugin.parameters) : '',
  ].join(' '));
}

/**
 * Deterministically filter a plugin catalog by category, keyword query and risk
 * ceiling. Every whitespace-separated query token must match the plugin's id,
 * name, author, category, summary, voice examples, tool name, permissions or
 * JSON Schema. Unknown categories or risk tiers yield an empty list.
 *
 * @param {Array} plugins
 * @param {{category?: string, query?: string, search?: string, maxRisk?: string, risk?: string}} [options]
 */
export function filterPlugins(plugins, options = {}) {
  const list = Array.isArray(plugins)
    ? plugins
    : plugins && typeof plugins[Symbol.iterator] === 'function'
      ? Array.from(plugins)
      : [];
  const opts = isPlainObject(options) ? options : {};

  const rawCategory = opts.category == null ? 'all' : String(opts.category).trim();
  let category = 'all';
  if (rawCategory !== '' && rawCategory.toLowerCase() !== 'all') {
    const match = PLUGIN_CATEGORIES.find((entry) => entry.toLowerCase() === rawCategory.toLowerCase());
    if (!match) return [];
    category = match;
  }

  const rawRisk = opts.maxRisk ?? opts.risk ?? opts.riskTier ?? 'all';
  let maxRisk = null;
  if (rawRisk != null) {
    const key = String(rawRisk).trim().toLowerCase();
    if (key !== '' && key !== 'all') {
      if (!hasOwn(RISK_ORDER, key)) return [];
      maxRisk = key;
    }
  }

  const rawQuery = opts.query ?? opts.search ?? '';
  const tokens = normalizeSearchText(rawQuery).split(/\s+/).filter(Boolean);

  return list.filter((plugin) => {
    if (!plugin || typeof plugin !== 'object') return false;
    const pluginCategory = plugin.category ?? '';
    if (category !== 'all' && String(pluginCategory).toLowerCase() !== category.toLowerCase()) {
      return false;
    }
    if (maxRisk) {
      const tier = plugin.riskTier;
      if (!hasOwn(RISK_ORDER, tier)) return false;
      if (RISK_ORDER[tier] > RISK_ORDER[maxRisk]) return false;
    }
    if (!tokens.length) return true;
    const haystack = pluginHaystack(plugin);
    return tokens.every((token) => haystack.includes(token));
  });
}

/* ── Manifest validation ───────────────────────────────────────────────────── */

function makeValidationResult(errors) {
  const list = Array.isArray(errors) ? errors.slice() : [];
  const valid = list.length === 0;
  const frozenErrors = Object.freeze(list);
  const result = { valid, errors: frozenErrors };
  Object.defineProperties(result, {
    isValid: { value: valid, enumerable: false },
    ok: { value: valid, enumerable: false },
  });
  return Object.freeze(result);
}

function isJsonNumber(value) {
  return typeof value === 'number' && Number.isFinite(value);
}

function isNonNegativeInteger(value) {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function validateSchemaNode(node, errors, path, depth = 0, options = {}) {
  if (depth > 4) {
    errors.push(`${path} exceeds maximum nesting depth`);
    return;
  }
  if (!isPlainObject(node)) {
    errors.push(`${path} must be a JSON Schema object`);
    return;
  }
  for (const key of Object.keys(node)) {
    if (!ALLOWED_SCHEMA_KEYWORDS.has(key)) {
      errors.push(`Unsupported JSON Schema keyword '${key}' at ${path}`);
    }
  }
  if (typeof node.type !== 'string' || !ALLOWED_SCHEMA_TYPES.has(node.type)) {
    errors.push(`${path}.type must be one of string, integer, number, boolean, array, object`);
    return;
  }
  if (options.parentType === 'array' && node.type === 'array') {
    errors.push(`${path} cannot use nested array items`);
  }
  if (hasOwn(node, 'description') && typeof node.description !== 'string') {
    errors.push(`${path}.description must be a string`);
  } else if (typeof node.description === 'string' && node.description.length > PLUGIN_LIMITS.maxDescriptionLength) {
    errors.push(`${path}.description exceeds ${PLUGIN_LIMITS.maxDescriptionLength} characters`);
  }
  if (hasOwn(node, 'title') && typeof node.title !== 'string') {
    errors.push(`${path}.title must be a string`);
  }

  if (hasOwn(node, 'enum')) {
    if (!Array.isArray(node.enum) || node.enum.length === 0) {
      errors.push(`${path}.enum must be a non-empty array`);
    } else {
      const seen = new Set();
      node.enum.forEach((entry, index) => {
        if (entry === null || (typeof entry !== 'string' && typeof entry !== 'number' && typeof entry !== 'boolean')) {
          errors.push(`${path}.enum[${index}] must be a string, number or boolean`);
          return;
        }
        if (typeof entry === 'number' && !Number.isFinite(entry)) {
          errors.push(`${path}.enum[${index}] must be finite`);
          return;
        }
        if (node.type === 'string' && typeof entry !== 'string') {
          errors.push(`${path}.enum[${index}] must be a string for type string`);
        }
        if ((node.type === 'integer' || node.type === 'number') && typeof entry !== 'number') {
          errors.push(`${path}.enum[${index}] must be a number for type ${node.type}`);
        }
        if (node.type === 'integer' && typeof entry === 'number' && !Number.isInteger(entry)) {
          errors.push(`${path}.enum[${index}] must be an integer for type integer`);
        }
        if (node.type === 'boolean' && typeof entry !== 'boolean') {
          errors.push(`${path}.enum[${index}] must be a boolean for type boolean`);
        }
        if (node.type === 'array' || node.type === 'object') {
          errors.push(`${path}.enum is not supported for type ${node.type}`);
        }
        const token = `${typeof entry}:${String(entry)}`;
        if (seen.has(token)) errors.push(`${path}.enum contains duplicate value ${JSON.stringify(entry)}`);
        seen.add(token);
      });
    }
  }

  for (const bound of ['minimum', 'maximum']) {
    if (hasOwn(node, bound) && !isJsonNumber(node[bound])) {
      errors.push(`${path}.${bound} must be a finite number`);
    }
  }
  if (isJsonNumber(node.minimum) && isJsonNumber(node.maximum) && node.minimum > node.maximum) {
    errors.push(`${path}.minimum must not exceed maximum`);
  }
  for (const bound of ['minLength', 'maxLength', 'minItems', 'maxItems']) {
    if (hasOwn(node, bound) && !isNonNegativeInteger(node[bound])) {
      errors.push(`${path}.${bound} must be a non-negative integer`);
    }
  }
  if (hasOwn(node, 'maxLength') && isNonNegativeInteger(node.maxLength) && node.maxLength < 1) {
    errors.push(`${path}.maxLength must be positive`);
  }
  if (
    isNonNegativeInteger(node.minLength) &&
    isNonNegativeInteger(node.maxLength) &&
    node.minLength > node.maxLength
  ) {
    errors.push(`${path}.minLength must not exceed maxLength`);
  }
  if (
    isNonNegativeInteger(node.minItems) &&
    isNonNegativeInteger(node.maxItems) &&
    node.minItems > node.maxItems
  ) {
    errors.push(`${path}.minItems must not exceed maxItems`);
  }
  if (hasOwn(node, 'pattern')) {
    if (typeof node.pattern !== 'string') {
      errors.push(`${path}.pattern must be a string`);
    } else {
      try {
        new RegExp(node.pattern);
      } catch (error) {
        errors.push(`${path}.pattern is not a valid regular expression: ${error.message}`);
      }
    }
  }
  if (hasOwn(node, 'additionalProperties') && typeof node.additionalProperties !== 'boolean') {
    errors.push(`${path}.additionalProperties must be a boolean`);
  }

  if (node.type === 'object') {
    let properties = {};
    if (hasOwn(node, 'properties')) {
      if (!isPlainObject(node.properties)) {
        errors.push(`${path}.properties must be an object`);
      } else {
        properties = node.properties;
      }
    }
    const propertyNames = Object.keys(properties);
    if (propertyNames.length > PLUGIN_LIMITS.maxParamsPerTool) {
      errors.push(`${path} declares ${propertyNames.length} properties; maximum is ${PLUGIN_LIMITS.maxParamsPerTool}`);
    }
    for (const name of propertyNames) {
      if (!PARAM_NAME_REGEX.test(name) || FORBIDDEN_PROPERTY_NAMES.has(name)) {
        errors.push(`Invalid parameter name '${name}' at ${path}: must match ${PARAM_NAME_REGEX}`);
      }
      validateSchemaNode(properties[name], errors, `${path}.properties.${name}`, depth + 1, {
        parentType: 'object',
      });
    }
    if (hasOwn(node, 'required')) {
      if (!Array.isArray(node.required)) {
        errors.push(`${path}.required must be an array of property names`);
      } else {
        const seenRequired = new Set();
        node.required.forEach((name, index) => {
          if (typeof name !== 'string') {
            errors.push(`${path}.required[${index}] must be a string`);
            return;
          }
          if (seenRequired.has(name)) {
            errors.push(`${path}.required contains duplicate '${name}'`);
          }
          seenRequired.add(name);
          if (!hasOwn(properties, name)) {
            errors.push(`${path}.required references unknown property '${name}'`);
          }
        });
      }
    }
    if (node.type === 'object' && options.root && node.additionalProperties !== false && node.additionalProperties !== true) {
      // additionalProperties is optional; absence is allowed.
    }
  } else if (hasOwn(node, 'properties') || hasOwn(node, 'required')) {
    errors.push(`${path} uses object keywords on type ${node.type}`);
  }

  if (node.type === 'array') {
    if (!hasOwn(node, 'items')) {
      errors.push(`${path}.items is required for array schema`);
    } else {
      validateSchemaNode(node.items, errors, `${path}.items`, depth + 1, { parentType: 'array' });
    }
  } else if (hasOwn(node, 'items') || hasOwn(node, 'minItems') || hasOwn(node, 'maxItems')) {
    errors.push(`${path} uses array keywords on type ${node.type}`);
  }

  if (node.type === 'object' || node.type === 'boolean') {
    const scalarOnly = ['minimum', 'maximum', 'minLength', 'maxLength', 'pattern'];
    for (const key of scalarOnly) {
      if (hasOwn(node, key)) {
        errors.push(`${path}.${key} is not valid for type ${node.type}`);
      }
    }
  }
  if (node.type === 'string') {
    for (const key of ['minimum', 'maximum', 'minItems', 'maxItems']) {
      if (hasOwn(node, key)) {
        errors.push(`${path}.${key} is not valid for type string`);
      }
    }
  }
  if (node.type === 'integer' || node.type === 'number') {
    for (const key of ['minLength', 'maxLength', 'pattern', 'minItems', 'maxItems']) {
      if (hasOwn(node, key)) {
        errors.push(`${path}.${key} is not valid for type ${node.type}`);
      }
    }
  }
}

function validateJsonSchemaParameters(schema, errors, path) {
  if (!isPlainObject(schema)) {
    errors.push(`${path} must be a JSON Schema object`);
    return;
  }
  if (schema.type !== 'object') {
    errors.push(`${path}.type must be 'object'`);
    return;
  }
  validateSchemaNode(schema, errors, path, 0, { root: true, parentType: 'root' });
}

function validateParamSpecList(specs, errors, path) {
  if (!Array.isArray(specs)) {
    errors.push(`${path} must be an array`);
    return;
  }
  if (specs.length > PLUGIN_LIMITS.maxParamsPerTool) {
    errors.push(`${path} declares ${specs.length} parameters; maximum is ${PLUGIN_LIMITS.maxParamsPerTool}`);
  }
  const seen = new Set();
  specs.forEach((spec, index) => {
    const specPath = `${path}[${index}]`;
    if (!isPlainObject(spec)) {
      errors.push(`${specPath} must be a parameter spec object`);
      return;
    }
    for (const key of Object.keys(spec)) {
      if (!ALLOWED_PARAM_SPEC_FIELDS.has(key)) {
        errors.push(`Unknown parameter spec field '${key}' at ${specPath}`);
      }
    }
    const name = spec.name;
    if (typeof name !== 'string' || !PARAM_NAME_REGEX.test(name) || FORBIDDEN_PROPERTY_NAMES.has(name)) {
      errors.push(`Invalid parameter name '${String(name)}' at ${specPath}: must match ${PARAM_NAME_REGEX}`);
    } else if (seen.has(name)) {
      errors.push(`Duplicate parameter '${name}' at ${specPath}`);
    } else {
      seen.add(name);
    }
    if (typeof spec.type !== 'string' || !PARAM_SPEC_TYPES.has(spec.type)) {
      errors.push(`${specPath}.type must be one of ${Array.from(PARAM_SPEC_TYPES).join(', ')}`);
    }
    if (hasOwn(spec, 'description')) {
      if (typeof spec.description !== 'string') {
        errors.push(`${specPath}.description must be a string`);
      } else if (spec.description.length > PLUGIN_LIMITS.maxDescriptionLength) {
        errors.push(`${specPath}.description exceeds ${PLUGIN_LIMITS.maxDescriptionLength} characters`);
      }
    }
    if (hasOwn(spec, 'required') && typeof spec.required !== 'boolean') {
      errors.push(`${specPath}.required must be a boolean`);
    }
    if (hasOwn(spec, 'enumValues')) {
      if (!Array.isArray(spec.enumValues) || spec.enumValues.some((entry) => typeof entry !== 'string')) {
        errors.push(`${specPath}.enumValues must be an array of strings`);
      } else if (new Set(spec.enumValues).size !== spec.enumValues.length) {
        errors.push(`${specPath}.enumValues contains duplicate values`);
      }
    }
    if (spec.type === 'ENUM') {
      if (!Array.isArray(spec.enumValues) || spec.enumValues.length === 0) {
        errors.push(`${specPath} of type ENUM must declare enumValues`);
      }
    }
    if (spec.itemType !== undefined) {
      if (typeof spec.itemType !== 'string' || !PARAM_SPEC_TYPES.has(spec.itemType)) {
        errors.push(`${specPath}.itemType must be a valid ToolParamType`);
      } else if (spec.itemType === 'ARRAY') {
        errors.push(`${specPath} cannot use nested ARRAY itemType`);
      } else if (spec.itemType === 'ENUM' && (!Array.isArray(spec.enumValues) || spec.enumValues.length === 0)) {
        errors.push(`${specPath} with ENUM itemType must declare enumValues`);
      }
    }
    for (const bound of ['min', 'max']) {
      if (spec[bound] !== undefined && !isJsonNumber(spec[bound])) {
        errors.push(`${specPath}.${bound} must be a finite number`);
      }
    }
    if (isJsonNumber(spec.min) && isJsonNumber(spec.max) && spec.min > spec.max) {
      errors.push(`${specPath}.min must not exceed max`);
    }
    if (spec.maxLength !== undefined && (!Number.isInteger(spec.maxLength) || spec.maxLength < 1)) {
      errors.push(`${specPath}.maxLength must be a positive integer`);
    }
    for (const bound of ['minItems', 'maxItems']) {
      if (spec[bound] !== undefined && !isNonNegativeInteger(spec[bound])) {
        errors.push(`${specPath}.${bound} must be a non-negative integer`);
      }
    }
    if (isNonNegativeInteger(spec.minItems) && isNonNegativeInteger(spec.maxItems) && spec.minItems > spec.maxItems) {
      errors.push(`${specPath}.minItems must not exceed maxItems`);
    }
    if (spec.regex !== undefined) {
      if (typeof spec.regex !== 'string') {
        errors.push(`${specPath}.regex must be a string`);
      } else {
        try {
          new RegExp(spec.regex);
        } catch (error) {
          errors.push(`${specPath}.regex is not a valid regular expression: ${error.message}`);
        }
      }
    }
  });
}

function validatePermissionsList(value, errors, label = 'Manifest') {
  const permissions = [];
  if (value === undefined) return permissions;
  if (!Array.isArray(value)) {
    errors.push(`${label} permissions must be an array`);
    return permissions;
  }
  const seen = new Set();
  value.forEach((permission, index) => {
    if (typeof permission !== 'string') {
      errors.push(`${label} permission at index ${index} must be a string`);
      return;
    }
    if (!PLUGIN_PERMISSION_SET.has(permission)) {
      errors.push(`Unknown permission '${permission}'`);
      return;
    }
    if (seen.has(permission)) {
      errors.push(`Duplicate permission '${permission}'`);
      return;
    }
    seen.add(permission);
    permissions.push(permission);
  });
  return permissions;
}

function validateToolEntry(tool, manifestPermissions, seenToolNames, errors, label = 'Tool') {
  if (!isPlainObject(tool)) {
    errors.push(`${label} must be an object`);
    return;
  }
  for (const key of Object.keys(tool)) {
    if (!ALLOWED_TOOL_FIELDS.has(key)) {
      errors.push(`Unknown field '${key}' on ${label.toLowerCase()}`);
    }
  }
  const name = tool.name;
  if (typeof name !== 'string' || !TOOL_NAME_REGEX.test(name)) {
    errors.push(`Invalid tool name '${String(name)}': must match ${TOOL_NAME_REGEX}`);
  } else {
    if (CORE_COMMAND_SET.has(name)) {
      errors.push(`Tool name '${name}' is reserved for a Blood Aura core command`);
    }
    if (seenToolNames.has(name)) {
      errors.push(`Duplicate tool name '${name}' in manifest`);
    }
    seenToolNames.add(name);
  }

  if (typeof tool.description !== 'string' || !tool.description.trim()) {
    errors.push(`Tool '${String(name)}' must have a non-blank description`);
  } else if (tool.description.length > PLUGIN_LIMITS.maxDescriptionLength) {
    errors.push(`Tool '${name}' description exceeds ${PLUGIN_LIMITS.maxDescriptionLength} characters`);
  }

  if (hasOwn(tool, 'requiresUserConfirmation') && typeof tool.requiresUserConfirmation !== 'boolean') {
    errors.push(`Tool '${String(name)}' requiresUserConfirmation must be a boolean`);
  }
  if (hasOwn(tool, 'timeoutMs')) {
    const timeout = tool.timeoutMs;
    if (
      typeof timeout !== 'number' ||
      !Number.isFinite(timeout) ||
      !Number.isInteger(timeout) ||
      timeout < PLUGIN_LIMITS.minTimeoutMs ||
      timeout > PLUGIN_LIMITS.maxTimeoutMs
    ) {
      errors.push(
        `Tool '${String(name)}' timeoutMs=${String(timeout)} must be an integer between `
        + `${PLUGIN_LIMITS.minTimeoutMs} and ${PLUGIN_LIMITS.maxTimeoutMs}`,
      );
    }
  }
  if (hasOwn(tool, 'requiredPermission') && tool.requiredPermission !== null && tool.requiredPermission !== undefined) {
    if (typeof tool.requiredPermission !== 'string' || !PLUGIN_PERMISSION_SET.has(tool.requiredPermission)) {
      errors.push(`Tool '${String(name)}' requiredPermission '${String(tool.requiredPermission)}' is invalid`);
    } else if (!manifestPermissions.includes(tool.requiredPermission)) {
      errors.push(
        `Tool '${String(name)}' requires ${tool.requiredPermission} which is not declared in manifest permissions`,
      );
    }
  }

  if (hasOwn(tool, 'parameters')) {
    if (Array.isArray(tool.parameters)) {
      validateParamSpecList(tool.parameters, errors, `Tool '${String(name)}' parameters`);
    } else if (isPlainObject(tool.parameters)) {
      validateJsonSchemaParameters(tool.parameters, errors, `Tool '${String(name)}' parameters`);
    } else if (tool.parameters !== null && tool.parameters !== undefined) {
      errors.push(`Tool '${String(name)}' parameters must be a JSON Schema object or parameter spec array`);
    }
  }
}

function validateManifestObject(manifest, errors) {
  for (const key of Object.keys(manifest)) {
    if (!ALLOWED_MANIFEST_FIELDS.has(key)) {
      errors.push(`Unknown manifest field '${key}'`);
    }
  }
  const schemaVersion = manifest.schemaVersion === undefined ? PLUGIN_SCHEMA_VERSION : manifest.schemaVersion;
  if (!Number.isInteger(schemaVersion) || schemaVersion !== PLUGIN_SCHEMA_VERSION) {
    errors.push(
      `Unsupported manifest schemaVersion ${String(schemaVersion)}; expected ${PLUGIN_SCHEMA_VERSION}`,
    );
  }
  if (typeof manifest.pluginId !== 'string' || !PLUGIN_ID_REGEX.test(manifest.pluginId)) {
    errors.push(`Invalid pluginId '${String(manifest.pluginId)}': must match ${PLUGIN_ID_REGEX}`);
  }
  if (typeof manifest.version !== 'string' || !manifest.version.trim()) {
    errors.push('Manifest version must not be blank');
  }
  if (typeof manifest.author !== 'string' || !manifest.author.trim()) {
    errors.push('Manifest author must not be blank');
  }
  if (typeof manifest.displayName !== 'string' || !manifest.displayName.trim()) {
    errors.push('Manifest displayName must not be blank');
  } else if (manifest.displayName.length > 80) {
    errors.push('Manifest displayName is too long (max 80 characters)');
  }

  const permissions = validatePermissionsList(manifest.permissions, errors);
  if (!Array.isArray(manifest.tools)) {
    errors.push('Manifest must declare at least one tool');
    return;
  }
  if (manifest.tools.length === 0) {
    errors.push('Manifest must declare at least one tool');
    return;
  }
  if (manifest.tools.length > PLUGIN_LIMITS.maxToolsPerPlugin) {
    errors.push(
      `Manifest declares ${manifest.tools.length} tools; maximum is ${PLUGIN_LIMITS.maxToolsPerPlugin}`,
    );
  }
  const seenToolNames = new Set();
  manifest.tools.forEach((tool) => validateToolEntry(tool, permissions, seenToolNames, errors));
}

function validatePluginObject(plugin, errors) {
  for (const key of Object.keys(plugin)) {
    if (!ALLOWED_PLUGIN_FIELDS.has(key)) {
      errors.push(`Unknown plugin field '${key}'`);
    }
  }
  const pluginId = plugin.id ?? plugin.pluginId;
  if (typeof pluginId !== 'string' || !PLUGIN_ID_REGEX.test(pluginId)) {
    errors.push(`Invalid pluginId '${String(pluginId)}': must match ${PLUGIN_ID_REGEX}`);
  }
  const displayName = plugin.name ?? plugin.displayName;
  if (typeof displayName !== 'string' || !displayName.trim()) {
    errors.push('Manifest displayName must not be blank');
  } else if (displayName.length > 80) {
    errors.push('Manifest displayName is too long (max 80 characters)');
  }
  if (typeof plugin.version !== 'string' || !plugin.version.trim()) {
    errors.push('Manifest version must not be blank');
  }
  if (typeof plugin.author !== 'string' || !plugin.author.trim()) {
    errors.push('Manifest author must not be blank');
  }
  if (plugin.riskTier !== undefined && !PLUGIN_RISK_TIERS.includes(plugin.riskTier)) {
    errors.push(`Invalid riskTier '${String(plugin.riskTier)}'`);
  }
  if (plugin.category !== undefined && !PLUGIN_CATEGORIES.includes(plugin.category)) {
    errors.push(`Invalid category '${String(plugin.category)}'`);
  }
  const permissions = validatePermissionsList(plugin.permissions, errors);
  if (hasOwn(plugin, 'manifestJson') && typeof plugin.manifestJson !== 'string') {
    errors.push('manifestJson must be a string');
  }

  const seenToolNames = new Set();
  if (Array.isArray(plugin.tools)) {
    if (plugin.tools.length === 0) errors.push('Manifest must declare at least one tool');
    if (plugin.tools.length > PLUGIN_LIMITS.maxToolsPerPlugin) {
      errors.push(`Manifest declares ${plugin.tools.length} tools; maximum is ${PLUGIN_LIMITS.maxToolsPerPlugin}`);
    }
    plugin.tools.forEach((tool) => validateToolEntry(tool, permissions, seenToolNames, errors));
  } else if (plugin.toolName !== undefined || plugin.parameters !== undefined) {
    const tool = {
      name: plugin.toolName,
      description: plugin.summary ?? plugin.description,
    };
    if (plugin.requiresUserConfirmation !== undefined) {
      tool.requiresUserConfirmation = plugin.requiresUserConfirmation;
    } else if (plugin.riskTier === 'confirm-gated') {
      tool.requiresUserConfirmation = true;
    }
    if (plugin.timeoutMs !== undefined) tool.timeoutMs = plugin.timeoutMs;
    if (plugin.requiredPermission !== undefined) tool.requiredPermission = plugin.requiredPermission;
    if (plugin.parameters !== undefined) tool.parameters = plugin.parameters;
    validateToolEntry(tool, permissions, seenToolNames, errors);
  } else {
    errors.push('Manifest must declare at least one tool');
  }
}

/**
 * Strictly validate a community plugin manifest (object or JSON string).
 * Returns `{ valid, errors }` (with non-enumerable `isValid`/`ok` aliases).
 * Enforces identifier regexes, the 24 reserved core command names, known
 * permissions, timeout bounds and JSON Schema / ToolParamSpec parameters.
 */
export function validatePluginManifest(manifest) {
  const errors = [];
  let parsed = manifest;
  if (typeof manifest === 'string') {
    const trimmed = manifest.trim();
    if (!trimmed) return makeValidationResult(['Manifest JSON must not be blank']);
    try {
      parsed = JSON.parse(trimmed);
    } catch (error) {
      return makeValidationResult([`Invalid plugin manifest JSON: ${error.message}`]);
    }
  }
  if (!isPlainObject(parsed)) {
    return makeValidationResult(['Manifest must be a JSON object']);
  }
  const hasTools = hasOwn(parsed, 'tools');
  const looksLikePlugin = !hasTools && (
    hasOwn(parsed, 'toolName')
    || hasOwn(parsed, 'id')
    || hasOwn(parsed, 'name')
    || hasOwn(parsed, 'summary')
  );
  if (looksLikePlugin) validatePluginObject(parsed, errors);
  else validateManifestObject(parsed, errors);
  return makeValidationResult(errors);
}

/* ── Parameter conversion & OpenAI schema export ───────────────────────────── */

function buildSchemaFromSpec(spec) {
  const schema = {};
  if (typeof spec.description === 'string' && spec.description.trim()) schema.description = spec.description;
  switch (spec.type) {
    case 'STRING':
      schema.type = 'string';
      if (spec.maxLength !== undefined) schema.maxLength = spec.maxLength;
      if (spec.regex !== undefined) schema.pattern = spec.regex;
      break;
    case 'INTEGER':
      schema.type = 'integer';
      if (isJsonNumber(spec.min)) schema.minimum = spec.min;
      if (isJsonNumber(spec.max)) schema.maximum = spec.max;
      break;
    case 'NUMBER':
      schema.type = 'number';
      if (isJsonNumber(spec.min)) schema.minimum = spec.min;
      if (isJsonNumber(spec.max)) schema.maximum = spec.max;
      break;
    case 'BOOLEAN':
      schema.type = 'boolean';
      break;
    case 'ENUM':
      schema.type = 'string';
      schema.enum = Array.isArray(spec.enumValues) ? spec.enumValues.slice() : [];
      break;
    case 'ARRAY': {
      schema.type = 'array';
      const itemType = spec.itemType || 'STRING';
      if (itemType === 'ENUM') {
        schema.items = { type: 'string', enum: Array.isArray(spec.enumValues) ? spec.enumValues.slice() : [] };
      } else {
        schema.items = buildSchemaFromSpec({ type: itemType });
      }
      if (spec.minItems !== undefined) schema.minItems = spec.minItems;
      if (spec.maxItems !== undefined) schema.maxItems = spec.maxItems;
      break;
    }
    default:
      schema.type = 'string';
  }
  return schema;
}

function convertParamSpecsToSchema(specs) {
  const properties = {};
  const required = [];
  if (Array.isArray(specs)) {
    specs.forEach((spec) => {
      if (!isPlainObject(spec) || typeof spec.name !== 'string') return;
      properties[spec.name] = buildSchemaFromSpec(spec);
      if (spec.required === true) required.push(spec.name);
    });
  }
  const schema = { type: 'object', properties };
  if (required.length) schema.required = required;
  return schema;
}

function normalizeParametersToSchema(parameters) {
  if (Array.isArray(parameters)) return convertParamSpecsToSchema(parameters);
  if (isPlainObject(parameters)) {
    const cloned = cloneJson(parameters, null);
    if (isPlainObject(cloned)) {
      if (cloned.type !== 'object') return { type: 'object', properties: {} };
      if (!isPlainObject(cloned.properties)) cloned.properties = {};
      return cloned;
    }
  }
  return { type: 'object', properties: {} };
}

function resolveFeaturedPlugin(reference) {
  if (!reference) return null;
  const text = typeof reference === 'string' ? reference.trim() : '';
  if (!text) return null;
  return FEATURED_PLUGINS.find((plugin) => plugin.id === text || plugin.toolName === text) || null;
}

function normalizePluginView(input) {
  if (!input) return null;
  if (typeof input === 'string') {
    const featured = resolveFeaturedPlugin(input);
    return featured ? normalizePluginView(featured) : null;
  }
  if (!isPlainObject(input)) return null;

  if (!input.toolName && typeof input.manifestJson === 'string') {
    try {
      const parsedManifest = JSON.parse(input.manifestJson);
      if (isPlainObject(parsedManifest)) {
        const merged = {
          ...parsedManifest,
          id: parsedManifest.pluginId,
          name: parsedManifest.displayName,
          summary: input.summary ?? parsedManifest.tools?.[0]?.description ?? parsedManifest.displayName,
          voiceExamples: input.voiceExamples,
          riskTier: input.riskTier,
          category: input.category,
          exampleArguments: input.exampleArguments,
          manifestJson: input.manifestJson,
        };
        return normalizePluginView(merged);
      }
    } catch {
      return null;
    }
  }

  if (!input.toolName && Array.isArray(input.tools) && input.tools.length > 0) {
    const tool = input.tools[0];
    if (!isPlainObject(tool)) return null;
    return {
      id: input.pluginId ?? input.id ?? tool.name,
      pluginId: input.pluginId ?? input.id ?? tool.name,
      name: input.displayName ?? input.name ?? tool.name,
      displayName: input.displayName ?? input.name ?? tool.name,
      author: input.author ?? '',
      version: input.version ?? '',
      category: input.category,
      summary: input.summary ?? tool.description ?? '',
      description: tool.description ?? input.summary ?? '',
      voiceExamples: Array.isArray(input.voiceExamples) ? input.voiceExamples.slice() : [],
      permissions: Array.isArray(input.permissions) ? input.permissions.slice() : [],
      riskTier: input.riskTier
        ?? (tool.requiresUserConfirmation ? 'confirm-gated' : 'medium'),
      toolName: tool.name,
      parameters: normalizeParametersToSchema(tool.parameters),
      exampleArguments: input.exampleArguments,
      manifestJson: input.manifestJson,
    };
  }

  if (typeof input.toolName !== 'string' || !input.toolName) return null;

  const category = typeof input.category === 'string' ? input.category : undefined;
  const riskTier = PLUGIN_RISK_TIERS.includes(input.riskTier)
    ? input.riskTier
    : input.requiresUserConfirmation
      ? 'confirm-gated'
      : 'medium';

  return {
    id: input.id ?? input.pluginId ?? input.toolName,
    pluginId: input.pluginId ?? input.id ?? input.toolName,
    name: input.name ?? input.displayName ?? input.toolName,
    displayName: input.displayName ?? input.name ?? input.toolName,
    author: input.author ?? '',
    version: input.version ?? '',
    category,
    summary: input.summary ?? input.description ?? '',
    description: input.description ?? input.summary ?? '',
    voiceExamples: Array.isArray(input.voiceExamples) ? input.voiceExamples.slice() : [],
    permissions: Array.isArray(input.permissions) ? input.permissions.slice() : [],
    riskTier,
    toolName: input.toolName,
    parameters: normalizeParametersToSchema(input.parameters),
    exampleArguments: input.exampleArguments,
    manifestJson: typeof input.manifestJson === 'string' ? input.manifestJson : undefined,
  };
}

/**
 * Export exact OpenAI Responses API function-tool JSON for a plugin:
 * `{ type: "function", name, description, parameters }`.
 */
export function exportOpenAiFunctionSchema(plugin) {
  const view = normalizePluginView(plugin);
  if (!view || typeof view.toolName !== 'string' || !view.toolName) {
    throw new TypeError('exportOpenAiFunctionSchema requires a plugin with a toolName');
  }
  const description = typeof view.summary === 'string' && view.summary.trim()
    ? view.summary
    : typeof view.description === 'string' && view.description.trim()
      ? view.description
      : view.name || view.toolName;
  return {
    type: 'function',
    name: view.toolName,
    description,
    parameters: normalizeParametersToSchema(view.parameters),
  };
}

/**
 * Export OpenAI Responses API function tools from any validated manifest or
 * plugin object (one schema per declared tool).
 */
export function exportOpenAiToolsFromManifest(manifest) {
  let parsed = manifest;
  if (typeof manifest === 'string') {
    try {
      parsed = JSON.parse(manifest);
    } catch {
      return [];
    }
  }
  if (!isPlainObject(parsed)) return [];
  if (Array.isArray(parsed.tools)) {
    return parsed.tools
      .filter((tool) => isPlainObject(tool) && typeof tool.name === 'string')
      .map((tool) => ({
        type: 'function',
        name: tool.name,
        description: tool.description || parsed.displayName || tool.name,
        parameters: normalizeParametersToSchema(tool.parameters),
      }));
  }
  try {
    return [exportOpenAiFunctionSchema(parsed)];
  } catch {
    return [];
  }
}

/* ── Argument validation (sandboxed dry-run) ───────────────────────────────── */

function validateValueAgainstSchema(schema, value, path, errors) {
  if (value === null || value === undefined) {
    errors.push(`Argument '${path}' must not be null`);
    return;
  }
  switch (schema.type) {
    case 'string':
      if (typeof value !== 'string') {
        errors.push(`Argument '${path}' must be a string`);
        return;
      }
      if (Array.isArray(schema.enum) && !schema.enum.includes(value)) {
        errors.push(`Argument '${path}' must be one of ${JSON.stringify(schema.enum)}`);
      }
      if (isNonNegativeInteger(schema.maxLength) && value.length > schema.maxLength) {
        errors.push(`Argument '${path}' exceeds maxLength ${schema.maxLength}`);
      }
      if (isNonNegativeInteger(schema.minLength) && value.length < schema.minLength) {
        errors.push(`Argument '${path}' must be at least ${schema.minLength} characters`);
      }
      if (typeof schema.pattern === 'string') {
        try {
          if (!new RegExp(schema.pattern).test(value)) {
            errors.push(`Argument '${path}' does not match pattern '${schema.pattern}'`);
          }
        } catch {
          errors.push(`Argument '${path}' has invalid pattern '${schema.pattern}'`);
        }
      }
      break;
    case 'integer':
      if (typeof value !== 'number' || !Number.isInteger(value)) {
        errors.push(`Argument '${path}' must be an integer`);
        return;
      }
      if (isJsonNumber(schema.minimum) && value < schema.minimum) {
        errors.push(`Argument '${path}' must be >= ${schema.minimum}`);
      }
      if (isJsonNumber(schema.maximum) && value > schema.maximum) {
        errors.push(`Argument '${path}' must be <= ${schema.maximum}`);
      }
      if (Array.isArray(schema.enum) && !schema.enum.includes(value)) {
        errors.push(`Argument '${path}' must be one of ${JSON.stringify(schema.enum)}`);
      }
      break;
    case 'number':
      if (typeof value !== 'number' || !Number.isFinite(value)) {
        errors.push(`Argument '${path}' must be a finite number`);
        return;
      }
      if (isJsonNumber(schema.minimum) && value < schema.minimum) {
        errors.push(`Argument '${path}' must be >= ${schema.minimum}`);
      }
      if (isJsonNumber(schema.maximum) && value > schema.maximum) {
        errors.push(`Argument '${path}' must be <= ${schema.maximum}`);
      }
      break;
    case 'boolean':
      if (typeof value !== 'boolean') {
        errors.push(`Argument '${path}' must be a boolean`);
      }
      break;
    case 'array':
      if (!Array.isArray(value)) {
        errors.push(`Argument '${path}' must be an array`);
        return;
      }
      if (isNonNegativeInteger(schema.minItems) && value.length < schema.minItems) {
        errors.push(`Argument '${path}' must contain at least ${schema.minItems} items`);
      }
      if (isNonNegativeInteger(schema.maxItems) && value.length > schema.maxItems) {
        errors.push(`Argument '${path}' must contain at most ${schema.maxItems} items`);
      }
      if (isPlainObject(schema.items)) {
        value.forEach((entry, index) => {
          validateValueAgainstSchema(schema.items, entry, `${path}[${index}]`, errors);
        });
      }
      break;
    case 'object': {
      if (!isPlainObject(value)) {
        errors.push(`Argument '${path}' must be an object`);
        return;
      }
      const properties = isPlainObject(schema.properties) ? schema.properties : {};
      const required = Array.isArray(schema.required) ? schema.required : [];
      for (const key of Object.keys(value)) {
        if (!hasOwn(properties, key)) {
          if (schema.additionalProperties !== true) errors.push(`Unknown argument '${path}.${key}'`);
        }
      }
      for (const key of required) {
        if (!hasOwn(value, key)) errors.push(`Missing required argument '${path}.${key}'`);
      }
      for (const key of Object.keys(properties)) {
        if (hasOwn(value, key)) {
          validateValueAgainstSchema(properties[key], value[key], `${path}.${key}`, errors);
        }
      }
      break;
    }
    default:
      errors.push(`Unsupported schema type '${String(schema.type)}' at '${path}'`);
  }
}

/**
 * Validate a plugin's tool arguments against its JSON Schema (strictly rejects
 * unknown fields and type mismatches, mirroring the Android runtime sandbox).
 */
export function validateToolArguments(pluginOrParameters, args = {}) {
  let parameters = pluginOrParameters;
  if (isPlainObject(pluginOrParameters) && pluginOrParameters.type !== 'object') {
    if (hasOwn(pluginOrParameters, 'parameters') && pluginOrParameters.toolName === undefined) {
      parameters = pluginOrParameters.parameters;
    } else {
      const view = normalizePluginView(pluginOrParameters);
      parameters = view ? view.parameters : null;
    }
  }
  const schema = normalizeParametersToSchema(parameters);
  const errors = [];
  if (!isPlainObject(args)) {
    errors.push('Tool arguments must be a JSON object');
  } else {
    validateValueAgainstSchema(schema, args, '$', errors);
  }
  return makeValidationResult(errors.map((entry) => entry.replace(/^\$\.?/, '')));
}

/* ── Safe install CLI snippet ──────────────────────────────────────────────── */

function manifestJsonForInstall(view) {
  if (typeof view.manifestJson === 'string' && view.manifestJson.trim()) {
    try {
      const parsed = JSON.parse(view.manifestJson);
      if (isPlainObject(parsed)) return JSON.stringify(parsed, null, 2);
    } catch {
      /* rebuild a clean manifest below */
    }
  }
  const tool = {
    name: view.toolName,
    description: view.summary || view.description || view.name || view.toolName,
    requiresUserConfirmation: view.riskTier === 'confirm-gated',
    timeoutMs: PLUGIN_LIMITS.defaultTimeoutMs,
    parameters: normalizeParametersToSchema(view.parameters),
  };
  if (Array.isArray(view.permissions) && view.permissions.length > 0) {
    tool.requiredPermission = view.permissions[0];
  }
  const manifest = {
    schemaVersion: PLUGIN_SCHEMA_VERSION,
    pluginId: view.id || view.pluginId || view.toolName,
    version: view.version || '0.0.0',
    author: view.author || 'Unknown',
    displayName: view.name || view.toolName,
    permissions: Array.isArray(view.permissions) ? view.permissions.slice() : [],
    tools: [tool],
  };
  return JSON.stringify(manifest, null, 2);
}

/**
 * Generate a shell-safe `aura plugin install` snippet using a quoted heredoc.
 * Every interpolated shell argument is single-quoted and manifest JSON is
 * passed through stdin with a collision-free delimiter.
 */
export function buildPluginInstallCommand(plugin) {
  const view = normalizePluginView(plugin);
  if (!view || !view.toolName) {
    throw new TypeError('buildPluginInstallCommand requires a plugin with a toolName');
  }
  const manifestJson = manifestJsonForInstall(view);
  let delimiter = 'AURA_PLUGIN_MANIFEST';
  while (manifestJson.includes(delimiter)) delimiter += '_';
  const permissions = Array.isArray(view.permissions) ? view.permissions : [];
  const riskTier = PLUGIN_RISK_TIERS.includes(view.riskTier) ? view.riskTier : 'medium';
  const lines = [
    'aura plugin install \\',
    '  --manifest /dev/stdin \\',
    `  --id ${shellQuote(view.id || view.pluginId || view.toolName)} \\`,
    `  --version ${shellQuote(view.version || '0.0.0')} \\`,
    `  --risk ${shellQuote(riskTier)} \\`,
  ];
  if (permissions.length > 0) {
    const flags = permissions.map((permission) => `--grant ${shellQuote(permission)}`).join(' ');
    lines.push(`  ${flags} \\`);
  }
  const ackFlag = riskTier === 'confirm-gated' ? '--confirm-high-risk' : '--yes';
  lines.push(`  ${ackFlag} <<'${delimiter}'`);
  lines.push(manifestJson);
  lines.push(delimiter);
  return lines.join('\n');
}

/* ── Voice trigger dry-run simulation ──────────────────────────────────────── */

const ACTION_KEYWORD_HINTS = Object.freeze({
  show: ['list', 'status', 'summarize'],
  list: ['list'],
  status: ['status'],
  triage: ['list'],
  summarize: ['summarize'],
  summary: ['summarize'],
  review: ['review'],
  inspect: ['review'],
  approve: ['approve'],
  comment: ['comment'],
  request: ['request_changes'],
  start: ['start'],
  begin: ['start'],
  stop: ['stop'],
  end: ['stop'],
  pause: ['pause'],
  resume: ['resume'],
  restart: ['restart'],
  rollback: ['rollback'],
  press: ['play'],
  play: ['play'],
  pause_: ['pause'],
  skip: ['next'],
  next: ['next'],
  queue: ['queue'],
  add: ['queue'],
  mute: ['toggle_mute', 'mute'],
  unmute: ['toggle_mute', 'mute'],
  switch: ['switch'],
  scene: ['scene'],
  append: ['append'],
  create: ['create'],
  sync: ['sync'],
  assign: ['assign'],
  move: ['transition'],
  transition: ['transition'],
  priority: ['set_priority'],
  play_next: ['next'],
  tail: ['logs'],
  logs: ['logs'],
  log: ['logs'],
  pods: ['list_pods'],
  pod: ['list_pods'],
  containers: ['list_pods'],
  docker: ['docker'],
  kubernetes: ['kubernetes'],
  k8s: ['kubernetes'],
  dim: ['set_brightness', 'dimming'],
  brightness: ['set_brightness'],
  temperature: ['set_temperature'],
  thermostat: ['set_temperature'],
  volume: ['set_volume'],
  anchor: ['set_spatial_anchor'],
  spatial: ['set_spatial_anchor'],
  overhead: ['overhead'],
  arrivals: ['arrivals'],
  departures: ['departures'],
  delayed: ['flight_status'],
  track: ['flight_status', 'overhead'],
});

function phraseMentionsValue(phraseLower, value) {
  const normalized = normalizeSearchText(value).replace(/[_-]+/g, ' ').trim();
  if (!normalized) return false;
  const tokens = normalized.split(/\s+/).filter(Boolean);
  return tokens.every((token) => new RegExp(`\\b${escapeRegex(token)}\\b`).test(phraseLower));
}

function chooseEnumValue(enumValues, phraseLower, paramName, fallback) {
  if (!Array.isArray(enumValues) || enumValues.length === 0) return fallback;
  for (const value of enumValues) {
    if (typeof value === 'string' && phraseMentionsValue(phraseLower, value)) return value;
  }
  const lowerName = String(paramName || '').toLowerCase();
  if (/(action|command|mode|provider|runtime|priority|anchor)/.test(lowerName)) {
    const words = phraseLower.match(/[a-z0-9]+/g) || [];
    for (const word of words) {
      const hints = ACTION_KEYWORD_HINTS[word];
      if (!hints) continue;
      for (const hint of hints) {
        const candidate = enumValues.find((value) => typeof value === 'string'
          && (value === hint || value.includes(hint)));
        if (candidate !== undefined) return candidate;
      }
    }
  }
  if (enumValues.includes(fallback)) return fallback;
  return enumValues[0];
}

function extractNumberForParam(phraseLower, paramName, prop) {
  const lowerName = String(paramName || '').toLowerCase();
  let match = null;
  if (/minute|duration/.test(lowerName)) {
    match = phraseLower.match(/(\d+(?:\.\d+)?)\s*(?:min(?:ute)?s?)\b/);
  }
  if (!match && /percent|volume|brightness/.test(lowerName)) {
    match = phraseLower.match(/(\d+(?:\.\d+)?)\s*(?:%|percent\b)/)
      || phraseLower.match(/\bto\s+(\d+(?:\.\d+)?)\b/);
  }
  if (!match && /pull|issue|number/.test(lowerName)) {
    match = phraseLower.match(/(?:#|pr\s*|pull request\s*|issue\s*|number\s*)(\d+)/);
  }
  if (!match && /temperature/.test(lowerName)) {
    match = phraseLower.match(/(\d+(?:\.\d+)?)\s*(?:degrees?|°|c\b)/);
  }
  if (!match && /tail|lines?/.test(lowerName)) {
    match = phraseLower.match(/(\d+)\s*lines?/);
  }
  if (!match && /radius|km/.test(lowerName)) {
    match = phraseLower.match(/(\d+(?:\.\d+)?)\s*(?:km|kilometers?)\b/);
  }
  if (!match && /dimming|level/.test(lowerName)) {
    match = phraseLower.match(/(?:dim(?:ming)?\s*(?:to\s*)?|level\s*)(\d+)/);
  }
  if (!match) match = phraseLower.match(/\b(\d+(?:\.\d+)?)\b/);
  if (!match) return undefined;
  let value = Number(match[1]);
  if (!Number.isFinite(value)) return undefined;
  if (prop.type === 'integer') value = Math.round(value);
  value = clamp(value, prop.minimum, prop.maximum);
  return value;
}

function inferStringValue(paramName, prop, phrase, phraseLower, fallback) {
  if (fallback !== undefined && typeof fallback === 'string') return fallback;
  if (hasOwn(prop, 'default') && typeof prop.default === 'string') return prop.default;
  const lowerName = String(paramName || '').toLowerCase();
  const quoted = phrase.match(/"([^"]+)"|'([^']+)'/);
  if (quoted) return quoted[1] ?? quoted[2];
  if (/flight/.test(lowerName)) {
    const match = phrase.match(/\b([A-Za-z]{2}\s?\d{1,4})\b/);
    if (match) return match[1].replace(/\s+/g, '').toUpperCase();
  }
  if (/repo/.test(lowerName)) {
    const match = phrase.match(/\b([\w.-]+\/[\w.-]+)\b/);
    if (match) return match[1];
    return 'demo/repo';
  }
  if (/airport/.test(lowerName)) {
    const match = phrase.match(/\b([A-Z]{3,4})\b/);
    if (match) return match[1];
    return 'SFO';
  }
  if (/issue/.test(lowerName)) {
    const match = phrase.match(/\b([A-Z]{2,6}-\d+)\b/i);
    if (match) return match[1].toUpperCase();
    return 'ENG-1';
  }
  if (/entity/.test(lowerName)) {
    const room = phraseLower.match(/\b(living room|bedroom|kitchen|office|entryway|bathroom)\b/);
    if (room) return `light.${room[1].replace(/\s+/g, '_')}`;
    return 'light.living_room';
  }
  if (/scene/.test(lowerName)) {
    const match = phraseLower.match(/\b(cinema night|movie night|focus|party|night|gaming)\b/);
    if (match) return match[1];
    return 'cinema_night';
  }
  if (/note|title/.test(lowerName)) return 'Daily';
  if (/assignee/.test(lowerName)) {
    const match = phrase.match(/\bto\s+([A-Z][a-z]+)\b/);
    if (match) return match[1];
    return 'Priya';
  }
  if (/query|content|comment/.test(lowerName)) {
    if (/content|comment/.test(lowerName)) return `Note: ${phrase}`;
    const cleaned = phrase
      .replace(/\b(play|queue|search|find|put on|resume|start|create|append)\b/gi, '')
      .replace(/\b(in|on|to|the)\s+(left|center|right|room)\s+speaker\b/gi, '')
      .trim();
    return cleaned || phrase;
  }
  if (/target/.test(lowerName)) {
    const match = phraseLower.match(/\b([a-z0-9][a-z0-9-]*)\s+(?:pod|deployment|container)\b/);
    if (match) return match[1];
    return 'api';
  }
  return 'demo';
}

function coerceValueToSchema(prop, value, paramName, phrase) {
  if (!prop || typeof prop !== 'object') return value;
  if (prop.type === 'string') {
    let text = typeof value === 'string' ? value : String(value ?? '');
    if (Array.isArray(prop.enum) && prop.enum.length > 0) {
      if (!prop.enum.includes(text)) text = String(prop.enum[0]);
    }
    if (isNonNegativeInteger(prop.maxLength) && text.length > prop.maxLength) {
      text = text.slice(0, prop.maxLength);
    }
    if (isNonNegativeInteger(prop.minLength) && text.length < prop.minLength) {
      text = text.padEnd(prop.minLength, 'x');
    }
    if (typeof prop.pattern === 'string') {
      try {
        if (!new RegExp(prop.pattern).test(text)) {
          const match = String(phrase).match(new RegExp(prop.pattern));
          text = match ? match[0] : text;
        }
      } catch {
        /* pattern already validated elsewhere */
      }
    }
    return text;
  }
  if (prop.type === 'integer') {
    let num = typeof value === 'number' ? value : Number(value);
    if (!Number.isFinite(num)) num = prop.minimum ?? 0;
    num = Math.round(num);
    return clamp(num, prop.minimum, prop.maximum);
  }
  if (prop.type === 'number') {
    let num = typeof value === 'number' ? value : Number(value);
    if (!Number.isFinite(num)) num = prop.minimum ?? 0;
    return clamp(num, prop.minimum, prop.maximum);
  }
  if (prop.type === 'boolean') {
    if (typeof value === 'boolean') return value;
    return Boolean(value);
  }
  if (prop.type === 'array') {
    const list = Array.isArray(value) ? value : [value];
    let next = list.filter((entry) => entry !== null && entry !== undefined);
    if (isPlainObject(prop.items)) next = next.map((entry) => coerceValueToSchema(prop.items, entry, paramName, phrase));
    if (isNonNegativeInteger(prop.maxItems)) next = next.slice(0, prop.maxItems);
    while (isNonNegativeInteger(prop.minItems) && next.length < prop.minItems) {
      next.push(coerceValueToSchema(prop.items, prop.items?.type === 'number' ? 0 : 'item', paramName, phrase));
    }
    return next;
  }
  return value;
}

function inferArguments(pluginView, phrase) {
  const schema = normalizeParametersToSchema(pluginView.parameters);
  const properties = isPlainObject(schema.properties) ? schema.properties : {};
  const required = Array.isArray(schema.required) ? schema.required : [];
  const phraseLower = normalizeSearchText(phrase);
  const example = isPlainObject(pluginView.exampleArguments) ? pluginView.exampleArguments : {};
  const args = {};

  for (const [name, prop] of Object.entries(properties)) {
    if (!isPlainObject(prop)) continue;
    const lowerName = name.toLowerCase();
    let value;
    const hasExample = hasOwn(example, name) ? example[name] : undefined;

    if (Array.isArray(prop.enum) && prop.enum.length > 0) {
      value = chooseEnumValue(prop.enum, phraseLower, name, hasExample);
    } else if (prop.type === 'boolean') {
      if (/\b(off|disable|stop|close|lock|mute|false|no|end)\b/.test(phraseLower)) value = false;
      else if (/\b(on|enable|start|open|unlock|unmute|true|yes|begin)\b/.test(phraseLower)) value = true;
      if (value === undefined) {
        value = hasExample !== undefined ? hasExample : (hasOwn(prop, 'default') ? prop.default : false);
      }
    } else if (prop.type === 'integer' || prop.type === 'number') {
      const extracted = extractNumberForParam(phraseLower, name, prop);
      if (extracted !== undefined) value = extracted;
      else if (hasExample !== undefined) value = hasExample;
      else if (hasOwn(prop, 'default')) value = prop.default;
      else value = Math.max(prop.minimum ?? 0, 0);
    } else if (prop.type === 'string') {
      value = inferStringValue(name, prop, phrase, phraseLower, hasExample);
    } else if (prop.type === 'array') {
      if (hasExample !== undefined) value = Array.isArray(hasExample) ? hasExample.slice() : [hasExample];
      else value = [];
    }

    if (value === undefined) continue;
    const coerced = coerceValueToSchema(prop, value, name, phrase);
    if (required.includes(name) || hasExample !== undefined) args[name] = coerced;
  }

  for (const name of required) {
    if (hasOwn(args, name)) continue;
    const prop = properties[name];
    if (!isPlainObject(prop)) continue;
    if (Array.isArray(prop.enum) && prop.enum.length > 0) {
      args[name] = prop.enum[0];
    } else if (prop.type === 'boolean') {
      args[name] = false;
    } else if (prop.type === 'integer' || prop.type === 'number') {
      args[name] = prop.minimum ?? 0;
    } else if (prop.type === 'array') {
      args[name] = [];
    } else {
      args[name] = coerceValueToSchema(prop, inferStringValue(name, prop, phrase, phraseLower, undefined), name, phrase);
    }
  }

  return args;
}

function matchVoiceExample(plugin, utterance) {
  const examples = Array.isArray(plugin.voiceExamples) ? plugin.voiceExamples : [];
  if (!examples.length) return -1;
  const normalized = normalizeSearchText(utterance).trim();
  if (!normalized) return 0;
  const exact = examples.findIndex((example) => normalizeSearchText(example).trim() === normalized);
  if (exact >= 0) return exact;
  const contains = examples.findIndex((example) => {
    const norm = normalizeSearchText(example).trim();
    return norm && (normalized.includes(norm) || norm.includes(normalized));
  });
  if (contains >= 0) return contains;
  const utteranceTokens = new Set(normalized.split(/\s+/).filter(Boolean));
  let bestIndex = -1;
  let bestScore = 0;
  examples.forEach((example, index) => {
    const tokens = normalizeSearchText(example).split(/\s+/).filter(Boolean);
    const overlap = tokens.filter((token) => utteranceTokens.has(token)).length;
    const score = tokens.length ? overlap / tokens.length : 0;
    if (score > bestScore) {
      bestScore = score;
      bestIndex = index;
    }
  });
  return bestScore >= 0.5 ? bestIndex : -1;
}

function findBestPluginForPhrase(plugins, phrase) {
  const text = normalizeSearchText(phrase);
  if (!text) return plugins[0] || null;
  let best = null;
  let bestScore = 0;
  for (const plugin of plugins) {
    if (!plugin) continue;
    let score = 0;
    const examples = Array.isArray(plugin.voiceExamples) ? plugin.voiceExamples : [];
    examples.forEach((example) => {
      const norm = normalizeSearchText(example);
      if (text.includes(norm) || norm.includes(text)) score += 4;
      const tokens = norm.split(/\s+/).filter(Boolean);
      const phraseTokens = new Set(text.split(/\s+/).filter(Boolean));
      const overlap = tokens.filter((token) => phraseTokens.has(token)).length;
      if (tokens.length) score += overlap / tokens.length;
    });
    const haystack = pluginHaystack(plugin);
    const phraseTokens = text.split(/\s+/).filter((token) => token.length >= 3);
    score += phraseTokens.filter((token) => haystack.includes(token)).length * 0.15;
    if (score > bestScore) {
      bestScore = score;
      best = plugin;
    }
  }
  return best || plugins[0] || null;
}

/**
 * Pure deterministic dry-run of a voice-triggered plugin tool call. Never
 * executes code; returns the generated OpenAI Responses API `function_call`
 * payload, inferred/validated arguments, risk confirmation gate and permissions.
 */
export function simulateVoiceTrigger(plugin, phrase = '', options = {}) {
  const opts = isPlainObject(options) ? options : {};
  let rawPlugin = plugin;
  if (typeof rawPlugin === 'string') rawPlugin = resolveFeaturedPlugin(rawPlugin) || rawPlugin;
  const view = normalizePluginView(rawPlugin);
  const utterance = String(phrase ?? '').trim()
    || (Array.isArray(view?.voiceExamples) && view.voiceExamples[0])
    || '';
  if (!view) {
    return {
      ok: false,
      dryRun: true,
      status: 'dry-run',
      error: 'unknown-plugin',
      errors: ['Unknown plugin cannot be dry-run.'],
      pluginId: null,
      pluginName: null,
      toolName: null,
      phrase: utterance,
      matchedExample: null,
      matchedExampleIndex: -1,
      arguments: {},
      toolCall: null,
      functionCall: null,
      openAiTool: null,
      requestPreview: null,
      riskTier: null,
      requiresConfirmation: false,
      confirmationRequired: false,
      confirmationStatus: 'not-required',
      permissions: [],
      grantedPermissions: [],
      missingPermissions: [],
      permissionGranted: false,
      blocked: true,
      validation: { valid: false, errors: ['Unknown plugin'] },
      summary: 'Unknown plugin; nothing to simulate.',
    };
  }

  const matchedExampleIndex = matchVoiceExample(rawPlugin, utterance);
  const matchedExample = matchedExampleIndex >= 0 ? rawPlugin.voiceExamples[matchedExampleIndex] : null;
  const baseArgs = isPlainObject(opts.arguments)
    ? cloneJson(opts.arguments, {})
    : inferArguments(view, utterance);
  const schema = normalizeParametersToSchema(view.parameters);
  const validation = validateToolArguments({ parameters: schema }, baseArgs);
  const args = validation.valid ? baseArgs : cloneJson(baseArgs, {});

  const fingerprint = hashString(`${view.id}:${utterance}:${JSON.stringify(args)}`);
  const callId = typeof opts.callId === 'string' && opts.callId.trim()
    ? opts.callId.trim()
    : `call_dryrun_${fingerprint}`;
  const toolCall = {
    type: 'function_call',
    id: `fc_dryrun_${fingerprint}`,
    call_id: callId,
    name: view.toolName,
    arguments: JSON.stringify(args),
  };

  const openAiTool = exportOpenAiFunctionSchema({
    toolName: view.toolName,
    summary: view.summary || view.description || view.name,
    parameters: schema,
  });
  const permissions = Array.isArray(view.permissions) ? view.permissions.slice() : [];
  const grantedPermissions = Array.isArray(opts.grantedPermissions)
    ? opts.grantedPermissions.filter((permission) => PLUGIN_PERMISSION_SET.has(permission))
    : permissions.slice();
  const missingPermissions = permissions.filter((permission) => !grantedPermissions.includes(permission));
  const permissionGranted = missingPermissions.length === 0;
  const requiresConfirmation = view.riskTier === 'confirm-gated';

  return {
    ok: validation.valid,
    dryRun: true,
    status: 'dry-run',
    error: validation.valid ? null : 'invalid-arguments',
    errors: validation.errors.slice(),
    pluginId: view.id,
    pluginName: view.name,
    toolName: view.toolName,
    phrase: utterance,
    matchedExample,
    matchedExampleIndex,
    arguments: args,
    toolCall,
    functionCall: toolCall,
    openAiTool,
    requestPreview: {
      model: typeof opts.model === 'string' && opts.model.trim() ? opts.model.trim() : 'gpt-4.1-mini',
      input: utterance,
      tools: [openAiTool],
      tool_choice: { type: 'function', name: view.toolName },
    },
    riskTier: view.riskTier,
    requiresConfirmation,
    confirmationRequired: requiresConfirmation,
    confirmationStatus: requiresConfirmation ? 'pending' : 'not-required',
    permissions,
    grantedPermissions,
    missingPermissions,
    permissionGranted,
    blocked: !permissionGranted || !validation.valid,
    validation: { valid: validation.valid, errors: validation.errors.slice() },
    summary: validation.valid
      ? `Dry run: ${view.name} would call ${view.toolName}(${JSON.stringify(args)})`
        + `${requiresConfirmation ? ' after explicit user confirmation' : ''}.`
      : `Dry run blocked: ${validation.errors.join('; ')}`,
  };
}

/* ── Manifest sandbox samples ──────────────────────────────────────────────── */

export const SAMPLE_VALID_MANIFEST = JSON.stringify({
  schemaVersion: 1,
  pluginId: 'aurora_room_scenes',
  version: '1.0.0',
  author: 'Community Demo',
  displayName: 'Aurora Room Scenes',
  permissions: ['SMART_HOME', 'NETWORK_LOCAL'],
  tools: [
    {
      name: 'aurora_apply_scene',
      description: 'Apply a named lighting scene to a room.',
      requiresUserConfirmation: false,
      timeoutMs: 5000,
      requiredPermission: 'SMART_HOME',
      parameters: {
        type: 'object',
        properties: {
          room: {
            type: 'string',
            description: 'Room name.',
            maxLength: 40,
          },
          scene: {
            type: 'string',
            description: 'Scene preset.',
            enum: ['focus', 'cinema', 'party', 'night'],
          },
          brightness: {
            type: 'integer',
            description: 'Brightness percentage.',
            minimum: 0,
            maximum: 100,
          },
        },
        required: ['room', 'scene'],
        additionalProperties: false,
      },
    },
  ],
}, null, 2);

export const SAMPLE_INVALID_MANIFEST = JSON.stringify({
  schemaVersion: 1,
  pluginId: 'Bad-Plugin-Id',
  version: '1.0.0',
  author: 'Community Demo',
  displayName: 'Broken Core Shadow Plugin',
  permissions: ['SMART_HOME', 'FULL_SYSTEM_ACCESS'],
  tools: [
    {
      name: 'open_app',
      description: 'Attempts to shadow a core Blood Aura command.',
      requiresUserConfirmation: false,
      timeoutMs: 999999,
      requiredPermission: 'SMART_HOME',
      parameters: {
        type: 'object',
        properties: {
          scene: {
            type: 'string',
            enum: [],
            maxLength: -3,
          },
        },
        required: ['missingProp'],
      },
    },
  ],
}, null, 2);

/* ── Markup builders ───────────────────────────────────────────────────────── */

function riskLabel(riskTier) {
  if (riskTier === 'confirm-gated') return 'Confirm-gated';
  if (riskTier === 'medium') return 'Medium risk';
  return 'Low risk';
}

function permissionBadgeHtml(permission) {
  const description = PLUGIN_PERMISSION_DESCRIPTIONS[permission] || 'Plugin capability';
  const legacy = permission === 'NETWORK_LAN' || permission === 'AUDIO_NOTIFY';
  return `<span class="pm-perm${legacy ? ' is-legacy' : ''}" title="${escapeHtml(description)}">${escapeHtml(permission)}</span>`;
}

function renderCategoryPillsHtml(state, plugins) {
  const allCount = filterPlugins(plugins, {
    category: 'all',
    query: state.query,
    maxRisk: state.maxRisk,
  }).length;
  const pills = [
    `<button type="button" class="pm-pill${state.category === 'all' ? ' is-active' : ''}" data-pm-action="set-category" data-pm-category="all" aria-pressed="${state.category === 'all'}">All plugins <span>${allCount}</span></button>`,
  ];
  for (const category of PLUGIN_CATEGORIES) {
    const count = filterPlugins(plugins, {
      category,
      query: state.query,
      maxRisk: state.maxRisk,
    }).length;
    const active = state.category === category;
    pills.push(
      `<button type="button" class="pm-pill${active ? ' is-active' : ''}" data-pm-action="set-category" data-pm-category="${escapeHtml(category)}" aria-pressed="${active}">${escapeHtml(category)} <span>${count}</span></button>`,
    );
  }
  return pills.join('');
}

function renderCardsHtml(filtered, selectedId) {
  if (!filtered.length) {
    return `<div class="pm-empty" data-pm-empty>
      <strong>No matching plugins.</strong>
      <p>Try a broader search query, another category, or raise the risk ceiling.</p>
    </div>`;
  }
  return filtered.map((plugin) => {
    const selected = plugin.id === selectedId;
    const perms = plugin.permissions.map(permissionBadgeHtml).join('');
    const primaryExample = plugin.voiceExamples[0] || '';
    return `<article class="pm-card${selected ? ' is-selected' : ''}" data-pm-plugin="${escapeHtml(plugin.id)}" role="button" tabindex="0" aria-pressed="${selected}">
      <div class="pm-card-head">
        <div>
          <p class="pm-card-cat">${escapeHtml(plugin.category)}</p>
          <h3>${escapeHtml(plugin.name)}</h3>
          <p class="pm-card-author">v${escapeHtml(plugin.version)} · ${escapeHtml(plugin.author)} · MIT</p>
        </div>
        <span class="pm-risk pm-risk-${escapeHtml(plugin.riskTier)}">${escapeHtml(riskLabel(plugin.riskTier))}</span>
      </div>
      <p class="pm-card-summary">${escapeHtml(plugin.summary)}</p>
      <div class="pm-badges">${perms}</div>
      <p class="pm-card-voice">“${escapeHtml(primaryExample)}”</p>
      <div class="pm-card-foot">
        <code>${escapeHtml(plugin.toolName)}</code>
        <span>${plugin.voiceExamples.length} voice trigger${plugin.voiceExamples.length === 1 ? '' : 's'}</span>
      </div>
    </article>`;
  }).join('');
}

function renderVoiceOutputHtml(simulation) {
  if (!simulation) {
    return `<div class="pm-sim-empty" data-pm-sim-empty>
      Enter a phrase or tap a voice trigger, then run the dry-run simulator to preview the exact OpenAI Responses API function call.
    </div>`;
  }
  const callJson = simulation.toolCall ? JSON.stringify(simulation.toolCall, null, 2) : 'null';
  const requestJson = simulation.requestPreview ? JSON.stringify(simulation.requestPreview, null, 2) : 'null';
  const flags = [
    `<span class="pm-flag${simulation.requiresConfirmation ? ' is-warn' : ''}">${simulation.requiresConfirmation ? 'Confirmation pending' : 'No extra confirmation'}</span>`,
    `<span class="pm-flag${simulation.permissionGranted ? ' is-ok' : ' is-warn'}">${simulation.permissionGranted ? 'Permissions granted' : `Missing: ${escapeHtml(simulation.missingPermissions.join(', '))}`}</span>`,
    `<span class="pm-flag${simulation.validation?.valid ? ' is-ok' : ' is-warn'}">${simulation.validation?.valid ? 'Schema valid' : 'Schema invalid'}</span>`,
  ].join('');
  return `<div class="pm-sim-result${simulation.ok ? '' : ' is-error'}" data-pm-sim-result>
    <div class="pm-sim-head">
      <span class="pm-sim-badge">DRY RUN</span>
      <strong>${escapeHtml(simulation.toolName)}</strong>
      <span class="pm-sim-risk pm-risk-${escapeHtml(simulation.riskTier || 'medium')}">${escapeHtml(riskLabel(simulation.riskTier))}</span>
    </div>
    <p class="pm-sim-summary">${escapeHtml(simulation.summary)}</p>
    <div class="pm-sim-flags">${flags}</div>
    <p class="pm-sim-phrase">Phrase: <em>${escapeHtml(simulation.phrase)}</em>${simulation.matchedExample ? ` · matched example: “${escapeHtml(simulation.matchedExample)}”` : ' · custom phrase'}</p>
    <div class="pm-code-label">Generated OpenAI Responses API function_call</div>
    <pre class="pm-code" data-pm-sim-call><code>${escapeHtml(callJson)}</code></pre>
    <details class="pm-details">
      <summary>Full request preview (tools + tool_choice)</summary>
      <pre class="pm-code"><code>${escapeHtml(requestJson)}</code></pre>
    </details>
  </div>`;
}

function renderInspectorContentHtml(plugin, state) {
  if (state.inspectorTab === 'openai') {
    const schema = exportOpenAiFunctionSchema(plugin);
    return `<pre class="pm-code" data-pm-openai-schema><code>${escapeHtml(JSON.stringify(schema, null, 2))}</code></pre>
      <p class="pm-hint">Ready to append to the Responses API <code>tools</code> array after the 24 core Blood Aura function tools.</p>`;
  }
  if (state.inspectorTab === 'manifest') {
    return `<pre class="pm-code" data-pm-manifest-json><code>${escapeHtml(plugin.manifestJson)}</code></pre>`;
  }
  const paramNames = Object.keys(plugin.parameters?.properties || {});
  return `<pre class="pm-code" data-pm-json-schema><code>${escapeHtml(JSON.stringify(plugin.parameters, null, 2))}</code></pre>
    <p class="pm-hint">${paramNames.length} JSON Schema parameter${paramNames.length === 1 ? '' : 's'} · strict validation mirrors the Android sandbox before any handler runs.</p>`;
}

function renderInspectorHtml(state, selected) {
  if (!selected) {
    return `<div class="pm-inspector-empty" data-pm-inspector-empty>
      <p class="pm-eyebrow">TOOL INSPECTOR</p>
      <h3>Select a plugin</h3>
      <p>Pick a card to inspect its JSON Schema, OpenAI Responses API function tool, manifest and voice-trigger dry run.</p>
    </div>`;
  }
  const permissions = selected.permissions.map((permission) => {
    const desc = PLUGIN_PERMISSION_DESCRIPTIONS[permission] || 'Plugin capability';
    return `<span class="pm-perm" title="${escapeHtml(desc)}">${escapeHtml(permission)}</span>`;
  }).join('');
  const tabs = [
    ['schema', 'JSON Schema'],
    ['openai', 'OpenAI Tool'],
    ['manifest', 'Manifest'],
  ].map(([id, label]) => `<button type="button" class="pm-insp-tab${state.inspectorTab === id ? ' is-active' : ''}" data-pm-action="set-inspector-tab" data-pm-inspector-tab="${id}" aria-selected="${state.inspectorTab === id}">${label}</button>`).join('');
  const examples = selected.voiceExamples.map((example) => `<button type="button" class="pm-example-chip" data-pm-action="use-voice-example" data-pm-voice-example="${escapeHtml(example)}">“${escapeHtml(example)}”</button>`).join('');
  const installCommand = buildPluginInstallCommand(selected);
  return `<div class="pm-inspector-inner" data-pm-inspector-plugin="${escapeHtml(selected.id)}">
    <div class="pm-inspector-head">
      <div>
        <p class="pm-eyebrow">${escapeHtml(selected.category)} · TOOL INSPECTOR</p>
        <h3>${escapeHtml(selected.name)}</h3>
        <p class="pm-card-author">${escapeHtml(selected.author)} · v${escapeHtml(selected.version)} · MIT</p>
      </div>
      <button type="button" class="pm-icon-btn" data-pm-action="close-inspector" aria-label="Close inspector">×</button>
    </div>
    <p class="pm-inspector-summary">${escapeHtml(selected.summary)}</p>
    <div class="pm-inspector-badges">
      <span class="pm-risk pm-risk-${escapeHtml(selected.riskTier)}">${escapeHtml(riskLabel(selected.riskTier))}</span>
      <code>${escapeHtml(selected.toolName)}</code>
    </div>
    <div class="pm-inspector-perms">${permissions}</div>
    ${selected.riskTier === 'confirm-gated'
      ? '<p class="pm-gate-note">High-impact tool: the Android registry requires explicit user confirmation before execution and the CLI snippet includes <code>--confirm-high-risk</code>.</p>'
      : ''}
    <div class="pm-inspector-tabs" role="tablist">${tabs}</div>
    <div class="pm-inspector-code" data-pm-inspector-code>${renderInspectorContentHtml(selected, state)}</div>
    <section class="pm-voice-sim" aria-label="Test Voice Trigger">
      <div class="pm-section-title">
        <span>Test Voice Trigger</span>
        <span class="pm-sim-badge">DRY RUN</span>
      </div>
      <p class="pm-hint">Simulates intent inference and emits the exact JSON tool call without executing the plugin.</p>
      <div class="pm-sim-form">
        <input type="text" class="pm-input" data-pm-input="voice-phrase" value="${escapeHtml(state.voicePhrase)}" placeholder="${escapeHtml(selected.voiceExamples[0] || 'Say a command...')}" aria-label="Voice trigger phrase" />
        <button type="button" class="pm-primary-btn" data-pm-action="simulate-voice">Simulate Tool Call</button>
      </div>
      <div class="pm-example-chips">${examples}</div>
      <div data-pm-region="voice-output">${renderVoiceOutputHtml(state.lastSimulation)}</div>
    </section>
    <section class="pm-install" aria-label="Install command">
      <div class="pm-section-title">
        <span>Install via CLI</span>
        <button type="button" class="pm-ghost-btn" data-pm-action="copy-install">Copy</button>
      </div>
      <pre class="pm-code pm-install-code" data-pm-install-command><code>${escapeHtml(installCommand)}</code></pre>
    </section>
  </div>`;
}

function renderManifestResultHtml(state) {
  const result = state.manifestResult;
  if (!result) {
    return `<div class="pm-sandbox-placeholder" data-pm-manifest-placeholder>
      <p class="pm-eyebrow">VALIDATION OUTPUT</p>
      <p>Paste a manifest JSON and press <strong>Validate manifest</strong>. The validator checks identifier regexes, core-command collisions, permissions, timeouts and JSON Schema parameters.</p>
    </div>`;
  }
  if (!result.valid) {
    const errors = result.errors.map((error) => `<li>${escapeHtml(error)}</li>`).join('');
    return `<div class="pm-validation is-invalid" data-pm-manifest-result>
      <p class="pm-validation-title">Invalid manifest · ${result.errors.length} error${result.errors.length === 1 ? '' : 's'}</p>
      <ul class="pm-error-list">${errors}</ul>
    </div>`;
  }
  let toolSchemas = [];
  try {
    toolSchemas = exportOpenAiToolsFromManifest(JSON.parse(state.manifestInput));
  } catch {
    toolSchemas = [];
  }
  return `<div class="pm-validation is-valid" data-pm-manifest-result>
    <p class="pm-validation-title">Valid manifest · ready for the plugin registry</p>
    <p class="pm-hint">Exported ${toolSchemas.length} OpenAI Responses API function tool${toolSchemas.length === 1 ? '' : 's'}.</p>
    <pre class="pm-code"><code>${escapeHtml(JSON.stringify(toolSchemas, null, 2))}</code></pre>
  </div>`;
}

function renderTabsHtml(state) {
  const tabs = [
    ['catalog', 'Plugin Catalog'],
    ['sandbox', 'Manifest Sandbox'],
  ];
  return tabs.map(([id, label]) => `<button type="button" class="pm-tab${state.activeTab === id ? ' is-active' : ''}" data-pm-tab="${id}" role="tab" aria-selected="${state.activeTab === id}">${label}</button>`).join('');
}

/**
 * Build the full static shell + dynamic regions for the marketplace UI.
 * Pure string builder exported for SSR / tests.
 */
export function buildPluginMarketplaceMarkup(state = {}, options = {}) {
  const plugins = Array.isArray(options.plugins) ? options.plugins : FEATURED_PLUGINS;
  const normalizedState = {
    category: state.category ?? 'all',
    query: state.query ?? '',
    maxRisk: state.maxRisk ?? 'all',
    activeTab: state.activeTab === 'sandbox' ? 'sandbox' : 'catalog',
    inspectorTab: ['schema', 'openai', 'manifest'].includes(state.inspectorTab) ? state.inspectorTab : 'schema',
    selectedPluginId: state.selectedPluginId ?? null,
    voicePhrase: state.voicePhrase ?? '',
    lastSimulation: state.lastSimulation ?? null,
    manifestInput: state.manifestInput ?? SAMPLE_VALID_MANIFEST,
    manifestResult: state.manifestResult ?? null,
  };
  const filtered = filterPlugins(plugins, {
    category: normalizedState.category,
    query: normalizedState.query,
    maxRisk: normalizedState.maxRisk,
  });
  const selected = plugins.find((plugin) => plugin.id === normalizedState.selectedPluginId) || null;
  const riskOptions = [
    ['all', 'All risk tiers'],
    ['low', 'Low risk only'],
    ['medium', 'Up to medium'],
    ['confirm-gated', 'All (including confirm-gated)'],
  ].map(([value, label]) => `<option value="${value}"${normalizedState.maxRisk === value ? ' selected' : ''}>${label}</option>`).join('');
  const coreChips = CORE_COMMANDS.map((name) => `<code class="pm-core-chip">${escapeHtml(name)}</code>`).join('');
  const sandboxPanel = `<section class="pm-panel" data-pm-panel="sandbox"${normalizedState.activeTab === 'sandbox' ? '' : ' hidden'}>
      <div class="pm-sandbox-grid">
        <div class="pm-sandbox-editor">
          <div class="pm-section-title">
            <span>Custom JSON Manifest</span>
            <span class="pm-sandbox-actions">
              <button type="button" class="pm-ghost-btn" data-pm-action="load-manifest-sample">Load valid sample</button>
              <button type="button" class="pm-ghost-btn" data-pm-action="load-manifest-invalid">Load invalid sample</button>
            </span>
          </div>
          <textarea class="pm-textarea" data-pm-input="manifest" spellcheck="false" aria-label="Plugin manifest JSON">${escapeHtml(normalizedState.manifestInput)}</textarea>
          <div class="pm-sandbox-buttons">
            <button type="button" class="pm-primary-btn" data-pm-action="validate-manifest">Validate manifest</button>
            <span class="pm-hint">Schema version 1 · identifiers <code>^[a-z][a-z0-9_]{2,47}$</code></span>
          </div>
          <div data-pm-region="manifest-result">${renderManifestResultHtml(normalizedState)}</div>
        </div>
        <aside class="pm-sandbox-reference">
          <p class="pm-eyebrow">RESERVED CORE COMMANDS · 24</p>
          <h3>Never shadow Blood Aura</h3>
          <p class="pm-hint">Plugin tool names must be unique and may never collide with any of the 24 built-in AuraCommand tools.</p>
          <div class="pm-core-chips">${coreChips}</div>
          <p class="pm-eyebrow">ALLOWED PERMISSIONS</p>
          <div class="pm-badges">${PLUGIN_PERMISSIONS.map(permissionBadgeHtml).join('')}</div>
        </aside>
      </div>
    </section>`;

  return `<div class="pm-shell" data-pm-root>
    <header class="pm-header">
      <div class="pm-header-copy">
        <p class="pm-eyebrow">BLOOD AURA · OPENAI VOICE TOOLS</p>
        <h2>Voice Tool &amp; Spatial Plugin Marketplace</h2>
        <p class="pm-lede">Curated open-source MIT plugins that extend the 24 core AuraCommand tools with OpenAI Responses API function calling, explicit permissions and confirmation gates.</p>
      </div>
      <dl class="pm-stats">
        <div><dt>Plugins</dt><dd>${plugins.length}</dd></div>
        <div><dt>Core tools reserved</dt><dd>${CORE_COMMANDS.length}</dd></div>
        <div><dt>License</dt><dd>MIT</dd></div>
      </dl>
    </header>
    <div class="pm-tabs" role="tablist" data-pm-region="tabs">${renderTabsHtml(normalizedState)}</div>
    <section class="pm-panel" data-pm-panel="catalog"${normalizedState.activeTab === 'catalog' ? '' : ' hidden'}>
      <div class="pm-toolbar">
        <label class="pm-search">
          <span>Search plugins</span>
          <input type="search" class="pm-input" data-pm-input="query" value="${escapeHtml(normalizedState.query)}" placeholder="Try 'lights', 'GitHub', 'MEDIA_CONTROL', 'focus'..." autocomplete="off" />
        </label>
        <label class="pm-risk-filter">
          <span>Risk ceiling</span>
          <select class="pm-select" data-pm-input="maxRisk">${riskOptions}</select>
        </label>
      </div>
      <div class="pm-categories" role="group" aria-label="Plugin categories" data-pm-region="categories">${renderCategoryPillsHtml(normalizedState, plugins)}</div>
      <p class="pm-results-count" data-pm-region="count">Showing ${filtered.length} of ${plugins.length} plugins</p>
      <div class="pm-layout">
        <div class="pm-grid" data-pm-region="cards">${renderCardsHtml(filtered, normalizedState.selectedPluginId)}</div>
        <aside class="pm-inspector" data-pm-region="inspector">${renderInspectorHtml(normalizedState, selected)}</aside>
      </div>
    </section>
    ${sandboxPanel}
  </div>`;
}

/* ── Styles ────────────────────────────────────────────────────────────────── */

export const PLUGIN_MARKETPLACE_CSS = `
#plugin-marketplace-styles {}
.pm-shell {
  --pm-bg: #08080f;
  --pm-panel: rgba(18, 16, 32, 0.86);
  --pm-panel-strong: rgba(28, 22, 48, 0.94);
  --pm-border: rgba(255, 255, 255, 0.1);
  --pm-border-hot: rgba(255, 46, 88, 0.48);
  --pm-text: #f4f1ff;
  --pm-muted: #a6a0c4;
  --pm-accent: #ff2e58;
  --pm-accent-2: #7df5c4;
  --pm-warn: #ffb020;
  --pm-ok: #61e6a5;
  --pm-radius: 18px;
  color: var(--pm-text);
  font-family: "Inter", "Segoe UI", system-ui, -apple-system, sans-serif;
  background:
    radial-gradient(circle at 8% -10%, rgba(255, 46, 88, 0.2), transparent 36%),
    radial-gradient(circle at 92% 8%, rgba(125, 245, 196, 0.12), transparent 32%),
    var(--pm-bg);
  border: 1px solid var(--pm-border);
  border-radius: 26px;
  padding: 28px;
  line-height: 1.5;
  box-shadow: 0 30px 80px rgba(0, 0, 0, 0.45);
}
.pm-shell *, .pm-shell *::before, .pm-shell *::after { box-sizing: border-box; }
.pm-shell [hidden] { display: none !important; }
.pm-shell h2, .pm-shell h3, .pm-shell p, .pm-shell dl, .pm-shell dd { margin: 0; }
.pm-shell h2 { font-size: clamp(1.55rem, 2.6vw, 2.3rem); letter-spacing: -0.03em; line-height: 1.1; }
.pm-shell h3 { font-size: 1.05rem; letter-spacing: -0.01em; }
.pm-shell code { font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 0.82em; }
.pm-header { display: flex; justify-content: space-between; gap: 24px; align-items: flex-start; flex-wrap: wrap; }
.pm-header-copy { max-width: 720px; display: grid; gap: 10px; }
.pm-eyebrow { font-size: 0.7rem; font-weight: 700; letter-spacing: 0.16em; text-transform: uppercase; color: var(--pm-accent-2); }
.pm-lede { color: var(--pm-muted); font-size: 0.95rem; max-width: 68ch; }
.pm-stats { display: flex; gap: 10px; flex-wrap: wrap; }
.pm-stats > div {
  min-width: 104px;
  padding: 12px 14px;
  border-radius: 14px;
  border: 1px solid var(--pm-border);
  background: rgba(255, 255, 255, 0.03);
}
.pm-stats dt { font-size: 0.65rem; text-transform: uppercase; letter-spacing: 0.12em; color: var(--pm-muted); }
.pm-stats dd { font-size: 1.3rem; font-weight: 700; margin-top: 2px; }
.pm-tabs { display: flex; gap: 8px; margin: 22px 0 18px; padding: 5px; border-radius: 14px; background: rgba(255, 255, 255, 0.04); border: 1px solid var(--pm-border); width: fit-content; max-width: 100%; flex-wrap: wrap; }
.pm-tab, .pm-pill, .pm-insp-tab, .pm-example-chip, .pm-primary-btn, .pm-ghost-btn, .pm-icon-btn {
  font: inherit;
  color: inherit;
  cursor: pointer;
  border: 1px solid transparent;
  background: transparent;
  border-radius: 10px;
  transition: background 140ms ease, border-color 140ms ease, color 140ms ease, transform 140ms ease;
}
.pm-tab { padding: 9px 15px; color: var(--pm-muted); font-weight: 600; font-size: 0.85rem; }
.pm-tab:hover { color: var(--pm-text); background: rgba(255, 255, 255, 0.05); }
.pm-tab.is-active { color: #fff; background: linear-gradient(135deg, rgba(255, 46, 88, 0.9), rgba(172, 32, 96, 0.9)); box-shadow: 0 8px 24px rgba(255, 46, 88, 0.24); }
.pm-panel { display: block; }
.pm-toolbar { display: grid; grid-template-columns: minmax(0, 1fr) 230px; gap: 12px; align-items: end; }
.pm-search, .pm-risk-filter { display: grid; gap: 6px; font-size: 0.72rem; font-weight: 700; letter-spacing: 0.08em; text-transform: uppercase; color: var(--pm-muted); }
.pm-input, .pm-select, .pm-textarea {
  width: 100%;
  font: inherit;
  color: var(--pm-text);
  background: rgba(6, 6, 14, 0.8);
  border: 1px solid var(--pm-border);
  border-radius: 12px;
  padding: 11px 13px;
  outline: none;
  letter-spacing: normal;
  text-transform: none;
  transition: border-color 140ms ease, box-shadow 140ms ease;
}
.pm-input:focus, .pm-select:focus, .pm-textarea:focus { border-color: var(--pm-border-hot); box-shadow: 0 0 0 3px rgba(255, 46, 88, 0.14); }
.pm-select { appearance: auto; }
.pm-textarea { min-height: 330px; resize: vertical; font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 0.8rem; line-height: 1.55; }
.pm-categories { display: flex; flex-wrap: wrap; gap: 8px; margin: 16px 0 10px; }
.pm-pill {
  padding: 7px 12px;
  border-color: var(--pm-border);
  background: rgba(255, 255, 255, 0.03);
  font-size: 0.8rem;
  color: var(--pm-muted);
}
.pm-pill span { display: inline-block; min-width: 18px; margin-left: 4px; padding: 0 5px; border-radius: 99px; background: rgba(255, 255, 255, 0.08); font-size: 0.68rem; text-align: center; }
.pm-pill:hover { color: var(--pm-text); border-color: rgba(255, 255, 255, 0.22); }
.pm-pill.is-active { color: #fff; border-color: var(--pm-border-hot); background: rgba(255, 46, 88, 0.16); }
.pm-results-count { color: var(--pm-muted); font-size: 0.78rem; margin-bottom: 12px; }
.pm-layout { display: grid; grid-template-columns: minmax(0, 1.08fr) minmax(340px, 0.92fr); gap: 16px; align-items: start; }
.pm-grid { display: grid; gap: 12px; }
.pm-card {
  position: relative;
  display: grid;
  gap: 10px;
  padding: 16px;
  border-radius: var(--pm-radius);
  border: 1px solid var(--pm-border);
  background: linear-gradient(160deg, rgba(255, 255, 255, 0.045), rgba(255, 255, 255, 0.015));
  cursor: pointer;
  transition: transform 150ms ease, border-color 150ms ease, background 150ms ease;
}
.pm-card:hover { transform: translateY(-2px); border-color: rgba(255, 255, 255, 0.22); background: var(--pm-panel); }
.pm-card.is-selected { border-color: var(--pm-border-hot); background: linear-gradient(160deg, rgba(255, 46, 88, 0.13), rgba(20, 16, 34, 0.9)); box-shadow: 0 16px 34px rgba(0, 0, 0, 0.28); }
.pm-card-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; }
.pm-card-cat { font-size: 0.66rem; font-weight: 700; letter-spacing: 0.13em; text-transform: uppercase; color: var(--pm-accent-2); margin-bottom: 3px; }
.pm-card-author { font-size: 0.72rem; color: var(--pm-muted); margin-top: 3px; }
.pm-card-summary { color: #d7d2ee; font-size: 0.84rem; }
.pm-card-voice { font-size: 0.77rem; color: var(--pm-muted); font-style: italic; border-left: 2px solid rgba(125, 245, 196, 0.4); padding-left: 9px; }
.pm-card-foot { display: flex; justify-content: space-between; align-items: center; gap: 8px; flex-wrap: wrap; padding-top: 8px; border-top: 1px solid rgba(255, 255, 255, 0.07); color: var(--pm-muted); font-size: 0.72rem; }
.pm-card-foot code { color: #ffd1dc; background: rgba(255, 46, 88, 0.1); padding: 2px 6px; border-radius: 6px; }
.pm-risk { display: inline-flex; align-items: center; padding: 3px 8px; border-radius: 99px; font-size: 0.65rem; font-weight: 700; letter-spacing: 0.05em; text-transform: uppercase; white-space: nowrap; border: 1px solid transparent; }
.pm-risk-low { color: var(--pm-ok); background: rgba(97, 230, 165, 0.1); border-color: rgba(97, 230, 165, 0.25); }
.pm-risk-medium { color: var(--pm-warn); background: rgba(255, 176, 32, 0.1); border-color: rgba(255, 176, 32, 0.3); }
.pm-risk-confirm-gated { color: #ff8fa8; background: rgba(255, 46, 88, 0.12); border-color: rgba(255, 46, 88, 0.38); }
.pm-badges { display: flex; flex-wrap: wrap; gap: 5px; }
.pm-perm { display: inline-flex; padding: 2px 7px; border-radius: 6px; font-family: "JetBrains Mono", "SFMono-Regular", Consolas, monospace; font-size: 0.64rem; color: #b9f4e0; background: rgba(125, 245, 196, 0.08); border: 1px solid rgba(125, 245, 196, 0.2); }
.pm-perm.is-legacy { color: #c7c1e4; background: rgba(255, 255, 255, 0.04); border-color: rgba(255, 255, 255, 0.14); }
.pm-inspector {
  position: sticky;
  top: 14px;
  border-radius: var(--pm-radius);
  border: 1px solid var(--pm-border);
  background: var(--pm-panel-strong);
  padding: 17px;
  min-height: 300px;
  max-height: min(82vh, 980px);
  overflow: auto;
}
.pm-inspector-empty, .pm-inspector-inner { display: grid; gap: 12px; }
.pm-inspector-empty { padding: 26px 10px; text-align: center; place-items: center; }
.pm-inspector-empty p { color: var(--pm-muted); font-size: 0.84rem; }
.pm-inspector-head { display: flex; justify-content: space-between; gap: 10px; align-items: flex-start; }
.pm-icon-btn { width: 30px; height: 30px; display: grid; place-items: center; border-color: var(--pm-border); font-size: 1.1rem; color: var(--pm-muted); }
.pm-icon-btn:hover { color: #fff; border-color: var(--pm-border-hot); }
.pm-inspector-summary { font-size: 0.85rem; color: #dcd7f2; }
.pm-inspector-badges { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.pm-inspector-badges code { color: #ffd1dc; background: rgba(255, 46, 88, 0.1); padding: 3px 7px; border-radius: 6px; }
.pm-inspector-perms { display: flex; flex-wrap: wrap; gap: 5px; }
.pm-gate-note { font-size: 0.76rem; color: #ffc1cf; background: rgba(255, 46, 88, 0.09); border: 1px solid rgba(255, 46, 88, 0.24); border-radius: 10px; padding: 9px 11px; }
.pm-inspector-tabs { display: flex; gap: 5px; flex-wrap: wrap; border-bottom: 1px solid var(--pm-border); padding-bottom: 8px; }
.pm-insp-tab { padding: 6px 10px; font-size: 0.76rem; color: var(--pm-muted); border-color: var(--pm-border); }
.pm-insp-tab:hover { color: var(--pm-text); }
.pm-insp-tab.is-active { color: #fff; background: rgba(255, 46, 88, 0.18); border-color: var(--pm-border-hot); }
.pm-code { margin: 0; padding: 11px 12px; border-radius: 11px; border: 1px solid rgba(255, 255, 255, 0.08); background: #06060d; color: #e2dcff; overflow: auto; max-height: 280px; font-size: 0.74rem; line-height: 1.5; white-space: pre; }
.pm-hint { font-size: 0.74rem; color: var(--pm-muted); }
.pm-section-title { display: flex; justify-content: space-between; align-items: center; gap: 8px; font-size: 0.76rem; font-weight: 700; letter-spacing: 0.08em; text-transform: uppercase; color: #e8e3ff; margin-bottom: 7px; }
.pm-voice-sim, .pm-install { border-top: 1px solid var(--pm-border); padding-top: 13px; display: grid; gap: 8px; }
.pm-sim-form { display: flex; gap: 7px; flex-wrap: wrap; }
.pm-sim-form .pm-input { flex: 1 1 170px; }
.pm-primary-btn { padding: 10px 13px; font-weight: 700; font-size: 0.78rem; color: #fff; background: linear-gradient(135deg, #ff2e58, #b11f5b); box-shadow: 0 8px 20px rgba(255, 46, 88, 0.24); }
.pm-primary-btn:hover { transform: translateY(-1px); filter: brightness(1.08); }
.pm-ghost-btn { padding: 6px 9px; font-size: 0.7rem; color: var(--pm-muted); border-color: var(--pm-border); background: rgba(255, 255, 255, 0.03); }
.pm-ghost-btn:hover { color: #fff; border-color: rgba(255, 255, 255, 0.24); }
.pm-example-chips { display: flex; flex-wrap: wrap; gap: 6px; }
.pm-example-chip { padding: 5px 8px; font-size: 0.7rem; color: #cfc9e9; border-color: var(--pm-border); background: rgba(255, 255, 255, 0.03); text-align: left; }
.pm-example-chip:hover { color: #fff; border-color: var(--pm-border-hot); background: rgba(255, 46, 88, 0.1); }
.pm-sim-empty { padding: 12px; border: 1px dashed var(--pm-border); border-radius: 11px; font-size: 0.76rem; color: var(--pm-muted); }
.pm-sim-result { display: grid; gap: 8px; padding: 12px; border-radius: 12px; border: 1px solid rgba(125, 245, 196, 0.24); background: rgba(125, 245, 196, 0.05); }
.pm-sim-result.is-error { border-color: rgba(255, 46, 88, 0.36); background: rgba(255, 46, 88, 0.06); }
.pm-sim-head { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.pm-sim-badge { display: inline-flex; padding: 2px 6px; border-radius: 5px; font-size: 0.62rem; font-weight: 800; letter-spacing: 0.1em; color: #07120d; background: var(--pm-accent-2); }
.pm-sim-risk { margin-left: auto; }
.pm-sim-summary { font-size: 0.79rem; color: #e4e0f8; }
.pm-sim-flags { display: flex; flex-wrap: wrap; gap: 5px; }
.pm-flag { font-size: 0.66rem; padding: 2px 7px; border-radius: 99px; border: 1px solid var(--pm-border); color: var(--pm-muted); }
.pm-flag.is-ok { color: var(--pm-ok); border-color: rgba(97, 230, 165, 0.3); }
.pm-flag.is-warn { color: var(--pm-warn); border-color: rgba(255, 176, 32, 0.34); }
.pm-sim-phrase { font-size: 0.72rem; color: var(--pm-muted); }
.pm-sim-phrase em { color: #e6e1ff; }
.pm-code-label { font-size: 0.63rem; font-weight: 700; letter-spacing: 0.1em; text-transform: uppercase; color: var(--pm-muted); }
.pm-details summary { cursor: pointer; font-size: 0.72rem; color: var(--pm-muted); padding: 4px 0; }
.pm-details .pm-code { margin-top: 6px; max-height: 220px; }
.pm-install-code { max-height: 250px; }
.pm-empty { padding: 40px 18px; text-align: center; border: 1px dashed var(--pm-border); border-radius: var(--pm-radius); color: var(--pm-muted); }
.pm-empty strong { color: var(--pm-text); display: block; margin-bottom: 4px; }
.pm-sandbox-grid { display: grid; grid-template-columns: minmax(0, 1.15fr) minmax(250px, 0.85fr); gap: 16px; align-items: start; }
.pm-sandbox-editor, .pm-sandbox-reference { display: grid; gap: 10px; }
.pm-sandbox-reference { border: 1px solid var(--pm-border); border-radius: var(--pm-radius); padding: 15px; background: var(--pm-panel); }
.pm-sandbox-actions { display: flex; gap: 6px; flex-wrap: wrap; }
.pm-sandbox-buttons { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.pm-sandbox-placeholder { padding: 16px; border: 1px dashed var(--pm-border); border-radius: 12px; color: var(--pm-muted); font-size: 0.8rem; display: grid; gap: 6px; }
.pm-validation { padding: 13px; border-radius: 12px; border: 1px solid var(--pm-border); display: grid; gap: 8px; }
.pm-validation.is-valid { border-color: rgba(97, 230, 165, 0.34); background: rgba(97, 230, 165, 0.06); }
.pm-validation.is-invalid { border-color: rgba(255, 46, 88, 0.36); background: rgba(255, 46, 88, 0.07); }
.pm-validation-title { font-size: 0.8rem; font-weight: 700; }
.pm-validation.is-valid .pm-validation-title { color: var(--pm-ok); }
.pm-validation.is-invalid .pm-validation-title { color: #ff8fa8; }
.pm-error-list { margin: 0; padding-left: 18px; font-size: 0.78rem; color: #ffd3dc; display: grid; gap: 3px; }
.pm-core-chips { display: flex; flex-wrap: wrap; gap: 4px; }
.pm-core-chip { padding: 2px 5px; border-radius: 5px; background: rgba(255, 255, 255, 0.05); border: 1px solid var(--pm-border); color: #c9c3e5; font-size: 0.63rem; }
@media (max-width: 920px) {
  .pm-layout, .pm-sandbox-grid { grid-template-columns: minmax(0, 1fr); }
  .pm-inspector { position: static; max-height: none; }
  .pm-toolbar { grid-template-columns: minmax(0, 1fr); }
}
@media (max-width: 560px) {
  .pm-shell { padding: 17px; border-radius: 20px; }
  .pm-stats > div { flex: 1 1 86px; min-width: 0; }
}
`;

export function ensurePluginMarketplaceStyles(doc, target) {
  const d = doc || target?.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!d || typeof d.createElement !== 'function') return null;
  let existing = null;
  try {
    if (typeof d.getElementById === 'function') existing = d.getElementById(PLUGIN_MARKETPLACE_STYLE_ID);
  } catch {
    existing = null;
  }
  if (existing) return existing;
  try {
    const style = d.createElement('style');
    style.id = PLUGIN_MARKETPLACE_STYLE_ID;
    style.textContent = PLUGIN_MARKETPLACE_CSS;
    if (d.head && typeof d.head.appendChild === 'function') d.head.appendChild(style);
    else if (target && typeof target.appendChild === 'function') target.appendChild(style);
    return style;
  } catch {
    return null;
  }
}

/* ── DOM attribute helpers ─────────────────────────────────────────────────── */

function readAttr(el, name) {
  if (!el) return null;
  try {
    if (typeof el.getAttribute === 'function') {
      const value = el.getAttribute(name);
      if (value !== null && value !== undefined) return value;
    }
  } catch {
    /* ignore */
  }
  if (el.dataset && typeof el.dataset === 'object') {
    const key = name.startsWith('data-')
      ? name.slice(5).replace(/-([a-z])/g, (_, ch) => ch.toUpperCase())
      : name;
    if (hasOwn(el.dataset, key) && el.dataset[key] !== undefined) return String(el.dataset[key]);
  }
  return null;
}

function findAttrTarget(target, attr) {
  if (!target || typeof target !== 'object') return null;
  if (typeof target.closest === 'function') {
    try {
      const match = target.closest(`[${attr}]`);
      if (match) return match;
    } catch {
      /* fall back to manual walk */
    }
  }
  let node = target;
  let guard = 0;
  while (node && guard < 64) {
    guard += 1;
    if (readAttr(node, attr) !== null) return node;
    node = node.parentNode || node.parentElement || null;
  }
  return null;
}

/* ── Mountable interactive marketplace ─────────────────────────────────────── */

const mountedInstances = new WeakMap();

/**
 * Mount the interactive plugin marketplace inside `containerEl`.
 *
 * @param {HTMLElement|string} containerEl
 * @param {object} [options]
 * @returns {object|null} controller
 *   `{ setCategory, setQuery, selectPlugin, simulateVoiceCall, getState, destroy, ... }`
 */
export function mountPluginMarketplace(containerEl, options = {}) {
  let target = containerEl;
  if (typeof containerEl === 'string') {
    if (typeof document === 'undefined' || typeof document.querySelector !== 'function') return null;
    try {
      target = document.querySelector(containerEl);
    } catch {
      target = null;
    }
  }
  if (!target || typeof target !== 'object') return null;
  if (!('innerHTML' in target) && typeof target.appendChild !== 'function') return null;

  const opts = isPlainObject(options) ? options : {};
  const doc = target.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc || typeof doc.createElement !== 'function') return null;

  const previous = mountedInstances.get(target);
  if (previous && typeof previous.destroy === 'function') {
    try {
      previous.destroy();
    } catch {
      /* ignore stale teardown */
    }
  }

  const plugins = (Array.isArray(opts.plugins) && opts.plugins.length > 0 ? opts.plugins : FEATURED_PLUGINS)
    .filter((plugin) => plugin && typeof plugin === 'object' && typeof plugin.id === 'string');

  ensurePluginMarketplaceStyles(doc, target);

  const initialCategory = (() => {
    const raw = opts.initialCategory ?? opts.category ?? 'all';
    if (raw == null) return 'all';
    const text = String(raw).trim();
    if (!text || text.toLowerCase() === 'all') return 'all';
    const match = PLUGIN_CATEGORIES.find((entry) => entry.toLowerCase() === text.toLowerCase());
    return match || 'all';
  })();
  const initialRisk = (() => {
    const raw = opts.initialMaxRisk ?? opts.maxRisk ?? 'all';
    const key = String(raw ?? 'all').trim().toLowerCase();
    return key === 'all' || hasOwn(RISK_ORDER, key) ? key : 'all';
  })();
  const initialSelected = opts.selectedPluginId === null
    ? null
    : plugins.some((plugin) => plugin.id === opts.selectedPluginId)
      ? opts.selectedPluginId
      : plugins[0]?.id ?? null;

  const state = {
    category: initialCategory,
    query: typeof opts.initialQuery === 'string' ? opts.initialQuery : '',
    maxRisk: initialRisk,
    activeTab: opts.activeTab === 'sandbox' ? 'sandbox' : 'catalog',
    inspectorTab: ['schema', 'openai', 'manifest'].includes(opts.inspectorTab) ? opts.inspectorTab : 'schema',
    selectedPluginId: initialSelected,
    voicePhrase: '',
    lastSimulation: null,
    manifestInput: typeof opts.manifestJson === 'string' ? opts.manifestJson : SAMPLE_VALID_MANIFEST,
    manifestResult: null,
    copyNotice: '',
  };

  let destroyed = false;
  let simulationCounter = 0;
  const disposers = [];

  function listen(el, type, handler, listenerOpts) {
    if (!el || typeof el.addEventListener !== 'function') return;
    try {
      el.addEventListener(type, handler, listenerOpts);
      disposers.push(() => {
        try {
          if (typeof el.removeEventListener === 'function') el.removeEventListener(type, handler, listenerOpts);
        } catch {
          /* ignore */
        }
      });
    } catch {
      /* ignore */
    }
  }

  const q = (selector) => {
    if (typeof target.querySelector !== 'function') return null;
    try {
      return target.querySelector(selector);
    } catch {
      return null;
    }
  };
  const qa = (selector) => {
    if (typeof target.querySelectorAll !== 'function') return [];
    try {
      return Array.from(target.querySelectorAll(selector));
    } catch {
      return [];
    }
  };

  function selectedPlugin() {
    if (!state.selectedPluginId) return null;
    return plugins.find((plugin) => plugin.id === state.selectedPluginId) || null;
  }

  function filteredPlugins() {
    return filterPlugins(plugins, {
      category: state.category,
      query: state.query,
      maxRisk: state.maxRisk,
    });
  }

  function buildViewState() {
    return {
      ...state,
      selectedPluginId: state.selectedPluginId,
      plugins,
    };
  }

  function notifyChange() {
    if (typeof opts.onChange === 'function') {
      try {
        opts.onChange(getState());
      } catch {
        /* never let a callback break the marketplace */
      }
    }
  }

  function setRegion(selector, html) {
    const el = q(selector);
    if (!el) return false;
    el.innerHTML = html;
    return true;
  }

  function syncPanelVisibility() {
    const panels = qa('[data-pm-panel]');
    if (!panels.length) return;
    panels.forEach((panel) => {
      const name = readAttr(panel, 'data-pm-panel');
      const hidden = name !== state.activeTab;
      try {
        if ('hidden' in panel) panel.hidden = hidden;
        if (typeof panel.setAttribute === 'function') {
          if (hidden) panel.setAttribute('hidden', '');
          else panel.removeAttribute?.('hidden');
        }
      } catch {
        /* ignore read-only mock panels */
      }
    });
  }

  function updateDom({ voiceOnly = false } = {}) {
    if (destroyed) return;
    const root = q('[data-pm-root]');
    if (!root) {
      if ('innerHTML' in target) {
        target.innerHTML = buildPluginMarketplaceMarkup(buildViewState(), { plugins });
      }
      return;
    }
    if (voiceOnly) {
      const voiceEl = q('[data-pm-region="voice-output"]');
      if (voiceEl) {
        voiceEl.innerHTML = renderVoiceOutputHtml(state.lastSimulation);
        return;
      }
    }
    const filtered = filteredPlugins();
    const selected = selectedPlugin();
    setRegion('[data-pm-region="tabs"]', renderTabsHtml(state));
    setRegion('[data-pm-region="categories"]', renderCategoryPillsHtml(state, plugins));
    setRegion('[data-pm-region="count"]', `Showing ${filtered.length} of ${plugins.length} plugins`);
    setRegion('[data-pm-region="cards"]', renderCardsHtml(filtered, state.selectedPluginId));
    setRegion('[data-pm-region="inspector"]', renderInspectorHtml(state, selected));
    setRegion('[data-pm-region="manifest-result"]', renderManifestResultHtml(state));
    syncPanelVisibility();

    const queryInput = q('[data-pm-input="query"]');
    if (queryInput && queryInput.value !== state.query) queryInput.value = state.query;
    const riskSelect = q('[data-pm-input="maxRisk"]');
    if (riskSelect && riskSelect.value !== state.maxRisk) riskSelect.value = state.maxRisk;
    const manifestInput = q('[data-pm-input="manifest"]');
    if (manifestInput && manifestInput.value !== state.manifestInput) manifestInput.value = state.manifestInput;
    const voiceInput = q('[data-pm-input="voice-phrase"]');
    if (voiceInput && voiceInput.value !== state.voicePhrase) voiceInput.value = state.voicePhrase;
  }

  function getState() {
    const filtered = filterPlugins(plugins, {
      category: state.category,
      query: state.query,
      maxRisk: state.maxRisk,
    });
    return {
      category: state.category,
      query: state.query,
      maxRisk: state.maxRisk,
      riskFilter: state.maxRisk,
      activeTab: state.activeTab,
      inspectorTab: state.inspectorTab,
      selectedPluginId: state.selectedPluginId,
      selectedPlugin: selectedPlugin(),
      plugins: plugins.slice(),
      filteredPlugins: filtered.slice(),
      filteredPluginIds: filtered.map((plugin) => plugin.id),
      visibleCount: filtered.length,
      totalCount: plugins.length,
      voicePhrase: state.voicePhrase,
      lastSimulation: state.lastSimulation ? cloneJson(state.lastSimulation, state.lastSimulation) : null,
      manifestInput: state.manifestInput,
      manifestResult: state.manifestResult
        ? { valid: state.manifestResult.valid, errors: state.manifestResult.errors.slice() }
        : null,
      copyNotice: state.copyNotice,
      destroyed,
    };
  }

  function setCategory(category) {
    if (destroyed) return false;
    const raw = category == null ? 'all' : String(category).trim();
    let next = 'all';
    if (raw !== '' && raw.toLowerCase() !== 'all') {
      const match = PLUGIN_CATEGORIES.find((entry) => entry.toLowerCase() === raw.toLowerCase());
      if (!match) return false;
      next = match;
    }
    state.category = next;
    updateDom();
    notifyChange();
    return true;
  }

  function setQuery(query) {
    if (destroyed) return false;
    state.query = String(query ?? '');
    updateDom();
    notifyChange();
    return true;
  }

  function setRisk(maxRisk) {
    if (destroyed) return false;
    const key = String(maxRisk ?? 'all').trim().toLowerCase();
    if (key !== 'all' && !hasOwn(RISK_ORDER, key)) return false;
    state.maxRisk = key;
    updateDom();
    notifyChange();
    return true;
  }

  function selectPlugin(pluginRef) {
    if (destroyed) return false;
    if (pluginRef === null || pluginRef === undefined || pluginRef === '') {
      state.selectedPluginId = null;
      state.lastSimulation = null;
      updateDom();
      notifyChange();
      return true;
    }
    const id = typeof pluginRef === 'string'
      ? pluginRef
      : typeof pluginRef === 'object' && pluginRef
        ? (pluginRef.id ?? pluginRef.pluginId ?? pluginRef.toolName)
        : null;
    if (!id) return false;
    const plugin = plugins.find((entry) => entry.id === id || entry.toolName === id);
    if (!plugin) return false;
    const changed = state.selectedPluginId !== plugin.id;
    state.selectedPluginId = plugin.id;
    if (changed) {
      state.voicePhrase = '';
      state.lastSimulation = null;
    }
    updateDom();
    notifyChange();
    return true;
  }

  function setInspectorTab(tab) {
    if (destroyed) return false;
    const next = String(tab ?? '').trim().toLowerCase();
    if (!['schema', 'openai', 'manifest'].includes(next)) return false;
    state.inspectorTab = next;
    updateDom();
    notifyChange();
    return true;
  }

  function setActiveTab(tab) {
    if (destroyed) return false;
    const next = String(tab ?? '').trim().toLowerCase();
    if (!['catalog', 'sandbox'].includes(next)) return false;
    state.activeTab = next;
    updateDom();
    notifyChange();
    return true;
  }

  function setManifestInput(text) {
    if (destroyed) return false;
    state.manifestInput = String(text ?? '');
    updateDom();
    notifyChange();
    return true;
  }

  function validateManifestJson(input) {
    if (destroyed) return null;
    const text = input === undefined ? state.manifestInput : typeof input === 'string' ? input : JSON.stringify(input, null, 2);
    if (input !== undefined) state.manifestInput = text;
    const result = validatePluginManifest(text);
    state.manifestResult = { valid: result.valid, errors: result.errors.slice() };
    updateDom();
    notifyChange();
    return result;
  }

  function setVoicePhrase(phrase) {
    if (destroyed) return false;
    state.voicePhrase = String(phrase ?? '');
    const input = q('[data-pm-input="voice-phrase"]');
    if (input && input.value !== state.voicePhrase) input.value = state.voicePhrase;
    return true;
  }

  function simulateVoiceCall(arg1, arg2, arg3) {
    if (destroyed) return null;
    let plugin = null;
    let phrase = '';
    let simOptions = {};

    if (arg1 && typeof arg1 === 'object') {
      plugin = normalizePluginView(arg1) ? arg1 : null;
      if (!plugin) {
        const id = arg1.id ?? arg1.pluginId ?? arg1.toolName;
        plugin = plugins.find((entry) => entry.id === id || entry.toolName === id) || arg1;
      }
      if (typeof arg2 === 'string') phrase = arg2;
      else if (arg2 && typeof arg2 === 'object') simOptions = arg2;
      else phrase = state.voicePhrase;
      if (arg3 && typeof arg3 === 'object') simOptions = arg3;
    } else if (typeof arg1 === 'string') {
      const ref = plugins.find((entry) => entry.id === arg1 || entry.toolName === arg1);
      if (ref && (typeof arg2 === 'string' || arg2 === undefined)) {
        plugin = ref;
        phrase = typeof arg2 === 'string' ? arg2 : state.voicePhrase;
        if (arg3 && typeof arg3 === 'object') simOptions = arg3;
      } else {
        phrase = arg1;
        plugin = selectedPlugin();
        if (!plugin) plugin = findBestPluginForPhrase(plugins, phrase);
        if (arg2 && typeof arg2 === 'object') simOptions = arg2;
        else if (arg3 && typeof arg3 === 'object') simOptions = arg3;
      }
    } else {
      plugin = selectedPlugin() || findBestPluginForPhrase(plugins, state.voicePhrase);
      phrase = state.voicePhrase;
      if (arg1 && typeof arg1 === 'object') simOptions = arg1;
      else if (arg2 && typeof arg2 === 'object') simOptions = arg2;
    }

    if (!plugin) {
      const empty = simulateVoiceTrigger(null, phrase, simOptions);
      state.lastSimulation = empty;
      updateDom();
      notifyChange();
      return empty;
    }

    const resolvedPhrase = String(phrase ?? '').trim() || state.voicePhrase || '';
    state.voicePhrase = resolvedPhrase;
    simulationCounter += 1;
    const optionsWithCall = {
      ...simOptions,
      callId: simOptions.callId || `call_dryrun_${plugins.findIndex((entry) => entry.id === plugin.id) + 1}_${simulationCounter}`,
    };
    const result = simulateVoiceTrigger(plugin, resolvedPhrase, optionsWithCall);
    state.lastSimulation = result;
    updateDom({ voiceOnly: state.inspectorTab !== undefined });
    notifyChange();
    return result;
  }

  function handleClick(event) {
    if (destroyed) return;
    const rawTarget = event?.target || null;
    const actionEl = findAttrTarget(rawTarget, 'data-pm-action');
    if (actionEl) {
      const action = readAttr(actionEl, 'data-pm-action');
      if (action === 'set-category') {
        setCategory(readAttr(actionEl, 'data-pm-category'));
        return;
      }
      if (action === 'select-plugin') {
        selectPlugin(readAttr(actionEl, 'data-pm-plugin'));
        return;
      }
      if (action === 'close-inspector') {
        selectPlugin(null);
        return;
      }
      if (action === 'set-inspector-tab') {
        setInspectorTab(readAttr(actionEl, 'data-pm-inspector-tab'));
        return;
      }
      if (action === 'use-voice-example') {
        const example = readAttr(actionEl, 'data-pm-voice-example') || actionEl.textContent || '';
        state.voicePhrase = String(example).trim();
        const voiceInput = q('[data-pm-input="voice-phrase"]');
        if (voiceInput) voiceInput.value = state.voicePhrase;
        simulateVoiceCall(state.voicePhrase);
        return;
      }
      if (action === 'simulate-voice') {
        const voiceInput = q('[data-pm-input="voice-phrase"]');
        const phrase = voiceInput && typeof voiceInput.value === 'string' && voiceInput.value.trim()
          ? voiceInput.value
          : state.voicePhrase;
        simulateVoiceCall(phrase);
        return;
      }
      if (action === 'load-manifest-sample') {
        setManifestInput(SAMPLE_VALID_MANIFEST);
        state.manifestResult = null;
        updateDom();
        return;
      }
      if (action === 'load-manifest-invalid') {
        setManifestInput(SAMPLE_INVALID_MANIFEST);
        state.manifestResult = null;
        updateDom();
        return;
      }
      if (action === 'validate-manifest') {
        const manifestInput = q('[data-pm-input="manifest"]');
        const text = manifestInput && typeof manifestInput.value === 'string'
          ? manifestInput.value
          : state.manifestInput;
        validateManifestJson(text);
        return;
      }
      if (action === 'copy-install') {
        const plugin = selectedPlugin();
        if (!plugin) return;
        const command = buildPluginInstallCommand(plugin);
        let copied = false;
        try {
          if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
            navigator.clipboard.writeText(command);
            copied = true;
          }
        } catch {
          copied = false;
        }
        state.copyNotice = copied ? 'Install command copied' : 'Select the command to copy';
        updateDom();
        notifyChange();
        return;
      }
    }

    const pluginEl = findAttrTarget(rawTarget, 'data-pm-plugin');
    if (pluginEl) {
      const id = readAttr(pluginEl, 'data-pm-plugin');
      if (id) selectPlugin(id);
      return;
    }
    const tabEl = findAttrTarget(rawTarget, 'data-pm-tab');
    if (tabEl) {
      setActiveTab(readAttr(tabEl, 'data-pm-tab'));
      return;
    }
    const inspectorTabEl = findAttrTarget(rawTarget, 'data-pm-inspector-tab');
    if (inspectorTabEl) {
      setInspectorTab(readAttr(inspectorTabEl, 'data-pm-inspector-tab'));
      return;
    }
    const riskEl = findAttrTarget(rawTarget, 'data-pm-risk');
    if (riskEl) {
      setRisk(readAttr(riskEl, 'data-pm-risk'));
    }
  }

  function handleInput(event) {
    if (destroyed) return;
    const el = event?.target;
    if (!el || typeof el !== 'object') return;
    const name = readAttr(el, 'data-pm-input');
    if (name === 'query') {
      setQuery(el.value ?? '');
      return;
    }
    if (name === 'maxRisk') {
      setRisk(el.value);
      return;
    }
    if (name === 'voice-phrase') {
      state.voicePhrase = String(el.value ?? '');
      return;
    }
    if (name === 'manifest') {
      state.manifestInput = String(el.value ?? '');
    }
  }

  function handleChange(event) {
    if (destroyed) return;
    const el = event?.target;
    if (!el || typeof el !== 'object') return;
    const name = readAttr(el, 'data-pm-input');
    if (name === 'maxRisk') setRisk(el.value);
  }

  function handleKeyDown(event) {
    if (destroyed || !event || typeof event !== 'object') return;
    const el = event.target;
    if (!el) return;
    const name = readAttr(el, 'data-pm-input');
    if (name === 'voice-phrase' && event.key === 'Enter') {
      if (typeof event.preventDefault === 'function') event.preventDefault();
      const phrase = typeof el.value === 'string' && el.value.trim() ? el.value : state.voicePhrase;
      simulateVoiceCall(phrase);
      return;
    }
    if (name === 'query' && event.key === 'Escape') {
      state.query = '';
      if (typeof el.value === 'string') el.value = '';
      updateDom();
      notifyChange();
    }
  }

  /* ── Initial render & listeners ───────────────────────────────────────── */
  if ('innerHTML' in target) {
    target.innerHTML = buildPluginMarketplaceMarkup(buildViewState(), { plugins });
  }
  updateDom();

  listen(target, 'click', handleClick);
  listen(target, 'input', handleInput);
  listen(target, 'change', handleChange);
  listen(target, 'keydown', handleKeyDown);

  const controller = {
    containerEl: target,
    get destroyed() { return destroyed; },
    setCategory,
    setQuery,
    setRisk,
    selectPlugin,
    setInspectorTab,
    setActiveTab,
    setTab: setActiveTab,
    setManifestInput,
    validateManifestJson,
    setVoicePhrase,
    simulateVoiceCall,
    getState,
    refresh() {
      if (destroyed) return false;
      updateDom();
      return true;
    },
    destroy() {
      if (destroyed) return false;
      destroyed = true;
      for (const dispose of disposers.splice(0)) {
        try {
          dispose();
        } catch {
          /* ignore */
        }
      }
      if ('innerHTML' in target) target.innerHTML = '';
      if (mountedInstances.get(target) === controller) mountedInstances.delete(target);
      return true;
    },
  };

  mountedInstances.set(target, controller);
  return controller;
}

export default mountPluginMarketplace;
