import type { DetectionEvent, DetectionEventClip, DetectionEventType } from '../types'
import type { EventFilter } from '../hooks/eventStreamCore'
import { formatDateTime, t } from './i18n'
import { openMedia, type ViewerTarget } from './viewerStore'

// Presentation helpers shared by the two detection-event journals — the
// classic EventFeed and the next-skin EventLog render the same rows, so the
// filter chips, clip and photo opening, labels and action wording live here
// once.
// This module is the i18n-aware counterpart to hooks/eventStreamCore.ts,
// whose header pins it pure/no-i18n (only injected primitives); the stream
// mode's own wording stays per-skin (EventFeed's modeLabel text vs
// EventLog's MODE_LEDS) by design.

export const TYPE_FILTERS: { value: EventFilter['type']; label: () => string }[] = [
  { value: 'all', label: () => t('events.filter.all') },
  { value: 'motion', label: () => t('events.filter.motion') },
  { value: 'sound', label: () => t('events.filter.sound') },
  { value: 'tamper', label: () => t('events.filter.tamper') },
]

/**
 * The display label for one event type, reusing the filter-chip strings.
 * 'all' is a filter value rather than a type, so it — like any unknown
 * server-side type — passes through verbatim.
 */
export function eventTypeLabel(type: string): string {
  const hit = TYPE_FILTERS.find((filter) => filter.value !== 'all' && filter.value === type)
  return hit ? hit.label() : type
}

/**
 * Open one of the event's clips in the shared in-dashboard viewer (the
 * overlay the gallery and the timeline use) instead of a raw new tab — the
 * clip plays right here, with download/copy-link in the viewer bar.
 * clipMediaId is the server's numeric media id (a different id space than
 * the gallery's filename ids), so it is stringified and the viewer renders
 * it directly from the /api/media route.
 */
export function openClip(clip: DetectionEventClip): void {
  openMedia(String(clip.clipMediaId), { type: 'VIDEO', fileName: clip.clipFileName })
}

/**
 * The photo the event's armed dispatch took, once it has saved and linked
 * back — or null while it has none. photoId is the gallery's own entry id
 * (unlike a clip's numeric media id), and the type rides along, so the
 * viewer opens it at once as a photo: an id with no type would be guessed a
 * video.
 */
export function eventPhoto(event: DetectionEvent): ViewerTarget | null {
  if (!event.photoId) return null
  return { id: event.photoId, type: 'PHOTO', fileName: event.photoFileName }
}

/** Open the event's photo in the shared viewer; nothing happens while it has none. */
export function openPhoto(event: DetectionEvent): void {
  const photo = eventPhoto(event)
  if (photo) openMedia(photo.id, photo)
}

export function eventLabels(event: DetectionEvent): string[] {
  return event.labels ?? []
}

export function timeLabel(timestampMs: number): string {
  return formatDateTime(timestampMs, {
    month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit',
  })
}

/**
 * The historical render order for an event's action chips. The persisted
 * list is in CLAIM order — the sinks during dispatch, `recording` last of
 * all, when its clip finalizes and links (issue #30) — so a completed
 * event carries e.g. `['webhook', 'recording']`. Display order is
 * presentation's business: chips render in the canonical order the feed
 * has always shown (recording/photo, then the alert sinks in fan-out
 * order, then deterrence), with unknown future actions trailing in their
 * own relative order. Timing honesty is untouched — an action that has
 * not been claimed is absent from the list, not merely reordered.
 */
const ACTION_DISPLAY_ORDER: Record<string, number> = {
  recording: 0,
  photo: 1,
  webhook: 2,
  mqtt: 3,
  push: 4,
  notify: 5,
  siren: 6,
  torch: 7,
}

export function orderedActions(actions: string[]): string[] {
  const rank = (action: string): number => ACTION_DISPLAY_ORDER[action] ?? Number.MAX_SAFE_INTEGER
  return actions
    .map((action, index) => ({ action, index }))
    .sort((a, b) => rank(a.action) - rank(b.action) || a.index - b.index)
    .map(({ action }) => action)
}

export function actionLabel(action: string): string {
  switch (action) {
    case 'recording': return t('events.action.recording')
    case 'photo': return t('events.action.photo')
    case 'webhook': return t('events.action.webhook')
    case 'siren': return t('events.action.siren')
    case 'torch': return t('events.action.torch')
    case 'mqtt': return t('events.action.mqtt')
    case 'notify': return t('events.action.notify')
    case 'push': return t('events.action.push')
    default: return action
  }
}

/**
 * The detector's metric as the row/detail reads it, or null while the
 * event predates the persisted value. Units ride the kind (see
 * DetectionAlert): motion is a peak luma distance (unitless), sound an
 * RMS percent, tamper the battery percent.
 */
export function eventValueLabel(event: DetectionEvent): string | null {
  if (event.value == null) return null
  switch (event.type) {
    case 'tamper': return `${Math.round(event.value)}%`
    case 'sound': return `${event.value.toFixed(1)}%`
    default: return event.value.toFixed(1)
  }
}

/** The export route's `type` param mirrors the feed's type chips ('all' sends none). */
export function exportFilter(type: EventFilter['type']): DetectionEventType | undefined {
  return type === 'all' ? undefined : (type as DetectionEventType)
}
