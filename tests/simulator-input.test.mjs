// Blood Aura — live simulator pointer/touch/capture and keyboard input regression tests.
// Drives SpatialStage with a lightweight fake DOM/canvas and the real SpatialWorld.

import test from 'node:test';
import assert from 'node:assert/strict';

import { SpatialWorld } from '../site/js/world.js';
import { SpatialStage } from '../site/js/simulator.js';

function attachEvents(target) {
  const listeners = new Map();
  target.addEventListener = function addEventListener(type, fn) {
    if (typeof fn !== 'function') return;
    if (!listeners.has(type)) listeners.set(type, new Set());
    listeners.get(type).add(fn);
  };
  target.removeEventListener = function removeEventListener(type, fn) {
    listeners.get(type)?.delete(fn);
  };
  target.dispatchEvent = function dispatchEvent(type, props = {}) {
    const event = { target: this, ...props, type };
    if (typeof event.preventDefault !== 'function') {
      event.preventDefault = () => {
        event.defaultPrevented = true;
      };
    }
    if (typeof event.stopPropagation !== 'function') {
      event.stopPropagation = () => {
        event.propagationStopped = true;
      };
    }
    for (const fn of [...(listeners.get(event.type) || [])]) fn.call(this, event);
    return event;
  };
  return target;
}

function createStage(t) {
  const captured = new Set();
  const previousWindow = globalThis.window;
  const previousDocument = globalThis.document;
  const previousCancelAnimationFrame = globalThis.cancelAnimationFrame;
  globalThis.cancelAnimationFrame = () => {};

  const win = attachEvents({
    devicePixelRatio: 1,
    matchMedia: (query) => ({ matches: false, media: String(query), addEventListener() {}, removeEventListener() {} }),
  });
  const doc = attachEvents({ hidden: false, defaultView: win, activeElement: null });
  const root = attachEvents({
    tagName: 'DIV',
    id: 'sim-stage',
    focusCalls: 0,
    focus() {
      this.focusCalls += 1;
      doc.activeElement = this;
    },
  });
  const canvas = attachEvents({
    tagName: 'CANVAS',
    id: 'sim-canvas',
    style: { cursor: '' },
    dataset: {},
    width: 800,
    height: 600,
    getContext() {
      return null;
    },
    getBoundingClientRect() {
      return { left: 0, top: 0, width: 800, height: 600, right: 800, bottom: 600 };
    },
    setPointerCapture(id) {
      captured.add(id);
    },
    releasePointerCapture(id) {
      captured.delete(id);
    },
  });

  globalThis.window = win;
  globalThis.document = doc;
  const world = new SpatialWorld();
  const stage = new SpatialStage(canvas, world, { interactive: true, root });

  t.after(() => {
    stage.destroy();
    globalThis.window = previousWindow;
    globalThis.document = previousDocument;
    globalThis.cancelAnimationFrame = previousCancelAnimationFrame;
  });

  const panel = world.windows[0];
  stage.renderer.hitTest = () => ({ type: 'panel', id: panel.id, hit: { win: panel, ppm: 100 } });
  const pointer = (type, pointerId, x, y) => {
    const event = { pointerId, pointerType: 'touch', isPrimary: pointerId === 1, button: 0, clientX: x, clientY: y };
    return canvas.dispatchEvent(type, event);
  };
  return { win, doc, root, canvas, world, stage, panel, captured, pointer };
}

test('a second touch pointer cannot steal or terminate an active panel drag', (t) => {
  const { root, stage, panel, captured, pointer } = createStage(t);
  const start = { x: panel.x, y: panel.y };

  pointer('pointerdown', 1, 100, 100);
  assert.equal(stage._pointerId, 1);
  assert.equal(stage.drag?.mode, 'move');
  assert.ok(captured.has(1));
  assert.equal(root.focusCalls, 1, 'pointerdown focuses the stage for keyboard control');
  const activeDrag = stage.drag;

  // A second finger lands elsewhere while the first finger is dragging.
  pointer('pointerdown', 2, 300, 300);
  assert.equal(stage._pointerId, 1);
  assert.strictEqual(stage.drag, activeDrag, 'second pointer does not replace the drag state');
  assert.deepEqual([...captured], [1]);
  assert.equal(stage.pointer.x, 100);

  pointer('pointermove', 2, 500, 400);
  assert.equal(panel.x, start.x, 'moves from the second pointer are ignored');
  assert.equal(panel.y, start.y);
  assert.equal(stage.pointer.x, 100);

  pointer('pointerup', 2, 500, 400);
  assert.strictEqual(stage.drag, activeDrag, 'lifting the second pointer does not cancel the active drag');
  assert.equal(stage._pointerId, 1);
  assert.ok(captured.has(1));

  // The original pointer still drives the panel.
  pointer('pointermove', 1, 140, 130);
  assert.ok(Math.abs(panel.x - (start.x + 0.4)) < 1e-9);
  assert.ok(Math.abs(panel.y - (start.y - 0.3)) < 1e-9);

  pointer('pointerup', 1, 140, 130);
  assert.equal(stage.drag, null);
  assert.equal(stage._pointerId, null);
  assert.equal(captured.size, 0);
});

