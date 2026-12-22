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
      // Count+label pairs, not bare labels: 'HTTP' alone is satisfied by
      // the slots line/title even if the HTTP lane badge never renders.
      expect(text).toContain('1HTTP')
      expect(text).toContain('2RTSP')
      expect(text).toContain('HTTP viewers: 1')
      expect(text).not.toContain('/ 8')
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
      expect(view.container.textContent ?? '').toContain('HTTP')
    })
    const text = view.container.textContent ?? ''
    expect(text).not.toContain('WHEP')
    expect(text).not.toContain('H264')
    expect(text).not.toContain('undefined')
  })
})

describe('ClientsCard — the host beside each viewer (issue #41)', () => {
  const roster = (httpClientAddresses?: Record<string, string>) => ({
    httpClients: ['mjpeg_1', 'mjpeg_2'],
    httpClientAddresses,
    httpCount: 2,
    rtspCount: 0,
    maxHttp: 8,
    rtspClients: [],
  })

  it('lists each viewer with the address it connected from', async () => {
    mockedList.mockResolvedValue(roster({ mjpeg_1: '192.0.2.10', mjpeg_2: '198.51.100.25' }))
    const view = render(() => <ClientsCard />)
    await vi.waitFor(() => {
      expect(view.container.textContent ?? '').toContain('mjpeg_1 · 192.0.2.10')
    })
    expect(view.container.textContent ?? '').toContain('mjpeg_2 · 198.51.100.25')
  })

  it('a viewer the device has no address for is listed by its id alone', async () => {
    mockedList.mockResolvedValue(roster({ mjpeg_1: '192.0.2.10' }))
    const view = render(() => <ClientsCard />)
    await vi.waitFor(() => {
      expect(view.container.textContent ?? '').toContain('mjpeg_1 · 192.0.2.10')
    })
    const text = view.container.textContent ?? ''
    expect(text).toContain('mjpeg_2')
    expect(text).not.toContain('mjpeg_2 ·')
  })

  it("an older device's wire, with no addresses, lists the ids as before", async () => {
    mockedList.mockResolvedValue(roster())
    const view = render(() => <ClientsCard />)
    await vi.waitFor(() => {
      expect(view.container.textContent ?? '').toContain('mjpeg_2')
    })
    expect(view.container.textContent ?? '').not.toContain(' · ')
  })
})
