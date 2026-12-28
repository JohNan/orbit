import { Terminal } from '@xterm/xterm';
import '@xterm/xterm/css/xterm.css';
import { FitAddon } from '@xterm/addon-fit';
import { WebLinksAddon } from '@xterm/addon-web-links';
import { WebglAddon } from '@xterm/addon-webgl';

import {
  ClientCommand,
  ServerCommand,
  applySequencedOutput,
  applySyncMeta,
  buildHandshakePayload,
  buildResumeFrame,
  buildWsUrl,
  createSyncState,
  decodeSequencedOutputFrame,
  resetSyncState,
  type SyncState
} from './syncProtocol.ts';
import {
  createRafCoalescer,
  createViewportResizeController,
  createWindowResizeController,
  fitVisibleTab
} from './viewportResize.ts';
import { getTerminalExitTarget, isTerminalEscapeKey } from './terminalFocus.ts';
import {
  parseWorkspaceFromSearch,
  resolveInitialWorkspaces,
  stripWorkspaceQueryParam
} from './deepLink.ts';

const textEncoder = new TextEncoder();
const textDecoder = new TextDecoder('utf-8');

interface WorkspaceTab {
  id: string;
  title: string;
  terminal: Terminal;
  fitAddon: FitAddon;
  socket: WebSocket;
  domElement: HTMLDivElement;
  status: 'connected' | 'reconnecting' | 'failed';
  heartbeatInterval?: any;
  reconnectTimeout?: ReturnType<typeof setTimeout> | null;
  reconnect?: () => void;
  // Flow control state
  written: number;
  pending: number;
  // Incremental sync state
  syncState: SyncState;
  resetSyncState: () => void;
  // Session attention state
  hasAttention?: boolean;
}

function sendResume(tab: WorkspaceTab, socket: WebSocket = tab.socket) {
  if (tab.socket === socket && socket && socket.readyState === WebSocket.OPEN) {
    socket.send(textEncoder.encode(buildResumeFrame(tab.syncState)));
  }
}

const FLOW_CONTROL = {
  limit: 100000,
  highWater: 10,
  lowWater: 4
} as const;

function writeTerminalData(tab: WorkspaceTab, data: string | Uint8Array) {
  const { terminal, socket } = tab;
  if (!socket) {
    terminal.write(data);
    return;
  }

  tab.written += data.length;
  if (tab.written > FLOW_CONTROL.limit) {
    terminal.write(data, () => {
      tab.pending = Math.max(tab.pending - 1, 0);
      if (tab.pending < FLOW_CONTROL.lowWater) {
        sendResume(tab, socket);
      }
    });
    tab.pending++;
    tab.written = 0;
    if (
      tab.pending > FLOW_CONTROL.highWater &&
      tab.socket === socket &&
      socket.readyState === WebSocket.OPEN
    ) {
      socket.send(textEncoder.encode(ClientCommand.PAUSE));
    }
  } else {
    terminal.write(data);
  }
}

interface AgentAuthStatus {
  agyAuth: boolean;
}

let agentAuthStatus: AgentAuthStatus = { agyAuth: false };

const THEMES: Record<string, any> = {
  'orbit-dark': {
    background: '#090d16',
    foreground: '#e2e8f0',
    cursor: '#ec4899',
    cursorAccent: '#090d16',
    selectionBackground: 'rgba(99, 102, 241, 0.3)',
    black: '#090d16',
    red: '#ef4444',
    green: '#10b981',
    yellow: '#f59e0b',
    blue: '#6366f1',
    magenta: '#ec4899',
    cyan: '#38bdf8',
    white: '#f1f5f9',
    brightBlack: '#64748b',
    brightRed: '#f87171',
    brightGreen: '#34d399',
    brightYellow: '#fbbf24',
    brightBlue: '#818cf8',
    brightMagenta: '#f472b6',
    brightCyan: '#7dd3fc',
    brightWhite: '#ffffff'
  },
  'github-dark': {
    background: '#0d1117',
    foreground: '#c9d1d9',
    cursor: '#58a6ff'
  },
  dracula: {
    background: '#282a36',
    foreground: '#f8f8f2',
    cursor: '#f8f8f0',
    black: '#000000',
    red: '#ff5555',
    green: '#50fa7b',
    yellow: '#f1fa8c',
    blue: '#bd93f9',
    magenta: '#ff79c6',
    cyan: '#8be9fd',
    white: '#bfbfbf',
    brightBlack: '#4d4d4d',
    brightRed: '#ff6e67',
    brightGreen: '#5af78e',
    brightYellow: '#f4f99d',
    brightBlue: '#caa9fa',
    brightMagenta: '#ff92d0',
    brightCyan: '#9aedfe',
    brightWhite: '#e6e6e6'
  },
  nord: {
    background: '#2e3440',
    foreground: '#d8dee9',
    cursor: '#88c0d0',
    black: '#3b4252',
    red: '#bf616a',
    green: '#a3be8c',
    yellow: '#ebcb8b',
    blue: '#81a1c1',
    magenta: '#b48ead',
    cyan: '#88c0d0',
    white: '#e5e9f0',
    brightBlack: '#4c566a',
    brightRed: '#bf616a',
    brightGreen: '#a3be8c',
    brightYellow: '#ebcb8b',
    brightBlue: '#81a1c1',
    brightMagenta: '#b48ead',
    brightCyan: '#8fbcbb',
    brightWhite: '#eceff4'
  },
  'one-dark': {
    background: '#282c34',
    foreground: '#abb2bf',
    cursor: '#528bff',
    black: '#282c34',
    red: '#e06c75',
    green: '#98c379',
    yellow: '#d19a66',
    blue: '#61afef',
    magenta: '#c678dd',
    cyan: '#56b6c2',
    white: '#abb2bf',
    brightBlack: '#5c6370',
    brightRed: '#e06c75',
    brightGreen: '#98c379',
    brightYellow: '#d19a66',
    brightBlue: '#61afef',
    brightMagenta: '#c678dd',
    brightCyan: '#56b6c2',
    brightWhite: '#ffffff'
  }
};

let currentTheme = localStorage.getItem('agy_terminal_theme') || 'orbit-dark';
if (!THEMES[currentTheme]) {
  currentTheme = 'orbit-dark';
}

let currentImeMode = localStorage.getItem('agy_terminal_ime') || 'text';

function applyImeAttributes(txt: HTMLTextAreaElement) {
  if (!txt) return;
  if (currentImeMode === 'none') {
    txt.setAttribute('inputmode', 'none');
  } else if (currentImeMode) {
    txt.setAttribute('inputmode', currentImeMode);
  } else {
    txt.removeAttribute('inputmode');
  }
  txt.setAttribute('autocomplete', 'off');
  txt.setAttribute('autocorrect', 'off');
  txt.setAttribute('autocapitalize', 'none');
  txt.setAttribute('spellcheck', 'false');
  txt.setAttribute('aria-autocomplete', 'none');
  txt.setAttribute('enterkeyhint', 'enter');
}

// 1. Verify container exists
const container = document.getElementById('terminal-container')!;
if (!container) {
  throw new Error('[Terminal] Container element #terminal-container not found');
}

// 2. Tab management state
const tabs: WorkspaceTab[] = [];
let activeTabId: string | null = null;
let ctrlActive = false;
let altActive = false;

const DEFAULT_FONT_SIZE = 12;
let currentFontSize = parseInt(
  localStorage.getItem('agy_terminal_font_size') || String(DEFAULT_FONT_SIZE),
  10
);
if (isNaN(currentFontSize) || currentFontSize < 6 || currentFontSize > 32) {
  currentFontSize = DEFAULT_FONT_SIZE;
}

function saveWorkspaces() {
  const ids = tabs.map((t) => t.id);
  localStorage.setItem('agy_workspaces', JSON.stringify(ids));
}

function getActiveTab(): WorkspaceTab | undefined {
  return tabs.find((t) => t.id === activeTabId);
}

const terminalFocusHint = document.getElementById('terminal-focus-hint');
const terminalExitBtn = document.getElementById('terminal-exit-btn');
const focusStatusLive = document.getElementById('focus-status-live');

function syncTerminalFocusHintState(isFocused: boolean) {
  if (terminalFocusHint) {
    terminalFocusHint.classList.toggle('terminal-focused', isFocused);
  }
}

function announceFocusExit() {
  if (!focusStatusLive) return;
  focusStatusLive.textContent = '';
  requestAnimationFrame(() => {
    focusStatusLive.textContent = 'Exited terminal focus';
  });
}

function exitTerminalFocus(term?: Terminal) {
  term?.blur();
  if (document.activeElement instanceof HTMLElement && container.contains(document.activeElement)) {
    document.activeElement.blur();
  }
  syncTerminalFocusHintState(false);

  const exitTarget = getTerminalExitTarget(document);
  exitTarget?.focus();
  announceFocusExit();
}

