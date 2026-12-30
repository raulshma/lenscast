import { Show } from 'solid-js'
import { dayLabel } from '../../../../../gallery/groupByDay'
import { todayKey, dayStartMs } from '../../../../../lib/timeline'
import { createRecordingTimeline } from '../../../../../hooks/useRecordingTimeline'
import TimelineTrack from '../../../../TimelineTrack'
import { dayGroupLabel, localeTag, t, tCount } from '../../../../../lib/i18n'
import { Panel } from '../../../ui'
import { SettingItem } from '../../../ui/SettingItem'

/**
 * NVR day view, next-kit skin of the classic RecordingTimeline: the
 * shared TimelineTrack (session bars, server-resolved or legacy-fallback
 * markers, camera-zone hour ticks) inside the kit Panel, restyled by
 * views/cards.css. This skin alone opts into the now-line clock
 * (`withNowLine` + `showNowLine`) and the data-tooltip dialect
 * (`nativeTitles` off — the shared track lives outside next/, and this
 * file carries no native titles of its own).
 */
export default function RecordingTimelinePanel() {
  const tl = createRecordingTimeline({ withNowLine: true })
  const { day, sessions, noSessionData, loading, changeDay, nowMs } = tl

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
          <span class="timeline-day-label">{dayGroupLabel(dayLabel(day(), dayStartMs(todayKey(nowMs(), tl.zoneId())) ?? nowMs(), localeTag()))}</span>
          <button
            type="button"
            class="timeline-day-btn"
            onClick={() => changeDay(1)}
            disabled={tl.isToday()}
            data-tooltip={t('timeline.nextDay')}
            aria-label={t('timeline.nextDay')}
          >
            <svg aria-hidden="true" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24"><path d="M9 18l6-6-6-6" /></svg>
          </button>
          <button
            type="button"
            class="timeline-day-btn"
            onClick={() => void tl.refresh()}
            disabled={loading()}
            data-tooltip={t('timeline.refresh')}
            aria-label={t('timeline.refresh')}
          >
            <svg aria-hidden="true" width="14" height="14" fill="none" stroke="currentColor" stroke-width="2" viewBox="0 0 24 24"><path d="M21 12a9 9 0 1 1-2.64-6.36M21 3v6h-6" /></svg>
          </button>
        </div>
        <span class="nx-mono">{tCount('timeline.sessions', sessions()?.length ?? 0)}</span>
        </div>
      </div>

      <TimelineTrack timeline={tl} showNowLine />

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
