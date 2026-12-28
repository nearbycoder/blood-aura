import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { setImmediate } from 'node:timers/promises';
import { mountBenches } from '../site/js/home.js';

test('homepage defers the interactive benches until their tab is needed', () => {
  const source = readFileSync(new URL('../site/js/site.js', import.meta.url), 'utf8');
  for (const name of ['experience-demos', 'gesture-lab', 'voice-studio', 'architecture-explorer', 'wasm-bench-charts', 'showcase-extras']) {
    assert.ok(source.includes(`import('./${name}.js')`));
    assert.ok(!source.includes(`from './${name}.js'`));
  }
});

test('benches deduplicate in-flight imports and permit retry after a network failure', async (t) => {
  const tab = { getAttribute: () => 'labs', setAttribute() {} };
  const list = { querySelector: () => tab, querySelectorAll: () => [tab], addEventListener() {} };
  let retry, busy;
  const panel = {
    querySelector: () => retry,
    setAttribute: (_, value) => { busy = value; },
    removeAttribute: () => { busy = null; },
    append: (button) => { retry = button; },
  };
  globalThis.document = {
    getElementById: (id) => id === 'labs' ? panel : list,
    addEventListener() {},
    createElement: () => ({
      dataset: {},
      addEventListener(name, listener) { this[name] = listener; },
      remove() { retry = null; },
    }),
  };
  globalThis.window = { addEventListener() {}, location: { hash: '#labs' } };
  t.after(() => { delete globalThis.window; delete globalThis.document; });
  t.mock.method(console, 'warn', () => {});
  let attempts = 0;
  const tabs = mountBenches({
    labs: async () => {
      if (++attempts === 1) throw new Error('offline');
    },
  });
  tabs.select('labs');
  assert.equal(attempts, 1);
  assert.equal(busy, 'true');
  await setImmediate();
  assert.equal(busy, null);
  assert.match(retry.textContent, /try again/i);
  await retry.click();
  assert.equal(retry, null);
  tabs.select('labs');
  assert.equal(attempts, 2);
});
