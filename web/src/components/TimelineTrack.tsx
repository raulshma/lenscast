import { For, Show } from 'solid-js'
import {
  markerTitle,
  openSegment,
  segmentStyle,
  segmentTitle,
  TRIGGER_LEGEND,
  type RecordingTimeline,
} from '../hooks/useRecordingTimeline'
import { eventTypeLabel } from '../lib/eventPresentation'
import { t } from '../lib/i18n'

/**
 * The shared day-track markup both dashboards render (classic
 * RecordingTimeline + next RecordingTimelinePanel): legend, kind/label
 * marker filters, the session-bar track, the marker strip, hour ticks,
 * the grouped keyboard-accessible event list, and the coverage notes
 * (camera zone, verified-audio counts, pending publishing). All state
 * and math live in hooks/useRecordingTimeline + lib/timeline; this file
 * is presentation only, so the two skins cannot drift apart again.
 *
 * Playable markers (`ready` with a resolved media offset) are real
 * buttons on the strip and in the list and jump the shared viewer to
 * the moment; every other status stays visible text with its reason —
 * never a misleading jump (issue #50 plan §3/§5). The strip ticks are
 * decorative (the list carries the accessible names and exact times).
 *
 * Tooltip dialect: the classic skin gets native `title`s, the next skin
 * `data-tooltip` bubbles (its no-native-title gate) — hence the flag
 * instead of two copies of the markup.
 */
