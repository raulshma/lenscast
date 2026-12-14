import { createSignal } from 'solid-js'
import { streamMjpegFrames } from './mjpegReader'

// The MJPEG rung's fetch lifecycle (issue #38), one reader at a time: the
// multipart body read through fetch, its frames handed to the <img> as
// object URLs, and a body that ends or fails while wanted reported back as
// a termination the caller's retry ladder can eat. The byte parser and the
// fetch shell live in mjpegReader; this is the state around them.

/** The transparent 1×1 GIF an <img> shows before the first frame arrives. */
export const MJPEG_PLACEHOLDER = 'data:image/gif;base64,R0lGODlhAQABAAAAACw='

/**
 * How long a connected body may go without its first frame. The server opens
 * the multipart response only once the output is up, so a silent 200 means a
 * stalled pump, not a slow cold start — without this verdict the placeholder
 * stayed transparent (a black stage) while the HLS rung below worked.
 */
export const MJPEG_FIRST_FRAME_TIMEOUT_MS = 5_000

export interface MjpegFeedOptions {
  firstFrameTimeoutMs?: number
}

export interface MjpegFeed {
  /** The newest frame's object URL, or the placeholder when none is live. */
  frameUrl(): string
  /** Starts a reader for `nonce`; a live reader for the same nonce is left alone. */
  start(nonce: number): void
  /** Aborts the reader, revokes the last frame's URL, and blanks the picture. */
  stop(): void
}

/**
 * A feed that streams `/stream?t=${nonce}` and publishes each newest frame
 * as an object URL. [onTerminated] fires when a body ends or fails on its
 * own — never for a stop this feed issued, which is the caller's own doing.
 * A body that opens but never delivers a first frame is failed through the
 * same verdict so the retry ladder can demote instead of sitting black.
 */
export function createMjpegFeed(
  onTerminated: () => void,
  options: MjpegFeedOptions = {},
): MjpegFeed {
  const [frameUrl, setFrameUrl] = createSignal(MJPEG_PLACEHOLDER)
  const firstFrameTimeoutMs = options.firstFrameTimeoutMs ?? MJPEG_FIRST_FRAME_TIMEOUT_MS
  let abort: AbortController | null = null
  let fetchNonce = -1
  let run = 0
  let firstFrameTimer: ReturnType<typeof setTimeout> | null = null

  function clearFirstFrameTimer() {
    if (firstFrameTimer !== null) {
      clearTimeout(firstFrameTimer)
      firstFrameTimer = null
    }
  }

  return {
    frameUrl,

    start(nonce: number) {
      if (abort && !abort.signal.aborted && fetchNonce === nonce) return
      abort?.abort()
      clearFirstFrameTimer()
      const controller = new AbortController()
      abort = controller
      fetchNonce = nonce
      const myRun = ++run
      let sawFrame = false
      const failStalled = () => {
        firstFrameTimer = null
        if (myRun !== run || controller.signal.aborted) return
        controller.abort()
        if (abort === controller) {
          abort = null
          fetchNonce = -1
        }
        onTerminated()
      }
      void (async () => {
        let terminated = false
        try {
          await streamMjpegFrames(
            `/stream?t=${nonce}`,
            controller.signal,
            (frame) => {
              if (myRun !== run || controller.signal.aborted) return
              if (!sawFrame) {
                sawFrame = true
                clearFirstFrameTimer()
              }
              const url = URL.createObjectURL(frame)
              const prev = frameUrl()
              if (prev.startsWith('blob:')) URL.revokeObjectURL(prev)
              setFrameUrl(url)
            },
            () => {
              if (myRun !== run || controller.signal.aborted || sawFrame || firstFrameTimeoutMs <= 0) return
              clearFirstFrameTimer()
              firstFrameTimer = setTimeout(failStalled, firstFrameTimeoutMs)
            },
          )
          terminated = true
        } catch {
          terminated = !controller.signal.aborted
        }
        if (myRun !== run) return
        clearFirstFrameTimer()
        // This run is over either way (ended, failed, or superseded-and-
        // guarded above): clear the handle so the retry's wanted-flip can
        // start a fresh reader instead of seeing a stale live one.
        if (abort === controller) {
          abort = null
          fetchNonce = -1
        }
        // A body that ends or fails while wanted is a server termination
        // (kick, stale reap, restart) — the event the retry ladder eats.
        // An abort we issued ourselves (rung switch, stage hide) is not.
        if (terminated && !controller.signal.aborted) onTerminated()
      })()
    },

    stop() {
      run++
      clearFirstFrameTimer()
      abort?.abort()
      abort = null
      fetchNonce = -1
      const url = frameUrl()
      if (url.startsWith('blob:')) URL.revokeObjectURL(url)
      if (url !== MJPEG_PLACEHOLDER) setFrameUrl(MJPEG_PLACEHOLDER)
    },
  }
}
