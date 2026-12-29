// Blood Aura — live Voice-to-Voice console.
// Simulates the full OpenAI Subscription tool-calling loop + local NeuTTS Mini 1 reply:
// prompt → intent parser → JSON tool call payload → live world mutations →
// word-by-word spatial captions (≈47 ms TTFA) → optional browser speech preview.

import { VOICE_BY_ID, VOICES } from './protocol-data.js';
import { parseVoicePrompt, buildAssistantReply } from './voice-parser.js';

const clamp = (n, min, max) => Math.min(max, Math.max(min, n));
const $ = (id) => document.getElementById(id);

const ORB_LABELS = {
  idle: 'idle',
  listening: 'listening · 4-mic array',
  thinking: 'thinking · OpenAI Subscription',
  speaking: 'speaking · NeuTTS Mini 1',
};

export class VoiceConsole {
  constructor(world, options = {}) {
    this.world = world;
    this.doc = options.document || document;
    this.audio = false;
    this.runId = 0;
    this.timers = [];
    this.captionTimer = 0;
    this.cloneTimer = 0;
    this.cloneTick = 0;
    this.copyTimer = 0;
    this.focusTimer = 0;
    this.pulseTimer = 0;
    this._destroyed = false;
    this._lastSpeakerKey = '';
    this.state = 'idle';

    const ids = [
      'voice-console', 'voice-orb', 'voice-wave', 'voice-prompts', 'voice-form', 'voice-input', 'voice-send',
      'voice-heard', 'voice-reply', 'voice-payload', 'voice-copy', 'voice-audio-toggle', 'voice-latency',
      'voice-speaker', 'voice-clone', 'voice-clone-name', 'voice-clone-bar', 'voice-clone-status', 'voice-status',
      'voice-state', 'caption-text', 'caption-speaker', 'sim-captions', 'sim-stage',
    ];
    this.el = {};
    for (const id of ids) this.el[id.replace(/-([a-z])/g, (_, ch) => ch.toUpperCase())] = $(id);

    this._buildWave();
    this._bind();
    this._unsubscribe = world.subscribe((event) => this._onWorldEvent(event));
    this._syncSpeaker();
    this._setOrb('idle');
    this._setPayload({
      status: 'idle',
      hint: 'Speak or type a command. Your OpenAI Subscription routes it to 24 spatial tools; NeuTTS Mini 1 answers locally.',
    });
  }

  _later(fn, ms) {
    const id = window.setTimeout(() => {
      this.timers = this.timers.filter((timer) => timer !== id);
      fn();
    }, ms);
    this.timers.push(id);
    return id;
  }

  _clearTimers() {
    for (const id of this.timers) window.clearTimeout(id);
    this.timers = [];
    window.clearTimeout(this.captionTimer);
  }

  _cancelSpeech() {
    try {
      if (typeof window.speechSynthesis !== 'undefined') window.speechSynthesis.cancel();
    } catch {
      /* speech synthesis is optional */
    }
  }

  _buildWave() {
    const wave = this.el.voiceWave;
    if (!wave) return;
    const bars = [];
    for (let i = 0; i < 36; i += 1) {
      const h = 18 + Math.round(64 * Math.abs(Math.sin(i * 1.37) * Math.cos(i * 0.61)));
      bars.push(`<span style="--i:${i};--h:${h}%"></span>`);
    }
    wave.innerHTML = bars.join('');
  }

  _bind() {
    this._onSubmit = (event) => {
      event.preventDefault();
      const value = this.el.voiceInput?.value ?? '';
      if (!value.trim()) {
        this.el.voiceInput?.focus();
        this._pulseOrb('listening');
        return;
      }
      this.run(value);
      this.el.voiceInput.value = '';
    };
    this.el.voiceForm?.addEventListener('submit', this._onSubmit);

    this._onPromptsClick = (event) => {
      const chip = event.target instanceof Element ? event.target.closest('[data-prompt]') : null;
      if (!chip) return;
      this.run(chip.dataset.prompt);
    };
    this.el.voicePrompts?.addEventListener('click', this._onPromptsClick);

    this._onCopy = async () => {
      const text = this.el.voicePayload?.textContent || '';
      if (!text) return;
      let copied = false;
      try {
        if (navigator.clipboard?.writeText) {
          await navigator.clipboard.writeText(text);
          copied = true;
        }
      } catch {
        copied = false;
      }
      if (this._destroyed) return;
      if (!copied) {
        try {
          const area = this.doc.createElement('textarea');
          area.value = text;
          area.setAttribute('readonly', '');
          area.style.position = 'fixed';
          area.style.opacity = '0';
          this.doc.body.appendChild(area);
          area.select();
          copied = this.doc.execCommand('copy');
          area.remove();
        } catch {
          copied = false;
        }
      }
      if (this.el.voiceCopy) {
        const original = this.el.voiceCopy.dataset.label || this.el.voiceCopy.textContent;
        this.el.voiceCopy.dataset.label = original;
        this.el.voiceCopy.textContent = copied ? 'Copied ✓' : 'Select to copy';
        window.clearTimeout(this.copyTimer);
        this.copyTimer = window.setTimeout(() => {
          if (this.el.voiceCopy) this.el.voiceCopy.textContent = this.el.voiceCopy.dataset.label || 'Copy';
        }, 1500);
      }
    };
    this.el.voiceCopy?.addEventListener('click', this._onCopy);

    this._onAudioToggle = () => this.toggleAudio();
    this.el.voiceAudioToggle?.addEventListener('click', this._onAudioToggle);

    this._onInputFocus = () => {
      if (this.state === 'idle') this._setOrb('listening');
    };
    this._onInputBlur = () => {
      if (this.state === 'listening') this._setOrb('idle');
    };
    this.el.voiceInput?.addEventListener('focus', this._onInputFocus);
    this.el.voiceInput?.addEventListener('blur', this._onInputBlur);
  }

