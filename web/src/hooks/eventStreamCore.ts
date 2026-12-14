import type { DetectionEvent, DetectionEventClip, DetectionEventType } from '../types'

// Pure parsing/scheduling core for the detection-event SSE stream — the
// pollLadder pattern: no EventSource, timers, or Solid here, only injected
// primitives, so vitest can drive every transition without a browser.
// The Solid wiring lives in useEventStream.ts.

/**
 * Parse one SSE `data:` frame payload into a DetectionEvent. Accepts either
 * the bare JSON text EventSource hands to `onmessage` or a raw frame chunk
 * containing `data:` lines (comment lines like `: ping` are ignored), and
 * returns null for anything that is not a JSON object.
 */
export function parseEventData(text: string): DetectionEvent | null {
  const dataLines = text
    .split('\n')
    .map((line) => line.replace(/\r$/, ''))
    .filter((line) => line.startsWith('data:'))
    .map((line) => line.slice('data:'.length).replace(/^ /, ''))
  const payload = dataLines.length > 0 ? dataLines.join('\n') : text.trim()
  if (!payload) return null
  try {
    const parsed: unknown = JSON.parse(payload)
    if (parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed)) {
      return parsed as DetectionEvent
    }
    return null
  } catch {
    return null
  }
}

/**
 * Every clip of the event, in order. Devices older than the `clips` list
 * (and events recorded before it) carry only the first clip in the legacy
 * pair, which stands in for the list there.
 */
export function eventClips(event: DetectionEvent): DetectionEventClip[] {
  if (event.clips && event.clips.length > 0) return event.clips
  const legacyId = event.clipMediaId
  const legacyName = event.clipFileName
  if (typeof legacyId !== 'number' || !legacyName) return []
  return [{ clipMediaId: legacyId, clipFileName: legacyName }]
}

/** Stable identity for dedupe: the server id when present, else the timestamp. */
export function eventKey(event: DetectionEvent): string {
  if (event.id) return `id:${event.id}`
  return `t:${event.timestampMs}`
}

/**
 * Merge replayed + live events into one newest-first list: dedupe by
 * eventKey, sort by timestampMs (stable for equal stamps), cap to `cap`.
 * An event arrives more than once — the server pushes an event again when
 * it is updated after the fact (a clip or photo linked to it, a snapshot
 * backfilled) — so for a repeated key the incoming copy, the later word from
 * the server, replaces the one already held.
 */
export function mergeEvents(existing: DetectionEvent[], incoming: DetectionEvent[], cap: number): DetectionEvent[] {
  const byKey = new Map<string, DetectionEvent>()
  for (const event of [...existing, ...incoming]) {
    byKey.set(eventKey(event), event)
  }
  const merged = [...byKey.values()]
  merged.sort((a, b) => {
    if (b.timestampMs !== a.timestampMs) return b.timestampMs - a.timestampMs
    return eventKey(a).localeCompare(eventKey(b))
  })
  return merged.length > cap ? merged.slice(0, cap) : merged
}

/**
 * The event-feed filter row: type chips, a multi-select label/zone chip
 * set, read-state, gate outcome, media presence, free text, and a date
 * range. Facets combine AND-across, OR-within (labels/zones), mirroring
 * the server's `DetectionEventQuery` predicate exactly.
 */
export interface EventFilter {
  /** 'all' keeps every type; otherwise an exact DetectionEventType match. */
  type: DetectionEventType | 'all'
  /** Legacy single-label selection (classic skin); null for "all labels". */
  label: string | null
  /** Multi-label selection: an event carrying ANY selected label passes. */
  labels?: string[]
  /** Multi-zone selection: an event in ANY selected zone passes. */
  zones?: string[]
  readState?: 'all' | 'unread' | 'read'
  gateOutcome?: string | null
  hasClip?: boolean
  hasPhoto?: boolean
  q?: string
  fromMs?: number | null
  toMs?: number | null
}

/**
 * Pure feed filter: keeps events matching every set facet. Events without
 * labels drop out as soon as a label is selected — the same semantic the
 * server applies to its retained log.
 */
