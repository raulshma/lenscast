// @vitest-environment jsdom
import { createSignal } from 'solid-js'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import type { GalleryItem } from '../../../types'
import { en } from '../../../i18n/en'
import { closeMedia, registerViewerChangeHandler, viewerTarget } from '../../../lib/viewerStore'
import { handGallerySearch } from '../../../hooks/useGalleryPager'
import { resetGalleryDensityStoreForTests } from '../../../lib/galleryDensity'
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

const stateAs = (viewer: boolean, status: unknown = null) => ({
  isViewer: () => viewer,
  status: () => status,
}) as unknown as NextState

beforeEach(() => {
  closeMedia()
  registerViewerChangeHandler(null)
  resetGalleryDensityStoreForTests()
  localStorage.removeItem('lenscast.galleryDensity')
  apiMock.getGallery.mockResolvedValue({ items: [ITEM], total: 1, page: 0, pageSize: 50, hasMore: false })
  apiMock.deleteMedia.mockResolvedValue({ success: true })
  apiMock.deleteMediaBatch.mockResolvedValue({ success: true })
  apiMock.setMediaFavorites.mockResolvedValue({ success: true, favorited: [] })
})

afterEach(() => {
  cleanup()
  closeMedia()
  registerViewerChangeHandler(null)
  vi.clearAllMocks()
  vi.unstubAllGlobals()
})

describe('MediaView', () => {
  it('renders the fetched tile for an operator, with its delete control', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    expect(await screen.findByText('porch.jpg')).toBeTruthy()
    expect(screen.getByRole('button', { name: en['common.delete'] })).toBeTruthy()
    expect(screen.getByText(en['gallery.selectMultiple'])).toBeTruthy()
  })

  it('a viewer session browses and selects/downloads but gets no delete or favorite-write controls', async () => {
    render(() => <MediaView state={stateAs(true)} />)
    expect(await screen.findByText('porch.jpg')).toBeTruthy()
    expect(screen.queryByRole('button', { name: en['common.delete'] })).toBeNull()
    expect(screen.queryByRole('button', { name: en['viewer.favorite'] })).toBeNull()
    // Select mode is a read path (bulk download) and stays available.
    fireEvent.click(screen.getByRole('button', { name: en['gallery.selectMultiple'] }))
    expect(screen.getByRole('button', { name: new RegExp(en['gallery.download']) })).toBeTruthy()
    expect(screen.queryByText(en['viewer.favorite'])).toBeNull()
    expect(document.querySelector('.nx-tile-delete')).toBeNull()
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

  it('a hidden keep-alive mount does not answer Escape on other routes', async () => {
    rememberGalleryOrigin({ name: 'system', tab: 'camera' })
    await renderMedia()
    // The shell hides the mounted view and routes elsewhere: its Escape
    // listener must stand down (there, Escape is the other view's key).
    hashRouter().navigate({ name: 'logs', tab: 'events' })
    fireEvent.keyDown(document, { key: 'Escape' })
    expect(hashRouter().route()).toEqual({ name: 'logs', tab: 'events' })
  })
})

describe('MediaView — keep-alive activation', () => {
  beforeEach(() => {
    resetGalleryOriginForTests()
    hashRouter().navigate({ name: 'live' })
  })
  afterEach(() => {
    hashRouter().navigate({ name: 'live' })
    resetGalleryOriginForTests()
  })

  it('a handed-over search lands when the route becomes Media (not only at mount)', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    handGallerySearch('porch.jpg')
    hashRouter().navigate({ name: 'media' })

    await vi.waitFor(() => {
      const input = document.getElementById('gallery-search-input') as HTMLInputElement
      expect(input.value).toBe('porch.jpg')
    })
    await vi.waitFor(() =>
      expect(apiMock.getGallery.mock.calls.some((c) => c[3] === 'porch.jpg')).toBe(true))
  })
})

