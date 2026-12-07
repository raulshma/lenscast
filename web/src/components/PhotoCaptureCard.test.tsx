// @vitest-environment jsdom
import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../contract/settings.json'
import statusFixture from '../../contract/status.json'
import type { AllSettings, DeviceStatus } from '../types'
import PhotoCaptureCard from './PhotoCaptureCard'

const UNSUPPORTED = 'This camera does not support RAW+JPEG; captures save as JPEG.'
const ENCRYPTED = 'With capture encryption on, only the JPEG is kept; the RAW (DNG) file is not saved.'
const CROP = '16:9 saves a wide crop of the sensor; 4:3 uses the whole sensor.'

function cloneSettings(): AllSettings {
  return structuredClone(settingsFixture) as unknown as AllSettings
}

function cloneStatus(): DeviceStatus {
  return structuredClone(statusFixture) as unknown as DeviceStatus
}

/** The classic card labels its controls with spans, so the ids are the handle. */
function control(id: string): HTMLElement {
  const found = document.getElementById(id)
  if (!found) throw new Error(`missing #${id}`)
  return found
}

function noop() {}

afterEach(cleanup)

describe('PhotoCaptureCard', () => {
  it('renders the five controls and sends streaming patches', () => {
    const saved: Array<Partial<AllSettings['streaming']>> = []
    const debounced: Array<Partial<AllSettings['streaming']>> = []

    render(() => (
      <PhotoCaptureCard
        settings={() => cloneSettings()}
        status={() => null}
        updateStreamingAndSave={(patch) => saved.push(patch)}
        updateStreamingDebounced={(patch) => debounced.push(patch)}
      />
    ))

    fireEvent.change(control('photo-resolution-select'), { target: { value: 'MATCH_STREAM' } })
    fireEvent.change(control('photo-aspect-select'), { target: { value: 'R4_3' } })
    fireEvent.input(control('photo-jpeg-quality-slider'), { target: { value: '95' } })
    const toggles = screen.getAllByRole('checkbox')
    fireEvent.click(toggles[0])
    fireEvent.click(toggles[1])

    expect(saved).toEqual([
      { photoResolution: 'MATCH_STREAM' },
      { photoAspectRatio: 'R4_3' },
      { photoMaximizeQuality: true },
      { rawCaptureEnabled: true },
    ])
    expect(debounced).toEqual([{ photoJpegQuality: 95 }])
  })

  it('carries the RAW note: the camera\'s refusal, else the encryption warning', () => {
    const settings = cloneSettings()
    settings.streaming.rawCaptureEnabled = true
    settings.streaming.mediaEncryptionEnabled = true
    const status = cloneStatus()

    const refused = render(() => (
      <PhotoCaptureCard
        settings={() => settings}
        status={() => ({ ...status, rawCaptureSupported: false })}
        updateStreamingAndSave={noop}
        updateStreamingDebounced={noop}
      />
    ))
    expect(screen.getByText(UNSUPPORTED)).toBeTruthy()
    // The refusal outranks the warning: with no DNG captured there is none to drop.
    expect(screen.queryByText(ENCRYPTED)).toBeNull()
    refused.unmount()

    render(() => (
      <PhotoCaptureCard
        settings={() => settings}
        status={() => status}
        updateStreamingAndSave={noop}
        updateStreamingDebounced={noop}
      />
    ))
    expect(screen.getByText(ENCRYPTED)).toBeTruthy()
    expect(screen.queryByText(UNSUPPORTED)).toBeNull()
  })

  it('reads an omitted capability as no answer, never "unsupported"', () => {
    const settings = cloneSettings()
    settings.streaming.rawCaptureEnabled = true
    const status = cloneStatus()
    delete status.rawCaptureSupported

    render(() => (
      <PhotoCaptureCard
        settings={() => settings}
        status={() => status}
        updateStreamingAndSave={noop}
        updateStreamingDebounced={noop}
      />
    ))

    expect(screen.queryByText(UNSUPPORTED)).toBeNull()
    expect(screen.queryByText(ENCRYPTED)).toBeNull()
  })

  it('says Full sensor at 16:9 is a crop, and stops saying it at 4:3', () => {
    // The fixture's defaults: Full sensor at 16:9.
    const [settings, setSettings] = createSignal(cloneSettings())
    const save = (patch: Partial<AllSettings['streaming']>) =>
      setSettings((current) => ({ ...current, streaming: { ...current.streaming, ...patch } }))

    const { unmount } = render(() => (
      <PhotoCaptureCard
        settings={settings}
        status={() => null}
        updateStreamingAndSave={save}
        updateStreamingDebounced={noop}
      />
    ))
    expect(screen.getByText(CROP)).toBeTruthy()

    fireEvent.change(control('photo-aspect-select'), { target: { value: 'R4_3' } })
    expect(screen.queryByText(CROP)).toBeNull()
    unmount()

    // Match stream at 16:9: the bound already follows the aspect, nothing to flag.
    const bounded = cloneSettings()
    bounded.streaming.photoResolution = 'MATCH_STREAM'
    render(() => (
      <PhotoCaptureCard
        settings={() => bounded}
        status={() => null}
        updateStreamingAndSave={noop}
        updateStreamingDebounced={noop}
      />
    ))
    expect(screen.queryByText(CROP)).toBeNull()
  })
})
