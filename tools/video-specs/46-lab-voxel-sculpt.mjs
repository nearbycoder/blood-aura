// Video capture spec 46 — 3D Voxel & CAD Turntable Sculptor Lab
// Mounts the live Aura Studio 3D voxel sculpt lab and choreographs template
// switches, X/Z mirror symmetry, neon material swaps, mirrored voxel sculpting,
// and undo/redo while the additive turntable auto-orbits.

const VOXEL_FIT_CSS = [
  'html, body { margin: 0 !important; padding: 0 !important; height: 100% !important; overflow: hidden !important; background: #03050b !important; }',
  '#studio-stage { width: 1280px !important; height: 720px !important; margin: 0 !important; padding: 0 !important; overflow: hidden !important; }',

  /* Full-bleed 1280x720 lab: header on top, stage left, controls + blueprint right. */
  '.vsl {',
  '  width: 1280px !important;',
  '  height: 720px !important;',
  '  box-sizing: border-box !important;',
  '  border-radius: 0 !important;',
  '  border: 0 !important;',
  '  padding: 12px 16px 12px !important;',
  '  gap: 10px 14px !important;',
  '  display: grid !important;',
  '  grid-template-columns: minmax(0, 1fr) 432px !important;',
  '  grid-template-rows: auto auto minmax(0, 1fr) !important;',
  '  grid-template-areas: "head head" "stage panel" "stage export" !important;',
  '  overflow: hidden !important;',
  '}',
  '.vsl > .vsl-head { grid-area: head; align-items: center !important; flex-wrap: nowrap !important; gap: 12px !important; }',
  '.vsl .vsl-head > div { min-width: 0; flex: 1 1 auto; }',
  '.vsl .vsl-kicker { font-size: 9.5px !important; letter-spacing: 0.17em !important; margin-bottom: 4px !important; }',
  '.vsl .vsl-title { font-size: 25px !important; line-height: 1.04 !important; white-space: nowrap; }',
  '.vsl .vsl-sub { margin-top: 4px !important; max-width: none !important; font-size: 10.8px !important; line-height: 1.4 !important; }',
  '.vsl .vsl-launch { flex: none; padding: 9px 14px !important; font-size: 11.5px !important; }',

  /* Turntable stage */
  '.vsl > .vsl-stage { grid-area: stage; display: flex !important; min-height: 0 !important; border-radius: 16px !important; }',
  '.vsl .vsl-canvas { width: 100% !important; height: 100% !important; flex: 1 1 auto !important; min-height: 0 !important; }',
  '.vsl .vsl-readout { top: 10px !important; left: 10px !important; padding: 5px 10px !important; font-size: 10.5px !important; }',
  '.vsl .vsl-tip { right: 10px !important; bottom: 8px !important; font-size: 9.5px !important; }',

  /* Control deck */
  '.vsl > .vsl-panel { grid-area: panel; grid-template-columns: repeat(2, minmax(0, 1fr)) !important; gap: 9px 10px !important; padding: 11px 12px !important; border-radius: 14px !important; align-content: start !important; }',
  '.vsl .vsl-panel > .vsl-group:first-child { grid-column: 1 / -1; }',
  '.vsl .vsl-group { gap: 5px !important; }',
  '.vsl .vsl-label { font-size: 8.8px !important; letter-spacing: 0.12em !important; }',
  '.vsl .vsl-swatches { gap: 6px !important; }',
  '.vsl .vsl-swatch { flex: 1 1 0; justify-content: center; padding: 7px 8px !important; font-size: 11px !important; }',
  '.vsl .vsl-toggle, .vsl .vsl-btn { padding: 8px 9px !important; font-size: 10.5px !important; }',
  '.vsl .vsl-select { padding: 8px 9px !important; font-size: 11px !important; }',
  '.vsl .vsl-range { height: 18px !important; margin: 0 !important; }',
  '.vsl .vsl-actions .vsl-row { gap: 6px !important; }',

  /* Blueprint JSON inspector */
  '.vsl > .vsl-export { grid-area: export; min-height: 0 !important; grid-template-rows: auto minmax(0, 1fr) !important; gap: 6px !important; }',
  '.vsl .vsl-export-head { font-size: 8.8px !important; letter-spacing: 0.12em !important; }',
  '.vsl .vsl-json { height: 100% !important; min-height: 0 !important; max-height: none !important; resize: none !important; padding: 10px 11px !important; font-size: 9.2px !important; line-height: 1.42 !important; white-space: pre; overflow: auto; }',

  /* Capture-only sculpt cursor */
  '.vsl46-cursor { position: absolute; left: 0; top: 0; width: 22px; height: 22px; margin: -11px 0 0 -11px; border-radius: 50%; border: 2px solid #ffffff; box-shadow: 0 0 0 4px rgba(56, 189, 248, 0.28), 0 0 18px rgba(56, 189, 248, 0.95); pointer-events: none; opacity: 0; z-index: 5; }',
  '.vsl46-cursor.is-on { opacity: 1; animation: vsl46-ping 240ms ease-out both; }',
  '@keyframes vsl46-ping { 0% { transform: scale(1.35); } 100% { transform: scale(0.8); } }',
].join('\n');

