// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { createSignal, type Setter } from 'solid-js'
import type { AutomationStateDto, AutomationUpdateRequestDto } from '../types'
import { createAutomationRules, type AutomationRules, type AutomationRulesDeps } from './useAutomationRules'
import { newAutomationRule } from '../lib/automation'
import fixture from '../../contract/automation.json'

/**
 * The shared automation-rules behavior (the useGalleryPager factory
 * pattern) against injected API seams: the 60s poll is visibility-gated,
 * every mutation PUTs the whole document and adopts the response, the
 * delete/test verbs are arm+confirm pairs against a snapshot, and the
 * next panel's readOnly barrier (persist/editor-save/restore refuse, a
 * flip to viewer clears the armed dialogs and closes the editor) now
 * covers both skins.
 */

const cloneState = (): AutomationStateDto => JSON.parse(JSON.stringify(fixture)) as AutomationStateDto

function makeApi() {
  let server = cloneState()
  const getAutomation = vi.fn(async () => JSON.parse(JSON.stringify(server)) as AutomationStateDto)
  const putAutomation = vi.fn(async (body: AutomationUpdateRequestDto) => {
    server = { ...server, enabled: body.enabled, rules: JSON.parse(JSON.stringify(body.rules)) }
    return JSON.parse(JSON.stringify(server)) as AutomationStateDto
  })
  const testAutomation = vi.fn(async (_ruleId: string) => ({ success: true }))
  const restoreAutomationTest = vi.fn(async () => ({ success: true }))
  const deps: Pick<AutomationRulesDeps, 'getAutomation' | 'putAutomation' | 'testAutomation' | 'restoreAutomationTest'> =
    { getAutomation, putAutomation, testAutomation, restoreAutomationTest }
  return { deps, getAutomation, putAutomation, testAutomation, restoreAutomationTest, server: () => server }
}

function mountRules(overrides: Partial<AutomationRulesDeps> = {}, initialReadOnly = false) {
  let rules!: AutomationRules
  let setReadOnly!: Setter<boolean>
  const view = render(() => {
    const [readOnlySig, setReadOnlySig] = createSignal(initialReadOnly)
    setReadOnly = setReadOnlySig
    rules = createAutomationRules({ readOnly: readOnlySig, ...overrides })
    return <div data-testid="rules" />
  })
  return { rules: () => rules, setReadOnly: (v: boolean) => setReadOnly(v), view }
}

let hiddenShadowed = false
function setHidden(value: boolean) {
  hiddenShadowed = true
  Object.defineProperty(document, 'hidden', { configurable: true, get: () => value })
}

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.useRealTimers()
  if (hiddenShadowed) delete (document as unknown as Record<string, unknown>).hidden
  hiddenShadowed = false
})

describe('createAutomationRules fetch and poll', () => {
  it('fetches on mount and adopts the document', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()?.rules).toHaveLength(2))
    expect(api.getAutomation).toHaveBeenCalledTimes(1)
    expect(rules().state()?.enabled).toBe(true)
    expect(rules().limits().maxRules).toBe(16)
    expect(rules().atRuleCap()).toBe(false)
  })

  it('polls on the interval but skips ticks while the tab is hidden', async () => {
    vi.useFakeTimers()
    const api = makeApi()
    const { rules } = mountRules({ ...api.deps, pollMs: 1000 })
    await vi.advanceTimersByTimeAsync(0)
    expect(rules().state()?.rules).toHaveLength(2)
    const callsWhenShown = api.getAutomation.mock.calls.length
    expect(callsWhenShown).toBeGreaterThanOrEqual(1)

    await vi.advanceTimersByTimeAsync(1000)
    expect(api.getAutomation.mock.calls.length).toBeGreaterThan(callsWhenShown)

    setHidden(true)
    const callsWhenHidden = api.getAutomation.mock.calls.length
    await vi.advanceTimersByTimeAsync(3000)
    expect(api.getAutomation.mock.calls.length).toBe(callsWhenHidden)

    setHidden(false)
    await vi.advanceTimersByTimeAsync(1000)
    expect(api.getAutomation.mock.calls.length).toBeGreaterThan(callsWhenHidden)
  })

  it('a failed silent poll keeps the stale rules and sets no load error', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()?.rules).toHaveLength(2))
    api.getAutomation.mockRejectedValueOnce(new Error('device gone'))
    await rules().reload(true)
    expect(rules().state()?.rules).toHaveLength(2)
    expect(rules().loadError()).toBe('')
  })
})

