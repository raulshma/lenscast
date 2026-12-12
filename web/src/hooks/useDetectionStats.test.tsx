// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Setter } from 'solid-js'
import type { DetectionStats } from '../types'
import { createDetectionStats, type DetectionStatsDeps, type DetectionStatsState } from './useDetectionStats'
import { t } from '../lib/i18n'

/**
 * The shared statistics behavior (the createAuditLog factory pattern)
 * against injected API seams. The numbers are the device's lifetime counts,
 * read once per mount; resetting is its own verb that leaves the event log
 * alone, and both skins' reset verbs must refetch what they just zeroed.
 */

// 250: past the event log's page — the count the log-derived statistics
// could not reach (issue #42).
const FULL: DetectionStats = {
  last24h: { motion: 3 },
  last7d: { motion: 30 },
  allTime: { motion: 250 },
  perDay: [{ day: '2026-09-08', count: 30 }],
  totalEvents: 250,
  topZones: [{ label: 'Porch', count: 250 }],
  topLabels: [],
}
const ZERO: DetectionStats = {
  last24h: {}, last7d: {}, allTime: {}, perDay: [], totalEvents: 0, topZones: [], topLabels: [],
}

const ACCEPT = () => true

function mountStats(overrides: Partial<DetectionStatsDeps> = {}, initialReadOnly = false) {
  let state!: DetectionStatsState
  let setReadOnly!: Setter<boolean>
  const view = render(() => {
    const [readOnlySig, setReadOnlySig] = createSignal(initialReadOnly)
    setReadOnly = setReadOnlySig
    // The native prompt is faked to accept; a test overrides it (undefined
    // reaches the production default).
    state = createDetectionStats({ readOnly: readOnlySig, confirm: ACCEPT, ...overrides })
    return <div data-testid="detection-stats" />
  })
  return { state: () => state, setReadOnly: (v: boolean) => setReadOnly(v), view }
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('createDetectionStats refresh', () => {
  it('fetches once on mount and exposes the lifetime counts', async () => {
    const getDetectionStats = vi.fn(async () => FULL)
    const { state } = mountStats({ getDetectionStats })
    await vi.waitFor(() => expect(state().stats()).not.toBeNull())
    expect(getDetectionStats).toHaveBeenCalledTimes(1)
    expect(state().stats()).toEqual(FULL)
    expect(state().stats()!.totalEvents).toBe(250)
    expect(state().error()).toBe('')
    expect(state().busy()).toBe(false)
  })

  it('refresh surfaces the load Error message and falls back for non-Errors', async () => {
    const failing = mountStats({ getDetectionStats: vi.fn(async () => { throw new Error('stats unreadable') }) })
    await vi.waitFor(() => expect(failing.state().error()).toBe('stats unreadable'))
    expect(failing.state().stats()).toBeNull()
    expect(failing.state().busy()).toBe(false)
    cleanup()

    const weird = mountStats({ getDetectionStats: vi.fn(async () => { throw 'x' }) })
    await vi.waitFor(() => expect(weird.state().error()).toBe(t('stats.loadFailed')))
  })

  it('refresh while busy is a no-op (the guard the reset must bypass internally)', async () => {
    let release!: (v: DetectionStats) => void
    const getDetectionStats = vi.fn(() => new Promise<DetectionStats>((resolve) => { release = resolve }))
    const { state } = mountStats({ getDetectionStats })

    await vi.waitFor(() => expect(state().busy()).toBe(true))
    await state().refresh()
    expect(getDetectionStats).toHaveBeenCalledTimes(1)

    release(FULL)
    await vi.waitFor(() => expect(state().busy()).toBe(false))
    expect(state().stats()).toEqual(FULL)
  })
})

describe('createDetectionStats classic reset', () => {
  it("reset() asks the native confirm, resets, and refetches even though busy is up", async () => {
    const responses = [FULL, ZERO]
    const getDetectionStats = vi.fn(async () => responses.shift() ?? ZERO)
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const confirm = vi.fn(ACCEPT)
    const { state } = mountStats({ getDetectionStats, resetDetectionStats, confirm })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))

    expect(await state().reset()).toBe(true)

    expect(confirm).toHaveBeenCalledTimes(1)
    expect(resetDetectionStats).toHaveBeenCalledTimes(1)
    // Mount fetch + post-reset refetch: the card must read back the zeros.
    expect(getDetectionStats).toHaveBeenCalledTimes(2)
    expect(state().stats()).toEqual(ZERO)
    expect(state().busy()).toBe(false)
    expect(state().error()).toBe('')
  })

  it('the default prompt is window.confirm with the localized text', async () => {
    const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false)
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const { state } = mountStats({ getDetectionStats: vi.fn(async () => FULL), resetDetectionStats, confirm: undefined })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))

    expect(await state().reset()).toBe(false)
    expect(confirmSpy).toHaveBeenCalledWith(t('stats.resetConfirm'))
    expect(resetDetectionStats).not.toHaveBeenCalled()
  })

  it('a declined confirm resets nothing and fetches nothing extra', async () => {
    const getDetectionStats = vi.fn(async () => FULL)
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const { state } = mountStats({ getDetectionStats, resetDetectionStats, confirm: () => false })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))
    const callsBefore = getDetectionStats.mock.calls.length

    expect(await state().reset()).toBe(false)
    expect(resetDetectionStats).not.toHaveBeenCalled()
    expect(getDetectionStats.mock.calls.length).toBe(callsBefore)
    expect(state().stats()).toEqual(FULL)
  })

  it('a failed reset surfaces the error, keeps the counts, and clears busy', async () => {
    const { state } = mountStats({
      getDetectionStats: vi.fn(async () => FULL),
      resetDetectionStats: vi.fn(async () => { throw new Error('Admin access required') }),
    })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))

    expect(await state().reset()).toBe(false)
    expect(state().error()).toBe('Admin access required')
    expect(state().stats()).toEqual(FULL)
    expect(state().busy()).toBe(false)
  })

  it('non-Error rejections fall back to the localized resetFailed', async () => {
    const { state } = mountStats({
      getDetectionStats: vi.fn(async () => FULL),
      resetDetectionStats: vi.fn(async () => { throw 7 }),
    })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))
    expect(await state().reset()).toBe(false)
    expect(state().error()).toBe(t('stats.resetFailed'))
  })

  it('a refetch failure after a successful reset reads as a reset failure', async () => {
    let calls = 0
    const getDetectionStats = vi.fn(async () => {
      if (++calls === 1) return FULL
      throw new Error('gone mid-reset')
    })
    const { state } = mountStats({
      getDetectionStats,
      resetDetectionStats: vi.fn(async () => ({ success: true })),
    })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))

    expect(await state().reset()).toBe(false)
    expect(state().error()).toBe('gone mid-reset')
    expect(state().busy()).toBe(false)
  })

  it('a reset while busy is refused before the prompt', async () => {
    let release!: (v: DetectionStats) => void
    const getDetectionStats = vi.fn(() => new Promise<DetectionStats>((resolve) => { release = resolve }))
    const confirm = vi.fn(ACCEPT)
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const { state } = mountStats({ getDetectionStats, resetDetectionStats, confirm })
    await vi.waitFor(() => expect(state().busy()).toBe(true))

    expect(await state().reset()).toBe(false)
    expect(confirm).not.toHaveBeenCalled()
    expect(resetDetectionStats).not.toHaveBeenCalled()
    release(FULL)
  })
})

