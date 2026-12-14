// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import settingsFixture from '../../../../contract/settings.json'
import { en } from '../../../i18n/en'
import { hashRouter } from '../../../lib/router'
import type { AllSettings } from '../../../types'
import type { MlGate } from '../../../lib/motionSuggestion'
import type { NextState } from '../NextState'
import LogsView from './LogsView'
import InspectorSectionContent from './live/InspectorSectionContent'

// The Logs view: one page, three tabs over three records. The panels are
// stood in for by marked elements (their own suites pin them); what is
// under test is the tablist, the route it rides, who may see the audit
// tab, and the gate the suppressed record is read against. The Live
// inspector's deep-links into Logs ride along at the end as the second
// consumer of the same routes.

vi.mock('./detection/EventLog', () => ({
  default: (props: { readOnly?: () => boolean }) => (
    <div data-testid="event-log" data-readonly={String(props.readOnly?.() ?? false)} />
  ),
}))
vi.mock('./system/cards/AuditPanel', () => ({ default: () => <div data-testid="audit-panel" /> }))
vi.mock('./detection/SuppressedPanel', () => ({
  default: (props: { gate: () => MlGate }) => (
    <div
      data-testid="suppressed-panel"
      data-floor={props.gate().minScorePercent}
      data-person={String(props.gate().classes.person)}
      data-pets={String(props.gate().classes.pets)}
    />
  ),
}))

function fixtureState(opts: { viewer?: boolean } = {}) {
  const [settings] = createSignal<AllSettings | null>({
    ...settingsFixture,
    streaming: {
      ...settingsFixture.streaming,
      mlMinScorePercent: 55,
      mlIncludePerson: false,
    },
  } as unknown as AllSettings)
  const state = {
    settings,
    isViewer: () => opts.viewer ?? false,
  } as unknown as NextState
  return { state }
}

const tabButtons = () => screen.getAllByRole('tab') as HTMLButtonElement[]
const tabLabels = () => tabButtons().map((tab) => tab.textContent?.trim())
/** The wrapper div each stood-in panel sits in — visibility is its `hidden`. */
const wrapperOf = (testid: string) => screen.getByTestId(testid).parentElement!
const route = () => hashRouter().route()

beforeEach(() => {
  // The router is an app-wide singleton: start every test off Logs.
  hashRouter().navigate({ name: 'live' })
})

afterEach(() => {
  cleanup()
})

