// Fetch-driven MJPEG reader (issue #38): the multipart <img> rung has no
// termination signal — Chromium fires no load/error event when the server
// ends the stream (clean chunked EOF or abrupt alike), so a kicked or
// reaped viewer froze on its last frame until refresh. Reading the same
// multipart body through fetch makes termination an event the caller can
// retry on: the stream ending (or rejecting) while wanted is the signal.
//
// The parser is pure over bytes (the pump's wire format: boundary line,
// Content-Type/Content-Length headers, JPEG payload); the loop is the thin
// fetch/ReadableStream shell around it.

const HEADER_END = [13, 10, 13, 10] // \r\n\r\n
const MAX_HEADER_BYTES = 64 * 1024

function indexOfHeaderEnd(buffer: Uint8Array): number {
  outer: for (let i = 0; i + HEADER_END.length <= buffer.length; i++) {
    for (let j = 0; j < HEADER_END.length; j++) {
      if (buffer[i + j] !== HEADER_END[j]) continue outer
    }
    return i
  }
  return -1
}

export interface ExtractedFrames {
  frames: Uint8Array[]
  rest: Uint8Array
}

/**
 * Splits every complete JPEG part out of [buffer], keeping the incomplete
 * tail (partial header or partial payload) as `rest` for the next chunk.
 * A header without a Content-Length is skipped past its terminator so one
 * malformed part cannot wedge the stream.
 */
export function extractJpegFrames(buffer: Uint8Array): ExtractedFrames {
  const frames: Uint8Array[] = []
  let rest = buffer
  for (;;) {
    const headerEnd = indexOfHeaderEnd(rest)
    if (headerEnd === -1) {
      // No complete header yet: retain only a possible partial terminator
      // tail so a headerless flood cannot grow the buffer without bound.
      if (rest.length > MAX_HEADER_BYTES) rest = rest.slice(rest.length - 3)
      break
    }
    const header = new TextDecoder('ascii').decode(rest.subarray(0, headerEnd))
    const lengthMatch = /Content-Length:\s*(\d+)/i.exec(header)
    if (!lengthMatch) {
      rest = rest.slice(headerEnd + HEADER_END.length)
      continue
    }
    const start = headerEnd + HEADER_END.length
    const end = start + Number(lengthMatch[1])
    if (rest.length < end) break // payload incomplete — wait for more bytes
    frames.push(rest.slice(start, end))
    rest = rest.slice(end)
  }
  return { frames, rest }
}

/**
 * True when this realm can drive the fetch reader: a window with fetch and
 * ReadableStream. jsdom's window has neither, which keeps unit tests on the
 * legacy direct-<img> path while real browsers take the reader path.
 */
export function mjpegFetchSupported(): boolean {
  return (
    typeof window !== 'undefined' &&
    typeof window.fetch === 'function' &&
    typeof window.ReadableStream === 'function'
  )
}

/**
 * Streams MJPEG frames from [url] until the body ends, errors, or [signal]
 * aborts. Each read batch emits only its newest complete frame — a slow
 * decoder must drop stale parts, never build a lag backlog. Resolving
 * means the body ended (server termination); rejecting means transport
 * failure. An abort rejects with the fetch AbortError and is the caller's
 * signal to ignore (it asked for the stop itself).
 */
export async function streamMjpegFrames(
  url: string,
  signal: AbortSignal,
  onFrame: (frame: Blob) => void,
  onOpen?: () => void,
): Promise<void> {
  const res = await window.fetch(url, { signal })
  if (!res.ok || !res.body) {
    throw new Error(`MJPEG fetch failed: HTTP ${res.status}`)
  }
  onOpen?.()
  const reader = res.body.getReader()
  // An abort must also cancel a pending read on engines where aborting the
  // fetch does not settle it promptly.
  const onAbort = () => {
    void reader.cancel().catch(() => {})
  }
  if (signal.aborted) onAbort()
  else signal.addEventListener('abort', onAbort, { once: true })
  try {
    let buffer: Uint8Array = new Uint8Array(0)
    for (;;) {
      const { done, value } = await reader.read()
      if (done) return
      if (!value || value.length === 0) continue
      const merged = new Uint8Array(buffer.length + value.length)
      merged.set(buffer)
      merged.set(value, buffer.length)
      const { frames, rest } = extractJpegFrames(merged)
      buffer = rest
      const latest = frames[frames.length - 1]
      if (latest) {
        onFrame(new Blob([latest.slice().buffer as ArrayBuffer], { type: 'image/jpeg' }))
      }
    }
  } finally {
    signal.removeEventListener('abort', onAbort)
    reader.releaseLock()
  }
}
