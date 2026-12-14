import { createSignal, type Accessor, type Setter } from 'solid-js'
import { scheduledStartMs } from '../lib/recordingSettle'
import type { MessageKey } from '../i18n/en'
import type { RecordingConfig } from '../types'

/**
 * The one recording schedule-draft + start choreography behind the classic
 * RecordingCard and the next RecordingPanel: the draft `<input type="time">`
 * string, the start label it switches (`recording.schedule` for a non-empty
 * draft, `recording.start` otherwise), and the start action that materializes
 * a non-empty draft via `scheduledStartMs` (rolling to tomorrow when the
 * picked time already passed today) into `startTimeMs` — or clears it to
 * null for an immediate start — writes the config, and only then starts.
 *
 * `readOnly` is optional: the classic card has no read-only gate and passes
 * none; the next panel passes its `useGuardedWriter` verdict, and a
 * read-only start returns before any write or start call. That gate is the
 * one guard layer for this write path, so both callers pass the raw writer
 * (`setConfig`) — the panel never hands this hook the guarded writer on top
 * of `readOnly`, and the hook's only write is `deps.setConfig` inside the
 * gated `handleStartAction` below, so nothing here bypasses the gate.
 */
export interface RecordingScheduleStartDeps {
  cfg: Accessor<RecordingConfig>
  setConfig: (v: RecordingConfig) => void
  onStartRecording: () => void
  /** Absent means never read-only; the next skin passes its gate. */
  readOnly?: Accessor<boolean>
  /** Clock seam for tests; production defaults to `Date.now`. */
  now?: () => number
}

export interface RecordingScheduleStart {
  scheduleTimeStr: Accessor<string>
  setScheduleTimeStr: Setter<string>
  /** `recording.schedule` while the draft is non-empty, else `recording.start`. */
  recordingStartLabelKey: Accessor<MessageKey>
  handleStartAction: () => void
}

export function createRecordingScheduleStart(deps: RecordingScheduleStartDeps): RecordingScheduleStart {
  const [scheduleTimeStr, setScheduleTimeStr] = createSignal('')
  const recordingStartLabelKey = (): MessageKey =>
    scheduleTimeStr() ? 'recording.schedule' : 'recording.start'

  const handleStartAction = () => {
    if (deps.readOnly?.()) return
    const timeStr = scheduleTimeStr()
    if (timeStr) {
      // Shared HH:mm materialization (lib/recordingSettle's
      // scheduledStartMs, mirroring Kotlin's scheduledStartFor).
      deps.setConfig({ ...deps.cfg(), startTimeMs: scheduledStartMs(timeStr, (deps.now ?? Date.now)()) })
    } else {
      deps.setConfig({ ...deps.cfg(), startTimeMs: null })
    }
    deps.onStartRecording()
  }

  return { scheduleTimeStr, setScheduleTimeStr, recordingStartLabelKey, handleStartAction }
}
