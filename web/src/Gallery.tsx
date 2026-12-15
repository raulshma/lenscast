import { createSignal, createEffect, For, Show, onCleanup } from 'solid-js'
import type { GalleryItem, GalleryFilter } from './types'
import { toViewerMedia } from './lib/viewerStore'
import { MediaViewer } from './components/MediaViewer'
import { createGalleryPager, GALLERY_FILTER_KEYS, galleryTileKeyDown } from './hooks/useGalleryPager'
import { focusGallerySearch, restoreGallerySearchFocus } from './lib/galleryFocus'
import { dayGroupLabel, t, tCount } from './lib/i18n'
import { formatDateLabel, formatFileSize, formatDuration } from './lib/format'

/**
 * The classic gallery overlay — thin skin over hooks/useGalleryPager (the
 * useCameraControls factory pattern): paging/generation-guarded fetching,
 * search debounce, day grouping, selection and both delete flows live in
 * the factory; this file keeps the overlay markup, the local media viewer,
 * the native confirm() prompts (its dialog presentation — the next skin
 * uses ConfirmDialog against the same pager confirm verbs), and Escape.
 */

export default function Gallery(props: {
  onClose: () => void
  readOnly?: () => boolean
  /** True while a higher overlay (shortcuts help, the shared media viewer) owns Escape. */
  overlayActive?: () => boolean
  /** When the gallery is mounted as a view (next UI Media view), not an overlay:
      no header × — the icon rail is the way out. */
  hideClose?: boolean
}) {
  const [viewer, setViewer] = createSignal<GalleryItem | null>(null)
  // A viewer-role session hides the delete controls; downloads (reads) stay.
  const pager = createGalleryPager({
    canDelete: () => props.readOnly?.() !== true,
    onOpenItem: (item) => setViewer(item),
    onItemDeleted: (item) => {
      if (viewer()?.id === item.id) setViewer(null)
    },
  })

  async function handleDelete(item: GalleryItem, e: Event) {
    e.stopPropagation()
    if (pager.deleting() || !pager.canDelete()) return
    if (!confirm(t('gallery.deleteOneConfirm', { name: item.fileName }))) return
    pager.deleteOne(item)
    await pager.confirmDeleteOne()
  }

  async function handleBatchDelete() {
    if (pager.selectedIds().size === 0 || pager.batchDeleting()) return
    if (!confirm(tCount('gallery.deleteConfirm', pager.selectedIds().size))) return
    await pager.confirmBatchDelete()
  }

  // Closing the lightbox hands focus back the way the user came (issue #41):
  // a search under way gets the search box so the next query can be typed;
  // otherwise the viewer's own focus return (the tile) stands, keeping G a
  // toggle rather than a keystroke in the box.
  function closeViewer() {
    setViewer(null)
    restoreGallerySearchFocus(pager.searchInput())
  }

  function handleKeyDown(e: KeyboardEvent) {
    if (e.key !== 'Escape') return
    // A higher overlay (shortcuts help, the shared media viewer) owns
    // Escape first — the gallery only handles it when none is up.
    if (props.overlayActive?.() === true) return
    e.preventDefault()
    if (pager.selectMode()) {
      pager.exitSelectMode()
    } else if (viewer()) {
      closeViewer()
    } else if (pager.searchInput()) {
      pager.clearSearch()
      focusGallerySearch()
    } else {
      props.onClose()
    }
  }

  createEffect(() => {
    document.addEventListener('keydown', handleKeyDown)
    onCleanup(() => document.removeEventListener('keydown', handleKeyDown))
  })

  return (
    <div class="gallery-overlay">
      {/* Header */}
      <div class="gallery-header">
        <div class="flex items-center gap-3">
          <h2>{t('gallery.title')}</h2>
          <span class="gallery-count">
            {pager.query().trim() ? t('gallery.countFiltered', { filtered: pager.filteredItems().length, total: pager.items().length }) : tCount('gallery.count', pager.items().length)}
          </span>
        </div>
        <div class="gallery-header-actions">
          <Show when={!pager.selectMode()}>
            <Show when={pager.captureDays().length > 1}>
              <select
                class="field-select gallery-day-select"
                title={t('gallery.jumpDay')}
                value={pager.selectedDay()}
                onChange={(e) => pager.setSelectedDay(e.currentTarget.value)}
              >
                <option value="">{t('gallery.allDays')}</option>
                <For each={pager.captureDays()}>
                  {(day) => <option value={day.key}>{dayGroupLabel(day.label)}</option>}
                </For>
              </select>
            </Show>
            <div class="gallery-filters">
              <For each={(Object.keys(GALLERY_FILTER_KEYS) as GalleryFilter[]).map((key) => [key, () => t(GALLERY_FILTER_KEYS[key])] as [GalleryFilter, () => string])}>
                {([key, label]) => (
                  <button
                    class="gallery-filter-btn"
                    classList={{ 'gallery-filter-active': pager.filter() === key }}
                    onClick={() => pager.setFilter(key)}
                  >
                    {label()}
                  </button>
                )}
              </For>
            </div>
          </Show>
          <button
            class="navbar-icon-btn"
            classList={{ 'navbar-icon-btn-active': pager.selectMode() }}
            onClick={pager.toggleSelectMode}
            title={t('gallery.selectMultiple')}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
              <rect x="3" y="3" width="7" height="7" rx="1.5" />
              <rect x="14" y="3" width="7" height="7" rx="1.5" />
              <rect x="3" y="14" width="7" height="7" rx="1.5" />
              <rect x="14" y="14" width="7" height="7" rx="1.5" />
              <path d="M6 6.5h1M17 6.5h1M6 17.5h1M17 17.5h1" stroke-width="2" stroke-linecap="round" />
            </svg>
          </button>
          <Show when={!pager.selectMode() && !props.hideClose}>
            <button class="navbar-icon-btn" onClick={props.onClose} title={t('common.close')}>
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M18 6L6 18M6 6l12 12" />
              </svg>
            </button>
          </Show>
        </div>
      </div>

      {/* Select mode bar */}
      <Show when={pager.selectMode()}>
        <div class="gallery-select-bar">
          <div class="flex items-center gap-3">
            <button class="action-btn action-btn-ghost" onClick={() => pager.allSelected() ? pager.selectNone() : pager.selectAll()}>
              <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <Show when={pager.allSelected()} fallback={
                  <rect x="3" y="3" width="18" height="18" rx="3" stroke-width="2" />
                }>
                  <rect x="3" y="3" width="18" height="18" rx="3" stroke-width="2" fill="currentColor" opacity="0.2" />
                  <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M5 13l4 4L19 7" />
                </Show>
              </svg>
              <span>{pager.allSelected() ? t('gallery.deselectAll') : t('gallery.selectAll')}</span>
            </button>
            <span class="text-xs" style={{ color: 'var(--lc-text-muted)' }}>
              {tCount('gallery.selected', pager.selectedCount())}
            </span>
          </div>
          <div class="flex items-center gap-2">
            <button
              class="action-btn action-btn-ghost"
              onClick={pager.downloadSelected}
              disabled={pager.selectedCount() === 0}
            >
              <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M4 16v1a3 3 0 003 3h10a3 3 0 003-3v-1m-4-4l-4 4m0 0l-4-4m4 4V4" />
              </svg>
              <span>{t('gallery.download')}</span>
            </button>
            <Show when={pager.canDelete()}>
              <button
                class="action-btn"
                style={{ color: 'var(--lc-danger)', 'border-color': 'rgba(244, 63, 94, 0.3)' }}
                onClick={handleBatchDelete}
                disabled={pager.selectedCount() === 0 || pager.batchDeleting()}
              >
                <Show when={pager.batchDeleting()} fallback={
                  <>
                    <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                      <path stroke-linecap="round" stroke-linejoin="round" stroke-width="2" d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16" />
                    </svg>
                    <span>{t('common.delete')}</span>
                  </>
                }>
                  <span class="btn-spinner" />
                  <span>{t('gallery.deleting')}</span>
                </Show>
              </button>
            </Show>
            <button class="navbar-icon-btn" onClick={pager.toggleSelectMode} title={t('common.cancel')}>
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M18 6L6 18M6 6l12 12" />
              </svg>
            </button>
          </div>
        </div>
      </Show>

      {/* Filename search — debounced; '/' focuses here from anywhere. */}
      <div class="gallery-search-bar">
        <svg class="gallery-search-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
          <circle cx="11" cy="11" r="8" />
          <line x1="21" y1="21" x2="16.65" y2="16.65" />
        </svg>
        <input
          id="gallery-search-input"
          class="field-input gallery-search-input"
          type="search"
          placeholder={t('gallery.searchPlaceholder')}
          autocomplete="off"
          spellcheck={false}
          value={pager.searchInput()}
          onInput={(e) => pager.onSearchInput(e.currentTarget.value)}
        />
        <Show when={pager.searchInput()}>
          <button type="button" class="navbar-icon-btn" title={t('gallery.clearSearch')} onClick={() => { pager.clearSearch(); focusGallerySearch() }}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M18 6L6 18M6 6l12 12" />
            </svg>
          </button>
        </Show>
      </div>

      {/* Content */}
      <div class="gallery-content">
        <Show when={pager.error()}>
          <div class="error-banner" style={{ margin: '12px 16px' }}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <circle cx="12" cy="12" r="10" />
              <line x1="12" y1="8" x2="12" y2="12" />
              <line x1="12" y1="16" x2="12.01" y2="16" />
            </svg>
            <span>{pager.error()}</span>
          </div>
        </Show>

        <Show when={pager.loading()} fallback={
          <Show when={pager.filteredItems().length > 0} fallback={
            <div class="gallery-empty">
              <svg width="48" height="48" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1" style={{ opacity: 0.3 }}>
                <rect x="3" y="3" width="7" height="7" rx="1.5" />
                <rect x="14" y="3" width="7" height="7" rx="1.5" />
                <rect x="3" y="14" width="7" height="7" rx="1.5" />
                <rect x="14" y="14" width="7" height="7" rx="1.5" />
              </svg>
              <Show when={pager.query().trim()} fallback={
                <>
                  <span style={{ 'font-size': '14px', 'font-weight': '500' }}>{t('gallery.emptyTitle')}</span>
                  <span style={{ 'font-size': '12px' }}>{t('gallery.emptyHint')}</span>
                </>
              }>
                <span style={{ 'font-size': '14px', 'font-weight': '500' }}>{t('gallery.noMatches', { query: pager.query().trim() })}</span>
                <span style={{ 'font-size': '12px' }}>{t('gallery.noMatchesHint')}</span>
              </Show>
            </div>
          }>
            <For each={pager.dayGroups()}>
              {(group) => (
                <div class="gallery-day-section">
                  <div class="gallery-day-header">
                    <span class="gallery-day-label">{dayGroupLabel(group.label)}</span>
                    <span class="gallery-day-count">{tCount('gallery.count', group.items.length)}</span>
                  </div>
                  <div class="gallery-grid">
                    <For each={group.items}>
                      {(item) => (
                        <div
                          class="gallery-item"
                          classList={{ 'gallery-item-selected': pager.selectedIds().has(item.id) }}
                          onClick={() => pager.openItem(item)}
                          onKeyDown={(e) => galleryTileKeyDown(e, () => pager.openItem(item))}
                          role="button"
                          tabindex="0"
                        >
                          <div class="gallery-thumb">
                            <Show when={pager.selectMode()}>
                              <div class="gallery-select-check" classList={{ 'gallery-select-check-on': pager.selectedIds().has(item.id) }}>
                                <Show when={pager.selectedIds().has(item.id)}>
                                  <svg class="w-3.5 h-3.5" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                                    <path stroke-linecap="round" stroke-linejoin="round" stroke-width="3" d="M5 13l4 4L19 7" />
                                  </svg>
                                </Show>
                              </div>
                            </Show>
                            <Show when={item.type === 'PHOTO'} fallback={
                              <div class="gallery-video-thumb">
                                <img
                                  src={`${item.thumbnailUrl}?t=${item.timestamp}`}
                                  alt={item.fileName}
                                  loading="lazy"
                                  onError={(e) => { (e.currentTarget as HTMLImageElement).style.display = 'none' }}
                                />
                                <div class="gallery-video-overlay">
                                  <svg width="24" height="24" viewBox="0 0 24 24" fill="currentColor">
                                    <path d="M8 5v14l11-7z" />
                                  </svg>
                                  <span style={{ 'font-size': '11px', 'font-family': 'var(--lc-mono)' }}>{formatDuration(item.durationMs)}</span>
                                </div>
                              </div>
                            }>
                              <img src={item.thumbnailUrl} alt={item.fileName} loading="lazy" />
                            </Show>
                          </div>
                          <div class="gallery-item-info">
                            <span class="gallery-item-name">{item.fileName}</span>
                            <div class="gallery-item-meta">
                              <span>{formatDateLabel(item.timestamp)}</span>
                              <Show when={item.fileSizeBytes > 0}>
                                <span>{formatFileSize(item.fileSizeBytes)}</span>
                              </Show>
                            </div>
                          </div>
                          <Show when={!pager.selectMode()}>
                            <div class="gallery-item-actions">
                              <a
                                class="gallery-action-btn"
                                href={item.downloadUrl}
                                download=""
                                onClick={(e) => e.stopPropagation()}
                                title={t('gallery.download')}
                              >
                                <svg fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
                                  <path d="M21 15v4a2 2 0 01-2 2H5a2 2 0 01-2-2v-4" />
                                  <polyline points="7 10 12 15 17 10" />
                                  <line x1="12" y1="15" x2="12" y2="3" />
                                </svg>
                              </a>
                              <Show when={pager.canDelete()}>
                                <button
                                  class="gallery-action-btn gallery-action-btn-danger"
                                  onClick={(e) => handleDelete(item, e)}
                                  disabled={pager.deleting() === item.id}
                                  title={t('common.delete')}
                                >
                                  <Show when={pager.deleting() === item.id} fallback={
                                    <svg fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
                                      <path d="M19 7l-.867 12.142A2 2 0 0116.138 21H7.862a2 2 0 01-1.995-1.858L5 7m5 4v6m4-6v6m1-10V4a1 1 0 00-1-1h-4a1 1 0 00-1 1v3M4 7h16" />
                                    </svg>
                                  }>
                                    <span class="btn-spinner" style={{ width: '12px', height: '12px' }} />
                                  </Show>
                                </button>
                              </Show>
                            </div>
                          </Show>
                        </div>
                      )}
                    </For>
                  </div>
                </div>
              )}
            </For>
            <Show when={pager.hasMore()}>
              <div style={{ display: 'flex', 'justify-content': 'center', padding: '16px' }}>
                <button class="btn btn-outline btn-sm" onClick={pager.loadMore} disabled={pager.loading()}>
                  <Show when={pager.loading()} fallback={<>{t('gallery.loadMore', { count: pager.total() - pager.items().length })}</>}>
                    <span class="btn-spinner" style={{ width: '16px', height: '16px' }} />
                  </Show>
                </button>
              </div>
            </Show>
          </Show>
        }>
          <div class="gallery-loading">
            <span class="btn-spinner" style={{ width: '24px', height: '24px', 'border-width': '3px' }} />
          </div>
        </Show>
      </div>

      {/* Viewer Modal — the shared full-screen viewer (zoom, video player,
          download, per-media share link); the delete action stays wired to
          this grid so rows and state stay in sync. */}
      <Show when={viewer()}>
        {(item) => (
          <MediaViewer
            item={toViewerMedia(item())}
            onClose={closeViewer}
            canDelete={pager.canDelete()}
            onDelete={() => handleDelete(item(), new Event('click'))}
            deleting={pager.deleting() === item().id}
            canFavorite={pager.canDelete()}
            onToggleFavorite={(favorite) => pager.setFavorite([item().id], favorite)}
          />
        )}
      </Show>
    </div>
  )
}
