import { createEffect, createSignal, onCleanup, Show } from 'solid-js'
import type { ViewerMedia, ViewerSeekRequest } from '../lib/viewerStore'
import { captureTimeMs, formatClockInZone } from '../lib/timeline'
import {
  closeMedia,
  fallbackViewerMedia,
  notifyViewerDeleted,
  notifyViewerFavorite,
  openMediaList,
  removeViewerContextItem,
  resolveViewerMedia,
  trackMediaViewerMount,
  updateViewerContextItem,
  viewerContextItems,
  viewerTarget,
} from '../lib/viewerStore'
import { mediaShareUrl } from '../lib/share'
import { handGallerySearch } from '../hooks/useGalleryPager'
import { useCopyText } from '../hooks/useCopyText'
import { useEscapeToClose } from '../hooks/useEscapeToClose'
import { useReturnFocus } from '../hooks/useReturnFocus'
import { useZoomable } from '../hooks/useZoomable'
import { hashRouter } from '../lib/router'
import { rememberGalleryOrigin } from '../lib/galleryReturn'
import { formatDateLabel, formatDuration, formatFileSize } from '../lib/format'
import ConfirmDialog from './next/ui/ConfirmDialog'
import * as api from '../api/client'
import { localeTag, t } from '../lib/i18n'

/**
 * Copy-link button with an inline toast: the per-media share URL (the
 * #/gallery/<id> deep link) onto the clipboard, "Copied!" for 1.5 s.
 */
function CopyLinkButton(props: { url: () => string }) {
  const { copied, copy } = useCopyText()

  async function handleCopy() {
    await copy(props.url)
  }

  return (
    <button type="button" class="action-btn action-btn-ghost" onClick={() => void handleCopy()}>
      <Show when={copied()} fallback={
        <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
          <path d="M10 13a5 5 0 007.54.54l3-3a5 5 0 00-7.07-7.07l-1.72 1.71" />
          <path d="M14 11a5 5 0 00-7.54-.54l-3 3a5 5 0 007.07 7.07l1.71-1.71" />
        </svg>
      }>
        <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
          <path d="M20 6L9 17l-5-5" />
        </svg>
      </Show>
      <span>{copied() ? t('viewer.copied') : t('viewer.copyLink')}</span>
    </button>
  )
}

/**
 * The single full-screen media viewer — photos with wheel/pinch zoom and pan
 * (the same useZoomable engine as the live preview), videos with the native
 * player over the ranged /api/media route, plus download, the per-media
 * share-link copy, and an optional delete (the gallery's integration).
 * "Open in Gallery" is offered only where a shell hands in the way to its
 * gallery — the gallery's own viewer already is the gallery.
 */
export interface ViewerNavState {
  index: number
  total: number
  onSelect: (index: number) => void
}

