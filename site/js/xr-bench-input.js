import * as abi from '../xr/host/abi.js';

// ── Simulated XREAL Aura input (moving head + dual 26-joint hands) ──────────

function quatYawPitch(yaw, pitch) {
  const cy = Math.cos(yaw / 2);
  const sy = Math.sin(yaw / 2);
  const cp = Math.cos(pitch / 2);
  const sp = Math.sin(pitch / 2);
  // q = qYaw * qPitch
  return [cy * sp, sy * cp, -sy * sp, cy * cp];
}

function quatFromTo(from, to) {
  const dot = from[0] * to[0] + from[1] * to[1] + from[2] * to[2];
  if (dot > 0.99999) return [0, 0, 0, 1];
  const cross = [
    from[1] * to[2] - from[2] * to[1],
    from[2] * to[0] - from[0] * to[2],
    from[0] * to[1] - from[1] * to[0],
  ];
  const q = [cross[0], cross[1], cross[2], 1 + dot];
  const len = Math.hypot(q[0], q[1], q[2], q[3]) || 1;
  return [q[0] / len, q[1] / len, q[2] / len, q[3] / len];
}

function normalize3(v) {
  const len = Math.hypot(v[0], v[1], v[2]) || 1;
  return [v[0] / len, v[1] / len, v[2] / len];
}

const projScratch = new Float32Array(16);
const viewScratch = new Float32Array(16);

function writePerspective(out, fovY, aspect, near, far) {
  const f = 1 / Math.tan(fovY / 2);
  out.fill(0);
  out[0] = f / aspect;
  out[5] = f;
  out[10] = (far + near) / (near - far);
  out[11] = -1;
  out[14] = (2 * far * near) / (near - far);
  return out;
}

function writeView(out, eye, quat) {
  // The view transforms world to head space, so use the inverse orientation.
  const qx = -quat[0], qy = -quat[1], qz = -quat[2], qw = quat[3];
  const r00 = 1 - 2 * (qy * qy + qz * qz);
  const r01 = 2 * (qx * qy - qz * qw);
  const r02 = 2 * (qx * qz + qy * qw);
  const r10 = 2 * (qx * qy + qz * qw);
  const r11 = 1 - 2 * (qx * qx + qz * qz);
  const r12 = 2 * (qy * qz - qx * qw);
  const r20 = 2 * (qx * qz - qy * qw);
  const r21 = 2 * (qy * qz + qx * qw);
  const r22 = 1 - 2 * (qx * qx + qy * qy);
  out[0] = r00; out[1] = r10; out[2] = r20; out[3] = 0;
  out[4] = r01; out[5] = r11; out[6] = r21; out[7] = 0;
  out[8] = r02; out[9] = r12; out[10] = r22; out[11] = 0;
  out[12] = -(r00 * eye[0] + r01 * eye[1] + r02 * eye[2]);
  out[13] = -(r10 * eye[0] + r11 * eye[1] + r12 * eye[2]);
  out[14] = -(r20 * eye[0] + r21 * eye[1] + r22 * eye[2]);
  out[15] = 1;
  return out;
}

writePerspective(projScratch, (70 * Math.PI) / 180, 16 / 10, 0.05, 120);

function writeHead(input, pos, quat) {
  const at = abi.IN_HEAD;
  input[at] = pos[0];
  input[at + 1] = pos[1];
  input[at + 2] = pos[2];
  for (let k = 0; k < 4; k += 1) input[at + 3 + k] = quat[k];

  // Translate along the local X axis after rotation to keep both eyes centred
  // around the head as it moves. The simulated IPD is 64 mm.
  writeView(viewScratch, pos, quat);
  const centre = viewScratch[12];
  for (let i = 0; i < 2; i++) {
    const base = abi.IN_VIEWS + i * abi.VIEW_STRIDE;
    viewScratch[12] = centre + (i === 0 ? 0.032 : -0.032);
    input.set(viewScratch, base);
    input.set(projScratch, base + 16);
  }
}

