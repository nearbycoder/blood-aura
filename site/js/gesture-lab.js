// Blood Aura — Interactive 26-Joint Bare-Hand & Compute Puck Gesture Lab.
// Pure kinematic generator + additive-optics canvas renderer + live world actions.
// Designed for the XREAL Aura split-compute Android XR glasses spec:
//   • 26-joint hand tracking (1 wrist + 5 fingers × 5 phalange joints)
//   • 2 corner world-facing SLAM/hand cameras + 120 Hz tracking
//   • 5-level electrochromic lenses · 70° FOV · 54° × 34° comfort cone
//   • Snapdragon Reality Elite compute puck capacitive touchpad

export const HAND_JOINT_COUNT = 26;
export const HAND_BONE_COUNT = 25;
export const FINGERS = ['thumb', 'index', 'middle', 'ring', 'pinky'];
export const FINGER_SEGMENTS = ['metacarpal', 'proximal', 'middle', 'distal', 'tip'];

export const GESTURE_IDS = ['pinch', 'two_hand', 'radial', 'flick', 'micro', 'puck'];

/* ── 26-joint skeleton topology ──────────────────────────────────────────── */

export const HAND_JOINTS = (() => {
  const list = [{ index: 0, id: 'wrist', finger: 'wrist', segment: 'root' }];
  FINGERS.forEach((finger) => {
    FINGER_SEGMENTS.forEach((segment) => {
      list.push({
        index: list.length,
        id: `${finger}_${segment}`,
        finger,
        segment,
      });
    });
  });
  return Object.freeze(list.map((joint) => Object.freeze(joint)));
})();

const JOINT_INDEX = Object.freeze(
  Object.fromEntries(HAND_JOINTS.map((joint) => [joint.id, joint.index])),
);

export const HAND_BONES = (() => {
  const bones = [];
  for (const finger of FINGERS) {
    bones.push({ from: JOINT_INDEX.wrist, to: JOINT_INDEX[`${finger}_metacarpal`], finger });
    for (let i = 0; i < FINGER_SEGMENTS.length - 1; i += 1) {
      bones.push({
        from: JOINT_INDEX[`${finger}_${FINGER_SEGMENTS[i]}`],
        to: JOINT_INDEX[`${finger}_${FINGER_SEGMENTS[i + 1]}`],
        finger,
      });
    }
  }
  return Object.freeze(bones.map((bone) => Object.freeze(bone)));
})();

export const HAND_TIPS = Object.freeze(
  Object.fromEntries(FINGERS.map((finger) => [finger, JOINT_INDEX[`${finger}_tip`]])),
);

/* ── Kinematic rig (right-hand local space, mirrored for left hand) ──────── */

const WRIST_LOCAL = [0, -0.52];

const FINGER_DEFS = {
  thumb: {
    base: [-0.20, -0.20],
    angle: 2.62,
    lengths: [0.17, 0.15, 0.12, 0.10],
    sign: -1,
    spreadGain: 0.16,
  },
  index: {
    base: [-0.24, 0.06],
    angle: 1.74,
    lengths: [0.24, 0.18, 0.14, 0.10],
    sign: -1,
    spreadGain: 0.14,
  },
  middle: {
    base: [-0.07, 0.12],
    angle: 1.58,
    lengths: [0.26, 0.20, 0.15, 0.11],
    sign: -1,
    spreadGain: 0.03,
  },
  ring: {
    base: [0.10, 0.09],
    angle: 1.40,
    lengths: [0.24, 0.18, 0.14, 0.10],
    sign: 1,
    spreadGain: -0.06,
  },
  pinky: {
    base: [0.25, 0.01],
    angle: 1.20,
    lengths: [0.19, 0.14, 0.11, 0.085],
    sign: 1,
    spreadGain: -0.15,
  },
};

const CURL_WEIGHTS = [0.38, 0.82, 1.18, 1.52];

/* ── Gesture profiles (all 6 interactive profiles) ───────────────────────── */

export const GESTURE_PROFILES = Object.freeze([
  Object.freeze({
    id: 'pinch',
    index: '01',
    title: 'Pinch & Drag',
    tagline: 'Reposition any floating app in 6DoF — no reach required.',
    description: 'Thumb and index pinch the title bar, then drag the floating panel through X, Y and Z inside the comfort cone.',
    comfort: 9.6,
    comfortLabel: 'Excellent · wrist neutral',
    cameraZone: 'Corner SLAM pair · central 54° × 34° comfort cone',
    cameraShort: 'Central cone',
    osAction: 'Grab top bar → drag floating app in 6DoF space',
    command: 'move_resize_window',
    commands: ['move_resize_window'],
    hand: 'right',
    handLabel: 'RIGHT HAND',
    gestureGlyph: 'PINCH · 6DoF',
    speed: 0.24,
    runHint: 'Repositions + resizes the focused panel in 6DoF',
    facts: ['Pinch threshold < 12 mm', 'Grab zone: 12 mm title bar', 'Axes: X / Y / Z + scale'],
  }),
  Object.freeze({
    id: 'two_hand',
    index: '02',
    title: 'Two-Hand Pull & Bend',
    tagline: 'Resize & curve IMAX cinema screens live with both hands.',
    description: 'Pinch opposite screen edges and pull apart to scale width while the panel bends into a 42° cinema arc.',
    comfort: 8.8,
    comfortLabel: 'Low fatigue · two-arm',
    cameraZone: 'Dual corner SLAM · full 70° panoramic FOV',
    cameraShort: 'Full 70° FOV',
    osAction: 'Pinch both screen edges → resize & bend curvature live',
    command: 'move_resize_window',
    commands: ['move_resize_window', 'arrange_workspace'],
    hand: 'both',
    handLabel: 'DUAL HAND · 52 JOINTS',
    gestureGlyph: 'PULL · BEND',
    speed: 0.2,
    runHint: 'Scales + curves the focused panel toward a 42° IMAX arc',
    facts: ['Span: 0.5 m – 3.2 m', 'Curvature: 0° – 60°', 'Both hands tracked at 120 Hz'],
  }),
  Object.freeze({
    id: 'radial',
    index: '03',
    title: 'Left Palm-Up Radial Wheel',
    tagline: 'Bloom an 8-sector command wheel straight from the wrist.',
    description: 'Roll the left palm up and hold: eight luminous sectors bloom from the wrist for modes, dimming, voice and Blood XR worlds.',
    comfort: 9.4,
    comfortLabel: 'Glance-only · wrist neutral',
    cameraZone: 'Left corner SLAM · 18°–42° peripheral arc',
    cameraShort: 'Left peripheral',
    osAction: 'Palm-up hold → bloom 8-sector command wheel from wrist',
    command: 'toggle_hand_rays',
    commands: ['toggle_hand_rays', 'switch_mode'],
    hand: 'left',
    handLabel: 'LEFT HAND',
    gestureGlyph: 'PALM · WHEEL',
    speed: 0.22,
    runHint: 'Arms hand rays and locks the left-hand radial menu',
    facts: ['8 radial sectors', 'Bloom radius: 16 cm', 'Modes · dim · voice · XR'],
  }),
  Object.freeze({
    id: 'flick',
    index: '04',
    title: 'Quick Wrist Flick',
    tagline: 'Park any window to the orbital dock — or dismiss it.',
    description: 'A fast outward wrist snap sweeps the focused panel along an inertial arc into the 360° orbital dock.',
    comfort: 8.6,
    comfortLabel: 'Burst motion · low hold',
    cameraZone: 'Dual corner SLAM · 120 Hz motion capture',
    cameraShort: '120 Hz tracking',
    osAction: 'Flick away → park focused window in orbital dock',
    command: 'close_app',
    commands: ['close_app', 'focus_window'],
    hand: 'right',
    handLabel: 'RIGHT HAND · BURST',
    gestureGlyph: 'FLICK · PARK',
    speed: 0.48,
    runHint: 'Parks the focused window into the orbital dock',
    facts: ['Snap threshold > 0.9 m/s', 'Inertial tail: 180 ms', 'Reversible from dock'],
  }),
  Object.freeze({
    id: 'micro',
    index: '05',
    title: 'Lap Micro-Gestures',
    tagline: 'Zero-fatigue thumb-index / middle / ring taps & thumb-slide scroll.',
    description: 'Hands rest on your lap while shadow tracking reads micro taps and a subtle thumb slide for timeline scrubbing.',
    comfort: 9.8,
    comfortLabel: 'Ultra-low fatigue · resting',
    cameraZone: 'Corner SLAM pair · lap-level shadow tracking',
    cameraShort: 'Lap cone',
    osAction: 'Index / middle / ring tap → confirm · thumb-slide → scroll',
    command: 'media_control',
    commands: ['media_control'],
    hand: 'right',
    handLabel: 'RIGHT HAND · RESTING',
    gestureGlyph: 'LAP · MICRO',
    speed: 0.3,
    runHint: 'Scrubs the active media timeline forward 15 seconds',
    facts: ['Tap latency < 40 ms', '3-finger discretes', 'Zero arm elevation'],
  }),
  Object.freeze({
    id: 'puck',
    index: '06',
    title: 'Compute Puck Touchpad',
    tagline: 'Precision laser cursor, 120 Hz scroll and 3-finger room swipes.',
    description: 'Hands stay at your sides: the Snapdragon Reality Elite puck projects a laser cursor, buttery 120 Hz scroll and room swipes.',
    comfort: 9.2,
    comfortLabel: 'Hands-at-sides · zero arm load',
    cameraZone: 'Corner SLAM + Puck IMU · 360° room aware',
    cameraShort: 'Puck + room',
    osAction: 'Puck laser cursor → click · touchpad scroll → 120 Hz · 3-finger room swipe',
    command: 'toggle_hand_rays',
    commands: ['toggle_hand_rays'],
    hand: 'right',
    handLabel: 'RIGHT HAND + PUCK',
    gestureGlyph: 'PUCK · TOUCH',
    speed: 0.26,
    runHint: 'Cycles the puck touchpad: laser → trackpad → scroll wheel',
    facts: ['Laser precision 0.1°', '120 Hz scroll surface', '3-finger room swipe'],
  }),
]);

export const GESTURE_BY_ID = Object.freeze(
  Object.fromEntries(GESTURE_PROFILES.map((profile) => [profile.id, profile])),
);

const clamp = (value, min, max) => Math.min(max, Math.max(min, value));
const lerp = (a, b, t) => a + (b - a) * t;
const TAU = Math.PI * 2;

/* ── Pose definitions per gesture ────────────────────────────────────────── */

