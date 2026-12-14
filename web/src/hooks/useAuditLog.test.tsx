// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Setter } from 'solid-js'
import type { AuditEntry, AuditLogResponse } from '../types'
import { AUDIT_LOG_LIMIT, createAuditLog, type AuditLog, type AuditLogDeps } from './useAuditLog'
import { t } from '../lib/i18n'
import { AUDIT_CSV_COLUMNS, auditCsv } from '../lib/auditCsv'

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
    expect(getAuditLog).toHaveBeenCalledWith(AUDIT_LOG_LIMIT, {})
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

describe('createAuditLog download — the whole trail as a file (issue #41)', () => {
  // The page on screen is capped; the file is everything the device keeps.
  const PAGE: AuditLogResponse = { entries: [ENTRY], total: 3 }
  const WHOLE: AuditLogResponse = {
    entries: [
      { ...ENTRY, remoteIp: '192.0.2.10' },
      { ...ENTRY, action: 'login.failed', outcome: 'error', remoteIp: '192.0.2.20' },
      ENTRY,
    ],
    total: 3,
  }
  const wholeUnlessPaged = vi.fn(async (limit?: number) => (limit === undefined || limit >= 1000 ? WHOLE : PAGE))

  it("downloads the server-side filtered export as one CSV", async () => {
    const saveCsv = vi.fn()
    const exportAuditLogText = vi.fn(async () => 'SERVER,EXPORT\r\nrow')
    const { log } = mountAudit({ getAuditLog: wholeUnlessPaged, exportAuditLogText, saveCsv })
    await vi.waitFor(() => expect(log().audit()).toEqual(PAGE))

    expect(await log().download()).toBe(true)

    expect(exportAuditLogText).toHaveBeenCalledWith('csv', {})
    expect(saveCsv).toHaveBeenCalledTimes(1)
    const [text, fileName] = saveCsv.mock.calls[0]
    expect(text).toBe('SERVER,EXPORT\r\nrow')
    expect(fileName).toMatch(/^lenscast-audit-\d{8}-\d{6}\.csv$/)
    expect(log().busy()).toBe(false)
    expect(log().error()).toBe('')
  })

  it("falls back to the client-synthesized CSV when the device predates the export route", async () => {
    const saveCsv = vi.fn()
    const exportAuditLogText = vi.fn(async () => {
      const err = new Error('Request failed: 404') as Error & { status?: number }
      err.status = 404
      throw err
    })
    const { log } = mountAudit({ getAuditLog: wholeUnlessPaged, exportAuditLogText, saveCsv })
    await vi.waitFor(() => expect(log().audit()).toEqual(PAGE))

    expect(await log().download()).toBe(true)

    // The whole filtered trail fetch: the cap-sized explicit limit + filters.
    expect(wholeUnlessPaged.mock.calls.at(-1)).toEqual([1000, {}])
    expect(saveCsv).toHaveBeenCalledTimes(1)
    const [text, fileName] = saveCsv.mock.calls[0]
    expect(text).toBe(auditCsv(WHOLE.entries))
    expect(text.split('\r\n')).toHaveLength(5)
    expect(text).toContain('login.failed,,error,192.0.2.20')
    expect(fileName).toMatch(/^lenscast-audit-\d{8}-\d{6}\.csv$/)
  })

  it('the download leaves the page on screen as it was', async () => {
    const { log } = mountAudit({ getAuditLog: wholeUnlessPaged, saveCsv: vi.fn() })
    await vi.waitFor(() => expect(log().audit()).toEqual(PAGE))
    await log().download()
    expect(log().audit()).toEqual(PAGE)
  })

  it('names the file by the injected clock', async () => {
    const saveCsv = vi.fn()
    const { log } = mountAudit({
      getAuditLog: wholeUnlessPaged,
      saveCsv,
      now: () => Date.UTC(2026, 11, 13, 14, 5, 9),
    })
    await vi.waitFor(() => expect(log().audit()).toEqual(PAGE))

    expect(await log().download()).toBe(true)
    expect(saveCsv.mock.calls[0][1]).toBe('lenscast-audit-20261213-140509.csv')
  })

  it('a failed download says why, saves nothing, and answers false', async () => {
    let calls = 0
    const getAuditLog = vi.fn(async () => {
      if (++calls === 1) return PAGE
      throw new Error('trail unreadable')
    })
    const saveCsv = vi.fn()
    const { log } = mountAudit({ getAuditLog, saveCsv })
    await vi.waitFor(() => expect(log().audit()).toEqual(PAGE))

    expect(await log().download()).toBe(false)

    expect(saveCsv).not.toHaveBeenCalled()
    expect(log().error()).toBe('trail unreadable')
    expect(log().busy()).toBe(false)
  })

  it('a non-Error rejection falls back to the localized downloadFailed', async () => {
    let calls = 0
    const getAuditLog = vi.fn(async () => {
      if (++calls === 1) return PAGE
      throw 'x'
    })
    const { log } = mountAudit({ getAuditLog, saveCsv: vi.fn() })
    await vi.waitFor(() => expect(log().audit()).toEqual(PAGE))
    expect(await log().download()).toBe(false)
    expect(log().error()).toBe(t('audit.downloadFailed'))
  })

  it('a viewer session may download — it is a read — but a busy trail refuses a second one', async () => {
    const saveCsv = vi.fn()
    const viewer = mountAudit({ getAuditLog: wholeUnlessPaged, saveCsv }, true)
    await vi.waitFor(() => expect(viewer.log().audit()).toEqual(PAGE))
    expect(await viewer.log().download()).toBe(true)
    expect(saveCsv).toHaveBeenCalledTimes(1)

    let release!: (v: AuditLogResponse) => void
    const busy = mountAudit({
      getAuditLog: vi.fn(() => new Promise<AuditLogResponse>((resolve) => { release = resolve })),
      saveCsv,
    })
    await vi.waitFor(() => expect(busy.log().busy()).toBe(true))
    expect(await busy.log().download()).toBe(false)
    expect(saveCsv).toHaveBeenCalledTimes(1)
    release(PAGE)
  })
})

