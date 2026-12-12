// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import { en } from '../i18n/en'
import { getDetectionStats, resetDetectionStats } from '../api/client'
import type { DetectionStats } from '../types'
import DetectionStatsCard from './DetectionStatsCard'

vi.mock('../api/client', () => ({
  getDetectionStats: vi.fn(),
  resetDetectionStats: vi.fn(),
}))

const readStats = vi.mocked(getDetectionStats)
const resetStats = vi.mocked(resetDetectionStats)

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

/**
 * The classic skin of the detection statistics: the lifetime total with its
 * reset verb (the native confirm), hidden for a viewer session. The
 * choreography itself is pinned in hooks/useDetectionStats.test.
 */

const resetButton = () => screen.queryByRole('button', { name: en['stats.reset'] }) as HTMLButtonElement | null
// The per-type rows carry the same "N events" text (zero-filled), so the
// lifetime count is addressed by its own label.
const lifetimeCount = () => screen.getByText(en['stats.sinceReset']).nextElementSibling as HTMLElement

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('DetectionStatsCard — the lifetime count and its reset (issue #42)', () => {
  it('reads the lifetime total beside the windows, with the reset verb', async () => {
    readStats.mockResolvedValue(FULL)
    render(() => <DetectionStatsCard />)

    await waitFor(() => expect(resetButton()).not.toBeNull())
    expect(lifetimeCount().textContent).toBe('250 events')
    expect(resetButton()!.disabled).toBe(false)
    // Once per mount: the counts are the device's, not the feed's.
    expect(readStats).toHaveBeenCalledTimes(1)
  })

  it('a confirmed reset zeroes the counts the card reads back, then rests the verb', async () => {
    readStats.mockResolvedValueOnce(FULL).mockResolvedValue(ZERO)
    resetStats.mockResolvedValue({ success: true })
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    render(() => <DetectionStatsCard />)
    await waitFor(() => expect(resetButton()).not.toBeNull())

    fireEvent.click(resetButton()!)

    await waitFor(() => expect(resetStats).toHaveBeenCalledTimes(1))
    await waitFor(() => expect(lifetimeCount().textContent).toBe('0 events'))
    expect(readStats).toHaveBeenCalledTimes(2)
    await waitFor(() => expect(resetButton()!.disabled).toBe(true))
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('a declined confirm resets nothing', async () => {
    const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(false)
    readStats.mockResolvedValue(FULL)
    resetStats.mockResolvedValue({ success: true })
    render(() => <DetectionStatsCard />)
    await waitFor(() => expect(resetButton()).not.toBeNull())

    fireEvent.click(resetButton()!)

    expect(confirmSpy).toHaveBeenCalledWith(en['stats.resetConfirm'])
    expect(resetStats).not.toHaveBeenCalled()
    expect(readStats).toHaveBeenCalledTimes(1)
    expect(lifetimeCount().textContent).toBe('250 events')
  })

  it('hides the reset verb from a viewer session but keeps the count', async () => {
    readStats.mockResolvedValue(FULL)
    render(() => <DetectionStatsCard readOnly={() => true} />)

    await waitFor(() => expect(lifetimeCount().textContent).toBe('250 events'))
    expect(resetButton()).toBeNull()
  })

  it('a failed reset says why beside the count, which it keeps', async () => {
    readStats.mockResolvedValue(FULL)
    resetStats.mockRejectedValue(new Error('Admin access required'))
    vi.spyOn(window, 'confirm').mockReturnValue(true)
    render(() => <DetectionStatsCard />)
    await waitFor(() => expect(resetButton()).not.toBeNull())

    fireEvent.click(resetButton()!)

    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('Admin access required'))
    expect(lifetimeCount().textContent).toBe('250 events')
    expect(resetButton()!.disabled).toBe(false)
  })

  it("a failed load says why instead of the generic 'unavailable'", async () => {
    readStats.mockRejectedValue(new Error('stats unreadable'))
    render(() => <DetectionStatsCard />)

    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('stats unreadable'))
    expect(screen.queryByText(en['stats.unavailable'])).toBeNull()
    expect(resetButton()).toBeNull()
  })

  it('a zeroed statistics keeps the verb visible but at rest', async () => {
    readStats.mockResolvedValue(ZERO)
    render(() => <DetectionStatsCard />)

    await waitFor(() => expect(resetButton()).not.toBeNull())
    expect(resetButton()!.disabled).toBe(true)
  })
})
