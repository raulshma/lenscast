// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import LegacyShell from './LegacyShell'
import { endZoneEdit, resetMaskEditStoreForTests, startMotionEdit } from '../../lib/maskEditStore'
import { motionOverlayRequested, resetMotionOverlayStoreForTests, setMotionOverlay } from '../../lib/motionOverlayStore'
import { MOTION_LIVE_POLL_MS } from '../../hooks/useMotionLive'
import { getMotionLive } from '../../api/client'
import { en } from '../../i18n/en'
import { uiModeStore } from '../../lib/uiMode'
import type { useAppState } from '../../hooks/useAppState'

// The classic dashboard shell (issue #42). It is in maintenance, and says so
// under its navbar with the way to the default UI beside it. And its picture
// draws the motion overlay: the switch was always in its action bar, and
// nothing was ever behind it — only the console's host passed the picture
// slot. The settings side of the two-pane layout stands mocked out; nothing
// here is about it.

vi.mock('../SettingsPanel', () => ({ default: () => null }))
vi.mock('../AppSettingsPanel', () => ({ default: () => null }))
vi.mock('../ClientsCard', () => ({ default: () => null }))
vi.mock('../MultiCamCard', () => ({ default: () => null }))
vi.mock('../ShareCard', () => ({ default: () => null }))
vi.mock('../CameraControlsStrip', () => ({ default: () => null }))
vi.mock('../MediaViewer', () => ({ MediaViewerOverlay: () => null }))

vi.mock('../../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../../api/client')>()),
  getMotionLive: vi.fn(),
}))

// Pin the legacy direct-<img> MJPEG path (see StreamPreview.zoom.test.tsx),
// as the stream host's test does.
vi.mock('../../lib/mjpegReader', () => ({
  mjpegFetchSupported: () => false,
  streamMjpegFrames: vi.fn(),
}))

function fixtureState() {
  return {
    status: () => ({
      streaming: { isActive: true, webStreamingEnabled: true, webStreamingActive: true, rtspEnabled: false, rtspStreamingActive: false, clientCount: 1 },
      battery: { level: 80, isCharging: false },
      camera: 'Back',
      thermal: 'NORMAL',
    }),
    saving: () => false,
    authRequired: () => false,
    handleLogout: () => {},
    setShowGallery: () => {},
    showGallery: () => false,
    showShortcuts: () => false,
    setShowShortcuts: () => {},
    connectionLost: () => false,
    isViewer: () => false,
    error: () => null,
    lenses: () => [],
    settings: () => null,
    previewVisible: () => true,
    setPreviewVisible: () => {},
    streamNonce: () => 0,
    streamActionLoading: () => false,
    isRecording: () => false,
    captureMsg: () => '',
    liveAudioStatus: () => 'idle',
    recordingTimer: { formatElapsed: () => '00:00' },
    playerMode: () => 'mjpeg',
    setPlayerMode: () => {},
    choosePlayerMode: () => {},
    handleCapture: () => {},
    handleStartWebStream: () => {},
    handleStopWebStream: () => {},
    handleStartRtspStream: () => {},
    handleStopRtspStream: () => {},
    updateCamera: () => {},
    handleSelectLens: async () => undefined,
  } as unknown as ReturnType<typeof useAppState>
}

function mount() {
  const state = fixtureState()
  return render(() => <LegacyShell state={state} theme={() => 'dark'} toggleTheme={() => {}} />)
}

const notice = () => document.querySelector('.classic-deprecated-banner') as HTMLElement | null
const layer = () => document.querySelector('.nx-motion-layer')
/** The motion overlay's key: third of the action bar's left group, as the stream host's test reads it. */
const motionKey = () => document.querySelectorAll<HTMLButtonElement>('.preview-actions-left .action-btn')[2]

/** Three polls' worth of time: long enough that a poll that should have stopped would have spoken. */
const threePolls = () => new Promise((done) => setTimeout(done, MOTION_LIVE_POLL_MS * 3))

beforeEach(() => {
  resetMotionOverlayStoreForTests()
  resetMaskEditStoreForTests()
  vi.mocked(getMotionLive).mockReset()
  vi.mocked(getMotionLive).mockResolvedValue({ stale: true, detections: [] })
})

afterEach(() => {
  cleanup()
  resetMaskEditStoreForTests()
  resetMotionOverlayStoreForTests()
  uiModeStore().set('classic')
  localStorage.clear()
})

describe('LegacyShell — the deprecation notice (issue #42)', () => {
  it('stands directly under the navbar and says the dashboard is kept working only, and going away', () => {
    mount()

    expect(notice()).not.toBeNull()
    expect(notice()!.getAttribute('role')).toBe('note')
    expect(document.querySelector('#main-navbar')!.nextElementSibling).toBe(notice())
    expect(notice()!.textContent).toContain(en['classic.deprecated'])
  })

  it('holds one key — the way to the default UI — and it switches, and stays switched', () => {
    mount()

    fireEvent.click(screen.getByRole('button', { name: en['classic.switchDefault'] }))

    expect(uiModeStore().mode()).toBe('next')
    expect(localStorage.getItem('lenscast.ui')).toBe('next')
  })

  it('is a fact, not a dismissal: the notice has no key but the way out', () => {
    mount()

    const keys = notice()!.querySelectorAll('button')
    expect(keys).toHaveLength(1)
    expect(keys[0].textContent?.trim()).toBe(en['classic.switchDefault'])
  })
})

