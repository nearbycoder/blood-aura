// Blood Aura v1.0.0 — 40-Clip Demo Reel & Feature Atlas verification suite.

import test from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  AUDIENCE_STORIES,
  FEATURE_PILLARS,
  filterDemoClips,
  mountDemoReelCinema,
  mountFeatureAtlas,
} from '../site/js/feature-atlas.js';

const ROOT = resolve(fileURLToPath(new URL('..', import.meta.url)));
const MEDIA_DIR = join(ROOT, 'site/media');
const MANIFEST_PATH = join(MEDIA_DIR, 'demo-manifest.json');

test('demo-manifest.json declares all 49 captured demo clips and 16-chapter master reel', () => {
  assert.ok(existsSync(MANIFEST_PATH), 'site/media/demo-manifest.json exists');
  const manifest = JSON.parse(readFileSync(MANIFEST_PATH, 'utf8'));
  assert.equal(manifest.clipCount, 49, 'manifest includes all 49 captured clips');
  assert.equal(manifest.clips.length, 49);
  assert.equal(manifest.masterReel.chapters.length, 16, 'master reel includes 16 chapters');
  assert.ok(manifest.masterReel.durationSec >= 30, 'master reel is at least 30s');

  const reelMp4 = join(ROOT, 'site', manifest.masterReel.videoUrl.replace(/^\.\//, ''));
  const reelPoster = join(ROOT, 'site', manifest.masterReel.posterUrl.replace(/^\.\//, ''));
  assert.ok(existsSync(reelMp4) && statSync(reelMp4).size > 500_000, 'master reel MP4 exists and is populated');
  assert.ok(existsSync(reelPoster) && statSync(reelPoster).size > 5_000, 'master reel WebP poster exists');

  for (const clip of manifest.clips) {
    const mp4 = join(ROOT, 'site', clip.clipUrl.replace(/^\.\//, ''));
    const poster = join(ROOT, 'site', clip.posterUrl.replace(/^\.\//, ''));
    assert.ok(existsSync(mp4) && statSync(mp4).size > 10_000, `clip MP4 exists: ${clip.id}`);
    assert.ok(existsSync(poster) && statSync(poster).size > 2_000, `clip WebP poster exists: ${clip.id}`);
  }
});

test('AUDIENCE_STORIES and FEATURE_PILLARS cover all pillars cleanly', () => {
  assert.equal(AUDIENCE_STORIES.length, 4);
  assert.equal(FEATURE_PILLARS.length, 8);
  const totalFeatureChips = FEATURE_PILLARS.reduce((sum, p) => sum + p.features.length, 0);
  assert.ok(totalFeatureChips >= 64, '8 pillars list at least 64 concrete features');
});

test('filterDemoClips filters by category and search query', () => {
  const manifest = JSON.parse(readFileSync(MANIFEST_PATH, 'utf8'));
  assert.equal(filterDemoClips(manifest.clips, { category: 'All', query: '' }).length, 49);
  const wasmClips = filterDemoClips(manifest.clips, { category: 'Blood XR Worlds' });
  assert.ok(wasmClips.length >= 12, 'at least 12 Blood XR Worlds clips');
  const solar = filterDemoClips(manifest.clips, { query: 'solar' });
  assert.ok(solar.some((c) => c.id === '16-wasm-aura-solar'));
  assert.equal(filterDemoClips(manifest.clips, { query: 'zz-nonexistent-xyz' }).length, 0);
});

test('mountDemoReelCinema and mountFeatureAtlas render and tear down cleanly', () => {
  const manifest = JSON.parse(readFileSync(MANIFEST_PATH, 'utf8'));
  const makeHost = () => ({
    innerHTML: '',
    querySelector: () => null,
    querySelectorAll: () => [],
  });
  const reelHost = makeHost();
  const reelCtrl = mountDemoReelCinema(reelHost, { manifest });
  assert.ok(reelHost.innerHTML.includes('blood-aura-demo-reel.mp4'));
  assert.equal(reelCtrl.getChapters().length, 16);
  reelCtrl.destroy();
  assert.equal(reelHost.innerHTML, '');

  const atlasHost = makeHost();
  const atlasCtrl = mountFeatureAtlas(atlasHost, { clips: manifest.clips });
  assert.ok(atlasHost.innerHTML.includes('Movie &amp; Sports Lovers'));
  assert.ok(atlasHost.innerHTML.includes('12 Real Compiled Blood 0.0.25 WASM Worlds'));
  assert.equal(atlasCtrl.getClips().length, 49);
  atlasCtrl.destroy();
  assert.equal(atlasHost.innerHTML, '');
});

test('the reel suspends outside the viewport and honors pause, reduced motion and offline mode', () => {
  const manifest = JSON.parse(readFileSync(MANIFEST_PATH, 'utf8'));
  for (const reducedMotion of [false, true]) {
    const win = new EventTarget();
    const doc = new EventTarget();
    const video = new EventTarget();
    const toggle = new EventTarget();
    let observer, disconnected = 0;
    win.navigator = { onLine: true };
    win.IntersectionObserver = class {
      constructor(cb) { observer = (isIntersecting) => cb([{ isIntersecting }]); }
      observe() {}
      disconnect() { disconnected++; }
    };
    doc.defaultView = win;
    video.paused = true;
    video.play = async () => { video.paused = false; video.dispatchEvent(new Event('play')); };
    video.pause = () => { video.paused = true; video.dispatchEvent(new Event('pause')); };
    toggle.setAttribute = (key, value) => { toggle[key] = value; };
    const host = {
      ownerDocument: doc,
      querySelector: (tag) => ({ '[data-reel-video]': video, '[data-reel-toggle]': toggle })[tag],
      querySelectorAll: () => [],
    };
    const reel = mountDemoReelCinema(host, { manifest, reducedMotion });
    assert.equal(video.paused, true);
    observer(true);
    assert.equal(video.paused, reducedMotion);
    if (reducedMotion) toggle.dispatchEvent(new Event('click'));
    assert.equal(toggle.textContent, 'Pause');
    observer(false);
    assert.equal(video.paused, true);
    observer(true);
    assert.equal(video.paused, false);
    win.navigator.onLine = false;
    win.dispatchEvent(new Event('offline'));
    assert.equal(video.paused, true);
    win.navigator.onLine = true;
    win.dispatchEvent(new Event('online'));
    assert.equal(video.paused, false);
    toggle.dispatchEvent(new Event('click'));
    observer(false);
    observer(true);
    assert.equal(video.paused, true);
    assert.equal(toggle['aria-label'], 'Play demo reel');
    reel.destroy();
    assert.equal(disconnected, 1);
  }
});
