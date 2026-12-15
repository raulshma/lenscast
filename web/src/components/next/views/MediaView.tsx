import { createEffect, createSignal, For, on, onCleanup, Show } from 'solid-js'
import type { NextState } from '../NextState'
import type { GalleryFilter } from '../../../types'
import {
  createGalleryPager,
  GALLERY_FILTER_KEYS,
  galleryTileKeyDown,
  type GalleryOrder,
  type GalleryPagerDeps,
} from '../../../hooks/useGalleryPager'
import {
  openMedia,
  openMediaList,
  registerViewerChangeHandler,
  toViewerMedia,
  viewerTarget,
} from '../../../lib/viewerStore'
import { closeGalleryRoute } from '../../../lib/galleryReturn'
import { focusGallerySearch, restoreGallerySearchFocus } from '../../../lib/galleryFocus'
import { consumeHandedSearch } from '../../../hooks/useGalleryPager'
import { hashRouter } from '../../../lib/router'
import { dayGroupLabel, formatTime, t, tCount } from '../../../lib/i18n'
import { formatFileSize, formatDuration } from '../../../lib/format'
import { galleryDensityStore, type GalleryDensity } from '../../../lib/galleryDensity'
import { IconPhoto, IconFilm, IconSearch, IconTrash, IconCheck, IconStar, IconDownload, IconRefresh, IconClose } from '../../icons'
import { Panel, Segmented, Select, Button, Badge, Empty, Skeleton, Spinner, ConfirmDialog } from '../ui'

/**
 * The media browser, built for the console (the classic Gallery overlay
 * stays with the classic shell): type/favorites filters, chronological or
 * day-jump narrowed, debounced filename search, sort order, grid density,
 * day-grouped thumbnail grid with star/download/trash tile actions,
 * multi-select with bulk favorite/download/delete, sentinel paging, and a
 * freshness pill fed by the status stream's media signal. Tiles open the
 * shared media viewer (lib/viewerStore) with the loaded filtered list as
 * its navigation snapshot — the same overlay `#/media/<id>` deep links
 * target. A viewer-role session can browse, select, and download; every
 * write (delete, favorite) stays operator-only, in the factory and here.
 *
 * Behavior lives in hooks/useGalleryPager (the useCameraControls factory
 * pattern): paging/generation guard, search, selection, deletes, and the
 * favorite write. This file is the next thin skin: toolbar/grid markup,
 * the ConfirmDialog presentation, shell wiring (keep-alive activation,
 * viewer-change sync, push freshness), and Escape.
 *
 * The shell keeps this view mounted (hidden) after its first visit, so
 * pager/scroll/selection survive view switches; the handlers below gate
 * on the route so a hidden view never answers a key.
 */
