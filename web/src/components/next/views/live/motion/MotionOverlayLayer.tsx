import { createEffect, createMemo, createSignal, For, onCleanup, Show } from 'solid-js'
import type { PreviewMedia } from '../../../../StreamPreview'
import type { MotionDetection, MotionLive } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { decodeMotionMask, paintMotionMask } from '../../../../../lib/motionLiveMask'
import { sameRect, type PixelSize } from '../../../../../lib/maskingZonePolicy'
import { intrinsicSize, isMjpegImage, measurePicture, type Measurement } from '../pictureMeasure'

/**
 * The motion overlay: what the detector sees, drawn over the Live stage's
 * picture — every changed cell of its latest sample, the gate's boxes, and
 * a readout of the sample's own numbers (the cells it counts, the minimum
 * they are judged by, the threshold). It is the tuning panel's eye: whether
 * a zone takes the motion it was drawn for, where the minimum area is
 * clearing, how noisy the sensor is tonight.
 *
 * It rides the pictureOverlay slot beside the zone editor's layer and
 * measures the picture the same way (pictureMeasure.ts): the contain-fit
 * rectangle of the MJPEG `<img>`, the one rung that paints the whole frame
 * the detector's grid covers. On another rung there is nothing to line up
 * with, and the layer says so rather than drawing cells in the wrong place.
 *
 * Nothing here takes the pointer: the layer reads, and the picture's own
 * gestures go on underneath. A sample the device marks stale — none landed
 * within its two-second gap: detection off, the camera stopped — is no look
 * at the scene, so no cell of it is drawn and the layer says that instead.
 */

/** A fraction of the picture, as a CSS length. */
const pct = (fraction: number): string => `${fraction * 100}%`

/** A sample that is a look at the scene: not stale, and of a grid of known size. */
type SeenSample = MotionLive & { cols: number; rows: number }

