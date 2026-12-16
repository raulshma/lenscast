import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  closeMedia,
  fallbackViewerMedia,
  higherOverlayOpen,
  mediaViewerOpen,
  notifyViewerDeleted,
  notifyViewerFavorite,
  openMedia,
  openMediaList,
  registerViewerChangeHandler,
  removeViewerContextItem,
  resolveViewerMedia,
  toViewerMedia,
  trackMediaViewerMount,
  updateViewerContextItem,
  viewerContextItems,
  viewerTarget,
  type ViewerMedia,
  type ViewerTarget,
} from './viewerStore'

const GALLERY_ROW = {
  id: 'clip-1',
  type: 'VIDEO',
  fileName: 'motion_20260909.mp4',
  url: '/api/media/clip-1',
  thumbnailUrl: '/api/media/clip-1/thumbnail',
  downloadUrl: '/api/media/clip-1?download=1',
}

describe('resolveViewerMedia', () => {
  it('a known id keeps the server row (typed, named, thumbnailed)', () => {
    const target: ViewerTarget = { id: 'clip-1' }
    expect(resolveViewerMedia(target, [GALLERY_ROW])).toEqual({
      id: 'clip-1',
      type: 'VIDEO',
      fileName: 'motion_20260909.mp4',
      url: '/api/media/clip-1',
      thumbnailUrl: '/api/media/clip-1/thumbnail',
      downloadUrl: '/api/media/clip-1?download=1',
    })
  })

  it('null when the page does not contain the id — the caller falls back', () => {
    expect(resolveViewerMedia({ id: 'other' }, [GALLERY_ROW])).toBeNull()
  })

  it('degrades field-by-field on a malformed row, keeping the viewer renderable', () => {
    const resolved = resolveViewerMedia(
      { id: 'clip-1', type: 'VIDEO', fileName: 'hint.mp4' },
      [{ id: 'clip-1', type: 'unknown', fileName: 42, url: null, thumbnailUrl: null, downloadUrl: null }],
    )
    expect(resolved).toEqual({
      id: 'clip-1',
      type: 'VIDEO',
      fileName: 'hint.mp4',
      url: '/api/media/clip-1',
      thumbnailUrl: '',
      downloadUrl: '/api/media/clip-1?download=1',
    })
  })

  it('an unknown row type falls back to the target hint, then VIDEO', () => {
    const resolved = resolveViewerMedia({ id: 'clip-1', type: 'PHOTO' }, [
      { ...GALLERY_ROW, type: 'mystery' },
    ])
    expect(resolved?.type).toBe('PHOTO')
    const bare = resolveViewerMedia({ id: 'clip-1' }, [{ ...GALLERY_ROW, type: 'mystery' }])
    expect(bare?.type).toBe('VIDEO')
  })
})

describe('fallbackViewerMedia', () => {
  it('clips from the event feed render as videos on the media route', () => {
    expect(fallbackViewerMedia({ id: 'clip 7', type: 'VIDEO', fileName: 'sound.mp4' })).toEqual({
      id: 'clip 7',
      type: 'VIDEO',
      fileName: 'sound.mp4',
      url: '/api/media/clip%207',
      thumbnailUrl: '',
      downloadUrl: '/api/media/clip%207?download=1',
    })
  })

  it('a bare deep-link target defaults to the video player', () => {
    const media = fallbackViewerMedia({ id: 'x' })
    expect(media.type).toBe('VIDEO')
    expect(media.fileName).toBe('x')
  })
})

describe('toViewerMedia', () => {
  it('maps a gallery row straight onto the viewer view model', () => {
    expect(toViewerMedia(GALLERY_ROW)).toEqual({
      id: 'clip-1',
      type: 'VIDEO',
      fileName: 'motion_20260909.mp4',
      url: '/api/media/clip-1',
      thumbnailUrl: '/api/media/clip-1/thumbnail',
      downloadUrl: '/api/media/clip-1?download=1',
    })
  })

  it('an unexpected type value reads as a video rather than crashing', () => {
    expect(toViewerMedia({ ...GALLERY_ROW, type: 'weird' }).type).toBe('VIDEO')
    expect(toViewerMedia({ ...GALLERY_ROW, type: 'PHOTO' }).type).toBe('PHOTO')
  })

  it('row facts ride along when present and stay absent when not', () => {
    const rich = toViewerMedia({ ...GALLERY_ROW, timestamp: 42, fileSizeBytes: 7, durationMs: 9, favorite: true })
    expect(rich).toMatchObject({ timestamp: 42, fileSizeBytes: 7, durationMs: 9, favorite: true })
    // The old fixture shape (no facts) maps to the old object exactly.
    expect(toViewerMedia(GALLERY_ROW)).toEqual({
      id: 'clip-1',
      type: 'VIDEO',
      fileName: 'motion_20260909.mp4',
      url: '/api/media/clip-1',
      thumbnailUrl: '/api/media/clip-1/thumbnail',
      downloadUrl: '/api/media/clip-1?download=1',
    })
  })
})

