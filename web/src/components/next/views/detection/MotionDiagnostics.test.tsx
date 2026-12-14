// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import detectionStatsFixture from '../../../../../contract/detection-stats.json'
import suppressedEpisodesFixture from '../../../../../contract/suppressed-episodes.json'
import suppressedSnapshotFixture from '../../../../../contract/suppressed-snapshot.json'
import type {
  DetectionStats,
  MotionCounters,
  SuppressedEpisode,
  SuppressedEpisodesResponse,
  SuppressedSnapshotResponse,
} from '../../../../types'
import type { MlGate } from '../../../../lib/motionSuggestion'
import { en } from '../../../../i18n/en'
/** String-keyed view of the catalog for the dynamic-key lookups below. */
const enTable: Readonly<Record<string, string>> = en
import { formatDateTime } from '../../../../lib/i18n'
import {
  clearSuppressedEpisodes,
  getDetectionStats,
  getSuppressedEpisodes,
  getSuppressedSnapshot,
} from '../../../../api/client'
import { InspectorSectionContext } from '../../ui/SettingItem'
import MotionDiagnostics from './MotionDiagnostics'

// The Security form's motion diagnostics, in jsdom: what the gate's counters
// say and in which tone, how each recorded suppression is read against the
// form's settings, the snapshots, the clear behind its confirmation, and
// what a read that fails does. The rules themselves are motionSuggestion's
// (lib/motionSuggestion.test.ts); this file is their wording and wiring.
// The API client is the only module mocked, and only on its four
// diagnostics reads.

vi.mock('../../../../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../../../api/client')>()),
  getDetectionStats: vi.fn(),
  getSuppressedEpisodes: vi.fn(),
  getSuppressedSnapshot: vi.fn(),
  clearSuppressedEpisodes: vi.fn(),
}))

const readStats = vi.mocked(getDetectionStats)
const readRecord = vi.mocked(getSuppressedEpisodes)
const readSnapshot = vi.mocked(getSuppressedSnapshot)
const clearRecord = vi.mocked(clearSuppressedEpisodes)

/** The poll's interval: one tick reads the counters and the record again. */
const POLL_MS = 60_000

/** The fixture's two entries: a cat under the floor on the porch, and a frame with nothing recognised. */
const [CAT, BLANK] = suppressedEpisodesFixture.entries as SuppressedEpisode[]
const CAT_ID = CAT.id
const BLANK_ID = BLANK.id

const gate = (patch: Partial<MlGate> = {}): MlGate => ({
  minScorePercent: 60,
  classes: { person: true, pets: true, vehicles: true },
  ...patch,
})

const counters = (patch: Partial<MotionCounters> = {}): MotionCounters => ({
  ...detectionStatsFixture.motion!,
  ...patch,
})

const stats = (motion: MotionCounters): DetectionStats => ({ ...detectionStatsFixture, motion }) as DetectionStats

const record = (entries: SuppressedEpisode[], cap = 50): SuppressedEpisodesResponse => ({ entries, cap })

/** `count` entries after the fixture's cat, each its own row. */
const many = (count: number): SuppressedEpisode[] =>
  Array.from({ length: count }, (_, index) => ({ ...CAT, id: `entry-${index}` }))

/** An en string with its placeholders filled, the way t() fills them. */
const text = (key: string, params: Record<string, string | number> = {}): string =>
  Object.entries(params).reduce((out, [name, value]) => out.replace(`{${name}}`, String(value)), enTable[key])

const time = (timestampMs: number): string =>
  formatDateTime(timestampMs, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' })

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((res) => { resolve = res })
  return { promise, resolve }
}

function mount(opts: { gate?: MlGate; readOnly?: boolean } = {}) {
  const [settings, setSettings] = createSignal<MlGate>(opts.gate ?? gate())
  render(() => (
    <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: () => opts.readOnly === true }}>
      <MotionDiagnostics gate={settings} />
    </InspectorSectionContext.Provider>
  ))
  return { setSettings }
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
const rows = () => [...root().querySelectorAll<HTMLElement>('.nx-log-row')]
const whyLines = () => rows().map((row) => row.querySelector('.nx-diag-why')!.textContent)
const buttonNamed = (name: string) =>
  [...root().querySelectorAll<HTMLButtonElement>('button')].find((button) => button.textContent === name)!
const clearButton = () => buttonNamed(en['security.diag.clear'])
const dialog = () => document.querySelector<HTMLElement>('[role="alertdialog"]')
const confirmButton = () => dialog()!.querySelector<HTMLButtonElement>('.nx-btn-danger')!

let hidden: PropertyDescriptor | undefined