container.addEventListener('focusin', () => {
  syncTerminalFocusHintState(true);
});

container.addEventListener('focusout', (e) => {
  const nextTarget = e.relatedTarget as Node | null;
  if (!nextTarget || !container.contains(nextTarget)) {
    syncTerminalFocusHintState(false);
  }
});

if (terminalExitBtn) {
  terminalExitBtn.addEventListener('click', () => {
    exitTerminalFocus(getActiveTab()?.terminal);
  });
}

function fitActiveTerminal() {
  fitVisibleTab(getActiveTab());
}

const activeTerminalFitScheduler = createRafCoalescer(fitActiveTerminal);

function logToServer(msg: string) {
  // Log to local console in development/production rather than generating a storm of network fetch requests on every keystroke
  console.log(msg);
}

// Session attention & notification state
interface AttentionPayload {
  title: string;
  body: string;
}

let titleFlashInterval: any = null;
let originalDocumentTitle = document.title || 'Orbit';
let isTitleFlashed = false;

function updateDocumentTitle() {
  const activeTab = getActiveTab();
  originalDocumentTitle = activeTab?.title ? `${activeTab.title} - Orbit` : 'Orbit';
  if (!titleFlashInterval) {
    document.title = originalDocumentTitle;
  }
}

function startTitleFlashing(sessionTitle: string) {
  if (titleFlashInterval) {
    clearInterval(titleFlashInterval);
  }
  isTitleFlashed = true;
  document.title = `(!) ${sessionTitle}`;
  titleFlashInterval = setInterval(() => {
    isTitleFlashed = !isTitleFlashed;
    document.title = isTitleFlashed ? `(!) ${sessionTitle}` : originalDocumentTitle;
  }, 1000);
}

function stopTitleFlashing() {
  if (titleFlashInterval) {
    clearInterval(titleFlashInterval);
    titleFlashInterval = null;
    isTitleFlashed = false;
  }
  updateDocumentTitle();
}

async function requestNotificationPermission(): Promise<NotificationPermission | 'unsupported'> {
  if (!('Notification' in window)) {
    return 'unsupported';
  }
  if (Notification.permission === 'granted' || Notification.permission === 'denied') {
    updateNotificationSettingsUI();
    return Notification.permission;
  }
  try {
    const permission = await Notification.requestPermission();
    updateNotificationSettingsUI();
    return permission;
  } catch {
    return new Promise<NotificationPermission>((resolve) => {
      Notification.requestPermission((perm) => {
        updateNotificationSettingsUI();
        resolve(perm);
      });
    });
  }
}

function updateNotificationSettingsUI() {
  const notifBtn = document.getElementById('modal-notifications-btn') as HTMLButtonElement | null;
  if (!notifBtn) return;

  if (!('Notification' in window)) {
    notifBtn.textContent = 'Unsupported';
    notifBtn.disabled = true;
    notifBtn.className = 'modal-btn modal-btn-cancel';
    return;
  }

  const permission = Notification.permission;
  if (permission === 'granted') {
    notifBtn.textContent = 'Enabled ✓';
    notifBtn.disabled = true;
    notifBtn.className = 'modal-btn modal-btn-create';
  } else if (permission === 'denied') {
    notifBtn.textContent = 'Blocked ✕';
    notifBtn.disabled = true;
    notifBtn.className = 'modal-btn modal-btn-cancel';
    notifBtn.title = 'Notifications are blocked in your browser settings.';
  } else {
    notifBtn.textContent = 'Enable';
    notifBtn.disabled = false;
    notifBtn.className = 'modal-btn modal-btn-cancel';
    notifBtn.title = 'Click to request browser notification permissions.';
  }
}

function triggerSessionAttention(tab: WorkspaceTab, payload: AttentionPayload) {
  const isInactiveTab = tab.id !== activeTabId;
  const isWindowHidden = document.visibilityState === 'hidden' || !document.hasFocus();

  if (isInactiveTab || isWindowHidden) {
    // 1. Show desktop notification via Notification API if granted
    if ('Notification' in window && Notification.permission === 'granted') {
      try {
        const notif = new Notification(payload.title, {
          body: payload.body,
          icon: '/favicon.svg',
          tag: `orbit-attention-${tab.id}`
        });
        notif.onclick = () => {
          window.focus();
          switchTab(tab.id);
          notif.close();
        };
      } catch (err) {
        console.warn('[Notification] Failed to show desktop notification:', err);
      }
    }

    // 2. Flash / prefix browser document title
    startTitleFlashing(tab.title);

    // 3. Mark background session for visual attention indicator
    if (isInactiveTab) {
      tab.hasAttention = true;
      renderTabBar();
    }
  }
}

let hasAutoRequestedNotif = false;
function requestNotifOnUserGesture() {
  if (hasAutoRequestedNotif) return;
  if ('Notification' in window && Notification.permission === 'default') {
    hasAutoRequestedNotif = true;
    requestNotificationPermission().catch(() => {});
  }
}
window.addEventListener('click', requestNotifOnUserGesture, { once: true });
window.addEventListener('keydown', requestNotifOnUserGesture, { once: true });

// Reason for the most recent clipboard-write outcome (surfaced in the copy toast).
let lastClipboardError = '';

// Clipboard helpers with a fallback for non-secure contexts (plain HTTP), where
// navigator.clipboard is undefined. Writes fall back to a hidden textarea +
// document.execCommand('copy'); reads cannot be polyfilled and return null.
async function writeClipboard(text: string): Promise<boolean> {
  lastClipboardError = '';
  if (!text) {
    lastClipboardError = 'nothing selected';
    return false;
  }

  // 1. Async Clipboard API (preferred; only available in a secure context).
  if (navigator.clipboard && window.isSecureContext) {
    try {
      await navigator.clipboard.writeText(text);
      return true;
    } catch (err: any) {
      lastClipboardError = `clipboard API rejected (${err?.name || err})`;
      console.warn('[Clipboard] writeText failed, trying execCommand:', err);
    }
  } else if (!window.isSecureContext) {
    lastClipboardError = 'insecure context (page not served over HTTPS)';
  }

  // 2. Legacy execCommand('copy') fallback via a hidden textarea.
  try {
    const previouslyFocused = document.activeElement;
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.setAttribute('readonly', '');
    ta.style.position = 'fixed';
    ta.style.top = '0';
    ta.style.left = '0';
    ta.style.width = '1px';
    ta.style.height = '1px';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    ta.setSelectionRange(0, text.length);
    const ok = document.execCommand('copy');
    document.body.removeChild(ta);
    if (previouslyFocused instanceof HTMLElement) previouslyFocused.focus();
    if (ok) {
      lastClipboardError = '';
      return true;
    }
    lastClipboardError = lastClipboardError || 'execCommand copy returned false';
    return false;
  } catch (err) {
    lastClipboardError = `execCommand threw (${err})`;
    console.error('[Clipboard] execCommand copy failed:', err);
    return false;
  }
}

async function readClipboard(): Promise<string | null> {
  try {
    if (navigator.clipboard && navigator.clipboard.readText && window.isSecureContext) {
      return await navigator.clipboard.readText();
    }
  } catch (err) {
    console.warn('[Clipboard] readText failed:', err);
  }
  return null;
}

const isMac = /Mac|iPhone|iPod|iPad/.test(navigator.platform || navigator.userAgent);
const isTouch =
  (typeof matchMedia === 'function' && matchMedia('(pointer: coarse)').matches) ||
  'ontouchstart' in window;
const SELECT_HINT = isMac ? '⌥-drag to select' : 'Shift-drag to select';

// Read the currently visible terminal viewport as plain text. Used for the
// "Copy screen" action, which is the practical way to copy on touch devices
// where precise drag-selection is not possible (tmux mouse mode owns the drag).
function getVisibleText(term: Terminal): string {
  const buf = term.buffer.active;
  const lines: string[] = [];
  for (let i = 0; i < term.rows; i++) {
    const line = buf.getLine(buf.viewportY + i);
    lines.push(line ? line.translateToString(true) : '');
  }
  return lines.join('\n').replace(/\s+$/, '');
}

// Lightweight transient toast for copy/paste feedback.
let toastEl: HTMLDivElement | null = null;
let toastTimer: any = null;
function showToast(message: string) {
  if (!toastEl) {
    toastEl = document.createElement('div');
    toastEl.id = 'copy-toast';
    document.body.appendChild(toastEl);
  }
  toastEl.textContent = message;
  toastEl.classList.add('show');
  if (toastTimer) clearTimeout(toastTimer);
  toastTimer = setTimeout(() => toastEl?.classList.remove('show'), 1800);
}