export default function TimelineTrack(props: {
  timeline: RecordingTimeline
  /** Classic skin: native tooltips. Next skin: data-tooltip bubbles. */
  nativeTitles?: boolean
  /** Draw the now-line (next skin only; it owns the ticking clock). */
  showNowLine?: boolean
}) {
  const tl = props.timeline
  const tip = (text: string) =>
    props.nativeTitles ? { title: text } : { 'data-tooltip': text }

  return (
    <>
      <div class="timeline-legend" aria-hidden="true">
        <For each={TRIGGER_LEGEND}>
          {({ trigger, label }) => (
            <span class={`timeline-legend-item timeline-trigger-${trigger}`}>
              <span class="timeline-legend-swatch" />
              {label()}
            </span>
          )}
        </For>
        <span class="timeline-legend-item">
          <span class="timeline-legend-swatch timeline-marker-swatch" />
          {t('timeline.detections')}
        </span>
      </div>

      <Show when={tl.availableTypes().length > 0 || tl.availableLabels().length > 0}>
        <div class="timeline-filters">
          <Show when={tl.availableTypes().length > 1}>
            <div class="timeline-filter-group" role="group" aria-label={t('timeline.filters.kind')}>
              <For each={tl.availableTypes()}>
                {(type) => (
                  <button
                    type="button"
                    class="timeline-filter-chip"
                    aria-pressed={tl.markerTypeFilter().includes(type)}
                    onClick={() => tl.toggleMarkerType(type)}
                  >
                    {eventTypeLabel(type)}
                  </button>
                )}
              </For>
            </div>
          </Show>
          <Show when={tl.availableLabels().length > 0}>
            <div class="timeline-filter-group" role="group" aria-label={t('timeline.filters.label')}>
              <For each={tl.availableLabels()}>
                {(label) => (
                  <button
                    type="button"
                    class="timeline-filter-chip"
                    aria-pressed={tl.markerLabelFilter().includes(label)}
                    onClick={() => tl.toggleMarkerLabel(label)}
                  >
                    {label}
                  </button>
                )}
              </For>
            </div>
          </Show>
          <Show when={tl.filtersActive()}>
            <button type="button" class="timeline-filter-chip timeline-filter-clear" onClick={() => tl.clearMarkerFilters()}>
              {t('timeline.filters.clear')}
            </button>
          </Show>
        </div>
      </Show>

      <div class="timeline-wrap">
        <div class="timeline-track" style={{ height: `${tl.lanes() * 14 + 8}px` }}>
          <Show when={props.showNowLine && tl.isToday()}>
            <div class="timeline-now" style={{ left: `${tl.nowPct()}%` }} aria-hidden="true" />
          </Show>
          <For each={tl.segments()}>
            {(seg) => (
              <Show
                when={seg.mediaId != null}
                fallback={
                  <span
                    class={`timeline-segment timeline-trigger-${seg.trigger}${seg.hasAudio === false ? ' timeline-segment-no-audio' : ''}`}
                    style={segmentStyle(seg)}
                    {...tip(segmentTitle(seg, tl.zoneId()))}
                  />
                }
              >
                <button
                  type="button"
                  class={`timeline-segment timeline-trigger-${seg.trigger} timeline-segment-link${seg.hasAudio === false ? ' timeline-segment-no-audio' : ''}`}
                  onClick={() => openSegment(seg)}
                  style={segmentStyle(seg)}
                  aria-label={segmentTitle(seg, tl.zoneId())}
                  {...tip(segmentTitle(seg, tl.zoneId()))}
                />
              </Show>
            )}
          </For>
        </div>

        <div class="timeline-markers">
          <For each={tl.markers()}>
            {(marker) => (
              <Show
                when={marker.playable}
                fallback={
                  <span
                    class={`timeline-marker timeline-marker-${marker.type}`}
                    style={{ left: `${marker.pct}%` }}
                    aria-hidden="true"
                    {...tip(markerTitle(marker, tl.zoneId()))}
                  />
                }
              >
                <button
                  type="button"
                  class="timeline-marker-btn"
                  style={{ left: `${marker.pct}%` }}
                  aria-label={markerTitle(marker, tl.zoneId())}
                  {...tip(markerTitle(marker, tl.zoneId()))}
                  onClick={() => tl.openMarker(marker)}
                >
                  <span class={`timeline-marker timeline-marker-${marker.type}`} aria-hidden="true" />
                </button>
              </Show>
            )}
          </For>
        </div>

        <div class="timeline-ticks" aria-hidden="true">
          <For each={tl.hourTicks()}>
            {(tick) => (
              <span class="timeline-tick" style={{ left: `${tick.pct}%` }}>
                {tick.label}
              </span>
            )}
          </For>
        </div>
      </div>

      <Show when={tl.markerGroups().length > 0}>
        <div class="timeline-events">
          <span class="timeline-events-heading">{t('timeline.eventsHeading')}</span>
          <ul class="timeline-event-groups">
            <For each={tl.markerGroups()}>
              {(group) => (
                <li>
                  <ul class="timeline-event-group">
                    <For each={group.markers}>
                      {(marker) => (
                        <li>
                          <Show
                            when={marker.playable}
                            fallback={<span class="timeline-event-name">{markerTitle(marker, tl.zoneId())}</span>}
                          >
                            <button
                              type="button"
                              class="timeline-event-btn"
                              aria-label={markerTitle(marker, tl.zoneId())}
                              onClick={() => tl.openMarker(marker)}
                            >
                              {markerTitle(marker, tl.zoneId())}
                            </button>
                          </Show>
                        </li>
                      )}
                    </For>
                  </ul>
                </li>
              )}
            </For>
          </ul>
        </div>
      </Show>

      <Show when={tl.zoneId() || tl.hasPending() || tl.markersTruncated() || (tl.sessions()?.length ?? 0) > 0}>
        <div class="timeline-meta-row">
          <Show when={tl.zoneId()}>
            <span class="timeline-meta-chip">{t('timeline.zone', { zone: tl.zoneId()! })}</span>
          </Show>
          <Show when={(tl.sessions()?.length ?? 0) > 0}>
            <span class="timeline-meta-chip">
              {t('timeline.audio.coverage', {
                with: String(tl.audio().withAudio),
                without: String(tl.audio().withoutAudio),
                unknown: String(tl.audio().unknown),
              })}
            </span>
          </Show>
          <Show when={tl.hasPending()}>
            <span class="timeline-meta-chip" role="note">{t('timeline.pendingNote')}</span>
          </Show>
          <Show when={tl.markersTruncated()}>
            <span class="timeline-meta-chip" role="note">{t('timeline.markersTruncated')}</span>
          </Show>
        </div>
      </Show>
    </>
  )
}
