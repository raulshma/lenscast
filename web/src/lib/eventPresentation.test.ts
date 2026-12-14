import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { en } from '../i18n/en'
import type { DetectionEvent } from '../types'
import { formatDateTime, setLocale } from './i18n'
import { closeMedia, viewerTarget } from './viewerStore'
import { TYPE_FILTERS, actionLabel, eventLabels, eventPhoto, eventTypeLabel, exportFilter, openClip, openPhoto, orderedActions, timeLabel } from './eventPresentation'

beforeEach(() => {
  setLocale('en')
})

afterEach(() => {
  setLocale('en')
  closeMedia()
})

describe('TYPE_FILTERS', () => {
  it('pins the four wire values in chip order against the en filter strings', () => {
    expect(TYPE_FILTERS.map((filter) => filter.value)).toEqual(['all', 'motion', 'sound', 'tamper'])
    expect(TYPE_FILTERS.map((filter) => filter.label())).toEqual([
      en['events.filter.all'],
      en['events.filter.motion'],
      en['events.filter.sound'],
      en['events.filter.tamper'],
    ])
  })
})

describe('eventTypeLabel', () => {
  it('reuses the filter strings for the known types', () => {
    expect(eventTypeLabel('motion')).toBe(en['events.filter.motion'])
    expect(eventTypeLabel('sound')).toBe(en['events.filter.sound'])
    expect(eventTypeLabel('tamper')).toBe(en['events.filter.tamper'])
  })

  it('passes through "all" and unknown types verbatim', () => {
    expect(eventTypeLabel('all')).toBe('all')
    expect(eventTypeLabel('vibration')).toBe('vibration')
    expect(eventTypeLabel('')).toBe('')
  })
})

describe('actionLabel', () => {
  it('maps every known wire action onto its en string', () => {
    expect(actionLabel('recording')).toBe(en['events.action.recording'])
    expect(actionLabel('photo')).toBe(en['events.action.photo'])
    expect(actionLabel('webhook')).toBe(en['events.action.webhook'])
    expect(actionLabel('siren')).toBe(en['events.action.siren'])
    expect(actionLabel('torch')).toBe(en['events.action.torch'])
    expect(actionLabel('mqtt')).toBe(en['events.action.mqtt'])
    expect(actionLabel('notify')).toBe(en['events.action.notify'])
  })

  it('passes unknown actions through verbatim', () => {
    expect(actionLabel('futureAction')).toBe('futureAction')
    expect(actionLabel('')).toBe('')
  })
})

describe('orderedActions', () => {
  // The persisted list is in CLAIM order, and `recording` now claims last —
  // when its clip finalizes and links (issue #30) — so a completed event
  // carries e.g. ['webhook', 'recording']. The chips render in the
  // historical canonical order instead: display order is presentation's
  // business, claim order stays the data's.
  it('renders the historical canonical order regardless of claim order', () => {
    expect(orderedActions(['webhook', 'mqtt', 'push', 'recording'])).toEqual(['recording', 'webhook', 'mqtt', 'push'])
    expect(orderedActions(['torch', 'siren', 'notify', 'recording', 'photo'])).toEqual(['recording', 'photo', 'notify', 'siren', 'torch'])
  })

  it('leaves an already-canonical list and the empty list untouched', () => {
    expect(orderedActions(['recording', 'webhook'])).toEqual(['recording', 'webhook'])
    expect(orderedActions([])).toEqual([])
  })

  it('keeps unknown actions after the known ones, in their own relative order, without mutating the input', () => {
    const input = ['futureB', 'webhook', 'futureA']
    expect(orderedActions(input)).toEqual(['webhook', 'futureB', 'futureA'])
    expect(input).toEqual(['futureB', 'webhook', 'futureA'])
  })
})

describe('timeLabel', () => {
  it('renders with the short-month/day + two-digit time options', () => {
    const ts = Date.parse('2026-09-09T12:34:56Z')
    expect(timeLabel(ts)).toBe(
      formatDateTime(ts, {
        month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit',
      }),
    )
    expect(timeLabel(ts)).not.toBe('')
  })
})

describe('exportFilter', () => {
  it('sends no type for "all" and the type itself otherwise', () => {
    expect(exportFilter('all')).toBeUndefined()
    expect(exportFilter('motion')).toBe('motion')
    expect(exportFilter('sound')).toBe('sound')
    expect(exportFilter('tamper')).toBe('tamper')
  })
})

describe('eventLabels', () => {
  it('returns the ML labels, or an empty list when the event carries none', () => {
    const labelled = { labels: ['person', 'car'] } as DetectionEvent
    const unlabelled = {} as DetectionEvent
    expect(eventLabels(labelled)).toEqual(['person', 'car'])
    expect(eventLabels(unlabelled)).toEqual([])
  })
})

describe('openClip', () => {
  it('opens the stringified numeric media id in the shared viewer as a video', () => {
    openClip({ clipMediaId: 42, clipFileName: 'motion-42.mp4' })
    expect(viewerTarget()).toEqual({ id: '42', type: 'VIDEO', fileName: 'motion-42.mp4' })
  })
})

describe('eventPhoto / openPhoto', () => {
  it('names the linked photo by its gallery entry id, typed as a photo', () => {
    const event = { photoId: '9c1d6e72', photoFileName: 'IMG_20260908_10153000.jpg' } as DetectionEvent
    expect(eventPhoto(event)).toEqual({ id: '9c1d6e72', type: 'PHOTO', fileName: 'IMG_20260908_10153000.jpg' })
    // The photo is still in the air, or the event never took one: nothing to open.
    expect(eventPhoto({ photoId: null } as DetectionEvent)).toBeNull()
    expect(eventPhoto({} as DetectionEvent)).toBeNull()
  })

  it('opens the photo in the shared viewer, and opens nothing while there is none', () => {
    closeMedia()
    openPhoto({} as DetectionEvent)
    expect(viewerTarget()).toBeNull()
    openPhoto({ photoId: 'gallery-7', photoFileName: 'IMG_7.jpg' } as DetectionEvent)
    expect(viewerTarget()).toEqual({ id: 'gallery-7', type: 'PHOTO', fileName: 'IMG_7.jpg' })
  })
})
