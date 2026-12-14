// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import { MediaViewerOverlay } from './MediaViewer'
import { closeMedia, openMedia, viewerTarget } from '../lib/viewerStore'
import { createGalleryPager, type GalleryPager } from '../hooks/useGalleryPager'
import { hashRouter } from '../lib/router'
import { resetGalleryOriginForTests, closeGalleryRoute } from '../lib/galleryReturn'

// Light integration test for the shared viewer store: any component can
// openMedia(id) and the single App-mounted overlay renders it. The type
// hint keeps this fetch-free (a hinted target renders via fallback media).
beforeEach(() => closeMedia())
afterEach(() => {
  cleanup()
  closeMedia()
})

describe('MediaViewerOverlay + viewer store', () => {
  it('renders nothing while the store is closed', () => {
    render(() => <MediaViewerOverlay />)
    expect(screen.queryByTitle('Close viewer')).toBeNull()
    expect(viewerTarget()).toBeNull()
  })

  it('openMedia shows the overlay with the hinted video and closeMedia removes it', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('clip 7', { type: 'VIDEO', fileName: 'motion.mp4' })
    // The effect (and thus the overlay render) resolves a microtask later.
    await screen.findByText('motion.mp4')
    expect(document.querySelector('video')).toBeTruthy()
    expect(document.querySelector('video')?.getAttribute('src')).toBe('/api/media/clip%207')
    closeMedia()
    expect(document.querySelector('video')).toBeNull()
  })

  it('the viewer bar offers copy-link and download for the open media', () => {
    render(() => <MediaViewerOverlay />)
    openMedia('x1', { type: 'VIDEO' })
    expect(screen.getByText('Copy link')).toBeTruthy()
    const download = screen.getByText('Download').closest('a') as HTMLAnchorElement
    expect(download.getAttribute('href')).toBe('/api/media/x1?download=1')
  })

  it('hands focus back to the element that opened it when it closes', async () => {
    const tile = document.createElement('button')
    document.body.appendChild(tile)
    try {
      tile.focus()
      render(() => <MediaViewerOverlay />)
      openMedia('v1', { type: 'VIDEO', fileName: 'motion.mp4' })
      await screen.findByText('motion.mp4')
      closeMedia()
      await waitFor(() => expect(document.activeElement).toBe(tile))
    } finally {
      tile.remove()
      tile.blur()
    }
  })
})

describe('MediaViewerOverlay "Open in Gallery"', () => {
  // The router is a browser singleton; every test starts from a known route.
  // The gallery-origin slot is one too, cleared with it.
  beforeEach(() => {
    resetGalleryOriginForTests()
    hashRouter().navigate({ name: 'dashboard' })
  })
  afterEach(() => {
    resetGalleryOriginForTests()
    hashRouter().navigate({ name: 'dashboard' })
  })

  it('is offered only where the shell names its gallery', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('p1', { type: 'PHOTO', fileName: 'photo-1.jpg' })
    await screen.findByText('photo-1.jpg')
    expect(screen.queryByText('Open in Gallery')).toBeNull()
    cleanup()

    render(() => <MediaViewerOverlay galleryRoute="media" />)
    openMedia('p1', { type: 'PHOTO', fileName: 'photo-1.jpg' })
    await screen.findByText('photo-1.jpg')
    expect(screen.getByText('Open in Gallery').closest('button')).toBeTruthy()
  })

  it('closes the viewer, hands the file name to the gallery search, and opens the gallery route', async () => {
    render(() => <MediaViewerOverlay galleryRoute="media" />)
    openMedia('p1', { type: 'PHOTO', fileName: 'photo-1.jpg' })
    await screen.findByText('photo-1.jpg')

    fireEvent.click(screen.getByText('Open in Gallery'))
    expect(viewerTarget()).toBeNull()
    expect(screen.queryByText('photo-1.jpg')).toBeNull()
    expect(hashRouter().route().name).toBe('media')
    expect(location.hash).toBe('#/media')

    // The gallery mounts a pager of its own, which takes the handed search.
    const getGallery = vi.fn(async () => ({ items: [], total: 0, page: 0, pageSize: 50, hasMore: false }))
    let pager!: GalleryPager
    render(() => {
      pager = createGalleryPager({ getGallery })
      return <div />
    })
    expect(pager.searchInput()).toBe('photo-1.jpg')
    await vi.waitFor(() => expect(getGallery).toHaveBeenCalledTimes(1))
    expect(getGallery).toHaveBeenCalledWith(undefined, 0, 50, 'photo-1.jpg')
  })

  it('remembers where the viewer was opened from, so closing the gallery lands back there', async () => {
    hashRouter().navigate({ name: 'logs' })
    render(() => <MediaViewerOverlay galleryRoute="media" />)
    openMedia('p1', { type: 'PHOTO', fileName: 'photo-1.jpg' })
    await screen.findByText('photo-1.jpg')

    fireEvent.click(screen.getByText('Open in Gallery'))
    expect(hashRouter().route().name).toBe('media')
    closeGalleryRoute()
    expect(hashRouter().route().name).toBe('logs')
  })

  it('names the shell its own route — the classic gallery overlay', async () => {
    render(() => <MediaViewerOverlay galleryRoute="gallery" />)
    openMedia('c1', { type: 'VIDEO', fileName: 'clip-1.mp4' })
    await screen.findByText('clip-1.mp4')

    fireEvent.click(screen.getByText('Open in Gallery'))
    expect(viewerTarget()).toBeNull()
    expect(hashRouter().route().name).toBe('gallery')
  })
})
