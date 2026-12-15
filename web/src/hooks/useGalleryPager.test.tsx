// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import type { GalleryItem, GalleryResponse, GalleryFilter } from '../types'
import { createGalleryPager, handGallerySearch, type GalleryPager, type GalleryPagerDeps } from './useGalleryPager'
import { t } from '../lib/i18n'

/**
 * The shared gallery pager (the useCameraControls factory pattern) against
 * injected API seams: the classic fetch-generation guard drops out-of-order
 * responses, and a failed batch delete falls back per item (classic
 * semantics) — both behaviors the next MediaView skin previously lacked.
 */

function makeItem(id: string, overrides: Partial<GalleryItem> = {}): GalleryItem {
  return {
    id,
    type: 'PHOTO',
    fileName: `${id}.jpg`,
    timestamp: Date.now(),
    fileSizeBytes: 1024,
    durationMs: 0,
    favorite: false,
    thumbnailUrl: `/thumb/${id}`,
    url: `/media/${id}`,
    downloadUrl: `/download/${id}`,
    ...overrides,
  }
}

const page0 = (items: GalleryItem[], total = items.length, hasMore = false): GalleryResponse => ({
  items,
  total,
  page: 0,
  pageSize: 50,
  hasMore,
})

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function mountPager(deps: GalleryPagerDeps) {
  let pager!: GalleryPager
  const view = render(() => {
    pager = createGalleryPager(deps)
    return <div data-testid="pager" />
  })
  return { pager: () => pager, view }
}

const ids = (items: GalleryItem[]) => items.map((i) => i.id)

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
})

describe('createGalleryPager generation guard', () => {
  it('drops an out-of-order stale response instead of letting it win the grid', async () => {
    const stale = deferred<GalleryResponse>()
    const fresh = deferred<GalleryResponse>()
    const getGallery = vi.fn((type?: string) => (type === 'PHOTO' ? fresh.promise : stale.promise))
    const { pager } = mountPager({ getGallery })

    // Mount fetch (ALL) is the stale one; flipping the filter supersedes it.
    await vi.waitFor(() => expect(getGallery).toHaveBeenCalledTimes(1))
    pager().setFilter('PHOTO' as GalleryFilter)
    await vi.waitFor(() => expect(getGallery).toHaveBeenCalledTimes(2))
    expect(getGallery.mock.calls[1]).toEqual(['PHOTO', 0, 50, undefined, 'newest', undefined])

    const freshItems = [makeItem('fresh-1')]
    fresh.resolve(page0(freshItems, 7))
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['fresh-1']))
    expect(pager().total()).toBe(7)
    expect(pager().loading()).toBe(false)

    // The abandoned ALL request resolves LAST — the classic race. Its
    // payload must not overwrite the photo grid, the total, or loading.
    stale.resolve(page0([makeItem('stale-1'), makeItem('stale-2')], 99))
    await new Promise((r) => setTimeout(r, 0))
    await new Promise((r) => setTimeout(r, 0))
    expect(ids(pager().items())).toEqual(['fresh-1'])
    expect(pager().total()).toBe(7)
    expect(pager().loading()).toBe(false)
    expect(pager().dayGroups().flatMap((g) => g.items).map((i) => i.id)).toEqual(['fresh-1'])
  })

  it('a stale failure does not surface an error over the fresh grid', async () => {
    const stale = deferred<GalleryResponse>()
    const fresh = deferred<GalleryResponse>()
    const getGallery = vi.fn((type?: string) => (type === 'VIDEO' ? fresh.promise : stale.promise))
    const { pager } = mountPager({ getGallery })

    await vi.waitFor(() => expect(getGallery).toHaveBeenCalledTimes(1))
    pager().setFilter('VIDEO' as GalleryFilter)
    await vi.waitFor(() => expect(getGallery).toHaveBeenCalledTimes(2))

    fresh.resolve(page0([makeItem('clip-1', { type: 'VIDEO', fileName: 'clip-1.mp4' })], 1))
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['clip-1']))

    stale.reject(new Error('boom'))
    await new Promise((r) => setTimeout(r, 0))
    await new Promise((r) => setTimeout(r, 0))
    expect(pager().error()).toBe('')
    expect(ids(pager().items())).toEqual(['clip-1'])
  })

  it('loadMore appends the next page and tracks page/hasMore/total from the response', async () => {
    const getGallery = vi.fn(async (_type?: string, page = 0) =>
      page === 0
        ? page0([makeItem('a')], 2, true)
        : { items: [makeItem('b')], total: 2, page: 1, pageSize: 50, hasMore: false },
    )
    const { pager } = mountPager({ getGallery })

    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a']))
    expect(pager().hasMore()).toBe(true)

    pager().loadMore()
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'b']))
    expect(pager().page()).toBe(1)
    expect(pager().hasMore()).toBe(false)
    expect(pager().loadingMore()).toBe(false)
  })
})

