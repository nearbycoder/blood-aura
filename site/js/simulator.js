// Blood Aura — live spatial simulator: canvas stage controller + playground HUD/control deck.
// SpatialStage handles camera parallax, look-drag, direct 6DoF panel manipulation, hand tools
// and keyboard shortcuts. PlaygroundUI wires the dock, drawer, modes, dimming slider, gesture
// bar, inspector, gaming HUD and the Blood XR WASM player.

import { SpatialRenderer } from './renderer.js';
import { AdaptiveDprGovernor, createRendererPerfTelemetry } from './renderer-perf.js';
import {
  MODES,
  MODE_BY_ID,
  APPS,
  APP_BY_ID,
  APP_CATEGORIES,
  WORLD_BY_ID,
  LAYOUT_BY_ID,
  THEMES,
  THEME_LIST,
  PUCK_LABELS,
  ANCHOR_LABELS,
  DIM_LABELS,
} from './protocol-data.js';

const clamp = (n, min, max) => Math.min(max, Math.max(min, n));
const $ = (id) => document.getElementById(id);

// ── Spatial stage (one canvas) ───────────────────────────────────────────────

export class SpatialStage {
  /**
   * @param {HTMLCanvasElement} canvas
   * @param {import('./world.js').SpatialWorld} world
   * @param {{interactive?: boolean, wheel?: boolean, compact?: boolean, root?: HTMLElement, dprCap?: number, onToast?: Function, onToolChange?: Function, onFps?: Function}} [options]
   */
  constructor(canvas, world, options = {}) {
    this.canvas = canvas;
    this.world = world;
    this.interactive = options.interactive !== false;
    this.wheel = options.wheel !== false;
    this.compact = Boolean(options.compact);
    this.root = options.root || canvas.closest('[data-stage-root]') || canvas.parentElement;
    this.renderer = new SpatialRenderer(canvas, { compact: this.compact, dprCap: options.dprCap });
    this.tool = 'direct';
    this.look = { yaw: 0, pitch: 0 };
    this.parallax = { x: 0, y: 0, targetX: 0, targetY: 0 };
    this.orbit = 0;
    this.pointer = { x: 0, y: 0, inside: false, nx: 0, ny: 0 };
    this.hover = null;
    this.drag = null;
    this._pointerId = null;
    this.flash = 0;
    this.fps = 60;
    this.onToast = options.onToast || (() => {});
    this.onToolChange = options.onToolChange || (() => {});
    this.onFps = options.onFps || (() => {});
    this.onFirstFrame = options.onFirstFrame || (() => {});

    this._running = false;
    this._raf = 0;
    this._last = 0;
    this._frames = 0;
    this._fpsWindow = 0;
    this._visible = true;
    this._firedFirst = false;
    this._reducedMotion = Boolean(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches);

    // Adaptive DPR governor: steps effective DPR smoothly on slow devices while
    // keeping native crispness on high-end displays. Frame-time telemetry feeds
    // both the governor and the compact HUD perf snapshot.
    const maxDpr = options.dprCap ?? (this.compact ? 1.75 : 2);
    this.dprGovernor = new AdaptiveDprGovernor({
      maxDpr,
      prefersReducedMotion: this._reducedMotion,
      visible: !document.hidden,
      onChange: () => this._applyAdaptiveDpr(),
    });
    if (typeof this.dprGovernor.getDpr !== 'function') {
      this.dprGovernor.getDpr = () => this.dprGovernor.dpr;
    }
    this.perfTelemetry = createRendererPerfTelemetry({
      governor: this.dprGovernor,
      dpr: maxDpr,
      capacity: options.telemetryCapacity,
    });
    this._applyAdaptiveDpr();

    this._tick = this._tick.bind(this);
    this._bind();
    this._unsubscribe = world.subscribe((event) => this._onWorldEvent(event));

    if (typeof ResizeObserver !== 'undefined') {
      this._ro = new ResizeObserver(() => {
        this._applyAdaptiveDpr();
        this.renderer.resize();
      });
      this._ro.observe(canvas);
    }
    if (typeof IntersectionObserver !== 'undefined') {
      this._io = new IntersectionObserver(
        (entries) => {
          for (const entry of entries) {
            this._visible = entry.isIntersecting;
            this.dprGovernor.setVisible(this._visible && !document.hidden);
          }
          this._last = 0;
          if (this._visible) {
            this._resumeFrameLoop();
          } else {
            cancelAnimationFrame(this._raf);
            this._raf = 0;
          }
        },
        { rootMargin: '80px' },
      );
      this._io.observe(this.root || canvas);
    }
    this._onVisibility = () => {
      const visible = !document.hidden;
      this.dprGovernor.setVisible(visible && this._visible);
      this._last = 0;
      if (visible) {
        this._resumeFrameLoop();
      } else {
        this._cancelPointer();
        cancelAnimationFrame(this._raf);
        this._raf = 0;
      }
    };
    document.addEventListener('visibilitychange', this._onVisibility);
  }

  _deviceDpr() {
    const ratio = typeof window !== 'undefined' ? window.devicePixelRatio : 1;
    return ratio > 0 ? ratio : 1;
  }

  _adaptiveDpr() {
    if (typeof this.dprGovernor?.getDpr === 'function') {
      return Math.min(window.devicePixelRatio || 1, this.dprGovernor.getDpr());
    }
    return Math.min(window.devicePixelRatio || 1, this.dprGovernor?.currentDpr ?? 1);
  }

  _applyAdaptiveDpr() {
    this.dpr = this._adaptiveDpr();
    if (this.renderer) this.renderer.dprCap = this.dpr;
    return this.dpr;
  }

  /** Compact performance snapshot (fps, p95/p99 frame ms, DPR, governor state). */
  getPerfSnapshot() {
    const telemetry = this.perfTelemetry.snapshot();
    return {
      ...telemetry,
      fps: telemetry.fps > 0 ? telemetry.fps : this.fps,
      stageFps: this.fps,
      deviceDpr: this._deviceDpr(),
      effectiveDpr: this._adaptiveDpr(),
      dpr: this.dprGovernor.dpr,
      governor: this.dprGovernor.snapshot(),
    };
  }

