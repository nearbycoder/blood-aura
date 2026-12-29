// Blood Aura — Voice console lifecycle and stale-event regression tests.
// Exercises VoiceConsole with a minimal fake DOM and deterministic clock so
// interrupted playback and teardown behavior stay verifiable in Node.

import test from 'node:test';
import assert from 'node:assert/strict';

import { VoiceConsole } from '../site/js/voice-console.js';
import { SpatialWorld } from '../site/js/world.js';

class FakeClassList {
  constructor() {
    this.tokens = new Set();
  }

  add(...tokens) {
    for (const token of tokens) this.tokens.add(token);
  }

  remove(...tokens) {
    for (const token of tokens) this.tokens.delete(token);
  }

  toggle(token, force) {
    const next = force === undefined ? !this.tokens.has(token) : Boolean(force);
    if (next) this.tokens.add(token);
    else this.tokens.delete(token);
    return next;
  }

  contains(token) {
    return this.tokens.has(token);
  }
}

class FakeElement {
  constructor(id = '') {
    this.id = id;
    this.dataset = {};
    this.style = {
      setProperty: (key, value) => {
        this.style[key] = value;
      },
    };
    this.classList = new FakeClassList();
    this.listeners = new Map();
    this.attributes = new Map();
    this.textContent = '';
    this.innerHTML = '';
    this.hidden = false;
    this.value = '';
    this.focusCount = 0;
    this.scrollCount = 0;
  }

  addEventListener(type, listener) {
    if (!this.listeners.has(type)) this.listeners.set(type, new Set());
    this.listeners.get(type).add(listener);
  }

  removeEventListener(type, listener) {
    this.listeners.get(type)?.delete(listener);
  }

  listenerCount(type) {
    return this.listeners.get(type)?.size ?? 0;
  }

  dispatchEvent(event) {
    event.target = this;
    for (const listener of [...(this.listeners.get(event.type) || [])]) listener.call(this, event);
    return true;
  }

  setAttribute(key, value) {
    this.attributes.set(key, String(value));
  }

  getAttribute(key) {
    return this.attributes.get(key) ?? null;
  }

  focus() {
    this.focusCount += 1;
  }

  select() {}

  scrollIntoView() {
    this.scrollCount += 1;
  }
}

class FakeCustomEvent {
  constructor(type, init = {}) {
    this.type = type;
    this.detail = init.detail;
    this.bubbles = Boolean(init.bubbles);
  }
}

function createClock() {
  let now = 0;
  let nextId = 1;
  const timers = new Map();

  const schedule = (fn, delay, repeat) => {
    const id = nextId;
    nextId += 1;
    const ms = Math.max(0, Number(delay) || 0);
    timers.set(id, { id, fn, at: now + ms, interval: repeat ? Math.max(1, ms) : null });
    return id;
  };

  const nextDue = (end) => {
    let due = null;
    for (const timer of timers.values()) {
      if (timer.at > end) continue;
      if (!due || timer.at < due.at || (timer.at === due.at && timer.id < due.id)) due = timer;
    }
    return due;
  };

  const runTimer = (timer) => {
    now = timer.at;
    if (timer.interval) timer.at = now + timer.interval;
    else timers.delete(timer.id);
    timer.fn();
  };

  return {
    get now() {
      return now;
    },
    setTimeout: (fn, delay) => schedule(fn, delay, false),
    clearTimeout: (id) => timers.delete(id),
    setInterval: (fn, delay) => schedule(fn, delay, true),
    clearInterval: (id) => timers.delete(id),
    pendingDelays() {
      return [...timers.values()].map((timer) => timer.at - now).sort((a, b) => a - b);
    },
    advance(ms) {
      const end = now + ms;
      for (let due = nextDue(end); due; due = nextDue(end)) runTimer(due);
      now = end;
    },
    advanceUntil(predicate, maxMs = 20000) {
      const end = now + maxMs;
      while (!predicate()) {
        const due = nextDue(end);
        if (!due) break;
        runTimer(due);
      }
      return predicate();
    },
  };
}

