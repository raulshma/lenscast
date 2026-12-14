import { describe, expect, it } from 'vitest'
import { bindModeOf, isCustomIpLiteral, seedForCustomBind, unbracketBindValue } from './bindAddress'

describe('bindModeOf', () => {
  it('opens the presets and wildcard spellings on their modes', () => {
    expect(bindModeOf('all')).toBe('all')
    expect(bindModeOf('')).toBe('all')
    expect(bindModeOf(undefined)).toBe('all')
    expect(bindModeOf('::')).toBe('all')
    expect(bindModeOf('0.0.0.0')).toBe('all')
    expect(bindModeOf('LOOPBACK')).toBe('loopback')
    expect(bindModeOf('100.64.0.5')).toBe('custom')
    expect(bindModeOf('[::1]')).toBe('custom')
  })
})

describe('isCustomIpLiteral', () => {
  it('accepts v4 and v6 literals, bracketed or not', () => {
    expect(isCustomIpLiteral('192.168.1.5')).toBe(true)
    expect(isCustomIpLiteral('100.64.0.5')).toBe(true)
    expect(isCustomIpLiteral('::1')).toBe(true)
    expect(isCustomIpLiteral('[fd7a:115c:a1e0::1]')).toBe(true)
  })

  it('rejects hostnames, zones, and malformed literals', () => {
    expect(isCustomIpLiteral('localhost')).toBe(false)
    expect(isCustomIpLiteral('phone.tailnet.ts.net')).toBe(false)
    expect(isCustomIpLiteral('fe80::1%wlan0')).toBe(false)
    expect(isCustomIpLiteral('256.0.0.1')).toBe(false)
    expect(isCustomIpLiteral('1.2.3')).toBe(false)
    expect(isCustomIpLiteral('::1::2')).toBe(false)
    expect(isCustomIpLiteral('')).toBe(false)
  })
})

describe('seedForCustomBind', () => {
  it('keeps the current literal, else seeds loopback', () => {
    expect(seedForCustomBind('100.64.0.5')).toBe('100.64.0.5')
    expect(seedForCustomBind('[::1]')).toBe('::1')
    expect(seedForCustomBind('all')).toBe('127.0.0.1')
    expect(seedForCustomBind(undefined)).toBe('127.0.0.1')
  })
})

describe('unbracketBindValue', () => {
  it('trims and strips one bracket pair', () => {
    expect(unbracketBindValue(' [::1] ')).toBe('::1')
    expect(unbracketBindValue('192.168.1.5')).toBe('192.168.1.5')
  })
})
