import { For, Show } from 'solid-js'
import type { SavedCamera } from '../../../../../lib/multicamStorage'
import {
  REFRESH_CHOICES,
  createCameraTile,
  createMultiCamDeck,
  type CameraPatch,
  type CaptureStatus,
} from '../../../../../hooks/useMultiCam'
import { t, tCount } from '../../../../../lib/i18n'
import { Panel, FieldRow, TextInput, Button } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'

/**
 * Known limitation: browsers cannot browse mDNS (.local) names, so remote
 * camera URLs are manual entries — e.g. http://192.168.1.55:8080 (the URL
 * shown on each phone's Connect sheet).
 *
 * Behavior lives in hooks/useMultiCam (createCameraTile/createMultiCamDeck,
 * the useCameraControls factory pattern); this file is the next thin skin —
 * the kit Panel chrome around the classic multicam-* tile markup. The tile
 * <img> is wired to tileImgRef here too: dispose/unmount clears its src in
 * BOTH skins (issue #38 — the classic fix this panel had dropped).
 */

/**
 * One camera tile: name/status badge over an auto-refreshing snapshot (or
 * the live MJPEG stream), with the refresh period configurable per tile.
 * Credential-free tiles render a plain <img> (no CORS involved — works
 * against today's servers); tiles with credentials fetch their frames with
 * auth headers and render the blob, because <img> tags cannot send headers.
 * A credential-holding MJPEG stream never completes, so those tiles are
 * snapshot-only. Errors mark the tile offline and hint at auth.
 *
 * The tile's internals (media rungs, badges, inline edit form) keep the
 * classic multicam-* markup verbatim — only the card wrapper moved onto the
 * kit Panel.
 */
