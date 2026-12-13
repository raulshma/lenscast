// @vitest-environment jsdom
import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import type { DeviceStatus } from '../types'
import type { PlayerMode } from '../video/playerLadder'
import { pressEnter, pressSpace } from '../testing/keyboard'
import ConnectionQualityIndicator from './ConnectionQualityIndicator'

// The panel's rows for the WHEP lane (issue #25): libwebrtc encodes the
// WebRTC preview per viewer, so the lane has no configured target — the rows
// must never invent one — and its codec/geometry exist only once a viewer
// session reported them. Mounted directly: jsdom cannot run the WHEP rung,
// but the rows depend on nothing but the rung's name and the status block.
//
// The stream's name and its network verdict for every rung (issue #41):
// each rung reads its own lane's verdict, a lane without one shows the dash,
// and no row ever borrows another lane's.

afterEach(cleanup)

function openPanel(whepStream: NonNullable<DeviceStatus['whepStream']>) {
  const [status, setStatus] = createSignal<DeviceStatus | undefined>({ whepStream } as DeviceStatus)
  render(() => <ConnectionQualityIndicator status={status} previewMode={() => 'whep'} />)
  fireEvent.click(screen.getByText('24.0 fps · 1700 kbps'))
  return setStatus
}

// Native-button keyboard activation goes through the shared
// testing/keyboard helpers (the jsdom click-synthesis caveat lives there).

/** The value cell beside a row label, or null when the panel has no such row. */
function rowValue(label: string): string | null {
  const cell = [...document.querySelectorAll('.cq-detail-panel span')].find((el) => el.textContent === label)
  return cell?.nextElementSibling?.textContent ?? null
}

describe('ConnectionQualityIndicator — the WHEP lane', () => {
  it('renders bitrate, fps, codec and resolution, and never a Target row', () => {
    openPanel({ measuredBitrateKbps: 1700, fps: 24, codec: 'vp8', width: 600, height: 800 })
    expect(rowValue('Bitrate')).toBe('1700 kbps')
    expect(rowValue('FPS')).toBe('24.0')
    expect(rowValue('Codec')).toBe('vp8')
    expect(rowValue('Resolution')).toBe('600×800')
    expect(rowValue('Target')).toBeNull()
  })

  it('shows codec and resolution only once the viewer session reported them', () => {
    openPanel({ measuredBitrateKbps: 1700, fps: 24 })
    expect(rowValue('Bitrate')).toBe('1700 kbps')
    expect(rowValue('FPS')).toBe('24.0')
    expect(rowValue('Codec')).toBeNull()
    expect(rowValue('Resolution')).toBeNull()
    expect(rowValue('Target')).toBeNull()
  })
})

describe('ConnectionQualityIndicator — the badge is a real button', () => {
  const badge = () => document.querySelector('.cq-badge') as HTMLButtonElement
  const detailPanel = () => document.querySelector('.cq-detail-panel')

  function mountBadge() {
    const [status] = createSignal<DeviceStatus | undefined>(
      { whepStream: { measuredBitrateKbps: 1700, fps: 24 } } as DeviceStatus,
    )
    render(() => <ConnectionQualityIndicator status={status} previewMode={() => 'whep'} />)
  }

  it('is a BUTTON carrying aria-expanded, collapsed at rest', () => {
    mountBadge()
    expect(badge().tagName).toBe('BUTTON')
    expect(badge().type).toBe('button')
    expect(badge().tabIndex).toBe(0)
    expect(badge().classList.contains('cq-badge')).toBe(true)
    expect(badge().getAttribute('aria-expanded')).toBe('false')
    expect(detailPanel()).toBeNull()
  })

  it('click flips aria-expanded and shows/hides the detail panel (pointer unchanged)', () => {
    mountBadge()
    fireEvent.click(badge())
    expect(badge().getAttribute('aria-expanded')).toBe('true')
    expect(detailPanel()).not.toBeNull()
    fireEvent.click(badge())
    expect(badge().getAttribute('aria-expanded')).toBe('false')
    expect(detailPanel()).toBeNull()
  })

  it('Enter toggles the detail panel, Space toggles it back', () => {
    mountBadge()
    pressEnter(badge())
    expect(badge().getAttribute('aria-expanded')).toBe('true')
    expect(detailPanel()).not.toBeNull()
    expect(rowValue('Bitrate')).toBe('1700 kbps')

    pressSpace(badge())
    expect(badge().getAttribute('aria-expanded')).toBe('false')
    expect(detailPanel()).toBeNull()
  })
})

