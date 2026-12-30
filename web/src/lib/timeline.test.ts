import { describe, expect, it } from 'vitest'
import type { DetectionEvent, RecordingSession } from '../types'
import {
  audioCoverage,
  availableMarkerLabels,
  availableMarkerTypes,
  captureTimeMs,
  clampToDay,
  clampToWindow,
  dayStartMs,
  eventMarkers,
  filterMarkers,
  formatClockInZone,
  groupMarkers,
  hourTicksForWindow,
  isAfterDay,
  laneCount,
  layoutMarkers,
  layoutTimeline,
  localDayWindow,
  parseDayKey,
  parseMarkers,
  parseSessions,
  parseSessionsResponse,
  percentOfDay,
  percentOfWindow,
  shiftDayClamped,
  shiftDayKey,
  todayKey,
  wallHourLabel,
  type EventMarker,
} from './timeline'

// Fixed day under test: Wednesday 2026-09-09, local time.
const DAY = '2026-09-09'
const DAY_START = new Date(2026, 8, 9).getTime()
const at = (hour: number, minute = 0) => DAY_START + hour * 3_600_000 + minute * 60_000

function session(id: string, startMs: number, endMs: number, trigger: RecordingSession['trigger'] = 'motion', mediaId: string | null = null): RecordingSession {
  return { id, startMs, endMs, trigger, mediaId }
}

function event(id: string, timestampMs: number, type: DetectionEvent['type'] = 'motion'): DetectionEvent {
  return { id, type, source: 'camera', timestampMs, dispatchedActions: [], zones: [] }
}

describe('day keys', () => {
  it('parses well-formed keys and rejects malformed ones', () => {
    expect(parseDayKey('2026-09-09')).toEqual({ year: 2026, month: 9, day: 9 })
    expect(parseDayKey('2026-13-01')).toBeNull()
    expect(parseDayKey('not-a-day')).toBeNull()
    expect(parseDayKey('2026-9-9')).toBeNull()
  })

  it('dayStartMs is local midnight', () => {
    expect(dayStartMs(DAY)).toBe(new Date(2026, 8, 9, 0, 0, 0, 0).getTime())
    expect(dayStartMs('bogus')).toBeNull()
  })

  it('shiftDayKey crosses month and year boundaries', () => {
    expect(shiftDayKey('2026-09-09', -1)).toBe('2026-09-08')
    expect(shiftDayKey('2026-09-01', -1)).toBe('2026-08-31')
    expect(shiftDayKey('2026-12-31', 1)).toBe('2027-01-01')
    expect(shiftDayKey('2027-01-01', -1)).toBe('2026-12-31')
    // Feb 29 through a leap year (2028).
    expect(shiftDayKey('2028-02-28', 1)).toBe('2028-02-29')
    expect(shiftDayKey('oops', 1)).toBe('oops')
  })

  it('shiftDayClamped never steps past today', () => {
    expect(shiftDayClamped('2026-09-08', 1, '2026-09-09')).toBe('2026-09-09')
    expect(shiftDayClamped('2026-09-09', 1, '2026-09-09')).toBe('2026-09-09')
    expect(shiftDayClamped('2026-09-07', -1, '2026-09-09')).toBe('2026-09-06')
    // Going back is never clamped.
    expect(shiftDayClamped('2026-09-09', -30, '2026-09-09')).toBe('2026-08-10')
  })

  it('isAfterDay orders calendar days', () => {
    expect(isAfterDay('2026-09-10', '2026-09-09')).toBe(true)
    expect(isAfterDay('2026-09-09', '2026-09-10')).toBe(false)
    expect(isAfterDay('2026-09-09', '2026-09-09')).toBe(false)
  })

  it('todayKey derives from the injected clock', () => {
    expect(todayKey(new Date(2026, 8, 9, 23, 59).getTime())).toBe('2026-09-09')
  })
})

describe('percent mapping', () => {
  it('maps midnight→0, noon→50, next midnight→100', () => {
    expect(percentOfDay(at(0), DAY_START)).toBe(0)
    expect(percentOfDay(at(12), DAY_START)).toBeCloseTo(50)
    expect(percentOfDay(at(24), DAY_START)).toBe(100)
  })

  it('clamps out-of-day timestamps into the track', () => {
    expect(percentOfDay(at(-3), DAY_START)).toBe(0)
    expect(percentOfDay(at(30), DAY_START)).toBe(100)
  })
})

