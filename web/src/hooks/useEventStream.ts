import { createSignal, onCleanup, onMount } from 'solid-js'
import type { DetectionEvent, DetectionEventFilter } from '../types'
import {
  ackDetectionEvents,
  ackDetectionEventsByFilter,
  clearDetectionEvents,
  deleteDetectionEvents,
  getDetectionEvents,
  type DetectionEventsParams,
} from '../api/client'
import {
  createStreamFallback,
  mergeEvents,
  parseStreamFrame,
  removeEvents,
  type EventFilter,
} from './eventStreamCore'

const STREAM_PATH = '/api/detection/events/stream'
const POLL_INTERVAL_MS = 10_000
const SSE_RETRY_MS = 60_000
const MAX_EVENTS = 200
const PAGE_SIZE = 50
const FILTER_STORAGE_KEY = 'lenscast.eventFilters.v1'
const FILTER_REFETCH_DEBOUNCE_MS = 250

export type EventStreamMode = 'connecting' | 'live' | 'polling'

/** The journal's persisted filter state (localStorage-backed, see [useEventStream]). */
export interface EventFeedFilters {
  type: EventFilter['type']
  order: 'newest' | 'oldest'
  labels: string[]
  zones: string[]
  readState: 'all' | 'unread' | 'read'
  gateOutcome: string | null
  hasClip: boolean
  hasPhoto: boolean
  q: string
  fromDay: string
  toDay: string
}

const DEFAULT_FILTERS: EventFeedFilters = {
  type: 'all',
  order: 'newest',
  labels: [],
  zones: [],
  readState: 'all',
  gateOutcome: null,
  hasClip: false,
  hasPhoto: false,
  q: '',
  fromDay: '',
  toDay: '',
}

function loadPersistedFilters(): EventFeedFilters {
  try {
    const raw = localStorage.getItem(FILTER_STORAGE_KEY)
    if (!raw) return { ...DEFAULT_FILTERS }
    const parsed = JSON.parse(raw) as Partial<EventFeedFilters>
    return {
      ...DEFAULT_FILTERS,
      ...parsed,
      order: parsed.order === 'oldest' ? 'oldest' : 'newest',
      labels: Array.isArray(parsed.labels) ? parsed.labels : [],
      zones: Array.isArray(parsed.zones) ? parsed.zones : [],
    }
  } catch {
    return { ...DEFAULT_FILTERS }
  }
}

function dayStartMs(day: string): number | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return null
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])).getTime()
}

function nextDayStartMs(day: string): number | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return null
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]) + 1).getTime()
}

/** The server-side params a filter state selects (also the export URL's facets). */
export function eventFilterParams(filters: EventFeedFilters): DetectionEventsParams {
  const params: DetectionEventsParams = {}
  if (filters.labels.length) params.label = filters.labels
  if (filters.zones.length) params.zone = filters.zones
  if (filters.readState === 'read') params.acknowledged = true
  if (filters.readState === 'unread') params.acknowledged = false
  if (filters.gateOutcome) params.gateOutcome = filters.gateOutcome
  if (filters.hasClip) params.hasClip = true
  if (filters.hasPhoto) params.hasPhoto = true
  if (filters.q.trim()) params.q = filters.q.trim()
  if (filters.order === 'oldest') params.order = 'oldest'
  const from = filters.fromDay ? dayStartMs(filters.fromDay) : null
  if (from != null) params.from = from
  const to = filters.toDay ? nextDayStartMs(filters.toDay) : null
  if (to != null) params.to = to
  return params
}

/** The filter state as the bulk-ack-by-filter wire DTO. */
export function eventFilterDto(filters: EventFeedFilters): DetectionEventFilter {
  const params = eventFilterParams(filters)
  return {
    type: filters.type === 'all' ? undefined : filters.type,
    actions: [],
    zones: params.zone ?? [],
    labels: params.label ?? [],
    gateOutcome: params.gateOutcome,
    hasClip: params.hasClip,
    hasPhoto: params.hasPhoto,
    acknowledged: params.acknowledged,
    q: params.q,
    fromMs: params.from,
    toMs: params.to,
  }
}

