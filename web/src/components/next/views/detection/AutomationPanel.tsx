import { For, Show } from 'solid-js'
import { t } from '../../../../lib/i18n'
import { createAutomationRules } from '../../../../hooks/useAutomationRules'
import {
  automationMissedRunSummaryLine,
  automationTriggerLabelKey,
  conditionDaysMask,
  formatMinuteOfDay,
  isEveryDayMask,
} from '../../../../lib/automation'
import { AutomationBoltGlyph, AutomationClockGlyph, AutomationIcon } from '../../../../lib/automationIcons'
import ToggleField from '../../ui/ToggleField'
import Button from '../../ui/Button'
import Empty from '../../ui/Empty'
import Led from '../../ui/Led'
import Panel from '../../ui/Panel'
import ConfirmDialog from '../../ui/ConfirmDialog'
import { SettingItem, useInspectorReadOnly } from '../../ui/SettingItem'
import AutomationRuleEditor from '../../../AutomationRuleEditor'

interface Props {
  /** True for a viewer-role session: the panel renders read-only. */
  readOnly?: () => boolean
}

/**
 * The automation engine — the deepest config layer, sharing the Detection
 * view's news row beside the stats ≥1100px (last in the stack under it) —
 * ported from the classic AutomationCard onto the kit where it pays
 * (chrome, master toggle, banners, rule buttons). The rule rows keep
 * their DOM but read as quiet journal rows on the panel, separated by
 * 1px rules — no nested cards; the catalog-driven editor keeps its
 * styling through the token bridge. Fetches its own document, refetches
 * on a 60s visibility-gated poll, PUTs the whole { enabled, rules }
 * document for rule edits, and uses the dedicated test/restore routes for
 * the one-shot Automation Test.
 */
