import { createSignal, For, Show } from 'solid-js'
import type { Accessor } from 'solid-js'
import type { DailyCount } from '../../../../types'
import { STATS_WINDOWS, isAllTimeWindow, sevenDaySeries, weekdayLabel, windowCounts, windowTotal, type StatsWindow } from '../../../../lib/detectionStats'
import { todayKey } from '../../../../lib/timeline'
import { t, tCount } from '../../../../lib/i18n'
import { eventTypeLabel } from '../../../../lib/eventPresentation'
import { createDetectionStats } from '../../../../hooks/useDetectionStats'
import { Panel, Segmented, Skeleton, FieldRow, Empty, Button, ConfirmDialog } from '../../ui'
import { SettingItem, useInspectorReadOnly } from '../../ui/SettingItem'

/**
 * Detection statistics — the context the event journal reads against: the
 * device's lifetime counts since their last reset over a 24h/7d/all-time
 * window, the zero-filled seven-day bar chart, and the top zones / ML
 * labels. The payload carries all three windows at once, so the toggle never
 * refetches.
 *
 * The recipe per metric: ONE big tabular numeral leads (the reading is
 * the headline, the instrument's cool voice), the label quiet underneath.
 * The lead metric takes the largest step, the remaining types share the
 * second, and the total runs quiet under a hairline. The lifetime total
 * follows it with the reset verb — a ConfirmDialog guard, hidden for a
 * viewer session — which leaves the event log alone. The fetch/reset
 * choreography is shared with the classic DetectionStatsCard
 * (createDetectionStats).
 *
 * `readOnly` is optional: inside the Live inspector the verdict comes from
 * the section context; standalone in the detection view the parent passes
 * the session's role. Either source alone gates.
 */
export default function StatsPanel(props: { readOnly?: Accessor<boolean> } = {}) {
  const readOnly = useInspectorReadOnly(props.readOnly)
  const {
    stats, busy, error, confirmReset, setConfirmReset, requestReset, confirmResetStats,
  } = createDetectionStats({ readOnly })
  const [window, setWindow] = createSignal<StatsWindow>('7d')

  const counts = () => (stats() ? windowCounts(stats()!, window()) : [])
  const bars = () => (stats() ? sevenDaySeries(stats()!.perDay, todayKey()) : [])
  const maxCount = () => Math.max(1, ...bars().map((d: DailyCount) => d.count))

  const windowOptions = () =>
    STATS_WINDOWS.map(({ value, label }) => ({
      value,
      label: isAllTimeWindow(value) ? t('stats.window.all') : label,
    }))

  return (
    <Panel
      title={t('stats.title')}
      actions={
        <Show when={stats()}>
          <Segmented
            options={windowOptions()}
            value={window()}
            onChange={(v) => setWindow(v as StatsWindow)}
            ariaLabel={t('stats.windowAria')}
          />
        </Show>
      }
    >
      <SettingItem id="detection.stats">
      <Show
        when={stats()}
        fallback={
          <Show when={error()} fallback={
            <>
              <Skeleton h="52px" />
              <Skeleton h="72px" />
            </>
          }>
            <Empty title={t('stats.unavailable')} />
            <span class="nx-field-hint" role="alert">
              {error()}
            </span>
          </Show>
        }
      >
        <div class="nx-stats-rows">
          <div class="nx-stats-metrics">
            <For each={counts()}>
              {(row, index) => (
                <div class="nx-stats-row" classList={{ 'nx-stats-row-lead': index() === 0 }}>
                  <span class="nx-stats-count nx-num">{row.count}</span>
                  <span class="nx-stat-label">{eventTypeLabel(row.type)}</span>
                </div>
              )}
            </For>
            <div class="nx-stats-total nx-mono">{t('stats.total', { count: windowTotal(stats()!, window()) })}</div>
            {/* The lifetime total, with the verb that returns it to zero. */}
            <div class="nx-stats-lifetime">
              <div class="nx-stats-lifetime-row">
                <span class="nx-stats-lifetime-text">
                  <span class="nx-label">{t('stats.sinceReset')}</span>
                  <span class="nx-mono">{tCount('stats.eventCount', stats()!.totalEvents)}</span>
                </span>
                <Show when={!readOnly()}>
                  <Button
                    size="sm"
                    variant="danger-soft"
                    disabled={busy() || stats()!.totalEvents === 0}
                    onClick={requestReset}
                  >
                    {t('stats.reset')}
                  </Button>
                </Show>
              </div>
              <span class="nx-field-hint">{t('stats.lifetimeDesc')}</span>
              <Show when={error()}>
                <span class="nx-field-hint" role="alert">
                  {error()}
                </span>
              </Show>
            </div>
          </div>

          <div class="nx-bars-block">
            <span class="nx-label">{t('stats.last7')}</span>
            <div class="nx-bars" role="img" aria-label={t('stats.perDayAria')}>
              <For each={bars()}>
                {(day) => (
                  <div class="nx-bar-col" title={`${day.day}: ${tCount('stats.eventCount', day.count)}`}>
                    <div class="nx-bars-plot">
                      <div
                        class="nx-bar"
                        classList={{ 'nx-bar-zero': day.count === 0 }}
                        style={{ height: `${Math.round((day.count / maxCount()) * 100)}%` }}
                      />
                    </div>
                    <span class="nx-bar-count">
                      <Show when={day.count > 0}>{day.count}</Show>
                    </span>
                    <span class="nx-bar-label">{weekdayLabel(day.day)}</span>
                  </div>
                )}
              </For>
            </div>
          </div>
        </div>

        <Show when={stats()!.topZones.length > 0 || stats()!.topLabels.length > 0}>
          <div class="nx-stats-top">
            <Show when={stats()!.topZones.length > 0}>
              <div class="nx-stats-top-list">
                <span class="nx-label">{t('stats.topZones')}</span>
                <For each={stats()!.topZones}>
                  {(zone) => (
                    <FieldRow label={zone.label}>
                      <span class="nx-mono nx-info-value">{zone.count}</span>
                    </FieldRow>
                  )}
                </For>
              </div>
            </Show>
            <Show when={stats()!.topLabels.length > 0}>
              <div class="nx-stats-top-list">
                <span class="nx-label">{t('stats.topLabels')}</span>
                <For each={stats()!.topLabels}>
                  {(label) => (
                    <FieldRow label={label.label}>
                      <span class="nx-mono nx-info-value">{label.count}</span>
                    </FieldRow>
                  )}
                </For>
              </div>
            </Show>
          </div>
        </Show>
      </Show>
      <ConfirmDialog
        open={confirmReset()}
        title={t('stats.reset')}
        message={t('stats.resetConfirm')}
        danger
        busy={busy()}
        onConfirm={confirmResetStats}
        onClose={() => setConfirmReset(false)}
      />
      </SettingItem>
    </Panel>
  )
}
