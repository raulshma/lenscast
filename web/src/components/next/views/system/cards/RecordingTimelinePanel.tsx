import { For, Show } from 'solid-js'
import { dayLabel } from '../../../../../gallery/groupByDay'
import { todayKey } from '../../../../../lib/timeline'
import {
  createRecordingTimeline,
  HOUR_TICKS,
  markerTitle,
  openSegment,
  segmentStyle,
  segmentTitle,
  TRIGGER_LEGEND,
} from '../../../../../hooks/useRecordingTimeline'
import { dayGroupLabel, localeTag, t, tCount } from '../../../../../lib/i18n'
import { Panel } from '../../../ui'
import { SettingItem } from '../../../ui/SettingItem'

/**
 * NVR day view, ported from the classic RecordingTimeline onto the kit:
 * one horizontal 24h track of recording sessions (GET
 * /api/recordings/sessions?day=YYYY-MM-DD — newer than some server builds,
 * so a failed fetch degrades to a "no session data" note instead of an
 * error), with detection-event markers for the same local day overlaid from
 * the existing /api/detection/events feed. The marker fetch sends
 * ?day=YYYY-MM-DD (newer servers scope it server-side; older builds that
 * reject or ignore the param fall back to the default page, where the
 * client-side day filter in eventMarkers still narrows the markers). All
 * the positioning math — percent mapping, midnight clamping, overlap lanes,
 * day bucketing — lives in the pure lib/timeline module; segments with a
 * linked mediaId open the shared in-dashboard media viewer, like the event
 * feed's clip buttons. The timeline bar DOM (day picker, legend, track,
 * markers, ticks) keeps its classic classes, restyled as a data
 * visualization in views/cards.css (hairline track, REC segments in the
 * signal magenta, cyan now-line, mono ticks); only the card wrapper and
 * the note banners moved to the kit.
 */
export default function RecordingTimelinePanel() {
  // Thin skin over hooks/useRecordingTimeline (the useGalleryPager
  // precedent): day stepping, the day-guarded fetches, the derived layout
  // and the now-line clock (`withNowLine`, this skin's additive option)
  // live in the factory; this file keeps the kit markup.
  const { day, sessions, noSessionData, loading, segments, markers, lanes, changeDay, nowMs, nowPct, isToday } =
    createRecordingTimeline({ withNowLine: true })

  return (
    <Panel title={t('timeline.title')}>
      <SettingItem id="timeline.recordings">
        <div class="field-group">
        <div class="field-row">
          <div class="timeline-day-picker" role="group" aria-label={t('timeline.dayAria')}>
          <button
            type="button"
            class="timeline-day-btn"
            onClick={() => changeDay(-1)}
            data-tooltip={t('timeline.prevDay')}
            aria-label={t('timeline.prevDay')}
          >
            <svg aria-hidden="true" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24"><path d="M15 18l-6-6 6-6" /></svg>
          </button>
          <span class="timeline-day-label">{dayGroupLabel(dayLabel(day(), nowMs(), localeTag()))}</span>
          <button
            type="button"
            class="timeline-day-btn"
            onClick={() => changeDay(1)}
            disabled={day() === todayKey()}
            data-tooltip={t('timeline.nextDay')}
            aria-label={t('timeline.nextDay')}
          >
            <svg aria-hidden="true" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24"><path d="M9 18l6-6-6-6" /></svg>
          </button>
        </div>
        <span class="nx-mono">{tCount('timeline.sessions', sessions()?.length ?? 0)}</span>
        </div>
      </div>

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

      <div class="timeline-wrap">
        <div class="timeline-track" style={{ height: `${lanes() * 14 + 8}px` }}>
          <Show when={isToday()}>
            <div class="timeline-now" style={{ left: `${nowPct()}%` }} aria-hidden="true" />
          </Show>
          <For each={segments()}>
            {(seg) => (
              <Show
                when={seg.mediaId != null}
                fallback={
                  <span
                    class={`timeline-segment timeline-trigger-${seg.trigger}`}
                    style={segmentStyle(seg)}
                    title={segmentTitle(seg)}
                  />
                }
              >
                <button
                  type="button"
                  class={`timeline-segment timeline-trigger-${seg.trigger} timeline-segment-link`}
                  onClick={() => openSegment(seg)}
                  style={segmentStyle(seg)}
                  data-tooltip={segmentTitle(seg)}
                />
              </Show>
            )}
          </For>
        </div>

        <div class="timeline-markers">
          <For each={markers()}>
            {(marker) => (
              <span
                class={`timeline-marker timeline-marker-${marker.type}`}
                style={{ left: `${marker.pct}%` }}
                title={markerTitle(marker)}
              />
            )}
          </For>
        </div>

        <div class="timeline-ticks">
          <For each={HOUR_TICKS}>
            {(hour) => (
              <span class="timeline-tick" style={{ left: `${(hour / 24) * 100}%` }}>
                {String(hour).padStart(2, '0')}
              </span>
            )}
          </For>
        </div>
      </div>

      <Show when={!loading()} fallback={
        <div class="nx-banner nx-banner-neutral" role="note">
          {t('timeline.loading')}
        </div>
      }>
        <Show when={!noSessionData()} fallback={
          <div class="nx-banner nx-banner-neutral" role="note">
            {t('timeline.noSessionData')}
          </div>
        }>
          <Show when={(sessions()?.length ?? 0) > 0} fallback={
            <div class="nx-banner nx-banner-neutral" role="note">
              {t('timeline.noRecordings')}
            </div>
          }>
            <div class="nx-banner nx-banner-neutral" role="note">
              {t('timeline.hint')}
            </div>
          </Show>
        </Show>
      </Show>
      </SettingItem>
    </Panel>
  )
}