describe('viewer navigation context', () => {
  afterEach(() => {
    closeMedia()
    registerViewerChangeHandler(null)
  })

  const row = (id: string): ViewerMedia => ({
    id,
    type: 'PHOTO',
    fileName: `${id}.jpg`,
    url: `/api/media/${id}`,
    thumbnailUrl: `/api/media/${id}/thumbnail`,
    downloadUrl: `/api/media/${id}?download=1`,
    favorite: false,
  })

  it('openMediaList targets the indexed row and keeps the snapshot', () => {
    openMediaList([row('a'), row('b'), row('c')], 1)
    expect(viewerTarget()?.id).toBe('b')
    expect(viewerContextItems().map((i) => i.id)).toEqual(['a', 'b', 'c'])
  })

  it('a singleton open clears any previous context', () => {
    openMediaList([row('a'), row('b')], 0)
    openMedia('x', { type: 'VIDEO' })
    expect(viewerContextItems()).toEqual([])
    expect(viewerTarget()?.id).toBe('x')
  })

  it('closeMedia clears target and context together', () => {
    openMediaList([row('a'), row('b')], 0)
    closeMedia()
    expect(viewerTarget()).toBeNull()
    expect(viewerContextItems()).toEqual([])
  })

  it('removing the open row advances to the item that slid into its place', () => {
    openMediaList([row('a'), row('b'), row('c')], 1)
    removeViewerContextItem('b')
    expect(viewerTarget()?.id).toBe('c')
    expect(viewerContextItems().map((i) => i.id)).toEqual(['a', 'c'])
  })

  it('removing the last open row falls back to the new last item; removing the only row closes', () => {
    openMediaList([row('a'), row('b')], 1)
    removeViewerContextItem('b')
    expect(viewerTarget()?.id).toBe('a')
    removeViewerContextItem('a')
    expect(viewerTarget()).toBeNull()
    expect(viewerContextItems()).toEqual([])
  })

  it('removing a non-open row leaves the target standing', () => {
    openMediaList([row('a'), row('b'), row('c')], 0)
    removeViewerContextItem('c')
    expect(viewerTarget()?.id).toBe('a')
    expect(viewerContextItems().map((i) => i.id)).toEqual(['a', 'b'])
  })

  it('updateViewerContextItem patches one snapshot row', () => {
    openMediaList([row('a'), row('b')], 0)
    updateViewerContextItem('b', { favorite: true })
    expect(viewerContextItems()[1].favorite).toBe(true)
    expect(viewerContextItems()[0].favorite).toBe(false)
  })

  it('the change handler receives deleted and favorite notifications, and unregisters', () => {
    const handler = vi.fn()
    registerViewerChangeHandler(handler)
    notifyViewerDeleted('a')
    notifyViewerFavorite('b', true)
    expect(handler).toHaveBeenCalledWith({ kind: 'deleted', id: 'a' })
    expect(handler).toHaveBeenCalledWith({ kind: 'favorite', id: 'b', favorite: true })

    registerViewerChangeHandler(null)
    handler.mockClear()
    notifyViewerDeleted('a')
    expect(handler).not.toHaveBeenCalled()
  })
})

describe('mediaViewerOpen and higherOverlayOpen', () => {
  afterEach(() => {
    closeMedia()
  })

  it('tracks both store-driven opens and directly mounted viewers (idempotent cleanup)', () => {
    expect(mediaViewerOpen()).toBe(false)
    openMedia('x', { type: 'PHOTO' })
    expect(mediaViewerOpen()).toBe(true)
    closeMedia()
    expect(mediaViewerOpen()).toBe(false)

    const release = trackMediaViewerMount()
    expect(mediaViewerOpen()).toBe(true)
    release()
    release()
    expect(mediaViewerOpen()).toBe(false)
  })

  it('higherOverlayOpen is true for viewer and modal overlays, false for the classic gallery grid', () => {
    // @vitest-environment-note: this test only touches document when present.
    expect(higherOverlayOpen()).toBe(false)
    openMedia('x', { type: 'PHOTO' })
    expect(higherOverlayOpen()).toBe(true)
    closeMedia()
    expect(higherOverlayOpen()).toBe(false)
  })
})