export function filterEvents(events: DetectionEvent[], filter: EventFilter): DetectionEvent[] {
  const q = filter.q?.trim().toLowerCase()
  return events.filter((event) => {
    if (filter.type !== 'all' && event.type !== filter.type) return false
    if (filter.label !== null && !(event.labels ?? []).includes(filter.label)) return false
    if (filter.labels?.length && !(event.labels ?? []).some((label) => filter.labels!.includes(label))) return false
    if (filter.zones?.length && !(event.zones ?? []).some((zone) => filter.zones!.includes(zone))) return false
    if (filter.readState === 'unread' && event.acknowledgedAtMs != null) return false
    if (filter.readState === 'read' && event.acknowledgedAtMs == null) return false
    if (filter.gateOutcome && event.gateOutcome !== filter.gateOutcome) return false
    if (filter.hasClip && eventClips(event).length === 0) return false
    if (filter.hasPhoto && !event.photoId) return false
    if (filter.fromMs != null && event.timestampMs < filter.fromMs) return false
    if (filter.toMs != null && event.timestampMs >= filter.toMs) return false
    if (q) {
      const haystacks = [
        event.id ?? '',
        event.type ?? '',
        ...(event.zones ?? []),
        ...(event.labels ?? []),
        ...(event.dispatchedActions ?? []),
        ...eventClips(event).map((clip) => clip.clipFileName),
        event.photoFileName ?? '',
        event.gateReason ?? '',
      ]
      if (!haystacks.some((text) => text.toLowerCase().includes(q))) return false
    }
    return true
  })
}

/** Sorted, deduped union of the zone names across the given events. */
export function collectZones(events: DetectionEvent[]): string[] {
  const zones = new Set<string>()
  for (const event of events) {
    for (const zone of event.zones ?? []) zones.add(zone)
  }
  return [...zones].sort((a, b) => a.localeCompare(b))
}

/** Drops the named events (by server id) from a buffered list — the SSE `deleted` frame's local effect. */
export function removeEvents(events: DetectionEvent[], ids: string[]): DetectionEvent[] {
  if (ids.length === 0) return events
  const gone = new Set(ids)
  return events.filter((event) => !gone.has(event.id))
}

/** One SSE journal frame, decoded: an upsert, a named deletion, or a clear. */
export type StreamFrame =
  | { kind: 'upsert'; event: DetectionEvent }
  | { kind: 'deleted'; ids: string[] }
  | { kind: 'cleared' }

/**
 * Decode one journal frame. Named-event listeners hand us only the `data:`
 * payload, while raw-frame consumers (and the pure tests) carry the
 * `event:` line too — both shapes parse here. An unnamed payload that is
 * not an event object (never carries an `ids` list) is an upsert; anything
 * unparseable is null.
 */
export function parseStreamFrame(text: string): StreamFrame | null {
  const lines = text.split('\n').map((line) => line.replace(/\r$/, ''))
  const eventLine = lines.find((line) => line.startsWith('event:'))
  const eventName = eventLine ? eventLine.slice('event:'.length).trim() : null
  const dataLines = lines.filter((line) => line.startsWith('data:'))
  const payload = dataLines.length > 0
    ? dataLines.map((line) => line.slice('data:'.length).replace(/^ /, '')).join('\n')
    : text.trim()
  if (!payload) return null
  let parsed: unknown
  try {
    parsed = JSON.parse(payload)
  } catch {
    return null
  }
  if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return null
  if (eventName === 'deleted' || (!eventName && 'ids' in parsed && !('id' in parsed))) {
    const ids = (parsed as { ids?: unknown }).ids
    return { kind: 'deleted', ids: Array.isArray(ids) ? ids.filter((id): id is string => typeof id === 'string') : [] }
  }
  if (eventName === 'cleared') return { kind: 'cleared' }
  return { kind: 'upsert', event: parsed as DetectionEvent }
}

/** Sorted, deduped union of the ML labels across the given events. */
export function collectLabels(events: DetectionEvent[]): string[] {
  const labels = new Set<string>()
  for (const event of events) {
    for (const label of event.labels ?? []) labels.add(label)
  }
  return [...labels].sort((a, b) => a.localeCompare(b))
}

export type StreamFallbackState = 'live' | 'degraded'

/**
 * The SSE-error fallback state machine: while `degraded` the consumer polls,
 * and once `retryAfterMs` has passed since the error it may take exactly one
 * SSE reconnect attempt (polling pauses during the attempt; another error
 * re-arms the cycle). `now` is injected on every call — no internal clock.
 */
export interface StreamFallback {
  markOpen(now: number): void
  markError(now: number): void
  state(): StreamFallbackState
  /** True while the consumer should keep its poll timer running. */
  shouldPoll(): boolean
  /**
   * True when a reconnect attempt is due; consumes the due flag so the
   * caller attempts once and waits for open/error to re-arm the machine.
   */
  takeReconnect(now: number): boolean
}

export function createStreamFallback(options: { retryAfterMs: number }): StreamFallback {
  let currentState: StreamFallbackState = 'live'
  let erroredAt: number | null = null

  return {
    markOpen() {
      currentState = 'live'
      erroredAt = null
    },
    markError(now) {
      currentState = 'degraded'
      erroredAt = now
    },
    state: () => currentState,
    shouldPoll: () => currentState === 'degraded',
    takeReconnect(now) {
      if (currentState !== 'degraded' || erroredAt === null) return false
      if (now - erroredAt < options.retryAfterMs) return false
      erroredAt = null
      return true
    },
  }
}
