// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import detectionStatsFixture from '../../../../../contract/detection-stats.json'
import type { DetectionStats, MotionCounters } from '../../../../types'
import { en } from '../../../../i18n/en'
/** String-keyed view of the catalog for the dynamic-key lookups below. */
const enTable: Readonly<Record<string, string>> = en
import { formatDateTime } from '../../../../lib/i18n'
import { getDetectionStats } from '../../../../api/client'
import MotionDiagnostics from './MotionDiagnostics'

// The Security form's motion diagnostics, in jsdom: what the gate's counters
// say and in which tone, and what a read that fails does. The rules
// themselves are motionSuggestion's (lib/motionSuggestion.test.ts); this
// file is their wording and wiring. The record of suppressed episodes is
// SuppressedPanel's now (SuppressedPanel.test.tsx). The API client is the
// only module mocked, and only on its one diagnostics read.

vi.mock('../../../../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../../../api/client')>()),
  getDetectionStats: vi.fn(),
}))

const readStats = vi.mocked(getDetectionStats)

/** The poll's interval: one tick reads the counters again. */
const POLL_MS = 60_000

const counters = (patch: Partial<MotionCounters> = {}): MotionCounters => ({
  ...detectionStatsFixture.motion!,
  ...patch,
})

const stats = (motion: MotionCounters): DetectionStats => ({ ...detectionStatsFixture, motion }) as DetectionStats

/** An en string with its placeholders filled, the way t() fills them. */
const text = (key: string, params: Record<string, string | number> = {}): string =>
  Object.entries(params).reduce((out, [name, value]) => out.replace(`{${name}}`, String(value)), enTable[key])

const time = (timestampMs: number): string =>
  formatDateTime(timestampMs, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' })

function mount() {
  render(() => <MotionDiagnostics />)
}

/** Let the microtasks of an answered read run. */
const settle = () => vi.advanceTimersByTimeAsync(0)

/** One poll interval, and what it lets loose. */
const nextPoll = () => vi.advanceTimersByTimeAsync(POLL_MS)

const root = () => document.querySelector<HTMLElement>('.nx-motion-diag')!
/** The block's own banners, in the order they stand. */
const banners = () => [...root().querySelectorAll<HTMLElement>(':scope > .nx-banner')]
const bannerTexts = () => banners().map((banner) => banner.textContent)
/** Each counter as [reading, caption], in the order they stand. */
const tally = () =>
  [...root().querySelectorAll<HTMLElement>('.nx-diag-counter')].map((counter) => [
    counter.querySelector('.nx-diag-count')!.textContent,
    counter.querySelector('.nx-diag-label')!.textContent,
  ])

let hidden: PropertyDescriptor | undefined

beforeEach(() => {
  vi.useFakeTimers()
  // The poll skips its tick while the tab is hidden; the tab is open here.
  hidden = Object.getOwnPropertyDescriptor(document, 'hidden')
  Object.defineProperty(document, 'hidden', { value: false, configurable: true })
  readStats.mockReset().mockImplementation(async () => stats(counters()))
})

afterEach(() => {
  cleanup()
  vi.useRealTimers()
  if (hidden) Object.defineProperty(document, 'hidden', hidden)
  hidden = undefined
})

describe('MotionDiagnostics — what the counters say', () => {
  it('says the worst first — a missing verdict in amber, then the suppressions in cool — over the six readings', async () => {
    mount()
    await settle()

    expect(readStats).toHaveBeenCalledTimes(1)
    const [missing, kept] = banners()
    expect(missing.classList.contains('nx-banner-warning')).toBe(true)
    expect(missing.getAttribute('role')).toBe('note')
    expect(missing.textContent).toBe(text('security.suggest.noVerdict', { episodes: text('security.suggest.episode_one', { count: 1 }) }))
    expect(kept.classList.contains('nx-banner-info')).toBe(true)
    expect(kept.textContent).toBe(text('security.suggest.suppressed', { episodes: text('security.suggest.episode_other', { count: 5 }) }))

    expect(tally()).toEqual([
      ['14', en['security.suggest.countEpisodes']],
      ['6', en['security.suggest.countPassed']],
      ['5', en['security.suggest.countSuppressed']],
      ['1', en['security.suggest.countNoVerdict']],
      ['4', en['security.suggest.countSessions']],
      ['2', en['security.suggest.countRebaselines']],
    ])
    // The counters run from the app process's start, which may be another day.
    expect(root().querySelector('.nx-diag-since')!.textContent)
      .toBe(text('security.suggest.since', { time: time(detectionStatsFixture.motion!.sinceMs) }))
    // The record of suppressed episodes is not this panel's any more.
    expect(root().querySelector('.nx-log-row')).toBeNull()
  })

  it('calls the gate healthy only when it let episodes through and kept nothing back', async () => {
    readStats.mockResolvedValue(stats(counters({ gateSuppressed: 0, gateNoVerdict: 0 })))
    mount()
    await settle()
    const [healthy] = banners()
    expect(healthy.classList.contains('nx-banner-neutral')).toBe(true)
    expect(healthy.textContent).toBe(text('security.suggest.healthy', { episodes: text('security.suggest.episode_other', { count: 6 }) }))
  })

  it('says only that nothing was judged before the gate has ruled', async () => {
    readStats.mockResolvedValue(stats(counters({ gatePassed: 0, gateSuppressed: 0, gateNoVerdict: 0 })))
    mount()
    await settle()
    expect(bannerTexts()).toEqual([en['security.suggest.quiet']])
    expect(banners()[0].classList.contains('nx-banner-neutral')).toBe(true)
  })

  it('shows no counters where the device keeps none', async () => {
    readStats.mockResolvedValue({ ...detectionStatsFixture, motion: undefined } as unknown as DetectionStats)
    mount()
    await settle()
    expect(tally()).toEqual([])
    expect(root().querySelector('.nx-diag-since')).toBeNull()
  })
})

describe('MotionDiagnostics — a read that fails', () => {
  it('says the diagnostics could not be read, and reads again on the next poll', async () => {
    readStats.mockRejectedValueOnce(new Error('wire'))
    mount()
    await settle()

    const [notice] = banners()
    expect(notice.getAttribute('role')).toBe('alert')
    expect(notice.textContent).toBe(en['security.suggest.unavailable'])
    expect(tally()).toEqual([])

    await nextPoll()
    await settle()
    expect(bannerTexts()).toEqual([
      text('security.suggest.noVerdict', { episodes: text('security.suggest.episode_one', { count: 1 }) }),
      text('security.suggest.suppressed', { episodes: text('security.suggest.episode_other', { count: 5 }) }),
    ])
    expect(tally()).toHaveLength(6)
  })

  it('leaves the last good reading standing under the notice', async () => {
    mount()
    await settle()
    readStats.mockRejectedValueOnce(new Error('wire'))
    await nextPoll()
    await settle()

    expect(bannerTexts()[0]).toBe(en['security.suggest.unavailable'])
    expect(tally()[0][0]).toBe('14')
  })
})
