// Video capture spec 40 — Developer Docs Hub & Grade A+ Security Guides.
// Scrolls #docs-guides into a compact 720p viewport, types "security" to
// filter the engineering library to the Wave 11 hardening guide, clears the
// query, then steps through Blood XR, Voice AI, and All category filters.

export default {
  id: '40-docs-hub-security-suite',
  title: '16-Guide Architecture Hub & Grade A+ Security Docs',
  category: 'Developer',
  summary: 'Searchable engineering documentation hub covering hardware, Vulkan, NeuTTS, security, and PWA.',
  path: '/docs.html',
  width: 1280,
  height: 720,
  fps: 12,
  durationSec: 3.5,
  settleMs: 800,
  posterFrameIndex: 13,
  setupScript: `
    const section = document.getElementById('docs-guides');
    if (!section) throw new Error('Missing #docs-guides section');
    const nav = document.getElementById('site-header');

    document.documentElement.style.scrollBehavior = 'auto';

    // Compact the docs library so the search bar, category filters, results
    // count, and guide cards all fill the 1280x720 capture viewport cleanly.
    const style = document.createElement('style');
    style.id = 'clip-40-docs-hub-layout';
    style.textContent = \`
      html { scroll-behavior: auto !important; }
      #docs-guides {
        padding-top: 14px !important;
        padding-bottom: 0 !important;
        border-top: 0 !important;
        box-sizing: border-box !important;
        min-height: calc(100vh - 74px) !important;
      }
      #docs-guides .docs-section-head {
        margin-bottom: 10px !important;
        max-width: 860px !important;
      }
      #docs-guides .docs-section-head .kicker {
        margin-bottom: 4px !important;
        font-size: 9px !important;
      }
      #docs-guides .docs-section-head h2 {
        font-size: 26px !important;
        line-height: 1.08 !important;
        letter-spacing: -0.025em !important;
      }
      #docs-guides .docs-section-head p {
        margin-top: 4px !important;
        font-size: 12.5px !important;
        line-height: 1.4 !important;
      }
      #docs-guides .docs-toolbar {
        padding: 9px 11px !important;
        gap: 8px !important;
        border-radius: 16px !important;
      }
      #docs-guides .docs-search-wrap { flex: 1 1 250px !important; min-width: 220px !important; }
      #docs-guides .docs-search-input {
        padding: 8px 12px 8px 36px !important;
        font-size: 13px !important;
      }
      #docs-guides .docs-search-wrap svg { left: 12px !important; width: 15px !important; height: 15px !important; }
      #docs-guides .docs-filters { gap: 5px !important; }
      #docs-guides .docs-filter {
        padding: 6px 9px !important;
        font-size: 10.5px !important;
      }
      #docs-guides .docs-results-row {
        margin: 8px 2px 10px !important;
      }
      #docs-guides .docs-results-count { font-size: 11.5px !important; }
      #docs-guides .docs-grid {
        gap: 12px !important;
        grid-template-columns: repeat(3, minmax(0, 1fr)) !important;
      }
      #docs-guides .docs-card {
        padding: 13px 15px !important;
        gap: 7px !important;
        border-radius: 16px !important;
      }
      #docs-guides .docs-card h3 { font-size: 16.5px !important; line-height: 1.12 !important; }
      #docs-guides .docs-card-summary {
        font-size: 11.5px !important;
        line-height: 1.42 !important;
        display: -webkit-box !important;
        -webkit-line-clamp: 2 !important;
        -webkit-box-orient: vertical !important;
        overflow: hidden !important;
      }
      #docs-guides .docs-specs { gap: 4px !important; margin-top: 0 !important; }
      #docs-guides .docs-specs li { padding: 3px 6px !important; font-size: 9px !important; }
      #docs-guides .docs-card-link { padding-top: 3px !important; font-size: 11.5px !important; }
    \`;
    document.head.appendChild(style);

    const waitFrames = (n) => new Promise((resolve) => {
      let left = n;
      const tick = () => (--left <= 0 ? resolve() : requestAnimationFrame(tick));
      requestAnimationFrame(tick);
    });

    await waitFrames(2);

    // Align #docs-guides directly beneath the sticky site navigation.
    const navHeight = nav ? nav.getBoundingClientRect().height : 70;
    const targetTop = section.getBoundingClientRect().top + window.scrollY - navHeight - 4;
    window.scrollTo(0, Math.max(0, targetTop));
    await waitFrames(2);

    const searchInput = document.getElementById('docs-search');
    if (searchInput) searchInput.blur();
  `,
  stepScript: `(t, frame) => {
    const searchInput = document.getElementById('docs-search');
    const clickFilter = (category) => {
      const btn = document.querySelector('[data-category-filter="' + category + '"]');
      if (btn && typeof btn.click === 'function') btn.click();
    };

    const query = 'security';
    const typeStart = 5;

    // Frames 5–12 — progressively type "security" into the live search box.
    if (frame >= typeStart && frame < typeStart + query.length) {
      if (searchInput) {
        if (frame === typeStart) searchInput.focus();
        searchInput.value = query.slice(0, frame - typeStart + 1);
        searchInput.dispatchEvent(new Event('input', { bubbles: true }));
      }
    }

    // Frame 15 — clear the search so all 16 guides return.
    if (frame === 15 && searchInput) {
      searchInput.value = '';
      searchInput.dispatchEvent(new Event('input', { bubbles: true }));
      searchInput.blur();
    }

    // Frame 25 — filter to Blood XR guides.
    if (frame === 25) clickFilter('xr');

    // Frame 30 — filter to Voice AI guides.
    if (frame === 30) clickFilter('voice');

    // Frame 34 — return to the full All filter.
    if (frame === 34) clickFilter('all');
  }`,
};
