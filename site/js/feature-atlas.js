// Blood Aura v1.0.0 — Flagship Demo Reel Cinema & Complete 40-Video Feature Atlas.
// Zero-dependency ES module powering:
//   1. mountDemoReelCinema(containerEl, options) — 16-chapter auto-playing flagship reel
//   2. mountFeatureAtlas(containerEl, options)   — 4 audience stories, 8 feature pillars,
//      and all 40 real captured HD demo video clips with hover preview & lightbox theater.

export const AUDIENCE_STORIES = Object.freeze([
  Object.freeze({
    id: 'cinema',
    icon: '🎬',
    title: 'Movie & Sports Lovers',
    copy: 'Turn any flight seat or living room into a 200-inch curved IMAX theater with instant blackout lenses and Bose spatial sound.',
    tag: 'IMAX · Watch Party · 3D SBS',
    filterCategory: 'Cinema & Audio',
  }),
  Object.freeze({
    id: 'gaming',
    icon: '🎮',
    title: 'Gamers & Sim Pilots',
    copy: 'Play PC, PS5, Steam Deck, or Retro CRT at silky 120Hz with 3ms motion clarity and built-in 6DoF TrackIR cockpit head tracking.',
    tag: '120Hz · TrackIR · Retro CRT',
    filterCategory: 'Gaming',
  }),
  Object.freeze({
    id: 'work',
    icon: '💻',
    title: 'Remote Workers & Devs',
    copy: 'Spawn 5 curved virtual monitors from your Mac, Linux, or Windows machine alongside a crisp 120×36 SSH terminal and Git diff.',
    tag: '5 Monitors · SSH · Git Diff',
    filterCategory: 'Productivity',
  }),
  Object.freeze({
    id: 'everyday',
    icon: '✨',
    title: 'Everyday Life & Travel',
    copy: 'Translate 9 languages face-to-face, control your smart home by glancing at the wall, and keep your screen rock-steady on planes.',
    tag: 'Travel 3DoF · Smart Home · 9 Langs',
    filterCategory: 'Travel & Smart Home',
  }),
]);