  _resumeFrameLoop() {
    if (!this._running || !this._visible || document.hidden || this._raf) return;
    this._last = 0;
    this._raf = requestAnimationFrame(this._tick);
  }

  start() {
    if (this._running) return;
    this._running = true;
    this._last = 0;
    this._resumeFrameLoop();
  }

  stop() {
    this._running = false;
    cancelAnimationFrame(this._raf);
    this._raf = 0;
  }

  destroy() {
    this.stop();
    this._unsubscribe?.();
    this._ro?.disconnect();
    this._io?.disconnect();
    document.removeEventListener('visibilitychange', this._onVisibility);
    this._unbind?.();
    this.renderer.destroy();
  }

  /** Changes the active hand tool: direct | pinch | curve | puck. */
  setTool(tool) {
    const next = ['direct', 'pinch', 'curve', 'puck'].includes(tool) ? tool : 'direct';
    if (next === this.tool) return;
    this.tool = next;
    this.canvas.dataset.tool = next;
    if (!this.interactive) return;
    this._refreshCursor();
    this.onToolChange(next);
  }

  cycleTool() {
    const order = ['direct', 'pinch', 'curve', 'puck'];
    this.setTool(order[(order.indexOf(this.tool) + 1) % order.length]);
  }

  focus() {
    if (this.interactive && this.root && typeof this.root.focus === 'function') {
      try {
        this.root.focus({ preventScroll: true });
      } catch {
        this.root.focus();
      }
    }
  }

  recenterCamera() {
    this.look.yaw = 0;
    this.look.pitch = 0;
    this.orbit = 0;
    this.parallax.x = 0;
    this.parallax.y = 0;
    this.parallax.targetX = 0;
    this.parallax.targetY = 0;
  }

  flashPulse(amount = 1) {
    this.flash = Math.max(this.flash, amount);
  }

  _localPoint(event) {
    const rect = this.canvas.getBoundingClientRect();
    const x = event.clientX - rect.left;
    const y = event.clientY - rect.top;
    return {
      x,
      y,
      nx: clamp((x / Math.max(1, rect.width)) * 2 - 1, -1.4, 1.4),
      ny: clamp(1 - (y / Math.max(1, rect.height)) * 2, -1.4, 1.4),
      inside: x >= 0 && y >= 0 && x <= rect.width && y <= rect.height,
    };
  }

  _eventFromOtherPointer(event) {
    return this._pointerId != null && event?.pointerId != null && event.pointerId !== this._pointerId;
  }

  _endPointerDrag(event, { releaseCapture = true } = {}) {
    const drag = this.drag;
    const pointerId = this._pointerId;
    this.drag = null;
    this._pointerId = null;
    if (releaseCapture && pointerId != null) {
      try {
        this.canvas.releasePointerCapture(pointerId);
      } catch {
        /* ignore */
      }
    }
    if (drag && drag.mode === 'look' && !drag.moved && this.interactive) {
      // A plain click on empty space clears the hover highlight until the pointer moves again.
      this.hover = null;
    }
    if (event && Number.isFinite(event.clientX) && Number.isFinite(event.clientY)) {
      this._refreshCursor(this._localPoint(event));
    } else {
      this._refreshCursor();
    }
  }

  _refreshCursor(over) {
    if (!this.interactive) {
      this.canvas.style.cursor = this.drag?.mode === 'look' ? 'grabbing' : 'grab';
      return;
    }
    if (this.drag) {
      const map = { move: 'grabbing', look: 'grabbing', resize: 'nwse-resize', curve: 'ew-resize' };
      this.canvas.style.cursor = map[this.drag.mode] || 'grabbing';
      return;
    }
    const point = over || this.pointer;
    if (!point.inside) {
      this.canvas.style.cursor = 'default';
      return;
    }
    this.canvas.style.cursor = this.renderer.cursorFor(point.x, point.y, this.tool);
  }

