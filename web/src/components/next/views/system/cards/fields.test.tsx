// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, waitFor } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../../../../../contract/settings.json'
import statusFixture from '../../../../../../contract/status.json'
import { createDeterrence, type Deterrence } from '../../../../../hooks/createDeterrence'
import { t } from '../../../../../lib/i18n'
import type { AllSettings, CameraSettings, DeviceStatus } from '../../../../../types'
import ExposurePanel from './ExposurePanel'
import FocusPanel from './FocusPanel'
import { MlDetectionField, SirenField } from './fields'
import ZoomFramePanel from './ZoomFramePanel'

afterEach(cleanup)

function cloneSettings(): AllSettings {
  return structuredClone(settingsFixture) as unknown as AllSettings
}

function cloneStatus(): DeviceStatus {
  return structuredClone(statusFixture) as unknown as DeviceStatus
}

/**
 * Mounts a camera panel with a live settings/status pair and an
 * `updateCamera` spy that applies patches to the settings signal, the way
 * the app state does — so display clamps and write clamps both read back.
 */
function mountCameraPanel(
  Panel: (props: {
    settings: () => AllSettings | null
    status: () => DeviceStatus | null
    updateCamera: (patch: Partial<CameraSettings>) => void
  }) => import('solid-js').JSX.Element,
  initial: { settings?: AllSettings; status?: DeviceStatus | null } = {},
) {
  const [settings, setSettings] = createSignal<AllSettings | null>(initial.settings ?? cloneSettings())
  const [status] = createSignal<DeviceStatus | null>(
    initial.status === undefined ? cloneStatus() : initial.status,
  )
  const updateCamera = vi.fn((patch: Partial<CameraSettings>) => {
    setSettings((current) => current
      ? { ...current, camera: { ...current.camera, ...patch } }
      : current)
  })
  const view = render(() => Panel({ settings, status, updateCamera }))
  return { view, updateCamera }
}

