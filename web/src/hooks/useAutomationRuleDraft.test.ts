import { afterEach, describe, expect, it } from 'vitest'
import { createRoot } from 'solid-js'
import {
  createAutomationRuleDraft,
  type AutomationRuleDraft,
} from './useAutomationRuleDraft'
import { newAutomationRule } from '../lib/automation'
import { t } from '../lib/i18n'
import type {
  AutomationCatalogActionDto,
  AutomationCatalogConditionDto,
  AutomationCatalogParamDto,
  AutomationCatalogTriggerDto,
  AutomationLimitsDto,
  AutomationRuleDto,
} from '../types'

/**
 * The rule editor's draft state against mount-time catalogs: the caps, the
 * defaults a trigger switch seeds, the derived-dirty compare, and the
 * save projection — the verdicts AutomationRuleEditor used to carry inline,
 * pinned here without mounting the dialog (AutomationCard's editor-flow
 * tests are the integration net over the same factory).
 */

const param = (overrides: Partial<AutomationCatalogParamDto>): AutomationCatalogParamDto => ({
  name: 'x',
  kind: 'INT',
  optional: false,
  defaultValue: '0',
  autoAtZero: false,
  ...overrides,
})

const triggers: AutomationCatalogTriggerDto[] = [
  { id: 'time_of_day', params: [], group: 'schedule', icon: 'schedule' },
  {
    id: 'battery_level',
    group: 'power',
    icon: 'sensor',
    params: [
      param({ name: 'level', defaultValue: '20', min: 0, max: 100 }),
      param({ name: 'when_below', kind: 'BOOL', optional: true, defaultValue: 'true' }),
    ],
  },
  {
    id: 'illuminance',
    group: 'power',
    icon: 'sensor',
    params: [
      param({ name: 'lux', defaultValue: '100' }),
      param({ name: 'when_below', kind: 'BOOL', optional: true, defaultValue: 'true' }),
    ],
  },
]

const catalog: AutomationCatalogActionDto[] = [
  {
    id: 'torch',
    catchUp: 'STATEFUL',
    interruptsStream: false,
    group: 'light_sound',
    icon: 'sensor',
    params: [
      param({ name: 'enabled', kind: 'BOOL', defaultValue: 'true' }),
      param({ name: 'strength', optional: true, defaultValue: '' }),
    ],
  },
  {
    id: 'siren',
    catchUp: 'STATEFUL',
    interruptsStream: false,
    group: 'light_sound',
    icon: 'sensor',
    params: [
      param({ name: 'enabled', kind: 'BOOL', defaultValue: 'true' }),
      param({ name: 'duration_seconds', optional: true, defaultValue: '10' }),
    ],
  },
  {
    id: 'stream',
    catchUp: 'STATEFUL',
    interruptsStream: false,
    group: 'stream_capture',
    icon: 'stream',
    params: [param({ name: 'enabled', kind: 'BOOL', defaultValue: 'true' })],
  },
]

const conditions: AutomationCatalogConditionDto[] = [
  { id: 'charging', group: 'device_state', icon: 'sensor', params: [param({ name: 'charging', kind: 'BOOL', defaultValue: 'true' })] },
  { id: 'time_window', group: 'time', icon: 'schedule', params: [] },
  { id: 'illuminance', group: 'power', icon: 'sensor', params: [param({ name: 'min_lux', optional: true, defaultValue: '' })] },
]

const limits: AutomationLimitsDto = {
  maxRules: 16,
  maxActionsPerRule: 2,
  maxConditionsPerRule: 2,
  cooldownMinSeconds: 0,
  cooldownMaxSeconds: 86_400,
  cooldownDefaultSeconds: 60,
  cooldownPresetSeconds: [0, 60, 300],
  missedWindowMinMinutes: 1,
  missedWindowMaxMinutes: 1440,
  missedWindowDefaultMinutes: 30,
  missedWindowPresetMinutes: [15, 30, 60],
}

const baseDraft = (overrides: Partial<AutomationRuleDto> = {}): AutomationRuleDto => ({
  ...newAutomationRule(),
  id: 'rule-1',
  name: 'Sunrise',
  actions: [{ type: 'torch', params: { enabled: 'true' } }],
  ...overrides,
})

const disposers: Array<() => void> = []
afterEach(() => {
  while (disposers.length > 0) disposers.pop()!()
})

function mount(draft: AutomationRuleDto = baseDraft()): AutomationRuleDraft {
  let state!: AutomationRuleDraft
  const dispose = createRoot((done) => {
    state = createAutomationRuleDraft(draft, { catalog, triggers, conditions, limits })
    return done
  })
  disposers.push(dispose)
  return state
}

