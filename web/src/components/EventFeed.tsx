import { createSignal, For, Show } from 'solid-js'
import type { DetectionEvent } from '../types'
import { useEventStream } from '../hooks/useEventStream'
import { detectionEventsExportUrl } from '../api/client'
import { collectLabels, eventClips, filterEvents, type EventFilter } from '../hooks/eventStreamCore'
import { TYPE_FILTERS, actionLabel, eventLabels, eventTypeLabel, exportFilter, openClip, openPhoto, orderedActions, timeLabel } from '../lib/eventPresentation'
import SettingsCard from './SettingsCard'
import { t, tCount } from '../lib/i18n'

function modeLabel(mode: 'connecting' | 'live' | 'polling'): string {
  switch (mode) {
    case 'live': return t('events.mode.live')
    case 'polling': return t('events.mode.polling')
    default: return t('events.mode.connecting')
  }
}

/** One event's snapshot thumbnail. */
function SnapshotImage(props: { event: DetectionEvent }) {
  return (
    <img
      class="event-thumb"
      alt={t('events.snapshotAlt', { type: props.event.type })}
      src={`data:image/jpeg;base64,${props.event.snapshotJpegBase64}`}
      loading="lazy"
    />
  )
}

/**
 * Recent detection events, pushed live over SSE (GET
 * /api/detection/events/stream) with automatic polling fallback — see
 * useEventStream. Each row shows time, type badge, the snapshot taken at
 * trigger time, dispatched actions, triggered zones / ML labels, a link to
 * the recorded clip when one exists, and the photo the event took once it
 * has saved. A filter row (type chips + label chips over the union of known
 * ML labels, pure logic in eventStreamCore's filterEvents) narrows the
 * visible rows without dropping the buffer. Clips and photos open the
 * shared in-dashboard media viewer (lib/viewerStore) — the same overlay the
 * gallery and the recording timeline use.
 */
