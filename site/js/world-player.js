// The simulator and the player share world ids, audio settings and a single foreground render loop.
import { BUNDLED_XR_WORLDS, WORLD_BY_ID } from './protocol-data.js';

// Keep the initial desktop view aligned with WorldHost.kt (pitch in radians).
export const START_PITCH = {
  'blood-aura': -0.25, 'aura-pulse': 0, 'aura-cinema': -0.12, 'aura-zen': -0.3,
  'aura-solar': -0.15, 'aura-beats': 0, 'aura-whiteboard': 0, 'aura-tabletop': -0.6,
  'aura-cyberdeck': -0.1, 'aura-earth': -0.05, 'aura-synth': 0, 'aura-studio3d': -0.12,
};

export function mountWorldPlayer(dialog, { world, initialId, signal, stageUrl }) {
  const doc = dialog.ownerDocument;
  const view = doc.defaultView;
  const get = (id) => dialog.querySelector('#xr-' + id);
  const container = get('player');
  const status = get('status');
  const select = get('select');
  const retry = get('retry');
  const reset = get('reset');
  const sound = get('sound');
  const ar = get('ar');
  const vr = get('vr');
  const on = (node, type, fn) => node.addEventListener(type, fn, { signal });
  let app = null;
  let fallback = null;
  let generation = 0;
  let loadedId = null;
  let opening = null;
  let entering = false;
  let disposing = Promise.resolve();
  const retired = new WeakSet();

  if (!select.length) {
    for (const { id, title } of BUNDLED_XR_WORLDS) select.add(new view.Option(title, id));
  }
  const report = (state, text) => {
    if (signal.aborted) return;
    dialog.dataset.state = state;
    container.setAttribute('aria-busy', String(state === 'loading'));
    status.textContent = text;
    retry.hidden = state !== 'error';
    reset.disabled = state !== 'live';
    select.disabled = state === 'loading';
  };
  const syncAudio = () => {
    const { muted, volumePercent } = world.audio;
    app?.audio.setVolume(muted ? 0 : volumePercent / 100);
    sound.textContent = muted ? 'Unmute' : 'Mute';
    sound.setAttribute('aria-pressed', String(muted));
  };
  const unsubscribe = world.subscribe(({ type, ok, name }) => {
    if (type === 'command' && ok && (name === 'audio_control' || name === 'load_workspace_snapshot')) syncAudio();
  });
  const recenter = () => {
    if (app) {
      app.controls.place(0, 1.6, 0);
      app.controls.lookAt(0, 1.6 + Math.tan(START_PITCH[loadedId] || 0), -1);
    } else fallback?.resetCamera();
  };
  const closeHost = (host) => {
    if (!host) return disposing;
    if (app === host) app = null;
    if (retired.has(host)) return disposing;
    retired.add(host);
    let result;
    try { result = host.dispose(); } catch { result = null; }
    const previous = disposing;
    disposing = Promise.all([previous, Promise.resolve(result).catch(() => {})]).then(() => {});
    return disposing;
  };
  const settleHost = async () => {
    while (true) {
      const current = disposing;
      await current;
      if (current === disposing) return;
    }
  };
  const loaded = (id) => {
    if (signal.aborted) return;
    if (app?.error) {
      report('error', app.error.message);
      return;
    }
    loadedId = id;
    select.value = id;
    get('arcade').href = './arcade.html?world=' + encodeURIComponent(id);
    recenter();
    const help = view.matchMedia('(pointer: coarse)').matches
      ? 'Use one finger for each hand. Tap to interact.'
      : 'Click to interact. Drag with the right mouse button to look around.';
    report('live', app ? help : 'Canvas preview · drag to orbit');
  };
  const enter = async (mode) => {
    if (!app || app.session || entering) return;
    entering = true;
    try {
      await app.enter(mode);
    } catch (error) {
      if (!signal.aborted) status.textContent = error.message;
    } finally {
      entering = false;
    }
  };
  const headsetModes = async (host) => {
    const xr = view.navigator.xr;
    if (!xr?.isSessionSupported) return;
    const [hasAR, hasVR] = await Promise.all([
      xr.isSessionSupported('immersive-ar').catch(() => false),
      xr.isSessionSupported('immersive-vr').catch(() => false),
    ]);
    if (signal.aborted || app !== host) return;
    ar.hidden = !hasAR;
    vr.hidden = !hasVR;
  };
  const loadFallback = async (id, token) => {
    if (fallback) return fallback.loadWorld(id);
    const { mountLiveWasmRunner } = await import('./live-wasm-runner.js');
    if (signal.aborted || token !== generation) return null;
    container.replaceChildren();
    dialog.dataset.renderer = 'canvas';
    fallback = mountLiveWasmRunner(container, {
      world: id,
      dpr: Math.min(1.5, view.devicePixelRatio || 1),
      wasmUrls: { 'blood-aura': stageUrl },
      wasmLoader: async (entry, url) => {
        const response = await view.fetch(url, { signal });
        if (!response.ok) throw new Error(`HTTP ${response.status} for ${entry.title}`);
        const bytes = await response.arrayBuffer();
        if (!WebAssembly.validate(bytes)) throw new Error(`Invalid WASM for ${entry.title}`);
        return bytes;
      },
    });
    return fallback.ready;
  };
  const openHost = async (url, token) => {
    if (app) {
      const host = app;
      const opened = await host.open(url);
      if (signal.aborted) {
        await closeHost(host);
        return 'cancelled';
      }
      if (token !== generation) return 'cancelled';
      const error = app?.error ?? host.error;
      if (error) {
        report('error', error.message);
        return 'error';
      }
      return opened ? 'opened' : 'cancelled';
    }
    if (!view.WebGL2RenderingContext) return 'unavailable';
    while (opening) {
      await opening;
      if (signal.aborted || token !== generation) return 'cancelled';
      if (app) return openHost(url, token);
    }
    await settleHost();
    if (signal.aborted || token !== generation) return 'cancelled';
    const { run } = await import('../xr/host/run.js');
    if (signal.aborted || token !== generation) return 'cancelled';
    const canvas = doc.createElement('canvas');
    canvas.setAttribute('aria-label', 'Interactive Blood XR world');
    container.replaceChildren(canvas);
    const pending = (async () => {
      let hostRef = null;
      try {
        const host = await run(canvas, url, {
          controls: { twoHands: true },
          onOpening: (openingHost) => {
            hostRef = openingHost;
            if (signal.aborted || token !== generation) closeHost(openingHost);
            else app = openingHost;
          },
          onError: (error) => {
            if (signal.aborted) return;
            if (hostRef ? hostRef !== app : token !== generation) return;
            report('error', error.message);
          },
        });
        if (signal.aborted) {
          await closeHost(host);
          return 'cancelled';
        }
        if (token !== generation) {
          if (app !== host) await closeHost(host);
          return 'cancelled';
        }
        app = host;
        if (host.error) {
          report('error', host.error.message);
          return 'error';
        }
        dialog.dataset.renderer = 'webgl2';
        syncAudio();
        app.enableAudio();
        headsetModes(host).catch(() => {});
        return 'opened';
      } catch (error) {
        if (hostRef && app === hostRef) app = null;
        if (hostRef) await closeHost(hostRef);
        if (error.code === 'graphics') return 'unavailable';
        throw error;
      }
    })();
    opening = pending;
    try {
      return await pending;
    } finally {
      if (opening === pending) opening = null;
    }
  };
  const load = async (id) => {
    if (!WORLD_BY_ID[id]?.bundled || signal.aborted) return;
    const token = ++generation;
    select.value = id;
    report('loading', `Loading ${WORLD_BY_ID[id].title}…`);
    const url = id === 'blood-aura' ? stageUrl : './xr/' + id + '.wasm';
    try {
      if (app?.error) {
        await closeHost(app);
        if (signal.aborted || token !== generation) return;
      }
      if (!fallback) {
        const opened = await openHost(url, token);
        if (signal.aborted || token !== generation) return;
        if (opened === 'opened') {
          loaded(id);
          return;
        }
        if (opened === 'cancelled') {
          report('error', 'The world could not be opened.');
          return;
        }
        if (opened !== 'unavailable') return;
      }
      if (signal.aborted || token !== generation) return;
      const session = await loadFallback(id, token);
      if (signal.aborted || token !== generation) return;
      if (!session) throw new Error(fallback.getTelemetry().error || 'No WASM session');
      loaded(id);
    } catch (error) {
      if (!signal.aborted && token === generation) report('error', error.message);
    }
  };

  on(select, 'change', () => load(select.value));
  on(retry, 'click', () => load(select.value));
  on(reset, 'click', recenter);
  on(sound, 'click', () => {
    world.execute('audio_control', { mute: !world.audio.muted }, { source: 'ui' });
    if (!world.audio.muted) app?.enableAudio();
  });
  on(ar, 'click', () => enter('immersive-ar'));
  on(vr, 'click', () => enter('immersive-vr'));
  signal.addEventListener('abort', () => {
    unsubscribe();
    fallback?.destroy();
    closeHost(app);
    container.replaceChildren();
    ar.hidden = vr.hidden = true;
    delete dialog.dataset.renderer;
    delete dialog.dataset.state;
  }, { once: true });
  syncAudio();
  return {
    ready: load(initialId),
    get loadedId() { return loadedId; },
    get host() { return app; },
    get preview() { return fallback; },
  };
}
