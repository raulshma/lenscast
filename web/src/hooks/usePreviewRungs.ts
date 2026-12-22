import { createEffect, createMemo, createSignal, onCleanup, type Accessor, type Setter } from 'solid-js'
import { MAX_PREVIEW_ERRORS, NO_HLS_RETRY_MS, previewRetryDelayMs, shouldDemoteToHls } from './previewRetryPolicy'
import { createH264Player, h264Supported } from '../video/h264Player'
import { cyclePlayerMode, hlsPlaybackKind, hlsSupported, nextPlayerMode, type PlayerMode } from '../video/playerLadder'
import { createWhepPlayer } from '../lib/whepClient'
import { mjpegFetchSupported } from '../lib/mjpegReader'
import { createMjpegFeed } from '../lib/mjpegFeed'
import { h264TuningStore } from '../lib/h264TuningStore'
import type Hls from 'hls.js'

/** A rung's own media element — the box a picture overlay maps onto. */
export type PreviewMedia = HTMLImageElement | HTMLVideoElement | HTMLCanvasElement

export interface PreviewRungsDeps {
  playerMode: Accessor<PlayerMode>
  setPlayerMode: (mode: PlayerMode) => void
  previewVisible: Accessor<boolean>
  webActive: Accessor<boolean>
  blockedByLock: Accessor<boolean>
  streamNonce: Accessor<number>
  setPreviewVisible: (v: boolean) => void
  isActive: Accessor<boolean>
}

export interface PreviewRungs {
  whepVideo: Accessor<HTMLVideoElement | null>
  setWhepVideo: Setter<HTMLVideoElement | null>
  h264Canvas: Accessor<HTMLCanvasElement | null>
  setH264Canvas: Setter<HTMLCanvasElement | null>
  hlsVideo: Accessor<HTMLVideoElement | null>
  setHlsVideo: Setter<HTMLVideoElement | null>
  mjpegImg: Accessor<HTMLImageElement | null>
  setMjpegImg: Setter<HTMLImageElement | null>
  /** True where the MJPEG rung reads frames through fetch (lib/mjpegReader); false = legacy direct-src <img>. */
  useMjpegFetch: boolean
  /** The fetch feed's newest-frame object URL (meaningful only when useMjpegFetch). */
  mjpegFrameUrl: Accessor<string>
  handleMjpegError: () => void
  /** The mounted media element of the rung on stage, for picture overlays. */
  activeMedia: Accessor<PreviewMedia | undefined>
  /** Zeroes the MJPEG error budget (the <img> load handler's reset). */
  setPreviewErrorCount: Setter<number>
}

/**
 * The live preview's four player rungs (WHEP → H264 → MJPEG → HLS), their
 * memo gates and teardowns, and the MJPEG error ladder — extracted verbatim
 * from StreamPreview (the usePushToTalk precedent). The component calls
 * this hook in its body at the rungs' original position, so Solid ownership
 * and effect creation order are unchanged; the per-tick restart gates move
 * WITH the effects (an ungated read of the status signal re-ran each rung's
 * start() on every SSE tick — see the modeWanted comment below).
 */
