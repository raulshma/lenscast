import type { IntervalCaptureStatus, RecordingFailure, RecordingStatus } from '../types'
import type { MessageKey } from '../i18n/en'

// Pure status-settlement verdicts for recording and interval capture.
// An accepted start or stop sets a pending action instead of writing flags
// optimistically; status reads settle the pending action only when the device
// confirms the expected state or reports a new failure, holding non-confirming
// reads in between.

export type PendingAction = 'start' | 'stop'

/** Fast poll cadence while a start or stop is awaiting device confirmation. */
export const PENDING_POLL_MS = 500

/** Maximum wait before giving up on pending confirmation and unlocking the button. */
export const PENDING_TIMEOUT_MS = 15_000

export interface RecordingSettleResult {
  /** Next pending state: null once confirmed or failed, unchanged when held. */
  nextPending: PendingAction | null
  /** True when the status flags should be written to UI signals. */
  applyFlags: boolean
  /** Updated high-water failure timestamp (0 once seeded with no failure). */
  seenFailureAtMs: number
  /** Newly surfaced failure to toast/display, if any. */
  failure: RecordingFailure | null
}

export interface IntervalSettleResult {
  /** Next pending state: null once confirmed, unchanged when held. */
  nextPending: PendingAction | null
  /** True when the status flags should be written to UI signals. */
  applyFlags: boolean
}

export interface PendingVerbState {
  isPending: boolean
  isStop: boolean
  labelKey: MessageKey
}

function settlePending(
  pending: PendingAction | null,
  active: boolean,
): { nextPending: PendingAction | null; applyFlags: boolean } {
  if (pending === 'start') {
    return active ? { nextPending: null, applyFlags: true } : { nextPending: 'start', applyFlags: false }
  }
  if (pending === 'stop') {
    return !active ? { nextPending: null, applyFlags: true } : { nextPending: 'stop', applyFlags: false }
  }
  return { nextPending: null, applyFlags: true }
}

/**
 * Resolves a verb button's disabled state, destructive polarity, and i18n
 * key from the pending action and active state so all panels share one rule.
 */
export function pendingVerbState(
  pending: PendingAction | null,
  active: boolean,
  keys: { start: MessageKey; starting: MessageKey; stop: MessageKey; stopping: MessageKey },
): PendingVerbState {
  if (pending === 'start') return { isPending: true, isStop: false, labelKey: keys.starting }
  if (pending === 'stop') return { isPending: true, isStop: true, labelKey: keys.stopping }
  return { isPending: false, isStop: active, labelKey: active ? keys.stop : keys.start }
}

/**
 * The recording start/stop verb every surface shares: active is recording
 * OR scheduled, the stop label distinguishes a live recording
 * (`recording.stop`) from a merely armed schedule
 * (`recording.stopScheduled`), and the start label is the caller's to pick
 * (a non-empty schedule draft switches it to `recording.schedule`; hosts
 * without a draft pass nothing and get `recording.start`).
 */
export function recordingVerbState(
  pending: PendingAction | null,
  isRecording: boolean,
  isScheduled: boolean,
  startLabelKey?: MessageKey,
): PendingVerbState {
  return pendingVerbState(pending, isRecording || isScheduled, {
    start: startLabelKey ?? 'recording.start',
    starting: 'recording.starting',
    stop: isRecording ? 'recording.stop' : 'recording.stopScheduled',
    stopping: 'recording.stopping',
  })
}

/** The interval-capture start/stop verb every surface shares. */
export function intervalVerbState(
  pending: PendingAction | null,
  isRunning: boolean,
): PendingVerbState {
  return pendingVerbState(pending, isRunning, {
    start: 'interval.start',
    starting: 'interval.starting',
    stop: 'interval.stop',
    stopping: 'interval.stopping',
  })
}

/**
 * Decides what a single `GET /api/recording/status` read settles.
 *
 * - The first read (`seenFailureAtMs === null`) seeds the seen-failure marker
 *   so an older failure already sitting on the device is never re-toasted on load.
 * - A newer failure (`lastFailure.atMs > seenFailureAtMs`) clears any pending
 *   action, applies the device's flags, and surfaces the failure once.
 * - A confirming read (`isRecording || isScheduled` for `'start'`, neither for
 *   `'stop'`) clears pending and applies the flags.
 * - Any other read while pending is held (`applyFlags: false`).
 */
export function settleRecordingStatus(
  status: RecordingStatus,
  pending: PendingAction | null,
  seenFailureAtMs: number | null,
): RecordingSettleResult {
  const incomingFailure = status.lastFailure ?? null
  let nextSeen: number
  let newFailure: RecordingFailure | null = null

  if (seenFailureAtMs === null) {
    nextSeen = incomingFailure ? incomingFailure.atMs : 0
  } else if (incomingFailure && incomingFailure.atMs > seenFailureAtMs) {
    nextSeen = incomingFailure.atMs
    newFailure = incomingFailure
  } else {
    nextSeen = seenFailureAtMs
  }

  if (newFailure !== null) {
    return {
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: nextSeen,
      failure: newFailure,
    }
  }

  const settled = settlePending(pending, status.isRecording || (status.isScheduled ?? false))
  return {
    ...settled,
    seenFailureAtMs: nextSeen,
    failure: null,
  }
}

/**
 * The next occurrence of the wall-clock `"HH:mm"` in `timeStr` after `now`
 * (ms epoch): today when that time has not passed yet, tomorrow when it
 * has. Seconds are zeroed on the result; milliseconds are retained from
 * `now`, exactly as the Kotlin twin `RecordingConfig.scheduledStartFor`
 * (capture/model/CaptureHistory.kt) retains them — it sets HOUR_OF_DAY,
 * MINUTE, and SECOND on a `Calendar` seeded at `now` and never touches
 * MILLISECOND, so this calls `setHours(h, m, 0)` without a millisecond
 * argument and the `Date` keeps `now`'s ms. This is the shared
 * materialization the classic RecordingCard and the next RecordingPanel
 * each hand-rolled inline at the start verb, and it mirrors the Kotlin
 * twin including its lenient-calendar normalization: out-of-range fields
 * (`"25:70"`) roll over via `Date` exactly as the Kotlin `Calendar` set
 * rolls them — for a web caller the only source is an
 * `<input type="time">`, whose values are in range or empty.
 *
 * Rollover boundary: rolls only when the target is strictly before `now`
 * (`<`), mirroring Kotlin. At ms granularity picking the current minute
 * yields a candidate equal to `now` (the retained ms are `now`'s), which
 * stays today; the previous web zeroing of ms made `now`+1ms roll to
 * tomorrow instead, diverging from Kotlin at exactly that boundary.
 *
 * Invalid input (empty string, missing or non-numeric parts) yields NaN,
 * preserved verbatim from the twins' inline `split(':').map(Number)` +
 * `setHours` flow (`setHours(NaN)` produces an Invalid Date). Callers
 * only invoke this for a non-empty time draft.
 */
export function scheduledStartMs(timeStr: string, now: number): number {
  const [hours, minutes] = timeStr.split(':').map(Number)
  const scheduled = new Date(now)
  scheduled.setHours(hours, minutes, 0)
  if (scheduled.getTime() < now) {
    scheduled.setDate(scheduled.getDate() + 1)
  }
  return scheduled.getTime()
}

/** Decides what a single `GET /api/capture/interval/status` read settles. */
export function settleIntervalStatus(
  status: IntervalCaptureStatus,
  pending: PendingAction | null,
): IntervalSettleResult {
  return settlePending(pending, status.isRunning)
}
