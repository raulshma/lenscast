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
