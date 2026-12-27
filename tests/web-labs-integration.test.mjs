// Blood Aura — Cross-lab web integration tests (Wave 11 · W11-18; Wave 17 · W17-11).
//
// End-to-end integration verification across ALL 24 Labs Hub modules plus the
// hub itself and the three power-user overlays (command palette, onboarding
// tour, keyboard shortcuts). Uses a shared lightweight mock DOM that supports
// innerHTML parsing, selectors, canvas 2D contexts, matchMedia, ResizeObserver
// and tracked rAF/timer handles.

import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import { join, resolve, dirname } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

import {
  LAB_CATALOG,
  mountLabsHub,
} from '../site/js/labs-hub.js';
import {
  mountCommandPalette,
} from '../site/js/command-palette.js';
import {
  mountOnboardingTour,
} from '../site/js/onboarding-tour.js';
import {
  mountShortcutsOverlay,
} from '../site/js/keyboard-shortcuts-overlay.js';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const SITE_JS = join(ROOT, 'site/js');
const LABS_HUB_URL = pathToFileURL(join(SITE_JS, 'labs-hub.js')).href;

/* ─────────────────────────────────────────────────────────────────────────────
 * Shared lightweight mock DOM
 * ───────────────────────────────────────────────────────────────────────────── */

const VOID_TAGS = new Set([
  'area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input',
  'link', 'meta', 'param', 'source', 'track', 'wbr',
]);

const decodeEntities = (text) =>
  String(text ?? '')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&apos;/g, "'")
    .replace(/&amp;/g, '&');

