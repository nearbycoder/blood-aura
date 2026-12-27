// Blood Aura — Demo Clip Spec 09: 26-Joint Bare-Hand Gesture Lab
// Cycles through the interactive gesture cards so the articulated 26-joint
// skeleton animates across pinch-drag, left palm-up radial wheel, and
// two-hand IMAX screen pull & bend.

export default {
  id: '09-gesture-26joint-lab',
  title: '26-Joint Bare-Hand Gesture Lab',
  category: 'Spatial OS',
  summary: 'Pinch-drag, two-hand screen curving, palm-up radial dock, and gaze+pinch targeting.',
  path: '/__studio.html?title=26-Joint+Gesture+Lab',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 18,
  mountLab: {
    modulePath: './js/gesture-lab.js',
    exportName: 'mountGestureLab',
    options: {},
  },
  setupScript: `
    const stage = document.getElementById('studio-stage');
    if (stage) window.scrollTo(0, 0);
  `,
  stepScript: `(t, frame, total) => {
    const schedule = {
      4: 'pinch',
      14: 'radial',
      24: 'two_hand',
      34: 'pinch',
    };
    const gestureId = schedule[frame];
    if (!gestureId) return;
    const host = document.getElementById('studio-stage');
    if (!host) return;
    const button = host.querySelector('[data-glab-card="' + gestureId + '"]');
    if (button) button.click();
  }`,
};