function buildPose(gestureId, phase) {
  const cycle = ((Number.isFinite(phase) ? phase : 0) % 1 + 1) % 1;
  const t = cycle * TAU;
  const pose = {
    curls: { thumb: 0.1, index: 0.1, middle: 0.1, ring: 0.1, pinky: 0.1 },
    spread: 0.2,
    thumbAim: null,
    thumbGap: 0.08,
    thumbBow: 0.06,
    wristRot: 0,
    wristX: 0,
    wristY: 0,
    meta: {},
  };

  switch (gestureId) {
    case 'two_hand': {
      const pull = 0.5 - 0.5 * Math.cos(t);
      const grip = 1.72 + 0.12 * Math.sin(t * 2);
      pose.curls = { thumb: 0.4, index: grip, middle: 1.38, ring: 1.5, pinky: 1.6 };
      pose.spread = 0.16;
      pose.thumbAim = 'index';
      pose.thumbGap = 0.025;
      pose.thumbBow = 0.07;
      pose.wristRot = 0.06 * Math.sin(t);
      pose.wristY = 0.025 * Math.sin(t * 2);
      pose.meta = { pull, curveDeg: 18 + 24 * pull, spanMeters: 1.9 + 1.1 * pull };
      break;
    }
    case 'radial': {
      const bloom = 0.5 - 0.5 * Math.cos(t);
      pose.curls = { thumb: 0.04, index: 0.05, middle: 0.04, ring: 0.06, pinky: 0.08 };
      pose.spread = 0.82 + 0.16 * bloom;
      pose.wristRot = 0.08 + 0.12 * Math.sin(t);
      pose.wristX = 0.04 * Math.sin(t);
      pose.wristY = 0.025 * Math.cos(t * 2);
      pose.meta = {
        bloom: 0.86 + 0.14 * Math.sin(t * 2),
        sector: Math.floor(cycle * 8 + 0.001) % 8,
        sectors: ['MODES', 'DIM', 'VOICE', 'XR', 'APPS', 'MEDIA', 'GAME', 'CAPTURE'],
      };
      break;
    }
    case 'flick': {
      const flick = Math.tanh(3.4 * Math.sin(t));
      const wave = Math.max(0, flick);
      pose.curls = {
        thumb: 0.42 + 0.14 * wave,
        index: 0.48 + 0.24 * wave,
        middle: 0.54 + 0.2 * Math.sin(t - 0.4) * 0.5 + 0.12 * wave,
        ring: 0.6 + 0.18 * Math.max(0, Math.sin(t - 0.8)) * 0.5 + 0.08 * wave,
        pinky: 0.66 + 0.16 * Math.max(0, Math.sin(t - 1.2)) * 0.5 + 0.05 * wave,
      };
      pose.spread = 0.34 + 0.18 * wave;
      pose.thumbAim = null;
      pose.wristRot = -0.52 * flick;
      pose.wristX = 0.33 * flick;
      pose.wristY = 0.05 * Math.sin(t * 2);
      pose.meta = { flick, trail: flick, dockPull: 0.5 + 0.5 * flick };
      break;
    }
    case 'micro': {
      const beats = cycle * 3;
      const beatIndex = Math.floor(beats) % 3;
      const local = beats - Math.floor(beats);
      const tapFinger = ['index', 'middle', 'ring'][beatIndex];
      const contact = Math.pow(Math.sin(Math.PI * local), 2);
      const baseCurl = 1.58;
      pose.curls = {
        thumb: 1.1,
        index: baseCurl + (tapFinger === 'index' ? 0.42 * contact : 0),
        middle: baseCurl + (tapFinger === 'middle' ? 0.42 * contact : 0),
        ring: baseCurl + (tapFinger === 'ring' ? 0.42 * contact : 0),
        pinky: 1.72 + 0.04 * Math.sin(t),
      };
      pose.spread = 0.1;
      pose.thumbAim = tapFinger;
      pose.thumbGap = 0.038 + 0.17 * (1 - contact);
      pose.thumbBow = 0.055;
      pose.wristRot = -0.08 + 0.025 * Math.sin(t);
      pose.wristX = 0.025 * Math.sin(t);
      pose.wristY = -0.06 + 0.012 * Math.sin(t * 2);
      pose.meta = {
        tapFinger,
        tapContact: contact,
        tapLocal: local,
        tapBeat: beatIndex,
        scrollPulse: 0.5 + 0.5 * Math.sin(t * 2),
      };
      break;
    }
    case 'puck': {
      const swipe = (cycle * 3) % 1;
      pose.curls = {
        thumb: 1.42,
        index: 0.26 + 0.06 * Math.sin(t),
        middle: 1.62 + 0.05 * Math.sin(t * 2),
        ring: 1.78,
        pinky: 1.88,
      };
      pose.spread = 0.28;
      pose.thumbAim = null;
      pose.wristRot = 0.05 * Math.sin(t);
      pose.wristX = 0.12 * Math.sin(t);
      pose.wristY = 0.045 * Math.cos(t * 2);
      pose.meta = {
        cursorX: 0.78 * Math.sin(t),
        cursorY: 0.62 * Math.cos(t * 2),
        scrollStep: cycle * 12,
        swipe,
        swipeActive: swipe > 0.12 && swipe < 0.82,
      };
      break;
    }
    case 'pinch':
    default: {
      const sway = Math.sin(t);
      const lift = Math.sin(t * 2);
      pose.curls = {
        thumb: 0.5,
        index: 2.02 + 0.06 * Math.sin(t * 2),
        middle: 1.42,
        ring: 1.56,
        pinky: 1.68,
      };
      pose.spread = 0.14;
      pose.thumbAim = 'index';
      pose.thumbGap = 0.012;
      pose.thumbBow = 0.065;
      pose.wristRot = -0.06 + 0.08 * sway;
      pose.wristX = 0.11 * sway;
      pose.wristY = 0.045 * lift;
      pose.meta = {
        dragX: 0.95 * sway,
        dragY: 0.45 * lift,
        dragZ: 0.5 + 0.5 * Math.cos(t),
        pinching: true,
      };
      break;
    }
  }

  return { cycle, pose };
}

/* ── Pure 26-joint forward kinematics ────────────────────────────────────── */

function chainFinger(finger, pose) {
  const def = FINGER_DEFS[finger];
  const curl = clamp(pose.curls[finger] ?? 0, 0, 2.6);
  const spread = pose.spread ?? 0;
  const points = [[def.base[0], def.base[1], 0]];
  let x = def.base[0];
  let y = def.base[1];
  let depth = 0;
  const spreadOffset = finger === 'thumb' ? def.spreadGain * spread * 1.25 : def.spreadGain * spread;
  for (let i = 0; i < def.lengths.length; i += 1) {
    const angle = def.angle + spreadOffset + def.sign * curl * CURL_WEIGHTS[i];
    const len = def.lengths[i];
    x += Math.cos(angle) * len;
    y += Math.sin(angle) * len;
    depth += Math.sin(clamp(curl * CURL_WEIGHTS[i], 0, Math.PI / 2)) * len * 0.35;
    points.push([x, y, depth]);
  }
  return points;
}

function aimThumb(pose, target, bowSign = -1) {
  const base = FINGER_DEFS.thumb.base;
  const maxReach = FINGER_DEFS.thumb.lengths.reduce((sum, len) => sum + len, 0);
  let dx = target[0] - base[0];
  let dy = target[1] - base[1];
  let dist = Math.hypot(dx, dy) || 1e-6;
  const gap = Math.max(0, pose.thumbGap ?? 0);
  const reach = Math.max(0.08, Math.min(dist - gap, maxReach * 0.985));
  const ux = dx / dist;
  const uy = dy / dist;
  const endX = base[0] + ux * reach;
  const endY = base[1] + uy * reach;
  // Quadratic bow so the thumb arc reads anatomically instead of as a ruler line.
  const nx = -uy * bowSign;
  const ny = ux * bowSign;
  const bow = (pose.thumbBow ?? 0.06) * Math.min(1, reach / 0.35);
  const ctrlX = (base[0] + endX) / 2 + nx * bow;
  const ctrlY = (base[1] + endY) / 2 + ny * bow;
  const points = [[base[0], base[1], 0]];
  const params = [0.28, 0.54, 0.79, 1];
  for (let i = 0; i < params.length; i += 1) {
    const p = params[i];
    const inv = 1 - p;
    const x = inv * inv * base[0] + 2 * inv * p * ctrlX + p * p * endX;
    const y = inv * inv * base[1] + 2 * inv * p * ctrlY + p * p * endY;
    points.push([x, y, p * 0.16 + i * 0.02]);
  }
  return points;
}

/**
 * Generates a fully articulated 26-joint hand skeleton for a gesture.
 * Pure function: deterministic for a given phase, safe for Node tests.
 * @param {string} gestureId one of pinch | two_hand | radial | flick | micro | puck
 * @param {number} [phase=0] cycle phase in [0, 1)
 * @param {{hand?: 'left'|'right', offsetX?: number, offsetY?: number, rotationOffset?: number}} [options]
 */
export function generateHandSkeleton(gestureId = 'pinch', phase = 0, options = {}) {
  const id = GESTURE_BY_ID[gestureId] ? gestureId : 'pinch';
  const { cycle, pose } = buildPose(id, phase);
  const hand = options.hand === 'left' ? 'left' : 'right';
  const mirror = hand === 'left' ? -1 : 1;

  const local = {};
  for (const finger of FINGERS) {
    if (finger === 'thumb') continue;
    local[finger] = chainFinger(finger, pose);
  }
  if (pose.thumbAim && local[pose.thumbAim]) {
    const target = local[pose.thumbAim][local[pose.thumbAim].length - 1];
    // Right-hand thumb bows out to the left, left-hand mirrors the bow.
    local.thumb = aimThumb(pose, target, hand === 'left' ? 1 : -1);
  } else {
    local.thumb = chainFinger('thumb', pose);
  }

  const rot = (pose.wristRot ?? 0) + (options.rotationOffset ?? 0);
  // Mirroring X flips the rotation sense so the left hand is a true sagittal mirror.
  const effectiveRot = rot * mirror;
  const cos = Math.cos(effectiveRot);
  const sin = Math.sin(effectiveRot);
  const tx = pose.wristX * mirror + (options.offsetX ?? 0);
  const ty = pose.wristY + (options.offsetY ?? 0);
  const pivotY = WRIST_LOCAL[1];

  // Rotate the hand around the wrist so the root joint tracks hand translation 1:1.
  const transform = (lx, ly) => {
    const mx = lx * mirror;
    const dy = ly - pivotY;
    const rx = mx * cos - dy * sin;
    const ry = pivotY + mx * sin + dy * cos;
    return [rx + tx, ry + ty];
  };

  const joints = new Array(HAND_JOINT_COUNT);
  const wristPos = [WRIST_LOCAL[0], WRIST_LOCAL[1], 0];
  const [wx, wy] = transform(wristPos[0], wristPos[1]);
  joints[0] = {
    index: 0,
    id: 'wrist',
    finger: 'wrist',
    segment: 'root',
    x: wx,
    y: wy,
    z: 0,
    curl: 0,
    isTip: false,
  };

  for (const finger of FINGERS) {
    const points = local[finger];
    for (let i = 0; i < points.length; i += 1) {
      const index = 1 + FINGERS.indexOf(finger) * 5 + i;
      const meta = HAND_JOINTS[index];
      const [jx, jy] = transform(points[i][0], points[i][1]);
      joints[index] = {
        index,
        id: meta.id,
        finger,
        segment: meta.segment,
        x: jx,
        y: jy,
        z: points[i][2] ?? 0,
        curl: pose.curls[finger] ?? 0,
        isTip: i === points.length - 1,
      };
    }
  }

  return {
    gesture: id,
    hand,
    phase: cycle,
    jointCount: HAND_JOINT_COUNT,
    boneCount: HAND_BONE_COUNT,
    joints,
    bones: HAND_BONES,
    tips: HAND_TIPS,
    wristRot: rot,
    spread: pose.spread,
    pinchGap: pose.thumbGap,
    meta: { ...pose.meta, gesture: id },
  };
}

/**
 * Generates both 26-joint hands (52 joints) for two-hand gestures.
 */
export function generateTwoHandSkeleton(gestureId = 'two_hand', phase = 0) {
  const id = GESTURE_BY_ID[gestureId] ? gestureId : 'two_hand';
  const { cycle, pose } = buildPose(id, phase);
  const pull = pose.meta.pull ?? 0.5;
  const gap = 0.56 + 0.24 * pull;
  const bob = 0.03 * Math.sin(cycle * TAU * 2);
  const left = generateHandSkeleton(id, phase, {
    hand: 'left',
    offsetX: -gap,
    offsetY: bob * 0.6,
    rotationOffset: 0.05 * Math.sin(cycle * TAU),
  });
  const right = generateHandSkeleton(id, phase, {
    hand: 'right',
    offsetX: gap,
    offsetY: -bob * 0.6,
    rotationOffset: -0.05 * Math.sin(cycle * TAU),
  });
  return {
    gesture: id,
    phase: cycle,
    hands: [left, right],
    jointCount: HAND_JOINT_COUNT * 2,
    boneCount: HAND_BONE_COUNT * 2,
    meta: { ...pose.meta, gap },
  };
}

/* ── Live world actions ──────────────────────────────────────────────────── */

function focusedWindow(world) {
  if (!world || !Array.isArray(world.windows)) return null;
  const focused = world.windows.find((win) => win.id === world.focusId);
  if (focused && !focused.parked) return focused;
  return world.windows.find((win) => !win.parked) || null;
}

function executeSafe(world, name, args, source = 'gesture') {
  if (!world || typeof world.execute !== 'function') {
    return { ok: false, name, message: 'No live spatial world is connected to the gesture lab.', result: null };
  }
  const record = world.execute(name, args, { source });
  return record || { ok: false, name, message: `${name} returned no result.`, result: null };
}

