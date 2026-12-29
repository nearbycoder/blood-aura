// Focused regressions for site/js/voice-parser.js: Unicode/normalization,
// token-indexed alias matching, locale/pin/snapshot phrasing, and protocol conformance.

import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { parseVoicePrompt, normalizePrompt, findAppMentions, buildAssistantReply } from '../site/js/voice-parser.js';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const protocol = JSON.parse(readFileSync(resolve(ROOT, 'shared/protocol/aura_commands.json'), 'utf8'));
const commandByName = new Map(protocol.commands.map((command) => [command.name, command]));

test('voice-parser: Unicode dashes, alias boundaries and generic-open normalization', () => {
  assert.equal(normalizePrompt('Take a 15–second clip'), 'take a 15-second clip');
  assert.equal(normalizePrompt('  Open   YOU–TUBE  '), 'open you-tube');

  // Longest alias wins, overlapping matches are not double-counted, and
  // punctuation-folded aliases keep their exact prompt offsets.
  const mentions = findAppMentions('Open YouTube Cinema, DP-In Console and steam link');
  assert.deepEqual(mentions.map((mention) => mention.app.id), ['youtube', 'dpin', 'steamlink']);
  assert.deepEqual(mentions[0].matches.map((match) => match.alias), ['youtube cinema']);
  assert.equal(mentions[1].index, 21);
  assert.equal(mentions[1].end, 34);

  const repeated = findAppMentions('Open YouTube Cinema not YouTube');
  assert.deepEqual(repeated[0].matches.map((match) => match.alias), ['youtube cinema', 'youtube']);
  assert.deepEqual(findAppMentions('Open Notesapp').map((mention) => mention.app.id), []);
  assert.deepEqual(
    findAppMentions('Open Steam, Link').map((mention) => [mention.app.id, mention.matches[0].alias]),
    [['steamlink', 'steam']],
  );

  assert.deepEqual(
    parseVoicePrompt('Open YouTube, Discord, and Spotify').toolCalls.map((call) => call.arguments.target),
    ['youtube', 'discord', 'spotify'],
  );
  assert.deepEqual(parseVoicePrompt('Open DP-In Console').toolCalls[0].arguments, {
    target: 'dpin',
    kind: 'dp_in_stream',
    slot: 'auto',
  });
  assert.deepEqual(parseVoicePrompt('Open YouTube Cinema').toolCalls[0].arguments, {
    target: 'youtube',
    kind: 'media_player',
    slot: 'auto',
  });

  // Generic open reuses the already-normalized prompt instead of a second
  // ad-hoc normalization pass, so accents fold while URLs keep dots/slashes.
  assert.deepEqual(parseVoicePrompt('Open Café').toolCalls, [
    { name: 'open_app', arguments: { target: 'cafe', kind: 'android_app', slot: 'auto' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Open github.com').toolCalls, [
    { name: 'open_app', arguments: { target: 'github.com', kind: 'web_panel', slot: 'auto' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Open https://bloodxr.com/demo').toolCalls, [
    { name: 'open_app', arguments: { target: 'https://bloodxr.com/demo', kind: 'web_panel', slot: 'auto' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Take a 15–second clip').toolCalls, [
    { name: 'capture_spatial_moment', arguments: { kind: 'clip_15s' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Arrange all apps in a 360–degree ring').toolCalls, [
    { name: 'arrange_workspace', arguments: { layout: 'carousel_ring' } },
  ]);
});

test('voice-parser: locale aliases, explicit snapshot names and pin anchors regress correctly', () => {
  assert.deepEqual(parseVoicePrompt('Speak English (UK)').toolCalls, [
    { name: 'set_voice_persona', arguments: { language: 'en-GB' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Speak English (US)').toolCalls, [
    { name: 'set_voice_persona', arguments: { language: 'en' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Switch to American English').toolCalls, [
    { name: 'set_voice_persona', arguments: { language: 'en' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Set voice to Rémy and speak French').toolCalls, [
    { name: 'set_voice_persona', arguments: { language: 'fr', voiceId: 'remy' } },
  ]);

  assert.deepEqual(parseVoicePrompt('Save this workspace as My Work').toolCalls, [
    { name: 'save_workspace_snapshot', arguments: { name: 'My Work' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Save workspace as The Studio').toolCalls, [
    { name: 'save_workspace_snapshot', arguments: { name: 'The Studio' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Load workspace My Work').toolCalls, [
    { name: 'load_workspace_snapshot', arguments: { name: 'My Work' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Load my saved workspace called My Work').toolCalls, [
    { name: 'load_workspace_snapshot', arguments: { name: 'My Work' } },
  ]);
  // "saved" is a descriptor, never the snapshot name itself.
  assert.deepEqual(parseVoicePrompt('Load my saved workspace').toolCalls, [
    { name: 'load_workspace_snapshot', arguments: { name: 'Spatial Snapshot' } },
  ]);

  assert.deepEqual(parseVoicePrompt('Pin Spotify to my head').toolCalls, [
    { name: 'pin_window', arguments: { windowId: 'spotify', anchorMode: 'head_hud' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Pin Spotify to my body').toolCalls, [
    { name: 'pin_window', arguments: { windowId: 'spotify', anchorMode: 'body_follow' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Pin this panel to my head').toolCalls, [
    { name: 'pin_window', arguments: { windowId: 'focused', anchorMode: 'head_hud' } },
  ]);
  // Existing explicit anchor phrasings stay unchanged.
  assert.deepEqual(parseVoicePrompt('Pin YouTube to a body follow anchor').toolCalls, [
    { name: 'pin_window', arguments: { windowId: 'youtube', anchorMode: 'body_follow' } },
  ]);
  assert.deepEqual(parseVoicePrompt('Pin Discord to a head HUD').toolCalls, [
    { name: 'pin_window', arguments: { windowId: 'discord', anchorMode: 'head_hud' } },
  ]);

  // Cached pretty-target lookups still resolve app/world aliases for replies.
  assert.match(
    buildAssistantReply([{ name: 'open_app', arguments: { target: 'dp-in console' } }], [], null),
    /Opening DP-In Console/,
  );
  assert.match(
    buildAssistantReply([{ name: 'open_app', arguments: { target: 'blood-hunt' } }], [], null),
    /Opening Blood Hunt/,
  );
});

function assertProtocolCall(call) {
  const command = commandByName.get(call.name);
  assert.ok(command, `${call.name} exists in shared protocol`);
  const schema = command.parameters;
  for (const required of schema.required || []) {
    assert.ok(Object.hasOwn(call.arguments, required), `${call.name} includes required ${required}`);
  }
  for (const [key, value] of Object.entries(call.arguments)) {
    const prop = schema.properties[key];
    assert.ok(prop, `${call.name}.${key} is declared in shared protocol`);
    if (prop.type === 'string') assert.equal(typeof value, 'string', `${call.name}.${key} is a string`);
    else if (prop.type === 'boolean') assert.equal(typeof value, 'boolean', `${call.name}.${key} is a boolean`);
    else if (prop.type === 'integer') assert.ok(Number.isInteger(value), `${call.name}.${key} is an integer`);
    else if (prop.type === 'number') assert.ok(typeof value === 'number' && Number.isFinite(value), `${call.name}.${key} is a number`);
    if (prop.enum) assert.ok(prop.enum.includes(value), `${call.name}.${key}=${value} is in enum`);
    if (prop.minimum != null) assert.ok(value >= prop.minimum, `${call.name}.${key} respects minimum`);
    if (prop.maximum != null) assert.ok(value <= prop.maximum, `${call.name}.${key} respects maximum`);
  }
}

test('voice-parser: every common command shape conforms to the shared protocol schema', () => {
  const utterances = [
    'Open YouTube and Discord',
    'Open Café',
    'Open https://bloodxr.com/demo',
    'Close Discord',
    'Focus Spotify',
    'Arrange all apps in a 360–degree ring',
    'Make YouTube bigger and curve it to 35 degrees',
    'Pin Spotify to my head',
    'Pin Spotify to my body',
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
    'Speak English (UK)',
    'Clone my voice as Midnight',
    'Save this workspace as My Work',
    'Load my saved workspace called My Work',
    'Recenter everything including pinned anchors',
    'Show hand rays',
    'Change theme to Obsidian Gold and glow to 80%',
    'List open windows',
    'Take a 15–second clip',
  ];
  const reached = new Set();
  for (const utterance of utterances) {
    const { toolCalls } = parseVoicePrompt(utterance);
    assert.ok(toolCalls.length >= 1, `utterance produced a call: ${utterance}`);
    for (const call of toolCalls) {
      reached.add(call.name);
      assertProtocolCall(call);
    }
  }
  assert.deepEqual(
    [...reached].sort(),
    protocol.commands.map((command) => command.name).sort(),
    'the regression and conformance utterances still reach all shared protocol commands',
  );
});
