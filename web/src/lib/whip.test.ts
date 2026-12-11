import { describe, expect, it } from 'vitest'
import { WHIP_STATUS_LABELS_EN, localizedWhipHints, localizedWhipLabels, whipStatusView, whipStunField } from './whip'

// Tag-recording translator: each label/hint field must come from its exact key.
const tag = (key: string) => `<${key}>`

const DEFAULT_STUN = 'stun.l.google.com:19302'

// The status→label/detail/variant ladder itself is pinned once, against
// `pushStatusView` in statusVariant.test.ts; here only WHIP's label set
// (and that whipStatusView delegates to the shared ladder with it) is pinned.
describe('whipStatusView', () => {
  it('carries the WHIP English label set', () => {
    expect(WHIP_STATUS_LABELS_EN).toEqual({
      idle: 'Idle',
      connecting: 'Connecting…',
      connected: 'Connected',
      error: 'Error',
      pushFailed: 'WHIP push failed',
    })
  })

  it('renders through the shared ladder with WHIP labels by default', () => {
    expect(whipStatusView({ status: 'connected', active: true })).toEqual({
      label: 'Connected', detail: '', variant: 'success',
    })
    expect(whipStatusView({ status: 'error', active: false, error: 'ICE gathering timed out' })).toEqual({
      label: 'Error', detail: 'ICE gathering timed out', variant: 'error',
    })
  })

  it('falls back to the WHIP generic message when the error reason is blank', () => {
    expect(whipStatusView({ status: 'error', active: false, error: null }).detail).toBe('WHIP push failed')
    expect(whipStatusView({ status: 'error', active: false, error: '   ' }).detail).toBe('WHIP push failed')
  })

  it('reads any error as plain Error regardless of active', () => {
    expect(whipStatusView({ status: 'error', active: true, error: 'retrying' })).toEqual({
      label: 'Error', detail: 'retrying', variant: 'error',
    })
  })

  it('localizedWhipLabels maps every field to its i18n key', () => {
    expect(localizedWhipLabels(tag)).toEqual({
      idle: '<status.idle>',
      connecting: '<status.connecting>',
      connected: '<status.connected>',
      error: '<status.error>',
      pushFailed: '<whip.pushFailed>',
    })
  })
})

describe('whipStunField', () => {
  it('shows the default server as the placeholder', () => {
    expect(whipStunField('', DEFAULT_STUN).placeholder).toBe(DEFAULT_STUN)
  })

  it('falls back to an example placeholder when the default is blank', () => {
    expect(whipStunField('', '').placeholder).toBe('stun.example.com:3478')
  })

  it('explains that empty means LAN-only host candidates', () => {
    const view = whipStunField('', DEFAULT_STUN)
    expect(view.invalid).toBe(false)
    expect(view.hint).toContain('host candidates only')
    expect(view.hint).toContain('set a STUN server')
  })

  it('accepts bare host[:port] values', () => {
    for (const value of ['stun.example.com', 'stun.example.com:3478', '192.168.1.10:3478', '  stun.example.com  ']) {
      expect(whipStunField(value, DEFAULT_STUN).invalid).toBe(false)
    }
  })

  it('flags scheme prefixes the server would reject', () => {
    for (const value of ['stun:stun.example.com', 'stuns:stun.example.com:3478', 'http://stun.example.com', 'https://stun.example.com:3478']) {
      const view = whipStunField(value, DEFAULT_STUN)
      expect(view.invalid).toBe(true)
      expect(view.hint).toContain('bare host[:port]')
    }
  })

  it('localizedWhipHints maps every field to its i18n key', () => {
    expect(localizedWhipHints(tag)).toEqual({
      invalid: '<whip.stunInvalid>',
      present: '<whip.stunSet>',
      empty: '<whip.stunEmpty>',
    })
  })
})
