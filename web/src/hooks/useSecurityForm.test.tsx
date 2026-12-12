// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../contract/settings.json'
import { API_DEFAULTS } from '../api/defaults'
import { t } from '../lib/i18n'
import { nextZoneColor, ZONE_COLORS } from '../lib/maskingZonePolicy'
import type { AllSettings, DeviceStatus, MotionZone } from '../types'
import {
  createSecurityForm,
  minutesToLabel,
  webhookHeadersWarning,
  type SecurityForm,
  type SecurityFormDeps,
} from './useSecurityForm'

/**
 * The shared security form (the useCameraControls/useMultiCam factory
 * pattern) against injected API seams: the status-mirror effect settles the
 * deterrence mirrors on every device snapshot, the zone mutators go through
 * `motionZoneEditKind.createZone` for BOTH skins (classic hand-built the
 * same zone; only the polygon sub-id mint differed — see useSecurityForm.ts),
 * and the test-alert bundle reads each verdict shape. The readOnly gate is
 * the next panel's, kept additive: classic passes none.
 */

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function settings(streaming: Partial<AllSettings['streaming']> = {}): AllSettings {
  return {
    ...settingsFixture,
    streaming: { ...settingsFixture.streaming, motionZones: [], ...streaming },
  } as unknown as AllSettings
}

const statusOf = (sirenActive: boolean, torchOn: boolean): DeviceStatus =>
  ({ sirenActive, torchOn }) as unknown as DeviceStatus

type ApiOverrides = Partial<Pick<SecurityFormDeps, 'setSiren' | 'setTorch' | 'sendTestAlert' | 'downloadDetectionModel'>>

