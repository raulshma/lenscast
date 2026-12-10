// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import {
  createSystemActions,
  type SystemActions,
  type SystemActionsDeps,
} from './useSystemActions'
import type { CameraResetResponse, SystemRestartResponse } from '../types'
import { t } from '../lib/i18n'

/**
 * The shared system-actions behavior (the useClientsList factory pattern,
 * sans confirm — that presentation stays skin-side) against injected API
 * seams: a typed restart refusal surfaces its localized failure and
 * clears `restarting`, while a success or a dead connection (the expected
 * teardown-before-OK) leaves `restarting` set; reset-camera refetches the
 * status snapshot on success and surfaces typed refusals otherwise;
 * readOnly refuses both verbs in the handlers.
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

function makeApi() {
  const restartApp = vi.fn(async (_mode?: 'soft' | 'process'): Promise<SystemRestartResponse> => ({ success: true }))
  const resetCamera = vi.fn(async (): Promise<CameraResetResponse> => ({ success: true }))
  const refetchStatus = vi.fn(() => undefined)
  return {
    restartApp,
    resetCamera,
    refetchStatus,
    deps: { restartApp, resetCamera, refetchStatus } satisfies Partial<SystemActionsDeps>,
  }
}

function mountActions(deps: SystemActionsDeps) {
  let actions!: SystemActions
  const view = render(() => {
    actions = createSystemActions(deps)
    return <div data-testid="system-actions" />
  })
  return { actions: () => actions, view }
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('createSystemActions restart', () => {
  it('a typed refusal surfaces the localized failure and clears restarting', async () => {
    const api = makeApi()
    api.restartApp.mockResolvedValue({ success: false, reason: 'exact_alarm_not_granted' })
    const { actions } = mountActions(api.deps)

    await actions().restart('process')
    expect(api.restartApp).toHaveBeenCalledWith('process')
    expect(actions().restartFailure()).toBe(t('system.restartDenied.exactAlarm'))
    expect(actions().restarting()).toBe(false)
  })

  it('an unknown refusal reason shows the device hint verbatim', async () => {
    const api = makeApi()
    api.restartApp.mockResolvedValue({ success: false, reason: 'future_reason', hint: 'device says no' })
    const { actions } = mountActions(api.deps)

    await actions().restart('soft')
    expect(actions().restartFailure()).toBe('device says no')
    expect(actions().restarting()).toBe(false)
  })

  it('a successful restart leaves the restarting note standing (happy path)', async () => {
    const api = makeApi()
    const { actions } = mountActions(api.deps)

    await actions().restart('soft')
    expect(api.restartApp).toHaveBeenCalledWith('soft')
    expect(actions().restarting()).toBe(true)
    expect(actions().restartFailure()).toBe('')
  })

  it('a dead connection is the happy path too: restarting stands, no failure', async () => {
    const api = makeApi()
    api.restartApp.mockRejectedValue(new Error('Failed to fetch'))
    const { actions } = mountActions(api.deps)

    await actions().restart('process')
    expect(actions().restarting()).toBe(true)
    expect(actions().restartFailure()).toBe('')
  })

  it('a second restart while one is in flight is swallowed', async () => {
    const gate = deferred<{ success: boolean }>()
    const api = makeApi()
    api.restartApp.mockReturnValue(gate.promise)
    const { actions } = mountActions(api.deps)

    const first = actions().restart('soft')
    expect(actions().restarting()).toBe(true)
    await actions().restart('process')
    expect(api.restartApp).toHaveBeenCalledTimes(1)

    gate.resolve({ success: true })
    await first
    expect(api.restartApp).toHaveBeenCalledTimes(1)
  })
})

describe('createSystemActions resetCamera', () => {
  it('success marks done and refetches the status snapshot', async () => {
    const api = makeApi()
    const { actions } = mountActions(api.deps)

    await actions().resetCamera()
    expect(api.resetCamera).toHaveBeenCalledTimes(1)
    expect(actions().resetDone()).toBe(true)
    expect(api.refetchStatus).toHaveBeenCalledTimes(1)
    expect(actions().resetting()).toBe(false)
    expect(actions().resetFailure()).toBe('')
  })

  it('a typed refusal surfaces its reason and does not refetch', async () => {
    const api = makeApi()
    api.resetCamera.mockResolvedValue({ success: false, verdict: 'REBIND', reason: 'rebind_denied' })
    const { actions } = mountActions(api.deps)

    await actions().resetCamera()
    expect(actions().resetFailure()).toBe(t('system.resetCameraDenied.rebind'))
    expect(actions().resetDone()).toBe(false)
    expect(api.refetchStatus).not.toHaveBeenCalled()
    expect(actions().resetting()).toBe(false)
  })

  it('a thrown request surfaces the generic refusal', async () => {
    const api = makeApi()
    api.resetCamera.mockRejectedValue(new Error('network'))
    const { actions } = mountActions(api.deps)

    await actions().resetCamera()
    expect(actions().resetFailure()).toBe(t('system.resetCameraDenied.generic'))
    expect(actions().resetDone()).toBe(false)
    expect(actions().resetting()).toBe(false)
  })
})

describe('createSystemActions readOnly', () => {
  it('readOnly refuses restart and reset-camera in the handlers', async () => {
    const api = makeApi()
    const { actions } = mountActions({ ...api.deps, readOnly: () => true })

    await actions().restart('soft')
    await actions().resetCamera()
    expect(api.restartApp).not.toHaveBeenCalled()
    expect(api.resetCamera).not.toHaveBeenCalled()
    expect(api.refetchStatus).not.toHaveBeenCalled()
    expect(actions().restarting()).toBe(false)
    expect(actions().resetting()).toBe(false)
  })
})
