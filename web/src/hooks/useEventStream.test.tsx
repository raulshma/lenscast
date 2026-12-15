// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import type { DetectionEvent, DetectionEventsResponse } from '../types'
import { useEventStream, type EventStream } from './useEventStream'
import * as api from '../api/client'

/**
 * The journal hook's wiring against a fake EventSource and a mocked api
 * client: first-page fetch, SSE upsert/deleted/cleared application,
 * cursor load-older, ack/delete verbs, filter persistence + refetch, and
 * the SSE-error polling degrade. The pure frame/filter math stays pinned
 * in eventStreamCore.test.ts.
 */

vi.mock('../api/client', () => ({
  getDetectionEvents: vi.fn(),
  clearDetectionEvents: vi.fn(),
  ackDetectionEvents: vi.fn(),
  ackDetectionEventsByFilter: vi.fn(),
  deleteDetectionEvents: vi.fn(),
}))

class FakeEventSource {
  onopen: ((ev: Event) => void) | null = null
  onmessage: ((ev: MessageEvent) => void) | null = null
  onerror: ((ev: Event) => void) | null = null
  listeners = new Map<string, Array<(ev: unknown) => void>>()
  closed = false
  addEventListener(type: string, cb: (ev: unknown) => void): void {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), cb])
  }
  close(): void { this.closed = true }
  open(): void { this.onopen?.(new Event('open')) }
  fail(): void { this.onerror?.(new Event('error')) }
  message(text: string): void { this.onmessage?.({ data: text } as MessageEvent) }
  named(type: string, payload: unknown): void {
    for (const cb of this.listeners.get(type) ?? []) cb({ data: JSON.stringify(payload) })
  }
}

let sources: FakeEventSource[]

function ev(id: string, timestampMs: number, patch: Partial<DetectionEvent> = {}): DetectionEvent {
  return { id, type: 'motion', source: 'lenscast', timestampMs, dispatchedActions: [], zones: [], ...patch }
}

function page(events: DetectionEvent[], total: number, unread: number, nextBeforeId: string | null = null): DetectionEventsResponse {
  return { events, total, unread, nextBeforeId } as DetectionEventsResponse
}

function mountStream() {
  let stream!: EventStream
  const view = render(() => {
    stream = useEventStream()
    return <div data-testid="journal" />
  })
  return { stream: () => stream, view }
}

beforeEach(() => {
  sources = []
  vi.stubGlobal('EventSource', class extends FakeEventSource {
    constructor() { super(); sources.push(this) }
  })
  localStorage.clear()
  vi.mocked(api.getDetectionEvents).mockResolvedValue(page([], 0, 0))
  vi.mocked(api.clearDetectionEvents).mockResolvedValue({ success: true })
  vi.mocked(api.ackDetectionEvents).mockResolvedValue({ success: true, deletedIds: [], updatedCount: 1 })
  vi.mocked(api.ackDetectionEventsByFilter).mockResolvedValue({ success: true, deletedIds: [], updatedCount: 0 })
  vi.mocked(api.deleteDetectionEvents).mockResolvedValue({ success: true, deletedIds: [], updatedCount: 0 })
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.mocked(api.getDetectionEvents).mockReset()
})

describe('useEventStream pages + live frames', () => {
  it('fetches the first page on mount and exposes total/unread/cursor', async () => {
    vi.mocked(api.getDetectionEvents).mockResolvedValue(page([ev('a', 300), ev('b', 200)], 5, 2, 'b'))
    const { stream } = mountStream()

    await vi.waitFor(() => expect(stream().events().map((e) => e.id)).toEqual(['a', 'b']))
    expect(stream().total()).toBe(5)
    expect(stream().unread()).toBe(2)
    expect(stream().hasMore()).toBe(true)
    expect(stream().loading()).toBe(false)
  })

  it('merges SSE upserts, applies named deleted/cleared frames', async () => {
    vi.mocked(api.getDetectionEvents).mockResolvedValue(page([ev('a', 300)], 1, 1))
    const { stream } = mountStream()
    await vi.waitFor(() => expect(stream().events()).toHaveLength(1))
    const source = sources[0]
    source.open()
    expect(stream().mode()).toBe('live')

    source.message(JSON.stringify(ev('b', 400)))
    expect(stream().events().map((e) => e.id)).toEqual(['b', 'a'])
    expect(stream().unread()).toBe(2)

    source.named('deleted', { ids: ['b'] })
    expect(stream().events().map((e) => e.id)).toEqual(['a'])
    expect(stream().unread()).toBe(1)

    source.named('cleared', {})
    expect(stream().events()).toEqual([])
    expect(stream().total()).toBe(0)
    expect(stream().unread()).toBe(0)
  })

  it('loadOlder fetches the cursor page and merges it', async () => {
    vi.mocked(api.getDetectionEvents)
      .mockResolvedValueOnce(page([ev('a', 300), ev('b', 200)], 3, 0, 'b'))
      .mockResolvedValueOnce(page([ev('c', 100)], 3, 0))
    const { stream } = mountStream()
    await vi.waitFor(() => expect(stream().hasMore()).toBe(true))

    await stream().loadOlder()

    expect(api.getDetectionEvents).toHaveBeenLastCalledWith(
      50, undefined, undefined, expect.objectContaining({ beforeId: 'b' }),
    )
    expect(stream().events().map((e) => e.id)).toEqual(['a', 'b', 'c'])
    expect(stream().hasMore()).toBe(false)
  })

  it('an SSE error degrades to polling mode', async () => {
    vi.mocked(api.getDetectionEvents).mockResolvedValue(page([ev('a', 300)], 1, 1))
    const { stream } = mountStream()
    await vi.waitFor(() => expect(stream().events()).toHaveLength(1))

    sources[0].fail()
    expect(stream().mode()).toBe('polling')
    // startPolling fired an immediate poll.
    await vi.waitFor(() => expect(vi.mocked(api.getDetectionEvents).mock.calls.length).toBeGreaterThan(1))
  })
})