describe('LogsView — the tabs', () => {
  it('lands on Detection Events with all three tabs, the others mounted but hidden', () => {
    const { state } = fixtureState()
    hashRouter().navigate({ name: 'logs' })
    render(() => <LogsView state={state} />)

    expect(tabLabels()).toEqual([en['events.title'], en['audit.title'], en['security.diag.title']])
    expect(tabButtons().map((tab) => tab.getAttribute('aria-selected'))).toEqual(['true', 'false', 'false'])
    expect(wrapperOf('event-log').hidden).toBe(false)
    expect(wrapperOf('audit-panel').hidden).toBe(true)
    expect(wrapperOf('suppressed-panel').hidden).toBe(true)
  })

  it('switches by route, keeping the other tabs mounted', () => {
    const { state } = fixtureState()
    hashRouter().navigate({ name: 'logs' })
    render(() => <LogsView state={state} />)

    fireEvent.click(tabButtons()[1])
    expect(route()).toEqual({ name: 'logs', tab: 'audit' })
    expect(window.location.hash).toBe('#/logs/audit')
    expect(wrapperOf('audit-panel').hidden).toBe(false)
    // Crossed over and back: the journal is still mounted, merely hidden.
    expect(wrapperOf('event-log').hidden).toBe(true)

    fireEvent.click(tabButtons()[2])
    expect(route()).toEqual({ name: 'logs', tab: 'suppressed' })
    expect(wrapperOf('suppressed-panel').hidden).toBe(false)
    expect(wrapperOf('audit-panel').hidden).toBe(true)
  })

  it('moves between chapters with the arrow keys, focus following the choice', async () => {
    const { state } = fixtureState()
    hashRouter().navigate({ name: 'logs' })
    render(() => <LogsView state={state} />)

    const tablist = screen.getByRole('tablist')
    // One Tab stop on the chapter bar: the active tab is the stop.
    expect(tabButtons().map((tab) => tab.tabIndex)).toEqual([0, -1, -1])

    fireEvent.keyDown(tablist, { key: 'ArrowRight' })
    expect(route()).toEqual({ name: 'logs', tab: 'audit' })
    await new Promise((resolve) => setTimeout(resolve, 10))
    expect(document.activeElement?.id).toBe('nx-logstab-audit')

    fireEvent.keyDown(tablist, { key: 'End' })
    expect(route()).toEqual({ name: 'logs', tab: 'suppressed' })
    fireEvent.keyDown(tablist, { key: 'ArrowRight' })
    expect(route()).toEqual({ name: 'logs', tab: 'events' })
    fireEvent.keyDown(tablist, { key: 'ArrowLeft' })
    expect(route()).toEqual({ name: 'logs', tab: 'suppressed' })
  })

  it('honours a deep link to the audit tab', () => {
    const { state } = fixtureState()
    hashRouter().navigate({ name: 'logs', tab: 'audit' })
    render(() => <LogsView state={state} />)

    expect(tabButtons().map((tab) => tab.getAttribute('aria-selected'))).toEqual(['false', 'true', 'false'])
    expect(wrapperOf('audit-panel').hidden).toBe(false)
  })

  it('hands the suppressed record the gate from the saved settings', () => {
    const { state } = fixtureState()
    hashRouter().navigate({ name: 'logs', tab: 'suppressed' })
    render(() => <LogsView state={state} />)

    const panel = screen.getByTestId('suppressed-panel')
    expect(panel.getAttribute('data-floor')).toBe('55')
    expect(panel.getAttribute('data-person')).toBe('false')
    expect(panel.getAttribute('data-pets')).toBe(String(settingsFixture.streaming.mlIncludePets))
  })
})

describe('LogsView — a viewer', () => {
  it('shows no audit tab, and folds an audit deep link onto Detection Events', () => {
    const { state } = fixtureState({ viewer: true })
    hashRouter().navigate({ name: 'logs', tab: 'audit' })
    render(() => <LogsView state={state} />)

    expect(tabLabels()).toEqual([en['events.title'], en['security.diag.title']])
    expect(screen.queryByTestId('audit-panel')).toBeNull()
    expect(window.location.hash).toBe('#/logs')
    expect(tabButtons().map((tab) => tab.getAttribute('aria-selected'))).toEqual(['true', 'false'])
    // The journal still reads its verdict off the view.
    expect(screen.getByTestId('event-log').getAttribute('data-readonly')).toBe('true')
  })
})

describe('LogsView — the Live inspector deep-links', () => {
  const state = { isViewer: () => false } as unknown as NextState

  it('the audit section opens the audit tab instead of mounting a second trail', () => {
    render(() => (
      <InspectorSectionContent kind="builtin" sectionId="audit" items={[]} readOnly={false} state={state} />
    ))
    expect(document.querySelector('.nx-panel-title')?.textContent).toBe(en['audit.title'])
    fireEvent.click(screen.getByRole('button', { name: en['logs.openInLogs'] }))
    expect(route()).toEqual({ name: 'logs', tab: 'audit' })
    expect(window.location.hash).toBe('#/logs/audit')
  })

  it('the event-log section opens the events tab', () => {
    render(() => (
      <InspectorSectionContent kind="builtin" sectionId="event-log" items={[]} readOnly={false} state={state} />
    ))
    expect(document.querySelector('.nx-panel-title')?.textContent).toBe(en['events.title'])
    fireEvent.click(screen.getByRole('button', { name: en['logs.openInLogs'] }))
    expect(window.location.hash).toBe('#/logs')
    // The inspector mounts no journal of its own — the deep link is all.
    expect(screen.queryByTestId('event-log')).toBeNull()
  })
})
