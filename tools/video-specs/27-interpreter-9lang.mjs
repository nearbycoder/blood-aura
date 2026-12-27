// Blood Aura — demo clip spec 27: 9-Language Live Interpreter & 0.4ms Offline NLU.
// Mounts the interactive interpreter demo and steps through guest languages
// (Japanese, French, Spanish, German) with phrasebook and offline NLU chips.

export const stepScript = `
  (t, frame, total) => {
    const stage = document.getElementById('studio-stage');
    if (!stage) return;

    const click = (selector) => {
      const el = stage.querySelector(selector);
      if (el && typeof el.click === 'function') el.click();
      return Boolean(el);
    };

    const setGuestLanguage = (code) => {
      const select = stage.querySelector('[data-int-lang="guest"]');
      if (!select) return false;
      select.value = code;
      select.dispatchEvent(new Event('change', { bubbles: true }));
      return true;
    };

    // Frame 5 — Japanese guest: phrasebook chip "Hello" / "Where is the gate?"
    if (frame === 5) {
      click('[data-int-tab="interpreter"]');
      setGuestLanguage('ja');
      click('[data-int-sample="where-is-gate"]');
    }

    // Frame 15 — French guest: phrasebook chip "Table for two, please"
    if (frame === 15) {
      setGuestLanguage('fr');
      click('[data-int-sample="table-for-two"]');
    }

    // Frame 25 — Spanish guest: phrasebook chip "Where is the restroom?"
    if (frame === 25) {
      setGuestLanguage('es');
      click('[data-int-sample="where-is-bathroom"]');
    }

    // Frame 34 — German guest: phrasebook chip "Thank you"
    if (frame === 34) {
      setGuestLanguage('de');
      click('[data-int-sample="thank-you"]');
    }

    // Frame 35 — tap an offline NLU chip (switches to Airplane-Mode NLU panel)
    if (frame === 35) {
      click('[data-int-nlu-sample="0"]');
    }

    // Frame 39 — run a second offline NLU chip to show compound command parsing
    if (frame === 39) {
      click('[data-int-nlu-sample="2"]');
    }
  }
`;

const spec = {
  id: '27-interpreter-9lang',
  title: '9-Language Live Interpreter & 0.4ms Offline NLU',
  category: 'Voice & AI',
  summary: 'Face-to-face bilingual HUD subtitles across 9 NeuTTS Mini 1 languages plus zero-network NLU.',
  path: '/__studio.html?title=9-Language+Interpreter',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  posterFrameIndex: 28,
  mountLab: {
    modulePath: './js/interpreter-demo.js',
    exportName: 'mountInterpreterDemo',
    options: {},
  },
  setupScript: `
    const styleId = 'clip-fit-27-interpreter-9lang';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        html, body { height: 100% !important; overflow: hidden !important; }
        #studio-stage { width: 1240px !important; margin: 12px auto 0 !important; padding: 0 !important; }
        .int-widget { border-radius: 18px !important; }
        .int-head { padding: 14px 20px 12px !important; }
        .int-tabs { padding: 8px 20px 0 !important; }
        .int-panel { padding: 14px 20px 16px !important; gap: 10px !important; }
        .int-hud-stage { padding: 12px 14px !important; }
        .int-airplane-bar { padding: 9px 12px !important; }
        .int-nlu-output { padding: 9px 12px !important; gap: 7px !important; }
        .int-json { max-height: 132px !important; font-size: 10px !important; line-height: 1.35 !important; padding: 7px 10px !important; }
        .int-footnote { display: none !important; }
      \`;
      document.head.appendChild(style);
    }

    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  `,
  stepScript,
};

export default spec;