describe('segment clamping', () => {
  it('keeps an inside-day session unchanged', () => {
    expect(clampToDay(session('a', at(10), at(11)), DAY_START)).toEqual({ startMs: at(10), endMs: at(11) })
  })

  it('clamps sessions crossing either midnight', () => {
    // Started yesterday 23:00, ran to 01:00 today.
    expect(clampToDay(session('a', at(-1), at(1)), DAY_START)).toEqual({ startMs: DAY_START, endMs: at(1) })
    // Ran 23:00 today into tomorrow.
    expect(clampToDay(session('b', at(23), at(25)), DAY_START)).toEqual({ startMs: at(23), endMs: DAY_START + 86_400_000 })
  })

  it('drops sessions entirely outside the day and inverted/empty ranges', () => {
    expect(clampToDay(session('early', at(-5), at(-1)), DAY_START)).toBeNull()
    expect(clampToDay(session('late', at(25), at(30)), DAY_START)).toBeNull()
    expect(clampToDay(session('inverted', at(10), at(10)), DAY_START)).toBeNull()
    expect(clampToDay(session('backwards', at(11), at(10)), DAY_START)).toBeNull()
  })
})

describe('timeline layout', () => {
  it('positions segments by percent of the day', () => {
    const segments = layoutTimeline([session('a', at(6), at(7, 30))], DAY_START)
    expect(segments).toHaveLength(1)
    expect(segments[0].startPct).toBeCloseTo(25)
    expect(segments[0].widthPct).toBeCloseTo(6.25)
    expect(segments[0].lane).toBe(0)
  })

  it('stacks overlapping sessions into separate lanes', () => {
    const segments = layoutTimeline([
      session('a', at(1), at(5)),
      session('b', at(2), at(3)), // inside a's span → new lane
      session('c', at(4), at(6)), // still overlaps a → lane with b free? b ended at 3 → reuse lane 1
      session('d', at(6), at(7)), // a ended at 5 → lane 0
    ], DAY_START)
    const byId = Object.fromEntries(segments.map((s) => [s.id, s.lane]))
    expect(byId).toEqual({ a: 0, b: 1, c: 1, d: 0 })
    expect(laneCount(segments)).toBe(2)
  })

  it('clamps cross-midnight sessions to the track edges', () => {
    const segments = layoutTimeline([session('cont', at(-2), at(3), 'continuous')], DAY_START)
    expect(segments[0].startPct).toBe(0)
    expect(segments[0].widthPct).toBeCloseTo(12.5)
  })

  it('drops invalid sessions and sorts the rest by start', () => {
    const segments = layoutTimeline([
      session('late', at(20), at(21)),
      session('bad', at(22), at(22)),
      session('early', at(8), at(9)),
    ], DAY_START)
    expect(segments.map((s) => s.id)).toEqual(['early', 'late'])
  })

  it('laneCount of an empty track is one row', () => {
    expect(laneCount([])).toBe(1)
  })
})

describe('event day bucketing', () => {
  it('keeps only events from the requested local day and positions them', () => {
    const markers = eventMarkers([
      event('in1', at(6)),
      event('in2', at(18)),
      event('yesterday', at(23) - 86_400_000),
      event('tomorrow', at(1) + 86_400_000),
    ], DAY)
    expect(markers.map((m) => m.id)).toEqual(['in1', 'in2'])
    expect(markers[0].pct).toBeCloseTo(25)
    expect(markers[1].pct).toBeCloseTo(75)
  })

  it('returns nothing for a malformed day key', () => {
    expect(eventMarkers([event('x', at(6))], 'bogus')).toEqual([])
  })
})