// Copy the active terminal's selection, with user feedback.
async function copySelection(text: string) {
  const ok = await writeClipboard(text);
  showToast(ok ? 'Copied' : `Copy failed: ${lastClipboardError}`);
  return ok;
}

// 3. Create a workspace tab
function createTab(workspaceId: string): WorkspaceTab {
  const cleanId = workspaceId.trim() || 'default';

  // Create terminal container div inside the terminal container
  const instanceDiv = document.createElement('div');
  instanceDiv.className = 'term-instance';
  instanceDiv.style.width = '100%';
  instanceDiv.style.height = '100%';
  instanceDiv.style.display = 'none'; // hidden until activated
  container.appendChild(instanceDiv);

  // Initialize xterm.js Terminal
  const term = new Terminal({
    cursorBlink: true,
    theme: THEMES[currentTheme],
    fontFamily: '"JetBrainsMono Nerd Font Mono", Menlo, Monaco, "Courier New", monospace',
    fontSize: currentFontSize,
    // tmux runs with `mouse on`, so xterm forwards drags to the app. Allow the
    // user to force a local text selection: Shift-drag works on all platforms
    // by default; this flag enables Option(Alt)-drag on macOS.
    macOptionClickForcesSelection: true
  });

  const fitAddon = new FitAddon();
  term.loadAddon(fitAddon);

  term.open(instanceDiv);

  // Load GPU WebGL renderer
  try {
    const webglAddon = new WebglAddon();
    term.loadAddon(webglAddon);
    logToServer(`[Terminal ${cleanId}] WebGL rendering active`);
  } catch (webglErr) {
    console.warn(
      `[Terminal ${cleanId}] WebGL addon failed to load, falling back to 2D canvas:`,
      webglErr
    );
  }

  if (document.fonts && document.fonts.ready) {
    document.fonts.ready.then(() => {
      if (!tabs.some((t) => t.terminal === term)) return;
      term.clearTextureAtlas();
      if (getActiveTab()?.terminal === term) {
        activeTerminalFitScheduler.schedule();
      }
    });
  }

  // Auto-copy selection to clipboard on mouseup. Triggering on the
  // pointer-release (a genuine user gesture) rather than onSelectionChange is
  // what lets the browser actually grant the clipboard write — writes fired
  // mid-selection outside an activation window get silently rejected.
  const autoCopyIfSelected = () => {
    if (term.hasSelection()) {
      const selectedText = term.getSelection();
      if (selectedText) {
        copySelection(selectedText).then((ok) => {
          if (ok) logToServer(`[Terminal ${cleanId}] Auto-copied selection to clipboard`);
        });
      }
    }
  };
  instanceDiv.addEventListener('mouseup', autoCopyIfSelected);

  // Keyboard Copy. Plain Ctrl+C stays SIGINT; only the mac Cmd and Ctrl+Shift
  // variants are intercepted so normal terminal input is unaffected.
  // NOTE: paste is intentionally NOT handled here — xterm.js already pastes via
  // the browser's native `paste` event on Cmd/Ctrl+V. Intercepting it too would
  // paste twice.
  term.attachCustomKeyEventHandler((e) => {
    if (e.type !== 'keydown') return true;

    if (isTerminalEscapeKey(e)) {
      e.preventDefault();
      e.stopPropagation();
      exitTerminalFocus(term);
      return false;
    }

    const key = e.key.toLowerCase();

    // Prevent browser default on Ctrl+D and Ctrl+U to allow xterm passthrough
    if (e.ctrlKey && (key === 'd' || key === 'u')) {
      e.preventDefault();
      return true;
    }

    // Handle Shift+Up and Shift+Down for half-page scrolling passthrough
    if (e.shiftKey && key === 'arrowup') {
      e.preventDefault();
      if (tab.socket && tab.socket.readyState === WebSocket.OPEN) {
        tab.socket.send(textEncoder.encode(ClientCommand.INPUT + '\x1b[1;2A'));
      }
      return false;
    }

    if (e.shiftKey && key === 'arrowdown') {
      e.preventDefault();
      if (tab.socket && tab.socket.readyState === WebSocket.OPEN) {
        tab.socket.send(textEncoder.encode(ClientCommand.INPUT + '\x1b[1;2B'));
      }
      return false;
    }

    const copyCombo =
      (e.metaKey && !e.ctrlKey && key === 'c') || (e.ctrlKey && e.shiftKey && key === 'c');

    if (copyCombo && term.hasSelection()) {
      copySelection(term.getSelection());
      return false;
    }

    if (term.hasSelection() && !['shift', 'control', 'alt', 'meta', 'capslock'].includes(key)) {
      term.clearSelection();
    }

    return true;
  });

  const txt =
    term.textarea || (instanceDiv.querySelector('.xterm-helper-textarea') as HTMLTextAreaElement);
  if (txt) {
    applyImeAttributes(txt);
    txt.setAttribute('aria-describedby', 'terminal-escape-instructions');

    // Fix for mobile virtual keyboards (iOS / Android):
    // When Shift key or auto-capitalization is used on mobile keyboards, the browser dispatches
    // compositionstart / isComposing=true. xterm.js ignores input events while isComposing=true
    // waiting for compositionend (which mobile keyboards don't fire for single characters),
    // causing typed characters after Shift to be dropped.
    // We catch input/beforeinput events during composition on mobile and send the data directly.
    let lastHandledCompositionData = '';

    const handleMobileInput = (e: Event) => {
      const inputEvent = e as InputEvent;
      if (!inputEvent.isComposing) return;

      const inputType = inputEvent.inputType;
      const data = inputEvent.data;

      if (data) {
        if (data !== lastHandledCompositionData) {
          lastHandledCompositionData = data;
          if (tab.socket && tab.socket.readyState === WebSocket.OPEN) {
            tab.socket.send(textEncoder.encode(ClientCommand.INPUT + data));
          }
        }
        setTimeout(() => {
          if (txt) txt.value = '';
        }, 0);
      } else if (inputType === 'deleteContentBackward') {
        lastHandledCompositionData = '';
        if (tab.socket && tab.socket.readyState === WebSocket.OPEN) {
          tab.socket.send(textEncoder.encode(ClientCommand.INPUT + '\x7f'));
        }
        setTimeout(() => {
          if (txt) txt.value = '';
        }, 0);
      } else if (inputType === 'insertLineBreak') {
        lastHandledCompositionData = '';
        if (tab.socket && tab.socket.readyState === WebSocket.OPEN) {
          tab.socket.send(textEncoder.encode(ClientCommand.INPUT + '\r'));
        }
        setTimeout(() => {
          if (txt) txt.value = '';
        }, 0);
      }
    };

    txt.addEventListener('beforeinput', handleMobileInput);
    txt.addEventListener('input', handleMobileInput);
    txt.addEventListener('compositionend', () => {
      lastHandledCompositionData = '';
      setTimeout(() => {
        if (txt) txt.value = '';
      }, 0);
    });
  }

  const webLinksAddon = new WebLinksAddon();
  term.loadAddon(webLinksAddon);

  try {
    fitAddon.fit();
  } catch (fitErr) {
    console.error(`[Workspace ${cleanId}] Error during initial fit:`, fitErr);
  }

  // Retrieve WebSocket URL from environment variables or fallback
  const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
  const urlParams = new URLSearchParams(window.location.search);
  const queryBackend = urlParams.get('backend');
  const queryPort = urlParams.get('port');

  let wsBaseUrl: string;
  if (queryBackend) {
    wsBaseUrl = `${protocol}//${queryBackend}/ws`;
  } else if (queryPort) {
    wsBaseUrl = `${protocol}//${window.location.hostname}:${queryPort}/ws`;
  } else {
    const isDevServer = window.location.port === '5173' || window.location.port === '5174';
    if (isDevServer) {
      let wsHost = window.location.hostname;
      if (wsHost === 'frontend') {
        wsHost = 'backend';
      } else if (!wsHost || wsHost === 'localhost' || wsHost === '127.0.0.1') {
        wsHost = import.meta.env.VITE_HOST_IP || 'localhost';
      }
      wsBaseUrl = `${protocol}//${wsHost}:7681/ws`;
    } else {
      wsBaseUrl = `${protocol}//${window.location.host}/ws`;
    }
  }

  const syncState = createSyncState();
  const tab: WorkspaceTab = {
    id: cleanId,
    title: cleanId,
    terminal: term,
    fitAddon: fitAddon,
    socket: null as any,
    domElement: instanceDiv,
    status: 'reconnecting',
    reconnectTimeout: null,
    written: 0,
    pending: 0,
    syncState,
    resetSyncState: () => resetSyncState(syncState),
    hasAttention: false
  };

  // Register bell handler
  term.onBell(() => {
    triggerSessionAttention(tab, {
      title: `Orbit - ${tab.title}`,
      body: `Attention in session "${tab.title}"`
    });
  });

  // Register OSC 9 handler (iTerm2 / Windows Terminal notification)
  term.parser.registerOscHandler(9, (data: string) => {
    triggerSessionAttention(tab, {
      title: `Orbit - ${tab.title}`,
      body: data || `Attention in session "${tab.title}"`
    });
    return true;
  });

  // Register OSC 777 handler (rxvt-unicode / WezTerm notification)
  term.parser.registerOscHandler(777, (data: string) => {
    let notifTitle = `Orbit - ${tab.title}`;
    let notifBody = `Attention in session "${tab.title}"`;
    if (data.startsWith('notify;') || data.startsWith('notify')) {
      const parts = data.split(';');
      if (parts.length >= 3) {
        notifTitle = parts[1] || notifTitle;
        notifBody = parts.slice(2).join(';') || notifBody;
      } else if (parts.length === 2) {
        notifBody = parts[1] || notifBody;
      }
    } else if (data) {
      notifBody = data;
    }
    triggerSessionAttention(tab, {
      title: notifTitle,
      body: notifBody
    });
    return true;
  });

  function connectSocket() {
    if (tab.reconnectTimeout) {
      clearTimeout(tab.reconnectTimeout);
      tab.reconnectTimeout = null;
    }
    if (tab.heartbeatInterval) {
      clearInterval(tab.heartbeatInterval);
      tab.heartbeatInterval = null;
    }

    const prevSocket = tab.socket;
    tab.status = 'reconnecting';
    renderTabBar();

    const wsUrl = buildWsUrl(wsBaseUrl, cleanId);
    console.log(`[Workspace ${cleanId}] Initializing WebSocket connection to:`, wsUrl);

    const socket = new WebSocket(wsUrl, ['tty']);
    socket.binaryType = 'arraybuffer';
    tab.socket = socket;

    if (
      prevSocket &&
      (prevSocket.readyState === WebSocket.CONNECTING || prevSocket.readyState === WebSocket.OPEN)
    ) {
      try {
        prevSocket.close();
      } catch {}
    }

    socket.onopen = () => {
      if (tab.socket !== socket) return;
      console.log(`[Workspace ${cleanId}] WebSocket opened.`);
      tab.status = 'connected';
      renderTabBar();

      if (tab.id === activeTabId) {
        try {
          fitAddon.fit();
        } catch (fitErr) {
          console.warn(`[Workspace ${cleanId}] Fit before handshake failed:`, fitErr);
        }
      }

      try {
        const initPayload = buildHandshakePayload(term.cols, term.rows, tab.syncState);
        socket.send(textEncoder.encode(initPayload));

        // Send explicit resize payload to ensure PTY size is fully synchronized
        const resizePayload =
          ClientCommand.RESIZE_TERMINAL + JSON.stringify({ columns: term.cols, rows: term.rows });
        socket.send(textEncoder.encode(resizePayload));
      } catch (err) {
        console.error(`[Workspace ${cleanId}] Error sending initial dimensions:`, err);
      }

      // Start periodic heartbeat ping (every 30 seconds)
      if (tab.heartbeatInterval) clearInterval(tab.heartbeatInterval);
      const intervalId = setInterval(() => {
        if (tab.socket !== socket) {
          clearInterval(intervalId);
          return;
        }
        if (socket.readyState === WebSocket.OPEN) {
          socket.send(textEncoder.encode(ClientCommand.INPUT)); // Zero-length write to PTY acts as keepalive
        }
      }, 30000);
      tab.heartbeatInterval = intervalId;
    };

    socket.onmessage = async (event) => {
      if (tab.socket !== socket) return;
      let rawData = event.data;
      try {
        if (rawData instanceof Blob) {
          rawData = await rawData.arrayBuffer();
          if (tab.socket !== socket) return;
        }

        if (rawData instanceof ArrayBuffer) {
          const bytes = new Uint8Array(rawData);
          if (bytes.length === 0) return;
          const commandChar = String.fromCharCode(bytes[0]);
          const payloadBytes = bytes.subarray(1);

          switch (commandChar) {
            case ServerCommand.OUTPUT:
              writeTerminalData(tab, payloadBytes);
              break;
            case ServerCommand.SET_WINDOW_TITLE: {
              try {
                const title = textDecoder.decode(payloadBytes).trim();
                if (title) {
                  tab.title = title;
                  if (tab.id === activeTabId && !titleFlashInterval) {
                    document.title = `${title} - Orbit`;
                    originalDocumentTitle = document.title;
                  }
                  renderTabBar();
                }
              } catch {}
              break;
            }
            case ServerCommand.SYNC_META:
              applySyncMeta(tab.syncState, textDecoder.decode(payloadBytes));
              break;
            case ServerCommand.OUTPUT_SEQ: {
              const decoded = decodeSequencedOutputFrame(bytes);
              if (decoded) {
                applySequencedOutput(tab.syncState, decoded.seq);
                if (decoded.payload.length > 0) {
                  writeTerminalData(tab, decoded.payload);
                }
              }
              break;
            }
            default:
              break;
          }
        } else if (typeof rawData === 'string') {
          if (rawData.length === 0) return;
          const commandChar = rawData[0];
          const payload = rawData.slice(1);

          switch (commandChar) {
            case ServerCommand.OUTPUT:
              writeTerminalData(tab, payload);
              break;
            case ServerCommand.SET_WINDOW_TITLE: {
              const title = payload.trim();
              if (title) {
                tab.title = title;
                if (tab.id === activeTabId && !titleFlashInterval) {
                  document.title = `${title} - Orbit`;
                  originalDocumentTitle = document.title;
                }
                renderTabBar();
              }
              break;
            }
            case ServerCommand.SYNC_META:
              applySyncMeta(tab.syncState, payload);
              break;
            default:
              break;
          }
        }
      } catch (err) {
        console.error(`[Workspace ${cleanId}] Error handling message:`, err);
      }
    };

    socket.onerror = (error) => {
      if (tab.socket !== socket) return;
      console.error(`[Workspace ${cleanId}] WebSocket error:`, error);
      tab.status = 'failed';
      if (tab.heartbeatInterval) {
        clearInterval(tab.heartbeatInterval);
        tab.heartbeatInterval = null;
      }
      renderTabBar();
    };

    socket.onclose = (event) => {
      if (tab.socket !== socket) return;
      console.warn(`[Workspace ${cleanId}] WebSocket closed:`, event.code, event.reason);
      tab.status = 'failed';
      if (tab.heartbeatInterval) {
        clearInterval(tab.heartbeatInterval);
        tab.heartbeatInterval = null;
      }
      renderTabBar();

      // Do not reconnect if the tab has been deleted
      if (!tabs.find((t) => t.id === cleanId)) return;

      if (tab.id === activeTabId) {
        showToast(`[${tab.title}] Connection closed. Reconnecting...`);
      }

      if (tab.reconnectTimeout) clearTimeout(tab.reconnectTimeout);
      tab.reconnectTimeout = setTimeout(() => {
        tab.reconnectTimeout = null;
        if (!tabs.find((t) => t.id === cleanId)) return;
        connectSocket();
      }, 3000);
    };
  }

  tab.reconnect = connectSocket;
  connectSocket();

  term.onData((data) => {
    if (term.buffer.active.viewportY < term.buffer.active.baseY) {
      term.scrollToBottom();
    }
    if (term.hasSelection()) {
      term.clearSelection();
    }
    if (tab.socket && tab.socket.readyState === WebSocket.OPEN) {
      let modifiedData = data;
      if (ctrlActive) {
        if (data.length === 1) {
          const code = data.charCodeAt(0);
          if (code >= 97 && code <= 122) {
            modifiedData = String.fromCharCode(code - 96);
          } else if (code >= 65 && code <= 90) {
            modifiedData = String.fromCharCode(code - 64);
          }
        }
        ctrlActive = false;
        document.getElementById('ctrl-btn')?.classList.remove('active-modifier');
      }
      if (altActive) {
        if (data.length === 1) {
          modifiedData = '\x1b' + data;
        }
        altActive = false;
        document.getElementById('alt-btn')?.classList.remove('active-modifier');
      }
      tab.socket.send(textEncoder.encode(ClientCommand.INPUT + modifiedData));
    }
  });

  term.onResize((size) => {
    if (tab.socket && tab.socket.readyState === WebSocket.OPEN) {
      tab.socket.send(
        textEncoder.encode(
          ClientCommand.RESIZE_TERMINAL + JSON.stringify({ columns: size.cols, rows: size.rows })
        )
      );
    }
  });

  tabs.push(tab);
  saveWorkspaces();
  return tab;
}

