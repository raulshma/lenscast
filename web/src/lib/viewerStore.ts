import { createSignal } from 'solid-js'

// Module-level media viewer store — the one shared "open this clip" surface.
// The Gallery viewer used to be trapped inside the Gallery component, so the
// EventFeed's "View clip" and the timeline's segment links had to open raw
// /api/media/{id} routes in new tabs. Any component now calls openMedia(id)
// and the single MediaViewerOverlay (mounted once in App) renders the same
// viewer the gallery uses, without leaving the current tab.

export type ViewerMediaType = 'PHOTO' | 'VIDEO'

/**
 * What the caller knows about the media. EventFeed and the timeline know the
 * clip is a video (and usually its file name); a bare #/gallery/<id> deep
 * link knows nothing, so the overlay resolves the item from the gallery list.
 */
export interface ViewerTarget {
  id: string
  type?: ViewerMediaType
  fileName?: string | null
  /**
   * A one-shot jump into the clip (issue #50): `offsetMs` is the position
   * inside this media, `originMs` the verified wall-clock zero of the file
   * (the session's playback start) driving the viewer's camera-clock
   * overlay, `zoneId` the camera zone that clock is read in.
   */
  seek?: ViewerSeekRequest
}

/** One jump request; `requestId` is monotonic so a repeat jump to the same file re-seeks. */
export interface ViewerSeekRequest {
  requestId: number
  offsetMs: number
  originMs?: number
  zoneId?: string | null
}

let seekRequestCounter = 0

function nextSeekRequest(seek: Omit<ViewerSeekRequest, 'requestId'>): ViewerSeekRequest {
  seekRequestCounter++
  return { ...seek, requestId: seekRequestCounter }
}

/**
 * The narrow structural shape the viewer renders — GalleryItem minus the
 * fields it does not use. Kept local (not types.ts) because types.ts mirrors
 * the server DTO surface and this is a client-only view model.
 */
export interface ViewerMedia {
  id: string
  type: ViewerMediaType
  fileName: string
  /** Full-size media route — the viewer's source for photos. */
  url: string
  thumbnailUrl: string
  downloadUrl: string
  /**
   * The gallery row's facts the viewer bar reads (metadata line, star).
   * Optional because the no-metadata fallback (event-feed opens) cannot
   * supply them; mapped rows always carry them.
   */
  timestamp?: number
  fileSizeBytes?: number
  durationMs?: number
  favorite?: boolean
}

const [target, setTarget] = createSignal<ViewerTarget | null>(null)
const [mountedCount, setMountedCount] = createSignal(0)

/** The currently requested media, or null when the viewer is closed. */
export const viewerTarget = target

/**
 * Register a mounted MediaViewer instance so callers that mount the viewer
 * directly (classic Gallery's local viewer) are tracked alongside the shared
 * overlay store. Returns an idempotent cleanup callback.
 */
export function trackMediaViewerMount(): () => void {
  setMountedCount((n) => n + 1)
  let released = false
  return () => {
    if (released) return
    released = true
    setMountedCount((n) => Math.max(0, n - 1))
  }
}

/** True while any media viewer (shared overlay or classic gallery local viewer) is open. */
export function mediaViewerOpen(): boolean {
  return target() !== null || mountedCount() > 0
}

/** Selector for modal overlays whose Escape/keyboard ownership outranks the dashboard. */
const MODAL_OVERLAY_SELECTOR = '.shortcuts-modal, .nx-modal-scrim, .nx-drawer-scrim, .automation-editor-overlay'

/** True while a media viewer or another modal overlay owns the keyboard above the dashboard. */
export function higherOverlayOpen(): boolean {
  return mediaViewerOpen() || (typeof document !== 'undefined' && document.querySelector(MODAL_OVERLAY_SELECTOR) !== null)
}

/**
 * The ordered snapshot a list-open carries for prev/next navigation (the
 * gallery grid's loaded, filtered rows). Empty for singleton opens (event
 * feed, deep links), which render without chevrons. The snapshot is taken
 * at open time on purpose: the viewer stays decoupled from pager lifecycle
 * (pages appending, deletes landing) — the store advances it explicitly
 * when the viewer itself deletes the open item.
 */
