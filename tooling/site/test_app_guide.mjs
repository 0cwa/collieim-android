// Run with node --test tooling/site/test_app_guide.mjs.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

test('following the current dictation fragment reopens and focuses the collapsed guide', () => {
  const script = readFileSync(new URL('../../docs/site/assets/app-guide.js', import.meta.url), 'utf8');
  const location = new URL('https://collie.im/ar/apps/speechdog/#dictation');
  const handlers = {};
  const header = {
    addEventListener() {}, setAttribute() {}, classList: { remove() {} },
    getBoundingClientRect: () => ({ height: 56 }),
  };
  const summary = { focus() { document.activeElement = this; } };
  const disclosure = {
    matches: selector => selector === 'details.guide-acc',
    querySelector: selector => selector === 'summary' ? summary : null,
    scrollIntoView() { this.scrolled = true; },
  };
  const document = {
    documentElement: { style: { setProperty() {} } },
    querySelector: () => header,
    getElementById: id => id === 'dictation' ? disclosure : null,
    addEventListener(type, handler) { (handlers[type] ??= []).push(handler); },
  };
  runInNewContext(script, {
    document, location, window: { addEventListener() {} }, matchMedia: () => header,
    ResizeObserver: class { observe() {} },
  });
  assert.equal(disclosure.open, true);
  disclosure.open = false;
  const link = { href: location.href, hasAttribute: () => false };
  document.activeElement = link;
  const activate = (overrides = {}) => {
    const event = {
      button: 0, target: { closest: selector => selector === 'a[href]' ? link : null },
      preventDefault() { this.defaultPrevented = true; }, ...overrides,
    };
    for (const handle of handlers.click) handle(event);
    return !!event.defaultPrevented;
  };
  assert.equal(activate({ ctrlKey: true }), false);
  assert.equal(disclosure.open, false);
  assert.equal(activate(), true);
  assert.equal(disclosure.open, true);
  assert.equal(document.activeElement, summary);
  assert.equal(disclosure.scrolled, true);
});