// 4. Switch workspace tab
function switchTab(workspaceId: string, options: { focusTerminal?: boolean } = {}) {
  const { focusTerminal = true } = options;
  const cleanId = workspaceId.trim();
  const targetTab = tabs.find((t) => t.id === cleanId);
  if (!targetTab) return;

  // Deactivate all tab elements, hide their terminals, and pause background tabs
  tabs.forEach((t) => {
    t.domElement.style.display = 'none';
    if (t.id !== cleanId && t.socket && t.socket.readyState === WebSocket.OPEN) {
      try {
        t.socket.send(textEncoder.encode(ClientCommand.PAUSE));
      } catch {}
    }
  });

  // Activate selected tab, show its terminal, and resume active tab PTY
  targetTab.domElement.style.display = 'block';
  activeTabId = cleanId;
  targetTab.hasAttention = false;
  localStorage.setItem('agy_active_workspace', cleanId);

  stopTitleFlashing();
  updateDocumentTitle();

  try {
    sendResume(targetTab);
  } catch {}

  // Resize and optionally focus terminal after rendering
  setTimeout(() => {
    try {
      targetTab.fitAddon.fit();
      if (focusTerminal) {
        targetTab.terminal.focus();
      }
    } catch (err) {
      console.error(`Error fitting workspace terminal ${cleanId}:`, err);
    }
  }, 50);

  renderTabBar();
}

