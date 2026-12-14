// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  ackDetectionEvent,
  ackDetectionEvents,
  ackDetectionEventsByFilter,
  auditExportUrl,
  deleteDetectionEvent,
  deleteDetectionEvents,
  detectionEventsExportUrl,
  getAuditLog,
  getDetectionEvents,
} from './client'

/**
 * Param-building + verb shapes for the detection/audit client verbs:
 * the facets ride as comma-joined query params (the single-value query
 * map the transport hands the router), the cursor rides `beforeId`, and
 * the mutation verbs POST/DELETE the documented bodies.
 */

function okResponse(body: unknown): Response {
  return { ok: true, status: 200, text: async () => JSON.stringify(body) } as unknown as Response
}

function stubFetch(body: unknown = { success: true }) {
  const fetchMock = vi.fn(async (..._args: unknown[]) => okResponse(body))
  vi.stubGlobal('fetch', fetchMock)
  return fetchMock
}

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
})

describe('detection events params', () => {
  it('getDetectionEvents merges positional limit/type/day with the facet params', async () => {
    const fetchMock = stubFetch({ events: [], total: 0 })
    await getDetectionEvents(50, 'motion', '2026-12-13', {
      beforeId: 'abc', zone: ['Door', 'Yard'], label: ['person'], action: ['recording'],
      gateOutcome: 'passed', hasClip: true, acknowledged: false, q: ' mul ', from: 100, to: 200,
    })
    const url = String(fetchMock.mock.calls[0][0])
    const params = new URLSearchParams(url.split('?')[1])
    expect(params.get('limit')).toBe('50')
    expect(params.get('type')).toBe('motion')
    expect(params.get('day')).toBe('2026-12-13')
    expect(params.get('beforeId')).toBe('abc')
    expect(params.get('zone')).toBe('Door,Yard')
    expect(params.get('label')).toBe('person')
    expect(params.get('action')).toBe('recording')
    expect(params.get('gateOutcome')).toBe('passed')
    expect(params.get('hasClip')).toBe('true')
    expect(params.get('acknowledged')).toBe('false')
    expect(params.get('q')).toBe('mul')
    expect(params.get('from')).toBe('100')
    expect(params.get('to')).toBe('200')
  })

  it('the export URL honours the same facets', () => {
    const url = detectionEventsExportUrl('json', 'sound', { label: ['car', 'dog'], hasPhoto: true, order: 'oldest' })
    const params = new URLSearchParams(url.split('?')[1])
    expect(url.startsWith('/api/detection/events/export?')).toBe(true)
    expect(params.get('format')).toBe('json')
    expect(params.get('type')).toBe('sound')
    expect(params.get('label')).toBe('car,dog')
    expect(params.get('hasPhoto')).toBe('true')
    expect(params.get('order')).toBe('oldest')
  })

  it('ack/delete verbs hit the documented routes and bodies', async () => {
    const fetchMock = stubFetch()
    await ackDetectionEvent('e 1', false)
    await ackDetectionEvents(['a', 'b'])
    await ackDetectionEventsByFilter(
      { type: 'motion', acknowledged: false, zones: [], labels: [], actions: [] },
      true,
    )
    await deleteDetectionEvent('e/1')
    await deleteDetectionEvents(['x', 'y'])

    const sent = fetchMock.mock.calls.map(([url, init]) => [String(url), (init as RequestInit).method, (init as RequestInit).body])
    expect(sent[0]).toEqual(['/api/detection/events/e%201/ack', 'POST', JSON.stringify({ acknowledged: false })])
    expect(sent[1]).toEqual(['/api/detection/events/ack', 'POST', JSON.stringify({ ids: ['a', 'b'], acknowledged: true })])
    expect(sent[2][0]).toBe('/api/detection/events/ack')
    expect(sent[2][2]).toBe(
      JSON.stringify({ filter: { type: 'motion', acknowledged: false, zones: [], labels: [], actions: [] }, acknowledged: true }),
    )
    expect(sent[3]).toEqual(['/api/detection/events/e%2F1', 'DELETE', undefined])
    expect(sent[4]).toEqual(['/api/detection/events/batch-delete', 'POST', JSON.stringify({ ids: ['x', 'y'] })])
  })
})

describe('audit log params', () => {
  it('getAuditLog merges limit with facets; the export URL carries them too', async () => {
    const fetchMock = stubFetch({ entries: [], total: 0 })
    await getAuditLog(50, { beforeId: 'z9', outcome: 'error', actorKind: 'token', q: ' settings ', from: 5, to: 9 })
    const params = new URLSearchParams(String(fetchMock.mock.calls[0][0]).split('?')[1])
    expect(params.get('limit')).toBe('50')
    expect(params.get('beforeId')).toBe('z9')
    expect(params.get('outcome')).toBe('error')
    expect(params.get('actorKind')).toBe('token')
    expect(params.get('q')).toBe('settings')
    expect(params.get('from')).toBe('5')
    expect(params.get('to')).toBe('9')

    const exportParams = new URLSearchParams(auditExportUrl('csv', { outcome: 'ok' }).split('?')[1])
    expect(exportParams.get('format')).toBe('csv')
    expect(exportParams.get('outcome')).toBe('ok')
  })

  it('getAuditLog without a limit sends no limit param (whole filtered trail)', async () => {
    const fetchMock = stubFetch({ entries: [], total: 0 })
    await getAuditLog()
    expect(String(fetchMock.mock.calls[0][0])).toBe('/api/audit')
  })
})