/**
 * Fires the real protocol action for a gesture against the live SpatialWorld.
 * Returns a normalized `{ ok, name, message, result, gesture }` record.
 */
export function runGestureOnWorld(world, gestureId, options = {}) {
  const id = GESTURE_BY_ID[gestureId] ? gestureId : 'pinch';
  const meta = { source: options.source || 'gesture' };
  let record;

  switch (id) {
    case 'two_hand': {
      const win = focusedWindow(world);
      if (!win) {
        record = executeSafe(world, 'arrange_workspace', { layout: 'cinema_hero', curvatureDeg: 42 }, meta.source);
      } else {
        const targetWidth = clamp((win.w || 1.6) * 1.18, 0.6, 3.6);
        const scale = clamp(targetWidth / (win.w || 1), 0.4, 3.0);
        const curveDeg = clamp(Math.max(32, (win.curve || 18) + 16), 0, 60);
        record = executeSafe(
          world,
          'move_resize_window',
          { windowId: win.id, scale, curveDeg, z: clamp((win.z || 2.1) - 0.08, 0.9, 5) },
          meta.source,
        );
      }
      break;
    }
    case 'radial': {
      record = executeSafe(
        world,
        'toggle_hand_rays',
        { raysVisible: true, palmMenuHand: 'left', puckTouchpadMode: world?.hands?.puckTouchpadMode || 'laser_pointer' },
        meta.source,
      );
      break;
    }
    case 'flick': {
      const win = focusedWindow(world);
      if (win && typeof world.parkWindow === 'function') {
        const parked = world.parkWindow(win.id);
        record = {
          ok: Boolean(parked),
          name: 'park_window',
          message: parked
            ? `Parked ${win.title} into the orbital dock · ${(world.windows || []).filter((w) => w.parked).length} panel(s) parked in the 360° ring.`
            : 'Could not park the focused window.',
          result: { windowId: win.id, parked: Boolean(parked) },
        };
      } else if (world && Array.isArray(world.windows)) {
        const parked = world.windows.find((w) => w.parked);
        if (parked && typeof world.unparkWindow === 'function') {
          world.unparkWindow(parked.id);
          record = {
            ok: true,
            name: 'park_window',
            message: `Pulled ${parked.title} back from the orbital dock into the workspace.`,
            result: { windowId: parked.id, parked: false },
          };
        } else {
          record = executeSafe(world, 'open_app', { target: 'plex', slot: 'center', kind: 'media_player' }, meta.source);
        }
      } else {
        record = executeSafe(world, 'close_app', {}, meta.source);
      }
      break;
    }
    case 'micro': {
      const media = world?.media || {};
      const position = Number.isFinite(media.position) ? media.position : 0;
      const duration = Number.isFinite(media.duration) ? media.duration : 240;
      const seconds = position >= duration - 1 ? 15 : 15;
      record = executeSafe(world, 'media_control', { action: 'seek_forward', seconds }, meta.source);
      break;
    }
    case 'puck': {
      const modes = ['laser_pointer', 'trackpad', 'scroll_wheel'];
      const current = world?.hands?.puckTouchpadMode || 'laser_pointer';
      const next = modes[(modes.indexOf(current) + 1) % modes.length] || 'laser_pointer';
      record = executeSafe(
        world,
        'toggle_hand_rays',
        { raysVisible: true, puckTouchpadMode: next },
        meta.source,
      );
      break;
    }
    case 'pinch':
    default: {
      const win = focusedWindow(world);
      if (!win) {
        record = executeSafe(world, 'open_app', { target: 'blood hunt', slot: 'center' }, meta.source);
      } else {
        const x = clamp((win.x || 0) + 0.42, -6, 6);
        const y = clamp((win.y || 0) + 0.12, -3, 3);
        const z = clamp((win.z || 2.1) - 0.2, 0.9, 5);
        record = executeSafe(world, 'move_resize_window', { windowId: win.id, x, y, z }, meta.source);
      }
      break;
    }
  }

  return {
    ok: Boolean(record?.ok),
    name: record?.name || id,
    gesture: id,
    message: record?.message || `${GESTURE_BY_ID[id].title} fired.`,
    result: record?.result ?? null,
  };
}

/* ── Canvas palette helpers ──────────────────────────────────────────────── */

const FALLBACK_PALETTE = {
  void: '#05050a',
  ink: '#f8f6fb',
  accent: '#ff2e58',
  accentHot: '#ff8aa3',
  accent2: '#38bdf8',
  accent2Soft: '#8bdcff',
  gold: '#f5c451',
  violet: '#a78bfa',
  mint: '#2dffb3',
};

function readPalette(element) {
  if (typeof getComputedStyle !== 'function') return FALLBACK_PALETTE;
  let style;
  try {
    style = getComputedStyle(element);
  } catch {
    return FALLBACK_PALETTE;
  }
  const pick = (name, fallback) => (style.getPropertyValue(name) || '').trim() || fallback;
  return {
    void: pick('--void', FALLBACK_PALETTE.void),
    ink: pick('--ink', FALLBACK_PALETTE.ink),
    accent: pick('--accent', FALLBACK_PALETTE.accent),
    accentHot: pick('--accent-hot', FALLBACK_PALETTE.accentHot),
    accent2: pick('--accent-2', FALLBACK_PALETTE.accent2),
    accent2Soft: pick('--accent-2-soft', FALLBACK_PALETTE.accent2Soft),
    gold: pick('--gold', FALLBACK_PALETTE.gold),
    violet: pick('--violet', FALLBACK_PALETTE.violet),
    mint: pick('--mint', FALLBACK_PALETTE.mint),
  };
}

function parseColor(color) {
  const raw = String(color || '').trim();
  if (/^#[0-9a-f]{6}$/i.test(raw)) {
    return [parseInt(raw.slice(1, 3), 16), parseInt(raw.slice(3, 5), 16), parseInt(raw.slice(5, 7), 16)];
  }
  if (/^#[0-9a-f]{3}$/i.test(raw)) {
    return [parseInt(raw[1] + raw[1], 16), parseInt(raw[2] + raw[2], 16), parseInt(raw[3] + raw[3], 16)];
  }
  const match = raw.match(/^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)/i);
  if (match) return [Number(match[1]), Number(match[2]), Number(match[3])];
  return [255, 255, 255];
}

function rgba(color, alpha = 1) {
  const [r, g, b] = parseColor(color);
  return `rgba(${Math.round(r)}, ${Math.round(g)}, ${Math.round(b)}, ${clamp(alpha, 0, 1)})`;
}

function fingerColor(finger, palette) {
  if (finger === 'thumb' || finger === 'index') return palette.accent;
  if (finger === 'middle' || finger === 'ring') return palette.accent2;
  return palette.violet;
}

/* ── Low-level canvas primitives ─────────────────────────────────────────── */

function roundRectPath(ctx, x, y, w, h, r) {
  const radius = Math.max(0, Math.min(r, w / 2, h / 2));
  ctx.beginPath();
  ctx.moveTo(x + radius, y);
  ctx.lineTo(x + w - radius, y);
  ctx.quadraticCurveTo(x + w, y, x + w, y + radius);
  ctx.lineTo(x + w, y + h - radius);
  ctx.quadraticCurveTo(x + w, y + h, x + w - radius, y + h);
  ctx.lineTo(x + radius, y + h);
  ctx.quadraticCurveTo(x, y + h, x, y + h - radius);
  ctx.lineTo(x, y + radius);
  ctx.quadraticCurveTo(x, y, x + radius, y);
  ctx.closePath();
}

function monoText(ctx, text, x, y, options = {}) {
  const {
    color = '#f8f6fb',
    size = 10,
    weight = 600,
    align = 'left',
    baseline = 'alphabetic',
    alpha = 0.85,
  } = options;
  ctx.save();
  ctx.font = `${weight} ${size}px "JetBrains Mono", ui-monospace, SFMono-Regular, Menlo, monospace`;
  ctx.fillStyle = rgba(color, alpha);
  ctx.textAlign = align;
  ctx.textBaseline = baseline;
  ctx.fillText(text, x, y);
  ctx.restore();
}

function strokeGlow(ctx, color, width, alpha, blur = 12) {
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = rgba(color, alpha);
  ctx.lineWidth = width;
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  ctx.shadowColor = rgba(color, Math.min(1, alpha + 0.2));
  ctx.shadowBlur = blur;
  ctx.stroke();
  ctx.restore();
}

/* ── Backdrop: obsidian optical void + lattice + particles ───────────────── */

function drawBackdrop(ctx, w, h, cycle, palette) {
  ctx.fillStyle = palette.void;
  ctx.fillRect(0, 0, w, h);

  // Additive light pools (the optics add light, never drop shadows).
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const spotA = ctx.createRadialGradient(w * 0.24, h * 0.18, 0, w * 0.24, h * 0.18, Math.max(w, h) * 0.62);
  spotA.addColorStop(0, rgba(palette.accent, 0.13));
  spotA.addColorStop(0.45, rgba(palette.accent, 0.035));
  spotA.addColorStop(1, rgba(palette.accent, 0));
  ctx.fillStyle = spotA;
  ctx.fillRect(0, 0, w, h);

  const spotB = ctx.createRadialGradient(w * 0.82, h * 0.26, 0, w * 0.82, h * 0.26, Math.max(w, h) * 0.58);
  spotB.addColorStop(0, rgba(palette.accent2, 0.12));
  spotB.addColorStop(0.5, rgba(palette.accent2, 0.03));
  spotB.addColorStop(1, rgba(palette.accent2, 0));
  ctx.fillStyle = spotB;
  ctx.fillRect(0, 0, w, h);
  ctx.restore();

  // Perspective floor lattice.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.lineWidth = 1;
  const horizon = h * 0.7;
  for (let i = 0; i < 6; i += 1) {
    const p = i / 5;
    const y = horizon + (h - horizon) * p * p;
    ctx.strokeStyle = rgba(palette.accent2, 0.07 * (1 - p * 0.4));
    ctx.beginPath();
    ctx.moveTo(0, y);
    ctx.lineTo(w, y);
    ctx.stroke();
  }
  for (let i = -6; i <= 6; i += 1) {
    const xBottom = w / 2 + i * w * 0.17;
    ctx.strokeStyle = rgba(palette.accent2, 0.05);
    ctx.beginPath();
    ctx.moveTo(w / 2 + i * w * 0.035, horizon);
    ctx.lineTo(xBottom, h);
    ctx.stroke();
  }
  // Center crosshair + arc rings behind the hand.
  const cx = w * 0.5;
  const cy = h * 0.54;
  const baseR = Math.min(w, h) * 0.27;
  ctx.strokeStyle = rgba(palette.accent, 0.08);
  ctx.setLineDash([3, 9]);
  for (let ring = 1; ring <= 3; ring += 1) {
    ctx.beginPath();
    ctx.arc(cx, cy, baseR * (0.55 + ring * 0.36), 0, TAU);
    ctx.stroke();
  }
  ctx.setLineDash([]);
  ctx.strokeStyle = rgba(palette.accent2, 0.1);
  ctx.beginPath();
  ctx.moveTo(cx - 16, cy);
  ctx.lineTo(cx + 16, cy);
  ctx.moveTo(cx, cy - 16);
  ctx.lineTo(cx, cy + 16);
  ctx.stroke();
  ctx.restore();

  // Floating optical dust — 26 sparkles seeded for the 26 joints.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  for (let i = 0; i < 26; i += 1) {
    const seed = i * 137.508;
    const px = ((Math.sin(seed) * 0.5 + 0.5) * w + Math.sin(cycle * TAU + i) * 8) % w;
    const py = ((Math.cos(seed * 1.31) * 0.5 + 0.5) * h + Math.cos(cycle * TAU + i * 0.7) * 6 + h) % h;
    const twinkle = 0.18 + 0.3 * (0.5 + 0.5 * Math.sin(cycle * TAU * 2 + i * 1.7));
    const color = i % 3 === 0 ? palette.accent2 : i % 3 === 1 ? palette.accent : palette.gold;
    ctx.fillStyle = rgba(color, twinkle);
    const r = i % 5 === 0 ? 1.7 : 1;
    ctx.beginPath();
    ctx.arc(px, py, r, 0, TAU);
    ctx.fill();
  }
  ctx.restore();
}

