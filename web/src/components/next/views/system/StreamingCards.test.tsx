// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { WebStreamCard, HttpsCard, RtspCard } from './StreamingCards'
import type { AllSettings } from '../../../../types'

afterEach(() => cleanup())

function makeSettings(overrides: Partial<AllSettings['streaming']> = {}): AllSettings {
  return {
    camera: {} as AllSettings['camera'],
    streaming: {
      webStreamingEnabled: true,
      rtspEnabled: false,
      rtspResolution: '720p',
      ...overrides,
    } as AllSettings['streaming'],
  }
}

describe('StreamingCards aspect ratio / resolution controls', () => {
  it('warns about upscaling at high resolutions', () => {
    render(() => (
      <WebStreamCard
        settings={() => makeSettings({ rtspResolution: '2160p' })}
        updateStreamingAndSave={vi.fn()}
        updateStreamingDebounced={vi.fn()}
        setRecordingConfigAudio={vi.fn()}
      />
    ))
    expect(screen.getByText(/may upscale a smaller camera input/)).toBeTruthy()
  })

  it('exposes the 4:3 / 16:9 stream resolution selector in WebStreamCard even when RTSP is disabled', () => {
    const updateStreamingAndSave = vi.fn()
    const settings = () => makeSettings({ rtspEnabled: false, webStreamingEnabled: true, rtspResolution: '720p' })

    render(() => (
      <>
        <WebStreamCard
          settings={settings}
          updateStreamingAndSave={updateStreamingAndSave}
          updateStreamingDebounced={vi.fn()}
          setRecordingConfigAudio={vi.fn()}
        />
        <RtspCard
          settings={settings}
          updateStreamingAndSave={updateStreamingAndSave}
          updateStreamingDebounced={vi.fn()}
          setRecordingConfigAudio={vi.fn()}
        />
      </>
    ))

    const select = screen.getByLabelText('Stream Resolution & Aspect Ratio') as HTMLSelectElement
    expect(select.disabled).toBe(false)
    expect(select.value).toBe('720p')
    expect([...select.options].map((o) => o.value)).toEqual(['480p', '720p', '720p43', '1080p', '1080p43', '1440p', '2160p'])

    fireEvent.change(select, { target: { value: '720p43' } })
    expect(updateStreamingAndSave).toHaveBeenCalledWith({ rtspResolution: '720p43' })
  })

  it('keeps the stream resolution selector editable when Web Stream is disabled and does not duplicate it in RtspCard', () => {
    const settings = () => makeSettings({ rtspEnabled: true, webStreamingEnabled: false, rtspResolution: '1080p43' })

    render(() => (
      <>
        <WebStreamCard
          settings={settings}
          updateStreamingAndSave={vi.fn()}
          updateStreamingDebounced={vi.fn()}
          setRecordingConfigAudio={vi.fn()}
        />
        <RtspCard
          settings={settings}
          updateStreamingAndSave={vi.fn()}
          updateStreamingDebounced={vi.fn()}
          setRecordingConfigAudio={vi.fn()}
        />
      </>
    ))

    const selects = screen.getAllByLabelText('Stream Resolution & Aspect Ratio') as HTMLSelectElement[]
    expect(selects).toHaveLength(1)
    expect(selects[0].disabled).toBe(false)
    expect(selects[0].value).toBe('1080p43')
    expect(screen.queryByLabelText('Resolution')).toBeNull()
  })
})

describe('bind address selectors (issue #44)', () => {
  const cardProps = (
    settings: () => AllSettings,
    save: (patch: Partial<AllSettings['streaming']>) => void,
  ) => ({
    settings,
    updateStreamingAndSave: save,
    updateStreamingDebounced: vi.fn(),
    setRecordingConfigAudio: vi.fn(),
  })

  it('the HTTPS card bind selector saves presets and seeds custom with loopback', () => {
    const save = vi.fn()
    render(() => <HttpsCard {...cardProps(() => makeSettings({ bindAddress: 'all' }), save)} />)

    const select = screen.getByLabelText('Bind Address') as HTMLSelectElement
    expect(select.value).toBe('all')
    expect(screen.queryByLabelText('Custom IP Address')).toBeNull()

    fireEvent.change(select, { target: { value: 'loopback' } })
    expect(save).toHaveBeenCalledWith({ bindAddress: 'loopback' })

    fireEvent.change(select, { target: { value: 'custom' } })
    expect(save).toHaveBeenCalledWith({ bindAddress: '127.0.0.1' })
  })

  it('a custom draft commits on blur only when it parses as an IP literal', () => {
    const save = vi.fn()
    render(() => <HttpsCard {...cardProps(() => makeSettings({ bindAddress: '100.64.0.5' }), save)} />)

    const input = screen.getByLabelText('Custom IP Address') as HTMLInputElement
    expect(input.value).toBe('100.64.0.5')

    fireEvent.input(input, { target: { value: '999.1.1.1' } })
    fireEvent.blur(input)
    expect(save).not.toHaveBeenCalled()

    fireEvent.input(input, { target: { value: '100.64.0.9' } })
    fireEvent.blur(input)
    expect(save).toHaveBeenCalledWith({ bindAddress: '100.64.0.9' })
  })

  it('the RTSP card bind selector saves to the rtspBindAddress key only', () => {
    const save = vi.fn()
    render(() => <RtspCard {...cardProps(() => makeSettings({ rtspEnabled: true, rtspBindAddress: 'loopback' }), save)} />)

    const select = screen.getByLabelText('RTSP Bind Address') as HTMLSelectElement
    expect(select.value).toBe('loopback')

    fireEvent.change(select, { target: { value: 'all' } })
    expect(save).toHaveBeenCalledWith({ rtspBindAddress: 'all' })
  })
})

describe('Next UI preview container sizing CSS', () => {
  it('overrides base.css img/video height: auto so .preview-img letterboxes inside .preview-container', () => {
    const liveCss = readFileSync(resolve(process.cwd(), 'src/styles/next/views/live.css'), 'utf8')
    expect(liveCss).toMatch(/\[data-ui='next'\]\s+\.preview-container\s+\.preview-img\s*\{[^}]*width:\s*100%;[^}]*height:\s*100%;[^}]*object-fit:\s*contain;/s)
    expect(liveCss).toMatch(/\[data-ui='next'\]\s+\.preview-container:not\(\.preview-container-fullscreen\)\s*\{[^}]*min-height:/s)
  })
})