export function usePreviewRungs(deps: PreviewRungsDeps): PreviewRungs {
  const { playerMode, setPlayerMode, webActive, blockedByLock, isActive } = deps
  // The stage-live verdict the active-media memo keys on — the component's
  // own stageLive() spelled over the same three accessors.
  const stageLive = () => deps.previewVisible() && webActive() && !blockedByLock()

  const [previewErrorCount, setPreviewErrorCount] = createSignal(0)
  // The MJPEG retry ladder owns exactly one pending auto-retry timer: a
  // newer error supersedes an older wait (clear-then-arm in onError), and
  // unmount cancels it — stale timers must not fire setPreviewVisible after
  // the component is gone, and the no-HLS branch must not stack one
  // NO_HLS_RETRY_MS timer per error. The budget, the backoff, and the
  // demotion verdict live in hooks/previewRetryPolicy.
  let previewRetryTimer: ReturnType<typeof setTimeout> | null = null
  onCleanup(() => { if (previewRetryTimer) clearTimeout(previewRetryTimer) })
  const [h264Canvas, setH264Canvas] = createSignal<HTMLCanvasElement | null>(null)

  // ── WHEP rung: WebRTC over the same-origin POST /whep, top of the ladder. ──
  // One <video> element fed by the negotiated track; a fatal error (refused
  // offer, dead ICE) demotes to the h264 rung exactly like the h264 rung's
  // own demotion below. stop() fires on rung change and on dispose, DELETEing
  // the device-side session resource.
  const [whepVideo, setWhepVideo] = createSignal<HTMLVideoElement | null>(null)
  const whep = createWhepPlayer({
    onStatus: (s) => {
      if (s === 'error' && playerMode() === 'whep') {
        setPlayerMode(nextPlayerMode('whep', true, !h264Supported(), false, hlsSupported()))
      }
    },
  })
  // The rung verdict must be a memo, not an inline read: webActive() tracks
  // the whole status signal, which the SSE push replaces every second — an
  // ungated effect would re-run start() on each tick, and start()'s
  // leading stop() would tear down the handshake before it can ever play.
  // The memo absorbs the per-tick re-evaluation and only propagates flips.
  // blockedByLock gates too: a camera denied under lock produces no frames,
  // so the WHEP/H264 transports must not negotiate (and churn reconnects)
  // behind the padlock placeholder.
  const modeWanted = (mode: PlayerMode) =>
    createMemo(() => playerMode() === mode && deps.previewVisible() && webActive() && !blockedByLock())
  const whepWanted = modeWanted('whep')
  createEffect(() => {
    const el = whepVideo()
    if (whepWanted() && el) {
      void whep.start(el)
    } else {
      whep.stop()
    }
  })
  onCleanup(() => whep.stop())

  // Firefox closes the socket between beforeunload and pagehide. Treating
  // that close as a failure starts an MJPEG download in the outgoing page.
  let leaving = false
  const h264 = createH264Player({
    onStatus: (s) => {
      // Fall down the ladder when the WebSocket or decoder gives up:
      // MJPEG next, HLS beyond it if MJPEG is also out of play.
      if (s === 'error' && !leaving && playerMode() === 'h264') {
        setPlayerMode(nextPlayerMode('h264', true, true, false, hlsSupported()))
      }
    },
    // The viewer's tuning profile (issue #46), read per frame so preset
    // cycles and benchmark trials apply to the live stream; the handle
    // registration is what the settings benchmark drives while this rung
    // is up, and stop() clears it with the rung.
    tuning: () => h264TuningStore().profile(),
    onHandle: (handle) => h264TuningStore().setActivePlayer(handle),
  })
  // The same memo gate: an ungated effect opened a fresh WebSocket per
  // status tick (the old one kept feeding the canvas, so it only leaked
  // sockets instead of killing the rung — still wrong).
  const h264Wanted = modeWanted('h264')
  createEffect(() => {
    const target = h264Canvas()
    if (!h264Wanted() || !target) return
    let recovery: ReturnType<typeof setTimeout> | undefined
    const suspend = () => {
      clearTimeout(recovery)
      leaving = true
      h264.stop()
    }
    const resume = () => {
      if (!leaving) return
      clearTimeout(recovery)
      leaving = false
      h264.start(target)
    }
    const beforeUnload = () => {
      suspend()
      // A cancelled navigation never sends pagehide or pageshow.
      recovery = setTimeout(resume, 1500)
    }
    window.addEventListener('beforeunload', beforeUnload)
    window.addEventListener('pagehide', suspend)
    window.addEventListener('pageshow', resume)
    h264.start(target)
    onCleanup(() => {
      window.removeEventListener('beforeunload', beforeUnload)
      window.removeEventListener('pagehide', suspend)
      window.removeEventListener('pageshow', resume)
      clearTimeout(recovery)
      leaving = false
      h264.stop()
    })
  })

  // ── HLS rung: native `<video>` on Safari/iOS, hls.js everywhere else. ──
  const [hlsVideo, setHlsVideo] = createSignal<HTMLVideoElement | null>(null)
  let hlsPlayer: Hls | null = null
  function teardownHls() {
    if (hlsPlayer) {
      hlsPlayer.destroy()
      hlsPlayer = null
    }
  }
  // The same memo gate as the WHEP/H264 rungs above: an inline read of
  // blockedByLock() tracks the whole status signal the SSE push replaces
  // every second, so the ungated effect re-ran per tick — each pass rode
  // the import to a fresh Hls instance that orphaned the one before it.
  // blockedByLock in the gate (not just the render): a lock-blocked camera
  // has no frames for HLS to pull, so the rung tears down with the rest.
  const hlsWanted = modeWanted('hls')
  createEffect(() => {
    const el = hlsVideo()
    if (!hlsWanted() || !el) {
      teardownHls()
      // Native-HLS teardown must also drop the source: a detached <video>
      // keeps polling its playlist in Chromium (the MJPEG zombie class,
      // issue #38) — clearing src is what aborts the load.
      const stale = el ?? hlsVideo()
      if (stale?.getAttribute('src')) {
        stale.removeAttribute('src')
        stale.load()
      }
      return
    }
    // Chromium answers canPlayType() with "maybe" but cannot demux MPEG-TS,
    // so native-first strands the preview at 0:00. hls.js wins whenever MSE
    // exists; native only for MSE-less Safari/iOS where it actually decodes.
    const kind = hlsPlaybackKind(
      'MediaSource' in window,
      !!el.canPlayType('application/vnd.apple.mpegurl'),
    )
    if (kind === 'native') {
      el.src = '/hls/playlist.m3u8'
      void el.play().catch(() => { })
      return
    }
    if (kind === 'none') return
    void import('hls.js').then(({ default: Hls }) => {
      // The import raced the gate: re-check before starting transport — the
      // lock can flip while the module was in flight.
      if (hlsVideo() !== el || !hlsWanted()) return
      // A second import resolving over a live player must not orphan the
      // first Hls instance: destroy before the replacement takes the field.
      teardownHls()
      hlsPlayer = new Hls({
        lowLatencyMode: true,
        enableWorker: true,
        backBufferLength: 10,
        // One nominal 2s segment plus refresh margin. A duration count
        // multiplies any long segment across the entire sliding window.
        liveSyncDuration: 2.5,
        // Recover small delays gradually without forcing DVR seeks back to live.
        maxLiveSyncPlaybackRate: 1.1,
        maxBufferLength: 6,
      })
      hlsPlayer.on(Hls.Events.ERROR, (_event, data) => {
        if (!data.fatal) return
        teardownHls()
        // Fatal: destroy and wrap to the top of the ladder (h264), which
        // may well have recovered since it was skipped.
        if (playerMode() === 'hls') setPlayerMode(cyclePlayerMode('hls'))
      })
      hlsPlayer.attachMedia(el)
      hlsPlayer.loadSource('/hls/playlist.m3u8')
    })
  })
  onCleanup(() => teardownHls())

  // ── The element on stage ──────────────────────────────────────────
  // The MJPEG rung's <img> is the fourth media element; its ref exists for
  // the memo below, the same way the other three rungs' refs exist for
  // their players.
  //
  // Transport (issue #38): where fetch streaming exists, the rung reads the
  // multipart body itself (lib/mjpegReader) and feeds the <img> per-frame
  // object URLs — the body ending is then an event the error ladder below
  // retries on, which a plain <img> never surfaces (Chromium fires no
  // error on stream termination, clean or abrupt). The <img>'s own error
  // event is ignored in this mode: swapping its src between frame URLs
  // fires one per superseded load, and the reader is the health signal.
  // The legacy direct-src
  // <img> remains the fallback for engines without fetch streams, with the
  // src-clear teardown that aborts its load (removing the element alone
  // does not — verified against the device).
  //
  // The per-frame swap also needs decoding="sync" (issue #38's 0.2.6-beta.1
  // flicker): under async a swapped-in frame is not painted until its
  // off-thread decode lands, so every swap blanks the picture — a strobe at
  // 30 fps (91% of composited frames empty at 1080p on Chromium 156; none
  // with sync, the attribute's atomic-presentation mode, which has the
  // frame decoded before the swap). The legacy multipart <img> keeps async
  // as in 0.2.5.
  const useMjpegFetch = mjpegFetchSupported()
  const [mjpegImg, setMjpegImg] = createSignal<HTMLImageElement | null>(null)

  // The MJPEG error ladder, shared by the <img> error event (legacy path)
  // and the fetch reader's termination event: hide the stage, back off,
  // remount — and after the budget, demote down the ladder to HLS.
  const handleMjpegError = () => {
    // A stale img's error must not hide the stage another rung now owns
    // (stopMjpeg clearing src on rung switch can surface one).
    if (playerMode() !== 'mjpeg') return
    // A newer error supersedes an older wait: at most one retry
    // timer may be pending, so the previous one dies here.
    if (previewRetryTimer) clearTimeout(previewRetryTimer)
    const count = previewErrorCount() + 1
    setPreviewErrorCount(count)
    if (count >= MAX_PREVIEW_ERRORS) {
      // MJPEG used up its retries: drop down the ladder to HLS
      // (muxed A/V). With no HLS rung available, keep the slow
      // MJPEG auto-retry so the stream isn't permanently stuck.
      setPreviewErrorCount(0)
      if (shouldDemoteToHls(count, hlsSupported())) {
        if (playerMode() === 'mjpeg') {
          setPlayerMode('hls')
          if (isActive()) {
            deps.setPreviewVisible(true)
          }
        }
      } else {
        previewRetryTimer = setTimeout(() => {
          if (isActive()) {
            deps.setPreviewVisible(true)
          }
        }, NO_HLS_RETRY_MS)
      }
      return
    }
    deps.setPreviewVisible(false)
    previewRetryTimer = setTimeout(() => {
      if (isActive()) {
        deps.setPreviewVisible(true)
      }
    }, previewRetryDelayMs(count))
  }

  const mjpegFeed = createMjpegFeed(handleMjpegError)

  const stopMjpeg = () => {
    mjpegFeed.stop()
    if (!useMjpegFetch) {
      // The ref signal keeps the last element after unmount, so this runs
      // against the detached node whenever the rung leaves the stage.
      const img = mjpegImg()
      if (img?.getAttribute('src')) img.removeAttribute('src')
    }
  }

  const mjpegWanted = modeWanted('mjpeg')
  createEffect(() => {
    const nonce = deps.streamNonce()
    if (!mjpegWanted()) stopMjpeg()
    else if (useMjpegFetch) mjpegFeed.start(nonce)
  })
  onCleanup(stopMjpeg)
  // The mounted media element of the rung on stage — what a picture overlay
  // maps its zones onto. undefined while the stage shows the boot
  // placeholder. The refs are plain setters that Solid does not clear on
  // unmount, so the stage's own verdict — the condition the elements are
  // rendered under — decides, never the ref alone. One limit: a rung that
  // re-mounts reports its previous element for the instant before the new
  // one's ref lands; that element has no box, and the overlay treats a
  // boxless element as no picture.
  const activeMedia = createMemo<PreviewMedia | undefined>(() => {
    if (!stageLive()) return undefined
    switch (playerMode()) {
      case 'whep': return whepVideo() ?? undefined
      case 'h264': return h264Canvas() ?? undefined
      case 'mjpeg': return mjpegImg() ?? undefined
      case 'hls': return hlsVideo() ?? undefined
    }
  })

  return {
    whepVideo, setWhepVideo,
    h264Canvas, setH264Canvas,
    hlsVideo, setHlsVideo,
    mjpegImg, setMjpegImg,
    useMjpegFetch,
    mjpegFrameUrl: mjpegFeed.frameUrl,
    handleMjpegError,
    activeMedia,
    setPreviewErrorCount,
  }
}
