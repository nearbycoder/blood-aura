// Blood Aura — marketing site bootstrap.
// Wires the shared SpatialWorld into the hero mirror, the full interactive playground,
// the voice-to-voice console, and the story sections around them.

import { SpatialWorld } from './world.js';
import { SpatialStage, PlaygroundUI } from './simulator.js';
import { VoiceConsole } from './voice-console.js';
import { mountHero, mountExplorer, mountBenches, mountTitlesRail, mountJumpLinks, settleOn, whenNear } from './home.js';
import { createSpatialAudio } from './spatial-audio.js';
import { mountExperienceDemos } from './experience-demos.js';
import { mountGestureLab } from './gesture-lab.js';
import { mountVoiceStudio } from './voice-studio.js';
import { mountArchitectureExplorer } from './architecture-explorer.js';
import { mountShowcaseExtras } from './showcase-extras.js';
import {
  VOICES,
  LANGUAGES,
  VOICE_BY_ID,
  WORLD_BY_ID,
  THEMES,
  voicesForLanguage,
  LOCALE_LABELS,
} from './protocol-data.js';

const $ = (id) => document.getElementById(id);

const OPTICS_COPY = {
  additive: {
    label: 'ADDITIVE · XREAL AURA',
    caption:
      'On XREAL Aura, #000000 adds zero light — so pure black renders completely transparent. Only luminous pixels exist: thin neon rims, crisp typography and floating glass over the real room. That is why Blood Aura never draws opaque drop shadows or heavy slabs.',
  },
  vr: {
    label: 'OPAQUE · STANDARD VR',
    caption:
      'Standard VR panels are opaque slabs: every dark pixel blocks the world behind it. The room disappears, depth cues collapse, and even a “floating” window feels like a wall. Blood Aura puts luminous glass on real optics instead.',
  },
};