/** The filter state as the pure display predicate's [EventFilter] (localBuffer filtering). */
export function displayFilter(filters: EventFeedFilters): EventFilter {
  const params = eventFilterParams(filters)
  return {
    type: filters.type,
    label: null,
    labels: filters.labels,
    zones: filters.zones,
    readState: filters.readState,
    gateOutcome: filters.gateOutcome,
    hasClip: filters.hasClip,
    hasPhoto: filters.hasPhoto,
    q: filters.q,
    fromMs: params.from ?? null,
    toMs: params.to ?? null,
  }
}

export interface EventStream {
  /** Newest-first, deduped buffer (server-filtered pages + live SSE merged), capped in memory. */
  events: () => DetectionEvent[]
  mode: () => EventStreamMode
  /** The filtered server-side total (null until the first page lands). */
  total: () => number | null
  /** Retained unread count (the badge); falls back to the buffer's own unread when an old device omits it. */
  unread: () => number
  hasMore: () => boolean
  /** True while the first page (or a filter reset fetch) is in flight — the journal's loading state. */
  loading: () => boolean
  loadingMore: () => boolean
  /** The last load/mutation failure's message; '' while the latest attempt succeeded. */
  error: () => string
  filters: () => EventFeedFilters
  setFilters: (patch: Partial<EventFeedFilters>) => void
  refresh: () => Promise<void>
  loadOlder: () => Promise<void>
  /** Deletes the whole persisted log server-side, then empties the local feed. Resolves false on failure. */
  clear: () => Promise<boolean>
  /** Triage the named events read/unread. Resolves false (and sets [error]) on failure. */
  ack: (ids: string[], acknowledged: boolean) => Promise<boolean>
  /** Triage every retained event matching the current filters. Resolves false on failure. */
  ackMatching: (acknowledged: boolean) => Promise<boolean>
  /** Delete the named events (log rows only). Resolves false on failure. */
  deleteEvents: (ids: string[]) => Promise<boolean>
}

/**
 * Live detection-event feed: an EventSource on the SSE replay/push channel
 * replaces the panel's polling entirely while it is open. On error the stream
 * is closed, the existing polling fetch takes over every 10 s, and SSE is
 * retried after 60 s. Server-side filtered cursor pages (initial load,
 * filter resets, load-older) prime and extend the same buffer the SSE
 * upserts merge into; deleted/cleared named frames apply locally. The
 * parsing/dedupe/retry math lives in the pure eventStreamCore module; this
 * wrapper only owns the browser primitives.
 */
