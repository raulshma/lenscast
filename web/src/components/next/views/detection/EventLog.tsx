import { createMemo, createSignal, For, onCleanup, Show, type Accessor } from 'solid-js'
import type { DetectionEvent } from '../../../../types'
import { displayFilter, eventFilterParams, useEventStream, type EventFeedFilters } from '../../../../hooks/useEventStream'
import { detectionEventsExportUrl } from '../../../../api/client'
import { collectLabels, collectZones, eventClips, eventKey, filterEvents } from '../../../../hooks/eventStreamCore'
import {
  TYPE_FILTERS, actionLabel, eventLabels, eventTypeLabel, eventValueLabel,
  openClip, openPhoto, orderedActions, timeLabel,
} from '../../../../lib/eventPresentation'
import { t, tCount } from '../../../../lib/i18n'
import { cachedByKey } from '../../../../lib/cachedByKey'
import { observeChildTransitions } from '../../lib/animateList'
import { Panel, Led, Badge, Segmented, Empty, Button, ConfirmDialog, TextInput, Select, pushToast } from '../../ui'
import { SettingItem, useInspectorReadOnly } from '../../ui/SettingItem'
import EventDetail from './EventDetail'

const MODE_LEDS = { live: 'ok', polling: 'warn', connecting: 'off' } as const

function modeText(mode: 'connecting' | 'live' | 'polling'): string {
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
      class="nx-log-thumb"
      alt={t('events.snapshotAlt', { type: props.event.type })}
      src={`data:image/jpeg;base64,${props.event.snapshotJpegBase64}`}
      loading="lazy"
    />
  )
}

/**
 * The event journal — the news this view opens for: rows pushed live over
 * SSE with polling fallback (useEventStream), a persisted filter row
 * (type/read-state/search/labels/zones/gate/media/dates, applied
 * server-side), cursor paging, triage (acknowledge, select-bulk-ack,
 * per-event and selected delete, confirmed clear-all), a detail drawer
 * for the full diagnostics, and CSV/JSON export honouring the same
 * filters. Colour stays out except where a genuine fault (tamper)
 * speaks red.
 */
