// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../../../contract/settings.json'
import { en } from '../../../i18n/en'
import { resetMaskEditStoreForTests, zoneEditActive } from '../../../lib/maskEditStore'
import type { AllSettings, DeviceStatus } from '../../../types'
import type { NextState } from '../NextState'
import DetectionView from './DetectionView'

// The Detection view as the Security panel's host: what the view owes the
// panel is its verdict — read-only or not — through the inspector-section
// context, as the Live view does for its decks. The stats and the
// automation panel poll and fetch, so they are stood in for by marked
// elements; the Security panel is the real one. (The journal lives in
// Logs now — its own suite pins it there.)

// (vi.mock is hoisted above everything else, so the helper has to be hoisted with it.)
const { standIn } = vi.hoisted(() => ({
  standIn: (id: string) => () => <div data-testid={id} />,
}))

vi.mock('./detection/StatsPanel', () => ({ default: standIn('stats') }))
vi.mock('./detection/AutomationPanel', () => ({ default: standIn('automation') }))

const streamStatus = (on: boolean): DeviceStatus =>
  ({ streaming: { webStreamingActive: on, isActive: on } }) as unknown as DeviceStatus

function fixtureState(opts: { viewer?: boolean; streamOn?: boolean; settingsLoaded?: boolean } = {}) {
  const doc = (): AllSettings =>
    ({
      ...settingsFixture,
      streaming: { ...settingsFixture.streaming, motionDetectionEnabled: true, motionZones: [] },
    }) as unknown as AllSettings
  const [settings, setSettings] = createSignal<AllSettings | null>(opts.settingsLoaded === false ? null : doc())
  const updateStreamingAndSave = vi.fn()
  const updateStreamingDebounced = vi.fn()
  const state = {
    settings,
    status: () => streamStatus(opts.streamOn ?? true),
    updateStreamingAndSave,
    updateStreamingDebounced,
    isViewer: () => opts.viewer ?? false,
  } as unknown as NextState
  return { state, setSettings, updateStreamingAndSave, updateStreamingDebounced }
}

const motionSwitch = () => screen.getByRole('checkbox', { name: en['security.motion'] }) as HTMLInputElement
const editZones = () => screen.getByRole('button', { name: en['security.editZones'] }) as HTMLButtonElement

beforeEach(() => {
  resetMaskEditStoreForTests()
})

afterEach(() => {
  cleanup()
  resetMaskEditStoreForTests()
})

describe('DetectionView — the stacked order is stats, automation, security', () => {
  it('DOM order is stats → automation → security (the narrow layout reads in this order)', () => {
    const { state } = fixtureState()
    render(() => <DetectionView state={state} />)
    const stats = screen.getByTestId('stats')
    const automation = screen.getByTestId('automation')
    expect(stats.compareDocumentPosition(automation) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    expect(automation.compareDocumentPosition(motionSwitch()) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
  })
})

describe('DetectionView — the Security panel takes its verdict from the view', () => {
  it('an operator: the motion switch flips and saves, and "Edit zones" is on offer', () => {
    const { state, updateStreamingAndSave } = fixtureState()
    render(() => <DetectionView state={state} />)

    expect(screen.getByTestId('stats')).toBeTruthy()
    expect(motionSwitch().disabled).toBe(false)
    fireEvent.click(motionSwitch())
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ motionDetectionEnabled: false })
    expect(editZones().disabled).toBe(false)
  })

  it('a viewer: every control is disabled, and a click saves nothing and arms nothing', () => {
    // The stream is on, so the web stream is not what keeps "Edit zones" down.
    const { state, updateStreamingAndSave, updateStreamingDebounced } = fixtureState({ viewer: true, streamOn: true })
    render(() => <DetectionView state={state} />)

    expect(motionSwitch().disabled).toBe(true)
    expect(editZones().disabled).toBe(true)
    expect((screen.getByRole('slider', { name: en['security.sensitivity'] }) as HTMLInputElement).disabled).toBe(true)

    fireEvent.click(motionSwitch())
    fireEvent.click(editZones())
    expect(updateStreamingAndSave).not.toHaveBeenCalled()
    expect(updateStreamingDebounced).not.toHaveBeenCalled()
    expect(zoneEditActive()).toBe(false)
  })

  it('hides nothing: this surface has no hidden-items list of its own', () => {
    const { state } = fixtureState()
    render(() => <DetectionView state={state} />)
    // Items a Live operator may have hidden from their inspector are all here.
    expect(motionSwitch()).toBeTruthy()
    expect(screen.getByRole('checkbox', { name: en['security.sound'] })).toBeTruthy()
  })

  it('the panel waits for the settings like the rest of the view', () => {
    const { state, setSettings } = fixtureState({ settingsLoaded: false })
    render(() => <DetectionView state={state} />)
    expect(screen.queryByRole('checkbox', { name: en['security.motion'] })).toBeNull()
    expect(document.querySelector('.nx-detect-loading')).not.toBeNull()

    setSettings({
      ...settingsFixture,
      streaming: { ...settingsFixture.streaming, motionDetectionEnabled: true },
    } as unknown as AllSettings)
    expect(motionSwitch()).toBeTruthy()
    expect(document.querySelector('.nx-detect-loading')).toBeNull()
  })
})