describe('shared camera fields — device-range divergences resolved in the builtin panels', () => {
  it('EV: the device exposureCompensationRange wins over the old hardcoded −12..12', () => {
    const settings = cloneSettings()
    settings.camera.exposureCompensation = 99
    const status = cloneStatus()
    status.exposureCompensationRange = { min: -2, max: 4 }
    const panel = mountCameraPanel((p) => <ExposurePanel {...p} />, { settings, status })

    const ev = panel.view.getByRole('slider') as HTMLInputElement
    expect([ev.min, ev.max, ev.value]).toEqual(['-2', '4', '4'])

    fireEvent.input(ev, { target: { value: '99' } })
    expect(panel.updateCamera).toHaveBeenCalledWith({ exposureCompensation: 4 })
  })

  it('EV fallback: with no device status the slider keeps the −12..12 span', () => {
    const panel = mountCameraPanel((p) => <ExposurePanel {...p} />, { status: null })
    const ev = panel.view.getByRole('slider') as HTMLInputElement
    expect([ev.min, ev.max]).toEqual(['-12', '12'])
  })

  it('EV wider than ±12: the slider spans the intersection with the server PUT bound, so offered values persist', () => {
    // CameraFieldCatalog.kt clamps web PUTs to ±12 regardless of the
    // device range — a wider span offered here would not persist.
    const settings = cloneSettings()
    settings.camera.exposureCompensation = 20
    const status = cloneStatus()
    status.exposureCompensationRange = { min: -24, max: 24 }
    const panel = mountCameraPanel((p) => <ExposurePanel {...p} />, { settings, status })

    const ev = panel.view.getByRole('slider') as HTMLInputElement
    expect([ev.min, ev.max, ev.value]).toEqual(['-12', '12', '12'])

    fireEvent.input(ev, { target: { value: '99' } })
    expect(panel.updateCamera).toHaveBeenCalledWith({ exposureCompensation: 12 })
    fireEvent.input(ev, { target: { value: '-99' } })
    expect(panel.updateCamera).toHaveBeenLastCalledWith({ exposureCompensation: -12 })
  })

  it('ISO: the device isoRange clamps both the displayed value and the write', () => {
    const settings = cloneSettings()
    settings.camera.iso = 9_999
    const status = cloneStatus()
    status.isoRange = { min: 200, max: 1_600 }
    const panel = mountCameraPanel((p) => <ExposurePanel {...p} />, { settings, status })

    const iso = panel.view.container.querySelector<HTMLInputElement>('#iso-value-input')!
    expect(iso).not.toBeNull()
    expect([iso.min, iso.max, iso.value]).toEqual(['200', '1600', '1600'])

    fireEvent.change(iso, { target: { value: '9999' } })
    expect(panel.updateCamera).toHaveBeenCalledWith({ iso: 1_600 })
    fireEvent.change(iso, { target: { value: '50' } })
    expect(panel.updateCamera).toHaveBeenLastCalledWith({ iso: 200 })
  })

  it('exposure time: writes clamp to 0.1–500 ms instead of any positive value', () => {
    const settings = cloneSettings()
    settings.camera.exposureTime = 10_000_000
    const panel = mountCameraPanel((p) => <ExposurePanel {...p} />, { settings })

    const time = panel.view.container.querySelector<HTMLInputElement>('#exposure-time-input')!
    expect(time).not.toBeNull()
    expect(time.value).toBe('10')

    fireEvent.change(time, { target: { value: '999' } })
    expect(panel.updateCamera).toHaveBeenCalledWith({ exposureTime: 500_000_000 })
    fireEvent.change(time, { target: { value: '0' } })
    expect(panel.updateCamera).toHaveBeenLastCalledWith({ exposureTime: 100_000 })
  })

  it('shows the bound limit separately from the measured encoder rate and keeps the request', () => {
    const settings = cloneSettings()
    settings.camera.frameRate = 60
    const status = cloneStatus()
    status.sessionMaxFps = 30
    status.analysisSize = '1920x1080'
    const panel = mountCameraPanel((p) => <ZoomFramePanel {...p} />, { settings, status })
    expect(panel.view.getByText('Session limit 30 fps · Encoded 23.5 fps')).toBeTruthy()
    expect(panel.view.getByText('Camera input 1920x1080')).toBeTruthy()
    expect((panel.view.getByLabelText('Frame Rate') as HTMLSelectElement).value).toBe('60')
    expect(panel.updateCamera).not.toHaveBeenCalled()
  })

  it('zoom: the device zoomRange.max wins over the old hardcoded max 10', () => {
    const settings = cloneSettings()
    settings.camera.zoomRatio = 99
    const status = cloneStatus()
    status.zoomRange = { min: 1, max: 6 }
    const panel = mountCameraPanel((p) => <ZoomFramePanel {...p} />, { settings, status })

    const zoom = panel.view.getByRole('slider') as HTMLInputElement
    expect([zoom.min, zoom.max, zoom.value]).toEqual(['1', '6', '6'])

    fireEvent.input(zoom, { target: { value: '99' } })
    expect(panel.updateCamera).toHaveBeenCalledWith({ zoomRatio: 6 })
  })

  it('focus distance stays hidden in the builtin panel until MANUAL (custom keeps it disabled-visible)', () => {
    const panel = mountCameraPanel((p) => <FocusPanel settings={p.settings} updateCamera={p.updateCamera} />)
    expect(panel.view.queryByRole('slider')).toBeNull()

    const mode = panel.view.getByLabelText('Focus Mode') as HTMLSelectElement
    fireEvent.change(mode, { target: { value: 'MANUAL' } })
    expect(panel.view.getByRole('slider')).toBeTruthy()
  })
})

