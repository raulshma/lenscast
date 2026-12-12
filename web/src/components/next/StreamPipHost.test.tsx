// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, waitFor } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import StreamPipHost from './StreamPipHost'
import { hashRouter } from '../../lib/router'
import { registerStageSlot, resetPipStoreForTests } from '../../lib/pipStore'
import { endZoneEdit, resetMaskEditStoreForTests, setMaskEditSession, startMaskEdit, startMotionEdit } from '../../lib/maskEditStore'
import { motionOverlayRequested, resetMotionOverlayStoreForTests, setMotionOverlay } from '../../lib/motionOverlayStore'
import { MOTION_LIVE_POLL_MS } from '../../hooks/useMotionLive'
import { getMotionLive } from '../../api/client'
import { en } from '../../i18n/en'
import { createMaskEditSession, type MaskEditState } from './views/live/masking/maskEditSession'
import type { NextState } from './NextState'
import type { PlayerMode } from '../../video/playerLadder'

// The persistent stream host's browser contract: the player container
// re-parents between the registered stage slot, the mini-player dock and
// the holding pen as the route and the stream state flip — and the dock
// buttons hit exactly the actions they claim (stop, expand, dismiss-only).
// The masking-zone edit rides the same host: its layer is the preview's
// picture slot, and while it runs the strip stands down and the preview's
// own gestures are locked. The motion overlay rides that slot too, on the
// live stage only; its poll of the detector is the one client call mocked.

vi.mock('../../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../api/client')>()),
  getMotionLive: vi.fn(),
}))

// Pin the legacy direct-<img> MJPEG path (see StreamPreview.zoom.test.tsx):
// the fetch reader's termination ladder would hide the stage on jsdom's
// refused fetch and break the re-parenting contract under test.
vi.mock('../../lib/mjpegReader', () => ({
  mjpegFetchSupported: () => false,
  streamMjpegFrames: vi.fn(),
}))

function fixtureState(opts: { streamOn?: boolean; isRecording?: boolean; elapsed?: string } = {}) {
  const [status, setStatus] = createSignal<unknown>(
    opts.streamOn === false
      ? { streaming: { webStreamingActive: false, isActive: false } }
      : { streaming: { webStreamingActive: true, isActive: true } },
  )
  const [previewVisible, setPreviewVisible] = createSignal(true)
  const [isRecording, setIsRecording] = createSignal(opts.isRecording ?? false)
  const [lenses] = createSignal([])
  const [settings] = createSignal(null)
  const stopWebStream = vi.fn()
  const stopRecording = vi.fn()
  const state = {
    status: status as () => unknown,
    previewVisible,
    setPreviewVisible,
    lenses,
    settings,
    updateCamera: () => {},
    handleSelectLens: async () => undefined,
    streamNonce: () => 0,
    streamActionLoading: () => false,
    isRecording,
    captureMsg: () => '',
    liveAudioStatus: () => 'idle',
    recordingTimer: { formatElapsed: () => opts.elapsed ?? '00:00' },
    playerMode: () => 'mjpeg' as PlayerMode,
    setPlayerMode: () => {},
    handleCapture: () => {},
    handleStartWebStream: () => {},
    handleStopWebStream: stopWebStream,
    handleStopRecording: stopRecording,
    handleStartRtspStream: () => {},
    handleStopRtspStream: () => {},
    connectionLost: () => false,
    isViewer: () => false,
  }
  return {
    setStatus: setStatus as (v: unknown) => void,
    setIsRecording,
    stopWebStream,
    stopRecording,
    state: state as unknown as NextState,
  }
}

function host() {
  return document.querySelector('.nx-stream-host') as HTMLElement
}

function dock() {
  return document.querySelector('.nx-pip') as HTMLElement
}

function holding() {
  return document.querySelector('.nx-pip-holding') as HTMLElement
}

