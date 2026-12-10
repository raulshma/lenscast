import { createEffect, createMemo, createSignal, onCleanup, onMount, type Accessor, type Setter } from 'solid-js'
import {
  type CameraCredentials,
  type SavedCamera,
  type TileMode,
  authHeaders,
  captureRequest,
  mediaUrl,
  nextGlobalMode as computeNextGlobalMode,
  normalizeMode,
  parseCameras,
  tileRefreshMs,
  withMode,
} from '../lib/multicamStorage'
import { SNAPSHOT_PATH, tileBadgeKind, tileRung, type TileBadgeKind, type TileRung } from '../lib/tileRung'
import { newId } from '../lib/ids'
import { t } from '../lib/i18n'

/**
 * The multi-camera tiles' behavior, one factory pair consumed by two thin
 * skins: the classic `components/MultiCamCard.tsx` and the next kit panel
 * `components/next/views/system/cards/MultiCamPanel.tsx` (the
 * useCameraControls precedent: one factory, skins keep only markup).
 *
 * `createCameraTile` owns one tile's media rungs, status/badge derives and
 * inline edit form; `createMultiCamDeck` owns the persisted camera list, the
 * add form, and the "Capture all" volley. Where the twins had diverged, the
 * CLASSIC (fixed) behavior wins — load-bearing: the tile <img> clears its
 * `src` on dispose/unmount in BOTH skins (issue #38: removing a multipart
 * <img> without clearing src leaves the load — and the remote device's
 * viewer slot — running in Chromium); the next panel had dropped its
 * tileImg entirely. The next panel's readOnly guards are additive on top:
 * classic passes no readOnly and behaves exactly as before.
 */

export type TileStatus = 'loading' | 'online' | 'offline'
/** Per-tile outcome of the last "Capture all" volley. */
export type CaptureStatus = 'sending' | 'sent' | 'failed'

export type CameraPatch = Partial<Pick<SavedCamera, 'name' | 'baseUrl' | 'mode' | 'auth' | 'refreshMs'>>

/** The snapshot auto-refresh choices, in seconds (the 5 s rung notes "default"). */
export const REFRESH_CHOICES = [2000, 5000, 10000, 30000]

const STORAGE_KEY = 'lenscast.multicam.cameras'

function loadCameras(): SavedCamera[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return []
    return parseCameras(JSON.parse(raw))
  } catch {
    return []
  }
}

function persistCameras(cameras: SavedCamera[]) {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(cameras))
  } catch {
    // Private-mode storage failures keep the in-memory list working.
  }
}

/** Validated origin (http/https only), or null when the URL is unusable. */
export function normalizeBaseUrl(raw: string): string | null {
  try {
    const url = new URL(raw.trim())
    if (url.protocol !== 'http:' && url.protocol !== 'https:') return null
    return url.origin
  } catch {
    return null
  }
}

export function hostLabel(baseUrl: string): string {
  try {
    return new URL(baseUrl).host
  } catch {
    return baseUrl
  }
}

/** A tile's camera source: a plain entry, or an accessor over the skin's reactive props. */
export type CameraSource = SavedCamera | Accessor<SavedCamera>

export interface CameraTileOptions {
  /** Absent on the classic skin (never read-only); the next panel passes its inspector gate. */
  readOnly?: Accessor<boolean>
  onRemove: (id: string) => void
  onUpdate: (id: string, patch: CameraPatch) => void
  captureStatus?: Accessor<CaptureStatus | undefined>
}

