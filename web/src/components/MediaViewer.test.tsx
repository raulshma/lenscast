// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { Show, createSignal } from 'solid-js'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import { MediaViewer, MediaViewerOverlay } from './MediaViewer'
import { useKeyboardShortcuts } from '../hooks/useKeyboardShortcuts'
import {
  closeMedia,
  higherOverlayOpen,
  openMedia,
  openMediaList,
  registerViewerChangeHandler,
  seekViewerTo,
  viewerContextItems,
  viewerTarget,
  type ViewerMedia,
} from '../lib/viewerStore'
import { createGalleryPager, type GalleryPager } from '../hooks/useGalleryPager'
import { hashRouter } from '../lib/router'
import { resetGalleryOriginForTests, closeGalleryRoute } from '../lib/galleryReturn'

// Light integration test for the shared viewer store: any component can
// openMedia(id) and the single App-mounted overlay renders it. The type
// hint keeps this fetch-free (a hinted target renders via fallback media).
const apiMock = vi.hoisted(() => ({
  getGallery: vi.fn(),
  deleteMedia: vi.fn(),
  deleteMediaBatch: vi.fn(),
  setMediaFavorites: vi.fn(),
}))

vi.mock('../api/client', () => apiMock)

beforeEach(() => {
  closeMedia()
  registerViewerChangeHandler(null)
  apiMock.getGallery.mockResolvedValue({ items: [], total: 0, page: 0, pageSize: 100, hasMore: false })
  apiMock.deleteMedia.mockResolvedValue({ success: true })
  apiMock.setMediaFavorites.mockResolvedValue({ success: true, favorited: [] })
})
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
    expect(getGallery).toHaveBeenCalledWith(undefined, 0, 50, 'photo-1.jpg', 'newest', undefined)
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

const mediaRow = (id: string, overrides: Partial<ViewerMedia> = {}): ViewerMedia => ({
  id,
  type: 'PHOTO',
  fileName: `${id}.jpg`,
  url: `/api/media/${id}`,
  thumbnailUrl: `/api/media/${id}/thumbnail`,
  downloadUrl: `/api/media/${id}?download=1`,
  timestamp: 1788826333333,
  fileSizeBytes: 2048,
  durationMs: 0,
  favorite: false,
  ...overrides,
})

describe('MediaViewerOverlay list navigation', () => {
  it('chevrons and keys walk the snapshot, clamped at the ends, with a position pill', async () => {
    render(() => <MediaViewerOverlay />)
    openMediaList([mediaRow('a'), mediaRow('b'), mediaRow('c')], 1)
    await screen.findByText('b.jpg')
    expect(screen.getByText('2 / 3')).toBeTruthy()

    fireEvent.click(screen.getByLabelText('Next media'))
    expect(viewerTarget()?.id).toBe('c')
    await screen.findByText('c.jpg')
    expect(screen.getByText('3 / 3')).toBeTruthy()
    expect((screen.getByLabelText('Next media') as HTMLButtonElement).disabled).toBe(true)

    // Arrow keys move back; at the start they clamp instead of wrapping.
    fireEvent.keyDown(document, { key: 'ArrowLeft' })
    expect(viewerTarget()?.id).toBe('b')
    fireEvent.keyDown(document, { key: 'k' })
    expect(viewerTarget()?.id).toBe('a')
    fireEvent.keyDown(document, { key: 'ArrowLeft' })
    expect(viewerTarget()?.id).toBe('a')
    expect((screen.getByLabelText('Previous media') as HTMLButtonElement).disabled).toBe(true)

    fireEvent.keyDown(document, { key: 'j' })
    expect(viewerTarget()?.id).toBe('b')
    fireEvent.keyDown(document, { key: 'End' })
    expect(viewerTarget()?.id).toBe('c')
    fireEvent.keyDown(document, { key: 'Home' })
    expect(viewerTarget()?.id).toBe('a')
  })

  it('a singleton open draws no chevrons and no position pill', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('solo', { type: 'PHOTO', fileName: 'solo.jpg' })
    await screen.findByText('solo.jpg')
    expect(screen.queryByLabelText('Next media')).toBeNull()
    expect(screen.queryByLabelText('Previous media')).toBeNull()
  })

  it('the bar metadata line carries date and size from the row', async () => {
    render(() => <MediaViewerOverlay />)
    openMediaList([mediaRow('a', { fileSizeBytes: 2048 })], 0)
    await screen.findByText('a.jpg')
    expect(document.querySelector('.viewer-date')?.textContent).toContain('KB')
  })
})

