// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal, type Accessor, type JSX } from 'solid-js'
import type { DetectionEvent } from '../types'
import { en } from '../i18n/en'
import { closeMedia, viewerTarget } from '../lib/viewerStore'
import { InspectorSectionContext } from './next/ui/SettingItem'
import EventFeed from './EventFeed'
import EventLog from './next/views/detection/EventLog'

// The event's photo, in both skins: a linked photo makes the snapshot a way
// into it and adds the row's "View photo" key; a snapshot with no photo
// behind it stays a plain picture; and the row follows the stream when the
// pushed update brings the link. The opening itself is eventPresentation's
// (lib/eventPresentation.test.ts); this file is the rows' wiring of it.
// The event stream is stood in for by a signal each test owns.

const held = vi.hoisted(() => ({ events: null as Accessor<DetectionEvent[]> | null }))

vi.mock('../hooks/useEventStream', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../hooks/useEventStream')>()
  return {
    ...actual,
    useEventStream: () => ({
      events: () => held.events?.() ?? [],
      mode: () => 'live' as const,
      total: () => (held.events?.() ?? []).length,
      unread: () => 0,
      hasMore: () => false,
      loading: () => false,
      loadingMore: () => false,
      error: () => '',
      filters: () => ({
        type: 'all' as const, labels: [], zones: [], readState: 'all' as const,
        gateOutcome: null, hasClip: false, hasPhoto: false, q: '', fromDay: '', toDay: '',
      }),
      setFilters: () => {},
      refresh: async () => {},
      loadOlder: async () => {},
      clear: async () => true,
      ack: async () => true,
      ackMatching: async () => true,
      deleteEvents: async () => true,
    }),
  }
})

const event = (patch: Partial<DetectionEvent> = {}): DetectionEvent => ({
  id: 'e1',
  type: 'motion',
  source: 'camera',
  timestampMs: Date.UTC(2026, 8, 8, 10, 15, 30),
  dispatchedActions: ['photo'],
  zones: [],
  ...patch,
})

const SNAPSHOT = 'QUJD'
const LINKED = { snapshotJpegBase64: SNAPSHOT, photoId: 'photo-1', photoFileName: 'photo-1.jpg' }

const SKINS: {
  name: string
  mount: () => JSX.Element
  thumb: string
  key: string
  /** Next skin: a snapshot with no photo is a button into the detail drawer; classic keeps a plain picture. */
  thumbOpensDetail: boolean
}[] = [
  { name: 'EventFeed (classic)', mount: () => <EventFeed />, thumb: '.event-thumb-btn', key: '.event-clip-btn', thumbOpensDetail: false },
  {
    name: 'EventLog (next)',
    mount: () => (
      <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: () => false }}>
        <EventLog />
      </InspectorSectionContext.Provider>
    ),
    thumb: '.nx-log-thumb-btn',
    key: '.nx-log-clip',
    thumbOpensDetail: true,
  },
]

/** Mount a skin over a stream of [events]; the setter stands in for the next push. */
function mountSkin(mount: () => JSX.Element, events: DetectionEvent[]) {
  const [stream, setStream] = createSignal(events)
  held.events = stream
  render(mount)
  return { setStream }
}

const viewPhotoButtons = () => screen.queryAllByRole<HTMLButtonElement>('button', { name: en['events.viewPhoto'] })

afterEach(() => {
  cleanup()
  closeMedia()
  held.events = null
})

describe.each(SKINS)('$name — the event photo', ({ mount, thumb, key, thumbOpensDetail }) => {
  const mountSkinOver = (events: DetectionEvent[]) => mountSkin(mount, events)

  it('a linked photo makes the snapshot a way into it', () => {
    mountSkinOver([event(LINKED)])
    const button = document.querySelector<HTMLButtonElement>(thumb)!
    expect(button).toBeTruthy()
    expect(button.querySelector('img')!.getAttribute('src')).toBe(`data:image/jpeg;base64,${SNAPSHOT}`)
    expect(button.getAttribute('aria-label')).toBe(en['events.viewPhoto'])

    fireEvent.click(button)
    expect(viewerTarget()).toEqual({ id: 'photo-1', type: 'PHOTO', fileName: 'photo-1.jpg' })
  })

  it("and adds the row's key, named for the file it opens", () => {
    mountSkinOver([event(LINKED)])
    expect(viewPhotoButtons()).toHaveLength(2)
    const rowKey = document.querySelector<HTMLButtonElement>(key)!
    expect(rowKey.textContent?.trim()).toBe(en['events.viewPhoto'])
    const saidName = rowKey.getAttribute('title') ?? rowKey.getAttribute('data-tooltip')
    expect(saidName).toBe('photo-1.jpg')

    fireEvent.click(rowKey)
    expect(viewerTarget()).toEqual({ id: 'photo-1', type: 'PHOTO', fileName: 'photo-1.jpg' })
  })

  it('a snapshot with no photo behind it stays a plain picture', () => {
    mountSkinOver([event({ snapshotJpegBase64: SNAPSHOT })])
    const picture = document.querySelector<HTMLImageElement>('img.event-thumb, img.nx-log-thumb')!
    expect(picture.alt).toBe(en['events.snapshotAlt'].replace('{type}', 'motion'))
    if (thumbOpensDetail) {
      // Next skin: the picture is the way into the detail drawer instead.
      const button = document.querySelector<HTMLButtonElement>(thumb)!
      expect(button).toBeTruthy()
      expect(button.getAttribute('aria-label')).toBe(en['events.viewDetails'])
      expect(picture.closest('button')).toBe(button)
      fireEvent.click(button)
      expect(screen.queryByText(en['events.detailTitle'])).toBeTruthy()
    } else {
      expect(document.querySelector(thumb)).toBeNull()
      expect(document.querySelector(key)).toBeNull()
      expect(picture.closest('button')).toBeNull()
    }
  })

  it('a linked photo with no snapshot still gets its key, and an empty frame', () => {
    mountSkinOver([event({ photoId: 'photo-1', photoFileName: 'photo-1.jpg' })])
    expect(document.querySelector('img.event-thumb, img.nx-log-thumb')).toBeNull()
    expect(document.querySelector('.event-thumb-empty, .nx-log-thumb-empty')).toBeTruthy()
    expect(document.querySelector(thumb)).toBeNull()
    expect(viewPhotoButtons()).toHaveLength(1)
  })

  it('the row follows the stream: the photo arrives by a later push, the row takes it', () => {
    const { setStream } = mountSkinOver([event()])
    expect(viewPhotoButtons()).toHaveLength(0)
    expect(document.querySelector('img.event-thumb, img.nx-log-thumb')).toBeNull()

    setStream([event(LINKED)])
    expect(viewPhotoButtons()).toHaveLength(2)
    expect(document.querySelector<HTMLButtonElement>(thumb)!.querySelector('img')).toBeTruthy()
  })

  it('says nothing of a photo where the event took none', () => {
    mountSkinOver([event({ dispatchedActions: [] })])
    expect(viewPhotoButtons()).toHaveLength(0)
    // Classic adds no key at all; next still offers the Details key (a
    // different button, named for the drawer — not for a photo).
    if (!thumbOpensDetail) expect(document.querySelector(key)).toBeNull()
  })
})