test('pointercancel, lost capture and lost pointerup outside the canvas clear an active drag', (t) => {
  const { root, canvas, win, stage, panel, captured, pointer } = createStage(t);
  const start = { x: panel.x, y: panel.y };

  pointer('pointerdown', 3, 200, 200);
  assert.equal(stage.drag?.mode, 'move');
  assert.ok(root.focusCalls > 0);

  // Cancellation for another pointer must not end pointer 3's drag.
  canvas.dispatchEvent('pointercancel', { pointerId: 4, clientX: 250, clientY: 250 });
  assert.equal(stage.drag?.mode, 'move');
  assert.equal(stage._pointerId, 3);
  assert.ok(captured.has(3));

  canvas.dispatchEvent('pointercancel', { pointerId: 3, clientX: 250, clientY: 250 });
  assert.equal(stage.drag, null);
  assert.equal(stage._pointerId, null);
  assert.equal(captured.size, 0);

  // Once cancelled, subsequent moves are just hover and do not move the panel.
  pointer('pointermove', 3, 300, 300);
  assert.equal(panel.x, start.x);
  assert.equal(panel.y, start.y);

  // Losing pointer capture without pointerup/cancel must not leave a stuck drag.
  pointer('pointerdown', 5, 200, 200);
  assert.equal(stage.drag?.mode, 'move');
  captured.delete(5);
  canvas.dispatchEvent('lostpointercapture', { pointerId: 5 });
  assert.equal(stage.drag, null);
  assert.equal(stage._pointerId, null);
  pointer('pointermove', 5, 400, 300);
  assert.equal(panel.x, start.x);
  assert.equal(panel.y, start.y);

  // If setPointerCapture fails, pointerup outside the canvas still ends the drag.
  const normalCapture = canvas.setPointerCapture;
  canvas.setPointerCapture = () => {
    throw new Error('capture failed');
  };
  pointer('pointerdown', 6, 200, 200);
  assert.equal(stage.drag?.mode, 'move');
  assert.equal(captured.size, 0);
  win.dispatchEvent('pointerup', { pointerId: 6, pointerType: 'touch', clientX: 320, clientY: 240 });
  assert.equal(stage.drag, null);
  assert.equal(stage._pointerId, null);
  canvas.setPointerCapture = normalCapture;
});

test('keyboard auto-repeat does not close panels or toggle pin/tool state repeatedly', (t) => {
  const { root, world, stage } = createStage(t);
  const focused = world.windows.find((win) => win.id === world.focusId);
  const initialCount = world.windows.length;

  const repeatedDelete = root.dispatchEvent('keydown', { key: 'Delete', repeat: true });
  assert.equal(world.windows.length, initialCount, 'holding Delete closes nothing');
  assert.equal(repeatedDelete.defaultPrevented, true, 'repeated Backspace/Delete is still kept from navigating');

  root.dispatchEvent('keydown', { key: 'p', repeat: true });
  assert.equal(Boolean(focused.pinned), false, 'holding P does not toggle pin state');
  root.dispatchEvent('keydown', { key: 'c', repeat: true });
  assert.equal(stage.tool, 'direct', 'holding C does not toggle the curve tool');

  const dimBefore = world.dimming;
  root.dispatchEvent('keydown', { key: ']', repeat: true });
  assert.equal(world.dimming, Math.min(5, dimBefore + 1), 'held bracket keys still repeat dimming steps');

  const inputDelete = root.dispatchEvent('keydown', {
    key: 'Delete',
    target: { tagName: 'INPUT', isContentEditable: false },
  });
  assert.equal(world.windows.length, initialCount, 'shortcuts are ignored while typing in an input');
  assert.ok(!inputDelete.defaultPrevented);

  root.dispatchEvent('keydown', { key: 'c' });
  assert.equal(stage.tool, 'curve');
  const pinEvent = root.dispatchEvent('keydown', { key: 'p' });
  assert.equal(focused.pinned, true);
  assert.equal(pinEvent.defaultPrevented, true);
  const deleteEvent = root.dispatchEvent('keydown', { key: 'Delete' });
  assert.equal(world.windows.length, initialCount - 1);
  assert.equal(deleteEvent.defaultPrevented, true);
});

test('leaving the page releases capture and prevents a stale drag after returning', (t) => {
  const { win, doc, stage, panel, captured, pointer } = createStage(t);
  const x = panel.x;
  for (const leave of ['blur', 'hidden']) {
    pointer('pointerdown', 1, 140, 100);
    assert.ok(captured.has(1));
    if (leave === 'hidden') {
      doc.hidden = true;
      doc.dispatchEvent('visibilitychange');
      doc.hidden = false;
      doc.dispatchEvent('visibilitychange');
    } else {
      win.dispatchEvent('blur');
    }
    assert.equal(captured.size, 0);
    assert.equal(stage.drag, null);
    pointer('pointermove', 1, 220, 100);
    assert.equal(panel.x, x);
  }
  pointer('pointerdown', 2, 140, 100);
  stage.destroy();
  assert.equal(captured.size, 0);
});
