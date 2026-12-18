export interface KeyboardEventLike {
  type?: string;
  key: string;
  shiftKey?: boolean;
  ctrlKey?: boolean;
  altKey?: boolean;
  metaKey?: boolean;
}

export interface FocusableElementLike {
  focus: () => void;
  disabled?: boolean;
  hidden?: boolean | string;
  isConnected?: boolean;
  style?: {
    display?: string;
    visibility?: string;
  };
  getAttribute?: (name: string) => string | null;
  closest?: (selector: string) => unknown;
}

export interface ContainerElementLike {
  contains?: (node: unknown) => boolean;
}

export interface DocumentLike {
  getElementById: (id: string) => unknown;
  querySelectorAll?: (selector: string) => Iterable<unknown>;
  defaultView?: {
    getComputedStyle?: (el: never) => {
      display?: string;
      visibility?: string;
    };
  } | null;
}

const FALLBACK_FOCUSABLE_SELECTOR = [
  'button:not([disabled])',
  '[href]',
  'input:not([disabled])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  '[tabindex]:not([tabindex="-1"])'
].join(', ');

/**
 * Returns true when a keydown event is an explicit terminal focus-escape shortcut:
 * - Shift+Escape (without Ctrl/Alt/Meta)
 * - F6 or Shift+F6 (without Ctrl/Alt/Meta)
 */
export function isTerminalEscapeKey(event: KeyboardEventLike): boolean {
  if (event.type && event.type !== 'keydown') {
    return false;
  }

  if (event.ctrlKey || event.altKey || event.metaKey) {
    return false;
  }

  const key = event.key.toLowerCase();
  if ((key === 'escape' || key === 'esc') && Boolean(event.shiftKey)) {
    return true;
  }

  if (key === 'f6') {
    return true;
  }

  return false;
}

function isFocusableCandidate(
  el: unknown,
  doc: DocumentLike,
  terminalContainer: ContainerElementLike | null
): el is FocusableElementLike {
  if (!el || typeof el !== 'object') {
    return false;
  }

  const candidate = el as FocusableElementLike;
  if (typeof candidate.focus !== 'function') {
    return false;
  }

  if (candidate.isConnected === false) {
    return false;
  }

  if (candidate.disabled === true || Boolean(candidate.hidden)) {
    return false;
  }

  if (candidate.getAttribute?.('aria-hidden') === 'true') {
    return false;
  }

  if (terminalContainer?.contains?.(candidate)) {
    return false;
  }

  if (candidate.closest?.('#terminal-container')) {
    return false;
  }

  if (candidate.style?.display === 'none' || candidate.style?.visibility === 'hidden') {
    return false;
  }

  const computed = doc.defaultView?.getComputedStyle?.(candidate as never);
  if (computed && (computed.display === 'none' || computed.visibility === 'hidden')) {
    return false;
  }

  return true;
}

/**
 * Resolves the element that should receive focus when exiting the terminal.
 * Prefers #sidebar-toggle-btn, falls back to #add-tab-btn, and finally the
 * first visible focusable element outside #terminal-container.
 */
export function getTerminalExitTarget(doc: DocumentLike): FocusableElementLike | null {
  const terminalContainer = doc.getElementById('terminal-container') as ContainerElementLike | null;

  const preferredIds = ['sidebar-toggle-btn', 'add-tab-btn'];
  for (const id of preferredIds) {
    const el = doc.getElementById(id);
    if (isFocusableCandidate(el, doc, terminalContainer)) {
      return el;
    }
  }

  if (typeof doc.querySelectorAll === 'function') {
    for (const el of doc.querySelectorAll(FALLBACK_FOCUSABLE_SELECTOR)) {
      if (isFocusableCandidate(el, doc, terminalContainer)) {
        return el;
      }
    }
  }

  return null;
}
