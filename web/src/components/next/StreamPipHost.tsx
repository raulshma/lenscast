import { createEffect, createMemo, createSignal, onCleanup, Show } from 'solid-js'
import { streamPreviewProps, type NextState } from './NextState'
import { hashRouter, isNextRoute, type RouteName } from '../../lib/router'
import { API_DEFAULTS } from '../../api/defaults'
import { t } from '../../lib/i18n'
import { createMotionLivePoll } from '../../hooks/useMotionLive'
import { motionOverlayShown } from '../../lib/motionOverlayStore'
import { Led } from './ui'
import { IconClose, IconExpand, IconStop } from '../icons'
import CameraStrip from './views/live/CameraStrip'
import MaskEditLayer from './views/live/masking/MaskEditLayer'
import MotionOverlayLayer from './views/live/motion/MotionOverlayLayer'
import StreamPreview from '../StreamPreview'
import { zoneEditActive } from '../../lib/maskEditStore'
import {
  PIP_MOBILE_BOTTOM_INSET,
  PIP_MOBILE_BREAKPOINT,
  clampPipPosition,
  defaultDockSize,
  defaultPipPosition,
  dismissPip,
  pipDismissed,
  pipDockSlot,
  pipStageSlot,
  pipWanted,
  readStoredPipPosition,
  registerDockSlot,
  resetPipDismissal,
  storePipPosition,
  type PipPosition,
} from '../../lib/pipStore'

/**
 * The persistent stream host: StreamPreview mounted ONCE for the shell's
 * lifetime, with its container re-parented between the live stage slot
 * (LiveView), the floating mini-player dock, and a hidden holding pen.
 * Navigating away from Live no longer tears down the player — the
 * WHEP/WS/MSE session rides along in the dock, and returning to Live
 * re-docks the same elements with zero renegotiation. The dock itself is
 * always mounted (visibility is a class flip) so its slot element is a
 * stable re-parent target in the same flush as a route flip.
 *
 * `monitor` (the viewer shell, issue #40): the player is the monitoring
 * deck — no camera strip, no picture overlays, no zone-editor gesture lock
 * — and the dock drops the stop key a viewer could never press.
 */
