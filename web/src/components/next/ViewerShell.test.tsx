// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import { hashRouter } from '../../lib/router'
import { pipStageSlot, resetPipStoreForTests } from '../../lib/pipStore'
import { clearToasts, toastList } from './ui/toast'
import type { NextState } from './NextState'
import ViewerShell from './ViewerShell'

// The viewer shell (issue #40): the screen a read-only session gets instead
// of the operator console. One chrome row — three tabs, a quiet note of the
// role, the way out — and under it the picture on the monitoring deck or a
// read-only view. The views and the stream host are stubbed to markers (their
// own suites pin them): what is under test is the shell's own row, the routes
// it holds, and what it hands its children.

vi.mock('./views/MediaView', () => ({ default: () => <div data-view="media" /> }))
vi.mock('./views/DetectionView', () => ({ default: () => <div data-view="detection" /> }))
vi.mock('../MediaViewer', () => ({
  MediaViewerOverlay: (props: { canDelete: boolean }) => <div data-overlay="viewer" data-can-delete={String(props.canDelete)} />,
}))
vi.mock('./StreamPipHost', () => ({
  default: (props: { monitor?: boolean }) => <div data-testid="stream-host" data-monitor={props.monitor === true ? 'deck' : 'console'} />,
}))

function shellState(opts: { authRequired?: boolean; connectionLost?: boolean } = {}) {
  const [authRequired, setAuthRequired] = createSignal(opts.authRequired ?? true)
  const [connectionLost, setConnectionLost] = createSignal(opts.connectionLost ?? false)
  const [errorReport, setErrorReport] = createSignal<{ message: string } | null>(null)
  const handleLogout = vi.fn()
  const state = { authRequired, connectionLost, errorReport, handleLogout } as unknown as NextState
  return { state, setAuthRequired, setConnectionLost, setErrorReport, handleLogout }
}

const tabs = () => [...document.querySelectorAll<HTMLButtonElement>('.nx-monitor-tabs .nx-side-item')]
const tabLabels = () => tabs().map((tab) => tab.querySelector('.nx-side-item-label')?.textContent?.trim())
const activeTabs = () => tabs().filter((tab) => tab.classList.contains('nx-side-item-active'))
const host = () => document.querySelector('[data-testid="stream-host"]')!
const route = () => hashRouter().route()

beforeEach(() => {
  // The router and the PiP store are app-wide singletons: start every test on
  // the picture with no slot registered.
  resetPipStoreForTests()
  hashRouter().navigate({ name: 'live' })
})

afterEach(() => {
  cleanup()
  resetPipStoreForTests()
  clearToasts()
})

describe('ViewerShell — the chrome row', () => {
  it('is three tabs — Live, Media, Detection — each an icon with its text label', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(tabLabels()).toEqual(['Live', 'Media', 'Detection'])
    for (const tab of tabs()) {
      expect(tab.querySelector('svg'), tab.textContent ?? '').not.toBeNull()
    }
  })

  it('marks the route\'s tab, and only that one, as the current page', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(activeTabs().map((tab) => tab.textContent?.trim())).toEqual(['Live'])
    expect(tabs().map((tab) => tab.getAttribute('aria-current'))).toEqual(['page', null, null])

    fireEvent.click(tabs()[2])
    expect(route()).toEqual({ name: 'detection' })
    expect(activeTabs().map((tab) => tab.textContent?.trim())).toEqual(['Detection'])
    expect(tabs().map((tab) => tab.getAttribute('aria-current'))).toEqual([null, null, 'page'])
    expect(document.querySelector('[data-view="detection"]')).not.toBeNull()
  })

  it('holds nothing else: no operator navigation, no theme or UI switch', () => {
    const { state } = shellState({ authRequired: false })
    render(() => <ViewerShell state={state} />)
    // Every button the shell renders itself sits in the chrome row.
    const buttons = [...document.querySelectorAll('.nx-monitor > * button')]
    expect(buttons).toHaveLength(3)
    expect(buttons.every((button) => button.closest('.nx-monitor-tabs'))).toBe(true)
  })

  it('notes the role once, as a tag in the row — never the read-only warning band', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(document.querySelector('.nx-monitor-role')?.textContent?.trim()).toBe('Viewer Access')
    expect(document.body.textContent).not.toContain('Read-only session')
    expect(document.querySelector('.nx-banner-bar')).toBeNull()
  })

  it('names its navigation by the role', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(document.querySelector('.nx-monitor-tabs')?.getAttribute('aria-label')).toBe('Viewer Access')
  })
})