describe('ConnectionQualityIndicator — the stream and its network verdict for every rung (issue #41)', () => {
  const WHEP: DeviceStatus['whepStream'] = { measuredBitrateKbps: 1700, fps: 24 }
  const ENCODED: DeviceStatus['encodedStream'] = {
    measuredBitrateKbps: 1890,
    fps: 23.5,
    targetBitrateKbps: 2000,
    codec: 'h264',
    width: 1280,
    height: 720,
  }
  const MJPEG: DeviceStatus['connectionQuality'] = {
    qualityLevel: 'FAIR',
    estimatedBandwidthKbps: 4200,
    avgThroughputKbps: 3900,
    minThroughputKbps: 3500,
    worstLatencyMs: 120,
    avgFrameSizeBytes: 45000,
    totalBytesSent: 104857600,
    activeClients: 2,
    framesPerSecond: 23.5,
    clientDetails: {},
  }
  const badgeText = () => document.querySelector('.cq-badge')?.textContent ?? ''

  /** Mounts the indicator on [mode] over [status] and opens its panel. */
  function mountPanel(mode: PlayerMode | undefined, status: Partial<DeviceStatus>) {
    const [signal] = createSignal<DeviceStatus | undefined>(status as DeviceStatus)
    render(() => (
      <ConnectionQualityIndicator status={signal} previewMode={mode === undefined ? undefined : () => mode} />
    ))
    fireEvent.click(document.querySelector('.cq-badge') as HTMLElement)
  }

  it('names the selected stream at the top of the Preview section, for each rung', () => {
    const lanes: [PlayerMode, Partial<DeviceStatus>][] = [
      ['whep', { whepStream: WHEP }],
      ['h264', { encodedStream: ENCODED }],
      ['mjpeg', { connectionQuality: MJPEG }],
      ['hls', { encodedStream: ENCODED }],
    ]
    for (const [mode, status] of lanes) {
      cleanup()
      mountPanel(mode, status)
      expect(rowValue('Stream'), mode).toBe(mode.toUpperCase())
    }
  })

  it('keeps naming the stream while its lane has nothing measured yet — with the verdict as a dash', () => {
    // The encoded block is what lets the panel open (and feeds its own
    // section); the WHEP lane itself has not reported, so none of its rows exist.
    mountPanel('whep', { encodedStream: ENCODED })
    expect(rowValue('Stream')).toBe('WHEP')
    expect(rowValue('Quality')).toBe('—')
    expect(document.querySelector('.cq-detail-panel')?.textContent).not.toContain('1700 kbps')
    expect(rowValue('FPS')).toBe('23.5')
  })

  it('a host with no rung to name shows no Stream row', () => {
    mountPanel(undefined, { encodedStream: ENCODED })
    expect(rowValue('Stream')).toBeNull()
    expect(rowValue('Bitrate')).toBe('1890 kbps')
  })

  it('the WHEP lane carries its own verdict on the badge and in the panel', () => {
    mountPanel('whep', { whepStream: { ...WHEP, qualityLevel: 'POOR' } })
    expect(badgeText()).toContain('POOR')
    expect(rowValue('Quality')).toBe('POOR')
  })

  it('name and numbers only until the device reports a verdict — never a borrowed or default level', () => {
    mountPanel('whep', { whepStream: WHEP, encodedStream: { ...ENCODED, qualityLevel: 'GOOD' } })
    expect(badgeText()).toBe('WHEP24.0 fps · 1700 kbps')
    expect(badgeText()).not.toContain('GOOD')
    expect(rowValue('Quality')).toBe('—')
  })

  it('H264 and HLS both show the encoded lane verdict (issue #41 follow-up)', () => {
    mountPanel('h264', { encodedStream: { ...ENCODED, qualityLevel: 'GOOD' } })
    expect(rowValue('Quality')).toBe('GOOD')
    expect(badgeText()).toContain('GOOD')

    cleanup()
    mountPanel('hls', { encodedStream: { ...ENCODED, qualityLevel: 'GOOD' } })
    expect(rowValue('Quality')).toBe('GOOD')
    expect(badgeText()).toContain('HLS')
    expect(badgeText()).toContain('GOOD')
  })

  it('the badge names the selected stream for each rung, verdict or not (issue #41 follow-up)', () => {
    const lanes: [PlayerMode, Partial<DeviceStatus>][] = [
      ['whep', { whepStream: WHEP }],
      ['h264', { encodedStream: ENCODED }],
      ['mjpeg', { connectionQuality: MJPEG }],
      ['hls', { encodedStream: ENCODED }],
    ]
    for (const [mode, status] of lanes) {
      cleanup()
      mountPanel(mode, status)
      expect(badgeText(), mode).toContain(mode.toUpperCase())
    }
  })

  it('a host with no rung to name shows the verdict on the badge but no stream name', () => {
    mountPanel(undefined, { encodedStream: { ...ENCODED, qualityLevel: 'GOOD' } })
    expect(badgeText()).toContain('GOOD')
    for (const name of ['MJPEG', 'WHEP', 'H264', 'HLS']) {
      expect(badgeText()).not.toContain(name)
    }
  })

  it('the MJPEG lane keeps its monitor verdict — once, at the top', () => {
    mountPanel('mjpeg', { connectionQuality: MJPEG })
    expect(rowValue('Quality')).toBe('FAIR')
    expect(rowValue('Stream')).toBe('MJPEG')
    expect([...document.querySelectorAll('.cq-detail-panel span')].filter((el) => el.textContent === 'Quality')).toHaveLength(1)
  })

  it('shows round-trip time and packet loss once a report measured them, and not before', () => {
    mountPanel('whep', { whepStream: { ...WHEP, roundTripTimeMs: 45.4, packetLossPercent: 0.52 } })
    expect(rowValue('RTT')).toBe('45 ms')
    expect(rowValue('Packet loss')).toBe('0.5 %')

    cleanup()
    mountPanel('whep', { whepStream: WHEP })
    expect(rowValue('RTT')).toBeNull()
    expect(rowValue('Packet loss')).toBeNull()
  })
})