describe('createGalleryPager deletes', () => {
  it('batch delete falls back per item when the batch endpoint fails', async () => {
    const all = [makeItem('a'), makeItem('b'), makeItem('c')]
    const getGallery = vi.fn(async () => page0(all, 3))
    const deleteMediaBatch = vi.fn(async () => { throw new Error('batch unsupported') })
    const deleteMedia = vi.fn(async (id: string) => {
      if (id === 'b') throw new Error('nope')
      return { success: true }
    })
    const { pager } = mountPager({ getGallery, deleteMediaBatch, deleteMedia })

    await vi.waitFor(() => expect(pager().items()).toHaveLength(3))
    pager().setSelectMode(true)
    pager().toggleSelect('a')
    pager().toggleSelect('b')
    pager().toggleSelect('c')

    expect(await pager().confirmBatchDelete()).toBe(false)

    expect(deleteMediaBatch).toHaveBeenCalledTimes(1)
    expect(deleteMediaBatch).toHaveBeenCalledWith(['a', 'b', 'c'])
    expect(deleteMedia.mock.calls.map(([id]) => id)).toEqual(['a', 'b', 'c'])
    // Successes left the grid; the one failure stayed, and only it is counted.
    expect(ids(pager().items())).toEqual(['b'])
    expect(pager().total()).toBe(1)
    expect(pager().error()).toBe(t('gallery.batchPartial', { count: 1 }))
    // Classic semantics: selection cleared, select mode stays on.
    expect(pager().selectedIds().size).toBe(0)
    expect(pager().selectMode()).toBe(true)
    expect(pager().batchDeleting()).toBe(false)
  })

  it('batch delete success removes the snapshot ids and decrements total once', async () => {
    const all = [makeItem('a'), makeItem('b')]
    const getGallery = vi.fn(async () => page0(all, 2))
    const deleteMediaBatch = vi.fn(async () => ({ success: true }))
    const deleteMedia = vi.fn(async () => ({ success: true }))
    const { pager } = mountPager({ getGallery, deleteMediaBatch, deleteMedia })

    await vi.waitFor(() => expect(pager().items()).toHaveLength(2))
    pager().setSelectMode(true)
    pager().toggleSelect('a')
    pager().toggleSelect('b')

    expect(await pager().confirmBatchDelete()).toBe(true)
    expect(deleteMedia).not.toHaveBeenCalled()
    expect(pager().items()).toEqual([])
    expect(pager().total()).toBe(0)
    expect(pager().error()).toBe('')
    expect(pager().selectedIds().size).toBe(0)
  })

  it('confirmDeleteOne deletes the pending snapshot, decrements total and notifies onItemDeleted', async () => {
    const all = [makeItem('a'), makeItem('b')]
    const getGallery = vi.fn(async () => page0(all, 2))
    const deleteMedia = vi.fn(async () => ({ success: true }))
    const onItemDeleted = vi.fn()
    const { pager } = mountPager({ getGallery, deleteMedia, onItemDeleted })

    await vi.waitFor(() => expect(pager().items()).toHaveLength(2))
    pager().deleteOne(all[0])
    expect(pager().pendingDelete()?.id).toBe('a')
    expect(pager().deleteOneBusy()).toBe(false)

    expect(await pager().confirmDeleteOne()).toBe(true)
    expect(deleteMedia).toHaveBeenCalledWith('a')
    expect(ids(pager().items())).toEqual(['b'])
    expect(pager().total()).toBe(1)
    expect(onItemDeleted).toHaveBeenCalledWith(all[0])
    expect(pager().pendingDelete()).toBeNull()
    expect(pager().deleting()).toBeNull()
  })

  it('canDelete gates every delete verb (viewer-role sessions)', async () => {
    const getGallery = vi.fn(async () => page0([makeItem('a')], 1))
    const deleteMedia = vi.fn(async () => ({ success: true }))
    const deleteMediaBatch = vi.fn(async () => ({ success: true }))
    const { pager } = mountPager({
      canDelete: () => false,
      getGallery,
      deleteMedia,
      deleteMediaBatch,
    })

    await vi.waitFor(() => expect(pager().items()).toHaveLength(1))
    pager().deleteOne(pager().items()[0])
    expect(pager().pendingDelete()).toBeNull()

    pager().setSelectedIds(new Set(['a']))
    pager().deleteBatch()
    expect(pager().confirmBatch()).toBe(false)
    expect(await pager().confirmBatchDelete()).toBe(false)
    expect(deleteMedia).not.toHaveBeenCalled()
    expect(deleteMediaBatch).not.toHaveBeenCalled()
  })

  it('openItem toggles selection in select mode and delegates otherwise', async () => {
    const onOpenItem = vi.fn()
    const getGallery = vi.fn(async () => page0([makeItem('a')], 1))
    const { pager } = mountPager({ getGallery, onOpenItem })

    await vi.waitFor(() => expect(pager().items()).toHaveLength(1))
    const item = pager().items()[0]

    pager().openItem(item)
    expect(onOpenItem).toHaveBeenCalledWith(item)

    pager().setSelectMode(true)
    pager().openItem(item)
    expect(pager().selectedIds().has('a')).toBe(true)
    expect(onOpenItem).toHaveBeenCalledTimes(1)
  })
})

