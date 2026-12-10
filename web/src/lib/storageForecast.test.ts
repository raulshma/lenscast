import { describe, expect, it } from 'vitest'
import { API_DEFAULTS } from '../api/defaults'
import { MIN_HISTORY_DAYS, clampIntText, clampQuotaMb, clampRetentionDays, forecastStorage } from './storageForecast'

const GB = 1024 ** 3
const DAY = 86_400_000
// Two weeks of history ending "now".
const NEWEST = Date.parse('2026-09-09T12:00:00Z')
const OLDEST = NEWEST - 14 * DAY

function input(overrides: Partial<Parameters<typeof forecastStorage>[0]> = {}) {
  return {
    oldestCaptureMs: OLDEST,
    newestCaptureMs: NEWEST,
    usedBytes: 2 * GB,
    quotaBytes: 10 * GB,
    ...overrides,
  }
}

describe('clampRetentionDays / clampQuotaMb (the twins shared input guard)', () => {
  it('parses and passes through in-range integers', () => {
    expect(clampRetentionDays('30')).toBe(30)
    expect(clampRetentionDays('0')).toBe(0)
    expect(clampQuotaMb('2048')).toBe(2048)
  })

  it('clamps free-typed values to the API_DEFAULTS bounds', () => {
    expect(clampRetentionDays('-5')).toBe(API_DEFAULTS.retentionMinDays)
    expect(clampRetentionDays('9999')).toBe(API_DEFAULTS.retentionMaxDays)
    expect(clampQuotaMb('1')).toBe(API_DEFAULTS.storageQuotaMinMb)
    expect(clampQuotaMb('999999')).toBe(API_DEFAULTS.storageQuotaMaxMb)
  })

  it('returns null for non-numeric text so the caller skips the save', () => {
    expect(clampRetentionDays('')).toBeNull()
    expect(clampRetentionDays('abc')).toBeNull()
    expect(clampQuotaMb('')).toBeNull()
    expect(clampQuotaMb('--')).toBeNull()
  })

  it('parses like the twins did (parseInt: leading integer of "12x" is 12)', () => {
    expect(clampRetentionDays('12x')).toBe(12)
    expect(clampQuotaMb('512.9')).toBe(512)
  })
})

describe('clampIntText (the one ladder behind the retention/quota/MQTT clamps)', () => {
  const PORT_MIN = API_DEFAULTS.mqttBrokerPortMin
  const PORT_MAX = API_DEFAULTS.mqttBrokerPortMax

  it('passes in-range integers through and clamps free-typed overflow', () => {
    expect(clampIntText('1883', PORT_MIN, PORT_MAX)).toBe(1883)
    expect(clampIntText('99999', PORT_MIN, PORT_MAX)).toBe(PORT_MAX)
    expect(clampIntText('0', PORT_MIN, PORT_MAX)).toBe(PORT_MIN)
    expect(clampIntText('-5', 0, 365)).toBe(0)
  })

  it('returns null for non-numeric/empty text so the caller skips the save', () => {
    expect(clampIntText('', PORT_MIN, PORT_MAX)).toBeNull()
    expect(clampIntText('abc', PORT_MIN, PORT_MAX)).toBeNull()
    expect(clampIntText('--', PORT_MIN, PORT_MAX)).toBeNull()
  })

  it('keeps parseInt edge behaviour (float/trailing text truncates to the leading integer)', () => {
    expect(clampIntText('512.9', 100, 32768)).toBe(512)
    expect(clampIntText('12x', 0, 365)).toBe(12)
  })

  it('is the ladder clampRetentionDays/clampQuotaMb delegate to', () => {
    for (const raw of ['30', '-5', '9999', '', 'abc', '12x']) {
      expect(clampRetentionDays(raw)).toBe(clampIntText(raw, API_DEFAULTS.retentionMinDays, API_DEFAULTS.retentionMaxDays))
    }
    for (const raw of ['2048', '1', '999999', '', '--', '512.9']) {
      expect(clampQuotaMb(raw)).toBe(clampIntText(raw, API_DEFAULTS.storageQuotaMinMb, API_DEFAULTS.storageQuotaMaxMb))
    }
  })
})

describe('forecastStorage', () => {
  it('projects remaining quota over the average daily growth', () => {
    // 2 GB over 14 days ≈ 146.6 MB/day; 8 GB left ≈ 56 days.
    const forecast = forecastStorage(input())
    expect(forecast).not.toBeNull()
    expect(forecast!.daysSpanned).toBeCloseTo(14)
    expect(forecast!.bytesPerDay).toBeCloseTo((2 * GB) / 14)
    expect(forecast!.daysRemaining).toBe(56)
  })

  it('reports 0 days once the quota is met or exceeded', () => {
    expect(forecastStorage(input({ usedBytes: 10 * GB }))!.daysRemaining).toBe(0)
    expect(forecastStorage(input({ usedBytes: 11 * GB }))!.daysRemaining).toBe(0)
  })

  it('hides the estimate for under two days of history', () => {
    expect(forecastStorage(input({ oldestCaptureMs: NEWEST - 1 * DAY }))).toBeNull()
    expect(forecastStorage(input({ oldestCaptureMs: NEWEST - (MIN_HISTORY_DAYS - 0.001) * DAY }))).toBeNull()
    // Exactly the minimum is enough.
    expect(forecastStorage(input({ oldestCaptureMs: NEWEST - 2 * DAY }))).not.toBeNull()
  })

  it('hides the estimate when nothing is used or the quota is unusable', () => {
    expect(forecastStorage(input({ usedBytes: 0 }))).toBeNull()
    expect(forecastStorage(input({ quotaBytes: 0 }))).toBeNull()
    expect(forecastStorage(input({ quotaBytes: -1 }))).toBeNull()
  })

  it('hides the estimate when capture edges are missing or inverted', () => {
    expect(forecastStorage(input({ oldestCaptureMs: null }))).toBeNull()
    expect(forecastStorage(input({ newestCaptureMs: null }))).toBeNull()
    expect(forecastStorage(input({ oldestCaptureMs: NEWEST, newestCaptureMs: OLDEST }))).toBeNull()
    expect(forecastStorage(input({ oldestCaptureMs: NEWEST, newestCaptureMs: NEWEST }))).toBeNull()
  })

  it('rounds to whole days', () => {
    // 1 GB over 4 days → 256 MB/day; 1 GB left → exactly 4 days.
    expect(forecastStorage(input({
      oldestCaptureMs: NEWEST - 4 * DAY,
      usedBytes: 1 * GB,
      quotaBytes: 2 * GB,
    }))!.daysRemaining).toBe(4)
    // 1 GB over 3 days → ~341 MB/day; 1 GB left → 2.93 days → 3.
    expect(forecastStorage(input({
      oldestCaptureMs: NEWEST - 3 * DAY,
      usedBytes: 1 * GB,
      quotaBytes: 2 * GB,
    }))!.daysRemaining).toBe(3)
  })
})
