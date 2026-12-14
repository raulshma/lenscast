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
// of the operator console. One chrome row — four tabs, a quiet note of the
// role, the way out — and under it the picture on the monitoring deck or a
// read-only view. The views and the stream host are stubbed to markers (their
// own suites pin them): what is under test is the shell's own row, the routes
// it holds, and what it hands its children.

vi.mock('./views/MediaView', () => ({ default: () => <div data-view="media" /> }))
vi.mock('./views/DetectionView', () => ({ default: () => <div data-view="detection" /> }))
vi.mock('./views/LogsView', () => ({ default: () => <div data-view="logs" /> }))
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
  it('is four tabs — Live, Media, Detection, Logs — each an icon with its text label', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(tabLabels()).toEqual(['Live', 'Media', 'Detection', 'Logs'])
    for (const tab of tabs()) {
      expect(tab.querySelector('svg'), tab.textContent ?? '').not.toBeNull()
    }
  })

  it('marks the route\'s tab, and only that one, as the current page', () => {
    const { state } = shellState()
    render(() => <ViewerShell state={state} />)
    expect(activeTabs().map((tab) => tab.textContent?.trim())).toEqual(['Live'])
    expect(tabs().map((tab) => tab.getAttribute('aria-current'))).toEqual(['page', null, null, null])

    fireEvent.click(tabs()[2])
    expect(route()).toEqual({ name: 'detection' })
    expect(activeTabs().map((tab) => tab.textContent?.trim())).toEqual(['Detection'])
    expect(tabs().map((tab) => tab.getAttribute('aria-current'))).toEqual([null, null, 'page', null])
    expect(document.querySelector('[data-view="detection"]')).not.toBeNull()

    fireEvent.click(tabs()[3])
    expect(route()).toEqual({ name: 'logs' })
    expect(activeTabs().map((tab) => tab.textContent?.trim())).toEqual(['Logs'])
    expect(document.querySelector('[data-view="logs"]')).not.toBeNull()
  })

  it('holds nothing else: no operator navigation, no theme or UI switch', () => {
    const { state } = shellState({ authRequired: false })
    render(() => <ViewerShell state={state} />)
    // Every button the shell renders itself sits in the chrome row.
    const buttons = [...document.querySelectorAll('.nx-monitor > * button')]
    expect(buttons).toHaveLength(4)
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
    fireEvent.click(document.querySelector<HTMLButtonElement>('.nx-monitor-bar .nx-util-btn')!)
    expect(handleLogout).toHaveBeenCalledTimes(1)
  })

  // The console's utility keys are icons under a hover bubble; a viewer's
  // screen is used on touch, where no bubble shows (issue #40).
  it('labels the way out — the icon with its text, and named by that text', () => {
    const { state } = shellState({ authRequired: true })
    render(() => <ViewerShell state={state} />)
    const logout = document.querySelector<HTMLButtonElement>('.nx-monitor-bar .nx-util-btn')!
    expect(logout.querySelector('svg')).not.toBeNull()
    expect(logout.textContent?.trim()).toBe('Logout')
    // Nothing repeats the visible text back as a name or a bubble.
    expect(logout.hasAttribute('aria-label')).toBe(false)
    expect(logout.hasAttribute('data-tooltip')).toBe(false)
    expect(logout.hasAttribute('title')).toBe(false)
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
  // The tab and utility vocabularies' base rules are global, so what the
  // console's own stylesheet does to them reaches the shell's row too.
  const layout = readFileSync(resolve(process.cwd(), 'src/styles/next/layout.css'), 'utf8').replace(/\/\*[\s\S]*?\*\//g, '')
  /** One media range's own block: its rules, and nothing after it. */
  const range = (source: string, header: string) => {
    const start = source.indexOf(header)
    expect(start, `${header} is gone from the stylesheet`).toBeGreaterThan(-1)
    // To the brace that closes the range itself, not to the next at-rule:
    // a top-level rule after the block is outside it.
    let depth = 0
    for (let i = source.indexOf('{', start); i > -1 && i < source.length; i++) {
      if (source[i] === '{') depth++
      else if (source[i] === '}' && --depth === 0) return source.slice(start, i + 1)
    }
    return source.slice(start)
  }

  it('is a full-height column, like the console', () => {
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor \{[^}]*flex-direction:\s*column/)
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor \{[^}]*height:\s*100%/)
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor \{[^}]*min-height:\s*0/)
  })

  it('keeps its chrome row whole — the picture yields, never the tabs', () => {
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor-bar \{[^}]*flex:\s*none/)
  })

  it('drops the deck keys\' tooltips below them, clear of the clipped top edge (issue #40)', () => {
    // The keys lead the section and .preview-section clips overflow, so the
    // shared bubble (above its key) would be cut at the tab bar. The deck's
    // bubbles open below the key instead, with tooltip.css's below-edge
    // hidden/shown transforms in both the centred and edge-anchored forms.
    expect(css).toMatch(/\.preview-section-monitor \[data-tooltip\]::after \{[^}]*bottom:\s*auto/)
    expect(css).toMatch(/\.preview-section-monitor \[data-tooltip\]::after \{[^}]*top:\s*calc\(100% \+ 8px\)/)
    expect(css).toMatch(/\.preview-section-monitor \[data-tooltip\]::after \{[^}]*transform:\s*translateX\(-50%\) translateY\(-4px\)/)
    expect(css).toMatch(/\[data-tooltip-edge='left'\]::after,\s*\[data-ui='next'\] \.preview-section-monitor \[data-tooltip-edge='right'\]::after \{[^}]*transform:\s*translateY\(-4px\)/)
    expect(css).toMatch(/\.preview-section-monitor \[data-tooltip\]:focus-visible::after \{[^}]*transform:\s*translateX\(-50%\) translateY\(0\)/)
    expect(css).toMatch(/\.preview-section-monitor \[data-tooltip\]:hover:not\(:active\)::after \{[^}]*transform:\s*translateX\(-50%\) translateY\(0\)/)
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
    // In the console's rail range layout.css hides .nx-side-item-label and
    // pins each item to 40px. The shell's tabs are its row's whole content,
    // so they undo that — over the console's own range.
    const rail = '@media (max-width: 1023px) and (min-width: 768px)'
    const sidebar = range(layout, rail)
    expect(sidebar).toMatch(/\.nx-side-item-label[\s\S]*?\{\s*display:\s*none/)
    expect(sidebar).toMatch(/\.nx-side-item \{[^}]*width:\s*40px/)

    const block = range(css, rail)
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \.nx-side-item \{[^}]*width:\s*auto/)
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \.nx-side-item \{[^}]*justify-content:\s*flex-start/)
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \.nx-side-item-label \{[^}]*display:\s*block/)
  })

  it('names the way out: the console\'s square utility key, widened for its label', () => {
    expect(layout).toMatch(/\.nx-util-btn \{[^}]*width:\s*32px/)
    const out = /\[data-ui='next'\] \.nx-monitor-bar \.nx-util-btn \{([^}]*)\}/.exec(css)
    expect(out, 'no rule for the shell\'s way out in monitor.css').not.toBeNull()
    expect(out![1]).toMatch(/width:\s*auto/)
    expect(out![1]).toMatch(/font-family:\s*var\(--font-body\)/)
  })

  it('lets the row break rather than squeeze the tabs', () => {
    // A line breaks on its items' natural widths — so the tabs grow from
    // theirs, never from zero — and the way out holds the end of whichever
    // line it lands on.
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor-bar \{[^}]*flex-wrap:\s*wrap/)
    expect(css).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \{[^}]*flex:\s*1 1 auto/)
    const out = /\[data-ui='next'\] \.nx-monitor-bar \.nx-util-btn \{([^}]*)\}/.exec(css)
    expect(out![1]).toMatch(/margin-inline-start:\s*auto/)
  })

  it('keeps every tab as wide as its label where the console splits a row evenly', () => {
    // In the console's tab-bar range (≤767px) layout.css gives the tabs an
    // equal share of the row each; beside the way out a share can be
    // narrower than a label ("Detection" beside "Logout").
    const bar = '@media (max-width: 767px)'
    expect(range(layout, bar)).toMatch(/\.nx-side-item \{[^}]*flex:\s*1\b/)
    const block = range(css, bar)
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-tabs \.nx-side-item \{[^}]*min-width:\s*max-content/)
    // The way out's label takes the size of the labels beside it.
    expect(block).toMatch(/\[data-ui='next'\] \.nx-monitor-bar \.nx-util-btn \{[^}]*font-size:\s*var\(--text-2xs\)/)
  })
})
