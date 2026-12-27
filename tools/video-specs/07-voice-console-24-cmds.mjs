// Blood Aura demo clip spec — Voice Console & 24 Spatial Tools.
// Captures #voice-console centered in the viewport while three distinct
// natural-language prompts run through the OpenAI Subscription tool loop and
// NeuTTS Mini 1 local reply pipeline.

export default {
  id: '07-voice-console-24-cmds',
  title: 'NeuTTS Voice Console & 24 Spatial Tools',
  category: 'Voice & AI',
  summary: '47ms on-device NeuTTS Mini 1 synthesis paired with OpenAI PKCE natural-language spatial commands.',
  path: '/index.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.8,
  posterFrameIndex: 38,

  setupScript: `
    const consoleEl = document.getElementById('voice-console');
    if (!consoleEl) throw new Error('#voice-console not found');

    // Make sure any scroll-reveal wrapper is visible before positioning.
    const revealHost = consoleEl.closest('[data-reveal]');
    if (revealHost) revealHost.classList.add('is-visible');

    consoleEl.scrollIntoView({ behavior: 'instant', block: 'center' });

    // Keep the console fully clear of the fixed site navigation.
    const nav = document.getElementById('site-nav');
    const navBottom = nav ? nav.getBoundingClientRect().bottom : 0;
    const rect = consoleEl.getBoundingClientRect();
    const desiredTop = Math.max(12, navBottom + 10);
    if (rect.top < desiredTop) {
      window.scrollBy(0, rect.top - desiredTop);
    }

    // Let the reveal transition and layout settle.
    await new Promise((resolve) => setTimeout(resolve, 950));
  `,

  stepScript: `(t, frame) => {
    const prompts = document.getElementById('voice-prompts');
    if (!prompts) return;
    const chips = Array.from(prompts.querySelectorAll('.prompt-chip'));
    const schedule = { 4: 0, 18: 3, 32: 4 };
    if (!(frame in schedule)) return;
    const chip = chips[schedule[frame]];
    if (!chip) return;
    chip.click();
  }`,
};