describe('deterrence fields over the host bundle', () => {
  it('SirenField with a supplied bundle toggles through it and follows its mirror (no second mirror in the field)', async () => {
    const [status, setStatus] = createSignal<DeviceStatus | null>(cloneStatus())
    const setSiren = vi.fn(async (_on: boolean) => ({ success: true }))
    const view = render(() => {
      const deterrence = createDeterrence({ status, setSiren })
      return <SirenField deterrence={deterrence} status={status} />
    })
    const button = view.getByRole('button', { name: t('security.sirenOn') }) as HTMLButtonElement
    fireEvent.click(button)
    expect(setSiren).toHaveBeenCalledWith(true)
    await waitFor(() => expect(button.getAttribute('aria-pressed')).toBe('true'))

    // The host bundle's mirror settles the field on the next snapshot.
    setStatus(cloneStatus())
    expect(button.getAttribute('aria-pressed')).toBe('false')
  })

  it('SirenField is purely presentational over the supplied bundle: a bundle is required and every verb/mirror comes from it', () => {
    // `ActionFieldProps.deterrence` is required — omitting it is a type
    // error (this file does not compile without one) and the field
    // fabricates no fallback bundle of its own. Pin the runtime half with
    // a hand-rolled bundle (not `createDeterrence`): the field renders its
    // mirror and emits its verb through exactly this object.
    const toggleSiren = vi.fn()
    const bundle: Deterrence = {
      sirenOn: () => false,
      sirenBusy: () => false,
      torchOn: () => true,
      torchBusy: () => false,
      toggleSiren,
      toggleTorch: vi.fn(),
      testAlertBusy: () => false,
      testAlertResult: () => '',
      sendTestAlertNow: vi.fn(),
    }
    const view = render(() => <SirenField deterrence={bundle} />)
    const button = view.getByRole('button', { name: t('security.sirenOn') }) as HTMLButtonElement
    expect(button.getAttribute('aria-pressed')).toBe('false')

    fireEvent.click(button)
    expect(toggleSiren).toHaveBeenCalledTimes(1)
  })
})

// Object detection's switch is the field both console skins write through
// (issue #42, lib/mlMotionPolicy): on with motion off, its write brings
// motion on. "On but inactive" is said once — the builtin SecurityPanel's
// banner, with the way out; a custom-pinned field stands alone, so its own
// hint says it there.
describe('MlDetectionField (issue #42)', () => {
  const hint = (view: { container: HTMLElement }) => view.container.querySelector('.nx-field-hint')?.textContent ?? null

  function mountField(streaming: Partial<AllSettings['streaming']>, variant: 'builtin' | 'custom' = 'custom') {
    const base = cloneSettings()
    const [settings] = createSignal<AllSettings | null>({ ...base, streaming: { ...base.streaming, ...streaming } })
    const updateStreamingAndSave = vi.fn()
    const view = render(() => (
      <MlDetectionField
        settings={settings}
        status={() => null}
        updateStreamingAndSave={updateStreamingAndSave}
        variant={variant}
      />
    ))
    return { view, updateStreamingAndSave }
  }

  it('on with motion off, the switch’s write brings motion on with it', () => {
    const { view, updateStreamingAndSave } = mountField({ motionDetectionEnabled: false, mlDetectionEnabled: false })

    fireEvent.click(view.getByRole('checkbox', { name: t('security.ml') }))
    expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ mlDetectionEnabled: true, motionDetectionEnabled: true })
  })

  it('custom-pinned and on but inactive, its own hint says so — no banner follows it there', () => {
    expect(hint(mountField({ motionDetectionEnabled: false, mlDetectionEnabled: true }).view)).toBe(t('security.mlInactive'))
  })

  it('custom-pinned, it hints nothing while the gate runs or is off — as it always did', () => {
    expect(hint(mountField({ motionDetectionEnabled: true, mlDetectionEnabled: true }).view)).toBeNull()
    expect(hint(mountField({ motionDetectionEnabled: false, mlDetectionEnabled: false }).view)).toBeNull()
  })

  it('builtin, the hint steps aside while inactive — the panel’s banner says it — and explains the switch otherwise', () => {
    expect(hint(mountField({ motionDetectionEnabled: false, mlDetectionEnabled: true }, 'builtin').view)).toBeNull()
    expect(hint(mountField({ motionDetectionEnabled: true, mlDetectionEnabled: true }, 'builtin').view)).toBe(t('security.mlDesc'))
    expect(hint(mountField({ motionDetectionEnabled: false, mlDetectionEnabled: false }, 'builtin').view)).toBe(t('security.mlDesc'))
  })
})