beforeEach(() => {
  vi.useFakeTimers()
  // The poll skips its tick while the tab is hidden; the tab is open here.
  hidden = Object.getOwnPropertyDescriptor(document, 'hidden')
  Object.defineProperty(document, 'hidden', { value: false, configurable: true })
  readStats.mockReset().mockImplementation(async () => stats(counters()))
  // A fresh object per read, as the wire gives: the panel re-reads the
  // record's rows on every poll, never on the sameness of the answer.
  readRecord.mockReset().mockImplementation(async () => record([CAT, BLANK]))
  readSnapshot.mockReset().mockImplementation(async (id) => ({
    snapshotJpegBase64: id === CAT_ID ? suppressedSnapshotFixture.snapshotJpegBase64 ?? null : null,
  }))
  clearRecord.mockReset().mockResolvedValue({ success: true })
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
    expect(readRecord).toHaveBeenCalledTimes(1)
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
    // The record still stands on its own.
    expect(rows()).toHaveLength(2)
  })
})

describe('MotionDiagnostics — the record', () => {
  it('reads each recorded episode against the settings as they stand, and again when they move', async () => {
    const { setSettings } = mount()
    await settle()

    expect(whyLines()).toEqual([
      text('security.diag.whyBelowFloor', { label: 'cat', pct: 44, floor: 60 }),
      en['security.diag.whyUnknown'],
    ])
    // The detector's reading rides the first row alone; the zone is a chip.
    expect(rows()[0].querySelector('.nx-diag-meta')!.textContent).toBe(text('security.diag.changed', { cells: 31, threshold: '13.5' }))
    expect(rows()[1].querySelector('.nx-diag-meta')).toBeNull()
    expect([...rows()[0].querySelectorAll('.nx-chip')].map((chip) => chip.textContent)).toEqual(['Porch'])
    expect(rows()[1].querySelector('.nx-chip')).toBeNull()
    expect(rows()[0].querySelector('.nx-log-time')!.textContent).toBe(time(CAT.timestampMs))

    // The floor drops: this one would alert now, and the row says so.
    setSettings(gate({ minScorePercent: 40 }))
    expect(whyLines()[0]).toBe(text('security.diag.whyPassesNow', { label: 'cat', pct: 44, floor: 40 }))

    // Pets switched off instead: a class that is switched off.
    setSettings(gate({ classes: { person: true, pets: false, vehicles: true } }))
    expect(whyLines()[0]).toBe(text('security.diag.whyClassOff', { label: 'cat', pct: 44 }))
  })

  it('gives each row its snapshot, and says so where the entry has none', async () => {
    mount()
    await settle()

    expect(readSnapshot).toHaveBeenCalledTimes(2)
    const [cat, blank] = rows()
    const picture = cat.querySelector<HTMLImageElement>('img.nx-log-thumb')!
    expect(picture.getAttribute('src')).toBe(`data:image/jpeg;base64,${suppressedSnapshotFixture.snapshotJpegBase64}`)
    expect(picture.alt).toBe(en['security.diag.snapshotAlt'])
    expect(cat.querySelector('.nx-diag-thumb-empty')).toBeNull()
    expect(blank.querySelector('img')).toBeNull()
    expect(blank.querySelector('.nx-diag-thumb-empty')!.textContent).toBe(en['security.diag.noSnapshot'])
  })

  it('holds a blank frame until the snapshot arrives', async () => {
    const held = deferred<SuppressedSnapshotResponse>()
    readSnapshot.mockImplementationOnce(() => held.promise)
    mount()
    await settle()

    const frame = () => rows()[0].querySelector('.nx-log-thumb')!
    // Blank, not "No snapshot": the read is still out.
    expect(frame().classList.contains('nx-log-thumb-empty')).toBe(true)
    expect(frame().classList.contains('nx-diag-thumb-empty')).toBe(false)

    held.resolve({ snapshotJpegBase64: 'later' })
    await settle()
    expect(rows()[0].querySelector('img')!.getAttribute('src')).toBe('data:image/jpeg;base64,later')
  })

  it('tries a snapshot again on the next poll when its read failed', async () => {
    readSnapshot.mockRejectedValueOnce(new Error('wire'))
    mount()
    await settle()
    // Not "No snapshot" — the read failed; the picture may still be there.
    expect(rows()[0].querySelector('.nx-diag-thumb-empty')).toBeNull()

    await nextPoll()
    await settle()
    expect(readSnapshot.mock.calls.filter(([id]) => id === CAT_ID)).toHaveLength(2)
    expect(rows()[0].querySelector('img')!.getAttribute('src')).toContain('base64,/9j/')
  })

  it('shows five rows and the rest on request, reading snapshots only for the rows on screen', async () => {
    readRecord.mockResolvedValue(record(many(8)))
    mount()
    await settle()
    expect(rows()).toHaveLength(5)
    expect(readSnapshot).toHaveBeenCalledTimes(5)
    expect(root().textContent).toContain(text('security.diag.desc', { cap: 50 }))

    fireEvent.click(buttonNamed(text('security.diag.showAll', { count: 8 })))
    expect(rows()).toHaveLength(8)
    await settle()
    expect(readSnapshot).toHaveBeenCalledTimes(8)

    fireEvent.click(buttonNamed(en['security.diag.showFewer']))
    expect(rows()).toHaveLength(5)
  })

  it('offers no "Show All" while the record fits on one screen', async () => {
    readRecord.mockResolvedValue(record(many(5)))
    mount()
    await settle()
    expect(rows()).toHaveLength(5)
    expect(root().querySelectorAll('button')).toHaveLength(1)
  })
})

