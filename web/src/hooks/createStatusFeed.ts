import { createMemo, createSignal, type Accessor } from 'solid-js'
import * as api from '../api/client'
import { sseLaneHealthy } from './sseHealth'
import { transportSwitchUrl } from '../lib/transportSwitch'
import type { DeviceStatus } from '../types'

/** Consecutive status-lane failures before the dashboard shows the connection-lost banner. */
const CONNECTION_LOST_FAILURES = 3
// The server announces an HTTP/HTTPS switch just before it restarts the
// listener, then rebinds within a couple hundred milliseconds. Waiting a
// little longer before navigating keeps the reload from landing on the closed
// port (the browser would show a connection error page with no JS to retry).
const TRANSPORT_SWITCH_DELAY_MS = 1_500

/**
 * The status lane extracted from useAppState: the status mirror, its failure
 * counter, the SSE push channel (`/api/events`) and the connection-lost
 * verdict.
 *
 * The composition root owns when the transport runs — it calls
 * startTransport() from the authenticated effect and registers
 * transportCleanup() as that effect's cleanup, exactly where the inline
 * EventSource setup/cleanup used to sit, so ownership and effect timing are
 * unchanged. A fresh startTransport() resets the freshness stamps, matching
 * the per-effect-run `let`s the inline code had.
 *
 * A 401 from fetchStatus is handed to `onUnauthorized`, which returns true
 * when it handled the failure (the composition root demotes to the login
 * screen); unhandled failures just count toward connectionLost.
 */
export interface StatusFeedDeps {
  /** Returns true when the error was an auth failure and the caller demoted the session. */
  onUnauthorized?: (e: any) => boolean
}

export interface StatusFeed {
  status: Accessor<DeviceStatus | null>
  statusFailures: Accessor<number>
  sseConnected: Accessor<boolean>
  connectionLost: Accessor<boolean>
  fetchStatus: () => Promise<void>
  /** Open the SSE channel (status + transport listeners) for one authenticated session. Pair with transportCleanup(). */
  startTransport: () => void
  /** Close the SSE channel and cancel any pending transport-switch navigation. */
  transportCleanup: () => void
  /**
   * The poll-lane gate's freshness verdict (sseLaneHealthy over the live
   * channel), publishing into sseConnected as a side effect — the backstop
   * for the half-open socket no event ever reports.
   */
  sseHealthChecker: () => boolean
  /** The status slice of the sign-out wipe: mirror null, failures 0, SSE disconnected. */
  resetForSignOut: () => void
}

export function createStatusFeed(deps: StatusFeedDeps = {}): StatusFeed {
  const [status, setStatus] = createSignal<DeviceStatus | null>(null)
  // The status lane fails when fetchStatus errors; the SSE lane reports its
  // own openness. connectionLost is only true once the poll lane has failed
  // several times in a row AND the SSE channel is not open — a single
  // success (or a reopened stream) clears it again.
  const [statusFailures, setStatusFailures] = createSignal(0)
  const [sseConnected, setSseConnected] = createSignal(false)
  const connectionLost = createMemo(() => statusFailures() >= CONNECTION_LOST_FAILURES && !sseConnected())

  async function fetchStatus() {
    try {
      const s = await api.getStatus()
      setStatus(s)
      setStatusFailures(0)
    } catch (e: any) {
      if (deps.onUnauthorized?.(e)) return
      setStatusFailures((n) => n + 1)
    }
  }

  // ── SSE transport ──
  let eventSource: EventSource | null = null
  let transportSwitchTimer: number | undefined
  let sseAliveAt = 0
  let lastSseEventAt = 0

  function transportCleanup() {
    eventSource?.close()
    eventSource = null
    if (transportSwitchTimer !== undefined) {
      window.clearTimeout(transportSwitchTimer)
      transportSwitchTimer = undefined
    }
  }

  function startTransport() {
    // A previous session's channel (its effect cleanup normally ran first)
    // must not survive into this one, and the freshness stamps restart with
    // the channel — the inline code's per-effect-run lets, preserved.
    transportCleanup()
    sseAliveAt = 0
    lastSseEventAt = 0
    try {
      eventSource = new EventSource('/api/events')
      eventSource.addEventListener('status', (ev) => {
        try {
          const parsed = JSON.parse((ev as MessageEvent).data)
          setStatus(parsed)
        } catch { }
      })
      // Feed the connection-lost banner: the stream counts as connected from
      // open until its next error (EventSource reconnects on its own) — and,
      // critically, only while events actually arrive. A half-open socket
      // (device yanked off the network without a TCP reset) keeps readyState
      // OPEN forever; without the freshness check the push lane would stay
      // "connected", the poll lane stay disarmed, and the dashboard sit on
      // stale telemetry behind a stale LIVE badge. The server pushes a
      // status event every second, so silence past SSE_STALE_MS means dead.
      eventSource.onopen = () => { lastSseEventAt = Date.now(); setSseConnected(true) }
      eventSource.onerror = () => setSseConnected(false)
      eventSource.addEventListener('status', () => { lastSseEventAt = Date.now() })
      // The TLS toggle restarts the listener under the other scheme. Follow
      // it: the page reloads onto the same host/port/path once the new
      // listener has had time to bind. A page already on the announced
      // scheme (the event raced its own reload) stays put.
      eventSource.addEventListener('transport', (ev) => {
        let scheme: unknown
        try {
          scheme = (JSON.parse((ev as MessageEvent).data) as { scheme?: unknown }).scheme
        } catch {
          return
        }
        const target = transportSwitchUrl(window.location.href, scheme)
        if (!target) return
        // A second notice supersedes the pending navigation (a rapid toggle
        // back and forth), so the tab follows the newest scheme instead of
        // landing on the one a stale timer captured.
        if (transportSwitchTimer !== undefined) window.clearTimeout(transportSwitchTimer)
        transportSwitchTimer = window.setTimeout(
          () => window.location.replace(target),
          TRANSPORT_SWITCH_DELAY_MS,
        )
      })
    } catch {
      eventSource = null
    }
  }

  // Track SSE liveness with a small grace: a closed stream re-arms the
  // lane, and so does an open-but-silent one. Evaluated whenever the
  // status lane's gate is consulted — every 3rd tick (~3 s) while the
  // verdict is dead (the lane fires and resets its counter), every tick
  // (~1 s) while healthy (the closed gate leaves the counter saturated,
  // so it is consulted each tick). The onopen/onerror writes make visible
  // transitions instant; this checker is the backstop for the half-open
  // socket no event ever reports (corrected within SSE_STALE_MS). It
  // publishes the verdict into sseConnected so the poll-lane gate and the
  // connection-lost banner can never disagree.
  function sseHealthChecker(): boolean {
    if (eventSource && eventSource.readyState === EventSource.OPEN) sseAliveAt = Date.now()
    const healthy = sseLaneHealthy(Date.now(), eventSource?.readyState === EventSource.OPEN, sseAliveAt, lastSseEventAt)
    setSseConnected(healthy)
    return healthy
  }

  function resetForSignOut() {
    setStatus(null)
    setStatusFailures(0)
    setSseConnected(false)
  }

  return {
    status, statusFailures, sseConnected, connectionLost, fetchStatus,
    startTransport, transportCleanup, sseHealthChecker, resetForSignOut,
  }
}
