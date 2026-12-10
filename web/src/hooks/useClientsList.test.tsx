// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Setter } from 'solid-js'
import type { StreamClients } from '../types'
import { createClientsList, type ClientsList, type ClientsListDeps } from './useClientsList'

/**
 * The shared clients-list behavior (the useGalleryPager factory pattern)
 * against injected API seams: the 3s self-poll now rides the shared
 * createVisiblePoll (hidden-tab ticks skip — the gate both skins used to
 * hand-roll inside refresh), the kick is readOnly-gated in the handler
 * (the next panel's shape), and the kicked flash timer is superseded on a
 * re-kick instead of clearing the newer flash early.
 */

const ROSTER: StreamClients = {
  httpClients: ['mjpeg_1', 'mjpeg_2'],
  httpCount: 2,
  rtspCount: 1,
  maxHttp: 8,
  rtspClients: [],
  whepCount: 1,
  h264Count: 1,
  hlsCount: 0,
  rtmpCount: 0,
  whipCount: 0,
  srtCount: 0,
}

function makeApi(roster: StreamClients = ROSTER) {
  const listStreamClients = vi.fn(async () => roster)
  const kickStreamClient = vi.fn(async (_id: string) => ({ success: true }))
  const deps: Pick<ClientsListDeps, 'listStreamClients' | 'kickStreamClient'> = {
    listStreamClients,
    kickStreamClient,
  }
  return { deps, listStreamClients, kickStreamClient }
}

function mountClients(overrides: Partial<ClientsListDeps> = {}, initialReadOnly = false) {
  let list!: ClientsList
  let setReadOnly!: Setter<boolean>
  const view = render(() => {
    const [readOnlySig, setReadOnlySig] = createSignal(initialReadOnly)
    setReadOnly = setReadOnlySig
    list = createClientsList({ readOnly: readOnlySig, ...overrides })
    return <div data-testid="clients" />
  })
  return { list: () => list, setReadOnly: (v: boolean) => setReadOnly(v), view }
}

let hiddenShadowed = false
function setHidden(value: boolean) {
  hiddenShadowed = true
  Object.defineProperty(document, 'hidden', { configurable: true, get: () => value })
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.useRealTimers()
  if (hiddenShadowed) delete (document as unknown as Record<string, unknown>).hidden
  hiddenShadowed = false
})

describe('createClientsList poll', () => {
  it('fetches on mount and derives lanes + preview total from the roster', async () => {
    const api = makeApi()
    const { list } = mountClients(api.deps)
    await vi.waitFor(() => expect(list().clients()).not.toBeNull())
    expect(api.listStreamClients).toHaveBeenCalledTimes(1)
    expect(list().lanes().preview.map((e) => [e.label, e.count, e.present])).toEqual([
      ['MJPEG', 2, true],
      ['H264', 1, true],
      ['HLS', 0, true],
      ['WHEP', 1, true],
    ])
    expect(list().previewTotal()).toBe(4)
    expect(list().error()).toBe('')
  })

  it('polls on the interval but skips ticks while the tab is hidden', async () => {
    vi.useFakeTimers()
    const api = makeApi()
    const { list } = mountClients({ ...api.deps, pollMs: 1000 })
    await vi.advanceTimersByTimeAsync(0)
    expect(list().clients()).not.toBeNull()
    const callsWhenShown = api.listStreamClients.mock.calls.length
    expect(callsWhenShown).toBeGreaterThanOrEqual(1)

    await vi.advanceTimersByTimeAsync(1000)
    expect(api.listStreamClients.mock.calls.length).toBeGreaterThan(callsWhenShown)

    setHidden(true)
    const callsWhenHidden = api.listStreamClients.mock.calls.length
    await vi.advanceTimersByTimeAsync(3000)
    expect(api.listStreamClients.mock.calls.length).toBe(callsWhenHidden)

    setHidden(false)
    await vi.advanceTimersByTimeAsync(1000)
    expect(api.listStreamClients.mock.calls.length).toBeGreaterThan(callsWhenHidden)
  })

  it('absent lanes on older firmware withhold instead of counting', async () => {
    const api = makeApi({ httpClients: [], httpCount: 1, rtspCount: 0, maxHttp: 8 })
    const { list } = mountClients(api.deps)
    await vi.waitFor(() => expect(list().clients()).not.toBeNull())
    expect(list().lanes().preview.find((e) => e.label === 'WHEP')?.present).toBe(false)
    expect(list().previewTotal()).toBe(1)
  })
})

describe('createClientsList kick', () => {
  it('kicks, flashes, refreshes, and clears the flash after 2.5s', async () => {
    vi.useFakeTimers()
    const api = makeApi()
    const { list } = mountClients(api.deps)
    await vi.advanceTimersByTimeAsync(0)
    expect(list().clients()).not.toBeNull()
    const listCallsBefore = api.listStreamClients.mock.calls.length

    await list().handleKick('mjpeg_1')
    expect(api.kickStreamClient).toHaveBeenCalledWith('mjpeg_1')
    expect(list().kicked()).toBe('mjpeg_1')
    expect(list().kicking()).toBe('')
    // The post-kick refresh ran (a user-initiated read, not poll-gated).
    expect(api.listStreamClients.mock.calls.length).toBeGreaterThan(listCallsBefore)

    await vi.advanceTimersByTimeAsync(2500)
    expect(list().kicked()).toBe('')
  })

  it('a second kick supersedes the first flash timer', async () => {
    vi.useFakeTimers()
    const api = makeApi()
    const { list } = mountClients(api.deps)
    await vi.advanceTimersByTimeAsync(0)
    expect(list().clients()).not.toBeNull()

    await list().handleKick('mjpeg_1')
    await vi.advanceTimersByTimeAsync(2000)
    await list().handleKick('mjpeg_2')
    expect(list().kicked()).toBe('mjpeg_2')
    // 2000ms more: the first kick's timer would have fired here if unsuperseded.
    await vi.advanceTimersByTimeAsync(2000)
    expect(list().kicked()).toBe('mjpeg_2')
    await vi.advanceTimersByTimeAsync(500)
    expect(list().kicked()).toBe('')
  })

  it('readOnly gates the kick in the handler, not only at the button', async () => {
    const api = makeApi()
    const { list } = mountClients(api.deps, true)
    await vi.waitFor(() => expect(list().clients()).not.toBeNull())

    await list().handleKick('mjpeg_1')
    expect(api.kickStreamClient).not.toHaveBeenCalled()
    expect(list().kicked()).toBe('')
  })

  it('a failed kick surfaces the kick error and clears kicking', async () => {
    const api = makeApi()
    api.kickStreamClient.mockRejectedValueOnce(new Error('nope'))
    const { list } = mountClients(api.deps)
    await vi.waitFor(() => expect(list().clients()).not.toBeNull())

    await list().handleKick('mjpeg_1')
    expect(list().error()).toBe('nope')
    expect(list().kicking()).toBe('')
    expect(list().kicked()).toBe('')
  })
})
