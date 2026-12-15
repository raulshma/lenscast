// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import {
  GALLERY_DENSITY_STORAGE_KEY,
  createGalleryDensityPrefs,
  parseGalleryDensity,
} from './galleryDensity'

// The density preference is pure parse + remember-what-was-handed-to-set:
// anything unrecognized reads as the default, and only an explicit set
// reaches storage (the playerMode precedent).
describe('parseGalleryDensity', () => {
  it('honors s and l, defaults everything else to m', () => {
    expect(parseGalleryDensity('s')).toBe('s')
    expect(parseGalleryDensity('l')).toBe('l')
    expect(parseGalleryDensity('m')).toBe('m')
    expect(parseGalleryDensity(null)).toBe('m')
    expect(parseGalleryDensity('')).toBe('m')
    expect(parseGalleryDensity('S')).toBe('m')
    expect(parseGalleryDensity('huge')).toBe('m')
  })
})

describe('the density store', () => {
  it('reads the stored choice and writes only explicit sets', () => {
    const written: string[] = []
    const store = createGalleryDensityPrefs({
      get: () => 'l',
      set: (v) => written.push(v),
    })
    expect(store.get()).toBe('l')
    expect(written).toEqual([])

    store.set('s')
    expect(store.get()).toBe('s')
    expect(written).toEqual(['s'])
  })

  it('keeps the in-session choice when storage throws', () => {
    const store = createGalleryDensityPrefs({
      get: () => null,
      set: () => { throw new Error('quota') },
    })
    store.set('l')
    expect(store.get()).toBe('l')
  })

  it('the storage key matches the other lenscast.* prefs', () => {
    expect(GALLERY_DENSITY_STORAGE_KEY).toBe('lenscast.galleryDensity')
  })
})