  _bind() {
    const canvas = this.canvas;
    const opts = { passive: false };

    this._onPointerMove = (event) => {
      if (this._eventFromOtherPointer(event)) return;
      const point = this._localPoint(event);
      this.pointer = { ...point };
      if (point.inside) {
        this.parallax.targetX = point.nx;
        this.parallax.targetY = point.ny;
      } else {
        this.parallax.targetX = 0;
        this.parallax.targetY = 0;
      }

      if (this.drag) {
        const drag = this.drag;
        if (drag.mode === 'look') {
          const dx = event.clientX - drag.startX;
          const dy = event.clientY - drag.startY;
          if (Math.abs(dx) + Math.abs(dy) > 2) drag.moved = true;
          this.look.yaw = clamp(drag.startYaw - dx * 0.0038, -Math.PI * 1.08, Math.PI * 1.08);
          this.look.pitch = clamp(drag.startPitch - dy * 0.003, -0.82, 0.82);
          return;
        }
        const dx = point.x - drag.startX;
        const dy = point.y - drag.startY;
        if (Math.abs(dx) + Math.abs(dy) > 1.5) drag.moved = true;
        const ppm = Math.max(30, drag.ppm);
        if (drag.mode === 'move') {
          this.world.updateWindow(drag.id, { x: drag.startWinX + dx / ppm, y: drag.startWinY - dy / ppm });
        } else if (drag.mode === 'resize') {
          this.world.updateWindow(drag.id, { w: drag.startW + dx / ppm });
        } else if (drag.mode === 'curve') {
          this.world.updateWindow(drag.id, {
            curve: clamp(drag.startCurve + dx * 0.22, 0, 60),
            w: clamp(drag.startW * Math.exp(-dy * 0.004), 0.4, 4.0),
          });
        }
        return;
      }

      if (this.interactive) {
        const hit = point.inside ? this.renderer.hitTest(point.x, point.y) : null;
        const changed = (hit?.id || null) !== (this.hover?.id || null) || (hit?.type || null) !== (this.hover?.type || null);
        this.hover = hit ? { id: hit.id, type: hit.type } : null;
        if (changed) this._refreshCursor(point);
      } else {
        this._refreshCursor(point);
      }
    };

    this._onPointerDown = (event) => {
      if (event.pointerType === 'mouse' && event.button !== 0) return;
      if (this._pointerId != null || this.drag) return;
      const point = this._localPoint(event);
      this.pointer = { ...point };
      this._pointerId = event.pointerId ?? null;
      if (this._pointerId != null) {
        try {
          canvas.setPointerCapture(this._pointerId);
        } catch {
          /* not fatal */
        }
      }

      if (!this.interactive) {
        this.drag = { mode: 'look', startX: event.clientX, startY: event.clientY, startYaw: this.look.yaw, startPitch: this.look.pitch, moved: false };
        this._refreshCursor(point);
        return;
      }

      this.focus();
      const hit = this.renderer.hitTest(point.x, point.y);
      if (!hit) {
        this.drag = { mode: 'look', startX: event.clientX, startY: event.clientY, startYaw: this.look.yaw, startPitch: this.look.pitch, moved: false };
        this._refreshCursor(point);
        return;
      }
      event.preventDefault();

      if (hit.type === 'parked') {
        const win = this.world.unparkWindow(hit.id);
        if (win) this.onToast(`Restored ${win.title} from the orbital dock.`);
        return;
      }
      if (hit.type === 'close') {
        const win = this.world.closeWindow(hit.id);
        if (win) this.onToast(`Closed ${win.title}.`);
        return;
      }
      if (hit.type === 'pin') {
        const win = this.world.togglePin(hit.id);
        if (win) this.onToast(win.pinned ? `Pinned ${win.title} · 6DoF world anchor.` : `Unpinned ${win.title} · free floating.`);
        return;
      }

      const win = hit.hit?.win;
      if (!win) return;
      this.world.setFocus(hit.id);
      const hitInfo = hit.hit;
      if (hit.type === 'resize') {
        this.drag = { mode: 'resize', id: hit.id, startX: point.x, startY: point.y, startW: win.w, ppm: hitInfo.ppm, moved: false };
      } else if (this.tool === 'curve') {
        this.drag = { mode: 'curve', id: hit.id, startX: point.x, startY: point.y, startCurve: win.curve, startW: win.w, ppm: hitInfo.ppm, moved: false };
      } else {
        this.drag = { mode: 'move', id: hit.id, startX: point.x, startY: point.y, startWinX: win.x, startWinY: win.y, ppm: hitInfo.ppm, moved: false };
      }
      this._refreshCursor(point);
    };

    this._onPointerUp = (event) => {
      if (this._eventFromOtherPointer(event)) return;
      this._endPointerDrag(event);
    };

    this._onLostPointerCapture = (event) => {
      if (this._eventFromOtherPointer(event)) return;
      if (!this.drag && this._pointerId == null) return;
      this._endPointerDrag(null, { releaseCapture: false });
    };

    this._onWindowPointerEnd = (event) => {
      if (!this.drag && this._pointerId == null) return;
      if (this._eventFromOtherPointer(event)) return;
      this._endPointerDrag(event);
    };

    this._cancelPointer = () => {
      if (this.drag || this._pointerId != null) this._endPointerDrag(null);
      this._onPointerLeave();
    };

    this._onPointerLeave = () => {
      if (this.drag) return;
      this.pointer = { x: 0, y: 0, inside: false, nx: 0, ny: 0 };
      this.parallax.targetX = 0;
      this.parallax.targetY = 0;
      if (this.interactive) this.hover = null;
      this._refreshCursor();
    };

    this._onWheel = (event) => {
      if (!this.interactive || !this.wheel) return;
      const point = this._localPoint(event);
      const hit = point.inside ? this.renderer.hitTest(point.x, point.y) : null;
      const win = hit?.hit?.win;
      if (!hit || !win || hit.type === 'parked') return;
      event.preventDefault();
      if (this.tool === 'curve' || event.shiftKey) {
        this.world.updateWindow(win.id, { curve: clamp(win.curve + (event.deltaY < 0 ? 3 : -3), 0, 60) });
      } else if (this.tool === 'puck') {
        this.world.updateWindow(win.id, { w: clamp(win.w * (event.deltaY < 0 ? 1.05 : 0.95), 0.4, 4.0) });
      } else {
        this.world.updateWindow(win.id, { z: clamp(win.z + (event.deltaY < 0 ? 0.12 : -0.12), 1.0, 4.5) });
      }
      const updated = this.world.windows.find((w) => w.id === win.id);
      if (updated) this.onToast(`${updated.title} · ${updated.w.toFixed(2)}m wide · ${Math.round(updated.curve)}° curve · ${updated.z.toFixed(2)}m deep`);
    };

    this._onDoubleClick = (event) => {
      if (!this.interactive) return;
      const point = this._localPoint(event);
      const hit = this.renderer.hitTest(point.x, point.y);
      if (hit && (hit.type === 'panel' || hit.type === 'resize')) {
        this.world.execute('focus_window', { windowId: hit.id }, { source: 'gesture' });
        return;
      }
      if (!hit) {
        this.world.execute('recenter_space', { includePinned: false }, { source: 'gesture' });
      }
    };

    this._onKeyDown = (event) => {
      if (!this.interactive) return;
      const target = event.target;
      const tag = target?.tagName;
      if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || target?.isContentEditable) return;
      if (event.metaKey || event.ctrlKey || event.altKey) return;
      const key = event.key;
      if (event.repeat && key !== '[' && key !== ']') {
        // Ignore key auto-repeat for one-shot commands (pin/close/tool toggles).
        if (key === 'Delete' || key === 'Backspace') event.preventDefault();
        return;
      }
      let handled = true;
      if (key >= '1' && key <= '5') {
        const mode = MODES[Number(key) - 1];
        if (mode) this.world.execute('switch_mode', { mode: mode.id }, { source: 'ui' });
      } else if (key === '[' || key === ']') {
        const level = clamp(this.world.dimming + (key === ']' ? 1 : -1), 0, 5);
        this.world.execute('set_electrochromic_dimming', { level }, { source: 'ui' });
      } else if (key === 'p' || key === 'P') {
        const win = this.world.togglePin(this.world.focusId);
        this.onToast(win ? (win.pinned ? `Pinned ${win.title} · 6DoF anchor.` : `Unpinned ${win.title}.`) : 'No panel focused.');
      } else if (key === 'Delete' || key === 'Backspace') {
        const win = this.world.closeWindow(this.world.focusId);
        this.onToast(win ? `Closed ${win.title}.` : 'No panel focused.');
      } else if (key === 'c' || key === 'C') {
        this.setTool(this.tool === 'curve' ? 'direct' : 'curve');
      } else if (key === 'g' || key === 'G') {
        this.setTool(this.tool === 'pinch' ? 'direct' : 'pinch');
      } else if (key === 'r' || key === 'R') {
        this.world.execute('recenter_space', { includePinned: false }, { source: 'gesture' });
      } else if (key === 'Escape') {
        if (this.tool !== 'direct') this.setTool('direct');
      } else {
        handled = false;
      }
      if (handled) event.preventDefault();
    };

