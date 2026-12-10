import { createEffect, createSignal, type Accessor } from 'solid-js'
import * as api from '../api/client'
import { t } from '../lib/i18n'
import type { DeviceStatus } from '../types'

/**
 * The one deterrence + test-alert bundle: siren/torch mirrors, their
 * busy-guarded verbs, and the test-alert verdict. (`createSecurityForm`
 * re-exports it flattened for the classic skin; the next `SecurityPanel`
 * and `CustomSectionPanel` hand the same bundle to the siren/torch/test-alert
 * fields, so a host runs exactly one status-mirror effect — never one per
 * field, and never a second live set beside the form's.)
 *
 * Deterrence truth lives on the device: auto-deterrence (or another tab,
 * or the phone itself) can flip siren/torch without this client's
 * involvement, so every status snapshot re-syncs both mirrors
 * unconditionally. A snapshot that raced an optimistic flip can momentarily
 * revert it; the next snapshot (or the action's own settle) puts the mirror
 * on the device's answer. A null snapshot leaves both mirrors alone.
 */
export interface DeterrenceDeps {
  status: Accessor<DeviceStatus | null>
  /** Absent means never read-only; the next/custom skins pass their gate. */
  readOnly?: Accessor<boolean>
  /** Action seams — production defaults are the api client; tests inject fakes. */
  setSiren?: typeof api.setSiren
  setTorch?: typeof api.setTorch
  sendTestAlert?: typeof api.sendTestAlert
}

export interface Deterrence {
  sirenOn: Accessor<boolean>
  sirenBusy: Accessor<boolean>
  torchOn: Accessor<boolean>
  torchBusy: Accessor<boolean>
  toggleSiren: () => void
  toggleTorch: () => void
  testAlertBusy: Accessor<boolean>
  testAlertResult: Accessor<string>
  sendTestAlertNow: () => void
}

export function createDeterrence(deps: DeterrenceDeps): Deterrence {
  const isReadOnly = () => deps.readOnly?.() ?? false

  const [sirenOn, setSirenOn] = createSignal(false)
  const [sirenBusy, setSirenBusy] = createSignal(false)
  const [torchOn, setTorchOn] = createSignal(false)
  const [torchBusy, setTorchBusy] = createSignal(false)
  const [testAlertBusy, setTestAlertBusy] = createSignal(false)
  const [testAlertResult, setTestAlertResult] = createSignal('')

  createEffect(() => {
    const device = deps.status()
    if (device) {
      setSirenOn(device.sirenActive)
      setTorchOn(device.torchOn)
    }
  })

  // The busy-guard choreography every action here shares: a re-entrancy
  // guard, the call, and a finally that always releases.
  function runGuarded(busy: () => boolean, setBusy: (v: boolean) => void, action: () => Promise<unknown>) {
    if (isReadOnly() || busy()) return
    setBusy(true)
    action()
      .catch(() => {})
      .finally(() => setBusy(false))
  }

  function toggleSiren() {
    const next = !sirenOn()
    runGuarded(sirenBusy, setSirenBusy, () => (deps.setSiren ?? api.setSiren)(next).then(() => setSirenOn(next)))
  }

  function toggleTorch() {
    const next = !torchOn()
    runGuarded(torchBusy, setTorchBusy, () => (deps.setTorch ?? api.setTorch)(next).then(() => setTorchOn(next)))
  }

  function sendTestAlertNow() {
    if (isReadOnly() || testAlertBusy()) return
    setTestAlertBusy(true)
    setTestAlertResult('')
    ;(deps.sendTestAlert ?? api.sendTestAlert)()
      .then((result) => {
        setTestAlertResult(
          result.success
            ? result.dispatchedActions.length > 0
              ? t('security.testAlertVia', { channels: result.dispatchedActions.join(', ') })
              : t('security.testAlertNoChannel')
            : t('security.testAlertUnavailable'),
        )
      })
      .catch(() => setTestAlertResult(t('security.testAlertFailed')))
      .finally(() => setTestAlertBusy(false))
  }

  return {
    sirenOn,
    sirenBusy,
    torchOn,
    torchBusy,
    toggleSiren,
    toggleTorch,
    testAlertBusy,
    testAlertResult,
    sendTestAlertNow,
  }
}
