// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../contract/settings.json'
import statusFixture from '../../contract/status.json'
import type { AllSettings, CameraSettings, DeviceStatus } from '../types'
import ZoomFrameCard from './ZoomFrameCard'

afterEach(cleanup)

function cloneSettings(): AllSettings {
  return structuredClone(settingsFixture) as unknown as AllSettings
}

function cloneStatus(): DeviceStatus {
  return structuredClone(statusFixture) as unknown as DeviceStatus
}

/**
 * Mounts the classic ZoomFrameCard with a live settings/status pair and an
 * `updateCamera` spy that applies patches, mirroring the fields.test.tsx
 * harness. Omitting the `status` prop entirely pins the absent-status
 * fallback ceiling.
 */
function mountCard(initial: { settings?: AllSettings; status?: DeviceStatus | null; omitStatus?: boolean } = {}) {
  const [settings, setSettings] = createSignal<AllSettings | null>(initial.settings ?? cloneSettings())
  const [status] = createSignal<DeviceStatus | null>(initial.status === undefined ? cloneStatus() : initial.status)
  const updateCamera = vi.fn((patch: Partial<CameraSettings>) => {
    setSettings((current) => current
      ? { ...current, camera: { ...current.camera, ...patch } }
      : current)
  })
  const view = initial.omitStatus
    ? render(() => <ZoomFrameCard settings={settings} updateCamera={updateCamera} />)
    : render(() => <ZoomFrameCard settings={settings} status={status} updateCamera={updateCamera} />)
  return { view, updateCamera }
}

describe('classic ZoomFrameCard — shared camera verdicts', () => {
  it('zoom: the device zoomRange.max wins over the old hardcoded max 10', () => {
    const settings = cloneSettings()
    settings.camera.zoomRatio = 99
    const status = cloneStatus()
    status.zoomRange = { min: 1, max: 6 }
    const card = mountCard({ settings, status })

    const zoom = card.view.container.querySelector<HTMLInputElement>('#zoom-slider')!
    expect([zoom.min, zoom.max, zoom.value]).toEqual(['1', '6', '6'])

    fireEvent.input(zoom, { target: { value: '99' } })
    expect(card.updateCamera).toHaveBeenCalledWith({ zoomRatio: 6 })
  })

  it('absent status prop: the zoom ceiling falls back to 10, writes clamped', () => {
    const settings = cloneSettings()
    settings.camera.zoomRatio = 99
    const card = mountCard({ settings, omitStatus: true })

    const zoom = card.view.container.querySelector<HTMLInputElement>('#zoom-slider')!
    expect([zoom.min, zoom.max, zoom.value]).toEqual(['1', '10', '10'])

    fireEvent.input(zoom, { target: { value: '99' } })
    expect(card.updateCamera).toHaveBeenCalledWith({ zoomRatio: 10 })
  })

  it('null status: the same fallback ceiling', () => {
    const card = mountCard({ status: null })
    const zoom = card.view.container.querySelector<HTMLInputElement>('#zoom-slider')!
    expect([zoom.min, zoom.max]).toEqual(['1', '10'])
  })
})