function escapeHtml(value) {
  return String(value).replace(/[&<>"']/g, (ch) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]));
}

function copyWithFallback(text) {
  try {
    if (typeof document !== 'undefined') {
      const area = document.createElement('textarea');
      area.value = text;
      area.setAttribute('readonly', '');
      area.style.position = 'fixed';
      area.style.opacity = '0';
      document.body.appendChild(area);
      area.select();
      const ok = document.execCommand('copy');
      area.remove();
      return ok;
    }
  } catch {
    /* ignore */
  }
  return false;
}

function boot() {
  const reducedMotion = Boolean(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);
  const world = new SpatialWorld();

  // ── Theme sync on the root element (CSS tokens follow the spatial glass theme) ──
  const applyTheme = () => {
    document.documentElement.dataset.auraTheme = world.theme;
  };
  applyTheme();
  world.subscribe(applyTheme);

  // ── Live stages: full interactive playground + passive hero mirror ──
  const stageRoot = $('sim-stage');
  const simStage = new SpatialStage($('sim-canvas'), world, { interactive: true, root: stageRoot });
  const heroCanvas = $('hero-canvas');
  // The hero room is its own world, so the poster never disturbs the playground.
  const heroWorld = new SpatialWorld();
  const finePointer = window.matchMedia?.('(pointer: fine)').matches ?? true;
  const heroStage = heroCanvas
    ? new SpatialStage(heroCanvas, heroWorld, {
        interactive: finePointer,
        wheel: false,
        compact: true,
        dprCap: 1.6,
        root: heroCanvas.closest('[data-stage-root]') || heroCanvas.parentElement,
      })
    : null;

  const voiceConsole = new VoiceConsole(world);
  const ui = new PlaygroundUI(world, simStage, { onVoiceFocus: () => voiceConsole.focus() });

  simStage.start();
  heroStage?.start();

  const hero = mountHero({ world: heroWorld, reducedMotion });
  mountExplorer({ reducedMotion });
  mountTitlesRail({ reducedMotion });

  // ── Navigation ──
  const nav = $('site-nav');
  const navToggle = $('nav-toggle');
  const navLinks = $('nav-links');
  const setNavOpen = (open) => {
    nav?.classList.toggle('is-open', open);
    navToggle?.setAttribute('aria-expanded', String(open));
  };
  navToggle?.addEventListener('click', (event) => {
    event.stopPropagation();
    setNavOpen(!nav?.classList.contains('is-open'));
  });
  navLinks?.addEventListener('click', (event) => {
    if (event.target instanceof Element && event.target.closest('a')) setNavOpen(false);
  });
  document.addEventListener('click', (event) => {
    if (nav?.classList.contains('is-open') && !(event.target instanceof Element && event.target.closest('#site-nav'))) setNavOpen(false);
  });
  document.addEventListener('keydown', (event) => {
    if (event.key === 'Escape') setNavOpen(false);
  });
  const onScroll = () => nav?.classList.toggle('is-scrolled', window.scrollY > 14);
  window.addEventListener('scroll', onScroll, { passive: true });
  onScroll();

  // ── Scroll helpers ──
  const scrollToPlayground = ({ focus = true, toast = null } = {}) => {
    const target = $('playground');
    if (!target) return;
    target.scrollIntoView({ behavior: reducedMotion ? 'auto' : 'smooth', block: 'start' });
    const delay = reducedMotion ? 30 : 560;
    window.setTimeout(() => {
      if (focus) simStage.focus();
      if (toast) ui.toast(toast);
    }, delay);
  };

  for (const button of document.querySelectorAll('[data-launch-live]')) {
    button.addEventListener('click', (event) => {
      event.preventDefault();
      // Carry whatever room the visitor was looking at into the simulator.
      if (hero && button.closest('#top') && hero.getMode() !== world.mode) world.execute('switch_mode', { mode: hero.getMode() }, { source: 'ui' });
      scrollToPlayground({ focus: true, toast: 'Live space ready — drag a panel, try a hand tool, or say what you want.' });
    });
  }

  // ── Reveal-on-scroll ──
  const revealEls = [...document.querySelectorAll('[data-reveal]')];
  if (reducedMotion || !('IntersectionObserver' in window)) {
    revealEls.forEach((el) => el.classList.add('is-visible'));
  } else {
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          if (entry.isIntersecting) {
            entry.target.classList.add('is-visible');
            observer.unobserve(entry.target);
          }
        }
      },
      { threshold: 0.06, rootMargin: '0px 0px -4% 0px' },
    );
    const revealInView = () => {
      const vh = window.innerHeight || 900;
      for (const el of revealEls) {
        const rect = el.getBoundingClientRect();
        if (rect.top < vh * 1.1 && rect.bottom > -50) {
          el.classList.add('is-visible');
          observer.unobserve(el);
        }
      }
    };
    revealEls.forEach((el) => observer.observe(el));
    revealInView();
    window.addEventListener('hashchange', () => window.setTimeout(revealInView, 40));
    // Safety net: never leave content hidden if the observer misses an edge case.
    window.setTimeout(() => revealEls.forEach((el) => el.classList.add('is-visible')), 900);
  }

  // ── Pointer spotlight for cards ──
  for (const card of document.querySelectorAll('.spotlight')) {
    card.addEventListener('pointermove', (event) => {
      const rect = card.getBoundingClientRect();
      if (!rect.width || !rect.height) return;
      card.style.setProperty('--mx', `${(((event.clientX - rect.left) / rect.width) * 100).toFixed(1)}%`);
      card.style.setProperty('--my', `${(((event.clientY - rect.top) / rect.height) * 100).toFixed(1)}%`);
    });
  }

  // ── Additive optics vs standard VR demo ──
  const optics = $('optics-demo');
  const opticsCaption = $('optics-caption');
  const opticsLabel = $('optics-mode-label');
  const opticsButtons = [...document.querySelectorAll('.optics-btn[data-optics-mode]')];
  const setOpticsMode = (mode) => {
    const copy = OPTICS_COPY[mode] || OPTICS_COPY.additive;
    if (optics) optics.dataset.mode = mode;
    for (const button of opticsButtons) {
      const active = button.dataset.opticsMode === mode;
      button.classList.toggle('is-active', active);
      button.setAttribute('aria-pressed', String(active));
    }
    if (opticsCaption) opticsCaption.textContent = copy.caption;
    if (opticsLabel) opticsLabel.textContent = copy.label;
  };
  opticsButtons.forEach((button) => button.addEventListener('click', () => setOpticsMode(button.dataset.opticsMode)));

  // ── Launch Blood XR worlds inside the simulator ──
  document.addEventListener('click', (event) => {
    const button = event.target instanceof Element ? event.target.closest('[data-launch-world]') : null;
    if (!button) return;
    const worldId = button.dataset.launchWorld;
    const meta = WORLD_BY_ID[worldId];
    if (!meta) return;
    const result = world.execute('launch_blood_xr_world', { worldId, immersive: true }, { source: 'ui' });
    if (result.ok) {
      scrollToPlayground({ focus: true, toast: `${meta.title} is live — drag the stage to look around, or talk to it.` });
    }
  });

  // ── Voice matrix (22 NeuTTS Mini 1 voices · 9 languages) ──
  const langWrap = $('voice-langs');
  const voiceGrid = $('voice-grid');
  const matrixStatus = $('voice-matrix-status');
  let activeLang = 'all';

  const renderLangChips = () => {
    if (!langWrap) return;
    const items = [
      { id: 'all', label: 'All voices', count: VOICES.length },
      ...LANGUAGES.filter((language) => voicesForLanguage(language.id).length > 0).map((language) => ({
        id: language.id,
        label: language.label,
        count: voicesForLanguage(language.id).length,
      })),
    ];
    langWrap.innerHTML = items
      .map(
        (item) =>
          `<button type="button" class="lang-chip${item.id === activeLang ? ' is-active' : ''}" data-lang-filter="${item.id}" aria-pressed="${item.id === activeLang}"><span>${escapeHtml(item.label)}</span><b>${item.count}</b></button>`,
      )
      .join('');
  };

  const voiceCard = (voice) => {
    const active = voice.id === world.voice.voiceId;
    return (
      `<button type="button" class="voice-card${active ? ' is-active' : ''}" data-voice-id="${voice.id}" aria-pressed="${active}">` +
      `<span class="voice-card-top"><span class="voice-avatar" aria-hidden="true">${escapeHtml(voice.name.charAt(0))}<i></i></span>` +
      `<span class="voice-id"><b>${escapeHtml(voice.name)}</b><em>${escapeHtml(voice.style)}</em></span>` +
      `<span class="voice-locale">${escapeHtml(voice.locale)}</span></span>` +
      `<span class="voice-tagline">${escapeHtml(voice.tagline)}</span>` +
      `<span class="voice-card-foot"><span>${escapeHtml(LOCALE_LABELS[voice.locale] || voice.locale)}</span><i class="voice-use">Use voice <span aria-hidden="true">→</span></i></span>` +
      `</button>`
    );
  };

  const renderVoiceGrid = () => {
    if (!voiceGrid) return;
    const list = voicesForLanguage(activeLang);
    voiceGrid.innerHTML = list.map(voiceCard).join('');
    if (matrixStatus) {
      const language = LANGUAGES.find((item) => item.id === activeLang);
      matrixStatus.textContent =
        activeLang === 'all'
          ? `Showing all ${list.length} built-in voices · click one to switch the live simulator.`
          : `Showing ${list.length} ${language?.label || activeLang} voice${list.length === 1 ? '' : 's'} · click one to switch the live simulator.`;
    }
  };

  langWrap?.addEventListener('click', (event) => {
    const chip = event.target instanceof Element ? event.target.closest('[data-lang-filter]') : null;
    if (!chip) return;
    activeLang = chip.dataset.langFilter || 'all';
    renderLangChips();
    renderVoiceGrid();
  });

  voiceGrid?.addEventListener('click', (event) => {
    const card = event.target instanceof Element ? event.target.closest('[data-voice-id]') : null;
    if (!card) return;
    const voiceId = card.dataset.voiceId;
    const result = world.execute('set_voice_persona', { voiceId }, { source: 'matrix' });
    if (result.ok && matrixStatus && result.result) {
      matrixStatus.textContent = `${result.result.voiceName} · ${result.result.voiceStyle} · ${LOCALE_LABELS[result.result.language] || result.result.language} is live in the simulator above. Say “switch voice to …” anytime.`;
    }
  });

  world.subscribe((event) => {
    if (!voiceGrid) return;
    if (event.type !== 'change' && event.type !== 'command') return;
    for (const card of voiceGrid.querySelectorAll('[data-voice-id]')) {
      const active = card.dataset.voiceId === world.voice.voiceId;
      card.classList.toggle('is-active', active);
      card.setAttribute('aria-pressed', String(active));
    }
    if (event.command?.name === 'set_voice_persona' && event.command.ok && matrixStatus && event.command.source !== 'matrix') {
      const res = event.command.result || {};
      if (res.voiceName) {
        matrixStatus.textContent = `${res.voiceName} · ${res.voiceStyle} · ${LOCALE_LABELS[res.language] || res.language} is live in the simulator${event.command.source === 'voice' ? ' via voice' : ''}.`;
      }
    }
  });

  renderLangChips();
  renderVoiceGrid();

  // ── Voice clone demo: jump into the console and run a real prompt ──
  $('clone-demo-btn')?.addEventListener('click', () => {
    const consoleEl = $('voice-console');
    consoleEl?.scrollIntoView({ behavior: reducedMotion ? 'auto' : 'smooth', block: 'center' });
    window.setTimeout(() => {
      voiceConsole.run('Clone my voice as Midnight');
    }, reducedMotion ? 30 : 520);
  });

  // ── Copy buttons in the quick start ──
  for (const button of document.querySelectorAll('[data-copy-target]')) {
    button.addEventListener('click', async () => {
      const target = document.querySelector(button.dataset.copyTarget || '');
      if (!target) return;
      const text = target.textContent.replace(/\s+$/, '');
      let copied = false;
      try {
        if (navigator.clipboard?.writeText) {
          await navigator.clipboard.writeText(text);
          copied = true;
        }
      } catch {
        copied = false;
      }
      if (!copied) copied = copyWithFallback(text);
      if (!copied) {
        try {
          const range = document.createRange();
          range.selectNodeContents(target);
          const selection = window.getSelection();
          selection.removeAllRanges();
          selection.addRange(range);
        } catch {
          /* ignore */
        }
        return;
      }
      const original = button.dataset.label || button.textContent;
      button.dataset.label = original;
      button.textContent = 'Copied ✓';
      button.classList.add('is-copied');
      window.clearTimeout(button._copyTimer);
      button._copyTimer = window.setTimeout(() => {
        button.textContent = original;
        button.classList.remove('is-copied');
      }, 1600);
    });
  }

  // ── Procedural Bose-inspired spatial UI audio (unlocks gently on first user gesture) ──
  const spatialAudio = createSpatialAudio();
  window.addEventListener('pointerdown', () => spatialAudio.unlock(), { once: true, passive: true });
  world.subscribe((event) => {
    if (event.type !== 'command' || !event.command?.ok) return;
    const { name, args } = event.command;
    const focused = world.windows.find((w) => w.id === world.focusedId);
    const pos = focused ? { x: focused.x, y: focused.y, z: focused.z } : { x: 0, y: 0, z: -2 };
    if (name === 'switch_mode') spatialAudio.playModeShift(world.mode);
    else if (name === 'set_electrochromic_dimming') spatialAudio.playDimmingSweep(world.dimming);
    else if (name === 'audio_control' && args?.eqPreset) spatialAudio.setEqPreset(args.eqPreset);
    else if (name === 'move_resize_window' && args?.curveDeg != null) spatialAudio.playCurveBend(args.curveDeg);
    else if (name === 'open_app' || name === 'focus_window') spatialAudio.playGlassTap(pos);
    else if (name === 'set_voice_persona' || name === 'start_voice_clone') spatialAudio.playVoiceOrbPulse('speaking');
  });

  // ── Mount Wave 2 Interactive Labs (connected live to the shared SpatialWorld) ──
  const mountedLabs = {};
  const safeMount = (key, id, fn) => {
    const el = $(id);
    if (!el) return;
    try {
      mountedLabs[key] = fn(el);
    } catch (err) {
      console.warn(`[Blood Aura] failed to mount ${key}`, err);
    }
  };
  const mountBenchCharts = () => {
    const el = $('bench-charts-home-mount');
    if (!el) return;
    import('./wasm-bench-charts.js')
      .then(({ mountWasmBenchCharts: mount }) => {
        const controller = mount(el, {});
        if (controller) mountedLabs.wasmBenchCharts = controller;
      })
      .catch((err) => console.warn('[Blood Aura] failed to mount wasmBenchCharts', err));
  };
  const mountStudio = () => safeMount('voiceStudio', 'voice-studio-mount', (el) =>
    mountVoiceStudio(el, {
      world,
      onVoiceSelect: (voice) => {
        if (voice?.id) world.execute('set_voice_persona', { voiceId: voice.id, language: voice.language }, { source: 'studio' });
      },
      onCloneComplete: (cloned) => {
        if (cloned?.name) ui.toast(`Cloned local NeuTTS voice “${cloned.name}” (.mtv ready)`);
      },
    }),
  );
  mountBenches({
    labs: () => safeMount('experienceDemos', 'experience-demos-mount', (el) => mountExperienceDemos(el, { world })),
    gestures: () => safeMount('gestureLab', 'gesture-lab-mount', (el) => mountGestureLab(el, { world })),
    'voice-studio': mountStudio,
    architecture: () => safeMount('architectureExplorer', 'architecture-explorer-mount', (el) => mountArchitectureExplorer(el, { world })),
    benchmarks: mountBenchCharts,
    compare: () => safeMount('showcaseExtras', 'showcase-extras-mount', (el) => mountShowcaseExtras(el)),
  });

  // ── Progressive-enhancement mounts (Wave 12 integrations) ────────────────
  // Every integration below is null-safe and isolated: a missing mount point,
  // a slow module load, or a runtime error never affects the simulator/voice wiring.
  const isEditableTarget = (target) => {
    if (!(target instanceof Element)) return false;
    if (target.isContentEditable) return true;
    const tag = target.tagName;
    if (tag === 'TEXTAREA' || tag === 'SELECT') return true;
    if (tag === 'INPUT') {
      const type = (target.getAttribute('type') || 'text').toLowerCase();
      return !['button', 'submit', 'reset', 'checkbox', 'radio', 'range', 'color', 'file', 'image'].includes(type);
    }
    return false;
  };

  // 1. Interactive Labs Hub — lazy dynamic import, connected to the live SpatialWorld.
  const labsHubEl = $('labs-hub-mount');
  let labsHubRequested = false;
  const loadLabsHub = () => {
    if (labsHubRequested || !labsHubEl) return;
    labsHubRequested = true;
    const el = labsHubEl;
    import('./labs-hub.js')
      .then(({ mountLabsHub: mount }) => {
        if (typeof mount !== 'function') return;
        try {
          const controller = mount(el, { world, labOptions: { world }, syncInitialHash: false });
          if (controller) mountedLabs.labsHub = controller;
        } catch (err) {
          console.warn('[Blood Aura] failed to mount labsHub', err);
        }
      })
      .catch((err) => console.warn('[Blood Aura] failed to load labs-hub.js', err));
  };
  whenNear(labsHubEl, loadLabsHub);
  const openLabFromHash = () => {
    if (window.location.hash.startsWith('#lab=') && !labsHubRequested) {
      loadLabsHub();
    }
  };
  window.addEventListener('hashchange', openLabFromHash);
  openLabFromHash();
  mountJumpLinks();
  document.addEventListener('click', (event) => {
    const link = event.target instanceof Element ? event.target.closest('[data-open-lab]') : null;
    if (!link) return;
    event.preventDefault();
    loadLabsHub();
    window.location.hash = `lab=${link.dataset.openLab}`;
    settleOn(labsHubEl);
  });

  // 2. Command Palette — Cmd/Ctrl+K, #cmd-palette-trigger click, live action dispatch.
  const navigateTo = (href, { external = false } = {}) => {
    if (!href) return;
    if (external) {
      try {
        window.open(href, '_blank', 'noopener,noreferrer');
      } catch {
        window.location.href = href;
      }
      return;
    }
    window.location.href = href;
  };

  const runPaletteAction = (item) => {
    if (!item || typeof item !== 'object') return;
    const action = item.action && typeof item.action === 'object' ? item.action : {};
    const type = action.type || item.kind || '';

    if (type === 'mode' || action.modeId || item.modeId) {
      const modeId = action.modeId || item.modeId || '';
      if (!modeId) return;
      try {
        const res = world.execute('switch_mode', { mode: modeId }, { source: 'command-palette' });
        if (res?.ok) {
          scrollToPlayground({
            focus: false,
            toast: `${item.title || 'Mode'} is live — ${res.message || 'spatial mode updated.'}`,
          });
        }
      } catch (err) {
        console.warn('[Blood Aura] palette mode dispatch failed', err);
      }
      return;
    }

    if (type === 'voice') {
      const command = action.command || item.command || item.title || '';
      if (!command) return;
      scrollToPlayground({ focus: false, toast: `Running “${command}” in the live voice console…` });
      window.setTimeout(() => {
        try {
          voiceConsole.run(command);
        } catch (err) {
          console.warn('[Blood Aura] palette voice dispatch failed', err);
        }
      }, reducedMotion ? 40 : 520);
      return;
    }

    if (type === 'world') {
      const worldId = action.worldId || item.worldId || '';
      const href =
        action.href ||
        item.href ||
        (worldId ? `./arcade.html?world=${encodeURIComponent(worldId)}` : './arcade.html');
      navigateTo(href);
      return;
    }

    if (type === 'lab') {
      const rawId =
        action.labId ||
        item.labId ||
        (typeof item.id === 'string' && item.id.startsWith('lab-') ? item.id.slice(4) : '') ||
        action.tab ||
        item.tab ||
        '';
      if (rawId) {
        const hubEl = document.querySelector('#labs-hub-mount');
        hubEl?.scrollIntoView({ behavior: reducedMotion ? 'auto' : 'smooth', block: 'start' });
        window.location.hash = `lab=${encodeURIComponent(rawId)}`;
      } else if (action.href || item.href) {
        navigateTo(action.href || item.href);
      }
      return;
    }

    if (type === 'simulator') {
      scrollToPlayground({ focus: true, toast: 'Live simulator ready — try a mode or say what you want.' });
      return;
    }

    const href = action.href || item.href || '';
    if (!href) return;
    if (href.startsWith('#')) {
      const target = document.querySelector(href);
      if (target) {
        target.scrollIntoView({ behavior: reducedMotion ? 'auto' : 'smooth', block: 'start' });
        window.location.hash = href;
        return;
      }
    }
    navigateTo(href, { external: Boolean(action.external ?? item.external) });
  };

  let paletteApi = null;
  let palettePromise = null;
  const ensurePalette = () => {
    if (palettePromise) return palettePromise;
    palettePromise = import('./command-palette.js')
      .then(({ mountCommandPalette: mount }) => {
        if (typeof mount !== 'function') return null;
        try {
          paletteApi = mount({ onAction: runPaletteAction });
          if (paletteApi) mountedLabs.commandPalette = paletteApi;
        } catch (err) {
          console.warn('[Blood Aura] failed to mount commandPalette', err);
          paletteApi = null;
        }
        return paletteApi;
      })
      .catch((err) => {
        console.warn('[Blood Aura] failed to load command-palette.js', err);
        return null;
      });
    return palettePromise;
  };

  const paletteTrigger = document.querySelector('#cmd-palette-trigger');
  paletteTrigger?.addEventListener('click', (event) => {
    event.preventDefault();
    ensurePalette().then((api) => {
      try {
        api?.toggle();
      } catch {
        /* ignore */
      }
    });
  });

  document.addEventListener('keydown', (event) => {
    if (!event || event.isComposing) return;
    const mod = Boolean(event.metaKey || event.ctrlKey);
    if (!mod || event.altKey) return;
    const key = typeof event.key === 'string' ? event.key.toLowerCase() : '';
    if (key !== 'k' && event.code !== 'KeyK') return;
    event.preventDefault();
    ensurePalette().then((api) => {
      try {
        api?.open();
      } catch {
        /* ignore */
      }
    });
  });

  // 3. Onboarding Tour — #tour-trigger click, driving live simulator demos per step.
  const TOUR_MODE_ALIASES = {
    everyday_horizon: 'command_center',
    imax: 'imax_cinema',
    gaming: 'hyper_gaming',
  };
  const VALID_SPATIAL_MODES = new Set(['command_center', 'imax_cinema', 'hyper_gaming', 'focus_pod', 'spatial_party']);

  const runTourStepDemo = (step) => {
    const demo = step?.demo;
    if (!demo) return;
    const safeExecute = (name, args) => {
      try {
        return world.execute(name, args, { source: 'tour' });
      } catch (err) {
        console.warn(`[Blood Aura] tour demo command ${name} failed`, err);
        return null;
      }
    };

    if (demo.type === 'simulator' || demo.type === 'voice-command') {
      const rawMode = demo.mode || demo.preset || '';
      const mode = TOUR_MODE_ALIASES[rawMode] || rawMode;
      if (mode && VALID_SPATIAL_MODES.has(mode)) safeExecute('switch_mode', { mode });
      if (typeof demo.dimming === 'number') safeExecute('set_electrochromic_dimming', { level: demo.dimming });
      if (demo.layout) safeExecute('arrange_workspace', { layout: demo.layout });
      if (Array.isArray(demo.apps)) {
        for (const app of demo.apps) {
          if (typeof app === 'string' && app.trim()) safeExecute('open_app', { target: app });
        }
      }
      return;
    }

    if (demo.type === 'optics') {
      setOpticsMode('additive');
      return;
    }

    if (demo.type === 'voice-highlight') {
      try {
        voiceConsole.focus();
      } catch {
        /* ignore */
      }
    }
  };

  let tourApi = null;
  let tourPromise = null;
  const ensureTour = () => {
    if (tourPromise) return tourPromise;
    tourPromise = import('./onboarding-tour.js')
      .then(({ mountOnboardingTour: mount }) => {
        if (typeof mount !== 'function') return null;
        try {
          tourApi = mount({
            onStepEnter: (step) => {
              try {
                runTourStepDemo(step);
              } catch (err) {
                console.warn('[Blood Aura] tour step demo failed', err);
              }
            },
            onComplete: () => {
              try {
                ui.toast('Tour complete — the spatial stage is yours.');
              } catch {
                /* ignore */
              }
            },
          });
          if (tourApi) mountedLabs.onboardingTour = tourApi;
        } catch (err) {
          console.warn('[Blood Aura] failed to mount onboardingTour', err);
          tourApi = null;
        }
        return tourApi;
      })
      .catch((err) => {
        console.warn('[Blood Aura] failed to load onboarding-tour.js', err);
        return null;
      });
    return tourPromise;
  };

  const tourTrigger = document.querySelector('#tour-trigger');
  tourTrigger?.addEventListener('click', (event) => {
    event.preventDefault();
    ensureTour().then((api) => {
      try {
        api?.start();
      } catch {
        /* ignore */
      }
    });
  });

  // 4. Keyboard Shortcuts Overlay — #shortcuts-trigger click + global `?` key.
  let shortcutsApi = null;
  let shortcutsPromise = null;
  const ensureShortcuts = () => {
    if (shortcutsPromise) return shortcutsPromise;
    shortcutsPromise = import('./keyboard-shortcuts-overlay.js')
      .then(({ mountShortcutsOverlay: mount }) => {
        if (typeof mount !== 'function') return null;
        try {
          shortcutsApi = mount({});
          if (shortcutsApi) mountedLabs.shortcutsOverlay = shortcutsApi;
        } catch (err) {
          console.warn('[Blood Aura] failed to mount shortcutsOverlay', err);
          shortcutsApi = null;
        }
        return shortcutsApi;
      })
      .catch((err) => {
        console.warn('[Blood Aura] failed to load keyboard-shortcuts-overlay.js', err);
        return null;
      });
    return shortcutsPromise;
  };

  const shortcutsTrigger = document.querySelector('#shortcuts-trigger');
  shortcutsTrigger?.addEventListener('click', (event) => {
    event.preventDefault();
    ensureShortcuts().then((api) => {
      try {
        api?.toggle();
      } catch {
        /* ignore */
      }
    });
  });

  document.addEventListener('keydown', (event) => {
    if (!event || event.isComposing) return;
    if (event.key !== '?' || event.metaKey || event.ctrlKey || event.altKey) return;
    if (isEditableTarget(event.target)) return;
    // Once mounted, the overlay module handles `?` itself (with its own input checks).
    if (shortcutsApi) return;
    event.preventDefault();
    ensureShortcuts().then((api) => {
      try {
        api?.open();
      } catch {
        /* ignore */
      }
    });
  });

  // 5. Demo reel and the searchable clip library, loaded as they approach.
  const reelMount = document.querySelector('#demo-reel-mount');
  const atlasMount = document.querySelector('#feature-atlas-mount');
  whenNear(reelMount || atlasMount, () => {
    import('./feature-atlas.js')
      .then(({ mountDemoReelCinema, mountFeatureAtlas }) => {
        if (reelMount && typeof mountDemoReelCinema === 'function') {
          try {
            mountedLabs.demoReel = mountDemoReelCinema(reelMount);
          } catch (err) {
            console.warn('[Blood Aura] failed to mount demoReel', err);
          }
        }
        if (atlasMount && typeof mountFeatureAtlas === 'function') {
          try {
            mountedLabs.featureAtlas = mountFeatureAtlas(atlasMount, { libraryOnly: true });
          } catch (err) {
            console.warn('[Blood Aura] failed to mount featureAtlas', err);
          }
        }
      })
      .catch((err) => {
        console.warn('[Blood Aura] failed to load feature-atlas.js', err);
      });
  });

  // 6. Offline-first PWA Service Worker (HTTPS / localhost only).
  try {
    if ('serviceWorker' in navigator && (location.protocol === 'https:' || location.hostname === 'localhost' || location.hostname === '127.0.0.1')) {
      navigator.serviceWorker.register('./sw.js').catch(() => {});
    }
  } catch {
    /* ignore */
  }

  // Expose a small debugging handle for demos and tests.
  window.__bloodAura = { world, simStage, heroWorld, heroStage, voiceConsole, ui, spatialAudio, mountedLabs, THEMES, VOICE_BY_ID };
}

try {
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot, { once: true });
  else boot();
} catch (error) {
  console.error('[Blood Aura] boot failed', error);
  document.documentElement.classList.add('site-boot-failed');
}
