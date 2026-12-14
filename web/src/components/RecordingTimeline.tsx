import { For, Show } from 'solid-js'
import { dayLabel } from '../gallery/groupByDay'
import { todayKey } from '../lib/timeline'
import {
  createRecordingTimeline,
  HOUR_TICKS,
  markerTitle,
  openSegment,
  segmentStyle,
  segmentTitle,
  TRIGGER_LEGEND,
} from '../hooks/useRecordingTimeline'
import SettingsCard from './SettingsCard'
import { dayGroupLabel, localeTag, t, tCount } from '../lib/i18n'

/**
 * NVR day view: one horizontal 24h track of recording sessions (GET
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
 * feed's clip buttons.
 */
export default function RecordingTimeline() {
  // Thin skin over hooks/useRecordingTimeline (the useGalleryPager
  // precedent): day stepping, the day-guarded session/marker fetches and
  // the derived track layout live in the factory; this file keeps the
  // classic markup. No now-line clock here — that stays the next panel's
  // additive `withNowLine` option.
  const { day, sessions, noSessionData, loading, segments, markers, lanes, changeDay } =
    createRecordingTimeline()

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <rect x="3" y="5" width="18" height="14" rx="2" />
          <path d="M3 10h18" />
          <path d="M8 5v14" />
          <path d="M16 5v14" />
          <path d="M3 15h18" />
        </svg>
      }
      title={t('timeline.title')}
    >
      <div class="field-group">
        <div class="field-row">
          <div class="timeline-day-picker" role="group" aria-label={t('timeline.dayAria')}>
            <button
              type="button"
              class="timeline-day-btn"
              onClick={() => changeDay(-1)}
              title={t('timeline.prevDay')}
            >
              ‹
            </button>
            <span class="timeline-day-label">{dayGroupLabel(dayLabel(day(), Date.now(), localeTag()))}</span>
            <button
              type="button"
              class="timeline-day-btn"
              onClick={() => changeDay(1)}
              disabled={day() === todayKey()}
              title={t('timeline.nextDay')}
            >
              ›
            </button>
          </div>
          <span class="field-value">{tCount('timeline.sessions', sessions()?.length ?? 0)}</span>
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
      </div>

      <div class="timeline-wrap">
        <div class="timeline-track" style={{ height: `${lanes() * 14 + 8}px` }}>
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
                  title={segmentTitle(seg)}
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
        <div class="status-banner status-banner-info stream-mode-hint" role="note">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('timeline.loading')}</span>
        </div>
      }>
        <Show when={!noSessionData()} fallback={
          <div class="status-banner status-banner-info stream-mode-hint" role="note">
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{t('timeline.noSessionData')}</span>
          </div>
        }>
          <Show when={(sessions()?.length ?? 0) > 0} fallback={
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('timeline.noRecordings')}</span>
            </div>
          }>
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('timeline.hint')}</span>
            </div>
          </Show>
        </Show>
      </Show>
    </SettingsCard>
  )
}