const escapeAttr = (value) =>
  String(value ?? '')
    .replace(/&/g, '&amp;')
    .replace(/"/g, '&quot;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;');

function createClassList(el) {
  const listSet = () => el._classes;
  const sync = () => {
    el._syncClassAttr();
  };
  return {
    get length() { return listSet().size; },
    get value() { return [...listSet()].join(' '); },
    add(...names) {
      for (const name of names) {
        const parts = String(name ?? '').split(/\s+/).filter(Boolean);
        for (const part of parts) listSet().add(part);
      }
      sync();
    },
    remove(...names) {
      for (const name of names) {
        const parts = String(name ?? '').split(/\s+/).filter(Boolean);
        for (const part of parts) listSet().delete(part);
      }
      sync();
    },
    toggle(name, force) {
      const key = String(name ?? '');
      const want = force === undefined ? !listSet().has(key) : Boolean(force);
      if (want) listSet().add(key);
      else listSet().delete(key);
      sync();
      return want;
    },
    contains(name) {
      return listSet().has(String(name ?? ''));
    },
    replace(oldName, newName) {
      if (!listSet().has(String(oldName))) return false;
      listSet().delete(String(oldName));
      listSet().add(String(newName));
      sync();
      return true;
    },
    item(index) {
      return [...listSet()][index] ?? null;
    },
    forEach(fn, thisArg) {
      for (const value of [...listSet()]) fn.call(thisArg, value, value, this);
    },
    toString() {
      return [...listSet()].join(' ');
    },
    [Symbol.iterator]() {
      return listSet()[Symbol.iterator]();
    },
  };
}

function createStyle() {
  const values = new Map();
  const style = {
    setProperty(name, value) {
      const key = String(name);
      const val = value === null || value === undefined ? '' : String(value);
      if (!key.startsWith('--') && val !== '' && !val.includes('(')) {
        // Best-effort support for reading plain CSS props like width/color.
        style[key] = val;
      }
      if (val === '') values.delete(key);
      else values.set(key, val);
    },
    removeProperty(name) {
      const key = String(name);
      const prev = values.get(key) ?? style[key] ?? '';
      values.delete(key);
      if (key in style) style[key] = '';
      return prev;
    },
    getPropertyValue(name) {
      const key = String(name);
      if (values.has(key)) return values.get(key);
      const direct = style[key];
      return direct === undefined || direct === null ? '' : String(direct);
    },
  };
  return style;
}

function createCanvasContext(canvas) {
  const noop = () => {};
  const gradient = () => ({ addColorStop: noop });
  const ctx = {
    canvas,
    fillStyle: '#000',
    strokeStyle: '#000',
    lineWidth: 1,
    lineCap: 'butt',
    lineJoin: 'miter',
    miterLimit: 10,
    lineDashOffset: 0,
    font: '10px sans-serif',
    textAlign: 'start',
    textBaseline: 'alphabetic',
    direction: 'inherit',
    globalAlpha: 1,
    globalCompositeOperation: 'source-over',
    shadowBlur: 0,
    shadowColor: 'rgba(0,0,0,0)',
    shadowOffsetX: 0,
    shadowOffsetY: 0,
    filter: 'none',
    imageSmoothingEnabled: true,
    imageSmoothingQuality: 'low',

    save: noop,
    restore: noop,
    scale: noop,
    rotate: noop,
    translate: noop,
    transform: noop,
    setTransform: noop,
    resetTransform: noop,
    resetClip: noop,

    beginPath: noop,
    closePath: noop,
    moveTo: noop,
    lineTo: noop,
    bezierCurveTo: noop,
    quadraticCurveTo: noop,
    arc: noop,
    arcTo: noop,
    ellipse: noop,
    rect: noop,
    roundRect: noop,

    fill: noop,
    stroke: noop,
    clip: noop,
    isPointInPath: () => false,
    isPointInStroke: () => false,

    clearRect: noop,
    fillRect: noop,
    strokeRect: noop,

    fillText: noop,
    strokeText: noop,
    measureText(text) {
      return { width: String(text ?? '').length * 6, actualBoundingBoxAscent: 8, actualBoundingBoxDescent: 2 };
    },

    setLineDash: noop,
    getLineDash: () => [],

    createLinearGradient: gradient,
    createRadialGradient: gradient,
    createConicGradient: gradient,
    createPattern: () => ({}),

    drawImage: noop,
    createImageData: (w, h) => ({ width: w, height: h, data: new Uint8ClampedArray(Math.max(0, w * h * 4)) }),
    getImageData: (x, y, w, h) => ({
      width: Math.max(1, w || 1),
      height: Math.max(1, h || 1),
      data: new Uint8ClampedArray(Math.max(4, Math.max(1, w || 1) * Math.max(1, h || 1) * 4)),
    }),
    putImageData: noop,
    drawFocusIfNeeded: noop,
    scrollPathIntoView: noop,
    getContextAttributes: () => ({ alpha: true, desynchronized: false }),
  };
  return ctx;
}

let nextUid = 1;

class MockElement {
  constructor(doc, tag) {
    this.ownerDocument = doc;
    this.tagName = String(tag || 'div').toUpperCase();
    this.nodeName = this.tagName;
    this.nodeType = 1;
    this._uid = nextUid++;
    this.children = [];
    this.parentNode = null;
    this.attributes = new Map();
    this._listeners = new Map();
    this._classes = new Set();
    this.classList = createClassList(this);
    this._className = '';
    this._text = '';
    this._rawHtml = '';
    this._style = null;
    this._dataset = null;
    this._ctx = null;

    this.id = '';
    this.value = '';
    this.checked = false;
    this.disabled = false;
    this.hidden = false;
    this.selected = false;
    this.multiple = false;
    this.placeholder = '';
    this.title = '';
    this.type = '';
    this.name = '';
    this.href = '';
    this.src = '';
    this.alt = '';
    this.tabIndex = 0;
    this.width = 0;
    this.height = 0;
    this.files = [];
    this.scrollHeight = 0;
    this.scrollTop = 0;
    this.clientWidth = 800;
    this.clientHeight = 600;
    this.offsetWidth = 800;
    this.offsetHeight = 600;
    this.naturalWidth = 0;
    this.naturalHeight = 0;
    this.isContentEditable = false;
    this.textAlign = '';
    this._rect = { left: 0, top: 0, width: 800, height: 600, right: 800, bottom: 600, x: 0, y: 0 };
  }

  get className() {
    return this._className || [...this._classes].join(' ');
  }

  set className(value) {
    const text = value === null || value === undefined ? '' : String(value);
    this._className = text;
    this._classes = new Set(text.split(/\s+/).filter(Boolean));
    if (text) this.attributes.set('class', text);
    else this.attributes.delete('class');
  }

  _syncClassAttr() {
    this._className = [...this._classes].join(' ');
    if (this._className) this.attributes.set('class', this._className);
    else this.attributes.delete('class');
  }

  get style() {
    if (!this._style) this._style = createStyle();
    return this._style;
  }

  set style(value) {
    if (value && typeof value === 'object') {
      const style = createStyle();
      for (const [key, val] of Object.entries(value)) {
        if (val !== undefined && val !== null) {
          if (key.includes('-')) style.setProperty(key, val);
          else style[key] = val;
        }
      }
      this._style = style;
    } else {
      this._style = createStyle();
    }
  }

  get dataset() {
    if (!this._dataset) {
      const el = this;
      this._dataset = new Proxy({}, {
        get(_target, prop) {
          if (typeof prop !== 'string') return undefined;
          const attr = `data-${prop.replace(/[A-Z]/g, (ch) => `-${ch.toLowerCase()}`)}`;
          return el.getAttribute(attr) ?? undefined;
        },
        set(_target, prop, value) {
          if (typeof prop !== 'string') return true;
          const attr = `data-${prop.replace(/[A-Z]/g, (ch) => `-${ch.toLowerCase()}`)}`;
          el.setAttribute(attr, value);
          return true;
        },
        deleteProperty(_target, prop) {
          if (typeof prop !== 'string') return true;
          const attr = `data-${prop.replace(/[A-Z]/g, (ch) => `-${ch.toLowerCase()}`)}`;
          el.removeAttribute(attr);
          return true;
        },
        ownKeys() {
          return [...el.attributes.keys()]
            .filter((key) => key.startsWith('data-'))
            .map((key) => key.slice(5).replace(/-([a-z])/g, (_m, ch) => ch.toUpperCase()));
        },
        getOwnPropertyDescriptor(_target, prop) {
          if (typeof prop !== 'string') return undefined;
          const attr = `data-${prop.replace(/[A-Z]/g, (ch) => `-${ch.toLowerCase()}`)}`;
          if (!el.attributes.has(attr)) return undefined;
          return { configurable: true, enumerable: true, value: el.getAttribute(attr) };
        },
      });
    }
    return this._dataset;
  }

  get parentElement() {
    return this.parentNode && this.parentNode.nodeType === 1 ? this.parentNode : null;
  }

  get firstChild() {
    return this.children[0] || null;
  }

  get firstElementChild() {
    return this.children[0] || null;
  }

  get lastElementChild() {
    return this.children[this.children.length - 1] || null;
  }

  get childElementCount() {
    return this.children.length;
  }

  get textContent() {
    if (this.children.length === 0) return this._text;
    return this._text + this.children.map((child) => child.textContent).join('');
  }

  set textContent(value) {
    for (const child of this.children) child.parentNode = null;
    this.children = [];
    this._text = value === null || value === undefined ? '' : String(value);
    this._rawHtml = '';
  }

  get innerHTML() {
    if (this._rawHtml) return this._rawHtml;
    if (this.children.length === 0) return this._text;
    return this.children.map((child) => child.outerHTML).join('');
  }

  set innerHTML(value) {
    for (const child of this.children) child.parentNode = null;
    this.children = [];
    this._text = '';
    const html = value === null || value === undefined ? '' : String(value);
    this._rawHtml = html;
    parseHtmlInto(this, html);
  }

  get outerHTML() {
    const attrs = [...this.attributes.entries()]
      .map(([key, value]) => ` ${key}="${escapeAttr(value)}"`)
      .join('');
    const tag = this.tagName.toLowerCase();
    if (VOID_TAGS.has(tag)) return `<${tag}${attrs}>`;
    return `<${tag}${attrs}>${this.innerHTML}</${tag}>`;
  }

  appendChild(child) {
    if (!child) return child;
    if (child.nodeType === 3) {
      this._text += child.textContent;
      return child;
    }
    if (child.parentNode && typeof child.parentNode.removeChild === 'function') {
      child.parentNode.removeChild(child);
    }
    child.parentNode = this;
    this.children.push(child);
    if (this._rawHtml) {
      this._rawHtml += child.outerHTML;
    }
    return child;
  }

  insertBefore(child, ref) {
    if (!child) return child;
    if (child.parentNode && typeof child.parentNode.removeChild === 'function') {
      child.parentNode.removeChild(child);
    }
    const idx = this.children.indexOf(ref);
    child.parentNode = this;
    if (idx >= 0) this.children.splice(idx, 0, child);
    else this.children.push(child);
    return child;
  }

  removeChild(child) {
    const idx = this.children.indexOf(child);
    if (idx >= 0) this.children.splice(idx, 1);
    if (child) child.parentNode = null;
    return child;
  }

  replaceChildren(...nodes) {
    for (const child of this.children) child.parentNode = null;
    this.children = [];
    this._text = '';
    this._rawHtml = '';
    for (const node of nodes) this.appendChild(node);
  }

  remove() {
    if (this.parentNode) this.parentNode.removeChild(this);
  }

  contains(node) {
    let current = node;
    while (current) {
      if (current === this) return true;
      current = current.parentNode;
    }
    return false;
  }

  setAttribute(name, value) {
    const key = String(name);
    const str = value === null || value === undefined ? '' : String(value);
    this.attributes.set(key, str);
    if (key === 'id') this.id = str;
    else if (key === 'class') this.className = str;
    else if (key === 'hidden') this.hidden = true;
    else if (key === 'disabled') this.disabled = true;
    else if (key === 'checked') this.checked = true;
    else if (key === 'value') this.value = str;
    else if (key === 'width') this.width = Number(str) || str;
    else if (key === 'height') this.height = Number(str) || str;
    else if (key === 'tabindex') this.tabIndex = Number(str) || 0;
  }

  getAttribute(name) {
    const key = String(name);
    if (key === 'id') return this.id || null;
    if (key === 'class') return this.className || null;
    if (key === 'hidden') return this.hidden ? '' : null;
    if (key === 'disabled') return this.disabled ? '' : null;
    if (key === 'checked') return this.checked ? '' : null;
    return this.attributes.has(key) ? this.attributes.get(key) : null;
  }

  hasAttribute(name) {
    const key = String(name);
    if (key === 'id') return Boolean(this.id);
    if (key === 'class') return Boolean(this.className);
    if (key === 'hidden') return Boolean(this.hidden);
    if (key === 'disabled') return Boolean(this.disabled);
    return this.attributes.has(key);
  }

  removeAttribute(name) {
    const key = String(name);
    this.attributes.delete(key);
    if (key === 'id') this.id = '';
    else if (key === 'class') this.className = '';
    else if (key === 'hidden') this.hidden = false;
    else if (key === 'disabled') this.disabled = false;
    else if (key === 'checked') this.checked = false;
  }

  addEventListener(type, fn) {
    if (typeof fn !== 'function') return;
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    const list = this._listeners.get(type);
    if (!list.includes(fn)) list.push(fn);
  }

  removeEventListener(type, fn) {
    const list = this._listeners.get(type);
    if (!list) return;
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  }

  listenerCount(type) {
    if (type === undefined) {
      let total = 0;
      for (const list of this._listeners.values()) total += list.length;
      return total;
    }
    return (this._listeners.get(type) || []).length;
  }

  dispatchEvent(event) {
    if (!event || typeof event !== 'object') return true;
    if (!event.type) event.type = 'event';
    if (event.target === undefined || event.target === null) event.target = this;
    if (typeof event.preventDefault !== 'function') {
      event.preventDefault = function preventDefault() {
        this.defaultPrevented = true;
      };
    }
    if (typeof event.stopPropagation !== 'function') {
      event.stopPropagation = function stopPropagation() {
        this._stopped = true;
      };
    }
    if (event.defaultPrevented === undefined) event.defaultPrevented = false;
    let node = this;
    while (node) {
      event.currentTarget = node;
      const list = typeof node._listeners?.get === 'function'
        ? [...(node._listeners.get(event.type) || [])]
        : [];
      for (const fn of list) {
        try {
          fn.call(node, event);
        } catch (err) {
          // Surface listener errors as uncaught in the test runner.
          queueMicrotask(() => { throw err; });
        }
      }
      if (event._stopped || event.bubbles === false) break;
      node = node.parentNode || null;
    }
    return !event.defaultPrevented;
  }

  click() {
    return this.dispatchEvent({ type: 'click', bubbles: true, cancelable: true, target: this });
  }

  focus() {
    if (this.ownerDocument) this.ownerDocument.activeElement = this;
  }

  blur() {
    if (this.ownerDocument && this.ownerDocument.activeElement === this) {
      this.ownerDocument.activeElement = this.ownerDocument.body;
    }
  }

  scrollIntoView() {}

  matches(selector) {
    return matchesSelector(this, selector);
  }

  closest(selector) {
    let node = this;
    while (node && node.nodeType === 1) {
      if (matchesSelector(node, selector)) return node;
      node = node.parentNode;
    }
    return null;
  }

  querySelector(selector) {
    return findAll(this, selector, true)[0] || null;
  }

  querySelectorAll(selector) {
    return findAll(this, selector, true);
  }

  getElementsByClassName(name) {
    const classes = String(name).split(/\s+/).filter(Boolean);
    return findAll(this, classes.map((c) => `.${c}`).join(''), true);
  }

  getElementsByTagName(tag) {
    return findAll(this, String(tag), true);
  }

  getBoundingClientRect() {
    return { ...this._rect };
  }

  getContext(kind) {
    if (kind !== '2d') return null;
    if (!this._ctx) this._ctx = createCanvasContext(this);
    return this._ctx;
  }

  toDataURL() {
    return 'data:image/png;base64,';
  }

  setSelectionRange() {}

  requestFullscreen() {
    return Promise.resolve();
  }

  getAnimations() {
    return [];
  }
}

function parseAttributes(attrText, el) {
  const attrRe = /([^\s=/>]+)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+)))?/g;
  let match;
  while ((match = attrRe.exec(attrText))) {
    const name = match[1];
    if (!name) continue;
    const raw = match[2] ?? match[3] ?? match[4] ?? '';
    el.setAttribute(name, decodeEntities(raw));
  }
}

