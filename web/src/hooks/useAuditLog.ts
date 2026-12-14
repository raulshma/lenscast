import { createSignal, onMount, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import type { AuditLogResponse } from '../types'
import { t } from '../lib/i18n'
import { runGuarded } from '../lib/runGuarded'
import { auditCsv, auditCsvFileName } from '../lib/auditCsv'
import { downloadCsv } from '../lib/download'

/**
 * The audit trail's behavior, one factory consumed by two thin skins:
 * the classic `components/AuditCard.tsx` and the next kit panel
 * `components/next/views/system/cards/AuditPanel.tsx` (the
 * useGalleryPager precedent: the factory owns the fetch/clear
 * choreography; the skins keep only markup — including their distinct
 * confirm presentations and outcome badges).
 *
 * Who did what to the camera's config — every mutating Web API dispatch
 * and every login outcome, newest first. The trail lives server-side
 * (filesDir/audit_log.json); this factory reads it on mount and on
 * demand, and clears it.
 *
 * BUG FIX (classic adopts the next panel's correct behavior): the
 * classic `clear()` set `busy=true` and then awaited `refresh()`, which
 * early-returns on `busy()` — so the classic list never refreshed after
 * a clear and kept showing the just-deleted entries. The next panel had
 * already fixed this with an inline fetch around the busy flag. Here
 * the post-clear refetch is one internal `fetchAudit()` that bypasses
 * the busy guard, used by both the guarded `refresh()` and the clear
 * choreography, so the regression cannot come back in either skin.
 *
 * Confirm presentation stays skin-level: the classic `clear()` verb
 * asks through the injectable `confirm` seam (production default:
 * `window.confirm` with the localized prompt, exactly the classic
 * card's behavior), while the next panel drives `requestClear()` →
 * `confirmClearLog()` off its ConfirmDialog. Both verbs funnel into
 * the one `performClear` below, including closing the dialog state on
 * success and failure alike (the next panel's semantics).
 */

/** How many audit entries the dashboard surface reads per page. */
export const AUDIT_LOG_LIMIT = 50

/** The audit list's filter state (server-side facets, held skin-side). */
export interface AuditFilters {
  q: string
  outcome: string | null
  actorKind: string | null
  role: string | null
  fromDay: string
  toDay: string
}

const DEFAULT_AUDIT_FILTERS: AuditFilters = {
  q: '',
  outcome: null,
  actorKind: null,
  role: null,
  fromDay: '',
  toDay: '',
}

function dayStartMs(day: string): number | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return null
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])).getTime()
}

function nextDayStartMs(day: string): number | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(day)
  if (!match) return null
  return new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3]) + 1).getTime()
}

/** The filter state as server params. */
export function auditFilterParams(filters: AuditFilters): api.AuditLogParams {
  const params: api.AuditLogParams = {}
  if (filters.q.trim()) params.q = filters.q.trim()
  if (filters.outcome) params.outcome = filters.outcome
  if (filters.actorKind) params.actorKind = filters.actorKind
  if (filters.role) params.role = filters.role
  const from = filters.fromDay ? dayStartMs(filters.fromDay) : null
  if (from != null) params.from = from
  const to = filters.toDay ? nextDayStartMs(filters.toDay) : null
  if (to != null) params.to = to
  return params
}

export interface AuditLogDeps {
  /** True for a viewer-role session (next panel): clear verbs gate off; reads stay open. */
  readOnly?: Accessor<boolean>
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  getAuditLog?: typeof api.getAuditLog
  clearAuditLog?: typeof api.clearAuditLog
  /** The server-side export text seam; tests inject a fake, production falls back to client CSV on old devices. */
  exportAuditLogText?: typeof api.exportAuditLogText
  /**
   * The classic card's native confirm prompt. Production default is
   * `window.confirm(t('audit.clearConfirm'))`; tests inject a fake, and
   * the next panel never reaches it (it confirms via its dialog).
   */
  confirm?: () => boolean
  limit?: number
  /** Where the downloaded file lands — production default saves it through the browser. */
  saveCsv?: (text: string, fileName: string) => void
  /** The clock the downloaded file is named by. */
  now?: () => number
}

export interface AuditLog {
  audit: Accessor<AuditLogResponse | null>
  busy: Accessor<boolean>
  error: Accessor<string>
  /** The server-side filter state; setting it refetches the first page. */
  filters: Accessor<AuditFilters>
  setFilters: (patch: Partial<AuditFilters>) => void
  /** True while a cursor page behind the loaded one exists. */
  hasMore: Accessor<boolean>
  loadingMore: Accessor<boolean>
  /** Append the next cursor page (50) to the loaded trail. */
  loadOlder: () => Promise<void>
  /** The expanded row's entry id (the detail view), or null. */
  expandedId: Accessor<string | null>
  setExpandedId: Setter<string | null>
  /** The next panel's clear-confirm dialog open state (unused by the classic card). */
  confirmClear: Accessor<boolean>
  setConfirmClear: Setter<boolean>
  refresh: () => Promise<void>
  /**
   * The classic card's clear verb: confirm (native prompt), clear
   * server-side, then refetch — the refetch always runs (see the module
   * bug-fix note). Resolves false when gated off, declined, or failed.
   */
  clear: () => Promise<boolean>
  /** Arm the next panel's confirm dialog (gated on readOnly/busy). */
  requestClear: () => void
  /** The next panel's dialog-confirmed clear: same choreography as `clear`, minus the prompt. */
  confirmClearLog: () => Promise<boolean>
  /**
   * The filtered trail as a CSV file (issue #41) — the server-side export
   * honouring the active filters, falling back to the client-synthesized
   * CSV over a whole-trail fetch only when the device predates the export
   * route. Admin-only server-side (viewers are denied `/api/audit`
   * outright, so the skins hide the verb for them). Resolves false when
   * it failed, with the reason in `error`.
   */
  download: () => Promise<boolean>
}