// Each tracked hand carries 26 skeletal points: root wrist pose (grip/aim) plus
// the 25 ABI finger joints (HAND_JOINTS .. HAND_JOINTS + 25*JOINT_STRIDE).
function writeTrackedHand(input, hand, wristPos, aimTarget, t, side) {
  const base = abi.IN_HANDS + hand * abi.HAND_STRIDE;
  const dir = normalize3([
    aimTarget[0] - wristPos[0],
    aimTarget[1] - wristPos[1],
    aimTarget[2] - wristPos[2],
  ]);
  const quat = quatFromTo([0, 0, -1], dir);

  input[base + abi.HAND_KIND] = abi.HAND_TRACKED_HAND;
  input[base + abi.HAND_TRACKED] = abi.TRACKED_GRIP | abi.TRACKED_AIM | abi.TRACKED_JOINTS;
  input[base + abi.HAND_BUTTONS] = 0;
  input[base + abi.HAND_TRIGGER] = 0;
  input[base + abi.HAND_SQUEEZE] = 0;

  // Wrist joint (joint 0): grip + aim poses.
  for (let k = 0; k < 3; k += 1) {
    input[base + abi.HAND_GRIP + k] = wristPos[k];
    input[base + abi.HAND_AIM + k] = wristPos[k];
  }
  for (let k = 0; k < 4; k += 1) {
    input[base + abi.HAND_GRIP + 3 + k] = quat[k];
    input[base + abi.HAND_AIM + 3 + k] = quat[k];
  }

  // 25 finger joints, animated with a subtle curl so skinning sees real motion.
  for (let j = 0; j < abi.JOINT_COUNT; j += 1) {
    const at = base + abi.HAND_JOINTS + j * abi.JOINT_STRIDE;
    const finger = Math.floor(j / 5);
    const segment = j % 5;
    const curl = Math.sin(t * 2.1 + finger * 0.7 + segment * 0.35) * 0.0025;
    input[at] = wristPos[0] + side * ((finger - 2) * 0.012 + curl);
    input[at + 1] = wristPos[1] + (segment - 2) * 0.006 + Math.cos(t * 1.7 + j * 0.29) * 0.0015;
    input[at + 2] = wristPos[2] - 0.022 - segment * 0.004 + Math.sin(t * 1.3 + j * 0.19) * 0.001;
    input[at + 3] = 0;
    input[at + 4] = 0;
    input[at + 5] = 0;
    input[at + 6] = 1;
    input[at + 7] = 0.009 + Math.abs(curl) * 0.5;
  }
}

export function writeFrameInput(x, t, targetHz) {
  const input = x.input;
  input.fill(0);
  input[abi.IN_TIME] = t;
  input[abi.IN_DT] = 1 / targetHz;
  input[abi.IN_VIEW_COUNT] = 2;
  input[abi.IN_MODE] = abi.MODE_AR;
  input[abi.IN_DEVICE] = abi.DEVICE_ANDROID_XR;
  input[abi.IN_REFRESH_HZ] = targetHz;
  input[abi.IN_BLEND] = abi.BLEND_ADDITIVE;
  input[abi.IN_BEAT] = abi.NO_BEAT;

  // Moving 6DoF head: small translation + yaw/pitch sway like a comfortable user.
  const yaw = Math.sin(t * 1.9) * 0.24 + Math.sin(t * 0.73) * 0.07;
  const pitch = Math.sin(t * 1.3 + 0.4) * 0.085;
  const headPos = [
    Math.sin(t * 1.1) * 0.075,
    1.6 + Math.sin(t * 1.6) * 0.024,
    Math.cos(t * 0.9) * 0.038,
  ];
  writeHead(input, headPos, quatYawPitch(yaw, pitch));

  // Dual tracked hands, each moving independently with a full 26-joint skeleton.
  const leftPos = [
    -0.26 - Math.sin(t * 1.4) * 0.05,
    1.36 + Math.sin(t * 1.9) * 0.04,
    -0.34 + Math.cos(t * 1.2) * 0.03,
  ];
  const rightPos = [
    0.26 + Math.sin(t * 1.5 + 0.6) * 0.05,
    1.38 + Math.sin(t * 1.8 + 0.5) * 0.04,
    -0.34 + Math.cos(t * 1.3 + 0.3) * 0.03,
  ];
  const leftAim = [
    0.06 + Math.sin(t * 1.2) * 0.18,
    1.34 + Math.cos(t * 1.3) * 0.12,
    -1.8,
  ];
  const rightAim = [
    -0.06 + Math.sin(t * 1.1 + 1.0) * 0.18,
    1.34 + Math.cos(t * 1.4 + 1.0) * 0.12,
    -1.8,
  ];
  writeTrackedHand(input, 0, leftPos, leftAim, t, -1);
  writeTrackedHand(input, 1, rightPos, rightAim, t, 1);
}
