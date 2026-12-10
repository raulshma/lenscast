// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render, screen } from '@solidjs/testing-library'
import type { GalleryItem } from '../../../types'
import { en } from '../../../i18n/en'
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
  apiMock.getGallery.mockResolvedValue({ items: [ITEM], total: 1, page: 0, pageSize: 50, hasMore: false })
  apiMock.deleteMedia.mockResolvedValue({ success: true })
  apiMock.deleteMediaBatch.mockResolvedValue({ success: true })
})

afterEach(() => {
  cleanup()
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
})