export function useEventStream(): EventStream {
  const [events, setEvents] = createSignal<DetectionEvent[]>([])
  const [mode, setMode] = createSignal<EventStreamMode>('connecting')
  const [total, setTotal] = createSignal<number | null>(null)
  const [unread, setUnread] = createSignal(0)
  const [nextBeforeId, setNextBeforeId] = createSignal<string | null>(null)
  const [loading, setLoading] = createSignal(true)
  const [loadingMore, setLoadingMore] = createSignal(false)
  const [error, setError] = createSignal('')
  const [filters, setFiltersSignal] = createSignal<EventFeedFilters>(loadPersistedFilters())
  const fallback = createStreamFallback({ retryAfterMs: SSE_RETRY_MS })

  let source: EventSource | null = null
  let pollTimer: ReturnType<typeof setInterval> | null = null
  let retryTimer: ReturnType<typeof setTimeout> | null = null
  let refetchTimer: ReturnType<typeof setTimeout> | null = null
  /** Pages merged into the buffer since the last filter reset — the poll only rewinds the cursor on page one. */
  let pagesLoaded = 0

  function serverParams(extra: DetectionEventsParams = {}): DetectionEventsParams {
    const current = filters()
    return {
      ...eventFilterParams(current),
      ...extra,
    }
  }

  async function fetchPage(beforeId: string | null, replace = false): Promise<boolean> {
    const current = filters()
    try {
      const result = await getDetectionEvents(
        PAGE_SIZE,
        current.type === 'all' ? undefined : current.type,
        undefined,
        serverParams(beforeId ? { beforeId } : {}),
      )
      // A filter-reset fetch replaces the buffer wholesale on landing; the
      // previous page stays on screen until then (see refetchFromFirstPage).
      setEvents((prev) => (replace ? (result.events ?? []) : mergeEvents(prev, result.events ?? [], MAX_EVENTS)))
      setTotal(result.total ?? null)
      if (result.unread != null) {
        setUnread(result.unread)
      } else if (beforeId == null && pagesLoaded === 0) {
        setUnread(result.events.filter((e) => e.acknowledgedAtMs == null).length)
      }
      // A first-page poll must not rewind the cursor past older pages the
      // buffer already loaded; it only sets the cursor while page one is
      // all that is held.
      if (beforeId != null || pagesLoaded <= 1) {
        setNextBeforeId(result.nextBeforeId ?? null)
      }
      pagesLoaded += 1
      setError('')
      return true
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
      return false
    } finally {
      setLoading(false)
      setLoadingMore(false)
    }
  }

  function ingestFrame(frameText: string) {
    const frame = parseStreamFrame(frameText)
    if (!frame) return
    if (frame.kind === 'upsert') {
      const existing = events().find((e) => e.id === frame.event.id)
      const isUnread = frame.event.acknowledgedAtMs == null
      setEvents((prev) => mergeEvents(prev, [frame.event], MAX_EVENTS))
      if (!existing) {
        setTotal((n) => (n == null ? n : n + 1))
        if (isUnread) setUnread((n) => n + 1)
      } else if (existing.acknowledgedAtMs == null && !isUnread) {
        setUnread((n) => Math.max(0, n - 1))
      } else if (existing.acknowledgedAtMs != null && isUnread) {
        setUnread((n) => n + 1)
      }
    } else if (frame.kind === 'deleted') {
      const removedUnread = events().filter((e) => frame.ids.includes(e.id) && e.acknowledgedAtMs == null).length
      setEvents((prev) => removeEvents(prev, frame.ids))
      setUnread((n) => Math.max(0, n - removedUnread))
      setTotal((n) => (n == null ? n : Math.max(0, n - frame.ids.length)))
    } else {
      setEvents([])
      setTotal(0)
      setUnread(0)
      setNextBeforeId(null)
      pagesLoaded = 0
    }
  }

  function stopPolling() {
    if (pollTimer !== null) {
      clearInterval(pollTimer)
      pollTimer = null
    }
  }

  async function pollOnce() {
    await fetchPage(null)
  }

  function startPolling() {
    if (pollTimer !== null) return
    pollTimer = setInterval(() => {
      if (typeof document !== 'undefined' && document.hidden) return
      void pollOnce()
    }, POLL_INTERVAL_MS)
    void pollOnce()
  }

  function stopRetry() {
    if (retryTimer !== null) {
      clearTimeout(retryTimer)
      retryTimer = null
    }
  }

  function scheduleRetry() {
    if (retryTimer !== null) return
    retryTimer = setTimeout(() => {
      retryTimer = null
      if (fallback.takeReconnect(Date.now())) connect()
    }, SSE_RETRY_MS)
  }

  function degrade() {
    if (source) {
      source.close()
      source = null
    }
    fallback.markError(Date.now())
    setMode('polling')
    startPolling()
    scheduleRetry()
  }

  function connect() {
    try {
      source = new EventSource(STREAM_PATH, { withCredentials: true })
    } catch {
      source = null
      degrade()
      return
    }
    source.onopen = () => {
      fallback.markOpen(Date.now())
      stopPolling()
      stopRetry()
      setMode('live')
    }
    source.onmessage = (ev) => ingestFrame((ev as MessageEvent).data)
    source.addEventListener('deleted', (ev) => ingestFrame(`event: deleted\ndata: ${(ev as MessageEvent).data}`))
    source.addEventListener('cleared', () => ingestFrame('event: cleared\ndata: {}'))
    source.onerror = () => degrade()
  }

  function refetchFromFirstPage() {
    // The previous page (events + total) stays mounted while the new first
    // page is in flight — the skins key their filter bar, footer and rows
    // off them, so wiping here blanked the whole journal into its loading
    // state on every filter change. The fetch replaces them atomically on
    // landing; a failed refetch leaves the last good page under the error.
    setNextBeforeId(null)
    pagesLoaded = 0
    setLoading(true)
    void fetchPage(null, true)
  }

  const setFilters = (patch: Partial<EventFeedFilters>) => {
    const next = { ...filters(), ...patch }
    setFiltersSignal(next)
    try {
      localStorage.setItem(FILTER_STORAGE_KEY, JSON.stringify(next))
    } catch {
      // Persistence is a convenience; a full/blocked store never breaks the feed.
    }
    if (refetchTimer !== null) clearTimeout(refetchTimer)
    // Loading from the keystroke, not from the debounce fire: the empty
    // slot then reads Loading for the whole pending window instead of
    // flashing the settled empty/no-match text for 250 ms first. Rows on
    // screen are unaffected — the skins only swap to the loading slot
    // when nothing is displayed.
    setLoading(true)
    refetchTimer = setTimeout(refetchFromFirstPage, FILTER_REFETCH_DEBOUNCE_MS)
  }

  onMount(() => {
    connect()
    void fetchPage(null)
  })

  onCleanup(() => {
    source?.close()
    stopPolling()
    stopRetry()
    if (refetchTimer !== null) clearTimeout(refetchTimer)
  })

  return {
    events,
    mode,
    total,
    unread,
    hasMore: () => nextBeforeId() != null,
    loading,
    loadingMore,
    error,
    filters,
    setFilters,
    refresh: async () => {
      setLoading(true)
      await fetchPage(null)
    },
    loadOlder: async () => {
      const cursor = nextBeforeId()
      if (cursor == null || loadingMore()) return
      setLoadingMore(true)
      await fetchPage(cursor)
    },
    // Only empty the local feed once the persisted log is actually gone —
    // the server's backlog replay would otherwise put every event right back.
    clear: async () => {
      try {
        await clearDetectionEvents()
        setEvents([])
        setTotal(0)
        setUnread(0)
        setNextBeforeId(null)
        pagesLoaded = 0
        setError('')
        return true
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e))
        return false
      }
    },
    ack: async (ids, acknowledged) => {
      if (ids.length === 0) return true
      try {
        await ackDetectionEvents(ids, acknowledged)
        const stamp = Date.now()
        setEvents((prev) =>
          prev.map((event) =>
            ids.includes(event.id)
              ? { ...event, acknowledgedAtMs: acknowledged ? stamp : null }
              : event,
          ),
        )
        const delta = events().filter((e) => ids.includes(e.id)).length
        setUnread((n) => (acknowledged ? Math.max(0, n - delta) : n + delta))
        setError('')
        return true
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e))
        return false
      }
    },
    ackMatching: async (acknowledged) => {
      try {
        const filter = eventFilterDto({ ...filters(), readState: acknowledged ? 'unread' : 'read' })
        const result = await ackDetectionEventsByFilter(filter, acknowledged)
        setError('')
        if (result.updatedCount > 0) refetchFromFirstPage()
        return true
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e))
        return false
      }
    },
    deleteEvents: async (ids) => {
      if (ids.length === 0) return true
      try {
        const result = await deleteDetectionEvents(ids)
        const removed = result.deletedIds?.length ? result.deletedIds : ids
        const removedUnread = events().filter((e) => removed.includes(e.id) && e.acknowledgedAtMs == null).length
        setEvents((prev) => removeEvents(prev, removed))
        setUnread((n) => Math.max(0, n - removedUnread))
        setTotal((n) => (n == null ? n : Math.max(0, n - removed.length)))
        setError('')
        return true
      } catch (e) {
        setError(e instanceof Error ? e.message : String(e))
        return false
      }
    },
  }
}