export interface CameraTile {
  mode: Accessor<TileMode>
  status: Accessor<TileStatus>
  /** The status badge verdict (lib/tileRung's tileBadgeKind over status+mode). */
  badge: Accessor<TileBadgeKind>
  badgeKind: Accessor<TileBadgeKind>
  /** The held auth-frame object URL, or null on the plain-<img>/live rungs. */
  frameUrl: Accessor<string | null>
  /** The tile media source (lib/tileRung), derived — skins bind it as the <img> src. */
  rung: Accessor<TileRung>
  /**
   * The tile <img> ref. dispose()/unmount clears its `src` attribute — the
   * abort for a multipart load in Chromium (issue #38). Both skins wire it.
   */
  tileImgRef: (element: HTMLImageElement | undefined) => void
  liveBroken: Accessor<boolean>
  editing: Accessor<boolean>
  setEditing: Setter<boolean>
  editName: Accessor<string>
  setEditName: Setter<string>
  editUrl: Accessor<string>
  setEditUrl: Setter<string>
  editAuthKind: Accessor<'none' | 'token' | 'basic'>
  setEditAuthKind: Setter<'none' | 'token' | 'basic'>
  editToken: Accessor<string>
  setEditToken: Setter<string>
  editUser: Accessor<string>
  setEditUser: Setter<string>
  editPass: Accessor<string>
  setEditPass: Setter<string>
  editRefreshMs: Accessor<number>
  setEditRefreshMs: Setter<number>
  editError: Accessor<string>
  setEditError: Setter<string>
  captureStatus: Accessor<CaptureStatus | undefined>
  captureLabel: Accessor<string | null>
  toggleMode: () => void
  startEdit: () => void
  saveEdit: () => void
  cancelEdit: () => void
  remove: () => void
  handleImgError: () => void
  handleImgLoad: () => void
  /** Unmount teardown: clears the tile <img> src and revokes any held frame. Idempotent. */
  dispose: () => void
}

/**
 * One camera tile: name/status badge over an auto-refreshing snapshot (or
 * the live MJPEG stream), with the refresh period configurable per tile.
 * Credential-free tiles render a plain <img> (no CORS involved — works
 * against today's servers); tiles with credentials fetch their frames with
 * auth headers and render the blob, because <img> tags cannot send headers.
 * A credential-holding MJPEG stream never completes, so those tiles are
 * snapshot-only. Errors mark the tile offline and hint at auth.
 */
