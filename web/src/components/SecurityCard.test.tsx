// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../contract/settings.json'
import { en } from '../i18n/en'
import type { AllSettings } from '../types'
import { describeAddZoneOverInsecureOrigin } from '../testing/addZone'
import SecurityCard from './SecurityCard'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

// The issue-#28 regression (Add zone over plain http) is stated once for both
// Detection surfaces in testing/addZone; this file wires it to the classic card.
describeAddZoneOverInsecureOrigin('SecurityCard', (props) => render(() => <SecurityCard {...props} />))

// Object detection is a filter on motion (lib/mlMotionPolicy, issue #42): the
// gate's switch on with motion off brings motion on in the same write, and
// motion off under it leaves it on but inactive. The rule is the form's
// (useSecurityForm.test); what this file owns is the classic skin around it —
// the switch's write, what stands under it while the gate is inactive, and
// the way out.
function settings(streaming: Partial<AllSettings['streaming']> = {}): AllSettings {
  return { ...settingsFixture, streaming: { ...settingsFixture.streaming, ...streaming } } as unknown as AllSettings
}

function mount(streaming: Partial<AllSettings['streaming']> = {}) {
  const updateStreamingAndSave = vi.fn()
  const updateStreamingDebounced = vi.fn()
  const [state, setState] = createSignal(settings(streaming))
  render(() => (
    <SecurityCard
      settings={state}
      status={() => null}
      updateStreamingAndSave={updateStreamingAndSave}
      updateStreamingDebounced={updateStreamingDebounced}
    />
  ))
  return { updateStreamingAndSave, updateStreamingDebounced, setState }
}

describe('SecurityCard — object detection and motion (issue #42)', () => {
  const gateOn = { mlDetectionEnabled: true }
  const motionOff = { motionDetectionEnabled: false }
  /** The element an id names — asserted present, so a missing one fails here and not as a TypeError. */
  const byId = <T extends Element>(id: string): T => {
    const found = document.getElementById(id)
    expect(found, `no #${id} on the card`).not.toBeNull()
    return found as unknown as T
  }

  it('switching object detection on with motion off brings motion on in the same write', () => {
    const { updateStreamingAndSave } = mount({ ...motionOff, mlDetectionEnabled: false })

    fireEvent.click(byId<HTMLInputElement>('ml-detection-toggle'))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ mlDetectionEnabled: true, motionDetectionEnabled: true })
  })

  it('switching it on with motion already on writes the switch alone', () => {
    const { updateStreamingAndSave } = mount({ motionDetectionEnabled: true, mlDetectionEnabled: false })

    fireEvent.click(byId<HTMLInputElement>('ml-detection-toggle'))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ mlDetectionEnabled: true })
  })

  it('switching it off writes the switch alone — motion stays as it stands', () => {
    const { updateStreamingAndSave } = mount({ ...motionOff, ...gateOn })

    fireEvent.click(byId<HTMLInputElement>('ml-detection-toggle'))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ mlDetectionEnabled: false })
  })

  it('motion’s switch writes motion alone — under the gate, the preference stands through the pause', () => {
    const { updateStreamingAndSave } = mount({ motionDetectionEnabled: true, ...gateOn })

    fireEvent.click(byId<HTMLInputElement>('motion-toggle'))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ motionDetectionEnabled: false })
  })

  it('with the gate off, the description still explains the switch and the gate’s settings stand disabled', () => {
    mount({ ...motionOff, mlDetectionEnabled: false })

    expect(screen.getByText(en['security.mlDesc'])).toBeTruthy()
    expect(screen.queryByText(en['security.mlInactive'])).toBeNull()
    expect(document.getElementById('ml-turn-motion-on')).toBeNull()
    expect(byId<HTMLInputElement>('ml-min-score-slider').disabled).toBe(true)
  })

  it('with the gate running, the description stands and its settings are live', () => {
    mount({ motionDetectionEnabled: true, ...gateOn })

    expect(screen.getByText(en['security.mlDesc'])).toBeTruthy()
    expect(screen.queryByText(en['security.mlInactive'])).toBeNull()
    expect(byId<HTMLInputElement>('ml-min-score-slider').disabled).toBe(false)
    expect(byId<HTMLInputElement>('ml-person-toggle').disabled).toBe(false)
    expect(byId<HTMLInputElement>('ml-vehicles-toggle').disabled).toBe(false)
  })

  it('motion off under the gate swaps the description for a warning that carries the way out', () => {
    const { updateStreamingAndSave } = mount({ ...motionOff, ...gateOn })

    const banner = byId<HTMLButtonElement>('ml-turn-motion-on').closest('.status-banner')!
    expect(banner.classList.contains('status-banner-warning')).toBe(true)
    expect(banner.classList.contains('stream-mode-hint-with-action')).toBe(true)
    expect(banner.getAttribute('role')).toBe('note')
    expect(banner.getAttribute('aria-live')).toBe('polite')
    expect(banner.textContent).toContain(en['security.mlInactive'])
    // The description it stands in for is gone: one sentence, not two.
    expect(screen.queryByText(en['security.mlDesc'])).toBeNull()
    // Where the description stood — the switch's own banner.
    expect(banner.previousElementSibling!.textContent).toContain(en['security.ml'])

    fireEvent.click(byId<HTMLButtonElement>('ml-turn-motion-on'))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ motionDetectionEnabled: true })
  })

  it('while the gate is on but inactive its settings stand disabled, and the model download stays open', () => {
    mount({ ...motionOff, ...gateOn })

    expect(byId<HTMLInputElement>('ml-min-score-slider').disabled).toBe(true)
    expect(byId<HTMLInputElement>('ml-person-toggle').disabled).toBe(true)
    expect(byId<HTMLInputElement>('ml-pets-toggle').disabled).toBe(true)
    expect(byId<HTMLInputElement>('ml-vehicles-toggle').disabled).toBe(true)
    expect(byId<HTMLButtonElement>('ml-model-download').disabled).toBe(false)
  })
})

// jsdom lays nothing out, so where the warning's verb sits is pinned where it
// is written: App.css.
describe('the warning’s layout, as written in App.css', () => {
  const css = readFileSync(resolve(process.cwd(), 'src/App.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')
  const body = (selector: string): string => {
    const found = [...css.matchAll(/([^{}]+)\{([^{}]*)\}/g)].find((match) => match[1].trim() === selector)
    expect(found, `no rule for ${selector} in App.css`).toBeDefined()
    return found![2]
  }

  it('the verb sits at the right, the banner wraps under it when there is no room, and the sentence keeps the hint’s size', () => {
    const banner = body('.stream-mode-hint-with-action')
    expect(banner).toMatch(/flex-wrap:\s*wrap/)
    expect(banner).toMatch(/align-items:\s*center/)
    expect(body('.stream-mode-hint-with-action > span:nth-child(2)')).toMatch(/font-size:\s*11px/)

    const verb = body('.stream-mode-hint-with-action > .action-btn')
    expect(verb).toMatch(/margin-left:\s*auto/)
    expect(verb).toMatch(/flex-shrink:\s*0/)
  })
})
