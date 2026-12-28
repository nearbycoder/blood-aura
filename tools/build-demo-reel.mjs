#!/usr/bin/env node
// Blood Aura — Master Demo Reel Assembler & 40-Clip Media Manifest Generator.
// Scans tools/video-specs/*.mjs + site/media/clips/*.mp4 + site/media/posters/*.webp,
// compiles a flagship 720p H.264 highlight reel with smooth xfade transitions and
// subtle ambient synth audio, and emits site/media/demo-manifest.json.

import { spawnSync } from 'node:child_process';
import {
  existsSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  rmSync,
  statSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export const REPO_ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const SPECS_DIR = join(REPO_ROOT, 'tools/video-specs');
const CLIPS_DIR = join(REPO_ROOT, 'site/media/clips');
const POSTERS_DIR = join(REPO_ROOT, 'site/media/posters');
const MEDIA_DIR = join(REPO_ROOT, 'site/media');

// Curated 16-chapter flagship sizzle reel sequence spanning every pillar of Blood Aura v1.0.0
const REEL_CHAPTER_IDS = [
  { id: '01-hero-spatial-stage', chapter: '01 · 6DoF Spatial OS', trimSec: 2.8 },
  { id: '03-mode-imax-cinema', chapter: '02 · IMAX 200" Cinema', trimSec: 2.6 },
  { id: '04-mode-hyper-gaming', chapter: '03 · 120Hz Hyper Gaming', trimSec: 2.6 },
  { id: '06-electrochromic-optics', chapter: '04 · Electrochromic Optics', trimSec: 2.4 },
  { id: '07-voice-console-24-cmds', chapter: '05 · NeuTTS 47ms Voice AI', trimSec: 2.8 },
  { id: '08-voice-studio-22-voices', chapter: '06 · 22 Voices · 9 Languages', trimSec: 2.4 },
  { id: '09-gesture-26joint-lab', chapter: '07 · 26-Joint Bare-Hand UX', trimSec: 2.5 },
  { id: '12-wasm-blood-aura', chapter: '08 · Blood 0.0.25 WASM Stage', trimSec: 2.5 },
  { id: '16-wasm-aura-solar', chapter: '09 · Live Solar Orrery WASM', trimSec: 2.4 },
  { id: '17-wasm-aura-beats', chapter: '10 · Live Beat Grid WASM', trimSec: 2.5 },
  { id: '20-wasm-aura-cyberdeck', chapter: '11 · Live Cyber Deck WASM', trimSec: 2.5 },
  { id: '23-watch-party-sync', chapter: '12 · Watch Party & Multiview', trimSec: 2.4 },
  { id: '25-trackir-sim-cockpit', chapter: '13 · 6DoF TrackIR Sim Cockpit', trimSec: 2.6 },
  { id: '26-retro-crt-arcade', chapter: '14 · Retro CRT · 120Hz BFI', trimSec: 2.4 },
  { id: '30-multimonitor-5screen', chapter: '15 · 5-Monitor Virtual Desk', trimSec: 2.5 },
  { id: '33-travel-3dof-horizon', chapter: '16 · Travel 3DoF & Smart Home', trimSec: 2.6 },
];

export async function loadAllClipSpecs() {
  if (!existsSync(SPECS_DIR)) return [];
  const files = readdirSync(SPECS_DIR)
    .filter((f) => f.endsWith('.mjs'))
    .sort((a, b) => a.localeCompare(b));

  const entries = [];
  for (const file of files) {
    const mod = await import(pathToFileURL(join(SPECS_DIR, file)).href);
    const spec = mod.default || mod.spec;
    if (!spec?.id) continue;
    const mp4File = join(CLIPS_DIR, `${spec.id}.mp4`);
    const posterFile = join(POSTERS_DIR, `${spec.id}.webp`);
    if (!existsSync(mp4File) || !existsSync(posterFile)) continue;
    entries.push({
      id: spec.id,
      title: spec.title || spec.id,
      category: spec.category || 'Spatial OS',
      summary: spec.summary || '',
      clipUrl: `./media/clips/${spec.id}.mp4`,
      posterUrl: `./media/posters/${spec.id}.webp`,
      width: spec.width || 1280,
      height: spec.height || 720,
      fps: spec.fps || 12,
      durationSec: spec.durationSec || 3.5,
      mp4Bytes: statSync(mp4File).size,
      posterBytes: statSync(posterFile).size,
    });
  }
  return entries;
}

export async function buildDemoReel({ skipEncode = false } = {}) {
  mkdirSync(MEDIA_DIR, { recursive: true });
  const clips = await loadAllClipSpecs();
  const byId = new Map(clips.map((c) => [c.id, c]));

  const activeChapters = REEL_CHAPTER_IDS.filter((ch) => byId.has(ch.id));
  const fadeSec = 0.25;
  const chapters = [];
  let cursor = 0;
  for (let i = 0; i < activeChapters.length; i += 1) {
    const ch = activeChapters[i];
    const clip = byId.get(ch.id);
    const startSec = Number(cursor.toFixed(2));
    chapters.push({
      id: ch.id,
      label: ch.chapter,
      title: clip.title,
      category: clip.category,
      startSec,
      durationSec: ch.trimSec,
      posterUrl: clip.posterUrl,
      clipUrl: clip.clipUrl,
    });
    cursor += i < activeChapters.length - 1 ? ch.trimSec - fadeSec : ch.trimSec;
  }
  const totalReelSec = Number(cursor.toFixed(2));

  const reelMp4 = join(MEDIA_DIR, 'blood-aura-demo-reel.mp4');
  const reelPoster = join(MEDIA_DIR, 'blood-aura-demo-reel-poster.webp');

  if (!skipEncode && activeChapters.length >= 2) {
    const workDir = mkdtempSync(join(tmpdir(), 'ba-reel-'));
    try {
      // Normalize each selected chapter segment to exact 1280x720@24fps H.264 before xfade stitch
      const segFiles = [];
      for (let i = 0; i < activeChapters.length; i += 1) {
        const ch = activeChapters[i];
        const src = join(CLIPS_DIR, `${ch.id}.mp4`);
        const seg = join(workDir, `seg_${String(i).padStart(2, '0')}.mp4`);
        const r = spawnSync(
          'ffmpeg',
          [
            '-y',
            '-i', src,
            '-t', String(ch.trimSec),
            '-vf', 'scale=1280:720:flags=lanczos,fps=24,format=yuv420p',
            '-c:v', 'libx264',
            '-preset', 'fast',
            '-crf', '22',
            '-an',
            seg,
          ],
          { encoding: 'utf8' },
        );
        if (r.status !== 0) {
          throw new Error(`Segment normalize failed for ${ch.id}:\n${r.stderr}`);
        }
        segFiles.push({ path: seg, trimSec: ch.trimSec });
      }

      // Build FFmpeg xfade filtergraph across all segments + subtle obsidian ambient synth audio
      const inputs = [];
      for (const s of segFiles) {
        inputs.push('-i', s.path);
      }
      // Subtle stereo warm harmonic drone (A1 55Hz + E2 82.4Hz + A2 110Hz + C#3 138.6Hz soft pad)
      inputs.push(
        '-f', 'lavfi',
        '-i', `aevalsrc='0.06*sin(2*PI*55*t)+0.04*sin(2*PI*82.41*t)+0.03*sin(2*PI*110*t)*(0.6+0.4*sin(2*PI*0.25*t))+0.02*sin(2*PI*220*t)*(0.5+0.5*sin(2*PI*0.18*t))|0.06*sin(2*PI*55*t+0.4)+0.04*sin(2*PI*82.41*t+0.7)+0.03*sin(2*PI*164.81*t)*(0.6+0.4*sin(2*PI*0.22*t))':s=44100:d=${totalReelSec}`,
      );

      const filterParts = [];
      let prevLabel = '[0:v]';
      let offset = segFiles[0].trimSec - fadeSec;
      for (let i = 1; i < segFiles.length; i += 1) {
        const outLabel = i === segFiles.length - 1 ? '[vout]' : `[v${i}]`;
        filterParts.push(
          `${prevLabel}[${i}:v]xfade=transition=fade:duration=${fadeSec}:offset=${offset.toFixed(3)}${outLabel}`,
        );
        prevLabel = outLabel;
        offset += segFiles[i].trimSec - fadeSec;
      }
      const audioIdx = segFiles.length;
      filterParts.push(
        `[${audioIdx}:a]afade=t=in:st=0:d=1.2,afade=t=out:st=${Math.max(0, totalReelSec - 1.6).toFixed(2)}:d=1.6[aout]`,
      );

      const stitch = spawnSync(
        'ffmpeg',
        [
          '-y',
          ...inputs,
          '-filter_complex', filterParts.join(';'),
          '-map', '[vout]',
          '-map', '[aout]',
          '-c:v', 'libx264',
          '-preset', 'medium',
          '-crf', '26',
          '-pix_fmt', 'yuv420p',
          '-movflags', '+faststart',
          '-c:a', 'aac',
          '-b:a', '96k',
          '-shortest',
          reelMp4,
        ],
        { encoding: 'utf8' },
      );
      if (stitch.status !== 0) {
        throw new Error(`Master reel stitch failed:\n${stitch.stderr}`);
      }

      // Extract crisp WebP poster from hero frame of master reel
      const posterRes = spawnSync(
        'ffmpeg',
        [
          '-y',
          '-ss', '1.0',
          '-i', reelMp4,
          '-vframes', '1',
          '-vf', 'scale=1280:-2:flags=lanczos',
          '-c:v', 'libwebp',
          '-quality', '84',
          reelPoster,
        ],
        { encoding: 'utf8' },
      );
      if (posterRes.status !== 0) {
        throw new Error(`Master reel poster failed:\n${posterRes.stderr}`);
      }
    } finally {
      rmSync(workDir, { recursive: true, force: true });
    }
  }

  const categories = [...new Set(clips.map((c) => c.category))];
  const manifest = {
    schemaVersion: '1.0.0',
    project: 'Blood Aura',
    clipCount: clips.length,
    categories,
    totalClipsBytes: clips.reduce((s, c) => s + c.mp4Bytes, 0),
    totalPostersBytes: clips.reduce((s, c) => s + c.posterBytes, 0),
    masterReel: {
      videoUrl: './media/blood-aura-demo-reel.mp4',
      posterUrl: './media/blood-aura-demo-reel-poster.webp',
      width: 1280,
      height: 720,
      fps: 24,
      durationSec: totalReelSec,
      bytes: existsSync(reelMp4) ? statSync(reelMp4).size : 0,
      chapters,
    },
    clips,
  };

  const manifestPath = join(MEDIA_DIR, 'demo-manifest.json');
  writeFileSync(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`, 'utf8');
  return manifest;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const skipEncode = process.argv.includes('--manifest-only');
  buildDemoReel({ skipEncode })
    .then((m) => {
      console.log(
        `✓ Blood Aura Demo Reel built: ${m.clipCount} clips (${(m.totalClipsBytes / 1024 / 1024).toFixed(2)} MB) + master reel ${(m.masterReel.bytes / 1024 / 1024).toFixed(2)} MB (${m.masterReel.durationSec}s, ${m.masterReel.chapters.length} chapters)`,
      );
    })
    .catch((err) => {
      console.error(err.stack || err.message);
      process.exit(1);
    });
}
