// Blood Aura — renderer idle/static-frame gradient reuse regression tests.
// Exercises the real SpatialRenderer + SpatialWorld drawing path with an
// instrumented fake Canvas2D context to verify repeated idle frames do not
// re-create gradients, cache keys invalidate when visuals change, animated
// gradients still update, and the per-context cache stays bounded.

import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import { SpatialWorld } from '../site/js/world.js';
import { SpatialRenderer } from '../site/js/renderer.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const RENDERER_PATH = join(ROOT, 'site', 'js', 'renderer.js');

let nextGradientId = 0;

function makeCanvas(label = 'main') {
  const stats = { linear: 0, radial: 0, stops: 0 };
  const used = [];
  let frameUsed = [];
  const ctx = new Proxy(
    {
      canvas: null,
      measureText(text) {
        return { width: String(text).length * 8 };
      },
    },
    {
      get(target, prop) {
        if (prop in target) return target[prop];
        if (prop === 'createLinearGradient' || prop === 'createRadialGradient') {
          return (...args) => {
            if (prop === 'createLinearGradient') stats.linear += 1;
            else stats.radial += 1;
            const gradient = {
              __gradientId: `${label}:${++nextGradientId}`,
              kind: prop === 'createLinearGradient' ? 'linear' : 'radial',
              args,
              stops: [],
              addColorStop(offset, color) {
                stats.stops += 1;
                this.stops.push([offset, color]);
              },
            };
            return gradient;
          };
        }
        return () => {};
      },
      set(target, prop, value) {
        target[prop] = value;
        if ((prop === 'fillStyle' || prop === 'strokeStyle') && value && value.__gradientId) {
          if (!frameUsed.includes(value)) frameUsed.push(value);
        }
        return true;
      },
    },
  );
  const canvas = {
    width: 1280,
    height: 720,
    clientWidth: 1280,
    clientHeight: 720,
    getContext() {
      return ctx;
    },
    getBoundingClientRect() {
      return { width: 1280, height: 720 };
    },
    addEventListener() {},
    removeEventListener() {},
  };
  ctx.canvas = canvas;
  return {
    canvas,
    ctx,
    stats,
    beginFrame() {
      frameUsed = [];
    },
    endFrame() {
      used.push(frameUsed);
      return frameUsed;
    },
    snapshot() {
      return { ...stats };
    },
  };
}

function setup(t) {
  const previousWindow = globalThis.window;
  const previousDocument = globalThis.document;
  nextGradientId = 0;
  globalThis.window = { devicePixelRatio: 1 };
  globalThis.document = {
    createElement() {
      return makeCanvas('offscreen').canvas;
    },
  };
  const main = makeCanvas('main');
  const renderer = new SpatialRenderer(main.canvas);
  const world = new SpatialWorld();
  t.after(() => {
    renderer.destroy();
    globalThis.window = previousWindow;
    globalThis.document = previousDocument;
  });
  const renderFrame = (timeSec, fx = {}) => {
    main.beginFrame();
    const before = main.snapshot();
    renderer.render(world, { yaw: 0, pitch: 0 }, timeSec, fx);
    const after = main.snapshot();
    const usedThisFrame = main.endFrame();
    return {
      linear: after.linear - before.linear,
      radial: after.radial - before.radial,
      stops: after.stops - before.stops,
      used: usedThisFrame,
    };
  };
  return { main, renderer, world, renderFrame };
}

test('renderer.js passes node --check syntax validation', () => {
  const result = spawnSync(process.execPath, ['--check', RENDERER_PATH], { encoding: 'utf8' });
  assert.equal(result.status, 0, result.stderr || 'syntax check failed');
});

