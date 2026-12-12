import { For, onCleanup, Show } from 'solid-js'
import type { AuditEntry } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { formatMoment } from '../../../../../lib/format'
import { createAuditLog } from '../../../../../hooks/useAuditLog'
import { observeChildTransitions } from '../../../lib/animateList'
import { Panel, FieldRow, Button, Badge, Empty, ConfirmDialog } from '../../../ui'
import { SettingItem, useInspectorReadOnly } from '../../../ui/SettingItem'

/**
 * The audit trail's dashboard surface, ported from the classic AuditCard
 * onto the kit: who did what to the camera's config — every mutating Web
 * API dispatch and every login outcome, newest first. The trail lives
 * server-side (filesDir/audit_log.json); this panel reads it, refreshes on
 * demand, and can clear it (a ConfirmDialog guard).
 */
export default function AuditPanel() {
  const readOnly = useInspectorReadOnly()
  // Refresh/clear choreography is shared with the classic AuditCard
  // (createAuditLog): the kit ConfirmDialog drives requestClear →
  // confirmClearLog, whose post-clear refetch bypasses the busy guard
  // inside the factory (the next panel's inline-fetch fix, now the one
  // implementation for both skins).
  const {
    audit, busy, error, confirmClear, setConfirmClear,
    refresh, requestClear, confirmClearLog, download,
  } = createAuditLog({ readOnly })

  const outcomeTone = (entry: AuditEntry) =>
    entry.outcome === 'ok' ? ('success' as const) : ('danger' as const)
  // The second quiet line: who asked (issue #41), then what came of it.
  const secondLine = (entry: AuditEntry) => [entry.remoteIp, entry.detail].filter(Boolean).join(' · ')

  return (
    <Panel title={t('audit.title')}>
      <SettingItem id="audit.list">
      <FieldRow label={t('audit.recent')}>
        <div class="nx-deterrence">
          <Button size="sm" variant="ghost" disabled={busy()} onClick={refresh}>
            {t('audit.refresh')}
          </Button>
          <Button size="sm" variant="ghost" disabled={busy() || !audit()?.entries.length} onClick={download}>
            {t('audit.download')}
          </Button>
          <Button size="sm" variant="danger-soft" disabled={busy() || readOnly()} onClick={requestClear}>
            {t('audit.clear')}
          </Button>
        </div>
      </FieldRow>
      <Show when={error()}>
        <span class="nx-field-hint" role="alert">
          {error()}
        </span>
      </Show>
      <Show when={audit() && audit()!.entries.length > 0} fallback={<Empty title={t('audit.empty')} />}>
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
                  </div>
                  <Show when={secondLine(entry)}>
                    <span class="nx-audit-detail" title={secondLine(entry)}>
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
                </div>
                <Badge tone={outcomeTone(entry)} mono>{entry.outcome}</Badge>
              </li>
            )}
          </For>
        </ul>
        <Show when={audit() && audit()!.total > audit()!.entries.length}>
          <span class="nx-field-hint">
            {t('audit.showing', { shown: audit()!.entries.length, total: audit()!.total })}
          </span>
        </Show>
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
