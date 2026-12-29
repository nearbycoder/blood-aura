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

function makeEventTarget() {
  const listeners = new Map();
  return {
    addEventListener(type, fn) {
      if (!listeners.has(type)) listeners.set(type, new Set());
      listeners.get(type).add(fn);
    },
    removeEventListener(type, fn) {
      listeners.get(type)?.delete(fn);
    },
    dispatch(type, event = {}) {
      for (const fn of [...(listeners.get(type) || [])]) fn({ type, ...event });
    },
    listenerCount(type) {
      return listeners.get(type)?.size || 0;
    },
  };
}

function makeFakeVideo() {
  const base = makeEventTarget();
  const video = {
    ...base,
    src: '',
    poster: '',
    paused: true,
    currentTime: 0,
    playCalls: 0,
    pauseCalls: 0,
    loadCalls: 0,
    dataset: {},
    play() {
      video.playCalls += 1;
      video.paused = false;
      return Promise.resolve();
    },
    pause() {
      video.pauseCalls += 1;
      video.paused = true;
    },
    load() {
      video.loadCalls += 1;
    },
    removeAttribute(name) {
      if (name === 'src') video.src = '';
    },
  };
  return video;
}

function makeFakeCard(idx) {
  const base = makeEventTarget();
  const classes = new Set();
  const video = makeFakeVideo();
  return {
    ...base,
    dataset: { clipIdx: String(idx) },
    video,
    classList: {
      add(name) { classes.add(name); },
      remove(name) { classes.delete(name); },
      contains(name) { return classes.has(name); },
      toggle(name, on) {
        if (on === undefined) {
          if (classes.has(name)) classes.delete(name);
          else classes.add(name);
        } else if (on) classes.add(name);
        else classes.delete(name);
      },
    },
    querySelector(selector) {
      return selector === '[data-hover-video]' ? video : null;
    },
  };
}

function makeFakeGallery() {
  let cards = [];
  return {
    get innerHTML() { return ''; },
    set innerHTML(html) {
      cards = [];
      if (typeof html !== 'string') return;
      const sources = [...html.matchAll(/data-src="([^"]*)"/g)].map((m) => m[1]);
      let sourceIdx = 0;
      for (const match of html.matchAll(/data-clip-idx="(\d+)"/g)) {
        const card = makeFakeCard(Number(match[1]));
        card.video.dataset.src = sources[sourceIdx] || '';
        sourceIdx += 1;
        cards.push(card);
      }
    },
    querySelectorAll(selector) {
      return selector === '.atlas-card' ? cards : [];
    },
    querySelector() { return null; },
    cards: () => cards,
  };
}

function makeFakeAtlasHost() {
  const doc = Object.assign(makeEventTarget(), { hidden: false });
  const gallery = makeFakeGallery();
  const closeBtn = makeEventTarget();
  const video = makeFakeVideo();
  const lightbox = Object.assign(makeEventTarget(), {
    hidden: true,
    dataset: {},
    video,
    close: closeBtn,
    querySelector(selector) {
      return {
        '[data-lb-title]': { textContent: '' },
        '[data-lb-summary]': { textContent: '' },
        '[data-lb-counter]': { textContent: '' },
        '[data-lb-video]': video,
        '[data-lb-prev]': {},
        '[data-lb-next]': {},
        '[data-lb-close]': closeBtn,
      }[selector] || null;
    },
  });
  const pills = { innerHTML: '', querySelectorAll: () => [] };
  const more = { innerHTML: '', querySelector: () => null };
  const count = { textContent: '' };
  const search = Object.assign(makeEventTarget(), { value: '' });
  const host = {
    ownerDocument: doc,
    innerHTML: '',
    querySelector(selector) {
      return {
        '[data-atlas-gallery]': gallery,
        '[data-atlas-pills]': pills,
        '[data-atlas-more]': more,
        '[data-atlas-match-count]': count,
        '[data-atlas-lightbox]': lightbox,
        '[data-atlas-search]': search,
        '#video-library': null,
      }[selector] || null;
    },
    querySelectorAll() { return []; },
  };
  return { host, doc, gallery, lightbox };
}

