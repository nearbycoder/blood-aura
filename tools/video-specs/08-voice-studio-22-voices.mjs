// Blood Aura — demo clip spec 08: NeuTTS Mini 1 · 22 Voices & 9 Languages Studio.
// Drives the interactive Voice Studio audition grid: filters languages and
// selects voice cards at frames 6 / 16 / 26 / 34 while the waveform streams.

export const stepScript = `
  (t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;
    const click = (selector) => {
      const el = stage.querySelector(selector);
      if (el) el.click();
      return Boolean(el);
    };
    const audition = () => click('[data-vs-play]');

    if (frame === 0) {
      const grid = stage.querySelector('.vs-audition-grid');
      if (grid) {
        const top = grid.getBoundingClientRect().top + window.scrollY - 132;
        window.scrollTo({ top: Math.max(0, top), behavior: 'instant' });
      }
    }

    if (frame === 1) audition();

    if (frame === 6) {
      click('[data-vs-lang="fr"]');
      click('[data-vs-voice="remy"]');
      audition();
    }

    if (frame === 16) {
      click('[data-vs-lang="ja"]');
      click('[data-vs-voice="haruka"]');
      audition();
    }

    if (frame === 26) {
      click('[data-vs-lang="ko"]');
      click('[data-vs-voice="minji"]');
      audition();
    }

    if (frame === 34) {
      click('[data-vs-lang="all"]');
      click('[data-vs-voice="mei"]');
      audition();
    }
  }
`;

const spec = {
  id: '08-voice-studio-22-voices',
  title: 'NeuTTS Mini 1 — 22 Voices & 9 Languages Studio',
  category: 'Voice & AI',
  summary: 'Explore all 22 stock voices across 9 languages plus 5-to-8 second on-device voice cloning.',
  path: '/__studio.html?title=NeuTTS+Voice+Studio',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 37,
  mountLab: {
    modulePath: './js/voice-studio.js',
    exportName: 'mountVoiceStudio',
    options: {},
  },
  stepScript,
};

export default spec;
