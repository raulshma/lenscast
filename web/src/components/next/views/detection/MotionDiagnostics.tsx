import { createEffect, createSignal, For, Show } from 'solid-js'
import type { MotionCounters, SuppressedEpisode, SuppressedEpisodesResponse } from '../../../../types'
import { clearSuppressedEpisodes, getDetectionStats, getSuppressedEpisodes, getSuppressedSnapshot } from '../../../../api/client'
import { createVisiblePoll } from '../../../../hooks/visiblePoll'
import { t, tCount } from '../../../../lib/i18n'
import { timeLabel } from '../../../../lib/eventPresentation'
import { motionSuggestions, suppressedWhy, type MlGate, type MotionSuggestion } from '../../../../lib/motionSuggestion'
import { runGuarded } from '../../../../lib/runGuarded'
import { Button, ConfirmDialog } from '../../ui'
import { useInspectorReadOnly } from '../../ui/SettingItem'

/** Rows the record shows before "Show All"; the record itself keeps up to its cap. */
const ROWS_SHOWN = 5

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
 * saw, read from the device's two counters: the pipeline's own tally (the
 * `motion` block of GET /api/detection/stats) and the record of episodes
 * the gate suppressed (GET /api/detection/suppressed).
 *
 * A banner says the one thing worth acting on (lib/motionSuggestion holds
 * the rules), six counters stand under it, and the record lists what was
 * kept back — each entry read against the settings as they stand now, so a
 * miss the form has since fixed says so. A read that fails says that
 * instead, and the next poll tries again.
 */