function CameraTile(props: {
  camera: SavedCamera
  onRemove: (id: string) => void
  onUpdate: (id: string, patch: CameraPatch) => void
  captureStatus: () => CaptureStatus | undefined
  readOnly: () => boolean
}) {
  const readOnly = () => props.readOnly()
  const tile = createCameraTile(() => props.camera, {
    readOnly: props.readOnly,
    onRemove: (id) => props.onRemove(id),
    onUpdate: (id, patch) => props.onUpdate(id, patch),
    captureStatus: props.captureStatus,
  })

  return (
    <div
      class="multicam-tile"
      classList={{
        'multicam-tile-offline': tile.status() === 'offline',
        // The active camera: cyan edge on the faceplate (views/cards.css).
        'multicam-tile-live': tile.mode() === 'live' && tile.status() !== 'offline',
      }}
    >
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
              disabled={readOnly()}
              onInput={(e) => { if (!readOnly()) tile.setEditName(e.currentTarget.value) }}
            />
            <input
              class="field-input multicam-edit-input"
              type="text"
              placeholder="http://192.168.1.55:8080"
              value={tile.editUrl()}
              disabled={readOnly()}
              onInput={(e) => { if (!readOnly()) tile.setEditUrl(e.currentTarget.value) }}
            />
            <div class="multicam-edit-row">
              <label class="multicam-edit-label" for={`multicam-auth-${props.camera.id}`}>{t('multicam.edit.auth')}</label>
              <select
                id={`multicam-auth-${props.camera.id}`}
                class="field-select multicam-edit-select"
                value={tile.editAuthKind()}
                disabled={readOnly()}
                onChange={(e) => { if (!readOnly()) tile.setEditAuthKind(e.currentTarget.value as 'none' | 'token' | 'basic') }}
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
                disabled={readOnly()}
                onInput={(e) => { if (!readOnly()) tile.setEditToken(e.currentTarget.value) }}
              />
            </Show>
            <Show when={tile.editAuthKind() === 'basic'}>
              <input
                class="field-input multicam-edit-input"
                type="text"
                placeholder={t('multicam.edit.userPlaceholder')}
                autocomplete="off"
                value={tile.editUser()}
                disabled={readOnly()}
                onInput={(e) => { if (!readOnly()) tile.setEditUser(e.currentTarget.value) }}
              />
              <input
                class="field-input multicam-edit-input"
                type="password"
                placeholder={t('multicam.edit.passPlaceholder')}
                autocomplete="off"
                value={tile.editPass()}
                disabled={readOnly()}
                onInput={(e) => { if (!readOnly()) tile.setEditPass(e.currentTarget.value) }}
              />
            </Show>
            <div class="multicam-edit-row">
              <label class="multicam-edit-label" for={`multicam-refresh-${props.camera.id}`}>{t('multicam.edit.refresh')}</label>
              <select
                id={`multicam-refresh-${props.camera.id}`}
                class="field-select multicam-edit-select"
                value={String(tile.editRefreshMs())}
                disabled={readOnly()}
                onChange={(e) => { if (!readOnly()) tile.setEditRefreshMs(Number(e.currentTarget.value)) }}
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
              <Button size="sm" variant="ghost" onClick={tile.saveEdit} disabled={readOnly()}>
                {t('common.save')}
              </Button>
              <Button size="sm" variant="ghost" onClick={tile.cancelEdit}>
                {t('common.cancel')}
              </Button>
            </div>
          </div>
        }>
          <span class="multicam-tile-name" title={`${props.camera.name} — ${props.camera.baseUrl}`}>{props.camera.name}</span>
          <div class="multicam-tile-actions">
            <button
              type="button"
              class="multicam-mini-btn"
              disabled={!!props.camera.auth || readOnly()}
              data-tooltip={props.camera.auth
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
              data-tooltip={t('multicam.tile.dashboardTitle')}
            >
              {t('multicam.tile.dashboard')}
            </a>
            <button type="button" class="multicam-mini-btn" data-tooltip={t('multicam.tile.editTitle')} onClick={tile.startEdit} disabled={readOnly()}>
              {t('multicam.tile.edit')}
            </button>
            <button
              type="button"
              class="multicam-mini-btn multicam-mini-btn-danger"
              data-tooltip={t('multicam.tile.removeTitle')}
              disabled={readOnly()}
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
 * Multi-camera view of several LensCast phones, ported from the classic
 * MultiCamCard onto the kit Panel: {id, name, baseUrl, mode?, auth?,
 * refreshMs?} entries persisted in localStorage (shape kept additive —
 * older saves keep loading, parsed by lib/multicamStorage), rendered as a
 * tile grid of snapshots or live MJPEG streams with per-tile toggles, a
 * global "Live all" switch, per-camera optional credentials (stored in plain
 * text — the edit form warns), and a "Capture all" volley that POSTs the
 * capture route on every camera with its credentials. The tiles keep the
 * classic multicam-* markup; the card chrome and buttons are the kit's.
 */
export default function MultiCamPanel() {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const deck = createMultiCamDeck({ readOnly })

  return (
    <Panel title={t('multicam.title')}>
      <SettingItem id="multicam.list">
      <FieldRow label={tCount('multicam.count', deck.cameras().length)}>
        <div class="nx-deterrence">
          <Button
            size="sm"
            variant="ghost"
            disabled={readOnly() || deck.cameras().length === 0 || deck.capturing()}
            tooltip={t('multicam.captureAllTitle')}
            onClick={() => { if (!readOnly()) void deck.captureAll() }}
          >
            {deck.capturing() ? t('multicam.capturing') : t('multicam.captureAll')}
          </Button>
          <Button
            size="sm"
            variant="ghost"
            disabled={readOnly() || deck.cameras().length === 0}
            tooltip={t('multicam.toggleAllTitle')}
            onClick={() => { if (!readOnly()) deck.toggleAll() }}
          >
            {deck.nextGlobalMode() === 'live' ? t('multicam.liveAll') : t('multicam.snapshotsAll')}
          </Button>
        </div>
      </FieldRow>
      <div class="nx-banner nx-banner-neutral" role="note">
        <span>{t('multicam.desc')}</span>
      </div>

      <Show when={deck.hydrated() && deck.cameras().length > 0}>
        <div class="multicam-grid">
          <For each={deck.cameras()}>
            {(camera) => (
              <CameraTile
                camera={camera}
                captureStatus={() => deck.results()[camera.id]}
                readOnly={readOnly}
                onRemove={(id) => { if (!readOnly()) deck.remove(id) }}
                onUpdate={(id, patch) => { if (!readOnly()) deck.updateCamera(id, patch) }}
              />
            )}
          </For>
        </div>
      </Show>

      <form class="multicam-add-form" onSubmit={(e) => deck.addCamera(e)}>
        <TextInput
          class="multicam-add-name"
          type="text"
          placeholder={t('multicam.namePlaceholder')}
          value={deck.name()}
          disabled={readOnly()}
          onInput={(v) => { if (!readOnly()) deck.setName(v) }}
          ariaLabel={t('multicam.namePlaceholder')}
        />
        <TextInput
          class="multicam-add-url"
          mono
          type="text"
          placeholder="http://192.168.1.55:8080"
          value={deck.url()}
          disabled={readOnly()}
          onInput={(v) => { if (!readOnly()) deck.setUrl(v) }}
          ariaLabel="http://192.168.1.55:8080"
        />
        <Button type="submit" size="sm" variant="primary" disabled={readOnly()}>
          {t('multicam.add')}
        </Button>
      </form>
      <Show when={deck.formError()}>
        <div class="nx-banner nx-banner-danger" role="alert">{deck.formError()}</div>
      </Show>
      </SettingItem>
    </Panel>
  )
}