describe('createGalleryPager search hand-off', () => {
  it('opens on a handed-over search — the box holds it and the mount fetch asks for it, once', async () => {
    const photo = makeItem('photo-1', { fileName: 'photo-1.jpg' })
    const getGallery = vi.fn(async (_type?: string, _page = 0, _size = 50, q?: string) =>
      page0(q ? [photo] : [makeItem('a'), photo]))
    handGallerySearch('photo-1.jpg')
    const { pager } = mountPager({ getGallery })

    // Seeded before the first fetch, so the mount fetch is the only one.
    expect(pager().searchInput()).toBe('photo-1.jpg')
    expect(pager().query()).toBe('photo-1.jpg')
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['photo-1']))
    expect(getGallery).toHaveBeenCalledTimes(1)
    expect(getGallery.mock.calls[0]).toEqual([undefined, 0, 50, 'photo-1.jpg', 'newest', undefined])
    expect(ids(pager().filteredItems())).toEqual(['photo-1'])

    // Taken once: the gallery that mounts next opens unsearched.
    cleanup()
    const again = mountPager({ getGallery })
    expect(again.pager().searchInput()).toBe('')
    await vi.waitFor(() => expect(ids(again.pager().items())).toEqual(['a', 'photo-1']))
    expect(getGallery.mock.calls[1]).toEqual([undefined, 0, 50, undefined, 'newest', undefined])
  })

  it('still finds the tile when a server ignored the search param', async () => {
    // An older server answers the unfiltered page; the client half of the
    // search narrows it to the one file.
    const getGallery = vi.fn(async () => page0([makeItem('a'), makeItem('photo-1', { fileName: 'photo-1.jpg' })]))
    handGallerySearch('photo-1.jpg')
    const { pager } = mountPager({ getGallery })

    await vi.waitFor(() => expect(pager().items()).toHaveLength(2))
    expect(pager().searchInput()).toBe('photo-1.jpg')
    expect(ids(pager().filteredItems())).toEqual(['photo-1'])
  })

  it('clearSearch resets input and query immediately and cancels a pending debounce', async () => {
    vi.useFakeTimers()
    try {
      const all = [makeItem('a'), makeItem('b')]
      const getGallery = vi.fn(async (_type?: string, _page = 0, _size = 50, q?: string) =>
        page0(q ? [] : all))
      const { pager } = mountPager({ getGallery, searchDebounceMs: 300 })

      await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'b']))
      expect(getGallery).toHaveBeenCalledTimes(1)

      // Typing before the debounce fires: clearSearch cancels the pending query.
      pager().onSearchInput('missing')
      expect(pager().searchInput()).toBe('missing')
      pager().clearSearch()
      expect(pager().searchInput()).toBe('')
      expect(pager().query()).toBe('')
      await vi.advanceTimersByTimeAsync(400)
      expect(getGallery).toHaveBeenCalledTimes(1)

      // Active query (0 matches): clearSearch restores the full list without waiting.
      pager().onSearchInput('missing')
      await vi.advanceTimersByTimeAsync(300)
      await vi.waitFor(() => expect(getGallery).toHaveBeenCalledTimes(2))
      expect(getGallery.mock.calls[1]).toEqual([undefined, 0, 50, 'missing', 'newest', undefined])
      expect(pager().items()).toEqual([])

      pager().clearSearch()
      expect(pager().searchInput()).toBe('')
      expect(pager().query()).toBe('')
      await vi.waitFor(() => expect(getGallery).toHaveBeenCalledTimes(3))
      expect(getGallery.mock.calls[2]).toEqual([undefined, 0, 50, undefined, 'newest', undefined])
      await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'b']))
    } finally {
      vi.useRealTimers()
    }
  })
})

