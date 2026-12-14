import { For, Show } from 'solid-js'
import type { AuditEntry } from '../types'
import SettingsCard from './SettingsCard'
import { createAuditLog } from '../hooks/useAuditLog'
import { t } from '../lib/i18n'
import { formatMoment } from '../lib/format'

/**
 * The audit trail's dashboard surface: who did what to the camera's config —
 * every mutating Web API dispatch and every login outcome, newest first. The
 * trail lives server-side (filesDir/audit_log.json); this card reads it,
 * refreshes on demand, and can clear it.
 */
export default function AuditCard() {
  // Refresh/clear choreography is shared with the next AuditPanel
  // (createAuditLog) — including the post-clear refetch the classic
  // card's busy-guarded refresh used to swallow (see the factory doc).
  const { audit, busy, error, refresh, clear, download, hasMore, loadingMore, loadOlder } = createAuditLog()

  const outcomeBadge = (entry: AuditEntry) =>
    entry.outcome === 'ok' ? 'audit-badge-ok' : 'audit-badge-error'

  // The whole row in one line — the exact moment (issue #41: the date alone
  // used to stand in for it), the action, who asked, and what came of it.
  const rowText = (entry: AuditEntry) =>
    [formatMoment(entry.timestampMs), entry.action, entry.remoteIp, entry.detail].filter(Boolean).join(' · ')

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M9 12h6M9 16h6M13 3H7a2 2 0 00-2 2v14a2 2 0 002 2h10a2 2 0 002-2V9l-6-6z" />
          <path d="M13 3v6h6" />
        </svg>
      }
      title={t('audit.title')}
    >
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('audit.recent')}</span>
          <div class="motion-zone-actions">
            <button type="button" class="action-btn action-btn-ghost" disabled={busy()} onClick={refresh}>
              {t('audit.refresh')}
            </button>
            <button type="button" class="action-btn action-btn-ghost" disabled={busy() || !audit()?.entries.length} onClick={download}>
              {t('audit.download')}
            </button>
            <button type="button" class="client-kick-btn" disabled={busy()} onClick={clear}>
              {t('audit.clear')}
            </button>
          </div>
        </div>
        <Show when={error()}>
          <span class="clients-cap-row" role="alert">
            {error()}
          </span>
        </Show>
        <Show
          when={audit() && audit()!.entries.length > 0}
          fallback={
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('audit.empty')}</span>
            </div>
          }
        >
          <div class="audit-list">
            <For each={audit()!.entries}>
              {(entry) => (
                <div class="client-row">
                  <span class="client-id" title={rowText(entry)}>{rowText(entry)}</span>
                  <span class={`audit-badge ${outcomeBadge(entry)}`}>{entry.outcome}</span>
                </div>
              )}
            </For>
          </div>
          <Show when={audit() && audit()!.total > audit()!.entries.length}>
            <span class="clients-cap-row">
              {t('audit.showing', { shown: audit()!.entries.length, total: audit()!.total })}
            </span>
          </Show>
          <Show when={hasMore()}>
            <button
              type="button"
              class="action-btn action-btn-ghost"
              disabled={loadingMore() || busy()}
              onClick={() => void loadOlder()}
            >
              {t('audit.loadMore')}
            </button>
          </Show>
        </Show>
      </div>
    </SettingsCard>
  )
}
