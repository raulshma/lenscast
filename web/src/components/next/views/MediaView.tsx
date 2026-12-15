import { createEffect, For, on, onCleanup, Show } from 'solid-js'
import type { NextState } from '../NextState'
import type { GalleryFilter } from '../../../types'
import { createGalleryPager, GALLERY_FILTER_KEYS, galleryTileKeyDown } from '../../../hooks/useGalleryPager'
import { openMedia, viewerTarget } from '../../../lib/viewerStore'
import { closeGalleryRoute } from '../../../lib/galleryReturn'
import { focusGallerySearch, restoreGallerySearchFocus } from '../../../lib/galleryFocus'
import { hashRouter } from '../../../lib/router'
import { dayGroupLabel, formatTime, t, tCount } from '../../../lib/i18n'
import { formatFileSize, formatDuration } from '../../../lib/format'
import { IconPhoto, IconFilm, IconSearch, IconTrash, IconCheck } from '../../icons'
import { Panel, Segmented, TextInput, Button, Badge, Empty, Skeleton, Spinner, ConfirmDialog } from '../ui'

/**
 * The media browser, built for the console (the classic Gallery overlay
 * stays with the classic shell): filter chips, debounced filename search,
 * day-grouped thumbnail grid, multi-select + batch delete, paged loading.
 * Tiles open the shared media viewer (lib/viewerStore) — the same overlay
 * `#/media/<id>` deep links target. A viewer-role session can browse and
 * download but every delete control is hidden.
 *
 * Behavior lives in hooks/useGalleryPager (the useCameraControls factory
 * pattern) — including the classic fetch-generation guard and per-item
 * batch-delete fallback this view previously lacked. This file is the next
 * thin skin: toolbar/grid markup and the ConfirmDialog presentation.
 */
export default function MediaView(props: { state: NextState }) {
  const state = props.state
  const pager = createGalleryPager({
    canDelete: () => !state.isViewer(),
    onOpenItem: (item) => openMedia(item.id, { type: item.type, fileName: item.fileName }),
  })

  // Escape leaves the Media view — the classic overlay's chain carried over
  // to a route: a surface above owns the key first (a dialog's scrim, the
  // shortcuts help, the open lightbox — its own listener closes that), then
  // an active select mode is left, then an active search is cleared with
  // focus kept in the box, and only then does Escape close the gallery back
  // to the screen it was opened from (issue #41).
  createEffect(() => {
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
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

  return (
    <div class="nx-view">
      <div class="nx-view-inner nx-media">
        {/* Toolbar */}
        <div class="nx-media-toolbar">
          <Segmented
            options={Object.keys(GALLERY_FILTER_KEYS).map((key) => ({
              value: key,
              label: t(GALLERY_FILTER_KEYS[key as GalleryFilter]),
            }))}
            value={pager.filter()}
            onChange={(v) => pager.setFilter(v as GalleryFilter)}
            ariaLabel={t('gallery.jumpDay')}
          />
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
          </div>
          <div class="nx-media-toolbar-actions">
            <span class="nx-media-count">{tCount('gallery.count', pager.total())}</span>
            <Show when={pager.canDelete()}>
              <Button
                size="sm"
                variant={pager.selectMode() ? 'toggled' : 'secondary'}
                onClick={pager.toggleSelectMode}
                ariaLabel={t('gallery.selectMultiple')}
              >
                {t('gallery.selectMultiple')}
              </Button>
              <Show when={pager.selectMode()}>
                <Badge tone={pager.selectedCount() > 0 ? 'accent' : 'neutral'} mono>
                  {tCount('gallery.selected', pager.selectedCount())}
                </Badge>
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
            </Show>
          </div>
        </div>

        <Show when={pager.error()}>
          <div class="nx-banner nx-banner-danger" role="alert">{pager.error()}</div>
        </Show>

        {/* Body */}
        <Show when={!pager.loading()} fallback={
          <div class="nx-media-grid nx-media-grid-skeleton">
            <For each={[0, 1, 2, 3, 4, 5, 6, 7]}>{() => <Skeleton h="140px" />}</For>
          </div>
        }>
          <Show when={pager.dayGroups().length > 0} fallback={
            <Panel>
              <Empty
                title={t('gallery.emptyTitle')}
                hint={t('gallery.emptyHint')}
                icon={<IconPhoto size={28} />}
              />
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
                  <div class="nx-media-grid">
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
                            <Show when={pager.canDelete()}>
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
                          <div class="nx-tile-meta">
                            <span class="nx-tile-name" title={item.fileName}>{item.fileName}</span>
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

            <Show when={pager.hasMore()}>
              <div class="nx-media-more">
                <Button variant="secondary" size="sm" loading={pager.loadingMore()} onClick={pager.loadMore}>
                  {t('gallery.loadMore', { count: Math.max(0, pager.total() - pager.items().length) })}
                </Button>
              </div>
            </Show>
            <Show when={pager.loadingMore()}>
              <div class="nx-media-more"><Spinner small /></div>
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
