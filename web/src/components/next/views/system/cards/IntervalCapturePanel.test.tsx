// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { en } from '../../../../../i18n/en'
import type { IntervalCaptureConfig } from '../../../../../types'
import type { PendingAction } from '../../../../../lib/recordingSettle'
import IntervalCapturePanel from './IntervalCapturePanel'

afterEach(cleanup)

const START = en['interval.start']
const STARTING = en['interval.starting']
const STOP = en['interval.stop']
const STOPPING = en['interval.stopping']

/** Mounted the way the capture tab's rack does — NO InspectorSectionContext. */
function mountPanel() {
  const [intervalConfig] = createSignal<IntervalCaptureConfig>({
    intervalSeconds: 60,
    totalCaptures: 10,
    flashMode: 'OFF',
  })
  const [intervalRunning, setIntervalRunning] = createSignal(false)
  const [intervalPending, setIntervalPending] = createSignal<PendingAction | null>(null)
  const handleStartIntervalCapture = vi.fn()
  const handleStopIntervalCapture = vi.fn()
  const view = render(() => (
    <IntervalCapturePanel
      intervalConfig={intervalConfig}
      setIntervalConfig={() => {}}
      intervalRunning={intervalRunning}
      intervalCompleted={() => 0}
      intervalPending={intervalPending}
      handleStartIntervalCapture={handleStartIntervalCapture}
      handleStopIntervalCapture={handleStopIntervalCapture}
    />
  ))
  const verb = (name: string) => view.getByRole('button', { name })
  const queryVerb = (name: string) => view.queryByRole('button', { name })
  return { view, setIntervalRunning, setIntervalPending, handleStartIntervalCapture, handleStopIntervalCapture, verb, queryVerb }
}

describe('IntervalCapturePanel verb button in a rack', () => {
  // The second victim of the issue #32 seam: a conditional written directly
  // under a SettingItem froze on its mount-time branch outside the
  // inspector, so a running capture could not be stopped from this panel.
  it('flips Start → Stop while the run is live, and Stop → Start when it ends', () => {
    const panel = mountPanel()

    fireEvent.click(panel.verb(START))
    expect(panel.handleStartIntervalCapture).toHaveBeenCalledTimes(1)

    panel.setIntervalRunning(true)

    expect(panel.queryVerb(START)).toBeNull()
    expect(panel.view.getByRole('status').textContent).toContain('0')
    fireEvent.click(panel.verb(STOP))
    expect(panel.handleStopIntervalCapture).toHaveBeenCalledTimes(1)
    expect(panel.handleStartIntervalCapture).toHaveBeenCalledTimes(1)

    panel.setIntervalRunning(false)

    expect(panel.queryVerb(STOP)).toBeNull()
    expect(panel.verb(START)).toBeTruthy()
  })

  it('shows a disabled Starting… / Stopping… verb while pending', () => {
    const panel = mountPanel()

    panel.setIntervalPending('start')
    const startingBtn = panel.verb(STARTING) as HTMLButtonElement
    expect(startingBtn.disabled).toBe(true)
    fireEvent.click(startingBtn)
    expect(panel.handleStartIntervalCapture).not.toHaveBeenCalled()

    panel.setIntervalPending(null)
    panel.setIntervalRunning(true)

    panel.setIntervalPending('stop')
    const stoppingBtn = panel.verb(STOPPING) as HTMLButtonElement
    expect(stoppingBtn.disabled).toBe(true)
    fireEvent.click(stoppingBtn)
    expect(panel.handleStopIntervalCapture).not.toHaveBeenCalled()
  })
})