test('repeated idle frames reuse cached gradients instead of re-creating them', (t) => {
  const { renderFrame } = setup(t);

  const first = renderFrame(1.0);
  assert.ok(first.linear > 0, 'first frame creates panel/body gradients');
  assert.ok(first.radial >= 0);
  assert.ok(first.stops > first.linear, 'gradient stops are added on first rasterisation');

  const second = renderFrame(1.016);
  assert.equal(second.linear, 0, 'idle frame must not re-create linear gradients');
  assert.equal(second.radial, 0, 'idle frame must not re-create radial gradients');
  assert.equal(second.stops, 0, 'idle frame must not re-add gradient colour stops');

  // The second frame still paints with the same gradient objects created on frame 1.
  assert.ok(second.used.length > 0, 'idle frame still draws gradient-filled chrome and panels');
  const firstIds = new Set(first.used.map((g) => g.__gradientId));
  for (const gradient of second.used) {
    assert.ok(firstIds.has(gradient.__gradientId), `expected reuse of ${gradient.__gradientId}`);
  }

  const third = renderFrame(1.032);
  assert.equal(third.linear + third.radial + third.stops, 0, 'steady idle frames perform zero gradient churn');
});

test('visual parameter changes create fresh gradients while unchanged ones stay cached', (t) => {
  const { world, renderFrame } = setup(t);

  const base = renderFrame(2.0);
  assert.ok(base.linear > 0);

  const hoveredId = world.windows[0].id;
  const hovered = renderFrame(2.016, { hoverId: hoveredId });
  assert.ok(hovered.linear > 0, 'hover changes the glass fill gradient alpha');
  assert.ok(hovered.linear < base.linear, 'unchanged gradients are still reused');
  assert.ok(hovered.stops > 0, 'new gradient carries its own colour stops');
  assert.ok(hovered.used.some((g) => g.__gradientId.startsWith('main:') && !base.used.includes(g)));

  const hoveredAgain = renderFrame(2.032, { hoverId: hoveredId });
  assert.equal(hoveredAgain.linear + hoveredAgain.radial + hoveredAgain.stops, 0);
});

test('time-varying XR backdrop gradients update with animation time', (t) => {
  const { world, renderFrame } = setup(t);
  world.xr = {
    ...world.xr,
    worldId: 'blood-aura',
    immersive: true,
    backdrop: 'crimson_nebula',
    accentColorHex: '#ff2e58',
    gridIntensity: 0.35,
    ambientParticles: true,
  };

  const atOne = renderFrame(1.0);
  const atTwo = renderFrame(2.5);
  assert.ok(atOne.radial > 0, 'nebula backdrop uses radial gradients');
  assert.ok(atTwo.radial > 0, 'time-varying blob gradients are recreated for new colours');
  assert.ok(atTwo.linear < atOne.linear, 'fixed linear gradients are still reused during backdrop animation');
  assert.ok(atOne.used.length > 0 && atTwo.used.length > 0);

  const radialStopsAtOne = atOne.used
    .filter((g) => g.kind === 'radial')
    .map((g) => g.stops.map(([, color]) => color).join('|'));
  const radialStopsAtTwo = atTwo.used
    .filter((g) => g.kind === 'radial')
    .map((g) => g.stops.map(([, color]) => color).join('|'));
  assert.notDeepEqual(radialStopsAtTwo, radialStopsAtOne, 'radial stops follow time-dependent colours');

  const repeatAtTwo = renderFrame(2.5);
  assert.equal(repeatAtTwo.linear, 0, 'identical time frame reuses all linear gradients');
  assert.equal(repeatAtTwo.radial, 0, 'identical time frame reuses all radial gradients');
});

test('gradient cache evicts old entries after the bounded capacity is exceeded', (t) => {
  const { world, renderFrame } = setup(t);
  const win = world.windows[0];
  win.color = '#123456';

  const first = renderFrame(3.0);
  assert.ok(first.linear > 0);

  const repeat = renderFrame(3.016);
  assert.equal(repeat.linear + repeat.radial + repeat.stops, 0);

  // Cycle through many unique panel colours; each adds new per-colour gradient keys.
  for (let i = 1; i <= 90; i += 1) {
    win.color = `#${i.toString(16).padStart(6, '0')}`;
    renderFrame(3.016 + i * 0.016);
  }

  win.color = '#123456';
  const evicted = renderFrame(5.0);
  assert.ok(evicted.linear > 0, 'old gradient entries were evicted once the cache limit was exceeded');
});
