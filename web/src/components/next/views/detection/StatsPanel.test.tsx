// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import { en } from '../../../../i18n/en'
import { getDetectionStats, resetDetectionStats } from '../../../../api/client'
import type { DetectionStats } from '../../../../types'
import { InspectorSectionContext } from '../../ui/SettingItem'
import StatsPanel from './StatsPanel'

vi.mock('../../../../api/client', () => ({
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
 * The next skin of the detection statistics: the lifetime total with its
 * reset verb behind the kit ConfirmDialog, hidden for a viewer session —
 * whether the verdict arrives from the section context (the Live inspector)
 * or from the parent's prop (the detection view). The choreography itself is
 * pinned in hooks/useDetectionStats.test.
 */

const resetButton = () => screen.queryByRole('button', { name: en['stats.reset'] }) as HTMLButtonElement | null
const dialog = () => screen.queryByRole('alertdialog')

function mount(options: { contextReadOnly?: boolean; propReadOnly?: boolean } = {}) {
  return render(() => (
    <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: () => options.contextReadOnly === true }}>
      <StatsPanel readOnly={options.propReadOnly === undefined ? undefined : () => options.propReadOnly === true} />
    </InspectorSectionContext.Provider>
  ))
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('StatsPanel — the lifetime count and its reset (issue #42)', () => {
  it('reads the lifetime total beside the windows, with the reset verb', async () => {
    readStats.mockResolvedValue(FULL)
    mount()

    await waitFor(() => expect(resetButton()).not.toBeNull())
    expect(screen.getByText(en['stats.sinceReset'])).toBeTruthy()
    expect(screen.getByText('250 events')).toBeTruthy()
    expect(resetButton()!.disabled).toBe(false)
    expect(readStats).toHaveBeenCalledTimes(1)
    expect(dialog()).toBeNull()
  })

  it('the verb opens the kit dialog; confirming resets and reads the zeros back', async () => {
    readStats.mockResolvedValueOnce(FULL).mockResolvedValue(ZERO)
    resetStats.mockResolvedValue({ success: true })
    mount()
    await waitFor(() => expect(resetButton()).not.toBeNull())

    fireEvent.click(resetButton()!)

    await waitFor(() => expect(dialog()).not.toBeNull())
    expect(dialog()!.textContent).toContain(en['stats.resetConfirm'])
    expect(resetStats).not.toHaveBeenCalled()

    fireEvent.click(withinDialog(en['common.confirm']))

    await waitFor(() => expect(resetStats).toHaveBeenCalledTimes(1))
    await waitFor(() => expect(screen.getByText('0 events')).toBeTruthy())
    expect(readStats).toHaveBeenCalledTimes(2)
    await waitFor(() => expect(dialog()).toBeNull())
    await waitFor(() => expect(resetButton()!.disabled).toBe(true))
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('cancelling the dialog resets nothing', async () => {
    readStats.mockResolvedValue(FULL)
    resetStats.mockResolvedValue({ success: true })
    mount()
    await waitFor(() => expect(resetButton()).not.toBeNull())

    fireEvent.click(resetButton()!)
    await waitFor(() => expect(dialog()).not.toBeNull())
    fireEvent.click(withinDialog(en['common.cancel']))

    await waitFor(() => expect(dialog()).toBeNull())
    expect(resetStats).not.toHaveBeenCalled()
    expect(readStats).toHaveBeenCalledTimes(1)
    expect(screen.getByText('250 events')).toBeTruthy()
  })

  it('a refused reset closes the dialog and says why beside the count, which it keeps', async () => {
    readStats.mockResolvedValue(FULL)
    resetStats.mockRejectedValue(new Error('Admin access required'))
    mount()
    await waitFor(() => expect(resetButton()).not.toBeNull())

    fireEvent.click(resetButton()!)
    await waitFor(() => expect(dialog()).not.toBeNull())
    fireEvent.click(withinDialog(en['common.confirm']))

    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('Admin access required'))
    await waitFor(() => expect(dialog()).toBeNull())
    expect(screen.getByText('250 events')).toBeTruthy()
    expect(resetButton()!.disabled).toBe(false)
  })

  it('the section context alone hides the verb for a viewer (the Live inspector)', async () => {
    readStats.mockResolvedValue(FULL)
    mount({ contextReadOnly: true })

    await waitFor(() => expect(screen.getByText('250 events')).toBeTruthy())
    expect(resetButton()).toBeNull()
  })

  it("the parent's prop alone hides the verb for a viewer (the detection view)", async () => {
    readStats.mockResolvedValue(FULL)
    mount({ propReadOnly: true })

    await waitFor(() => expect(screen.getByText('250 events')).toBeTruthy())
    expect(resetButton()).toBeNull()
  })

  it("a failed load says why under the 'unavailable' note", async () => {
    readStats.mockRejectedValue(new Error('stats unreadable'))
    mount()

    await waitFor(() => expect(screen.getByRole('alert').textContent).toBe('stats unreadable'))
    expect(screen.getByText(en['stats.unavailable'])).toBeTruthy()
    expect(resetButton()).toBeNull()
  })
})

function withinDialog(name: string): HTMLButtonElement {
  const found = Array.from(dialog()!.querySelectorAll('button')).find((b) => b.textContent?.trim() === name)
  if (!found) throw new Error(`no "${name}" button in the dialog`)
  return found
}
