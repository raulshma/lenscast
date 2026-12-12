import { createSignal, For, Show } from 'solid-js'
import type { DailyCount } from '../types'
import { createDetectionStats } from '../hooks/useDetectionStats'
import { STATS_WINDOWS, isAllTimeWindow, sevenDaySeries, weekdayLabel, windowCounts, windowTotal, type StatsWindow } from '../lib/detectionStats'
import { todayKey } from '../lib/timeline'
import { eventTypeLabel } from '../lib/eventPresentation'
import SettingsCard from './SettingsCard'
import { t, tCount } from '../lib/i18n'

/**
 * Detection statistics (GET /api/detection/stats — the counterpart of
 * EventFeed's live row feed): the device's lifetime counts since their last
 * reset, so they outlive the feed's own buffer and the log's retention. A
 * 24h/7d/all-time window toggle over the per-type counts, a seven-day per-day
 * bar chart (zero-filled to a full week by lib/detectionStats's
 * sevenDaySeries), and the top motion zones / ML labels. The payload carries
 * all three windows at once, so the toggle never refetches; the card loads
 * once per mount like SystemPanel.
 *
 * A "since last reset" row carries the lifetime total and the reset verb,
 * which leaves the event log alone; the verb asks through the native confirm
 * and hides for viewer sessions. The fetch/reset choreography is shared with
 * the next StatsPanel (createDetectionStats).
 */
export default function DetectionStatsCard(props: { readOnly?: () => boolean } = {}) {
  const { stats, busy, error, reset } = createDetectionStats({ readOnly: props.readOnly })
  const [window, setWindow] = createSignal<StatsWindow>('7d')

  const counts = () => (stats() ? windowCounts(stats()!, window()) : [])
  const bars = () => (stats() ? sevenDaySeries(stats()!.perDay, todayKey()) : [])
  const maxCount = () => Math.max(1, ...bars().map((d: DailyCount) => d.count))

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M3 21h18" />
          <rect x="5" y="12" width="3" height="6" rx="1" />
          <rect x="10.5" y="8" width="3" height="10" rx="1" />
          <rect x="16" y="4" width="3" height="14" rx="1" />
        </svg>
      }
      title={t('stats.title')}
    >
      <Show
        when={stats()}
        fallback={
          <div
            class="status-banner stream-mode-hint"
            classList={{ 'status-banner-danger': !!error(), 'status-banner-info': !error() }}
            role={error() ? 'alert' : 'note'}
          >
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{error() || t('stats.unavailable')}</span>
          </div>
        }
      >
        <div class="field-group">
          <div class="field-row">
            <div class="gallery-filters" role="group" aria-label={t('stats.windowAria')}>
              <For each={STATS_WINDOWS}>
                {({ value, label }) => (
                  <button
                    type="button"
                    class="gallery-filter-btn"
                    classList={{ 'gallery-filter-active': window() === value }}
                    onClick={() => setWindow(value)}
                  >
                    {isAllTimeWindow(value) ? t('stats.window.all') : label}
                  </button>
                )}
              </For>
            </div>
            <span class="field-value">{t('stats.total', { count: windowTotal(stats()!, window()) })}</span>
          </div>

          {/* The lifetime total, with the verb that returns it to zero. */}
          <div class="field-row">
            <span class="field-label">{t('stats.sinceReset')}</span>
            <span class="field-value">{tCount('stats.eventCount', stats()!.totalEvents)}</span>
            <Show when={props.readOnly?.() !== true}>
              <button
                type="button"
                class="action-btn action-btn-ghost"
                disabled={busy() || stats()!.totalEvents === 0}
                onClick={reset}
              >
                <span>{t('stats.reset')}</span>
              </button>
            </Show>
          </div>
          <Show when={error()}>
            <span class="clients-cap-row" role="alert">
              {error()}
            </span>
          </Show>
          <div class="status-banner status-banner-info stream-mode-hint" role="note">
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{t('stats.lifetimeDesc')}</span>
          </div>

          <For each={counts()}>
            {(row) => (
              <div class="field-row">
                <span class={`event-badge event-badge-${row.type}`}>{eventTypeLabel(row.type)}</span>
                <span class="field-value">{tCount('stats.eventCount', row.count)}</span>
              </div>
            )}
          </For>
        </div>

        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('stats.last7')}</span>
          </div>
          <div class="stats-bars" role="img" aria-label={t('stats.perDayAria')}>
            <For each={bars()}>
              {(day) => (
                <div class="stats-bar-col" title={`${day.day}: ${tCount('stats.eventCount', day.count)}`}>
                  <div
                    class="stats-bar"
                    classList={{ 'stats-bar-zero': day.count === 0 }}
                    style={{ height: `${Math.round((day.count / maxCount()) * 100)}%` }}
                  />
                  <span class="stats-bar-count">
                    <Show when={day.count > 0}>{day.count}</Show>
                  </span>
                  <span class="stats-bar-label">{weekdayLabel(day.day)}</span>
                </div>
              )}
            </For>
          </div>
        </div>

        <Show when={stats()!.topZones.length > 0 || stats()!.topLabels.length > 0}>
          <div class="field-group stats-top-grid">
            <Show when={stats()!.topZones.length > 0}>
              <div class="stats-top-list">
                <span class="field-label">{t('stats.topZones')}</span>
                <For each={stats()!.topZones}>
                  {(zone) => (
                    <div class="field-row">
                      <span class="event-zone-chip">{zone.label}</span>
                      <span class="field-value">{zone.count}</span>
                    </div>
                  )}
                </For>
              </div>
            </Show>
            <Show when={stats()!.topLabels.length > 0}>
              <div class="stats-top-list">
                <span class="field-label">{t('stats.topLabels')}</span>
                <For each={stats()!.topLabels}>
                  {(label) => (
                    <div class="field-row">
                      <span class="event-zone-chip event-label-chip">{label.label}</span>
                      <span class="field-value">{label.count}</span>
                    </div>
                  )}
                </For>
              </div>
            </Show>
          </div>
        </Show>
      </Show>
    </SettingsCard>
  )
}
