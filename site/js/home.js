// Blood Aura — homepage behaviour: the hero room, the feature explorer,
// the Blood XR titles rail and the lazily mounted deep-dive benches.

// Each entry reframes the hero's own world so the panels sit above the headline.
export const HERO_MODES = Object.freeze({
  command_center: { note: 'Every app on a curved arc around you, with the lenses lightly tinted.', scale: 1.08, lift: 0.2, dimming: 1 },
  imax_cinema: { note: 'A 200-inch screen, and the lenses black out the room.', scale: 0.6, lift: 0.27 },
  hyper_gaming: { note: 'Your console at 120 Hz, with chat and guides off to the side.', scale: 0.72, lift: 0.26 },
  focus_pod: { note: 'One pinned window. Everything else steps back.', scale: 0.58, lift: 0.21, dimming: 2 },
  spatial_party: { note: 'A Blood XR world blended into your actual room.', scale: 1.1, lift: 0.2 },
});

const HERO_DWELL_MS = 6500;

/** Put the hero world into a mode and frame it for the poster crop. */
export function applyHeroMode(world, mode) {
  const frame = HERO_MODES[mode];
  if (!frame) return false;
  const result = world.execute('switch_mode', { mode }, { source: 'hero' });
  if (!result?.ok) return false;
  if (frame.dimming != null) world.execute('set_electrochromic_dimming', { level: frame.dimming }, { source: 'hero' });
  for (const win of world.windows) {
    world.updateWindow(win.id, { w: win.w * frame.scale, x: win.x * frame.scale, y: win.y * frame.scale + frame.lift });
  }
  return true;
}

export function mountHero({ world, reducedMotion = false }) {
  const hero = document.getElementById('top');
  const group = document.getElementById('hero-modes');
  const note = document.getElementById('hero-mode-note');
  const status = document.getElementById('hero-status');
  if (!hero || !group) return null;
  const buttons = [...group.querySelectorAll('[data-hero-set]')];
  const order = buttons.map((button) => button.dataset.heroSet);
  let current = order[0];
  let timer = 0;

  const show = (mode) => {
    if (!applyHeroMode(world, mode)) return;
    current = mode;
    hero.dataset.heroMode = mode;
    for (const button of buttons) button.setAttribute('aria-pressed', String(button.dataset.heroSet === mode));
    if (note) note.textContent = HERO_MODES[mode].note;
    if (status) {
      const open = world.windows.filter((win) => !win.parked).length;
      status.textContent = `${open} panel${open === 1 ? '' : 's'} · ${world.refreshHz} Hz · lens tint ${world.dimming} of 5`;
    }
  };
  const stop = () => {
    window.clearInterval(timer);
    timer = 0;
    hero.classList.remove('is-cycling');
  };
  group.addEventListener('click', (event) => {
    const button = event.target.closest('[data-hero-set]');
    if (!button) return;
    stop();
    show(button.dataset.heroSet);
  });
  // The tour of modes ends for good once someone touches the hero.
  hero.addEventListener('pointerdown', stop);
  hero.addEventListener('focusin', stop);

  show(current);
  if (!reducedMotion) {
    hero.classList.add('is-cycling');
    timer = window.setInterval(() => {
      if (document.hidden || window.scrollY > window.innerHeight * 0.6) return;
      show(order[(order.indexOf(current) + 1) % order.length]);
    }, HERO_DWELL_MS);
  }
  return { show, stop, getMode: () => current };
}

/** Accessible tabs: arrow keys, Home/End, roving tabindex. */
export function mountTabs(list, onSelect = () => {}) {
  if (!list) return null;
  const tabs = [...list.querySelectorAll('[role="tab"]')];
  const select = (id, { focus = false } = {}) => {
    const next = tabs.find((tab) => tab.getAttribute('aria-controls') === id);
    if (!next) return false;
    for (const tab of tabs) {
      const on = tab === next;
      tab.setAttribute('aria-selected', String(on));
      tab.tabIndex = on ? 0 : -1;
      const panel = document.getElementById(tab.getAttribute('aria-controls'));
      if (panel) panel.hidden = !on;
    }
    if (list.scrollWidth > list.clientWidth) list.scrollLeft = next.offsetLeft - list.offsetLeft - 20;
    if (focus) next.focus({ preventScroll: true });
    onSelect(id);
    return true;
  };
  list.addEventListener('click', (event) => {
    const tab = event.target.closest('[role="tab"]');
    if (tab) select(tab.getAttribute('aria-controls'));
  });
  list.addEventListener('keydown', (event) => {
    const at = tabs.indexOf(document.activeElement);
    if (at < 0) return;
    const to = { ArrowRight: at + 1, ArrowDown: at + 1, ArrowLeft: at - 1, ArrowUp: at - 1, Home: 0, End: tabs.length - 1 }[event.key];
    if (to == null) return;
    event.preventDefault();
    select(tabs[(to + tabs.length) % tabs.length].getAttribute('aria-controls'), { focus: true });
  });
  return { select, has: (id) => tabs.some((tab) => tab.getAttribute('aria-controls') === id) };
}

