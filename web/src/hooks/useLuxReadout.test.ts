// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createRoot, createSignal } from 'solid-js'
import { LUX_READOUT_POLL_MS, createLuxReadout } from './useLuxReadout'

/**
 * The editor's live lux readout on fake timers: inactive asks nothing,
 * activation reads at once, a hidden tab skips its ticks (the
 * createVisiblePoll gate the hand-rolled poll lacked), and deactivation
 * resets to the waiting verdict instead of holding the last lux.
 */

const luxStatus = { illuminanceLux: 412, lightSensorAvailable: true }

let hiddenShadowed = false

function setHidden(value: boolean) {
  hiddenShadowed = true
  Object.defineProperty(document, 'hidden', { configurable: true, get: () => value })
}

const disposers: Array<() => void> = []

function mount(fetchStatus: () => Promise<typeof luxStatus>) {
  const [active, setActive] = createSignal(false)
  let readout!: ReturnType<typeof createLuxReadout>
  const dispose = createRoot((done) => {
    readout = createLuxReadout(active, { fetchStatus, intervalMs: LUX_READOUT_POLL_MS })
    return done
  })
  disposers.push(dispose)
  return { readout, setActive }
}

/** Let scheduled effects and answered reads run. */
const settle = () => vi.advanceTimersByTimeAsync(0)

beforeEach(() => {
  vi.useFakeTimers()
})

afterEach(() => {
  while (disposers.length > 0) disposers.pop()!()
  vi.useRealTimers()
  // Drop the own-property shadow so the prototype getter (jsdom's visibility) resumes.
  if (hiddenShadowed) delete (document as unknown as Record<string, unknown>).hidden
  hiddenShadowed = false
})

describe('createLuxReadout', () => {
  it('asks nothing while inactive, reads at once on activation, and resets on deactivation', async () => {
    const fetchStatus = vi.fn(async () => luxStatus)
    const { readout, setActive } = mount(fetchStatus)

    await vi.advanceTimersByTimeAsync(LUX_READOUT_POLL_MS * 3)
    expect(fetchStatus).not.toHaveBeenCalled()
    expect(readout.value()).toBeNull()
    expect(readout.unavailable()).toBe(false)

    setActive(true)
    await settle()
    expect(fetchStatus).toHaveBeenCalledTimes(1)
    expect(readout.value()).toBe(412)
    expect(readout.unavailable()).toBe(false)

    setActive(false)
    await settle()
    expect(readout.value()).toBeNull()
    expect(readout.unavailable()).toBe(false)
  })

  it('skips ticks while the tab is hidden and resumes when visible', async () => {
    const fetchStatus = vi.fn(async () => luxStatus)
    const { readout, setActive } = mount(fetchStatus)
    setActive(true)
    await settle()
    const callsWhenShown = fetchStatus.mock.calls.length
    expect(callsWhenShown).toBeGreaterThanOrEqual(1)
    expect(readout.value()).toBe(412)

    setHidden(true)
    await vi.advanceTimersByTimeAsync(LUX_READOUT_POLL_MS * 3)
    expect(fetchStatus).toHaveBeenCalledTimes(callsWhenShown)

    setHidden(false)
    await vi.advanceTimersByTimeAsync(LUX_READOUT_POLL_MS)
    expect(fetchStatus.mock.calls.length).toBeGreaterThan(callsWhenShown)
  })

  it('a failed read waits (never claims no-sensor) and the next tick recovers', async () => {
    const fetchStatus = vi.fn(async () => luxStatus)
    fetchStatus.mockRejectedValueOnce(new Error('device gone'))
    const { readout, setActive } = mount(fetchStatus)

    setActive(true)
    await settle()
    expect(readout.value()).toBeNull()
    expect(readout.unavailable()).toBe(false)

    await vi.advanceTimersByTimeAsync(LUX_READOUT_POLL_MS)
    await settle()
    expect(readout.value()).toBe(412)
  })
})