/* ── 26-joint wireframe renderer ─────────────────────────────────────────── */

const FINGER_JOINT_CHAIN = FINGERS.map((finger) => [
  JOINT_INDEX.wrist,
  JOINT_INDEX[`${finger}_metacarpal`],
  JOINT_INDEX[`${finger}_proximal`],
  JOINT_INDEX[`${finger}_middle`],
  JOINT_INDEX[`${finger}_distal`],
  JOINT_INDEX[`${finger}_tip`],
]);

function drawSkeleton(ctx, skeleton, layout, palette, options = {}) {
  const { cx, cy, scale } = layout;
  const alpha = options.alpha ?? 1;
  const points = skeleton.joints.map((joint) => ({
    x: cx + joint.x * scale,
    y: cy - joint.y * scale,
    z: joint.z,
  }));

  ctx.save();
  ctx.globalCompositeOperation = 'lighter';

  FINGERS.forEach((finger, fingerIndex) => {
    const color = fingerColor(finger, palette);
    const chain = FINGER_JOINT_CHAIN[fingerIndex].map((index) => points[index]);
    const tracePath = () => {
      ctx.beginPath();
      ctx.moveTo(chain[0].x, chain[0].y);
      for (let i = 1; i < chain.length; i += 1) {
        if (i === 1) {
          // Metacarpal strut reads as a crisp arch from the wrist.
          ctx.lineTo(chain[i].x, chain[i].y);
        } else {
          ctx.lineTo(chain[i].x, chain[i].y);
        }
      }
    };

    tracePath();
    strokeGlow(ctx, color, 9, 0.14 * alpha, 16);
    tracePath();
    strokeGlow(ctx, color, 2.1, 0.92 * alpha, 7);
    tracePath();
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    ctx.strokeStyle = rgba(palette.ink, 0.5 * alpha);
    ctx.lineWidth = 0.8;
    ctx.stroke();
    ctx.restore();

    // Phalange midpoint ticks.
    for (let i = 2; i < chain.length; i += 1) {
      const a = chain[i - 1];
      const b = chain[i];
      const mx = (a.x + b.x) / 2;
      const my = (a.y + b.y) / 2;
      ctx.fillStyle = rgba(color, 0.5 * alpha);
      ctx.beginPath();
      ctx.arc(mx, my, 1.15, 0, TAU);
      ctx.fill();
    }
  });

  // Joint nodes — luminous rings with hot additive cores.
  for (const joint of skeleton.joints) {
    const p = points[joint.index];
    const color = joint.finger === 'wrist' ? palette.accent2 : fingerColor(joint.finger, palette);
    const pulse = 0.5 + 0.5 * Math.sin(skeleton.phase * TAU * 2 + joint.index * 0.7);
    const radius = joint.isTip ? 4.3 : joint.index === 0 ? 5.2 : 3.1;
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    // Halo
    ctx.fillStyle = rgba(color, (joint.isTip ? 0.2 : 0.11) * alpha * (0.75 + 0.35 * pulse));
    ctx.beginPath();
    ctx.arc(p.x, p.y, radius * 2.6, 0, TAU);
    ctx.fill();
    // Core
    ctx.fillStyle = rgba(joint.isTip ? palette.ink : color, (joint.isTip ? 0.92 : 0.8) * alpha);
    ctx.shadowColor = rgba(color, 0.9);
    ctx.shadowBlur = joint.isTip ? 14 : 7;
    ctx.beginPath();
    ctx.arc(p.x, p.y, joint.isTip ? radius * 0.55 : radius * 0.48, 0, TAU);
    ctx.fill();
    ctx.shadowBlur = 0;
    // Ring
    ctx.strokeStyle = rgba(color, 0.9 * alpha);
    ctx.lineWidth = joint.isTip ? 1.5 : 1.1;
    ctx.beginPath();
    ctx.arc(p.x, p.y, radius + (joint.isTip ? pulse * 1.6 : 0), 0, TAU);
    ctx.stroke();
    if (joint.index === 0) {
      // Wrist diamond locator.
      ctx.translate(p.x, p.y);
      ctx.rotate(Math.PI / 4);
      ctx.strokeStyle = rgba(palette.accent2, 0.75 * alpha);
      ctx.lineWidth = 1.2;
      ctx.strokeRect(-7, -7, 14, 14);
    }
    ctx.restore();
  }

  // Metacarpal palm arc.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = rgba(palette.accent2, 0.22 * alpha);
  ctx.lineWidth = 1;
  ctx.setLineDash([4, 5]);
  ctx.beginPath();
  const mcp = FINGERS.slice(1).map((finger) => points[JOINT_INDEX[`${finger}_metacarpal`]]);
  ctx.moveTo(mcp[0].x, mcp[0].y);
  for (let i = 1; i < mcp.length; i += 1) ctx.lineTo(mcp[i].x, mcp[i].y);
  ctx.stroke();
  ctx.restore();

  ctx.restore();

  return {
    points,
    point: (index) => points[index],
    tip: (finger) => points[HAND_TIPS[finger]],
    joint: (id) => points[JOINT_INDEX[id]],
  };
}

/* ── Gesture scenes ──────────────────────────────────────────────────────── */

function drawPinchScene(ctx, w, h, cycle, palette) {
  const skel = generateHandSkeleton('pinch', cycle, { hand: 'right' });
  const layout = { cx: w * 0.4, cy: h * 0.58, scale: Math.min(h * 0.43, w * 0.3) };

  // Floating app panel in 6DoF space.
  const pw = Math.min(w * 0.36, 270);
  const ph = pw * 0.62;
  const px = clamp(w * 0.63 + skel.meta.dragX * w * 0.035, w * 0.46, w - pw - 18);
  const py = clamp(h * 0.2 + skel.meta.dragY * h * 0.055, 44, h - ph - 84);
  const handleX = px + 16;
  const handleY = py + 16;

  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const panelGrad = ctx.createLinearGradient(px, py, px + pw, py + ph);
  panelGrad.addColorStop(0, rgba(palette.accent, 0.14));
  panelGrad.addColorStop(0.55, rgba(palette.accent2, 0.07));
  panelGrad.addColorStop(1, rgba(palette.violet, 0.1));
  roundRectPath(ctx, px, py, pw, ph, 14);
  ctx.fillStyle = panelGrad;
  ctx.fill();
  ctx.strokeStyle = rgba(palette.accent, 0.72);
  ctx.lineWidth = 1.4;
  ctx.shadowColor = rgba(palette.accent, 0.55);
  ctx.shadowBlur = 16;
  ctx.stroke();
  ctx.shadowBlur = 0;
  // Header rule + dots
  ctx.strokeStyle = rgba(palette.ink, 0.16);
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.moveTo(px + 10, py + 32);
  ctx.lineTo(px + pw - 10, py + 32);
  ctx.stroke();
  [0, 1, 2].forEach((i) => {
    ctx.fillStyle = rgba([palette.accent, palette.gold, palette.accent2][i], 0.75);
    ctx.beginPath();
    ctx.arc(px + pw - 18 - i * 12, py + 18, 2.6, 0, TAU);
    ctx.fill();
  });
  // App content skeleton lines
  roundRectPath(ctx, px + 14, py + 44, pw * 0.38, ph * 0.42, 8);
  ctx.fillStyle = rgba(palette.accent2, 0.1);
  ctx.fill();
  ctx.strokeStyle = rgba(palette.accent2, 0.35);
  ctx.stroke();
  for (let i = 0; i < 3; i += 1) {
    const lineW = pw * (0.34 - i * 0.06);
    ctx.fillStyle = rgba(palette.ink, 0.16 - i * 0.03);
    roundRectPath(ctx, px + pw * 0.52, py + 48 + i * 16, lineW, 5, 2.5);
    ctx.fill();
  }
  ctx.restore();

  monoText(ctx, 'FLOATING APP · 6DoF', px + 14, py + 22, { color: palette.ink, size: 9.5, alpha: 0.82 });
  monoText(
    ctx,
    `X ${skel.meta.dragX >= 0 ? '+' : ''}${skel.meta.dragX.toFixed(2)}  Y ${skel.meta.dragY >= 0 ? '+' : ''}${skel.meta.dragY.toFixed(2)}  Z ${(2.15 - skel.meta.dragZ * 0.5).toFixed(2)}m`,
    px + 12,
    py + ph + 18,
    { color: palette.accent2, size: 9.5, alpha: 0.9 },
  );

  // 6DoF gizmo at the corner handle.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.lineWidth = 1.6;
  ctx.strokeStyle = rgba(palette.accent, 0.9);
  ctx.beginPath();
  ctx.moveTo(handleX, handleY);
  ctx.lineTo(handleX + 34, handleY);
  ctx.stroke();
  ctx.strokeStyle = rgba(palette.accent2, 0.9);
  ctx.beginPath();
  ctx.moveTo(handleX, handleY);
  ctx.lineTo(handleX, handleY + 30);
  ctx.stroke();
  ctx.strokeStyle = rgba(palette.gold, 0.9);
  ctx.beginPath();
  ctx.moveTo(handleX, handleY);
  ctx.lineTo(handleX + 22, handleY - 20);
  ctx.stroke();
  ctx.restore();
  monoText(ctx, 'X', handleX + 38, handleY + 3, { color: palette.accent, size: 9 });
  monoText(ctx, 'Y', handleX - 3, handleY + 42, { color: palette.accent2, size: 9 });
  monoText(ctx, 'Z', handleX + 26, handleY - 24, { color: palette.gold, size: 9 });

  // Panel-to-pinch tether is drawn once skeleton points exist.
  const pts = drawSkeleton(ctx, skel, layout, palette);
  const pinchPoint = pts.tip('index');
  const thumbPoint = pts.tip('thumb');
  const lockX = (pinchPoint.x + thumbPoint.x) / 2;
  const lockY = (pinchPoint.y + thumbPoint.y) / 2;

  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = rgba(palette.accent, 0.5);
  ctx.lineWidth = 1.2;
  ctx.setLineDash([4, 6]);
  const ctrlX = (lockX + handleX) / 2;
  const ctrlY = Math.min(lockY, handleY) - 26;
  ctx.beginPath();
  ctx.moveTo(lockX, lockY);
  ctx.quadraticCurveTo(ctrlX, ctrlY, handleX, handleY);
  ctx.stroke();
  ctx.setLineDash([]);
  const pulse = 0.5 + 0.5 * Math.sin(cycle * TAU * 4);
  ctx.strokeStyle = rgba(palette.accentHot, 0.85);
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.arc(lockX, lockY, 15 + pulse * 6, 0, TAU);
  ctx.stroke();
  ctx.fillStyle = rgba(palette.accent, 0.18);
  ctx.beginPath();
  ctx.arc(lockX, lockY, 11, 0, TAU);
  ctx.fill();
  ctx.restore();
  monoText(ctx, 'PINCH LOCK · 11 mm', lockX + 22, lockY - 14, { color: palette.accentHot, size: 9, alpha: 0.92 });
}

