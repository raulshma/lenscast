// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import type { GalleryItem } from '../../../types'
import { en } from '../../../i18n/en'
import { closeMedia, viewerTarget } from '../../../lib/viewerStore'
import type { NextState } from '../NextState'
import MediaView from './MediaView'

// Component smoke tests (jsdom): the next media view renders its grid
// through the shared useGalleryPager factory (api mocked at the client
// seam), and a viewer-role session gets no delete/select controls.
const apiMock = vi.hoisted(() => ({
  getGallery: vi.fn(),
  deleteMedia: vi.fn(),
  deleteMediaBatch: vi.fn(),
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
