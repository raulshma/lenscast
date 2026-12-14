import { createSignal, For, Show } from 'solid-js'
import type { MotionCounters } from '../../../../types'
import { getDetectionStats } from '../../../../api/client'
import { createVisiblePoll } from '../../../../hooks/visiblePoll'
import { t, tCount } from '../../../../lib/i18n'
import { timeLabel } from '../../../../lib/eventPresentation'
import { motionSuggestions, type MotionSuggestion } from '../../../../lib/motionSuggestion'

const POLL_MS = 60_000

/** The six readings, in the order they stand: the tally, then the gate's verdicts, then the pipeline. */
const COUNTERS = [
  { key: 'episodes', label: 'security.suggest.countEpisodes' },
  { key: 'gatePassed', label: 'security.suggest.countPassed' },
  { key: 'gateSuppressed', label: 'security.suggest.countSuppressed' },
  { key: 'gateNoVerdict', label: 'security.suggest.countNoVerdict' },
  { key: 'sessions', label: 'security.suggest.countSessions' },
  { key: 'rebaselines', label: 'security.suggest.countRebaselines' },
] as const satisfies readonly { key: keyof MotionCounters; label: string }[]

/** The banner's tone: amber for the one state that lets alerts out unchecked, cool for the gate at work. */
function suggestionTone(kind: MotionSuggestion['kind']): string {
  switch (kind) {
    case 'noVerdict': return 'warning'
    case 'suppressed': return 'info'
    case 'healthy': return 'neutral'
  }
}

function suggestionText(suggestion: MotionSuggestion): string {
  const episodes = tCount('security.suggest.episode', suggestion.count)
  switch (suggestion.kind) {
    case 'noVerdict': return t('security.suggest.noVerdict', { episodes })
    case 'suppressed': return t('security.suggest.suppressed', { episodes })
    case 'healthy': return t('security.suggest.healthy', { episodes })
  }
}

/**
 * Motion diagnostics — what object detection has done with the motion it
 * saw, read from the pipeline's own tally (the `motion` block of
 * GET /api/detection/stats). A banner says the one thing worth acting on
 * (lib/motionSuggestion holds the rules) and six counters stand under it.
 * A read that fails leaves the last good reading standing under the
 * notice, and the next poll tries again. The record of suppressed
 * episodes themselves lives in Logs > Suppressed (SuppressedPanel).
 */
export default function MotionDiagnostics() {
  const [counters, setCounters] = createSignal<MotionCounters | null>(null)
  const [unavailable, setUnavailable] = createSignal(false)

  async function refresh() {
    try {
      const stats = await getDetectionStats()
      setCounters(stats.motion ?? null)
      setUnavailable(false)
    } catch {
      setUnavailable(true)
    }
  }
  createVisiblePoll(refresh, POLL_MS)

  const suggestions = () => motionSuggestions(counters())

  return (
    <div class="nx-motion-diag">
      <span class="nx-label">{t('security.suggest.title')}</span>
      <span class="nx-field-hint">{t('security.suggest.desc')}</span>

      <Show when={unavailable()}>
        <div class="nx-banner nx-banner-neutral" role="alert">{t('security.suggest.unavailable')}</div>
      </Show>

      <Show when={counters()}>
        {(counters) => (
          <>
            <Show
              when={suggestions().length > 0}
              fallback={<div class="nx-banner nx-banner-neutral" role="note">{t('security.suggest.quiet')}</div>}
            >
              <For each={suggestions()}>
                {(suggestion) => (
                  <div class="nx-banner" classList={{ [`nx-banner-${suggestionTone(suggestion.kind)}`]: true }} role="note">
                    {suggestionText(suggestion)}
                  </div>
                )}
              </For>
            </Show>
            <div class="nx-diag-counters">
              <For each={COUNTERS}>
                {({ key, label }) => (
                  <div class="nx-diag-counter">
                    <span class="nx-diag-count nx-num">{counters()[key]}</span>
                    <span class="nx-diag-label">{t(label)}</span>
                  </div>
                )}
              </For>
            </div>
            <span class="nx-diag-since">{t('security.suggest.since', { time: timeLabel(counters().sinceMs) })}</span>
          </>
        )}
      </Show>
    </div>
  )
}