describe('ViewerShell — the way out and the warnings', () => {
  it('offers Logout only when a sign-in is required, and it is the state\'s own handler', () => {
    const { state, handleLogout } = shellState({ authRequired: true })
    render(() => <ViewerShell state={state} />)
    const logout = document.querySelector<HTMLButtonElement>('.nx-monitor-bar .nx-util-btn')!
    expect(logout.getAttribute('aria-label')).toBe('Logout')
    expect(logout.getAttribute('data-tooltip')).toBe('Logout')
    fireEvent.click(logout)
    expect(handleLogout).toHaveBeenCalledTimes(1)
  })

  it('has no way out when nobody had to sign in', () => {
    const { state } = shellState({ authRequired: false })
    render(() => <ViewerShell state={state} />)
    expect(document.querySelector('.nx-monitor-bar .nx-util-btn')).toBeNull()
  })

  it('raises the connection-lost banner only while the connection is lost', () => {
    const { state, setConnectionLost } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(document.querySelector('.nx-banner-bar')).toBeNull()
    setConnectionLost(true)
    const banner = document.querySelector('.nx-banner-bar')!
    expect(banner.getAttribute('role')).toBe('alert')
    expect(banner.classList.contains('nx-banner-bar-danger')).toBe(true)
    expect(banner.textContent).toContain('Connection lost')
    setConnectionLost(false)
    expect(document.querySelector('.nx-banner-bar')).toBeNull()
  })

  // An action that fails twice with the same words (issue #31) must answer
  // twice — the shell toasts the report, as the console does.
  it('toasts an action failure, the same failure twice', async () => {
    const { state, setErrorReport } = shellState()
    render(() => <ViewerShell state={state} />)
    const messages = () => toastList().map((toast) => toast.message)
    setErrorReport({ message: 'The device refused.' })
    await vi.waitFor(() => expect(messages()).toHaveLength(1))
    clearToasts()
    setErrorReport({ message: 'The device refused.' })
    await vi.waitFor(() => expect(messages()).toEqual(['The device refused.']))
  })
})

describe('ViewerShell — the routes it holds', () => {
  // A viewer holds no other screen: whatever hash brought them here folds
  // onto the nearest tab one hop after it arrives.
  it('folds the System settings onto the picture — no viewer key opens them', () => {
    const { state } = shellState()
    hashRouter().navigate({ name: 'system', tab: 'admin' })
    render(() => <ViewerShell state={state} />)
    expect(route()).toEqual({ name: 'live' })
    expect(window.location.hash).toBe('#/live')
  })

  it('lands an operator\'s old bookmark where it would for an operator', () => {
    const { state } = shellState()
    hashRouter().navigate({ name: 'gallery', mediaId: 'clip 7' })
    render(() => <ViewerShell state={state} />)
    expect(route()).toEqual({ name: 'media', mediaId: 'clip 7' })
    expect(window.location.hash).toBe('#/media/clip%207')
    expect(document.querySelector('[data-view="media"]')).not.toBeNull()
  })

  it('leaves its own tabs alone', () => {
    const { state } = shellState()
    hashRouter().navigate({ name: 'detection' })
    render(() => <ViewerShell state={state} />)
    expect(route()).toEqual({ name: 'detection' })
    expect(window.location.hash).toBe('#/detection')
  })

  it('follows the back button onto a tab', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(activeTabs().map((tab) => tab.textContent?.trim())).toEqual(['Live'])
    // History back/forward arrives as an external hash change.
    window.location.hash = '#/media'
    window.dispatchEvent(new HashChangeEvent('hashchange'))
    expect(activeTabs().map((tab) => tab.textContent?.trim())).toEqual(['Media'])
    expect(document.querySelector('[data-view="media"]')).not.toBeNull()
  })
})