function parseHtmlInto(root, html) {
  const stack = [root];
  const tokenRe = /<!--[\s\S]*?-->|<!\[CDATA\[[\s\S]*?\]\]>|<!DOCTYPE[^>]*>|<\/([a-zA-Z][\w:-]*)\s*>|<([a-zA-Z][\w:-]*)((?:"[^"]*"|'[^']*'|[^>"'])*?)(\/?)>|([^<]+)/g;
  let match;
  while ((match = tokenRe.exec(html))) {
    const current = stack[stack.length - 1];
    if (match[1]) {
      // Closing tag
      const closing = match[1].toLowerCase();
      for (let i = stack.length - 1; i > 0; i -= 1) {
        if (stack[i].tagName.toLowerCase() === closing) {
          stack.length = i;
          break;
        }
      }
      continue;
    }
    if (match[2]) {
      // Opening tag
      const tag = match[2].toLowerCase();
      const attrText = match[3] || '';
      const selfClosing = Boolean(match[4]);
      const el = new MockElement(root.ownerDocument, tag);
      parseAttributes(attrText, el);
      current.appendChild(el);
      if (!selfClosing && !VOID_TAGS.has(tag)) {
        stack.push(el);
      }
      continue;
    }
    if (match[5]) {
      const text = decodeEntities(match[5]);
      if (text) current._text += text;
      continue;
    }
    // Comments/doctype/CDATA: ignore
  }
}

/* ── Selector engine (simple compound + descendant selectors) ─────────────── */

function splitSelectorList(selector) {
  const parts = [];
  let current = '';
  let bracket = 0;
  let quote = '';
  for (const ch of String(selector ?? '')) {
    if (quote) {
      current += ch;
      if (ch === quote) quote = '';
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      current += ch;
    } else if (ch === '[') {
      bracket += 1;
      current += ch;
    } else if (ch === ']') {
      bracket = Math.max(0, bracket - 1);
      current += ch;
    } else if (ch === ',' && bracket === 0) {
      if (current.trim()) parts.push(current.trim());
      current = '';
    } else {
      current += ch;
    }
  }
  if (current.trim()) parts.push(current.trim());
  return parts;
}

function splitDescendantTokens(selector) {
  const tokens = [];
  let current = '';
  let bracket = 0;
  let quote = '';
  for (const ch of String(selector ?? '').trim()) {
    if (quote) {
      current += ch;
      if (ch === quote) quote = '';
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      current += ch;
    } else if (ch === '[') {
      bracket += 1;
      current += ch;
    } else if (ch === ']') {
      bracket = Math.max(0, bracket - 1);
      current += ch;
    } else if (/\s/.test(ch) && bracket === 0) {
      if (current) {
        tokens.push(current);
        current = '';
      }
    } else {
      current += ch;
    }
  }
  if (current) tokens.push(current);
  return tokens;
}

function parseCompound(compound) {
  const result = { tag: null, id: null, classes: [], attrs: [] };
  let rest = String(compound || '').trim();
  if (!rest) return result;
  const tagMatch = /^([a-zA-Z][\w-]*|\*)/.exec(rest);
  if (tagMatch) {
    result.tag = tagMatch[1].toLowerCase();
    rest = rest.slice(tagMatch[0].length);
  }
  let i = 0;
  while (i < rest.length) {
    const ch = rest[i];
    if (ch === '#') {
      const m = /^#([\w-]+)/.exec(rest.slice(i));
      if (m) {
        result.id = m[1];
        i += m[0].length;
      } else { i += 1; }
    } else if (ch === '.') {
      const m = /^\.([\w-]+)/.exec(rest.slice(i));
      if (m) {
        result.classes.push(m[1]);
        i += m[0].length;
      } else { i += 1; }
    } else if (ch === '[') {
      let j = i + 1;
      let quote = '';
      for (; j < rest.length; j += 1) {
        const c = rest[j];
        if (quote) {
          if (c === quote) quote = '';
        } else if (c === '"' || c === "'") {
          quote = c;
        } else if (c === ']') {
          break;
        }
      }
      const body = rest.slice(i + 1, j);
      const eq = body.indexOf('=');
      if (eq < 0) {
        result.attrs.push({ name: body.trim(), value: undefined });
      } else {
        const name = body.slice(0, eq).trim();
        let value = body.slice(eq + 1).trim();
        if ((value.startsWith('"') && value.endsWith('"')) || (value.startsWith("'") && value.endsWith("'"))) {
          value = value.slice(1, -1);
        }
        result.attrs.push({ name, value });
      }
      i = j + 1;
    } else {
      i += 1;
    }
  }
  return result;
}

function matchesCompound(el, compound) {
  if (!el || el.nodeType !== 1) return false;
  const parsed = parseCompound(compound);
  if (parsed.tag && parsed.tag !== '*' && el.tagName.toLowerCase() !== parsed.tag) return false;
  if (parsed.id && el.id !== parsed.id) return false;
  for (const cls of parsed.classes) {
    if (!el.classList.contains(cls)) return false;
  }
  for (const attr of parsed.attrs) {
    if (!el.hasAttribute(attr.name)) return false;
    if (attr.value !== undefined) {
      const actual = el.getAttribute(attr.name);
      if (actual !== attr.value) return false;
    }
  }
  return true;
}

function matchesSelector(el, selector) {
  for (const group of splitSelectorList(selector)) {
    const tokens = splitDescendantTokens(group);
    if (tokens.length === 0) continue;
    if (!matchesCompound(el, tokens[tokens.length - 1])) continue;
    let node = el.parentNode;
    let idx = tokens.length - 2;
    while (idx >= 0) {
      let matched = false;
      while (node && node.nodeType === 1) {
        if (matchesCompound(node, tokens[idx])) {
          matched = true;
          node = node.parentNode;
          break;
        }
        node = node.parentNode;
      }
      if (!matched) break;
      idx -= 1;
    }
    if (idx < 0) return true;
  }
  return false;
}

function findAll(root, selector, includeDescendantsOnly) {
  const groups = splitSelectorList(selector);
  const out = [];
  const walk = (node) => {
    for (const child of node.children || []) {
      if (child.nodeType !== 1) continue;
      if (groups.some((group) => matchesSelector(child, group))) out.push(child);
      walk(child);
    }
  };
  if (!includeDescendantsOnly && root.nodeType === 1) {
    if (groups.some((group) => matchesSelector(root, group))) out.push(root);
  }
  walk(root);
  return out;
}

class MockDocument {
  constructor(win) {
    this.nodeType = 9;
    this.defaultView = win;
    this._listeners = new Map();
    this.documentElement = new MockElement(this, 'html');
    this.head = new MockElement(this, 'head');
    this.body = new MockElement(this, 'body');
    this.documentElement.appendChild(this.head);
    this.documentElement.appendChild(this.body);
    this.documentElement.parentNode = this;
    this.activeElement = this.body;
  }

  createElement(tag) {
    return new MockElement(this, tag);
  }

  createElementNS(_ns, tag) {
    return new MockElement(this, tag);
  }

  createTextNode(text) {
    return { nodeType: 3, textContent: String(text ?? ''), parentNode: null };
  }

  createDocumentFragment() {
    return new MockElement(this, 'fragment');
  }

  getElementById(id) {
    const needle = String(id);
    if (this.documentElement.id === needle) return this.documentElement;
    const found = findAll(this.documentElement, `#${needle}`, true);
    return found[0] || null;
  }

  querySelector(selector) {
    if (matchesSelector(this.documentElement, selector)) return this.documentElement;
    return findAll(this.documentElement, selector, true)[0] || null;
  }

  querySelectorAll(selector) {
    const out = [];
    if (matchesSelector(this.documentElement, selector)) out.push(this.documentElement);
    out.push(...findAll(this.documentElement, selector, true));
    return out;
  }

  getElementsByTagName(tag) {
    return findAll(this, String(tag), false);
  }

  addEventListener(type, fn) {
    if (typeof fn !== 'function') return;
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    const list = this._listeners.get(type);
    if (!list.includes(fn)) list.push(fn);
  }

  removeEventListener(type, fn) {
    const list = this._listeners.get(type);
    if (!list) return;
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  }

  listenerCount(type) {
    if (type === undefined) {
      let total = 0;
      for (const list of this._listeners.values()) total += list.length;
      return total;
    }
    return (this._listeners.get(type) || []).length;
  }

  dispatchEvent(event) {
    if (!event || typeof event !== 'object') return true;
    if (!event.type) event.type = 'event';
    if (event.target === undefined || event.target === null) event.target = this;
    if (typeof event.preventDefault !== 'function') {
      event.preventDefault = function preventDefault() {
        this.defaultPrevented = true;
      };
    }
    event.currentTarget = this;
    for (const fn of [...(this._listeners.get(event.type) || [])]) {
      fn.call(this, event);
    }
    return !event.defaultPrevented;
  }
}

function createStorage(initial = {}) {
  const map = new Map(Object.entries(initial));
  return {
    get length() { return map.size; },
    key(index) { return [...map.keys()][index] ?? null; },
    getItem(key) { return map.has(String(key)) ? map.get(String(key)) : null; },
    setItem(key, value) { map.set(String(key), String(value)); },
    removeItem(key) { map.delete(String(key)); },
    clear() { map.clear(); },
    _map: map,
  };
}

function createFakeTimers() {
  let nextId = 1;
  const rafs = new Map();
  const timeouts = new Map();
  const intervals = new Map();

  const timers = {
    rafs,
    timeouts,
    intervals,
    requestAnimationFrame(fn) {
      const id = nextId++;
      rafs.set(id, fn);
      return id;
    },
    cancelAnimationFrame(id) {
      rafs.delete(id);
    },
    setTimeout(fn, ms) {
      const id = nextId++;
      timeouts.set(id, { fn, ms });
      return id;
    },
    clearTimeout(id) {
      timeouts.delete(id);
    },
    setInterval(fn, ms) {
      const id = nextId++;
      intervals.set(id, { fn, ms });
      return id;
    },
    clearInterval(id) {
      intervals.delete(id);
    },
    pendingRafs() { return rafs.size; },
    pendingTimeouts() { return timeouts.size; },
    pendingIntervals() { return intervals.size; },
    pendingTotal() { return rafs.size + timeouts.size + intervals.size; },
    reset() {
      rafs.clear();
      timeouts.clear();
      intervals.clear();
    },
  };
  return timers;
}

class MockResizeObserver {
  constructor(callback) {
    this.callback = callback;
    this.observed = new Set();
    this.disconnected = false;
    MockResizeObserver.instances.add(this);
  }
  observe(target) {
    this.observed.add(target);
  }
  unobserve(target) {
    this.observed.delete(target);
  }
  disconnect() {
    this.connectedTargets = [];
    this.observed.clear();
    this.disconnected = true;
  }
}
MockResizeObserver.instances = new Set();

class MockWindow {
  constructor() {
    this.innerWidth = 1280;
    this.innerHeight = 800;
    this.devicePixelRatio = 1;
    this.document = null;
    this._listeners = new Map();
    this.location = {
      _hash: '',
      get hash() { return this._hash; },
      set hash(value) {
        const raw = String(value ?? '');
        this._hash = raw.startsWith('#') ? raw : (raw ? `#${raw}` : '');
      },
      href: 'https://blood-aura.test/',
      pathname: '/',
      origin: 'https://blood-aura.test',
      assign() {},
      replace() {},
      reload() {},
    };
    this.history = {
      length: 1,
      state: null,
      replaceState(_state, _title, url) {
        const raw = String(url ?? '');
        const idx = raw.indexOf('#');
        if (idx >= 0) win.location.hash = raw.slice(idx);
        else win.location._hash = '';
      },
      pushState(_state, _title, url) {
        this.replaceState(_state, _title, url);
      },
      back() {},
      forward() {},
    };
    const win = this;
    this.localStorage = createStorage();
    this.sessionStorage = createStorage();
    this.navigator = {
      userAgent: 'blood-aura-mock',
      platform: 'Linux',
      language: 'en-US',
      languages: ['en-US'],
      maxTouchPoints: 0,
      clipboard: { writeText: async () => {} },
    };
    this.performance = {
      now: () => Date.now(),
      timeOrigin: Date.now(),
    };
    this.matchMedia = (query) => ({
      matches: false,
      media: String(query ?? ''),
      onchange: null,
      addEventListener() {},
      removeEventListener() {},
      addListener() {},
      removeListener() {},
      dispatchEvent() { return false; },
    });
  }

  requestAnimationFrame(fn) {
    return this._timers.requestAnimationFrame(fn);
  }

  cancelAnimationFrame(id) {
    return this._timers.cancelAnimationFrame(id);
  }

  setTimeout(fn, ms) {
    return this._timers.setTimeout(fn, ms);
  }

  clearTimeout(id) {
    return this._timers.clearTimeout(id);
  }

  setInterval(fn, ms) {
    return this._timers.setInterval(fn, ms);
  }

  clearInterval(id) {
    return this._timers.clearInterval(id);
  }

  getComputedStyle(el) {
    return el && el.style ? el.style : createStyle();
  }

  addEventListener(type, fn) {
    if (typeof fn !== 'function') return;
    if (!this._listeners.has(type)) this._listeners.set(type, []);
    const list = this._listeners.get(type);
    if (!list.includes(fn)) list.push(fn);
  }

  removeEventListener(type, fn) {
    const list = this._listeners.get(type);
    if (!list) return;
    const idx = list.indexOf(fn);
    if (idx >= 0) list.splice(idx, 1);
  }

  listenerCount(type) {
    if (type === undefined) {
      let total = 0;
      for (const list of this._listeners.values()) total += list.length;
      return total;
    }
    return (this._listeners.get(type) || []).length;
  }

  dispatchEvent(event) {
    if (!event || typeof event !== 'object') return true;
    if (!event.type) event.type = 'event';
    if (event.target === undefined || event.target === null) event.target = this;
    if (typeof event.preventDefault !== 'function') {
      event.preventDefault = function preventDefault() {
        this.defaultPrevented = true;
      };
    }
    event.currentTarget = this;
    for (const fn of [...(this._listeners.get(event.type) || [])]) {
      fn.call(this, event);
    }
    return !event.defaultPrevented;
  }
}

function createDomEnvironment() {
  const timers = createFakeTimers();
  const win = new MockWindow();
  win._timers = timers;
  const doc = new MockDocument(win);
  win.document = doc;
  win.ResizeObserver = MockResizeObserver;
  win.fetch = async () => ({ ok: false, status: 404, arrayBuffer: async () => new ArrayBuffer(0) });
  win.Element = MockElement;
  win.HTMLElement = MockElement;
  win.CanvasRenderingContext2D = function CanvasRenderingContext2D() {};

  const previous = {
    document: globalThis.document,
    window: globalThis.window,
    Element: globalThis.Element,
    HTMLElement: globalThis.HTMLElement,
    CanvasRenderingContext2D: globalThis.CanvasRenderingContext2D,
    ResizeObserver: globalThis.ResizeObserver,
    matchMedia: globalThis.matchMedia,
    requestAnimationFrame: globalThis.requestAnimationFrame,
    cancelAnimationFrame: globalThis.cancelAnimationFrame,
    getComputedStyle: globalThis.getComputedStyle,
    devicePixelRatio: globalThis.devicePixelRatio,
    navigator: globalThis.navigator,
  };

  globalThis.document = doc;
  globalThis.window = win;
  globalThis.Element = MockElement;
  globalThis.HTMLElement = MockElement;
  globalThis.CanvasRenderingContext2D = function CanvasRenderingContext2D() {};
  globalThis.ResizeObserver = MockResizeObserver;
  globalThis.matchMedia = win.matchMedia.bind(win);
  globalThis.requestAnimationFrame = timers.requestAnimationFrame.bind(timers);
  globalThis.cancelAnimationFrame = timers.cancelAnimationFrame.bind(timers);
  globalThis.getComputedStyle = win.getComputedStyle.bind(win);
  globalThis.devicePixelRatio = 1;
  Object.defineProperty(globalThis, 'navigator', {
    configurable: true,
    writable: true,
    value: win.navigator,
  });

  return {
    doc,
    win,
    timers,
    storage: createStorage(),
    restore() {
      for (const [key, value] of Object.entries(previous)) {
        if (key === 'navigator') {
          Object.defineProperty(globalThis, 'navigator', {
            configurable: true,
            writable: true,
            value,
          });
        } else if (value === undefined) {
          delete globalThis[key];
        } else {
          globalThis[key] = value;
        }
      }
    },
  };
}

let env;

before(() => {
  env = createDomEnvironment();
});

after(() => {
  env?.restore();
});

function createContainer(doc = env.doc) {
  const container = doc.createElement('div');
  container.className = 'lab-test-container';
  doc.body.appendChild(container);
  return container;
}

function hasContent(container) {
  if (!container) return false;
  if (Array.isArray(container.children) && container.children.length > 0) return true;
  if (typeof container.innerHTML === 'string' && container.innerHTML.trim().length > 0) return true;
  return typeof container.textContent === 'string' && container.textContent.trim().length > 0;
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 1. 24-Lab contract verification
 * ───────────────────────────────────────────────────────────────────────────── */

test('24-lab contract: every LAB_CATALOG module dynamically imports and exports its mountExport', async () => {
  assert.equal(LAB_CATALOG.length, 24, 'catalog declares 24 labs');
  const seen = new Set();
  for (const entry of LAB_CATALOG) {
    assert.ok(!seen.has(entry.id), `duplicate lab id ${entry.id}`);
    seen.add(entry.id);
    const moduleUrl = new URL(entry.modulePath, pathToFileURL(join(SITE_JS, 'labs-hub.js')).href).href;
    const mod = await import(moduleUrl);
    assert.ok(mod && typeof mod === 'object', `${entry.id} module namespace resolved`);
    assert.equal(
      typeof mod[entry.mountExport],
      'function',
      `${entry.id} (${entry.modulePath}) exports ${entry.mountExport}()`,
    );
  }
  assert.equal(seen.size, 24, 'all 24 unique labs verified');
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 2. Real mount + teardown smoke across all 24 labs
 * ───────────────────────────────────────────────────────────────────────────── */

for (const entry of LAB_CATALOG) {
  test(`lab smoke: ${entry.id} mounts non-empty DOM, returns controller and tears down cleanly`, async () => {
    const moduleUrl = new URL(entry.modulePath, pathToFileURL(join(SITE_JS, 'labs-hub.js')).href).href;
    const mod = await import(moduleUrl);
    const mountFn = mod[entry.mountExport];
    assert.equal(typeof mountFn, 'function', `${entry.id} mount export available`);

    env.timers.reset();
    const container = createContainer();
    let controller = null;
    assert.doesNotThrow(() => {
      controller = mountFn(container, { autoStart: false, animate: false });
    }, `${entry.id} mounts without throwing`);

    assert.ok(controller && typeof controller === 'object', `${entry.id} returns a controller object`);
    assert.equal(typeof controller.destroy, 'function', `${entry.id} controller exposes destroy()`);
    assert.ok(hasContent(container), `${entry.id} injects non-empty DOM/HTML content`);

    // Let any microtask-based startup settle before tearing down.
    if (controller.ready && typeof controller.ready.then === 'function') {
      await Promise.resolve(controller.ready).catch(() => {});
    }
    await Promise.resolve();

    assert.doesNotThrow(() => {
      controller.destroy();
    }, `${entry.id} destroy() runs without throwing`);

    assert.equal(env.timers.pendingRafs(), 0, `${entry.id} leaves zero dangling rAF handles`);
    assert.equal(env.timers.pendingTimeouts(), 0, `${entry.id} leaves zero dangling timeouts`);
    assert.equal(env.timers.pendingIntervals(), 0, `${entry.id} leaves zero dangling intervals`);

    if (container.parentNode) container.parentNode.removeChild(container);
  });
}

/* ─────────────────────────────────────────────────────────────────────────────
 * 3. Labs Hub real integration switch test with real dynamic imports
 * ───────────────────────────────────────────────────────────────────────────── */

test('labs hub integration: switches across old and Wave 16 labs, updating active state and tearing down prior labs', async () => {
  const container = createContainer();
  const hub = mountLabsHub(container, {
    loader: (spec) => import(new URL(spec, LABS_HUB_URL)),
    window: env.win,
    autoSelect: false,
    labOptions: { autoStart: false, animate: false },
  });

  assert.ok(hub && typeof hub === 'object', 'hub controller returned');
  assert.equal(typeof hub.selectLab, 'function');
  assert.equal(typeof hub.destroy, 'function');

  const sequence = [
    'wasm-bench-charts',
    'plugin-marketplace',
    'template-gallery',
    'optics-accessibility',
    'puck-companion',
    'globe-earth',
    'modular-synth',
    'voxel-sculpt',
    'mindmap-notes',
    'copresence-room',
    'perf-profiler',
  ];

  let previous = null;

  for (const labId of sequence) {
    env.timers.reset();
    const controller = await hub.selectLab(labId);
    assert.ok(controller, `${labId} controller resolved`);
    assert.equal(typeof controller.destroy, 'function', `${labId} exposes destroy()`);

    const state = hub.getState();
    assert.equal(state.activeLabId, labId, `active lab id updates to ${labId}`);
    assert.equal(state.status, 'ready', `${labId} reaches ready state`);
    assert.equal(state.error, null, `${labId} has no load error`);

    if (previous) {
      assert.equal(previous.destroyCount(), 1, `prior lab ${previous.id} destroy() called exactly once`);
    }

    const root = container.querySelector('[data-labs-hub]') || container;
    const activeButton = root.querySelector(`[data-lab-id="${labId}"]`);
    assert.ok(activeButton, `${labId} rail button rendered`);
    assert.ok(activeButton.classList.contains('is-active'), `${labId} rail button marked active`);
    assert.equal(activeButton.getAttribute('aria-selected'), 'true', `${labId} aria-selected is true`);
    for (const other of sequence) {
      if (other === labId) continue;
      const otherButton = root.querySelector(`[data-lab-id="${other}"]`);
      if (otherButton) {
        assert.ok(!otherButton.classList.contains('is-active'), `${other} is not active while ${labId} is active`);
      }
    }

    const stage = root.querySelector('[data-hub-stage]');
    assert.ok(stage, 'stage element exists');
    assert.ok(hasContent(stage), `stage renders non-empty content for ${labId}`);
    assert.equal(stage.getAttribute('data-state'), 'ready', `stage data-state ready for ${labId}`);
    assert.equal(env.timers.pendingTotal(), 0, `${labId} leaves no pending timers/rAF in hub stage`);

    // Wrap destroy on the mounted controller so we can prove the hub invokes it
    // when switching to the next lab.
    const originalDestroy = controller.destroy.bind(controller);
    let calls = 0;
    controller.destroy = () => {
      calls += 1;
      return originalDestroy();
    };

    previous = { id: labId, controller, destroyCount: () => calls };
  }

  // Destroying the hub must tear down the final active lab too.
  assert.equal(previous.destroyCount(), 0, 'final lab was not destroyed prematurely');
  assert.doesNotThrow(() => {
    hub.destroy();
  }, 'hub destroy() succeeds');
  assert.equal(previous.destroyCount(), 1, 'hub destroy() tears down the final active lab');
  assert.equal(container.querySelector('[data-labs-hub]'), null, 'hub root removed from container');
  assert.equal(env.timers.pendingTotal(), 0, 'hub destroy leaves zero pending timers/rAF');

  if (container.parentNode) container.parentNode.removeChild(container);
});

/* ─────────────────────────────────────────────────────────────────────────────
 * 4. Power-user overlays: command palette, onboarding tour, shortcuts overlay
 * ───────────────────────────────────────────────────────────────────────────── */

test('command palette: mounts, opens, closes and destroys cleanly in shared mock DOM', () => {
  const keyListenersBefore = env.doc.listenerCount('keydown');
  const controller = mountCommandPalette({
    document: env.doc,
    window: env.win,
    storage: createStorage(),
  });
  assert.ok(controller, 'command palette controller returned');
  assert.equal(typeof controller.open, 'function');
  assert.equal(typeof controller.close, 'function');
  assert.equal(typeof controller.destroy, 'function');
  assert.equal(controller.isOpen(), false, 'palette starts closed');

  controller.open();
  assert.equal(controller.isOpen(), true, 'palette opens');
  const root = env.doc.querySelector('[data-cp-root]');
  assert.ok(root, 'palette root injected into document');
  assert.equal(root.hidden, false, 'open palette is not hidden');

  controller.close();
  assert.equal(controller.isOpen(), false, 'palette closes');

  controller.open();
  assert.equal(controller.isOpen(), true, 'palette reopens');
  assert.doesNotThrow(() => controller.destroy(), 'palette destroy succeeds');
  assert.equal(env.doc.querySelector('[data-cp-root]'), null, 'palette root removed from DOM');
  assert.equal(env.doc.listenerCount('keydown'), keyListenersBefore, 'palette keydown listener removed');
  assert.equal(env.timers.pendingTotal(), 0, 'palette leaves no pending handles');
});

test('onboarding tour: mounts, starts, stops and destroys cleanly with timer cleanup', () => {
  const keyListenersBefore = env.doc.listenerCount('keydown');
  const winListenersBefore = env.win.listenerCount('resize');
  const controller = mountOnboardingTour({
    document: env.doc,
    window: env.win,
    storage: createStorage(),
    autoPlay: true,
    setTimeout: env.timers.setTimeout.bind(env.timers),
    clearTimeout: env.timers.clearTimeout.bind(env.timers),
  });
  assert.ok(controller, 'tour controller returned');
  assert.equal(typeof controller.start, 'function');
  assert.equal(typeof controller.stop, 'function');
  assert.equal(typeof controller.destroy, 'function');
  assert.equal(controller.getState().active, false, 'tour starts inactive');

  controller.start();
  assert.equal(controller.getState().active, true, 'tour starts');
  const root = env.doc.getElementById('blood-aura-tour');
  assert.ok(root, 'tour overlay root injected into document');
  assert.equal(env.timers.pendingTimeouts(), 1, 'auto-play arms one timeout after start');

  controller.stop();
  assert.equal(controller.getState().active, false, 'tour stops');
  assert.equal(env.timers.pendingTimeouts(), 0, 'stopping tour clears auto-play timeout');

  controller.start();
  assert.equal(controller.getState().active, true, 'tour restarts');
  assert.equal(env.timers.pendingTimeouts(), 1, 'restart re-arms timeout');
  assert.doesNotThrow(() => controller.destroy(), 'tour destroy succeeds');
  assert.equal(env.timers.pendingTimeouts(), 0, 'destroy clears tour timeout');
  assert.equal(env.doc.getElementById('blood-aura-tour'), null, 'tour root removed from DOM');
  assert.equal(env.doc.listenerCount('keydown'), keyListenersBefore, 'tour keydown listener removed');
  assert.equal(env.win.listenerCount('resize'), winListenersBefore, 'tour resize listener removed');
});

test('keyboard shortcuts overlay: mounts, opens, closes and destroys cleanly', () => {
  const keyListenersBefore = env.doc.listenerCount('keydown');
  const controller = mountShortcutsOverlay({
    document: env.doc,
    window: env.win,
  });
  assert.ok(controller, 'shortcuts controller returned');
  assert.equal(typeof controller.open, 'function');
  assert.equal(typeof controller.close, 'function');
  assert.equal(typeof controller.destroy, 'function');
  assert.equal(controller.isOpen(), false, 'shortcuts overlay starts closed');

  const backdrop = env.doc.querySelector('[data-kso="backdrop"]');
  assert.ok(backdrop, 'shortcuts backdrop injected into document');
  assert.equal(backdrop.hidden, true, 'closed shortcuts backdrop is hidden');

  controller.open();
  assert.equal(controller.isOpen(), true, 'shortcuts overlay opens');
  assert.equal(backdrop.hidden, false, 'open shortcuts backdrop is visible');
  assert.equal(env.doc.querySelectorAll('[data-shortcut-id]').length > 0, true, 'shortcuts rows rendered');

  controller.close();
  assert.equal(controller.isOpen(), false, 'shortcuts overlay closes');
  assert.equal(backdrop.hidden, true, 'closed shortcuts backdrop is hidden');

  controller.open();
  assert.equal(controller.isOpen(), true, 'shortcuts overlay reopens');
  assert.doesNotThrow(() => controller.destroy(), 'shortcuts destroy succeeds');
  assert.equal(controller.getState().destroyed, true, 'shortcuts controller marked destroyed');
  assert.equal(env.doc.querySelector('[data-kso="backdrop"]'), null, 'shortcuts backdrop removed from DOM');
  assert.equal(env.doc.listenerCount('keydown'), keyListenersBefore, 'shortcuts keydown listener removed');
  assert.equal(env.timers.pendingTotal(), 0, 'shortcuts overlay leaves no pending handles');
});
