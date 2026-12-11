import { createEffect, onCleanup } from 'solid-js'
import type { PreviewMedia } from '../../../StreamPreview'
import { containRect, type PixelRect, type PixelSize } from '../../../../lib/maskingZonePolicy'

/**
 * Where the stage's picture is: the one measuring surface every layer that
 * draws on the picture shares — the zone editor's layer (masking/) and the
 * motion overlay (motion/). Each anchors to the contain-fit rectangle of the
 * frame inside the media element's box, so a mark at 50% of the picture is
 * at 50% of the device's own frame, letterboxing or not.
 */

/** A box in viewport pixels — the coordinates pointer positions come in. */
export type ClientBox = Pick<DOMRect, 'left' | 'top' | 'width' | 'height'>

/**
 * One measurement of the picture in the two coordinate spaces a layer works
 * in: `rect` is where the picture is drawn (offset from the layer's top-left,
 * what marks are positioned against) and `client` is where the pointer meets
 * it (viewport pixels, what pointer positions map through).
 */
export interface Measurement {
  rect: PixelRect
  client: ClientBox
}

/** The frame's own size as the element reports it: an image's natural size, a video's decoded size, a canvas's pixel size. */
export function intrinsicSize(el: PreviewMedia): PixelSize {
  if ('naturalWidth' in el) return { width: el.naturalWidth, height: el.naturalHeight }
  if ('videoWidth' in el) return { width: el.videoWidth, height: el.videoHeight }
  return { width: el.width, height: el.height }
}

/**
 * The one measuring surface: the MJPEG rung's `<img>`. It paints the whole
 * frame the device sees — unlike the other rungs, videos (whep, hls) and a
 * canvas (h264) that centre-crop it, so anything measured against them would
 * sit wrong on the stream. A layer that lands on another rung is the
 * no-picture case, waiting chip and all.
 */
export function isMjpegImage(el: PreviewMedia): el is HTMLImageElement {
  return el instanceof HTMLImageElement
}

/**
 * The picture's measurement, or null while there is none to take: no media,
 * the wrong rung, an element not laid out (hidden, or jsdom), or an `<img>`
 * with no frame yet (no natural size before its first load).
 */
export function measurePicture(el: PreviewMedia | undefined, host: HTMLElement | null): Measurement | null {
  if (!el || !host || !isMjpegImage(el)) return null
  const box = el.getBoundingClientRect()
  if (box.width === 0 || box.height === 0) return null
  const size = intrinsicSize(el)
  if (size.width === 0 || size.height === 0) return null
  const fit = containRect({ width: box.width, height: box.height }, size)
  const left = box.left + fit.x
  const top = box.top + fit.y
  const origin = host.getBoundingClientRect()
  return {
    client: { left, top, width: fit.width, height: fit.height },
    rect: { x: left - origin.left, y: top - origin.top, width: fit.width, height: fit.height },
  }
}

export interface ObservePictureMeasureOptions {
  /** Measure and publish: called on setup and on every trigger that survives the load guard. The caller owns its own guards and publishing (the zone editor's drag hold and focus handoff, the motion overlay's unchanged-rect dedup). */
  onRemeasure: () => void
  /** No measuring surface right now (no media, or another rung): called instead of `onRemeasure` on setup and on every media change into that state. */
  onNoPicture: () => void
  /**
   * Seed the load guard with the element's current frame size, so a `load`
   * for a frame of that size is turned away unmeasured (the zone editor: a
   * stream already playing when the edit opened keeps firing `load`).
   * Unseeded, the first `load` always re-measures (the motion overlay).
   * Default false.
   */
  seedLoadedSize?: boolean
  /**
   * Where the window-resize listener lives: `'always'` registers it once
   * with the component, across media changes and picture-less stretches
   * (the zone editor); `'withElement'` registers it per media element,
   * only while an MJPEG `<img>` is on stage (the motion overlay). Default
   * `'withElement'`.
   */
  windowResize?: 'always' | 'withElement'
}

/**
 * The re-measure wiring both picture layers share, moved verbatim from
 * their inline copies: the picture's box follows the media element —
 * measured when the element changes, and re-measured by everything that
 * can move it (the element's own `load`/`loadedmetadata`/`resize`/
 * `transitionend`, a ResizeObserver over the element and its host layer,
 * the window). An MJPEG `<img>` fires `load` on every frame, so only a
 * frame of a new size re-measures. Registration and cleanup order are the
 * copies' own; the two divergences between them are the options above.
 */
export function observePictureMeasure(
  media: () => PreviewMedia | undefined,
  host: () => HTMLElement | null,
  options: ObservePictureMeasureOptions,
): void {
  const { onRemeasure } = options
  createEffect(() => {
    const el = media()
    // Only the MJPEG <img> is a surface (isMjpegImage): another rung is the
    // no-picture case, never a re-measure onto a frame nothing lines up with.
    if (!el || !isMjpegImage(el)) {
      options.onNoPicture()
      return
    }
    let loadedSize: PixelSize | null = options.seedLoadedSize ? intrinsicSize(el) : null
    const onLoad = (): void => {
      const current = media()
      if (!current) return
      const size = intrinsicSize(current)
      if (loadedSize && loadedSize.width === size.width && loadedSize.height === size.height) return
      loadedSize = size
      onRemeasure()
    }
    el.addEventListener('load', onLoad)
    el.addEventListener('loadedmetadata', onRemeasure)
    el.addEventListener('resize', onRemeasure)
    el.addEventListener('transitionend', onRemeasure)
    onRemeasure()
    let observer: ResizeObserver | undefined
    if (typeof ResizeObserver !== 'undefined') {
      observer = new ResizeObserver(onRemeasure)
      observer.observe(el)
      const layer = host()
      if (layer) observer.observe(layer)
    }
    if (options.windowResize !== 'always') window.addEventListener('resize', onRemeasure)
    onCleanup(() => {
      el.removeEventListener('load', onLoad)
      el.removeEventListener('loadedmetadata', onRemeasure)
      el.removeEventListener('resize', onRemeasure)
      el.removeEventListener('transitionend', onRemeasure)
      observer?.disconnect()
      if (options.windowResize !== 'always') window.removeEventListener('resize', onRemeasure)
    })
  })
  if (options.windowResize === 'always') {
    window.addEventListener('resize', onRemeasure)
    onCleanup(() => window.removeEventListener('resize', onRemeasure))
  }
}