describe('MediaViewerOverlay favorite star', () => {
  it('a landed write flips the star and syncs the snapshot and the grid handler', async () => {
    const handler = vi.fn()
    registerViewerChangeHandler(handler)
    apiMock.setMediaFavorites.mockResolvedValue({ success: true, favorited: ['a'] })
    render(() => <MediaViewerOverlay canFavorite />)
    openMediaList([mediaRow('a'), mediaRow('b')], 0)
    await screen.findByText('a.jpg')

    fireEvent.click(screen.getByText('Favorite'))
    await vi.waitFor(() => expect(screen.queryByText('Remove favorite')).toBeTruthy())
    expect(apiMock.setMediaFavorites).toHaveBeenCalledWith(['a'], true)
    expect(viewerContextItems()[0].favorite).toBe(true)
    expect(handler).toHaveBeenCalledWith({ kind: 'favorite', id: 'a', favorite: true })
  })

  it('a failed write leaves the star unflipped', async () => {
    apiMock.setMediaFavorites.mockResolvedValue({ success: false, error: 'Admin access required' })
    render(() => <MediaViewerOverlay canFavorite />)
    openMediaList([mediaRow('a')], 0)
    await screen.findByText('a.jpg')

    fireEvent.click(screen.getByText('Favorite'))
    await vi.waitFor(() => expect(apiMock.setMediaFavorites).toHaveBeenCalled())
    expect(screen.getByText('Favorite')).toBeTruthy()
    expect(screen.queryByText('Remove favorite')).toBeNull()
  })

  it('no star is drawn without canFavorite', async () => {
    render(() => <MediaViewerOverlay />)
    openMediaList([mediaRow('a')], 0)
    await screen.findByText('a.jpg')
    expect(screen.queryByText('Favorite')).toBeNull()
  })
})

describe('MediaViewerOverlay confirm-delete', () => {
  it('asks first, deletes through the API, syncs the grid, and advances the snapshot', async () => {
    const handler = vi.fn()
    registerViewerChangeHandler(handler)
    render(() => <MediaViewerOverlay canDelete confirmDelete />)
    openMediaList([mediaRow('a'), mediaRow('b'), mediaRow('c')], 0)
    await screen.findByText('a.jpg')

    fireEvent.click(screen.getByText('Delete'))
    await screen.findByText('Delete "a.jpg"?')
    // Cancel first: nothing is deleted, the viewer stays on the item.
    fireEvent.click(screen.getByText('Cancel'))
    expect(apiMock.deleteMedia).not.toHaveBeenCalled()
    expect(viewerTarget()?.id).toBe('a')

    fireEvent.click(screen.getByText('Delete'))
    await screen.findByText('Delete "a.jpg"?')
    fireEvent.click(screen.getByText('Confirm'))
    await vi.waitFor(() => expect(apiMock.deleteMedia).toHaveBeenCalledWith('a'))
    expect(handler).toHaveBeenCalledWith({ kind: 'deleted', id: 'a' })
    await vi.waitFor(() => expect(viewerTarget()?.id).toBe('b'))
    expect(viewerContextItems().map((i) => i.id)).toEqual(['b', 'c'])
  })

  it('deleting the only snapshot item closes the viewer', async () => {
    render(() => <MediaViewerOverlay canDelete confirmDelete />)
    openMediaList([mediaRow('a')], 0)
    await screen.findByText('a.jpg')

    fireEvent.click(screen.getByText('Delete'))
    await screen.findByText('Delete "a.jpg"?')
    fireEvent.click(screen.getByText('Confirm'))
    await vi.waitFor(() => expect(apiMock.deleteMedia).toHaveBeenCalledWith('a'))
    await vi.waitFor(() => expect(viewerTarget()).toBeNull())
  })

  it('no delete button without confirmDelete (the classic overlay twin stays read-only)', async () => {
    render(() => <MediaViewerOverlay canDelete />)
    openMedia('v1', { type: 'VIDEO', fileName: 'motion.mp4' })
    await screen.findByText('motion.mp4')
    expect(screen.queryByText('Delete')).toBeNull()
  })
})

describe('MediaViewerOverlay bare-id resolution', () => {
  it('walks gallery pages until the id turns up, keeping its real type', async () => {
    const deep = mediaRow('deep-1')
    apiMock.getGallery.mockImplementation(async (_type?: string, page = 0) =>
      page === 0
        ? { items: [mediaRow('other')], total: 2, page: 0, pageSize: 100, hasMore: true }
        : { items: [deep], total: 2, page: 1, pageSize: 100, hasMore: false })
    render(() => <MediaViewerOverlay />)
    openMedia('deep-1')

    await screen.findByText('deep-1.jpg')
    expect(apiMock.getGallery).toHaveBeenCalledWith(undefined, 0, 100)
    expect(apiMock.getGallery).toHaveBeenCalledWith(undefined, 1, 100)
    // A photo past the first page renders as a photo, not the old VIDEO guess.
    expect(document.querySelector('video')).toBeNull()
    expect(document.querySelector('img.gallery-viewer-media')).toBeTruthy()
  })
})

