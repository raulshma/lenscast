import { afterEach, describe, expect, it } from 'vitest'
import {
  deleteMediaBatch,
  importSettings,
  login,
  pushTalkback,
  putAutomation,
  removeUnifiedPushTarget,
  saveStreamingPatch,
  saveUiLayout,
  selectLens,
  setSiren,
  setTorch,
  setZoom,
  startIntervalCapture,
  startRecording,
  subscribePush,
  tapToFocus,
  testAutomation,
  updateAuthConfig,
  updateSettings,
  type SettingsPatch,
} from './client'
import type { AutomationUpdateRequestDto, WebUiLayoutDto } from '../types'

// The request-BODY pins (the write-side twin of contract.test.ts's response
// fixtures — request shapes have no served fixtures anywhere): each client
// function is called with representative args against a fetch mock, and the
// captured init body is asserted key-exact (values spot-checked where the
// spelling itself is the trap). The server spellings these keys must match:
// login → HttpAuthFilter's flat {"username","password"} reader; lens →
// LensSelectRequest.index; batch-delete → BatchDeleteRequest.ids; focus →
// TapFocusRequest.x/y; zoom → ZoomRequest.zoomRatio (the server's legacy
// `ratio` alias is accepted but never sent); torch → TorchRequest.enabled;
// siren → DeterrenceRequest.siren (never `on`); unifiedpush remove →
// UnifiedPushWebHandler.RemoveRequest.endpoint; interval start →
// IntervalCaptureConfig; recording start → RecordingConfig (web subset —
// see the dual-literal pin in contract.test.ts); automation test →
// AutomationTestArmRequestDto.ruleId. The passthrough bodies (settings PUT,
// UI layout, auth config, settings import, automation update, push
// subscribe) ride their typed objects verbatim: the section-level merge
// server-side means only the keys sent here are the keys written.
// pushTalkback is the one binary body: the caller's PCM16 ArrayBuffer rides
// verbatim (by identity) as application/octet-stream to /api/audio/uplink.

function jsonResponse(body: unknown): Response {
  return {
    ok: true,
    status: 200,
    text: async () => JSON.stringify(body),
  } as unknown as Response
}

interface CapturedRequest {
  url: string
  init: RequestInit
}

function installFetchMock(responseBody: unknown = { success: true }): CapturedRequest[] {
  const captured: CapturedRequest[] = []
  ;(globalThis as any).fetch = async (input: string, init: RequestInit = {}) => {
    captured.push({ url: input, init })
    return jsonResponse(responseBody)
  }
  return captured
}

function onlyRequest(captured: CapturedRequest[]): CapturedRequest {
  expect(captured).toHaveLength(1)
  return captured[0]
}

function bodyOf(captured: CapturedRequest[]): Record<string, unknown> {
  const request = onlyRequest(captured)
  expect(typeof request.init.body).toBe('string')
  return JSON.parse(request.init.body as string) as Record<string, unknown>
}

afterEach(() => {
  delete (globalThis as any).fetch
})

