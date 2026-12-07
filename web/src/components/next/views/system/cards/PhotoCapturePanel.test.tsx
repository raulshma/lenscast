// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import settingsFixture from '../../../../../../contract/settings.json'
import statusFixture from '../../../../../../contract/status.json'
import type { AllSettings, DeviceStatus } from '../../../../../types'
import { InspectorSectionContext } from '../../../ui/SettingItem'
import PhotoCapturePanel from './PhotoCapturePanel'

function cloneSettings(): AllSettings {
  return structuredClone(settingsFixture) as unknown as AllSettings
}

function cloneStatus(): DeviceStatus {
  return structuredClone(statusFixture) as unknown as DeviceStatus
}

describe('PhotoCapturePanel', () => {
  afterEach(cleanup)

  it('renders all five photo capture controls and sends streaming patches', () => {
    const saved: Array<Partial<AllSettings['streaming']>> = []
    const debounced: Array<Partial<AllSettings['streaming']>> = []
    const settings = cloneSettings()
    const status = cloneStatus()

    render(() => (
      <PhotoCapturePanel
        settings={() => settings}
        status={() => status}
        updateStreamingAndSave={(patch) => saved.push(patch)}
        updateStreamingDebounced={(patch) => debounced.push(patch)}
      />
    ))

    fireEvent.change(screen.getByLabelText('Photo Resolution'), { target: { value: 'MATCH_STREAM' } })
    fireEvent.change(screen.getByLabelText('Aspect Ratio'), { target: { value: 'R4_3' } })
    fireEvent.input(screen.getByRole('slider'), { target: { value: '95' } })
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

  it('shows the RAW unsupported notice only when RAW+JPEG is enabled on an unsupported camera', () => {
    const settings = cloneSettings()
    settings.streaming.rawCaptureEnabled = true
    const unsupportedStatus = cloneStatus()
    unsupportedStatus.rawCaptureSupported = false

    render(() => (
      <PhotoCapturePanel
        settings={() => settings}
        status={() => unsupportedStatus}
        updateStreamingAndSave={vi.fn()}
        updateStreamingDebounced={vi.fn()}
      />
    ))

    expect(screen.getByText('This camera does not support RAW+JPEG; captures save as JPEG.')).toBeTruthy()
    cleanup()

    const supportedStatus = cloneStatus()
    supportedStatus.rawCaptureSupported = true
    render(() => (
      <PhotoCapturePanel
        settings={() => settings}
        status={() => supportedStatus}
        updateStreamingAndSave={vi.fn()}
        updateStreamingDebounced={vi.fn()}
      />
    ))
    expect(screen.queryByText('This camera does not support RAW+JPEG; captures save as JPEG.')).toBeNull()
  })

  it('blocks writes when inspector readOnly is true', () => {
    const saved: Array<Partial<AllSettings['streaming']>> = []
    const settings = cloneSettings()
    const status = cloneStatus()

    render(() => (
      <InspectorSectionContext.Provider value={{ readOnly: () => true, hiddenItems: () => [] }}>
        <PhotoCapturePanel
          settings={() => settings}
          status={() => status}
          updateStreamingAndSave={(patch) => saved.push(patch)}
          updateStreamingDebounced={(patch) => saved.push(patch)}
        />
      </InspectorSectionContext.Provider>
    ))

    fireEvent.change(screen.getByLabelText('Photo Resolution'), { target: { value: 'MATCH_STREAM' } })
    expect(saved).toEqual([])
  })
})