  focus(options = {}) {
    const input = this.el.voiceInput;
    if (!input) return;
    if (options.scroll !== false) {
      const target = this.el.voiceConsole || input;
      target.scrollIntoView({ behavior: options.instant ? 'auto' : 'smooth', block: 'center' });
    }
    window.clearTimeout(this.focusTimer);
    this.focusTimer = window.setTimeout(() => {
      if (this._destroyed) return;
      input.focus({ preventScroll: true });
      this._pulseOrb('listening');
    }, options.instant ? 0 : 260);
  }

  _pulseOrb(state) {
    if (this.state !== 'idle') return;
    this._setOrb(state);
    window.clearTimeout(this.pulseTimer);
    this.pulseTimer = window.setTimeout(() => {
      if (this._destroyed) return;
      if (this.state === state && this.state !== 'speaking' && this.state !== 'thinking') this._setOrb('idle');
    }, 1600);
  }

  _setOrb(state) {
    this.state = state;
    const orb = this.el.voiceOrb;
    if (orb) orb.dataset.state = state;
    if (this.el.voiceConsole) this.el.voiceConsole.dataset.state = state;
    if (this.el.voiceState) this.el.voiceState.textContent = ORB_LABELS[state] || state;
  }

  _setPayload(payload) {
    if (!this.el.voicePayload) return;
    this.el.voicePayload.textContent = JSON.stringify(payload, null, 2);
    this.el.voicePayload.scrollTop = 0;
  }

  _syncSpeaker(force = false) {
    const voice = VOICE_BY_ID[this.world.voice.voiceId] || VOICES[0];
    const key = `${voice.id}|${this.world.voice.language}|${this.world.voice.speechRate}|${this.world.voice.spatialCaptions}`;
    if (!force && key === this._lastSpeakerKey) return;
    this._lastSpeakerKey = key;
    if (this.el.voiceSpeaker) {
      this.el.voiceSpeaker.textContent = `${voice.name} · ${this.world.voice.language} · ${this.world.voice.speechRate.toFixed(2)}×${this.world.voice.spatialCaptions ? ' · captions on' : ''}`;
    }
    if (this.el.voiceConsole) {
      this.el.voiceConsole.style.setProperty('--voice-rate', String(this.world.voice.speechRate));
    }
  }

  _onWorldEvent(event) {
    if (event.type === 'command' && event.name === 'start_voice_clone' && event.ok) {
      this._showClone(event.result?.clone || { name: event.args?.voiceName || 'My Voice' });
    }
    if (event.type === 'change' || event.type === 'command') this._syncSpeaker();
  }

  // ── Toast-free local captions overlay on the stage ────────────────────────

  _showCaptions(text, speaker) {
    const box = this.el.simCaptions;
    if (!box) return;
    window.clearTimeout(this.captionTimer);
    box.classList.add('is-visible');
    this.el.simStage?.classList.add('is-captioning');
    if (text != null && this.el.captionText) this.el.captionText.textContent = text;
    if (speaker && this.el.captionSpeaker) this.el.captionSpeaker.textContent = speaker;
  }

  _hideCaptionsSoon(delay = 3000) {
    window.clearTimeout(this.captionTimer);
    this.captionTimer = window.setTimeout(() => {
      this.el.simCaptions?.classList.remove('is-visible');
      this.el.simStage?.classList.remove('is-captioning');
    }, delay);
  }

  // ── Speech preview (Web Speech API standing in for NeuTTS Mini 1) ─────────

