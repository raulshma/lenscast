import { createEffect, createSignal } from 'solid-js'
import { getStatus } from '../api/client'
import { createVisiblePoll } from './visiblePoll'
import { illuminanceLuxValue, illuminanceUnavailable } from '../lib/illuminance'
import type { DeviceStatus } from '../types'

/**
 * How often the editor's live lux readout refetches /api/status while an
 * illuminance trigger/condition is on the draft. Faster than the device's
 * poll-demand pulse TTL (LightSensorPolicy.STATUS_PULSE_TTL_MS), so the very
 * act of configuring the threshold keeps the sensor sampled — the readout the
 * issue asked for: pick the threshold against the measured lux.
 */
export const LUX_READOUT_POLL_MS = 5_000

export interface LuxReadoutDeps {
  /** The status fetch; defaults to getStatus. Injectable for tests. */
  fetchStatus?: () => Promise<Pick<DeviceStatus, 'illuminanceLux' | 'lightSensorAvailable'>>
  intervalMs?: number
}

export interface LuxReadout {
  /** The sanitized measured lux, or null while waiting/unavailable (the editor's LuxReadout row). */
  value: () => number | null
  /** True only on a KNOWN sensor absence — silence waits instead (see lib/illuminance). */
  unavailable: () => boolean
}

/**
 * The rule editor's live ambient-light readout (issue #27): while [active]
 * (an illuminance trigger or condition is on the draft), poll /api/status so
 * the threshold is picked against the measured lux — the same readout the
 * overlay card shows, at the place the number is typed. Self-fetching (the
 * editor is mounted from self-fetching surfaces in both shells, neither of
 * which owns a status signal), and only while the dialog asks for it.
 *
 * The cadence rides createVisiblePoll: a fixed-rate interval whose ticks
 * skip while the tab is hidden (the poll the editor hand-rolled before had
 * no hidden-tab gate), plus an in-flight guard so a slow answer never
 * stacks reads the way the old settle-chained timeout serialized them.
 * Activation reads at once; deactivation resets to the waiting verdict
 * instead of holding the last lux.
 */
export function createLuxReadout(active: () => boolean, deps: LuxReadoutDeps = {}): LuxReadout {
  const fetchStatus = deps.fetchStatus ?? getStatus
  const intervalMs = deps.intervalMs ?? LUX_READOUT_POLL_MS
  const [liveLux, setLiveLux] = createSignal<number | null>(null)
  const [luxAvailable, setLuxAvailable] = createSignal<boolean | null>(null)
  let inFlight = false

  const refresh = async (): Promise<void> => {
    if (!active() || inFlight) return
    inFlight = true
    try {
      const status = await fetchStatus()
      if (!active()) return
      // The raw pair rides into the shared verdict — its sanitization is
      // the one place that decides "invalid" or "unknown" (folding an
      // older device's absent verdict field into a claimed "no sensor"
      // here was the readout's one lie; the verdict waits instead).
      setLiveLux(status.illuminanceLux)
      setLuxAvailable(status.lightSensorAvailable)
    } catch {
      if (!active()) return
      setLiveLux(null)
      setLuxAvailable(null)
    } finally {
      inFlight = false
    }
  }

  createVisiblePoll(refresh, intervalMs)

  createEffect(() => {
    if (!active()) {
      setLiveLux(null)
      setLuxAvailable(null)
      return
    }
    void refresh()
  })

  const value = () => illuminanceLuxValue({ illuminanceLux: liveLux(), lightSensorAvailable: luxAvailable() })
  const unavailable = () =>
    illuminanceUnavailable({ illuminanceLux: liveLux(), lightSensorAvailable: luxAvailable() })
  return { value, unavailable }
}