export default function MotionOverlayLayer(props: {
  /** The mounted media element of the rung on stage; undefined while none is. */
  media: () => PreviewMedia | undefined
  /** The poll's latest sample; null while none is current. */
  sample: () => MotionLive | null
  /** True while the poll's reads are failing. */
  failing: () => boolean
}) {
  const [picture, setPicture] = createSignal<Measurement | null>(null)
  const [layerEl, setLayerEl] = createSignal<HTMLDivElement | null>(null)
  const [canvasEl, setCanvasEl] = createSignal<HTMLCanvasElement | null>(null)

  // ── Where the picture is ──
  // The picture's box follows the media element: taken when the element
  // changes, and again on everything that can move it (the zone editor's
  // list: the frame arriving, the element or the window resizing, the
  // element's transform settling).
  createEffect(() => {
    const el = props.media()
    if (!el || !isMjpegImage(el)) {
      setPicture(null)
      return
    }
    const remeasure = (): void => {
      const next = measurePicture(props.media(), layerEl())
      // Unmoved: the previous measurement stands, and nothing re-renders.
      setPicture((prev) => (prev && next && sameRect(prev.rect, next.rect) ? prev : next))
    }
    // An MJPEG <img> fires `load` on every frame; only a frame of a new
    // size can move the picture.
    let loadedSize: PixelSize | null = null
    const onLoad = (): void => {
      const media = props.media()
      if (!media) return
      const size = intrinsicSize(media)
      if (loadedSize && loadedSize.width === size.width && loadedSize.height === size.height) return
      loadedSize = size
      remeasure()
    }
    el.addEventListener('load', onLoad)
    el.addEventListener('loadedmetadata', remeasure)
    el.addEventListener('resize', remeasure)
    el.addEventListener('transitionend', remeasure)
    remeasure()
    let observer: ResizeObserver | undefined
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(remeasure)
      observer.observe(el)
      const host = layerEl()
      if (host) observer.observe(host)
    }
    window.addEventListener('resize', remeasure)
    onCleanup(() => {
      el.removeEventListener('load', onLoad)
      el.removeEventListener('loadedmetadata', remeasure)
      el.removeEventListener('resize', remeasure)
      el.removeEventListener('transitionend', remeasure)
      observer?.disconnect()
      window.removeEventListener('resize', remeasure)
    })
  })

  /** The sample while it is a look at the scene: not stale, and of a grid of known size. */
  const seen = createMemo<SeenSample | null>(() => {
    const live = props.sample()
    if (!live || live.stale) return null
    const { cols, rows } = live
    if (cols === undefined || rows === undefined || cols <= 0 || rows <= 0) return null
    return { ...live, cols, rows }
  })

  // ── The cells ──
  // One canvas pixel a cell, at the grid's own size; the stylesheet scales
  // it to the picture, pixelated.
  createEffect(() => {
    const canvas = canvasEl()
    const live = seen()
    if (!canvas || !live) return
    const { cols, rows } = live
    if (canvas.width !== cols || canvas.height !== rows) {
      canvas.width = cols
      canvas.height = rows
    }
    paintMotionMask(canvas, decodeMotionMask(live.changed, cols, rows) ?? new Uint8Array(cols * rows), cols, rows)
  })

  /** What the layer says while it has no sample to draw: why, in the order the causes rule out. */
  const notice = (): string => {
    const el = props.media()
    if (!el || (isMjpegImage(el) && !picture())) return t('motion.overlay.waiting')
    if (!isMjpegImage(el)) return t('motion.overlay.otherRung')
    if (props.failing()) return t('motion.overlay.unavailable')
    return t('motion.overlay.stale')
  }

  /** The sample's state in a word: whether it alone cleared the minimum area, whether an episode is open. */
  const state = (): string => {
    const live = seen()
    if (!live) return ''
    if (live.hit) return t('motion.overlay.hit')
    if (live.active) return t('motion.overlay.active')
    return t('motion.overlay.quiet')
  }

  const readout = (): string => {
    const live = seen()
    if (!live) return ''
    return t('motion.overlay.readout', {
      cells: live.changedCells ?? 0,
      min: live.minAreaCells ?? 0,
      threshold: (live.threshold ?? 0).toFixed(1),
      state: state(),
    })
  }

  return (
    <div class="nx-motion-layer" ref={setLayerEl}>
      <Show
        when={picture()}
        fallback={
          <div class="nx-motion-note" role="status">
            {notice()}
          </div>
        }
      >
        {(measured) => (
          <div
            class="nx-motion-picture"
            style={{
              left: `${measured().rect.x}px`,
              top: `${measured().rect.y}px`,
              width: `${measured().rect.width}px`,
              height: `${measured().rect.height}px`,
            }}
          >
            <canvas class="nx-motion-cells" ref={setCanvasEl} hidden={!seen()} aria-hidden="true" />
            <For each={seen()?.detections ?? []}>
              {(detection) => <MotionMark detection={detection} />}
            </For>
            <div class="nx-motion-readout nx-mono" classList={{ 'nx-motion-hidden': !seen() }} aria-live="off">
              {readout()}
            </div>
            <Show when={!seen()}>
              <div class="nx-motion-note" role="status">
                {notice()}
              </div>
            </Show>
          </div>
        )}
      </Show>
    </div>
  )
}

// ── One of the gate's boxes ──────────────────────────────────────────

/** A box the gate's last frame found, in its own words: the label and its score, on a plate at the box's corner. */
function MotionMark(props: { detection: MotionDetection }) {
  const box = () => props.detection.box
  return (
    <Show when={box()}>
      {(rect) => (
        <div
          class="nx-motion-box"
          style={{
            left: pct(rect().left),
            top: pct(rect().top),
            width: pct(rect().right - rect().left),
            height: pct(rect().bottom - rect().top),
          }}
        >
          <span class="nx-motion-box-label nx-mono">
            {props.detection.label} {Math.round(props.detection.score * 100)}%
          </span>
        </div>
      )}
    </Show>
  )
}
