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
  setMediaFavorites: vi.fn(),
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
  apiMock.setMediaFavorites.mockResolvedValue({ success: true, favorited: [] })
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

describe('Gallery Escape and focus (issue #41)', () => {
  it('Escape closes the overlay when nothing above it is open', async () => {
    const onClose = vi.fn()
    render(() => <Gallery onClose={onClose} />)
    await screen.findByText('porch.jpg')
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('a search under way gets the box back when the lightbox closes', async () => {
    render(() => <Gallery onClose={() => {}} />)
    await screen.findByText('porch.jpg')
    const input = document.getElementById('gallery-search-input') as HTMLInputElement
    input.value = 'porch'
    fireEvent.input(input)

    const tile = document.querySelector('.gallery-item') as HTMLElement
    tile.focus()
    fireEvent.keyDown(tile, { key: 'Enter' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())

    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeNull())
    await waitFor(() => expect(document.activeElement).toBe(input))
  })

  it('an empty search box hands focus back to the tile, so G stays a toggle', async () => {
    render(() => <Gallery onClose={() => {}} />)
    await screen.findByText('porch.jpg')
    const input = document.getElementById('gallery-search-input') as HTMLInputElement
    expect(input.value).toBe('')

    const tile = document.querySelector('.gallery-item') as HTMLElement
    tile.focus()
    fireEvent.keyDown(tile, { key: 'Enter' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())

    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeNull())
    await waitFor(() => expect(document.activeElement).toBe(tile))
  })

  it('first Escape clears a non-empty search (even with zero matches) and keeps focus; second Escape closes', async () => {
    apiMock.getGallery.mockImplementation(async (_type?: string, _page = 0, _size = 50, q?: string) =>
      q
        ? { items: [], total: 0, page: 0, pageSize: 50, hasMore: false }
        : { items: [ITEM], total: 1, page: 0, pageSize: 50, hasMore: false },
    )
    const onClose = vi.fn()
    render(() => <Gallery onClose={onClose} />)
    await screen.findByText('porch.jpg')

    const input = document.getElementById('gallery-search-input') as HTMLInputElement
    input.focus()
    input.value = 'no-match'
    fireEvent.input(input)
    await screen.findByText(/no-match/)

    const first = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })
    document.dispatchEvent(first)
    expect(first.defaultPrevented).toBe(true)
    expect(onClose).not.toHaveBeenCalled()
    expect(input.value).toBe('')
    expect(document.activeElement).toBe(input)
    await screen.findByText('porch.jpg')

    fireEvent.keyDown(document, { key: 'Escape' })
    expect(onClose).toHaveBeenCalledTimes(1)
  })

  it('Escape with an open lightbox or higher overlay preserves the search query', async () => {
    let overlay = false
    const onClose = vi.fn()
    render(() => <Gallery onClose={onClose} overlayActive={() => overlay} />)
    await screen.findByText('porch.jpg')

    const input = document.getElementById('gallery-search-input') as HTMLInputElement
    input.value = 'porch'
    fireEvent.input(input)

    // Higher overlay (shortcuts help, shared viewer): Gallery leaves Escape to it.
    overlay = true
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(input.value).toBe('porch')
    expect(onClose).not.toHaveBeenCalled()
    overlay = false

    // Local lightbox: Escape closes only the photo and keeps the search query.
    const tile = document.querySelector('.gallery-item') as HTMLElement
    fireEvent.keyDown(tile, { key: 'Enter' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())
    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeNull())
    expect(input.value).toBe('porch')
    expect(onClose).not.toHaveBeenCalled()
  })
})