export function MediaViewer(props: {
  item: ViewerMedia
  onClose: () => void
  canDelete?: boolean
  onDelete?: () => void
  deleting?: boolean
  /** The shell's way to its gallery; absent, the "Open in Gallery" key is not drawn. */
  onOpenInGallery?: () => void
  /** Show the star toggle (operator sessions); its writes ride onToggleFavorite. */
  canFavorite?: boolean
  /** Apply a favorite value; resolves whether the write landed (the star flips only then). */
  onToggleFavorite?: (favorite: boolean) => Promise<boolean> | boolean
  /** Prev/next snapshot navigation; absent for singleton opens (no chevrons). */
  nav?: ViewerNavState
  /**
   * A one-shot jump into this clip plus its verified wall-clock zero
   * (issue #50 marker opens). Absent on ordinary gallery opens, which
   * behave exactly as before.
   */
  seek?: ViewerSeekRequest | null
  /** Suspends nav keys and Escape-to-close (the confirm dialog owns the keyboard). */
  escapeBlocked?: boolean
}) {
  const [videoLoading, setVideoLoading] = createSignal(false)
  const [seekFailed, setSeekFailed] = createSignal(false)
  /** The camera-clock readout (capture time), or null when no verified zero is known. */
  const [captureMs, setCaptureMs] = createSignal<number | null>(null)
  let videoEl: HTMLVideoElement | undefined
  const zoom = useZoomable({ minScale: 1, maxScale: 8, wheelZoomFactor: 0.15 })
  onCleanup(trackMediaViewerMount())

  // The star's displayed state: seeded from the row, flipped only on a
  // landed write. A parent that syncs its row (the overlay context) drives
  // the same signal through the effect — one source either way.
  const [isFavorite, setIsFavorite] = createSignal(props.item.favorite === true)
  const [favBusy, setFavBusy] = createSignal(false)
  createEffect(() => { setIsFavorite(props.item.favorite === true) })
  // Reset per-item viewer state only when the item actually changes: the
  // overlay re-resolves the same id to a fresh object on seek updates, and
  // an unguarded reset here would wipe the just-applied seek/clock.
  let lastViewedId: string | undefined
  createEffect(() => {
    const id = props.item.id
    if (id === lastViewedId) return
    lastViewedId = id
    setVideoLoading(false)
    setSeekFailed(false)
    setCaptureMs(null)
  })

  // ── One-shot marker seek + camera-clock overlay (issue #50) ──
  // The jump is keyed by request id, so a repeat click on another marker in
  // the same file re-seeks, while an unrelated re-render does not. The
  // attempt runs now and again on loadedmetadata/canplay (late seekability):
  // HTML seeking may only land once ranges are known, and fastSeek-style
  // clamping is never trusted — a target outside every seekable range (or
  // past the known duration) fails loudly instead of silently landing at
  // the nearest edge. Cleanup cancels a still-pending attempt, which is
  // what makes navigation/deletion stale-proof.
  function updateCaptureClock() {
    const originMs = props.seek?.originMs
    if (typeof originMs !== 'number' || !videoEl) {
      setCaptureMs(null)
      return
    }
    setCaptureMs(captureTimeMs(originMs, videoEl.currentTime * 1000))
  }

  createEffect(() => {
    const request = props.seek
    props.item.id
    setSeekFailed(false)
    if (!request) {
      setCaptureMs(null)
      return
    }
    let settled = false
    let cancelled = false
    const attempt = () => {
      if (cancelled || settled) return
      const video = videoEl
      if (!video) return
      const targetSec = request.offsetMs / 1000
      try {
        const seekable = video.seekable
        if (seekable && seekable.length > 0) {
          let inside = false
          for (let i = 0; i < seekable.length; i++) {
            if (targetSec >= seekable.start(i) && targetSec <= seekable.end(i)) inside = true
          }
          if (!inside) {
            settled = true
            setSeekFailed(true)
            return
          }
        } else if (Number.isFinite(video.duration) && video.duration > 0 && targetSec > video.duration) {
          settled = true
          setSeekFailed(true)
          return
        }
        video.currentTime = targetSec
        settled = true
        updateCaptureClock()
      } catch {
        // A throwing seek (no metadata yet in some engines) retries on the
        // next readiness event below instead of failing the jump outright.
      }
    }
    attempt()
    const video = videoEl
    video?.addEventListener('loadedmetadata', attempt)
    video?.addEventListener('canplay', attempt)
    onCleanup(() => {
      cancelled = true
      video?.removeEventListener('loadedmetadata', attempt)
      video?.removeEventListener('canplay', attempt)
    })

    // Frame-accurate clock when the engine offers it; timeupdate below is
    // the fallback. The loop only runs while a verified zero exists.
    updateCaptureClock()
    const rvfc = (video as unknown as { requestVideoFrameCallback?: unknown })?.requestVideoFrameCallback
    if (video && typeof rvfc === 'function' && typeof request.originMs === 'number') {
      let handle = 0
      let stopped = false
      const step = () => {
        if (stopped) return
        updateCaptureClock()
        if (!video.paused && !video.ended) {
          handle = (rvfc as (cb: () => void) => number).call(video, step)
        }
      }
      handle = (rvfc as (cb: () => void) => number).call(video, step)
      onCleanup(() => {
        stopped = true
        const cancel = (video as unknown as { cancelVideoFrameCallback?: (h: number) => void }).cancelVideoFrameCallback
        if (typeof cancel === 'function') cancel.call(video, handle)
      })
    }
  })

  async function toggleFavorite() {
    if (favBusy() || !props.onToggleFavorite) return
    const next = !isFavorite()
    setFavBusy(true)
    try {
      if (await props.onToggleFavorite(next)) setIsFavorite(next)
    } finally {
      setFavBusy(false)
    }
  }

  // Snapshot navigation keys. Arrows yield while focus sits in a form field
  // or inside the native video controls (where they seek); j/k move the
  // same way down/up the list (k back, j forward), Home/End jump the ends.
  // Read through props at event time so the listener registers once.
  const onNavKeyDown = (e: KeyboardEvent) => {
    const nav = props.nav
    if (!nav || props.escapeBlocked) return
    const el = e.target as HTMLElement | null
    if (typeof el?.closest === 'function' && el.closest('input, textarea, select, [contenteditable]')) return
    if (typeof el?.closest === 'function' && el.closest('video')) return
    switch (e.key) {
      case 'ArrowLeft':
      case 'k':
        if (nav.index > 0) { e.preventDefault(); nav.onSelect(nav.index - 1) }
        break
      case 'ArrowRight':
      case 'j':
        if (nav.index < nav.total - 1) { e.preventDefault(); nav.onSelect(nav.index + 1) }
        break
      case 'Home':
        if (nav.index !== 0) { e.preventDefault(); nav.onSelect(0) }
        break
      case 'End':
        if (nav.index !== nav.total - 1) { e.preventDefault(); nav.onSelect(nav.total - 1) }
        break
    }
  }
  document.addEventListener('keydown', onNavKeyDown)
  onCleanup(() => document.removeEventListener('keydown', onNavKeyDown))

  const metaLine = () => {
    const item = props.item
    const parts: string[] = []
    if (item.timestamp) parts.push(formatDateLabel(item.timestamp))
    if (item.type === 'VIDEO' && item.durationMs) parts.push(formatDuration(item.durationMs))
    if (item.fileSizeBytes) parts.push(formatFileSize(item.fileSizeBytes))
    return parts.join(' · ')
  }

  useEscapeToClose(() => { if (!props.escapeBlocked) props.onClose() })
  // The tile (or the row, or the key) that opened the viewer takes focus back
  // on close; the gallery's own close can then hand it to its search box.
  useReturnFocus()

  const shareUrl = () => mediaShareUrl(
    { origin: location.origin, pathname: location.pathname },
    props.item.id,
  )

  return (
    <div class="gallery-viewer" onClick={props.onClose}>
      <div
        class="gallery-viewer-content zoomable-container"
        ref={zoom.containerRef}
        onClick={(e) => e.stopPropagation()}
      >
        <Show when={props.item.type === 'PHOTO'} fallback={
          <div style={{ position: 'relative', display: 'flex', 'align-items': 'center', 'justify-content': 'center', width: '100%', height: '100%' }}>
            <Show when={videoLoading()}>
              <div style={{ position: 'absolute', 'z-index': 10, display: 'flex', 'align-items': 'center', 'justify-content': 'center', background: 'rgba(0,0,0,0.5)', inset: 0, 'border-radius': 'var(--lc-radius)' }}>
                <div class="login-spinner" style={{ width: '40px', height: '40px', 'border-color': 'rgba(255,255,255,0.3)', 'border-top-color': '#fff' }}></div>
              </div>
            </Show>
            <video
              ref={(el) => { videoEl = el }}
              src={props.item.url}
              controls
              autoplay
              preload="metadata"
              class="gallery-viewer-media"
              poster={props.item.thumbnailUrl ? `${props.item.thumbnailUrl}` : undefined}
              onLoadStart={() => setVideoLoading(true)}
              onWaiting={() => setVideoLoading(true)}
              onCanPlay={() => { setVideoLoading(false); updateCaptureClock() }}
              onPlaying={() => { setVideoLoading(false); updateCaptureClock() }}
              onTimeUpdate={() => updateCaptureClock()}
              onSeeked={() => updateCaptureClock()}
              onError={() => { if (props.seek) setSeekFailed(true) }}
            />
            <Show when={captureMs() !== null}>
              <div class="viewer-capture-clock" role="timer" aria-label={t('viewer.captureClock')}>
                {formatClockInZone(captureMs()!, props.seek?.zoneId, localeTag())}
              </div>
            </Show>
            <Show when={seekFailed()}>
              <div class="viewer-seek-note" role="alert">{t('viewer.seekFailed')}</div>
            </Show>
          </div>
        }>
          <img
            src={props.item.url}
            alt={props.item.fileName}
            class="gallery-viewer-media zoomable-content"
            draggable={false}
            style={{ transform: zoom.transform() }}
          />
        </Show>
      </div>
      <Show when={props.nav}>
        {(nav) => (
          <>
            <button
              type="button"
              class="gallery-viewer-nav gallery-viewer-nav-prev"
              title={t('viewer.previousMedia')}
              aria-label={t('viewer.previousMedia')}
              disabled={nav().index <= 0}
              onClick={(e) => { e.stopPropagation(); nav().onSelect(nav().index - 1) }}
            >
              <svg class="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
                <polyline points="15 18 9 12 15 6" />
              </svg>
            </button>
            <button
              type="button"
              class="gallery-viewer-nav gallery-viewer-nav-next"
              title={t('viewer.nextMedia')}
              aria-label={t('viewer.nextMedia')}
              disabled={nav().index >= nav().total - 1}
              onClick={(e) => { e.stopPropagation(); nav().onSelect(nav().index + 1) }}
            >
              <svg class="w-5 h-5" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
                <polyline points="9 18 15 12 9 6" />
              </svg>
            </button>
            <div class="gallery-viewer-position nx-mono">{nav().index + 1} / {nav().total}</div>
          </>
        )}
      </Show>
      <div class="gallery-viewer-bar" onClick={(e) => e.stopPropagation()}>
        <div class="viewer-info">
          <span class="viewer-name">{props.item.fileName}</span>
          <Show when={metaLine()}>
            <span class="viewer-date">{metaLine()}</span>
          </Show>
        </div>
        <div class="viewer-actions flex items-center gap-2">
          <Show when={props.canFavorite && props.onToggleFavorite}>
            <button
              type="button"
              class="action-btn action-btn-ghost"
              classList={{ 'viewer-star-active': isFavorite() }}
              title={t(isFavorite() ? 'viewer.unfavorite' : 'viewer.favorite')}
              aria-label={t(isFavorite() ? 'viewer.unfavorite' : 'viewer.favorite')}
              aria-pressed={isFavorite()}
              disabled={favBusy()}
              onClick={() => void toggleFavorite()}
            >
              <svg class="w-4 h-4" fill={isFavorite() ? 'currentColor' : 'none'} stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
                <polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26" />
              </svg>
              <span>{t(isFavorite() ? 'viewer.unfavorite' : 'viewer.favorite')}</span>
            </button>
          </Show>
          <Show when={!props.canFavorite && props.item.favorite}>
            <span class="action-btn action-btn-ghost viewer-star-active" role="img" aria-label={t('viewer.favorite')} title={t('viewer.favorite')}>
              <svg class="w-4 h-4" fill="currentColor" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
                <polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26" />
              </svg>
            </span>
          </Show>
          <Show when={props.onOpenInGallery}>
            <button type="button" class="action-btn action-btn-ghost" onClick={() => props.onOpenInGallery!()}>
              <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
                <rect x="3" y="3" width="7" height="7" rx="1" />
                <rect x="14" y="3" width="7" height="7" rx="1" />
                <rect x="3" y="14" width="7" height="7" rx="1" />
                <rect x="14" y="14" width="7" height="7" rx="1" />
              </svg>
              <span>{t('viewer.openInGallery')}</span>
            </button>
          </Show>
          <CopyLinkButton url={shareUrl} />
          <a class="action-btn action-btn-ghost" href={props.item.downloadUrl} download="">
            <svg class="w-4 h-4" fill="none" stroke="currentColor" viewBox="0 0 24 24" stroke-width="2">
              <path d="M21 15v4a2 2 0 01-2 2H5a2 2 0 01-2-2v-4" />
              <polyline points="7 10 12 15 17 10" />
              <line x1="12" y1="15" x2="12" y2="3" />
            </svg>
            <span>{t('gallery.download')}</span>
          </a>
          <Show when={props.canDelete && props.onDelete}>
            <button
              class="action-btn"
              style={{ color: 'var(--lc-danger)', 'border-color': 'rgba(244, 63, 94, 0.3)' }}
              onClick={() => props.onDelete!()}
              disabled={props.deleting}
            >
              <span>{props.deleting ? t('viewer.deleting') : t('common.delete')}</span>
            </button>
          </Show>
          <button class="navbar-icon-btn" onClick={props.onClose} title={t('common.close')} aria-label={t('viewer.closeAria')}>
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M18 6L6 18M6 6l12 12" />
            </svg>
          </button>
        </div>
      </div>
    </div>
  )
}