function drawTwoHandScene(ctx, w, h, cycle, palette) {
  const dual = generateTwoHandSkeleton('two_hand', cycle);
  const scale = Math.min(h * 0.34, w * 0.215);
  const layout = { cx: w * 0.5, cy: h * 0.57, scale };
  const leftPts = dual.hands[0].joints.map((joint) => ({ x: layout.cx + joint.x * scale, y: layout.cy - joint.y * scale }));
  const rightPts = dual.hands[1].joints.map((joint) => ({ x: layout.cx + joint.x * scale, y: layout.cy - joint.y * scale }));
  const lTip = leftPts[HAND_TIPS.index];
  const rTip = rightPts[HAND_TIPS.index];
  const pull = dual.meta.pull;
  const midX = (lTip.x + rTip.x) / 2;
  const midY = (lTip.y + rTip.y) / 2;
  const screenH = clamp(h * (0.2 + 0.06 * pull), 70, 150);
  const bend = 16 + 34 * pull;

  // Curved IMAX cinema screen held between both hands.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const xL = lTip.x;
  const xR = rTip.x;
  const topY = midY - screenH / 2;
  const botY = midY + screenH / 2;
  const topCtrlY = topY - bend;
  const botCtrlY = botY + bend;
  const grad = ctx.createLinearGradient(xL, topY, xR, botY);
  grad.addColorStop(0, rgba(palette.accent, 0.16));
  grad.addColorStop(0.5, rgba(palette.violet, 0.08));
  grad.addColorStop(1, rgba(palette.accent2, 0.16));
  ctx.beginPath();
  ctx.moveTo(xL, topY);
  ctx.quadraticCurveTo(midX, topCtrlY, xR, topY);
  ctx.lineTo(xR, botY);
  ctx.quadraticCurveTo(midX, botCtrlY, xL, botY);
  ctx.closePath();
  ctx.fillStyle = grad;
  ctx.fill();
  ctx.strokeStyle = rgba(palette.accent2, 0.72);
  ctx.lineWidth = 1.5;
  ctx.shadowColor = rgba(palette.accent2, 0.6);
  ctx.shadowBlur = 16;
  ctx.stroke();
  ctx.shadowBlur = 0;

  // Screen curvature grid lines.
  ctx.strokeStyle = rgba(palette.ink, 0.14);
  ctx.lineWidth = 1;
  for (let i = 1; i < 6; i += 1) {
    const p = i / 6;
    const x = lerp(xL, xR, p);
    const ctrlLift = bend * Math.sin(Math.PI * p) * 0.5;
    ctx.beginPath();
    ctx.moveTo(x, topY - ctrlLift * 0.55);
    ctx.quadraticCurveTo(x + (midX - x) * 0.2, midY, x, botY + ctrlLift * 0.55);
    ctx.stroke();
  }
  ctx.beginPath();
  ctx.moveTo(xL, midY);
  ctx.quadraticCurveTo(midX, midY + bend * 0.35, xR, midY);
  ctx.strokeStyle = rgba(palette.accent, 0.28);
  ctx.stroke();
  ctx.restore();

  monoText(ctx, `IMAX · CURVE ${Math.round(dual.meta.curveDeg)}° · ${dual.meta.spanMeters.toFixed(1)} m`, midX, topY - bend - 14, {
    color: palette.accent2,
    size: 10,
    align: 'center',
    alpha: 0.95,
  });

  // Measurement span line between pinch hands.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = rgba(palette.accent, 0.55);
  ctx.lineWidth = 1.2;
  ctx.setLineDash([5, 5]);
  ctx.beginPath();
  ctx.moveTo(lTip.x, lTip.y);
  ctx.lineTo(rTip.x, rTip.y);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.restore();

  // Both hands in front of the curved screen.
  drawSkeleton(ctx, dual.hands[0], layout, palette);
  drawSkeleton(ctx, dual.hands[1], layout, palette);

  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  [lTip, rTip].forEach((tip) => {
    const pulse = 0.5 + 0.5 * Math.sin(cycle * TAU * 4);
    ctx.strokeStyle = rgba(palette.accentHot, 0.85);
    ctx.lineWidth = 1.4;
    ctx.beginPath();
    ctx.arc(tip.x, tip.y, 13 + pulse * 5, 0, TAU);
    ctx.stroke();
  });
  ctx.restore();
}

const RADIAL_SECTORS = ['MODES', 'DIM', 'VOICE', 'XR', 'APPS', 'MEDIA', 'GAME', 'CAPTURE'];

function drawRadialScene(ctx, w, h, cycle, palette) {
  const skel = generateHandSkeleton('radial', cycle, { hand: 'left' });
  const layout = { cx: w * 0.57, cy: h * 0.44, scale: Math.min(h * 0.35, w * 0.25) };
  const wrist = skel.joints[0];
  const wc = {
    x: layout.cx + wrist.x * layout.scale,
    y: layout.cy - wrist.y * layout.scale,
  };
  const radius = Math.min(layout.scale * 0.68, w * 0.33, h * 0.36);
  const inner = radius * 0.4;
  const active = skel.meta.sector;
  const bloom = 0.86 + 0.14 * Math.sin(cycle * TAU * 2);

  ctx.save();
  ctx.globalCompositeOperation = 'lighter';

  // 8-sector radial command wheel blooming from the wrist.
  for (let i = 0; i < 8; i += 1) {
    const a0 = -Math.PI / 2 + i * (TAU / 8) + 0.045;
    const a1 = a0 + TAU / 8 - 0.09;
    const rOuter = radius * (i === active ? 1.02 * bloom : 0.94);
    const isActive = i === active;
    const color = i % 2 === 0 ? palette.accent : palette.accent2;
    ctx.beginPath();
    ctx.arc(wc.x, wc.y, rOuter, a0, a1);
    ctx.arc(wc.x, wc.y, inner, a1, a0, true);
    ctx.closePath();
    ctx.fillStyle = rgba(isActive ? palette.accent : color, isActive ? 0.24 : 0.045);
    ctx.fill();
    ctx.strokeStyle = rgba(isActive ? palette.accentHot : color, isActive ? 0.95 : 0.34);
    ctx.lineWidth = isActive ? 1.8 : 1;
    if (isActive) {
      ctx.shadowColor = rgba(palette.accent, 0.8);
      ctx.shadowBlur = 16;
    }
    ctx.stroke();
    ctx.shadowBlur = 0;
  }

  // Inner rim + clock ticks.
  ctx.strokeStyle = rgba(palette.ink, 0.22);
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.arc(wc.x, wc.y, inner, 0, TAU);
  ctx.stroke();
  ctx.strokeStyle = rgba(palette.accent2, 0.35);
  ctx.beginPath();
  ctx.arc(wc.x, wc.y, radius * 0.94, 0, TAU);
  ctx.stroke();
  for (let i = 0; i < 32; i += 1) {
    const a = (i / 32) * TAU;
    const r0 = radius * 0.94;
    const r1 = radius * (i % 4 === 0 ? 0.99 : 0.965);
    ctx.strokeStyle = rgba(palette.ink, i % 4 === 0 ? 0.4 : 0.18);
    ctx.beginPath();
    ctx.moveTo(wc.x + Math.cos(a) * r0, wc.y + Math.sin(a) * r0);
    ctx.lineTo(wc.x + Math.cos(a) * r1, wc.y + Math.sin(a) * r1);
    ctx.stroke();
  }

  // Active sector pointer + center orb.
  const activeMid = -Math.PI / 2 + active * (TAU / 8) + TAU / 16;
  ctx.strokeStyle = rgba(palette.accentHot, 0.75);
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.moveTo(wc.x, wc.y);
  ctx.lineTo(wc.x + Math.cos(activeMid) * radius * 1.04, wc.y + Math.sin(activeMid) * radius * 1.04);
  ctx.stroke();
  const orbGrad = ctx.createRadialGradient(wc.x, wc.y, 0, wc.x, wc.y, inner * 0.82);
  orbGrad.addColorStop(0, rgba(palette.accentHot, 0.55));
  orbGrad.addColorStop(0.45, rgba(palette.accent, 0.22));
  orbGrad.addColorStop(1, rgba(palette.accent, 0));
  ctx.fillStyle = orbGrad;
  ctx.beginPath();
  ctx.arc(wc.x, wc.y, inner * 0.82, 0, TAU);
  ctx.fill();
  ctx.restore();

  // Sector labels (drawn unrotated for crisp typography).
  for (let i = 0; i < 8; i += 1) {
    const mid = -Math.PI / 2 + i * (TAU / 8) + TAU / 16;
    const r = radius * 0.7;
    const lx = wc.x + Math.cos(mid) * r;
    const ly = wc.y + Math.sin(mid) * r;
    const isActive = i === active;
    if (radius > 62) {
      monoText(ctx, RADIAL_SECTORS[i], lx, ly + 3, {
        color: isActive ? palette.ink : i % 2 === 0 ? palette.accentHot : palette.accent2Soft,
        size: isActive ? 9.5 : 8.5,
        align: 'center',
        alpha: isActive ? 1 : 0.75,
      });
    }
  }
  monoText(ctx, RADIAL_SECTORS[active], wc.x, wc.y - radius - 12, {
    color: palette.accentHot,
    size: 10,
    align: 'center',
    alpha: 0.95,
  });
  monoText(ctx, '8-SECTOR PALM WHEEL', wc.x, wc.y + radius + 18, {
    color: palette.accent2Soft,
    size: 9,
    align: 'center',
    alpha: 0.8,
  });

  drawSkeleton(ctx, skel, layout, palette);
}

function drawFlickScene(ctx, w, h, cycle, palette) {
  const layout = { cx: w * 0.4, cy: h * 0.56, scale: Math.min(h * 0.4, w * 0.27) };
  const main = generateHandSkeleton('flick', cycle, { hand: 'right' });
  const flick = main.meta.flick;

  // Motion ghost trails.
  for (const [lag, alpha] of [[0.075, 0.14], [0.04, 0.26]]) {
    const ghost = generateHandSkeleton('flick', cycle - lag, { hand: 'right' });
    drawSkeleton(ctx, ghost, layout, palette, { alpha });
  }

  // Orbital dock on the right rim.
  const dock = { x: w * 0.82, y: h * 0.5, r: Math.min(w * 0.15, h * 0.25) };
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const dc = ctx.createRadialGradient(dock.x, dock.y, 0, dock.x, dock.y, dock.r);
  dc.addColorStop(0, rgba(palette.accent2, 0.14 + 0.12 * main.meta.dockPull));
  dc.addColorStop(1, rgba(palette.accent2, 0));
  ctx.fillStyle = dc;
  ctx.beginPath();
  ctx.arc(dock.x, dock.y, dock.r, 0, TAU);
  ctx.fill();
  ctx.strokeStyle = rgba(palette.accent2, 0.42);
  ctx.lineWidth = 1.2;
  ctx.setLineDash([5, 6]);
  ctx.beginPath();
  ctx.arc(dock.x, dock.y, dock.r * 0.72, 0, TAU);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.strokeStyle = rgba(palette.accent, 0.5);
  ctx.beginPath();
  ctx.arc(dock.x, dock.y, dock.r * 0.98, 0, TAU);
  ctx.stroke();
  ctx.restore();

  // Parked window chips orbiting the dock.
  for (let i = 0; i < 4; i += 1) {
    const a = cycle * TAU * 0.35 + (i / 4) * TAU;
    const cx = dock.x + Math.cos(a) * dock.r * 0.68;
    const cy = dock.y + Math.sin(a) * dock.r * 0.42;
    const active = i === 0 && flick > 0.15;
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    roundRectPath(ctx, cx - 13, cy - 8, 26, 16, 4);
    ctx.fillStyle = rgba(active ? palette.accent : palette.accent2, active ? 0.3 : 0.12);
    ctx.fill();
    ctx.strokeStyle = rgba(active ? palette.accentHot : palette.accent2, active ? 0.95 : 0.55);
    ctx.lineWidth = 1.2;
    ctx.stroke();
    ctx.restore();
  }
  monoText(ctx, 'ORBITAL DOCK · 360°', dock.x, dock.y + dock.r + 18, {
    color: palette.accent2Soft,
    size: 9,
    align: 'center',
    alpha: 0.85,
  });

  // Sweep arrows from hand to dock during the flick.
  if (flick > 0.12) {
    const sweep = (cycle * 4) % 1;
    const sx = lerp(w * 0.5, dock.x - dock.r * 0.95, sweep);
    const sy = lerp(h * 0.42, dock.y - 18, sweep);
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    for (let i = 0; i < 3; i += 1) {
      const ax = sx - i * 22;
      const ay = sy + i * 5;
      ctx.strokeStyle = rgba(palette.accentHot, (0.65 - i * 0.18) * flick);
      ctx.lineWidth = 1.6;
      ctx.beginPath();
      ctx.moveTo(ax - 8, ay - 10);
      ctx.lineTo(ax + 2, ay);
      ctx.lineTo(ax - 8, ay + 10);
      ctx.stroke();
    }
    ctx.restore();
  }

  const pts = drawSkeleton(ctx, main, layout, palette);
  // Wrist flick vector.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const wrist = pts.point(0);
  ctx.strokeStyle = rgba(palette.accentHot, 0.8);
  ctx.lineWidth = 1.6;
  ctx.beginPath();
  ctx.moveTo(wrist.x, wrist.y);
  ctx.lineTo(wrist.x + flick * 58, wrist.y - flick * 18);
  ctx.stroke();
  ctx.restore();
  monoText(ctx, flick >= 0 ? 'FLICK → PARK' : '← RETURN', layout.cx, h * 0.13, {
    color: palette.accentHot,
    size: 10,
    align: 'center',
    alpha: 0.9,
  });
  monoText(ctx, `VELOCITY ${(Math.abs(flick) * 1.4).toFixed(2)} m/s`, layout.cx, h * 0.13 + 17, {
    color: palette.accent2Soft,
    size: 9,
    align: 'center',
    alpha: 0.8,
  });
}