describe('ViewerShell — what it hands its children', () => {
  it('mounts the player on the monitoring deck', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(host().getAttribute('data-monitor')).toBe('deck')
  })

  it('registers the live stage only while the picture is on screen', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    const slot = document.querySelector('.nx-stage-slot')
    expect(slot).not.toBeNull()
    expect(pipStageSlot()).toBe(slot)

    fireEvent.click(tabs()[1])
    expect(document.querySelector('.nx-stage-slot')).toBeNull()
    expect(pipStageSlot()).toBeNull()

    fireEvent.click(tabs()[0])
    expect(pipStageSlot()).toBe(document.querySelector('.nx-stage-slot'))
  })

  it('opens the clip viewer without a delete key', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(document.querySelector('[data-overlay="viewer"]')?.getAttribute('data-can-delete')).toBe('false')
  })
})

// ══ The shell, as written ══════════════════════════════════════════════
// jsdom lays nothing out, so the shell's geometry is pinned where it is
// written: styles/next/views/monitor.css (whose every rule is already held
// inside the next skin by StreamPreview.monitor).

describe('the shell, as written in monitor.css', () => {
  const css = readFileSync(resolve(process.cwd(), 'src/styles/next/views/monitor.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')

  it('is a full-height column, like the console', () => {
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor \{[^}]*flex-direction:\s*column/)
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor \{[^}]*height:\s*100%/)
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor \{[^}]*min-height:\s*0/)
  })

  it('keeps its chrome row whole — the picture yields, never the tabs', () => {
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor-bar \{[^}]*flex:\s*none/)
  })

  it('gives the stage the whole screen under the row, on a phone too', () => {
    const stage = /\[data-ui='next'\] \.nx-monitor \.nx-stage-slot,\s*\[data-ui='next'\] \.nx-monitor \.nx-stream-host \{([^}]*)\}/.exec(css)
    expect(stage, 'no stage rule for the shell in monitor.css').not.toBeNull()
    expect(stage![1]).toMatch(/flex:\s*1/)
    expect(stage![1]).toMatch(/min-height:\s*0/)
  })

  it('clears the viewport notch and keeps the page behind the picture still', () => {
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor-bar \{[^}]*padding-top:\s*max\(var\(--space-2xs\), env\(safe-area-inset-top\)\)/)
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor \{[^}]*overscroll-behavior:\s*none/)
  })

  it('keeps the tabs\' labels where the console narrows its sidebar to an icon rail', () => {
    // The tab vocabulary's base rules are global: in the console's rail range
    // layout.css hides .nx-side-item-label and pins each item to 40px. The
    // shell's tabs are its row's whole content, so they undo that — over the
    // console's own range, which is why the header is read from layout.css.
    const layout = readFileSync(resolve(process.cwd(), 'src/styles/next/layout.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')
    const range = '@media (max-width: 1023px) and (min-width: 768px)'
    const rail = layout.indexOf(range)
    expect(rail, 'layout.css no longer has its rail range').toBeGreaterThan(-1)
    const next = layout.indexOf('@media', rail + 1)
    const sidebar = layout.slice(rail, next === -1 ? undefined : next)
    expect(sidebar).toMatch(/\.nx-side-item-label[\s\S]*?\{\s*display:\s*none/)
    expect(sidebar).toMatch(/\.nx-side-item \{[^}]*width:\s*40px/)

    const start = css.indexOf(range)
    expect(start, `no rail range for the shell's tabs in monitor.css`).toBeGreaterThan(-1)
    const block = css.slice(start)
    // The range's rules, and nothing after it that would escape the range.
    expect(block.match(/@media/g)).toHaveLength(1)
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \.nx-side-item \{[^}]*width:\s*auto/)
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \.nx-side-item \{[^}]*justify-content:\s*flex-start/)
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \.nx-side-item-label \{[^}]*display:\s*block/)
  })
})