export const FEATURE_PILLARS = Object.freeze([
  Object.freeze({
    id: 'spatial-os',
    title: 'Spatial OS & 26-Joint Bare-Hand UX',
    countLabel: '16 subsystems',
    category: 'Spatial OS',
    description:
      'Float unlimited Android apps, web panels, and native 3D worlds around you. Pinch, curve, flick, and switch between 5 instant spatial modes with zero controllers.',
    features: [
      '5 Instant Spatial Modes',
      'Unlimited Floating Apps',
      '26-Joint Hand Tracking',
      '3D Window Spring Physics',
      'Spatial BVH Raycasting',
      '6DoF Room Anchors',
      '12 Workspace Blueprints',
      'Cmd+K Spotlight Search',
    ],
  }),
  Object.freeze({
    id: 'cinema-audio',
    title: 'IMAX Cinema, Watch Party & Bose Audio',
    countLabel: '18 subsystems',
    category: 'Cinema & Audio',
    description:
      'A 42° curved 4.9 m virtual screen with level-5 electrochromic blackout, synchronized 4-peer watch parties, 6-box sports multiview, and tuned open-ear Bose audio.',
    features: [
      '200" IMAX Blackout Mode',
      '4-Peer Watch Party Sync',
      '6-Box Sports Multiview',
      '1050-Nit HDR10 Tone Map',
      'Stereo 3D SBS / OU Tuner',
      '10-Band Bose Parametric EQ',
      '6DoF Head-Tracked HRTF',
      'Plex / Jellyfin / SMB / Karaoke',
    ],
  }),
  Object.freeze({
    id: 'gaming-sim',
    title: '120Hz Hyper Gaming, Cloud Play & Sim Cockpit',
    countLabel: '17 subsystems',
    category: 'Gaming',
    description:
      'Ultra-responsive 120Hz Micro-OLED gaming over USB-C DP-In or Moonlight/Sunshine, plus real 48-byte OpenTrack UDP :4242 head tracking and OLED Black Frame Insertion.',
    features: [
      '120Hz USB-C DP-In Capture',
      'Moonlight / Sunshine / Cloud',
      '6DoF TrackIR / OpenTrack :4242',
      'GT3 Sim-Racing Telemetry HUD',
      'Retro CRT + 120Hz OLED BFI',
      '6DoF Spatial Stream Deck',
      'GOP Instant Replay Buffer',
      'DualSense Haptics & Aim Lab',
    ],
  }),
  Object.freeze({
    id: 'voice-ai',
    title: 'Local NeuTTS Mini 1 Voice & OpenAI Agent',
    countLabel: '17 subsystems',
    category: 'Voice & AI',
    description:
      'Talk naturally with 47 ms on-device speech synthesis across 22 voices and 9 languages, signed in with your own ChatGPT subscription (PKCE) — plus 100% offline fallback.',
    features: [
      'NeuTTS Mini 1 · 47 ms TTFA',
      '22 Voices · 9 Languages · Cloning',
      'OpenAI Subscription OAuth PKCE',
      '100% Offline 24-Command NLU',
      'On-Device Whisper STT & VAD',
      'Local "Hey Aura" Wake-Word',
      '9-Language Live Interpreter',
      'Agentic Planner, Undo & Plugins',
    ],
  }),
  Object.freeze({
    id: 'blood-xr',
    title: '12 Real Compiled Blood 0.0.28 WASM Worlds',
    countLabel: '798.6 KB total gz',
    category: 'Blood XR Worlds',
    description:
      'Twelve real, playable 120Hz/90Hz 3D worlds compiled from Blood 0.0.28 to WebAssembly with +0 linear memory page growth — playable right in your browser or on XREAL Aura.',
    features: [
      'Blood Aura Stage & Pulse (120Hz)',
      'Aura Cinema & Zen Garden (90Hz)',
      'Aura Solar & Beat Grid (120Hz)',
      'Aura Whiteboard & Chess (120Hz)',
      'Aura Cyber Deck (120Hz)',
      'Aura Earth 3D Globe (90Hz)',
      'Aura Synth Modular (120Hz)',
      'Aura Studio 3D Voxels (120Hz)',
    ],
  }),
  Object.freeze({
    id: 'productivity-dev',
    title: '5-Monitor Virtual Desk & Spatial DevTools',
    countLabel: '17 subsystems',
    category: 'Productivity',
    description:
      'Leave physical monitors behind. Stream up to 5 virtual screens from macOS/Linux/Windows with 3D BSP tiling, a 120×36 ANSI SSH terminal, Git diffs, and live GitHub PRs.',
    features: [
      '5-Monitor Remote Desktop',
      '3D BSP / Master-Stack Tiling',
      '120×36 TrueColor SSH Terminal',
      'Side-by-Side Git Diff Viewer',
      'GitHub PR, CI & Issue HUD',
      'REST / cURL API Workbench',
      '6DoF Wall Kanban & Reader',
      'Eye-Line Teleprompter & Math',
    ],
  }),
  Object.freeze({
    id: 'travel-smarthome',
    title: 'Travel 3DoF, Smart Home 6DoF & Everyday Life',
    countLabel: '14 subsystems',
    category: 'Travel & Smart Home',
    description:
      'Horizon-locked screens that glide through airplane turbulence, wall-pinned Home Assistant & Matter controls, a mobile phone touchpad PWA, cycling HUD, and hands-free kitchen timers.',
    features: [
      'Airplane / Train 3DoF Stabilizer',
      'Boarding Pass BCBP Flight HUD',
      'Home Assistant & Matter 6DoF',
      'Phone LAN Remote Companion PWA',
      'Wear OS Smartwatch Crown',
      'BLE FTMS Indoor Cycling HUD',
      'Hands-Free Kitchen & Timers',
      'Weather, Sun-Glare & Transit',
    ],
  }),
  Object.freeze({
    id: 'hardware-privacy',
    title: 'XREAL Aura Optics, Power & Grade A+ Privacy',
    countLabel: '100/100 Grade A+',
    category: 'Hardware',
    description:
      'Engineered from silicon up for XREAL Aura with automatic sunlight dimming, IPD & prescription calibration, colorblind Daltonization, hardware camera LED interlock, and zero tracking.',
    features: [
      'Auto Ambient-Lux Dimmer',
      '52–78mm IPD & Rx Calibration',
      'CVD Colorblind Daltonization',
      '57W PD Thermal Power Governor',
      'RGB Camera Privacy LED Lock',
      'Biometric Vault & Guest Demo',
      'AES-256-GCM LAN Clipboard',
      '7-Module R8 & Signed Backups',
    ],
  }),
]);

