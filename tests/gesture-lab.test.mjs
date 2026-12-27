import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';

import {
  FINGERS,
  FINGER_SEGMENTS,
  GESTURE_BY_ID,
  GESTURE_IDS,
  GESTURE_PROFILES,
  HAND_BONES,
  HAND_BONE_COUNT,
  HAND_JOINTS,
  HAND_JOINT_COUNT,
  HAND_TIPS,
  generateHandSkeleton,
  generateTwoHandSkeleton,
  mountGestureLab,
  runGestureOnWorld,
} from '../site/js/gesture-lab.js';
import { SpatialWorld } from '../site/js/world.js';

const JS_PATH = resolve('site/js/gesture-lab.js');
const CSS_PATH = resolve('site/styles/gesture-lab.css');

const dist3 = (a, b) => Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);

function readCss() {
  return readFileSync(CSS_PATH, 'utf8');
}

/* ── 1. File integrity & JS syntax ───────────────────────────────────────── */

test('gesture-lab module and stylesheet exist and are substantial', () => {
  assert.ok(existsSync(JS_PATH), 'site/js/gesture-lab.js exists');
  assert.ok(existsSync(CSS_PATH), 'site/styles/gesture-lab.css exists');
  const js = readFileSync(JS_PATH, 'utf8');
  const css = readCss();
  assert.ok(js.length > 20000, `gesture-lab.js is substantial (${js.length} bytes)`);
  assert.ok(css.length > 6000, `gesture-lab.css is substantial (${css.length} bytes)`);
  assert.ok(statSync(JS_PATH).size > 100);
  assert.ok(statSync(CSS_PATH).size > 100);
  assert.doesNotMatch(js, /lorem ipsum|\bTODO\b|\bFIXME\b/i, 'no placeholder leftovers in JS');
  assert.doesNotMatch(css, /lorem ipsum|\bTODO\b|\bFIXME\b/i, 'no placeholder leftovers in CSS');
});

