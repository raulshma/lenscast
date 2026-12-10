// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import type { SavedCamera } from '../lib/multicamStorage'
import {
  createCameraTile,
  createMultiCamDeck,
  type CameraTile,
  type CameraTileOptions,
} from './useMultiCam'
import { t } from '../lib/i18n'

/**
 * The shared multi-cam behavior (the useCameraControls factory pattern):
 * tile dispose clears the <img> src in BOTH skins' wiring (issue #38 — the
 * classic fix the next panel had dropped), the rung/badge ladder reads
 * through the factory, and the deck hydrates/persists/adds/captures once.
 */

const PLAIN: SavedCamera = { id: 'cam-1', name: 'Front door', baseUrl: 'http://192.168.1.55:8080' }
const LIVE: SavedCamera = { ...PLAIN, mode: 'live' }
const TOKEN: SavedCamera = { ...PLAIN, auth: { kind: 'token', token: 'secret-token' } }

type TileOverrides = Partial<CameraTileOptions>

function mountTile(camera: SavedCamera, overrides: TileOverrides = {}) {
  const onRemove = overrides.onRemove ?? vi.fn()
  const onUpdate = overrides.onUpdate ?? vi.fn()
  let tile!: CameraTile
  const view = render(() => {
    tile = createCameraTile(camera, {
      onRemove,
      onUpdate,
      captureStatus: overrides.captureStatus ?? (() => undefined),
      readOnly: overrides.readOnly,
    })
    return (
      <img
        ref={tile.tileImgRef}
        class="tile-img"
        src={tile.rung().url}
        alt=""
        onError={tile.handleImgError}
        onLoad={tile.handleImgLoad}
      />
    )
  })
  return {
    tile: () => tile,
    onRemove,
    onUpdate,
    img: () => view.container.querySelector('img') as HTMLImageElement,
    unmount: view.unmount,
  }
}

function mountDeck(readOnly?: () => boolean) {
  let deck!: ReturnType<typeof createMultiCamDeck>
  const view = render(() => {
    deck = createMultiCamDeck({ readOnly })
    return <div data-testid="count">{deck.cameras().length}</div>
  })
  return { deck: () => deck, view }
}

beforeEach(() => {
  localStorage.clear()
})

afterEach(() => {
  cleanup()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
  delete (URL as unknown as Record<string, unknown>).createObjectURL
  delete (URL as unknown as Record<string, unknown>).revokeObjectURL
})

describe('createCameraTile rungs and status', () => {
  it('snapshot tile: snapshot rung, loading → online → offline on load/error', () => {
    const { tile } = mountTile(PLAIN)
    expect(tile().mode()).toBe('snapshot')
    expect(tile().rung()).toEqual({ kind: 'snapshot', url: 'http://192.168.1.55:8080/snapshot?t=0' })
    expect(tile().badge()).toBe('loading')

    tile().handleImgLoad()
    expect(tile().status()).toBe('online')
    expect(tile().badge()).toBe('online')

    tile().handleImgError()
    expect(tile().status()).toBe('offline')
    expect(tile().badge()).toBe('offline')
  })

  it('live tile: MJPEG rung, and a failed live load demotes to snapshots this session', () => {
    const { tile } = mountTile(LIVE)
    expect(tile().mode()).toBe('live')
    expect(tile().rung()).toEqual({ kind: 'live', url: 'http://192.168.1.55:8080/stream' })

    tile().handleImgLoad()
    expect(tile().badge()).toBe('live')

    tile().handleImgError()
    expect(tile().mode()).toBe('snapshot')
    expect(tile().liveBroken()).toBe(true)
    // Still online from the load — now read on the snapshot rung.
    expect(tile().badge()).toBe('online')
  })

  it('toggleMode flips and reports through onUpdate; credential tiles are snapshot-locked', () => {
    const plain = mountTile(PLAIN)
    plain.tile().toggleMode()
    expect(plain.onUpdate).toHaveBeenCalledWith('cam-1', { mode: 'live' })
    expect(plain.tile().mode()).toBe('live')

    const token = mountTile(TOKEN)
    token.tile().toggleMode()
    expect(token.onUpdate).not.toHaveBeenCalled()
    expect(token.tile().mode()).toBe('snapshot')
  })

  it('readOnly gates toggle/edit/remove in the factory (the next panel contract)', () => {
    const { tile, onUpdate, onRemove } = mountTile(PLAIN, { readOnly: () => true })
    tile().toggleMode()
    tile().startEdit()
    tile().remove()
    expect(onUpdate).not.toHaveBeenCalled()
    expect(onRemove).not.toHaveBeenCalled()
    expect(tile().editing()).toBe(false)
    expect(tile().mode()).toBe('snapshot')
  })
})

describe('createCameraTile edit form', () => {
  it('saveEdit refuses an invalid URL visibly and persists a normalized entry on success', () => {
    const { tile, onUpdate } = mountTile(PLAIN)
    tile().startEdit()
    expect(tile().editing()).toBe(true)

    tile().setEditUrl('ftp://not-a-camera')
    tile().saveEdit()
    expect(tile().editError()).toBe(t('multicam.invalidUrl'))
    expect(onUpdate).not.toHaveBeenCalled()
    expect(tile().editing()).toBe(true)

    tile().setEditUrl('http://192.168.1.60:8080/some/path?x=1')
    tile().setEditName('  ')
    tile().saveEdit()
    expect(onUpdate).toHaveBeenCalledWith('cam-1', {
      name: '192.168.1.60:8080',
      baseUrl: 'http://192.168.1.60:8080',
      auth: undefined,
      refreshMs: 5000,
    })
    expect(tile().editing()).toBe(false)
  })
})

