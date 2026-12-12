import { describe, expect, it } from 'vitest'
import { clientHost, clientLabel } from './clientAddress'

// The device reports documentation addresses here, as every fixture does.

describe('clientHost', () => {
  it('is the bare address the MJPEG roster carries — the HTTP server reports no port', () => {
    expect(clientHost('192.0.2.10')).toBe('192.0.2.10')
    expect(clientHost('198.51.100.25')).toBe('198.51.100.25')
  })

  it('drops a port where one rides along — the RTSP roster shape', () => {
    expect(clientHost('192.0.2.10:51234')).toBe('192.0.2.10')
  })

  it('keeps an IPv6 address whole, its colons included', () => {
    expect(clientHost('2001:db8::1')).toBe('2001:db8::1')
  })

  it('unbrackets a bracketed IPv6 address and drops its port', () => {
    expect(clientHost('[2001:db8::1]:51234')).toBe('2001:db8::1')
    expect(clientHost('[2001:db8::1]')).toBe('2001:db8::1')
    expect(clientHost('[fe80::1%wlan0]:51234')).toBe('fe80::1%wlan0')
  })
})

describe('clientLabel', () => {
  it('puts the address beside the client id', () => {
    expect(clientLabel('mjpeg_1', '192.0.2.10')).toBe('mjpeg_1 · 192.0.2.10')
  })

  it('leaves out a port where one rides along', () => {
    expect(clientLabel('mjpeg_1', '192.0.2.10:51234')).toBe('mjpeg_1 · 192.0.2.10')
  })

  it("is the id alone where the device reports no address — an older device's wire, or a viewer it has none for", () => {
    expect(clientLabel('mjpeg_1', undefined)).toBe('mjpeg_1')
    expect(clientLabel('mjpeg_1', '')).toBe('mjpeg_1')
  })
})