const [contextItems, setContextItems] = createSignal<ViewerMedia[]>([])

/** The navigation snapshot, or [] for a singleton open. */
export const viewerContextItems = contextItems

/** Open the overlay viewer on a media id, with whatever metadata is known. */
export function openMedia(
  id: string,
  hint: {
    type?: ViewerMediaType
    fileName?: string | null
    /** Jump into the clip once it can seek (issue #50 marker opens). */
    seekOffsetMs?: number
    /** Verified wall-clock zero of the file, for the camera-clock overlay. */
    playbackStartMs?: number
    zoneId?: string | null
  } = {},
) {
  if (!id) return
  setContextItems([])
  const seek =
    typeof hint.seekOffsetMs === 'number' && Number.isFinite(hint.seekOffsetMs) && hint.seekOffsetMs >= 0
      ? nextSeekRequest({
          offsetMs: hint.seekOffsetMs,
          ...(typeof hint.playbackStartMs === 'number' && Number.isFinite(hint.playbackStartMs)
            ? { originMs: hint.playbackStartMs }
            : {}),
          ...(hint.zoneId ? { zoneId: hint.zoneId } : {}),
        })
      : undefined
  setTarget({
    id,
    type: hint.type,
    fileName: hint.fileName ?? null,
    ...(seek ? { seek } : {}),
  })
}

/**
 * Re-jump inside the already-open clip (repeated marker clicks within one
 * file, issue #50 plan §5). No-op while the viewer is closed — a stale
 * request must never resurrect a viewer the user already left.
 */
export function seekViewerTo(offsetMs: number, hint: { originMs?: number; zoneId?: string | null } = {}) {
  const current = target()
  if (!current) return
  if (!Number.isFinite(offsetMs) || offsetMs < 0) return
  setTarget({
    ...current,
    seek: nextSeekRequest({
      offsetMs,
      ...(typeof hint.originMs === 'number' && Number.isFinite(hint.originMs) ? { originMs: hint.originMs } : {}),
      ...(hint.zoneId ? { zoneId: hint.zoneId } : {}),
    }),
  })
}

/**
 * Open the viewer on `items[index]` with the whole ordered list as its
 * navigation context (the gallery grid's tile press). Out-of-range indexes
 * clamp to the ends.
 */
export function openMediaList(items: ViewerMedia[], index: number) {
  if (items.length === 0) return
  const clamped = Math.max(0, Math.min(index, items.length - 1))
  setContextItems([...items])
  const item = items[clamped]
  setTarget({ id: item.id, type: item.type, fileName: item.fileName })
}

/** Close the overlay viewer (no-op when already closed). */
export function closeMedia() {
  setTarget(null)
  setContextItems([])
}

/** Patch one snapshot row (the viewer's own favorite toggle writes through here). */
export function updateViewerContextItem(id: string, patch: Partial<ViewerMedia>) {
  setContextItems((prev) => prev.map((item) => (item.id === id ? { ...item, ...patch } : item)))
}

/**
 * Drop one snapshot row after the viewer deleted it: the target advances to
 * the item that slid into its place (or the new last item), and an emptied
 * context closes the viewer. A row other than the open one leaves the
 * target untouched.
 */
export function removeViewerContextItem(id: string) {
  const prev = contextItems()
  const index = prev.findIndex((item) => item.id === id)
  if (index < 0) return
  const next = prev.filter((item) => item.id !== id)
  setContextItems(next)
  if (target()?.id !== id) return
  if (next.length === 0) {
    setTarget(null)
    return
  }
  const item = next[Math.min(index, next.length - 1)]
  setTarget({ id: item.id, type: item.type, fileName: item.fileName })
}

/**
 * The grid-side sync for viewer-originated mutations: the overlay viewer
 * lives in the shell while the pager lives in the gallery view, so the
 * view registers one handler (deleted/favorite) to keep its rows truthful
 * when the viewer deletes or stars an item underneath it. Module-level
 * single slot, same shape as the handed-search hand-off.
 */
export type ViewerChange =
  | { kind: 'deleted'; id: string }
  | { kind: 'favorite'; id: string; favorite: boolean }

let viewerChangeHandler: ((change: ViewerChange) => void) | null = null