const ATLAS_TEST_CLIPS = [
  {
    id: 'clip-a',
    title: 'Clip A',
    category: 'Cinema & Audio',
    summary: 'First test clip',
    durationSec: 4,
    clipUrl: './media/clips/a.mp4',
    posterUrl: './media/posters/a.webp',
  },
  {
    id: 'clip-b',
    title: 'Clip B',
    category: 'Gaming',
    summary: 'Second test clip',
    durationSec: 5,
    clipUrl: './media/clips/b.mp4',
    posterUrl: './media/posters/b.webp',
  },
];

test('atlas hover previews release video sources after leave, hide, or re-render', () => {
  const { host, doc, gallery } = makeFakeAtlasHost();
  const ctrl = mountFeatureAtlas(host, { clips: ATLAS_TEST_CLIPS, libraryOnly: true });
  const [cardA] = gallery.cards();
  const video = cardA.video;

  cardA.dispatch('mouseenter');
  assert.equal(video.src, './media/clips/a.mp4');
  assert.equal(video.paused, false);
  assert.equal(cardA.classList.contains('is-playing'), true);

  cardA.dispatch('mouseleave');
  assert.equal(video.paused, true);
  assert.equal(video.src, '');
  assert.ok(video.loadCalls >= 1, 'leaving the card aborts the media resource');
  assert.equal(cardA.classList.contains('is-playing'), false);

  // Re-hovering starts the preview again from the lazy data-src.
  cardA.dispatch('mouseenter');
  assert.equal(video.src, './media/clips/a.mp4');
  assert.equal(video.paused, false);

  // Hiding the tab aborts an active hover preview instead of decoding ahead.
  doc.hidden = true;
  doc.dispatch('visibilitychange');
  assert.equal(video.paused, true);
  assert.equal(video.src, '');
  assert.equal(cardA.classList.contains('is-playing'), false);

  doc.hidden = false;
  doc.dispatch('visibilitychange');
  assert.equal(video.src, '', 'returning to the tab does not auto-download a hover preview');

  // Filtering/searching rerenders the gallery; any playing preview must stop first.
  cardA.dispatch('mouseenter');
  assert.equal(video.src, './media/clips/a.mp4');
  ctrl.setQuery('Clip A');
  assert.equal(video.paused, true);
  assert.equal(video.src, '');
  assert.equal(cardA.classList.contains('is-playing'), false);

  ctrl.destroy();
  assert.equal(doc.listenerCount('visibilitychange'), 0);
});

test('atlas lightbox stops hover playback, releases media on close, and pauses on hide', () => {
  const { host, doc, gallery, lightbox } = makeFakeAtlasHost();
  const ctrl = mountFeatureAtlas(host, { clips: ATLAS_TEST_CLIPS, libraryOnly: true });
  const [cardA, cardB] = gallery.cards();

  cardA.dispatch('mouseenter');
  assert.equal(cardA.video.paused, false);
  cardA.dispatch('click');

  assert.equal(cardA.video.paused, true, 'opening the lightbox stops the hover preview');
  assert.equal(cardA.video.src, '');
  assert.equal(lightbox.hidden, false);
  assert.equal(lightbox.video.src, './media/clips/a.mp4');
  assert.equal(lightbox.video.paused, false);

  doc.hidden = true;
  doc.dispatch('visibilitychange');
  assert.equal(lightbox.video.paused, true, 'hidden tab pauses active lightbox playback');
  doc.hidden = false;
  doc.dispatch('visibilitychange');
  assert.equal(lightbox.video.paused, false, 'visible tab resumes active lightbox playback');

  lightbox.close.dispatch('click');
  assert.equal(lightbox.hidden, true);
  assert.equal(lightbox.video.paused, true);
  assert.equal(lightbox.video.src, '');
  assert.ok(lightbox.video.loadCalls >= 1, 'closing the lightbox aborts the media resource');

  cardB.dispatch('click');
  assert.equal(lightbox.hidden, false);
  assert.equal(lightbox.video.src, './media/clips/b.mp4');
  assert.equal(lightbox.video.paused, false);

  ctrl.destroy();
  assert.equal(lightbox.video.paused, true);
  assert.equal(lightbox.video.src, '');
  assert.equal(doc.listenerCount('visibilitychange'), 0);
});