export default function StreamPipHost(props: { state: NextState; monitor?: boolean }) {
  const state = props.state
  const monitor = props.monitor === true
  const router = hashRouter()

  const view = (): RouteName => {
    const name = router.route().name
    return isNextRoute(name) ? name : 'live'
  }
  const webActive = () => state.status()?.streaming?.webStreamingActive ?? API_DEFAULTS.webStreamingActive
  const pipMode = () => pipWanted(view(), webActive(), state.previewVisible(), pipDismissed())
  // The re-parenting verdict spelled as a boolean: false exactly when the
  // effect below parks the host in the hidden holding pen (away from live
  // with the dock dismissed or the stream down). StreamPreview's push-to-talk
  // cleanup observes it — previewVisible rides along true through that
  // re-parent, so this is the only signal that says the stage is gone.
  const interactionVisible = createMemo(() => view() === 'live' || pipMode())
  const bottomInset = () =>
    typeof window !== 'undefined' && window.innerWidth < PIP_MOBILE_BREAKPOINT ? PIP_MOBILE_BOTTOM_INSET : 0

  // One dismissal covers one stream session: ✕ stashes the dock until the
  // stream actually goes down and comes back. The prev-value form is
  // mandatory — webActive() is re-pushed every SSE tick, and an ungated
  // reset would resurrect the dock the second after it was dismissed.
  createEffect((prevActive) => {
    const active = webActive()
    if (active && !prevActive) resetPipDismissal()
    return active
  }, false)

  // ── Dock position ────────────────────────────────────────────────
  // Rests bottom-right unless a stored drag position says otherwise;
  // a stored (or default-seeded) position is re-clamped against the
  // measured on-screen size whenever the dock becomes visible and on
  // window resizes — measurement needs the settled layout, so it runs
  // a frame after the flip rather than mid-effect.
  const initialPosition = (): PipPosition => {
    const vw = typeof window !== 'undefined' ? window.innerWidth : 1280
    const vh = typeof window !== 'undefined' ? window.innerHeight : 800
    const { w, h } = defaultDockSize(vw)
    return readStoredPipPosition() ?? defaultPipPosition(vw, vh, w, h, bottomInset())
  }
  const [position, setPosition] = createSignal<PipPosition>(initialPosition())
  const [pipEl, setPipEl] = createSignal<HTMLDivElement | null>(null)

  const clampToViewport = () => {
    const el = pipEl()
    if (!el) return
    const rect = el.getBoundingClientRect()
    if (rect.width === 0) return // not laid out (hidden, or jsdom)
    setPosition((p) => {
      const clamped = clampPipPosition(p.x, p.y, rect.width, rect.height, window.innerWidth, window.innerHeight, bottomInset())
      return clamped.x === p.x && clamped.y === p.y ? p : clamped
    })
  }

  createEffect(() => {
    if (!pipMode()) return
    pipEl() // track the ref so the very first flip also measures
    requestAnimationFrame(() => requestAnimationFrame(clampToViewport))
  })

  window.addEventListener('resize', clampToViewport)
  onCleanup(() => window.removeEventListener('resize', clampToViewport))

  // Drag by the chrome bar. The move/up listeners live on the window for
  // the hold's lifetime — the drag survives the pointer leaving the dock
  // (and browsers whose pointer capture is unavailable), with capture as
  // the extra keep-alive. Buttons inside the bar opt out of the drag.
  let drag: { pointerId: number; offsetX: number; offsetY: number } | null = null
  const moveDrag = (e: PointerEvent) => {
    if (!drag || e.pointerId !== drag.pointerId) return
    const el = pipEl()
    if (!el) return
    const rect = el.getBoundingClientRect()
    setPosition(clampPipPosition(
      e.clientX - drag.offsetX,
      e.clientY - drag.offsetY,
      rect.width, rect.height,
      window.innerWidth, window.innerHeight,
      bottomInset(),
    ))
  }
  const endDrag = (e: PointerEvent) => {
    if (!drag || e.pointerId !== drag.pointerId) return
    drag = null
    window.removeEventListener('pointermove', moveDrag)
    window.removeEventListener('pointerup', endDrag)
    window.removeEventListener('pointercancel', endDrag)
    storePipPosition(position())
  }
  const startDrag = (e: PointerEvent) => {
    if ((e.target as HTMLElement | null)?.closest('button')) return
    const el = pipEl()
    if (!el) return
    const rect = el.getBoundingClientRect()
    drag = { pointerId: e.pointerId, offsetX: e.clientX - rect.left, offsetY: e.clientY - rect.top }
    window.addEventListener('pointermove', moveDrag)
    window.addEventListener('pointerup', endDrag)
    window.addEventListener('pointercancel', endDrag)
    try { el.setPointerCapture(e.pointerId) } catch { /* pointer capture unavailable */ }
  }
  onCleanup(() => {
    window.removeEventListener('pointermove', moveDrag)
    window.removeEventListener('pointerup', endDrag)
    window.removeEventListener('pointercancel', endDrag)
  })

  // ── Re-parenting ─────────────────────────────────────────────────
  const [hostEl, setHostEl] = createSignal<HTMLDivElement | null>(null)
  const [holdingEl, setHoldingEl] = createSignal<HTMLDivElement | null>(null)
  const dockSlotRef = (el: HTMLDivElement) => {
    registerDockSlot(el)
    onCleanup(() => registerDockSlot(null))
  }

  createEffect(() => {
    const host = hostEl()
    if (!host) return
    // Every dependency read unconditionally, so a flip in any of them
    // re-runs the effect no matter which branch ran last.
    const onLive = view() === 'live'
    const wantPip = pipMode()
    const stage = pipStageSlot()
    const dock = pipDockSlot()
    const target = onLive ? stage : (wantPip ? dock : null)
    if (target) {
      if (host.parentElement !== target) target.appendChild(host)
      return
    }
    const holding = holdingEl()
    if (holding && host.parentElement !== holding) holding.appendChild(host)
  })

  const canStop = () => !state.isViewer() && !state.streamActionLoading()
  const expandToLive = () => router.navigate({ name: 'live' })

  // The motion overlay (motionOverlayStore), on the live stage only — and
  // its poll for as long as it is up, and no longer. The monitoring deck
  // has no overlay key and draws none.
  const motionOnStage = createMemo(() => !monitor && view() === 'live' && motionOverlayShown())
  const motionPoll = createMotionLivePoll(motionOnStage)

  return (
    <>
      {/* The holding pen: a parked host stays alive (players keep running)
          but out of layout entirely. */}
      <div class="nx-pip-holding" ref={setHoldingEl} />

      {/* The dock — always in the DOM, visibility is a class flip. */}
      <div
        class="nx-pip"
        classList={{ 'nx-pip-hidden': !pipMode() }}
        ref={setPipEl}
        style={{ left: `${position().x}px`, top: `${position().y}px` }}
        aria-hidden={!pipMode()}
      >
        <div class="nx-pip-chrome" onPointerDown={startDrag}>
          <Show
            when={state.isRecording()}
            fallback={
              <span class="nx-pip-live">
                <Led tone="rec" />
                {t('next.pip.title')}
              </span>
            }
          >
            <span class="nx-pip-live nx-pip-rec">
              <Led tone="rec" />
              {t('recording.badge.rec')} <span class="nx-num">{state.recordingTimer.formatElapsed()}</span>
            </span>
          </Show>
          <Show when={!monitor}>
            <button
              type="button"
              class="nx-pip-btn nx-pip-btn-stop"
              onClick={() => { if (canStop()) state.handleStopWebStream() }}
              disabled={!canStop()}
              data-tooltip={t('next.pip.stop')}
              data-tooltip-edge='below'
              aria-label={t('next.pip.stop')}
            >
              <IconStop size={14} />
            </button>
          </Show>
          <button
            type="button"
            class="nx-pip-btn"
            onClick={expandToLive}
            data-tooltip={t('next.pip.expand')}
            data-tooltip-edge='below'
            aria-label={t('next.pip.expand')}
          >
            <IconExpand size={14} />
          </button>
          <button
            type="button"
            class="nx-pip-btn"
            onClick={() => dismissPip()}
            data-tooltip={t('next.pip.close')}
            data-tooltip-edge='below'
            aria-label={t('next.pip.close')}
          >
            <IconClose size={14} />
          </button>
        </div>
        <div class="nx-pip-slot" ref={dockSlotRef}>
          {/* Clicking the picture expands back to the stage; this layer
              also keeps the tiny window clear of tap-to-focus/zoom. */}
          <button
            type="button"
            class="nx-pip-tap"
            onClick={expandToLive}
            aria-label={t('next.pip.expand')}
          />
        </div>
      </div>

      {/* The persistent player: view switches move this container, they
          never unmount it. While zones are edited — privacy masks or motion
          areas alike (maskEditStore: armed from wherever the entry point
          sits, answered by LiveView) — the zone layer owns the picture: it
          rides the pictureOverlay slot, the preview's own gestures are
          locked, and the camera strip — which sits on the same bottom edge
          and the same pointer — stands down (an absent slot is how the strip
          is hidden). The motion overlay rides the same slot under the zone
          layer, on the live stage only: the dock's picture is too small to
          read, and away from Live the poll asks nothing. The monitoring
          deck (`monitor`) takes none of it: no strip, no overlays, no lock
          — just the picture and its six keys. */}
      <div class="nx-stream-host" ref={setHostEl}>
        <StreamPreview
          {...streamPreviewProps(state)}
          monitor={monitor}
          compactActions={!monitor}
          interactionVisible={interactionVisible}
          stripOverlay={monitor || zoneEditActive() ? undefined : () => <CameraStrip state={state} />}
          gesturesLocked={monitor ? undefined : zoneEditActive}
          pictureOverlay={
            monitor
              ? undefined
              : (media) => (
                  <>
                    <Show when={motionOnStage()}>
                      <MotionOverlayLayer media={media} sample={motionPoll.sample} failing={motionPoll.failing} />
                    </Show>
                    <MaskEditLayer state={state} media={media} />
                  </>
                )
          }
        />
      </div>
    </>
  )
}