describe('createAutomationRules CRUD wiring', () => {
  it('toggleMaster and setRuleEnabled PUT the whole document', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    rules().toggleMaster()
    await vi.waitFor(() => expect(api.putAutomation).toHaveBeenCalledTimes(1))
    expect(api.putAutomation.mock.calls[0][0].enabled).toBe(false)
    expect(rules().state()?.enabled).toBe(false)
    expect(rules().saving()).toBe(false)

    const first = rules().state()!.rules[0]
    rules().setRuleEnabled(first, false)
    await vi.waitFor(() => expect(api.putAutomation).toHaveBeenCalledTimes(2))
    expect(api.putAutomation.mock.calls[1][0].rules[0].enabled).toBe(false)
    expect(api.putAutomation.mock.calls[1][0].rules[1].enabled).toBe(true)
  })

  it('duplicateRule inserts an enabled copy right after the source', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    rules().duplicateRule(rules().state()!.rules[0])
    await vi.waitFor(() => expect(api.putAutomation).toHaveBeenCalledTimes(1))
    const sent = api.putAutomation.mock.calls[0][0].rules
    expect(sent).toHaveLength(3)
    expect(sent[1].name).toBe('Copy of Weekday sunrise')
    expect(sent[1].enabled).toBe(true)
    expect(sent[1].lastFiredAt).toBeNull()
  })

  it('editRule clones the draft actions; handleEditorSave updates in place and closes on success', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    const source = rules().state()!.rules[0]
    rules().editRule(source)
    expect(rules().isNewRule()).toBe(false)
    const draft = rules().editing()!
    expect(draft.id).toBe(source.id)
    draft.actions[0].params = { ...draft.actions[0].params, mutated: 'yes' }
    // The stored rule is untouched by draft edits (the clone is the seam).
    expect(rules().state()!.rules[0].actions[0].params).not.toHaveProperty('mutated')

    draft.actions[0].params = { ...source.actions[0].params }
    draft.name = 'Renamed sunrise'
    expect(await rules().handleEditorSave(draft)).toBe(true)
    expect(api.putAutomation.mock.calls[0][0].rules[0].name).toBe('Renamed sunrise')
    expect(rules().editing()).toBeNull()
  })

  it('handleEditorSave appends a blank-id draft, and a failed PUT keeps the editor open', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    rules().addRule()
    expect(rules().isNewRule()).toBe(true)
    const draft = { ...newAutomationRule(), name: 'Fresh rule' }
    expect(await rules().handleEditorSave(draft)).toBe(true)
    expect(api.putAutomation.mock.calls[0][0].rules.map((r) => r.name)).toContain('Fresh rule')
    expect(rules().editing()).toBeNull()

    api.putAutomation.mockRejectedValueOnce(new Error('boom'))
    rules().editRule(rules().state()!.rules[0])
    expect(await rules().handleEditorSave(rules().editing()!)).toBe(false)
    // Failed save: editor stays open with the draft, error surfaced.
    expect(rules().editing()).not.toBeNull()
    expect(rules().saveError()).toBe('boom')
  })
})

