import { For, Show } from 'solid-js'
import SettingsCard from './SettingsCard'
import type { SavedCamera } from '../lib/multicamStorage'
import {
  REFRESH_CHOICES,
  createCameraTile,
  createMultiCamDeck,
  type CameraPatch,
  type CaptureStatus,
} from '../hooks/useMultiCam'
import { t, tCount } from '../lib/i18n'

/**
 * Known limitation: browsers cannot browse mDNS (.local) names, so remote
 * camera URLs are manual entries — e.g. http://192.168.1.55:8080 (the URL
 * shown on each phone's Connect sheet).
 *
 * Behavior lives in hooks/useMultiCam (createCameraTile/createMultiCamDeck,
 * the useCameraControls factory pattern); this file is the classic thin
 * skin — multicam-* markup only.
 */

/**
 * One camera tile: name/status badge over an auto-refreshing snapshot (or
 * the live MJPEG stream), with the refresh period configurable per tile.
 * Credential-free tiles render a plain <img> (no CORS involved — works
 * against today's servers); tiles with credentials fetch their frames with
 * auth headers and render the blob, because <img> tags cannot send headers.
 * A credential-holding MJPEG stream never completes, so those tiles are
 * snapshot-only. Errors mark the tile offline and hint at auth.
 */
function CameraTile(props: {
  camera: SavedCamera
  onRemove: (id: string) => void
  onUpdate: (id: string, patch: CameraPatch) => void
  captureStatus: () => CaptureStatus | undefined
}) {
  const tile = createCameraTile(() => props.camera, {
    onRemove: (id) => props.onRemove(id),
    onUpdate: (id, patch) => props.onUpdate(id, patch),
    captureStatus: props.captureStatus,
  })

  return (
    <div class="multicam-tile" classList={{ 'multicam-tile-offline': tile.status() === 'offline' }}>
      <div class="multicam-tile-media">
        <img
          ref={tile.tileImgRef}
          class="multicam-tile-img"
          alt={t('multicam.previewAlt', { name: props.camera.name })}
          src={tile.rung().url}
          loading="lazy"
          onError={tile.handleImgError}
          onLoad={tile.handleImgLoad}
        />
        {/* The stylesheet has no .multicam-badge-loading rule: a loading
            tile has always carried the offline badge styling while its text
            shows the '…' placeholder — the class map below keeps that. */}
        <span
          class={`multicam-badge multicam-badge-${tile.badge() === 'loading' ? 'offline' : tile.badge()}`}
        >
          {tile.badge() === 'live'
            ? t('multicam.tile.live')
            : tile.badge() === 'online' ? t('multicam.tile.online')
            : tile.badge() === 'offline' ? t('multicam.tile.offline') : '…'}
        </span>
        <Show when={tile.captureLabel()}>
          <span class={`multicam-badge multicam-capture-badge multicam-capture-${tile.captureStatus()}`}>
            {tile.captureLabel()}
          </span>
        </Show>
      </div>
      <div class="multicam-tile-bar">
        <Show when={!tile.editing()} fallback={
          <div class="multicam-edit-form">
            <input
              class="field-input multicam-edit-input"
              type="text"
              placeholder={t('multicam.edit.name')}
              value={tile.editName()}
              onInput={(e) => tile.setEditName(e.currentTarget.value)}
            />
            <input
              class="field-input multicam-edit-input"
              type="text"
              placeholder="http://192.168.1.55:8080"
              value={tile.editUrl()}
              onInput={(e) => tile.setEditUrl(e.currentTarget.value)}
            />
            <div class="multicam-edit-row">
              <label class="multicam-edit-label" for={`multicam-auth-${props.camera.id}`}>{t('multicam.edit.auth')}</label>
              <select
                id={`multicam-auth-${props.camera.id}`}
                class="field-select multicam-edit-select"
                value={tile.editAuthKind()}
                onChange={(e) => tile.setEditAuthKind(e.currentTarget.value as 'none' | 'token' | 'basic')}
              >
                <option value="none">{t('multicam.edit.authNone')}</option>
                <option value="token">{t('multicam.edit.authToken')}</option>
                <option value="basic">{t('multicam.edit.authBasic')}</option>
              </select>
            </div>
            <Show when={tile.editAuthKind() === 'token'}>
              <input
                class="field-input multicam-edit-input"
                type="password"
                placeholder={t('multicam.edit.tokenPlaceholder')}
                autocomplete="off"
                value={tile.editToken()}
                onInput={(e) => tile.setEditToken(e.currentTarget.value)}
              />
            </Show>
            <Show when={tile.editAuthKind() === 'basic'}>
              <input
                class="field-input multicam-edit-input"
                type="text"
                placeholder={t('multicam.edit.userPlaceholder')}
                autocomplete="off"
                value={tile.editUser()}
                onInput={(e) => tile.setEditUser(e.currentTarget.value)}
              />
              <input
                class="field-input multicam-edit-input"
                type="password"
                placeholder={t('multicam.edit.passPlaceholder')}
                autocomplete="off"
                value={tile.editPass()}
                onInput={(e) => tile.setEditPass(e.currentTarget.value)}
              />
            </Show>
            <div class="multicam-edit-row">
              <label class="multicam-edit-label" for={`multicam-refresh-${props.camera.id}`}>{t('multicam.edit.refresh')}</label>
              <select
                id={`multicam-refresh-${props.camera.id}`}
                class="field-select multicam-edit-select"
                value={String(tile.editRefreshMs())}
                onChange={(e) => tile.setEditRefreshMs(Number(e.currentTarget.value))}
              >
                <For each={REFRESH_CHOICES}>
                  {(ms) => <option value={String(ms)}>{ms === 5000 ? t('multicam.refresh.default') : `${ms / 1000} s`}</option>}
                </For>
              </select>
            </div>
            <Show when={tile.editAuthKind() !== 'none'}>
              <div class="multicam-auth-warning" role="note">
                {t('multicam.edit.credsWarning')}
              </div>
            </Show>
            <Show when={tile.editError()}>
              <span class="multicam-form-error">{tile.editError()}</span>
            </Show>
            <div class="multicam-edit-actions">
              <button type="button" class="action-btn action-btn-ghost" onClick={tile.saveEdit}>
                <span>{t('common.save')}</span>
              </button>
              <button type="button" class="action-btn action-btn-ghost" onClick={tile.cancelEdit}>
                <span>{t('common.cancel')}</span>
              </button>
            </div>
          </div>
        }>
          <span class="multicam-tile-name" title={`${props.camera.name} — ${props.camera.baseUrl}`}>{props.camera.name}</span>
          <div class="multicam-tile-actions">
            <button
              type="button"
              class="multicam-mini-btn"
              disabled={!!props.camera.auth}
              title={props.camera.auth
                ? t('multicam.tile.authLive')
                : tile.mode() === 'snapshot' ? t('multicam.tile.toLive') : t('multicam.tile.toSnapshots')}
              onClick={tile.toggleMode}
            >
              {tile.mode() === 'snapshot' ? t('multicam.tile.live') : t('multicam.tile.snapshots')}
            </button>
            <a
              class="multicam-mini-btn"
              href={props.camera.baseUrl}
              target="_blank"
              rel="noopener noreferrer"
              title={t('multicam.tile.dashboardTitle')}
            >
              {t('multicam.tile.dashboard')}
            </a>
            <button type="button" class="multicam-mini-btn" title={t('multicam.tile.editTitle')} onClick={tile.startEdit}>
              {t('multicam.tile.edit')}
            </button>
            <button
              type="button"
              class="multicam-mini-btn multicam-mini-btn-danger"
              title={t('multicam.tile.removeTitle')}
              onClick={tile.remove}
            >
              {t('multicam.tile.remove')}
            </button>
          </div>
        </Show>
      </div>
      <Show when={tile.status() === 'offline'}>
        <div class="multicam-offline-hint">
          {t('multicam.offlineHint')}
        </div>
      </Show>
    </div>
  )
}

