import { describe, expect, it } from 'vitest'
import type { DetectionEvent } from '../types'
import { collectLabels, createStreamFallback, eventClips, eventKey, filterEvents, mergeEvents, parseEventData } from './eventStreamCore'

function event(id: string, timestampMs: number): DetectionEvent {
  return { id, type: 'motion', source: 'test', timestampMs, dispatchedActions: [], zones: [] }
}

function labeledEvent(id: string, timestampMs: number, labels: string[]): DetectionEvent {
  return { ...event(id, timestampMs), labels }
}

describe('eventClips', () => {
  it('lists every clip of a session, oldest first', () => {
    const clips = [
      { clipMediaId: 11, clipFileName: 'VID_1.mp4' },
      { clipMediaId: 12, clipFileName: 'VID_2.mp4' },
    ]
    expect(eventClips({ ...event('a', 100), clipMediaId: 11, clipFileName: 'VID_1.mp4', clips })).toEqual(clips)
  })

  it('falls back to the original clip pair on an event from before the list', () => {
    expect(eventClips({ ...event('a', 100), clipMediaId: 11, clipFileName: 'VID_1.mp4', clips: [] })).toEqual([
      { clipMediaId: 11, clipFileName: 'VID_1.mp4' },
    ])
    expect(eventClips({ ...event('a', 100), clipMediaId: 11, clipFileName: 'VID_1.mp4' })).toEqual([
      { clipMediaId: 11, clipFileName: 'VID_1.mp4' },
    ])
  })

  it('is empty for an event without a clip, or one linked by id only', () => {
    expect(eventClips(event('a', 100))).toEqual([])
    expect(eventClips({ ...event('a', 100), clipMediaId: null, clipFileName: null, clips: [] })).toEqual([])
    expect(eventClips({ ...event('a', 100), clipMediaId: 11 })).toEqual([])
  })
})

describe('parseEventData', () => {
  it('parses the bare JSON payload EventSource delivers to onmessage', () => {
    const parsed = parseEventData('{"id":"e1","type":"motion","timestampMs":100}')
    expect(parsed).not.toBeNull()
    expect(parsed!.id).toBe('e1')
  })

  it('extracts data lines from a raw SSE frame and ignores comments', () => {
    const parsed = parseEventData(': ping\ndata: {"id":"e2","timestampMs":200}\n\n')
    expect(parsed).not.toBeNull()
    expect(parsed!.id).toBe('e2')
  })

  it('joins split multi-line data payloads', () => {
    const parsed = parseEventData('data: {"id":"e3",\ndata: "timestampMs":300}\n')
    expect(parsed).not.toBeNull()
    expect(parsed!.id).toBe('e3')
  })

  it('returns null for comments only, blank text, and non-object JSON', () => {
    expect(parseEventData(': ping\n\n')).toBeNull()
    expect(parseEventData('')).toBeNull()
    expect(parseEventData('42')).toBeNull()
    expect(parseEventData('"text"')).toBeNull()
    expect(parseEventData('[1,2]')).toBeNull()
  })

  it('returns null for malformed JSON instead of throwing', () => {
    expect(parseEventData('data: {not json}')).toBeNull()
  })
})

describe('mergeEvents dedupe/cap', () => {
  it('keeps the newest first and caps the buffer', () => {
    const merged = mergeEvents([], [event('a', 100), event('b', 300), event('c', 200)], 2)
    expect(merged.map((e) => e.id)).toEqual(['b', 'c'])
  })

  it('dedupes by id keeping the newest occurrence', () => {
    const merged = mergeEvents([event('a', 100)], [event('a', 100), event('b', 50)], 10)
    expect(merged.map((e) => e.id)).toEqual(['a', 'b'])
    expect(merged).toHaveLength(2)
  })

  it('lets a pushed update replace the stale row already on screen', () => {
    // The event lands without its photo; the server pushes it again once the
    // photo saves. The row on screen has to follow, or the link never shows
    // until the dashboard is reopened.
    const stale = event('a', 100)
    const updated = { ...stale, photoId: 'gallery-1', photoFileName: 'IMG_1.jpg', snapshotJpegBase64: '/9j/' }
    expect(mergeEvents([stale, event('b', 50)], [updated], 10)).toEqual([updated, event('b', 50)])
    // The same for a poll's fresh read.
    expect(mergeEvents([stale], [stale, updated], 10)).toEqual([updated])
    // And it stays newest-first: the update is not a new event.
    expect(mergeEvents([event('b', 50), stale], [updated], 10).map((e) => e.id)).toEqual(['a', 'b'])
  })

  it('falls back to the timestamp as identity when the id is empty', () => {
    expect(eventKey({ ...event('', 100) })).toBe('t:100')
    const merged = mergeEvents([], [event('', 100), event('', 100), event('', 90)], 10)
    expect(merged).toHaveLength(2)
  })

  it('replays keep their position when older than the live tail', () => {
    const merged = mergeEvents([event('live', 500)], [event('replayOld', 100), event('replayNew', 600)], 10)
    expect(merged.map((e) => e.id)).toEqual(['replayNew', 'live', 'replayOld'])
  })
})

