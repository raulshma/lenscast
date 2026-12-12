// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, waitFor } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import MotionOverlayPicture from './MotionOverlayPicture'
import { getMotionLive } from '../api/client'
import { MOTION_LIVE_POLL_MS } from '../hooks/useMotionLive'
import { en } from '../i18n/en'

// The motion overlay as a picture slot's content — the one wiring both shells
// mount (issue #42: the classic dashboard had the switch and never the
// picture). Its contract is the poll's, held to the layer: the detector is
// asked for exactly as long as the host says this picture is the stage, the
// layer stands for exactly that long, and neither outlives it.

vi.mock('../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/client')>()),
  getMotionLive: vi.fn(),
}))

const layer = () => document.querySelector('.nx-motion-layer')

/** Three polls' worth of time: long enough that a poll that should have stopped would have spoken. */
const threePolls = () => new Promise((done) => setTimeout(done, MOTION_LIVE_POLL_MS * 3))

beforeEach(() => {
  vi.mocked(getMotionLive).mockReset()
  vi.mocked(getMotionLive).mockResolvedValue({ stale: true, detections: [] })
})

afterEach(() => {
  cleanup()
})

describe('MotionOverlayPicture', () => {
  it('while the picture is not the stage, draws no layer and asks the detector nothing', async () => {
    render(() => <MotionOverlayPicture active={() => false} media={() => undefined} />)

    await threePolls()

    expect(layer()).toBeNull()
    expect(getMotionLive).not.toHaveBeenCalled()
  })

  it('draws the layer and polls the detector for exactly as long as the picture is the stage', async () => {
    const [onStage, setOnStage] = createSignal(false)
    render(() => <MotionOverlayPicture active={onStage} media={() => undefined} />)

    setOnStage(true)
    await waitFor(() => expect(layer()).not.toBeNull())
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())

    setOnStage(false)
    await waitFor(() => expect(layer()).toBeNull())
    vi.mocked(getMotionLive).mockClear()
    await threePolls()
    expect(getMotionLive).not.toHaveBeenCalled()
  })

  it('a stage handed back draws the layer again, and asks again', async () => {
    const [onStage, setOnStage] = createSignal(true)
    render(() => <MotionOverlayPicture active={onStage} media={() => undefined} />)
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())

    setOnStage(false)
    await waitFor(() => expect(layer()).toBeNull())
    vi.mocked(getMotionLive).mockClear()

    setOnStage(true)
    await waitFor(() => expect(layer()).not.toBeNull())
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())
  })

  it('with detection off the layer stands but the poll rests', async () => {
    render(() => <MotionOverlayPicture active={() => true} media={() => undefined} detectionOn={() => false} />)

    await waitFor(() => expect(layer()).not.toBeNull())
    await threePolls()

    expect(getMotionLive).not.toHaveBeenCalled()
  })

  it('detection switched off mid-stage stops the poll; back on resumes it', async () => {
    const [detectionOn, setDetectionOn] = createSignal(true)
    render(() => <MotionOverlayPicture active={() => true} media={() => undefined} detectionOn={detectionOn} />)

    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())

    setDetectionOn(false)
    vi.mocked(getMotionLive).mockClear()
    await threePolls()
    expect(getMotionLive).not.toHaveBeenCalled()
    // The layer itself stays up (its stale note is the honest surface).
    expect(layer()).not.toBeNull()

    setDetectionOn(true)
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())
  })

  it('while the stage, the layer says why it has no cells to draw', async () => {
    render(() => <MotionOverlayPicture active={() => true} media={() => undefined} />)
    await waitFor(() => expect(layer()).not.toBeNull())

    const note = layer()!.querySelector('[role="status"]')!
    expect(note.textContent).toBe(en['motion.overlay.waiting'])
  })
})
