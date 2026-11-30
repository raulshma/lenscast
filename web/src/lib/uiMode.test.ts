import { describe, expect, it } from 'vitest'
import { createUiMode, otherUiMode, parseUiMode } from './uiMode'

describe('parseUiMode', () => {
  it('defaults to the console for null, empty, and unknown values', () => {
    expect(parseUiMode(null)).toBe('next')
    expect(parseUiMode('')).toBe('next')
    expect(parseUiMode('garbage')).toBe('next')
    expect(parseUiMode('next')).toBe('next')
  })

  it('honors an explicitly stored classic choice', () => {
    expect(parseUiMode('classic')).toBe('classic')
  })
})

describe('otherUiMode', () => {
  it('swaps the modes both ways', () => {
    expect(otherUiMode('classic')).toBe('next')
    expect(otherUiMode('next')).toBe('classic')
  })
})

describe('createUiMode', () => {
  it('reads an explicitly stored classic mode over the default', () => {
    const store = createUiMode({ get: () => 'classic', set: () => {} })
    expect(store.mode()).toBe('classic')
  })

  it('persists set() and updates the signal', () => {
    const written: string[] = []
    const store = createUiMode({ get: () => null, set: (v) => written.push(v) })
    store.set('classic')
    expect(store.mode()).toBe('classic')
    expect(written).toEqual(['classic'])
    store.set('next')
    expect(store.mode()).toBe('next')
    expect(written).toEqual(['classic', 'next'])
  })

  it('toggle flips the mode and persists it', () => {
    const written: string[] = []
    const store = createUiMode({ get: () => null, set: (v) => written.push(v) })
    store.toggle()
    expect(store.mode()).toBe('classic')
    expect(written).toEqual(['classic'])
    store.toggle()
    expect(store.mode()).toBe('next')
    expect(written).toEqual(['classic', 'next'])
  })

  it('keeps the in-memory switch working when storage throws', () => {
    const store = createUiMode({
      get: () => null,
      set: () => {
        throw new Error('quota exceeded')
      },
    })
    store.set('classic')
    expect(store.mode()).toBe('classic')
  })
})
