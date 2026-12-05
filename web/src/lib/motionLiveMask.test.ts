// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { decodeMotionMask, paintMotionMask } from './motionLiveMask'

// The live sample's mask: the wire's bit-packing read back, and the cells
// painted onto the overlay's canvas. jsdom gives a canvas no 2D context, so
// the canvas is a stand-in that records what was painted on it.

/** Bytes as the wire carries them: base64 of the raw bytes. */
const wire = (...bytes: number[]): string => btoa(String.fromCharCode(...bytes))

/** Every cell of the mask as a digit, for a one-glance comparison. */
const cells = (mask: Uint8Array): string => [...mask].join('')

describe('decodeMotionMask', () => {
  it('reads a set bit as a changed cell, row-major from the top-left, the leftmost cell in the high bit', () => {
    // Two bytes, two rows of eight: the first row has its first and third
    // cells changed; the second, its fourth.
    expect(cells(decodeMotionMask(wire(0b1010_0000, 0b0001_0000), 8, 2)!)).toBe('1010000000010000')
  })

  it('is the grid’s size whatever the bytes carry: a mask shorter than the grid reads as unchanged past its end', () => {
    // Three bytes for a 32-cell grid: the 24 cells they cover are changed,
    // the 8 they do not reach are not.
    const mask = decodeMotionMask(wire(0xff, 0xff, 0xff), 8, 4)!
    expect(mask.length).toBe(32)
    expect(cells(mask)).toBe('1'.repeat(24) + '0'.repeat(8))
  })

  it('is null when there is nothing to read: no mask, a grid of no size, bytes that are not base64', () => {
    expect(decodeMotionMask(undefined, 8, 8)).toBeNull()
    expect(decodeMotionMask('', 8, 8)).toBeNull()
    expect(decodeMotionMask(wire(0xff), 0, 8)).toBeNull()
    expect(decodeMotionMask(wire(0xff), 8, -1)).toBeNull()
    expect(decodeMotionMask('%%not base64%%', 8, 8)).toBeNull()
  })
})

// ── The canvas jsdom does not provide ──

const COOL = [160, 200, 255, 255]

/** A canvas whose 2D context answers the colour probe and keeps what it is told to paint. */
function fakeCanvas(colour: number[] = COOL) {
  const painted: Array<{ width: number; height: number; data: Uint8ClampedArray }> = []
  const context = {
    globalAlpha: 1,
    fillStyle: '',
    clearRect: vi.fn(),
    fillRect: vi.fn(),
    getImageData: () => ({ data: [...colour] }),
    createImageData: (width: number, height: number) => ({ width, height, data: new Uint8ClampedArray(width * height * 4) }),
    putImageData: (image: { width: number; height: number; data: Uint8ClampedArray }) => { painted.push(image) },
  }
  const canvas = { getContext: () => context } as unknown as HTMLCanvasElement
  return { canvas, context, painted }
}

/** The RGBA the canvas was left with at one cell. */
const pixel = (image: { data: Uint8ClampedArray }, cell: number): number[] => [...image.data.slice(cell * 4, cell * 4 + 4)]

afterEach(() => {
  vi.restoreAllMocks()
})

describe('paintMotionMask', () => {
  it('paints each changed cell in the canvas’s own CSS colour and leaves the rest clear', () => {
    vi.stubGlobal('getComputedStyle', () => ({ color: 'oklch(84% 0.1 245)' }))
    const { canvas, context, painted } = fakeCanvas()

    paintMotionMask(canvas, Uint8Array.from([1, 0, 0, 0, 0, 0, 0, 1]), 4, 2)

    // The colour was asked of the canvas — the theme's token, not a copy of it.
    expect(context.fillStyle).toBe('oklch(84% 0.1 245)')
    expect(context.fillRect).toHaveBeenCalledWith(0, 0, 1, 1)
    expect(painted).toHaveLength(1)
    expect(painted[0].width).toBe(4)
    expect(painted[0].height).toBe(2)
    expect(pixel(painted[0], 0)).toEqual(COOL)
    expect(pixel(painted[0], 7)).toEqual(COOL)
    for (const cell of [1, 2, 3, 4, 5, 6]) expect(pixel(painted[0], cell), `cell ${cell}`).toEqual([0, 0, 0, 0])
    vi.unstubAllGlobals()
  })

  it('paints nothing where the canvas has no 2D context, and does not throw', () => {
    vi.stubGlobal('getComputedStyle', () => ({ color: 'red' }))
    const canvas = { getContext: () => null } as unknown as HTMLCanvasElement
    expect(() => paintMotionMask(canvas, Uint8Array.from([1, 1]), 2, 1)).not.toThrow()
    vi.unstubAllGlobals()
  })
})