export default function MediaView(props: { state: NextState }) {
  const state = props.state
  const pagerDeps: GalleryPagerDeps = {
    canDelete: () => !state.isViewer(),
  }
  const pager = createGalleryPager(pagerDeps)
  // Assigned after creation so the open can snapshot the pager's own
  // visible rows (filtered + day-narrowed, loaded only) as the viewer's
  // navigation context — full rows, so no fallback synthesis downstream.
  pagerDeps.onOpenItem = (item) => {
    const rows = pager.dayGroups().flatMap((g) => g.items)
    const index = rows.findIndex((r) => r.id === item.id)
    if (index >= 0) openMediaList(rows.map(toViewerMedia), index)
    else openMedia(item.id, { type: item.type, fileName: item.fileName })
  }

  // Viewer-originated writes sync the grid: delete drops the row, favorite
  // flips the flag — the shell-level viewer never touches the pager itself.
  registerViewerChangeHandler((change) => {
    if (change.kind === 'deleted') pager.removeItemById(change.id)
    else pager.setItems((prev) => prev.map((i) => (i.id === change.id ? { ...i, favorite: change.favorite } : i)))
  })
  onCleanup(() => registerViewerChangeHandler(null))

  // Keep-alive activation: a handed-over search (the viewer's "Open in
  // Gallery") lands when the route becomes Media, not only at pager
  // creation — a long-lived pager must take it per activation.
  let prevRouteName: string | undefined
  createEffect(() => {
    const name = hashRouter().route().name
    const prev = prevRouteName
    prevRouteName = name
    if (name !== 'media' || prev === undefined || prev === 'media') return
    const handed = consumeHandedSearch()
    if (handed) {
      pager.setSearchInput(handed)
      pager.setQuery(handed)
    }
  })

  // Escape leaves the Media view — the classic overlay's chain carried over
  // to a route: a surface above owns the key first (a dialog's scrim, the
  // shortcuts help, the open lightbox — its own listener closes that), then
  // an active select mode is left, then an active search is cleared with
  // focus kept in the box, and only then does Escape close the gallery back
  // to the screen it was opened from (issue #41). The route gate keeps the
  // hidden keep-alive mount from answering keys on other views.
  createEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      if (hashRouter().route().name !== 'media') return
      if (document.querySelector('.nx-modal-scrim, .shortcuts-modal')) return
      if (viewerTarget() != null) return
      e.preventDefault()
      if (pager.selectMode()) {
        pager.exitSelectMode()
        return
      }
      if (pager.searchInput()) {
        pager.clearSearch()
        focusGallerySearch()
        return
      }
      closeGalleryRoute()
    }
    document.addEventListener('keydown', onKeyDown)
    onCleanup(() => document.removeEventListener('keydown', onKeyDown))
  })

  // The lightbox closed over this view: a search under way takes the box
  // back so the next query can be typed (the classic gallery's closeViewer
  // rule). An empty box leaves the viewer's own focus return — the tile —
  // standing, so G stays a toggle rather than a keystroke in the box.
  // "Open in Gallery" navigates away as the viewer closes: the route check
  // keeps this from focusing a view that is leaving.
  createEffect(on(viewerTarget, (target, previous) => {
    if (!previous || target) return
    if (hashRouter().route().name !== 'media') return
    restoreGallerySearchFocus(pager.searchInput())
  }, { defer: true }))

  // Grid density: a persisted display pref, held in a signal the grid
  // classes read (the store itself is the localStorage-shaped singleton).
  const densityStore = galleryDensityStore()
  const [density, setDensity] = createSignal<GalleryDensity>(densityStore.get())
  const onDensityChange = (v: string) => {
    const next = v as GalleryDensity
    setDensity(next)
    densityStore.set(next)
  }

  // Freshness (Q19): the status stream carries (mediaCount,
  // latestMediaTimestamp) every second. While this view is mounted, a pair
  // whose latestMediaTimestamp rose past the baseline means new captures:
  // merge silently only when safe (scrolled to the top, nothing selected,
  // viewer closed, nothing in flight, no debounce pending), else count up
  // a pill. Count-only drops (deletes elsewhere) re-baseline quietly — a
  // "new" pill for removals would misname itself. Manual refresh merges
  // unconditionally and resets the baseline.
  let rootEl: HTMLDivElement | undefined
  const [pendingNew, setPendingNew] = createSignal(0)
  let baselineCount: number | null = null
  let baselineLatest = 0
  let baselineSet = false

  const gridAtTop = () => {
    if (!rootEl) return true
    // The scroller is this view's own root (.nx-view carries the overflow —
    // verified on device; the shell containers around it do not scroll).
    // Fall back to the shell scrollers for a root too short to scroll.
    const candidates = [
      rootEl,
      rootEl.closest<HTMLElement>('.nx-main, .nx-monitor-body'),
    ]
    const scroller = candidates.find((el) => el && el.scrollHeight > el.clientHeight)
    return !scroller || scroller.scrollTop <= 8
  }

  const mergeNow = () => {
    setPendingNew(0)
    const s = state.status()
    if (s) {
      baselineCount = s.mediaCount
      baselineLatest = s.latestMediaTimestamp
      baselineSet = true
    }
    pager.refresh()
  }

  createEffect(() => {
    const s = state.status()
    if (!s) return
    if (!baselineSet) {
      baselineCount = s.mediaCount
      baselineLatest = s.latestMediaTimestamp
      baselineSet = true
      return
    }
    if (s.latestMediaTimestamp > baselineLatest) {
      const safe = gridAtTop()
        && !pager.selectMode()
        && !viewerTarget()
        && !pager.loading()
        && !pager.loadingMore()
        && pager.pendingDelete() === null
        && !pager.batchDeleting()
        && pager.searchInput() === pager.query()
      if (safe) {
        mergeNow()
      } else {
        setPendingNew(Math.max(1, s.mediaCount - (baselineCount ?? s.mediaCount)))
      }
    } else if (baselineCount !== null && s.mediaCount < baselineCount && s.latestMediaTimestamp === baselineLatest) {
      baselineCount = s.mediaCount
    }
  })

  // Sentinel paging: an end-of-list marker auto-loads the next page while
  // conditions allow; an error pauses it and the retry row below takes over
  // (no automatic retry loop). The observer is rebuilt whenever a tracked
  // condition flips, so the marker that matters is always the live one.
  let sentinelEl: HTMLDivElement | undefined
  createEffect(() => {
    const groups = pager.dayGroups().length
    const ready = pager.hasMore() && !pager.loading() && !pager.loadingMore() && !pager.error()
    if (!ready || groups === 0 || !sentinelEl || typeof IntersectionObserver === 'undefined') return
    const io = new IntersectionObserver((entries) => {
      if (entries.some((entry) => entry.isIntersecting)) pager.loadMore()
    }, { rootMargin: '400px' })
    io.observe(sentinelEl)
    onCleanup(() => io.disconnect())
  })

  const bulkFavoriteTarget = (): boolean => {
    const selected = pager.items().filter((i) => pager.selectedIds().has(i.id))
    return !(selected.length > 0 && selected.every((i) => i.favorite))
  }

  const clearSearchAndRefocus = () => {
    pager.clearSearch()
    focusGallerySearch()
  }

  return (
    <div class="nx-view" ref={(el) => { rootEl = el }}>
      <div class="nx-view-inner nx-media">
        {/* Toolbar */}
        <div class="nx-media-toolbar">
          <Show when={!pager.selectMode()}>
            <Segmented
              options={Object.keys(GALLERY_FILTER_KEYS).map((key) => ({
                value: key,
                label: t(GALLERY_FILTER_KEYS[key as GalleryFilter]),
              }))}
              value={pager.filter()}
              onChange={(v) => pager.setFilter(v as GalleryFilter)}
              ariaLabel={t('gallery.typeFilterAria')}
            />
          </Show>
          <div class="nx-media-search">
            <IconSearch size={14} />
            <input
              id="gallery-search-input"
              class="nx-input nx-input-sm nx-media-search-input"
              placeholder={t('gallery.searchPlaceholder')}
              aria-label={t('gallery.searchPlaceholder')}
              value={pager.searchInput()}
              onInput={(e) => pager.onSearchInput(e.currentTarget.value)}
            />
            <Show when={pager.searchInput()}>
              <button
                type="button"
                class="nx-media-search-clear"
                aria-label={t('gallery.clearSearch')}
                data-tooltip={t('gallery.clearSearch')}
                onClick={clearSearchAndRefocus}
              >
                <IconClose size={12} />
              </button>
            </Show>
          </div>
          <Show when={!pager.selectMode()}>
            <Button
              size="sm"
              variant={pager.favoritesOnly() ? 'toggled' : 'secondary'}
              ariaPressed={pager.favoritesOnly()}
              onClick={() => pager.setFavoritesOnly(!pager.favoritesOnly())}
            >
              <IconStar size={13} />
              {t('gallery.favoritesOnly')}
            </Button>
            <Show when={pager.captureDays().length > 1}>
              <Select
                small
                value={pager.selectedDay()}
                ariaLabel={t('gallery.jumpDay')}
                options={() => [
                  { value: '', label: t('gallery.allDays') },
                  ...pager.captureDays().map((day) => ({ value: day.key, label: dayGroupLabel(day.label) })),
                ]}
                onChange={(v) => pager.setSelectedDay(v)}
              />
            </Show>
            <Segmented
              options={[
                { value: 'newest', label: t('gallery.orderNewest') },
                { value: 'oldest', label: t('gallery.orderOldest') },
              ]}
              value={pager.order()}
              onChange={(v) => pager.setOrder(v as GalleryOrder)}
              ariaLabel={t('gallery.orderAria')}
            />
            <Segmented
              options={[
                { value: 's', label: t('gallery.densitySmall') },
                { value: 'm', label: t('gallery.densityMedium') },
                { value: 'l', label: t('gallery.densityLarge') },
              ]}
              value={density()}
              onChange={onDensityChange}
              ariaLabel={t('gallery.densityAria')}
            />
          </Show>
          <div class="nx-media-toolbar-actions">
            <span class="nx-media-count">{tCount('gallery.count', pager.total())}</span>
            <Show when={!pager.selectMode()}>
              <Button
                size="sm"
                variant="ghost"
                icon
                ariaLabel={t('gallery.refresh')}
                tooltip={t('gallery.refresh')}
                onClick={mergeNow}
              >
                <IconRefresh size={14} />
              </Button>
            </Show>
            <Button
              size="sm"
              variant={pager.selectMode() ? 'toggled' : 'secondary'}
              ariaPressed={pager.selectMode()}
              onClick={pager.toggleSelectMode}
              ariaLabel={t('gallery.selectMultiple')}
            >
              {t('gallery.selectMultiple')}
            </Button>
          </div>
        </div>

        {/* Select-mode bar: curation verbs while the browse controls hide. */}
        <Show when={pager.selectMode()}>
          <div class="nx-media-selectbar" role="toolbar" aria-label={t('gallery.selectMultiple')}>
            <Button
              size="sm"
              variant="secondary"
              onClick={() => (pager.allSelected() ? pager.selectNone() : pager.selectAll())}
            >
              {pager.allSelected() ? t('gallery.deselectAll') : t('gallery.selectAll')}
            </Button>
            <Badge tone={pager.selectedCount() > 0 ? 'accent' : 'neutral'} mono>
              {tCount('gallery.selected', pager.selectedCount())}
            </Badge>
            <Show when={pager.canDelete()}>
              <Button
                size="sm"
                variant="secondary"
                disabled={pager.selectedCount() === 0}
                onClick={() => void pager.setFavorite([...pager.selectedIds()], bulkFavoriteTarget())}
              >
                <IconStar size={13} />
                {bulkFavoriteTarget() ? t('viewer.favorite') : t('viewer.unfavorite')}
              </Button>
            </Show>
            <Button
              size="sm"
              variant="secondary"
              disabled={pager.selectedCount() === 0}
              onClick={pager.downloadSelected}
            >
              <IconDownload size={13} />
              {t('gallery.download')}
            </Button>
            <Show when={pager.canDelete()}>
              <Button
                size="sm"
                variant="danger-soft"
                disabled={pager.selectedCount() === 0 || pager.batchDeleting()}
                onClick={pager.deleteBatch}
                ariaLabel={t('common.delete')}
              >
                <IconTrash size={14} />
                {t('common.delete')}
              </Button>
            </Show>
            <Button size="sm" variant="ghost" icon ariaLabel={t('common.cancel')} onClick={pager.exitSelectMode}>
              <IconClose size={14} />
            </Button>
          </div>
        </Show>

        <Show when={pendingNew() > 0}>
          <div class="nx-media-newpill">
            <Button size="sm" variant="primary" onClick={mergeNow}>
              {tCount('gallery.newCaptures', pendingNew())}
            </Button>
          </div>
        </Show>

        <Show when={pager.error()}>
          <div class="nx-banner nx-banner-danger" role="alert">
            <span>{pager.error()}</span>
            <Button size="sm" variant="danger-soft" onClick={mergeNow}>
              {t('gallery.retry')}
            </Button>
          </div>
        </Show>

        {/* Body */}
        <Show when={!pager.loading()} fallback={
          <div class={`nx-media-grid nx-media-grid-density-${density()} nx-media-grid-skeleton`}>
            <For each={[0, 1, 2, 3, 4, 5, 6, 7]}>{() => <Skeleton h="140px" />}</For>
          </div>
        }>
          <Show when={pager.dayGroups().length > 0} fallback={
            <Panel>
              <Show when={pager.query().trim()} fallback={
                <Show when={pager.favoritesOnly()} fallback={
                  <Empty
                    title={t('gallery.emptyTitle')}
                    hint={t('gallery.emptyHint')}
                    icon={<IconPhoto size={28} />}
                  />
                }>
                  <Empty
                    title={t('gallery.favoritesEmptyTitle')}
                    hint={t('gallery.favoritesEmptyHint')}
                    icon={<IconStar size={28} />}
                  />
                </Show>
              }>
                <Empty
                  title={t('gallery.noMatches', { query: pager.query().trim() })}
                  hint={t('gallery.noMatchesHint')}
                  icon={<IconSearch size={28} />}
                />
              </Show>
            </Panel>
          }>
            <For each={pager.dayGroups()}>
              {(group, dayIdx) => (
                <section class="nx-media-day">
                  <div class="nx-media-day-head">
                    <span class="nx-media-day-label">{dayGroupLabel(group.label)}</span>
                    <span class="nx-media-day-count nx-mono">{group.items.length}</span>
                    <span class="nx-section-rule" />
                  </div>
                  <div class={`nx-media-grid nx-media-grid-density-${density()}`}>
                    <For each={group.items}>
                      {(item, itemIdx) => (
                        <div
                          class="nx-tile"
                          classList={{
                            'nx-tile-selected': pager.selectMode() && pager.selectedIds().has(item.id),
                            'nx-tile-selectable': pager.selectMode(),
                          }}
                          role="button"
                          tabindex={0}
                          onClick={() => pager.openItem(item)}
                          onKeyDown={(e) => galleryTileKeyDown(e, () => pager.openItem(item))}
                        >
                          <div class="nx-tile-media">
                            <img
                              class="nx-tile-thumb"
                              src={item.thumbnailUrl}
                              alt={item.fileName}
                              width={480}
                              height={360}
                              loading={dayIdx() === 0 && itemIdx() === 0 ? 'eager' : 'lazy'}
                              fetchpriority={dayIdx() === 0 && itemIdx() === 0 ? 'high' : undefined}
                            />
                            <Show when={item.type === 'VIDEO'}>
                              <span class="nx-tile-badge nx-mono">
                                <IconFilm size={10} />
                                {formatDuration(item.durationMs)}
                              </span>
                            </Show>
                            <Show when={!pager.selectMode() && pager.canDelete()}>
                              <button
                                type="button"
                                class="nx-tile-star"
                                classList={{ 'nx-tile-star-active': item.favorite }}
                                aria-label={t(item.favorite ? 'viewer.unfavorite' : 'viewer.favorite')}
                                aria-pressed={item.favorite}
                                data-tooltip={t(item.favorite ? 'viewer.unfavorite' : 'viewer.favorite')}
                                onClick={(e) => { e.stopPropagation(); void pager.setFavorite([item.id], !item.favorite) }}
                              >
                                <IconStar size={13} />
                              </button>
                            </Show>
                            <Show when={!pager.selectMode() && !pager.canDelete() && item.favorite}>
                              <span class="nx-tile-star nx-tile-star-active" role="img" aria-label={t('viewer.favorite')}>
                                <IconStar size={13} />
                              </span>
                            </Show>
                            <Show when={pager.canDelete() && !pager.selectMode()}>
                              <button
                                type="button"
                                class="nx-tile-delete"
                                data-tooltip={t('common.delete')}
                                aria-label={t('common.delete')}
                                onClick={(e) => { e.stopPropagation(); pager.deleteOne(item) }}
                              >
                                <IconTrash size={13} />
                              </button>
                            </Show>
                          </div>
                          <Show when={pager.selectMode() && pager.selectedIds().has(item.id)}>
                            <span class="nx-tile-check">
                              <IconCheck size={14} />
                            </span>
                          </Show>
                          <Show when={pager.selectMode() && !pager.selectedIds().has(item.id)}>
                            <span class="nx-tile-check-empty" />
                          </Show>
                          <div class="nx-tile-meta">
                            <div class="nx-tile-name-row">
                              <span class="nx-tile-name" title={item.fileName}>{item.fileName}</span>
                              <Show when={!pager.selectMode()}>
                                <a
                                  class="nx-tile-download"
                                  href={item.downloadUrl}
                                  download=""
                                  aria-label={t('gallery.download')}
                                  data-tooltip={t('gallery.download')}
                                  onClick={(e) => e.stopPropagation()}
                                >
                                  <IconDownload size={13} />
                                </a>
                              </Show>
                            </div>
                            <span class="nx-tile-sub nx-mono">
                              <span>{formatTime(new Date(item.timestamp), { hour: '2-digit', minute: '2-digit' })}</span>
                              <Show when={item.fileSizeBytes > 0}>
                                <span>{formatFileSize(item.fileSizeBytes)}</span>
                              </Show>
                            </span>
                          </div>
                        </div>
                      )}
                    </For>
                  </div>
                </section>
              )}
            </For>

            <div class="nx-media-sentinel" ref={(el) => { sentinelEl = el }} aria-hidden="true" />

            <Show when={pager.loadingMore()}>
              <div class="nx-media-more"><Spinner small /></div>
            </Show>

            {/* The manual row survives only as the error retry: auto-retrying
                a failed page fetch from the sentinel would loop against a
                struggling device. */}
            <Show when={pager.error() && pager.hasMore() && pager.items().length > 0}>
              <div class="nx-media-more">
                <Button variant="secondary" size="sm" onClick={pager.loadMore}>
                  {t('gallery.loadMore', { count: Math.max(0, pager.total() - pager.items().length) })}
                </Button>
              </div>
            </Show>
          </Show>
        </Show>
      </div>

      <ConfirmDialog
        open={pager.pendingDelete() !== null}
        title={t('common.delete')}
        message={t('gallery.deleteOneConfirm', { name: pager.pendingDelete()?.fileName ?? '' })}
        danger
        busy={pager.deleteOneBusy()}
        onConfirm={pager.confirmDeleteOne}
        onClose={pager.cancelDeleteOne}
      />
      <ConfirmDialog
        open={pager.confirmBatch()}
        title={t('common.delete')}
        message={tCount('gallery.deleteConfirm', pager.selectedIds().size)}
        danger
        busy={pager.batchDeleting()}
        onConfirm={pager.confirmBatchDelete}
        onClose={pager.cancelBatchDelete}
      />
    </div>
  )
}
