// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Setter } from 'solid-js'
import type { AuditEntry, AuditLogResponse } from '../types'
import { AUDIT_LOG_LIMIT, createAuditLog, type AuditLog, type AuditLogDeps } from './useAuditLog'
import { t } from '../lib/i18n'

/**
 * The shared audit-log behavior (the useGalleryPager factory pattern)
 * against injected API seams. The pinned regression: the classic card's
 * clear set busy and then awaited the busy-guarded refresh, so its list
 * never refreshed after a clear — the factory's post-clear refetch must
 * run in both verbs (classic clear() and the next panel's
 * confirmClearLog()).
 */

const ENTRY: AuditEntry = { timestampMs: 1_700_000_000_000, action: 'POST /api/settings', detail: '', outcome: 'ok' }
const FULL: AuditLogResponse = { entries: [ENTRY], total: 1 }
const EMPTY: AuditLogResponse = { entries: [], total: 0 }

function mountAudit(overrides: Partial<AuditLogDeps> = {}, initialReadOnly = false) {
  let log!: AuditLog
  let setReadOnly!: Setter<boolean>
  const view = render(() => {
    const [readOnlySig, setReadOnlySig] = createSignal(initialReadOnly)
    setReadOnly = setReadOnlySig
    log = createAuditLog({ readOnly: readOnlySig, confirm: () => true, ...overrides })
    return <div data-testid="audit-log" />
  })
  return { log: () => log, setReadOnly: (v: boolean) => setReadOnly(v), view }
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('createAuditLog refresh', () => {
  it('fetches on mount at the default limit and exposes the trail', async () => {
    const getAuditLog = vi.fn(async (_limit?: number) => FULL)
    const { log } = mountAudit({ getAuditLog })

    await vi.waitFor(() => expect(log().audit()).not.toBeNull())
    expect(getAuditLog).toHaveBeenCalledWith(AUDIT_LOG_LIMIT)
    expect(AUDIT_LOG_LIMIT).toBe(50)
    expect(log().audit()).toEqual(FULL)
    expect(log().error()).toBe('')
    expect(log().busy()).toBe(false)
  })

  it('refresh surfaces the load Error message and falls back for non-Errors', async () => {
    const failing = mountAudit({ getAuditLog: vi.fn(async () => { throw new Error('trail unreadable') }) })
    await vi.waitFor(() => expect(failing.log().error()).toBe('trail unreadable'))
    expect(failing.log().busy()).toBe(false)
    cleanup()

    const weird = mountAudit({ getAuditLog: vi.fn(async () => { throw 'x' }) })
    await vi.waitFor(() => expect(weird.log().error()).toBe(t('audit.loadFailed')))
  })

  it('refresh while busy is a no-op (the guard the clear must bypass internally)', async () => {
    let release!: (v: AuditLogResponse) => void
    const getAuditLog = vi.fn(() => new Promise<AuditLogResponse>((resolve) => { release = resolve }))
    const { log } = mountAudit({ getAuditLog })

    await vi.waitFor(() => expect(log().busy()).toBe(true))
    await log().refresh()
    expect(getAuditLog).toHaveBeenCalledTimes(1)

    release(EMPTY)
    await vi.waitFor(() => expect(log().busy()).toBe(false))
    expect(log().audit()).toEqual(EMPTY)
  })
})

describe('createAuditLog clear — the classic busy-guard bug stays fixed', () => {
  it('classic clear() refetches after clearing even though busy is up (regression pin)', async () => {
    const responses = [FULL, EMPTY]
    const getAuditLog = vi.fn(async (_limit?: number) => responses.shift() ?? EMPTY)
    const clearAuditLog = vi.fn(async () => ({ success: true }))
    const { log } = mountAudit({ getAuditLog, clearAuditLog })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))
    const callsBefore = getAuditLog.mock.calls.length

    expect(await log().clear()).toBe(true)

    expect(clearAuditLog).toHaveBeenCalledTimes(1)
    // Mount fetch + post-clear refetch: with the old classic code the
    // refetch early-returned on busy and the list kept showing ENTRY.
    expect(getAuditLog.mock.calls.length).toBeGreaterThan(callsBefore)
    expect(log().audit()).toEqual(EMPTY)
    expect(log().busy()).toBe(false)
    expect(log().error()).toBe('')
  })

  it('declined native confirm clears nothing and fetches nothing extra', async () => {
    const getAuditLog = vi.fn(async () => FULL)
    const clearAuditLog = vi.fn(async () => ({ success: true }))
    const { log } = mountAudit({ getAuditLog, clearAuditLog, confirm: () => false })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))
    const callsBefore = getAuditLog.mock.calls.length

    expect(await log().clear()).toBe(false)
    expect(clearAuditLog).not.toHaveBeenCalled()
    expect(getAuditLog.mock.calls.length).toBe(callsBefore)
    expect(log().audit()).toEqual(FULL)
  })

  it('a failed clear surfaces the clear error, keeps the trail, and clears busy', async () => {
    const getAuditLog = vi.fn(async () => FULL)
    const clearAuditLog = vi.fn(async () => { throw new Error('trail locked') })
    const { log } = mountAudit({ getAuditLog, clearAuditLog })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))

    expect(await log().clear()).toBe(false)
    expect(log().error()).toBe('trail locked')
    expect(log().audit()).toEqual(FULL)
    expect(log().busy()).toBe(false)
  })

  it('a refetch failure after a successful clear reads as a clear failure', async () => {
    let calls = 0
    const getAuditLog = vi.fn(async () => {
      calls++
      if (calls === 1) return FULL
      throw new Error('gone mid-clear')
    })
    const { log } = mountAudit({ getAuditLog, clearAuditLog: vi.fn(async () => ({ success: true })) })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))

    expect(await log().clear()).toBe(false)
    expect(log().error()).toBe('gone mid-clear')
    expect(log().busy()).toBe(false)
  })

  it('non-Error clear rejections fall back to the localized clearFailed', async () => {
    const { log } = mountAudit({
      getAuditLog: vi.fn(async () => FULL),
      clearAuditLog: vi.fn(async () => { throw 7 }),
    })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))
    expect(await log().clear()).toBe(false)
    expect(log().error()).toBe(t('audit.clearFailed'))
  })
})

