// Blood Aura — demo clip spec 39: Cmd+K Spatial Spotlight, Guided Tour & Shortcuts HUD.
// Opens the live Spatial Spotlight Command Palette, fuzzy-searches "imax" ->
// "solar" -> "track" across modes, WASM worlds, commands and labs, then closes
// the palette and flashes the live Shortcuts & Gesture Cheat Sheet overlay.

export default {
  id: '39-spotlight-cmdk-tour',
  title: 'Cmd+K Spatial Spotlight, Guided Tour & Shortcuts HUD',
  category: 'Productivity',
  summary: 'Instant fuzzy search across all 5 modes, 9 WASM worlds, 24 commands, and 18 interactive labs.',
  path: '/index.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 900,
  posterFrameIndex: 25,
  setupScript: `
    const waitFor = async (check, timeoutMs = 4500) => {
      const start = performance.now();
      while (performance.now() - start < timeoutMs) {
        try {
          const value = check();
          if (value) return value;
        } catch {
          /* keep polling */
        }
        await new Promise((r) => setTimeout(r, 40));
      }
      return null;
    };

    // Center the Spatial Spotlight Command Palette in the 1280x720 frame.
    const styleId = 'clip-fit-39-spotlight-cmdk-tour';
    if (!document.getElementById(styleId)) {
      const style = document.createElement('style');
      style.id = styleId;
      style.textContent = \`
        .cp-root {
          align-items: center !important;
          padding-top: 16px !important;
          padding-bottom: 16px !important;
        }
      \`;
      document.head.appendChild(style);
    }

    window.__clip39 = { paletteReady: false, shortcutsReady: false };

    const trigger = document.getElementById('cmd-palette-trigger');
    if (trigger) trigger.click();
    else document.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', code: 'KeyK', metaKey: true, bubbles: true, cancelable: true }));

    const input = await waitFor(() => {
      const root = document.querySelector('[data-cp-root]');
      const el = document.querySelector('[data-cp-input]');
      return root && !root.hidden && el ? el : null;
    });
    if (input) {
      input.focus();
      window.__clip39.paletteReady = true;
    }
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
  `,
  stepScript: `async (t, frame, total) => {
    const clip = (window.__clip39 = window.__clip39 || {});
    const waitFor = async (check, timeoutMs = 3000) => {
      const start = performance.now();
      while (performance.now() - start < timeoutMs) {
        try {
          const value = check();
          if (value) return value;
        } catch {
          /* keep polling */
        }
        await new Promise((r) => setTimeout(r, 40));
      }
      return null;
    };

    const setPaletteQuery = (value) => {
      const input = document.querySelector('[data-cp-input]');
      if (!input) return;
      const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set;
      if (setter) setter.call(input, value);
      else input.value = value;
      input.dispatchEvent(new Event('input', { bubbles: true }));
    };

    // Scripted keystroke sequence over frames 4..26:
    //   imax  (frames 4..7), hold 8..10
    //   solar (frames 11..15), hold 16..18
    //   track (frames 19..23), hold 24..27
    let query = '';
    if (frame < 4) query = '';
    else if (frame <= 7) query = 'imax'.slice(0, frame - 3);
    else if (frame <= 10) query = 'imax';
    else if (frame <= 15) query = 'solar'.slice(0, frame - 10);
    else if (frame <= 18) query = 'solar';
    else if (frame <= 23) query = 'track'.slice(0, frame - 18);
    else query = 'track';

    if (frame <= 27) {
      if (query !== clip.lastQuery) {
        setPaletteQuery(query);
        clip.lastQuery = query;
      }
      return;
    }

    if (frame === 28) {
      // Close the Spatial Spotlight via Escape, then open the Shortcuts HUD.
      if (!clip.closedPalette) {
        document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', bubbles: true, cancelable: true }));
        const root = document.querySelector('[data-cp-root]');
        if (root) root.hidden = true;
        clip.closedPalette = true;
      }
      const shortcutsTrigger = document.getElementById('shortcuts-trigger');
      if (shortcutsTrigger) shortcutsTrigger.click();
      else document.dispatchEvent(new KeyboardEvent('keydown', { key: '?', code: 'Slash', shiftKey: true, bubbles: true, cancelable: true }));

      await waitFor(() => {
        const backdrop = document.querySelector('[data-kso="backdrop"]');
        const panel = document.querySelector('.kso-panel');
        const filter = document.querySelector('[data-kso="filter"]');
        return backdrop && !backdrop.hidden && panel && filter ? panel : null;
      });
      clip.shortcutsReady = Boolean(document.querySelector('.kso-panel'));
      return;
    }

    // Hold on the live Shortcuts & Gesture Cheat Sheet; keep it focused/live.
    if (frame >= 31 && frame % 4 === 0) {
      const filter = document.querySelector('[data-kso="filter"]');
      if (filter && document.activeElement !== filter) {
        try { filter.blur(); } catch { /* ignore */ }
      }
    }
  }`,
};
