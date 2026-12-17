// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import StreamPreview from './StreamPreview'
import { previewActionsModeStore } from '../lib/previewActionsMode'
import { streamStatsOverlayStore } from '../lib/streamStatsOverlay'
import { endZoneEdit, resetMaskEditStoreForTests, startMotionEdit } from '../lib/maskEditStore'
import { motionOverlayRequested, resetMotionOverlayStoreForTests } from '../lib/motionOverlayStore'
import { en } from '../i18n/en'
import type { PlayerMode } from '../video/playerLadder'

function renderCompactPreview(opts: { webActive?: boolean; rtspActive?: boolean } = {}) {
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>('whep')
  return render(() => (
    <StreamPreview
      status={() => ({
        streaming: {
          isActive: !!(opts.webActive || opts.rtspActive),
          webStreamingEnabled: true,
          webStreamingActive: !!opts.webActive,
          rtspEnabled: true,
          rtspStreamingActive: !!opts.rtspActive,
        },
      } as any)}
      previewVisible={() => !!opts.webActive}
      streamNonce={() => 0}
      streamActionLoading={() => false}
      isRecording={() => false}
      captureMsg={() => ''}
      liveAudioStatus={() => 'idle'}
      recordingTimer={{ formatElapsed: () => '00:00' }}
      playerMode={playerMode}
      setPlayerMode={setPlayerMode}
      handleCapture={() => {}}
      handleStartWebStream={() => {}}
      handleStopWebStream={() => {}}
      handleStartRtspStream={() => {}}
      handleStopRtspStream={() => {}}
      setPreviewVisible={() => {}}
      connectionLost={() => false}
      compactActions
    />
  ))
}

