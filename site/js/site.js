// Blood Aura — marketing site bootstrap.
// Wires the shared SpatialWorld into the hero mirror, the full interactive playground,
// the voice-to-voice console, and the story sections around them.

import { SpatialWorld } from './world.js';
import { SpatialStage, PlaygroundUI } from './simulator.js';
import { VoiceConsole } from './voice-console.js';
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
  const heroStage = heroCanvas
    ? new SpatialStage(heroCanvas, world, {
        interactive: false,
        compact: true,
        dprCap: 1.6,
        root: heroCanvas.closest('[data-stage-root]') || heroCanvas.parentElement,
      })
    : null;

  const voiceConsole = new VoiceConsole(world);
  const ui = new PlaygroundUI(world, simStage, { onVoiceFocus: () => voiceConsole.focus() });

  simStage.start();
  heroStage?.start();

  // Hero mirror status line.
  const heroStatus = $('hero-status');
  const updateHeroStatus = () => {
    if (!heroStatus) return;
    const live = world.windows.filter((win) => !win.parked).length;
    heroStatus.textContent = `Mirroring live stage · ${live} panel${live === 1 ? '' : 's'} · ${world.refreshHz} Hz · dim ${world.dimming}/5`;
  };
  updateHeroStatus();
  world.subscribe(updateHeroStatus);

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
  safeMount('experienceDemos', 'experience-demos-mount', (el) => mountExperienceDemos(el, { world }));
  safeMount('gestureLab', 'gesture-lab-mount', (el) => mountGestureLab(el, { world }));
  safeMount('voiceStudio', 'voice-studio-mount', (el) =>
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
  safeMount('architectureExplorer', 'architecture-explorer-mount', (el) => mountArchitectureExplorer(el, { world }));
  safeMount('showcaseExtras', 'showcase-extras-mount', (el) => mountShowcaseExtras(el));

  // Expose a small debugging handle for demos and tests.
  window.__bloodAura = { world, simStage, heroStage, voiceConsole, ui, spatialAudio, mountedLabs, THEMES, VOICE_BY_ID };
}

try {
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot, { once: true });
  else boot();
} catch (error) {
  console.error('[Blood Aura] boot failed', error);
  document.documentElement.classList.add('site-boot-failed');
}