function handleWindowFocusOrVisible() {
  const activeTab = getActiveTab();
  if (activeTab) {
    activeTab.hasAttention = false;
  }
  // When window/tab gains focus, restore title
  stopTitleFlashing();
  renderTabBar();
}

window.addEventListener('focus', handleWindowFocusOrVisible);

// Pause/resume active terminal PTY output when page becomes hidden/visible & restore title on visible
document.addEventListener('visibilitychange', () => {
  const activeTab = getActiveTab();
  if (document.visibilityState === 'visible') {
    handleWindowFocusOrVisible();
  }
  if (!activeTab || !activeTab.socket || activeTab.socket.readyState !== WebSocket.OPEN) return;
  try {
    if (document.hidden) {
      activeTab.socket.send(textEncoder.encode(ClientCommand.PAUSE));
    } else {
      sendResume(activeTab);
    }
  } catch {}
});

// 5. Close workspace tab
function closeTab(workspaceId: string, event?: Event) {
  if (event) {
    event.stopPropagation();
  }

  if (tabs.length === 1 && workspaceId === 'default') {
    alert('Cannot close the default workspace.');
    return;
  }

  const tabIndex = tabs.findIndex((t) => t.id === workspaceId);
  if (tabIndex === -1) return;

  const tabToClose = tabs[tabIndex];

  try {
    if (tabToClose.reconnectTimeout) {
      clearTimeout(tabToClose.reconnectTimeout);
      tabToClose.reconnectTimeout = null;
    }
    if (tabToClose.heartbeatInterval) {
      clearInterval(tabToClose.heartbeatInterval);
    }
  } catch {}

  tabToClose.resetSyncState();

  try {
    tabToClose.socket.close();
  } catch {}

  try {
    tabToClose.terminal.dispose();
  } catch {}

  if (tabToClose.domElement.parentNode) {
    tabToClose.domElement.parentNode.removeChild(tabToClose.domElement);
  }

  tabs.splice(tabIndex, 1);
  saveWorkspaces();

  // If closed tab was active, switch to another
  if (activeTabId === workspaceId) {
    const nextActiveTab = tabs[Math.max(0, tabIndex - 1)];
    if (nextActiveTab) {
      switchTab(nextActiveTab.id);
    } else {
      const defaultTab = createTab('default');
      switchTab(defaultTab.id);
    }
  } else {
    renderTabBar();
  }
}

// 6. Render the tab bar
const tabBar = document.getElementById('tab-bar');
const addTabBtn = document.getElementById('add-tab-btn');

if (tabBar) {
  tabBar.addEventListener(
    'wheel',
    (e) => {
      if (e.deltaY !== 0) {
        e.preventDefault();
        tabBar.scrollLeft += e.deltaY;
      }
    },
    { passive: false }
  );
}

function renderTabBar() {
  if (!tabBar || !addTabBtn) return;

  // Remove existing tabs
  const existingTabs = tabBar.querySelectorAll('.tab');
  existingTabs.forEach((el) => el.remove());

  // Create tab elements
  tabs.forEach((tab) => {
    const tabEl = document.createElement('div');
    tabEl.className = `tab ${tab.id === activeTabId ? 'active' : ''}`;

    // Switch active tab on click, but guard against clicks on child buttons
    tabEl.addEventListener('click', (e) => {
      const target = e.target as HTMLElement;
      if (
        target.classList.contains('tab-close') ||
        target.classList.contains('tab-reconnect-btn')
      ) {
        return;
      }
      switchTab(tab.id);
    });

    // Visual connection status dot
    const statusDot = document.createElement('span');
    statusDot.className = `tab-status-dot ${tab.status || 'reconnecting'}`;
    statusDot.title = `Status: ${tab.status || 'reconnecting'}`;
    tabEl.appendChild(statusDot);

    const titleEl = document.createElement('span');
    titleEl.className = 'tab-title';
    titleEl.textContent = tab.title;
    titleEl.title = tab.title;
    tabEl.appendChild(titleEl);

    // Auth status check warning badge
    const isAuthMissing = !agentAuthStatus.agyAuth;
    if (isAuthMissing) {
      const warningBadge = document.createElement('span');
      warningBadge.className = 'tab-warning-badge';
      warningBadge.innerHTML = '⚠️';
      warningBadge.title = 'Warning: Antigravity config credentials are missing!';
      tabEl.appendChild(warningBadge);
    }

    // Attention badge
    if (tab.hasAttention && tab.id !== activeTabId) {
      tabEl.classList.add('attention');
      const attentionBadge = document.createElement('span');
      attentionBadge.className = 'tab-attention-badge';
      attentionBadge.textContent = '!';
      attentionBadge.title = 'Session requires attention';
      tabEl.appendChild(attentionBadge);
    }

    // Render Retry button on failed connection
    if (tab.status === 'failed') {
      const reconnectEl = document.createElement('span');
      reconnectEl.className = 'tab-reconnect-btn';
      reconnectEl.textContent = 'Retry';
      reconnectEl.title = 'Manual WebSocket reconnect';
      reconnectEl.addEventListener('click', (e) => {
        e.stopPropagation();
        if (tab.id === activeTabId) {
          showToast(`[${tab.title}] Reconnecting...`);
        }
        if (tab.reconnect) {
          tab.reconnect();
        }
      });
      tabEl.appendChild(reconnectEl);
    }

    const closeEl = document.createElement('span');
    closeEl.className = 'tab-close';
    closeEl.innerHTML = '&times;';
    closeEl.addEventListener('click', (e) => {
      e.stopPropagation();
      closeTab(tab.id, e);
    });
    tabEl.appendChild(closeEl);

    tabBar.insertBefore(tabEl, addTabBtn);
  });

  renderSidebar();
}

function renderSidebar() {
  const sidebarList = document.getElementById('sidebar-list');
  if (!sidebarList) return;

  sidebarList.innerHTML = '';

  tabs.forEach((tab) => {
    const itemEl = document.createElement('div');
    itemEl.className = `sidebar-item ${tab.id === activeTabId ? 'active' : ''}`;

    itemEl.addEventListener('click', () => {
      switchTab(tab.id);
      if (window.innerWidth <= 768) {
        document.getElementById('sidebar')?.classList.add('closed');
      }
    });

    const leftContainer = document.createElement('div');
    leftContainer.className = 'sidebar-item-left';

    const statusDot = document.createElement('span');
    statusDot.className = `tab-status-dot ${tab.status || 'reconnecting'}`;
    leftContainer.appendChild(statusDot);

    const titleEl = document.createElement('span');
    titleEl.className = 'sidebar-item-title';
    titleEl.textContent = tab.title;
    titleEl.title = tab.title;
    leftContainer.appendChild(titleEl);

    itemEl.appendChild(leftContainer);

    const rightContainer = document.createElement('div');
    rightContainer.className = 'sidebar-item-right';

    // Attention badge
    if (tab.hasAttention && tab.id !== activeTabId) {
      itemEl.classList.add('attention');
      const attentionBadge = document.createElement('span');
      attentionBadge.className = 'sidebar-attention-badge';
      attentionBadge.textContent = '!';
      attentionBadge.title = 'Session requires attention';
      rightContainer.appendChild(attentionBadge);
    }

    const isAuthMissing = !agentAuthStatus.agyAuth;
    if (isAuthMissing) {
      const warningBadge = document.createElement('span');
      warningBadge.className = 'tab-warning-badge';
      warningBadge.innerHTML = '⚠️';
      warningBadge.title = 'Warning: Antigravity config credentials are missing!';
      rightContainer.appendChild(warningBadge);
    }

    itemEl.appendChild(rightContainer);
    sidebarList.appendChild(itemEl);
  });
}

