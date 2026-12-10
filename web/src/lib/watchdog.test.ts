import { describe, expect, it } from 'vitest'
import { WATCHDOG_STATE_KEYS, formatWatchdogTimestamp, watchdogStateKey } from './watchdog'
import { formatTime } from './i18n'

describe('watchdogStateKey', () => {
  it('maps every wire state onto its i18n key', () => {
    expect(watchdogStateKey('IDLE')).toBe('watchdog.state.idle')
    expect(watchdogStateKey('MONITORING')).toBe('watchdog.state.monitoring')
    expect(watchdogStateKey('RECOVERING')).toBe('watchdog.state.recovering')
    expect(watchdogStateKey('FAILED')).toBe('watchdog.state.failed')
    expect(watchdogStateKey('COOLDOWN')).toBe('watchdog.state.cooldown')
    // The key map itself is the twins shared vocabulary.
    expect(Object.keys(WATCHDOG_STATE_KEYS).sort()).toEqual(['COOLDOWN', 'FAILED', 'IDLE', 'MONITORING', 'RECOVERING'])
  })

  it('falls back to IDLE for absent and unknown states (both twins did)', () => {
    expect(watchdogStateKey(undefined)).toBe('watchdog.state.idle')
    expect(watchdogStateKey(null)).toBe('watchdog.state.idle')
    expect(watchdogStateKey('SOME_FUTURE_STATE')).toBe('watchdog.state.idle')
    expect(watchdogStateKey('')).toBe('watchdog.state.idle')
  })
})

describe('formatWatchdogTimestamp', () => {
  it('renders an em dash for an unset (0) timestamp', () => {
    expect(formatWatchdogTimestamp(0)).toBe('—')
  })

  it('renders HH:MM:SS in the viewer locale for a real timestamp', () => {
    const ts = Date.parse('2026-09-09T12:34:56Z')
    expect(formatWatchdogTimestamp(ts)).toBe(
      formatTime(ts, { hour: '2-digit', minute: '2-digit', second: '2-digit' }),
    )
    expect(formatWatchdogTimestamp(ts)).not.toBe('—')
  })
})