describe('createAuditLog next-panel dialog verbs', () => {
  it('requestClear arms the dialog; confirmClearLog clears, refetches, and closes it', async () => {
    const responses = [FULL, EMPTY]
    const getAuditLog = vi.fn(async () => responses.shift() ?? EMPTY)
    const clearAuditLog = vi.fn(async () => ({ success: true }))
    const { log } = mountAudit({ getAuditLog, clearAuditLog })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))

    log().requestClear()
    expect(log().confirmClear()).toBe(true)

    expect(await log().confirmClearLog()).toBe(true)
    expect(clearAuditLog).toHaveBeenCalledTimes(1)
    expect(log().audit()).toEqual(EMPTY)
    expect(log().confirmClear()).toBe(false)
    expect(log().busy()).toBe(false)
  })

  it('a failed confirmClearLog also closes the dialog (next panel semantics)', async () => {
    const { log } = mountAudit({
      getAuditLog: vi.fn(async () => FULL),
      clearAuditLog: vi.fn(async () => { throw new Error('nope') }),
    })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))
    log().requestClear()
    expect(log().confirmClear()).toBe(true)

    expect(await log().confirmClearLog()).toBe(false)
    expect(log().confirmClear()).toBe(false)
    expect(log().error()).toBe('nope')
  })

  it('closing the dialog via setConfirmClear (the panel onClose live path) touches no trail', async () => {
    const clearAuditLog = vi.fn(async () => ({ success: true }))
    const { log } = mountAudit({ getAuditLog: vi.fn(async () => FULL), clearAuditLog })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))

    log().requestClear()
    log().setConfirmClear(false)
    expect(log().confirmClear()).toBe(false)
    expect(clearAuditLog).not.toHaveBeenCalled()
  })

  it('readOnly gates request/confirm/clear in the factory; reads stay open', async () => {
    const getAuditLog = vi.fn(async () => FULL)
    const clearAuditLog = vi.fn(async () => ({ success: true }))
    const { log } = mountAudit({ getAuditLog, clearAuditLog }, true)
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))

    log().requestClear()
    expect(log().confirmClear()).toBe(false)
    expect(await log().confirmClearLog()).toBe(false)
    expect(await log().clear()).toBe(false)
    expect(clearAuditLog).not.toHaveBeenCalled()

    await log().refresh()
    expect(getAuditLog.mock.calls.length).toBeGreaterThan(1)
  })

  it('honours an injected limit on mount and on the post-clear refetch', async () => {
    const getAuditLog = vi.fn(async (_limit?: number) => FULL)
    const { log } = mountAudit({ getAuditLog, clearAuditLog: vi.fn(async () => ({ success: true })), limit: 5 })
    await vi.waitFor(() => expect(log().audit()).toEqual(FULL))
    await log().clear()
    expect(getAuditLog.mock.calls.every(([limit]) => limit === 5)).toBe(true)
  })
})