/** Run a callback once, shortly before an element scrolls into view. */
export function whenNear(el, callback, rootMargin = '700px') {
  if (!el) return;
  if (!('IntersectionObserver' in window)) {
    callback(el);
    return;
  }
  const observer = new IntersectionObserver(
    (entries) => {
      if (!entries.some((entry) => entry.isIntersecting)) return;
      observer.disconnect();
      callback(el);
    },
    { rootMargin },
  );
  observer.observe(el);
}

let releaseSettle = null;

/**
 * Jump to `el` and stay on it while lazily built sections above it grow.
 * Any input from the visitor hands scrolling straight back to them.
 */
export function settleOn(el, ms = 4000) {
  if (!el) return;
  releaseSettle?.();
  const align = () => el.scrollIntoView({ behavior: 'instant', block: 'start' });
  align();
  if (!('ResizeObserver' in window)) return;
  const observer = new ResizeObserver(align);
  observer.observe(document.body);
  const inputs = ['wheel', 'touchstart', 'pointerdown', 'keydown'];
  const release = () => {
    observer.disconnect();
    clearTimeout(timer);
    for (const type of inputs) window.removeEventListener(type, release);
    releaseSettle = null;
  };
  const timer = setTimeout(release, ms);
  for (const type of inputs) window.addEventListener(type, release, { passive: true });
  releaseSettle = release;
}

/** The element a #hash should land on: a lab, a bench's tab list, or a plain id. */
function hashTarget(hash) {
  if (hash.startsWith('#lab=')) return document.getElementById('labs-hub-mount');
  const id = hash.slice(1);
  if (!id) return null;
  if (document.querySelector(`#bench-tabs [aria-controls="${CSS.escape(id)}"]`)) return document.getElementById('bench-tabs');
  return document.getElementById(id);
}

export function mountJumpLinks() {
  const land = () => settleOn(hashTarget(window.location.hash));
  window.addEventListener('hashchange', land);
  // A repeat click on the current #hash fires no hashchange.
  document.addEventListener('click', (event) => {
    const link = event.target instanceof Element ? event.target.closest('a[href^="#"]') : null;
    if (link && link.hash && link.hash === window.location.hash) land();
  });
  land();
}

export function mountExplorer({ reducedMotion = false } = {}) {
  const root = document.getElementById('xp');
  if (!root) return null;
  let inView = false;
  const sync = () => {
    for (const video of root.querySelectorAll('video')) {
      const on = inView && !document.hidden && navigator.onLine !== false && !video.closest('[hidden]');
      if (on && !video.src) video.src = video.dataset.src;
      if (on && reducedMotion) video.controls = true;
      else if (on) video.play?.().catch(() => {});
      else video.pause?.();
    }
  };
  const tabs = mountTabs(root.querySelector('[role="tablist"]'), sync);
  window.addEventListener('online', sync);
  window.addEventListener('offline', sync);
  document.addEventListener('visibilitychange', sync);
  if ('IntersectionObserver' in window) {
    new IntersectionObserver((entries) => {
      inView = entries.at(-1).isIntersecting;
      sync();
    }).observe(root);
  } else {
    inView = true;
    sync();
  }
  return tabs;
}

/**
 * Deep-dive benches. `mounters` maps a panel id to a function that builds it;
 * each runs once, when its tab is first shown near the viewport.
 */
export function mountBenches(mounters) {
  const list = document.getElementById('bench-tabs');
  if (!list) return null;
  const done = new Set();
  let near = false;
  let active = list.querySelector('[aria-selected="true"]')?.getAttribute('aria-controls');
  const build = async () => {
    const id = active;
    if (!near || !id || done.has(id)) return;
    const panel = document.getElementById(id);
    done.add(id);
    panel?.querySelector('[data-bench-retry]')?.remove();
    panel?.setAttribute('aria-busy', 'true');
    try {
      await mounters[id]?.();
    } catch (error) {
      done.delete(id);
      console.warn(`[Blood Aura] failed to load ${id}`, error);
      if (panel) {
        const retry = document.createElement('button');
        retry.type = 'button';
        retry.className = 'btn btn-glass';
        retry.dataset.benchRetry = '';
        retry.textContent = 'Couldn’t load this lab. Try again';
        retry.addEventListener('click', build);
        panel.append(retry);
      }
    } finally {
      panel?.removeAttribute('aria-busy');
    }
  };
  const tabs = mountTabs(list, (id) => {
    active = id;
    build();
  });
  const openFromHash = () => {
    const id = window.location.hash.slice(1);
    if (!tabs.has(id)) return;
    near = true;
    tabs.select(id);
  };
  whenNear(list, () => {
    near = true;
    build();
  });
  window.addEventListener('hashchange', openFromHash);
  // A repeat click on the same #hash fires no hashchange, so handle links directly too.
  document.addEventListener('click', (event) => {
    const link = event.target instanceof Element ? event.target.closest('a[href^="#"]') : null;
    if (link && link.hash === window.location.hash) openFromHash();
  });
  openFromHash();
  return tabs;
}

export function mountTitlesRail({ reducedMotion = false } = {}) {
  const rail = document.getElementById('titles-rail');
  if (!rail) return;
  for (const button of document.querySelectorAll('[data-rail]')) {
    button.addEventListener('click', () => {
      rail.scrollBy({ left: Number(button.dataset.rail) * rail.clientWidth * 0.8, behavior: reducedMotion ? 'auto' : 'smooth' });
    });
  }
}
