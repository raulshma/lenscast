// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { createRoot } from 'solid-js'
import { createStatusFeed } from './createStatusFeed'

// The status lane in isolation (createRoot, stubbed fetch + EventSource):
// fetchStatus's failure counting and 401 handoff, the sign-out reset, and
// the transport freshness checker feeding the poll-lane gate. The pure
// freshness verdict itself stays pinned in sseHealth.test.ts.

function okResponse(body: unknown): Response {
  return { ok: true, status: 200, text: async () => JSON.stringify(body) } as unknown as Response
}

function failResponse(status: number): Response {
  return { ok: false, status, text: async () => '' } as unknown as Response
}

class FakeEventSource {
  static readonly CONNECTING = 0
  static readonly OPEN = 1
  static readonly CLOSED = 2
  readyState = 0
  onopen: ((ev: Event) => void) | null = null
  onerror: ((ev: Event) => void) | null = null
  listeners = new Map<string, Array<(ev: unknown) => void>>()
  closed = false
  addEventListener(type: string, cb: (ev: unknown) => void): void {
    this.listeners.set(type, [...(this.listeners.get(type) ?? []), cb])
  }
  close(): void { this.closed = true; this.readyState = 2 }
  open(): void { this.readyState = 1; this.onopen?.(new Event('open')) }
  push(type: string, data: unknown): void {
    for (const cb of this.listeners.get(type) ?? []) cb({ data: JSON.stringify(data) })
  }
}

let sources: FakeEventSource[]

beforeEach(() => {
  sources = []
  vi.stubGlobal('EventSource', class extends FakeEventSource {
    constructor() { super(); sources.push(this) }
  })
  vi.stubGlobal('fetch', vi.fn(async () => okResponse({ streaming: { isActive: false } })))
})

afterEach(() => {
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe('createStatusFeed.fetchStatus', () => {
  it('a success stores the status and zeroes the failure counter', async () => {
    await createRoot(async (dispose) => {
      const feed = createStatusFeed()
      await feed.fetchStatus()
      expect(feed.status()?.streaming?.isActive).toBe(false)
      expect(feed.statusFailures()).toBe(0)
      expect(feed.connectionLost()).toBe(false)
      dispose()
    })
  })

  it('three consecutive failures raise connectionLost while the SSE lane is down', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => failResponse(503)))
    await createRoot(async (dispose) => {
      const feed = createStatusFeed()
      await feed.fetchStatus()
      await feed.fetchStatus()
      expect(feed.statusFailures()).toBe(2)
      expect(feed.connectionLost()).toBe(false)
      await feed.fetchStatus()
      expect(feed.statusFailures()).toBe(3)
      expect(feed.connectionLost()).toBe(true)
      dispose()
    })
  })

  it('a 401 is handed to onUnauthorized and does not count as a lane failure when handled', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => failResponse(401)))
    await createRoot(async (dispose) => {
      const seen: unknown[] = []
      const feed = createStatusFeed({
        onUnauthorized: (e) => { seen.push(e); return (e as { status?: number })?.status === 401 },
      })
      await feed.fetchStatus()
      expect(seen).toHaveLength(1)
      expect(feed.statusFailures()).toBe(0)
      dispose()
    })
  })

  it('a 401 the callback declines still counts as a failure', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => failResponse(401)))
    await createRoot(async (dispose) => {
      const feed = createStatusFeed({ onUnauthorized: () => false })
      await feed.fetchStatus()
      expect(feed.statusFailures()).toBe(1)
      dispose()
    })
  })

  it('resetForSignOut clears the mirror, the counter and the SSE verdict', async () => {
    await createRoot(async (dispose) => {
      const feed = createStatusFeed()
      await feed.fetchStatus()
      feed.resetForSignOut()
      expect(feed.status()).toBeNull()
      expect(feed.statusFailures()).toBe(0)
      expect(feed.sseConnected()).toBe(false)
      dispose()
    })
  })
})

describe('createStatusFeed transport', () => {
  it('status pushes land in the mirror, and the freshness checker goes stale on silence', async () => {
    vi.useFakeTimers()
    await createRoot(async (dispose) => {
      const feed = createStatusFeed()
      feed.startTransport()
      expect(sources).toHaveLength(1)
      const es = sources[0]
      es.open()
      expect(feed.sseConnected()).toBe(true)
      es.push('status', { streaming: { isActive: true } })
      expect(feed.status()?.streaming?.isActive).toBe(true)
      expect(feed.sseHealthChecker()).toBe(true)

      // The half-open socket: still OPEN, but no event for past the stale
      // bar — the checker flips the verdict so the poll lane re-arms.
      await vi.advanceTimersByTimeAsync(6_000)
      expect(feed.sseHealthChecker()).toBe(false)
      expect(feed.sseConnected()).toBe(false)

      feed.transportCleanup()
      expect(es.closed).toBe(true)
      dispose()
    })
  })

  it('a fresh startTransport replaces the previous channel and its freshness stamps', async () => {
    vi.useFakeTimers()
    await createRoot(async (dispose) => {
      const feed = createStatusFeed()
      feed.startTransport()
      sources[0].open()
      expect(feed.sseHealthChecker()).toBe(true)
      await vi.advanceTimersByTimeAsync(6_000)
      expect(feed.sseHealthChecker()).toBe(false)

      feed.startTransport()
      expect(sources).toHaveLength(2)
      expect(sources[0].closed).toBe(true)
      sources[1].open()
      expect(feed.sseHealthChecker()).toBe(true)
      feed.transportCleanup()
      dispose()
    })
  })
})
