// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import StreamPreview from './StreamPreview'
import { MJPEG_PLACEHOLDER } from '../lib/mjpegFeed'
import type { DeviceStatus } from '../types'
import type { PlayerMode } from '../video/playerLadder'

vi.mock('../lib/whepClient', () => ({
  createWhepPlayer: () => ({ start: vi.fn(), stop: vi.fn() }),
}))
vi.mock('../video/h264Player', () => ({
  createH264Player: () => ({ start: vi.fn(), stop: vi.fn() }),
  h264Supported: () => true,
  wsUrl: (path: string) => `ws://localhost/ws/${path}`,
}))
// Both MJPEG transports ride one mock here: the switch is what
// mjpegFetchSupported answers at mount, and the reader itself parks forever
// so no termination ever reaches the error ladder.
const reader = vi.hoisted(() => ({ fetchSupported: true }))
vi.mock('../lib/mjpegReader', () => ({
  mjpegFetchSupported: () => reader.fetchSupported,
  streamMjpegFrames: vi.fn(() => new Promise<void>(() => {})),
}))

function mountMjpeg() {
  const [playerMode, setPlayerMode] = createSignal<PlayerMode>('mjpeg')
  const [status] = createSignal<DeviceStatus>({
    streaming: { webStreamingActive: true },
  } as DeviceStatus)
  const [previewVisible, setPreviewVisible] = createSignal(true)
  const [streamNonce] = createSignal(0)
  const [gesturesLocked] = createSignal(false)
  const view = render(() => (
    <StreamPreview
      status={status}
      previewVisible={previewVisible}
      streamNonce={streamNonce}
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
      setPreviewVisible={setPreviewVisible}
      connectionLost={() => false}
      gesturesLocked={gesturesLocked}
    />
  ))
  return view.container.querySelector('img.preview-img') as HTMLImageElement
}

afterEach(() => cleanup())

describe('StreamPreview MJPEG transport', () => {
  it('decodes the fetch path per-frame swaps synchronously (issue #38)', () => {
    // The 0.2.6-beta.1 flicker: under decoding="async" a swapped-in frame
    // painted nothing until its off-thread decode landed, so every frame
    // blanked the picture (91% of composited frames at 1080p, Chromium 156).
    reader.fetchSupported = true
    const img = mountMjpeg()
    expect(img.getAttribute('src')).toBe(MJPEG_PLACEHOLDER)
    expect(img.getAttribute('decoding')).toBe('sync')
  })

  it('leaves the legacy multipart <img> on async, as in 0.2.5', () => {
    reader.fetchSupported = false
    const img = mountMjpeg()
    expect(img.getAttribute('src')).toMatch(/^\/stream\?t=/)
    expect(img.getAttribute('decoding')).toBe('async')
  })
})
