// Render one deterministic variation of each existing Blood XR effect for Android SoundPool.
// Run "node tools/android-sounds.mjs" after changing vendor/blood-xr/host/audio/sounds.js.
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { RATE } from '../vendor/blood-xr/host/audio/dsp.js';
import { SOUNDS, synthesize } from '../vendor/blood-xr/host/audio/sounds.js';

const here = fileURLToPath(import.meta.url);
export const RAW = join(dirname(here), '../android/native-bloodxr/src/main/res/raw');
export const effectName = (id) => `world_sound_${id}.wav`;

/** Little-endian mono PCM, with a standard 44-byte RIFF/WAVE header. */
export function renderEffect(id) {
  const samples = synthesize(id, 0);
  const bytes = samples.length * 2;
  const wav = Buffer.alloc(44 + bytes);
  wav.write('RIFF');
  wav.writeUInt32LE(36 + bytes, 4);
  wav.write('WAVEfmt ', 8);
  wav.writeUInt32LE(16, 16);
  wav.writeUInt16LE(1, 20); // PCM
  wav.writeUInt16LE(1, 22); // mono
  wav.writeUInt32LE(RATE, 24);
  wav.writeUInt32LE(RATE * 2, 28);
  wav.writeUInt16LE(2, 32);
  wav.writeUInt16LE(16, 34);
  wav.write('data', 36);
  wav.writeUInt32LE(bytes, 40);
  for (let i = 0; i < samples.length; i++) {
    wav.writeInt16LE(Math.round(Math.min(1, Math.max(-1, samples[i])) * 32767), 44 + i * 2);
  }
  return wav;
}

if (process.argv[1] && resolve(process.argv[1]) === here) {
  mkdirSync(RAW, { recursive: true });
  for (const id of SOUNDS) writeFileSync(join(RAW, effectName(id)), renderEffect(id));
  console.log(`Rendered ${SOUNDS.length} Blood XR effects to ${RAW}`);
}
