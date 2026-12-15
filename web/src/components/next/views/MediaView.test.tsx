// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import type { GalleryItem } from '../../../types'
import { en } from '../../../i18n/en'
import { closeMedia, viewerTarget } from '../../../lib/viewerStore'
import { hashRouter } from '../../../lib/router'
import { rememberGalleryOrigin, resetGalleryOriginForTests } from '../../../lib/galleryReturn'
import { MediaViewerOverlay } from '../../MediaViewer'
import type { NextState } from '../NextState'
import MediaView from './MediaView'

// Component smoke tests (jsdom): the next media view renders its grid
// through the shared useGalleryPager factory (api mocked at the client
// seam), and a viewer-role session gets no delete/select controls.
const apiMock = vi.hoisted(() => ({
  getGallery: vi.fn(),
  deleteMedia: vi.fn(),
  deleteMediaBatch: vi.fn(),
  setMediaFavorites: vi.fn(),
}))

vi.mock('../../../api/client', () => apiMock)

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

const stateAs = (viewer: boolean) => ({ isViewer: () => viewer }) as unknown as NextState

beforeEach(() => {
  closeMedia()
  apiMock.getGallery.mockResolvedValue({ items: [ITEM], total: 1, page: 0, pageSize: 50, hasMore: false })
  apiMock.deleteMedia.mockResolvedValue({ success: true })
  apiMock.deleteMediaBatch.mockResolvedValue({ success: true })
})

afterEach(() => {
  cleanup()
  closeMedia()
  vi.clearAllMocks()
})

describe('MediaView', () => {
  it('renders the fetched tile for an operator, with its delete control', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    expect(await screen.findByText('porch.jpg')).toBeTruthy()
    expect(screen.getByRole('button', { name: en['common.delete'] })).toBeTruthy()
    expect(screen.getByText(en['gallery.selectMultiple'])).toBeTruthy()
  })

  it('a viewer session browses but gets no delete or select controls', async () => {
    render(() => <MediaView state={stateAs(true)} />)
    expect(await screen.findByText('porch.jpg')).toBeTruthy()
    expect(screen.queryByRole('button', { name: en['common.delete'] })).toBeNull()
    expect(screen.queryByText(en['gallery.selectMultiple'])).toBeNull()
  })

  // div role=button keyboard parity with the classic tile: Enter/Space on
  // the focused tile press it (openItem -> the shared viewer store).
  it('Enter on the tile opens the item in the viewer', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')
    fireEvent.keyDown(document.querySelector('.nx-tile') as HTMLElement, { key: 'Enter' })
    expect(viewerTarget()?.id).toBe('m-1')
  })

  it('Space on the tile opens the item and prevents the default scroll', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')
    const ev = new KeyboardEvent('keydown', { key: ' ', bubbles: true, cancelable: true })
    ;(document.querySelector('.nx-tile') as HTMLElement).dispatchEvent(ev)
    expect(ev.defaultPrevented).toBe(true)
    expect(viewerTarget()?.id).toBe('m-1')
  })

  // A keydown aimed at the inner delete <button> must not bubble-activate
  // the tile (in a browser it natively clicks the button instead), and
  // Space there keeps its native default (the guard runs before
  // preventDefault).
  it('Enter/Space on the inner delete button do not activate the tile', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')
    const del = screen.getByRole('button', { name: en['common.delete'] })
    fireEvent.keyDown(del, { key: 'Enter' })
    expect(viewerTarget()).toBeNull()
    const ev = new KeyboardEvent('keydown', { key: ' ', bubbles: true, cancelable: true })
    del.dispatchEvent(ev)
    expect(ev.defaultPrevented).toBe(false)
    expect(viewerTarget()).toBeNull()
  })
})

