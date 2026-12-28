#!/usr/bin/env node
// Takes the pictures of the worlds that the app shows in its launcher and while a world starts.
// They are drawn by the app's own renderer, so they look like what opens.
//
//   node tools/android-worlds.mjs --desktop /tmp/worlds
//   node tools/android-world-pictures.mjs /tmp/worlds
//
// Needs Linux with EGL, g++ and ImageMagick.
import { execFileSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { WORLDS, libraryName } from './android-worlds.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const CPP = path.join(ROOT, 'android/native-bloodxr/src/main/cpp');
const HOST = path.join(ROOT, 'android/native-bloodxr/src/main/kotlin/com/bloodaura/bloodxr/render/WorldHost.kt');
export const PICTURES = path.join(ROOT, 'android/feature-workspace/src/main/res/drawable-nodpi');
export const pictureName = (id) => `world_${id.replaceAll('-', '_')}.webp`;

/** Builds the desktop preview program into `dir` and returns its path. */
export function buildPreview(dir) {
  const program = path.join(dir, 'world_preview');
  const sources = ['world_module', 'world_renderer', 'flat_controls'].map((name) => path.join(CPP, 'render', `${name}.cpp`));
  execFileSync('g++', ['-std=c++20', '-O1', '-Wall', '-Wextra', '-Werror', '-I', CPP,
    path.join(ROOT, 'android/native-bloodxr/src/test/cpp/world_preview.cpp'), ...sources,
    '-o', program, '-lEGL', '-lGLESv2', '-ldl'], { stdio: ['ignore', 'inherit', 'inherit'] });
  return program;
}

/** Where each world looks to begin with, from the app itself. */
export function startPitches() {
  const table = readFileSync(HOST, 'utf8').match(/lookUp = mapOf\(([\s\S]*?)\n {4}\)/)[1];
  return Object.fromEntries([...table.matchAll(/"([^"]+)" to (-?[\d.]+)f/g)].map((m) => [m[1], Number(m[2])]));
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const worlds = process.argv[2];
  if (!worlds) throw new Error('Say where the desktop worlds are: node tools/android-world-pictures.mjs DIR');
  const work = mkdtempSync(path.join(tmpdir(), 'aura-pictures-'));
  try {
    const program = buildPreview(work);
    const pitches = startPitches();
    const sitePictures = path.join(ROOT, 'site/assets/worlds');
    mkdirSync(sitePictures, { recursive: true });
    mkdirSync(PICTURES, { recursive: true });
    for (const { id } of WORLDS) {
      const raw = path.join(work, `${id}.ppm`);
      const out = path.join(PICTURES, pictureName(id));
      execFileSync(program, [path.join(worlds, libraryName(id)), raw, '240', '640', '304', String(pitches[id])]);
      execFileSync('magick', [raw, '-define', 'webp:method=6', '-quality', '82', out]);
      copyFileSync(out, path.join(sitePictures, `${id}.webp`));
      console.log(`${pictureName(id)}  ${(statSync(out).size / 1024).toFixed(1)} KB`);
    }
  } finally {
    rmSync(work, { recursive: true, force: true });
  }
}