describe('StreamPipHost', () => {
  let stage: HTMLDivElement

  beforeEach(() => {
    resetPipStoreForTests()
    resetMaskEditStoreForTests()
    resetMotionOverlayStoreForTests()
    vi.mocked(getMotionLive).mockReset()
    vi.mocked(getMotionLive).mockResolvedValue({ stale: true, detections: [] })
    document.body.innerHTML = ''
    stage = document.createElement('div')
    document.body.appendChild(stage)
    registerStageSlot(stage)
    // Deterministic start: away from the live stage, stream playing.
    hashRouter().navigate({ name: 'media' })
  })

  afterEach(() => {
    cleanup()
    resetMaskEditStoreForTests()
    resetMotionOverlayStoreForTests()
  })

  it('docks the player while away from live with the stream playing', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    expect(dock().classList.contains('nx-pip-hidden')).toBe(false)
    expect(dock().getAttribute('aria-hidden')).toBe('false')
    expect(document.documentElement.hasAttribute('data-pip-dock')).toBe(false)
  })

  it('hands the player to the stage slot on live and back without remounting it', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBeTruthy())
    // Capture identity BEFORE navigating: the re-queried host/player of a
    // remount would satisfy these assertions, the captured ones cannot.
    const hostBefore = host()
    const playerBefore = hostBefore.querySelector('.preview-img')
    expect(playerBefore).toBeTruthy()

    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(hostBefore.parentElement).toBe(stage))
    // No dock element is rendered while the stage hosts the player.
    expect(dock().classList.contains('nx-pip-hidden')).toBe(true)

    hashRouter().navigate({ name: 'media' })
    await waitFor(() => expect(hostBefore.parentElement).toBe(document.querySelector('.nx-pip-slot')))
    // The round trip moved the same elements — no host or player replacement.
    expect(host()).toBe(hostBefore)
    expect(hostBefore.querySelector('.preview-img')).toBe(playerBefore)
  })

  it('parks the player in the holding pen when the stream stops', async () => {
    const { state, setStatus } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    setStatus({ streaming: { webStreamingActive: false, isActive: false } })
    await waitFor(() => expect(host().parentElement).toBe(holding()))
    expect(dock().classList.contains('nx-pip-hidden')).toBe(true)
  })

  it('dismiss (✕) hides the dock without stopping the stream', async () => {
    const { state, stopWebStream } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    fireEvent.click(document.querySelector('.nx-pip .nx-pip-btn:last-child') as HTMLElement)
    await waitFor(() => expect(dock().classList.contains('nx-pip-hidden')).toBe(true))
    expect(host().parentElement).toBe(holding())
    expect(stopWebStream).not.toHaveBeenCalled()
    // The dismissal survives navigation while the same stream session runs.
    hashRouter().navigate({ name: 'live' })
    hashRouter().navigate({ name: 'detection' })
    expect(dock().classList.contains('nx-pip-hidden')).toBe(true)
  })

  it('the dismissal resets when the stream session restarts', async () => {
    const { state, setStatus } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    fireEvent.click(document.querySelector('.nx-pip .nx-pip-btn:last-child') as HTMLElement)
    await waitFor(() => expect(dock().classList.contains('nx-pip-hidden')).toBe(true))
    setStatus({ streaming: { webStreamingActive: false, isActive: false } })
    setStatus({ streaming: { webStreamingActive: true, isActive: true } })
    await waitFor(() => expect(dock().classList.contains('nx-pip-hidden')).toBe(false))
    expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot'))
  })

  it('the stop button calls handleStopWebStream', async () => {
    const { state, stopWebStream } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    fireEvent.click(document.querySelector('.nx-pip-btn-stop') as HTMLElement)
    expect(stopWebStream).toHaveBeenCalledTimes(1)
  })

  it('shows the REC badge while recording, and the stop square still stops only the web stream', async () => {
    const { state, setIsRecording, stopWebStream, stopRecording } = fixtureState({ elapsed: '01:23' })
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))

    const chip = () => document.querySelector('.nx-pip-live') as HTMLElement
    expect(chip().textContent).toContain(en['next.pip.title'])
    expect(chip().classList.contains('nx-pip-rec')).toBe(false)

    setIsRecording(true)
    await waitFor(() => expect(chip().classList.contains('nx-pip-rec')).toBe(true))
    expect(chip().textContent).toContain(en['recording.badge.rec'])
    expect(chip().textContent).toContain('01:23')

    // No new control: the square still stops only the web stream.
    expect(document.querySelectorAll('.nx-pip .nx-pip-btn')).toHaveLength(3)
    fireEvent.click(document.querySelector('.nx-pip-btn-stop') as HTMLElement)
    expect(stopWebStream).toHaveBeenCalledTimes(1)
    expect(stopRecording).not.toHaveBeenCalled()
  })

  it('the tap layer expands back to the live view', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    fireEvent.click(document.querySelector('.nx-pip-tap') as HTMLElement)
    expect(window.location.hash).toBe('#/live')
    await waitFor(() => expect(host().parentElement).toBe(stage))
  })

  // ── The masking-zone edit ──
  // What LiveView does when the store is armed: create the editor and
  // publish it. The commit is injected so no save ever reaches a network.
  function openEdit(state: NextState) {
    const session = createMaskEditSession(state as unknown as MaskEditState, { focusZoneId: null, commit: async () => {} })
    startMaskEdit()
    setMaskEditSession(session)
    return session
  }

  it('an edit hides the camera strip, mounts the zone layer as the container\'s last element, and locks the preview\'s gestures', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(host().parentElement).toBe(stage))
    const box = host().querySelector('.preview-container') as HTMLElement
    expect(document.querySelector('.cam-strip-host')).not.toBeNull()
    expect(box.classList.contains('has-cam-strip')).toBe(true)
    expect(document.querySelector('.nx-mask-layer')).toBeNull()

    const session = openEdit(state)
    await waitFor(() => expect(document.querySelector('.nx-mask-layer')).not.toBeNull())
    // The strip is gone, and the container knows it.
    expect(document.querySelector('.cam-strip-host')).toBeNull()
    expect(box.classList.contains('has-cam-strip')).toBe(false)
    // The layer is the container's last element, above the preview's own overlays.
    expect(box.lastElementChild).toBe(document.querySelector('.nx-mask-layer'))
    // The same elements stayed mounted: the edit re-skins the stage, it does not rebuild it.
    expect(box.querySelector('img.preview-img')).not.toBeNull()
    // The preview's gestures are locked: the wheel over the stage neither zooms nor is swallowed.
    const event = new WheelEvent('wheel', { deltaY: -100, bubbles: true, cancelable: true })
    box.dispatchEvent(event)
    expect(event.defaultPrevented).toBe(false)
    const transform = (box.querySelector('img.preview-img') as HTMLElement).style.transform
    expect(transform).toMatch(/^scale\(1\) translate\(0px(?:, 0px)?\)$/)

    // Done: the strip is back and the layer is gone, with nothing remounted.
    const player = box.querySelector('img.preview-img')
    session.finish()
    await waitFor(() => expect(document.querySelector('.cam-strip-host')).not.toBeNull())
    expect(box.classList.contains('has-cam-strip')).toBe(true)
    expect(document.querySelector('.nx-mask-layer')).toBeNull()
    expect(box.querySelector('img.preview-img')).toBe(player)
  })

  it('armed but unanswered, the edit leaves the stage exactly as it was', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(host().parentElement).toBe(stage))
    startMaskEdit()
    // No session yet (LiveView has not answered): nothing is drawn — but the
    // stage already stands aside for it, the moment the edit is armed.
    await waitFor(() => expect(document.querySelector('.cam-strip-host')).toBeNull())
    expect(document.querySelector('.nx-mask-layer')).toBeNull()
  })

  // ── The motion overlay ──
  // The stage bar's switch (StreamPreview) writes the store; the host, which
  // owns the picture, reads it and polls the detector for as long as it draws.

  it('is on the live stage only: nothing in the dock, no reads away from Live, and none once left', async () => {
    const { state } = fixtureState()
    setMotionOverlay(true)
    render(() => <StreamPipHost state={state} />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    // Docked: the picture is too small to read, so no layer and no reads.
    expect(document.querySelector('.nx-motion-layer')).toBeNull()
    expect(getMotionLive).not.toHaveBeenCalled()

    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(document.querySelector('.nx-motion-layer')).not.toBeNull())
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())

    vi.mocked(getMotionLive).mockClear()
    hashRouter().navigate({ name: 'media' })
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    expect(document.querySelector('.nx-motion-layer')).toBeNull()
    await new Promise((done) => setTimeout(done, MOTION_LIVE_POLL_MS * 3))
    expect(getMotionLive).not.toHaveBeenCalled()
  })

  it('the stage bar’s switch turns it on and off on the stage', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(host().parentElement).toBe(stage))
    expect(document.querySelector('.nx-motion-layer')).toBeNull()

    const key = () => host().querySelectorAll<HTMLButtonElement>('.preview-actions-left .action-btn')[2]
    fireEvent.click(key())
    await waitFor(() => expect(document.querySelector('.nx-motion-layer')).not.toBeNull())
    expect(key()!.getAttribute('aria-pressed')).toBe('true')

    fireEvent.click(key())
    await waitFor(() => expect(document.querySelector('.nx-motion-layer')).toBeNull())
    expect(motionOverlayRequested()).toBe(false)
  })

  it('sits under the zone editor in the slot, so the zones draw over the cells', async () => {
    const { state } = fixtureState()
    setMotionOverlay(true)
    render(() => <StreamPipHost state={state} />)
    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(document.querySelector('.nx-motion-layer')).not.toBeNull())

    openEdit(state)
    await waitFor(() => expect(document.querySelector('.nx-mask-layer')).not.toBeNull())
    const box = host().querySelector('.preview-container') as HTMLElement
    expect(box.lastElementChild).toBe(document.querySelector('.nx-mask-layer'))
    expect(box.lastElementChild!.previousElementSibling).toBe(document.querySelector('.nx-motion-layer'))
  })

  it('a motion-zone edit has the overlay on without the switch, and gives it back when the edit ends', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} />)
    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(host().parentElement).toBe(stage))
    expect(document.querySelector('.nx-motion-layer')).toBeNull()
    expect(getMotionLive).not.toHaveBeenCalled()

    // Armed, and not yet answered by an editor: the overlay is already the
    // edit's, and the switch stands down while it is.
    startMotionEdit()
    await waitFor(() => expect(document.querySelector('.nx-motion-layer')).not.toBeNull())
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())
    const key = host().querySelectorAll<HTMLButtonElement>('.preview-actions-left .action-btn')[2]
    expect(key.disabled).toBe(true)
    expect(key.textContent?.trim()).toBe(en['motion.overlay.label'])

    endZoneEdit()
    await waitFor(() => expect(document.querySelector('.nx-motion-layer')).toBeNull())
    expect(motionOverlayRequested()).toBe(false)
  })
})