describe('filterEvents', () => {
  const sample: DetectionEvent[] = [
    labeledEvent('motion-a', 100, ['person', 'car']),
    { ...event('sound-b', 200), type: 'sound' },
    { ...event('tamper-c', 300), type: 'tamper', labels: ['person'] },
  ]

  it('keeps everything for the all/all-labels filter, preserving order', () => {
    expect(filterEvents(sample, { type: 'all', label: null }).map((e) => e.id)).toEqual(['motion-a', 'sound-b', 'tamper-c'])
  })

  it('filters by type', () => {
    expect(filterEvents(sample, { type: 'motion', label: null }).map((e) => e.id)).toEqual(['motion-a'])
    expect(filterEvents(sample, { type: 'sound', label: null }).map((e) => e.id)).toEqual(['sound-b'])
    expect(filterEvents(sample, { type: 'tamper', label: null }).map((e) => e.id)).toEqual(['tamper-c'])
  })

  it('filters by label across types and drops events without labels', () => {
    expect(filterEvents(sample, { type: 'all', label: 'person' }).map((e) => e.id)).toEqual(['motion-a', 'tamper-c'])
    expect(filterEvents(sample, { type: 'all', label: 'dog' })).toEqual([])
  })

  it('combines type and label filters', () => {
    expect(filterEvents(sample, { type: 'tamper', label: 'person' }).map((e) => e.id)).toEqual(['tamper-c'])
    expect(filterEvents(sample, { type: 'sound', label: 'person' })).toEqual([])
  })

  it('does not mutate the input list', () => {
    const copy = [...sample]
    filterEvents(sample, { type: 'sound', label: 'car' })
    expect(sample).toEqual(copy)
  })
})

describe('collectLabels', () => {
  it('returns the sorted, deduped union of labels across events', () => {
    const labels = collectLabels([
      labeledEvent('a', 100, ['dog', 'person']),
      labeledEvent('b', 200, ['person', 'car']),
      labeledEvent('c', 300, ['dog']),
    ])
    expect(labels).toEqual(['car', 'dog', 'person'])
  })

  it('skips events without labels and handles an empty feed', () => {
    expect(collectLabels([event('a', 100)])).toEqual([])
    expect(collectLabels([])).toEqual([])
  })
})

describe('createStreamFallback', () => {
  it('starts live: no polling, no reconnect', () => {
    const f = createStreamFallback({ retryAfterMs: 60_000 })
    expect(f.state()).toBe('live')
    expect(f.shouldPoll()).toBe(false)
    expect(f.takeReconnect(1000)).toBe(false)
  })

  it('degrades on error: polls immediately, reconnects only after the retry delay', () => {
    const f = createStreamFallback({ retryAfterMs: 60_000 })
    f.markError(10_000)
    expect(f.state()).toBe('degraded')
    expect(f.shouldPoll()).toBe(true)
    expect(f.takeReconnect(10_000 + 59_999)).toBe(false)
    expect(f.takeReconnect(10_000 + 60_000)).toBe(true)
  })

  it('consumes the reconnect attempt so the caller tries exactly once', () => {
    const f = createStreamFallback({ retryAfterMs: 60_000 })
    f.markError(0)
    expect(f.takeReconnect(60_000)).toBe(true)
    expect(f.takeReconnect(600_000)).toBe(false)
    // Polling pauses while the reconnect attempt is in flight.
    expect(f.shouldPoll()).toBe(true)
  })

  it('a fresh error re-arms the retry window', () => {
    const f = createStreamFallback({ retryAfterMs: 60_000 })
    f.markError(0)
    expect(f.takeReconnect(60_000)).toBe(true)
    f.markError(61_000)
    expect(f.takeReconnect(100_000)).toBe(false)
    expect(f.takeReconnect(121_000)).toBe(true)
  })

  it('open clears the degraded state entirely', () => {
    const f = createStreamFallback({ retryAfterMs: 60_000 })
    f.markError(0)
    f.markOpen(1000)
    expect(f.state()).toBe('live')
    expect(f.shouldPoll()).toBe(false)
    expect(f.takeReconnect(600_000)).toBe(false)
  })
})
