// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import StreamPreview from './StreamPreview'
import { t } from '../lib/i18n'
import type { PlayerMode } from '../video/playerLadder'
import type { DeviceStatus } from '../types'

// The remembered preview stream (issue #41): the player button is the
// operator choosing a rung, so it goes through the remembering setter
// (`choosePlayerMode`, which stores the choice for the next visit); the
// ladder's own moves — a rung giving up — go through the plain one and are
// forgotten with the session. The two setters are told apart here by spies.

vi.mock('../lib/whepClient', () => ({
  createWhepPlayer: () => ({ start: vi.fn(), stop: vi.fn() }),
}))
vi.mock('../video/h264Player', () => ({
  createH264Player: () => ({ start: vi.fn(), stop: vi.fn() }),
  h264Supported: () => true,
  wsUrl: (path: string) => `ws://localhost/ws/${path}`,
}))
vi.mock('../lib/mjpegReader', () => ({
  mjpegFetchSupported: () => false,
  streamMjpegFrames: vi.fn(),
}))

function mountPreview(initialMode: PlayerMode = 'whep', withChooser = true) {
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>(initialMode)
  const move = vi.fn((mode: PlayerMode) => setPlayerMode(mode))
  const choose = vi.fn((mode: PlayerMode) => setPlayerMode(mode))
  const view = render(() => (
    <StreamPreview
      status={() => ({ streaming: { webStreamingActive: true } }) as DeviceStatus}
      previewVisible={() => true}
      streamNonce={() => 0}
      streamActionLoading={() => false}
      isRecording={() => false}
      captureMsg={() => ''}
      liveAudioStatus={() => 'idle'}
      recordingTimer={{ formatElapsed: () => '00:00' }}
      playerMode={playerMode}
      setPlayerMode={move}
      choosePlayerMode={withChooser ? choose : undefined}
      handleCapture={() => {}}
      handleStartWebStream={() => {}}
      handleStopWebStream={() => {}}
      handleStartRtspStream={() => {}}
      handleStopRtspStream={() => {}}
      setPreviewVisible={() => {}}
      connectionLost={() => false}
    />
  ))
  const label = (mode: string) => t('preview.playerLabel', { mode })
  return { view, playerMode, move, choose, label }
}

afterEach(() => cleanup())

describe('the player button and the remembered preview stream', () => {
  it('the button is the operator choosing: one step down the ladder, through the remembering setter', () => {
    const preview = mountPreview('whep')
    for (const [from, to] of [['whep', 'h264'], ['h264', 'mjpeg'], ['mjpeg', 'hls'], ['hls', 'whep']] as const) {
      fireEvent.click(preview.view.getByText(preview.label(from.toUpperCase())))
      expect(preview.playerMode(), `${from} → ${to}`).toBe(to)
    }
    expect(preview.choose.mock.calls.map(([mode]) => mode)).toEqual(['h264', 'mjpeg', 'hls', 'whep'])
    expect(preview.move).not.toHaveBeenCalled()
  })

  it('a host that offers no remembering setter still gets its button', () => {
    const preview = mountPreview('mjpeg', false)
    fireEvent.click(preview.view.getByText(preview.label('MJPEG')))
    expect(preview.playerMode()).toBe('hls')
    expect(preview.move).toHaveBeenCalledWith('hls')
  })

  it("the ladder's own demotion is not a choice: the plain setter, and nothing remembered", () => {
    const preview = mountPreview('whep')
    const media = preview.view.container.querySelector('.zoomable-content') as HTMLElement
    fireEvent.error(media)
    expect(preview.playerMode()).toBe('h264')
    expect(preview.move).toHaveBeenCalledWith('h264')
    expect(preview.choose).not.toHaveBeenCalled()
  })
})
