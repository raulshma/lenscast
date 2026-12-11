import { describe, expect, it } from 'vitest'
import { RTMP_STATUS_LABELS_EN, localizedRtmpHints, localizedRtmpLabels, rtmpStatusView, rtmpUrlField } from './rtmp'

// Tag-recording translator: each label/hint field must come from its exact key.
const tag = (key: string) => `<${key}>`

// The status→label/detail/variant ladder itself is pinned once, against
// `pushStatusView` in statusVariant.test.ts; here only RTMP's label set
// (and that rtmpStatusView delegates to the shared ladder with it) is pinned.
describe('rtmpStatusView', () => {
  it('carries the RTMP English label set', () => {
    expect(RTMP_STATUS_LABELS_EN).toEqual({
      idle: 'Idle',
      connecting: 'Connecting…',
      connected: 'Connected',
      error: 'Error',
      pushFailed: 'RTMP push failed',
    })
  })

  it('renders through the shared ladder with RTMP labels by default', () => {
    expect(rtmpStatusView({ status: 'connected', active: true })).toEqual({
      label: 'Connected', detail: '', variant: 'success',
    })
    expect(rtmpStatusView({ status: 'error', active: false, error: 'H.265 is not supported over RTMP' })).toEqual({
      label: 'Error', detail: 'H.265 is not supported over RTMP', variant: 'error',
    })
  })

  it('falls back to the RTMP generic message when the error reason is blank', () => {
    expect(rtmpStatusView({ status: 'error', active: false, error: null }).detail).toBe('RTMP push failed')
    expect(rtmpStatusView({ status: 'error', active: false, error: '   ' }).detail).toBe('RTMP push failed')
  })

  it('reads any error as plain Error regardless of active', () => {
    expect(rtmpStatusView({ status: 'error', active: true, error: 'retrying' })).toEqual({
      label: 'Error', detail: 'retrying', variant: 'error',
    })
  })

  it('localizedRtmpLabels maps every field to its i18n key', () => {
    expect(localizedRtmpLabels(tag)).toEqual({
      idle: '<status.idle>',
      connecting: '<status.connecting>',
      connected: '<status.connected>',
      error: '<status.error>',
      pushFailed: '<rtmp.pushFailed>',
    })
  })
})

describe('rtmpUrlField', () => {
  it('accepts rtmp:// and rtmps:// targets with a host', () => {
    for (const value of [
      'rtmp://ingest.example.com/live/key',
      'rtmps://ingest.example.com:1935/live/key',
      'rtmp://192.168.1.10:1935/live',
      'rtmp://user:pass@ingest.example.com/live/key',
      '  rtmp://ingest.example.com/live  ',
    ]) {
      const view = rtmpUrlField(value)
      expect(view.valid).toBe(true)
      expect(view.invalid).toBe(false)
    }
  })

  it('keeps Start disabled on a blank field without flagging it as an error', () => {
    const view = rtmpUrlField('   ')
    expect(view.valid).toBe(false)
    expect(view.invalid).toBe(false)
    expect(view.hint).toContain('rtmp://')
  })

  it('flags schemes the server would refuse', () => {
    for (const value of [
      'https://ingest.example.com/live',
      'rtsp://ingest.example.com/live',
      'ingest.example.com/live/key',
      'RTMP //missing-colon',
    ]) {
      const view = rtmpUrlField(value)
      expect(view.valid).toBe(false)
      expect(view.invalid).toBe(true)
      expect(view.hint).toContain('rtmp://')
    }
  })

  it('flags a scheme with no host (rtmp:///path)', () => {
    const view = rtmpUrlField('rtmp:///live/stream-key')
    expect(view.valid).toBe(false)
    expect(view.invalid).toBe(true)
    expect(view.hint).toContain('host')
  })

  it('localizedRtmpHints maps every field to its i18n key', () => {
    expect(localizedRtmpHints(tag)).toEqual({
      empty: '<rtmp.hintEmpty>',
      scheme: '<rtmp.hintScheme>',
      host: '<rtmp.hintHost>',
      ok: '<rtmp.hintOk>',
    })
  })
})