export default function AutomationPanel(props: Props) {
  // Thin skin over hooks/useAutomationRules (the useGalleryPager precedent):
  // fetch/poll, rule CRUD, the editor open/save seam, the Automation Test
  // and the readOnly dialog-clearing effect live in the factory; this file
  // keeps the kit markup and the ConfirmDialog presentation. The factory's
  // whenText covers time rules too (classic shape) — this skin's WHEN row
  // only renders it for event rules, exactly as before.
  const inspectorReadOnly = useInspectorReadOnly(props.readOnly)
  const rules = createAutomationRules({ readOnly: inspectorReadOnly })
  const {
    state, loadError, saveError, saving, editing, setEditing, isNewRule,
    pendingRemove, setPendingRemove, pendingTest, setPendingTest, testing,
    readOnly, limits, atRuleCap, triggerIcon, daysText, conditionJoiner,
    whenText, automationConditionText, thenText, lastFiredText, toggleMaster,
    setRuleEnabled, removeRule, confirmRemoveRule, duplicateRule, armedRuleId,
    runTest, confirmRunTest, restoreTest, editRule, addRule, handleEditorSave,
  } = rules

  return (
    <Panel
      title={t('automation.title')}
      badge={<Led tone={state()?.enabled ? 'ok' : 'off'} />}
    >
      <Show when={!state() && !loadError()}>
        <div class="nx-banner nx-banner-neutral" role="note">{t('automation.loading')}</div>
      </Show>

      <Show when={loadError()}>
        <div class="nx-banner nx-banner-danger" role="alert">{loadError()}</div>
      </Show>

      <Show when={state()}>
        <Show when={readOnly()}>
          <div class="nx-banner nx-banner-neutral" role="note" aria-live="polite">
            {t('automation.readOnlyBanner')}
          </div>
        </Show>

        <SettingItem id="automation.rules">
          <>
            <ToggleField
              label={t('automation.masterEnabled')}
              checked={state()!.enabled}
              disabled={readOnly() || saving()}
              onChange={toggleMaster}
            />
            {/* Rules stay visible (and editable) while the engine is off — a
                banner explains they will not fire until it is on. */}
            <Show when={!state()!.enabled}>
              <div class="nx-banner nx-banner-warning" role="note" aria-live="polite">
                {t('automation.engineOffBanner')}
              </div>
            </Show>
            <Show when={state()!.rules.length > 0}>
              <span class="nx-field-hint">
                {t('automation.rulesCount', { count: state()!.rules.length, total: limits().maxRules })}
              </span>
            </Show>
          </>
        </SettingItem>

        {/* The empty state: what rules do, plus the one action in the
            kit's action slot — the add button below stays for the
            non-empty list. */}
        <SettingItem id="automation.rules">
          <Show when={state()!.rules.length === 0}>
            <Empty
              title={t('automation.emptyTitle')}
              hint={t('automation.emptyBody')}
              icon={<AutomationBoltGlyph />}
              action={
                <Button
                  variant="primary"
                  size="sm"
                  onClick={addRule}
                  disabled={readOnly() || saving() || atRuleCap()}
                  ariaLabel={t('automation.addRule')}
                >
                  {t('automation.addRule')}
                </Button>
              }
            />
          </Show>
        </SettingItem>

        <For each={state()!.rules}>
          {(rule) => (
            <div class="automation-rule-row" classList={{ 'automation-rule-disabled': !rule.enabled }}>
              <SettingItem id="automation.rules">
              <div class="automation-rule-head">
                {/* The badge + name zone taps to edit; the switch and the
                    button row stay separate targets. */}
                <button
                  type="button"
                  class="automation-rule-main"
                  onClick={() => editRule(rule)}
                  disabled={readOnly()}
                  data-tooltip={t('automation.editRuleAria')}
                >
                  <span class="automation-rule-badge automation-badge-trigger" aria-hidden="true">
                    <AutomationIcon icon={triggerIcon(rule.triggerType)} />
                  </span>
                  <span class="automation-rule-heading">
                    <span class="automation-rule-name">{rule.name || t('automation.ruleUnnamed')}</span>
                    {/* Time rules show the time (mono) and the days as two
                        separate facts; event rules show their localized
                        trigger label. */}
                    <span class="automation-rule-sub">
                      <Show
                        when={rule.triggerType === 'time_of_day'}
                        fallback={t(automationTriggerLabelKey(rule.triggerType))}
                      >
                        <span class="nx-rule-time nx-mono">{formatMinuteOfDay(rule.minuteOfDay)}</span>
                        <span>{daysText(rule.daysMask)}</span>
                      </Show>
                    </span>
                  </span>
                </button>
                <label class="nx-switch" for={`automation-rule-toggle-${rule.id}`}>
                  <input
                    id={`automation-rule-toggle-${rule.id}`}
                    type="checkbox"
                    checked={rule.enabled}
                    disabled={readOnly() || saving()}
                    onChange={() => setRuleEnabled(rule, !rule.enabled)}
                  />
                  <span class="nx-switch-track" aria-hidden="true" />
                  <span class="nx-switch-thumb" aria-hidden="true" />
                </label>
              </div>
              </SettingItem>

              <SettingItem id="automation.rules">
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
                    <span class="automation-when-text">
                      <For each={rule.conditions}>
                        {(condition, index) => (
                          <>
                            <Show when={index() > 0}>
                              <span class="nx-rule-joiner">{conditionJoiner(rule)} </span>
                            </Show>
                            <span class="nx-rule-condition">
                              {automationConditionText(condition)}
                              <Show when={condition.type === 'time_window' && !isEveryDayMask(conditionDaysMask(condition))}>
                                <span class="nx-rule-days"> ({daysText(conditionDaysMask(condition))})</span>
                              </Show>
                            </span>
                          </>
                        )}
                      </For>
                    </span>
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
              </SettingItem>

              <div class="automation-rule-buttons">
                <SettingItem id="automation.rules">
                  <Button size="sm" variant="ghost" onClick={() => editRule(rule)} disabled={readOnly()} tooltip={t('automation.editRuleAria')} ariaLabel={t('automation.editRuleAria')}>
                    {t('automation.edit')}
                  </Button>
                </SettingItem>
                <SettingItem id="automation.test">
                  <Show
                    when={armedRuleId() === rule.id}
                    fallback={
                      <Button
                        size="sm"
                        variant="ghost"
                        onClick={() => runTest(rule)}
                        disabled={readOnly() || testing()}
                        tooltip={t('automation.testAria')}
                        ariaLabel={t('automation.testAria')}
                      >
                        {t('automation.test')}
                      </Button>
                    }
                  >
                    <Button
                      size="sm"
                      variant="primary"
                      onClick={restoreTest}
                      disabled={readOnly() || testing()}
                      tooltip={t('automation.restoreAria')}
                      ariaLabel={t('automation.restoreAria')}
                    >
                      {t('automation.restore')}
                    </Button>
                  </Show>
                </SettingItem>
                <SettingItem id="automation.rules">
                  <>
                    <Button size="sm" variant="ghost" onClick={() => duplicateRule(rule)} disabled={readOnly() || saving() || atRuleCap()} tooltip={t('automation.duplicateRuleAria')} ariaLabel={t('automation.duplicateRuleAria')}>
                      {t('automation.duplicate')}
                    </Button>
                    <Button size="sm" variant="danger-soft" onClick={() => removeRule(rule)} disabled={readOnly() || saving()} tooltip={t('automation.deleteRuleAria')} ariaLabel={t('automation.deleteRuleAria')}>
                      {t('common.delete')}
                    </Button>
                  </>
                </SettingItem>
              </div>
            </div>
          )}
        </For>

        <SettingItem id="automation.rules">
          <Show when={state()!.rules.length > 0}>
            <div class="nx-automation-add">
              <Button variant="primary" size="sm" onClick={addRule} disabled={readOnly() || saving() || atRuleCap()} ariaLabel={t('automation.addRule')}>
                {t('automation.addRule')}
              </Button>
              <Show when={atRuleCap()}>
                <span class="nx-field-hint">{t('automation.maxRulesReached', { count: limits().maxRules })}</span>
              </Show>
            </div>
          </Show>
        </SettingItem>

        <SettingItem id="automation.rules">
          <Show when={saving()}>
            <div class="nx-banner nx-banner-neutral" role="note">{t('automation.saving')}</div>
          </Show>
          <Show when={saveError()}>
            <div class="nx-banner nx-banner-danger" role="alert">{saveError()}</div>
          </Show>
        </SettingItem>
      </Show>

      <SettingItem id="automation.rules">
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
      </SettingItem>

      <SettingItem id="automation.rules">
        <ConfirmDialog
          open={pendingRemove() !== null}
          title={t('common.delete')}
          message={t('automation.deleteConfirm', { name: pendingRemove()?.name || t('automation.ruleUnnamed') })}
          danger
          busy={saving()}
          onConfirm={confirmRemoveRule}
          onClose={() => setPendingRemove(null)}
        />
      </SettingItem>

      <SettingItem id="automation.test">
        <ConfirmDialog
          open={pendingTest() !== null}
          title={t('automation.test')}
          message={t('automation.testConfirm', { name: pendingTest()?.name || t('automation.ruleUnnamed') })}
          confirmLabel={t('automation.test')}
          danger
          busy={testing()}
          onConfirm={confirmRunTest}
          onClose={() => { if (!testing()) setPendingTest(null) }}
        />
      </SettingItem>
    </Panel>
  )
}
