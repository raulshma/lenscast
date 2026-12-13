import type { AllSettings, AuthConfig, CameraSettings, DetectionEventType, DeviceStatus, LensesResponse, SessionRole, StreamClients, StreamingSettings, WebUiLayoutDto } from '../types'

type JsonValue = Record<string, unknown> | unknown[] | string | number | boolean | null

const pendingRequests = new Map<string, Promise<JsonValue>>()

function dedupeKey(input: string, init: RequestInit = {}): string {
  // The body is part of the identity: two same-URL writes with different
  // payloads (a slider tick followed by a toggle) must not coalesce into
  // the first one's response.
  const body = typeof init.body === 'string' ? init.body : ''
  return `${init.method || 'GET'}:${input}:${body}`
}

async function requestJson<T>(input: string, init: RequestInit = {}): Promise<T> {
  const key = dedupeKey(input, init)
  const existing = pendingRequests.get(key)
  if (existing) {
    return existing as Promise<T>
  }

  const promise = (async () => {
    try {
      const response = await fetch(input, {
        cache: 'no-store',
        credentials: 'same-origin',
        keepalive: true,
        ...init,
        headers: {
          'X-Requested-With': 'XMLHttpRequest',
          ...(init.headers ?? {}),
        },
      })

      const rawBody = await response.text()
      const body = rawBody ? safeParseJson(rawBody) : null

      if (!response.ok) {
        const message = extractErrorMessage(body) ?? `Request failed: ${response.status}`
        const err = new Error(
          response.status === 401 && message === `Request failed: ${response.status}`
            ? 'Authentication required'
            : message,
        )
        // The HTTP status rides the error so every caller can tell an auth
        // failure (401 → sign-in screen) from any other failure without
        // sniffing message text.
        ;(err as any).status = response.status
        throw err
      }

      return body as T
    } finally {
      pendingRequests.delete(key)
    }
  })()

  pendingRequests.set(key, promise as Promise<JsonValue>)
  return promise
}

function safeParseJson(value: string): JsonValue {
  try {
    return JSON.parse(value) as JsonValue
  } catch {
    return value
  }
}

function extractErrorMessage(body: JsonValue): string | null {
  if (typeof body === 'string' && body.trim()) return body
  if (body && typeof body === 'object' && !Array.isArray(body)) {
    const candidate = body.error ?? body.message
    if (typeof candidate === 'string' && candidate.trim()) {
      return candidate
    }
  }
  return null
}

export async function getAuthStatus(): Promise<{ required: boolean }> {
  return requestJson('/api/auth/status')
}

// The success answer carries the session's role ("admin" | "viewer") so the
// dashboard can render its read-only state immediately after sign-in.
export async function login(username: string, password: string): Promise<{ success: boolean; required?: boolean; role?: SessionRole }> {
  return requestJson('/api/auth/login', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
}

export async function getSessionStatus(): Promise<{ authenticated: boolean; role?: SessionRole }> {
  return requestJson('/api/auth/session')
}

export async function logout(): Promise<void> {
  await requestJson('/api/auth/logout', { method: 'POST' })
}

export async function getSettings(): Promise<AllSettings> {
  return requestJson('/api/settings')
}

export async function downloadDetectionModel(): Promise<{ success: boolean }> {
  return requestJson('/api/settings/ml-model/download', { method: 'POST' })
}

function assertWriteSucceeded(body: unknown, fallback: string): void {
  if (body && typeof body === 'object' && !Array.isArray(body)) {
    const result = body as { success?: boolean; error?: string }
    if (result.success === false) {
      throw new Error(result.error?.trim() || fallback)
    }
  }
}

/**
 * A settings PUT body: any section present may be partial — the server merges
 * each present section's raw JSON keys over the stored document
 * (SettingsWebHandler.put → mergeSection), so omitted fields keep their
 * stored values instead of resetting to defaults. Both sections ride the
 * same merge: the dashboard's saves carry only the touched keys
 * (lib/touchedPatch), so a stale mirror value can no longer overwrite what
 * an automation rule just wrote on the device (issue #25).
 */
export type SettingsPatch = {
  camera?: Partial<CameraSettings>
  streaming?: Partial<StreamingSettings>
}

export async function updateSettings(settings: SettingsPatch): Promise<{ success: boolean; error?: string }> {
  const body = await requestJson<{ success: boolean; error?: string }>('/api/settings', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(settings),
  })
  assertWriteSucceeded(body, 'Settings update failed')
  return body
}

