import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  createRafCoalescer,
  createViewportResizeController,
  createWindowResizeController,
  fitVisibleTab,
  isTabVisible,
  type FitTarget,
  type ViewportMetrics,
  type ViewportStyleTarget
} from '../src/viewportResize.ts';

function createManualFrameQueue() {
  let nextId = 1;
  const callbacks = new Map<number, () => void>();

  return {
    requestFrame(cb: () => void): number {
      const id = nextId++;
      callbacks.set(id, cb);
      return id;
    },
    cancelFrame(id: number): void {
      callbacks.delete(id);
    },
    flushAll(): number {
      const entries = Array.from(callbacks.entries());
      callbacks.clear();
      for (const [, cb] of entries) {
        cb();
      }
      return entries.length;
    },
    pendingCount(): number {
      return callbacks.size;
    }
  };
}

function createTrackedStyleTarget() {
  const writes = {
    width: 0,
    height: 0,
    position: 0,
    top: 0,
    left: 0
  };
  const values = {
    width: '',
    height: '',
    position: '',
    top: '',
    left: ''
  };

  const target: ViewportStyleTarget = {
    style: {
      get width() {
        return values.width;
      },
      set width(v: string) {
        writes.width++;
        values.width = v;
      },
      get height() {
        return values.height;
      },
      set height(v: string) {
        writes.height++;
        values.height = v;
      },
      get position() {
        return values.position;
      },
      set position(v: string) {
        writes.position++;
        values.position = v;
      },
      get top() {
        return values.top;
      },
      set top(v: string) {
        writes.top++;
        values.top = v;
      },
      get left() {
        return values.left;
      },
      set left(v: string) {
        writes.left++;
        values.left = v;
      }
    }
  };

  return { target, writes, values };
}

interface MockTab extends FitTarget {
  id: string;
  fitCount: number;
  resizeFrameCount: number;
}

function createMockTabs(count: number, activeIndex: number): MockTab[] {
  return Array.from({ length: count }, (_, idx) => {
    const tab: MockTab = {
      id: `tab-${idx + 1}`,
      fitCount: 0,
      resizeFrameCount: 0,
      domElement: {
        style: {
          display: idx === activeIndex ? 'block' : 'none'
        }
      },
      fitAddon: {
        fit() {
          tab.fitCount++;
          tab.resizeFrameCount++;
        }
      }
    };
    return tab;
  });
}

