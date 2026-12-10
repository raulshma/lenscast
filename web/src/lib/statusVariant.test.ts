import { describe, it, expect } from 'vitest'
import { pushStatusView, statusTone, type PushStatusLabelSet } from './statusVariant'

describe('statusTone', () => {
  it('hides the chip in the resting state', () => {
    expect(statusTone('info')).toBeNull()
  })

  it('maps the active states to their tones', () => {
    expect(statusTone('success')).toBe('success')
    expect(statusTone('warning')).toBe('warning')
    expect(statusTone('error')).toBe('danger')
  })
})

describe('pushStatusView', () => {
  const labels: PushStatusLabelSet = {
    idle: 'Idle',
    connecting: 'Connecting…',
    connected: 'Connected',
    error: 'Error',
    pushFailed: 'Push failed',
  }

  it('maps each wire status onto its banner variant', () => {
    expect(pushStatusView({ status: 'idle', active: false }, labels)).toEqual({
      label: 'Idle', detail: '', variant: 'info',
    })
    expect(pushStatusView({ status: 'connecting', active: true }, labels)).toEqual({
      label: 'Connecting…', detail: '', variant: 'warning',
    })
    expect(pushStatusView({ status: 'connected', active: true }, labels)).toEqual({
      label: 'Connected', detail: '', variant: 'success',
    })
    expect(pushStatusView({ status: 'error', active: false, error: 'boom' }, labels)).toEqual({
      label: 'Error', detail: 'boom', variant: 'error',
    })
  })

  it('keeps connecting ahead of active — the handshake is still in flight', () => {
    expect(pushStatusView({ status: 'connecting', active: true }, labels).label).toBe('Connecting…')
  })

  it('treats a bare active flag as connected (older snapshots without the status field)', () => {
    expect(pushStatusView({ status: undefined, active: true }, labels)).toEqual({
      label: 'Connected', detail: '', variant: 'success',
    })
  })

  it('reads absent fields (pre-push firmware) as idle', () => {
    expect(pushStatusView({ status: undefined, active: undefined }, labels)).toEqual({
      label: 'Idle', detail: '', variant: 'info',
    })
  })

  it('falls back to the supplied pushFailed label when the error reason is blank', () => {
    expect(pushStatusView({ status: 'error', active: false, error: null }, labels).detail).toBe('Push failed')
    expect(pushStatusView({ status: 'error', active: false, error: '   ' }, labels).detail).toBe('Push failed')
    expect(pushStatusView({ status: 'error', active: false }, labels).detail).toBe('Push failed')
  })

  it('trims the error reason', () => {
    expect(pushStatusView({ status: 'error', active: false, error: '  boom  ' }, labels).detail).toBe('boom')
  })

  it('reads any error as plain Error regardless of active — no Reconnecting/Refused split', () => {
    // Deliberate divergence from Kotlin PushOutput.phase(): error while
    // active is Reconnecting and error while off is Refused there, but the
    // web ladder keeps its historical plain-Error mapping for both.
    expect(pushStatusView({ status: 'error', active: true, error: 'retrying' }, labels)).toEqual({
      label: 'Error', detail: 'retrying', variant: 'error',
    })
    expect(pushStatusView({ status: 'error', active: false, error: 'refused' }, labels)).toEqual({
      label: 'Error', detail: 'refused', variant: 'error',
    })
  })

  it('passes the caller-supplied (localized) labels through verbatim', () => {
    const localized: PushStatusLabelSet = {
      idle: 'I', connecting: 'C-ing', connected: 'C-ed', error: 'E', pushFailed: 'PF',
    }
    expect(pushStatusView({ status: 'connecting', active: false }, localized).label).toBe('C-ing')
    expect(pushStatusView({ status: 'connected', active: false }, localized).label).toBe('C-ed')
    expect(pushStatusView({ status: 'error', active: false, error: null }, localized)).toEqual({
      label: 'E', detail: 'PF', variant: 'error',
    })
  })
})