export default function MotionDiagnostics(props: { gate: () => MlGate }) {
  const readOnly = useInspectorReadOnly()

  const [counters, setCounters] = createSignal<MotionCounters | null>(null)
  const [record, setRecord] = createSignal<SuppressedEpisodesResponse | null>(null)
  const [unavailable, setUnavailable] = createSignal(false)
  const [showAll, setShowAll] = createSignal(false)
  const [clearing, setClearing] = createSignal(false)
  const [confirming, setConfirming] = createSignal(false)
  const [clearFailed, setClearFailed] = createSignal(false)
  /** Entry id → its snapshot as a data URL, or null once read and found gone. */
  const [thumbs, setThumbs] = createSignal<Readonly<Record<string, string | null>>>({})
  const reading = new Set<string>()
  /** Only the newest read may land: a poll in flight across a clear must not refill the record. */
  let newest = 0

  // One read for both counters: they explain each other — a suppression
  // count over an empty record would read as a fault of this panel, not
  // of the gate. A failed read leaves the last good reading standing under
  // the notice, and the next poll tries again.
  async function refresh() {
    const read = ++newest
    try {
      const [stats, listed] = await Promise.all([getDetectionStats(), getSuppressedEpisodes()])
      if (read !== newest) return
      setCounters(stats.motion ?? null)
      setRecord(listed)
      setUnavailable(false)
    } catch {
      if (read === newest) setUnavailable(true)
    }
  }
  createVisiblePoll(refresh, POLL_MS)

  const entries = () => record()?.entries ?? []
  const shown = () => (showAll() ? entries() : entries().slice(0, ROWS_SHOWN))
  const suggestions = () => motionSuggestions(counters())

  // Snapshots are read per entry and cached by id — a UUID, so an entry's
  // picture never changes under it — and only for the rows on screen: the
  // record keeps up to fifty, and "Show All" asks for the rest. Entries
  // aged out of the record (or cleared) drop out of the cache with it; a
  // read that fails is not cached, so the next poll's new record retries it.
  createEffect(() => {
    const listed = new Set(entries().map((entry) => entry.id))
    setThumbs((prev) => {
      const kept = Object.keys(prev).filter((id) => listed.has(id))
      return kept.length === Object.keys(prev).length ? prev : Object.fromEntries(kept.map((id) => [id, prev[id]]))
    })
  })

  createEffect(() => {
    for (const entry of shown()) {
      const id = entry.id
      if (id in thumbs() || reading.has(id)) continue
      reading.add(id)
      void getSuppressedSnapshot(id)
        .then((snapshot) => setThumbs((prev) => ({ ...prev, [id]: snapshot.snapshotJpegBase64 ?? null })))
        .catch(() => {})
        .finally(() => reading.delete(id))
    }
  })

  function openClear() {
    if (readOnly() || clearing()) return
    setConfirming(true)
  }

  function confirmClear() {
    return runGuarded(
      {
        busy: clearing,
        setBusy: setClearing,
        readOnly,
        // Post-latch, as before: bump the generation only once the clear is
        // actually latched, so a poll in flight across it cannot refill.
        onStart: () => {
          newest++
        },
        onError: () => {
          setClearFailed(true)
          setConfirming(false)
        },
      },
      async () => {
        await clearSuppressedEpisodes()
        // Inline fetch, not refresh(): the clear's busy flag is still up here,
        // and the counters did not move.
        setRecord(await getSuppressedEpisodes())
        setClearFailed(false)
        setShowAll(false)
        setConfirming(false)
      },
    )
  }

  function whyText(entry: SuppressedEpisode): string {
    const gate = props.gate()
    const why = suppressedWhy(entry.labels, gate)
    switch (why.kind) {
      case 'unknown': return t('security.diag.whyUnknown')
      case 'unclassed': return t('security.diag.whyUnclassed', { label: why.label, pct: why.percent })
      case 'classOff': return t('security.diag.whyClassOff', { label: why.label, pct: why.percent })
      case 'belowFloor': return t('security.diag.whyBelowFloor', { label: why.label, pct: why.percent, floor: gate.minScorePercent })
      case 'passesNow': return t('security.diag.whyPassesNow', { label: why.label, pct: why.percent, floor: gate.minScorePercent })
    }
  }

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

      <Show when={record()}>
        {(record) => (
          <div class="nx-diag-record">
            <div class="nx-diag-head">
              <span class="nx-label">{t('security.diag.title')}</span>
              <Show when={!readOnly()}>
                <Button size="sm" variant="ghost" disabled={clearing() || record().entries.length === 0} onClick={openClear}>
                  {t('security.diag.clear')}
                </Button>
              </Show>
            </div>
            <span class="nx-field-hint">{t('security.diag.desc', { cap: record().cap })}</span>

            <Show when={clearFailed()}>
              <div class="nx-banner nx-banner-danger" role="alert">{t('security.diag.clearFailed')}</div>
            </Show>

            <Show
              when={record().entries.length > 0}
              fallback={<span class="nx-field-hint">{t('security.diag.empty')}</span>}
            >
              <div class="nx-log">
                <For each={shown()}>
                  {(entry) => (
                    <div class="nx-log-row">
                      <Show
                        when={thumbs()[entry.id]}
                        fallback={
                          <Show
                            when={entry.id in thumbs()}
                            fallback={<div class="nx-log-thumb nx-log-thumb-empty" aria-hidden="true" />}
                          >
                            <div class="nx-log-thumb nx-log-thumb-empty nx-diag-thumb-empty">{t('security.diag.noSnapshot')}</div>
                          </Show>
                        }
                      >
                        {(jpeg) => (
                          <img class="nx-log-thumb" alt={t('security.diag.snapshotAlt')} src={`data:image/jpeg;base64,${jpeg()}`} />
                        )}
                      </Show>
                      <div class="nx-log-body">
                        <div class="nx-log-line">
                          <span class="nx-log-time nx-mono">{timeLabel(entry.timestampMs)}</span>
                        </div>
                        <div class="nx-log-line nx-diag-why">{whyText(entry)}</div>
                        <Show when={entry.changedCells} fallback={null}>
                          {(cells) => (
                            <div class="nx-log-line nx-diag-meta">
                              {t('security.diag.changed', { cells: cells(), threshold: (entry.threshold ?? 0).toFixed(1) })}
                            </div>
                          )}
                        </Show>
                        <Show when={entry.zones.length > 0}>
                          <div class="nx-log-line nx-log-chips">
                            <For each={entry.zones}>
                              {(zone) => <span class="nx-chip">{zone}</span>}
                            </For>
                          </div>
                        </Show>
                      </div>
                    </div>
                  )}
                </For>
              </div>
              <Show when={record().entries.length > ROWS_SHOWN}>
                <Button size="sm" variant="ghost" onClick={() => setShowAll(!showAll())}>
                  {showAll() ? t('security.diag.showFewer') : t('security.diag.showAll', { count: record().entries.length })}
                </Button>
              </Show>
            </Show>
          </div>
        )}
      </Show>

      <ConfirmDialog
        open={confirming()}
        title={t('security.diag.clearTitle')}
        message={t('security.diag.clearMessage', { count: tCount('security.diag.entry', entries().length) })}
        confirmLabel={t('security.diag.clear')}
        danger
        busy={clearing()}
        onConfirm={confirmClear}
        onClose={() => setConfirming(false)}
      />
    </div>
  )
}