describe('createGalleryPager order, favorites, and refresh', () => {
  it('order and favoritesOnly ride the fetch and restart from page 0', async () => {
    const all = [makeItem('a', { favorite: true }), makeItem('b')]
    const getGallery = vi.fn(async (
      _type?: string, _page = 0, _size = 50, _q?: string, order?: string, fav?: boolean,
    ) => page0(fav ? all.filter((i) => i.favorite) : all))
    const { pager } = mountPager({ getGallery })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'b']))

    pager().setOrder('oldest')
    await vi.waitFor(() => expect(getGallery.mock.calls.at(-1)).toEqual([undefined, 0, 50, undefined, 'oldest', undefined]))

    pager().setFavoritesOnly(true)
    await vi.waitFor(() => expect(getGallery.mock.calls.at(-1)).toEqual([undefined, 0, 50, undefined, 'oldest', true]))
    await vi.waitFor(() => expect(ids(pager().filteredItems())).toEqual(['a']))
  })

  it('favoritesOnly also narrows client-side when a page comes back unfiltered', async () => {
    // Older-server honesty: the client mirror keeps the toggle truthful even
    // if the server ignored the param (the Android remote precedent).
    const all = [makeItem('a', { favorite: true }), makeItem('b')]
    const getGallery = vi.fn(async () => page0(all))
    const { pager } = mountPager({ getGallery })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'b']))

    pager().setFavoritesOnly(true)
    await vi.waitFor(() => expect(ids(pager().filteredItems())).toEqual(['a']))
  })

  it('setFavorite flips loaded rows optimistically and reports the write', async () => {
    const setMediaFavorites = vi.fn(async () => ({ success: true, favorited: ['a'] }))
    const getGallery = vi.fn(async () => page0([makeItem('a'), makeItem('b')]))
    const { pager } = mountPager({ getGallery, setMediaFavorites })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'b']))

    await expect(pager().setFavorite(['a'], true)).resolves.toBe(true)
    expect(setMediaFavorites).toHaveBeenCalledWith(['a'], true)
    expect(pager().items().find((i) => i.id === 'a')?.favorite).toBe(true)
    expect(pager().items().find((i) => i.id === 'b')?.favorite).toBe(false)
  })

  it('setFavorite reverts the snapshot and banners when the write fails', async () => {
    const setMediaFavorites = vi.fn(async () => { throw new Error('boom') })
    const getGallery = vi.fn(async () => page0([makeItem('a')]))
    const { pager } = mountPager({ getGallery, setMediaFavorites })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a']))

    await expect(pager().setFavorite(['a'], true)).resolves.toBe(false)
    expect(pager().items()[0].favorite).toBe(false)
    expect(pager().error()).toBe('boom')
  })

  it('setFavorite treats an HTTP-200 success:false payload as a failure', async () => {
    const setMediaFavorites = vi.fn(async () => ({ success: false, error: 'Admin access required' }))
    const getGallery = vi.fn(async () => page0([makeItem('a')]))
    const { pager } = mountPager({ getGallery, setMediaFavorites })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a']))

    await expect(pager().setFavorite(['a'], true)).resolves.toBe(false)
    expect(pager().items()[0].favorite).toBe(false)
    expect(pager().error()).toBe('Admin access required')
  })

  it('setFavorite is gated off entirely for a viewer-role pager', async () => {
    const setMediaFavorites = vi.fn(async () => ({ success: true, favorited: ['a'] }))
    const getGallery = vi.fn(async () => page0([makeItem('a')]))
    const { pager } = mountPager({ getGallery, setMediaFavorites, canDelete: () => false })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a']))

    await expect(pager().setFavorite(['a'], true)).resolves.toBe(false)
    expect(setMediaFavorites).not.toHaveBeenCalled()
  })

  it('removeItemById drops the row, decrements total, and clears its selection', async () => {
    const getGallery = vi.fn(async () => page0([makeItem('a'), makeItem('b')], 5))
    const { pager } = mountPager({ getGallery })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'b']))
    pager().setSelectMode(true)
    pager().toggleSelect('a')

    pager().removeItemById('a')
    expect(ids(pager().items())).toEqual(['b'])
    expect(pager().total()).toBe(4)
    expect(pager().selectedIds().has('a')).toBe(false)

    // Unknown ids are a no-op (total stays honest for filtered views).
    pager().removeItemById('missing')
    expect(pager().total()).toBe(4)
  })

  it('refresh refetches page 0 without blanking the grid', async () => {
    const pending = deferred<GalleryResponse>()
    let calls = 0
    const getGallery = vi.fn(async () => {
      calls++
      return calls === 1 ? page0([makeItem('a')]) : pending.promise
    })
    const { pager } = mountPager({ getGallery })
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a']))

    pager().refresh()
    // The grid never enters the initial-loading state: rows stay up while
    // the refetch is in flight (the push/auto-merge path depends on this).
    expect(pager().loading()).toBe(false)
    expect(ids(pager().items())).toEqual(['a'])

    pending.resolve(page0([makeItem('a'), makeItem('new')]))
    await vi.waitFor(() => expect(ids(pager().items())).toEqual(['a', 'new']))
  })
})