    canvas.addEventListener('pointermove', this._onPointerMove);
    canvas.addEventListener('pointerdown', this._onPointerDown);
    canvas.addEventListener('pointerup', this._onPointerUp);
    canvas.addEventListener('pointercancel', this._onPointerUp);
    canvas.addEventListener('lostpointercapture', this._onLostPointerCapture);
    canvas.addEventListener('pointerleave', this._onPointerLeave);
    canvas.addEventListener('wheel', this._onWheel, opts);
    canvas.addEventListener('dblclick', this._onDoubleClick);
    const canListenWindow = typeof window !== 'undefined' && typeof window.addEventListener === 'function';
    if (canListenWindow) {
      window.addEventListener('pointerup', this._onWindowPointerEnd);
      window.addEventListener('pointercancel', this._onWindowPointerEnd);
      window.addEventListener('blur', this._cancelPointer);
    }
    if (this.interactive && this.root) this.root.addEventListener('keydown', this._onKeyDown);

    this._unbind = () => {
      this._cancelPointer();
      canvas.removeEventListener('pointermove', this._onPointerMove);
      canvas.removeEventListener('pointerdown', this._onPointerDown);
      canvas.removeEventListener('pointerup', this._onPointerUp);
      canvas.removeEventListener('pointercancel', this._onPointerUp);
      canvas.removeEventListener('lostpointercapture', this._onLostPointerCapture);
      canvas.removeEventListener('pointerleave', this._onPointerLeave);
      canvas.removeEventListener('wheel', this._onWheel, opts);
      canvas.removeEventListener('dblclick', this._onDoubleClick);
      if (canListenWindow) {
        window.removeEventListener('pointerup', this._onWindowPointerEnd);
        window.removeEventListener('pointercancel', this._onWindowPointerEnd);
        window.removeEventListener('blur', this._cancelPointer);
      }
      if (this.root) this.root.removeEventListener('keydown', this._onKeyDown);
    };
  }

  _onWorldEvent(event) {
    if (event.type === 'command') {
      if (event.name === 'recenter_space' || event.name === 'switch_mode') {
        this.recenterCamera();
      }
      if (event.name === 'capture_spatial_moment') {
        this.flashPulse(1);
      }
      if (event.name === 'start_voice_clone') {
        this.flashPulse(0.35);
      }
    } else if (event.type === 'change') {
      if (event.reason === 'park-window') {
        this.pointer = { ...this.pointer };
      }
    }
  }

  _tick(now) {
    this._raf = 0;
    if (!this._running) return;
    if (!this._visible || document.hidden) {
      this._last = 0;
      this.dprGovernor.setVisible(false);
      return;
    }
    this._raf = requestAnimationFrame(this._tick);

    const prevNow = this._last;
    const rawFrameMs = prevNow ? now - prevNow : 0;
    const dt = prevNow ? clamp(rawFrameMs / 1000, 0.001, 0.05) : 0.016;
    this._last = now;

    // Feed real frame delta ms into the adaptive DPR governor and telemetry.
    if (rawFrameMs > 0) {
      this.dprGovernor.record(rawFrameMs);
      this.perfTelemetry.recordFrame(rawFrameMs);
      this._applyAdaptiveDpr();
    }

    const time = now / 1000;

    // Camera: carousel auto-orbit + pointer-feel parallax + drag look.
    if (!this._reducedMotion) {
      if (this.world.layout === 'carousel_ring' && !this.drag) this.orbit += dt * 0.24;
      else if (this.world.layout !== 'carousel_ring') this.orbit *= Math.exp(-dt * 4);
    } else {
      this.orbit = 0;
      this.parallax.targetX = 0;
      this.parallax.targetY = 0;
    }
    const ease = 1 - Math.exp(-dt * 5.5);
    this.parallax.x += (this.parallax.targetX - this.parallax.x) * ease;
    this.parallax.y += (this.parallax.targetY - this.parallax.y) * ease;
    const camera = {
      yaw: this.look.yaw + this.orbit + this.parallax.x * 0.085,
      pitch: clamp(this.look.pitch + this.parallax.y * 0.05, -1.0, 1.0),
    };

    if (this.flash > 0.004) this.flash *= Math.exp(-dt * 6.5);
    else this.flash = 0;

    const fx = {
      hoverId: this.interactive && this.hover && this.hover.type !== 'parked' ? this.hover.id : null,
      hoverParkedId: this.interactive && this.hover?.type === 'parked' ? this.hover.id : null,
      flash: this.flash,
      tool: this.interactive ? this.tool : 'direct',
      pointer: { x: this.pointer.x, y: this.pointer.y, inside: this.pointer.inside && this.tool !== 'direct' },
      reducedMotion: this._reducedMotion,
    };

    this.renderer.render(this.world, camera, time, fx);

    if (!this._firedFirst) {
      this._firedFirst = true;
      this.onFirstFrame();
    }

    // Measured render cadence for the telemetry HUD.
    this._frames += 1;
    this._fpsWindow += dt;
    if (this._fpsWindow >= 0.4) {
      const measured = this._frames / this._fpsWindow;
      this.fps = this.fps * 0.5 + measured * 0.5;
      this._frames = 0;
      this._fpsWindow = 0;
      this.onFps(Math.round(this.fps));
    }
  }
}