describe('useEventStream triage verbs', () => {
  it('ack stamps locally and moves the unread count; failure surfaces error', async () => {
    vi.mocked(api.getDetectionEvents).mockResolvedValue(page([ev('a', 300), ev('b', 200)], 2, 2))
    const { stream } = mountStream()
    await vi.waitFor(() => expect(stream().unread()).toBe(2))

    expect(await stream().ack(['a'], true)).toBe(true)
    expect(api.ackDetectionEvents).toHaveBeenCalledWith(['a'], true)
    expect(stream().events().find((e) => e.id === 'a')!.acknowledgedAtMs).toBeGreaterThan(0)
    expect(stream().unread()).toBe(1)

    vi.mocked(api.ackDetectionEvents).mockRejectedValueOnce(new Error('read-only'))
    expect(await stream().ack(['b'], true)).toBe(false)
    expect(stream().error()).toBe('read-only')
    expect(stream().events().find((e) => e.id === 'b')!.acknowledgedAtMs).toBeUndefined()
  })

  it('deleteEvents removes rows and totals; clear empties only on success', async () => {
    vi.mocked(api.getDetectionEvents).mockResolvedValue(page([ev('a', 300), ev('b', 200)], 2, 1))
    vi.mocked(api.deleteDetectionEvents).mockResolvedValue({ success: true, deletedIds: ['a'], updatedCount: 0 })
    const { stream } = mountStream()
    await vi.waitFor(() => expect(stream().events()).toHaveLength(2))

    expect(await stream().deleteEvents(['a'])).toBe(true)
    expect(stream().events().map((e) => e.id)).toEqual(['b'])
    expect(stream().total()).toBe(1)

    vi.mocked(api.clearDetectionEvents).mockRejectedValueOnce(new Error('locked'))
    expect(await stream().clear()).toBe(false)
    expect(stream().events()).toHaveLength(1)

    expect(await stream().clear()).toBe(true)
    expect(stream().events()).toEqual([])
    expect(stream().total()).toBe(0)
  })
})

describe('useEventStream filters', () => {
  it('setFilters persists and refetches with server-side facets', async () => {
    vi.mocked(api.getDetectionEvents).mockResolvedValue(page([], 0, 0))
    const { stream } = mountStream()
    await vi.waitFor(() => expect(stream().loading()).toBe(false))
    const callsBefore = vi.mocked(api.getDetectionEvents).mock.calls.length

    stream().setFilters({ zones: ['Door'], readState: 'unread', q: 'person' })

    await vi.waitFor(() => expect(vi.mocked(api.getDetectionEvents).mock.calls.length).toBeGreaterThan(callsBefore))
    const lastParams = vi.mocked(api.getDetectionEvents).mock.calls.at(-1)?.[3]
    expect(lastParams).toEqual(expect.objectContaining({ zone: ['Door'], acknowledged: false, q: 'person' }))
    expect(JSON.parse(localStorage.getItem('lenscast.eventFilters.v1')!)).toMatchObject({ zones: ['Door'] })
  })

  it('a filter refetch keeps the previous page on screen until the new one lands, then replaces it', async () => {
    vi.mocked(api.getDetectionEvents).mockResolvedValue(page([ev('a', 300)], 1, 1))
    const { stream } = mountStream()
    await vi.waitFor(() => expect(stream().events().map((e) => e.id)).toEqual(['a']))
    expect(stream().total()).toBe(1)

    let land!: (result: DetectionEventsResponse) => void
    vi.mocked(api.getDetectionEvents).mockImplementationOnce(
      () => new Promise<DetectionEventsResponse>((resolve) => { land = resolve }),
    )
    stream().setFilters({ q: 'person' })

    // While the refetch is in flight the previous page stays put — the
    // skins' filter bar, footer and rows key off events/total, so wiping
    // them up front blanked the whole journal into its loading state.
    await vi.waitFor(() => expect(stream().loading()).toBe(true))
    await vi.waitFor(() => expect(land).toBeTypeOf('function'))
    expect(stream().events().map((e) => e.id)).toEqual(['a'])
    expect(stream().total()).toBe(1)

    land(page([ev('c', 200), ev('d', 100)], 7, 0))
    await vi.waitFor(() => expect(stream().loading()).toBe(false))
    // Replaced, not merged: the old filter's rows do not linger.
    expect(stream().events().map((e) => e.id)).toEqual(['c', 'd'])
    expect(stream().total()).toBe(7)
  })
})