export function createCameraTile(cameraSource: CameraSource, options: CameraTileOptions): CameraTile {
  const getCamera = (): SavedCamera =>
    typeof cameraSource === 'function' ? (cameraSource as Accessor<SavedCamera>)() : cameraSource
  const isReadOnly = () => options.readOnly?.() ?? false
  const initial = getCamera()

  // Tiles with credentials are snapshot-only (see the component comment).
  const [mode, setMode] = createSignal<TileMode>(initial.auth ? 'snapshot' : normalizeMode(initial.mode))
  const [liveBroken, setLiveBroken] = createSignal(false)
  const [status, setStatus] = createSignal<TileStatus>('loading')
  const [editing, setEditing] = createSignal(false)
  const [editName, setEditName] = createSignal(initial.name)
  const [editUrl, setEditUrl] = createSignal(initial.baseUrl)
  const [editAuthKind, setEditAuthKind] = createSignal<'none' | 'token' | 'basic'>(initial.auth?.kind ?? 'none')
  const [editToken, setEditToken] = createSignal(initial.auth?.kind === 'token' ? initial.auth.token : '')
  const [editUser, setEditUser] = createSignal(initial.auth?.kind === 'basic' ? initial.auth.username : '')
  const [editPass, setEditPass] = createSignal(initial.auth?.kind === 'basic' ? initial.auth.password : '')
  const [editRefreshMs, setEditRefreshMs] = createSignal(tileRefreshMs(initial))
  const [editError, setEditError] = createSignal('')

  // Credential-free snapshot rung: the plain <img> cache-buster tick.
  const [tick, setTick] = createSignal(0)
  // The credential-carrying rung's rendered frame (an object URL).
  const [frameUrl, setFrameUrl] = createSignal<string | null>(null)
  // The tile <img>: its ref exists so dispose/unmount can clear src —
  // removing a multipart <img> without clearing src leaves the load (and
  // the remote device's viewer slot) running in Chromium (issue #38). This
  // is the classic fix the next panel had dropped; both skins wire it now.
  let tileImgEl: HTMLImageElement | null = null
  const tileImgRef = (element: HTMLImageElement | undefined) => {
    tileImgEl = element ?? null
  }

  // The tile's own auto-refresh, at its configured period — only the
  // snapshot rung needs a tick. Paused like every poll lane while hidden.
  createEffect(() => {
    if (mode() !== 'snapshot') return
    const period = tileRefreshMs(getCamera())
    const timer = setInterval(() => {
      if (typeof document !== 'undefined' && document.hidden) return
      setTick((t) => t + 1)
    }, period)
    onCleanup(() => clearInterval(timer))
  })

  // Follow persisted-mode changes arriving from outside the tile ("Live
  // all"); an effect with the previous value keeps a transient snapshot
  // fallback (liveBroken) from being clobbered by unrelated re-renders.
  // Credential tiles always resolve to snapshots.
  createEffect((prev: TileMode | undefined) => {
    const cam = getCamera()
    const persisted: TileMode = cam.auth ? 'snapshot' : normalizeMode(cam.mode)
    if (prev !== undefined && persisted !== prev) {
      setMode(persisted)
      setLiveBroken(false)
    }
    return persisted
  })

  // The credential-carrying rung: fetch the snapshot with auth headers and
  // render the blob. On failure the frame is dropped and the plain <img>
  // rung gets a try (the remote may have auth off after all).
  // Race discipline: each request carries the tick that spawned it, and a
  // response landing after a newer tick (or after the tile is gone) revokes
  // its own object URL and walks away — an older tick's slower response
  // must never revoke the newer frame's URL, and a response landing after
  // the tile's cleanup must never store a URL nothing will ever revoke.
  let tileDisposed = false
  createEffect(() => {
    const cam = getCamera()
    const auth = cam.auth
    if (!auth || mode() !== 'snapshot') return
    const requestTick = tick()
    const path = `${SNAPSHOT_PATH}?t=${requestTick}`
    setStatus('loading')
    void (async () => {
      try {
        const res = await fetch(mediaUrl(cam.baseUrl, path, cam), {
          headers: authHeaders(auth),
          mode: 'cors',
        })
        if (!res.ok) throw new Error(`HTTP ${res.status}`)
        const blob = await res.blob()
        const next = URL.createObjectURL(blob)
        if (tileDisposed || tick() !== requestTick) {
          // Superseded (or unmounted): this URL was never stored, so
          // revoking it here is the URL's only lease end.
          URL.revokeObjectURL(next)
          return
        }
        setFrameUrl((prev) => {
          if (prev) URL.revokeObjectURL(prev)
          return next
        })
        setStatus('online')
      } catch {
        // A stale failure must not blank a newer tick's frame either.
        if (tileDisposed || tick() !== requestTick) return
        setFrameUrl((prev) => {
          if (prev) URL.revokeObjectURL(prev)
          return null
        })
      }
    })()
  })

  function dispose() {
    tileDisposed = true
    const img = tileImgEl
    if (img?.getAttribute('src')) img.removeAttribute('src')
    setFrameUrl((prev) => {
      if (prev) URL.revokeObjectURL(prev)
      return null
    })
  }
  onCleanup(dispose)

  // The tile's media source, derived and never stored (lib/tileRung): the
  // held auth frame, else the live MJPEG rung, else the cache-busted
  // snapshot. It only READS the primitives the writers set — the wave-6
  // revoke discipline is untouched (revocation invalidates the browser
  // resource, not the string read here), and handleImgError/handleImgLoad
  // below keep reading frameUrl()/mode() directly.
  const rung = createMemo(() => tileRung(frameUrl(), mode(), tick(), getCamera()))
  const badge = createMemo(() => tileBadgeKind(status(), mode()))

  function startEdit() {
    if (isReadOnly()) return
    const cam = getCamera()
    setEditName(cam.name)
    setEditUrl(cam.baseUrl)
    setEditAuthKind(cam.auth?.kind ?? 'none')
    setEditToken(cam.auth?.kind === 'token' ? cam.auth.token : '')
    setEditUser(cam.auth?.kind === 'basic' ? cam.auth.username : '')
    setEditPass(cam.auth?.kind === 'basic' ? cam.auth.password : '')
    setEditRefreshMs(tileRefreshMs(cam))
    setEditError('')
    setEditing(true)
  }

  function editedCredentials(): CameraCredentials | undefined {
    if (editAuthKind() === 'token') {
      const token = editToken().trim()
      return token ? { kind: 'token', token } : undefined
    }
    if (editAuthKind() === 'basic') {
      const username = editUser().trim()
      return username ? { kind: 'basic', username, password: editPass() } : undefined
    }
    return undefined
  }

  function saveEdit() {
    if (isReadOnly()) return
    const normalized = normalizeBaseUrl(editUrl())
    if (!normalized) {
      setEditError(t('multicam.invalidUrl'))
      return
    }
    options.onUpdate(getCamera().id, {
      name: editName().trim() || hostLabel(normalized),
      baseUrl: normalized,
      auth: editedCredentials(),
      refreshMs: editRefreshMs(),
    })
    setEditing(false)
  }

  function toggleMode() {
    if (isReadOnly() || getCamera().auth) return // snapshot-only, see above
    const next: TileMode = mode() === 'snapshot' ? 'live' : 'snapshot'
    setStatus('loading')
    setLiveBroken(false)
    setFrameUrl(null)
    setMode(next)
    options.onUpdate(getCamera().id, { mode: next })
  }

  function remove() {
    if (isReadOnly()) return
    options.onRemove(getCamera().id)
  }

  function handleImgError() {
    // A failed object URL just re-runs the next fetch tick.
    if (frameUrl()) {
      setFrameUrl(null)
      return
    }
    // The MJPEG rung is best-effort: when it fails, retry via the
    // snapshot rung this session; only a failing snapshot marks the
    // tile offline.
    if (mode() === 'live' && !liveBroken()) {
      setLiveBroken(true)
      setMode('snapshot')
      return
    }
    setStatus('offline')
  }

  function handleImgLoad() {
    setStatus('online')
  }

  const captureStatus: Accessor<CaptureStatus | undefined> = () => options.captureStatus?.()
  const captureLabel = createMemo(() => {
    switch (captureStatus()) {
      case 'sending': return t('multicam.capturing')
      case 'sent': return t('multicam.capture.sent')
      case 'failed': return t('multicam.capture.failed')
      default: return null
    }
  })

  return {
    mode,
    status,
    badge,
    badgeKind: badge,
    frameUrl,
    rung,
    tileImgRef,
    liveBroken,
    editing,
    setEditing,
    editName, setEditName,
    editUrl, setEditUrl,
    editAuthKind, setEditAuthKind,
    editToken, setEditToken,
    editUser, setEditUser,
    editPass, setEditPass,
    editRefreshMs, setEditRefreshMs,
    editError, setEditError,
    captureStatus,
    captureLabel,
    toggleMode,
    startEdit,
    saveEdit,
    cancelEdit: () => setEditing(false),
    remove,
    handleImgError,
    handleImgLoad,
    dispose,
  }
}

