import test from 'node:test';
import assert from 'node:assert/strict';
import { SpatialWorld } from '../site/js/world.js';

function hash(text) {
  let h = 2166136261;
  for (let i = 0; i < text.length; i += 1) {
    h ^= text.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
}

const KIND_CYCLE = ['android_app', 'web_panel', 'dp_in_stream', 'blood_xr_world', 'media_player'];
const TARGETS = ['youtube', 'discord', 'vscode', 'dpin', 'bloodhunt', 'spotify', 'plex', 'custom-7-panel', 'custom-8-panel'];

function fixture() {
  const world = new SpatialWorld({ seed: false });
  for (let i = 0; i < 24; i += 1) {
    const result = world.execute('open_app', {
      target: TARGETS[i % TARGETS.length],
      kind: KIND_CYCLE[i % KIND_CYCLE.length],
      widthMeters: 1 + (i % 4) * 0.2,
      aspectRatio: 1.2 + (i % 3) * 0.2,
      curveDeg: 8 + (i % 7) * 3,
    });
    assert.equal(result.ok, true, result.message);
  }
  world.execute('pin_window', { windowId: 'panel-03', anchorMode: 'body_follow' });
  world.parkWindow('panel-05');
  world.execute('move_resize_window', { windowId: 'panel-07', x: -1.2, y: 0.1, z: 2.3, scale: 1.05, curveDeg: 22 });
  world.execute('focus_window', { titleMatch: 'Discord' });
  return world;
}

test('every arrangement layout matches the pre-optimization geometry digest', () => {
  const expected = {
    panoramic_arc: 3917391259,
    tiered_wall: 2032280409,
    carousel_ring: 2966918696,
    cinema_hero: 3654633781,
    gaming_cockpit: 334981615,
    stacked_focus: 1424672724,
  };
  const world = fixture();
  for (const [layout, digest] of Object.entries(expected)) {
    const result = world.execute('arrange_workspace', { layout, curvatureDeg: 32, radiusMeters: 2.3 });
    assert.equal(result.ok, true, result.message);
    assert.equal(result.result.arranged, 22);
    assert.equal(result.result.skipped, 2);
    assert.equal(
      hash(JSON.stringify({ message: result.message, result: result.result, windows: world.windows, focusId: world.focusId, layout: world.layout })),
      digest,
      `${layout} geometry and result must stay byte-for-byte equivalent`,
    );
    for (const win of world.windows) {
      assert.equal(win.h, Math.round((win.w / win.aspect) * 10000) / 10000, `${win.id} keeps derived height`);
    }
  }

  const recenter = world.execute('recenter_space', { includePinned: true });
  assert.equal(recenter.ok, true, recenter.message);
  assert.equal(
    hash(JSON.stringify({ message: recenter.message, result: recenter.result, windows: world.windows, focusId: world.focusId })),
    3391123038,
  );
});

test('all five mode switches keep their pre-optimization workspace digests', () => {
  const expected = {
    command_center: 1911421203,
    imax_cinema: 857606526,
    hyper_gaming: 2513893262,
    focus_pod: 3567659446,
    spatial_party: 2238046265,
  };
  for (const [mode, digest] of Object.entries(expected)) {
    const world = fixture();
    const result = world.execute('switch_mode', { mode });
    assert.equal(result.ok, true, result.message);
    assert.equal(
      hash(JSON.stringify({ message: result.message, result: result.result, windows: world.windows, xr: world.xr, focusId: world.focusId })),
      digest,
      `${mode} switch equivalence`,
    );
  }
});

test('title lookup preserves exact, partial, reverse and app fallback precedence', () => {
  const world = new SpatialWorld({ seed: false });
  world.execute('open_app', { target: 'alpha beta' });
  const beta = world.execute('open_app', { target: 'beta' });
  assert.equal(world.execute('focus_window', { titleMatch: 'beta' }).result.window.id, beta.result.window.id, 'exact title wins over an earlier partial');

  const star = new SpatialWorld({ seed: false });
  star.execute('open_app', { target: 'cinema night' });
  const reverse = star.execute('focus_window', { titleMatch: 'Cinema Night Deluxe' });
  assert.equal(reverse.ok, true, reverse.message);
  assert.equal(star.windows.length, 1, 'reverse containment finds the existing title');

  const appFallback = new SpatialWorld({ seed: false });
  const youtube = appFallback.execute('open_app', { target: 'youtube' }).result.window;
  appFallback.windows[0].title = 'Stream Deck';
  const byApp = appFallback.execute('focus_window', { titleMatch: 'youtube' });
  assert.equal(byApp.ok, true, byApp.message);
  assert.equal(byApp.result.window.id, youtube.id, 'app metadata resolves when the live title no longer matches');
});

test('normalized title cache follows direct title edits', () => {
  const world = new SpatialWorld({ seed: false });
  const opened = world.execute('open_app', { target: 'custom widget' });
  const win = world.windows[0];
  assert.equal(world.execute('focus_window', { titleMatch: 'Custom   Widget' }).result.window.id, opened.result.window.id);

  win.title = 'Alpha_Beta!';
  assert.equal(world.execute('focus_window', { titleMatch: 'Alpha Beta' }).result.window.id, win.id, 'edited title is normalized afresh');
  win.title = 'Zeta';
  assert.equal(world.execute('focus_window', { titleMatch: 'A\u0301lpha Beta' }).ok, false, 'stale normalized title is not reused');
  assert.equal(world.execute('focus_window', { titleMatch: 'Zeta' }).result.window.id, win.id);
});

test('windowId app lookup prefers focused, then active, then parked duplicates', () => {
  const world = new SpatialWorld({ seed: true });
  const first = world.windows.find((win) => win.appId === 'youtube');
  const second = world.execute('open_app', { target: 'youtube' }).result.window;
  const discord = world.windows.find((win) => win.appId === 'discord');

  world.execute('focus_window', { windowId: discord.id });
  assert.equal(world.execute('focus_window', { windowId: 'youtube' }).result.window.id, first.id, 'first active duplicate wins');
  assert.equal(world.execute('focus_window', { windowId: first.id }).result.window.id, first.id);
  world.execute('focus_window', { windowId: second.id });
  assert.equal(world.execute('focus_window', { windowId: discord.id }).result.window.id, discord.id);
  world.execute('focus_window', { windowId: second.id });
  world.parkWindow(first.id);
  world.parkWindow(second.id);
  world.execute('focus_window', { windowId: discord.id });
  assert.equal(world.execute('focus_window', { windowId: 'youtube' }).result.window.id, first.id, 'parked duplicates remain reachable as a last resort');
});

test('closeAll keeps pinned panels, restores focus and stays equivalent at scale', () => {
  const world = fixture();
  const pinned = world.windows.find((win) => win.id === 'panel-03');
  const parked = world.windows.find((win) => win.id === 'panel-05');
  const before = world.windows;
  const result = world.execute('close_app', { closeAll: true });
  assert.equal(result.ok, true, result.message);
  assert.equal(result.result.closed, 23);
  assert.equal(result.result.remaining, 1);
  assert.deepEqual(world.windows, [pinned]);
  assert.notEqual(world.windows, before, 'closing keeps producing a fresh windows array');
  assert.equal(parked.parked, true, 'parked unpinned panels are still closable');
  assert.equal(world.focusId, pinned.id);
  assert.equal(
    hash(JSON.stringify({ message: result.message, result: result.result, windows: world.windows, focusId: world.focusId })),
    503612159,
  );

  const pinnedFocus = new SpatialWorld({ seed: true });
  const focused = pinnedFocus.windows.find((win) => win.appId === 'youtube');
  pinnedFocus.execute('pin_window', { windowId: focused.id, anchorMode: 'world_6dof' });
  const kept = pinnedFocus.execute('close_app', { closeAll: true });
  assert.equal(kept.result.closed, 2);
  assert.deepEqual(pinnedFocus.windows.map((win) => win.id), [focused.id]);
  assert.equal(pinnedFocus.focusId, focused.id, 'pinned focused panel keeps focus when everything else closes');

  const allPinned = new SpatialWorld({ seed: true });
  for (const win of [...allPinned.windows]) allPinned.execute('pin_window', { windowId: win.id, anchorMode: 'world_6dof' });
  const none = allPinned.execute('close_app', { closeAll: true });
  assert.equal(none.ok, true);
  assert.equal(none.result.closed, 0);
  assert.equal(none.result.remaining, 3);
  assert.match(none.message, /All 3 open panels are pinned/);
});

test('direct closeWindow removes matching ids in one pass and preserves removal/focus rules', () => {
  const world = new SpatialWorld({ seed: true });
  const [youtube, discord] = world.windows;
  world.execute('focus_window', { windowId: discord.id });
  const original = world.windows;
  const removed = world.closeWindow(discord.id);
  assert.equal(removed.id, discord.id);
  assert.notEqual(world.windows, original, 'window references held by callers are not mutated');
  assert.equal(original.length, 3);
  assert.deepEqual(world.windows.map((win) => win.id), [youtube.id, world.windows[1].id]);
  assert.equal(world.focusId, youtube.id);
  assert.equal(world.closeWindow('panel-999'), null);

  // Defensive duplicate-id behavior matches filter-based removal.
  const duplicate = new SpatialWorld({ seed: true });
  const copy = { ...duplicate.windows[1] };
  duplicate.windows.push(copy);
  const first = duplicate.closeWindow(copy.id);
  assert.equal(first.id, copy.id);
  assert.equal(duplicate.windows.some((win) => win.id === copy.id), false);
  assert.equal(duplicate.windows.length, 2);
});

test('hundreds of windows focus, arrange and close without drifting from invariants', () => {
  const world = new SpatialWorld({ seed: false });
  for (let i = 0; i < 220; i += 1) {
    const result = world.execute('open_app', { target: `station-${i}-panel` });
    assert.equal(result.ok, true, result.message);
  }
  assert.equal(world.windows.length, 220);

  const layouts = ['panoramic_arc', 'tiered_wall', 'carousel_ring', 'cinema_hero', 'gaming_cockpit', 'stacked_focus'];
  for (let i = 0; i < 48; i += 1) {
    const target = world.windows[(i * 17) % world.windows.length];
    const focused = world.execute('focus_window', { titleMatch: target.title });
    assert.equal(focused.ok, true, focused.message);
    assert.equal(world.focusId, target.id);
    const arranged = world.execute('arrange_workspace', { layout: layouts[i % layouts.length], curvatureDeg: 30, radiusMeters: 2.2 });
    assert.equal(arranged.ok, true, arranged.message);
    assert.equal(arranged.result.arranged, 220);
    for (const win of world.windows) {
      assert.equal(win.h, Math.round((win.w / win.aspect) * 10000) / 10000);
      assert.equal(Number.isFinite(win.x + win.y + win.z + win.w + win.h), true);
    }
  }

  const before = world.windows.length;
  const closed = world.execute('close_app', { closeAll: true });
  assert.equal(closed.ok, true, closed.message);
  assert.equal(closed.result.closed, before);
  assert.equal(world.windows.length, 0);
  assert.equal(world.focusId, null);
});