// ── The monitoring deck (the viewer shell, issue #40) ──
// With `monitor` the host mounts the deck (StreamPreview's monitor mode) and
// takes none of what rides an operator's picture: no camera strip, no motion
// overlay and its poll, no zone-editor gesture lock. The dock drops the stop
// key a viewer could never press.

describe('StreamPipHost — the monitoring deck', () => {
  let stage: HTMLDivElement

  beforeEach(() => {
    resetPipStoreForTests()
    resetMaskEditStoreForTests()
    resetMotionOverlayStoreForTests()
    vi.mocked(getMotionLive).mockReset()
    vi.mocked(getMotionLive).mockResolvedValue({ stale: true, detections: [] })
    document.body.innerHTML = ''
    stage = document.createElement('div')
    document.body.appendChild(stage)
    registerStageSlot(stage)
    hashRouter().navigate({ name: 'media' })
  })

  afterEach(() => {
    cleanup()
    resetMaskEditStoreForTests()
    resetMotionOverlayStoreForTests()
  })

  async function mountDeckOnStage() {
    const fixture = fixtureState()
    render(() => <StreamPipHost state={fixture.state} monitor />)
    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(host().parentElement).toBe(stage))
    return fixture
  }

  const deckKeys = () => [...host().querySelectorAll('.preview-actions-left .action-btn')].map((key) => key.textContent?.trim())

  it('mounts the monitoring deck — six labelled keys, no icon-first skin', async () => {
    await mountDeckOnStage()
    expect(host().querySelector('.preview-section.preview-section-monitor')).not.toBeNull()
    expect(deckKeys()).toEqual(['Preview: MJPEG', 'Stats: AUTO', en['preview.fullscreen'], en['preview.snap'], en['preview.share'], en['preview.talk']])
    expect(host().querySelector('.preview-actions-compact')).toBeNull()
  })

  it('the dock drops the stop key; expand and dismiss stay', async () => {
    const { state, stopWebStream } = fixtureState()
    render(() => <StreamPipHost state={state} monitor />)
    await waitFor(() => expect(host().parentElement).toBe(document.querySelector('.nx-pip-slot')))
    expect(document.querySelector('.nx-pip-btn-stop')).toBeNull()
    const labels = [...document.querySelectorAll('.nx-pip .nx-pip-btn')].map((button) => button.getAttribute('aria-label'))
    expect(labels).toEqual([en['next.pip.expand'], en['next.pip.close']])
    fireEvent.click(document.querySelector('.nx-pip-tap') as HTMLElement)
    await waitFor(() => expect(host().parentElement).toBe(stage))
    expect(stopWebStream).not.toHaveBeenCalled()
  })

  it('carries no camera strip — the stage is the picture and its keys', async () => {
    await mountDeckOnStage()
    const box = host().querySelector('.preview-container') as HTMLElement
    expect(document.querySelector('.cam-strip-host')).toBeNull()
    expect(box.classList.contains('has-cam-strip')).toBe(false)
  })

  it('draws no motion overlay and asks the detector nothing, however the switch is left', async () => {
    setMotionOverlay(true)
    await mountDeckOnStage()
    expect(document.querySelector('.nx-motion-layer')).toBeNull()
    await new Promise((done) => setTimeout(done, MOTION_LIVE_POLL_MS * 3))
    expect(getMotionLive).not.toHaveBeenCalled()
    // The deck has no motion key to switch it on with either.
    expect(deckKeys()).not.toContain(en['motion.overlay.label'])
  })

  it('keeps its gestures free: an armed zone editor cannot lock the picture', async () => {
    const { state } = fixtureState()
    render(() => <StreamPipHost state={state} monitor />)
    hashRouter().navigate({ name: 'live' })
    await waitFor(() => expect(host().parentElement).toBe(stage))
    const box = host().querySelector('.preview-container') as HTMLElement
    const atRest = /^scale\(1\) translate\(0px(?:, 0px)?\)$/
    const picture = () => (box.querySelector('.preview-img') as HTMLElement).style.transform
    expect(picture()).toMatch(atRest)

    startMaskEdit()
    setMaskEditSession(createMaskEditSession(state as unknown as MaskEditState, { focusZoneId: null, commit: async () => {} }))
    // The wheel over the picture still zooms it: the editor owns nothing here.
    box.dispatchEvent(new WheelEvent('wheel', { deltaY: -100, bubbles: true, cancelable: true }))
    expect(picture()).not.toMatch(atRest)
    await waitFor(() => expect(host().querySelector('.nx-mask-layer')).toBeNull())
  })
})