// ── Playground HUD + control deck ────────────────────────────────────────────

export class PlaygroundUI {
  constructor(world, stage, options = {}) {
    this.world = world;
    this.stage = stage;
    this.doc = options.document || document;
    this.onVoiceFocus = options.onVoiceFocus || (() => {});
    this.root = $('sim-shell');
    this.el = {};
    this.toastTimer = 0;
    this.updateQueued = false;
    this.radialOpen = false;
    this.drawerOpen = false;
    this.lastFps = 60;
    this.xr = { state: 'canvas' };
    this._ids = [
      'sim-stage', 'sim-canvas', 'hud-mode-label', 'hud-layout-label', 'hud-refresh', 'hud-dim', 'hud-brightness',
      'hud-panels', 'hud-fps', 'hud-focus', 'hud-toast', 'hud-backend', 'btn-load-xr', 'btn-load-xr-label',
      'xr-dialog', 'xr-player', 'xr-status', 'xr-arcade',
      'gaming-hud', 'gaming-fps', 'gaming-hz', 'gaming-latency', 'gaming-panel-count', 'sim-captions', 'caption-speaker', 'caption-text',
      'radial-menu', 'mode-buttons', 'dim-slider', 'dim-output', 'dim-label', 'hz-buttons', 'theme-buttons',
      'dock', 'spawn-toggle', 'app-drawer', 'app-drawer-body', 'app-drawer-close', 'gesture-bar',
      'insp-title', 'insp-meta', 'insp-width', 'insp-width-out', 'insp-curve', 'insp-curve-out', 'insp-depth', 'insp-depth-out',
      'insp-focus', 'insp-pin', 'insp-close', 'insp-park', 'panel-inspector',
    ];
    for (const id of this._ids) this.el[this._camel(id)] = $(id);
    this.el.canvas = $('sim-canvas');
    this.el.radialButtons = Array.from(this.doc.querySelectorAll('#radial-menu [data-mode]'));

    if (this.stage) {
      this.stage.onToast = (message) => this.toast(message);
      this.stage.onToolChange = () => this.scheduleUpdate();
      this.stage.onFps = (fps) => this._onFps(fps);
    }
    this._populate();
    this._bind();
    this._unsubscribe = world.subscribe((event) => {
      if (event.type === 'command') this._onCommand(event);
      this.scheduleUpdate();
    });
    this.update();
  }

  _camel(id) {
    return id.replace(/-([a-z])/g, (_, ch) => ch.toUpperCase());
  }

  // ── Static button generation ──────────────────────────────────────────────

  _populate() {
    const dockApps = APPS.filter((app) => app.dock);
    if (this.el.dock) {
      this.el.dock.innerHTML = dockApps
        .map(
          (app) =>
            `<button type="button" class="dock-app" data-app="${app.id}" style="--app:${app.color}" title="Spawn ${app.title} — ${app.description}">` +
            `<span class="mono-badge" aria-hidden="true">${app.monogram}</span>` +
            `<span class="dock-app-label">${app.short}</span>` +
            `</button>`,
        )
        .join('');
    }

    if (this.el.appDrawerBody) {
      this.el.appDrawerBody.innerHTML = APP_CATEGORIES.map((category) => {
        const apps = APPS.filter((app) => app.category === category);
        if (!apps.length) return '';
        return (
          `<div class="drawer-group">` +
          `<div class="drawer-group-title"><span>${category}</span><b>${String(apps.length).padStart(2, '0')}</b></div>` +
          `<div class="drawer-apps">` +
          apps
            .map(
              (app) =>
                `<button type="button" class="drawer-app" data-app="${app.id}" style="--app:${app.color}" title="${app.description}">` +
                `<span class="mono-badge" aria-hidden="true">${app.monogram}</span>` +
                `<span class="drawer-app-text"><b>${app.title}</b><i>${app.kind === 'blood_xr_world' ? (WORLD_BY_ID[app.worldId]?.bundled ? 'Playable · Blood XR' : 'Simulator demo') : app.kind === 'dp_in_stream' ? 'USB-C DP-In feed' : app.kind === 'media_player' ? 'Media player' : app.kind === 'web_panel' ? 'Web panel' : 'Android app'}</i></span>` +
                `<span class="drawer-app-plus" aria-hidden="true">+</span>` +
                `</button>`,
            )
            .join('') +
          `</div>` +
          `</div>`
        );
      }).join('');
    }

    const modeDescriptions = MODES.map((mode) => `${mode.label}: ${mode.blurb}`).join('\n');
    for (const button of this.doc.querySelectorAll('#mode-buttons [data-mode]')) {
      if (button.dataset.bound) continue;
    }
    if (this.el.modeButtons) this.el.modeButtons.setAttribute('aria-description', modeDescriptions);
    for (const button of this.doc.querySelectorAll('#theme-buttons [data-theme]')) {
      const theme = THEMES[button.dataset.theme];
      if (theme) {
        button.style.setProperty('--swatch', theme.primary);
        button.style.setProperty('--swatch-2', theme.secondary);
        button.title = `${theme.label} theme`;
      }
    }
  }

  // ── Event binding ─────────────────────────────────────────────────────────