describe('payload validation', () => {
  it('parses a well-formed payload, sorting by start, defaulting mediaId to null', () => {
    const parsed = parseSessions({
      sessions: [
        { id: 'b', startMs: at(12), endMs: at(13), trigger: 'manual', mediaId: '42' },
        { id: 'a', startMs: at(8), endMs: at(9), trigger: 'continuous' },
      ],
    })
    expect(parsed.map((s) => s.id)).toEqual(['a', 'b'])
    expect(parsed[0].mediaId).toBeNull()
    expect(parsed[1].mediaId).toBe('42')
  })

  it('accepts every wire trigger including interval (the v2 session kind)', () => {
    const parsed = parseSessions({ sessions: [
      { id: 'i', startMs: at(1), endMs: at(2), trigger: 'interval' },
      { id: 'm', startMs: at(3), endMs: at(4), trigger: 'motion' },
      { id: 's', startMs: at(5), endMs: at(6), trigger: 'sound' },
      { id: 'c', startMs: at(7), endMs: at(8), trigger: 'continuous' },
      { id: 'p', startMs: at(9), endMs: at(10), trigger: 'scheduled' },
    ] })
    expect(parsed.map((s) => s.trigger)).toEqual(['interval', 'motion', 'sound', 'continuous', 'scheduled'])
  })

  it('drops malformed rows and non-array bodies', () => {
    expect(parseSessions({ sessions: [
      { id: 'ok', startMs: at(1), endMs: at(2), trigger: 'scheduled' },
      { id: 7, startMs: at(1), endMs: at(2), trigger: 'manual' },
      { startMs: at(1), endMs: at(2), trigger: 'manual' },
      { id: 'no-range', startMs: at(2), endMs: at(1), trigger: 'manual' },
      { id: 'bad-trigger', startMs: at(1), endMs: at(2), trigger: 'vibration' },
      'junk',
      null,
    ] })).toEqual([expect.objectContaining({ id: 'ok' })])
    expect(parseSessions(null)).toEqual([])
    expect(parseSessions({})).toEqual([])
    expect(parseSessions('nope')).toEqual([])
  })
})

describe('camera day window (issue #50)', () => {
  const H = 3_600_000
  // A 25-hour fall-back day window, as the camera would return it.
  const START = Date.UTC(2026, 10, 1, 4, 0, 0)
  const END = START + 25 * H

  it('percentOfWindow maps by the window length, not a flat day', () => {
    expect(percentOfWindow(START, START, END)).toBe(0)
    expect(percentOfWindow(START + 24 * H, START, END)).toBeCloseTo(96)
    expect(percentOfWindow(END, START, END)).toBe(100)
    expect(percentOfWindow(START - H, START, END)).toBe(0)
    expect(percentOfWindow(START + 99 * H, START, END)).toBe(100)
    expect(percentOfWindow(Number.NaN, START, END)).toBe(0)
  })

  it('localDayWindow is the DST-correct local calendar window', () => {
    const win = localDayWindow(DAY)!
    expect(win.startMs).toBe(dayStartMs(DAY))
    expect(win.endMs).toBe(new Date(2026, 8, 10).getTime())
    expect(win.endMs - win.startMs).toBeGreaterThanOrEqual(23 * H)
    expect(win.endMs - win.startMs).toBeLessThanOrEqual(25 * H)
    expect(localDayWindow('bogus')).toBeNull()
  })

  it('clampToWindow and layoutTimeline honour the explicit window', () => {
    expect(clampToWindow(session('a', START - H, START + H), START, END)).toEqual({
      startMs: START, endMs: START + H,
    })
    expect(clampToWindow(session('a', START + 26 * H, START + 27 * H), START, END)).toBeNull()
    const segments = layoutTimeline([session('cont', START + 20 * H, START + 26 * H, 'continuous')], START, END)
    expect(segments).toHaveLength(1)
    expect(segments[0].startPct).toBeCloseTo(80)
    expect(segments[0].widthPct).toBeCloseTo(20)
  })

  it('layoutTimeline carries verified coverage fields onto the segment', () => {
    const rich: RecordingSession = {
      id: 'rich', startMs: START, endMs: START + H, trigger: 'continuous', mediaId: 'm1',
      playbackStartMs: START - 5_000, hasAudio: false, timingQuality: 'verified',
    }
    const [seg] = layoutTimeline([rich], START, END)
    expect(seg.playbackStartMs).toBe(START - 5_000)
    expect(seg.hasAudio).toBe(false)
    expect(seg.timingQuality).toBe('verified')
    const [plain] = layoutTimeline([session('p', START, START + H)], START, END)
    expect(plain.playbackStartMs).toBeUndefined()
    expect(plain.hasAudio).toBeUndefined()
  })

  it('hourTicksForWindow labels wall hours in the camera zone across a 25h day', () => {
    const ticks = hourTicksForWindow(START, END, 'UTC')
    // Elapsed 0,3,…,24 plus the end tick.
    expect(ticks).toHaveLength(10)
    expect(ticks[0]).toMatchObject({ label: '04', pct: 0 })
    expect(ticks[ticks.length - 1]).toMatchObject({ label: '05', pct: 100 })
    // Repeated-hour day in New York: start is local midnight; the end tick
    // lands on the next local midnight (00), one tick later than a 24h day.
    const nyStart = Date.UTC(2026, 10, 1, 4, 0, 0)
    const nyTicks = hourTicksForWindow(nyStart, nyStart + 25 * H, 'America/New_York')
    expect(nyTicks[0].label).toBe('00')
    expect(nyTicks[nyTicks.length - 1].label).toBe('00')
    expect(nyTicks).toHaveLength(10)
  })

  it('wallHourLabel falls back to the browser zone for an invalid zone id', () => {
    expect(wallHourLabel(START, 'Not/AZone')).toMatch(/^\d{2}$/)
    expect(wallHourLabel(START, 'UTC')).toBe('04')
  })

  it('captureTimeMs and formatClockInZone read the same origin in the camera zone', () => {
    const origin = Date.UTC(2026, 0, 15, 11, 0, 0)
    expect(captureTimeMs(origin, 3_600_000)).toBe(origin + 3_600_000)
    expect(captureTimeMs(undefined, 1_000)).toBeNull()
    expect(captureTimeMs(origin, Number.NaN)).toBeNull()
    const captured = captureTimeMs(origin, 3_600_000)!
    expect(formatClockInZone(captured, 'UTC', 'en-GB')).toContain('12:00:00')
    expect(formatClockInZone(captured, 'America/New_York', 'en-GB')).toContain('07:00:00')
    expect(formatClockInZone(captured, 'Not/AZone', 'en-GB')).toMatch(/\d{2}:\d{2}:\d{2}/)
  })
})

