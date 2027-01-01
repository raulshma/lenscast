import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest'
import { sessionLabel } from './sessionPresentation'
import { setLocale } from './i18n'

// The wording is pinned in one locale and one time zone: formatExpiry's own
// behaviour (locale, the year only when it differs) is pinned in format.test.

beforeAll(() => {
  process.env.TZ = 'UTC'
  setLocale('en')
  vi.spyOn(Date, 'now').mockReturnValue(Date.UTC(2026, 11, 1))
})

afterAll(() => { vi.restoreAllMocks() })

describe('sessionLabel', () => {
  it('names the session, then says when it runs out — the day and the minute, not the bare clock', () => {
    expect(sessionLabel({ tokenPrefix: '3f9a1c2e5b7d', expiresAtMs: Date.UTC(2026, 11, 13, 14, 5) })).toBe(
      'session 3f9a1c2e5b7d · expires Dec 13, 02:05 PM',
    )
  })

  it('a viewer session carries its role between the two', () => {
    expect(sessionLabel({ tokenPrefix: '7b4d8e019a6c', expiresAtMs: Date.UTC(2026, 11, 13, 14, 5), role: 'viewer' })).toBe(
      'session 7b4d8e019a6c · viewer · expires Dec 13, 02:05 PM',
    )
  })

  it('says where the session signed in from, where the device reports it', () => {
    expect(
      sessionLabel({ tokenPrefix: '3f9a1c2e5b7d', expiresAtMs: Date.UTC(2026, 11, 13, 14, 5), remoteIp: '192.0.2.10' }),
    ).toBe('session 3f9a1c2e5b7d · expires Dec 13, 02:05 PM · from 192.0.2.10')
  })

  it("an older device's wire, with no address, reads as before — no dangling separator", () => {
    expect(sessionLabel({ tokenPrefix: '3f9a1c2e5b7d', expiresAtMs: Date.UTC(2026, 11, 13, 14, 5), remoteIp: '' })).toBe(
      'session 3f9a1c2e5b7d · expires Dec 13, 02:05 PM',
    )
  })

  it('a session that runs out next year says which year', () => {
    expect(sessionLabel({ tokenPrefix: '3f9a1c2e5b7d', expiresAtMs: Date.UTC(2027, 0, 2, 9, 30) })).toBe(
      'session 3f9a1c2e5b7d · expires Jan 2, 2027, 09:30 AM',
    )
  })

  it('a session that never runs out says so in the expiry slot — no date, no dash', () => {
    // Signed in while its account's expiry was off (issue #41): the device
    // sends no expiry at all.
    expect(sessionLabel({ tokenPrefix: '7b4d8e019a6c', role: 'viewer', remoteIp: '198.51.100.25' })).toBe(
      'session 7b4d8e019a6c · viewer · no expiry · from 198.51.100.25',
    )
  })

  it('a roster from a device that still spells eight characters is shown as it came', () => {
    expect(sessionLabel({ tokenPrefix: 'e502f953', expiresAtMs: Date.UTC(2026, 11, 13, 14, 5) })).toBe(
      'session e502f953 · expires Dec 13, 02:05 PM',
    )
  })
})
