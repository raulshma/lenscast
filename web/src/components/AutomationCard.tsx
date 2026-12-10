import { For, Show } from 'solid-js'
import type { AutomationRuleDto } from '../types'
import { t } from '../lib/i18n'
import { createAutomationRules } from '../hooks/useAutomationRules'
import {
  automationMissedRunSummaryLine,
  automationTriggerLabelKey,
} from '../lib/automation'
import { AutomationBoltGlyph, AutomationClockGlyph, AutomationIcon } from '../lib/automationIcons'
import SettingsCard from './SettingsCard'
import ToggleRow from './ToggleRow'
import AutomationRuleEditor from './AutomationRuleEditor'

interface Props {
  /** True for a viewer-role session: the card renders read-only. */
  readOnly?: () => boolean
}

/**
 * The Automation settings card — the web surface of GET/PUT /api/automation:
 * the master engine switch, one structured card per rule (trigger badge, the
 * WHEN / ONLY WHEN / THEN summary rows, the last-fired line, per-rule kill
 * switch, duplicate/delete) and the catalog-driven rule editor dialog.
 * Thin skin over hooks/useAutomationRules: the behavior below the markup
 * (fetch/poll, CRUD, editor seam, Automation Test) lives in the factory.
 * The card fetches its own document (the RecordingTimeline precedent for
 * self-contained cards), refetches on a 60s visibility-gated poll so the fire
 * status stays live, and every mutation PUTs the whole { enabled, rules }
 * document, replacing the local state with the response's sanitized truth —
 * clamped minutes/masks, canonical action params, minted ids.
 */