  _bind() {
    const doc = this.doc;

    this._onClick = (event) => {
      const target = event.target instanceof Element ? event.target : null;
      if (!target) return;

      const appButton = target.closest('[data-app]');
      if (appButton && (appButton.closest('#dock') || appButton.closest('#app-drawer-body'))) {
        this.spawnApp(appButton.dataset.app);
        return;
      }

      const modeButton = target.closest('#mode-buttons [data-mode], #radial-menu [data-mode]');
      if (modeButton) {
        const fromRadial = Boolean(modeButton.closest('#radial-menu'));
        this.world.execute('switch_mode', { mode: modeButton.dataset.mode }, { source: 'ui' });
        if (fromRadial) this.closeRadial();
        return;
      }

      const hzButton = target.closest('#hz-buttons [data-hz]');
      if (hzButton) {
        this.world.execute('set_refresh_rate', { hz: Number(hzButton.dataset.hz) }, { source: 'ui' });
        return;
      }

      const themeButton = target.closest('#theme-buttons [data-theme]');
      if (themeButton) {
        this.world.execute('customize_theme', { preset: themeButton.dataset.theme }, { source: 'ui' });
        return;
      }

      const gestureButton = target.closest('#gesture-bar [data-gesture]');
      if (gestureButton) {
        this._handleGesture(gestureButton.dataset.gesture);
        return;
      }

      if (target.closest('#spawn-toggle')) {
        this.setDrawer(!this.drawerOpen);
        return;
      }
      if (target.closest('#app-drawer-close')) {
        this.setDrawer(false);
        return;
      }
      if (target.closest('#radial-menu [data-radial-close]')) {
        this.closeRadial();
        return;
      }
      const radialAction = target.closest('#radial-menu [data-radial]');
      if (radialAction) {
        this._handleRadialAction(radialAction.dataset.radial);
        return;
      }
      if (target.closest('#btn-load-xr')) {
        this.loadNativeXr();
        return;
      }
      if (target.closest('#insp-focus')) {
        if (this.world.focusId) this.world.execute('focus_window', { windowId: this.world.focusId }, { source: 'ui' });
        return;
      }
      if (target.closest('#insp-pin')) {
        const win = this.world.windows.find((w) => w.id === this.world.focusId);
        if (win) {
          this.world.execute('pin_window', { windowId: win.id, anchorMode: win.pinned ? win.anchorMode : 'world_6dof' }, { source: 'ui' });
        }
        return;
      }
      if (target.closest('#insp-close')) {
        if (this.world.focusId) this.world.execute('close_app', { windowId: this.world.focusId }, { source: 'ui' });
        return;
      }
      if (target.closest('#insp-park')) {
        this._handleGesture('park');
      }
    };
    doc.addEventListener('click', this._onClick);

    this._onInput = (event) => {
      const target = event.target;
      if (!(target instanceof HTMLElement)) return;
      if (target.id === 'dim-slider') {
        this.world.execute('set_electrochromic_dimming', { level: Number(target.value) }, { source: 'ui' });
        return;
      }
      const win = this.world.windows.find((w) => w.id === this.world.focusId);
      if (!win) return;
      if (target.id === 'insp-width') this.world.updateWindow(win.id, { w: Number(target.value) });
      else if (target.id === 'insp-curve') this.world.updateWindow(win.id, { curve: Number(target.value) });
      else if (target.id === 'insp-depth') this.world.updateWindow(win.id, { z: Number(target.value) });
    };
    doc.addEventListener('input', this._onInput);

    this._onKeyDown = (event) => {
      if (this.el.xrDialog?.open || event.key !== 'Escape') return;
      if (this.radialOpen) {
        this.closeRadial();
        return;
      }
      if (this.drawerOpen) this.setDrawer(false);
    };
    doc.addEventListener('keydown', this._onKeyDown);
  }

  // ── Actions ───────────────────────────────────────────────────────────────

  spawnApp(appId) {
    const app = APP_BY_ID[appId];
    if (!app) return;
    if (WORLD_BY_ID[app.worldId]?.bundled) {
      this.setDrawer(false);
      this.world.execute('launch_blood_xr_world', { worldId: app.worldId, immersive: false }, { source: 'ui' });
      return;
    }
    this.world.execute('open_app', { target: app.id, kind: app.kind, slot: 'auto' }, { source: 'ui' });
  }

  setDrawer(open) {
    this.drawerOpen = Boolean(open);
    if (this.el.appDrawer) this.el.appDrawer.hidden = !this.drawerOpen;
    if (this.el.spawnToggle) {
      this.el.spawnToggle.setAttribute('aria-expanded', String(this.drawerOpen));
      this.el.spawnToggle.classList.toggle('is-open', this.drawerOpen);
    }
  }

  openRadial() {
    this.radialOpen = true;
    if (this.el.radialMenu) {
      this.el.radialMenu.hidden = false;
      // next frame so the CSS entrance transition plays
      requestAnimationFrame(() => this.el.radialMenu?.classList.add('is-open'));
    }
    if (this.drawerOpen) this.setDrawer(false);
    this.scheduleUpdate();
  }

  closeRadial() {
    if (!this.radialOpen) return;
    this.radialOpen = false;
    const menu = this.el.radialMenu;
    if (menu) {
      menu.classList.remove('is-open');
      const finish = () => {
        if (!this.radialOpen && menu) menu.hidden = true;
      };
      window.setTimeout(finish, 220);
    }
    this.scheduleUpdate();
  }

  _handleRadialAction(action) {
    if (action === 'voice') {
      this.closeRadial();
      this.onVoiceFocus();
      return;
    }
    if (action === 'dim-minus' || action === 'dim-plus') {
      const level = clamp(this.world.dimming + (action === 'dim-plus' ? 1 : -1), 0, 5);
      this.world.execute('set_electrochromic_dimming', { level }, { source: 'ui' });
      return;
    }
    if (action === 'recenter') {
      this.world.execute('recenter_space', { includePinned: false }, { source: 'gesture' });
      this.closeRadial();
      return;
    }
    if (action === 'xr') {
      this.world.execute('launch_blood_xr_world', { worldId: 'blood-hunt', immersive: true }, { source: 'ui' });
      this.closeRadial();
    }
  }

