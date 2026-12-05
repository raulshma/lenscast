import { afterEach, describe, expect, it } from 'vitest'
import {
  motionOverlayHeld,
  motionOverlayRequested,
  motionOverlayShown,
  resetMotionOverlayStoreForTests,
  setMotionOverlay,
  toggleMotionOverlay,
} from './motionOverlayStore'
import { endZoneEdit, resetMaskEditStoreForTests, startMaskEdit, startMotionEdit } from './maskEditStore'

// The overlay's switch, and the second hand that asks for it: a motion-zone
// edit, which has the cells on its own for as long as it runs.

afterEach(() => {
  resetMotionOverlayStoreForTests()
  resetMaskEditStoreForTests()
})

describe('motionOverlayStore', () => {
  it('is off until asked for, and stays on until asked off', () => {
    expect(motionOverlayRequested()).toBe(false)
    expect(motionOverlayShown()).toBe(false)

    toggleMotionOverlay()
    expect(motionOverlayRequested()).toBe(true)
    expect(motionOverlayShown()).toBe(true)

    toggleMotionOverlay()
    expect(motionOverlayRequested()).toBe(false)

    setMotionOverlay(true)
    expect(motionOverlayRequested()).toBe(true)
    setMotionOverlay(false)
    expect(motionOverlayRequested()).toBe(false)
  })

  it('a motion-zone edit has the overlay on its own, and gives it back when it ends', () => {
    startMotionEdit()
    expect(motionOverlayHeld()).toBe(true)
    expect(motionOverlayRequested()).toBe(false)
    expect(motionOverlayShown()).toBe(true)

    endZoneEdit()
    expect(motionOverlayHeld()).toBe(false)
    expect(motionOverlayShown()).toBe(false)
  })

  it('the two hands are independent: the switch survives an edit that starts and ends around it', () => {
    setMotionOverlay(true)
    startMotionEdit()
    expect(motionOverlayShown()).toBe(true)

    endZoneEdit()
    expect(motionOverlayHeld()).toBe(false)
    expect(motionOverlayRequested()).toBe(true)
    expect(motionOverlayShown()).toBe(true)
  })

  it('a privacy-mask edit does not ask for it', () => {
    startMaskEdit()
    expect(motionOverlayHeld()).toBe(false)
    expect(motionOverlayShown()).toBe(false)
  })
})