function drawMicroScene(ctx, w, h, cycle, palette) {
  const layout = { cx: w * 0.44, cy: h * 0.49, scale: Math.min(h * 0.39, w * 0.27) };
  const skel = generateHandSkeleton('micro', cycle, { hand: 'right' });

  // Lap plane.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = rgba(palette.accent2, 0.22);
  ctx.lineWidth = 1;
  ctx.setLineDash([6, 8]);
  ctx.beginPath();
  ctx.moveTo(w * 0.08, h * 0.86);
  ctx.quadraticCurveTo(w * 0.5, h * 0.8, w * 0.92, h * 0.86);
  ctx.stroke();
  ctx.setLineDash([]);
  ctx.strokeStyle = rgba(palette.accent2, 0.08);
  for (let i = 0; i < 3; i += 1) {
    ctx.beginPath();
    ctx.moveTo(w * 0.16 + i * 18, h * 0.89 + i * 6);
    ctx.quadraticCurveTo(w * 0.5, h * 0.84 + i * 6, w * 0.84 - i * 18, h * 0.89 + i * 6);
    ctx.stroke();
  }
  ctx.restore();
  monoText(ctx, 'LAP PLANE · RESTING SHADOW TRACK', w * 0.1, h * 0.94, {
    color: palette.accent2Soft,
    size: 8.5,
    alpha: 0.7,
  });

  const pts = drawSkeleton(ctx, skel, layout, palette);
  const finger = skel.meta.tapFinger;
  const contact = skel.meta.tapContact;
  const target = pts.tip(finger);
  const thumb = pts.tip('thumb');

  // Tap contact pulse ring.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = rgba(palette.accentHot, 0.3 + 0.65 * contact);
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.arc(target.x, target.y, 13 + contact * 10, 0, TAU);
  ctx.stroke();
  if (contact > 0.5) {
    ctx.strokeStyle = rgba(palette.accent, 0.55 * contact);
    ctx.setLineDash([3, 4]);
    ctx.beginPath();
    ctx.moveTo(thumb.x, thumb.y);
    ctx.lineTo(target.x, target.y);
    ctx.stroke();
    ctx.setLineDash([]);
  }
  ctx.restore();
  monoText(ctx, `${finger.toUpperCase()} TAP · ${Math.round(contact * 100)}%`, target.x + 18, target.y - 14, {
    color: palette.accentHot,
    size: 9,
    alpha: 0.9,
  });

  // Tap sequence pips.
  const fingers = ['index', 'middle', 'ring'];
  const pipX = w * 0.12;
  const pipY = h * 0.2;
  fingerMetaPips(ctx, fingers, skel.meta.tapBeat, pipX, pipY, palette);

  // Thumb-slide scroll rail.
  const railX = w * 0.84;
  const railTop = h * 0.22;
  const railBottom = h * 0.76;
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  ctx.strokeStyle = rgba(palette.accent2, 0.25);
  ctx.lineWidth = 1;
  ctx.beginPath();
  ctx.moveTo(railX, railTop);
  ctx.lineTo(railX, railBottom);
  ctx.stroke();
  const offset = (cycle * 8) % 1;
  for (let i = 0; i < 14; i += 1) {
    const p = (i + offset) / 14;
    const y = railTop + p * (railBottom - railTop);
    const long = i % 5 === 0;
    ctx.strokeStyle = rgba(long ? palette.accent : palette.accent2, long ? 0.85 : 0.45);
    ctx.beginPath();
    ctx.moveTo(railX - (long ? 14 : 8), y);
    ctx.lineTo(railX + (long ? 14 : 8), y);
    ctx.stroke();
  }
  const thumbY = railTop + ((cycle * 2) % 1) * (railBottom - railTop);
  ctx.fillStyle = rgba(palette.accentHot, 0.9);
  ctx.shadowColor = rgba(palette.accent, 0.8);
  ctx.shadowBlur = 10;
  ctx.beginPath();
  ctx.arc(railX, thumbY, 4, 0, TAU);
  ctx.fill();
  ctx.restore();
  monoText(ctx, 'THUMB-SLIDE · SCROLL', railX, railBottom + 18, {
    color: palette.accent2Soft,
    size: 8.5,
    align: 'center',
    alpha: 0.85,
  });
}

function fingerMetaPips(ctx, fingers, active, x, y, palette) {
  fingers.forEach((finger, i) => {
    const centerX = x + i * 46;
    const isActive = i === active;
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    roundRectPath(ctx, centerX, y, 38, 18, 9);
    ctx.fillStyle = rgba(isActive ? palette.accent : palette.accent2, isActive ? 0.24 : 0.06);
    ctx.fill();
    ctx.strokeStyle = rgba(isActive ? palette.accentHot : palette.accent2, isActive ? 0.9 : 0.35);
    ctx.lineWidth = 1;
    ctx.stroke();
    ctx.restore();
    monoText(ctx, finger.slice(0, 3).toUpperCase(), centerX + 19, y + 12.5, {
      color: isActive ? palette.ink : palette.accent2Soft,
      size: 8,
      align: 'center',
      alpha: isActive ? 1 : 0.7,
    });
  });
}

function drawPuckScene(ctx, w, h, cycle, palette) {
  const skel = generateHandSkeleton('puck', cycle, { hand: 'right' });
  const layout = { cx: w * 0.27, cy: h * 0.4, scale: Math.min(h * 0.3, w * 0.2) };

  // Compute puck body.
  const pw = Math.min(w * 0.44, 290);
  const ph = Math.min(h * 0.25, 118);
  const px = w * 0.5 - pw / 2;
  const py = h - ph - 28;

  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const bodyGrad = ctx.createLinearGradient(px, py, px + pw, py + ph);
  bodyGrad.addColorStop(0, rgba(palette.accent, 0.16));
  bodyGrad.addColorStop(0.52, rgba(palette.ink, 0.05));
  bodyGrad.addColorStop(1, rgba(palette.accent2, 0.16));
  roundRectPath(ctx, px, py, pw, ph, ph * 0.34);
  ctx.fillStyle = bodyGrad;
  ctx.fill();
  ctx.strokeStyle = rgba(palette.ink, 0.42);
  ctx.lineWidth = 1.4;
  ctx.shadowColor = rgba(palette.accent2, 0.55);
  ctx.shadowBlur = 16;
  ctx.stroke();
  ctx.shadowBlur = 0;
  // Touchpad glass surface.
  const padX = px + 16;
  const padY = py + 14;
  const padW = pw - 32;
  const padH = ph - 28;
  roundRectPath(ctx, padX, padY, padW, padH, padH * 0.28);
  ctx.fillStyle = rgba(palette.accent2, 0.055);
  ctx.fill();
  ctx.strokeStyle = rgba(palette.accent2, 0.35);
  ctx.lineWidth = 1;
  ctx.stroke();
  // Touchpad dot lattice.
  for (let row = 0; row < 3; row += 1) {
    for (let col = 0; col < 9; col += 1) {
      const dx = padX + 18 + (col / 8) * (padW - 36);
      const dy = padY + 16 + (row / 2) * (padH - 32);
      ctx.fillStyle = rgba(palette.accent2, 0.22);
      ctx.beginPath();
      ctx.arc(dx, dy, 1.1, 0, TAU);
      ctx.fill();
    }
  }
  // Scan sweep across the touchpad.
  const sweepX = padX + ((cycle * 2) % 1) * padW;
  ctx.strokeStyle = rgba(palette.accent, 0.5);
  ctx.lineWidth = 1.2;
  ctx.beginPath();
  ctx.moveTo(sweepX, padY + 6);
  ctx.lineTo(sweepX, padY + padH - 6);
  ctx.stroke();
  ctx.restore();

  monoText(ctx, 'XREAL COMPUTE PUCK · REALITY ELITE', px + pw / 2, py - 10, {
    color: palette.ink,
    size: 8.5,
    align: 'center',
    alpha: 0.75,
  });

  // Laser beam from the puck to the precision cursor.
  const padCenter = { x: px + padW * 0.72, y: py + padH / 2 };
  const cursor = {
    x: w * 0.74 + skel.meta.cursorX * w * 0.07,
    y: h * 0.3 + skel.meta.cursorY * h * 0.08,
  };
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const beam = ctx.createLinearGradient(padCenter.x, padCenter.y, cursor.x, cursor.y);
  beam.addColorStop(0, rgba(palette.accent2, 0.85));
  beam.addColorStop(0.6, rgba(palette.accent, 0.55));
  beam.addColorStop(1, rgba(palette.accentHot, 0.9));
  ctx.strokeStyle = beam;
  ctx.lineWidth = 1.6;
  ctx.shadowColor = rgba(palette.accent, 0.7);
  ctx.shadowBlur = 12;
  ctx.beginPath();
  ctx.moveTo(padCenter.x, padCenter.y);
  ctx.lineTo(cursor.x, cursor.y);
  ctx.stroke();
  ctx.shadowBlur = 0;
  // Precision reticle.
  const pulse = 0.5 + 0.5 * Math.sin(cycle * TAU * 4);
  ctx.strokeStyle = rgba(palette.accentHot, 0.95);
  ctx.lineWidth = 1.4;
  ctx.beginPath();
  ctx.arc(cursor.x, cursor.y, 13 + pulse * 3, 0, TAU);
  ctx.moveTo(cursor.x - 20, cursor.y);
  ctx.lineTo(cursor.x - 8, cursor.y);
  ctx.moveTo(cursor.x + 8, cursor.y);
  ctx.lineTo(cursor.x + 20, cursor.y);
  ctx.moveTo(cursor.x, cursor.y - 20);
  ctx.lineTo(cursor.x, cursor.y - 8);
  ctx.moveTo(cursor.x, cursor.y + 8);
  ctx.lineTo(cursor.x, cursor.y + 20);
  ctx.stroke();
  ctx.restore();
  monoText(ctx, 'LASER CURSOR · 0.1°', cursor.x, cursor.y - 28, {
    color: palette.accentHot,
    size: 9,
    align: 'center',
    alpha: 0.92,
  });

  // 3-finger room swipe glyphs.
  const swipe = skel.meta.swipe;
  const swipeX = w * 0.16 + (1 - swipe) * 0;
  [0, 1, 2].forEach((i) => {
    const y = h * 0.73 + i * 12;
    const progress = (swipe + i * 0.12) % 1;
    const x0 = w * 0.1 + progress * w * 0.12;
    ctx.save();
    ctx.globalCompositeOperation = 'lighter';
    ctx.strokeStyle = rgba(palette.accent2, skel.meta.swipeActive ? 0.85 : 0.3);
    ctx.lineWidth = 1.6;
    ctx.beginPath();
    ctx.moveTo(x0, y);
    ctx.lineTo(x0 + 28, y);
    ctx.stroke();
    ctx.restore();
  });
  monoText(ctx, '3-FINGER ROOM SWIPE', w * 0.1, h * 0.73 - 12, {
    color: palette.accent2Soft,
    size: 8.5,
    alpha: 0.85,
  });

  // 120 Hz scroll stream on the right rim.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  for (let i = 0; i < 9; i += 1) {
    const p = (i + ((cycle * 12) % 1)) / 9;
    const y = h * 0.52 + p * h * 0.36;
    const alpha = 0.5 * Math.sin(Math.PI * p);
    const x = w * 0.92;
    ctx.strokeStyle = rgba(palette.accent, alpha);
    ctx.lineWidth = 1.3;
    ctx.beginPath();
    ctx.moveTo(x - (i % 2 === 0 ? 13 : 8), y);
    ctx.lineTo(x, y);
    ctx.stroke();
  }
  ctx.restore();
  monoText(ctx, '120 Hz SCROLL', w * 0.92, h * 0.52 - 10, {
    color: palette.accent2Soft,
    size: 8.5,
    align: 'right',
    alpha: 0.85,
  });

  drawSkeleton(ctx, skel, layout, palette);
}