describe('StreamPreview compact action bar (beta UI)', () => {
  beforeEach(() => {
    localStorage.removeItem('lenscast.previewActions')
    previewActionsModeStore().set('compact')
    streamStatsOverlayStore().set('auto')
    resetMotionOverlayStoreForTests()
    resetMaskEditStoreForTests()
  })

  afterEach(() => {
    cleanup()
    resetMotionOverlayStoreForTests()
    resetMaskEditStoreForTests()
  })

  it('defaults to compact mode with icon buttons for secondary controls and full text for important actions', () => {
    renderCompactPreview()
    const bar = document.querySelector('.preview-actions')!
    expect(bar.classList.contains('preview-actions-compact')).toBe(true)
    expect(bar.classList.contains('preview-actions-full')).toBe(false)

    const leftButtons = [...document.querySelectorAll('.preview-actions-left .action-btn')]
    expect(leftButtons).toHaveLength(10)

    // Secondary actions carry .action-btn-icon (collapsed to 32px icons via CSS).
    const iconButtons = leftButtons.filter((b) => b.classList.contains('action-btn-icon'))
    expect(iconButtons).toHaveLength(7)

    // Important actions (Capture, Web Stream, RTSP Stream) remain full-text buttons.
    const fullTextButtons = leftButtons.filter((b) => !b.classList.contains('action-btn-icon'))
    expect(fullTextButtons.map((b) => b.textContent?.trim())).toEqual([
      en['preview.capture'],
      en['preview.webStream'],
      en['preview.rtspStream'],
    ])
  })

  it('attaches data-tooltip and aria-label instead of native title on all controls', () => {
    renderCompactPreview({ webActive: false, rtspActive: true })
    const controls = [...document.querySelectorAll('.preview-actions .action-btn')]
    expect(controls).toHaveLength(11) // 10 action buttons + 1 label toggle

    for (const el of controls) {
      expect(el.getAttribute('data-tooltip')).toBeTruthy()
      expect(el.getAttribute('aria-label')).toBe(el.getAttribute('data-tooltip'))
      expect(el.hasAttribute('title')).toBe(false)
    }

    expect(document.querySelector(`[data-tooltip="${en['preview.webStreamStartTitle']}"]`)).not.toBeNull()
    expect(document.querySelector(`[data-tooltip="${en['preview.rtspStreamStopTitle']}"]`)).not.toBeNull()
  })

  it('names the RTSP lane as on in the preview stage when only RTSP is live', () => {
    renderCompactPreview({ webActive: false, rtspActive: true })
    expect(document.body.textContent).toContain(en['preview.rtspLive'])
    expect(document.body.textContent).not.toContain(en['preview.streamError'])
  })

  it('pins the bar-end bubbles inside the frame: first key left-aligned, toggle right-aligned', () => {
    renderCompactPreview({ webActive: false, rtspActive: true })
    // The bar's first key would push a centered bubble past the left edge —
    // and so does the stats key beside it, which carries the bar's longest
    // bubble in a narrow frame; the trailing toggle would push one past the
    // right. The old positional CSS now travels as data-tooltip-edge on the
    // buttons themselves.
    const leftKeys = [...document.querySelectorAll('.preview-actions-left .action-btn')]
    expect(leftKeys[0].getAttribute('data-tooltip-edge')).toBe('left')
    expect(leftKeys[1].getAttribute('data-tooltip-edge')).toBe('left')
    const toggle = document.querySelector('.preview-actions-toggle')!
    expect(toggle.getAttribute('data-tooltip-edge')).toBe('right')
  })

  it('allows switching between compact icon buttons and full-text buttons and persists the choice', () => {
    renderCompactPreview()
    const bar = document.querySelector('.preview-actions')!
    const toggle = document.querySelector('.preview-actions-toggle') as HTMLButtonElement

    expect(toggle.getAttribute('aria-pressed')).toBe('false')
    expect(toggle.getAttribute('data-tooltip')).toBe(en['preview.actions.showLabels'])

    fireEvent.click(toggle)

    expect(bar.classList.contains('preview-actions-compact')).toBe(false)
    expect(bar.classList.contains('preview-actions-full')).toBe(true)
    expect(toggle.getAttribute('aria-pressed')).toBe('true')
    expect(toggle.getAttribute('data-tooltip')).toBe(en['preview.actions.compactButtons'])
    expect(localStorage.getItem('lenscast.previewActions')).toBe('full')

    fireEvent.click(toggle)

    expect(bar.classList.contains('preview-actions-compact')).toBe(true)
    expect(bar.classList.contains('preview-actions-full')).toBe(false)
    expect(localStorage.getItem('lenscast.previewActions')).toBe('compact')
  })

  it('reflects stats overlay state visually on the stats icon button', () => {
    renderCompactPreview()
    const statsBtn = document.querySelectorAll('.preview-actions-left .action-btn')[1]

    expect(statsBtn.classList.contains('action-btn-toggled')).toBe(false)
    expect(statsBtn.classList.contains('action-btn-muted')).toBe(false)

    fireEvent.click(statsBtn) // auto -> on
    expect(statsBtn.classList.contains('action-btn-toggled')).toBe(true)
    expect(statsBtn.classList.contains('action-btn-muted')).toBe(false)

    fireEvent.click(statsBtn) // on -> off
    expect(statsBtn.classList.contains('action-btn-toggled')).toBe(false)
    expect(statsBtn.classList.contains('action-btn-muted')).toBe(true)
  })

  it("switches the motion overlay on and off from its key, latched in the instrument's cool", () => {
    renderCompactPreview()
    const motionBtn = document.querySelectorAll('.preview-actions-left .action-btn')[2]

    expect(motionBtn.getAttribute('aria-pressed')).toBe('false')
    expect(motionBtn.getAttribute('data-tooltip')).toBe(en['motion.overlay.titleOff'])
    expect(motionBtn.classList.contains('action-btn-cool')).toBe(false)

    fireEvent.click(motionBtn)
    expect(motionOverlayRequested()).toBe(true)
    expect(motionBtn.getAttribute('aria-pressed')).toBe('true')
    expect(motionBtn.getAttribute('data-tooltip')).toBe(en['motion.overlay.titleOn'])
    // A reading of the detector, not an act of the operator's: the cool
    // plate, never the latched keys' amber one.
    expect(motionBtn.classList.contains('action-btn-cool')).toBe(true)
    expect(motionBtn.classList.contains('action-btn-toggled')).toBe(false)

    fireEvent.click(motionBtn)
    expect(motionOverlayRequested()).toBe(false)
    expect(motionBtn.getAttribute('aria-pressed')).toBe('false')
    expect(motionBtn.classList.contains('action-btn-cool')).toBe(false)
  })

  it('stands the motion key down while a motion-zone edit holds the overlay on', () => {
    startMotionEdit()
    renderCompactPreview()
    const motionBtn = document.querySelectorAll('.preview-actions-left .action-btn')[2]

    // The editor has the overlay on its own: the key says so, reads as
    // pressed, and takes no click that could change nothing.
    expect(motionBtn.hasAttribute('disabled')).toBe(true)
    expect(motionBtn.getAttribute('aria-pressed')).toBe('true')
    expect(motionBtn.getAttribute('data-tooltip')).toBe(en['motion.overlay.titleHeld'])
    expect(motionBtn.textContent?.trim()).toBe(en['motion.overlay.label'])

    endZoneEdit()
    expect(motionBtn.hasAttribute('disabled')).toBe(false)
    expect(motionBtn.getAttribute('aria-pressed')).toBe('false')
    expect(motionOverlayRequested()).toBe(false)
  })

  it('leaves classic StreamPreview (without compactActions) untouched', () => {
    const [playerMode, setPlayerMode] = createSignal<PlayerMode>('whep')
    render(() => (
      <StreamPreview
        status={() => null}
        previewVisible={() => false}
        streamNonce={() => 0}
        streamActionLoading={() => false}
        isRecording={() => false}
        captureMsg={() => ''}
        liveAudioStatus={() => 'idle'}
        recordingTimer={{ formatElapsed: () => '00:00' }}
        playerMode={playerMode}
        setPlayerMode={setPlayerMode}
        handleCapture={() => {}}
        handleStartWebStream={() => {}}
        handleStopWebStream={() => {}}
        handleStartRtspStream={() => {}}
        handleStopRtspStream={() => {}}
        setPreviewVisible={() => {}}
        connectionLost={() => false}
      />
    ))

    const bar = document.querySelector('.preview-actions')!
    expect(bar.classList.contains('preview-actions-compact')).toBe(false)
    expect(bar.classList.contains('preview-actions-full')).toBe(false)
    expect(document.querySelector('.preview-actions-toggle')).toBeNull()
  })
})