function mountForm(
  overrides: {
    streaming?: Partial<AllSettings['streaming']>
    status?: DeviceStatus | null
    readOnly?: () => boolean
    api?: ApiOverrides
  } = {},
) {
  const [settingsState, setSettingsState] = createSignal<AllSettings | null>(settings(overrides.streaming))
  const [statusState, setStatusState] = createSignal<DeviceStatus | null>(overrides.status ?? null)
  // The saves apply their patch the way useAppState does, so a second
  // addZone sees the first zone in the list.
  const save = vi.fn((patch: Partial<AllSettings['streaming']>) => {
    setSettingsState((s) => (s ? { ...s, streaming: { ...s.streaming, ...patch } } : s))
  })
  const saveDebounced = vi.fn((patch: Partial<AllSettings['streaming']>) => {
    setSettingsState((s) => (s ? { ...s, streaming: { ...s.streaming, ...patch } } : s))
  })
  const apiFakes = {
    setSiren: vi.fn(async (_on: boolean) => ({ success: true })),
    setTorch: vi.fn(async (_on: boolean) => ({ success: true })),
    sendTestAlert: vi.fn(async () => ({ success: true, dispatchedActions: ['webhook', 'mqtt'] })),
    downloadDetectionModel: vi.fn(async () => ({ success: true })),
    ...overrides.api,
  }
  let form!: SecurityForm
  const view = render(() => {
    form = createSecurityForm({
      settings: settingsState,
      status: statusState,
      save,
      saveDebounced,
      readOnly: overrides.readOnly,
      ...apiFakes,
    })
    return <div data-testid="security-form" />
  })
  return {
    form: () => form,
    save,
    saveDebounced,
    api: apiFakes,
    setStatus: setStatusState,
    setSettings: setSettingsState,
    unmount: view.unmount,
  }
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('createSecurityForm status mirror (deterrence truth lives on the device)', () => {
  it('syncs both mirrors from every status snapshot, and leaves them on a null snapshot', () => {
    const { form, setStatus } = mountForm()
    expect(form().sirenOn()).toBe(false)
    expect(form().torchOn()).toBe(false)

    setStatus(statusOf(true, false))
    expect(form().sirenOn()).toBe(true)
    expect(form().torchOn()).toBe(false)

    setStatus(statusOf(false, true))
    expect(form().sirenOn()).toBe(false)
    expect(form().torchOn()).toBe(true)

    // No snapshot yet: the mirrors keep the device's last word.
    setStatus(null)
    expect(form().sirenOn()).toBe(false)
    expect(form().torchOn()).toBe(true)
  })
})

describe('createSecurityForm deterrence toggles', () => {
  it('toggleSiren/toggleTorch call the device verb, hold busy while in flight, and settle the mirror on resolve', async () => {
    const sirenCall = deferred<{ success: boolean }>()
    const { form, api } = mountForm({ api: { setSiren: vi.fn(() => sirenCall.promise) } })

    form().toggleSiren()
    expect(api.setSiren).toHaveBeenCalledWith(true)
    expect(form().sirenBusy()).toBe(true)
    expect(form().sirenOn()).toBe(false)

    // Re-entrancy: a second press while busy never reaches the device.
    form().toggleSiren()
    expect(api.setSiren).toHaveBeenCalledTimes(1)

    sirenCall.resolve({ success: true })
    await vi.waitFor(() => expect(form().sirenOn()).toBe(true))
    expect(form().sirenBusy()).toBe(false)

    form().toggleTorch()
    await vi.waitFor(() => expect(form().torchOn()).toBe(true))
    expect(api.setTorch).toHaveBeenCalledWith(true)

    form().toggleTorch()
    await vi.waitFor(() => expect(form().torchOn()).toBe(false))
    expect(api.setTorch).toHaveBeenLastCalledWith(false)
  })

  it('a rejected deterrence verb leaves the mirror alone and releases busy', async () => {
    const { form, api } = mountForm({
      api: { setTorch: vi.fn(async () => { throw new Error('device busy') }) },
    })
    form().toggleTorch()
    await vi.waitFor(() => expect(api.setTorch).toHaveBeenCalledTimes(1))
    await vi.waitFor(() => expect(form().torchBusy()).toBe(false))
    expect(form().torchOn()).toBe(false)
  })

  it('readOnly gates the deterrence verbs and the model download in the factory', () => {
    const { form, api } = mountForm({ readOnly: () => true })
    form().toggleSiren()
    form().toggleTorch()
    form().downloadModel()
    form().sendTestAlertNow()
    expect(api.setSiren).not.toHaveBeenCalled()
    expect(api.setTorch).not.toHaveBeenCalled()
    expect(api.downloadDetectionModel).not.toHaveBeenCalled()
    expect(api.sendTestAlert).not.toHaveBeenCalled()
    expect(form().sirenBusy()).toBe(false)
    expect(form().modelBusy()).toBe(false)
  })
})

describe('createSecurityForm zone mutators (createZone for both skins)', () => {
  it('addZone saves the motion kind’s own zone on the canned stepped rect', () => {
    const { form, save } = mountForm()
    form().addZone()
    expect(save).toHaveBeenCalledTimes(1)
    const zones = save.mock.calls[0][0].motionZones as MotionZone[]
    expect(zones).toHaveLength(1)
    const [zone] = zones
    // The classic hand-built shape, field for field: label one past the
    // list, enabled, the rect mirror, one rect-corner polygon, next colour.
    expect(Object.keys(zone).sort()).toEqual(['color', 'enabled', 'height', 'id', 'label', 'polygons', 'width', 'x', 'y'])
    expect(zone.id).not.toBe('')
    expect(zone.label).toBe(t('security.zone', { n: 1 }))
    expect(zone.enabled).toBe(true)
    expect({ x: zone.x, y: zone.y, width: zone.width, height: zone.height }).toEqual({ x: 0.1, y: 0.1, width: 0.25, height: 0.25 })
    expect(zone.color).toBe(nextZoneColor([]))
    expect(zone.color).toBe(ZONE_COLORS[0])
    expect(zone.polygons).toHaveLength(1)
    expect(zone.polygons![0].id).not.toBe('')
    // createZone mints the sub-region id fresh (next's approach); classic
    // derived `${zoneId}#0`. The id is opaque either way — pinned here as a
    // non-empty string distinct from the zone id, points as the rect corners.
    expect(zone.polygons![0].id).not.toBe(zone.id)
    expect(zone.polygons![0].points).toEqual([
      { x: 0.1, y: 0.1 },
      { x: 0.35, y: 0.1 },
      { x: 0.35, y: 0.35 },
      { x: 0.1, y: 0.35 },
    ])
  })

  it('a second addZone steps the rect, renumbers the label, takes the next colour, and mints a fresh id', () => {
    const { form, save } = mountForm()
    form().addZone()
    form().addZone()
    expect(save).toHaveBeenCalledTimes(2)
    const second = (save.mock.calls[1][0].motionZones as MotionZone[])[1]
    const first = (save.mock.calls[0][0].motionZones as MotionZone[])[0]
    expect(second.label).toBe(t('security.zone', { n: 2 }))
    expect(second.x).toBeCloseTo(0.15)
    expect(second.y).toBeCloseTo(0.15)
    expect(second.color).toBe(ZONE_COLORS[1])
    expect(second.id).not.toBe(first.id)
    expect(second.polygons![0].id).not.toBe(first.polygons![0].id)
  })

  it('addZone works over an insecure origin with no UUID mint (issue #28)', () => {
    vi.stubGlobal('crypto', {}) // the http://<phone>:8080 shape — no randomUUID
    const { form, save } = mountForm()
    form().addZone()
    expect(save).toHaveBeenCalledTimes(1)
    const zones = save.mock.calls[0][0].motionZones as MotionZone[]
    expect(zones).toHaveLength(1)
    expect(zones[0].id).not.toBe('')
    expect(zones[0].polygons![0].id).not.toBe('')
  })

  it('patchZone and removeZone save the mapped/filtered list', () => {
    const existing: MotionZone[] = [
      { id: 'a', label: 'Zone 1', enabled: true, x: 0.1, y: 0.1, width: 0.25, height: 0.25, polygons: [{ id: 'a#0', points: [{ x: 0.1, y: 0.1 }, { x: 0.35, y: 0.1 }, { x: 0.35, y: 0.35 }, { x: 0.1, y: 0.35 }] }] },
      { id: 'b', label: 'Zone 2', enabled: true, x: 0.2, y: 0.2, width: 0.25, height: 0.25, polygons: [{ id: 'b#0', points: [{ x: 0.2, y: 0.2 }, { x: 0.45, y: 0.2 }, { x: 0.45, y: 0.45 }, { x: 0.2, y: 0.45 }] }] },
    ]
    const { form, save } = mountForm({ streaming: { motionZones: existing } })

    form().patchZone('a', { enabled: false })
    expect(save).toHaveBeenLastCalledWith({
      motionZones: [{ ...existing[0], enabled: false }, existing[1]],
    })

    form().removeZone('a')
    expect(save).toHaveBeenLastCalledWith({ motionZones: [existing[1]] })
  })

  it('readOnly freezes every zone mutator and the arm-day toggle', () => {
    const existing: MotionZone[] = [
      { id: 'a', label: 'Zone 1', enabled: true, x: 0.1, y: 0.1, width: 0.25, height: 0.25, polygons: [{ id: 'a#0', points: [{ x: 0.1, y: 0.1 }, { x: 0.35, y: 0.1 }, { x: 0.35, y: 0.35 }, { x: 0.1, y: 0.35 }] }] },
    ]
    const { form, save } = mountForm({ readOnly: () => true, streaming: { motionZones: existing } })
    form().addZone()
    form().patchZone('a', { enabled: false })
    form().removeZone('a')
    form().toggleArmDay(0)
    form().save({ motionDetectionEnabled: false })
    form().saveDebounced({ motionSensitivityPercent: 10 })
    expect(save).not.toHaveBeenCalled()
  })
})

describe('createSecurityForm arm days + field accessors', () => {
  it('toggleArmDay saves the flipped mask, and never saves the last-day no-op', () => {
    const { form, save } = mountForm({ streaming: { motionArmDaysMask: 0b0000001 } })
    expect(form().armDaysMask()).toBe(1)
    expect(form().armedDayCount()).toBe(1)

    // Clearing the only armed day is a no-op in toggleArmDayMask — no save.
    form().toggleArmDay(0)
    expect(save).not.toHaveBeenCalled()

    form().toggleArmDay(1)
    expect(save).toHaveBeenCalledWith({ motionArmDaysMask: 0b0000011 })
  })

  it('accessors read server-or-default: an unhydrated mirror reads the API defaults', () => {
    const { form, setSettings } = mountForm({ streaming: { motionDetectionEnabled: true, motionSensitivityPercent: 42 } })
    expect(form().motionOn()).toBe(true)
    expect(form().motionSensitivityPercent()).toBe(42)
    expect(form().webhookUrl()).toBe('')

    setSettings(null)
    expect(form().motionOn()).toBe(API_DEFAULTS.motionDetectionEnabled)
    expect(form().motionSensitivityPercent()).toBe(API_DEFAULTS.motionSensitivityPercent)
    expect(form().zones()).toEqual([])
    expect(form().mlModelState()).toBe(API_DEFAULTS.mlModelState)
  })

  it('mlGate reads the gate as the form leaves it (the diagnostics’ read)', () => {
    const { form } = mountForm({
      streaming: { mlMinScorePercent: 40, mlIncludePerson: true, mlIncludePets: false, mlIncludeVehicles: true },
    })
    expect(form().mlGate()).toEqual({
      minScorePercent: 40,
      classes: { person: true, pets: false, vehicles: true },
    })
  })
})

describe('createSecurityForm object detection and motion (issue #42, lib/mlMotionPolicy)', () => {
  const gateOn = { mlDetectionEnabled: true }

  it('the gate is active only with both switches on, and reads inactive with motion off under it', () => {
    const off = mountForm({ streaming: { motionDetectionEnabled: false, mlDetectionEnabled: false } })
    expect(off.form().mlActive()).toBe(false)
    expect(off.form().mlInactive()).toBe(false)

    const inactive = mountForm({ streaming: { motionDetectionEnabled: false, ...gateOn } })
    expect(inactive.form().mlActive()).toBe(false)
    expect(inactive.form().mlInactive()).toBe(true)

    const active = mountForm({ streaming: { motionDetectionEnabled: true, ...gateOn } })
    expect(active.form().mlActive()).toBe(true)
    expect(active.form().mlInactive()).toBe(false)
  })

  it('setMlDetection on, with motion off, brings motion on in the same write', () => {
    const { form, save } = mountForm({ streaming: { motionDetectionEnabled: false, mlDetectionEnabled: false } })

    form().setMlDetection(true)
    expect(save).toHaveBeenCalledTimes(1)
    expect(save).toHaveBeenCalledWith({ mlDetectionEnabled: true, motionDetectionEnabled: true })
    // The save applies as useAppState does: the gate comes up running.
    expect(form().mlActive()).toBe(true)
  })

  it('setMlDetection writes the switch alone with motion on, and whenever it switches off', () => {
    const on = mountForm({ streaming: { motionDetectionEnabled: true, mlDetectionEnabled: false } })
    on.form().setMlDetection(true)
    expect(on.save).toHaveBeenCalledWith({ mlDetectionEnabled: true })

    const off = mountForm({ streaming: { motionDetectionEnabled: false, ...gateOn } })
    off.form().setMlDetection(false)
    expect(off.save).toHaveBeenCalledWith({ mlDetectionEnabled: false })
  })

  it('motion off under the gate leaves its preference standing — on but inactive — and the way out writes motion alone', () => {
    const { form, save } = mountForm({ streaming: { motionDetectionEnabled: true, ...gateOn } })
    expect(form().mlActive()).toBe(true)

    form().setMotionDetection(false)
    expect(save).toHaveBeenCalledTimes(1)
    expect(save).toHaveBeenCalledWith({ motionDetectionEnabled: false })
    expect(form().mlOn()).toBe(true)
    expect(form().mlInactive()).toBe(true)

    save.mockClear()
    form().turnMotionOn()
    expect(save).toHaveBeenCalledTimes(1)
    expect(save).toHaveBeenCalledWith({ motionDetectionEnabled: true })
    expect(form().mlInactive()).toBe(false)
    expect(form().mlActive()).toBe(true)
  })

  it('readOnly gates all three verbs in the factory', () => {
    const { form, save } = mountForm({
      readOnly: () => true,
      streaming: { motionDetectionEnabled: false, mlDetectionEnabled: false },
    })

    form().setMlDetection(true)
    form().setMotionDetection(true)
    form().turnMotionOn()
    expect(save).not.toHaveBeenCalled()
  })
})

describe('createSecurityForm test-alert bundle', () => {
  it('names the dispatched channels on success', async () => {
    const { form, api } = mountForm()
    form().sendTestAlertNow()
    expect(api.sendTestAlert).toHaveBeenCalledTimes(1)
    await vi.waitFor(() =>
      expect(form().testAlertResult()).toBe(t('security.testAlertVia', { channels: 'webhook, mqtt' })),
    )
    expect(form().testAlertBusy()).toBe(false)
  })

  it('reads honestly with no channel, on an unsuccessful verdict, and on a rejection', async () => {
    const noChannel = mountForm({
      api: { sendTestAlert: vi.fn(async () => ({ success: true, dispatchedActions: [] })) },
    })
    noChannel.form().sendTestAlertNow()
    await vi.waitFor(() => expect(noChannel.form().testAlertResult()).toBe(t('security.testAlertNoChannel')))

    const unsuccessful = mountForm({
      api: { sendTestAlert: vi.fn(async () => ({ success: false, dispatchedActions: [] })) },
    })
    unsuccessful.form().sendTestAlertNow()
    await vi.waitFor(() => expect(unsuccessful.form().testAlertResult()).toBe(t('security.testAlertUnavailable')))

    const rejected = mountForm({
      api: { sendTestAlert: vi.fn(async () => { throw new Error('offline') }) },
    })
    rejected.form().sendTestAlertNow()
    await vi.waitFor(() => expect(rejected.form().testAlertResult()).toBe(t('security.testAlertFailed')))
    expect(rejected.form().testAlertBusy()).toBe(false)
  })

  it('holds busy while in flight: a second press never re-sends, and the result clears at send', async () => {
    const call = deferred<{ success: boolean; dispatchedActions: string[] }>()
    const { form, api } = mountForm({ api: { sendTestAlert: vi.fn(() => call.promise) } })
    form().sendTestAlertNow()
    expect(form().testAlertBusy()).toBe(true)
    form().sendTestAlertNow()
    expect(api.sendTestAlert).toHaveBeenCalledTimes(1)

    call.resolve({ success: true, dispatchedActions: ['webhook'] })
    await vi.waitFor(() => expect(form().testAlertResult()).toBe(t('security.testAlertVia', { channels: 'webhook' })))
    expect(form().testAlertBusy()).toBe(false)
  })
})

describe('createSecurityForm model download view', () => {
  it('discriminates not-downloaded / downloading / failed / ready once', () => {
    const { form, setSettings } = mountForm({ streaming: { mlModelState: 'not_downloaded' } })
    expect(form().mlModelView()).toEqual({
      status: t('security.modelNotDownloaded', { size: API_DEFAULTS.mlModelSizeLabel }),
      button: { label: t('security.modelDownload'), disabled: false },
      showError: false,
    })

    setSettings(settings({ mlModelState: 'downloading', mlModelProgress: 0.5 }))
    expect(form().mlModelView()).toEqual({
      status: t('security.modelDownloadingPct', { pct: 50 }),
      button: { label: t('security.modelDownloading'), disabled: true },
      showError: false,
    })

    setSettings(settings({ mlModelState: 'failed', mlModelProgress: -1, mlModelError: 'checksum mismatch' }))
    expect(form().mlModelView()).toEqual({
      status: t('security.modelFailed'),
      button: { label: t('security.modelRetry'), disabled: false },
      showError: true,
    })
    expect(form().mlModelError()).toBe('checksum mismatch')

    setSettings(settings({ mlModelState: 'ready' }))
    expect(form().mlModelView()).toEqual({
      status: t('security.modelReady'),
      button: null,
      showError: false,
    })
  })

  it('downloadModel is busy-guarded until the POST settles', async () => {
    const call = deferred<{ success: boolean }>()
    const { form, api } = mountForm({ api: { downloadDetectionModel: vi.fn(() => call.promise) } })
    form().downloadModel()
    expect(form().modelBusy()).toBe(true)
    // While the download runs, the view reads as downloading even before the
    // server reports progress.
    expect(form().mlModelView().button).toEqual({ label: t('security.modelDownloading'), disabled: true })
    form().downloadModel()
    expect(api.downloadDetectionModel).toHaveBeenCalledTimes(1)

    call.resolve({ success: true })
    await vi.waitFor(() => expect(form().modelBusy()).toBe(false))
  })
})

describe('createSecurityForm pure helpers (moved verbatim from both twins)', () => {
  it('minutesToLabel wraps the day', () => {
    expect(minutesToLabel(0)).toBe('00:00')
    expect(minutesToLabel(90)).toBe('01:30')
    expect(minutesToLabel(1439)).toBe('23:59')
    expect(minutesToLabel(1440)).toBe('00:00')
  })

  it('webhookHeadersWarning names each shape that would silently drop headers', () => {
    expect(webhookHeadersWarning(undefined)).toBe('')
    expect(webhookHeadersWarning('')).toBe('')
    expect(webhookHeadersWarning('{"x-token":"abc"}')).toBe('')
    expect(webhookHeadersWarning('{')).toBe(t('security.headersInvalid'))
    expect(webhookHeadersWarning('[]')).toBe(t('security.headersNotObject'))
    expect(webhookHeadersWarning('{"x-token":42}')).toBe(t('security.headersNotStrings'))
  })
})