// 7. Modal overlay for adding workspaces
const addWorkspaceModal = document.getElementById('add-workspace-modal');
const workspaceInput = document.getElementById('workspace-input') as HTMLInputElement;
const modalCancelBtn = document.getElementById('modal-cancel-btn');
const modalCreateBtn = document.getElementById('modal-create-btn');

function showModal() {
  if (addWorkspaceModal && workspaceInput) {
    addWorkspaceModal.classList.add('open');
    workspaceInput.value = '';
    workspaceInput.focus();
  }
}

function hideModal() {
  if (addWorkspaceModal) {
    addWorkspaceModal.classList.remove('open');
  }
}

if (addTabBtn) {
  addTabBtn.addEventListener('click', showModal);
}

if (modalCancelBtn) {
  modalCancelBtn.addEventListener('click', hideModal);
}

if (addWorkspaceModal) {
  addWorkspaceModal.addEventListener('click', (e) => {
    if (e.target === addWorkspaceModal) {
      hideModal();
    }
  });
}

function handleCreateWorkspace() {
  if (!workspaceInput) return;
  const name = workspaceInput.value.trim();
  if (!name) return;

  // Sanitize the workspace folder name
  const cleanName = name.replace(/[^a-zA-Z0-9_.-]/g, '_');
  if (!cleanName) return;

  if (tabs.some((t) => t.id === cleanName)) {
    switchTab(cleanName);
    hideModal();
    return;
  }

  createTab(cleanName);
  switchTab(cleanName);
  hideModal();
}

if (modalCreateBtn) {
  modalCreateBtn.addEventListener('click', handleCreateWorkspace);
}

if (workspaceInput) {
  workspaceInput.addEventListener('keydown', (e) => {
    if (e.key === 'Enter') {
      handleCreateWorkspace();
    } else if (e.key === 'Escape') {
      hideModal();
    }
  });
}

// 8. Mobile viewport alignment & resize handlers
const appContainer = document.getElementById('app-container');
if (appContainer && window.visualViewport) {
  const viewportResizeController = createViewportResizeController({
    appContainer,
    getViewport: () => window.visualViewport,
    onDimensionsChange: fitActiveTerminal
  });

  window.visualViewport.addEventListener('resize', viewportResizeController.schedule);
  window.visualViewport.addEventListener('scroll', viewportResizeController.schedule);
  viewportResizeController.syncNow();
} else {
  const windowResizeController = createWindowResizeController({
    getDimensions: () => ({ width: window.innerWidth, height: window.innerHeight }),
    onDimensionsChange: fitActiveTerminal
  });

  window.addEventListener('resize', windowResizeController.schedule);
}

// 9. Terminal context menu (Copy / Paste)
const contextMenu = document.getElementById('term-context-menu');
const ctxCopyItem = document.getElementById('ctx-copy');
const ctxCopyScreenItem = document.getElementById('ctx-copy-screen');
const ctxPasteItem = document.getElementById('ctx-paste');
const ctxCopyLabel = ctxCopyItem?.querySelector('.ctx-label');
const ctxPasteLabel = ctxPasteItem?.querySelector('.ctx-label');

function hideContextMenu() {
  contextMenu?.classList.remove('open');
}

function showContextMenu(x: number, y: number) {
  if (!contextMenu || !ctxCopyItem) return;

  // Copy is only enabled when the active terminal has a LOCAL xterm selection.
  // Because tmux runs with `mouse on`, a plain drag is captured by tmux (copied
  // to its own buffer, not the browser). The user must hold the force-selection
  // modifier to make xterm select locally, so guide them when nothing is selected.
  const activeTab = getActiveTab();
  const hasSelection = !!activeTab && activeTab.terminal.hasSelection();
  ctxCopyItem.classList.toggle('disabled', !hasSelection);
  // On touch there is no Shift/Option key, so the modifier hint is meaningless —
  // just label it "Copy" (disabled) and steer the user to "Copy screen" below.
  if (ctxCopyLabel) ctxCopyLabel.textContent = hasSelection || isTouch ? 'Copy' : SELECT_HINT;
  ctxCopyItem.title = hasSelection || isTouch ? '' : SELECT_HINT;
  if (ctxPasteLabel) ctxPasteLabel.textContent = 'Paste';

  // Show first (off-screen) to measure, then clamp to the viewport.
  contextMenu.classList.add('open');
  const rect = contextMenu.getBoundingClientRect();
  const clampedX = Math.min(x, window.innerWidth - rect.width - 4);
  const clampedY = Math.min(y, window.innerHeight - rect.height - 4);
  contextMenu.style.left = `${Math.max(4, clampedX)}px`;
  contextMenu.style.top = `${Math.max(4, clampedY)}px`;
}

container.addEventListener('contextmenu', (e) => {
  e.preventDefault();
  if (isTouchSelecting || longPressTimer !== null || (e as PointerEvent).pointerType === 'touch') {
    return;
  }
  showContextMenu(e.clientX, e.clientY);
});

ctxCopyItem?.addEventListener('mousedown', async (e) => {
  e.preventDefault();
  if (ctxCopyItem.classList.contains('disabled')) return;
  const activeTab = getActiveTab();
  if (activeTab && activeTab.terminal.hasSelection()) {
    await copySelection(activeTab.terminal.getSelection());
  }
  hideContextMenu();
});

ctxCopyScreenItem?.addEventListener('mousedown', async (e) => {
  e.preventDefault();
  const activeTab = getActiveTab();
  if (activeTab) {
    await copySelection(getVisibleText(activeTab.terminal));
  }
  hideContextMenu();
});

ctxPasteItem?.addEventListener('mousedown', async (e) => {
  e.preventDefault();
  const activeTab = getActiveTab();
  const text = await readClipboard();
  if (text && activeTab) {
    activeTab.terminal.paste(text);
    activeTab.terminal.focus();
    hideContextMenu();
  } else if (ctxPasteLabel) {
    // Clipboard read unavailable (e.g. plain HTTP) — hint the keyboard path.
    ctxPasteLabel.textContent = 'Press Ctrl+V';
    setTimeout(hideContextMenu, 1200);
  }
});

// Dismiss the menu on any outside interaction.
document.addEventListener('mousedown', (e) => {
  if (contextMenu && !contextMenu.contains(e.target as Node)) {
    hideContextMenu();
  }
});
document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape') hideContextMenu();
});
window.addEventListener('resize', hideContextMenu);
window.addEventListener('blur', hideContextMenu);

// 9b. Touch scroll to wheel translation & long-press canvas text selection
function touchToBufferCoords(clientX: number, clientY: number): { col: number; row: number } {
  const activeTab = getActiveTab();
  if (!activeTab) return { col: 0, row: 0 };
  const term = activeTab.terminal;
  const screenEl =
    (activeTab.domElement.querySelector('.xterm-screen') as HTMLElement) || activeTab.domElement;
  const rect = screenEl.getBoundingClientRect();
  const col = Math.max(
    0,
    Math.min(
      term.cols - 1,
      Math.floor(((clientX - rect.left) / Math.max(1, rect.width)) * term.cols)
    )
  );
  const viewportRow = Math.max(
    0,
    Math.min(
      term.rows - 1,
      Math.floor(((clientY - rect.top) / Math.max(1, rect.height)) * term.rows)
    )
  );
  return { col, row: viewportRow + term.buffer.active.viewportY };
}

let touchStartY = 0;
let touchStartX = 0;
let lastTouchY = 0;
let longPressTimer: any = null;
let isTouchSelecting = false;
let selectStartCol = 0;
let selectStartRow = 0;

function cancelLongPress() {
  if (longPressTimer) {
    clearTimeout(longPressTimer);
    longPressTimer = null;
  }
}

container.addEventListener(
  'touchstart',
  (e) => {
    if (e.touches.length === 1) {
      touchStartX = e.touches[0].clientX;
      touchStartY = e.touches[0].clientY;
      lastTouchY = touchStartY;
      isTouchSelecting = false;
      cancelLongPress();
      longPressTimer = setTimeout(() => {
        longPressTimer = null;
        const activeTab = getActiveTab();
        if (!activeTab) return;
        const term = activeTab.terminal;
        isTouchSelecting = true;
        navigator.vibrate?.(20);
        const { col, row } = touchToBufferCoords(touchStartX, touchStartY);
        selectStartCol = col;
        selectStartRow = row;
        term.select(col, row, 1);
      }, 450);
    } else {
      cancelLongPress();
      isTouchSelecting = false;
    }
  },
  { passive: true }
);

