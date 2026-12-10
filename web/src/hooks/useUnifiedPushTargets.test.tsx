// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import {
  createUnifiedPushTargets,
  type UnifiedPushTargets,
  type UnifiedPushTargetsDeps,
} from './useUnifiedPushTargets'
import type { UnifiedPushTargetInfo, UnifiedPushTargetsResponse } from '../api/client'
import { t } from '../lib/i18n'

/**
 * The shared UnifiedPush targets behavior (the useClientsList factory
 * pattern) against injected API seams: the mount read lands targets/cap/
 * VAPID, remove runs remove→refresh→message, copy writes the VAPID key,
 * and readOnly gates only the remove (refresh/copy were ungated in both
 * twins and stay ungated).
 */

const TARGET_1: UnifiedPushTargetInfo = { endpoint: 'ep-1', instance: 'inst-1', label: 'Phone', distributor: 'ntfy', createdAtMs: 1 }
const TARGET_2: UnifiedPushTargetInfo = { endpoint: 'ep-2', instance: 'inst-2', createdAtMs: 2 }

function response(targets: UnifiedPushTargetInfo[] = [TARGET_1, TARGET_2]): UnifiedPushTargetsResponse {
  return { targets, count: targets.length, maxTargets: 5, vapidPublicKey: 'vapid-key-1' }
}

function makeApi(initial: UnifiedPushTargetsResponse = response()) {
  const listUnifiedPushTargets = vi.fn(async () => initial)
  const removeUnifiedPushTarget = vi.fn(async (_endpoint: string) => ({ success: true, removed: true }))
  return {
    listUnifiedPushTargets,
    removeUnifiedPushTarget,
    deps: { listUnifiedPushTargets, removeUnifiedPushTarget } satisfies Partial<UnifiedPushTargetsDeps>,
  }
}

function mountTargets(deps: UnifiedPushTargetsDeps) {
  let targets!: UnifiedPushTargets
  const view = render(() => {
    targets = createUnifiedPushTargets(deps)
    return <div data-testid="unified-push" />
  })
  return { targets: () => targets, view }
}

let clipboardShadowed = false
function stubClipboard(writeText: (text: string) => Promise<void>) {
  clipboardShadowed = true
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  if (clipboardShadowed) delete (navigator as unknown as Record<string, unknown>).clipboard
  clipboardShadowed = false
})

describe('createUnifiedPushTargets refresh', () => {
  it('loads targets, the server cap and the VAPID key on mount', async () => {
    const api = makeApi()
    const { targets } = mountTargets(api.deps)
    await vi.waitFor(() => expect(targets().targets()).toHaveLength(2))
    expect(api.listUnifiedPushTargets).toHaveBeenCalledTimes(1)
    expect(targets().targets().map((x) => x.endpoint)).toEqual(['ep-1', 'ep-2'])
    expect(targets().maxTargets()).toBe(5)
    expect(targets().vapid()).toBe('vapid-key-1')
    expect(targets().loading()).toBe(false)
    expect(targets().message()).toBe('')
  })

  it('a failed load surfaces the error message and clears loading', async () => {
    const api = makeApi()
    api.listUnifiedPushTargets.mockRejectedValueOnce(new Error('boom'))
    const { targets } = mountTargets(api.deps)
    await vi.waitFor(() => expect(targets().message()).toBe('boom'))
    expect(targets().loading()).toBe(false)
    expect(targets().targets()).toEqual([])
  })
})

describe('createUnifiedPushTargets remove + copy', () => {
  it('remove runs remove→refresh and then reports removed', async () => {
    const order: string[] = []
    const api = makeApi()
    api.removeUnifiedPushTarget.mockImplementation(async (endpoint: string) => {
      order.push(`remove:${endpoint}`)
      return { success: true, removed: true }
    })
    let listCalls = 0
    api.listUnifiedPushTargets.mockImplementation(async () => {
      order.push('list')
      listCalls++
      return listCalls === 1 ? response() : response([TARGET_2])
    })
    const { targets } = mountTargets(api.deps)
    await vi.waitFor(() => expect(targets().targets()).toHaveLength(2))
    order.length = 0

    await targets().remove('ep-1')
    expect(order).toEqual(['remove:ep-1', 'list'])
    expect(targets().targets().map((x) => x.endpoint)).toEqual(['ep-2'])
    expect(targets().message()).toBe(t('unifiedPush.removed'))
  })

  it('a failed remove surfaces the error and does not refresh', async () => {
    const api = makeApi()
    api.removeUnifiedPushTarget.mockRejectedValue(new Error('gone'))
    const { targets } = mountTargets(api.deps)
    await vi.waitFor(() => expect(targets().targets()).toHaveLength(2))
    const listCalls = api.listUnifiedPushTargets.mock.calls.length

    await targets().remove('ep-1')
    expect(targets().message()).toBe('gone')
    expect(api.listUnifiedPushTargets.mock.calls.length).toBe(listCalls)
  })

  it('copyVapid writes the loaded key and reports copied / failed', async () => {
    const writeText = vi.fn(async (_text: string) => undefined)
    stubClipboard(writeText)
    const api = makeApi()
    const { targets } = mountTargets(api.deps)
    await vi.waitFor(() => expect(targets().vapid()).toBe('vapid-key-1'))

    await targets().copyVapid()
    expect(writeText).toHaveBeenCalledWith('vapid-key-1')
    expect(targets().message()).toBe(t('unifiedPush.copied'))

    writeText.mockRejectedValue(new Error('denied'))
    await targets().copyVapid()
    expect(targets().message()).toBe(t('unifiedPush.copyFailed'))
  })

  it('readOnly gates remove in the handler, but refresh and copy stay live', async () => {
    const writeText = vi.fn(async (_text: string) => undefined)
    stubClipboard(writeText)
    const api = makeApi()
    const { targets } = mountTargets({ ...api.deps, readOnly: () => true })
    await vi.waitFor(() => expect(targets().targets()).toHaveLength(2))

    await targets().remove('ep-1')
    expect(api.removeUnifiedPushTarget).not.toHaveBeenCalled()
    expect(targets().message()).toBe('')

    await targets().refresh()
    expect(api.listUnifiedPushTargets.mock.calls.length).toBeGreaterThan(1)

    await targets().copyVapid()
    expect(writeText).toHaveBeenCalledWith('vapid-key-1')
    expect(targets().message()).toBe(t('unifiedPush.copied'))
  })
})
