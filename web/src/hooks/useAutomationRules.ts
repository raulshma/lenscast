import { createEffect, createSignal, type Accessor, type Setter } from 'solid-js'
import * as api from '../api/client'
import type { AutomationLimitsDto, AutomationRuleDto, AutomationStateDto } from '../types'
import { formatDate, t } from '../lib/i18n'
import { runGuarded } from '../lib/runGuarded'
import { createVisiblePoll } from './visiblePoll'
import {
  automationConditionSummaryLines,
  automationLimits,
  automationSummaryLines,
  automationTriggerSummaryLines,
  conditionDaysMask,
  dayListLabel,
  formatMinuteOfDay,
  isEveryDayMask,
  joinSummaryLines,
  lastFiredLabel,
  newAutomationRule,
  withRuleDuplicated,
} from '../lib/automation'

/**
 * The automation rule list's behavior, one factory consumed by two thin
 * skins: the classic `components/AutomationCard.tsx` and the next kit panel
 * `components/next/views/detection/AutomationPanel.tsx` (the
 * useGalleryPager precedent: the factory owns list fetch/poll, rule CRUD
 * wiring, editor open/save and the Automation Test; the skins keep only
 * markup). The rule EDITOR itself was already shared
 * (`AutomationRuleEditor` + `hooks/useAutomationRuleDraft`) — this factory
 * is the list/rule management around it, not the editor.
 *
 * Where the twins had diverged, the correct/fixed behavior wins:
 * - readOnly is enforced inside the factory (the next panel's shape):
 *   `persist`, `handleEditorSave` and `restoreTest` refuse while read-only,
 *   and a flip to read-only clears the armed dialogs and closes the editor.
 *   The classic card checked readOnly only at its buttons (and not at all
 *   in the editor-save / restore paths), so a role flip mid-edit could
 *   still PUT — both skins now get the next panel's barrier for free.
 * - delete / test-run are arm + confirm pairs (the next panel's shape,
 *   the GalleryPager delete precedent): `removeRule` / `runTest` snapshot
 *   their target rule, `confirmRemoveRule` / `confirmRunTest` act on the
 *   snapshot. The classic skin's native `window.confirm` is presentation:
 *   it confirms first, then arms and confirms through the same verbs.
 * The text derivations both skins rendered inline live here too, in both
 * shapes each skin's markup keys off: `whenText`/`onlyWhenText` (classic:
 * one joined string) alongside `daysText`/`conditionJoiner` (next: the
 * time rule's time-and-days spans and its per-condition fragments).
 */

export const AUTOMATION_POLL_MS = 60_000

export interface AutomationRulesDeps {
  /** True for a viewer-role session: every mutation verb is gated off in the factory too. */
  readOnly?: Accessor<boolean>
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  getAutomation?: typeof api.getAutomation
  putAutomation?: typeof api.putAutomation
  testAutomation?: typeof api.testAutomation
  restoreAutomationTest?: typeof api.restoreAutomationTest
  pollMs?: number
}