test('gesture-lab.js passes node --check and exports the public API', () => {
  execFileSync(process.execPath, ['--check', JS_PATH], { stdio: 'pipe' });
  const js = readFileSync(JS_PATH, 'utf8');
  assert.match(js, /export function mountGestureLab\s*\(/);
  assert.match(js, /export function generateHandSkeleton\s*\(/);
  assert.match(js, /export function generateTwoHandSkeleton\s*\(/);
  assert.match(js, /export function runGestureOnWorld\s*\(/);
  assert.match(js, /export const GESTURE_PROFILES/);
  assert.match(js, /export default mountGestureLab/);
  assert.equal(typeof mountGestureLab, 'function');
  const noop = mountGestureLab(null, {});
  assert.equal(typeof noop.select, 'function');
  assert.equal(typeof noop.runActive, 'function');
  assert.equal(typeof noop.destroy, 'function');
  assert.equal(noop.getActive(), 'pinch');
  assert.equal(noop.runActive().ok, false);
});

/* ── 2. 26-joint skeleton topology & kinematics ──────────────────────────── */

test('26-joint hand topology: wrist + 5 fingers × 5 phalange joints, 25 bones', () => {
  assert.equal(HAND_JOINT_COUNT, 26);
  assert.equal(HAND_BONE_COUNT, 25);
  assert.equal(HAND_JOINTS.length, 26);
  assert.equal(HAND_BONES.length, 25);
  assert.deepEqual(FINGERS, ['thumb', 'index', 'middle', 'ring', 'pinky']);
  assert.equal(FINGER_SEGMENTS.length, 5);

  const ids = HAND_JOINTS.map((joint) => joint.id);
  assert.equal(new Set(ids).size, 26, 'joint ids are unique');
  assert.equal(HAND_JOINTS[0].id, 'wrist');
  assert.equal(HAND_JOINTS[0].finger, 'wrist');
  for (const finger of FINGERS) {
    const joints = HAND_JOINTS.filter((joint) => joint.finger === finger);
    assert.equal(joints.length, 5, `${finger} has 5 joints`);
    assert.deepEqual(
      joints.map((joint) => joint.segment),
      FINGER_SEGMENTS,
      `${finger} follows metacarpal → tip chain`,
    );
    assert.equal(HAND_TIPS[finger], joints[4].index, `${finger} tip index`);
    assert.ok(ids.includes(`${finger}_tip`));
  }
  for (const bone of HAND_BONES) {
    assert.ok(bone.from >= 0 && bone.from < 26, 'bone from index valid');
    assert.ok(bone.to >= 0 && bone.to < 26, 'bone to index valid');
    assert.notEqual(bone.from, bone.to);
    assert.ok(FINGERS.includes(bone.finger));
  }
  // Every wrist bone fans to a metacarpal, and every finger chain is complete.
  const wristBones = HAND_BONES.filter((bone) => bone.from === 0);
  assert.equal(wristBones.length, 5);
});

test('kinematic generator returns 26 finite joints and 25 bones for all 6 gestures', () => {
  for (const id of GESTURE_IDS) {
    for (const phase of [0, 0.1, 0.25, 0.5, 0.75, 0.9]) {
      const skeleton = generateHandSkeleton(id, phase);
      assert.equal(skeleton.jointCount, 26);
      assert.equal(skeleton.boneCount, 25);
      assert.equal(skeleton.joints.length, 26);
      assert.equal(skeleton.bones.length, 25);
      assert.equal(skeleton.gesture, id);
      assert.ok(skeleton.phase >= 0 && skeleton.phase < 1);
      assert.ok(skeleton.hand === 'right' || skeleton.hand === 'left');
      const seen = new Set();
      skeleton.joints.forEach((joint, index) => {
        assert.equal(joint.index, index);
        assert.equal(joint.id, HAND_JOINTS[index].id);
        assert.ok(Number.isFinite(joint.x), `${id} joint ${joint.id} x finite`);
        assert.ok(Number.isFinite(joint.y), `${id} joint ${joint.id} y finite`);
        assert.ok(Number.isFinite(joint.z), `${id} joint ${joint.id} z finite`);
        assert.equal(typeof joint.isTip, 'boolean');
        assert.ok(!seen.has(joint.id));
        seen.add(joint.id);
      });
      for (const finger of FINGERS) {
        assert.equal(skeleton.joints[HAND_TIPS[finger]].isTip, true);
        assert.equal(skeleton.joints[HAND_TIPS[finger]].finger, finger);
      }
    }
  }
});

test('kinematic generator is deterministic and animated across phases', () => {
  for (const id of GESTURE_IDS) {
    const a = generateHandSkeleton(id, 0.2);
    const b = generateHandSkeleton(id, 0.2);
    assert.deepEqual(a.joints, b.joints, `${id} deterministic at identical phase`);

    const positions = [0, 0.2, 0.45, 0.7].map((phase) =>
      generateHandSkeleton(id, phase).joints.map((joint) => [joint.x, joint.y, joint.z]),
    );
    const moved = positions.some((sample, index) => {
      if (index === 0) return false;
      return sample.some((coords, jointIndex) => {
        const base = positions[0][jointIndex];
        return Math.hypot(coords[0] - base[0], coords[1] - base[1], coords[2] - base[2]) > 0.01;
      });
    });
    assert.ok(moved, `${id} skeleton moves across phases`);
  }
  // Phase wrapping keeps continuity (negative and >1 phases normalize).
  const wrappedA = generateHandSkeleton('pinch', 0.3);
  const wrappedB = generateHandSkeleton('pinch', 1.3);
  const wrappedC = generateHandSkeleton('pinch', -0.7);
  assert.ok(Math.abs(wrappedA.joints[10].x - wrappedB.joints[10].x) < 1e-9);
  assert.ok(Math.abs(wrappedA.joints[10].y - wrappedC.joints[10].y) < 1e-9);
  // Unknown gesture ids safely fall back to the first profile.
  const fallback = generateHandSkeleton('not-a-gesture', 0.2);
  assert.equal(fallback.gesture, 'pinch');
  assert.equal(fallback.joints.length, 26);
});

test('left hand mirrors right hand across the sagittal plane with the same 26 joints', () => {
  const right = generateHandSkeleton('radial', 0.3, { hand: 'right' });
  const left = generateHandSkeleton('radial', 0.3, { hand: 'left' });
  assert.equal(left.hand, 'left');
  assert.equal(left.joints.length, 26);
  assert.ok(Math.abs(left.joints[0].x + right.joints[0].x) < 1e-9, 'wrist mirrors X');
  assert.ok(Math.abs(left.joints[0].y - right.joints[0].y) < 1e-9, 'wrist keeps Y');
  assert.ok(Math.abs(left.joints[HAND_TIPS.pinky].x + right.joints[HAND_TIPS.pinky].x) < 1e-6);
});

test('pinch gesture locks thumb tip to index tip throughout the drag cycle', () => {
  for (const phase of [0, 0.15, 0.3, 0.45, 0.6, 0.75, 0.9]) {
    const skeleton = generateHandSkeleton('pinch', phase);
    const thumbTip = skeleton.joints[HAND_TIPS.thumb];
    const indexTip = skeleton.joints[HAND_TIPS.index];
    const gap = dist3(thumbTip, indexTip);
    assert.ok(gap < 0.05, `pinch contact gap ${gap.toFixed(4)} at phase ${phase}`);
    assert.equal(skeleton.meta.pinching, true);
  }
  // Drag path translates the 6DoF hand across X and Y.
  const samples = Array.from({ length: 16 }, (_, i) => generateHandSkeleton('pinch', i / 16));
  const xs = samples.map((skeleton) => skeleton.joints[0].x);
  const ys = samples.map((skeleton) => skeleton.joints[0].y);
  assert.ok(Math.max(...xs) - Math.min(...xs) > 0.15, 'wrist drags in X');
  assert.ok(Math.max(...ys) - Math.min(...ys) > 0.05, 'wrist drags in Y');
});

test('two-hand generator produces 52 joints across both hands and animates pull/bend', () => {
  const closed = generateTwoHandSkeleton('two_hand', 0);
  const open = generateTwoHandSkeleton('two_hand', 0.5);
  assert.equal(closed.jointCount, 52);
  assert.equal(closed.boneCount, 50);
  assert.equal(closed.hands.length, 2);
  assert.equal(closed.hands[0].joints.length, 26);
  assert.equal(closed.hands[1].joints.length, 26);
  assert.equal(closed.hands[0].hand, 'left');
  assert.equal(closed.hands[1].hand, 'right');

  const spanClosed = closed.hands[1].joints[0].x - closed.hands[0].joints[0].x;
  const spanOpen = open.hands[1].joints[0].x - open.hands[0].joints[0].x;
  assert.ok(spanOpen > spanClosed + 0.1, 'hands pull apart across the cycle');
  assert.ok(open.meta.curveDeg > closed.meta.curveDeg, 'screen curvature bends as hands pull');
  assert.ok(open.meta.curveDeg <= 60 && closed.meta.curveDeg >= 0);
  assert.ok(open.meta.spanMeters > closed.meta.spanMeters);
});

test('micro-gesture profile cycles index → middle → ring thumb taps with contact pulses', () => {
  const seen = new Set();
  let minGap = Infinity;
  let maxGap = 0;
  for (let i = 0; i < 60; i += 1) {
    const phase = i / 60;
    const skeleton = generateHandSkeleton('micro', phase);
    const finger = skeleton.meta.tapFinger;
    seen.add(finger);
    const gap = dist3(skeleton.joints[HAND_TIPS.thumb], skeleton.joints[HAND_TIPS[finger]]);
    minGap = Math.min(minGap, gap);
    maxGap = Math.max(maxGap, gap);
    assert.ok(skeleton.meta.tapContact >= 0 && skeleton.meta.tapContact <= 1);
  }
  assert.deepEqual([...seen].sort(), ['index', 'middle', 'ring'], 'all three lap taps fire');
  assert.ok(minGap < 0.09, `tap contact closes thumb gap (min ${minGap.toFixed(3)})`);
  assert.ok(maxGap > minGap + 0.08, `gap opens between taps (max ${maxGap.toFixed(3)})`);
});

test('radial wheel blooms 8 sectors from the left palm and flick snaps the wrist', () => {
  const sectors = new Set();
  for (let i = 0; i < 16; i += 1) {
    const radial = generateHandSkeleton('radial', i / 16, { hand: 'left' });
    sectors.add(radial.meta.sector);
    assert.equal(radial.meta.sectors.length, 8);
    const pinky = radial.joints[HAND_TIPS.pinky];
    const indexTip = radial.joints[HAND_TIPS.index];
    assert.ok(Math.abs(pinky.x - indexTip.x) > 0.35, 'palm-up fingers are spread open');
  }
  assert.equal(sectors.size, 8, 'all 8 radial sectors are visited');

  const wristX = [0, 0.25, 0.5, 0.75].map((phase) => generateHandSkeleton('flick', phase).joints[0].x);
  assert.ok(Math.max(...wristX) - Math.min(...wristX) > 0.15, 'flick translates the wrist');
  const flickValues = [0.12, 0.2, 0.3].map((phase) => generateHandSkeleton('flick', phase).meta.flick);
  assert.ok(Math.max(...flickValues) > 0.8, 'flick snaps to a high velocity');
});

/* ── 3. Gesture profiles ─────────────────────────────────────────────────── */

test('all 6 gesture profiles are complete, unique and expose comfort / camera zone / OS action', () => {
  assert.equal(GESTURE_PROFILES.length, 6);
  assert.deepEqual(GESTURE_IDS, ['pinch', 'two_hand', 'radial', 'flick', 'micro', 'puck']);
  assert.deepEqual(Object.keys(GESTURE_BY_ID), GESTURE_IDS);

  const expectedTitles = [
    'Pinch & Drag',
    'Two-Hand Pull & Bend',
    'Left Palm-Up Radial Wheel',
    'Quick Wrist Flick',
    'Lap Micro-Gestures',
    'Compute Puck Touchpad',
  ];
  assert.deepEqual(
    GESTURE_PROFILES.map((profile) => profile.title),
    expectedTitles,
  );

  for (const [index, profile] of GESTURE_PROFILES.entries()) {
    assert.equal(profile.id, GESTURE_IDS[index], 'profile order matches gesture ids');
    assert.equal(profile.index, String(index + 1).padStart(2, '0'), 'profile index is sequential');
    assert.ok(profile.title.length > 4);
    assert.ok(profile.tagline.length > 10, `${profile.id} tagline populated`);
    assert.ok(profile.description.length > 20, `${profile.id} description populated`);
    assert.ok(typeof profile.comfort === 'number' && profile.comfort >= 0 && profile.comfort <= 10, `${profile.id} comfort 0-10`);
    assert.ok(profile.comfortLabel.length > 4, `${profile.id} comfort label`);
    assert.ok(profile.cameraZone.length > 10, `${profile.id} camera zone`);
    assert.ok(profile.cameraShort.length > 3, `${profile.id} camera short`);
    assert.ok(profile.osAction.length > 12, `${profile.id} live OS action`);
    assert.ok(Array.isArray(profile.commands) && profile.commands.length >= 1, `${profile.id} commands`);
    assert.ok(profile.commands.includes(profile.command), `${profile.id} primary command listed`);
    assert.ok(['left', 'right', 'both'].includes(profile.hand));
    assert.ok(profile.speed > 0.05 && profile.speed < 1.5, `${profile.id} animation speed`);
    assert.ok(Array.isArray(profile.facts) && profile.facts.length >= 3, `${profile.id} has 3 telemetry facts`);
    assert.ok(profile.runHint.length > 10, `${profile.id} run hint`);
  }

  // Each profile maps to a real shared protocol command.
  const protocol = JSON.parse(readFileSync(resolve('shared/protocol/aura_commands.json'), 'utf8'));
  const protocolNames = new Set(protocol.commands.map((command) => command.name));
  for (const profile of GESTURE_PROFILES) {
    for (const command of profile.commands) {
      assert.ok(protocolNames.has(command), `${profile.id} command ${command} exists in protocol`);
    }
  }
  assert.ok(GESTURE_PROFILES.find((p) => p.id === 'two_hand').hand === 'both');
  assert.ok(GESTURE_PROFILES.find((p) => p.id === 'radial').hand === 'left');
  assert.ok(GESTURE_PROFILES.find((p) => p.id === 'pinch').title.includes('Pinch'));
});

/* ── 4. Live world actions (real SpatialWorld) ───────────────────────────── */

test('Pinch & Drag fires move_resize_window with real 6DoF displacement', () => {
  const world = new SpatialWorld();
  const focus = world.windows.find((win) => win.id === world.focusId);
  assert.ok(focus, 'seeded focused window');
  const before = { x: focus.x, y: focus.y, z: focus.z };
  const record = runGestureOnWorld(world, 'pinch');
  assert.equal(record.ok, true);
  assert.equal(record.gesture, 'pinch');
  assert.equal(record.name, 'move_resize_window');
  const after = world.windows.find((win) => win.id === focus.id);
  assert.ok(after.x > before.x + 0.2, 'moved +X');
  assert.ok(after.z < before.z, 'pulled closer in Z');
  assert.ok(['x', 'y', 'z'].every((key) => Math.abs(after[key] - before[key]) > 0.02));
  assert.ok(world.history.some((entry) => entry.name === 'move_resize_window' && entry.ok));
});

test('Two-Hand Pull & Bend scales and curves the focused panel live', () => {
  const world = new SpatialWorld();
  world.execute('focus_window', { titleMatch: 'youtube' });
  const win = world.windows.find((w) => w.id === world.focusId);
  const beforeW = win.w;
  const beforeCurve = win.curve;
  const record = runGestureOnWorld(world, 'two_hand');
  assert.equal(record.ok, true);
  assert.equal(record.name, 'move_resize_window');
  const after = world.windows.find((w) => w.id === win.id);
  assert.ok(after.w > beforeW * 1.1, 'panel scaled wider');
  assert.ok(after.curve >= 32 && after.curve > beforeCurve, 'panel curved toward IMAX');
  assert.ok(after.curve <= 60);

  // Without any windows, two-hand falls back to arranging the cinema hero layout.
  const empty = new SpatialWorld();
  empty.windows = [];
  empty.focusId = null;
  const fallback = runGestureOnWorld(empty, 'two_hand');
  assert.equal(fallback.ok, true);
  assert.equal(fallback.name, 'arrange_workspace');
});

test('Left Palm-Up Radial Wheel arms hand rays and selects the left palm menu', () => {
  const world = new SpatialWorld();
  world.execute('toggle_hand_rays', { raysVisible: false, palmMenuHand: 'right' });
  const record = runGestureOnWorld(world, 'radial');
  assert.equal(record.ok, true);
  assert.equal(record.name, 'toggle_hand_rays');
  assert.equal(world.hands.raysVisible, true);
  assert.equal(world.hands.palmMenuHand, 'left');
  assert.match(record.message, /palm radial menu/i);
});

test('Quick Wrist Flick parks the focused window into the orbital dock (and can pull it back)', () => {
  const world = new SpatialWorld();
  const focusId = world.focusId;
  const focus = world.windows.find((win) => win.id === focusId);
  assert.equal(focus.parked, false);
  const beforeCount = world.windows.length;
  const record = runGestureOnWorld(world, 'flick');
  assert.equal(record.ok, true);
  assert.equal(record.name, 'park_window');
  assert.equal(world.windows.length, beforeCount, 'window is parked, not destroyed');
  assert.equal(world.windows.find((win) => win.id === focusId).parked, true);
  assert.notEqual(world.focusId, focusId, 'focus advances to the next floating panel');
  assert.match(record.message, /orbital dock/i);

  // Park every remaining window, then a flick pulls one back from the dock.
  world.windows.forEach((win) => {
    win.parked = true;
  });
  world.focusId = null;
  const restore = runGestureOnWorld(world, 'flick');
  assert.equal(restore.ok, true);
  assert.ok(world.windows.some((win) => !win.parked), 'a parked window returns to the workspace');
});

test('Lap Micro-Gestures scrubs the live media timeline through media_control', () => {
  const world = new SpatialWorld();
  const before = world.media.position;
  const record = runGestureOnWorld(world, 'micro');
  assert.equal(record.ok, true);
  assert.equal(record.name, 'media_control');
  assert.equal(world.media.position, Math.min(world.media.duration, before + 15));
  assert.match(record.message, /Seek \+15s/);
});

test('Compute Puck Touchpad cycles the puck touchpad mode through toggle_hand_rays', () => {
  const world = new SpatialWorld();
  assert.equal(world.hands.puckTouchpadMode, 'laser_pointer');
  const first = runGestureOnWorld(world, 'puck');
  assert.equal(first.ok, true);
  assert.equal(first.name, 'toggle_hand_rays');
  assert.equal(world.hands.puckTouchpadMode, 'trackpad');
  const second = runGestureOnWorld(world, 'puck');
  assert.equal(second.ok, true);
  assert.equal(world.hands.puckTouchpadMode, 'scroll_wheel');
  const third = runGestureOnWorld(world, 'puck');
  assert.equal(third.ok, true);
  assert.equal(world.hands.puckTouchpadMode, 'laser_pointer');
  assert.equal(world.hands.raysVisible, true);
});

test('runGestureOnWorld handles missing worlds, unknown gestures and pinned panels gracefully', () => {
  const missing = runGestureOnWorld(null, 'pinch');
  assert.equal(missing.ok, false);
  assert.match(missing.message, /no live spatial world/i);
  const bogus = runGestureOnWorld(new SpatialWorld(), 'does-not-exist');
  assert.equal(bogus.gesture, 'pinch');
  assert.equal(bogus.ok, true);

  // Pinch with zero windows opens a fresh floating app instead of throwing.
  const empty = new SpatialWorld();
  empty.windows = [];
  empty.focusId = null;
  const opened = runGestureOnWorld(empty, 'pinch');
  assert.equal(opened.ok, true);
  assert.equal(opened.name, 'open_app');
  assert.equal(empty.windows.length, 1);
});

/* ── 5. CSS validity & additive-optics design system ─────────────────────── */

function stripCssNoise(css) {
  return css
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/"(?:\\.|[^"\\])*"/g, '""')
    .replace(/'(?:\\.|[^'\\])*'/g, "''");
}

test('gesture-lab.css has balanced braces, parens, comments and valid declarations', () => {
  const css = readCss();
  assert.ok(css.trimStart().startsWith('/*'), 'CSS opens with a header comment');
  const commentsOpen = (css.match(/\/\*/g) || []).length;
  const commentsClose = (css.match(/\*\//g) || []).length;
  assert.equal(commentsOpen, commentsClose, 'comments are balanced');

  const clean = stripCssNoise(css);
  let braces = 0;
  let parens = 0;
  let brackets = 0;
  let minBrace = 0;
  let minParen = 0;
  for (const ch of clean) {
    if (ch === '{') braces += 1;
    else if (ch === '}') braces -= 1;
    else if (ch === '(') parens += 1;
    else if (ch === ')') parens -= 1;
    else if (ch === '[') brackets += 1;
    else if (ch === ']') brackets -= 1;
    if (braces < minBrace) minBrace = braces;
    if (parens < minParen) minParen = parens;
    assert.ok(braces >= 0, 'no stray closing brace');
    assert.ok(parens >= 0, 'no stray closing paren');
    assert.ok(brackets >= 0, 'no stray closing bracket');
  }
  assert.equal(braces, 0, 'all CSS blocks close');
  assert.equal(parens, 0, 'all CSS functions close');
  assert.equal(brackets, 0, 'all CSS attribute selectors close');
  assert.equal(minBrace, 0);
  assert.equal(minParen, 0);

  // Every declaration inside a block must be `property: value;` shaped.
  const blocks = clean.match(/\{[^{}]*\}/g) || [];
  assert.ok(blocks.length > 40, `CSS has substantial rule blocks (${blocks.length})`);
  for (const block of blocks) {
    const body = block.slice(1, -1).trim();
    if (!body) continue;
    for (const declaration of body.split(';')) {
      const trimmed = declaration.trim();
      if (!trimmed) continue;
      assert.match(trimmed, /^[-a-zA-Z_][\w-]*\s*:\s*[^;]+$/, `valid CSS declaration: ${trimmed.slice(0, 60)}`);
      assert.doesNotMatch(trimmed, /\b(undefined|NaN)\b/, `no invalid literal tokens in: ${trimmed.slice(0, 60)}`);
    }
  }

  // No broken local url() references.
  for (const match of css.matchAll(/url\(\s*(['"]?)([^'")]+)\1\s*\)/g)) {
    const ref = match[2].trim();
    if (!ref || ref.startsWith('data:') || ref.startsWith('#') || /^https?:/.test(ref)) continue;
    assert.ok(existsSync(resolve('site/styles', ref.split(/[?#]/)[0])), `url(${ref}) resolves`);
  }
});

test('gesture-lab.css matches tokens.css obsidian additive-optics styling and is responsive', () => {
  const css = readCss();
  const tokens = readFileSync(resolve('site/styles/tokens.css'), 'utf8');

  // Token-driven palette so live theme switching re-skins the lab.
  for (const token of ['--accent', '--accent-rgb', '--accent-2', '--accent-2-rgb', '--void', '--ink', '--line', '--radius-lg', '--font-display', '--font-mono']) {
    assert.ok(tokens.includes(token), `tokens.css defines ${token}`);
    assert.ok(css.includes(`var(${token}`), `gesture-lab.css consumes ${token}`);
  }
  assert.ok(css.includes('--glab-accent: var(--accent'), 'themed accent variable');
  assert.ok(css.includes('--glab-accent2: var(--accent-2'), 'themed cyan variable');
  assert.ok(css.includes('rgba(var(--glab-accent-rgb)'), 'crimson additive glow');
  assert.ok(css.includes('rgba(var(--glab-accent2-rgb)'), 'cyan additive glow');
  assert.ok(css.includes('background-clip: text'), 'gradient display title');
  assert.ok(css.includes('backdrop-filter'), 'spatial glass panel');
  assert.ok(css.includes(':focus-visible'), 'visible keyboard focus styles');
  assert.ok(css.includes('prefers-reduced-motion'), 'reduced motion support');

  // All required component selectors.
  for (const selector of [
    '.glab',
    '.glab-head',
    '.glab-layout',
    '.glab-stage',
    '.glab-canvas',
    '.glab-hud',
    '.glab-panel',
    '.glab-metric',
    '.glab-meter',
    '.glab-run',
    '.glab-result',
    '.glab-cards',
    '.glab-card',
    '.glab-card.is-active',
    '.glab-tag-comfort',
    '.glab-foot',
  ]) {
    assert.ok(css.includes(selector), `gesture-lab.css defines ${selector}`);
  }

  // Responsive breakpoints + fluid sizing.
  assert.ok((css.match(/@media\s*\(max-width:/g) || []).length >= 3, 'at least 3 responsive breakpoints');
  assert.ok(css.includes('clamp('), 'fluid clamp() sizing');
  assert.ok(css.includes('grid-template-columns: repeat(3, minmax(0, 1fr))'), 'desktop 3-column card grid');
  assert.ok(css.includes('grid-template-columns: repeat(2, minmax(0, 1fr))'), 'tablet 2-column card grid');
  assert.ok(css.includes('grid-template-columns: minmax(0, 1fr)'), 'mobile single-column stack');
  assert.ok(css.includes('@keyframes glab-pulse'), 'live tracking pulse keyframes');
  assert.ok(css.includes('overflow: hidden'), 'rounded optical clipping');
});

test('gesture-lab.css selectors line up with the DOM classes emitted by mountGestureLab', () => {
  const js = readFileSync(JS_PATH, 'utf8');
  const css = readCss();
  const classes = new Set();
  for (const match of js.matchAll(/class="([^"]+)"/g)) {
    for (const name of match[1].split(/\s+/)) {
      if (name.startsWith('glab')) classes.add(name);
    }
  }
  for (const match of js.matchAll(/classList\.(?:add|toggle|remove)\('([^']+)'/g)) {
    if (match[1].startsWith('glab')) classes.add(match[1]);
  }
  assert.ok(classes.size >= 20, `markup emits glab classes (${classes.size})`);
  for (const name of classes) {
    assert.ok(css.includes(`.${name}`), `gesture-lab.css styles .${name}`);
  }
});