/* ── Frame orchestrator ──────────────────────────────────────────────────── */

function drawGestureFrame(ctx, w, h, gestureId, cycle, palette) {
  const id = GESTURE_BY_ID[gestureId] ? gestureId : 'pinch';
  drawBackdrop(ctx, w, h, cycle, palette);
  ctx.save();
  switch (id) {
    case 'two_hand':
      drawTwoHandScene(ctx, w, h, cycle, palette);
      break;
    case 'radial':
      drawRadialScene(ctx, w, h, cycle, palette);
      break;
    case 'flick':
      drawFlickScene(ctx, w, h, cycle, palette);
      break;
    case 'micro':
      drawMicroScene(ctx, w, h, cycle, palette);
      break;
    case 'puck':
      drawPuckScene(ctx, w, h, cycle, palette);
      break;
    case 'pinch':
    default:
      drawPinchScene(ctx, w, h, cycle, palette);
      break;
  }
  ctx.restore();

  // Subtle optical scan bar + corner ticks for the HUD frame.
  ctx.save();
  ctx.globalCompositeOperation = 'lighter';
  const scanY = ((cycle * 1.0) % 1) * h;
  const scanGrad = ctx.createLinearGradient(0, scanY - 26, 0, scanY + 26);
  scanGrad.addColorStop(0, rgba(palette.accent2, 0));
  scanGrad.addColorStop(0.5, rgba(palette.accent2, 0.055));
  scanGrad.addColorStop(1, rgba(palette.accent2, 0));
  ctx.fillStyle = scanGrad;
  ctx.fillRect(0, scanY - 26, w, 52);
  ctx.restore();
}

/* ── DOM icons & markup ──────────────────────────────────────────────────── */

const CARD_ICONS = {
  pinch:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8.5 13.5 6 11a2 2 0 0 1 2.8-2.8l3.2 3.2"/><path d="M12 11.4V5.5a1.7 1.7 0 0 1 3.4 0v5.9"/><path d="M15.4 9.5v-1a1.7 1.7 0 0 1 3.4 0v4.6c0 3.6-2.4 6.4-6 6.4-2.8 0-4.3-1.3-5.8-3.6L5 12.8a1.7 1.7 0 0 1 2.8-1.9l1.6 2"/><circle cx="12.2" cy="14.4" r="1.4"/></svg>',
  two_hand:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 4.5v15M20 4.5v15"/><path d="M7 12h10"/><path d="M9.5 9.5 7 12l2.5 2.5M14.5 9.5 17 12l-2.5 2.5"/><path d="M10 5.5a2 2 0 0 0-2 2M14 18.5a2 2 0 0 0 2-2"/></svg>',
  radial:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="3"/><path d="M12 3v4M12 17v4M3 12h4M17 12h4M5.6 5.6l2.8 2.8M15.6 15.6l2.8 2.8M18.4 5.6l-2.8 2.8M8.4 15.6l-2.8 2.8"/></svg>',
  flick:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 8h9a2 2 0 1 0-2-2M3 12h13a2 2 0 1 1-2 2M3 16h7a2 2 0 1 1-2 2"/><path d="M18 5.5 21 8l-3 2.5"/></svg>',
  micro:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M7 4.5v9M11 3.5v11M15 4.5v9.5"/><path d="M5.5 14.5c0 3.4 2 6 5.5 6 3.8 0 6-2.8 6-6.4"/><circle cx="7" cy="15" r="1.6"/></svg>',
  puck:
    '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="14" width="18" height="6.5" rx="3.2"/><circle cx="8" cy="17.2" r="1.4"/><path d="M13 17.2h5"/><path d="M12 10.5V4M12 4l-2.5 2.5M12 4l2.5 2.5"/><circle cx="12" cy="11" r="1.5"/></svg>',
};

