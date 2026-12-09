import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

// The feed's lifecycle around the reader: one reader at a time, superseded
// runs ignored, frame URLs revoked as they are replaced, and a body that
// ends on its own reported as a termination — but never a stop we issued.

const streamMjpegFrames = vi.hoisted(() => vi.fn())
vi.mock('./mjpegReader', () => ({ streamMjpegFrames }))

const { createMjpegFeed, MJPEG_PLACEHOLDER } = await import('./mjpegFeed')

/** A reader that parks until the test settles it, capturing its frame callback. */
function pendingReader() {
  let settle: (() => void) | undefined
  let fail: ((error: unknown) => void) | undefined
  let onFrame: ((frame: Blob) => void) | undefined
  streamMjpegFrames.mockImplementationOnce(
    (_url: string, _signal: AbortSignal, frame: (frame: Blob) => void) =>
      new Promise<void>((resolve, reject) => {
        onFrame = frame
        settle = resolve
        fail = reject
      }),
  )
  return {
    frame: (blob: Blob) => onFrame?.(blob),
    end: () => settle?.(),
    failWith: (error: unknown) => fail?.(error),
  }
}

beforeEach(() => {
  streamMjpegFrames.mockReset()
  vi.stubGlobal('URL', {
    ...URL,
    createObjectURL: vi.fn((blob: Blob) => `blob:${(blob as unknown as { __n: number }).__n ?? 0}`),
    revokeObjectURL: vi.fn(),
  })
})

afterEach(() => vi.unstubAllGlobals())

describe('createMjpegFeed', () => {
  it('shows the placeholder until the first frame, then the frame url', () => {
    const feed = createMjpegFeed(() => {})
    expect(feed.frameUrl()).toBe(MJPEG_PLACEHOLDER)
    const reader = pendingReader()
    feed.start(1)
    reader.frame({ __n: 1 } as unknown as Blob)
    expect(feed.frameUrl()).toBe('blob:1')
  })

  it('reads the nonce it was started with', () => {
    const feed = createMjpegFeed(() => {})
    pendingReader()
    feed.start(7)
    expect(streamMjpegFrames).toHaveBeenCalledWith('/stream?t=7', expect.any(AbortSignal), expect.any(Function))
  })

  it('revokes the frame it replaces', () => {
    const feed = createMjpegFeed(() => {})
    const reader = pendingReader()
    feed.start(1)
    reader.frame({ __n: 1 } as unknown as Blob)
    reader.frame({ __n: 2 } as unknown as Blob)
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:1')
    expect(feed.frameUrl()).toBe('blob:2')
  })

  it('leaves a live reader for the same nonce alone', () => {
    const feed = createMjpegFeed(() => {})
    pendingReader()
    feed.start(1)
    feed.start(1)
    expect(streamMjpegFrames).toHaveBeenCalledTimes(1)
  })

  it('supersedes a reader when the nonce changes, and ignores its late frames', () => {
    const feed = createMjpegFeed(() => {})
    const first = pendingReader()
    feed.start(1)
    const second = pendingReader()
    feed.start(2)
    first.frame({ __n: 1 } as unknown as Blob)
    expect(feed.frameUrl()).toBe(MJPEG_PLACEHOLDER)
    second.frame({ __n: 2 } as unknown as Blob)
    expect(feed.frameUrl()).toBe('blob:2')
  })

  it('reports a body that ended on its own as a termination', async () => {
    const onTerminated = vi.fn()
    const feed = createMjpegFeed(onTerminated)
    const reader = pendingReader()
    feed.start(1)
    reader.end()
    await vi.waitFor(() => expect(onTerminated).toHaveBeenCalledTimes(1))
  })

  it('reports a body that failed on its own as a termination', async () => {
    const onTerminated = vi.fn()
    const feed = createMjpegFeed(onTerminated)
    const reader = pendingReader()
    feed.start(1)
    reader.failWith(new Error('HTTP 500'))
    await vi.waitFor(() => expect(onTerminated).toHaveBeenCalledTimes(1))
  })

  it('never reports the stop it issued itself', async () => {
    const onTerminated = vi.fn()
    const feed = createMjpegFeed(onTerminated)
    const reader = pendingReader()
    feed.start(1)
    feed.stop()
    reader.failWith(new Error('aborted'))
    await Promise.resolve()
    await Promise.resolve()
    expect(onTerminated).not.toHaveBeenCalled()
  })

  it('blanks the picture and revokes the last frame on stop', () => {
    const feed = createMjpegFeed(() => {})
    const reader = pendingReader()
    feed.start(1)
    reader.frame({ __n: 1 } as unknown as Blob)
    feed.stop()
    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:1')
    expect(feed.frameUrl()).toBe(MJPEG_PLACEHOLDER)
  })

  it('starts a fresh reader after a stop, even for the same nonce', () => {
    const feed = createMjpegFeed(() => {})
    pendingReader()
    feed.start(1)
    feed.stop()
    pendingReader()
    feed.start(1)
    expect(streamMjpegFrames).toHaveBeenCalledTimes(2)
  })
})