export interface MultiCamDeckOptions {
  /** Absent on the classic skin; the next panel gates every write on it. */
  readOnly?: Accessor<boolean>
}

export interface MultiCamDeck {
  cameras: Accessor<SavedCamera[]>
  hydrated: Accessor<boolean>
  capturing: Accessor<boolean>
  /** Per-camera outcome of the last "Capture all" volley, by camera id. */
  results: Accessor<Record<string, CaptureStatus>>
  captureResults: Accessor<Record<string, CaptureStatus>>
  name: Accessor<string>
  setName: Setter<string>
  url: Accessor<string>
  setUrl: Setter<string>
  formError: Accessor<string>
  setFormError: Setter<string>
  /**
   * Add a camera: with a form event it submits the add form's name/url
   * signals (and clears them on success); with an entry it adds that entry
   * directly. Returns whether the entry was added.
   */
  add: (input?: Event | { name?: string; baseUrl: string }) => boolean
  addCamera: (event?: Event) => boolean
  addEntry: (entry: { name?: string; baseUrl: string }) => boolean
  /** The raw list patch both skins' `update` ran (persist-on-write, readOnly-gated). */
  update: (patch: (current: SavedCamera[]) => SavedCamera[]) => void
  updateCamera: (id: string, patch: CameraPatch) => void
  remove: (id: string) => void
  captureAll: () => Promise<void>
  /** The "Live all"/"Snapshots all" switch. */
  toggleAll: () => void
  toggleAllMode: () => void
  /** What the global switch would do next (its button label). */
  nextGlobalMode: Accessor<TileMode>
}

/**
 * The deck behind both skins: the persisted camera list ({id, name, baseUrl,
 * mode?, auth?, refreshMs?} in localStorage, additive shape via
 * lib/multicamStorage), the add form, and the "Capture all" volley that
 * POSTs the capture route on every camera with its credentials.
 */
