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
  const loaded = (id) => {
    if (signal.aborted) return;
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
    if (!app || app.session) return;
    try {
      await app.enter(mode);
    } catch (error) {
      if (!signal.aborted) status.textContent = error.message;
    }
  };
  const headsetModes = async () => {
    const xr = view.navigator.xr;
    if (!xr?.isSessionSupported) return;
    const [hasAR, hasVR] = await Promise.all([
      xr.isSessionSupported('immersive-ar').catch(() => false),
      xr.isSessionSupported('immersive-vr').catch(() => false),
    ]);
    if (signal.aborted || !app) return;
    ar.hidden = !hasAR;
    vr.hidden = !hasVR;
  };
  const loadFallback = async (id) => {
    if (fallback) return fallback.loadWorld(id);
    const { mountLiveWasmRunner } = await import('./live-wasm-runner.js');
    if (signal.aborted) return null;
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
  const openHost = async (url) => {
    if (app) return app.open(url);
    if (!view.WebGL2RenderingContext) return false;
    const { run } = await import('../xr/host/run.js');
    if (signal.aborted) return false;
    const canvas = doc.createElement('canvas');
    canvas.setAttribute('aria-label', 'Interactive Blood XR world');
    container.replaceChildren(canvas);
    try {
      const host = await run(canvas, url, {
        controls: { twoHands: true },
        onOpening: (host) => {
          if (signal.aborted) host.dispose();
          else app = host;
        },
        onError: (error) => report('error', error.message),
      });
      if (signal.aborted) {
        await host.dispose();
        return false;
      }
      app = host;
      dialog.dataset.renderer = 'webgl2';
      syncAudio();
      app.enableAudio();
      headsetModes().catch(() => {});
      return true;
    } catch (error) {
      app = null;
      if (error.code === 'graphics') return false;
      throw error;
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
        await app.dispose();
        app = null;
      }
      if (!fallback && await openHost(url)) {
        if (token === generation) loaded(id);
        return;
      }
      if (signal.aborted || token !== generation) return;
      const session = await loadFallback(id);
      if (signal.aborted || token !== generation) return;
      if (!session) throw new Error(fallback.getTelemetry().error || 'No WASM session');
      loaded(id);
    } catch (error) {
      if (token === generation) report('error', error.message);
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
    app?.dispose();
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
