import { createEffect, createMemo, createSignal, onCleanup, untrack, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import type { GalleryFilter, GalleryItem } from '../types'
import { groupGalleryByDay, listCaptureDays, type GalleryDayGroup, type GalleryDayOption } from '../gallery/groupByDay'
import { downloadUrl } from '../lib/download'
import { filterByQuery } from '../lib/mediaSearch'
import { localeTag, t } from '../lib/i18n'
import type { MessageKey } from '../i18n/en'

/**
 * The media browser's paging behavior, one factory consumed by two thin
 * skins: the classic `Gallery.tsx` overlay and the next kit media view
 * (`components/next/views/MediaView.tsx`) — the useCameraControls precedent:
 * the factory owns the state machine, the skins keep only markup.
 *
 * Where the twins had diverged, the CLASSIC (fixed) behavior wins:
 * - generation guard: every fetch takes a generation number and a
 *   superseded fetch (a newer filter/query/page trigger fired while it was
 *   in flight) drops its result instead of writing it. MediaView had NO
 *   guard, so rapid filter/search flips raced and whichever response
 *   resolved LAST wrote the grid — the abandoned request's items could
 *   render under the new filter.
 * - batch delete falls back per item when the batch endpoint fails
 *   (classic), instead of giving up (MediaView): each id is retried through
 *   deleteMedia, successes leave the grid, and a partial failure reports
 *   `gallery.batchPartial` with the failed count.
 * Two further divergences settled here, both favoring the behavior that
 * keeps the other skin's counts honest (details in CONTEXT.md):
 * - a successful delete decrements `total` (MediaView did; classic left
 *   `totalItems` stale, inflating its load-more remaining count).
 * - a batch delete stays in select mode with the selection cleared
 *   (classic did; MediaView exited select mode on success).
 * The delete-total decrement is the one place the next skin's semantics
 * win, because the classic count it fed was simply wrong.
 */

/** How long typing waits before the search refetches the gallery. */
export const SEARCH_DEBOUNCE_MS = 300
export const GALLERY_PAGE_SIZE = 50

// ── The viewer's "Open in Gallery" hand-off ──

// The shared viewer closes and the gallery route opens in its place; the
// gallery mounts a fresh pager, which takes the search on its way up. A
// module-level slot is the only thing the two sides share: the viewer knows
// nothing of the pager (none exists yet), and the shell that navigates knows
// nothing of the file.
let handedSearch: string | null = null

/**
 * Ask the next gallery pager to open searching for [query] — the viewer's
 * "Open in Gallery", handing over the open media's file name so the gallery
 * lands on that one tile. The search is the server's own (q=), so the media
 * is found whatever page it sits on.
 */
export function handGallerySearch(query: string): void {
  handedSearch = query
}

/**
 * Take (and clear) a handed-over search, if one waits. Pager creation
 * consumes it once; the next skin's keep-alive Media view consumes it on
 * every activation instead, since its pager outlives one mount.
 */
export function consumeHandedSearch(): string | null {
  const handed = handedSearch
  handedSearch = null
  return handed
}

/** Chronological direction the server pages in (`order` param). */
export type GalleryOrder = 'newest' | 'oldest'

/**
 * Wire value → i18n key for the gallery filter chips, homed beside the
 * factory that owns the filter state (both skins enumerate this Record
 * with Object.keys and call t() at render; the render-time t() timing
 * follows the TYPE_FILTERS precedent in lib/eventPresentation — a thunk
 * array whose label() defers t() to render, enumerated there by array
 * map, not Object.keys).
 */
export const GALLERY_FILTER_KEYS: Record<GalleryFilter, MessageKey> = {
  ALL: 'gallery.filter.all',
  PHOTO: 'gallery.filter.photos',
  VIDEO: 'gallery.filter.videos',
}

/**
 * Div role=button tile keyboard activation, shared by both gallery skins:
 * Enter/Space press the tile itself. The target guard runs FIRST — a keydown
 * aimed at an inner control (the delete <button>, the download link) keeps
 * its native activation and never bubble-activates the tile (and Space there
 * keeps its native default — no preventDefault before the guard). Space
 * preventDefault on the tile itself stops the page scroll a focused tile
 * would otherwise trigger.
 */
export function galleryTileKeyDown(e: KeyboardEvent, activate: () => void) {
  if (e.target !== e.currentTarget) return
  if (e.key === 'Enter' || e.key === ' ') {
    if (e.key === ' ') e.preventDefault()
    activate()
  }
}

export interface GalleryPagerDeps {
  /** False for a viewer-role session: every delete verb is gated off in the factory too. */
  canDelete?: Accessor<boolean>
  /** A tile opened outside select mode (classic: its local viewer; next: the shared viewerStore). */
  onOpenItem?: (item: GalleryItem) => void
  /** A deleted item left the grid (classic: also closes its local viewer when it showed it). */
  onItemDeleted?: (item: GalleryItem) => void
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  getGallery?: typeof api.getGallery
  deleteMedia?: typeof api.deleteMedia
  deleteMediaBatch?: typeof api.deleteMediaBatch
  setMediaFavorites?: typeof api.setMediaFavorites
  pageSize?: number
  searchDebounceMs?: number
}

export interface GalleryPager {
  items: Accessor<GalleryItem[]>
  setItems: Setter<GalleryItem[]>
  loading: Accessor<boolean>
  loadingMore: Accessor<boolean>
  error: Accessor<string>
  setError: Setter<string>
  filter: Accessor<GalleryFilter>
  setFilter: Setter<GalleryFilter>
  /** Chronological direction (default newest-first, the store order). */
  order: Accessor<GalleryOrder>
  setOrder: Setter<GalleryOrder>
  /** Favorites-only narrowing, composable with filter/search/day/order. */
  favoritesOnly: Accessor<boolean>
  setFavoritesOnly: Setter<boolean>
  query: Accessor<string>
  setQuery: Setter<string>
  searchInput: Accessor<string>
  setSearchInput: Setter<string>
  onSearchInput: (value: string) => void
  /** Reset the search immediately (no debounce) — used by Escape and the clear button. */
  clearSearch: () => void
  page: Accessor<number>
  setPage: Setter<number>
  hasMore: Accessor<boolean>
  total: Accessor<number>
  /** Classic name for the same server total. */
  totalItems: Accessor<number>
  /** Loaded items after the client-side filename filter (the q= fallback half). */
  filteredItems: Accessor<GalleryItem[]>
  visibleItems: Accessor<GalleryItem[]>
  /** Capture-day groups over the filtered items, narrowed to `selectedDay` when one is picked. */
  dayGroups: Accessor<GalleryDayGroup[]>
  captureDays: Accessor<GalleryDayOption[]>
  selectedDay: Accessor<string>
  setSelectedDay: Setter<string>
  selectedIds: Accessor<Set<string>>
  setSelectedIds: Setter<Set<string>>
  selectMode: Accessor<boolean>
  setSelectMode: Setter<boolean>
  toggleSelectMode: () => void
  exitSelectMode: () => void
  toggleSelect: (id: string) => void
  selectAll: () => void
  selectNone: () => void
  allSelected: Accessor<boolean>
  selectedCount: Accessor<number>
  /** A tile press: toggles its selection in select mode, opens it otherwise. */
  openItem: (item: GalleryItem) => void
  handleItemClick: (item: GalleryItem) => void
  loadMore: () => void
  fetchPage: (nextPage: number, append: boolean) => Promise<void>
  canDelete: Accessor<boolean>
  /** Snapshot of the item a delete confirmation is showing (the dialog's target), or null. */
  pendingDelete: Accessor<GalleryItem | null>
  setPendingDelete: Setter<GalleryItem | null>
  /** The id whose single delete is in flight (classic), or null. */
  deleting: Accessor<string | null>
  deleteOneBusy: Accessor<boolean>
  /** Arm the single-delete confirmation against `item` (the next skin's dialog target). */
  deleteOne: (item: GalleryItem) => void
  requestDeleteOne: (item: GalleryItem) => void
  cancelDeleteOne: () => void
  confirmDeleteOne: () => Promise<boolean>
  confirmBatch: Accessor<boolean>
  setConfirmBatch: Setter<boolean>
  batchDeleting: Accessor<boolean>
  /** Open the batch-delete confirmation (the next skin's dialog). */
  deleteBatch: () => void
  requestBatchDelete: () => void
  cancelBatchDelete: () => void
  confirmBatchDelete: () => Promise<boolean>
  /** Download every loaded selected item (the classic select bar's verb). */
  downloadSelected: () => void
  handleBatchDownload: () => void
  /**
   * Set the favorite flag over ids (tile star, viewer star, bulk): optimistic
   * over the loaded rows, reverted with an error banner when the write
   * fails. Resolves whether the write landed.
   */
  setFavorite: (ids: string[], favorite: boolean) => Promise<boolean>
  /** Drop one row locally (a delete that happened in the shell-level viewer). */
  removeItemById: (id: string) => void
  /** Refetch page 0 under the current params, keeping the grid on screen. */
  refresh: () => void
}

export function createGalleryPager(deps: GalleryPagerDeps = {}): GalleryPager {
  const fetchGalleryApi = deps.getGallery ?? api.getGallery
  const deleteMediaApi = deps.deleteMedia ?? api.deleteMedia
  const deleteMediaBatchApi = deps.deleteMediaBatch ?? api.deleteMediaBatch
  const setMediaFavoritesApi = deps.setMediaFavorites ?? api.setMediaFavorites
  const PAGE_SIZE = deps.pageSize ?? GALLERY_PAGE_SIZE
  const debounceMs = deps.searchDebounceMs ?? SEARCH_DEBOUNCE_MS

  const canDelete: Accessor<boolean> = () => deps.canDelete?.() ?? true

  const [items, setItems] = createSignal<GalleryItem[]>([])
  const [loading, setLoading] = createSignal(true)
  const [loadingMore, setLoadingMore] = createSignal(false)
  const [error, setError] = createSignal('')
  const [filter, setFilter] = createSignal<GalleryFilter>('ALL')
  const [order, setOrder] = createSignal<GalleryOrder>('newest')
  const [favoritesOnly, setFavoritesOnly] = createSignal(false)
  const [total, setTotal] = createSignal(0)
  const [hasMore, setHasMore] = createSignal(false)
  const [page, setPage] = createSignal(0)
  const [selectMode, setSelectMode] = createSignal(false)
  const [selectedIds, setSelectedIds] = createSignal<Set<string>>(new Set<string>())
  const [batchDeleting, setBatchDeleting] = createSignal(false)
  // The confirm dialogs' snapshots, taken at open time (the Android viewer's
  // DeleteTarget pattern): a confirm deletes against what it showed, never
  // against whatever the list became while it sat open.
  const [pendingDelete, setPendingDelete] = createSignal<GalleryItem | null>(null)
  const [deleting, setDeleting] = createSignal<string | null>(null)
  const [confirmBatch, setConfirmBatch] = createSignal(false)
  const [selectedDay, setSelectedDay] = createSignal('')
  // Filename search: the box owns searchInput; `query` is the debounced
  // value that both the fetch (q= param, which the server filters on —
  // GallerySearchPolicy) and the client-side filterByQuery (the same rule,
  // keeping a page honest that came back unfiltered) key off.
  // A handed-over search (the viewer's "Open in Gallery") seeds both, so the
  // mount fetch already asks for that one file; taken here, once.
  const handed = consumeHandedSearch()
  const [searchInput, setSearchInput] = createSignal(handed ?? '')
  const [query, setQuery] = createSignal(handed ?? '')
  let searchTimer: ReturnType<typeof setTimeout> | null = null

  function onSearchInput(value: string) {
    setSearchInput(value)
    if (searchTimer) clearTimeout(searchTimer)
    searchTimer = setTimeout(() => setQuery(value), debounceMs)
  }

  function clearSearch() {
    if (searchTimer) {
      clearTimeout(searchTimer)
      searchTimer = null
    }
    setSearchInput('')
    setQuery('')
  }

  onCleanup(() => { if (searchTimer) clearTimeout(searchTimer) })

  // One fetch owner at a time: each fetch takes a generation number, and a
  // superseded fetch (a newer filter/query/page trigger fired while it was
  // in flight) drops its result instead of writing it. Without the guard,
  // two rapid trigger flips raced — type-then-filter, say — and whichever
  // response resolved LAST wrote the grid, so the abandoned request's items
  // could render under the new filter (the header count disagreeing with
  // the query badge). Same shape as RecordingTimeline's day-guard.
  let fetchGeneration = 0
  async function fetchPage(nextPage: number, append: boolean, keepVisible = false) {
    const generation = ++fetchGeneration
    if (append) setLoadingMore(true)
    else if (!keepVisible) setLoading(true)
    setError('')
    try {
      // Untracked reads: the trigger effects below own when fetches fire;
      // the fetch itself only snapshots the current params.
      const { f, q, ord, fav } = untrack(() => ({
        f: filter(), q: query().trim(), ord: order(), fav: favoritesOnly(),
      }))
      const res = await fetchGalleryApi(
        f === 'ALL' ? undefined : f, nextPage, PAGE_SIZE, q || undefined, ord, fav || undefined,
      )
      if (generation !== fetchGeneration) return
      setItems((prev) => (append ? [...prev, ...res.items] : res.items))
      setTotal(res.total)
      setHasMore(res.hasMore)
      setPage(res.page)
    } catch (e: any) {
      if (generation !== fetchGeneration) return
      setError(e?.message || t('gallery.loadFailed'))
    } finally {
      if (generation === fetchGeneration) {
        setLoading(false)
        setLoadingMore(false)
      }
    }
  }

  function loadMore() {
    if (!hasMore() || loading() || loadingMore()) return
    void fetchPage(page() + 1, true)
  }

  /** Page-0 refetch under the current params without blanking the grid (manual refresh, push merge). */
  function refresh() {
    void fetchPage(0, false, true)
  }

  // Filter/order/favorites flips restart from page 0 (and clear the day
  // jump). This effect also performs the mount fetch — the query effect
  // below deliberately skips its first run, so mounting fetches exactly once.
  createEffect(() => {
    filter()
    order()
    favoritesOnly()
    setSelectedDay('')
    void fetchPage(0, false)
  })

  // The debounced query refetches with q= (mount is covered by the filter
  // effect above — only actual query changes fetch here).
  createEffect((prev: string | undefined) => {
    const q = query()
    if (prev !== undefined && q !== prev) void fetchPage(0, false)
    return q
  })

  // One memo per items() change; the day picker reads it from two places in
  // the classic header JSX (the Show gate and the option list).
  const captureDays = createMemo(() => listCaptureDays(items(), Date.now(), localeTag()))

  // The loaded page filtered by the search query first (the client-side
  // half of the q= search), then grouped into capture days, optionally
  // narrowed to the date-jump selection (classic only — the next skin
  // never picks a day, so its groups are the unfiltered set).
  const filteredItems = createMemo(() => {
    const searched = filterByQuery(items(), query())
    // The client mirror of the server `favorite` param: honest even against
    // a server too old to filter (the Android remote gallery's precedent),
    // a no-op duplicate against one that does.
    return favoritesOnly() ? searched.filter((i) => i.favorite) : searched
  })

  const dayGroups = createMemo(() => {
    const groups = groupGalleryByDay(filteredItems(), Date.now(), localeTag())
    const selected = selectedDay()
    return selected ? groups.filter((g) => g.key === selected) : groups
  })

  function toggleSelectMode() {
    setSelectMode(!selectMode())
    setSelectedIds(new Set<string>())
  }

  function exitSelectMode() {
    setSelectMode(false)
    setSelectedIds(new Set<string>())
  }

  function toggleSelect(id: string) {
    setSelectedIds((prev) => {
      const next = new Set(prev)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  }

  function selectAll() {
    setSelectedIds(new Set<string>(items().map((i) => i.id)))
  }

  function selectNone() {
    setSelectedIds(new Set<string>())
  }

  const selectedCount = () => selectedIds().size
  const allSelected = () => items().length > 0 && selectedIds().size === items().length

  function openItem(item: GalleryItem) {
    if (selectMode()) {
      toggleSelect(item.id)
      return
    }
    deps.onOpenItem?.(item)
  }

  function deleteOne(item: GalleryItem) {
    if (!canDelete()) return
    setPendingDelete(item)
  }

  function cancelDeleteOne() {
    setPendingDelete(null)
  }

  async function confirmDeleteOne(): Promise<boolean> {
    const item = pendingDelete()
    if (!item || deleting() !== null || !canDelete()) return false
    setDeleting(item.id)
    try {
      await deleteMediaApi(item.id)
      setItems((prev) => prev.filter((i) => i.id !== item.id))
      setTotal((n) => Math.max(0, n - 1))
      deps.onItemDeleted?.(item)
      return true
    } catch (e: any) {
      setError(e?.message || t('gallery.deleteFailed'))
      return false
    } finally {
      setDeleting(null)
      setPendingDelete(null)
    }
  }

  function deleteBatch() {
    if (selectedIds().size === 0 || batchDeleting() || !canDelete()) return
    setConfirmBatch(true)
  }

  function cancelBatchDelete() {
    setConfirmBatch(false)
  }

  async function confirmBatchDelete(): Promise<boolean> {
    const ids = [...selectedIds()]
    if (ids.length === 0 || batchDeleting() || !canDelete()) return false
    setBatchDeleting(true)
    setError('')
    let deleted = 0
    let fullyDeleted = false
    try {
      await deleteMediaBatchApi(ids)
      const idSet = new Set(ids)
      setItems((prev) => prev.filter((i) => !idSet.has(i.id)))
      deleted = ids.length
      fullyDeleted = true
    } catch {
      // The batch endpoint failed: fall back per item (classic semantics).
      // Each success leaves the grid on its own; the failures stay, counted
      // into the partial-failure banner below.
      setError(t('gallery.batchFailed'))
      let failed = 0
      for (const id of ids) {
        try {
          await deleteMediaApi(id)
          setItems((prev) => prev.filter((i) => i.id !== id))
          deleted++
        } catch {
          failed++
        }
      }
      if (failed > 0) setError(t('gallery.batchPartial', { count: failed }))
      fullyDeleted = failed === 0
    } finally {
      if (deleted > 0) setTotal((n) => Math.max(0, n - deleted))
      setSelectedIds(new Set<string>())
      setBatchDeleting(false)
      setConfirmBatch(false)
    }
    return fullyDeleted
  }

  function downloadSelected() {
    const selected = items().filter((i) => selectedIds().has(i.id))
    for (const item of selected) {
      downloadUrl(item.downloadUrl, item.fileName)
    }
  }

  async function setFavorite(ids: string[], favorite: boolean): Promise<boolean> {
    if (!canDelete()) return false
    const idList = [...new Set(ids)]
    if (idList.length === 0) return false
    const snapshot = items()
    // Optimistic over the loaded rows: the star answers the tap instantly;
    // a failed write (throw or HTTP-200 success:false payload) reverts the
    // snapshot and reports through the same error banner as deletes.
    setItems((prev) => prev.map((i) => (idList.includes(i.id) ? { ...i, favorite } : i)))
    try {
      const res = await setMediaFavoritesApi(idList, favorite)
      if (!res.success) throw new Error(res.error || t('gallery.favoriteFailed'))
      return true
    } catch (e: any) {
      setItems(snapshot)
      setError(e?.message || t('gallery.favoriteFailed'))
      return false
    }
  }

  function removeItemById(id: string) {
    if (!untrack(() => items()).some((i) => i.id === id)) return
    setItems((prev) => prev.filter((i) => i.id !== id))
    setTotal((n) => Math.max(0, n - 1))
    setSelectedIds((prev) => {
      if (!prev.has(id)) return prev
      const next = new Set(prev)
      next.delete(id)
      return next
    })
  }

  return {
    items, setItems,
    loading, loadingMore,
    error, setError,
    filter, setFilter,
    order, setOrder,
    favoritesOnly, setFavoritesOnly,
    query, setQuery,
    searchInput, setSearchInput, onSearchInput, clearSearch,
    page, setPage,
    hasMore,
    total,
    totalItems: total,
    filteredItems,
    visibleItems: filteredItems,
    dayGroups,
    captureDays,
    selectedDay, setSelectedDay,
    selectedIds, setSelectedIds,
    selectMode, setSelectMode, toggleSelectMode, exitSelectMode,
    toggleSelect,
    selectAll, selectNone, allSelected, selectedCount,
    openItem,
    handleItemClick: openItem,
    loadMore,
    fetchPage,
    canDelete,
    pendingDelete, setPendingDelete,
    deleting,
    deleteOneBusy: () => deleting() !== null,
    deleteOne,
    requestDeleteOne: deleteOne,
    cancelDeleteOne,
    confirmDeleteOne,
    confirmBatch, setConfirmBatch,
    batchDeleting,
    deleteBatch,
    requestBatchDelete: deleteBatch,
    cancelBatchDelete,
    confirmBatchDelete,
    downloadSelected,
    handleBatchDownload: downloadSelected,
    setFavorite,
    removeItemById,
    refresh,
  }
}
