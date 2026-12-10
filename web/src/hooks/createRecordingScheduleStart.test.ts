import { afterEach, describe, expect, it, vi } from 'vitest'
import { createRoot, createSignal } from 'solid-js'
import { createRecordingScheduleStart, type RecordingScheduleStart } from './createRecordingScheduleStart'
import type { RecordingConfig } from '../types'

const BASE: RecordingConfig = {
  durationSeconds: 0,
  repeatIntervalSeconds: 0,
  quality: 'HIGH',
  includeAudio: true,
}

const disposers: Array<() => void> = []

afterEach(() => {
  while (disposers.length) disposers.pop()!()
})

function mount(overrides: { readOnly?: boolean } = {}) {
  const [cfg] = createSignal<RecordingConfig>({ ...BASE })
  const [readOnly, setReadOnly] = createSignal(overrides.readOnly ?? false)
  const setConfig = vi.fn()
  const onStartRecording = vi.fn()
  let bundle!: RecordingScheduleStart
  const dispose = createRoot((dispose) => {
    bundle = createRecordingScheduleStart({
      cfg,
      setConfig,
      onStartRecording,
      // A fixed local clock (Sep 9 08:00, 123ms) makes the materialized
      // startTimeMs exact: 10:30 today, now's milliseconds retained.
      now: () => new Date(2026, 8, 9, 8, 0, 0, 123).getTime(),
      readOnly: overrides.readOnly === undefined ? undefined : readOnly,
    })
    return dispose
  })
  disposers.push(dispose)
  return { bundle: () => bundle, cfg, setConfig, onStartRecording, setReadOnly }
}

describe('createRecordingScheduleStart', () => {
  it('an empty draft writes startTimeMs null and starts', () => {
    const { bundle, setConfig, onStartRecording } = mount()

    expect(bundle().recordingStartLabelKey()).toBe('recording.start')
    bundle().handleStartAction()

    expect(setConfig).toHaveBeenCalledWith({ ...BASE, startTimeMs: null })
    expect(onStartRecording).toHaveBeenCalledTimes(1)
  })

  it('a non-empty draft materializes via scheduledStartMs and switches the start label', () => {
    const { bundle, setConfig, onStartRecording } = mount()

    bundle().setScheduleTimeStr('10:30')
    expect(bundle().recordingStartLabelKey()).toBe('recording.schedule')
    bundle().handleStartAction()

    expect(setConfig).toHaveBeenCalledWith({
      ...BASE,
      startTimeMs: new Date(2026, 8, 9, 10, 30, 0, 123).getTime(),
    })
    expect(onStartRecording).toHaveBeenCalledTimes(1)

    bundle().setScheduleTimeStr('')
    expect(bundle().recordingStartLabelKey()).toBe('recording.start')
  })

  it('read-only returns before any write or start; without a gate it proceeds', () => {
    // No readOnly accessor at all — the classic card's shape.
    const open = mount()
    open.bundle().handleStartAction()
    expect(open.setConfig).toHaveBeenCalledTimes(1)
    expect(open.onStartRecording).toHaveBeenCalledTimes(1)

    const gated = mount({ readOnly: true })
    gated.bundle().setScheduleTimeStr('10:30')
    gated.bundle().handleStartAction()
    expect(gated.setConfig).not.toHaveBeenCalled()
    expect(gated.onStartRecording).not.toHaveBeenCalled()

    gated.setReadOnly(false)
    gated.bundle().handleStartAction()
    expect(gated.setConfig).toHaveBeenCalledTimes(1)
    expect(gated.onStartRecording).toHaveBeenCalledTimes(1)
  })
})