export function createAuditLog(deps: AuditLogDeps = {}): AuditLog {
  const getAuditLogApi = deps.getAuditLog ?? api.getAuditLog
  const clearAuditLogApi = deps.clearAuditLog ?? api.clearAuditLog
  const exportAuditLogText = deps.exportAuditLogText ?? api.exportAuditLogText
  const confirmFn = deps.confirm ?? (() => window.confirm(t('audit.clearConfirm')))
  const limit = deps.limit ?? AUDIT_LOG_LIMIT
  const saveCsv = deps.saveCsv ?? ((text: string, fileName: string) => downloadCsv(text, fileName))
  const now = deps.now ?? (() => Date.now())

  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const [audit, setAudit] = createSignal<AuditLogResponse | null>(null)
  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal('')
  const [confirmClear, setConfirmClear] = createSignal(false)
  const [filters, setFiltersSignal] = createSignal<AuditFilters>({ ...DEFAULT_AUDIT_FILTERS })
  const [loadingMore, setLoadingMore] = createSignal(false)
  const [expandedId, setExpandedId] = createSignal<string | null>(null)

  // The one fetch: writes the trail and clears any stale error. Callers
  // own the busy flag and the error mapping (load vs clear failures read
  // differently), which is exactly why the post-clear refetch can ride
  // this directly instead of the busy-guarded refresh().
  async function fetchAudit() {
    setAudit(await getAuditLogApi(limit, auditFilterParams(filters())))
    setError('')
  }

  function setFilters(patch: Partial<AuditFilters>) {
    setFiltersSignal((prev) => ({ ...prev, ...patch }))
    setExpandedId(null)
    void refresh()
  }

  async function loadOlder() {
    const cursor = audit()?.nextBeforeId
    if (!cursor || loadingMore() || busy()) return
    setLoadingMore(true)
    try {
      const page = await getAuditLogApi(limit, { ...auditFilterParams(filters()), beforeId: cursor })
      setAudit((prev) => {
        if (!prev) return page
        const known = new Set(prev.entries.map((entry) => entry.id))
        return {
          entries: [...prev.entries, ...page.entries.filter((entry) => !known.has(entry.id))],
          total: page.total,
          nextBeforeId: page.nextBeforeId ?? null,
        }
      })
      setError('')
    } catch (e) {
      setError(e instanceof Error ? e.message : t('audit.loadFailed'))
    } finally {
      setLoadingMore(false)
    }
  }

  function refresh() {
    return runGuarded(
      {
        busy,
        setBusy,
        onError: (e: unknown) => setError(e instanceof Error ? e.message : t('audit.loadFailed')),
      },
      () => fetchAudit(),
    )
  }

  async function performClear(): Promise<boolean> {
    // runGuarded resolves void, so the boolean verdict rides a local the
    // action flips only on full success (clear + refetch); a refusal leaves
    // it false with the dialog untouched, exactly as the early return did.
    let ok = false
    await runGuarded(
      {
        busy,
        setBusy,
        readOnly,
        onError: (e: unknown) => {
          setError(e instanceof Error ? e.message : t('audit.clearFailed'))
          setConfirmClear(false)
        },
      },
      async () => {
        await clearAuditLogApi()
        // Internal fetch, not refresh(): busy is still up here, and
        // refresh() early-returns on busy (the classic card's bug).
        await fetchAudit()
        ok = true
        setConfirmClear(false)
      },
    )
    return ok
  }

  async function clear(): Promise<boolean> {
    if (readOnly() || busy()) return false
    if (!confirmFn()) return false
    return performClear()
  }

  function requestClear() {
    if (readOnly() || busy()) return
    setConfirmClear(true)
  }

  async function confirmClearLog(): Promise<boolean> {
    return performClear()
  }

  async function download(): Promise<boolean> {
    // runGuarded resolves void, so the verdict rides a local (as performClear's does).
    let saved = false
    await runGuarded(
      {
        busy,
        setBusy,
        onError: (e: unknown) => setError(e instanceof Error ? e.message : t('audit.downloadFailed')),
      },
      async () => {
        const params = auditFilterParams(filters())
        try {
          // The server-side export: the filtered trail, server-shaped.
          saveCsv(await exportAuditLogText('csv', params), auditCsvFileName(now()))
        } catch {
          // Older firmware predates the export route: the client-synthesized
          // CSV over a whole filtered fetch is the same trail, built here.
          // The explicit cap-sized limit overrides the list's default page.
          const whole = await getAuditLogApi(1000, params)
          saveCsv(auditCsv(whole.entries), auditCsvFileName(now()))
        }
        saved = true
      },
    )
    return saved
  }

  onMount(() => {
    void refresh()
  })

  return {
    audit,
    busy,
    error,
    filters,
    setFilters,
    hasMore: () => audit()?.nextBeforeId != null,
    loadingMore,
    loadOlder,
    expandedId,
    setExpandedId,
    confirmClear, setConfirmClear,
    refresh,
    clear,
    requestClear,
    confirmClearLog,
    download,
  }
}