function escapeHtml(str) {
  return String(str ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

export function filterDemoClips(clips, { category = 'All', query = '' } = {}) {
  const q = String(query || '').trim().toLowerCase();
  const cat = String(category || 'All').trim();
  return clips.filter((clip) => {
    if (cat && cat !== 'All' && clip.category !== cat) return false;
    if (!q) return true;
    const hay = `${clip.title} ${clip.category} ${clip.summary} ${clip.id}`.toLowerCase();
    return hay.includes(q);
  });
}

export function mountDemoReelCinema(containerEl, options = {}) {
  if (!containerEl) return null;
  const manifestUrl = options.manifestUrl || './media/demo-manifest.json';

  const fallbackChapters = [
    { id: '01-hero-spatial-stage', label: '01 · 6DoF Spatial OS', startSec: 0 },
    { id: '03-mode-imax-cinema', label: '02 · IMAX 200" Cinema', startSec: 2.55 },
    { id: '04-mode-hyper-gaming', label: '03 · 120Hz Hyper Gaming', startSec: 4.9 },
    { id: '07-voice-console-24-cmds', label: '05 · NeuTTS Voice AI', startSec: 9.4 },
    { id: '12-wasm-blood-aura', label: '08 · Blood XR WASMs', startSec: 16.35 },
    { id: '25-trackir-sim-cockpit', label: '13 · 6DoF TrackIR Sim', startSec: 27.6 },
    { id: '30-multimonitor-5screen', label: '15 · 5-Monitor Desk', startSec: 32.1 },
    { id: '33-travel-3dof-horizon', label: '16 · Travel & Smart Home', startSec: 34.35 },
  ];

  let chapters = options.manifest?.masterReel?.chapters || options.chapters || fallbackChapters;
  let disposeVideo = () => {};
  let destroyed = false;
  let activeIdx = 0;

  function render(reelMeta) {
    if (destroyed) return;
    disposeVideo();
    const videoSrc = reelMeta?.videoUrl || './media/blood-aura-demo-reel.mp4';
    const posterSrc = reelMeta?.posterUrl || './media/blood-aura-demo-reel-poster.webp';
    const duration = reelMeta?.durationSec ? `${Math.round(reelMeta.durationSec)}s · ${chapters.length} chapters` : '16-chapter live reel';

    containerEl.innerHTML = `
      <div class="reel-cinema" data-reel-cinema>
        <div class="reel-chrome" aria-hidden="true">
          <span class="reel-chrome-left">
            <span class="reel-chrome-dots"><i></i><i></i><i></i></span>
            Flagship Demo Reel · 49 Real Captures
          </span>
          <span class="reel-chrome-meta">1280×720 HD</span>
        </div>
        <div class="reel-viewport">
          <video class="reel-video" data-reel-video src="${escapeHtml(videoSrc)}" poster="${escapeHtml(posterSrc)}" muted loop playsinline preload="none" aria-label="Blood Aura demo reel"></video>
          <div class="reel-overlay-top">
            <span class="reel-badge"><i class="live-dot" aria-hidden="true"></i><span data-reel-chapter-name>${escapeHtml(chapters[0]?.label || 'Blood Aura v1.0.0 Demo Reel')}</span></span>
            <span class="reel-badge">${escapeHtml(duration)}</span>
          </div>
          <div class="reel-controls">
            <div class="reel-ctrl-group">
              <button type="button" class="reel-btn" data-reel-toggle aria-label="Play demo reel">Play</button>
              <button type="button" class="reel-btn" data-reel-mute aria-label="Unmute ambient synth audio">Unmute</button>
            </div>
            <div class="reel-ctrl-group">
              <a class="reel-btn" href="#video-library" style="text-decoration:none">All 49 Clips ↓</a>
            </div>
          </div>
        </div>
        <div class="reel-chapters" role="tablist" aria-label="Demo reel chapters">
          ${chapters
            .map(
              (ch, i) =>
                `<button type="button" class="reel-chapter-pill${i === 0 ? ' is-active' : ''}" role="tab" aria-selected="${i === 0 ? 'true' : 'false'}" data-reel-chapter="${i}" data-start="${ch.startSec}">${escapeHtml(ch.label)}</button>`,
            )
            .join('')}
        </div>
      </div>
    `;

    const video = containerEl.querySelector('[data-reel-video]');
    const toggleBtn = containerEl.querySelector('[data-reel-toggle]');
    const muteBtn = containerEl.querySelector('[data-reel-mute]');
    const chapterLabel = containerEl.querySelector('[data-reel-chapter-name]');
    const pills = [...containerEl.querySelectorAll('[data-reel-chapter]')];

    const setActive = (idx) => {
      activeIdx = idx;
      pills.forEach((p, i) => {
        p.classList.toggle('is-active', i === idx);
        p.setAttribute('aria-selected', i === idx ? 'true' : 'false');
      });
      if (chapterLabel && chapters[idx]) {
        chapterLabel.textContent = chapters[idx].label;
      }
    };

    const doc = containerEl.ownerDocument;
    const win = doc?.defaultView;
    let requested = !options.reducedMotion && !win?.navigator?.connection?.saveData;
    let visible = !win?.IntersectionObserver;
    const updateButton = () => {
      if (!toggleBtn || !video) return;
      const action = video.paused ? 'Play' : 'Pause';
      toggleBtn.textContent = action;
      toggleBtn.setAttribute('aria-label', action + ' demo reel');
    };
    const sync = () => {
      if (!video) return;
      if (visible && requested && !doc?.hidden && win?.navigator?.onLine !== false) {
        if (video.paused) video.play().catch(updateButton);
      } else if (!video.paused) video.pause();
    };
    const observer = win?.IntersectionObserver && new win.IntersectionObserver((entries) => {
      visible = entries.at(-1).isIntersecting;
      sync();
    });
    if (video) {
      video.addEventListener('play', updateButton);
      video.addEventListener('pause', updateButton);
      observer?.observe(video);
      doc?.addEventListener('visibilitychange', sync);
      win?.addEventListener('offline', sync);
      win?.addEventListener('online', sync);
      sync();
      disposeVideo = () => {
        observer?.disconnect();
        doc?.removeEventListener('visibilitychange', sync);
        win?.removeEventListener('offline', sync);
        win?.removeEventListener('online', sync);
        video.pause();
      };
    }
    toggleBtn?.addEventListener('click', () => {
      requested = video.paused;
      sync();
    });

    muteBtn?.addEventListener('click', () => {
      if (!video) return;
      video.muted = !video.muted;
      muteBtn.textContent = video.muted ? 'Unmute' : 'Mute';
      muteBtn.setAttribute('aria-label', muteBtn.textContent + ' demo reel');
    });

    pills.forEach((pill, i) => {
      pill.addEventListener('click', () => {
        const start = Number(pill.dataset.start || 0);
        if (video) {
          try {
            video.currentTime = start;
            requested = true;
            sync();
          } catch {
            // ignore seek error before metadata
          }
        }
        setActive(i);
      });
    });

    video?.addEventListener('timeupdate', () => {
      const t = video.currentTime || 0;
      let nextIdx = 0;
      for (let i = 0; i < chapters.length; i += 1) {
        if (t >= chapters[i].startSec - 0.1) nextIdx = i;
      }
      if (nextIdx !== activeIdx) setActive(nextIdx);
    });
  }

  render(options.manifest?.masterReel || options.masterReel || null);

  if (!options.manifest && typeof fetch === 'function') {
    fetch(manifestUrl)
      .then((r) => (r.ok ? r.json() : null))
      .then((data) => {
        if (data?.masterReel?.chapters?.length) {
          chapters = data.masterReel.chapters;
          render(data.masterReel);
        }
      })
      .catch(() => {});
  }

  return {
    getChapters: () => chapters,
    destroy() {
      destroyed = true;
      disposeVideo();
      containerEl.innerHTML = '';
    },
  };
}

export function mountFeatureAtlas(containerEl, options = {}) {
  if (!containerEl) return null;
  const manifestUrl = options.manifestUrl || './media/demo-manifest.json';
  const doc =
    containerEl.ownerDocument ||
    (typeof document !== 'undefined' ? document : null);

  let allClips = Array.isArray(options.clips) ? options.clips : [];
  let activeCategory = 'All';
  let query = '';
  let showAll = false;
  let lightboxIndex = -1;
  let activeHover = null;
  let resumeAfterHidden = null;

  const getCategories = () => {
    const cats = [...new Set(allClips.map((c) => c.category))];
    return ['All', ...cats];
  };

  // Drop the media resource so paused/closed previews stop downloading and
  // release their decoder instead of lingering attached to the DOM.
  function releaseVideo(video) {
    if (!video) return;
    if (typeof video.pause === 'function') {
      try {
        video.pause();
      } catch {
        // Ignore pause errors from detached/media-less elements.
      }
    }
    try {
      if (typeof video.removeAttribute === 'function') {
        video.removeAttribute('src');
        if (typeof video.load === 'function') video.load();
      } else if ('src' in video) {
        video.src = '';
      }
    } catch {
      // Ignore reset errors on stubbed media elements.
    }
  }

  function stopHoverPreview() {
    if (!activeHover) return;
    const { card, video } = activeHover;
    activeHover = null;
    card?.classList?.remove('is-playing');
    releaseVideo(video);
  }

  function onVisibilityChange() {
    if (!doc) return;
    if (doc.hidden) {
      stopHoverPreview();
      const lbEl = containerEl.querySelector('[data-atlas-lightbox]');
      const videoEl =
        lbEl && !lbEl.hidden ? lbEl.querySelector('[data-lb-video]') : null;
      if (videoEl && !videoEl.paused) {
        resumeAfterHidden = { video: videoEl, lightbox: lbEl };
        videoEl.pause?.();
      }
      return;
    }
    const pending = resumeAfterHidden;
    resumeAfterHidden = null;
    if (!pending) return;
    const lbEl = containerEl.querySelector('[data-atlas-lightbox]');
    if (
      lbEl &&
      lbEl === pending.lightbox &&
      !lbEl.hidden &&
      pending.video &&
      pending.video.src
    ) {
      pending.video.play?.().catch?.(() => {});
    }
  }

  function openLightbox(filteredClips, idx) {
    const lb = containerEl.querySelector('[data-atlas-lightbox]');
    if (!lb || !filteredClips[idx]) return;
    stopHoverPreview();
    lightboxIndex = idx;
    const clip = filteredClips[idx];
    const titleEl = lb.querySelector('[data-lb-title]');
    const summaryEl = lb.querySelector('[data-lb-summary]');
    const counterEl = lb.querySelector('[data-lb-counter]');
    const videoEl = lb.querySelector('[data-lb-video]');
    if (titleEl) titleEl.textContent = clip.title;
    if (summaryEl) summaryEl.textContent = clip.summary;
    if (counterEl) counterEl.textContent = `${idx + 1} / ${filteredClips.length} · ${clip.category}`;
    if (videoEl) {
      videoEl.src = clip.clipUrl;
      videoEl.poster = clip.posterUrl;
      videoEl.play?.().catch?.(() => {});
    }
    lb.hidden = false;
    lb.dataset.activeCount = String(filteredClips.length);
  }

  function closeLightbox() {
    const lb = containerEl.querySelector('[data-atlas-lightbox]');
    if (!lb) return;
    resumeAfterHidden = null;
    const videoEl = lb.querySelector('[data-lb-video]');
    releaseVideo(videoEl);
    lb.hidden = true;
    lightboxIndex = -1;
  }

  function renderGallery() {
    const galleryHost = containerEl.querySelector('[data-atlas-gallery]');
    const pillsHost = containerEl.querySelector('[data-atlas-pills]');
    const moreHost = containerEl.querySelector('[data-atlas-more]');
    const countHost = containerEl.querySelector('[data-atlas-match-count]');
    if (!galleryHost || !pillsHost) return;
    stopHoverPreview();

    const categories = getCategories();
    pillsHost.innerHTML = categories
      .map((cat) => {
        const count = cat === 'All' ? allClips.length : allClips.filter((c) => c.category === cat).length;
        return `<button type="button" class="atlas-pill${cat === activeCategory ? ' is-active' : ''}" data-atlas-cat="${escapeHtml(cat)}">${escapeHtml(cat)} (${count})</button>`;
      })
      .join('');

    pillsHost.querySelectorAll('[data-atlas-cat]').forEach((btn) => {
      btn.addEventListener('click', () => {
        activeCategory = btn.dataset.atlasCat || 'All';
        showAll = activeCategory !== 'All';
        renderGallery();
      });
    });

    const filtered = filterDemoClips(allClips, { category: activeCategory, query });
    const visible = showAll || query || activeCategory !== 'All' ? filtered : filtered.slice(0, 12);

    if (countHost) {
      countHost.textContent = `Showing ${visible.length} of ${filtered.length} real captured demos`;
    }

    galleryHost.innerHTML = visible.length
      ? visible
          .map(
            (clip, idx) => `
          <button type="button" class="atlas-card" data-clip-idx="${idx}" aria-label="Watch ${escapeHtml(clip.title)} demo clip">
            <div class="atlas-thumb">
              <img src="${escapeHtml(clip.posterUrl)}" alt="${escapeHtml(clip.title)}" loading="lazy" decoding="async" />
              <video data-hover-video muted loop playsinline preload="none" data-src="${escapeHtml(clip.clipUrl)}" aria-hidden="true"></video>
              <span class="atlas-play-badge">▶ ${escapeHtml(clip.durationSec)}s HD</span>
            </div>
            <div class="atlas-card-body">
              <span class="atlas-card-cat">${escapeHtml(clip.category)}</span>
              <h4 class="atlas-card-title">${escapeHtml(clip.title)}</h4>
              <p class="atlas-card-summary">${escapeHtml(clip.summary)}</p>
            </div>
          </button>`,
          )
          .join('')
      : `<p class="labs-fallback">No video clips match "${escapeHtml(query)}". Try "cinema", "wasm", "voice", "trackir", or "smart home".</p>`;

    galleryHost.querySelectorAll('.atlas-card').forEach((card) => {
      const idx = Number(card.dataset.clipIdx);
      const vid = card.querySelector('[data-hover-video]');
      card.addEventListener('mouseenter', () => {
        if (
          !vid ||
          doc?.hidden ||
          globalThis.navigator?.onLine === false ||
          globalThis.navigator?.connection?.saveData
        ) {
          return;
        }
        if (activeHover && activeHover.video !== vid) stopHoverPreview();
        activeHover = { card, video: vid };
        if (!vid.src && vid.dataset.src) vid.src = vid.dataset.src;
        card.classList.add('is-playing');
        vid.play?.().catch?.(() => {});
      });
      card.addEventListener('mouseleave', () => {
        if (!vid) return;
        if (activeHover?.video === vid) activeHover = null;
        card.classList.remove('is-playing');
        releaseVideo(vid);
      });
      card.addEventListener('click', () => {
        if (activeHover?.video === vid) stopHoverPreview();
        openLightbox(visible, idx);
      });
    });

    if (moreHost) {
      if (!showAll && filtered.length > visible.length) {
        moreHost.innerHTML = `<button type="button" class="btn btn-glass btn-lg" data-show-all-clips>Explore All ${filtered.length} Captured Video Demos →</button>`;
        moreHost.querySelector('[data-show-all-clips]')?.addEventListener('click', () => {
          showAll = true;
          renderGallery();
        });
      } else if (showAll && activeCategory === 'All' && !query && filtered.length > 12) {
        moreHost.innerHTML = `<button type="button" class="btn btn-ghost" data-collapse-clips>Show Compact 12-Clip View</button>`;
        moreHost.querySelector('[data-collapse-clips]')?.addEventListener('click', () => {
          showAll = false;
          renderGallery();
        });
      } else {
        moreHost.innerHTML = '';
      }
    }

    // Wire lightbox prev/next cleanly against current visible slice
    const lb = containerEl.querySelector('[data-atlas-lightbox]');
    if (lb) {
      const prevBtn = lb.querySelector('[data-lb-prev]');
      const nextBtn = lb.querySelector('[data-lb-next]');
      if (prevBtn) {
        prevBtn.onclick = () => {
          if (lightboxIndex < 0 || !visible.length) return;
          openLightbox(visible, (lightboxIndex - 1 + visible.length) % visible.length);
        };
      }
      if (nextBtn) {
        nextBtn.onclick = () => {
          if (lightboxIndex < 0 || !visible.length) return;
          openLightbox(visible, (lightboxIndex + 1) % visible.length);
        };
      }
    }
  }

  // The homepage has its own feature explorer and only needs the clip library.
  const overview = options.libraryOnly ? '' : `
    <div class="atlas-audience-grid" aria-label="Who Blood Aura is built for">
      ${AUDIENCE_STORIES.map(
        (a) => `
        <button type="button" class="atlas-audience-card" data-audience-cat="${escapeHtml(a.filterCategory)}">
          <span class="atlas-audience-icon" aria-hidden="true">${a.icon}</span>
          <h3>${escapeHtml(a.title)}</h3>
          <p>${escapeHtml(a.copy)}</p>
          <span class="atlas-audience-tag">${escapeHtml(a.tag)} →</span>
        </button>`,
      ).join('')}
    </div>

    <div class="atlas-pillars-grid" aria-label="Everything inside Blood Aura v1.0.0">
      ${FEATURE_PILLARS.map(
        (p) => `
        <article class="atlas-pillar">
          <div class="atlas-pillar-head">
            <h3 class="atlas-pillar-title">${escapeHtml(p.title)}</h3>
            <span class="atlas-pillar-count">${escapeHtml(p.countLabel)}</span>
          </div>
          <p class="atlas-pillar-desc">${escapeHtml(p.description)}</p>
          <ul class="atlas-feature-chips">
            ${p.features.map((f) => `<li>${escapeHtml(f)}</li>`).join('')}
          </ul>
        </article>`,
      ).join('')}
    </div>`;

  containerEl.innerHTML = `${overview}
    <div class="atlas-video-header"${options.libraryOnly ? '' : ' id="video-library"'}>
      <div>
        <h3>All 49 clips</h3>
        <p data-atlas-match-count>Loading 49 real captured 720p demos…</p>
      </div>
      <input type="search" class="atlas-search" data-atlas-search placeholder="Search 49 demos (cinema, earth, synth, 120Hz)…" aria-label="Search 49 demo videos" />
    </div>

    <div class="atlas-toolbar">
      <div class="atlas-filter-pills" data-atlas-pills></div>
    </div>

    <div class="atlas-video-grid" data-atlas-gallery></div>
    <div class="atlas-more-row" data-atlas-more></div>

    <div class="atlas-lightbox" data-atlas-lightbox role="dialog" aria-modal="true" aria-label="Full HD Feature Demo Player" hidden>
      <div class="atlas-lightbox-dialog">
        <div class="atlas-lightbox-head">
          <h3 data-lb-title>Blood Aura Demo</h3>
          <button type="button" class="reel-btn" data-lb-close aria-label="Close video player">✕ Close</button>
        </div>
        <div class="atlas-lightbox-video-wrap">
          <video data-lb-video controls autoplay loop playsinline></video>
        </div>
        <div class="atlas-lightbox-foot">
          <p data-lb-summary></p>
          <div class="atlas-lightbox-nav">
            <span class="reel-badge" data-lb-counter></span>
            <button type="button" class="reel-btn" data-lb-prev>← Prev</button>
            <button type="button" class="reel-btn" data-lb-next>Next →</button>
          </div>
        </div>
      </div>
    </div>
  `;

  containerEl.querySelectorAll('[data-audience-cat]').forEach((card) => {
    card.addEventListener('click', () => {
      activeCategory = card.dataset.audienceCat || 'All';
      showAll = true;
      renderGallery();
      containerEl.querySelector('#video-library')?.scrollIntoView?.({ behavior: 'smooth', block: 'start' });
    });
  });

  const searchInput = containerEl.querySelector('[data-atlas-search]');
  searchInput?.addEventListener('input', (e) => {
    query = e.target.value || '';
    renderGallery();
  });

  const lb = containerEl.querySelector('[data-atlas-lightbox]');
  lb?.querySelector('[data-lb-close]')?.addEventListener('click', closeLightbox);
  lb?.addEventListener('click', (e) => {
    if (e.target === lb) closeLightbox();
  });

  const onKeyDown = (e) => {
    if (lightboxIndex < 0) return;
    if (e.key === 'Escape') closeLightbox();
    else if (e.key === 'ArrowLeft') lb?.querySelector('[data-lb-prev]')?.click();
    else if (e.key === 'ArrowRight') lb?.querySelector('[data-lb-next]')?.click();
  };
  if (typeof document !== 'undefined') {
    document.addEventListener('keydown', onKeyDown);
  }
  if (doc && typeof doc.addEventListener === 'function') {
    doc.addEventListener('visibilitychange', onVisibilityChange);
  }

  if (allClips.length) {
    renderGallery();
  } else if (typeof fetch === 'function') {
    fetch(manifestUrl)
      .then((r) => (r.ok ? r.json() : null))
      .then((data) => {
        if (Array.isArray(data?.clips)) {
          allClips = data.clips;
          renderGallery();
        }
      })
      .catch(() => {});
  }

  return {
    setCategory(cat) {
      activeCategory = cat || 'All';
      renderGallery();
    },
    setQuery(q) {
      query = q || '';
      if (searchInput) searchInput.value = query;
      renderGallery();
    },
    getClips: () => allClips,
    destroy() {
      if (typeof document !== 'undefined') {
        document.removeEventListener('keydown', onKeyDown);
      }
      if (doc && typeof doc.removeEventListener === 'function') {
        doc.removeEventListener('visibilitychange', onVisibilityChange);
      }
      stopHoverPreview();
      closeLightbox();
      containerEl.innerHTML = '';
    },
  };
}