describe('server markers (issue #50)', () => {
  const H = 3_600_000
  const marker = (over: Partial<EventMarker>): EventMarker => ({
    id: 'm', type: 'motion', timestampMs: DAY_START + 6 * H, pct: 25,
    labels: [], mediaId: null, playable: false, ...over,
  })

  it('parseSessionsResponse reads bounds, zone and markers from a new server', () => {
    const parsed = parseSessionsResponse({
      sessions: [{
        id: 's1', startMs: DAY_START, endMs: DAY_START + H, trigger: 'continuous', mediaId: 'clip1',
        playbackStartMs: DAY_START - 1_000, hasAudio: true, timingQuality: 'verified',
      }],
      dayStartMs: DAY_START, dayEndMs: DAY_START + 25 * H, zoneId: 'Europe/Berlin',
      markers: [{
        id: 'e1', type: 'motion', timestampMs: DAY_START + 2 * H, labels: ['person'],
        durationMs: 30_000, status: 'ready', mediaId: 'clip1', offsetMs: 7_200_000,
      }],
    })
    expect(parsed.dayStartMs).toBe(DAY_START)
    expect(parsed.dayEndMs).toBe(DAY_START + 25 * H)
    expect(parsed.zoneId).toBe('Europe/Berlin')
    expect(parsed.sessions[0]).toMatchObject({ playbackStartMs: DAY_START - 1_000, hasAudio: true, timingQuality: 'verified' })
    expect(parsed.markers).toEqual([{
      id: 'e1', type: 'motion', timestampMs: DAY_START + 2 * H, labels: ['person'],
      durationMs: 30_000, status: 'ready', mediaId: 'clip1', offsetMs: 7_200_000,
    }])
  })

  it('an old-server body (no markers/bounds) parses to the fallback signals', () => {
    const parsed = parseSessionsResponse({
      sessions: [{ id: 's1', startMs: DAY_START, endMs: DAY_START + H, trigger: 'manual' }],
    })
    expect(parsed.markers).toBeNull()
    expect(parsed.dayStartMs).toBeNull()
    expect(parsed.dayEndMs).toBeNull()
    expect(parsed.zoneId).toBeNull()
    // A present-but-empty markers array is authoritative, not the fallback.
    expect(parseSessionsResponse({ sessions: [], markers: [] }).markers).toEqual([])
  })

  it('inverted bounds are rejected but sessions and zone still parse', () => {
    const parsed = parseSessionsResponse({
      sessions: [{ id: 's1', startMs: DAY_START, endMs: DAY_START + H, trigger: 'manual', hasAudio: 'yes', playbackStartMs: Number.NaN }],
      dayStartMs: DAY_START + H, dayEndMs: DAY_START, zoneId: 'UTC',
    })
    expect(parsed.dayStartMs).toBeNull()
    expect(parsed.dayEndMs).toBeNull()
    expect(parsed.zoneId).toBe('UTC')
    expect(parsed.markersTruncated).toBe(false)
    expect(parseSessionsResponse({ sessions: [], markers: [], markersTruncated: true }).markersTruncated).toBe(true)
    expect(parsed.sessions[0].hasAudio).toBeUndefined()
    expect(parsed.sessions[0].playbackStartMs).toBeUndefined()
  })

  it('parseMarkers drops malformed rows and normalises the survivors', () => {
    const rows = parseMarkers([
      { id: 'ok', type: 'sound', timestampMs: DAY_START + H, labels: ['dog', 7, ''], status: 'gap' },
      { id: '', type: 'motion', timestampMs: DAY_START, status: 'ready' },
      { id: 'bad-type', type: 'vibration', timestampMs: DAY_START, status: 'ready' },
      { id: 'bad-ts', type: 'motion', timestampMs: 'soon', status: 'ready' },
      { id: 'no-status', type: 'motion', timestampMs: DAY_START + 2 * H, offsetMs: -5, mediaId: 9 },
      'junk',
    ])
    expect(rows.map((r) => r.id)).toEqual(['ok', 'no-status'])
    expect(rows[0].labels).toEqual(['dog'])
    expect(rows[1].status).toBe('unavailable')
    expect(rows[1].offsetMs).toBeUndefined()
    expect(rows[1].mediaId).toBeNull()
  })

  it('layoutMarkers derives playability only from ready + media + offset', () => {
    const laid = layoutMarkers([
      marker({ id: 'ready', status: 'ready', mediaId: 'c1', offsetMs: 0 }),
      marker({ id: 'ready-no-offset', status: 'ready', mediaId: 'c1' }),
      marker({ id: 'ready-no-media', status: 'ready', offsetMs: 5 }),
      marker({ id: 'gap', status: 'gap', mediaId: 'c1', offsetMs: 5 }),
    ], DAY_START, DAY_START + 24 * H)
    expect(laid.map((m) => [m.id, m.playable])).toEqual([
      ['ready', true], ['ready-no-offset', false], ['ready-no-media', false], ['gap', false],
    ])
    expect(laid[0].pct).toBeCloseTo(25)
  })

  it('filterMarkers narrows by kind and label; empty passes all', () => {
    const all = [
      marker({ id: 'a', type: 'motion', labels: ['person'] }),
      marker({ id: 'b', type: 'sound', labels: ['dog'] }),
      marker({ id: 'c', type: 'motion', labels: ['car'] }),
    ]
    expect(filterMarkers(all, { types: [], labels: [] }).map((m) => m.id)).toEqual(['a', 'b', 'c'])
    expect(filterMarkers(all, { types: ['motion'], labels: [] }).map((m) => m.id)).toEqual(['a', 'c'])
    expect(filterMarkers(all, { types: [], labels: ['car'] }).map((m) => m.id)).toEqual(['c'])
    expect(filterMarkers(all, { types: ['sound'], labels: ['car'] })).toEqual([])
    expect(availableMarkerLabels(all)).toEqual(['car', 'dog', 'person'])
    expect(availableMarkerTypes(all)).toEqual(['motion', 'sound'])
  })

  it('groupMarkers clusters neighbours and keeps exact times', () => {
    const t0 = DAY_START + 6 * H
    const groups = groupMarkers([
      marker({ id: 'b', timestampMs: t0 + 30_000 }),
      marker({ id: 'a', timestampMs: t0 }),
      marker({ id: 'c', timestampMs: t0 + 90_000 }),
    ])
    expect(groups).toHaveLength(2)
    expect(groups[0].markers.map((m) => m.id)).toEqual(['a', 'b'])
    expect(groups[0]).toMatchObject({ startMs: t0, endMs: t0 + 30_000 })
    expect(groups[1].markers.map((m) => m.id)).toEqual(['c'])
  })

  it('eventMarkers (legacy fallback) stays passive but carries labels', () => {
    const [m] = eventMarkers([{ ...event('legacy', at(6)), labels: ['person'], durationMs: 12_000 }], DAY)
    expect(m.playable).toBe(false)
    expect(m.mediaId).toBeNull()
    expect(m.labels).toEqual(['person'])
    expect(m.durationMs).toBe(12_000)
  })

  it('audioCoverage counts verified-with, verified-without and unknown', () => {
    expect(audioCoverage([
      { hasAudio: true }, { hasAudio: false }, {}, { hasAudio: null }, { hasAudio: true },
    ])).toEqual({ withAudio: 2, withoutAudio: 1, unknown: 2 })
  })
})

it('uses the camera calendar date across the international date line', () => {
  const instant = Date.UTC(2026, 11, 30, 11)
  expect(todayKey(instant, 'Pacific/Kiritimati')).toBe('2026-12-31')
  expect(todayKey(instant, 'Pacific/Honolulu')).toBe('2026-12-30')
})