export interface AutomationRules {
  state: Accessor<AutomationStateDto | null>
  setState: Setter<AutomationStateDto | null>
  loadError: Accessor<string>
  setLoadError: Setter<string>
  saveError: Accessor<string>
  setSaveError: Setter<string>
  saving: Accessor<boolean>
  /** The rule draft the editor dialog is open on; null = closed. */
  editing: Accessor<AutomationRuleDto | null>
  setEditing: Setter<AutomationRuleDto | null>
  isNewRule: Accessor<boolean>
  setIsNewRule: Setter<boolean>
  /** Snapshot of the rule a delete confirmation is showing, or null. */
  pendingRemove: Accessor<AutomationRuleDto | null>
  setPendingRemove: Setter<AutomationRuleDto | null>
  /** Snapshot of the rule a test-run confirmation is showing, or null. */
  pendingTest: Accessor<AutomationRuleDto | null>
  setPendingTest: Setter<AutomationRuleDto | null>
  testing: Accessor<boolean>
  readOnly: Accessor<boolean>
  /** The editor contract's caps/presets: device truth once fetched, pinned fallback before. */
  limits: Accessor<AutomationLimitsDto>
  atRuleCap: Accessor<boolean>
  armedRuleId: Accessor<string | null>
  triggerIcon: (typeId: string) => string
  /** Days label over a mask: "Every day" or the localized day list. */
  daysText: (mask: number) => string
  /** The localized and/or joiner between a rule's conditions. */
  conditionJoiner: (rule: AutomationRuleDto) => string
  /** The WHEN row text: "HH:mm · days" for time rules, the "when …" line for events. */
  whenText: (rule: AutomationRuleDto) => string
  /** One condition's summary (label-less, self-descriptive — the app's conditionText). */
  automationConditionText: (condition: { type: string; params: Record<string, string> }) => string
  /** The ONLY WHEN row as one joined string (classic presentation). */
  onlyWhenText: (rule: AutomationRuleDto) => string
  /** The THEN row: the merged action summaries, or the missing-actions warning. */
  thenText: (rule: AutomationRuleDto) => string
  /** The card's "Last ran …" line for the rule's fire status, null when it never fired. */
  lastFiredText: (rule: AutomationRuleDto) => string | null
  reload: (silent?: boolean) => Promise<void>
  /** The one persist seam: PUT the whole document, adopt the sanitized response. True = adopted. */
  persist: (enabled: boolean, rules: AutomationRuleDto[]) => Promise<boolean>
  toggleMaster: () => void
  setRuleEnabled: (rule: AutomationRuleDto, enabled: boolean) => void
  /** Arm the delete confirmation against `rule` (the dialog's snapshot). */
  removeRule: (rule: AutomationRuleDto) => void
  requestRemoveRule: (rule: AutomationRuleDto) => void
  cancelRemoveRule: () => void
  confirmRemoveRule: () => Promise<boolean>
  duplicateRule: (rule: AutomationRuleDto) => void
  /** Arm the test-run confirmation against `rule` (the dialog's snapshot). */
  runTest: (rule: AutomationRuleDto) => void
  requestTest: (rule: AutomationRuleDto) => void
  cancelRunTest: () => void
  confirmRunTest: () => Promise<boolean>
  /** Wind the armed test's touched axes back to their pre-test values. */
  restoreTest: () => Promise<boolean>
  editRule: (rule: AutomationRuleDto) => void
  addRule: () => void
  handleEditorSave: (rule: AutomationRuleDto) => Promise<boolean>
}

