// @vitest-environment jsdom
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import InspectorPanelFrame from '../../ui/InspectorPanelFrame'
import { defaultInspectorLayout } from '../../../../lib/inspectorLayout'
import { VideoCard, WebStreamCard, HttpsCard, RtspCard } from './StreamingCards'
import { createSignal } from 'solid-js'
import type { AllSettings, DeviceStatus } from '../../../../types'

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
      <VideoCard
        settings={() => makeSettings({ rtspResolution: '2160p' })}
        updateStreamingAndSave={vi.fn()}
        updateStreamingDebounced={vi.fn()}
        setRecordingConfigAudio={vi.fn()}
      />
    ))
    expect(screen.getByText(/may upscale a smaller camera input/)).toBeTruthy()
  })

  it('exposes the 4:3 / 16:9 stream resolution selector in VideoCard even when RTSP is disabled', () => {
    const updateStreamingAndSave = vi.fn()
    const settings = () => makeSettings({ rtspEnabled: false, webStreamingEnabled: true, rtspResolution: '720p' })

    render(() => (
      <>
        <VideoCard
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
        <VideoCard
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

describe('Video and RTSP', () => {
  const props = () => ({
    settings: () => makeSettings({
      webStreamingEnabled: false, rtspEnabled: true, videoBitrateKbps: 0, recordingBitrateKbps: 5000,
    }),
    updateStreamingAndSave: vi.fn(),
    updateStreamingDebounced: vi.fn(),
    setRecordingConfigAudio: vi.fn(),
  })

  it('keeps shared bitrate targets separate from JPEG and from each other', () => {
    const p = props()
    render(() => <><VideoCard {...p} /><WebStreamCard {...p} /></>)
    const rate = screen.getByLabelText('Stream bitrate (kbps)') as HTMLInputElement
    const recording = screen.getByLabelText('Recording bitrate (kbps)') as HTMLInputElement
    expect(rate.disabled).toBe(false)
    expect(rate.value).toBe('0')
    expect(recording.value).toBe('5000')
    expect(rate.closest('section')?.textContent).not.toContain('JPEG')
    fireEvent.input(rate, { target: { value: '3500' } })
    fireEvent.input(recording, { target: { value: '0' } })
    expect(p.updateStreamingDebounced.mock.calls).toEqual([[{ videoBitrateKbps: 3500 }], [{ recordingBitrateKbps: 0 }]])
  })

  it('starts an enabled idle listener and shows its URL only when active', () => {
    const p = props()
    const [active, setActive] = createSignal(false)
    const start = vi.fn()
    const stop = vi.fn()
    const url = 'rtsp://camera:8554/stream'
    const status = () => ({ streaming: {
      rtspEnabled: true, rtspStreamingActive: active(), rtspUrl: url,
    } } as DeviceStatus)
    render(() => <RtspCard {...p} status={status} handleStartRtspStream={start} handleStopRtspStream={stop} />)
    expect(screen.queryByText(url)).toBeNull()
    fireEvent.click(screen.getByText('Start RTSP Stream'))
    expect(start).toHaveBeenCalledOnce()
    setActive(true)
    expect(screen.getByText(url)).toBeTruthy()
    fireEvent.click(screen.getByText('Stop RTSP Stream'))
    expect(stop).toHaveBeenCalledOnce()
    expect(p.updateStreamingAndSave).not.toHaveBeenCalled()
  })

  it('keeps the other Video controls visible when only resolution is hidden', () => {
    const section = { ...defaultInspectorLayout().sections[0], sectionId: 'video', hiddenItems: ['streaming.resolution'] }
    render(() => <InspectorPanelFrame section={() => section} readOnly={() => false}>
      <VideoCard {...props()} />
    </InspectorPanelFrame>)
    expect(screen.queryByLabelText('Stream Resolution & Aspect Ratio')).toBeNull()
    expect(screen.getByLabelText('Stream bitrate (kbps)')).toBeTruthy()
    expect(screen.getByLabelText('Recording bitrate (kbps)')).toBeTruthy()
    expect(screen.getByLabelText('Skin smoothing')).toBeTruthy()
  })

  it('preserves old Web placements until a dedicated Video section is present', () => {
    const [legacy, setLegacy] = createSignal(true)
    render(() => <WebStreamCard {...props()} includeLegacyVideo={legacy()} />)
    expect(screen.getByLabelText('Stream Resolution & Aspect Ratio')).toBeTruthy()
    expect(screen.getByText('Adaptive Encoded Bitrate')).toBeTruthy()
    setLegacy(false)
    expect(screen.queryByLabelText('Stream Resolution & Aspect Ratio')).toBeNull()
    expect(screen.queryByText('Adaptive Encoded Bitrate')).toBeNull()
  })

  it('reports failed automatic binds and removes the error after the listener starts', () => {
    const [active, setActive] = createSignal(false)
    const status = () => ({ streaming: {
      rtspEnabled: true, rtspStreamingActive: active(), rtspError: 'Port already in use',
    } } as DeviceStatus)
    render(() => <RtspCard {...props()} status={status} />)
    expect(screen.getByRole('alert').textContent).toBe('Port already in use')
    setActive(true)
    expect(screen.queryByRole('alert')).toBeNull()
  })

  it('disables the new target controls for viewers', () => {
    render(() => <VideoCard {...props()} readOnly={() => true} />)
    expect((screen.getByLabelText('Stream bitrate (kbps)') as HTMLInputElement).disabled).toBe(true)
    expect((screen.getByLabelText('Recording bitrate (kbps)') as HTMLInputElement).disabled).toBe(true)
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
