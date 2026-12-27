import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';

const protocolPath = resolve('shared/protocol/aura_commands.json');
const protocol = JSON.parse(readFileSync(protocolPath, 'utf8'));

test('Blood Aura protocol defines schemaVersion and all 5 spatial modes', () => {
  assert.equal(protocol.schemaVersion, '1.0.0');
  assert.equal(protocol.project, 'Blood Aura');
  const modeIds = protocol.modes.map((m) => m.id);
  assert.deepEqual(modeIds, [
    'command_center',
    'imax_cinema',
    'hyper_gaming',
    'focus_pod',
    'spatial_party',
  ]);
  for (const mode of protocol.modes) {
    assert.ok(mode.defaultDimming >= 0 && mode.defaultDimming <= 5);
    assert.ok([72, 90, 120].includes(mode.targetRefreshHz));
  }
});

test('Blood Aura protocol defines 24 unique valid OpenAI-compatible spatial tools', () => {
  assert.equal(protocol.commands.length, 24);
  const names = new Set();
  for (const cmd of protocol.commands) {
    assert.match(cmd.name, /^[a-z0-9_]+$/);
    assert.ok(!names.has(cmd.name), `Duplicate command: ${cmd.name}`);
    names.add(cmd.name);
    assert.ok(cmd.description.length > 10);
    assert.equal(cmd.parameters.type, 'object');
    assert.equal(typeof cmd.parameters.properties, 'object');
  }
});