describe('viewportResize', () => {
  it('coalesces a 10-event resize burst across 5 open tabs into 1 active-tab fit per frame', () => {
    const raf = createManualFrameQueue();
    const { target, writes, values } = createTrackedStyleTarget();
    const tabs = createMockTabs(5, 2);
    const getActiveTab = () => tabs[2];

    const viewport: ViewportMetrics = {
      width: 1200,
      height: 800,
      offsetTop: 0,
      offsetLeft: 0
    };

    const controller = createViewportResizeController({
      appContainer: target,
      getViewport: () => viewport,
      onDimensionsChange: () => {
        fitVisibleTab(getActiveTab());
      },
      requestFrame: raf.requestFrame,
      cancelFrame: raf.cancelFrame
    });

    // Position is set once during setup.
    assert.equal(writes.position, 1);
    assert.equal(values.position, 'absolute');

    // Initial sync establishes baseline dimensions.
    assert.equal(controller.syncNow(), true);
    assert.equal(tabs[2].fitCount, 1);
    for (const [idx, tab] of tabs.entries()) {
      assert.equal(tab.fitCount, idx === 2 ? 1 : 0);
    }

    // Reset counters before measuring a 10-event resize burst in a single frame.
    tabs.forEach((t) => {
      t.fitCount = 0;
      t.resizeFrameCount = 0;
    });

    for (let i = 1; i <= 10; i++) {
      viewport.width = 1200 - i * 10;
      viewport.height = 800 - i * 5;
      controller.schedule();
    }

    // Only one animation frame is queued for the entire burst.
    assert.equal(raf.pendingCount(), 1);
    assert.equal(
      tabs.reduce((sum, t) => sum + t.fitCount, 0),
      0
    );

    raf.flushAll();

    // Active tab fitted once; all 4 hidden tabs fitted 0 times.
    const totalFits = tabs.reduce((sum, t) => sum + t.fitCount, 0);
    const totalResizeFrames = tabs.reduce((sum, t) => sum + t.resizeFrameCount, 0);
    assert.equal(totalFits, 1);
    assert.equal(totalResizeFrames, 1);
    assert.equal(tabs[2].fitCount, 1);
    assert.equal(values.width, '1100px');
    assert.equal(values.height, '750px');
    // Position is never mutated again after setup.
    assert.equal(writes.position, 1);
  });

  it('triggers zero terminal fits on pure visualViewport scroll bursts', () => {
    const raf = createManualFrameQueue();
    const { target, writes, values } = createTrackedStyleTarget();
    const tabs = createMockTabs(5, 0);

    const viewport: ViewportMetrics = {
      width: 390,
      height: 640,
      offsetTop: 0,
      offsetLeft: 0
    };

    const controller = createViewportResizeController({
      appContainer: target,
      getViewport: () => viewport,
      onDimensionsChange: () => {
        fitVisibleTab(tabs[0]);
      },
      requestFrame: raf.requestFrame,
      cancelFrame: raf.cancelFrame
    });

    controller.syncNow();
    tabs[0].fitCount = 0;
    tabs[0].resizeFrameCount = 0;
    const widthWritesAfterInit = writes.width;
    const heightWritesAfterInit = writes.height;

    // 10 pure scroll events: only offsetTop/offsetLeft change; width/height unchanged.
    for (let i = 1; i <= 10; i++) {
      viewport.offsetTop = i * 12;
      viewport.offsetLeft = i * 2;
      controller.schedule();
    }

    assert.equal(raf.pendingCount(), 1);
    raf.flushAll();

    // Only top/left updated once; width/height untouched; zero fits or RESIZE_TERMINAL frames.
    assert.equal(values.top, '120px');
    assert.equal(values.left, '20px');
    assert.equal(writes.width, widthWritesAfterInit);
    assert.equal(writes.height, heightWritesAfterInit);
    assert.equal(writes.position, 1);
    assert.equal(
      tabs.reduce((sum, t) => sum + t.fitCount, 0),
      0
    );
    assert.equal(
      tabs.reduce((sum, t) => sum + t.resizeFrameCount, 0),
      0
    );
  });

  it('skips style writes and fits when resize fires with unchanged dimensions', () => {
    const raf = createManualFrameQueue();
    const { target, writes } = createTrackedStyleTarget();
    let fitCalls = 0;

    const viewport: ViewportMetrics = {
      width: 1024,
      height: 768,
      offsetTop: 10,
      offsetLeft: 5
    };

    const controller = createViewportResizeController({
      appContainer: target,
      getViewport: () => viewport,
      onDimensionsChange: () => {
        fitCalls++;
      },
      requestFrame: raf.requestFrame,
      cancelFrame: raf.cancelFrame
    });

    controller.syncNow();
    assert.equal(fitCalls, 1);
    const snapshot = { ...writes };

    controller.schedule();
    raf.flushAll();

    assert.equal(fitCalls, 1);
    assert.deepEqual(writes, snapshot);
  });

  it('coalesces window.resize fallback bursts and skips unchanged window dimensions', () => {
    const raf = createManualFrameQueue();
    let width = 1440;
    let height = 900;
    let fitCalls = 0;

    const controller = createWindowResizeController({
      getDimensions: () => ({ width, height }),
      onDimensionsChange: () => {
        fitCalls++;
      },
      requestFrame: raf.requestFrame,
      cancelFrame: raf.cancelFrame
    });

    // Unchanged dimensions do not trigger a fit.
    controller.schedule();
    raf.flushAll();
    assert.equal(fitCalls, 0);

    // Burst of 10 window resize events coalesces into 1 fit.
    for (let i = 1; i <= 10; i++) {
      width = 1440 - i * 8;
      controller.schedule();
    }
    assert.equal(raf.pendingCount(), 1);
    raf.flushAll();
    assert.equal(fitCalls, 1);
  });

  it('fits only visible tabs and ignores hidden, undefined, or throwing tabs', () => {
    const tabs = createMockTabs(3, 1);
    assert.equal(isTabVisible(tabs[0]), false);
    assert.equal(isTabVisible(tabs[1]), true);

    assert.equal(fitVisibleTab(undefined), false);
    assert.equal(fitVisibleTab(null), false);
    assert.equal(fitVisibleTab(tabs[0]), false);
    assert.equal(tabs[0].fitCount, 0);

    assert.equal(fitVisibleTab(tabs[1]), true);
    assert.equal(tabs[1].fitCount, 1);

    const throwingTab: FitTarget = {
      domElement: { style: { display: 'block' } },
      fitAddon: {
        fit() {
          throw new Error('fit failed');
        }
      }
    };
    assert.equal(fitVisibleTab(throwingTab), false);
  });

  it('supports canceling pending coalesced callbacks', () => {
    const raf = createManualFrameQueue();
    let runs = 0;
    const scheduler = createRafCoalescer(
      () => {
        runs++;
      },
      { requestFrame: raf.requestFrame, cancelFrame: raf.cancelFrame }
    );

    scheduler.schedule();
    scheduler.schedule();
    assert.equal(raf.pendingCount(), 1);

    scheduler.cancel();
    assert.equal(raf.pendingCount(), 0);
    raf.flushAll();
    assert.equal(runs, 0);

    // Can schedule again after canceling.
    scheduler.schedule();
    raf.flushAll();
    assert.equal(runs, 1);
  });
});
