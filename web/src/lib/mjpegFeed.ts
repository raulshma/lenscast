import { createSignal } from 'solid-js'
import { streamMjpegFrames } from './mjpegReader'

// The MJPEG rung's fetch lifecycle (issue #38), one reader at a time: the
// multipart body read through fetch, its frames handed to the <img> as
// object URLs, and a body that ends or fails while wanted reported back as
// a termination the caller's retry ladder can eat. The byte parser and the
// fetch shell live in mjpegReader; this is the state around them.

/** The transparent 1×1 GIF an <img> shows before the first frame arrives. */
export const MJPEG_PLACEHOLDER = 'data:image/gif;base64,R0lGODlhAQABAAAAACw='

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
 */
export function createMjpegFeed(onTerminated: () => void): MjpegFeed {
  const [frameUrl, setFrameUrl] = createSignal(MJPEG_PLACEHOLDER)
  let abort: AbortController | null = null
  let fetchNonce = -1
  let run = 0

  return {
    frameUrl,

    start(nonce: number) {
      if (abort && !abort.signal.aborted && fetchNonce === nonce) return
      abort?.abort()
      const controller = new AbortController()
      abort = controller
      fetchNonce = nonce
      const myRun = ++run
      void (async () => {
        let terminated = false
        try {
          await streamMjpegFrames(`/stream?t=${nonce}`, controller.signal, (frame) => {
            if (myRun !== run || controller.signal.aborted) return
            const url = URL.createObjectURL(frame)
            const prev = frameUrl()
            if (prev.startsWith('blob:')) URL.revokeObjectURL(prev)
            setFrameUrl(url)
          })
          terminated = true
        } catch {
          terminated = !controller.signal.aborted
        }
        if (myRun !== run) return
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
      abort?.abort()
      abort = null
      fetchNonce = -1
      const url = frameUrl()
      if (url.startsWith('blob:')) URL.revokeObjectURL(url)
      if (url !== MJPEG_PLACEHOLDER) setFrameUrl(MJPEG_PLACEHOLDER)
    },
  }
}
