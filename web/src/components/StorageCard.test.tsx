// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../contract/settings.json'
import { API_DEFAULTS } from '../api/defaults'
import { getGallery, getSystemInfo } from '../api/client'
import type { AllSettings } from '../types'
import StorageCard from './StorageCard'

vi.mock('../api/client', () => ({ getGallery: vi.fn(), getSystemInfo: vi.fn() }))

function cloneSettings(): AllSettings {
  return structuredClone(settingsFixture) as unknown as AllSettings
}

/** The classic card labels its controls with spans, so the ids are the handle. */
function field(id: string): { label: string; shown: string; input: HTMLInputElement } {
  const input = document.getElementById(id) as HTMLInputElement | null
  if (!input) throw new Error(`missing #${id}`)
  const group = input.closest('.field-group') as HTMLElement
  return {
    label: group.querySelector('.field-label')?.textContent ?? '',
    shown: group.querySelector('.field-value')?.textContent ?? '',
    input,
  }
}

function noop() {}

/** The three retention windows: one field each, on its own settings key. */
const WINDOWS = [
  { id: 'capture-retention-days', label: 'Keep Captures (days)', key: 'captureRetentionDays' },
  { id: 'event-retention-days', label: 'Keep Detection Events (days)', key: 'eventRetentionDays' },
  { id: 'stats-retention-days', label: 'Keep Statistics (days)', key: 'statsRetentionDays' },
] as const

beforeEach(() => {
  // The forecast's two fetches stay in flight: the retention fields are under test.
  vi.mocked(getGallery).mockImplementation(() => new Promise<never>(() => {}))
  vi.mocked(getSystemInfo).mockImplementation(() => new Promise<never>(() => {}))
})

afterEach(cleanup)

describe('StorageCard retention windows', () => {
  it('gives each window its own labelled input, showing the window in force', () => {
    const settings = cloneSettings()
    settings.streaming.captureRetentionDays = 7
    settings.streaming.eventRetentionDays = 14
    settings.streaming.statsRetentionDays = 30

    render(() => (
      <StorageCard settings={() => settings} updateStreamingAndSave={noop} updateStreamingDebounced={noop} />
    ))

    for (const window of WINDOWS) {
      const { label, shown, input } = field(window.id)
      expect(label, window.id).toBe(window.label)
      expect(shown, window.id).toBe(String(settings.streaming[window.key]))
      expect(input.value, window.id).toBe(String(settings.streaming[window.key]))
      expect(input.type).toBe('number')
      expect(input.min).toBe(String(API_DEFAULTS.retentionMinDays))
      expect(input.max).toBe(String(API_DEFAULTS.retentionMaxDays))
    }
  })

  it('a typed window saves on its own settings key, clamped — and text that is not a whole number saves nothing', () => {
    const settings = cloneSettings()
    const debounced: Array<Partial<AllSettings['streaming']>> = []

    render(() => (
      <StorageCard settings={() => settings} updateStreamingAndSave={noop} updateStreamingDebounced={(patch) => debounced.push(patch)} />
    ))

    fireEvent.input(field('capture-retention-days').input, { target: { value: '12' } })
    fireEvent.input(field('event-retention-days').input, { target: { value: '999' } })
    fireEvent.input(field('stats-retention-days').input, { target: { value: '30' } })
    // The half of a number still being typed, and a cleared box.
    fireEvent.input(field('stats-retention-days').input, { target: { value: '-' } })
    fireEvent.input(field('capture-retention-days').input, { target: { value: '' } })

    expect(debounced).toEqual([
      { captureRetentionDays: 12 },
      { eventRetentionDays: API_DEFAULTS.retentionMaxDays },
      { statsRetentionDays: 30 },
    ])
  })

  it('before the settings arrive every window shows its default', () => {
    render(() => <StorageCard settings={() => null} updateStreamingAndSave={noop} updateStreamingDebounced={noop} />)

    for (const window of WINDOWS) {
      const { shown, input } = field(window.id)
      expect(shown, window.id).toBe(String(API_DEFAULTS[window.key]))
      expect(input.value, window.id).toBe(String(API_DEFAULTS[window.key]))
    }
  })

  it('a window that changes under the card follows it', () => {
    const [settings, setSettings] = createSignal(cloneSettings())
    render(() => <StorageCard settings={settings} updateStreamingAndSave={noop} updateStreamingDebounced={noop} />)
    expect(field('capture-retention-days').shown).toBe(String(settings().streaming.captureRetentionDays))

    setSettings({ ...settings(), streaming: { ...settings().streaming, captureRetentionDays: 21 } })

    expect(field('capture-retention-days').shown).toBe('21')
    expect(field('capture-retention-days').input.value).toBe('21')
  })
})