export default function EventLog(props: { readOnly?: () => boolean } = {}) {
  const readOnly = useInspectorReadOnly(props.readOnly)
  const stream = useEventStream()
  const { events, mode, total, unread, loading, loadingMore, error, filters, setFilters } = stream

  const [confirmClear, setConfirmClear] = createSignal(false)
  const [confirmBulkDelete, setConfirmBulkDelete] = createSignal(false)
  const [selectMode, setSelectMode] = createSignal(false)
  const [selected, setSelected] = createSignal<Set<string>>(new Set<string>())
  const [selectedId, setSelectedId] = createSignal<string | null>(null)

  // The buffer merges newest-first (the SSE/poll shape); the Oldest-first
  // view is the same loaded set read backwards — server paging already
  // walked oldest-first behind the cursor, so the rows are all here.
  const filteredEvents = createMemo(() => {
    const filtered = filterEvents(events(), displayFilter(filters()))
    return filters().order === 'oldest' ? [...filtered].reverse() : filtered
  })
  const filteredEventKeys = createMemo(() => filteredEvents().map((event) => eventKey(event)))
  const knownLabels = () => collectLabels(events())
  const knownZones = () => collectZones(events())

  // Whether any narrowing filter is set (order excluded: it sorts, never
  // filters). A zero-match filter must not read as an empty log — the
  // filtered server total is 0 while events exist, so emptiness is read
  // off the filter state, not the result count.
  const hasActiveFilters = () => {
    const current = filters()
    return current.type !== 'all' || current.readState !== 'all' ||
      current.labels.length > 0 || current.zones.length > 0 ||
      current.gateOutcome != null || current.hasClip || current.hasPhoto ||
      current.q.trim() !== '' || current.fromDay !== '' || current.toDay !== ''
  }

  const selectedEvent: Accessor<DetectionEvent | undefined> = () =>
    events().find((event) => event.id === selectedId())
  const selectedIndex = createMemo(() => {
    const id = selectedId()
    return id == null ? -1 : filteredEvents().findIndex((event) => event.id === id)
  })

  const toggleListValue = (list: string[], value: string) =>
    list.includes(value) ? list.filter((entry) => entry !== value) : [...list, value]

  const toggleSelected = (id: string) => {
    setSelected((prev) => {
      const next = new Set(prev)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  }

  const exitSelectMode = () => {
    setSelectMode(false)
    setSelected(new Set<string>())
  }

  const openDetail = (id: string) => setSelectedId(id)
  const closeDetail = () => {
    const id = selectedId()
    setSelectedId(null)
    if (id) {
      // Focus returns to the row's Details key (the drawer traps focus while open).
      setTimeout(() => {
        const escaped = typeof CSS !== 'undefined' && 'escape' in CSS ? CSS.escape(id) : id.replace(/["\\]/g, '\\$&')
        document.querySelector<HTMLElement>(`[data-event-details="${escaped}"]`)?.focus()
      }, 0)
    }
  }

  const stepDetail = (delta: number) => {
    const list = filteredEvents()
    const next = list[selectedIndex() + delta]
    if (next) setSelectedId(next.id)
  }

  const reportFailure = (ok: boolean) => {
    if (!ok) pushToast('danger', error() || t('events.loadFailed'))
  }

  const doAckSelected = async (acknowledged: boolean) => {
    const ok = await stream.ack([...selected()], acknowledged)
    reportFailure(ok)
    if (ok) exitSelectMode()
  }

  const doDeleteSelected = async () => {
    setConfirmBulkDelete(false)
    const ok = await stream.deleteEvents([...selected()])
    reportFailure(ok)
    if (ok) exitSelectMode()
  }

  const doClear = async () => {
    setConfirmClear(false)
    const ok = await stream.clear()
    reportFailure(ok)
  }

  const exportUrl = (format: 'csv' | 'json') => {
    const current = filters()
    return detectionEventsExportUrl(
      format,
      current.type === 'all' ? undefined : current.type,
      eventFilterParams(current),
    )
  }

  return (
    <Panel
      title={t('events.title')}
      badge={
        <>
          <Badge tone="neutral" mono>
            <Led tone={MODE_LEDS[mode()]} />
            {modeText(mode())} · {tCount('events.count', events().length)}
          </Badge>
          <Show when={unread() > 0}>
            <Badge tone="warning" mono>{t('events.unreadBadge', { count: unread() })}</Badge>
          </Show>
        </>
      }
      actions={
        <>
          <a class="nx-btn nx-btn-ghost nx-btn-sm" href={exportUrl('csv')}>
            CSV
          </a>
          <a class="nx-btn nx-btn-ghost nx-btn-sm" href={exportUrl('json')}>
            JSON
          </a>
          <Show when={!readOnly()}>
            <Show
              when={selectMode()}
              fallback={
                <Button size="sm" variant="ghost" disabled={events().length === 0} onClick={() => setSelectMode(true)} ariaLabel={t('events.selectMode')}>
                  {t('events.selectMode')}
                </Button>
              }
            >
              <Button size="sm" variant="ghost" onClick={exitSelectMode} ariaLabel={t('events.exitSelect')}>
                {t('events.exitSelect')}
              </Button>
            </Show>
            <Button size="sm" variant="ghost" disabled={events().length === 0} onClick={() => setConfirmClear(true)} ariaLabel={t('events.clearAll')}>
              {t('events.clearAll')}
            </Button>
          </Show>
        </>
      }
    >
      <SettingItem id="events.list">
        <Show when={error()}>
          <span class="nx-field-hint" role="alert">
            {error()}{' '}
            <button type="button" class="nx-log-clip" onClick={() => void stream.refresh()}>
              {t('audit.refresh')}
            </button>
          </span>
        </Show>

        {/* Once the first page has landed the filters stay mounted whatever
            the filtered total — gating on total > 0 hid the whole bar at
            zero matches, stranding the user with no way to clear the
            filter that produced them. */}
        <Show when={total() != null}>
          <div class="nx-log-filters">
            <div class="nx-log-line">
              <Segmented
                options={TYPE_FILTERS.map(({ value, label }) => ({ value, label: label() }))}
                value={filters().type}
                onChange={(v) => setFilters({ type: v as EventFeedFilters['type'] })}
                ariaLabel={t('events.filterTypeAria')}
              />
              <Segmented
                options={[
                  { value: 'all', label: t('events.read.all') },
                  { value: 'unread', label: t('events.read.unread') },
                  { value: 'read', label: t('events.read.read') },
                ]}
                value={filters().readState}
                onChange={(v) => setFilters({ readState: v as EventFeedFilters['readState'] })}
                ariaLabel={t('events.filterReadAria')}
              />
              <Segmented
                options={[
                  { value: 'newest', label: t('events.sort.newest') },
                  { value: 'oldest', label: t('events.sort.oldest') },
                ]}
                value={filters().order}
                onChange={(v) => setFilters({ order: v as EventFeedFilters['order'] })}
                ariaLabel={t('events.filterSortAria')}
              />
            </div>
            <TextInput
              value={filters().q}
              onInput={(v) => setFilters({ q: v })}
              placeholder={t('events.searchPlaceholder')}
              ariaLabel={t('events.searchPlaceholder')}
            />
            <Show when={knownLabels().length > 0}>
              <div class="nx-log-labels" role="group" aria-label={t('events.filterLabelAria')}>
                <For each={knownLabels()}>
                  {(label) => (
                    <button
                      type="button"
                      class="nx-chip"
                      classList={{ 'nx-chip-active': filters().labels.includes(label) }}
                      aria-pressed={filters().labels.includes(label)}
                      onClick={() => setFilters({ labels: toggleListValue(filters().labels, label) })}
                    >
                      {label}
                    </button>
                  )}
                </For>
              </div>
            </Show>
            <Show when={knownZones().length > 0}>
              <div class="nx-log-labels" role="group" aria-label={t('events.filterZoneAria')}>
                <For each={knownZones()}>
                  {(zone) => (
                    <button
                      type="button"
                      class="nx-chip"
                      classList={{ 'nx-chip-active': filters().zones.includes(zone) }}
                      aria-pressed={filters().zones.includes(zone)}
                      onClick={() => setFilters({ zones: toggleListValue(filters().zones, zone) })}
                    >
                      {zone}
                    </button>
                  )}
                </For>
              </div>
            </Show>
            <div class="nx-log-line">
              <Select
                small
                ariaLabel={t('events.filterGateAria')}
                value={filters().gateOutcome ?? ''}
                options={[
                  { value: '', label: t('events.gate.all') },
                  { value: 'passed', label: t('events.gate.passed') },
                  { value: 'no_verdict', label: t('events.gate.noVerdict') },
                  { value: 'off', label: t('events.gate.off') },
                ]}
                onChange={(v) => setFilters({ gateOutcome: v === '' ? null : v })}
              />
              <button
                type="button"
                class="nx-chip"
                classList={{ 'nx-chip-active': filters().hasClip }}
                aria-pressed={filters().hasClip}
                onClick={() => setFilters({ hasClip: !filters().hasClip })}
              >
                {t('events.hasClip')}
              </button>
              <button
                type="button"
                class="nx-chip"
                classList={{ 'nx-chip-active': filters().hasPhoto }}
                aria-pressed={filters().hasPhoto}
                onClick={() => setFilters({ hasPhoto: !filters().hasPhoto })}
              >
                {t('events.hasPhoto')}
              </button>
              <TextInput
                type="date"
                small
                value={filters().fromDay}
                ariaLabel={t('events.dateFrom')}
                onInput={(v) => setFilters({ fromDay: v })}
              />
              <TextInput
                type="date"
                small
                value={filters().toDay}
                ariaLabel={t('events.dateTo')}
                onInput={(v) => setFilters({ toDay: v })}
              />
            </div>
          </div>
        </Show>

        <Show when={selectMode()}>
          <div class="nx-log-line nx-log-bulk" role="group" aria-label={t('events.selectedCount', { count: selected().size })}>
            <span class="nx-mono">{t('events.selectedCount', { count: selected().size })}</span>
            <Button size="sm" variant="ghost" disabled={selected().size === 0} onClick={() => void doAckSelected(true)}>
              {t('events.ack')}
            </Button>
            <Button size="sm" variant="ghost" disabled={selected().size === 0} onClick={() => void doAckSelected(false)}>
              {t('events.unack')}
            </Button>
            <Show when={unread() > 0}>
              <Button
                size="sm"
                variant="ghost"
                onClick={() => void stream.ackMatching(true).then(reportFailure)}
              >
                {t('events.ackMatching')}
              </Button>
            </Show>
            <Show when={!readOnly()}>
              <Button size="sm" variant="danger-soft" disabled={selected().size === 0} onClick={() => setConfirmBulkDelete(true)}>
                {t('events.deleteSelected')}
              </Button>
            </Show>
          </div>
        </Show>

        <Show
          when={!loading() || filteredEvents().length > 0}
          fallback={<Empty title={t('events.loading')} />}
        >
          <Show
            when={filteredEvents().length > 0}
            fallback={<Empty title={hasActiveFilters() ? t('events.noMatch') : t('events.empty')} />}
          >
            <div
              class="nx-log"
              role="list"
              ref={(el: HTMLDivElement) => {
                const stop = observeChildTransitions(el)
                onCleanup(stop)
              }}
            >
              <For each={filteredEventKeys()}>
                {(key) => {
                  const event = cachedByKey(filteredEvents, (entry) => eventKey(entry), key) as Accessor<DetectionEvent>
                  const clips = createMemo(() => eventClips(event()))
                  const isUnread = createMemo(() => event().acknowledgedAtMs == null)
                  const valueLabel = createMemo(() => eventValueLabel(event()))
                  return (
                    <div
                      class="nx-log-row"
                      role="listitem"
                      classList={{
                        'nx-log-row-fault': event().type === 'tamper',
                        'nx-log-row-unread': isUnread(),
                        'nx-log-row-selected': selected().has(event().id),
                      }}
                    >
                      <Show when={selectMode()}>
                        <input
                          type="checkbox"
                          class="nx-log-select"
                          checked={selected().has(event().id)}
                          aria-label={t('events.viewDetails')}
                          onChange={() => toggleSelected(event().id)}
                        />
                      </Show>
                      <Show when={event().snapshotJpegBase64} fallback={<div class="nx-log-thumb nx-log-thumb-empty" aria-hidden="true" />}>
                        <Show
                          when={event().photoId}
                          fallback={
                            <button
                              type="button"
                              class="nx-log-thumb-btn"
                              onClick={() => openDetail(event().id)}
                              aria-label={t('events.viewDetails')}
                            >
                              <SnapshotImage event={event()} />
                            </button>
                          }
                        >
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
                          <span class={`nx-tag nx-tag-${event().type}`}>{eventTypeLabel(event().type)}</span>
                          <span class="nx-log-time nx-mono">{timeLabel(event().timestampMs)}</span>
                          <Show when={isUnread()}>
                            <span class="nx-log-unread-dot" data-tooltip={t('events.unreadBadge', { count: 1 })} aria-hidden="true">●</span>
                          </Show>
                          <Show when={valueLabel()}>
                            <span class="nx-log-action nx-mono">{valueLabel()}</span>
                          </Show>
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
                          <button
                            type="button"
                            class="nx-log-clip"
                            data-event-details={event().id}
                            aria-label={t('events.viewDetails')}
                            onClick={() => openDetail(event().id)}
                          >
                            {t('events.viewDetails')}
                          </button>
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
                              {(zone) => (
                                <button
                                  type="button"
                                  class="nx-chip"
                                  classList={{ 'nx-chip-active': filters().zones.includes(zone) }}
                                  aria-pressed={filters().zones.includes(zone)}
                                  aria-label={t('events.filterZoneAria')}
                                  onClick={() => setFilters({ zones: toggleListValue(filters().zones, zone) })}
                                >
                                  {zone}
                                </button>
                              )}
                            </For>
                            <For each={eventLabels(event())}>
                              {(label) => (
                                <button
                                  type="button"
                                  class="nx-chip nx-log-chip-label"
                                  classList={{ 'nx-chip-active': filters().labels.includes(label) }}
                                  aria-pressed={filters().labels.includes(label)}
                                  aria-label={t('events.filterLabelAria')}
                                  onClick={() => setFilters({ labels: toggleListValue(filters().labels, label) })}
                                >
                                  {label}
                                </button>
                              )}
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
        </Show>

        {/* The footer lives outside the non-empty branch: at zero matches
            it still stands below the empty state with its count (Showing
            0 of 0) instead of vanishing with the rows. */}
        <Show when={total() != null}>
          <div class="nx-log-line nx-log-foot">
            <span class="nx-field-hint">
              {t('events.showing', { shown: filteredEvents().length, total: total()! })}
            </span>
            <Show when={stream.hasMore()}>
              <Button size="sm" variant="ghost" disabled={loadingMore()} onClick={() => void stream.loadOlder()}>
                {t('events.loadOlder')}
              </Button>
            </Show>
          </div>
        </Show>

        <EventDetail
          event={selectedEvent}
          open={selectedId() != null}
          onClose={closeDetail}
          hasPrev={selectedIndex() > 0}
          hasNext={selectedIndex() >= 0 && selectedIndex() < filteredEvents().length - 1}
          onPrev={() => stepDetail(-1)}
          onNext={() => stepDetail(1)}
          readOnly={readOnly()}
          onAck={(event, acknowledged) => {
            void stream.ack([event.id], acknowledged).then(reportFailure)
          }}
          onDelete={(event) => {
            void stream.deleteEvents([event.id]).then((ok) => {
              reportFailure(ok)
              if (ok) closeDetail()
            })
          }}
        />

        <ConfirmDialog
          open={confirmClear()}
          title={t('events.clearAll')}
          message={t('events.clearConfirm')}
          danger
          onConfirm={() => void doClear()}
          onClose={() => setConfirmClear(false)}
        />
        <ConfirmDialog
          open={confirmBulkDelete()}
          title={t('events.deleteSelected')}
          message={t('events.deleteConfirm')}
          danger
          onConfirm={() => void doDeleteSelected()}
          onClose={() => setConfirmBulkDelete(false)}
        />
      </SettingItem>
    </Panel>
  )
}