describe('api client request bodies', () => {
  it('login sends the flat username/password pair', async () => {
    const captured = installFetchMock({ success: true, role: 'admin' })
    await login('dash', 'secret')
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/auth/login')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({ username: 'dash', password: 'secret' })
  })

  it('selectLens sends index', async () => {
    const captured = installFetchMock()
    await selectLens(2)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/camera/lens')
    expect(request.init.method).toBe('PUT')
    expect(bodyOf(captured)).toEqual({ index: 2 })
  })

  it('deleteMediaBatch sends ids', async () => {
    const captured = installFetchMock({ success: true, deleted: ['a.jpg', 'b.mp4'] })
    await deleteMediaBatch(['a.jpg', 'b.mp4'])
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/media/batch-delete')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({ ids: ['a.jpg', 'b.mp4'] })
  })

  it('tapToFocus sends x and y', async () => {
    const captured = installFetchMock()
    await tapToFocus(0.25, 0.75)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/camera/focus')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({ x: 0.25, y: 0.75 })
  })

  it('setZoom sends zoomRatio, never the legacy ratio alias', async () => {
    const captured = installFetchMock()
    await setZoom(2.5)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/camera/zoom')
    expect(request.init.method).toBe('POST')
    const body = bodyOf(captured)
    expect(body).toEqual({ zoomRatio: 2.5 })
    expect(body).not.toHaveProperty('ratio')
  })

  it('setTorch sends enabled', async () => {
    const captured = installFetchMock()
    await setTorch(true)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/camera/torch')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({ enabled: true })
  })

  it('setSiren sends siren, never on', async () => {
    const captured = installFetchMock()
    await setSiren(false)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/deterrence/siren')
    expect(request.init.method).toBe('POST')
    const body = bodyOf(captured)
    expect(body).toEqual({ siren: false })
    expect(body).not.toHaveProperty('on')
  })

  it('pushTalkback POSTs the raw PCM16 buffer as octet-stream, by identity', async () => {
    const captured = installFetchMock()
    const pcm16 = new ArrayBuffer(4)
    new Uint8Array(pcm16).set([1, 2, 3, 4])
    await pushTalkback(pcm16)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/audio/uplink')
    expect(request.init.method).toBe('POST')
    expect(request.init.credentials).toBe('same-origin')
    expect(request.init.headers).toEqual({
      'X-Requested-With': 'XMLHttpRequest',
      'Content-Type': 'application/octet-stream',
    })
    // The caller's buffer, passed through untouched — never copied or wrapped.
    expect(request.init.body).toBe(pcm16)
  })

  it('removeUnifiedPushTarget sends endpoint', async () => {
    const captured = installFetchMock({ success: true, removed: true })
    await removeUnifiedPushTarget('https://up.example.com/send/a')
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/push/unifiedpush/remove')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({ endpoint: 'https://up.example.com/send/a' })
  })

  it('startIntervalCapture sends the IntervalCaptureConfig keys verbatim', async () => {
    const captured = installFetchMock()
    await startIntervalCapture({ intervalSeconds: 30, totalCaptures: 50, flashMode: 'AUTO' })
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/capture/interval/start')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({ intervalSeconds: 30, totalCaptures: 50, flashMode: 'AUTO' })
  })

  it('startRecording sends the RecordingConfig keys, with startTimeMs when set', async () => {
    const captured = installFetchMock()
    await startRecording({
      durationSeconds: 600,
      repeatIntervalSeconds: 30,
      quality: 'MEDIUM',
      includeAudio: false,
      startTimeMs: 1_788_825_600_000,
    })
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/recording/start')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({
      durationSeconds: 600,
      repeatIntervalSeconds: 30,
      quality: 'MEDIUM',
      includeAudio: false,
      startTimeMs: 1_788_825_600_000,
    })
  })

  it('startRecording omits startTimeMs when unset (server default applies)', async () => {
    const captured = installFetchMock()
    await startRecording({
      durationSeconds: 0,
      repeatIntervalSeconds: 0,
      quality: 'HIGH',
      includeAudio: true,
    })
    expect(bodyOf(captured)).toEqual({
      durationSeconds: 0,
      repeatIntervalSeconds: 0,
      quality: 'HIGH',
      includeAudio: true,
    })
  })

  it('testAutomation sends ruleId', async () => {
    const captured = installFetchMock({ success: true, armedRuleId: 'rule-1' })
    await testAutomation('rule-1')
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/automation/test')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual({ ruleId: 'rule-1' })
  })

  it('updateSettings sends the patch sections verbatim', async () => {
    const captured = installFetchMock()
    const patch: SettingsPatch = { camera: { zoomRatio: 2 }, streaming: { jpegQuality: 80 } }
    await updateSettings(patch)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/settings')
    expect(request.init.method).toBe('PUT')
    expect(bodyOf(captured)).toEqual(patch)
  })

  it('saveStreamingPatch wraps the patch in the streaming section', async () => {
    const captured = installFetchMock()
    await saveStreamingPatch({ jpegQuality: 75 })
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/settings')
    expect(request.init.method).toBe('PUT')
    expect(bodyOf(captured)).toEqual({ streaming: { jpegQuality: 75 } })
  })

  it('saveUiLayout sends the layout document verbatim', async () => {
    const captured = installFetchMock()
    const layout: WebUiLayoutDto = {
      schemaVersion: 1,
      updatedAtMs: 1_788_825_600_000,
      activePresetId: 'default',
      column: { widthPx: 320, widthPreset: 'default', collapsed: false },
      sections: [],
      presets: [],
    }
    await saveUiLayout(layout)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/ui/layout')
    expect(request.init.method).toBe('PUT')
    expect(bodyOf(captured)).toEqual(layout)
  })

  it('updateAuthConfig sends the credential body verbatim', async () => {
    const captured = installFetchMock()
    // Each account's expiry flag rides the body verbatim too (issue #41); a
    // save that leaves one out says nothing about it, and the device keeps
    // its own.
    const body = {
      enabled: true,
      username: 'dash',
      password: 'secret',
      viewerEnabled: true,
      viewerUsername: 'viewer',
      viewerPassword: 'viewsecret',
      sessionsExpire: false,
      viewerSessionsExpire: true,
    }
    await updateAuthConfig(body)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/auth/config')
    expect(request.init.method).toBe('PUT')
    expect(bodyOf(captured)).toEqual(body)
  })

  it('importSettings sends the exported envelope verbatim', async () => {
    const captured = installFetchMock()
    const exported = { schemaVersion: 1, app: 'lenscast', settings: { camera: {}, streaming: {} } }
    await importSettings(exported)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/settings/import')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual(exported)
  })

  it('putAutomation sends enabled and the full rule list', async () => {
    const captured = installFetchMock({ success: true, enabled: true, rules: [] })
    const update: AutomationUpdateRequestDto = { enabled: true, rules: [] }
    await putAutomation(update)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/automation')
    expect(request.init.method).toBe('PUT')
    expect(bodyOf(captured)).toEqual(update)
  })

  it('subscribePush sends the flat endpoint/key-material body', async () => {
    const captured = installFetchMock()
    const body = {
      endpoint: 'https://push.example.com/send/a1b2c3d4',
      p256dh: 'BAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0-P0A',
      auth: 'AAECAwQFBgcICQoLDA0ODw',
    }
    await subscribePush(body)
    const request = onlyRequest(captured)
    expect(request.url).toBe('/api/push/subscriptions')
    expect(request.init.method).toBe('POST')
    expect(bodyOf(captured)).toEqual(body)
  })
})
