import { createSignal, onCleanup, onMount, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import type { DetectionStats } from '../types'
import { t } from '../lib/i18n'
import { runGuarded } from '../lib/runGuarded'

/**
 * The detection statistics' behavior, one factory consumed by two thin
 * skins: the classic `components/DetectionStatsCard.tsx` and the next kit
 * panel `components/next/views/detection/StatsPanel.tsx` (the createAuditLog
 * precedent: the factory owns the fetch/reset choreography; the skins keep
 * only markup — including their distinct confirm presentations).
 *
 * The numbers are the device's lifetime counts, kept since their last reset
 * by a store of their own. They are not derived from the event feed on
 * screen, so the log's retention and size cap do not reach them — which is
 * why resetting is its own verb (DELETE /api/detection/stats) that leaves
 * the log alone. The card polls on a visibility-gated minute so the counts
 * stay beside the live journal instead of freezing at mount.
 *
 * Confirm presentation stays skin-level: the classic `reset()` verb asks
 * through the injectable `confirm` seam (production default:
 * `window.confirm` with the localized prompt), while the next panel drives
 * `requestReset()` → `confirmResetStats()` off its ConfirmDialog. Both verbs
 * funnel into the one `performReset` below, which closes the dialog state
 * on success and failure alike.
 */

export interface DetectionStatsDeps {
  /** True for a viewer-role session: the reset verbs gate off; the read stays open. */
  readOnly?: Accessor<boolean>
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  getDetectionStats?: typeof api.getDetectionStats
  resetDetectionStats?: typeof api.resetDetectionStats
  /**
   * The classic card's native confirm prompt. Production default is
   * `window.confirm(t('stats.resetConfirm'))`; tests inject a fake, and
   * the next panel never reaches it (it confirms via its dialog).
   */
  confirm?: () => boolean
}

export interface DetectionStatsState {
  /** The device's statistics; null until the first fetch lands, and for good when it failed. */
  stats: Accessor<DetectionStats | null>
  busy: Accessor<boolean>
  /** Why the last load or reset failed; '' while the latest one succeeded. */
  error: Accessor<string>
  /** The next panel's reset-confirm dialog open state (unused by the classic card). */
  confirmReset: Accessor<boolean>
  setConfirmReset: Setter<boolean>
  refresh: () => Promise<void>
  /**
   * The classic card's reset verb: confirm (native prompt), reset
   * server-side, then refetch. Resolves false when gated off, declined, or
   * failed.
   */
  reset: () => Promise<boolean>
  /** Arm the next panel's confirm dialog (gated on readOnly/busy). */
  requestReset: () => void
  /** The next panel's dialog-confirmed reset: same choreography as `reset`, minus the prompt. */
  confirmResetStats: () => Promise<boolean>
}

const STATS_POLL_INTERVAL_MS = 60_000

export function createDetectionStats(deps: DetectionStatsDeps = {}): DetectionStatsState {
  const getStats = deps.getDetectionStats ?? api.getDetectionStats
  const resetStats = deps.resetDetectionStats ?? api.resetDetectionStats
  const confirmFn = deps.confirm ?? (() => window.confirm(t('stats.resetConfirm')))
  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const [stats, setStats] = createSignal<DetectionStats | null>(null)
  const [busy, setBusy] = createSignal(false)
  const [error, setError] = createSignal('')
  const [confirmReset, setConfirmReset] = createSignal(false)

  // The one fetch: writes the counts and clears any stale error. Callers own
  // the busy flag and the error mapping (load vs reset failures read
  // differently), which is why the post-reset refetch rides this directly
  // instead of the busy-guarded refresh().
  async function fetchStats() {
    setStats(await getStats())
    setError('')
  }

  function refresh() {
    return runGuarded(
      {
        busy,
        setBusy,
        onError: (e: unknown) => setError(e instanceof Error ? e.message : t('stats.loadFailed')),
      },
      () => fetchStats(),
    )
  }

  async function performReset(): Promise<boolean> {
    // runGuarded resolves void, so the boolean verdict rides a local the
    // action flips only on full success (reset + refetch).
    let ok = false
    await runGuarded(
      {
        busy,
        setBusy,
        readOnly,
        onError: (e: unknown) => {
          setError(e instanceof Error ? e.message : t('stats.resetFailed'))
          setConfirmReset(false)
        },
      },
      async () => {
        await resetStats()
        // Internal fetch, not refresh(): busy is still up here.
        await fetchStats()
        ok = true
        setConfirmReset(false)
      },
    )
    return ok
  }

  async function reset(): Promise<boolean> {
    if (readOnly() || busy()) return false
    if (!confirmFn()) return false
    return performReset()
  }

  function requestReset() {
    if (readOnly() || busy()) return
    setConfirmReset(true)
  }

  async function confirmResetStats(): Promise<boolean> {
    return performReset()
  }

  onMount(() => {
    void refresh()
    // Stay fresh beside the live journal (the MotionDiagnostics pattern):
    // a visibility-gated minute poll, keeping the last good reading on
    // failure instead of blanking the card.
    const timer = setInterval(() => {
      if (typeof document !== 'undefined' && document.hidden) return
      void refresh()
    }, STATS_POLL_INTERVAL_MS)
    onCleanup(() => clearInterval(timer))
  })

  return {
    stats,
    busy,
    error,
    confirmReset, setConfirmReset,
    refresh,
    reset,
    requestReset,
    confirmResetStats,
  }
}