export default function EventFeed(props: { readOnly?: () => boolean } = {}) {
  const stream = useEventStream()
  const { events, mode, total, loading, error } = stream
  const [typeFilter, setTypeFilter] = createSignal<EventFilter['type']>('all')
  const [labelFilter, setLabelFilter] = createSignal<string | null>(null)

  const filteredEvents = () => {
    const filtered = filterEvents(events(), { type: typeFilter(), label: labelFilter() })
    // The shared hook's persisted order (set in the next skin) reads through.
    return stream.filters().order === 'oldest' ? [...filtered].reverse() : filtered
  }
  const knownLabels = () => collectLabels(events())

  const onClear = async () => {
    // The destructive verb always asks first (classic confirmation dialect:
    // the native prompt with the localized text, as elsewhere in this skin).
    if (window.confirm(t('events.clearConfirm'))) await stream.clear()
  }

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M12 8v4l3 3" />
          <circle cx="12" cy="12" r="9" />
        </svg>
      }
      title={t('events.title')}
    >
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{tCount('events.count', events().length)}</span>
          <span
            class="event-stream-pill"
            classList={{
              'event-stream-pill-live': mode() === 'live',
              'event-stream-pill-polling': mode() === 'polling',
              'event-stream-pill-connecting': mode() === 'connecting',
            }}
            title={mode() === 'live' ? t('events.streamLiveTitle') : t('events.streamPollTitle')}
          >
            <span class="event-stream-dot" aria-hidden="true" />
            <span>{modeLabel(mode())}</span>
          </span>
          <a
            class="action-btn action-btn-ghost"
            href={detectionEventsExportUrl('csv', exportFilter(typeFilter()))}
            download="lenscast-events.csv"
          >
            <span>CSV</span>
          </a>
          <a
            class="action-btn action-btn-ghost"
            href={detectionEventsExportUrl('json', exportFilter(typeFilter()))}
            download="lenscast-events.json"
          >
            <span>JSON</span>
          </a>
          <Show when={props.readOnly?.() !== true}>
            <button type="button" class="action-btn action-btn-ghost" disabled={events().length === 0} onClick={() => void onClear()}>
              <span>{t('events.clearAll')}</span>
            </button>
          </Show>
        </div>

        <Show when={error()}>
          <span class="clients-cap-row" role="alert">
            {error()}
          </span>
        </Show>

        <Show when={events().length > 0}>
          <div class="event-feed-filters">
            <div class="gallery-filters" role="group" aria-label={t('events.filterTypeAria')}>
              <For each={TYPE_FILTERS}>
                {({ value, label }) => (
                  <button
                    type="button"
                    class="gallery-filter-btn"
                    classList={{ 'gallery-filter-active': typeFilter() === value }}
                    onClick={() => setTypeFilter(value)}
                  >
                    {label()}
                  </button>
                )}
              </For>
            </div>
            <div class="gallery-filters" role="group" aria-label={t('events.filterLabelAria')}>
              <button
                type="button"
                class="gallery-filter-btn"
                classList={{ 'gallery-filter-active': labelFilter() === null }}
                onClick={() => setLabelFilter(null)}
              >
                {t('events.allLabels')}
              </button>
              <For each={knownLabels()}>
                {(label) => (
                  <button
                    type="button"
                    class="gallery-filter-btn"
                    classList={{ 'gallery-filter-active': labelFilter() === label }}
                    onClick={() => setLabelFilter(label)}
                  >
                    {label}
                  </button>
                )}
              </For>
            </div>
          </div>
        </Show>
      </div>

      <Show
        when={filteredEvents().length > 0}
        fallback={
          <Show
            when={events().length > 0}
              fallback={
              <div class="status-banner status-banner-info stream-mode-hint" role="note">
                <span class="status-banner-dot" aria-hidden="true" />
                <span>{loading() ? t('events.loading') : t('events.empty')}</span>
              </div>
            }
          >
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('events.noMatch')}</span>
            </div>
          </Show>
        }
      >
        <For each={filteredEvents()}>
          {(event) => (
            <div class="event-feed-row">
              <Show when={event.snapshotJpegBase64} fallback={<div class="event-thumb event-thumb-empty" aria-hidden="true" />}>
                <Show when={event.photoId} fallback={<SnapshotImage event={event} />}>
                  <button
                    type="button"
                    class="event-thumb-btn"
                    onClick={() => openPhoto(event)}
                    title={t('events.viewPhoto')}
                    aria-label={t('events.viewPhoto')}
                  >
                    <SnapshotImage event={event} />
                  </button>
                </Show>
              </Show>
              <div class="event-feed-body">
                <div class="event-feed-line">
                  <span class={`event-badge event-badge-${event.type}`}>{eventTypeLabel(event.type)}</span>
                  <span class="event-feed-time">{timeLabel(event.timestampMs)}</span>
                  <Show when={event.acknowledgedAtMs == null}>
                    <span title={t('events.unreadBadge', { count: 1 })} aria-hidden="true">●</span>
                  </Show>
                </div>
                <div class="event-feed-line">
                  <Show when={event.dispatchedActions.length > 0} fallback={<span class="event-feed-actions">{t('events.noActions')}</span>}>
                    <span class="event-feed-actions">{orderedActions(event.dispatchedActions).map(actionLabel).join(' · ')}</span>
                  </Show>
                  <For each={eventClips(event)}>
                    {(clip, index) => (
                      <button
                        type="button"
                        class="event-clip-btn"
                        onClick={() => openClip(clip)}
                        title={clip.clipFileName || t('events.playClipTitle')}
                      >
                        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                          <polygon points="5 3 19 12 5 21 5 3" />
                        </svg>
                        <span>
                          {eventClips(event).length > 1 ? t('events.viewClipN', { n: index() + 1 }) : t('events.viewClip')}
                        </span>
                      </button>
                    )}
                  </For>
                  <Show when={event.photoId}>
                    <button
                      type="button"
                      class="event-clip-btn"
                      onClick={() => openPhoto(event)}
                      title={event.photoFileName || t('events.viewPhoto')}
                    >
                      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                        <rect x="3" y="5" width="18" height="14" rx="2" />
                        <circle cx="8.5" cy="10" r="1.5" />
                        <path d="M21 16l-5-5-9 8" />
                      </svg>
                      <span>{t('events.viewPhoto')}</span>
                    </button>
                  </Show>
                </div>
                <Show when={event.zones.length > 0 || eventLabels(event).length > 0}>
                  <div class="event-feed-line">
                    <For each={event.zones}>
                      {(zone) => <span class="event-zone-chip">{zone}</span>}
                    </For>
                    <For each={eventLabels(event)}>
                      {(label) => <span class="event-zone-chip event-label-chip">{label}</span>}
                    </For>
                  </div>
                </Show>
              </div>
            </div>
          )}
        </For>
        <Show when={total() != null && stream.hasMore()}>
          <div class="field-row">
            <span class="field-label">
              {t('events.showing', { shown: filteredEvents().length, total: total()! })}
            </span>
            <button
              type="button"
              class="action-btn action-btn-ghost"
              disabled={stream.loadingMore()}
              onClick={() => void stream.loadOlder()}
            >
              <span>{t('events.loadOlder')}</span>
            </button>
          </div>
        </Show>
      </Show>
    </SettingsCard>
  )
}