export default function AutomationCard(props: Props) {
  // Thin skin over hooks/useAutomationRules (the useGalleryPager precedent):
  // fetch/poll, rule CRUD, the editor open/save seam and the Automation Test
  // live in the factory; this file keeps the markup and the native
  // confirm() presentation (the next skin uses ConfirmDialog against the
  // same arm/confirm verbs).
  const rules = createAutomationRules({ readOnly: props.readOnly })
  const {
    state, loadError, saveError, saving, editing, setEditing, isNewRule,
    readOnly, limits, atRuleCap, triggerIcon, whenText, onlyWhenText, thenText,
    lastFiredText, toggleMaster, setRuleEnabled, duplicateRule, armedRuleId,
    testing, restoreTest, editRule, addRule, handleEditorSave,
  } = rules

  // The native confirm guards the destructive verbs (the Gallery/AuditCard
  // precedent); on acceptance the factory's arm + confirm pair runs.
  function handleRemoveRule(rule: AutomationRuleDto) {
    if (readOnly() || saving()) return
    if (!window.confirm(t('automation.deleteConfirm', { name: rule.name || t('automation.ruleUnnamed') }))) return
    rules.removeRule(rule)
    void rules.confirmRemoveRule()
  }

  /** Fire the rule's actions once (restore pending). A confirm guards the siren/recording side effects. */
  function handleRunTest(rule: AutomationRuleDto) {
    if (readOnly() || testing()) return
    if (!window.confirm(t('automation.testConfirm', { name: rule.name || t('automation.ruleUnnamed') }))) return
    rules.runTest(rule)
    void rules.confirmRunTest()
  }

  return (
    <SettingsCard
      icon={<AutomationClockGlyph />}
      title={t('automation.title')}
    >
      <Show when={!state() && !loadError()}>
        <div class="status-banner status-banner-info stream-mode-hint" role="note">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('automation.loading')}</span>
        </div>
      </Show>

      <Show when={loadError()}>
        <div class="error-banner">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <circle cx="12" cy="12" r="10" />
            <line x1="12" y1="8" x2="12" y2="12" />
            <line x1="12" y1="16" x2="12.01" y2="16" />
          </svg>
          <span>{loadError()}</span>
        </div>
      </Show>

      <Show when={state()}>
        <Show when={readOnly()}>
          <div class="status-banner status-banner-info stream-mode-hint" role="note" aria-live="polite">
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{t('automation.readOnlyBanner')}</span>
          </div>
        </Show>

        <div class="field-group">
          <ToggleRow
            id="automation-master-toggle"
            label={t('automation.masterEnabled')}
            checked={state()!.enabled}
            disabled={readOnly() || saving()}
            onToggle={toggleMaster}
          />
          {/* Rules stay visible (and editable) while the engine is off — a
              banner explains they will not fire until it is on. */}
          <Show when={!state()!.enabled}>
            <div class="status-banner status-banner-info stream-mode-hint" role="note" aria-live="polite">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('automation.engineOffBanner')}</span>
            </div>
          </Show>
          <Show when={state()!.rules.length > 0}>
            <span class="automation-cap-note">
              {t('automation.rulesCount', { count: state()!.rules.length, total: limits().maxRules })}
            </span>
          </Show>
        </div>

        {/* The empty state: what rules do, plus the first CTA — the add
            button below stays for the non-empty list. */}
        <Show when={state()!.rules.length === 0}>
          <div class="automation-empty">
            <span class="automation-empty-icon" aria-hidden="true">
              <AutomationBoltGlyph />
            </span>
            <span class="automation-empty-title">{t('automation.emptyTitle')}</span>
            <span class="automation-empty-body">{t('automation.emptyBody')}</span>
            <button class="card-btn card-btn-primary" onClick={addRule} disabled={readOnly() || saving() || atRuleCap()}>
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M12 5v14M5 12h14" />
              </svg>
              {t('automation.addRule')}
            </button>
          </div>
        </Show>

        <For each={state()!.rules}>
          {(rule) => (
            <div class="automation-rule-row" classList={{ 'automation-rule-disabled': !rule.enabled }}>
              <div class="automation-rule-head">
                {/* The badge + name zone taps to edit; the switch and the
                    button row stay separate targets. */}
                <button
                  type="button"
                  class="automation-rule-main"
                  onClick={() => editRule(rule)}
                  disabled={readOnly()}
                  title={t('automation.editRuleAria')}
                >
                  <span class="automation-rule-badge automation-badge-trigger" aria-hidden="true">
                    <AutomationIcon icon={triggerIcon(rule.triggerType)} />
                  </span>
                  <span class="automation-rule-heading">
                    <span class="automation-rule-name">{rule.name || t('automation.ruleUnnamed')}</span>
                    {/* Time rules show the classic HH:mm · days; event rules
                        show their localized trigger label. */}
                    <span class="automation-rule-sub">
                      {rule.triggerType === 'time_of_day'
                        ? whenText(rule)
                        : t(automationTriggerLabelKey(rule.triggerType))}
                    </span>
                  </span>
                </button>
                <label class="toggle-switch" for={`automation-rule-toggle-${rule.id}`}>
                  <input
                    id={`automation-rule-toggle-${rule.id}`}
                    type="checkbox"
                    checked={rule.enabled}
                    disabled={readOnly() || saving()}
                    onChange={() => setRuleEnabled(rule, !rule.enabled)}
                  />
                  <span class="toggle-slider" />
                </label>
              </div>

              <div class="automation-when-rows">
                <Show when={rule.triggerType !== 'time_of_day'}>
                  <div class="automation-when-row automation-when">
                    <span class="automation-when-label">{t('automation.when')}</span>
                    <span class="automation-when-text">{whenText(rule)}</span>
                  </div>
                </Show>
                <Show when={rule.conditions.length > 0}>
                  <div class="automation-when-row automation-onlywhen">
                    <span class="automation-when-label">{t('automation.onlyWhen')}</span>
                    <span class="automation-when-text">{onlyWhenText(rule)}</span>
                  </div>
                </Show>
                <div class="automation-when-row automation-then">
                  <span class="automation-when-label">{t('automation.then')}</span>
                  <span class="automation-when-text" classList={{ 'automation-then-missing': rule.actions.length === 0 }}>
                    {thenText(rule)}
                  </span>
                </div>
                {/* IF MISSED: the missed-run policy, only when it deviates from
                    the historical catch-up default (time rules only). */}
                <Show when={automationMissedRunSummaryLine(rule)} keyed>
                  {(line) => (
                    <div class="automation-when-row automation-onlywhen">
                      <span class="automation-when-label">{t('automation.ifMissed')}</span>
                      <span class="automation-when-text">{t(line.key, line.params)}</span>
                    </div>
                  )}
                </Show>
                <Show when={lastFiredText(rule)} keyed>
                  {(text) => (
                    <div class="automation-lastfired">
                      <AutomationClockGlyph />
                      <span>{text}</span>
                    </div>
                  )}
                </Show>
              </div>

              <div class="automation-rule-buttons">
                <button class="card-btn card-btn-ghost" onClick={() => editRule(rule)} disabled={readOnly()} title={t('automation.editRuleAria')} aria-label={t('automation.editRuleAria')}>
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M11 4H4a2 2 0 00-2 2v14a2 2 0 002 2h14a2 2 0 002-2v-7" />
                    <path d="M18.5 2.5a2.121 2.121 0 013 3L12 15l-4 1 1-4 9.5-9.5z" />
                  </svg>
                  {t('automation.edit')}
                </button>
                {/* The Automation Test: fire once (restore pending), or wind
                    this rule's test back when it is the armed one. */}
                <Show
                  when={armedRuleId() === rule.id}
                  fallback={
                    <button class="card-btn card-btn-ghost" onClick={() => handleRunTest(rule)} disabled={readOnly() || testing()} title={t('automation.testAria')} aria-label={t('automation.testAria')}>
                      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                        <path d="M13 2L4.5 13.5h5L9 22l8.5-11.5h-5L13 2z" />
                      </svg>
                      {t('automation.test')}
                    </button>
                  }
                >
                  <button class="card-btn card-btn-primary" onClick={() => restoreTest()} disabled={readOnly() || testing()} title={t('automation.restoreAria')} aria-label={t('automation.restoreAria')}>
                    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                      <path d="M3 12a9 9 0 109-9" />
                      <path d="M3 4v8h8" />
                    </svg>
                    {t('automation.restore')}
                  </button>
                </Show>
                <button class="card-btn card-btn-ghost" onClick={() => duplicateRule(rule)} disabled={readOnly() || saving() || atRuleCap()} title={t('automation.duplicateRuleAria')} aria-label={t('automation.duplicateRuleAria')}>
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <rect x="9" y="9" width="12" height="12" rx="2" />
                    <path d="M5 15H4a2 2 0 01-2-2V4a2 2 0 012-2h9a2 2 0 012 2v1" />
                  </svg>
                  {t('automation.duplicate')}
                </button>
                <button class="card-btn card-btn-danger" onClick={() => handleRemoveRule(rule)} disabled={readOnly() || saving()} title={t('automation.deleteRuleAria')} aria-label={t('automation.deleteRuleAria')}>
                  <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M3 6h18M8 6V4a2 2 0 012-2h4a2 2 0 012 2v2m3 0v14a2 2 0 01-2 2H7a2 2 0 01-2-2V6" />
                  </svg>
                  {t('common.delete')}
                </button>
              </div>
            </div>
          )}
        </For>

        <Show when={state()!.rules.length > 0}>
          <div class="field-group automation-add-rule">
            <button class="card-btn card-btn-primary" onClick={addRule} disabled={readOnly() || saving() || atRuleCap()}>
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <path d="M12 5v14M5 12h14" />
              </svg>
              {t('automation.addRule')}
            </button>
            <Show when={atRuleCap()}>
              <span class="automation-cap-note">{t('automation.maxRulesReached', { count: limits().maxRules })}</span>
            </Show>
          </div>
        </Show>

        <Show when={saving()}>
          <div class="status-banner status-banner-info stream-mode-hint" role="note">
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{t('automation.saving')}</span>
          </div>
        </Show>
        <Show when={saveError()}>
          <div class="error-banner">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <circle cx="12" cy="12" r="10" />
              <line x1="12" y1="8" x2="12" y2="12" />
              <line x1="12" y1="16" x2="12.01" y2="16" />
            </svg>
            <span>{saveError()}</span>
          </div>
        </Show>
      </Show>

      <Show when={editing()} keyed>
        {(draft) => (
          <AutomationRuleEditor
            draft={draft}
            isNew={isNewRule()}
            catalog={state()?.catalog ?? []}
            triggers={state()?.triggers ?? []}
            conditions={state()?.conditions ?? []}
            limits={limits()}
            saving={saving()}
            onClose={() => setEditing(null)}
            onSave={handleEditorSave}
          />
        )}
      </Show>
    </SettingsCard>
  )
}
