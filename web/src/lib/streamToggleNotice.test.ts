import { createComputed, createRoot } from 'solid-js'
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  STREAM_TOGGLE_NOTICE_MS,
  announceStreamToggle,
  resetStreamToggleNoticeForTests,
  streamToggleNotice,
  toggleConfirmed,
  toggleVerdict,
} from './streamToggleNotice'

// A stream toggle made by key (issue #41), pinned where it is pure: what a
// keypress asks for on a given status, what counts as the device confirming
// it, and the answer's life in the store. App owns only the wiring.

/** Every lane armed and none live: the six flags the lanes read, and nothing else. */
const armed = {
  webStreamingEnabled: true,
  webStreamingActive: false,
  rtspEnabled: true,
  rtspStreamingActive: false,
  rtmpEnabled: true,
  rtmpActive: false,
}

afterEach(() => {
  resetStreamToggleNoticeForTests()
  vi.useRealTimers()
})

describe('a keypress asks, from the last status', () => {
  const off = { ...armed }
  const live = {
    webStreamingActive: true,
    rtspStreamingActive: true,
    rtmpActive: true,
  }

  it('a live lane stops', () => {
    for (const lane of ['web', 'rtsp', 'rtmp'] as const) {
      expect(toggleVerdict(lane, { ...off, ...live }), lane).toBe('stop')
    }
  })

  it('an armed lane that is not live starts', () => {
    for (const lane of ['web', 'rtsp', 'rtmp'] as const) {
      expect(toggleVerdict(lane, off), lane).toBe('start')
    }
  })

  it('a lane that is neither live nor armed ignores the key — there is nothing to start', () => {
    const disabled = { webStreamingEnabled: false, rtspEnabled: false, rtmpEnabled: false }
    for (const lane of ['web', 'rtsp', 'rtmp'] as const) {
      expect(toggleVerdict(lane, { ...off, ...disabled }), lane).toBe('none')
    }
  })

  it('each lane reads its own flags and no others', () => {
    // The web stream is live, RTSP is switched off in the settings.
    const status = { ...off, webStreamingActive: true, rtspEnabled: false }
    expect(toggleVerdict('web', status)).toBe('stop')
    expect(toggleVerdict('rtsp', status)).toBe('none')
    expect(toggleVerdict('rtmp', status)).toBe('start')
  })

  it('a device too old for the RTMP fields has no RTMP lane to start', () => {
    expect(toggleVerdict('rtmp', { ...off, rtmpEnabled: undefined, rtmpActive: undefined })).toBe('none')
  })

  it('no status yet is no verdict', () => {
    expect(toggleVerdict('web', undefined)).toBe('none')
  })
})

describe('what counts as the device confirming it', () => {
  const off = { ...armed, webStreamingActive: false }
  const on = { ...armed, webStreamingActive: true }

  it('a status that repeats the remembered state is not an answer', () => {
    // Every poll between the keypress and the device's change looks like this.
    expect(toggleConfirmed({ lane: 'web', before: false }, off)).toBe(false)
    expect(toggleConfirmed({ lane: 'web', before: true }, on)).toBe(false)
  })

  it('the state moving off it is', () => {
    expect(toggleConfirmed({ lane: 'web', before: false }, on)).toBe(true)
    expect(toggleConfirmed({ lane: 'web', before: true }, off)).toBe(true)
  })

  it('a change on another lane is no answer either', () => {
    // RTSP armed and off, while the web stream comes on.
    expect(toggleConfirmed({ lane: 'rtsp', before: false }, { ...off, ...on, rtspEnabled: true, rtspStreamingActive: false })).toBe(false)
    expect(toggleConfirmed({ lane: 'rtsp', before: false }, { ...off, ...on, rtspEnabled: true, rtspStreamingActive: true })).toBe(true)
  })

  it('no status at all confirms nothing', () => {
    expect(toggleConfirmed({ lane: 'web', before: false }, undefined)).toBe(false)
  })
})

describe('the answer in the store', () => {
  it('nothing is said until something is', () => {
    expect(streamToggleNotice()).toBeNull()
    announceStreamToggle('rtmp', false)
    expect(streamToggleNotice()).toEqual({ lane: 'rtmp', on: false })
  })

  it('the same verdict twice in a row is still news: a new object each time', () => {
    // A value-equal object would be one unchanged signal, and nothing redraws.
    createRoot((dispose) => {
      let reads = 0
      createComputed(() => {
        streamToggleNotice()
        reads += 1
      })
      announceStreamToggle('web', true)
      announceStreamToggle('web', true)
      expect(reads).toBe(3)
      dispose()
    })
  })

  it('the answer goes away by itself', () => {
    vi.useFakeTimers()
    announceStreamToggle('web', true)
    vi.advanceTimersByTime(STREAM_TOGGLE_NOTICE_MS - 1)
    expect(streamToggleNotice()).toEqual({ lane: 'web', on: true })
    vi.advanceTimersByTime(1)
    expect(streamToggleNotice()).toBeNull()
  })

  it('a new answer restarts the clock: the old answer cannot take it down', () => {
    vi.useFakeTimers()
    announceStreamToggle('web', true)
    vi.advanceTimersByTime(STREAM_TOGGLE_NOTICE_MS - 500)
    announceStreamToggle('rtsp', true)
    // When the first answer would have gone.
    vi.advanceTimersByTime(STREAM_TOGGLE_NOTICE_MS - 500)
    expect(streamToggleNotice()).toEqual({ lane: 'rtsp', on: true })
    vi.advanceTimersByTime(500)
    expect(streamToggleNotice()).toBeNull()
  })
})
