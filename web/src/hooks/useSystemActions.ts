import { createSignal, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import { resetCameraFailureDisplay, restartRefusalDisplay } from '../lib/reliabilityHints'
import { t } from '../lib/i18n'

/**
 * The system restart/reset-camera actions, one factory consumed by two
 * thin skins: the classic `components/SystemPanel.tsx` and the next kit
 * panel `components/next/views/live/SystemInfoPanel.tsx` (the
 * useClientsList precedent: the factory owns the typed-refusal handling,
 * the dead-connection-is-happy-path restart semantics and the
 * reset→refetch choreography; the skins keep only markup).
 *
 * Sans confirm by design: the confirmation presentation stays skin-side —
 * classic wraps `restart` in `window.confirm`, next keeps its
 * `ConfirmDialog` (closing it before calling `restart`, as its handler
 * always did). The twins' action bodies were verbatim-identical except
 * the next panel's additive readOnly gates (now a factory option classic
 * simply doesn't pass) and classic's `restarting()` re-entry guard (now
 * in the factory too; next's UI already prevented re-entry, so no
 * reachable behavior changes).
 *
 * Restart semantics preserved exactly: a typed refusal
 * (`success: false`) surfaces the localized failure and lets the
 * "restarting" note go; a success — or a dead connection, the expected
 * teardown-before-OK — leaves `restarting` set, because nothing will
 * repaint the panel until the dashboard reconnects to the fresh session.
 * The soft mode has no quit at all: its dropped response is chased by the
 * api client's own /api/system poll.
 */

export type SystemRestartMode = 'soft' | 'process'

export interface SystemActionsDeps {
  /** True for a viewer-role session: restart and reset-camera refuse in the handlers themselves. */
  readOnly?: Accessor<boolean>
  /** Re-reads the status snapshot after a successful camera reset (the skins own that resource). */
  refetchStatus?: () => void
  /** API seams — production defaults are the api client; tests inject fakes. */
  restartApp?: typeof api.restartApp
  resetCamera?: typeof api.resetCamera
}

export interface SystemActions {
  restarting: Accessor<boolean>
  setRestarting: Setter<boolean>
  restartFailure: Accessor<string>
  setRestartFailure: Setter<string>
  resetting: Accessor<boolean>
  setResetting: Setter<boolean>
  resetDone: Accessor<boolean>
  setResetDone: Setter<boolean>
  resetFailure: Accessor<string>
  setResetFailure: Setter<string>
  readOnly: Accessor<boolean>
  /** Fire a restart (already confirmed by the skin's presentation layer). */
  restart: (mode: SystemRestartMode) => Promise<void>
  /** One bounded camera rebind; the server never stops. */
  resetCamera: () => Promise<void>
}

export function createSystemActions(deps: SystemActionsDeps = {}): SystemActions {
  const restartAppApi = deps.restartApp ?? api.restartApp
  const resetCameraApi = deps.resetCamera ?? api.resetCamera

  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const [restarting, setRestarting] = createSignal(false)
  const [restartFailure, setRestartFailure] = createSignal('')
  const [resetting, setResetting] = createSignal(false)
  const [resetDone, setResetDone] = createSignal(false)
  const [resetFailure, setResetFailure] = createSignal('')

  // Issue #18's App-Restart button: the device schedules its own relaunch and
  // quits, so the request failing with a dead connection is the happy path —
  // the note is shown either way and the dashboard's status polling
  // reconnects to the fresh session. The typed refusal (blueprint item 8) is
  // different: the pre-check refused BEFORE the device quit — nothing
  // restarted, no reconnect will follow, so the localized failure replaces
  // the restarting note.
  const restart = async (mode: SystemRestartMode) => {
    if (readOnly()) return
    if (restarting()) return
    setRestarting(true)
    setRestartFailure('')
    try {
      const result = await restartAppApi(mode)
      if (result.success === false) {
        const display = restartRefusalDisplay(result)
        setRestartFailure('messageKey' in display ? t(display.messageKey) : display.deviceHint)
        setRestarting(false)
      }
    } catch {
      // Expected: the teardown can kill the connection before the OK lands.
    }
  }

  // The reset-camera lever (blueprint item 10): one bounded rebind, the
  // server never stops — the typed answer surfaces a policy refusal's reason
  // instead of a silent shrug.
  const resetCamera = async () => {
    if (readOnly()) return
    setResetting(true)
    setResetDone(false)
    setResetFailure('')
    try {
      const result = await resetCameraApi()
      if (result.success) {
        setResetDone(true)
        deps.refetchStatus?.()
      } else {
        const display = resetCameraFailureDisplay(result)
        setResetFailure('messageKey' in display ? t(display.messageKey) : display.deviceHint)
      }
    } catch {
      setResetFailure(t('system.resetCameraDenied.generic'))
    }
    setResetting(false)
  }

  return {
    restarting, setRestarting,
    restartFailure, setRestartFailure,
    resetting, setResetting,
    resetDone, setResetDone,
    resetFailure, setResetFailure,
    readOnly,
    restart,
    resetCamera,
  }
}