container.addEventListener(
  'touchmove',
  (e) => {
    if (e.touches.length === 1) {
      const activeTab = getActiveTab();
      if (isTouchSelecting) {
        if (e.cancelable) {
          e.preventDefault();
        }
        e.stopPropagation();
        if (activeTab) {
          const term = activeTab.terminal;
          const { col: endCol, row: endRow } = touchToBufferCoords(
            e.touches[0].clientX,
            e.touches[0].clientY
          );
          let r1 = selectStartRow;
          let c1 = selectStartCol;
          let r2 = endRow;
          let c2 = endCol;
          if (r1 > r2 || (r1 === r2 && c1 > c2)) {
            r1 = endRow;
            c1 = endCol;
            r2 = selectStartRow;
            c2 = selectStartCol;
          }
          const length = (r2 - r1) * term.cols + (c2 - c1) + 1;
          term.select(c1, r1, Math.max(1, length));
        }
        return;
      }

      if (
        Math.abs(e.touches[0].clientX - touchStartX) > 5 ||
        Math.abs(e.touches[0].clientY - touchStartY) > 5
      ) {
        cancelLongPress();
      }

      const touchY = e.touches[0].clientY;
      const deltaY = lastTouchY - touchY;

      if (Math.abs(deltaY) > 5) {
        if (e.cancelable) {
          e.preventDefault();
        }

        if (activeTab) {
          const xtermScreen = activeTab.domElement.querySelector('.xterm-screen');
          const target = xtermScreen || activeTab.domElement;

          const wheelEvent = new WheelEvent('wheel', {
            deltaY: deltaY * 2,
            bubbles: true,
            cancelable: true
          });
          target.dispatchEvent(wheelEvent);
        }
        lastTouchY = touchY;
      }
    }
  },
  { passive: false }
);

function handleTouchEnd(e: TouchEvent) {
  cancelLongPress();
  if (isTouchSelecting) {
    if (e.cancelable) {
      e.preventDefault();
    }
    e.stopPropagation();
    const activeTab = getActiveTab();
    if (activeTab) {
      const term = activeTab.terminal;
      const selectedText = term.getSelection();
      if (selectedText && selectedText.length > 0) {
        copySelection(selectedText);
        term.clearSelection();
      }
    }
    isTouchSelecting = false;
  }
}

container.addEventListener('touchend', handleTouchEnd, { passive: false });
container.addEventListener('touchcancel', handleTouchEnd, { passive: false });

// 10. Mobile toolbar button listener setup
const buttons = document.querySelectorAll('#mobile-toolbar .tool-btn');
buttons.forEach((button) => {
  if (button.id === 'kbd-focus-btn' || button.id === 'toolbar-settings-btn') return;

  const key = button.getAttribute('data-key');
  if (!key) return;

  let seq = '';
  switch (key) {
    case 'esc':
      seq = '\x1b';
      break;
    case 'tab':
      seq = '\t';
      break;
    case 'arrow-up':
      seq = '\x1b[A';
      break;
    case 'arrow-down':
      seq = '\x1b[B';
      break;
    case 'arrow-left':
      seq = '\x1b[D';
      break;
    case 'arrow-right':
      seq = '\x1b[C';
      break;
    case 'page-up':
      seq = '\x1b[5~';
      break;
    case 'page-down':
      seq = '\x1b[6~';
      break;
    case 'home':
      seq = '\x1b[H';
      break;
    case 'end':
      seq = '\x1b[F';
      break;
  }

  let repeatTimeoutId: any = null;
  let repeatIntervalId: any = null;

  const sendKey = () => {
    if (key === 'ctrl') {
      ctrlActive = !ctrlActive;
      button.classList.toggle('active-modifier', ctrlActive);
      return;
    }
    if (key === 'alt') {
      altActive = !altActive;
      button.classList.toggle('active-modifier', altActive);
      return;
    }

    if (seq) {
      const activeTab = getActiveTab();
      if (activeTab && activeTab.socket.readyState === WebSocket.OPEN) {
        try {
          activeTab.socket.send(textEncoder.encode(ClientCommand.INPUT + seq));
        } catch (err) {
          console.error('[Toolbar] Error sending keys:', err);
        }
      }
    }
    const activeTab = getActiveTab();
    if (activeTab) {
      activeTab.terminal.focus();
    }
  };

  const startRepeat = () => {
    stopRepeat();
    sendKey();

    if (key.startsWith('arrow-')) {
      repeatTimeoutId = setTimeout(() => {
        repeatIntervalId = setInterval(() => {
          sendKey();
        }, 50);
      }, 400);
    }
  };

  const stopRepeat = () => {
    if (repeatTimeoutId) {
      clearTimeout(repeatTimeoutId);
      repeatTimeoutId = null;
    }
    if (repeatIntervalId) {
      clearInterval(repeatIntervalId);
      repeatIntervalId = null;
    }
  };

  button.addEventListener('pointerdown', (e) => {
    e.preventDefault();
    startRepeat();
  });

  button.addEventListener('pointerup', (e) => {
    e.preventDefault();
    stopRepeat();
  });

  button.addEventListener('pointerleave', (e) => {
    e.preventDefault();
    stopRepeat();
  });

  button.addEventListener('pointercancel', (e) => {
    e.preventDefault();
    stopRepeat();
  });

  button.addEventListener('click', (e) => {
    e.preventDefault();
  });
});

const focusBtn = document.getElementById('kbd-focus-btn');
if (focusBtn) {
  focusBtn.addEventListener('pointerdown', (e) => {
    e.preventDefault();
    const activeTab = getActiveTab();
    if (activeTab) {
      activeTab.terminal.focus();
    }
  });
  focusBtn.addEventListener('click', (e) => {
    e.preventDefault();
  });
}

async function fetchAgentAuthStatus() {
  try {
    const isDevServer = window.location.port === '5173' || window.location.port === '5174';
    let apiEndpoint = '/api/agent-status';

    if (isDevServer) {
      let apiHost = window.location.hostname;
      if (apiHost === 'frontend') {
        apiHost = 'backend';
      } else if (!apiHost || apiHost === 'localhost' || apiHost === '127.0.0.1') {
        apiHost = import.meta.env.VITE_HOST_IP || 'localhost';
      }
      apiEndpoint = `http://${apiHost}:7682/agent-status`;
    }

    const response = await fetch(apiEndpoint);
    if (response.ok) {
      agentAuthStatus = await response.json();
    }
  } catch (err) {
    console.error('[App] Failed to fetch agent auth status:', err);
  }
}

// 11. Initial workspaces restoration via dynamic backend API or localStorage fallback
async function initWorkspaces() {
  await fetchAgentAuthStatus();
  let workspaceIds: string[] = [];
  let apiSucceeded = false;

  // Try to fetch current workspace subfolders from backend API
  try {
    const isDevServer = window.location.port === '5173' || window.location.port === '5174';
    let apiEndpoint = '/api/workspaces';

    if (isDevServer) {
      let apiHost = window.location.hostname;
      if (apiHost === 'frontend') {
        apiHost = 'backend';
      } else if (!apiHost || apiHost === 'localhost' || apiHost === '127.0.0.1') {
        apiHost = import.meta.env.VITE_HOST_IP || 'localhost';
      }
      apiEndpoint = `http://${apiHost}:7682/workspaces`;
    }

    console.log('[App] Fetching workspace list from:', apiEndpoint);
    const response = await fetch(apiEndpoint);
    if (response.ok) {
      const data = await response.json();
      if (data && Array.isArray(data.workspaces)) {
        workspaceIds = data.workspaces;
        apiSucceeded = true;
        console.log('[App] Successfully fetched workspaces from backend:', workspaceIds);
      }
    }
  } catch (err) {
    console.warn(
      '[App] Could not fetch workspace list from backend API, falling back to localStorage:',
      err
    );
  }

  // Fallback to localStorage ONLY if API fetch failed
  if (!apiSucceeded) {
    const savedWorkspaceIds = localStorage.getItem('agy_workspaces');
    if (savedWorkspaceIds) {
      try {
        const parsed = JSON.parse(savedWorkspaceIds);
        if (Array.isArray(parsed) && parsed.length > 0) {
          workspaceIds = parsed;
        }
      } catch {}
    }
  }

  const deepLinkWorkspaceId = parseWorkspaceFromSearch(window.location.search);
  const { workspaceIds: finalWorkspaceIds, activeWorkspaceId: activeIdToSwitch } =
    resolveInitialWorkspaces({
      discoveredWorkspaces: workspaceIds,
      savedActiveId: localStorage.getItem('agy_active_workspace'),
      deepLinkWorkspaceId
    });

  finalWorkspaceIds.forEach((id) => {
    createTab(id);
  });

  switchTab(activeIdToSwitch, { focusTerminal: Boolean(deepLinkWorkspaceId) });

  if (deepLinkWorkspaceId) {
    window.history.replaceState(null, '', stripWorkspaceQueryParam(window.location.href));
  }

  // Periodically refresh agent auth status and re-render tab bar
  setInterval(async () => {
    await fetchAgentAuthStatus();
    renderTabBar();
  }, 15000);
}