function createHarness(t) {
  const clock = createClock();
  const elements = new Map();
  const ids = [
    'voice-console', 'voice-orb', 'voice-wave', 'voice-prompts', 'voice-form', 'voice-input', 'voice-send',
    'voice-heard', 'voice-reply', 'voice-payload', 'voice-copy', 'voice-audio-toggle', 'voice-latency',
    'voice-speaker', 'voice-clone', 'voice-clone-name', 'voice-clone-bar', 'voice-clone-status', 'voice-status',
    'voice-state', 'caption-text', 'caption-speaker', 'sim-captions', 'sim-stage',
  ];
  for (const id of ids) elements.set(id, new FakeElement(id));

  const document = {
    getElementById: (id) => elements.get(id) || null,
    createElement: () => new FakeElement(),
    body: { appendChild() {} },
    execCommand: () => false,
  };

  const speech = {
    cancelled: 0,
    spoken: [],
    cancel() {
      this.cancelled += 1;
    },
    speak(utterance) {
      this.spoken.push(utterance);
    },
    getVoices() {
      return [];
    },
  };

  class FakeUtterance {
    constructor(text) {
      this.text = text;
    }
  }

  const window = {
    setTimeout: clock.setTimeout,
    clearTimeout: clock.clearTimeout,
    setInterval: clock.setInterval,
    clearInterval: clock.clearInterval,
    speechSynthesis: speech,
    SpeechSynthesisUtterance: FakeUtterance,
  };

  const saved = {
    window: globalThis.window,
    document: globalThis.document,
    Element: globalThis.Element,
    CustomEvent: globalThis.CustomEvent,
  };
  globalThis.window = window;
  globalThis.document = document;
  globalThis.Element = FakeElement;
  globalThis.CustomEvent = FakeCustomEvent;

  t.after(() => {
    if (saved.window === undefined) delete globalThis.window;
    else globalThis.window = saved.window;
    if (saved.document === undefined) delete globalThis.document;
    else globalThis.document = saved.document;
    if (saved.Element === undefined) delete globalThis.Element;
    else globalThis.Element = saved.Element;
    if (saved.CustomEvent === undefined) delete globalThis.CustomEvent;
    else globalThis.CustomEvent = saved.CustomEvent;
  });

  const world = new SpatialWorld();
  const voice = new VoiceConsole(world);
  return {
    voice,
    world,
    clock,
    speech,
    element: (id) => elements.get(id),
  };
}

test('a follow-up run started by aura:voice-done keeps ownership of the console UI', (t) => {
  const { voice, clock, element } = createHarness(t);
  const consoleEl = element('voice-console');
  const orb = element('voice-orb');
  let followUpStarted = false;

  consoleEl.addEventListener('aura:voice-done', () => {
    if (followUpStarted) return;
    followUpStarted = true;
    voice.run('Recenter my space');
  });

  voice.run('Open Solar');
  assert.equal(clock.advanceUntil(() => followUpStarted), true, 'first run should complete');
  assert.equal(voice.runId, 2);
  assert.equal(voice.state, 'listening', 'stale completion must not overwrite the new run state');
  assert.equal(consoleEl.dataset.state, 'listening');
  assert.equal(orb.dataset.state, 'listening');
  assert.equal(consoleEl.classList.contains('is-busy'), true, 'new run must stay busy');

  // The superseded completion must not leave its caption-hide timer behind.
  assert.equal(
    clock.pendingDelays().includes(3400),
    false,
    'stale completion must not schedule caption hiding for the new run',
  );
});

test('destroy clears pending focus pulses and detaches every console listener', (t) => {
  const { voice, clock, element } = createHarness(t);
  const input = element('voice-input');
  const orb = element('voice-orb');

  voice.focus({ scroll: false });
  voice.destroy();
  clock.advance(5000);

  assert.equal(input.focusCount, 0, 'destroyed console must not focus its input later');
  assert.equal(voice.state, 'idle', 'destroyed console must not pulse back to listening');
  assert.equal(orb.dataset.state, 'idle');
  assert.equal(element('voice-form').listenerCount('submit'), 0);
  assert.equal(element('voice-prompts').listenerCount('click'), 0);
  assert.equal(element('voice-copy').listenerCount('click'), 0);
  assert.equal(element('voice-audio-toggle').listenerCount('click'), 0);
  assert.equal(input.listenerCount('focus'), 0);
  assert.equal(input.listenerCount('blur'), 0);
});