function escapeHtml(value) {
  return String(value)
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function cardMarkup(profile) {
  return `
    <button type="button" class="glab-card" data-glab-card="${profile.id}" aria-pressed="false">
      <span class="glab-card-top">
        <span class="glab-card-num">${profile.index}</span>
        <span class="glab-card-icon">${CARD_ICONS[profile.id] || ''}</span>
      </span>
      <span class="glab-card-title">${escapeHtml(profile.title)}</span>
      <span class="glab-card-desc">${escapeHtml(profile.tagline)}</span>
      <span class="glab-card-tags">
        <span class="glab-tag glab-tag-comfort"><i aria-hidden="true"></i>${profile.comfort.toFixed(1)} comfort</span>
        <span class="glab-tag">${escapeHtml(profile.cameraShort)}</span>
      </span>
      <span class="glab-card-action">${escapeHtml(profile.osAction)}</span>
      <span class="glab-card-foot">
        <code>${escapeHtml(profile.command)}</code>
        <span class="glab-card-go" aria-hidden="true">Simulate →</span>
      </span>
    </button>`;
}

function labMarkup() {
  return `
    <div class="glab" data-active="pinch">
      <div class="glab-aura" aria-hidden="true"></div>
      <header class="glab-head">
        <div class="glab-heading">
          <p class="glab-eyebrow"><span class="glab-pulse" aria-hidden="true"></span> 26-JOINT HAND TRACKING <span class="glab-sep">/</span> XREAL AURA X1S</p>
          <h2 class="glab-title">Bare-Hand &amp; <em>Compute Puck</em> Gesture Lab</h2>
          <p class="glab-lede">Select any of the six spatial gestures to drive its 26-joint wireframe in real time — then fire the real action straight into the live spatial world.</p>
        </div>
        <ul class="glab-specs" aria-label="Tracking specifications">
          <li><b>26</b><span>Joints</span></li>
          <li><b>2×</b><span>SLAM cams</span></li>
          <li><b>120 Hz</b><span>Tracking</span></li>
          <li><b>70°</b><span>FOV</span></li>
        </ul>
      </header>

      <div class="glab-layout">
        <div class="glab-stage" data-glab-stage>
          <canvas class="glab-canvas" data-glab-canvas role="img" aria-label="Animated 26-joint skeletal hand wireframe for Pinch &amp; Drag"></canvas>
          <div class="glab-hud glab-hud-top" aria-hidden="true">
            <span class="glab-live"><i></i> TRACKING LOCK</span>
            <span data-glab-joints>26 / 26 JOINTS</span>
            <span data-glab-hand>RIGHT HAND</span>
          </div>
          <div class="glab-hud glab-hud-bottom" aria-hidden="true">
            <span data-glab-zone-hud>CORNER SLAM · CENTRAL CONE</span>
            <span data-glab-phase>PHASE 000°</span>
          </div>
          <div class="glab-stage-title" aria-hidden="true">
            <span class="glab-stage-glyph" data-glab-glyph>PINCH · 6DoF</span>
            <strong data-glab-stage-title>Pinch &amp; Drag</strong>
          </div>
        </div>

        <aside class="glab-panel" aria-label="Selected gesture profile">
          <div class="glab-panel-top">
            <span class="glab-panel-index" data-glab-index>01 / 06</span>
            <span class="glab-panel-cmd" data-glab-command>move_resize_window</span>
          </div>
          <h3 class="glab-panel-title" data-glab-name>Pinch &amp; Drag</h3>
          <p class="glab-panel-desc" data-glab-tagline>Reposition any floating app in 6DoF — no reach required.</p>
          <dl class="glab-metrics">
            <div class="glab-metric">
              <dt>Ergonomic comfort</dt>
              <dd>
                <span class="glab-rating"><b data-glab-comfort>9.6</b><small>/10</small></span>
                <span class="glab-rating-label" data-glab-comfort-label>Excellent · wrist neutral</span>
              </dd>
              <span class="glab-meter" aria-hidden="true"><i data-glab-meter></i></span>
            </div>
            <div class="glab-metric">
              <dt>Tracking camera zone</dt>
              <dd data-glab-camera>Corner SLAM pair · central 54° × 34° comfort cone</dd>
            </div>
            <div class="glab-metric">
              <dt>Live OS action</dt>
              <dd data-glab-os-action>Grab top bar → drag floating app in 6DoF space</dd>
            </div>
          </dl>
          <ul class="glab-facts" data-glab-facts></ul>
          <button type="button" class="glab-run" data-glab-run>
            <span class="glab-run-icon" aria-hidden="true"><svg viewBox="0 0 20 20" width="15" height="15" fill="currentColor"><path d="M5.5 3.6v12.8a.7.7 0 0 0 1.07.6l10.2-6.4a.7.7 0 0 0 0-1.2L6.57 3A.7.7 0 0 0 5.5 3.6Z"/></svg></span>
            <span class="glab-run-copy">
              <b>Test Gesture in Live Simulator</b>
              <small data-glab-run-hint>Repositions + resizes the focused panel in 6DoF</small>
            </span>
          </button>
          <p class="glab-result" data-glab-result role="status" aria-live="polite">Pick a gesture profile, then fire it into the live spatial world.</p>
        </aside>
      </div>

      <div class="glab-cards" role="group" aria-label="Gesture profiles" data-glab-cards>
        ${GESTURE_PROFILES.map(cardMarkup).join('')}
      </div>

      <footer class="glab-foot">
        <span class="glab-world" data-glab-world-status>LIVE WORLD · not connected</span>
        <span class="glab-foot-note">26-joint kinematic rig · additive-optics wireframe · XREAL Aura</span>
      </footer>
    </div>`;
}

function describeWorld(world) {
  if (!world) return 'LIVE WORLD · not connected';
  const windows = Array.isArray(world.windows) ? world.windows : [];
  const focus = windows.find((win) => win.id === world.focusId) || windows.find((win) => !win.parked);
  const mode = String(world.mode || 'command_center').replace(/_/g, ' ');
  const parked = windows.filter((win) => win.parked).length;
  const parts = [
    focus ? `FOCUS ${String(focus.title || focus.appId || 'panel').toUpperCase()}` : 'NO FOCUS',
    `${windows.length} PANEL${windows.length === 1 ? '' : 'S'}`,
    parked ? `${parked} PARKED` : null,
    mode.toUpperCase(),
    `${world.refreshHz || 90} Hz`,
  ].filter(Boolean);
  return `LIVE WORLD · ${parts.join(' · ')}`;
}

/* ── Public mount API ────────────────────────────────────────────────────── */

/**
 * Mounts the interactive 26-joint gesture lab inside `containerEl`.
 * @param {HTMLElement} containerEl
 * @param {{world?: object, reducedMotion?: boolean}} [options]
 * @returns {{select: Function, getActive: Function, runActive: Function, setWorld: Function, destroy: Function}}
 */
export function mountGestureLab(containerEl, options = {}) {
  if (!containerEl || typeof containerEl !== 'object') {
    return {
      select() {},
      getActive: () => 'pinch',
      runActive: () => ({ ok: false, message: 'No container provided.' }),
      setWorld() {},
      destroy() {},
    };
  }
  const doc = containerEl.ownerDocument || (typeof document !== 'undefined' ? document : null);
  if (!doc) {
    return {
      select() {},
      getActive: () => 'pinch',
      runActive: () => ({ ok: false, message: 'No document available.' }),
      setWorld() {},
      destroy() {},
    };
  }

  const state = {
    world: options.world || null,
    activeId: GESTURE_BY_ID[options.gesture] ? options.gesture : 'pinch',
    destroyed: false,
    visible: true,
  };

  containerEl.innerHTML = labMarkup();
  const root = containerEl.querySelector('.glab');
  const $ = (selector) => root?.querySelector(selector) || null;
  const canvas = $('[data-glab-canvas]');
  const ctx = canvas && typeof canvas.getContext === 'function' ? canvas.getContext('2d') : null;
  const stage = $('[data-glab-stage]');
  const cardsWrap = $('[data-glab-cards]');
  const cardButtons = Array.from(root?.querySelectorAll('[data-glab-card]') || []);
  const runButton = $('[data-glab-run]');
  const resultEl = $('[data-glab-result]');
  const worldEl = $('[data-glab-world-status]');
  const canvasLabel = canvas;

  let palette = readPalette(root || containerEl);
  let paletteFrame = 0;
  let cssW = 640;
  let cssH = 420;
  let dpr = 1;
  let rafId = 0;
  let startTime = 0;
  let lastFrame = 0;
  let destroyed = false;
  let visible = true;
  let frameCounter = 0;

  const motionQuery = typeof window !== 'undefined' && typeof window.matchMedia === 'function'
    ? window.matchMedia('(prefers-reduced-motion: reduce)')
    : null;
  let reduceMotion = options.reducedMotion ?? Boolean(motionQuery?.matches);

  const elements = {
    index: $('[data-glab-index]'),
    command: $('[data-glab-command]'),
    name: $('[data-glab-name]'),
    tagline: $('[data-glab-tagline]'),
    comfort: $('[data-glab-comfort]'),
    comfortLabel: $('[data-glab-comfort-label]'),
    meter: $('[data-glab-meter]'),
    camera: $('[data-glab-camera]'),
    osAction: $('[data-glab-os-action]'),
    facts: $('[data-glab-facts]'),
    runHint: $('[data-glab-run-hint]'),
    glyph: $('[data-glab-glyph]'),
    stageTitle: $('[data-glab-stage-title]'),
    hand: $('[data-glab-hand]'),
    zoneHud: $('[data-glab-zone-hud]'),
    phase: $('[data-glab-phase]'),
    joints: $('[data-glab-joints]'),
  };

  const setText = (el, text) => {
    if (el) el.textContent = text;
  };

  function syncWorldStatus() {
    setText(worldEl, describeWorld(state.world));
  }

  function syncDetail(id, optionsUpdate = {}) {
    const profile = GESTURE_BY_ID[id] || GESTURE_PROFILES[0];
    if (root) root.dataset.active = profile.id;
    setText(elements.index, `${profile.index} / 06`);
    setText(elements.command, profile.command);
    setText(elements.name, profile.title);
    setText(elements.tagline, profile.description || profile.tagline);
    setText(elements.comfort, profile.comfort.toFixed(1));
    setText(elements.comfortLabel, profile.comfortLabel);
    if (elements.meter) elements.meter.style.width = `${clamp(profile.comfort * 10, 0, 100)}%`;
    setText(elements.camera, profile.cameraZone);
    setText(elements.osAction, profile.osAction);
    setText(elements.runHint, profile.runHint);
    setText(elements.glyph, profile.gestureGlyph);
    setText(elements.stageTitle, profile.title);
    setText(elements.hand, profile.handLabel);
    setText(elements.zoneHud, profile.cameraShort.toUpperCase());
    if (elements.facts) {
      elements.facts.innerHTML = profile.facts
        .map((fact) => `<li>${escapeHtml(fact)}</li>`)
        .join('');
    }
    if (canvasLabel) {
      const jointLabel = profile.hand === 'both' ? '52 joints across both hands' : '26 joints';
      canvasLabel.setAttribute(
        'aria-label',
        `Animated wireframe hand for ${profile.title}: ${jointLabel}, ${profile.osAction}. Comfort ${profile.comfort.toFixed(1)} out of 10.`,
      );
    }
    cardButtons.forEach((button) => {
      const isActive = button.dataset.glabCard === profile.id;
      button.setAttribute('aria-pressed', String(isActive));
      button.classList.toggle('is-active', isActive);
    });
    if (optionsUpdate.resetResult && resultEl) {
      resultEl.dataset.state = 'idle';
      resultEl.textContent = `Ready to fire ${profile.title} into the live spatial world.`;
    }
  }

  function select(id, optionsUpdate = {}) {
    if (destroyed || !GESTURE_BY_ID[id]) return state.activeId;
    const changed = state.activeId !== id;
    state.activeId = id;
    syncDetail(id, { resetResult: changed || optionsUpdate.resetResult });
    if (changed && runButton) {
      runButton.classList.remove('is-fired');
      stage?.classList.remove('is-firing');
    }
    if (reduceMotion) renderFrame(performanceNow());
    return state.activeId;
  }

  function runActive() {
    if (destroyed) return { ok: false, message: 'Gesture lab was destroyed.' };
    const profile = GESTURE_BY_ID[state.activeId];
    const record = runGestureOnWorld(state.world, state.activeId, { source: 'gesture-lab' });
    if (resultEl) {
      resultEl.dataset.state = record.ok ? 'ok' : 'error';
      resultEl.textContent = record.ok ? `✓ ${record.message}` : `✕ ${record.message}`;
    }
    if (runButton) {
      runButton.classList.remove('is-fired');
      // Force a reflow so the pulse replays on rapid clicks.
      void runButton.offsetWidth;
      runButton.classList.add('is-fired');
    }
    if (stage) {
      stage.classList.remove('is-firing');
      void stage.offsetWidth;
      stage.classList.add('is-firing');
    }
    syncWorldStatus();
    const detail = { gesture: state.activeId, profile, record };
    if (typeof CustomEvent === 'function' && containerEl.dispatchEvent) {
      try {
        containerEl.dispatchEvent(new CustomEvent('aura:gesture-lab-action', { detail, bubbles: true }));
      } catch {
        /* CustomEvent is optional */
      }
    }
    return record;
  }

  function setWorld(world) {
    state.world = world || null;
    syncWorldStatus();
  }

  function performanceNow() {
    if (typeof performance !== 'undefined' && typeof performance.now === 'function') return performance.now();
    return Date.now();
  }

  function resizeCanvas() {
    if (!canvas) return;
    let rect = null;
    try {
      rect = canvas.getBoundingClientRect();
    } catch {
      rect = null;
    }
    const width = Math.max(280, Math.round(rect?.width || stage?.clientWidth || 640));
    const height = Math.max(260, Math.round(rect?.height || stage?.clientHeight || 420));
    const ratio = Math.min(2, Math.max(1, (typeof window !== 'undefined' && window.devicePixelRatio) || 1));
    cssW = width;
    cssH = height;
    dpr = ratio;
    const pixelW = Math.round(width * ratio);
    const pixelH = Math.round(height * ratio);
    if (canvas.width !== pixelW || canvas.height !== pixelH) {
      canvas.width = pixelW;
      canvas.height = pixelH;
    }
    if (reduceMotion) renderFrame(performanceNow());
  }

  function renderFrame(now) {
    if (!ctx || !canvas) return;
    const cycle = reduceMotion ? 0.24 : (((now - startTime) / 1000) * (GESTURE_BY_ID[state.activeId]?.speed || 0.24)) % 1;
    ctx.setTransform(1, 0, 0, 1, 0, 0);
    ctx.clearRect(0, 0, canvas.width, canvas.height);
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    drawGestureFrame(ctx, cssW, cssH, state.activeId, cycle, palette);
    if (elements.phase) {
      elements.phase.textContent = `PHASE ${String(Math.round(cycle * 360)).padStart(3, '0')}°`;
    }
    frameCounter += 1;
    if (paletteFrame === 0 || frameCounter % 45 === 0) {
      paletteFrame += 1;
      palette = readPalette(root || containerEl);
    }
  }

  function loop(now) {
    if (destroyed) return;
    rafId = window.requestAnimationFrame(loop);
    if (!visible || reduceMotion) return;
    lastFrame = now;
    renderFrame(now);
  }

  function startLoop() {
    if (destroyed || typeof window === 'undefined' || typeof window.requestAnimationFrame !== 'function') {
      renderFrame(performanceNow());
      return;
    }
    startTime = performanceNow();
    if (!reduceMotion) rafId = window.requestAnimationFrame(loop);
    else renderFrame(startTime);
  }

  function stopLoop() {
    if (rafId && typeof window !== 'undefined' && typeof window.cancelAnimationFrame === 'function') {
      window.cancelAnimationFrame(rafId);
    }
    rafId = 0;
  }

  /* ── Event wiring ──────────────────────────────────────────────────────── */

  const onCardsClick = (event) => {
    const target = event.target instanceof Element ? event.target.closest('[data-glab-card]') : null;
    if (!target || !cardsWrap?.contains(target)) return;
    select(target.dataset.glabCard);
  };

  const onCardsKeyDown = (event) => {
    const target = event.target instanceof Element ? event.target.closest('[data-glab-card]') : null;
    if (!target || !cardButtons.length) return;
    const currentIndex = cardButtons.indexOf(target);
    let nextIndex = -1;
    if (event.key === 'ArrowRight' || event.key === 'ArrowDown') nextIndex = (currentIndex + 1) % cardButtons.length;
    else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') nextIndex = (currentIndex - 1 + cardButtons.length) % cardButtons.length;
    else if (event.key === 'Home') nextIndex = 0;
    else if (event.key === 'End') nextIndex = cardButtons.length - 1;
    if (nextIndex === -1) return;
    event.preventDefault();
    const next = cardButtons[nextIndex];
    next.focus();
    if (next.dataset.glabCard) select(next.dataset.glabCard);
  };

  const onRunClick = () => runActive();

  cardsWrap?.addEventListener('click', onCardsClick);
  cardsWrap?.addEventListener('keydown', onCardsKeyDown);
  runButton?.addEventListener('click', onRunClick);

  const onMotionChange = (event) => {
    reduceMotion = Boolean(event.matches);
    stopLoop();
    if (reduceMotion) renderFrame(performanceNow());
    else startLoop();
  };
  if (motionQuery?.addEventListener) motionQuery.addEventListener('change', onMotionChange);

  let resizeObserver = null;
  if (typeof ResizeObserver === 'function' && stage) {
    resizeObserver = new ResizeObserver(() => resizeCanvas());
    resizeObserver.observe(stage);
  }
  const onWindowResize = () => resizeCanvas();
  if (typeof window !== 'undefined') window.addEventListener('resize', onWindowResize);

  let intersectionObserver = null;
  if (typeof IntersectionObserver === 'function' && stage) {
    intersectionObserver = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) visible = entry.isIntersecting;
        if (visible && !reduceMotion && !rafId && !destroyed) startLoop();
      },
      { rootMargin: '80px' },
    );
    intersectionObserver.observe(stage);
  }

  const onVisibility = () => {
    if (typeof document !== 'undefined' && document.hidden) stopLoop();
    else if (!reduceMotion && !rafId && !destroyed) startLoop();
  };
  if (typeof document !== 'undefined') doc.addEventListener('visibilitychange', onVisibility);

  const unsubscribe = state.world && typeof state.world.subscribe === 'function'
    ? state.world.subscribe(() => syncWorldStatus())
    : null;

  // Initial paint.
  syncDetail(state.activeId, { resetResult: false });
  syncWorldStatus();
  resizeCanvas();
  startLoop();

  return {
    select,
    getActive: () => state.activeId,
    runActive,
    setWorld,
    getWorld: () => state.world,
    refresh: () => {
      resizeCanvas();
      renderFrame(performanceNow());
    },
    destroy() {
      if (destroyed) return;
      destroyed = true;
      state.destroyed = true;
      stopLoop();
      cardsWrap?.removeEventListener('click', onCardsClick);
      cardsWrap?.removeEventListener('keydown', onCardsKeyDown);
      runButton?.removeEventListener('click', onRunClick);
      if (typeof window !== 'undefined') window.removeEventListener('resize', onWindowResize);
      if (typeof document !== 'undefined') doc.removeEventListener('visibilitychange', onVisibility);
      if (motionQuery?.removeEventListener) motionQuery.removeEventListener('change', onMotionChange);
      if (resizeObserver) resizeObserver.disconnect();
      if (intersectionObserver) intersectionObserver.disconnect();
      if (typeof unsubscribe === 'function') unsubscribe();
      if (root && root.parentNode) root.parentNode.removeChild(root);
    },
  };
}

/* ── Progressive browser auto-mount for [data-gesture-lab] hosts ─────────── */

if (typeof document !== 'undefined') {
  const boot = () => {
    const hosts = document.querySelectorAll('[data-gesture-lab]');
    const world = typeof window !== 'undefined'
      ? window.auraWorld || window.spatialWorld || window.BloodAuraWorld || null
      : null;
    for (const host of hosts) {
      if (host.__bloodAuraGestureLab || host.dataset.gestureLabReady === 'true') continue;
      host.dataset.gestureLabReady = 'true';
      host.__bloodAuraGestureLab = mountGestureLab(host, { world });
    }
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot, { once: true });
  else boot();
}

export default mountGestureLab;
