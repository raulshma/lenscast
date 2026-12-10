// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it } from 'vitest'
import { cleanup, render, screen } from '@solidjs/testing-library'
import MultiCamPanel from './MultiCamPanel'

// Component smoke tests (jsdom), mirroring MultiCamCard.test.tsx: the next
// skin renders the same add form / empty state through the shared deck, and
// its tile <img> clears src on unmount like the classic card (issue #38 —
// the next panel had dropped the tileImg wiring entirely).
afterEach(() => cleanup())

beforeEach(() => {
  localStorage.clear()
})

describe('MultiCamPanel', () => {
  it('renders the add-camera form and empty camera list', () => {
    render(() => <MultiCamPanel />)
    expect(screen.getByText('Cameras')).toBeTruthy()
    expect(screen.getByText('0 cameras')).toBeTruthy()
    expect(screen.getByPlaceholderText('http://192.168.1.55:8080')).toBeTruthy()
    expect(screen.getByText('Add camera')).toBeTruthy()
  })

  it('disables the global actions while no camera is configured', () => {
    render(() => <MultiCamPanel />)
    const captureAll = screen.getByText('Capture all').closest('button') as HTMLButtonElement
    const liveAll = screen.getByText('Live all').closest('button') as HTMLButtonElement
    expect(captureAll.disabled).toBe(true)
    expect(liveAll.disabled).toBe(true)
  })

  it('clears the tile <img> src on unmount (issue #38 twin fix)', () => {
    localStorage.setItem('lenscast.multicam.cameras', JSON.stringify([
      { id: 'cam-1', name: 'Front door', baseUrl: 'http://192.168.1.55:8080', mode: 'live' },
    ]))
    const view = render(() => <MultiCamPanel />)
    const img = view.container.querySelector('img.multicam-tile-img') as HTMLImageElement
    expect(img).toBeTruthy()
    expect(img.getAttribute('src')).toContain('/stream')
    view.unmount()
    expect(img.getAttribute('src')).toBeNull()
  })
})
