import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  getTerminalExitTarget,
  isTerminalEscapeKey,
  type DocumentLike,
  type FocusableElementLike
} from '../src/terminalFocus.ts';

interface MockElement extends FocusableElementLike {
  id: string;
  insideTerminal?: boolean;
  computedDisplay?: string;
  computedVisibility?: string;
}

function createMockElement(id: string, overrides: Partial<MockElement> = {}): MockElement {
  return {
    id,
    isConnected: true,
    disabled: false,
    hidden: false,
    focus() {},
    ...overrides
  };
}

function createMockDocument(elements: MockElement[]): DocumentLike {
  const byId = new Map(elements.map((el) => [el.id, el]));
  const terminalContainer = {
    contains(node: unknown) {
      return Boolean((node as MockElement | null)?.insideTerminal);
    }
  };

  return {
    getElementById(id: string) {
      if (id === 'terminal-container') return terminalContainer;
      return byId.get(id) ?? null;
    },
    querySelectorAll() {
      return elements;
    },
    defaultView: {
      getComputedStyle(el: FocusableElementLike) {
        const mock = el as MockElement;
        return {
          display: mock.computedDisplay ?? 'block',
          visibility: mock.computedVisibility ?? 'visible'
        };
      }
    }
  };
}

describe('isTerminalEscapeKey', () => {
  it('matches Shift+Escape on keydown', () => {
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'Escape', shiftKey: true }), true);
  });

  it('matches F6 and Shift+F6 on keydown', () => {
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'F6' }), true);
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'F6', shiftKey: true }), true);
  });

  it('ignores non-keydown events', () => {
    assert.equal(isTerminalEscapeKey({ type: 'keyup', key: 'Escape', shiftKey: true }), false);
    assert.equal(isTerminalEscapeKey({ type: 'keypress', key: 'F6' }), false);
  });

  it('does not match unmodified Escape, Tab, Shift+Tab, Ctrl+D, Ctrl+U, or modified OS combos', () => {
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'Escape' }), false);
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'Tab' }), false);
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'Tab', shiftKey: true }), false);
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'd', ctrlKey: true }), false);
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'u', ctrlKey: true }), false);
    assert.equal(
      isTerminalEscapeKey({ type: 'keydown', key: 'Escape', ctrlKey: true, shiftKey: true }),
      false
    );
    assert.equal(isTerminalEscapeKey({ type: 'keydown', key: 'F6', altKey: true }), false);
    assert.equal(
      isTerminalEscapeKey({ type: 'keydown', key: 'Escape', shiftKey: true, metaKey: true }),
      false
    );
  });
});

describe('getTerminalExitTarget', () => {
  it('returns #sidebar-toggle-btn when present and focusable', () => {
    const sidebarBtn = createMockElement('sidebar-toggle-btn');
    const addTabBtn = createMockElement('add-tab-btn');
    const doc = createMockDocument([sidebarBtn, addTabBtn]);

    assert.equal(getTerminalExitTarget(doc), sidebarBtn);
  });

  it('falls back to #add-tab-btn when #sidebar-toggle-btn is disabled, hidden, detached, or missing', () => {
    const addTabBtn = createMockElement('add-tab-btn');

    const disabledSidebar = createMockDocument([
      createMockElement('sidebar-toggle-btn', { disabled: true }),
      addTabBtn
    ]);
    assert.equal(getTerminalExitTarget(disabledSidebar), addTabBtn);

    const hiddenSidebar = createMockDocument([
      createMockElement('sidebar-toggle-btn', { computedDisplay: 'none' }),
      addTabBtn
    ]);
    assert.equal(getTerminalExitTarget(hiddenSidebar), addTabBtn);

    const detachedSidebar = createMockDocument([
      createMockElement('sidebar-toggle-btn', { isConnected: false }),
      addTabBtn
    ]);
    assert.equal(getTerminalExitTarget(detachedSidebar), addTabBtn);

    const missingSidebar = createMockDocument([addTabBtn]);
    assert.equal(getTerminalExitTarget(missingSidebar), addTabBtn);
  });

  it('falls back to the first visible focusable element outside #terminal-container', () => {
    const insideTerminal = createMockElement('xterm-textarea', { insideTerminal: true });
    const hiddenBtn = createMockElement('hidden-btn', { hidden: true });
    const voiceBtn = createMockElement('quick-voice-btn');
    const doc = createMockDocument([insideTerminal, hiddenBtn, voiceBtn]);

    assert.equal(getTerminalExitTarget(doc), voiceBtn);
  });

  it('returns null when no focusable element outside #terminal-container exists', () => {
    const insideTerminal = createMockElement('xterm-textarea', { insideTerminal: true });
    const disabledBtn = createMockElement('sidebar-toggle-btn', { disabled: true });
    const doc = createMockDocument([insideTerminal, disabledBtn]);

    assert.equal(getTerminalExitTarget(doc), null);
  });
});
