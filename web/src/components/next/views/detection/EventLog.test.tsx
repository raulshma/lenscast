// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal, type Accessor } from 'solid-js'
import type { DetectionEvent } from '../../../../types'
import { en } from '../../../../i18n/en'
import { InspectorSectionContext } from '../../ui/SettingItem'
import EventLog from './EventLog'

/**
 * The next journal's interactions over a stood-in stream: filter rows
 * driving the hook's persisted filter state, the detail drawer's
 * diagnostics + ack verb, select-mode bulk ack, and the confirmed
 * clear-all. The stream itself is pinned in hooks/useEventStream.test.tsx;
 * the rows' photo wiring stays in components/EventPhoto.test.tsx.
 */

interface HeldStream {
  events: Accessor<DetectionEvent[]>
  filters: Accessor<{
    type: 'all'; labels: string[]; zones: string[]; readState: 'all' | 'unread' | 'read'
    gateOutcome: string | null; hasClip: boolean; hasPhoto: boolean
    q: string; fromDay: string; toDay: string
  }>
  setFilters: ReturnType<typeof vi.fn>
  ack: ReturnType<typeof vi.fn>
  ackMatching: ReturnType<typeof vi.fn>
  deleteEvents: ReturnType<typeof vi.fn>
  clear: ReturnType<typeof vi.fn>
  loadOlder: ReturnType<typeof vi.fn>
  refresh: ReturnType<typeof vi.fn>
  loading: Accessor<boolean>
  unread: Accessor<number>
}

const held = vi.hoisted(() => ({ stream: null as unknown as HeldStream }))

vi.mock('../../../../hooks/useEventStream', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../../../hooks/useEventStream')>()
  return {
    ...actual,
    useEventStream: () => ({
      events: held.stream.events,
      mode: () => 'live' as const,
      total: () => held.stream.events().length,
      unread: held.stream.unread,
      hasMore: () => false,
      loading: held.stream.loading,
      loadingMore: () => false,
      error: () => '',
      filters: held.stream.filters,
      setFilters: held.stream.setFilters,
      refresh: held.stream.refresh,
      loadOlder: held.stream.loadOlder,
      clear: held.stream.clear,
      ack: held.stream.ack,
      ackMatching: held.stream.ackMatching,
      deleteEvents: held.stream.deleteEvents,
    }),
  }
})

const event = (patch: Partial<DetectionEvent> = {}): DetectionEvent => ({
  id: 'e1',
  type: 'motion',
  source: 'lenscast',
  timestampMs: Date.UTC(2026, 8, 8, 10, 15, 30),
  dispatchedActions: ['recording'],
  zones: ['Door'],
  labels: ['person'],
  labelScores: { person: 0.91 },
  value: 42.5,
  gateOutcome: 'passed',
  gateReason: 'first_frame',
  changedCells: 14,
  ...patch,
})

function mountLog(events: DetectionEvent[], loading = false) {
  const [stream, setStream] = createSignal(events)
  const [filterState, setFilterState] = createSignal({
    type: 'all' as const, labels: [] as string[], zones: [] as string[],
    readState: 'all' as const, gateOutcome: null as string | null,
    hasClip: false, hasPhoto: false, q: '', fromDay: '', toDay: '',
  })
  held.stream = {
    events: stream,
    filters: filterState,
    setFilters: vi.fn((patch: Partial<typeof filterState>) => setFilterState((prev) => ({ ...prev, ...patch }))),
    ack: vi.fn(async () => true),
    ackMatching: vi.fn(async () => true),
    deleteEvents: vi.fn(async () => true),
    clear: vi.fn(async () => true),
    loadOlder: vi.fn(async () => {}),
    refresh: vi.fn(async () => {}),
    loading: () => loading,
    unread: () => events.filter((e) => e.acknowledgedAtMs == null).length,
  }
  const view = render(() => (
    <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: () => false }}>
      <EventLog />
    </InspectorSectionContext.Provider>
  ))
  return { stream: held.stream, setStream, view }
}

beforeEach(() => {
  localStorage.clear()
})

afterEach(() => {
  cleanup()
})

