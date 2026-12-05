// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createRoot, createSignal } from 'solid-js'
import { MOTION_LIVE_POLL_MS, createMotionLivePoll } from './useMotionLive'
import { getMotionLive } from '../api/client'
import type { MotionLive } from '../types'

// The stage's poll of the detector's sample, on fake timers: when it reads,
// when it holds back, and what it does with an answer that fails or arrives
// late. The API client is the only module mocked.

vi.mock('../api/client', () => ({ getMotionLive: vi.fn() }))

const read = vi.mocked(getMotionLive)

const sample = (overrides: Partial<MotionLive> = {}): MotionLive => ({
  stale: false,
  cols: 160,
  rows: 90,
  changedCells: 12,
  threshold: 40,
  minAreaCells: 614,
  detections: [],
  ...overrides,
})

/** A read the test answers by hand. */
function heldRead(): { release: (next: MotionLive) => void } {
  let release!: (next: MotionLive) => void
  read.mockImplementationOnce(() => new Promise<MotionLive>((resolve) => { release = resolve }))
  // By the time this returns no read has run, so the hand-off is looked up on the call.
  return { release: (next) => release(next) }
}

/** Mount the poll under its own root, so each test ends it by hand. */
function mount(active: () => boolean, intervalMs: number = MOTION_LIVE_POLL_MS) {
  let poll!: ReturnType<typeof createMotionLivePoll>
  const dispose = createRoot((done) => {
    poll = createMotionLivePoll(active, intervalMs)
    return done
  })
  return { poll, dispose }
}

/** Let the microtasks of an answered read run. */
const settle = () => vi.advanceTimersByTimeAsync(0)

/** A tick’s worth of time, and the microtasks it lets loose. */
const tick = (times: number = 1) => vi.advanceTimersByTimeAsync(MOTION_LIVE_POLL_MS * times)

let hidden: PropertyDescriptor | undefined

beforeEach(() => {
  vi.useFakeTimers()
  read.mockReset()
  read.mockResolvedValue(sample())
})

afterEach(() => {
  vi.useRealTimers()
  if (hidden) Object.defineProperty(document, 'hidden', hidden)
  hidden = undefined
})

describe('createMotionLivePoll', () => {
  it('reads at once once active, then once an interval, and stops once not', async () => {
    const [active, setActive] = createSignal(false)
    const { poll, dispose } = mount(active)

    // Not on stage: nothing is asked.
    await tick(3)
    expect(read).not.toHaveBeenCalled()
    expect(poll.sample()).toBeNull()

    setActive(true)
    await settle()
    expect(read).toHaveBeenCalledTimes(1)
    expect(poll.sample()?.changedCells).toBe(12)
    expect(poll.failing()).toBe(false)

    await tick(3)
    expect(read).toHaveBeenCalledTimes(4)

    setActive(false)
    await tick(3)
    expect(read).toHaveBeenCalledTimes(4)
    expect(poll.sample()).toBeNull()
    dispose()
  })

  it('takes the interval it is given', async () => {
    const { dispose } = mount(() => true, 1000)
    await tick(3) // 600ms: under the interval
    expect(read).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(500)
    expect(read).toHaveBeenCalledTimes(2)
    dispose()
  })

  it('never stacks a tick on a read still in flight: a slow answer is waited for, not raced', async () => {
    const { release } = heldRead()
    const { dispose } = mount(() => true)
    expect(read).toHaveBeenCalledTimes(1)

    await tick(5)
    expect(read).toHaveBeenCalledTimes(1)

    release(sample())
    await settle()
    await tick()
    expect(read).toHaveBeenCalledTimes(2)
    dispose()
  })

  it('skips its ticks while the tab is hidden, and reads again once it is shown', async () => {
    hidden = Object.getOwnPropertyDescriptor(Document.prototype, 'hidden')
    Object.defineProperty(document, 'hidden', { configurable: true, get: () => true })
    const { dispose } = mount(() => true)
    await tick(3)
    expect(read).not.toHaveBeenCalled()

    Object.defineProperty(document, 'hidden', { configurable: true, get: () => false })
    await tick()
    expect(read).toHaveBeenCalledTimes(1)
    dispose()
  })

  it('clears the sample and says so on a failed read; the next good read restores it', async () => {
    read.mockResolvedValueOnce(sample())
    const { poll, dispose } = mount(() => true)
    await settle()
    expect(poll.sample()).not.toBeNull()

    read.mockRejectedValueOnce(new Error('503'))
    await tick()
    expect(poll.sample()).toBeNull()
    expect(poll.failing()).toBe(true)

    read.mockResolvedValueOnce(sample({ changedCells: 3 }))
    await tick()
    expect(poll.failing()).toBe(false)
    expect(poll.sample()?.changedCells).toBe(3)
    dispose()
  })

  it('drops an answer that lands after the poll stopped', async () => {
    const { release } = heldRead()
    const [active, setActive] = createSignal(true)
    const { poll, dispose } = mount(active)

    setActive(false)
    release(sample())
    await settle()
    expect(poll.sample()).toBeNull()
    expect(poll.failing()).toBe(false)
    dispose()
  })

  it('ends with its owner: no tick after disposal, and nothing left behind', async () => {
    const { poll, dispose } = mount(() => true)
    await settle()
    expect(poll.sample()).not.toBeNull()

    dispose()
    expect(poll.sample()).toBeNull()
    expect(poll.failing()).toBe(false)
    await tick(5)
    expect(read).toHaveBeenCalledTimes(1)
  })
})
