import { createMemo, createSignal, For, onCleanup, Show, type Accessor } from 'solid-js'
import type { DetectionEvent } from '../../../../types'
import { useEventStream } from '../../../../hooks/useEventStream'
import { detectionEventsExportUrl } from '../../../../api/client'
import { collectLabels, eventClips, eventKey, filterEvents, type EventFilter } from '../../../../hooks/eventStreamCore'
import { TYPE_FILTERS, actionLabel, eventLabels, exportFilter, openClip, openPhoto, orderedActions, timeLabel } from '../../../../lib/eventPresentation'
import { t, tCount } from '../../../../lib/i18n'
import { cachedByKey } from '../../../../lib/cachedByKey'
import { observeChildTransitions } from '../../lib/animateList'
import { Panel, Led, Badge, Segmented, Empty, Button } from '../../ui'
import { SettingItem, useInspectorReadOnly } from '../../ui/SettingItem'

const MODE_LEDS = { live: 'ok', polling: 'warn', connecting: 'off' } as const

/** One event's snapshot thumbnail. */
function SnapshotImage(props: { event: DetectionEvent }) {
  return (
    <img
      class="nx-log-thumb"
      alt={t('events.snapshotAlt', { type: props.event.type })}
      src={`data:image/jpeg;base64,${props.event.snapshotJpegBase64}`}
    />
  )
}

/**
 * The event journal — the news this view opens for: rows pushed live over
 * SSE with polling fallback (useEventStream), type + label filters,
 * CSV/JSON export, and clips and photos that open the shared media viewer.
 * Each row reads as one quiet instrument line — timestamp and event in the
 * first row, dispatched actions under it — and colour stays out except
 * where a genuine fault (tamper) speaks red.
 */
export default function EventLog(props: { readOnly?: () => boolean } = {}) {
  const readOnly = useInspectorReadOnly(props.readOnly)
  const { events, mode, clear } = useEventStream()
  const [typeFilter, setTypeFilter] = createSignal<EventFilter['type']>('all')
  const [labelFilter, setLabelFilter] = createSignal<string | null>(null)

  const filteredEvents = createMemo(() => filterEvents(events(), { type: typeFilter(), label: labelFilter() }))
  const filteredEventKeys = createMemo(() => filteredEvents().map((event) => eventKey(event)))
  const knownLabels = () => collectLabels(events())

  return (
    <Panel
      title={t('events.title')}
      badge={
        <Badge tone="neutral" mono>
          <Led tone={MODE_LEDS[mode()]} />
          {tCount('events.count', events().length)}
        </Badge>
      }
      actions={
        <>
          <a class="nx-btn nx-btn-ghost nx-btn-sm" href={detectionEventsExportUrl('csv', exportFilter(typeFilter()))} download="lenscast-events.csv">
            CSV
          </a>
          <a class="nx-btn nx-btn-ghost nx-btn-sm" href={detectionEventsExportUrl('json', exportFilter(typeFilter()))} download="lenscast-events.json">
            JSON
          </a>
          <Show when={!readOnly()}>
            <Button size="sm" variant="ghost" disabled={events().length === 0} onClick={clear} ariaLabel={t('events.clearAll')}>
              {t('events.clearAll')}
            </Button>
          </Show>
        </>
      }
    >
      <SettingItem id="events.list">
      <Show when={events().length > 0}>
        <div class="nx-log-filters">
          <Segmented
            options={TYPE_FILTERS.map(({ value, label }) => ({ value, label: label() }))}
            value={typeFilter()}
            onChange={(v) => setTypeFilter(v as EventFilter['type'])}
            ariaLabel={t('events.filterTypeAria')}
          />
          <div class="nx-log-labels" role="group" aria-label={t('events.filterLabelAria')}>
            <button
              type="button"
              class="nx-chip"
              classList={{ 'nx-chip-active': labelFilter() === null }}
              onClick={() => setLabelFilter(null)}
            >
              {t('events.allLabels')}
            </button>
            <For each={knownLabels()}>
              {(label) => (
                <button
                  type="button"
                  class="nx-chip"
                  classList={{ 'nx-chip-active': labelFilter() === label }}
                  onClick={() => setLabelFilter(label)}
                >
                  {label}
                </button>
              )}
            </For>
          </div>
        </div>
      </Show>

      <Show
        when={filteredEvents().length > 0}
        fallback={
          <Show
            when={events().length > 0}
            fallback={<Empty title={t('events.empty')} />}
          >
            <Empty title={t('events.noMatch')} />
          </Show>
        }
      >
        <div
          class="nx-log"
          ref={(el: HTMLDivElement) => {
            const stop = observeChildTransitions(el)
            onCleanup(stop)
          }}
        >
          <For each={filteredEventKeys()}>
            {(key) => {
              const event = cachedByKey(filteredEvents, (entry) => eventKey(entry), key) as Accessor<DetectionEvent>
              // A session that keeps going records several clips; each gets
              // its own button, numbered only when there is more than one.
              const clips = createMemo(() => eventClips(event()))
              return (
                <div class="nx-log-row" classList={{ 'nx-log-row-fault': event().type === 'tamper' }}>
                  <Show when={event().snapshotJpegBase64} fallback={<div class="nx-log-thumb nx-log-thumb-empty" aria-hidden="true" />}>
                    <Show when={event().photoId} fallback={<SnapshotImage event={event()} />}>
                      <button
                        type="button"
                        class="nx-log-thumb-btn"
                        onClick={() => openPhoto(event())}
                        aria-label={t('events.viewPhoto')}
                        data-tooltip={t('events.viewPhoto')}
                      >
                        <SnapshotImage event={event()} />
                      </button>
                    </Show>
                  </Show>
                  <div class="nx-log-body">
                    <div class="nx-log-line">
                      <span class={`nx-tag nx-tag-${event().type}`}>{event().type}</span>
                      <span class="nx-log-time nx-mono">{timeLabel(event().timestampMs)}</span>
                      <For each={clips()}>
                        {(clip, index) => (
                          <button
                            type="button"
                            class="nx-log-clip"
                            onClick={() => openClip(clip)}
                            data-tooltip={clip.clipFileName || t('events.playClipTitle')}
                          >
                            {clips().length > 1 ? t('events.viewClipN', { n: index() + 1 }) : t('events.viewClip')}
                          </button>
                        )}
                      </For>
                      <Show when={event().photoId}>
                        <button
                          type="button"
                          class="nx-log-clip"
                          onClick={() => openPhoto(event())}
                          data-tooltip={event().photoFileName || t('events.viewPhoto')}
                        >
                          {t('events.viewPhoto')}
                        </button>
                      </Show>
                    </div>
                    <div class="nx-log-line nx-log-actions">
                      <Show when={event().dispatchedActions.length > 0} fallback={<span>{t('events.noActions')}</span>}>
                        <For each={orderedActions(event().dispatchedActions)}>
                          {(action) => <span class="nx-log-action">{actionLabel(action)}</span>}
                        </For>
                      </Show>
                    </div>
                    <Show when={event().zones.length > 0 || eventLabels(event()).length > 0}>
                      <div class="nx-log-line nx-log-chips">
                        <For each={event().zones}>
                          {(zone) => <span class="nx-chip">{zone}</span>}
                        </For>
                        <For each={eventLabels(event())}>
                          {(label) => <span class="nx-chip nx-log-chip-label">{label}</span>}
                        </For>
                      </div>
                    </Show>
                  </div>
                </div>
              )
            }}
          </For>
        </div>
      </Show>
      </SettingItem>
    </Panel>
  )
}
