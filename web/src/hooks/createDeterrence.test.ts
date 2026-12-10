// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createRoot, createSignal } from 'solid-js'
import { createDeterrence, type Deterrence, type DeterrenceDeps } from './createDeterrence'
import { t } from '../lib/i18n'
import type { DeviceStatus } from '../types'

/**
 * The one deterrence/test-alert bundle in isolation, against injected API
 * seams: the status-mirror settle (every snapshot re-syncs both mirrors, a
 * null snapshot leaves them), the busy latch on every verb, the readOnly
 * gate (including mid-flight flips), and the exact test-alert result
 * strings. The security form re-exposes this bundle flattened — its own
 * test pins the form, this one pins the factory the fields render over.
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

const statusOf = (sirenActive: boolean, torchOn: boolean): DeviceStatus =>
  ({ sirenActive, torchOn }) as unknown as DeviceStatus

const disposers: Array<() => void> = []

afterEach(() => {
  while (disposers.length) disposers.pop()!()
  vi.restoreAllMocks()
})

type ApiOverrides = Partial<Pick<DeterrenceDeps, 'setSiren' | 'setTorch' | 'sendTestAlert'>>

function mount(overrides: {
  status?: DeviceStatus | null
  readOnly?: boolean
  api?: ApiOverrides
} = {}) {
  const [status, setStatus] = createSignal<DeviceStatus | null>(overrides.status ?? null)
  const [readOnly, setReadOnly] = createSignal(overrides.readOnly ?? false)
  const api: Required<ApiOverrides> = {
    setSiren: overrides.api?.setSiren ?? vi.fn(async (_on: boolean) => ({ success: true })),
    setTorch: overrides.api?.setTorch ?? vi.fn(async (_on: boolean) => ({ success: true })),
    sendTestAlert:
      overrides.api?.sendTestAlert ??
      vi.fn(async () => ({ success: true, dispatchedActions: ['webhook', 'mqtt'] })),
  }
  let bundle!: Deterrence
  const dispose = createRoot((dispose) => {
    bundle = createDeterrence({ status, readOnly, ...api })
    return dispose
  })
  disposers.push(dispose)
  return { bundle: () => bundle, api, setStatus, setReadOnly }
}

describe('createDeterrence status mirror', () => {
  it('settles both mirrors from every snapshot, and a null snapshot leaves them alone', async () => {
    const { bundle, setStatus } = mount()
    expect(bundle().sirenOn()).toBe(false)
    expect(bundle().torchOn()).toBe(false)

    setStatus(statusOf(true, false))
    await vi.waitFor(() => expect(bundle().sirenOn()).toBe(true))
    expect(bundle().torchOn()).toBe(false)

    setStatus(statusOf(false, true))
    await vi.waitFor(() => expect(bundle().torchOn()).toBe(true))
    expect(bundle().sirenOn()).toBe(false)

    setStatus(null)
    // Give the effect its turn: the mirrors keep the device's last word.
    await Promise.resolve()
    expect(bundle().sirenOn()).toBe(false)
    expect(bundle().torchOn()).toBe(true)
  })
})

describe('createDeterrence toggles', () => {
  it('calls the injected seam with the flipped value, holds busy in flight, blocks re-entry, and settles the mirror on resolve', async () => {
    const sirenCall = deferred<{ success: boolean }>()
    const { bundle, api } = mount({ api: { setSiren: vi.fn(() => sirenCall.promise) } })

    bundle().toggleSiren()
    expect(api.setSiren).toHaveBeenCalledWith(true)
    expect(bundle().sirenBusy()).toBe(true)
    expect(bundle().sirenOn()).toBe(false)

    bundle().toggleSiren()
    expect(api.setSiren).toHaveBeenCalledTimes(1)

    sirenCall.resolve({ success: true })
    await vi.waitFor(() => expect(bundle().sirenOn()).toBe(true))
    expect(bundle().sirenBusy()).toBe(false)

    // From the settled on-mirror, the next press asks for off.
    bundle().toggleSiren()
    expect(api.setSiren).toHaveBeenLastCalledWith(false)
  })

  it('toggleTorch mirrors the same choreography on its own seam and latch', async () => {
    const torchCall = deferred<{ success: boolean }>()
    const { bundle, api } = mount({ api: { setTorch: vi.fn(() => torchCall.promise) } })

    bundle().toggleTorch()
    expect(api.setTorch).toHaveBeenCalledWith(true)
    expect(bundle().torchBusy()).toBe(true)

    bundle().toggleTorch()
    expect(api.setTorch).toHaveBeenCalledTimes(1)
    // The siren latch is independent: its verb is still free.
    expect(bundle().sirenBusy()).toBe(false)

    torchCall.resolve({ success: true })
    await vi.waitFor(() => expect(bundle().torchOn()).toBe(true))
    expect(bundle().torchBusy()).toBe(false)
  })

  it('a rejected verb leaves the mirror alone and releases busy', async () => {
    const { bundle, api } = mount({
      api: { setTorch: vi.fn(async () => { throw new Error('device busy') }) },
    })
    bundle().toggleTorch()
    await vi.waitFor(() => expect(api.setTorch).toHaveBeenCalledTimes(1))
    await vi.waitFor(() => expect(bundle().torchBusy()).toBe(false))
    expect(bundle().torchOn()).toBe(false)
  })

  it('readOnly gates both toggles and the test alert, and lifting it re-arms them', async () => {
    const { bundle, api, setReadOnly } = mount({ readOnly: true })
    bundle().toggleSiren()
    bundle().toggleTorch()
    bundle().sendTestAlertNow()
    expect(api.setSiren).not.toHaveBeenCalled()
    expect(api.setTorch).not.toHaveBeenCalled()
    expect(api.sendTestAlert).not.toHaveBeenCalled()
    expect(bundle().sirenBusy()).toBe(false)
    expect(bundle().torchBusy()).toBe(false)
    expect(bundle().testAlertBusy()).toBe(false)

    setReadOnly(false)
    bundle().toggleSiren()
    await vi.waitFor(() => expect(api.setSiren).toHaveBeenCalledWith(true))
  })
})

describe('createDeterrence test alert', () => {
  it('names the dispatched channels on success', async () => {
    const { bundle, api } = mount()
    bundle().sendTestAlertNow()
    expect(api.sendTestAlert).toHaveBeenCalledTimes(1)
    await vi.waitFor(() =>
      expect(bundle().testAlertResult()).toBe(t('security.testAlertVia', { channels: 'webhook, mqtt' })),
    )
    expect(bundle().testAlertBusy()).toBe(false)
  })

  it('reads honestly with no channel, on an unsuccessful verdict, and on a rejection', async () => {
    const noChannel = mount({
      api: { sendTestAlert: vi.fn(async () => ({ success: true, dispatchedActions: [] })) },
    })
    noChannel.bundle().sendTestAlertNow()
    await vi.waitFor(() => expect(noChannel.bundle().testAlertResult()).toBe(t('security.testAlertNoChannel')))

    const unsuccessful = mount({
      api: { sendTestAlert: vi.fn(async () => ({ success: false, dispatchedActions: [] })) },
    })
    unsuccessful.bundle().sendTestAlertNow()
    await vi.waitFor(() => expect(unsuccessful.bundle().testAlertResult()).toBe(t('security.testAlertUnavailable')))

    const rejected = mount({
      api: { sendTestAlert: vi.fn(async () => { throw new Error('offline') }) },
    })
    rejected.bundle().sendTestAlertNow()
    await vi.waitFor(() => expect(rejected.bundle().testAlertResult()).toBe(t('security.testAlertFailed')))
    expect(rejected.bundle().testAlertBusy()).toBe(false)
  })

  it('holds busy while in flight, blocks a second send, and clears the previous result at send', async () => {
    const call = deferred<{ success: boolean; dispatchedActions: string[] }>()
    const sendTestAlert = vi
      .fn()
      .mockResolvedValueOnce({ success: true, dispatchedActions: ['webhook'] })
      .mockImplementationOnce(() => call.promise)
    const { bundle, api } = mount({ api: { sendTestAlert } })

    bundle().sendTestAlertNow()
    await vi.waitFor(() => expect(bundle().testAlertResult()).toBe(t('security.testAlertVia', { channels: 'webhook' })))

    bundle().sendTestAlertNow()
    expect(api.sendTestAlert).toHaveBeenCalledTimes(2)
    expect(bundle().testAlertBusy()).toBe(true)
    expect(bundle().testAlertResult()).toBe('')

    bundle().sendTestAlertNow()
    expect(api.sendTestAlert).toHaveBeenCalledTimes(2)

    call.resolve({ success: true, dispatchedActions: ['mqtt'] })
    await vi.waitFor(() => expect(bundle().testAlertResult()).toBe(t('security.testAlertVia', { channels: 'mqtt' })))
    expect(bundle().testAlertBusy()).toBe(false)
  })
})