export function createMultiCamDeck(options: MultiCamDeckOptions = {}): MultiCamDeck {
  const isReadOnly = () => options.readOnly?.() ?? false
  const [cameras, setCameras] = createSignal<SavedCamera[]>([])
  const [hydrated, setHydrated] = createSignal(false)
  const [capturing, setCapturing] = createSignal(false)
  const [captureResults, setCaptureResults] = createSignal<Record<string, CaptureStatus>>({})
  const [name, setName] = createSignal('')
  const [url, setUrl] = createSignal('')
  const [formError, setFormError] = createSignal('')

  function update(patch: (current: SavedCamera[]) => SavedCamera[]) {
    if (isReadOnly()) return
    setCameras((current) => {
      const next = patch(current)
      persistCameras(next)
      return next
    })
  }

  function updateCamera(id: string, patch: CameraPatch) {
    update((current) => current.map((c) => (c.id === id ? { ...c, ...patch } : c)))
  }

  function remove(id: string) {
    update((current) => current.filter((c) => c.id !== id))
  }

  function addEntry(entry: { name?: string; baseUrl: string }): boolean {
    if (isReadOnly()) return false
    const normalized = normalizeBaseUrl(entry.baseUrl)
    if (!normalized) {
      setFormError(t('multicam.invalidUrl'))
      return false
    }
    if (cameras().some((c) => c.baseUrl === normalized)) {
      setFormError(t('multicam.dupUrl'))
      return false
    }
    setFormError('')
    update((current) => [
      ...current,
      { id: `cam-${newId()}`, name: entry.name?.trim() || hostLabel(normalized), baseUrl: normalized },
    ])
    return true
  }

  function addCamera(event?: Event): boolean {
    event?.preventDefault()
    if (isReadOnly()) return false
    if (!addEntry({ name: name(), baseUrl: url() })) return false
    setName('')
    setUrl('')
    return true
  }

  function add(input?: Event | { name?: string; baseUrl: string }): boolean {
    if (input && typeof input === 'object' && 'baseUrl' in input) return addEntry(input)
    return addCamera(input as Event | undefined)
  }

  // The volley's 'sending'/'sent'/'failed' badges clear themselves 4 s after
  // the volley lands — but exactly one reset may be pending: a volley
  // started while a previous reset is pending cancels it first, or the old
  // timer would wipe the new volley's 'sending' badges mid-flight. Unmount
  // cancels the timer with the rest of the card.
  let captureResetTimer: ReturnType<typeof setTimeout> | null = null
  onCleanup(() => { if (captureResetTimer) clearTimeout(captureResetTimer) })

  /**
   * POST /api/capture on every camera with its credentials. The
   * readable rung (cors mode) only succeeds against servers that send CORS
   * headers — today's builds don't, so the rejection falls back to an
   * opaque no-cors fire (the request still reaches the camera and triggers
   * the capture; the outcome is just unverifiable from the browser).
   */
  async function captureAll() {
    if (isReadOnly() || capturing()) return
    const targets = [...cameras()]
    if (targets.length === 0) return
    // A newer volley supersedes the previous one's pending reset — but a
    // volley that never starts (guard clauses above) must leave it alone,
    // or the previous volley's badges would never clear.
    if (captureResetTimer) clearTimeout(captureResetTimer)
    setCapturing(true)
    setCaptureResults(Object.fromEntries(targets.map((c) => [c.id, 'sending' as CaptureStatus])))
    await Promise.all(targets.map(async (cam) => {
      const req = captureRequest(cam)
      let outcome: CaptureStatus
      try {
        const res = await fetch(req.url, { method: 'POST', headers: req.headers })
        outcome = res.ok ? 'sent' : 'failed'
      } catch {
        try {
          await fetch(req.url, { method: 'POST', mode: 'no-cors' })
          outcome = 'sent'
        } catch {
          outcome = 'failed'
        }
      }
      setCaptureResults((current) => ({ ...current, [cam.id]: outcome }))
    }))
    setCapturing(false)
    captureResetTimer = setTimeout(() => setCaptureResults({}), 4000)
  }

  function toggleAll() {
    update((current) => withMode(current, computeNextGlobalMode(current)))
  }

  onMount(() => {
    setCameras(loadCameras())
    setHydrated(true)
  })

  const nextGlobalModeAccessor = createMemo(() => computeNextGlobalMode(cameras()))

  return {
    cameras,
    hydrated,
    capturing,
    results: captureResults,
    captureResults,
    name, setName,
    url, setUrl,
    formError, setFormError,
    add,
    addCamera,
    addEntry,
    update,
    updateCamera,
    remove,
    captureAll,
    toggleAll,
    toggleAllMode: toggleAll,
    nextGlobalMode: nextGlobalModeAccessor,
  }
}
