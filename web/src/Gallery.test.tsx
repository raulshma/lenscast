// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import type { GalleryItem } from './types'
import Gallery from './Gallery'

// Component smoke tests (jsdom): the classic gallery overlay renders its
// grid through the shared useGalleryPager factory (api mocked at the client
// seam, mirroring MediaView.test.tsx) — these pin the tile's div
// role=button keyboard parity with the next skin.
const apiMock = vi.hoisted(() => ({
  getGallery: vi.fn(),
  deleteMedia: vi.fn(),
  deleteMediaBatch: vi.fn(),
}))

vi.mock('./api/client', () => apiMock)

const ITEM: GalleryItem = {
  id: 'm-1',
  type: 'PHOTO',
  fileName: 'porch.jpg',
  timestamp: Date.now(),
  fileSizeBytes: 2048,
  durationMs: 0,
  favorite: false,
  thumbnailUrl: '/thumb/m-1',
  url: '/media/m-1',
  downloadUrl: '/download/m-1',
}

beforeEach(() => {
  apiMock.getGallery.mockResolvedValue({ items: [ITEM], total: 1, page: 0, pageSize: 50, hasMore: false })
  apiMock.deleteMedia.mockResolvedValue({ success: true })
  apiMock.deleteMediaBatch.mockResolvedValue({ success: true })
})

afterEach(() => {
  cleanup()
  vi.clearAllMocks()
})

const renderGallery = async () => {
  const utils = render(() => <Gallery onClose={() => {}} />)
  await screen.findByText('porch.jpg')
  return utils.container.querySelector('.gallery-item') as HTMLElement
}

describe('Gallery tile keyboard activation', () => {
  it('Enter on the tile opens the item in the local viewer', async () => {
    const tile = await renderGallery()
    fireEvent.keyDown(tile, { key: 'Enter' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())
  })

  it('Space on the tile opens the item and prevents the default scroll', async () => {
    const tile = await renderGallery()
    const ev = new KeyboardEvent('keydown', { key: ' ', bubbles: true, cancelable: true })
    tile.dispatchEvent(ev)
    expect(ev.defaultPrevented).toBe(true)
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())
  })

  // A keydown aimed at the inner delete <button> must not bubble-activate
  // the tile (in a browser it natively clicks the button instead), and
  // Space there keeps its native default (the guard runs before
  // preventDefault).
  it('Enter/Space on the inner delete button do not activate the tile', async () => {
    const tile = await renderGallery()
    const del = tile.querySelector('.gallery-action-btn-danger') as HTMLElement
    expect(del).toBeTruthy()
    fireEvent.keyDown(del, { key: 'Enter' })
    expect(document.querySelector('.gallery-viewer')).toBeNull()
    const ev = new KeyboardEvent('keydown', { key: ' ', bubbles: true, cancelable: true })
    del.dispatchEvent(ev)
    expect(ev.defaultPrevented).toBe(false)
    expect(document.querySelector('.gallery-viewer')).toBeNull()
  })
})