describe('MotionDiagnostics — clearing the record', () => {
  it('clears behind a confirmation, and leaves the counters as they are', async () => {
    mount()
    await settle()
    expect(clearButton().disabled).toBe(false)

    fireEvent.click(clearButton())
    expect(dialog()!.getAttribute('aria-label')).toBe(en['security.diag.clearTitle'])
    expect(dialog()!.querySelector('.nx-confirm-message')!.textContent)
      .toBe(text('security.diag.clearMessage', { count: text('security.diag.entry_other', { count: 2 }) }))

    // Cancel leaves everything as it was.
    fireEvent.click(dialog()!.querySelector<HTMLButtonElement>('.nx-btn-secondary')!)
    expect(clearRecord).not.toHaveBeenCalled()
    expect(dialog()).toBeNull()
    expect(rows()).toHaveLength(2)

    // Confirm: the record is cleared and read back — the counters did not move.
    readRecord.mockResolvedValueOnce(record([]))
    fireEvent.click(clearButton())
    fireEvent.click(confirmButton())
    await settle()
    expect(clearRecord).toHaveBeenCalledTimes(1)
    expect(readRecord).toHaveBeenCalledTimes(2)
    expect(rows()).toHaveLength(0)
    expect(root().textContent).toContain(en['security.diag.empty'])
    expect(tally()[0]).toEqual(['14', en['security.suggest.countEpisodes']])
    expect(dialog()).toBeNull()
    // With nothing on record, the verb stands down.
    expect(clearButton().disabled).toBe(true)
  })

  it('keeps the record and says so when the clear fails', async () => {
    clearRecord.mockRejectedValue(new Error('wire'))
    mount()
    await settle()

    fireEvent.click(clearButton())
    fireEvent.click(confirmButton())
    await settle()

    expect(rows()).toHaveLength(2)
    const notice = root().querySelector<HTMLElement>('.nx-banner-danger')!
    expect(notice.getAttribute('role')).toBe('alert')
    expect(notice.textContent).toBe(en['security.diag.clearFailed'])
    expect(dialog()).toBeNull()
  })

  it('lets no poll that was in flight across a clear refill the record', async () => {
    mount()
    await settle()
    // The next poll's read hangs, holding the record as it was before.
    const held = deferred<DetectionStats>()
    readStats.mockReturnValueOnce(held.promise)
    await nextPoll()
    expect(readStats).toHaveBeenCalledTimes(2)

    readRecord.mockResolvedValueOnce(record([]))
    fireEvent.click(clearButton())
    fireEvent.click(confirmButton())
    await settle()
    expect(rows()).toHaveLength(0)

    held.resolve(stats(counters()))
    await settle()
    expect(rows()).toHaveLength(0)
    expect(root().textContent).toContain(en['security.diag.empty'])
  })

  it('offers no clear to a read-only inspector', async () => {
    mount({ readOnly: true })
    await settle()
    expect(rows()).toHaveLength(2)
    expect(clearButton()).toBeUndefined()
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
    expect(rows()).toHaveLength(0)

    await nextPoll()
    await settle()
    expect(bannerTexts()).toEqual([
      text('security.suggest.noVerdict', { episodes: text('security.suggest.episode_one', { count: 1 }) }),
      text('security.suggest.suppressed', { episodes: text('security.suggest.episode_other', { count: 5 }) }),
    ])
    expect(tally()).toHaveLength(6)
    expect(rows()).toHaveLength(2)
  })

  it('leaves the last good reading standing under the notice', async () => {
    mount()
    await settle()
    readRecord.mockRejectedValueOnce(new Error('wire'))
    await nextPoll()
    await settle()

    expect(bannerTexts()[0]).toBe(en['security.suggest.unavailable'])
    expect(tally()[0][0]).toBe('14')
    expect(rows()).toHaveLength(2)
  })
})