export default {
  id: '46-lab-voxel-sculpt',
  title: '3D Voxel & CAD Turntable Sculptor Lab',
  category: 'Blood XR Worlds',
  summary: 'Additive-optics 3D voxel sculptor with X/Z symmetry mirroring, neon materials, undo/redo, and JSON blueprints.',
  path: '/__studio.html?title=Voxel+Sculpt+Lab',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 700,
  posterFrameIndex: 37,
  mountLab: {
    module: './js/voxel-sculpt-lab.js',
    modulePath: './js/voxel-sculpt-lab.js',
    exportName: 'mountVoxelSculptLab',
    options: {},
  },
  setupScript: `
    const stage = document.getElementById('studio-stage');
    if (!stage) throw new Error('Missing #studio-stage');
    window.scrollTo(0, 0);

    const styleId = 'clip-fit-46-lab-voxel-sculpt';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = ${JSON.stringify(VOXEL_FIT_CSS)};
      document.head.appendChild(style);
    }

    const root = stage.querySelector('[data-voxel-root]');
    if (!root) throw new Error('Voxel Sculpt Lab did not mount');
    const stageBox = root.querySelector('.vsl-stage') || root;
    if (!stageBox.querySelector('.vsl46-cursor')) {
      const cursor = document.createElement('div');
      cursor.className = 'vsl46-cursor';
      cursor.setAttribute('aria-hidden', 'true');
      stageBox.appendChild(cursor);
    }

    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));

    const controller = window.__studioController;
    if (controller && typeof controller.render === 'function') controller.render();
  `,
  stepScript: `(t, frame, total) => {
    const host = document.getElementById('studio-stage');
    if (!host) return;
    const root = host.querySelector('[data-voxel-root]');
    const ctrl = window.__studioController;
    if (!root || !ctrl) return;
    const cursor = root.querySelector('.vsl46-cursor');
    if (cursor) cursor.classList.remove('is-on');

    const clickIn = (selector) => {
      const el = root.querySelector(selector);
      if (el && !el.disabled && typeof el.click === 'function') {
        el.click();
        return true;
      }
      return false;
    };
    const setTemplate = (name) => {
      const sel = root.querySelector('[data-voxel-template]');
      if (!sel) return;
      sel.value = name;
      sel.dispatchEvent(new Event('change', { bubbles: true }));
    };
    const setLayer = (y) => {
      const range = root.querySelector('[data-voxel-layer]');
      if (!range) return;
      range.value = String(y);
      range.dispatchEvent(new Event('input', { bubbles: true }));
    };

    const ping = (gx, gy, gz) => {
      const canvas = root.querySelector('[data-voxel-canvas]');
      const box = root.querySelector('.vsl-stage');
      if (!canvas || !box || !cursor) return;
      const rect = canvas.getBoundingClientRect();
      const srect = box.getBoundingClientRect();
      const st = ctrl.getState();
      const size = st.size;
      const c = (size - 1) / 2;
      const yaw = st.yaw;
      const pitch = st.pitch;
      const cy = Math.cos(yaw), sy = Math.sin(yaw);
      const cp = Math.cos(pitch), sp = Math.sin(pitch);
      const px = gx - c, py = gy - c, pz = gz - c;
      const right = px * cy - pz * sy;
      const up = -px * sy * sp + py * cp - pz * cy * sp;
      const scale = Math.min(rect.width / (size * 2.15), rect.height / (size * 1.95));
      const sx = rect.width / 2 + right * scale;
      const sy2 = rect.height * 0.56 + (-up) * scale;
      cursor.style.left = (rect.left - srect.left + sx) + 'px';
      cursor.style.top = (rect.top - srect.top + sy2) + 'px';
      cursor.classList.add('is-on');
    };

    const sculpt = (x, y, z) => {
      if (typeof ctrl.placeVoxel === 'function') {
        ctrl.placeVoxel(x, y, z);
        ping(x, y, z);
      }
    };

    switch (frame) {
      // Template switch #1: Cyber Arch -> Prism Cube.
      case 3:
        setTemplate('Prism Cube');
        break;
      // Crimson swatch + enable X mirror.
      case 6:
        clickIn('[data-voxel-material="crimson"]');
        clickIn('[data-voxel-mirror="x"]');
        break;
      // Enable Z mirror for full X/Z quad symmetry.
      case 8:
        clickIn('[data-voxel-mirror="z"]');
        break;
      // Template switch #2: Clear Grid (keeps crimson + X/Z mirror active).
      case 10:
        setTemplate('Clear Grid');
        break;
      // Sculpt layer 0: crimson corner ring, mirrored x4 each.
      case 12:
        sculpt(1, 0, 1);
        break;
      case 14:
        sculpt(2, 0, 2);
        break;
      case 16:
        clickIn('[data-voxel-material="cyan"]');
        sculpt(3, 0, 3);
        break;
      // Layer 1: violet inner tier.
      case 18:
        setLayer(1);
        clickIn('[data-voxel-material="violet"]');
        break;
      case 20:
        sculpt(2, 1, 2);
        break;
      case 22:
        sculpt(3, 1, 3);
        break;
      // Layer 2: gold crown cap.
      case 24:
        setLayer(2);
        clickIn('[data-voxel-material="gold"]');
        break;
      case 26:
        sculpt(3, 2, 3);
        break;
      // Undo removes the gold cap, redo restores it.
      case 28:
        clickIn('[data-voxel-undo]');
        break;
      case 31:
        clickIn('[data-voxel-redo]');
        break;
      // Final gold corner studs on the crown tier.
      case 33:
        sculpt(2, 2, 2);
        break;
      default:
        break;
    }
  }`,
};