describe('LegacyShell — the motion overlay on the classic picture (issue #42)', () => {
  it('the switch draws the overlay over the picture and polls the detector, and takes both off again', async () => {
    mount()
    expect(layer()).toBeNull()
    expect(getMotionLive).not.toHaveBeenCalled()

    fireEvent.click(motionKey())

    await waitFor(() => expect(layer()).not.toBeNull())
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())
    // The preview container's own last layer, as on the console's stage.
    const box = document.querySelector('.preview-container') as HTMLElement
    expect(box.lastElementChild).toBe(layer())

    fireEvent.click(motionKey())

    await waitFor(() => expect(layer()).toBeNull())
    expect(motionOverlayRequested()).toBe(false)
    vi.mocked(getMotionLive).mockClear()
    await threePolls()
    expect(getMotionLive).not.toHaveBeenCalled()
  })

  it('the switch wears its on colour for exactly as long as the overlay is shown', () => {
    mount()
    const key = motionKey()
    expect(key.classList.contains('action-btn-cool')).toBe(false)
    expect(key.getAttribute('aria-pressed')).toBe('false')

    fireEvent.click(key)
    expect(key.classList.contains('action-btn-cool')).toBe(true)
    expect(key.getAttribute('aria-pressed')).toBe('true')

    fireEvent.click(key)
    expect(key.classList.contains('action-btn-cool')).toBe(false)
    expect(key.getAttribute('aria-pressed')).toBe('false')
  })

  it('finds the switch on where it was left before the shell mounted: the picture already wears the overlay', async () => {
    setMotionOverlay(true)

    mount()

    await waitFor(() => expect(layer()).not.toBeNull())
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())
    expect(motionKey().getAttribute('aria-pressed')).toBe('true')
    expect(motionKey().classList.contains('action-btn-cool')).toBe(true)
  })

  it('a motion-zone edit holds the overlay on without the switch, and gives it back when the edit ends', async () => {
    mount()
    expect(layer()).toBeNull()

    startMotionEdit()
    await waitFor(() => expect(layer()).not.toBeNull())
    await waitFor(() => expect(getMotionLive).toHaveBeenCalled())
    expect(motionKey().disabled).toBe(true)

    endZoneEdit()
    await waitFor(() => expect(layer()).toBeNull())
    expect(motionOverlayRequested()).toBe(false)
  })
})

// ══ The classic skin, as written ════════════════════════════════════════
// jsdom lays nothing out, so where the notice and the overlay sit, and what
// they look like, is pinned where it is written: App.css.

interface CssRule {
  selector: string
  body: string
}

/** Every rule of a stylesheet, with its comments stripped. */
function rules(css: string): CssRule[] {
  return [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)].map((match) => ({
    selector: match[1].trim(),
    body: match[2],
  }))
}

const CLASSIC = ":root:not([data-ui='next'])"
const CONSOLE = "[data-ui='next']"

describe('the classic skin, as written in App.css', () => {
  const read = (file: string) => readFileSync(resolve(process.cwd(), file), 'utf8')
  const classic = rules(read('src/App.css'))
  const rule = (selector: string): string => {
    const found = classic.find((candidate) => candidate.selector === selector)
    expect(found, `no rule for ${selector} in App.css`).toBeDefined()
    return found!.body
  }
  const zIndexOf = (body: string): number => Number(/z-index:\s*(\d+)/.exec(body)?.[1])

  it('every rule the console writes for the motion overlay has a classic twin, and not one more', () => {
    const owed = rules(read('src/styles/next/views/motion-overlay.css')).map(({ selector }) => selector.replace(CONSOLE, CLASSIC))
    const skinned = classic.map(({ selector }) => selector).filter((selector) => selector.includes('.nx-motion-'))

    expect([...skinned].sort()).toEqual([...owed].sort())
  })

  it('the layer takes the console’s place in the classic container: over the strip, under the focus ring, through no pointer', () => {
    const own = rule(`${CLASSIC} .nx-motion-layer`)
    expect(own).toMatch(/position:\s*absolute/)
    expect(own).toMatch(/pointer-events:\s*none/)
    expect(zIndexOf(own)).toBeGreaterThan(zIndexOf(rule('.cam-strip-host')))
    expect(zIndexOf(own)).toBeLessThan(zIndexOf(rule('.focus-indicator')))
  })

  it('the switch’s on colour is its own — the info blue, where the latched keys take amber — and holds under the pointer', () => {
    const cool = rule('.action-btn-cool')
    expect(cool).toMatch(/color:\s*var\(--lc-info\)/)
    expect(cool).toMatch(/background:\s*var\(--lc-info-bg\)/)
    expect(rule('.action-btn-toggled')).toMatch(/color:\s*var\(--lc-warning\)/)
    expect(rule('.action-btn-ghost')).toMatch(/background:\s*transparent/)

    expect(rule('.action-btn-cool:hover:not(:disabled)')).toMatch(/background:\s*rgba\(96, 165, 250/)
  })

  it('the notice is a row of the layout, not a fixed strip over the header', () => {
    const banner = rule('.classic-deprecated-banner')
    expect(banner).not.toMatch(/position:\s*fixed/)
    expect(banner).toMatch(/color:\s*var\(--lc-warning\)/)
  })
})
