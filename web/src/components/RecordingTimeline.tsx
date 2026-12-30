import { Show } from 'solid-js'
import { dayLabel } from '../gallery/groupByDay'
import { todayKey, dayStartMs } from '../lib/timeline'
import { createRecordingTimeline } from '../hooks/useRecordingTimeline'
import SettingsCard from './SettingsCard'
import TimelineTrack from './TimelineTrack'
import { dayGroupLabel, localeTag, t, tCount } from '../lib/i18n'

/**
 * NVR day view (classic skin): day picker over the shared TimelineTrack —
 * recording-session bars, detection markers and hour ticks positioned by
 * the pure lib/timeline math inside hooks/useRecordingTimeline, with the
 * camera's own day bounds/zone and server-resolved markers when the
 * server provides them, and the browser-local/events-feed fallback when
 * it doesn't. Segments with a linked mediaId and `ready` markers open
 * the shared in-dashboard media viewer (markers seek into the clip).
 */
export default function RecordingTimeline() {
  const tl = createRecordingTimeline()
  const { day, sessions, noSessionData, loading, changeDay } = tl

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
              aria-label={t('timeline.prevDay')}
            >
              ‹
            </button>
            <span class="timeline-day-label">{dayGroupLabel(dayLabel(day(), dayStartMs(todayKey(Date.now(), tl.zoneId())) ?? Date.now(), localeTag()))}</span>
            <button
              type="button"
              class="timeline-day-btn"
              onClick={() => changeDay(1)}
              disabled={tl.isToday()}
              title={t('timeline.nextDay')}
              aria-label={t('timeline.nextDay')}
            >
              ›
            </button>
            <button
              type="button"
              class="timeline-day-btn"
              onClick={() => void tl.refresh()}
              disabled={loading()}
              title={t('timeline.refresh')}
              aria-label={t('timeline.refresh')}
            >
              ↻
            </button>
          </div>
          <span class="field-value">{tCount('timeline.sessions', sessions()?.length ?? 0)}</span>
        </div>
      </div>

      <TimelineTrack timeline={tl} nativeTitles />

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