  _handleGesture(gesture) {
    if (!this.stage) return;
    if (gesture === 'radial') {
      if (this.radialOpen) this.closeRadial();
      else this.openRadial();
      return;
    }
    if (gesture === 'pinch' || gesture === 'curve' || gesture === 'puck') {
      if (this.stage.tool === gesture) {
        this.stage.setTool('direct');
        this.toast('Hand tool released · direct panel control.');
      } else {
        this.stage.setTool(gesture);
        if (gesture === 'pinch') this.toast('Pinch & Grab armed — drag any panel with one hand.');
        else if (gesture === 'curve') this.toast('Two-Hand Curve armed — drag a panel ↔ to bend it, ↕ to scale.');
        else this.toast(`Puck touchpad live — ${(PUCK_LABELS[this.world.hands.puckTouchpadMode] || 'laser pointer').toLowerCase()} cursor. Wheel over a panel to resize.`);
      }
      return;
    }
    if (gesture === 'park') {
      const win = this.world.parkWindow(this.world.focusId);
      if (win) this.toast(`Wrist flick · parked ${win.title} in the orbital dock. Click its dock card to restore it.`);
      else this.toast('Nothing to park — focus a panel first.', 'error');
      return;
    }
    if (gesture === 'recenter') {
      this.world.execute('recenter_space', { includePinned: false }, { source: 'gesture' });
    }
  }

  // ── Command events / toasts ───────────────────────────────────────────────

  _onCommand(event) {
    if (event.name === 'capture_spatial_moment') this.stage?.flashPulse(1);
    if (!event.ok) {
      if (event.source !== 'voice') this.toast(`✕ ${event.message}`, 'error');
      return;
    }
    if (event.name === 'launch_blood_xr_world' && event.result.immersive && WORLD_BY_ID[event.result.worldId]?.bundled) {
      this.loadNativeXr();
      return;
    }
    if (event.source === 'voice') return; // captions + transcript carry the reply
    this.toast(event.message);
  }

  toast(message, tone = 'info') {
    const toast = this.el.hudToast;
    if (!toast) return;
    toast.textContent = message;
    toast.dataset.tone = tone;
    toast.classList.add('is-visible');
    window.clearTimeout(this.toastTimer);
    this.toastTimer = window.setTimeout(() => toast.classList.remove('is-visible'), tone === 'error' ? 4600 : 3200);
  }

  _onFps(fps) {
    this.lastFps = fps;
    if (this.el.hudFps) this.el.hudFps.textContent = `${fps} FPS`;
    if (this.el.gamingFps) this.el.gamingFps.textContent = `${fps}`;
    if (this.xr.state === 'canvas' && this.el.hudBackend) this.el.hudBackend.textContent = `${fps} FPS · Canvas 2D`;
  }

  // ── HUD refresh ───────────────────────────────────────────────────────────

  scheduleUpdate() {
    if (this.updateQueued) return;
    this.updateQueued = true;
    requestAnimationFrame(() => {
      this.updateQueued = false;
      this.update();
    });
  }

  update() {
    const world = this.world;
    const el = this.el;
    const mode = MODE_BY_ID[world.mode] || MODES[0];
    const layout = LAYOUT_BY_ID[world.layout] || LAYOUT_BY_ID.panoramic_arc;
    const focused = world.windows.find((win) => win.id === world.focusId) || null;

    if (this.root) {
      this.root.dataset.mode = world.mode;
      this.root.dataset.theme = world.theme;
      this.root.dataset.layout = world.layout;
    }
    this.doc.documentElement.dataset.auraTheme = world.theme;

    if (el.hudModeLabel) el.hudModeLabel.textContent = mode.label;
    if (el.hudLayoutLabel) el.hudLayoutLabel.textContent = layout.label;
    if (el.hudRefresh) el.hudRefresh.textContent = `${world.refreshHz} Hz`;
    if (el.hudDim) el.hudDim.textContent = `DIM ${world.dimming}/5`;
    if (el.hudBrightness) el.hudBrightness.textContent = `${world.brightness}%`;
    if (el.hudPanels) el.hudPanels.textContent = `${world.windows.length} PANEL${world.windows.length === 1 ? '' : 'S'}`;
    if (el.hudFps) el.hudFps.textContent = `${Math.round(this.stage?.fps ?? this.lastFps)} FPS`;
    if (el.hudFocus) {
      el.hudFocus.textContent = focused
        ? `FOCUS · ${focused.title}${focused.pinned ? ' · PINNED' : ''}${focused.manual ? ' · MANUAL' : ''}`
        : 'NO PANEL FOCUSED';
    }

    for (const button of this.doc.querySelectorAll('#mode-buttons [data-mode], #radial-menu [data-mode]')) {
      const active = button.dataset.mode === world.mode;
      button.classList.toggle('is-active', active);
      button.setAttribute('aria-pressed', String(active));
    }

    if (el.dimSlider && this.doc.activeElement !== el.dimSlider) el.dimSlider.value = String(world.dimming);
    else if (el.dimSlider && Number(el.dimSlider.value) !== world.dimming) el.dimSlider.value = String(world.dimming);
    if (el.dimOutput) el.dimOutput.textContent = `${world.dimming} / 5`;
    if (el.dimLabel) el.dimLabel.textContent = DIM_LABELS[world.dimming] || '';
    if (el.dimSlider) {
      el.dimSlider.setAttribute('aria-valuetext', `Level ${world.dimming} of 5 — ${DIM_LABELS[world.dimming]}`);
      el.dimSlider.style.setProperty('--fill', `${(world.dimming / 5) * 100}%`);
    }
    if (this.root) this.root.style.setProperty('--dim', String(world.dimming));

    for (const button of this.doc.querySelectorAll('#hz-buttons [data-hz]')) {
      const active = Number(button.dataset.hz) === world.refreshHz;
      button.classList.toggle('is-active', active);
      button.setAttribute('aria-pressed', String(active));
    }
    for (const button of this.doc.querySelectorAll('#theme-buttons [data-theme]')) {
      const active = button.dataset.theme === world.theme;
      button.classList.toggle('is-active', active);
      button.setAttribute('aria-pressed', String(active));
    }

    // Inspector.
    const hasFocus = Boolean(focused);
    if (el.panelInspector) el.panelInspector.classList.toggle('is-disabled', !hasFocus);
    if (el.inspTitle) el.inspTitle.textContent = focused ? focused.title : 'No panel focused';
    if (el.inspMeta) {
      el.inspMeta.textContent = focused
        ? `${focused.id.toUpperCase()} · ${focused.pinned ? `PINNED · ${(ANCHOR_LABELS[focused.anchorMode] || '').toUpperCase()}` : 'FREE FLOATING'}`
        : 'Click a floating panel to inspect and transform it.';
    }
    for (const input of [el.inspWidth, el.inspCurve, el.inspDepth]) {
      if (input) input.disabled = !hasFocus;
    }
    for (const button of [el.inspFocus, el.inspPin, el.inspClose, el.inspPark]) {
      if (button) button.disabled = !hasFocus;
    }
    if (focused) {
      if (el.inspWidth) el.inspWidth.value = String(clamp(focused.w, 0.4, 3.6));
      if (el.inspWidthOut) el.inspWidthOut.textContent = `${focused.w.toFixed(2)} m`;
      if (el.inspCurve) el.inspCurve.value = String(Math.round(focused.curve));
      if (el.inspCurveOut) el.inspCurveOut.textContent = `${Math.round(focused.curve)}°`;
      if (el.inspDepth) el.inspDepth.value = String(clamp(focused.z, 1.0, 4.2));
      if (el.inspDepthOut) el.inspDepthOut.textContent = `${focused.z.toFixed(2)} m`;
      if (el.inspPin) el.inspPin.textContent = focused.pinned ? 'Unpin 6DoF' : 'Pin 6DoF';
    } else {
      if (el.inspWidthOut) el.inspWidthOut.textContent = '—';
      if (el.inspCurveOut) el.inspCurveOut.textContent = '—';
      if (el.inspDepthOut) el.inspDepthOut.textContent = '—';
      if (el.inspPin) el.inspPin.textContent = 'Pin 6DoF';
    }

    // Gesture bar pressed states.
    const tool = this.stage?.tool || 'direct';
    for (const button of this.doc.querySelectorAll('#gesture-bar [data-gesture]')) {
      const g = button.dataset.gesture;
      let pressed = false;
      if (g === 'radial') pressed = this.radialOpen;
      else if (g === 'pinch' || g === 'curve' || g === 'puck') pressed = tool === g;
      button.setAttribute('aria-pressed', String(pressed));
      button.classList.toggle('is-active', pressed);
    }

    // Gaming HUD overlay.
    const gaming = world.mode === 'hyper_gaming' || world.layout === 'gaming_cockpit';
    if (el.gamingHud) el.gamingHud.hidden = !gaming;
    if (gaming) {
      if (el.gamingHz) el.gamingHz.textContent = `${world.refreshHz} Hz`;
      if (el.gamingLatency) el.gamingLatency.textContent = world.gaming.lowLatencyMode ? 'X1S 3ms' : 'X1S bypass';
      if (el.gamingPanelCount) el.gamingPanelCount.textContent = `${world.windows.length} FEEDS`;
      if (el.gamingFps) el.gamingFps.textContent = `${Math.round(this.stage?.fps ?? this.lastFps)}`;
    }

    const selected = this.playableWorld();
    if (el.btnLoadXrLabel) el.btnLoadXrLabel.textContent = `Play ${selected.title}`;
    if (el.btnLoadXr) {
      el.btnLoadXr.title = `Run ${selected.title} in the Blood XR WebAssembly player`;
      el.btnLoadXr.setAttribute('aria-busy', String(this.xr.state === 'loading'));
    }
    if (el.hudBackend) el.hudBackend.textContent = `${Math.round(this.stage?.fps ?? this.lastFps)} FPS · Canvas 2D`;
  }

