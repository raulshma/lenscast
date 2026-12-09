// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import ClientsCard from './ClientsCard'
import { listStreamClients } from '../api/client'

vi.mock('../api/client', () => ({
  listStreamClients: vi.fn(),
  kickStreamClient: vi.fn(),
}))

const mockedList = vi.mocked(listStreamClients)

beforeEach(() => {
  mockedList.mockReset()
})

afterEach(() => cleanup())

describe('ClientsCard lane counts (issue #38)', () => {
  it('renders every lane count when the firmware reports them', async () => {
    mockedList.mockResolvedValue({
      httpClients: ['mjpeg_1'],
      httpCount: 1,
      rtspCount: 2,
      maxHttp: 8,
      rtspClients: [],
      whepCount: 2,
      h264Count: 1,
      hlsCount: 3,
      rtmpCount: 1,
      whipCount: 0,
      srtCount: 0,
    })
    const view = render(() => <ClientsCard />)
    await vi.waitFor(() => {
      const text = view.container.textContent ?? ''
      expect(text).toContain('MJPEG')
      expect(text).toContain('H264')
      expect(text).toContain('HLS')
      expect(text).toContain('WHEP')
      expect(text).toContain('RTSP')
      expect(text).toContain('WHIP')
      expect(text).toContain('RTMP')
      expect(text).toContain('SRT')
    })
  })

  it('withholds absent lanes on older firmware instead of printing undefined', async () => {
    mockedList.mockResolvedValue({
      httpClients: [],
      httpCount: 0,
      rtspCount: 0,
      maxHttp: 8,
      rtspClients: [],
    })
    const view = render(() => <ClientsCard />)
    await vi.waitFor(() => {
      expect(view.container.textContent ?? '').toContain('MJPEG')
    })
    const text = view.container.textContent ?? ''
    expect(text).not.toContain('WHEP')
    expect(text).not.toContain('H264')
    expect(text).not.toContain('undefined')
  })
})