/** GET /api/ui/layout — the persisted inspector layout and custom presets. */
export async function getUiLayout(): Promise<WebUiLayoutDto> {
  return requestJson('/api/ui/layout')
}

/** PUT /api/ui/layout — returns the device's sanitized layout document. */
export async function saveUiLayout(layout: WebUiLayoutDto): Promise<WebUiLayoutDto> {
  const body = await requestJson<WebUiLayoutDto>('/api/ui/layout', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(layout),
  })
  assertWriteSucceeded(body, 'UI layout save failed')
  return body
}

/** DELETE /api/ui/layout — restores and returns the default layout document. */
export async function resetUiLayout(): Promise<WebUiLayoutDto> {
  const body = await requestJson<WebUiLayoutDto>('/api/ui/layout', { method: 'DELETE' })
  assertWriteSucceeded(body, 'UI layout reset failed')
  return body
}

// The settings PUT is a section-level merge server-side
// (SettingsWebHandler.put → mergeSection): the streaming section's raw JSON
// keys overlay the stored document, so the patch carries just the touched
// fields — no client-side GET-merge-PUT chain is needed.
export async function saveStreamingPatch(patch: Partial<AllSettings['streaming']>): Promise<void> {
  await updateSettings({ streaming: patch })
}

export interface AuthSessionInfo {
  tokenPrefix: string
  /** When the session runs out; absent for one that never does (issue #41). */
  expiresAtMs?: number
  /** `"admin"` | `"viewer"`; absent in pre-role responses — treated as admin. */
  role?: SessionRole
  /** The address the session signed in from (issue #41); absent from an older device's wire. */
  remoteIp?: string
}

export async function getAuthSessions(): Promise<{ sessions: AuthSessionInfo[] }> {
  return requestJson('/api/auth/sessions')
}

export async function getAuthConfig(): Promise<AuthConfig> {
  return requestJson('/api/auth/config')
}

/**
 * The PUT carries the sections it names: a field left out keeps the stored
 * value server-side (the viewer block, and each account's expiry flag —
 * issue #41), so a save sends only its own group's.
 */
export async function updateAuthConfig(body: {
  enabled: boolean
  username: string
  password?: string
  viewerEnabled?: boolean
  viewerUsername?: string | null
  viewerPassword?: string
  sessionsExpire?: boolean
  viewerSessionsExpire?: boolean
  trustForwardedClientIp?: boolean
}): Promise<unknown> {
  const payload = await requestJson('/api/auth/config', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
  assertWriteSucceeded(payload, 'Auth update failed')
  return payload
}

export async function revokeAuthSession(prefix: string): Promise<void> {
  await requestJson(`/api/auth/sessions/${encodeURIComponent(prefix)}`, { method: 'DELETE' })
}

export async function getStatus(): Promise<DeviceStatus> {
  return requestJson('/api/status')
}

export async function capturePhoto(): Promise<{ success: boolean; fileName?: string; error?: string }> {
  return requestJson('/api/capture', { method: 'POST' })
}

export async function getLenses(): Promise<LensesResponse> {
  return requestJson('/api/camera/lenses')
}

export async function selectLens(index: number): Promise<{ success: boolean }> {
  return requestJson('/api/camera/lens', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ index }),
  })
}

export async function startWebStream(): Promise<{ success: boolean; isActive?: boolean; url?: string; error?: string }> {
  return requestJson('/api/stream/web/start', { method: 'POST' })
}

export async function stopWebStream(): Promise<{ success: boolean; isActive?: boolean; error?: string }> {
  return requestJson('/api/stream/web/stop', { method: 'POST' })
}

export async function startRtspStream(): Promise<{ success: boolean; isActive?: boolean; url?: string; error?: string }> {
  return requestJson('/api/stream/rtsp/start', { method: 'POST' })
}

export async function stopRtspStream(): Promise<{ success: boolean; isActive?: boolean; error?: string }> {
  return requestJson('/api/stream/rtsp/stop', { method: 'POST' })
}

