import { For, onCleanup, Show } from 'solid-js'
import type { AuditEntry } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { formatMoment } from '../../../../../lib/format'
import { createAuditLog } from '../../../../../hooks/useAuditLog'
import { observeChildTransitions } from '../../../lib/animateList'
import { Panel, FieldRow, Button, Badge, Empty, ConfirmDialog, TextInput, Select } from '../../../ui'
import { SettingItem, useInspectorReadOnly } from '../../../ui/SettingItem'

/**
 * The audit trail's dashboard surface, ported from the classic AuditCard
 * onto the kit: who did what to the camera's config — every mutating Web
 * API dispatch, sensitive read, auth outcome, and on-device action,
 * newest first, server-filtered with cursor paging. Rows expand to their
 * full entry (actor lane, role, session, address). The trail lives
 * server-side (filesDir/audit_log.json); this panel reads it, refreshes
 * on demand, downloads the filtered export, and can clear it (a
 * ConfirmDialog guard). The read is admin-only server-side, so the
 * download verb hides for viewer sessions instead of inviting a 403.
 */
export default function AuditPanel() {
  const readOnly = useInspectorReadOnly()
  // Refresh/clear/filter choreography is shared with the classic AuditCard
  // (createAuditLog): the kit ConfirmDialog drives requestClear →
  // confirmClearLog, whose post-clear refetch bypasses the busy guard
  // inside the factory.
  const log = createAuditLog({ readOnly })
  const {
    audit, busy, error, confirmClear, setConfirmClear,
    refresh, requestClear, confirmClearLog, download,
    filters, setFilters, hasMore, loadingMore, loadOlder, expandedId, setExpandedId,
  } = log

  const outcomeTone = (entry: AuditEntry) =>
    entry.outcome === 'ok' ? ('success' as const) : ('danger' as const)

  const actorLabel = (entry: AuditEntry) => {
    switch (entry.actorKind) {
      case 'session': return t('audit.actor.session')
      case 'basic': return t('audit.actor.basic')
      case 'token': return t('audit.actor.token')
      case 'local': return t('audit.actor.local')
      default: return entry.actorKind ?? ''
    }
  }

  // The second quiet line answers who before where (issue #41): the actor
  // lane leads, then the address, then what came of it. The expanded row
  // still carries each field on its own line.
  const secondLine = (entry: AuditEntry) =>
    [actorLabel(entry), entry.remoteIp, entry.detail].filter(Boolean).join(' · ')

  // Whether any narrowing filter is set: a zero-match filter must not
  // read as an empty trail (the filtered total is 0 while entries exist).
  const hasActiveFilters = () => {
    const current = filters()
    return current.q.trim() !== '' || current.outcome != null || current.actorKind != null ||
      current.role != null || current.fromDay !== '' || current.toDay !== ''
  }

  const toggleExpanded = (entry: AuditEntry) => {
    const key = entry.id ?? `${entry.timestampMs}:${entry.action}`
    setExpandedId(expandedId() === key ? null : key)
  }
  const isExpanded = (entry: AuditEntry) =>
    expandedId() === (entry.id ?? `${entry.timestampMs}:${entry.action}`)

  return (
    <Panel
      title={t('audit.title')}
      actions={
        <>
          <Button size="sm" variant="ghost" disabled={busy()} onClick={refresh}>
            {t('audit.refresh')}
          </Button>
          <Show when={!readOnly()}>
            <Button size="sm" variant="ghost" disabled={busy() || !audit()?.entries.length} onClick={download}>
              {t('audit.download')}
            </Button>
          </Show>
          <Button size="sm" variant="danger-soft" disabled={busy() || readOnly()} onClick={requestClear}>
            {t('audit.clear')}
          </Button>
        </>
      }
    >
      <SettingItem id="audit.list">

        <div class="nx-log-filters">
          <TextInput
            value={filters().q}
            onInput={(v) => setFilters({ q: v })}
            placeholder={t('audit.searchPlaceholder')}
            ariaLabel={t('audit.searchPlaceholder')}
          />
          <div class="nx-log-line">
            <Select
              small
              ariaLabel={t('audit.filterOutcomeAria')}
              value={filters().outcome ?? ''}
              options={[
                { value: '', label: t('audit.allOutcomes') },
                { value: 'ok', label: 'ok' },
                { value: 'error', label: 'error' },
              ]}
              onChange={(v) => setFilters({ outcome: v === '' ? null : v })}
            />
            <Select
              small
              ariaLabel={t('audit.filterActorAria')}
              value={filters().actorKind ?? ''}
              options={[
                { value: '', label: t('audit.allActors') },
                { value: 'session', label: t('audit.actor.session') },
                { value: 'basic', label: t('audit.actor.basic') },
                { value: 'token', label: t('audit.actor.token') },
                { value: 'local', label: t('audit.actor.local') },
              ]}
              onChange={(v) => setFilters({ actorKind: v === '' ? null : v })}
            />
            <TextInput
              type="date"
              small
              value={filters().fromDay}
              ariaLabel={t('audit.dateFrom')}
              onInput={(v) => setFilters({ fromDay: v })}
            />
            <TextInput
              type="date"
              small
              value={filters().toDay}
              ariaLabel={t('audit.dateTo')}
              onInput={(v) => setFilters({ toDay: v })}
            />
          </div>
        </div>

        <Show when={error()}>
          <span class="nx-field-hint" role="alert">
            {error()}
          </span>
        </Show>
        <Show
          when={audit() && audit()!.entries.length > 0}
          fallback={<Empty title={hasActiveFilters() ? t('audit.noMatch') : t('audit.empty')} />}
        >
          <ul
            class="nx-clients"
            ref={(el: HTMLUListElement) => {
              const stop = observeChildTransitions(el, { animateHeight: true })
              onCleanup(stop)
            }}
          >
            <For each={audit()!.entries}>
              {(entry) => (
                <li class="nx-clients-row">
                  <div class="nx-audit-main">
                    <div class="nx-audit-line">
                      {/* The exact moment — the day down to the second (issue #41). */}
                      <span class="nx-audit-time nx-mono">{formatMoment(entry.timestampMs)}</span>
                      {/* Both lines ellipsize; the title keeps the full text reachable. */}
                      <span class="nx-audit-action" title={entry.action}>{entry.action}</span>
                      <button
                        type="button"
                        class="nx-log-clip"
                        aria-label={t('audit.viewDetails')}
                        aria-expanded={isExpanded(entry)}
                        onClick={() => toggleExpanded(entry)}
                      >
                        {t('audit.viewDetails')}
                      </button>
                    </div>
                    <Show when={secondLine(entry)}>
                      <span class="nx-audit-detail" title={secondLine(entry)}>
                        <Show when={actorLabel(entry)}>
                          {(actor) => (
                            <>
                              {actor()}
                              {entry.remoteIp || entry.detail ? ' · ' : ''}
                            </>
                          )}
                        </Show>
                        <Show when={entry.remoteIp}>
                          {/* No title of its own: the line above already carries
                              the whole text, this skin's tooltip dialect kept. */}
                          {(ip) => (
                            <>
                              <span class="nx-mono">{ip()}</span>
                              {entry.detail ? ' · ' : ''}
                            </>
                          )}
                        </Show>
                        {entry.detail}
                      </span>
                    </Show>
                    <Show when={isExpanded(entry)}>
                      <div class="nx-audit-expanded">
                        <FieldRow label={t('audit.fieldId')}>
                          <span class="nx-mono">{entry.id || '—'}</span>
                        </FieldRow>
                        <FieldRow label={t('audit.fieldActor')}>
                          <span>{actorLabel(entry) || '—'}</span>
                        </FieldRow>
                        <FieldRow label={t('audit.fieldRole')}>
                          <span>{entry.role || '—'}</span>
                        </FieldRow>
                        <FieldRow label={t('audit.fieldSession')}>
                          <span class="nx-mono">{entry.sessionPrefix || '—'}</span>
                        </FieldRow>
                        <FieldRow label={t('audit.fieldIp')}>
                          <span class="nx-mono">{entry.remoteIp || '—'}</span>
                        </FieldRow>
                        <FieldRow label={t('audit.fieldDetail')}>
                          <span>{entry.detail || '—'}</span>
                        </FieldRow>
                      </div>
                    </Show>
                  </div>
                  <Badge tone={outcomeTone(entry)} mono>{entry.outcome}</Badge>
                </li>
              )}
            </For>
          </ul>
        </Show>

        {/* The footer lives outside the non-empty branch: at zero matches
            it still stands below the empty state (Showing 0 of 0) instead
            of vanishing with the rows. */}
        <Show when={audit()}>
          <div class="nx-log-line nx-log-foot nx-audit-foot">
            <span class="nx-field-hint">
              {t('audit.showing', { shown: audit()!.entries.length, total: audit()!.total })}
            </span>
            <Show when={hasMore()}>
              <Button size="sm" variant="ghost" disabled={loadingMore() || busy()} onClick={() => void loadOlder()}>
                {t('audit.loadMore')}
              </Button>
            </Show>
          </div>
        </Show>
        <ConfirmDialog
          open={confirmClear()}
          title={t('audit.clear')}
          message={t('audit.clearConfirm')}
          danger
          busy={busy()}
          onConfirm={confirmClearLog}
          onClose={() => setConfirmClear(false)}
        />
      </SettingItem>
    </Panel>
  )
}