/**
 * Multi-camera view of several LensCast phones: {id, name, baseUrl, mode?,
 * auth?, refreshMs?} entries persisted in localStorage (shape kept additive
 * — older saves keep loading, parsed by lib/multicamStorage), rendered as a
 * tile grid of snapshots or live MJPEG streams with per-tile toggles, a
 * global "Live all" switch, per-camera optional credentials (stored in plain
 * text — the edit form warns), and a "Capture all" volley that POSTs the
 * capture route on every camera with its credentials.
 */
export default function MultiCamCard() {
  const deck = createMultiCamDeck()

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <rect x="2" y="3" width="20" height="14" rx="2" />
          <rect x="4" y="19" width="6" height="2" rx="1" />
          <rect x="14" y="19" width="6" height="2" rx="1" />
          <path d="M12 3v14" />
        </svg>
      }
      title={t('multicam.title')}
    >
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{tCount('multicam.count', deck.cameras().length)}</span>
          <div class="flex items-center gap-2">
            <button
              type="button"
              class="action-btn action-btn-ghost"
              disabled={deck.cameras().length === 0 || deck.capturing()}
              title={t('multicam.captureAllTitle')}
              onClick={() => void deck.captureAll()}
            >
              <span>{deck.capturing() ? t('multicam.capturing') : t('multicam.captureAll')}</span>
            </button>
            <button
              type="button"
              class="action-btn action-btn-ghost"
              disabled={deck.cameras().length === 0}
              title={t('multicam.toggleAllTitle')}
              onClick={deck.toggleAll}
            >
              <span>{deck.nextGlobalMode() === 'live' ? t('multicam.liveAll') : t('multicam.snapshotsAll')}</span>
            </button>
          </div>
        </div>
        <div class="status-banner status-banner-info stream-mode-hint" role="note">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('multicam.desc')}</span>
        </div>
      </div>

      <Show when={deck.hydrated() && deck.cameras().length > 0}>
        <div class="multicam-grid">
          <For each={deck.cameras()}>
            {(camera) => (
              <CameraTile
                camera={camera}
                captureStatus={() => deck.results()[camera.id]}
                onRemove={deck.remove}
                onUpdate={deck.updateCamera}
              />
            )}
          </For>
        </div>
      </Show>

      <form class="multicam-add-form" onSubmit={(e) => deck.addCamera(e)}>
        <input
          class="field-input multicam-add-name"
          type="text"
          placeholder={t('multicam.namePlaceholder')}
          value={deck.name()}
          onInput={(e) => deck.setName(e.currentTarget.value)}
        />
        <input
          class="field-input multicam-add-url"
          type="text"
          placeholder="http://192.168.1.55:8080"
          value={deck.url()}
          onInput={(e) => deck.setUrl(e.currentTarget.value)}
        />
        <button type="submit" class="action-btn">
          <span>{t('multicam.add')}</span>
        </button>
      </form>
      <Show when={deck.formError()}>
        <div class="multicam-form-error" role="alert">{deck.formError()}</div>
      </Show>
    </SettingsCard>
  )
}
