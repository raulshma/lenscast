import { describe, it, expect } from 'vitest'
import { formatExpiry, formatFileSize, formatDuration, formatMoment } from './format'
import { formatDateTime, setLocale } from './i18n'

// The moment formatters are pinned under one clock and one locale: the
// instants are UTC and so is the zone (this file's process alone), so what
// they spell is what they mean.
process.env.TZ = 'UTC'
setLocale('en')

describe('formatFileSize', () => {
  it('returns empty for absent sizes', () => {
    expect(formatFileSize(0)).toBe('')
    expect(formatFileSize(-5)).toBe('')
  })

  it('keeps whole bytes undivided', () => {
    expect(formatFileSize(512)).toBe('512 B')
  })

  it('climbs the unit ladder at 1024 boundaries', () => {
    expect(formatFileSize(1024)).toBe('1.0 KB')
    expect(formatFileSize(1536)).toBe('1.5 KB')
    expect(formatFileSize(1024 * 1024)).toBe('1.0 MB')
    expect(formatFileSize(1024 * 1024 * 1024)).toBe('1.0 GB')
  })

  it('stops at GB instead of inventing a unit', () => {
    expect(formatFileSize(2 * 1024 * 1024 * 1024)).toBe('2.0 GB')
  })
})

describe('formatDuration', () => {
  it('pads seconds to two digits', () => {
    expect(formatDuration(0)).toBe('0:00')
    expect(formatDuration(5_000)).toBe('0:05')
  })

  it('carries minutes without padding them', () => {
    expect(formatDuration(90_000)).toBe('1:30')
    expect(formatDuration(3_600_000)).toBe('60:00')
  })

  it('floors partial seconds', () => {
    expect(formatDuration(1_999)).toBe('0:01')
  })
})

describe('formatMoment — a record that has to say exactly when', () => {
  const instant = Date.UTC(2026, 11, 13, 14, 5, 9)
  const hasClock = /\d{1,2}:\d{2}:\d{2}/

  it('carries the day and the clock down to the second', () => {
    const text = formatMoment(instant)
    expect(text).toMatch(/2026/)
    expect(text).toMatch(/Dec/)
    expect(text).toMatch(/13/)
    expect(text, text).toMatch(hasClock)
  })

  it('which the bare formatDateTime never did — that is the date alone', () => {
    // The audit rows called it with no options, and their time vanished.
    expect(formatDateTime(instant)).not.toMatch(hasClock)
  })

  it('follows the locale', () => {
    try {
      setLocale('de')
      const text = formatMoment(instant)
      expect(text).toMatch(/2026/)
      expect(text).toMatch(/Dez/)
      expect(text, text).toMatch(hasClock)
    } finally {
      setLocale('en')
    }
  })
})

describe('formatExpiry — when something runs out', () => {
  const now = Date.UTC(2026, 5, 1)
  const hasClock = /\d{1,2}:\d{2}/

  it('this year: the day and the minute, no year', () => {
    const text = formatExpiry(Date.UTC(2026, 11, 13, 14, 5), now)
    expect(text).toMatch(/Dec/)
    expect(text).toMatch(/13/)
    expect(text, text).toMatch(hasClock)
    expect(text).not.toMatch(/2026/)
  })

  it('another year: the year is said', () => {
    const text = formatExpiry(Date.UTC(2030, 0, 1, 9, 30), now)
    expect(text).toMatch(/2030/)
    expect(text).toMatch(/Jan/)
    expect(text, text).toMatch(/\d{1,2}:30/)
  })

  it('the year on the calendar, not a rolling twelve months', () => {
    // 1 Jan 2027 seen from 1 Jun 2026: a different year, though under a year off.
    expect(formatExpiry(Date.UTC(2027, 0, 1), now)).toMatch(/2027/)
    // 31 Dec 2026 seen from 1 Jun 2027: likewise.
    expect(formatExpiry(Date.UTC(2026, 11, 31), Date.UTC(2027, 5, 1))).toMatch(/2026/)
  })
})