  playableWorld() {
    const focused = this.world.windows.find((win) => win.id === this.world.focusId);
    const selected = WORLD_BY_ID[focused?.worldId];
    return selected?.bundled ? selected : WORLD_BY_ID['blood-aura'];
  }

  // One player owns the render loop until the dialog closes, even during import or fetch.
  async loadNativeXr() {
    if (this.xr.state !== 'canvas') return;
    const selected = this.playableWorld();
    const { xrDialog, xrStatus, xrArcade } = this.el;
    const url = './arcade.html?world=' + encodeURIComponent(selected.id);
    if (!xrDialog?.showModal) {
      this.doc.defaultView.location.assign(url);
      return;
    }
    const current = { state: 'loading', abort: new AbortController(), player: null };
    this.xr = current;
    xrStatus.textContent = `Loading ${selected.title}…`;
    xrArcade.href = url;
    xrDialog.addEventListener('close', () => this.closeNativeXr(current), { once: true });
    xrDialog.showModal();
    this.stage?.stop();
    this.scheduleUpdate();
    try {
      const { mountWorldPlayer } = await import('./world-player.js');
      if (this.xr !== current) return;
      current.player = mountWorldPlayer(xrDialog, {
        initialId: selected.id,
        stageUrl: this.el.btnLoadXr?.dataset.xrWasm || './xr/blood-aura.wasm',
        signal: current.abort.signal,
        world: this.world,
      });
      current.state = 'player';
    } catch (error) {
      if (this.xr !== current) return;
      current.state = 'error';
      xrStatus.textContent = `Couldn’t start ${selected.title}. ${error.message}`;
    }
    this.scheduleUpdate();
  }

  closeNativeXr(current, resume = true) {
    if (current !== this.xr || current.state === 'canvas') return;
    this.xr = { state: 'canvas' };
    const loadedId = current.player?.loadedId;
    current.abort.abort();
    if (!resume) return;
    this.stage?.start();
    if (loadedId && (this.world.xr.immersive || this.playableWorld().id !== loadedId)) {
      this.world.execute('launch_blood_xr_world', { worldId: loadedId, immersive: false }, { source: 'ui' });
    }
    this.scheduleUpdate();
  }

  destroy() {
    this.closeNativeXr(this.xr, false);
    if (this.el.xrDialog?.open) this.el.xrDialog.close();
    this._unsubscribe?.();
    this.doc.removeEventListener('click', this._onClick);
    this.doc.removeEventListener('input', this._onInput);
    this.doc.removeEventListener('keydown', this._onKeyDown);
    window.clearTimeout(this.toastTimer);
  }
}

export default SpatialStage;