/**
 * The store-driven twin: mounted once per shell, it renders MediaViewer for
 * whatever component called openMedia() — the event feed's "View clip" and
 * "View photo", the timeline's segment links, and #/gallery/<id> deep links —
 * without leaving the current tab. A target without a type hint resolves its
 * metadata from the gallery list first (names/thumbnails/typed rows); a hinted
 * target renders straight away with no round-trip.
 *
 * Given `galleryRoute` — the shell's name for where its gallery lives — the
 * viewer offers "Open in Gallery": the viewer closes, the media's file name is
 * handed to the gallery's search (handGallerySearch), and the route opens.
 */
export function MediaViewerOverlay(props: {
  canDelete?: boolean
  /** Show the star (operator write); absent, no star is drawn. */
  canFavorite?: boolean
  /**
   * Arm the viewer's own delete: the button opens this overlay's confirm
   * (kit dialog, next shell), the delete rides the API, the registered
   * grid handler syncs, and the snapshot advances. Without it the overlay
   * draws no delete button at all — the classic shell's local viewer owns
   * its delete path, and its shared-overlay twin stays read-only here.
   */
  confirmDelete?: boolean
  galleryRoute?: 'gallery' | 'media'
}) {
  const target = viewerTarget
  const [resolved, setResolved] = createSignal<ViewerMedia | null>(null)
  const [pendingDelete, setPendingDelete] = createSignal<ViewerMedia | null>(null)
  const [deleteBusy, setDeleteBusy] = createSignal(false)
  const [deleteError, setDeleteError] = createSignal('')

  createEffect(() => {
    const t = target()
    if (!t) {
      setResolved(null)
      setPendingDelete(null)
      setDeleteError('')
      return
    }
    // A list-open carries full rows: the snapshot row IS the resolution (no
    // round-trip, no synthesized URLs, poster intact) — and reading the
    // context here keeps favorite patches flowing into the resolved item.
    const fromContext = viewerContextItems().find((item) => item.id === t.id)
    if (fromContext) {
      setResolved(fromContext)
      return
    }
    if (t.type) {
      // The caller knew what it opened (event-feed/timeline clips are videos).
      setResolved(fallbackViewerMedia(t))
      return
    }
    // Bare deep link: walk the gallery pages until the id turns up. The old
    // first-100 lookup mis-typed anything beyond it as a video; the walk is
    // bounded by the library itself and only deep links pay it.
    let cancelled = false
    setResolved(null)
    void (async () => {
      for (let page = 0; ; page++) {
        const res = await api.getGallery(undefined, page, 100)
        if (cancelled || target()?.id !== t.id) return
        const hit = resolveViewerMedia(t, res.items)
        if (hit) {
          setResolved(hit)
          return
        }
        if (!res.hasMore) break
      }
      if (!cancelled && target()?.id === t.id) setResolved(fallbackViewerMedia(t))
    })().catch(() => {
      if (!cancelled && target()?.id === t.id) setResolved(fallbackViewerMedia(t))
    })
    onCleanup(() => { cancelled = true })
  })

  function openInGallery() {
    const route = props.galleryRoute
    const item = resolved()
    if (!route || !item) return
    closeMedia()
    handGallerySearch(item.fileName)
    // The gallery this opens is a screen of its own (the next UI's Media
    // route): remember where the viewer was opened from, so closing the
    // gallery lands back there like every other way in (lib/galleryReturn).
    rememberGalleryOrigin(hashRouter().route())
    hashRouter().navigate({ name: route })
  }

  const navState = (): ViewerNavState | undefined => {
    const items = viewerContextItems()
    const t = target()
    if (!t || items.length < 2) return undefined
    const index = items.findIndex((item) => item.id === t.id)
    if (index < 0) return undefined
    return {
      index,
      total: items.length,
      onSelect: (i) => openMediaList(items, i),
    }
  }

  async function toggleFavorite(next: boolean): Promise<boolean> {
    const item = resolved()
    if (!item) return false
    try {
      const res = await api.setMediaFavorites([item.id], next)
      if (!res.success) return false
      updateViewerContextItem(item.id, { favorite: next })
      setResolved((prev) => (prev?.id === item.id ? { ...prev, favorite: next } : prev))
      notifyViewerFavorite(item.id, next)
      return true
    } catch {
      return false
    }
  }

  async function confirmViewerDelete() {
    const item = pendingDelete()
    if (!item || deleteBusy()) return
    setDeleteBusy(true)
    setDeleteError('')
    try {
      const res = await api.deleteMedia(item.id)
      if (!res.success) throw new Error(res.error || t('gallery.deleteFailed'))
      setPendingDelete(null)
      const inContext = viewerContextItems().some((entry) => entry.id === item.id)
      removeViewerContextItem(item.id)
      // A singleton open has no context row to advance from: the deleted
      // item was the viewer, so the viewer closes with it.
      if (!inContext) closeMedia()
      notifyViewerDeleted(item.id)
    } catch (e: any) {
      setDeleteError(e?.message || t('gallery.deleteFailed'))
    } finally {
      setDeleteBusy(false)
    }
  }

  return (
    <>
      <Show when={target() && resolved()}>
        <MediaViewer
          item={resolved()!}
          onClose={closeMedia}
          canDelete={props.canDelete}
          onDelete={props.confirmDelete ? () => setPendingDelete(resolved()) : undefined}
          onOpenInGallery={props.galleryRoute ? openInGallery : undefined}
          canFavorite={props.canFavorite}
          onToggleFavorite={props.canFavorite ? toggleFavorite : undefined}
          nav={navState()}
          seek={target()?.seek ?? null}
          escapeBlocked={pendingDelete() !== null}
        />
      </Show>
      <Show when={props.confirmDelete}>
        <div class="gallery-viewer-confirm">
        <ConfirmDialog
          open={pendingDelete() !== null}
          title={t('common.delete')}
          message={(
            <>
              {t('gallery.deleteOneConfirm', { name: pendingDelete()?.fileName ?? '' })}
              <Show when={deleteError()}>
                <div role="alert" style={{ color: 'var(--lc-danger, #f43f5e)' }}>{deleteError()}</div>
              </Show>
            </>
          )}
          danger
          busy={deleteBusy()}
          onConfirm={() => void confirmViewerDelete()}
          onClose={() => { if (!deleteBusy()) { setPendingDelete(null); setDeleteError('') } }}
        />
        </div>
      </Show>
    </>
  )
}
