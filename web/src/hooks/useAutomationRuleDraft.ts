import { createMemo, createSignal } from 'solid-js'
import type {
  AutomationCatalogActionDto,
  AutomationCatalogConditionDto,
  AutomationCatalogTriggerDto,
  AutomationLimitsDto,
  AutomationMissedRunPolicy,
  AutomationRuleDto,
} from '../types'
import { t } from '../lib/i18n'
import {
  automationConditionSummaryLines,
  automationSummaryLines,
  automationTriggerSummaryLines,
  conditionDaysMask,
  dayListLabel,
  defaultActionParams,
  defaultConditionParams,
  defaultTriggerParams,
  formatMinuteOfDay,
  isEveryDayMask,
  joinSummaryLines,
  moveSpec,
  withSpecParam,
} from '../lib/automation'

/** One editor-local action/condition. `key` is a stable per-dialog instance id (DOM id uniqueness); stripped on save. */
export interface DraftSpec {
  type: string
  params: Record<string, string>
  key: number
}

export interface AutomationRuleDraftDeps {
  /** The GET /api/automation action catalog — param defaults and lookups render from it. */
  catalog: AutomationCatalogActionDto[]
  /** The trigger catalog (defaults on a trigger switch). */
  triggers: AutomationCatalogTriggerDto[]
  /** The condition catalog (defaults on an added condition). */
  conditions: AutomationCatalogConditionDto[]
  /** The device-published editor limits (the action/condition caps). */
  limits: AutomationLimitsDto
}

export interface AutomationRuleDraft {
  name: () => string
  setName: (value: string) => void
  enabled: () => boolean
  setEnabled: (value: boolean) => void
  triggerType: () => string
  setTriggerType: (value: string) => void
  triggerParams: () => Record<string, string>
  actions: () => DraftSpec[]
  conditions: () => DraftSpec[]
  conditionMode: () => string
  setConditionMode: (value: string) => void
  cooldownSeconds: () => number
  setCooldownSeconds: (value: number) => void
  missedRunPolicy: () => AutomationMissedRunPolicy
  setMissedRunPolicy: (value: AutomationMissedRunPolicy) => void
  missedWindowMinutes: () => number
  setMissedWindowMinutes: (value: number) => void
  daysMask: () => number
  setDaysMask: (value: number) => void
  minuteOfDay: () => number
  setMinuteOfDay: (value: number) => void
  /** The param-mutation counter the in-place param records ride (see the factory). */
  specsVersion: () => number
  setTriggerParam: (paramName: string, value: string | null) => void
  setSpecParam: (spec: DraftSpec, paramName: string, value: string | null) => void
  changeTrigger: (typeId: string) => void
  addAction: (typeId: string) => void
  removeAction: (index: number) => void
  moveAction: (index: number, delta: number) => void
  addCondition: (typeId: string) => void
  removeCondition: (index: number) => void
  moveCondition: (index: number, delta: number) => void
  atActionCap: () => boolean
  atConditionCap: () => boolean
  /** Derived (never tracked): the pieces built now vs the rule the editor opened with. */
  dirty: () => boolean
  /** The committed save shape: draft specs project to {type, params} — `key` never rides the wire. */
  buildRule: () => AutomationRuleDto
  previewWhen: () => string
  previewOnly: () => string
  previewThen: () => string
  /** Last manual value per auto-sentinel param name, shared by the param editors. */
  lastManualByParam: Map<string, number>
  catalogFor: (typeId: string) => AutomationCatalogActionDto | undefined
  triggerFor: (typeId: string) => AutomationCatalogTriggerDto | undefined
  conditionFor: (typeId: string) => AutomationCatalogConditionDto | undefined
  isTimeTrigger: () => boolean
  /** True while the draft configures an illuminance trigger or condition (the lux readout's gate). */
  usesIlluminance: () => boolean
}

/**
 * The automation rule editor's draft state, extracted from
 * AutomationRuleEditor (the useCameraControls precedent: one factory owns
 * the behavior, the component keeps the wiring and the JSX). The whole
 * state lives in the signals below, so "unsaved edits" is one structural
 * compare against the rule the editor opened with — a new mutator needs no
 * dirty bookkeeping. The catalogs/limits are the mount-time device truth
 * the editor was opened with (the editor mounts keyed per draft).
 */
