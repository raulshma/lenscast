// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../contract/settings.json'
import statusFixture from '../../contract/status.json'
import type { AllSettings, CameraSettings, DeviceStatus } from '../types'
import ExposureCard from './ExposureCard'

afterEach(cleanup)

function cloneSettings(): AllSettings {
  return structuredClone(settingsFixture) as unknown as AllSettings
}

function cloneStatus(): DeviceStatus {
  return structuredClone(statusFixture) as unknown as DeviceStatus
}

/**
 * Mounts the classic ExposureCard with a live settings/status pair and an
 * `updateCamera` spy that applies patches, mirroring the fields.test.tsx
 * harness — so display clamps and write clamps both read back. Omitting the
 * `status` prop entirely pins the absent-status fallbacks.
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
    ? render(() => <ExposureCard settings={settings} updateCamera={updateCamera} />)
    : render(() => <ExposureCard settings={settings} status={status} updateCamera={updateCamera} />)
  return { view, updateCamera }
}

describe('classic ExposureCard — shared camera verdicts', () => {
  it('EV wider than ±12 on the device: bounds and writes clamp to ±12', () => {
    const settings = cloneSettings()
    settings.camera.exposureCompensation = 20
    const status = cloneStatus()
    status.exposureCompensationRange = { min: -24, max: 24 }
    const card = mountCard({ settings, status })

    const ev = card.view.container.querySelector<HTMLInputElement>('#exposure-comp-slider')!
    expect([ev.min, ev.max, ev.value]).toEqual(['-12', '12', '12'])

    fireEvent.input(ev, { target: { value: '99' } })
    expect(card.updateCamera).toHaveBeenCalledWith({ exposureCompensation: 12 })
    fireEvent.input(ev, { target: { value: '-99' } })
    expect(card.updateCamera).toHaveBeenLastCalledWith({ exposureCompensation: -12 })
  })

  it('ISO: the device isoRange clamps both the displayed value and the write; empty is auto', () => {
    const settings = cloneSettings()
    settings.camera.iso = 9_999
    const status = cloneStatus()
    status.isoRange = { min: 200, max: 1_600 }
    const card = mountCard({ settings, status })

    const iso = card.view.container.querySelector<HTMLInputElement>('#iso-value-input')!
    expect([iso.min, iso.max, iso.value]).toEqual(['200', '1600', '1600'])

    fireEvent.change(iso, { target: { value: '9999' } })
    expect(card.updateCamera).toHaveBeenCalledWith({ iso: 1_600 })
    fireEvent.change(iso, { target: { value: '50' } })
    expect(card.updateCamera).toHaveBeenLastCalledWith({ iso: 200 })
    fireEvent.change(iso, { target: { value: '' } })
    expect(card.updateCamera).toHaveBeenLastCalledWith({ iso: null })
  })

  it('exposure time: writes clamp to 0.1–500 ms (999 ms → 500 ms in ns)', () => {
    const settings = cloneSettings()
    settings.camera.exposureTime = 10_000_000
    const card = mountCard({ settings })

    const time = card.view.container.querySelector<HTMLInputElement>('#exposure-time-input')!
    expect([time.min, time.max, time.value]).toEqual(['0.1', '500', '10'])

    fireEvent.change(time, { target: { value: '999' } })
    expect(card.updateCamera).toHaveBeenCalledWith({ exposureTime: 500_000_000 })
    fireEvent.change(time, { target: { value: '0' } })
    expect(card.updateCamera).toHaveBeenLastCalledWith({ exposureTime: 100_000 })
  })

  it('absent status prop: EV keeps ±12 and ISO keeps the fallback span, both clamped', () => {
    const settings = cloneSettings()
    settings.camera.exposureCompensation = 99
    settings.camera.iso = 9_999
    const card = mountCard({ settings, omitStatus: true })

    const ev = card.view.container.querySelector<HTMLInputElement>('#exposure-comp-slider')!
    expect([ev.min, ev.max, ev.value]).toEqual(['-12', '12', '12'])

    const iso = card.view.container.querySelector<HTMLInputElement>('#iso-value-input')!
    expect([iso.min, iso.max, iso.value]).toEqual(['100', '32000', '9999'])
    fireEvent.change(iso, { target: { value: '99999' } })
    expect(card.updateCamera).toHaveBeenCalledWith({ iso: 32_000 })

    fireEvent.input(ev, { target: { value: '99' } })
    expect(card.updateCamera).toHaveBeenLastCalledWith({ exposureCompensation: 12 })
  })

  it('null status: the same fallbacks (slider span −12..12)', () => {
    const card = mountCard({ status: null })
    const ev = card.view.container.querySelector<HTMLInputElement>('#exposure-comp-slider')!
    expect([ev.min, ev.max]).toEqual(['-12', '12'])
  })
})