describe('MediaView — fully featured controls', () => {
  it('the favorites toggle rides the fetch as the favorite param', async () => {
    apiMock.getGallery.mockImplementation(async (
      _t?: string, _p = 0, _s = 50, _q?: string, _o?: string, fav?: boolean,
    ) => ({
      items: fav ? [] : [ITEM], total: fav ? 0 : 1, page: 0, pageSize: 50, hasMore: false,
    }))
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    fireEvent.click(screen.getByRole('button', { name: en['gallery.favoritesOnly'] }))
    await vi.waitFor(() => expect(apiMock.getGallery.mock.calls.at(-1)?.[5]).toBe(true))
    await screen.findByText(en['gallery.favoritesEmptyTitle'])
  })

  it('the order segmented rides the fetch as the order param', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    fireEvent.click(screen.getByRole('button', { name: en['gallery.orderOldest'] }))
    await vi.waitFor(() => expect(apiMock.getGallery.mock.calls.at(-1)?.[4]).toBe('oldest'))
  })

  it('the day-jump select narrows the groups to one capture day', async () => {
    const now = Date.now()
    const today = { ...ITEM, id: 'today-1', fileName: 'today.jpg', timestamp: now }
    const older = { ...ITEM, id: 'older-1', fileName: 'older.jpg', timestamp: now - 3 * 86_400_000 }
    apiMock.getGallery.mockResolvedValue({ items: [today, older], total: 2, page: 0, pageSize: 50, hasMore: false })
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('today.jpg')

    const select = await screen.findByLabelText(en['gallery.jumpDay']) as HTMLSelectElement
    const olderKey = [...select.options].at(-1)?.value as string
    fireEvent.change(select, { target: { value: olderKey } })
    await waitFor(() => expect(screen.queryByText('today.jpg')).toBeNull())
    expect(screen.getByText('older.jpg')).toBeTruthy()
  })

  it('density segmented switches the grid class and persists the choice', async () => {
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    fireEvent.click(screen.getByRole('button', { name: en['gallery.densityLarge'] }))
    await vi.waitFor(() =>
      expect(document.querySelector('.nx-media-grid-density-l')).toBeTruthy())
    expect(localStorage.getItem('lenscast.galleryDensity')).toBe('l')
  })

  it('the tile star toggles favorite through the pager, and the download anchor rides the row', async () => {
    apiMock.setMediaFavorites.mockResolvedValue({ success: true, favorited: ['m-1'] })
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    const star = screen.getByRole('button', { name: en['viewer.favorite'] })
    fireEvent.click(star)
    await vi.waitFor(() => expect(apiMock.setMediaFavorites).toHaveBeenCalledWith(['m-1'], true))
    await vi.waitFor(() =>
      expect(screen.getByRole('button', { name: en['viewer.unfavorite'] }).getAttribute('aria-pressed')).toBe('true'))

    const download = screen.getByRole('link', { name: en['gallery.download'] }) as HTMLAnchorElement
    expect(download.getAttribute('href')).toBe('/download/m-1')
  })

  it('select mode swaps the toolbar for the select bar: filters hide, tile trash hides, bulk verbs act', async () => {
    const second: GalleryItem = { ...ITEM, id: 'm-2', fileName: 'second.jpg' }
    apiMock.getGallery.mockResolvedValue({ items: [ITEM, second], total: 2, page: 0, pageSize: 50, hasMore: false })
    apiMock.setMediaFavorites.mockResolvedValue({ success: true, favorited: ['m-1', 'm-2'] })
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    fireEvent.click(screen.getByRole('button', { name: en['gallery.selectMultiple'] }))
    // Browse controls hide; the search box (classic precedent) stays.
    expect(screen.queryByRole('button', { name: en['gallery.filter.photos'] })).toBeNull()
    expect(document.getElementById('gallery-search-input')).toBeTruthy()
    expect(document.querySelector('.nx-tile-delete')).toBeNull()
    expect(document.querySelectorAll('.nx-tile-check-empty').length).toBe(2)

    fireEvent.click(screen.getByRole('button', { name: en['gallery.selectAll'] }))
    expect(screen.getByText(/2 selected/)).toBeTruthy()

    fireEvent.click(screen.getByRole('button', { name: new RegExp(en['viewer.favorite']) }))
    await vi.waitFor(() =>
      expect(apiMock.setMediaFavorites).toHaveBeenCalledWith(['m-1', 'm-2'], true))
  })

  it('search-no-match shows the no-matches empty state, not the empty-gallery one', async () => {
    apiMock.getGallery.mockImplementation(async (_t?: string, _p = 0, _s = 50, q?: string) =>
      q
        ? { items: [], total: 0, page: 0, pageSize: 50, hasMore: false }
        : { items: [ITEM], total: 1, page: 0, pageSize: 50, hasMore: false })
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    const input = document.getElementById('gallery-search-input') as HTMLInputElement
    input.value = 'nope'
    fireEvent.input(input)
    await screen.findByText(new RegExp(en['gallery.noMatchesHint']))
    expect(screen.queryByText(en['gallery.emptyTitle'])).toBeNull()
  })

  it('the sentinel loads the next page when the list end approaches', async () => {
    const instances: { cb: (e: { isIntersecting: boolean }[]) => void }[] = []
    class FakeObserver {
      constructor(cb: (e: { isIntersecting: boolean }[]) => void) { instances.push({ cb }) }
      observe() {}
      disconnect() {}
    }
    vi.stubGlobal('IntersectionObserver', FakeObserver)
    const second: GalleryItem = { ...ITEM, id: 'm-2', fileName: 'second.jpg' }
    apiMock.getGallery.mockImplementation(async (_t?: string, page = 0) =>
      page === 0
        ? { items: [ITEM], total: 2, page: 0, pageSize: 50, hasMore: true }
        : { items: [second], total: 2, page: 1, pageSize: 50, hasMore: false })
    render(() => <MediaView state={stateAs(false)} />)
    await screen.findByText('porch.jpg')

    await vi.waitFor(() => expect(instances.length).toBeGreaterThan(0))
    instances.at(-1)!.cb([{ isIntersecting: true }])
    await screen.findByText('second.jpg')
    expect(apiMock.getGallery.mock.calls.some((c) => c[1] === 1)).toBe(true)
  })

  const statusObj = (mediaCount: number, latestMediaTimestamp: number) => ({ mediaCount, latestMediaTimestamp })

  function renderWithStatus(initial: unknown) {
    let setStatus!: (v: unknown) => void
    const view = render(() => {
      const [st, setSt] = createSignal<unknown>(initial)
      setStatus = setSt as (v: unknown) => void
      const state = { isViewer: () => false, status: st } as unknown as NextState
      return <MediaView state={state} />
    })
    return { setStatus: (v: unknown) => setStatus(v), view }
  }

  it('a freshness signal auto-merges when safe (at top, nothing in flight)', async () => {
    const { setStatus } = renderWithStatus(statusObj(1, 1000))
    await screen.findByText('porch.jpg')
    const callsBefore = apiMock.getGallery.mock.calls.length

    setStatus(statusObj(2, 2000))
    await vi.waitFor(() => expect(apiMock.getGallery.mock.calls.length).toBeGreaterThan(callsBefore))
    expect(screen.queryByText(/new capture/)).toBeNull()
  })

  it('a freshness signal while selecting counts up a pill instead of merging', async () => {
    const { setStatus } = renderWithStatus(statusObj(1, 1000))
    await screen.findByText('porch.jpg')
    fireEvent.click(screen.getByRole('button', { name: en['gallery.selectMultiple'] }))
    const callsBefore = apiMock.getGallery.mock.calls.length

    setStatus(statusObj(3, 2000))
    await screen.findByText(/2 new captures/)
    expect(apiMock.getGallery.mock.calls.length).toBe(callsBefore)

    fireEvent.click(screen.getByText(/2 new captures/))
    await vi.waitFor(() => expect(apiMock.getGallery.mock.calls.length).toBeGreaterThan(callsBefore))
    await vi.waitFor(() => expect(screen.queryByText(/new captures/)).toBeNull())
  })

  it('a viewer delete through the overlay confirm removes the tile from the grid', async () => {
    render(() => (
      <>
        <MediaView state={stateAs(false)} />
        <MediaViewerOverlay canDelete confirmDelete canFavorite />
      </>
    ))
    await screen.findByText('porch.jpg')
    const tile = document.querySelector('.nx-tile') as HTMLElement
    fireEvent.keyDown(tile, { key: 'Enter' })
    // The viewer's delete opens the confirm; confirm it.
    await screen.findByText('Delete')
    fireEvent.click(screen.getByText('Delete'))
    await screen.findByText('Delete "porch.jpg"?')
    fireEvent.click(screen.getByText('Confirm'))
    await vi.waitFor(() => expect(apiMock.deleteMedia).toHaveBeenCalledWith('m-1'))
    await vi.waitFor(() => expect(screen.queryByText('porch.jpg')).toBeNull())
    expect(viewerTarget()).toBeNull()
  })

  it('opening a tile hands the viewer the loaded list as its navigation snapshot', async () => {
    const second: GalleryItem = { ...ITEM, id: 'm-2', fileName: 'second.jpg' }
    apiMock.getGallery.mockResolvedValue({ items: [ITEM, second], total: 2, page: 0, pageSize: 50, hasMore: false })
    render(() => (
      <>
        <MediaView state={stateAs(false)} />
        <MediaViewerOverlay />
      </>
    ))
    await screen.findByText('porch.jpg')
    fireEvent.keyDown(document.querySelector('.nx-tile') as HTMLElement, { key: 'Enter' })
    await screen.findByText('1 / 2')
    expect(screen.getByLabelText(en['viewer.nextMedia'])).toBeTruthy()
  })
})
