import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readFileSync, readdirSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { RAW, effectName, renderEffect } from '../tools/android-sounds.mjs';
import { ROOT } from '../tools/android-worlds.mjs';
import { SOUNDS } from '../vendor/blood-xr/host/audio/sounds.js';

test('Android loads the full Blood XR effect bank in ABI order', () => {
  const module = join(ROOT, 'android/native-bloodxr/src/main');
  const player = readFileSync(join(module, 'kotlin/com/bloodaura/bloodxr/render/WorldSounds.kt'), 'utf8');
  const ids = [...player.matchAll(/R\.raw\.world_sound_(\d+)/g)].map(m => Number(m[1]));
  assert.deepEqual(ids, SOUNDS);
  assert.deepEqual(readdirSync(RAW).filter(n => n.startsWith('world_sound_')).sort(), SOUNDS.map(effectName).sort());
  for (const id of SOUNDS) {
    const wav = readFileSync(join(RAW, effectName(id)));
    assert.ok(wav.equals(renderEffect(id)), `Regenerate ${effectName(id)} with node tools/android-sounds.mjs`);
    assert.equal(wav.readUInt32LE(24), 48000);
    assert.equal(wav.readUInt32LE(40), wav.length - 44);
    assert.ok(wav.subarray(44).some(sample => sample > 0));
  }
});

test('native sound and haptic events follow the listener and respect stop requests', (t) => {
  if (spawnSync('g++', ['--version']).status !== 0) return t.skip('needs g++');
  const work = mkdtempSync(join(tmpdir(), 'aura-feedback-'));
  t.after(() => rmSync(work, { recursive: true, force: true }));
  const src = join(ROOT, 'android/native-bloodxr/src');
  const program = join(work, 'feedback_check');
  const built = spawnSync('g++', ['-std=c++20', '-O1', '-Wall', '-Wextra', '-Werror', '-I', join(src, 'main/cpp'),
    join(src, 'test/cpp/feedback_check.cpp'), '-o', program], { encoding: 'utf8' });
  assert.equal(built.status, 0, built.stderr);
  const ran = spawnSync(program, { encoding: 'utf8' });
  assert.equal(ran.status, 0, ran.stderr);
});