describe('createCameraTile teardown (issue #38)', () => {
  it('dispose clears the tile <img> src', () => {
    const { tile, img } = mountTile(PLAIN)
    expect(img().getAttribute('src')).toContain('/snapshot')
    tile().dispose()
    expect(img().getAttribute('src')).toBeNull()
  })

  it('unmount clears the tile <img> src (the next-panel zombie-load regression)', () => {
    const { img, unmount } = mountTile(LIVE)
    const el = img()
    expect(el.getAttribute('src')).toContain('/stream')
    unmount()
    expect(el.getAttribute('src')).toBeNull()
  })

  it('the auth-frame fetch lands a blob frame, and dispose revokes it', async () => {
    const createObjectURL = vi.fn(() => 'blob:fake-frame')
    const revokeObjectURL = vi.fn()
    ;(URL as unknown as Record<string, unknown>).createObjectURL = createObjectURL
    ;(URL as unknown as Record<string, unknown>).revokeObjectURL = revokeObjectURL
    const fetchMock = vi.fn(async () => ({
      ok: true,
      blob: async () => new Blob(['jpeg'], { type: 'image/jpeg' }),
    }))
    vi.stubGlobal('fetch', fetchMock)

    const { tile } = mountTile(TOKEN)
    await vi.waitFor(() => expect(tile().frameUrl()).toBe('blob:fake-frame'))
    expect(fetchMock).toHaveBeenCalledWith(
      'http://192.168.1.55:8080/snapshot?t=0&token=secret-token',
      expect.objectContaining({ mode: 'cors' }),
    )
    expect(tile().rung()).toEqual({ kind: 'auth-frame', url: 'blob:fake-frame' })

    tile().dispose()
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:fake-frame')
    expect(tile().frameUrl()).toBeNull()
  })
})

describe('createMultiCamDeck', () => {
  const seed = () => {
    localStorage.setItem('lenscast.multicam.cameras', JSON.stringify([
      { id: 'cam-1', name: 'Front door', baseUrl: 'http://192.168.1.55:8080' },
    ]))
  }

  it('hydrates from localStorage on mount', () => {
    seed()
    const { deck } = mountDeck()
    expect(deck().hydrated()).toBe(true)
    expect(deck().cameras()).toEqual([
      { id: 'cam-1', name: 'Front door', baseUrl: 'http://192.168.1.55:8080' },
    ])
  })

  it('addEntry validates, dedupes, persists and mints ids; update/remove persist too', () => {
    const { deck } = mountDeck()

    expect(deck().addEntry({ baseUrl: 'ftp://nope' })).toBe(false)
    expect(deck().formError()).toBe(t('multicam.invalidUrl'))

    expect(deck().addEntry({ name: 'Porch', baseUrl: 'http://192.168.1.55:8080' })).toBe(true)
    const [added] = deck().cameras()
    expect(added.name).toBe('Porch')
    expect(added.id).toMatch(/^cam-/)
    expect(JSON.parse(localStorage.getItem('lenscast.multicam.cameras')!)).toEqual([added])

    expect(deck().addEntry({ baseUrl: 'http://192.168.1.55:8080' })).toBe(false)
    expect(deck().formError()).toBe(t('multicam.dupUrl'))

    // The form-submit alias shares the same validation and clears the form.
    deck().setUrl('http://192.168.1.61:8080')
    expect(deck().addCamera()).toBe(true)
    expect(deck().url()).toBe('')
    expect(deck().cameras()).toHaveLength(2)

    deck().updateCamera(added.id, { mode: 'live' })
    expect(deck().cameras().find((c) => c.id === added.id)?.mode).toBe('live')

    deck().remove(added.id)
    expect(deck().cameras().map((c) => c.id)).not.toContain(added.id)
    expect(JSON.parse(localStorage.getItem('lenscast.multicam.cameras')!)).toHaveLength(1)
  })

  it('toggleAll flips every tile to the next global mode', () => {
    seed()
    const { deck } = mountDeck()
    expect(deck().nextGlobalMode()).toBe('live')
    deck().toggleAll()
    expect(deck().cameras()[0].mode).toBe('live')
    expect(deck().nextGlobalMode()).toBe('snapshot')
    deck().toggleAll()
    expect(deck().cameras()[0].mode).toBe('snapshot')
  })

  it('captureAll POSTs every camera and records per-tile results', async () => {
    seed()
    const fetchMock = vi.fn(async () => ({ ok: true }))
    vi.stubGlobal('fetch', fetchMock)
    const { deck } = mountDeck()

    await deck().captureAll()
    expect(fetchMock).toHaveBeenCalledWith('http://192.168.1.55:8080/api/capture', {
      method: 'POST',
      headers: {},
    })
    expect(deck().results()).toEqual({ 'cam-1': 'sent' })
    expect(deck().capturing()).toBe(false)
  })

  it('readOnly freezes every deck write', () => {
    seed()
    const { deck } = mountDeck(() => true)
    deck().updateCamera('cam-1', { mode: 'live' })
    deck().remove('cam-1')
    deck().toggleAll()
    expect(deck().addEntry({ baseUrl: 'http://192.168.1.70:8080' })).toBe(false)
    expect(deck().cameras()).toEqual([
      { id: 'cam-1', name: 'Front door', baseUrl: 'http://192.168.1.55:8080' },
    ])
  })
})