export function createAutomationRuleDraft(
  draft: AutomationRuleDto,
  deps: AutomationRuleDraftDeps,
): AutomationRuleDraft {
  let nextKey = 0
  const [name, setName] = createSignal(draft.name)
  const [triggerType, setTriggerType] = createSignal(draft.triggerType)
  const [minuteOfDay, setMinuteOfDay] = createSignal(draft.minuteOfDay)
  const [daysMask, setDaysMask] = createSignal(draft.daysMask)
  const [enabled, setEnabled] = createSignal(draft.enabled)
  // The trigger's params ride a reactive signal + the shared mutation
  // counter (see specsVersion): swapping or updating trigger params passes a
  // fresh record through the reactive `params={triggerParams()}` getter so
  // AutomationParamEditor's badge, slider, and typed input never read a stale
  // initial object reference.
  const [triggerParams, setTriggerParams] = createSignal<Record<string, string>>({ ...draft.triggerParams })
  // Action/condition drafts keep a stable object identity across param edits:
  // the editors mutate `params` in place and bump the version, so the value
  // displays stay reactive WITHOUT the param-editor DOM (an open range
  // slider!) being torn down mid-drag.
  const [actions, setActions] = createSignal<DraftSpec[]>(
    draft.actions.map((action) => ({ type: action.type, params: { ...action.params }, key: nextKey++ })),
  )
  const [conditions, setConditions] = createSignal<DraftSpec[]>(
    draft.conditions.map((condition) => ({ type: condition.type, params: { ...condition.params }, key: nextKey++ })),
  )
  const [specsVersion, setSpecsVersion] = createSignal(0)
  const [conditionMode, setConditionMode] = createSignal(draft.conditionMode)
  const [cooldownSeconds, setCooldownSeconds] = createSignal(draft.cooldownSeconds)
  const usesIlluminance = createMemo(
    () => triggerType() === 'illuminance' || conditions().some((condition) => condition.type === 'illuminance'),
  )
  // The missed-run policy rides along even for event triggers (the editor
  // only renders it for time rules) — the device folds it on save, so a
  // stale value can never wedge anything.
  const [missedRunPolicy, setMissedRunPolicy] = createSignal(draft.missedRunPolicy)
  const [missedWindowMinutes, setMissedWindowMinutes] = createSignal(draft.missedWindowMinutes)
  // Last manual value per auto-sentinel param name, so toggling Auto off
  // restores it (the app's AutoManualParamEditor `lastManual`). Lives at the
  // draft root because spec rows are keyed by stable identity, not per
  // param change.
  const lastManualByParam = new Map<string, number>()

  function buildRule(): AutomationRuleDto {
    return {
      id: draft.id,
      name: name(),
      enabled: enabled(),
      triggerType: triggerType(),
      minuteOfDay: minuteOfDay(),
      daysMask: daysMask(),
      triggerParams: { ...triggerParams() },
      conditions: conditions().map((condition) => ({ type: condition.type, params: { ...condition.params } })),
      conditionMode: conditionMode(),
      cooldownSeconds: cooldownSeconds(),
      missedRunPolicy: missedRunPolicy(),
      missedWindowMinutes: missedWindowMinutes(),
      actions: actions().map((action) => ({ type: action.type, params: { ...action.params } })),
    }
  }

  // Dirty is DERIVED, not tracked: the editor's whole state lives in the
  // signals above, so "unsaved edits" is one structural compare of the
  // rule the pieces build right now against the one the editor opened
  // with. Fifteen hand-placed setDirty(true) sites used to carry this —
  // the next mutator could forget one and let a close path discard real
  // edits with no confirm (exactly the loss the guard exists to prevent).
  // Editing IS dirtying; a new mutator needs no dirty bookkeeping at all.
  // specsVersion is read because the param records mutate in place (a
  // plain non-reactive `let` + counter): without it, param-only edits
  // would never re-evaluate the compare.
  const openedRuleJson = JSON.stringify(buildRule())
  const dirty = createMemo(() => {
    specsVersion()
    return JSON.stringify(buildRule()) !== openedRuleJson
  })

  const catalogFor = (typeId: string): AutomationCatalogActionDto | undefined =>
    deps.catalog.find((entry) => entry.id === typeId)
  const triggerFor = (typeId: string): AutomationCatalogTriggerDto | undefined =>
    deps.triggers.find((entry) => entry.id === typeId)
  const conditionFor = (typeId: string): AutomationCatalogConditionDto | undefined =>
    deps.conditions.find((entry) => entry.id === typeId)

  const isTimeTrigger = () => triggerType() === 'time_of_day'
  const atActionCap = () => actions().length >= deps.limits.maxActionsPerRule
  const atConditionCap = () => conditions().length >= deps.limits.maxConditionsPerRule

  function setTriggerParam(paramName: string, value: string | null) {
    setTriggerParams((prev) => withSpecParam(prev, paramName, value))
    setSpecsVersion((v) => v + 1)
  }

  function setSpecParam(spec: DraftSpec, paramName: string, value: string | null) {
    if (value == null || value === '') delete spec.params[paramName]
    else spec.params[paramName] = value
    setSpecsVersion((v) => v + 1)
  }

  function changeTrigger(typeId: string) {
    setTriggerType(typeId)
    setTriggerParams(defaultTriggerParams(triggerFor(typeId)))
    setSpecsVersion((v) => v + 1)
  }

  function removeAction(index: number) {
    setActions((prev) => prev.filter((_, i) => i !== index))
  }

  function addAction(typeId: string) {
    if (!typeId || atActionCap()) return
    setActions((prev) => [...prev, { type: typeId, params: defaultActionParams(catalogFor(typeId)), key: nextKey++ }])
  }

  function moveAction(index: number, delta: number) {
    setActions((prev) => moveSpec(prev, index, delta))
  }

  function removeCondition(index: number) {
    setConditions((prev) => prev.filter((_, i) => i !== index))
  }

  function addCondition(typeId: string) {
    if (!typeId || atConditionCap()) return
    setConditions((prev) => [...prev, { type: typeId, params: defaultConditionParams(conditionFor(typeId)), key: nextKey++ }])
  }

  function moveCondition(index: number, delta: number) {
    setConditions((prev) => moveSpec(prev, index, delta))
  }

  // ── live preview ──

  const previewWhen = () => {
    if (isTimeTrigger()) {
      const dayText = isEveryDayMask(daysMask())
        ? t('automation.daysEveryDay')
        : dayListLabel(daysMask(), t)
      return `${formatMinuteOfDay(minuteOfDay())} · ${dayText}`
    }
    specsVersion()
    return joinSummaryLines(automationTriggerSummaryLines({ triggerType: triggerType(), triggerParams: triggerParams() }), t)
  }

  const previewOnly = () => {
    const list = conditions()
    if (list.length === 0) return t('automation.previewAlways')
    const joiner = conditionMode() === 'any' ? t('automation.joinOr') : t('automation.joinAnd')
    specsVersion()
    // The same per-condition shape the card's ONLY WHEN row renders — the
    // time window's localized day suffix included, or the preview would
    // diverge from what saving actually shows.
    return list
      .map((condition) => {
        const summary = joinSummaryLines(automationConditionSummaryLines(condition), t)
        if (condition.type === 'time_window' && !isEveryDayMask(conditionDaysMask(condition))) {
          return `${summary} · ${dayListLabel(conditionDaysMask(condition), t)}`
        }
        return summary
      })
      .join(` ${joiner} `)
  }

  const previewThen = () => {
    const list = actions()
    if (list.length === 0) return t('automation.editor.needAction')
    specsVersion()
    return joinSummaryLines(list.flatMap((action) => automationSummaryLines(action)), t)
  }

  return {
    name, setName,
    enabled, setEnabled,
    triggerType, setTriggerType, triggerParams,
    actions, conditions,
    conditionMode, setConditionMode,
    cooldownSeconds, setCooldownSeconds,
    missedRunPolicy, setMissedRunPolicy,
    missedWindowMinutes, setMissedWindowMinutes,
    daysMask, setDaysMask,
    minuteOfDay, setMinuteOfDay,
    specsVersion,
    setTriggerParam, setSpecParam, changeTrigger,
    addAction, removeAction, moveAction,
    addCondition, removeCondition, moveCondition,
    atActionCap, atConditionCap,
    dirty, buildRule,
    previewWhen, previewOnly, previewThen,
    lastManualByParam,
    catalogFor, triggerFor, conditionFor,
    isTimeTrigger, usesIlluminance,
  }
}
