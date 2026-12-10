import { For, Show } from 'solid-js'
import type { NextState } from '../NextState'
import type { GalleryFilter } from '../../../types'
import { createGalleryPager } from '../../../hooks/useGalleryPager'
import { openMedia } from '../../../lib/viewerStore'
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

  return (
    <div class="nx-view">
      <div class="nx-view-inner nx-media">
        {/* Toolbar */}
        <div class="nx-media-toolbar">
          <Segmented
            options={[
              { value: 'ALL', label: t('gallery.filter.all') },
              { value: 'PHOTO', label: t('gallery.filter.photos') },
              { value: 'VIDEO', label: t('gallery.filter.videos') },
            ]}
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
                          onKeyDown={(e) => { if (e.key === 'Enter' || e.key === ' ') pager.openItem(item) }}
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
