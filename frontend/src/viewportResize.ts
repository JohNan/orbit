export interface ViewportMetrics {
  width: number;
  height: number;
  offsetTop: number;
  offsetLeft: number;
}

export interface ViewportDimensions {
  width: number;
  height: number;
}

export interface ViewportStyleTarget {
  style: {
    width: string;
    height: string;
    position: string;
    top: string;
    left: string;
  };
}

export interface FitTarget {
  domElement: {
    style: {
      display: string;
    };
  };
  fitAddon: {
    fit(): void;
  };
}

export interface FrameSchedulerOptions {
  requestFrame?: (callback: () => void) => number;
  cancelFrame?: (handle: number) => void;
}

export interface CoalescedScheduler {
  schedule(): void;
  cancel(): void;
}

export interface ViewportResizeController extends CoalescedScheduler {
  syncNow(): boolean;
}

export interface WindowResizeController extends CoalescedScheduler {
  syncNow(): boolean;
}

export interface ViewportResizeControllerOptions extends FrameSchedulerOptions {
  appContainer: ViewportStyleTarget;
  getViewport: () => ViewportMetrics | null | undefined;
  onDimensionsChange: () => void;
}

export interface WindowResizeControllerOptions extends FrameSchedulerOptions {
  getDimensions: () => ViewportDimensions | null | undefined;
  onDimensionsChange: () => void;
}

function resolveFrameFunctions(options?: FrameSchedulerOptions): {
  requestFrame: (callback: () => void) => number;
  cancelFrame: (handle: number) => void;
} {
  if (options?.requestFrame) {
    return {
      requestFrame: options.requestFrame,
      cancelFrame: options.cancelFrame ?? (() => {})
    };
  }

  if (typeof globalThis.requestAnimationFrame === 'function') {
    return {
      requestFrame: (cb) => globalThis.requestAnimationFrame(() => cb()),
      cancelFrame: (id) => {
        if (typeof globalThis.cancelAnimationFrame === 'function') {
          globalThis.cancelAnimationFrame(id);
        }
      }
    };
  }

  return {
    requestFrame: (cb) => Number(globalThis.setTimeout(cb, 0)),
    cancelFrame: (id) => globalThis.clearTimeout(id)
  };
}

export function createRafCoalescer(
  callback: () => void,
  options?: FrameSchedulerOptions
): CoalescedScheduler {
  const { requestFrame, cancelFrame } = resolveFrameFunctions(options);
  let frameId: number | null = null;

  return {
    schedule() {
      if (frameId !== null) return;
      frameId = requestFrame(() => {
        frameId = null;
        callback();
      });
    },
    cancel() {
      if (frameId !== null) {
        cancelFrame(frameId);
        frameId = null;
      }
    }
  };
}

export function isTabVisible(tab: Pick<FitTarget, 'domElement'>): boolean {
  return tab.domElement.style.display !== 'none';
}

export function fitVisibleTab(tab: FitTarget | undefined | null): boolean {
  if (!tab || !isTabVisible(tab)) {
    return false;
  }

  try {
    tab.fitAddon.fit();
    return true;
  } catch {
    return false;
  }
}

export function createViewportResizeController(
  options: ViewportResizeControllerOptions
): ViewportResizeController {
  const { appContainer, getViewport, onDimensionsChange } = options;

  appContainer.style.position = 'absolute';

  let lastWidth: number | null = null;
  let lastHeight: number | null = null;
  let lastOffsetTop: number | null = null;
  let lastOffsetLeft: number | null = null;

  const syncNow = (): boolean => {
    const vv = getViewport();
    if (!vv) return false;

    const widthChanged = vv.width !== lastWidth;
    const heightChanged = vv.height !== lastHeight;
    const offsetTopChanged = vv.offsetTop !== lastOffsetTop;
    const offsetLeftChanged = vv.offsetLeft !== lastOffsetLeft;

    if (heightChanged) {
      appContainer.style.height = `${vv.height}px`;
      lastHeight = vv.height;
    }
    if (widthChanged) {
      appContainer.style.width = `${vv.width}px`;
      lastWidth = vv.width;
    }
    if (offsetTopChanged) {
      appContainer.style.top = `${vv.offsetTop}px`;
      lastOffsetTop = vv.offsetTop;
    }
    if (offsetLeftChanged) {
      appContainer.style.left = `${vv.offsetLeft}px`;
      lastOffsetLeft = vv.offsetLeft;
    }

    if (widthChanged || heightChanged) {
      onDimensionsChange();
      return true;
    }
    return false;
  };

  const scheduler = createRafCoalescer(syncNow, options);

  return {
    syncNow,
    schedule: scheduler.schedule,
    cancel: scheduler.cancel
  };
}

export function createWindowResizeController(
  options: WindowResizeControllerOptions
): WindowResizeController {
  const { getDimensions, onDimensionsChange } = options;

  const initial = getDimensions();
  let lastWidth: number | null = initial ? initial.width : null;
  let lastHeight: number | null = initial ? initial.height : null;

  const syncNow = (): boolean => {
    const dims = getDimensions();
    if (!dims) return false;

    const widthChanged = dims.width !== lastWidth;
    const heightChanged = dims.height !== lastHeight;

    if (!widthChanged && !heightChanged) {
      return false;
    }

    lastWidth = dims.width;
    lastHeight = dims.height;
    onDimensionsChange();
    return true;
  };

  const scheduler = createRafCoalescer(syncNow, options);

  return {
    syncNow,
    schedule: scheduler.schedule,
    cancel: scheduler.cancel
  };
}