describe('createDetectionStats next-panel dialog verbs', () => {
  it('requestReset arms the dialog; confirmResetStats resets, refetches, and closes it', async () => {
    const responses = [FULL, ZERO]
    const getDetectionStats = vi.fn(async () => responses.shift() ?? ZERO)
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const { state } = mountStats({ getDetectionStats, resetDetectionStats })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))

    state().requestReset()
    expect(state().confirmReset()).toBe(true)

    expect(await state().confirmResetStats()).toBe(true)
    expect(resetDetectionStats).toHaveBeenCalledTimes(1)
    expect(state().stats()).toEqual(ZERO)
    expect(state().confirmReset()).toBe(false)
    expect(state().busy()).toBe(false)
  })

  it('a failed confirmResetStats also closes the dialog (next panel semantics)', async () => {
    const { state } = mountStats({
      getDetectionStats: vi.fn(async () => FULL),
      resetDetectionStats: vi.fn(async () => { throw new Error('nope') }),
    })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))
    state().requestReset()
    expect(state().confirmReset()).toBe(true)

    expect(await state().confirmResetStats()).toBe(false)
    expect(state().confirmReset()).toBe(false)
    expect(state().error()).toBe('nope')
  })

  it('closing the dialog via setConfirmReset (the panel onClose live path) resets nothing', async () => {
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const { state } = mountStats({ getDetectionStats: vi.fn(async () => FULL), resetDetectionStats })
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))

    state().requestReset()
    state().setConfirmReset(false)
    expect(state().confirmReset()).toBe(false)
    expect(resetDetectionStats).not.toHaveBeenCalled()
  })

  it('readOnly gates request/confirm/reset in the factory; reads stay open', async () => {
    const getDetectionStats = vi.fn(async () => FULL)
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const confirm = vi.fn(ACCEPT)
    const { state } = mountStats({ getDetectionStats, resetDetectionStats, confirm }, true)
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))

    state().requestReset()
    expect(state().confirmReset()).toBe(false)
    expect(await state().confirmResetStats()).toBe(false)
    expect(await state().reset()).toBe(false)
    expect(confirm).not.toHaveBeenCalled()
    expect(resetDetectionStats).not.toHaveBeenCalled()

    await state().refresh()
    expect(getDetectionStats.mock.calls.length).toBeGreaterThan(1)
  })

  it('the verdict is read live: a session that becomes writable may reset', async () => {
    const resetDetectionStats = vi.fn(async () => ({ success: true }))
    const { state, setReadOnly } = mountStats({
      getDetectionStats: vi.fn(async () => FULL),
      resetDetectionStats,
    }, true)
    await vi.waitFor(() => expect(state().stats()).toEqual(FULL))
    state().requestReset()
    expect(state().confirmReset()).toBe(false)

    setReadOnly(false)
    state().requestReset()
    expect(state().confirmReset()).toBe(true)
    expect(await state().confirmResetStats()).toBe(true)
    expect(resetDetectionStats).toHaveBeenCalledTimes(1)
  })
})