  toggleAudio() {
    const button = this.el.voiceAudioToggle;
    const supported = typeof window.speechSynthesis !== 'undefined' && typeof window.SpeechSynthesisUtterance !== 'undefined';
    if (!this.audio && !supported) {
      if (button) {
        button.setAttribute('aria-pressed', 'false');
        button.textContent = 'Audio: unavailable';
      }
      return;
    }
    this.audio = !this.audio;
    if (button) {
      button.setAttribute('aria-pressed', String(this.audio));
      button.classList.toggle('is-on', this.audio);
      button.textContent = this.audio ? 'Audio: On' : 'Audio: Off';
    }
    if (this.audio) {
      this._speak('Audio on. NeuTTS Mini 1 is ready.');
    } else {
      this._cancelSpeech();
    }
  }

  _speak(text) {
    if (!this.audio) return;
    if (typeof window.speechSynthesis === 'undefined' || typeof window.SpeechSynthesisUtterance === 'undefined') return;
    try {
      const synth = window.speechSynthesis;
      synth.cancel();
      const utterance = new window.SpeechSynthesisUtterance(text);
      const voice = VOICE_BY_ID[this.world.voice.voiceId] || VOICES[0];
      const language = this.world.voice.language || 'en';
      utterance.lang = language;
      utterance.rate = clamp((this.world.voice.speechRate || 1) * (voice.rate || 1), 0.55, 1.8);
      utterance.pitch = clamp(1 + ((voice.pitch || 1) - 1) * 0.85, 0.4, 1.9);
      const voices = typeof synth.getVoices === 'function' ? synth.getVoices() : [];
      if (voices.length) {
        const exact = voices.find((candidate) => candidate.lang?.toLowerCase() === language.toLowerCase());
        const base = language.split('-')[0].toLowerCase();
        const partial = voices.find((candidate) => candidate.lang?.toLowerCase().startsWith(base));
        if (exact || partial) utterance.voice = exact || partial;
      }
      synth.speak(utterance);
    } catch {
      /* audio preview is a progressive enhancement */
    }
  }

  // ── Main voice run ────────────────────────────────────────────────────────

  /**
   * Runs a prompt through the simulated OpenAI Subscription → 24-tool → NeuTTS loop.
   * @param {string} text
   */
  run(text) {
    const raw = String(text ?? '').trim();
    if (!raw) return;
    const runId = ++this.runId;
    this._clearTimers();
    this._cancelSpeech();
    this.el.voiceConsole?.classList.add('is-busy');

    const { toolCalls } = parseVoicePrompt(raw);
    const voice = VOICE_BY_ID[this.world.voice.voiceId] || VOICES[0];
    const latency = { vad_ms: 12, stt_ms: 168, tool_call_ms: 236 + toolCalls.length * 14, neutts_ttfa_ms: 47 };
    const request = {
      transport: 'OpenAI Subscription · OAuth PKCE',
      agent: 'blood-aura.voice',
      tools_available: 24,
      input: raw,
    };

    if (this.el.voiceHeard) this.el.voiceHeard.textContent = `“${raw}”`;
    if (this.el.voiceReply) this.el.voiceReply.textContent = '…';
    if (this.el.voiceStatus) this.el.voiceStatus.textContent = '';
    this._setOrb('listening');
    this._showCaptions(`“${raw}”`, 'YOU // 4-MIC BEAMFORMING');
    this._setPayload({ status: 'listening', request, tool_calls: [], latency_ms: latency });

    this._later(() => {
      if (runId !== this.runId) return;
      this._setOrb('thinking');

      if (!toolCalls.length) {
        const reply = buildAssistantReply([], [], this.world);
        const payload = {
          status: 'no_tool_call',
          request,
          tool_calls: [],
          assistant: { voice: voice.name, engine: 'scripted guide', text: reply },
          latency_ms: latency,
        };
        this._setPayload(payload);
        this._streamReply(reply, runId, `${voice.name} · ${this.world.voice.language}`, payload);
        return;
      }

      const toolCallPayload = toolCalls.map((call, index) => ({
        id: `call_aura_${String(index + 1).padStart(2, '0')}`,
        type: 'function',
        function: { name: call.name, arguments: call.arguments },
      }));
      const basePayload = {
        status: 'tool_calls_dispatched',
        request,
        tool_calls: toolCallPayload,
        tool_results: [],
        latency_ms: latency,
      };
      this._setPayload(basePayload);
      const results = [];

      toolCalls.forEach((call, index) => {
        this._later(() => {
          if (runId !== this.runId) return;
          const record = this.world.execute(call.name, call.arguments, { source: 'voice' });
          results.push({ ok: record.ok, name: call.name, message: record.message, result: record.result });
          const toolResults = results.map((item, itemIndex) => ({
            id: `call_aura_${String(itemIndex + 1).padStart(2, '0')}`,
            name: item.name,
            ok: item.ok,
            summary: item.message,
          }));
          const isLast = index === toolCalls.length - 1;
          if (!isLast) {
            this._setPayload({ ...basePayload, status: 'tool_calls_running', tool_results: toolResults });
            return;
          }
          const reply = buildAssistantReply(toolCalls, results, this.world);
          const payload = {
            status: 'speaking',
            request,
            tool_calls: toolCallPayload,
            tool_results: toolResults,
            assistant: {
              engine: 'NeuTTS Mini 1 · Q8_0 GGUF · on-device',
              voice: voice.name,
              voice_id: voice.id,
              language: this.world.voice.language,
              ttfa_ms: 47,
              text: reply,
            },
            latency_ms: latency,
          };
          this._setPayload(payload);
          this._streamReply(reply, runId, `${voice.name.toUpperCase()} // NEUTTS MINI 1 · 47 MS TTFA`, payload);
        }, index * 95);
      });
    }, 260);
  }