export function registerViewerChangeHandler(handler: ((change: ViewerChange) => void) | null): void {
  viewerChangeHandler = handler
}

export function notifyViewerDeleted(id: string): void {
  viewerChangeHandler?.({ kind: 'deleted', id })
}

export function notifyViewerFavorite(id: string, favorite: boolean): void {
  viewerChangeHandler?.({ kind: 'favorite', id, favorite })
}

// ── Pure resolution helpers ──

function isViewerType(value: unknown): value is ViewerMediaType {
  return value === 'PHOTO' || value === 'VIDEO'
}

/**
 * Resolve a target against a gallery page: a known id keeps the server's
 * rich row (name, type, thumbnails). Returns null when the page does not
 * contain the id — the caller then falls back to `fallbackViewerMedia`.
 */
export function resolveViewerMedia(
  target: ViewerTarget,
  items: ReadonlyArray<{ id: string; type: unknown; fileName: unknown; url: unknown; thumbnailUrl: unknown; downloadUrl: unknown; timestamp?: unknown; fileSizeBytes?: unknown; durationMs?: unknown; favorite?: unknown }>,
): ViewerMedia | null {
  const row = items.find((item) => item.id === target.id)
  if (!row) return null
  const type = isViewerType(row.type) ? row.type : target.type ?? 'VIDEO'
  return {
    id: row.id,
    type,
    fileName: typeof row.fileName === 'string' ? row.fileName : target.fileName ?? target.id,
    url: typeof row.url === 'string' ? row.url : `/api/media/${encodeURIComponent(target.id)}`,
    thumbnailUrl: typeof row.thumbnailUrl === 'string' ? row.thumbnailUrl : '',
    downloadUrl: typeof row.downloadUrl === 'string'
      ? row.downloadUrl
      : `/api/media/${encodeURIComponent(target.id)}?download=1`,
    // Row facts ride only when the row actually carried them (a malformed
    // row degrades to the no-metadata view instead of NaN).
    ...(typeof row.timestamp === 'number' ? { timestamp: row.timestamp } : {}),
    ...(typeof row.fileSizeBytes === 'number' ? { fileSizeBytes: row.fileSizeBytes } : {}),
    ...(typeof row.durationMs === 'number' ? { durationMs: row.durationMs } : {}),
    ...(typeof row.favorite === 'boolean' ? { favorite: row.favorite } : {}),
  }
}

/**
 * Map a gallery row onto the viewer's view model — the gallery grid always
 * knows the full row, so its viewer renders without any resolution pass.
 * Structurally typed (not GalleryItem) to keep this module server-DTO-free.
 */
export function toViewerMedia(item: {
  id: string
  type: unknown
  fileName: string
  url: string
  thumbnailUrl: string
  downloadUrl: string
  timestamp?: number
  fileSizeBytes?: number
  durationMs?: number
  favorite?: boolean
}): ViewerMedia {
  return {
    id: item.id,
    type: isViewerType(item.type) ? item.type : 'VIDEO',
    fileName: item.fileName,
    url: item.url,
    thumbnailUrl: item.thumbnailUrl,
    downloadUrl: item.downloadUrl,
    ...(item.timestamp !== undefined ? { timestamp: item.timestamp } : {}),
    ...(item.fileSizeBytes !== undefined ? { fileSizeBytes: item.fileSizeBytes } : {}),
    ...(item.durationMs !== undefined ? { durationMs: item.durationMs } : {}),
    ...(item.favorite !== undefined ? { favorite: item.favorite } : {}),
  }
}

/**
 * The no-metadata view of a target: clips opened from the event feed and the
 * timeline are always videos (bounded motion/sound recordings), so an absent
 * type renders the video player — the one guess that keeps deep links and
 * external opens working without a gallery round-trip.
 */
export function fallbackViewerMedia(target: ViewerTarget): ViewerMedia {
  const id = encodeURIComponent(target.id)
  return {
    id: target.id,
    type: target.type ?? 'VIDEO',
    fileName: target.fileName ?? target.id,
    url: `/api/media/${id}`,
    thumbnailUrl: '',
    downloadUrl: `/api/media/${id}?download=1`,
  }
}
