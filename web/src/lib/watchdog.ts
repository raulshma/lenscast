import { formatTime } from './i18n'
import type { MessageKey } from '../i18n/en'

/**
 * The stream watchdog's display ladder, shared by the classic WatchdogCard
 * and the next WatchdogPanel: the wire-state → i18n-key map (with the IDLE
 * fallback every consumer used) and the "last recovery" timestamp format.
 * The per-skin presentation maps (classic CSS-variable colors / chip
 * tones, next badge tones / LED tones) stay in their skins — only the
 * state vocabulary and the timestamp rendering were twins.
 */

/** Wire watchdog state → i18n key for its display label. */
export const WATCHDOG_STATE_KEYS: Record<string, MessageKey> = {
  IDLE: 'watchdog.state.idle',
  MONITORING: 'watchdog.state.monitoring',
  RECOVERING: 'watchdog.state.recovering',
  FAILED: 'watchdog.state.failed',
  COOLDOWN: 'watchdog.state.cooldown',
}

/**
 * The i18n key for a watchdog wire state: an absent state (no status
 * snapshot yet) and any unknown future state both read as IDLE.
 */
export function watchdogStateKey(status: string | undefined | null): MessageKey {
  return WATCHDOG_STATE_KEYS[status ?? 'IDLE'] ?? WATCHDOG_STATE_KEYS.IDLE
}

/** A watchdog timestamp as HH:MM:SS in the viewer's locale; "—" when unset (0). */
export function formatWatchdogTimestamp(ts: number): string {
  if (!ts) return '—'
  return formatTime(ts, { hour: '2-digit', minute: '2-digit', second: '2-digit' })
}