  _streamReply(reply, runId, speakerLabel, payload) {
    this._setOrb('speaking');
    this._showCaptions('', speakerLabel);
    this._speak(reply);
    const words = String(reply).split(/\s+/).filter(Boolean);
    let index = 0;
    let shown = '';
    if (this.el.voiceReply) this.el.voiceReply.textContent = '';

    const step = () => {
      if (runId !== this.runId) return;
      if (index >= words.length) {
        if (this.el.voiceReply) this.el.voiceReply.textContent = reply;
        if (this.el.captionText) this.el.captionText.textContent = reply;
        if (this.el.voiceStatus) this.el.voiceStatus.textContent = reply;
        this._setOrb('idle');
        this._hideCaptionsSoon(3400);
        this.el.voiceConsole?.classList.remove('is-busy');
        if (payload) {
          this.el.voiceConsole?.dispatchEvent(new CustomEvent('aura:voice-done', { detail: payload, bubbles: true }));
        }
        return;
      }
      shown += (index ? ' ' : '') + words[index];
      index += 1;
      if (this.el.voiceReply) this.el.voiceReply.textContent = shown;
      if (this.el.captionText) this.el.captionText.textContent = shown;
      this._later(step, 43);
    };
    step();
  }

  // ── Voice clone workflow UI ───────────────────────────────────────────────

  _showClone(clone) {
    const el = this.el.voiceClone;
    if (!el) return;
    window.clearTimeout(this.cloneTimer);
    window.clearInterval(this.cloneTick);
    el.hidden = false;
    el.classList.remove('is-done');
    const name = clone.name || 'My Voice';
    const id = clone.id || `clone-${String(name).toLowerCase().replace(/[^a-z0-9]+/g, '-')}`;
    if (this.el.voiceCloneName) this.el.voiceCloneName.textContent = `${name} → ${id}.mtv · ${clone.language || this.world.voice.language || 'en'}`;
    if (this.el.voiceCloneStatus) this.el.voiceCloneStatus.textContent = 'RECORDING · 4-MIC ARRAY · 0:00 / 0:06 · say anything natural';
    const bar = this.el.voiceCloneBar;
    if (bar) {
      bar.style.animation = 'none';
      void bar.offsetWidth;
      bar.style.animation = 'clone-fill 5.6s linear forwards';
    }
    let seconds = 0;
    this.cloneTick = window.setInterval(() => {
      seconds += 1;
      if (seconds < 6 && this.el.voiceCloneStatus) {
        this.el.voiceCloneStatus.textContent = `RECORDING · 4-MIC ARRAY · 0:0${seconds} / 0:06 · say anything natural`;
      }
    }, 1000);
    this.cloneTimer = window.setTimeout(() => {
      window.clearInterval(this.cloneTick);
      el.classList.add('is-done');
      if (bar) {
        bar.style.animation = 'none';
        bar.style.width = '100%';
      }
      if (this.el.voiceCloneStatus) this.el.voiceCloneStatus.textContent = `LOCAL VOICE READY · ${id}.mtv · 100% on-device NeuTTS Mini 1`;
    }, 5600);
  }

  destroy() {
    this._destroyed = true;
    this.runId += 1;
    this._unsubscribe?.();
    this._unsubscribe = null;
    this._clearTimers();
    window.clearTimeout(this.focusTimer);
    window.clearTimeout(this.pulseTimer);
    window.clearTimeout(this.cloneTimer);
    window.clearInterval(this.cloneTick);
    window.clearTimeout(this.copyTimer);
    this._cancelSpeech();
    this.el.voiceForm?.removeEventListener('submit', this._onSubmit);
    this.el.voicePrompts?.removeEventListener('click', this._onPromptsClick);
    this.el.voiceCopy?.removeEventListener('click', this._onCopy);
    this.el.voiceAudioToggle?.removeEventListener('click', this._onAudioToggle);
    this.el.voiceInput?.removeEventListener('focus', this._onInputFocus);
    this.el.voiceInput?.removeEventListener('blur', this._onInputBlur);
  }
}

export default VoiceConsole;
