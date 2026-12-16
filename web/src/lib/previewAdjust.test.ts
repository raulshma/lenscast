import { describe, expect, it } from 'vitest'
import {
  DEFAULT_PREVIEW_ADJUST,
  GAMMA_FILTER_ID,
  clampGamma,
  clampVolume,
  gammaCssFilter,
  gammaExponent,
  gammaIsNeutral,
  parsePreviewAdjust,
  serializePreviewAdjust,
  stepGamma,
  stepVolume,
  toggledMute,
} from './previewAdjust'
import { gammaForSwipe, swipeTargetForX, volumeForSwipe } from './previewSwipe'

describe('gamma grid', () => {
  it('clamps to 0.50–2.00 and rounds to 0.05 steps', () => {
    expect(clampGamma(1)).toBe(1)
    expect(clampGamma(1.02)).toBe(1)
    expect(clampGamma(1.03)).toBe(1.05)
    expect(clampGamma(0)).toBe(0.5)
    expect(clampGamma(99)).toBe(2)
    expect(clampGamma(1.1500000000000001)).toBe(1.15)
  })

  it('non-finite is neutral, never a wedge', () => {
    expect(clampGamma(Number.NaN)).toBe(1)
    expect(clampGamma(Number.POSITIVE_INFINITY)).toBe(1)
    expect(clampVolume(Number.NaN)).toBe(1)
  })

  it('a key press travels one step; holding repeats into a ramp to the bound', () => {
    expect(stepGamma(1, 1)).toBe(1.05)
    expect(stepGamma(1, -1)).toBe(0.95)
    expect(stepGamma(1, 40)).toBe(2)
    expect(stepGamma(2, 1)).toBe(2)
  })

  it('higher gamma is the shadow-lifting exponent: out = in^(1/γ)', () => {
    expect(gammaExponent(1)).toBe(1)
    expect(gammaExponent(2)).toBe(0.5)
    expect(gammaExponent(0.5)).toBe(2)
    expect(gammaIsNeutral(1)).toBe(true)
    expect(gammaIsNeutral(1.05)).toBe(false)
  })

  it('neutral carries no filter at all; anything else references the one SVG filter', () => {
    expect(gammaCssFilter(1)).toBe('none')
    expect(gammaCssFilter(1.4)).toBe(`url(#${GAMMA_FILTER_ID})`)
    expect(gammaCssFilter(0.6)).toBe(`url(#${GAMMA_FILTER_ID})`)
  })
})

describe('volume grid and the mute memory', () => {
  it('clamps to 0–100% in 5% steps', () => {
    expect(clampVolume(0.52)).toBe(0.5)
    expect(clampVolume(0.53)).toBe(0.55)
    expect(clampVolume(-1)).toBe(0)
    expect(clampVolume(2)).toBe(1)
    expect(stepVolume(0, 1)).toBe(0.05)
    expect(stepVolume(0.05, -1)).toBe(0)
    expect(stepVolume(1, 1)).toBe(1)
  })

  it('mute remembers the silenced level and unmute returns to it', () => {
    expect(toggledMute(0.6, 1)).toEqual({ volume: 0, lastVolume: 0.6 })
    expect(toggledMute(0, 0.6)).toEqual({ volume: 0.6, lastVolume: 0.6 })
  })

  it('unmute with nothing remembered left sounds at full', () => {
    expect(toggledMute(0, 0)).toEqual({ volume: 1, lastVolume: 0 })
  })
})

describe('parsePreviewAdjust', () => {
  it('reads what serializePreviewAdjust writes, clamped', () => {
    const stored = serializePreviewAdjust({ gamma: 1.4, volume: 0.3, lastVolume: 0.8 })
    expect(parsePreviewAdjust(stored)).toEqual({ gamma: 1.4, volume: 0.3, lastVolume: 0.8 })
    expect(parsePreviewAdjust('{"gamma":99,"volume":-1,"lastVolume":0.52}')).toEqual({ gamma: 2, volume: 0, lastVolume: 0.5 })
  })

  it('absent, corrupt and half-written documents are the defaults, field by field', () => {
    expect(parsePreviewAdjust(null)).toEqual(DEFAULT_PREVIEW_ADJUST)
    expect(parsePreviewAdjust('{not json')).toEqual(DEFAULT_PREVIEW_ADJUST)
    expect(parsePreviewAdjust('42')).toEqual(DEFAULT_PREVIEW_ADJUST)
    expect(parsePreviewAdjust('{"gamma":1.5}')).toEqual({ gamma: 1.5, volume: 1, lastVolume: 1 })
    expect(parsePreviewAdjust('{"gamma":"dark","volume":null}')).toEqual(DEFAULT_PREVIEW_ADJUST)
  })

  it('a remembered mute survives: stored 0 volume stays 0 with its memory', () => {
    expect(parsePreviewAdjust('{"gamma":1,"volume":0,"lastVolume":0.45}')).toEqual({ gamma: 1, volume: 0, lastVolume: 0.45 })
  })
})

describe('the fullscreen swipe map', () => {
  it('the left half is gamma, the right half volume, the midline volume', () => {
    expect(swipeTargetForX(0, 200)).toBe('gamma')
    expect(swipeTargetForX(99, 200)).toBe('gamma')
    expect(swipeTargetForX(100, 200)).toBe('volume')
    expect(swipeTargetForX(199, 200)).toBe('volume')
  })

  it('a full-height swipe spans the whole range from the anchored start', () => {
    expect(gammaForSwipe(1, -400, 400)).toBe(2) // a screen up: 1 + 1.5, clamped
    expect(gammaForSwipe(1, 400, 400)).toBe(0.5)
    expect(gammaForSwipe(1.5, -200, 400)).toBe(2) // 1.5 + 0.75, clamped
    expect(gammaForSwipe(1, -100, 400)).toBe(1.4) // 1 + 0.375, rounded to the grid
    expect(volumeForSwipe(0.5, -400, 400)).toBe(1)
    expect(volumeForSwipe(0.5, 400, 400)).toBe(0)
    expect(volumeForSwipe(0.5, -100, 400)).toBe(0.75)
  })

  it('up is up for both: gamma rises (brighter shadows) and volume rises', () => {
    expect(gammaForSwipe(1, -40, 400)).toBeGreaterThan(1)
    expect(volumeForSwipe(0.5, -40, 400)).toBeGreaterThan(0.5)
  })

  it('a boxless stage (height 0) holds the anchored value', () => {
    expect(gammaForSwipe(1.3, -100, 0)).toBe(1.3)
    expect(volumeForSwipe(0.5, -100, 0)).toBe(0.5)
  })
})