describe('MediaView — Escape and focus (issue #41)', () => {
  beforeEach(() => {
    resetGalleryOriginForTests()
    hashRouter().navigate({ name: 'media' })
  })

  afterEach(() => {
    hashRouter().navigate({ name: 'live' })
    resetGalleryOriginForTests()
  })

  const renderMedia = async () => {
    render(() => (
      <>
        <MediaView state={stateAs(false)} />
        <MediaViewerOverlay />
      </>
    ))
    await screen.findByText('porch.jpg')
    const input = document.getElementById('gallery-search-input') as HTMLInputElement
    const tile = document.querySelector('.nx-tile') as HTMLElement
    return { input, tile }
  }

  it('Escape closes the Media view to Live when it has no remembered origin', async () => {
    await renderMedia()
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(hashRouter().route()).toEqual({ name: 'live' })
  })

  it('Escape returns to the screen the gallery was opened from', async () => {
    rememberGalleryOrigin({ name: 'system', tab: 'camera' })
    await renderMedia()
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(hashRouter().route()).toEqual({ name: 'system', tab: 'camera' })
  })

  it('Escape leaves select mode before it leaves the view', async () => {
    await renderMedia()
    fireEvent.click(screen.getByRole('button', { name: en['gallery.selectMultiple'] }))
    expect(document.querySelector('.nx-tile-selectable')).toBeTruthy()
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(document.querySelector('.nx-tile-selectable')).toBeNull()
    expect(hashRouter().route()).toEqual({ name: 'media' })
  })

  it('Escape with the lightbox open closes only the lightbox, staying on Media', async () => {
    const { tile } = await renderMedia()
    tile.focus()
    fireEvent.keyDown(tile, { key: 'Enter' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())
    expect(viewerTarget()?.id).toBe('m-1')

    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(viewerTarget()).toBeNull())
    expect(hashRouter().route()).toEqual({ name: 'media' })
  })

  it('a search under way gets the box back when the lightbox closes', async () => {
    const { input, tile } = await renderMedia()
    input.value = 'porch'
    fireEvent.input(input)
    tile.focus()
    fireEvent.keyDown(tile, { key: 'Enter' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())

    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(viewerTarget()).toBeNull())
    await waitFor(() => expect(document.activeElement).toBe(input))
  })

  it('an empty search box hands focus back to the tile, so G stays a toggle', async () => {
    const { input, tile } = await renderMedia()
    expect(input.value).toBe('')
    tile.focus()
    fireEvent.keyDown(tile, { key: 'Enter' })
    await waitFor(() => expect(document.querySelector('.gallery-viewer')).toBeTruthy())

    fireEvent.keyDown(document, { key: 'Escape' })
    await waitFor(() => expect(viewerTarget()).toBeNull())
    await waitFor(() => expect(document.activeElement).toBe(tile))
  })

  it('first Escape clears a non-empty search (even with zero matches) and keeps focus; second Escape exits', async () => {
    apiMock.getGallery.mockImplementation(async (_type?: string, _page = 0, _size = 50, q?: string) =>
      q
        ? { items: [], total: 0, page: 0, pageSize: 50, hasMore: false }
        : { items: [ITEM], total: 1, page: 0, pageSize: 50, hasMore: false },
    )
    rememberGalleryOrigin({ name: 'logs', tab: 'events' })
    const { input } = await renderMedia()

    input.focus()
    input.value = 'no-match'
    fireEvent.input(input)
    await waitFor(() => expect(screen.queryByText('porch.jpg')).toBeNull())

    fireEvent.keyDown(document, { key: 'Escape' })
    expect(hashRouter().route()).toEqual({ name: 'media' })
    expect(input.value).toBe('')
    expect(document.activeElement).toBe(input)
    await screen.findByText('porch.jpg')

    fireEvent.keyDown(document, { key: 'Escape' })
    expect(hashRouter().route()).toEqual({ name: 'logs', tab: 'events' })
  })

  it('Escape with a dialog or shortcuts help open preserves a non-empty search query', async () => {
    const { input } = await renderMedia()
    input.value = 'porch'
    fireEvent.input(input)

    const scrim = document.createElement('div')
    scrim.className = 'nx-modal-scrim'
    document.body.appendChild(scrim)
    try {
      fireEvent.keyDown(document, { key: 'Escape' })
      expect(input.value).toBe('porch')
      expect(hashRouter().route()).toEqual({ name: 'media' })
    } finally {
      scrim.remove()
    }

    const shortcuts = document.createElement('div')
    shortcuts.className = 'shortcuts-modal'
    document.body.appendChild(shortcuts)
    try {
      fireEvent.keyDown(document, { key: 'Escape' })
      expect(input.value).toBe('porch')
      expect(hashRouter().route()).toEqual({ name: 'media' })
    } finally {
      shortcuts.remove()
    }
  })
})
