// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen, waitFor } from '@solidjs/testing-library'
import RecordingTimeline from './RecordingTimeline'
import RecordingTimelinePanel from './next/views/system/cards/RecordingTimelinePanel'
import { localDayWindow, todayKey } from '../lib/timeline'
import { closeMedia, viewerTarget } from '../lib/viewerStore'

/**
 * Both dashboard skins render the shared TimelineTrack: server-resolved
 * `ready` markers are buttons that seek the shared viewer, other
 * statuses stay visible text, kind/label filters narrow the markers,
 * and the zone + verified-audio coverage notes ride along (issue #50).
 */
const apiMock = vi.hoisted(() => ({
  getRecordingSessions: vi.fn(),
  getDetectionEvents: vi.fn(),
}))
vi.mock('../api/client', () => apiMock)

const H = 3_600_000

function serverBody() {
  const win = localDayWindow(todayKey())!
  const start = win.startMs
  return {
    sessions: [
      {
        id: 'sess-1', startMs: start, endMs: start + 5 * H, trigger: 'continuous',
        mediaId: 'clip-1', playbackStartMs: start, hasAudio: true, timingQuality: 'verified',
      },
      {
        id: 'sess-2', startMs: start + 6 * H, endMs: start + 7 * H, trigger: 'continuous',
        mediaId: 'clip-2', playbackStartMs: start + 6 * H, hasAudio: false, timingQuality: 'verified',
      },
    ],
    dayStartMs: start,
    dayEndMs: win.endMs,
    zoneId: 'UTC',
    markers: [
      { id: 'e-ready', type: 'motion', timestampMs: start + 2 * H, labels: ['person'], status: 'ready', mediaId: 'clip-1', offsetMs: 2 * H },
      { id: 'e-gap', type: 'sound', timestampMs: start + 3 * H, labels: ['dog'], status: 'unresolved' },
    ],
  }
}

beforeEach(() => {
  closeMedia()
  apiMock.getRecordingSessions.mockResolvedValue(serverBody())
  apiMock.getDetectionEvents.mockResolvedValue({ events: [], total: 0 })
})
afterEach(() => {
  cleanup()
  closeMedia()
  vi.clearAllMocks()
})

describe('RecordingTimeline (classic skin)', () => {
  it('renders clickable ready markers, the event list, filters and coverage notes', async () => {
    render(() => <RecordingTimeline />)
    await screen.findByText(/Camera time UTC/)
    // Verified-audio coverage over the two sessions.
    expect(screen.getByText(/1 with audio · 1 without audio · 0 unknown/)).toBeTruthy()
    // The ready marker is a button (strip + list); clicking seeks the viewer.
    const win = localDayWindow(todayKey())!
    const buttons = screen.getAllByRole('button', { name: /click to jump to this moment/ })
    expect(buttons.length).toBeGreaterThanOrEqual(1)
    fireEvent.click(buttons[0])
    expect(viewerTarget()).toMatchObject({
      id: 'clip-1',
      seek: { offsetMs: 2 * H, originMs: win.startMs, zoneId: 'UTC' },
    })
    // The gap marker stays visible text with its reason, never a button.
    expect(screen.getByText(/no verified footage/)).toBeTruthy()
    expect(screen.queryByRole('button', { name: /no verified footage/ })).toBeNull()
    // The segment without an audio track reads hatched.
    expect(document.querySelector('.timeline-segment-no-audio')).toBeTruthy()
    // Server markers were authoritative — the events feed was not consulted.
    expect(apiMock.getDetectionEvents).not.toHaveBeenCalled()
  })

  it('label filter chips narrow the marker list', async () => {
    render(() => <RecordingTimeline />)
    await screen.findByText(/Camera time UTC/)
    expect(screen.getByText(/no verified footage/)).toBeTruthy()
    // Filtering to the `dog` label keeps the gap marker, drops the ready one.
    fireEvent.click(screen.getByRole('button', { name: 'dog' }))
    await waitFor(() => expect(screen.queryByRole('button', { name: /click to jump to this moment/ })).toBeNull())
    expect(screen.getByText(/no verified footage/)).toBeTruthy()
    // Coverage (segments) is untouched by the marker filter.
    expect(document.querySelector('.timeline-segment')).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }))
    await waitFor(() => expect(screen.getAllByRole('button', { name: /click to jump to this moment/ }).length).toBeGreaterThanOrEqual(1))
  })

  it('the refresh button re-fetches the viewed day', async () => {
    render(() => <RecordingTimeline />)
    await screen.findByText(/Camera time UTC/)
    const before = apiMock.getRecordingSessions.mock.calls.length
    fireEvent.click(screen.getByRole('button', { name: 'Refresh' }))
    await waitFor(() => expect(apiMock.getRecordingSessions.mock.calls.length).toBeGreaterThan(before))
  })
})

describe('RecordingTimelinePanel (next skin)', () => {
  it('renders the same shared track (markers, filters, notes) in the kit panel', async () => {
    render(() => <RecordingTimelinePanel />)
    await screen.findByText(/Camera time UTC/)
    expect(screen.getByText(/1 with audio · 1 without audio · 0 unknown/)).toBeTruthy()
    expect(screen.getAllByRole('button', { name: /click to jump to this moment/ }).length).toBeGreaterThanOrEqual(1)
    expect(screen.getByText(/no verified footage/)).toBeTruthy()
  })
})