describe('createAutomationRuleDraft caps', () => {
  it('addAction stops at the published cap and below it again after a remove', () => {
    const draft = mount()
    expect(draft.atActionCap()).toBe(false)
    draft.addAction('siren')
    expect(draft.actions().map((action) => action.type)).toEqual(['torch', 'siren'])
    expect(draft.atActionCap()).toBe(true)

    draft.addAction('stream') // at cap: no-op
    draft.addAction('') // blank id: no-op
    expect(draft.actions()).toHaveLength(2)

    draft.removeAction(0)
    expect(draft.atActionCap()).toBe(false)
    draft.addAction('stream')
    expect(draft.actions().map((action) => action.type)).toEqual(['siren', 'stream'])
  })

  it('addCondition stops at the published cap', () => {
    const draft = mount()
    draft.addCondition('charging')
    draft.addCondition('time_window')
    expect(draft.conditions().map((condition) => condition.type)).toEqual(['charging', 'time_window'])
    expect(draft.atConditionCap()).toBe(true)

    draft.addCondition('illuminance')
    expect(draft.conditions()).toHaveLength(2)

    draft.removeCondition(1)
    expect(draft.atConditionCap()).toBe(false)
  })

  it('moved specs swap in place; an out-of-range move is a no-op', () => {
    const draft = mount()
    draft.addAction('siren')
    draft.moveAction(0, 1)
    expect(draft.actions().map((action) => action.type)).toEqual(['siren', 'torch'])
    draft.moveAction(0, -1)
    expect(draft.actions().map((action) => action.type)).toEqual(['siren', 'torch'])
  })
})

describe('createAutomationRuleDraft defaults', () => {
  it('defaults-on-trigger-switch seeds required params at their catalog defaults, optional absent', () => {
    const draft = mount()
    draft.changeTrigger('battery_level')
    expect(draft.triggerType()).toBe('battery_level')
    expect(draft.triggerParams()).toEqual({ level: '20' })
    expect(draft.triggerParams()).not.toHaveProperty('when_below')

    draft.setTriggerParam('level', '55')
    expect(draft.triggerParams()).toEqual({ level: '55' })
    draft.setTriggerParam('level', null)
    expect(draft.triggerParams()).toEqual({})

    draft.changeTrigger('illuminance')
    expect(draft.triggerParams()).toEqual({ lux: '100' })
    expect(draft.usesIlluminance()).toBe(true)

    draft.changeTrigger('time_of_day')
    expect(draft.triggerParams()).toEqual({})
    expect(draft.isTimeTrigger()).toBe(true)
    expect(draft.usesIlluminance()).toBe(false)
  })

  it('an added action starts at its required defaults (optional absent)', () => {
    const draft = mount(baseDraft({ actions: [] }))
    draft.addAction('torch')
    expect(draft.actions()[0].params).toEqual({ enabled: 'true' })
    expect(draft.actions()[0].params).not.toHaveProperty('strength')
  })
})

describe('createAutomationRuleDraft dirty', () => {
  it('opens clean and flips by structural compare — edits dirty, reverts clean', () => {
    const draft = mount()
    expect(draft.dirty()).toBe(false)

    draft.setName('Other')
    expect(draft.dirty()).toBe(true)
    draft.setName('Sunrise')
    expect(draft.dirty()).toBe(false)

    // A param-only edit dirties through specsVersion (the records mutate in place).
    draft.setSpecParam(draft.actions()[0], 'strength', '4')
    expect(draft.dirty()).toBe(true)
    draft.setSpecParam(draft.actions()[0], 'strength', null)
    expect(draft.dirty()).toBe(false)

    draft.addAction('siren')
    expect(draft.dirty()).toBe(true)
    draft.removeAction(1)
    expect(draft.dirty()).toBe(false)

    draft.changeTrigger('battery_level')
    expect(draft.dirty()).toBe(true)
  })
})

describe('createAutomationRuleDraft buildRule', () => {
  it('projects the wire shape and strips the per-dialog key', () => {
    const draft = mount()
    // The draft spec carries its stable instance key...
    expect(draft.actions()[0]).toHaveProperty('key')
    // ...the built rule never does.
    expect(draft.buildRule()).toEqual({
      id: 'rule-1',
      name: 'Sunrise',
      enabled: true,
      triggerType: 'time_of_day',
      minuteOfDay: 480,
      daysMask: 127,
      triggerParams: {},
      conditions: [],
      conditionMode: 'all',
      cooldownSeconds: 60,
      missedRunPolicy: 'catch_up',
      missedWindowMinutes: 30,
      actions: [{ type: 'torch', params: { enabled: 'true' } }],
    })
    expect(draft.buildRule().actions[0]).not.toHaveProperty('key')
  })

  it('hands back copies: mutating the built rule does not reach the draft', () => {
    const draft = mount()
    const built = draft.buildRule()
    built.actions[0].params['enabled'] = 'false'
    built.triggerParams['x'] = '1'
    expect(draft.actions()[0].params['enabled']).toBe('true')
    expect(draft.triggerParams()).toEqual({})
    expect(draft.dirty()).toBe(false)
  })
})

describe('createAutomationRuleDraft previews', () => {
  it('renders the when/only/then sentences from the live pieces', () => {
    const draft = mount()
    expect(draft.previewWhen()).toBe(`08:00 · ${t('automation.daysEveryDay')}`)
    expect(draft.previewOnly()).toBe(t('automation.previewAlways'))
    expect(draft.previewThen()).toBe(t('automation.summary.torchOn'))

    draft.removeAction(0)
    expect(draft.previewThen()).toBe(t('automation.editor.needAction'))
  })
})