describe('EventLog (next) interactions', () => {
  it('shows the loading state while the first page is in flight', () => {
    mountLog([], true)
    expect(screen.queryByText(en['events.loading'])).toBeTruthy()
  })

  it('a loading refetch with rows present keeps the rows, filter bar and footer (loading shows only in the empty slot)', async () => {
    mountLog([event()], true)
    expect(await screen.findByPlaceholderText(en['events.searchPlaceholder'])).toBeTruthy()
    expect(screen.queryByText(en['events.loading'])).toBeNull()
    expect(screen.getByText(en['events.showing'].replace('{shown}', '1').replace('{total}', '1'))).toBeTruthy()
  })

  it('keeps the filter bar and the showing footer at zero results (empty log)', async () => {
    mountLog([])
    // The filter bar is the only way out of a zero-match filter, so it and
    // the footer must survive total = 0; the empty text says the log itself
    // is empty when no filter is active.
    expect(await screen.findByPlaceholderText(en['events.searchPlaceholder'])).toBeTruthy()
    expect(screen.getByText(en['events.empty'])).toBeTruthy()
    expect(screen.getByText(en['events.showing'].replace('{shown}', '0').replace('{total}', '0'))).toBeTruthy()
  })

  it('filtering to zero matches keeps the filters, says no-match, and keeps the footer', async () => {
    const { stream, setStream } = mountLog([event()])
    const search = (await screen.findByPlaceholderText(en['events.searchPlaceholder'])) as HTMLInputElement

    fireEvent.input(search, { target: { value: 'nothing-matches-this' } })
    expect(stream.setFilters).toHaveBeenCalledWith({ q: 'nothing-matches-this' })
    setStream([])

    await vi.waitFor(() => expect(screen.queryByText(en['events.noMatch'])).toBeTruthy())
    expect((screen.getByPlaceholderText(en['events.searchPlaceholder']) as HTMLInputElement).value)
      .toBe('nothing-matches-this')
    expect(screen.getByText(en['events.showing'].replace('{shown}', '0').replace('{total}', '0'))).toBeTruthy()
  })

  it('label and zone chips drive the persisted filter state', async () => {
    const { stream } = mountLog([event()])
    const labelChip = await screen.findByRole('button', { name: 'person' })
    fireEvent.click(labelChip)
    expect(stream.setFilters).toHaveBeenCalledWith({ labels: ['person'] })

    const zoneChip = await screen.findByRole('button', { name: 'Door' })
    fireEvent.click(zoneChip)
    expect(stream.setFilters).toHaveBeenCalledWith({ zones: ['Door'] })
  })

  it('the detail drawer shows the diagnostics and acks the event', async () => {
    const { stream } = mountLog([event()])
    fireEvent.click(await screen.findByRole('button', { name: en['events.viewDetails'] }))

    expect(await screen.findByText(en['events.detailTitle'])).toBeTruthy()
    // The row chip and the drawer row both read the metric.
    expect(screen.getAllByText('42.5').length).toBeGreaterThanOrEqual(2)
    expect(screen.queryByText('first_frame')).toBeTruthy()
    expect(screen.queryByText(/person 0.91/)).toBeTruthy()

    fireEvent.click(screen.getByRole('button', { name: en['events.ack'] }))
    expect(stream.ack).toHaveBeenCalledWith(['e1'], true)
  })

  it('select mode bulk-acks the checked rows', async () => {
    const { stream } = mountLog([event(), event({ id: 'e2', timestampMs: Date.UTC(2026, 8, 8, 9, 0, 0) })])
    fireEvent.click(await screen.findByRole('button', { name: en['events.selectMode'] }))

    const boxes = document.querySelectorAll<HTMLInputElement>('input.nx-log-select')
    expect(boxes).toHaveLength(2)
    fireEvent.click(boxes[0])
    expect(screen.queryByText(en['events.selectedCount'].replace('{count}', '1'))).toBeTruthy()

    fireEvent.click(screen.getByRole('button', { name: en['events.ack'] }))
    expect(stream.ack).toHaveBeenCalledWith(['e1'], true)
  })

  it('clear-all asks first, then clears', async () => {
    const { stream } = mountLog([event()])
    fireEvent.click(await screen.findByRole('button', { name: en['events.clearAll'] }))
    expect(await screen.findByText(en['events.clearConfirm'])).toBeTruthy()
    expect(stream.clear).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: en['common.confirm'] }))
    expect(stream.clear).toHaveBeenCalledTimes(1)
  })
})
