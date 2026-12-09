import { describe, expect, it } from 'vitest'
import { extractJpegFrames, mjpegFetchSupported } from './mjpegReader'

const enc = (s: string) => new TextEncoder().encode(s)

function part(jpeg: Uint8Array, first: boolean): Uint8Array {
  const head = enc(
    `${first ? '--LensCastBoundary' : '\r\n--LensCastBoundary'}\r\n` +
      `Content-Type: image/jpeg\r\nContent-Length: ${jpeg.length}\r\n\r\n`,
  )
  const out = new Uint8Array(head.length + jpeg.length + 2)
  out.set(head)
  out.set(jpeg, head.length)
  out.set([13, 10], head.length + jpeg.length)
  return out
}

function concat(...chunks: Uint8Array[]): Uint8Array {
  const total = chunks.reduce((n, c) => n + c.length, 0)
  const out = new Uint8Array(total)
  let off = 0
  for (const c of chunks) {
    out.set(c, off)
    off += c.length
  }
  return out
}

describe('extractJpegFrames', () => {
  it('extracts a single complete part and keeps the trailing CRLF as rest', () => {
    const jpeg = enc('JPEGDATA1')
    const { frames, rest } = extractJpegFrames(part(jpeg, true))
    expect(frames).toHaveLength(1)
    expect(Array.from(frames[0])).toEqual(Array.from(jpeg))
    expect(Array.from(rest)).toEqual([13, 10])
  })

  it('extracts every complete part from one chunk in order', () => {
    const a = enc('AAAA')
    const b = enc('BBBBBB')
    const { frames } = extractJpegFrames(concat(part(a, true), part(b, false)))
    expect(frames).toHaveLength(2)
    expect(new TextDecoder().decode(frames[0])).toBe('AAAA')
    expect(new TextDecoder().decode(frames[1])).toBe('BBBBBB')
  })

  it('keeps a partial payload as rest until the next chunk completes it', () => {
    const jpeg = enc('JPEGDATA')
    const wire = part(jpeg, true)
    const splitAt = wire.length - 4 // inside the payload/footer
    const first = extractJpegFrames(wire.subarray(0, splitAt))
    expect(first.frames).toHaveLength(0)
    expect(first.rest.length).toBe(splitAt)

    const second = extractJpegFrames(concat(first.rest, wire.subarray(splitAt)))
    expect(second.frames).toHaveLength(1)
    expect(Array.from(second.frames[0])).toEqual(Array.from(jpeg))
  })

  it('keeps a partial header as rest', () => {
    const wire = part(enc('XY'), true)
    const { frames, rest } = extractJpegFrames(wire.subarray(0, 20))
    expect(frames).toHaveLength(0)
    expect(rest.length).toBe(20)
  })

  it('skips a header without Content-Length instead of wedging', () => {
    const bad = enc('--LensCastBoundary\r\nContent-Type: image/jpeg\r\n\r\nGARBAGE')
    const good = part(enc('OK'), false)
    const { frames } = extractJpegFrames(concat(bad, good))
    expect(frames).toHaveLength(1)
    expect(new TextDecoder().decode(frames[0])).toBe('OK')
  })
})

describe('mjpegFetchSupported', () => {
  it('is false where window fetch/ReadableStream are absent (jsdom)', () => {
    // vitest's jsdom window has neither API; the legacy <img> path serves.
    expect(mjpegFetchSupported()).toBe(false)
  })
})