describe('createAuditLog filters + cursor paging', () => {
  const page1: AuditLogResponse = {
    entries: [{ ...ENTRY, id: 'a1' }, { ...ENTRY, id: 'a2', action: 'login.success' }],
    total: 3,
    nextBeforeId: 'a2',
  }
  const page2: AuditLogResponse = {
    entries: [{ ...ENTRY, id: 'a3', action: 'logout' }],
    total: 3,
    nextBeforeId: null,
  }

  it('loadOlder appends the cursor page and clears hasMore at the end', async () => {
    const getAuditLog = vi.fn(async (_limit?: number, params?: { beforeId?: string }) =>
      params?.beforeId === 'a2' ? page2 : page1,
    )
    const { log } = mountAudit({ getAuditLog })
    await vi.waitFor(() => expect(log().audit()).toEqual(page1))
    expect(log().hasMore()).toBe(true)

    await log().loadOlder()

    expect(getAuditLog).toHaveBeenCalledWith(AUDIT_LOG_LIMIT, { beforeId: 'a2' })
    expect(log().audit()!.entries.map((entry) => entry.id)).toEqual(['a1', 'a2', 'a3'])
    expect(log().hasMore()).toBe(false)
  })

  it('setFilters refetches with the server-side facets', async () => {
    const getAuditLog = vi.fn(async () => PAGE_FILTERED)
    const { log } = mountAudit({ getAuditLog })
    await vi.waitFor(() => expect(log().audit()).toEqual(PAGE_FILTERED))

    log().setFilters({ outcome: 'error', actorKind: 'token' })
    await vi.waitFor(() =>
      expect(getAuditLog).toHaveBeenCalledWith(AUDIT_LOG_LIMIT, { outcome: 'error', actorKind: 'token' }),
    )
  })

  const PAGE_FILTERED: AuditLogResponse = { entries: [], total: 0 }
})
