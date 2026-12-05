/**
 * The live sample's changed-cell mask, decoded and painted — the picture
 * half of the motion overlay (GET /api/detection/motion/live).
 *
 * The wire packs the grid bit-packed, row-major from the upright picture's
 * top-left, the leftmost cell of each byte in its highest bit, base64: the
 * device's own MotionLiveMask.encode. A 160×90 grid is 1,800 bytes there,
 * where the cell indices as numbers would be tens of kilobytes on a busy
 * frame.
 */

function base64ToBytes(text: string): Uint8Array | null {
  if (typeof atob !== 'function') return null
  try {
    const binary = atob(text)
    const bytes = new Uint8Array(binary.length)
    for (let i = 0; i < binary.length; i++) bytes[i] = binary.charCodeAt(i)
    return bytes
  } catch {
    // Not base64: no mask rather than a wrong one.
    return null
  }
}

/**
 * The changed cells of one sample, one byte per cell (1 = changed),
 * row-major from the upright picture's top-left. Null when there is no mask
 * to read: none on the wire, a grid of no size, or bytes that are not
 * base64. A mask shorter than the grid reads as unchanged past its end.
 */
export function decodeMotionMask(changed: string | undefined, cols: number, rows: number): Uint8Array | null {
  if (!changed || cols <= 0 || rows <= 0) return null
  const bytes = base64ToBytes(changed)
  if (bytes === null) return null
  const cells = cols * rows
  const mask = new Uint8Array(cells)
  const readable = Math.min(cells, bytes.length * 8)
  for (let index = 0; index < readable; index++) {
    mask[index] = (bytes[index >>> 3] >>> (7 - (index & 7))) & 1
  }
  return mask
}

/**
 * A CSS colour as the canvas will rasterise it, read back as RGBA. The
 * theme's tokens are oklch, which no hand-written parser here should copy:
 * the canvas is asked instead, by painting one pixel with the colour.
 */
function rasterised(context: CanvasRenderingContext2D, css: string): [number, number, number, number] | null {
  try {
    context.globalAlpha = 1
    context.fillStyle = css
    context.clearRect(0, 0, 1, 1)
    context.fillRect(0, 0, 1, 1)
    const [r, g, b, a] = context.getImageData(0, 0, 1, 1).data
    return [r, g, b, a]
  } catch {
    return null
  }
}

/**
 * Paints the cells onto a canvas of exactly `cols` × `rows` pixels — one a
 * cell, a changed one in the canvas's own CSS `color`, the rest left clear —
 * which CSS then scales to the picture, pixelated. The colour, and how
 * see-through the cells are (the element's opacity), are the stylesheet's.
 * Nothing where the canvas has no 2D context (jsdom): there is nothing to
 * paint on.
 */
export function paintMotionMask(canvas: HTMLCanvasElement, mask: Uint8Array, cols: number, rows: number): void {
  const context = canvas.getContext('2d')
  if (!context) return
  const colour = rasterised(context, getComputedStyle(canvas).color)
  if (colour === null) return
  const image = context.createImageData(cols, rows)
  for (let index = 0; index < mask.length && index < cols * rows; index++) {
    if (mask[index] === 0) continue
    const at = index * 4
    image.data[at] = colour[0]
    image.data[at + 1] = colour[1]
    image.data[at + 2] = colour[2]
    image.data[at + 3] = colour[3]
  }
  context.putImageData(image, 0, 0)
}
