// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import {
  PLAYER_MODE_STORAGE_KEY,
  bestPlayerMode,
  createPlayerModePrefs,
  initialPlayerMode,
  parsePlayerMode,
  playerModeStore,
  resetPlayerModeStoreForTests,
} from './playerModeStore'

// The remembered preview stream (issue #41), pinned where it is pure: what
// counts as a remembered choice, which rung a visit starts on, and that only
// what was handed to `remember` ever reaches storage.

const ALL = { whep: true, h264: true, hls: true }
const NONE = { whep: false, h264: false, hls: false }

describe('parsePlayerMode', () => {
  it('each rung of the ladder is a choice', () => {
    expect(parsePlayerMode('whep')).toBe('whep')
    expect(parsePlayerMode('h264')).toBe('h264')
    expect(parsePlayerMode('mjpeg')).toBe('mjpeg')
    expect(parsePlayerMode('hls')).toBe('hls')
  })

  it('nothing else is: no value, an empty one, an unknown one, a wrong case', () => {
    expect(parsePlayerMode(null)).toBeNull()
    expect(parsePlayerMode('')).toBeNull()
    expect(parsePlayerMode('webm')).toBeNull()
    expect(parsePlayerMode('WHEP')).toBeNull()
  })
})

describe('the rung a visit starts on', () => {
  it('with nothing remembered, the best rung this browser can run', () => {
    expect(initialPlayerMode(null, ALL)).toBe('whep')
    expect(initialPlayerMode(null, { ...ALL, whep: false })).toBe('h264')
    expect(initialPlayerMode(null, { ...ALL, whep: false, h264: false })).toBe('mjpeg')
    expect(bestPlayerMode(NONE)).toBe('mjpeg')
  })

  it('the remembered rung, wherever this browser can run it', () => {
    for (const mode of ['whep', 'h264', 'mjpeg', 'hls'] as const) {
      expect(initialPlayerMode(mode, ALL), mode).toBe(mode)
    }
    // MJPEG asks nothing of the browser.
    expect(initialPlayerMode('mjpeg', NONE)).toBe('mjpeg')
  })

  it('a remembered rung this browser can no longer run gives way to the best one', () => {
    expect(initialPlayerMode('whep', { ...ALL, whep: false })).toBe('h264')
    expect(initialPlayerMode('hls', { ...ALL, hls: false })).toBe('whep')
    expect(initialPlayerMode('h264', NONE)).toBe('mjpeg')
  })
})

describe('the store', () => {
  it('reads what this browser already chose', () => {
    const store = createPlayerModePrefs({ get: () => 'mjpeg', set: () => {} })
    expect(store.remembered()).toBe('mjpeg')
  })

  it('an unreadable stored value is no choice', () => {
    const store = createPlayerModePrefs({ get: () => 'webm', set: () => {} })
    expect(store.remembered()).toBeNull()
  })

  it('remember keeps the choice and writes it', () => {
    const written: string[] = []
    const store = createPlayerModePrefs({ get: () => null, set: (value) => written.push(value) })
    store.remember('hls')
    expect(store.remembered()).toBe('hls')
    expect(written).toEqual(['hls'])
    store.remember('h264')
    expect(store.remembered()).toBe('h264')
    expect(written).toEqual(['hls', 'h264'])
  })

  it('a storage that refuses the write still keeps the choice for the session', () => {
    const store = createPlayerModePrefs({
      get: () => null,
      set: () => { throw new Error('QuotaExceededError') },
    })
    store.remember('mjpeg')
    expect(store.remembered()).toBe('mjpeg')
  })

  it('the app-wide store lives in localStorage, under its own key', () => {
    localStorage.setItem(PLAYER_MODE_STORAGE_KEY, 'hls')
    resetPlayerModeStoreForTests()
    expect(playerModeStore().remembered()).toBe('hls')
    playerModeStore().remember('whep')
    expect(localStorage.getItem(PLAYER_MODE_STORAGE_KEY)).toBe('whep')
    resetPlayerModeStoreForTests()
    expect(playerModeStore().remembered()).toBe('whep')
    localStorage.removeItem(PLAYER_MODE_STORAGE_KEY)
    resetPlayerModeStoreForTests()
  })
})
