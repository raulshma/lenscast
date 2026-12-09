import { describe, expect, it } from 'vitest'
import { clientLanes, previewViewerTotal } from './streamClientLanes'
import type { StreamClients } from '../types'

// Which lanes the roster shows, in order, and what an older firmware's
// absent lanes read as — the one place both clients surfaces take their
// badges from.

const full: StreamClients = {
  httpClients: ['a'],
  httpCount: 1,
  rtspCount: 2,
  maxHttp: 4,
  whepCount: 3,
  h264Count: 4,
  hlsCount: 5,
  rtmpCount: 6,
  whipCount: 7,
  srtCount: 8,
}

/** A pre-#38 firmware's payload: the additive lanes are absent entirely. */
const legacy: StreamClients = { httpClients: [], httpCount: 0, rtspCount: 0, maxHttp: 4 }

describe('clientLanes', () => {
  it('groups the preview lanes and the protocol lanes in wire order', () => {
    expect(clientLanes(full).preview.map((entry) => entry.label)).toEqual(['MJPEG', 'H264', 'HLS', 'WHEP'])
    expect(clientLanes(full).protocol.map((entry) => entry.label)).toEqual(['RTSP', 'WHIP', 'RTMP', 'SRT'])
  })

  it('carries each lane its own count', () => {
    expect(clientLanes(full).preview.map((entry) => entry.count)).toEqual([1, 4, 5, 3])
    expect(clientLanes(full).protocol.map((entry) => entry.count)).toEqual([2, 7, 6, 8])
  })

  it('marks an absent lane not present and reads it as zero', () => {
    const lanes = clientLanes(legacy)
    expect(lanes.preview.map((entry) => entry.present)).toEqual([true, false, false, false])
    expect(lanes.protocol.map((entry) => entry.present)).toEqual([true, false, false, false])
    expect(lanes.preview.every((entry) => entry.count === 0)).toBe(true)
  })

  it('keeps MJPEG and RTSP present even at zero, so the roster always names them', () => {
    expect(clientLanes(legacy).preview[0]).toEqual({ label: 'MJPEG', count: 0, present: true })
    expect(clientLanes(legacy).protocol[0]).toEqual({ label: 'RTSP', count: 0, present: true })
  })
})

describe('previewViewerTotal', () => {
  it('sums the preview lanes', () => {
    expect(previewViewerTotal(full)).toBe(1 + 4 + 5 + 3)
  })

  it('counts an absent lane as nothing', () => {
    expect(previewViewerTotal(legacy)).toBe(0)
  })
})
