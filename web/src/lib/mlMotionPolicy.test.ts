import { describe, expect, it } from 'vitest'
import { mlMotionState, mlSwitchPatch } from './mlMotionPolicy'

/**
 * The one rule both dashboard skins and the device's settings screen write
 * object detection's switch by (issue #42; `capture/MlMotionPolicy.kt` is
 * this file's twin): the gate is a filter on motion, so its switch on with
 * motion off brings motion on, and motion off under it is a pause.
 */
describe('mlMotionState (issue #42)', () => {
  it('reads active only with both switches on', () => {
    expect(mlMotionState(false, false)).toEqual({ mlOn: false, motionOn: false, active: false, inactive: false })
    expect(mlMotionState(false, true)).toEqual({ mlOn: false, motionOn: true, active: false, inactive: false })
    expect(mlMotionState(true, true)).toEqual({ mlOn: true, motionOn: true, active: true, inactive: false })
  })

  it('reads on but inactive with motion off under the switch', () => {
    expect(mlMotionState(true, false)).toEqual({ mlOn: true, motionOn: false, active: false, inactive: true })
  })
})

describe('mlSwitchPatch (issue #42)', () => {
  it('switching on with motion off brings motion on in the same write', () => {
    expect(mlSwitchPatch(true, false)).toEqual({ mlDetectionEnabled: true, motionDetectionEnabled: true })
  })

  it('writes the switch alone with motion on', () => {
    expect(mlSwitchPatch(true, true)).toEqual({ mlDetectionEnabled: true })
  })

  it('switching off never touches motion, whichever way it stands', () => {
    expect(mlSwitchPatch(false, false)).toEqual({ mlDetectionEnabled: false })
    expect(mlSwitchPatch(false, true)).toEqual({ mlDetectionEnabled: false })
  })
})
