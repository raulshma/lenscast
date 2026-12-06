// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { en } from '../../../../../i18n/en'
import type { RecordingConfig } from '../../../../../types'
import type { PendingAction } from '../../../../../lib/recordingSettle'
import RecordingPanel from './RecordingPanel'

afterEach(cleanup)

const START = en['recording.start']
const STARTING = en['recording.starting']
const STOP = en['recording.stop']
const STOPPING = en['recording.stopping']
const STOP_SCHEDULED = en['recording.stopScheduled']

/**
 * Mounts the panel the way the capture tab's rack does — with NO
 * InspectorSectionContext, so every SettingItem takes its bare-children
 * path. The live inspector (the provider path) renders this panel too.
 */
function mountPanel(initial: { isRecording?: boolean; isScheduled?: boolean } = {}) {
  const [recordingConfig] = createSignal<RecordingConfig>({
    durationSeconds: 0,
    repeatIntervalSeconds: 0,
    quality: 'HIGH',
    includeAudio: true,
  })
  const [isRecording, setIsRecording] = createSignal(initial.isRecording ?? false)
  const [isScheduled, setIsScheduled] = createSignal(initial.isScheduled ?? false)
  const [recordingPending, setRecordingPending] = createSignal<PendingAction | null>(null)
  const handleStartRecording = vi.fn()
  const handleStopRecording = vi.fn()
  const view = render(() => (
    <RecordingPanel
      recordingConfig={recordingConfig}
      setRecordingConfig={() => {}}
      isRecording={isRecording}
      isScheduled={isScheduled}
      scheduledStartTimeMs={() => null}
      recordingPending={recordingPending}
      recordingTimer={{ formatElapsed: () => '00:00' }}
      handleStartRecording={handleStartRecording}
      handleStopRecording={handleStopRecording}
    />
  ))
  const verb = (name: string) => view.getByRole('button', { name })
  const queryVerb = (name: string) => view.queryByRole('button', { name })
  return { view, setIsRecording, setIsScheduled, setRecordingPending, handleStartRecording, handleStopRecording, verb, queryVerb }
}

describe('RecordingPanel verb button in a rack', () => {
  it('flips Start → Stop once the recording comes live, and stops through the stop path', () => {
    const panel = mountPanel()

    fireEvent.click(panel.verb(START))
    expect(panel.handleStartRecording).toHaveBeenCalledTimes(1)
    expect(panel.handleStopRecording).not.toHaveBeenCalled()

    panel.setIsRecording(true)

    // Issue #32: the verb used to stay "Start Recording" for the whole take,
    // so a second click re-posted start (silently dropped server-side) and
    // the panel offered no way to stop the recording.
    expect(panel.queryVerb(START)).toBeNull()
    fireEvent.click(panel.verb(STOP))
    expect(panel.handleStopRecording).toHaveBeenCalledTimes(1)
    expect(panel.handleStartRecording).toHaveBeenCalledTimes(1)
  })

  it('flips Stop → Start once the recording ends', () => {
    const panel = mountPanel({ isRecording: true })
    expect(panel.queryVerb(START)).toBeNull()

    panel.setIsRecording(false)

    expect(panel.queryVerb(STOP)).toBeNull()
    expect(panel.verb(START)).toBeTruthy()
  })

  it('flips Start → Stop Scheduled while a schedule is armed', () => {
    const panel = mountPanel()

    panel.setIsScheduled(true)

    expect(panel.queryVerb(START)).toBeNull()
    fireEvent.click(panel.verb(STOP_SCHEDULED))
    expect(panel.handleStopRecording).toHaveBeenCalledTimes(1)

    panel.setIsScheduled(false)
    expect(panel.queryVerb(STOP_SCHEDULED)).toBeNull()
    expect(panel.verb(START)).toBeTruthy()
  })

  it('keeps the tally and the banner in step with the same state', () => {
    const panel = mountPanel()
    expect(panel.view.queryByText(en['recording.badge.rec'])).toBeNull()

    panel.setIsRecording(true)

    expect(panel.view.getByText(en['recording.badge.rec'])).toBeTruthy()
    expect(panel.view.getByRole('status').textContent).toContain(
      en['recording.active'].replace('{time}', '00:00'),
    )
  })

  it('shows a disabled Starting… / Stopping… verb while pending', () => {
    const panel = mountPanel()

    panel.setRecordingPending('start')
    const startingBtn = panel.verb(STARTING) as HTMLButtonElement
    expect(startingBtn.disabled).toBe(true)
    fireEvent.click(startingBtn)
    expect(panel.handleStartRecording).not.toHaveBeenCalled()

    panel.setRecordingPending(null)
    panel.setIsRecording(true)
    expect((panel.verb(STOP) as HTMLButtonElement).disabled).toBe(false)

    panel.setRecordingPending('stop')
    const stoppingBtn = panel.verb(STOPPING) as HTMLButtonElement
    expect(stoppingBtn.disabled).toBe(true)
    fireEvent.click(stoppingBtn)
    expect(panel.handleStopRecording).not.toHaveBeenCalled()
  })
})