// Font size controls
const fontDecBtn = document.getElementById('font-dec-btn');
const fontIncBtn = document.getElementById('font-inc-btn');
const fontSizeVal = document.getElementById('font-size-val');

function updateFontSize(newSize: number) {
  currentFontSize = Math.max(6, Math.min(32, newSize));
  localStorage.setItem('agy_terminal_font_size', currentFontSize.toString());
  if (fontSizeVal) {
    fontSizeVal.textContent = currentFontSize.toString();
  }
  tabs.forEach((tab) => {
    try {
      tab.terminal.options.fontSize = currentFontSize;
      if (tab.id === activeTabId) {
        tab.fitAddon.fit();
      }
    } catch (err) {
      console.error(`Error updating font size for workspace terminal ${tab.id}:`, err);
    }
  });
}

if (fontDecBtn) {
  fontDecBtn.addEventListener('click', () => {
    updateFontSize(currentFontSize - 1);
  });
}

if (fontIncBtn) {
  fontIncBtn.addEventListener('click', () => {
    updateFontSize(currentFontSize + 1);
  });
}

if (fontSizeVal) {
  fontSizeVal.textContent = currentFontSize.toString();
  fontSizeVal.addEventListener('click', () => {
    updateFontSize(DEFAULT_FONT_SIZE);
  });
}

// Start initialization
initWorkspaces();

// 12. Settings Modal and Theme selection listener setup
const settingsBtn = document.getElementById('toolbar-settings-btn');
const settingsModal = document.getElementById('settings-modal');
const settingsCloseBtn = document.getElementById('settings-close-btn');

function showSettings() {
  if (settingsModal) {
    settingsModal.classList.add('open');
  }
  updateNotificationSettingsUI();

  const imeSelect = document.getElementById('modal-ime-select') as HTMLSelectElement;
  if (imeSelect) {
    imeSelect.value = currentImeMode;
  }
}

function hideSettings() {
  if (settingsModal) {
    settingsModal.classList.remove('open');
  }
}

if (settingsBtn) {
  settingsBtn.addEventListener('click', showSettings);
}

if (settingsCloseBtn) {
  settingsCloseBtn.addEventListener('click', hideSettings);
}

if (settingsModal) {
  settingsModal.addEventListener('click', (e) => {
    if (e.target === settingsModal) {
      hideSettings();
    }
  });
}

const notifBtn = document.getElementById('modal-notifications-btn');
if (notifBtn) {
  notifBtn.addEventListener('click', async () => {
    await requestNotificationPermission();
  });
}

const themeSelect = document.getElementById('modal-theme-select') as HTMLSelectElement;
if (themeSelect) {
  themeSelect.value = currentTheme;
  themeSelect.addEventListener('change', () => {
    const selected = themeSelect.value;
    if (THEMES[selected]) {
      currentTheme = selected;
      localStorage.setItem('agy_terminal_theme', selected);
      tabs.forEach((tab) => {
        try {
          tab.terminal.options.theme = THEMES[selected];
        } catch (err) {
          console.error(`Error applying theme to tab ${tab.id}:`, err);
        }
      });
    }
  });
}

const imeSelect = document.getElementById('modal-ime-select') as HTMLSelectElement;
if (imeSelect) {
  imeSelect.value = currentImeMode;
  imeSelect.addEventListener('change', () => {
    const selected = imeSelect.value;
    currentImeMode = selected;
    localStorage.setItem('agy_terminal_ime', selected);
    tabs.forEach((tab) => {
      const txt =
        tab.terminal.textarea ||
        (tab.domElement.querySelector('.xterm-helper-textarea') as HTMLTextAreaElement);
      if (txt) {
        applyImeAttributes(txt);
      }
    });
  });
}

// 13. Sidebar Toggle and Init listeners
const sidebarToggleBtn = document.getElementById('sidebar-toggle-btn');
const sidebarCloseBtn = document.getElementById('sidebar-close-btn');
const sidebar = document.getElementById('sidebar');

function toggleSidebar() {
  if (sidebar) {
    sidebar.classList.toggle('closed');
    setTimeout(fitActiveTerminal, 250);
  }
}

if (sidebarToggleBtn) {
  sidebarToggleBtn.addEventListener('click', toggleSidebar);
}
if (sidebarCloseBtn) {
  sidebarCloseBtn.addEventListener('click', () => {
    sidebar?.classList.add('closed');
    setTimeout(fitActiveTerminal, 250);
  });
}

// Initial sidebar visibility setup (open by default on desktop, closed on mobile)
if (sidebar) {
  if (window.innerWidth > 768) {
    sidebar.classList.remove('closed');
  } else {
    sidebar.classList.add('closed');
  }
  setTimeout(fitActiveTerminal, 100);
}

// 14. Quick Actions: Model Consultation
const modelBtn = document.getElementById('quick-model-btn');
const modelModal = document.getElementById('model-consult-modal');
const modelCancelBtn = document.getElementById('model-consult-cancel-btn');
const modelSubmitBtn = document.getElementById('model-consult-submit-btn');
const modelSelect = document.getElementById('model-consult-select') as HTMLSelectElement;
const modelPrompt = document.getElementById('model-consult-prompt') as HTMLTextAreaElement;

function showModelModal() {
  if (modelModal) {
    modelModal.classList.add('open');
    if (modelPrompt) {
      setTimeout(() => modelPrompt.focus(), 100);
    }
  }
}

function hideModelModal() {
  if (modelModal) {
    modelModal.classList.remove('open');
    if (modelPrompt) {
      modelPrompt.value = '';
    }
  }
}

if (modelBtn) {
  modelBtn.addEventListener('click', (e) => {
    e.preventDefault();
    showModelModal();
  });
}

if (modelCancelBtn) {
  modelCancelBtn.addEventListener('click', (e) => {
    e.preventDefault();
    hideModelModal();
  });
}

if (modelSubmitBtn) {
  modelSubmitBtn.addEventListener('click', (e) => {
    e.preventDefault();
    const activeTab = getActiveTab();
    if (activeTab && activeTab.socket && activeTab.socket.readyState === WebSocket.OPEN) {
      const model = modelSelect ? modelSelect.value : 'Gemini 3.1 Pro';
      const promptText = modelPrompt ? modelPrompt.value.trim() : '';
      if (promptText) {
        const cmd = `/model "${model}" ${promptText}\r`;
        activeTab.socket.send(textEncoder.encode(ClientCommand.INPUT + cmd));
      }
    }
    hideModelModal();
  });
}

if (modelModal) {
  modelModal.addEventListener('click', (e) => {
    if (e.target === modelModal) {
      hideModelModal();
    }
  });
}

// 15. Quick Actions: Voice Dictation
const voiceBtn = document.getElementById('quick-voice-btn');
let isRecording = false;
let recognition: any = null;

if (
  typeof (window as any).SpeechRecognition !== 'undefined' ||
  typeof (window as any).webkitSpeechRecognition !== 'undefined'
) {
  const SpeechRecognition =
    (window as any).SpeechRecognition || (window as any).webkitSpeechRecognition;
  recognition = new SpeechRecognition();
  recognition.continuous = false;
  recognition.interimResults = false;

  recognition.onstart = () => {
    isRecording = true;
    if (voiceBtn) {
      voiceBtn.classList.add('recording');
    }
  };

  recognition.onresult = (event: any) => {
    const transcript = event.results[0][0].transcript;
    const activeTab = getActiveTab();
    if (
      activeTab &&
      activeTab.socket &&
      activeTab.socket.readyState === WebSocket.OPEN &&
      transcript
    ) {
      activeTab.socket.send(textEncoder.encode(ClientCommand.INPUT + transcript));
    }
  };

  recognition.onerror = (event: any) => {
    console.error('Speech recognition error', event.error);
    stopRecording();
  };

  recognition.onend = () => {
    stopRecording();
  };
}

function startRecording() {
  if (recognition && !isRecording) {
    try {
      recognition.start();
    } catch (err) {
      console.error('Failed to start speech recognition', err);
    }
  } else if (!recognition) {
    // Fallback if not supported
    const activeTab = getActiveTab();
    if (activeTab && activeTab.socket && activeTab.socket.readyState === WebSocket.OPEN) {
      activeTab.socket.send(textEncoder.encode(ClientCommand.INPUT + '/voice\r'));
    }
  }
}

function stopRecording() {
  isRecording = false;
  if (voiceBtn) {
    voiceBtn.classList.remove('recording');
  }
  if (recognition) {
    try {
      recognition.stop();
    } catch {
      // Ignore
    }
  }
}

if (voiceBtn) {
  voiceBtn.addEventListener('click', (e) => {
    e.preventDefault();
    if (isRecording) {
      stopRecording();
    } else {
      startRecording();
    }
  });
}