// WHIP push (WebRTC-HTTP egress): the RTSP pair's shape minus `url` — the
// endpoint is the device's configured publish resource, not something a
// viewer opens, so the start response carries no URL.
export async function startWhip(): Promise<{ success: boolean; isActive?: boolean; error?: string }> {
  return requestJson('/api/stream/whip/start', { method: 'POST' })
}

export async function stopWhip(): Promise<{ success: boolean; isActive?: boolean; error?: string }> {
  return requestJson('/api/stream/whip/stop', { method: 'POST' })
}

// RTMP push: the WHIP pair's shape — the start response carries no URL since
// the push target embeds the stream key, and a refused start leaves the
// readable reason on the RTMP status rather than this payload.
export async function startRtmp(): Promise<{ success: boolean; isActive?: boolean; error?: string }> {
  return requestJson('/api/stream/rtmp/start', { method: 'POST' })
}

export async function stopRtmp(): Promise<{ success: boolean; isActive?: boolean; error?: string }> {
  return requestJson('/api/stream/rtmp/stop', { method: 'POST' })
}

export async function getIntervalCaptureStatus(): Promise<import('../types').IntervalCaptureStatus> {
  return requestJson('/api/capture/interval/status')
}

export async function startIntervalCapture(config: import('../types').IntervalCaptureConfig): Promise<{ success: boolean; error?: string }> {
  return requestJson('/api/capture/interval/start', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(config),
  })
}

export async function stopIntervalCapture(): Promise<{ success: boolean; error?: string }> {
  return requestJson('/api/capture/interval/stop', { method: 'POST' })
}

export async function getRecordingStatus(): Promise<import('../types').RecordingStatus> {
  return requestJson('/api/recording/status')
}

/**
 * POST /api/recording/start. A taken start answers `{"success":true}`; a
 * refused one (issue #31: over a live, draining, or already-starting
 * recording) answers `success:false` with a typed `reason` and a device
 * `hint` — the start was never launched, and the live recording is untouched.
 */
export async function startRecording(config: import('../types').RecordingConfig): Promise<import('../types').RecordingStartResponse> {
  return requestJson('/api/recording/start', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(config),
  })
}

export async function stopRecording(): Promise<{ success: boolean; error?: string }> {
  return requestJson('/api/recording/stop', { method: 'POST' })
}

export async function getGallery(
  type?: string,
  page: number = 0,
  pageSize: number = 0,
  /** Filename substring — newer servers filter server-side; callers keep a client-side filter as fallback. */
  q?: string,
): Promise<import('../types').GalleryResponse> {
  const params = new URLSearchParams()
  if (type) params.set('type', encodeURIComponent(type))
  if (page > 0) params.set('page', String(page))
  if (pageSize > 0) params.set('pageSize', String(pageSize))
  if (q && q.trim()) params.set('q', q.trim())
  const url = params.toString() ? `/api/gallery?${params.toString()}` : '/api/gallery'
  return requestJson(url)
}