describe('createAutomationRules arm + confirm verbs', () => {
  it('removeRule only arms; confirmRemoveRule PUTs the filtered list', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    const target = rules().state()!.rules[0]
    rules().removeRule(target)
    expect(rules().pendingRemove()?.id).toBe(target.id)
    expect(api.putAutomation).not.toHaveBeenCalled()

    expect(await rules().confirmRemoveRule()).toBe(true)
    expect(api.putAutomation.mock.calls[0][0].rules.map((r) => r.name)).toEqual(['Night motion deterrent'])
    expect(rules().pendingRemove()).toBeNull()
  })

  it('runTest only arms; confirmRunTest fires the snapshot rule and reloads', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())
    const getsBefore = api.getAutomation.mock.calls.length

    const target = rules().state()!.rules[1]
    rules().runTest(target)
    expect(rules().pendingTest()?.id).toBe(target.id)
    expect(api.testAutomation).not.toHaveBeenCalled()

    expect(await rules().confirmRunTest()).toBe(true)
    expect(api.testAutomation).toHaveBeenCalledWith(target.id)
    expect(api.getAutomation.mock.calls.length).toBeGreaterThan(getsBefore)
    expect(rules().pendingTest()).toBeNull()
    expect(rules().testing()).toBe(false)
  })

  it('restoreTest winds back through the restore route and reloads', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())
    const getsBefore = api.getAutomation.mock.calls.length

    expect(await rules().restoreTest()).toBe(true)
    expect(api.restoreAutomationTest).toHaveBeenCalledTimes(1)
    expect(api.getAutomation.mock.calls.length).toBeGreaterThan(getsBefore)
    expect(rules().testing()).toBe(false)
  })

  it('while a test is in flight, confirmRunTest and restoreTest refuse without touching state', async () => {
    const api = makeApi()
    let releaseTest!: (value: { success: boolean }) => void
    const held = new Promise<{ success: boolean }>((resolve) => {
      releaseTest = resolve
    })
    api.testAutomation.mockImplementationOnce(() => held)
    const { rules } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    const target = rules().state()!.rules[1]
    rules().runTest(target)
    const inFlight = rules().confirmRunTest()
    // The latch goes up synchronously and the armed dialog clears at once.
    expect(rules().testing()).toBe(true)
    expect(rules().pendingTest()).toBeNull()
    expect(api.testAutomation).toHaveBeenCalledTimes(1)

    // Re-arm via the exposed setter (runTest itself refuses while testing):
    // a refused confirm must leave pendingTest and the latch exactly as-is,
    // and a refused restore must not reach its route or drop the latch.
    rules().setPendingTest(target)
    expect(await rules().confirmRunTest()).toBe(false)
    expect(rules().pendingTest()?.id).toBe(target.id)
    expect(await rules().restoreTest()).toBe(false)
    expect(api.testAutomation).toHaveBeenCalledTimes(1)
    expect(api.restoreAutomationTest).not.toHaveBeenCalled()
    expect(rules().testing()).toBe(true)

    releaseTest({ success: true })
    expect(await inFlight).toBe(true)
    expect(rules().testing()).toBe(false)
  })
})

describe('createAutomationRules readOnly barrier (next-panel semantics, both skins)', () => {
  it('refuses persist, editor save and restoreTest while read-only', async () => {
    const api = makeApi()
    const { rules } = mountRules(api.deps, true)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    const current = rules().state()!
    expect(await rules().persist(!current.enabled, current.rules)).toBe(false)
    rules().toggleMaster()
    rules().editRule(current.rules[0])
    // The editor never even opens for a viewer.
    expect(rules().editing()).toBeNull()
    expect(await rules().handleEditorSave(current.rules[0])).toBe(false)
    expect(await rules().restoreTest()).toBe(false)
    rules().removeRule(current.rules[0])
    rules().runTest(current.rules[0])
    expect(rules().pendingRemove()).toBeNull()
    expect(rules().pendingTest()).toBeNull()
    expect(api.putAutomation).not.toHaveBeenCalled()
    expect(api.restoreAutomationTest).not.toHaveBeenCalled()
  })

  it('a flip to read-only clears armed dialogs and closes the editor', async () => {
    const api = makeApi()
    const { rules, setReadOnly } = mountRules(api.deps)
    await vi.waitFor(() => expect(rules().state()).not.toBeNull())

    rules().editRule(rules().state()!.rules[0])
    rules().removeRule(rules().state()!.rules[0])
    rules().runTest(rules().state()!.rules[1])
    expect(rules().editing()).not.toBeNull()
    expect(rules().pendingRemove()).not.toBeNull()
    expect(rules().pendingTest()).not.toBeNull()

    setReadOnly(true)
    await vi.waitFor(() => expect(rules().editing()).toBeNull())
    expect(rules().pendingRemove()).toBeNull()
    expect(rules().pendingTest()).toBeNull()
    // And the armed confirms can no longer fire.
    expect(await rules().confirmRemoveRule()).toBe(false)
    expect(await rules().confirmRunTest()).toBe(false)
    expect(api.putAutomation).not.toHaveBeenCalled()
    expect(api.testAutomation).not.toHaveBeenCalled()
  })
})