describe('MediaViewerOverlay marker seek + camera clock (issue #50)', () => {
  const ORIGIN = Date.UTC(2026, 0, 15, 11, 0, 0)

  it('seeks into the clip at the marker offset and paints the camera clock', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('clip-1', { type: 'VIDEO', fileName: 'continuous.mp4', seekOffsetMs: 42_000, playbackStartMs: ORIGIN, zoneId: 'UTC' })
    await screen.findByText('continuous.mp4')
    const video = document.querySelector('video') as HTMLVideoElement
    // Late seekability: the jump also lands when readiness arrives.
    fireEvent.loadedMetadata(video)
    await waitFor(() => expect(video.currentTime).toBe(42))
    const clock = document.querySelector('.viewer-capture-clock')
    expect(clock).toBeTruthy()
    const expected = new Intl.DateTimeFormat('en', {
      month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit',
      hourCycle: 'h23', timeZone: 'UTC',
    }).format(ORIGIN + 42_000)
    expect(clock?.textContent).toBe(expected)
  })

  it('a repeat jump re-seeks within the same open clip', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('clip-1', { type: 'VIDEO', fileName: 'continuous.mp4', seekOffsetMs: 10_000, playbackStartMs: ORIGIN, zoneId: 'UTC' })
    await screen.findByText('continuous.mp4')
    const video = document.querySelector('video') as HTMLVideoElement
    await waitFor(() => expect(video.currentTime).toBe(10))
    seekViewerTo(90_000, { originMs: ORIGIN, zoneId: 'UTC' })
    await waitFor(() => expect(video.currentTime).toBe(90))
    await waitFor(() => expect(document.querySelector('.viewer-capture-clock')).toBeTruthy())
  })

  it('no camera clock without a verified origin', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('clip-1', { type: 'VIDEO', fileName: 'continuous.mp4', seekOffsetMs: 5_000 })
    await screen.findByText('continuous.mp4')
    expect(document.querySelector('.viewer-capture-clock')).toBeNull()
  })

  it('a jump past the known duration fails loudly instead of clamping silently', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('clip-1', { type: 'VIDEO', fileName: 'continuous.mp4', seekOffsetMs: 5_000 })
    await screen.findByText('continuous.mp4')
    const video = document.querySelector('video') as HTMLVideoElement
    Object.defineProperty(video, 'duration', { value: 10, configurable: true })
    seekViewerTo(60_000)
    await screen.findByText('Could not jump to this moment in the clip.')
    expect(screen.getByRole('alert')).toBeTruthy()
  })

  it('ordinary opens (no seek) start at zero with no clock and no note', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('clip-2', { type: 'VIDEO', fileName: 'plain.mp4' })
    await screen.findByText('plain.mp4')
    const video = document.querySelector('video') as HTMLVideoElement
    expect(video.currentTime).toBe(0)
    expect(document.querySelector('.viewer-capture-clock')).toBeNull()
    expect(document.querySelector('.viewer-seek-note')).toBeNull()
  })

  it('closing cancels a pending jump: reopening elsewhere does not seek', async () => {
    render(() => <MediaViewerOverlay />)
    openMedia('clip-1', { type: 'VIDEO', fileName: 'continuous.mp4', seekOffsetMs: 30_000, playbackStartMs: ORIGIN, zoneId: 'UTC' })
    await screen.findByText('continuous.mp4')
    closeMedia()
    seekViewerTo(99_000)
    expect(viewerTarget()).toBeNull()
    openMedia('clip-2', { type: 'VIDEO', fileName: 'other.mp4' })
    await screen.findByText('other.mp4')
    const video = document.querySelector('video') as HTMLVideoElement
    expect(video.currentTime).toBe(0)
  })
})

describe('MediaViewer modal keyboard ownership (issue #41)', () => {
  it('suspends global hotkeys like F and U while open, navigates with arrows/j/k, and closes on Escape', async () => {
    const onFullscreen = vi.fn()
    const onToggleUi = vi.fn()
    const onGallery = vi.fn()
    const onClose = vi.fn()
    const [open, setOpen] = createSignal(true)

    // Simulate App's global shortcut listener alongside a directly mounted
    // MediaViewer (the classic Gallery local-viewer case).
    render(() => {
      useKeyboardShortcuts(
        {
          'toggle-fullscreen': onFullscreen,
          'toggle-ui': onToggleUi,
          gallery: onGallery,
        },
        { suspended: () => higherOverlayOpen() },
      )
      return (
        <>
          <Show when={open()}>
            <MediaViewer
              item={mediaRow('a')}
              onClose={() => { setOpen(false); onClose() }}
              nav={{ index: 0, total: 2, onSelect: () => {} }}
            />
          </Show>
        </>
      )
    })

    // Global hotkeys must not fire while viewing a photo.
    for (const key of ['f', 'u', 'g']) {
      const ev = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true })
      document.body.dispatchEvent(ev)
      expect(ev.defaultPrevented).toBe(false)
    }
    expect(onFullscreen).not.toHaveBeenCalled()
    expect(onToggleUi).not.toHaveBeenCalled()
    expect(onGallery).not.toHaveBeenCalled()

    // Escape closes the modal as default behavior, restoring global hotkeys afterwards.
    const esc = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true })
    document.body.dispatchEvent(esc)
    expect(esc.defaultPrevented).toBe(true)
    expect(onClose).toHaveBeenCalledTimes(1)

    const fAfter = new KeyboardEvent('keydown', { key: 'f', bubbles: true, cancelable: true })
    document.body.dispatchEvent(fAfter)
    expect(fAfter.defaultPrevented).toBe(true)
    expect(onFullscreen).toHaveBeenCalledTimes(1)
  })
})