export async function deleteMedia(id: string): Promise<{ success: boolean; error?: string }> {
  return requestJson(`/api/media/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

export async function deleteMediaBatch(ids: string[]): Promise<{ success: boolean; error?: string; deleted?: string[] }> {
  return requestJson('/api/media/batch-delete', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ids }),
  })
}

export async function tapToFocus(x: number, y: number): Promise<{ success: boolean; error?: string }> {
  return requestJson('/api/camera/focus', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ x, y }),
  })
}

export async function setZoom(zoomRatio: number): Promise<{ success: boolean; error?: string }> {
  return requestJson('/api/camera/zoom', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ zoomRatio }),
  })
}

export async function setTorch(enabled: boolean): Promise<{ success: boolean; error?: string }> {
  return requestJson('/api/camera/torch', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ enabled }),
  })
}

export async function listStreamClients(): Promise<StreamClients> {
  return requestJson('/api/stream/clients')
}

export async function kickStreamClient(id: string): Promise<{ success: boolean }> {
  return requestJson(`/api/stream/clients/${encodeURIComponent(id)}`, { method: 'DELETE' })
}

export async function pushTalkback(pcm16: ArrayBuffer): Promise<void> {
  await fetch('/api/audio/uplink', {
    method: 'POST',
    credentials: 'same-origin',
    headers: { 'X-Requested-With': 'XMLHttpRequest', 'Content-Type': 'application/octet-stream' },
    body: pcm16,
  })
}

export async function setSiren(on: boolean): Promise<{ success: boolean }> {
  return requestJson('/api/deterrence/siren', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ siren: on }),
  })
}

/**
 * `limit` omitted or non-positive means the server's default page size; `type`
 * narrows to one wire-name kind. `day` (YYYY-MM-DD, local calendar key)
 * narrows to one day on newer servers — callers keep their client-side day
 * filter as the fallback so the request works unchanged against older builds.
 */
export async function getDetectionEvents(
  limit?: number,
  type?: DetectionEventType,
  day?: string,
): Promise<import('../types').DetectionEventsResponse> {
  const params = new URLSearchParams()
  if (limit != null && limit > 0) params.set('limit', String(limit))
  if (type) params.set('type', type)
  if (day && /^\d{4}-\d{2}-\d{2}$/.test(day)) params.set('day', day)
  const url = params.toString() ? `/api/detection/events?${params.toString()}` : '/api/detection/events'
  return requestJson(url)
}

export async function clearDetectionEvents(): Promise<{ success: boolean }> {
  return requestJson('/api/detection/events', { method: 'DELETE' })
}

/** DELETE /api/detection/stats — reset the lifetime statistics to zero; the event log keeps its events. */
export async function resetDetectionStats(): Promise<{ success: boolean }> {
  return requestJson('/api/detection/stats', { method: 'DELETE' })
}

/** GET /api/detection/stats — the lifetime statistics (windows, per-day series, top zones/labels), kept by their own store. */
export async function getDetectionStats(): Promise<import('../types').DetectionStats> {
  return requestJson('/api/detection/stats')
}

/**
 * GET /api/detection/motion/live — the detector's latest sample, for the Live
 * overlay. Polled only while Live is open; `stale` marks a sample older than
 * the detector's two-second gap.
 */
export async function getMotionLive(): Promise<import('../types').MotionLive> {
  return requestJson('/api/detection/motion/live')
}

/** GET /api/detection/suppressed — the rolling record of episodes the gate suppressed, newest first. */
export async function getSuppressedEpisodes(): Promise<import('../types').SuppressedEpisodesResponse> {
  return requestJson('/api/detection/suppressed')
}

/** GET /api/detection/suppressed/{id}/snapshot — the entry's snapshot, or none. */
export async function getSuppressedSnapshot(id: string): Promise<import('../types').SuppressedSnapshotResponse> {
  return requestJson(`/api/detection/suppressed/${encodeURIComponent(id)}/snapshot`)
}

export async function clearSuppressedEpisodes(): Promise<{ success: boolean }> {
  return requestJson('/api/detection/suppressed', { method: 'DELETE' })
}

/**
 * GET /api/recordings/sessions?day=YYYY-MM-DD — the NVR day timeline. The
 * Android endpoint lands separately, so callers must tolerate failures
 * (404 today) and degrade to an empty "no session data" state.
 */
export async function getRecordingSessions(day: string): Promise<import('../types').RecordingSessionsResponse> {
  const params = new URLSearchParams({ day })
  return requestJson(`/api/recordings/sessions?${params.toString()}`)
}

/** The event-log export URL: CSV by default, JSON on demand, snapshots omitted. */
export function detectionEventsExportUrl(format: 'csv' | 'json' = 'csv', type?: DetectionEventType): string {
  const params = new URLSearchParams({ format })
  if (type) params.set('type', type)
  return `/api/detection/events/export?${params.toString()}`
}

/** The read-only diagnostics snapshot: build, device, uptimes, battery, storage. */
export async function getSystemInfo(): Promise<import('../types').SystemInfo> {
  return requestJson('/api/system')
}

/** Fires one synthetic test alert through the real alert sinks (webhook, MQTT, notification). */
export async function sendTestAlert(): Promise<import('../types').DetectionTestResponse> {
  return requestJson('/api/detection/test', { method: 'POST' })
}

/**
 * Restart the app (POST /api/system/restart): the device schedules its own
 * relaunch and quits. The OK usually arrives before the process dies, but a
 * connection error here is EXPECTED (the teardown races the response) and is
 * not a failure — the caller shows its restarting note either way and the
 * dashboard's status polling reconnects to the fresh session.
 *
 * The typed refusal (blueprint item 8): `success:false` + a machine-readable
 * `reason` ("exact_alarm_not_granted") means the pre-check refused BEFORE the
 * device quit — nothing restarted, no connection drop will follow, and the
 * caller must show the failure (mapped to a localized message via
 * restartRefusalDisplay) instead of the restarting note.
 *
 * `mode: 'soft'` (blueprint item 9) launches the in-process soft-restart
 * ladder instead — no process death, the camera-preserving tier. The device
 * acknowledges the request before the ladder runs (the ladder tears down the
 * listener socket the request rode on, so an awaited verdict was never
 * deliverable); the acknowledgment usually arrives, but on a dropped
 * connection this polls GET /api/system (the same recover-by-polling
 * pattern the deep restart's status polling uses) until the re-armed server
 * answers, and answers with a `mode:"soft"` success — or a typed soft
 * failure when the device never came back inside the poll window. The deep
 * modes keep today's semantics byte-for-byte (a dropped connection
 * propagates to the caller).
 */
export async function restartApp(mode?: 'soft' | 'process'): Promise<import('../types').SystemRestartResponse> {
  const url = mode ? `/api/system/restart?mode=${encodeURIComponent(mode)}` : '/api/system/restart'
  try {
    return await requestJson(url, { method: 'POST' })
  } catch (error) {
    if (mode !== 'soft') throw error
    const answered = await pollUntilSystemAnswers()
    if (answered) return { success: true, mode: 'soft' }
    return {
      success: false,
      mode: 'soft',
      reason: 'soft_restart_failed',
      step: 'startServer',
      hint: 'The device did not answer within the poll window after the soft restart.',
    }
  }
}

/** How long a dropped soft-restart response may chase the re-armed server. */
const SOFT_RESTART_POLL_TIMEOUT_MS = 30_000
const SOFT_RESTART_POLL_INTERVAL_MS = 1_000

/**
 * Poll the read-only diagnostics snapshot until the device answers (or the
 * window closes). The deep restart's dashboard recovers by its own status
 * polling; the soft restart borrows the same pattern explicitly because its
 * request/response can die with the old listener while the ladder succeeds.
 */
async function pollUntilSystemAnswers(): Promise<boolean> {
  const deadline = Date.now() + SOFT_RESTART_POLL_TIMEOUT_MS
  while (Date.now() < deadline) {
    try {
      await getSystemInfo()
      return true
    } catch {
      await new Promise((resolve) => setTimeout(resolve, SOFT_RESTART_POLL_INTERVAL_MS))
    }
  }
  return false
}

/**
 * Reset the camera subsystem (POST /api/system/reset-camera, blueprint item
 * 10): one bounded rebind through the device's CameraErrorPolicy budget —
 * the server NEVER stops. The typed answer distinguishes "the lever fired"
 * (REBIND) from "reboot the phone" (REBOOT_REQUIRED), "the camera is gone"
 * (WAIT_CAMERA_ADDED) and "the budget is spent" (CAMERAX_HANDLES).
 */
export async function resetCamera(): Promise<import('../types').CameraResetResponse> {
  return requestJson('/api/system/reset-camera', { method: 'POST' })
}


/** Downloads the versioned settings export envelope (secrets already blanked server-side). */
export async function exportSettings(): Promise<import('../types').SettingsExport> {
  return requestJson('/api/settings/export')
}

/**
 * Uploads a previously exported settings file. The export envelope is the
 * lossless path; a bare settings document gets full PUT semantics (omitted
 * fields of a present section take their defaults).
 */
export async function importSettings(exported: unknown): Promise<{ success: boolean }> {
  return requestJson('/api/settings/import', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(exported),
  })
}

/** `limit` omitted or non-positive means the server's full trail. */
export async function getAuditLog(limit?: number): Promise<import('../types').AuditLogResponse> {
  const params = new URLSearchParams()
  if (limit != null && limit > 0) params.set('limit', String(limit))
  const url = params.toString() ? `/api/audit?${params.toString()}` : '/api/audit'
  return requestJson(url)
}

export async function clearAuditLog(): Promise<{ success: boolean }> {
  return requestJson('/api/audit', { method: 'DELETE' })
}

// ── Automation (time-of-day rules; the settings-section PUT convention) ──

/**
 * GET /api/automation — the whole automation surface in one document: the
 * master toggle, the configured rules, and the read-only action catalog the
 * rule editor renders from.
 */
export async function getAutomation(): Promise<import('../types').AutomationStateDto> {
  return requestJson('/api/automation')
}

/**
 * PUT /api/automation — persists the master toggle and the full rule list
 * wholesale (a rule absent from the document is gone). The response is a
 * fresh GET-shaped read, so callers replace their local state with the
 * server's sanitized truth (clamped minutes/masks, canonical action params,
 * minted ids) rather than keeping what they sent.
 */
export async function putAutomation(update: import('../types').AutomationUpdateRequestDto): Promise<import('../types').AutomationStateDto> {
  return requestJson('/api/automation', {
    method: 'PUT',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(update),
  })
}

/**
 * POST /api/automation/test — arm the Automation Test: fire the rule's
 * actions once immediately (through the same executor a scheduled fire uses)
 * with the pre-test state held for the restore; never journaled.
 */
export async function testAutomation(ruleId: string): Promise<import('../types').AutomationTestResponseDto> {
  return requestJson('/api/automation/test', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ ruleId } satisfies import('../types').AutomationTestArmRequestDto),
  })
}

/** POST /api/automation/test/restore — wind the armed test's touched axes back. */
export async function restoreAutomationTest(): Promise<import('../types').AutomationTestResponseDto> {
  return requestJson('/api/automation/test/restore', { method: 'POST' })
}

// ── Web Push (browser subscriptions; the phone publishes to them) ──

/** The VAPID server key: base64url, 65-byte uncompressed P-256 point — the subscription's applicationServerKey. */
export async function getVapidPublicKey(): Promise<{ publicKey: string }> {
  return requestJson('/api/push/vapid-public')
}

export interface PushSubscriptionInfo {
  endpoint: string
  createdAtMs: number
}

/** GET /api/push/subscriptions — stored endpoints, key material redacted server-side. */
export async function listPushSubscriptions(): Promise<{ subscriptions: PushSubscriptionInfo[]; count: number }> {
  return requestJson('/api/push/subscriptions')
}

/**
 * POST /api/push/subscriptions — this browser's PushSubscription, flattened
 * to its endpoint and key material. Session-only by server design.
 */
export async function subscribePush(body: { endpoint: string; p256dh: string; auth: string }): Promise<{ success: boolean }> {
  return requestJson('/api/push/subscriptions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(body),
  })
}

/** DELETE /api/push/subscriptions?endpoint=… — unsubscribe after (or without) an unsubscribe() on the browser side. */
export async function deletePushSubscription(endpoint: string): Promise<{ success: boolean }> {
  const params = new URLSearchParams({ endpoint })
  return requestJson(`/api/push/subscriptions?${params.toString()}`, { method: 'DELETE' })
}

// ── UnifiedPush (receiver endpoints; the phone publishes to them) ──

export interface UnifiedPushTargetInfo {
  endpoint: string
  instance: string
  label?: string
  distributor?: string
  createdAtMs: number
}

export interface UnifiedPushTargetsResponse {
  targets: UnifiedPushTargetInfo[]
  count: number
  maxTargets: number
  vapidPublicKey: string
}

/** GET /api/push/unifiedpush — registered receiver targets plus the camera's VAPID key. */
export async function listUnifiedPushTargets(): Promise<UnifiedPushTargetsResponse> {
  return requestJson('/api/push/unifiedpush')
}

/**
 * POST /api/push/unifiedpush/remove — remove one receiver endpoint.
 * Idempotent: `removed` reports whether it was present.
 */
export async function removeUnifiedPushTarget(endpoint: string): Promise<{ success: boolean; removed: boolean }> {
  return requestJson('/api/push/unifiedpush/remove', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ endpoint }),
  })
}