export function createAutomationRules(deps: AutomationRulesDeps = {}): AutomationRules {
  const getAutomationApi = deps.getAutomation ?? api.getAutomation
  const putAutomationApi = deps.putAutomation ?? api.putAutomation
  const testAutomationApi = deps.testAutomation ?? api.testAutomation
  const restoreAutomationTestApi = deps.restoreAutomationTest ?? api.restoreAutomationTest
  const pollMs = deps.pollMs ?? AUTOMATION_POLL_MS

  const readOnly: Accessor<boolean> = () => deps.readOnly?.() ?? false

  const [state, setState] = createSignal<AutomationStateDto | null>(null)
  const [loadError, setLoadError] = createSignal('')
  const [saveError, setSaveError] = createSignal('')
  const [saving, setSaving] = createSignal(false)
  // The rule draft the editor dialog is open on; null = closed.
  const [editing, setEditing] = createSignal<AutomationRuleDto | null>(null)
  const [isNewRule, setIsNewRule] = createSignal(false)
  const [pendingRemove, setPendingRemove] = createSignal<AutomationRuleDto | null>(null)
  const [pendingTest, setPendingTest] = createSignal<AutomationRuleDto | null>(null)
  const [testing, setTesting] = createSignal(false)

  // A role/layout change must not leave a mutation dialog or the editor
  // armed. The handler guards below remain the authoritative barrier for
  // dispatched events (the next panel's shape; the classic card had no
  // equivalent — its editor could outlive a flip to viewer).
  createEffect(() => {
    if (!readOnly()) return
    setPendingRemove(null)
    setPendingTest(null)
    setEditing(null)
  })

  // The editor contract's caps/presets: device truth once fetched
  // (AutomationStateDto.limits), the contract-test-pinned fallback before.
  const limits = () => automationLimits(state())
  const atRuleCap = () => (state()?.rules.length ?? 0) >= limits().maxRules
  /** The published icon kind of a rule's trigger, resolved from the fetched catalog. */
  const triggerIcon = (typeId: string): string => state()?.triggers.find((entry) => entry.id === typeId)?.icon ?? ''

  /** Days label over a mask: "Every day" or the localized day list. */
  const daysText = (mask: number): string =>
    isEveryDayMask(mask) ? t('automation.daysEveryDay') : dayListLabel(mask, t)

  /** The localized and/or joiner between a rule's conditions. */
  const conditionJoiner = (rule: AutomationRuleDto): string =>
    rule.conditionMode === 'any' ? t('automation.joinOr') : t('automation.joinAnd')

  /** The WHEN row text: "HH:mm · days" for time rules, the "when …" line for events. */
  const whenText = (rule: AutomationRuleDto): string => {
    if (rule.triggerType === 'time_of_day') {
      return `${formatMinuteOfDay(rule.minuteOfDay)} · ${daysText(rule.daysMask)}`
    }
    return joinSummaryLines(automationTriggerSummaryLines(rule), t)
  }

  /** One condition's summary (label-less, self-descriptive — the app's conditionText). */
  const automationConditionText = (condition: { type: string; params: Record<string, string> }): string =>
    joinSummaryLines(automationConditionSummaryLines(condition), t)

  /** The ONLY WHEN row: all conditions joined by the mode's localized joiner. */
  const onlyWhenText = (rule: AutomationRuleDto): string => {
    const joiner = conditionJoiner(rule)
    return rule.conditions
      .map((condition) => {
        const summary = automationConditionText(condition)
        if (condition.type === 'time_window' && !isEveryDayMask(conditionDaysMask(condition))) {
          return `${summary} · ${dayListLabel(conditionDaysMask(condition), t)}`
        }
        return summary
      })
      .join(` ${joiner} `)
  }

  /** The THEN row: the merged action summaries, or the missing-actions warning. */
  const thenText = (rule: AutomationRuleDto): string =>
    rule.actions.length === 0
      ? t('automation.ruleNoActions')
      : joinSummaryLines(rule.actions.flatMap((action) => automationSummaryLines(action)), t)

  /** The card's "Last ran …" line for the rule's fire status, null when it never fired. */
  const lastFiredText = (rule: AutomationRuleDto): string | null => {
    const label = rule.lastFiredAt != null ? lastFiredLabel(rule.lastFiredAt, Date.now()) : null
    if (!label) return null
    const time = formatMinuteOfDay(label.minuteOfDay)
    switch (label.kind) {
      case 'today':
        return t('automation.lastFired.today', { time })
      case 'yesterday':
        return t('automation.lastFired.yesterday', { time })
      case 'earlier':
        return t('automation.lastFired.on', { date: formatDate(label.epochMillis, { dateStyle: 'medium' }), time })
    }
  }

  async function reload(silent = false) {
    if (!silent) setLoadError('')
    try {
      setState(await getAutomationApi())
    } catch (error) {
      if (!silent || !state()) {
        setLoadError(error instanceof Error && error.message ? error.message : t('automation.loadFailed'))
      }
    }
  }

  // The initial fetch plus a 60s visibility-gated poll: the fire journal only
  // changes device-side, so the last-fired lines stay live without a poll
  // ladder. A failed background refetch keeps the stale rules on screen.
  createVisiblePoll(() => void reload(true), pollMs)

  /** The one persist seam: PUT the whole document, adopt the sanitized response. True = the response was adopted. */
  async function persist(enabled: boolean, rules: AutomationRuleDto[]): Promise<boolean> {
    if (readOnly()) return false
    setSaving(true)
    setSaveError('')
    try {
      setState(await putAutomationApi({ enabled, rules }))
      return true
    } catch (error) {
      setSaveError(error instanceof Error && error.message ? error.message : t('automation.saveFailed'))
      return false
    } finally {
      setSaving(false)
    }
  }

  function toggleMaster() {
    const current = state()
    if (current && !readOnly() && !saving()) void persist(!current.enabled, current.rules)
  }

  function setRuleEnabled(rule: AutomationRuleDto, enabled: boolean) {
    const current = state()
    if (!current || readOnly() || saving()) return
    void persist(current.enabled, current.rules.map((entry) => (entry.id === rule.id ? { ...entry, enabled } : entry)))
  }

  function removeRule(rule: AutomationRuleDto) {
    const current = state()
    if (!current || readOnly() || saving()) return
    setPendingRemove(rule)
  }

  function cancelRemoveRule() {
    setPendingRemove(null)
  }

  // The dialog confirms against the rule it was opened for; the id filter
  // makes a stale confirm a harmless no-op if the list moved under it.
  async function confirmRemoveRule(): Promise<boolean> {
    const rule = pendingRemove()
    const current = state()
    if (!rule || !current || readOnly() || saving()) return false
    setPendingRemove(null)
    return persist(current.enabled, current.rules.filter((entry) => entry.id !== rule.id))
  }

  function duplicateRule(rule: AutomationRuleDto) {
    const current = state()
    if (!current || readOnly() || saving() || atRuleCap()) return
    const copyName = rule.name ? t('automation.ruleCopyOf', { name: rule.name }) : t('automation.ruleCopy')
    void persist(current.enabled, withRuleDuplicated(current.rules, rule.id, copyName, limits().maxRules))
  }

  // ── the Automation Test (issue #18 item 3): fire once, restore after ──

  const armedRuleId = () => state()?.testArmedRuleId ?? null

  function runTest(rule: AutomationRuleDto) {
    if (readOnly() || testing()) return
    setPendingTest(rule)
  }

  function cancelRunTest() {
    setPendingTest(null)
  }

  async function confirmRunTest(): Promise<boolean> {
    const rule = pendingTest()
    if (!rule) return false
    // runGuarded resolves void, so the boolean verdict rides a local the
    // action flips only on full success (test + reload); a refusal
    // (read-only or already testing — folded into runGuarded's busy/readOnly
    // gates) leaves it false with pendingTest untouched, exactly as the
    // early guard did. Clearing pendingTest in onStart (after the latch,
    // before the action) keeps the clear-even-on-failure semantics while a
    // refused call never reaches it. No onError: the device answers errors
    // in-band; a transport failure resurfaces on the next visibility-gated
    // poll, matching both former skins (runGuarded swallows, ok stays false).
    let ok = false
    await runGuarded(
      {
        busy: testing,
        setBusy: setTesting,
        readOnly,
        onStart: () => setPendingTest(null),
      },
      async () => {
        await testAutomationApi(rule.id)
        await reload(true)
        ok = true
      },
    )
    return ok
  }

  /** Wind the armed test's touched axes back to their pre-test values. */
  async function restoreTest(): Promise<boolean> {
    // Same ok-capture as confirmRunTest (and useAuditLog's performClear):
    // a busy/read-only refusal leaves ok false and the latch untouched;
    // a failed call is swallowed per the same in-band contract as the arm.
    let ok = false
    await runGuarded(
      { busy: testing, setBusy: setTesting, readOnly },
      async () => {
        await restoreAutomationTestApi()
        await reload(true)
        ok = true
      },
    )
    return ok
  }

  function editRule(rule: AutomationRuleDto) {
    if (readOnly()) return
    setIsNewRule(false)
    setEditing({
      ...rule,
      actions: rule.actions.map((action) => ({ ...action, params: { ...action.params } })),
    })
  }

  function addRule() {
    if (readOnly() || atRuleCap()) return
    setIsNewRule(true)
    setEditing(newAutomationRule())
  }

  /**
   * The editor hands back its draft; the editor stays open until the PUT
   * succeeds (a failed save keeps the edits on screen with the error
   * visible in the card behind). A blank id is a fresh draft (the device
   * mints the fire-journal UUID on save); anything else updates the rule
   * with that id. The add path is capped client-side like the app's
   * withRuleAdded.
   */
  async function handleEditorSave(rule: AutomationRuleDto): Promise<boolean> {
    const current = state()
    if (!current || readOnly() || saving()) return false
    let rules: AutomationRuleDto[]
    if (rule.id !== '') {
      rules = current.rules.map((entry) => (entry.id === rule.id ? rule : entry))
    } else {
      if (current.rules.length >= limits().maxRules) return false
      rules = [...current.rules, rule]
    }
    const ok = await persist(current.enabled, rules)
    if (ok) setEditing(null)
    return ok
  }

  return {
    state, setState,
    loadError, setLoadError,
    saveError, setSaveError,
    saving,
    editing, setEditing,
    isNewRule, setIsNewRule,
    pendingRemove, setPendingRemove,
    pendingTest, setPendingTest,
    testing,
    readOnly,
    limits,
    atRuleCap,
    armedRuleId,
    triggerIcon,
    daysText,
    conditionJoiner,
    whenText,
    automationConditionText,
    onlyWhenText,
    thenText,
    lastFiredText,
    reload,
    persist,
    toggleMaster,
    setRuleEnabled,
    removeRule,
    requestRemoveRule: removeRule,
    cancelRemoveRule,
    confirmRemoveRule,
    duplicateRule,
    runTest,
    requestTest: runTest,
    cancelRunTest,
    confirmRunTest,
    restoreTest,
    editRule,
    addRule,
    handleEditorSave,
  }
}
