// Blood Aura — Video Capture Spec 35: Optical IPD & Prescription Calibration
// Mounts the smart-home calibration lab, switches to the Optical Calibration
// tab, scrolls it into the 720p viewport, then sweeps the IPD slider
// 56 → 72 → 64 mm, moves eye relief, and enables prescription inserts with
// asymmetric left/right diopters while the binocular Vernier preview updates.

export default {
  id: '35-optical-ipd-calibration',
  title: 'IPD, Eye Relief & Prescription Optical Calibration',
  category: 'Hardware',
  summary: '52-to-78mm IPD alignment, prescription insert HUD padding, and 32-PPD eye-box comfort scoring.',
  path: '/__studio.html?title=Optical+Calibration+Wizard',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 34,
  mountLab: {
    modulePath: './js/smarthome-calibration-demo.js',
    exportName: 'mountSmartHomeCalibrationDemo',
    options: {},
  },
  setupScript: `
    const controller = window.__studioController;
    if (controller && typeof controller.setTab === 'function') {
      controller.setTab('optics');
    } else {
      const opticsTab = document.querySelector('#studio-stage [data-shc-tab="optics"]');
      if (opticsTab) opticsTab.click();
    }
    // Compact the lab header at runtime so title, tabs and the full optics
    // panel fill the 720p viewport without clipping.
    const style = document.createElement('style');
    style.textContent = [
      '#studio-stage { margin: 10px auto !important; }',
      '#studio-stage .shc-lab { gap: 10px !important; padding: 16px !important; }',
      '#studio-stage .shc-eyebrow, #studio-stage .shc-subtitle, #studio-stage .shc-spec-pill { display: none !important; }',
      '#studio-stage .shc-top-copy { max-width: none !important; }',
      '#studio-stage .shc-title { margin: 0 !important; font-size: 19px !important; }',
    ].join('\\n');
    document.head.appendChild(style);
    window.scrollTo(0, 0);
  `,
  stepScript: `(t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;

    const clamp = (v, min, max) => Math.min(max, Math.max(min, v));
    const smooth = (p) => {
      const x = clamp(p, 0, 1);
      return x * x * (3 - 2 * x);
    };
    const seg = (f, start, end) => smooth((f - start) / (end - start));

    const setRange = (selector, value) => {
      const el = stage.querySelector(selector);
      if (!el) return;
      el.value = String(value);
      el.dispatchEvent(new Event('input', { bubbles: true }));
    };

    // IPD: 64 → 56 mm (frames 0–3), 56 → 72 mm (frames 3–13), 72 → 64 mm (frames 13–21).
    let ipdMm = 64;
    if (frame <= 3) {
      ipdMm = 64 - 8 * seg(frame, 0, 3);
    } else if (frame <= 13) {
      ipdMm = 56 + 16 * seg(frame, 3, 13);
    } else if (frame <= 21) {
      ipdMm = 72 - 8 * seg(frame, 13, 21);
    } else {
      ipdMm = 64;
    }
    setRange('#shc-ipd', Math.round(ipdMm * 2) / 2);

    // Eye relief: 18 → 22.5 mm across frames 21–31, then settles at 22 mm.
    let eyeReliefMm = 18;
    if (frame >= 21 && frame <= 31) {
      eyeReliefMm = 18 + 4.5 * seg(frame, 21, 31);
    } else if (frame > 31) {
      eyeReliefMm = 22.5 - 0.5 * seg(frame, 31, 38);
    }
    setRange('#shc-er', Math.round(eyeReliefMm * 2) / 2);

    // Toggle prescription inserts ON at frame 25, once.
    const rx = stage.querySelector('#shc-rx');
    if (frame >= 25 && rx && !rx.checked) {
      rx.click();
    }

    // Asymmetric diopters ramp in across frames 27–38: left −3.5 D, right −0.5 D.
    if (frame >= 27) {
      const d = seg(frame, 27, 38);
      setRange('#shc-left-d', Math.round((-3.5 * d) * 4) / 4);
      setRange('#shc-right-d', Math.round((-0.5 * d) * 4) / 4);
    }
  }`,
};
