import { vi } from 'vitest'

/**
 * The ResizeObserver stand-in for jsdom, which lays nothing out and has no
 * ResizeObserver at all: a picture layer's observer is registered here and
 * fired by hand (`layoutChange`) when a test reboxes an element. Shared by
 * the masking and motion layer tests, whose copies were identical.
 *
 * The test file owns the lifecycle, as with addZone's surfaces: stub the
 * global in its beforeEach (`vi.stubGlobal('ResizeObserver',
 * FakeResizeObserver)`), clear the registry there too
 * (`resetFakeResizeObservers()`), and unstub in afterEach.
 *
 * Fidelity contract (as a real ResizeObserver): `disconnect()` marks the
 * fake disconnected, and a disconnected fake never reports again —
 * `layoutChange()` fires only observers that are still connected.
 */

/** Every fake constructed since the last reset, in construction order. */
export const fakeResizeObservers: FakeResizeObserver[] = []

export class FakeResizeObserver {
  observe = vi.fn()
  unobserve = vi.fn()
  /** Set by `disconnect()`; a disconnected fake never fires again. */
  disconnected = false
  disconnect = vi.fn(() => {
    this.disconnected = true
  })
  constructor(readonly callback: ResizeObserverCallback) {
    fakeResizeObservers.push(this)
  }
}

/** Forget every fake constructed so far (a test's beforeEach). */
export function resetFakeResizeObservers(): void {
  fakeResizeObservers.length = 0
}

/** What the browser does after a layout change: every still-connected observer reports its entries. */
export function layoutChange(): void {
  for (const observer of fakeResizeObservers) {
    if (!observer.disconnected) observer.callback([], observer as unknown as ResizeObserver)
  }
}
