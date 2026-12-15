// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import type { AuditLogResponse } from '../../../../../types'
import { en } from '../../../../../i18n/en'
import { InspectorSectionContext } from '../../../ui/SettingItem'
import AuditPanel from './AuditPanel'
import * as api from '../../../../../api/client'

/**
 * The next audit panel over the real factory (mocked api client):
 * filtered first page, cursor load-more, and the expanded entry detail
 * (id/actor/role/session/IP). The factory choreography itself stays
 * pinned in hooks/useAuditLog.test.tsx.
 */

vi.mock('../../../../../api/client', () => ({
  getAuditLog: vi.fn(),
  clearAuditLog: vi.fn(async () => ({ success: true })),
  exportAuditLogText: vi.fn(async () => 'a,b\r\n'),
}))

const entry = (patch: Record<string, unknown> = {}) => ({
  timestampMs: Date.UTC(2026, 11, 13, 14, 5, 9),
  action: 'PUT /api/settings',
  detail: '',
  outcome: 'ok' as const,
  remoteIp: '192.0.2.10',
  id: 'a1',
  actorKind: 'session' as const,
  role: 'admin' as const,
  sessionPrefix: '3f9a1c2e5b7d',
  ...patch,
})

function mountPanel() {
  return render(() => (
    <InspectorSectionContext.Provider value={{ hiddenItems: () => [], readOnly: () => false }}>
      <AuditPanel />
    </InspectorSectionContext.Provider>
  ))
}

beforeEach(() => {
  vi.mocked(api.getAuditLog).mockResolvedValue({
    entries: [entry()],
    total: 2,
    nextBeforeId: 'a1',
  } as AuditLogResponse)
})

afterEach(() => {
  cleanup()
  vi.mocked(api.getAuditLog).mockReset()
})

describe('AuditPanel (next)', () => {
  it('loads the first page and expands a row into its full entry', async () => {
    mountPanel()
    expect(await screen.findByText('PUT /api/settings')).toBeTruthy()
    // The address rides the row from the first render.
    expect(screen.queryAllByText('192.0.2.10').length).toBeGreaterThan(0)

    fireEvent.click(screen.getByRole('button', { name: en['audit.viewDetails'] }))

    expect(await screen.findByText('3f9a1c2e5b7d')).toBeTruthy()
    // The actor select's option plus the expanded row's actor value both read "Session".
    expect(screen.getAllByText(en['audit.actor.session']).length).toBeGreaterThanOrEqual(2)
    expect(screen.queryByText('admin')).toBeTruthy()
  })

  it('outcome filter refetches with server-side facets', async () => {
    mountPanel()
    expect(await screen.findByText('PUT /api/settings')).toBeTruthy()

    fireEvent.change(screen.getByLabelText(en['audit.filterOutcomeAria']), { target: { value: 'error' } })

    await vi.waitFor(() =>
      expect(api.getAuditLog).toHaveBeenCalledWith(50, expect.objectContaining({ outcome: 'error' })),
    )
  })

  it('keeps the filter bar and the showing footer at zero results (empty trail)', async () => {
    vi.mocked(api.getAuditLog).mockResolvedValue({
      entries: [], total: 0, nextBeforeId: null,
    } as AuditLogResponse)
    mountPanel()
    expect(await screen.findByPlaceholderText(en['audit.searchPlaceholder'])).toBeTruthy()
    expect(screen.getByText(en['audit.empty'])).toBeTruthy()
    expect(screen.getByText(en['audit.showing'].replace('{shown}', '0').replace('{total}', '0'))).toBeTruthy()
  })

  it('filtering to zero matches keeps the filters and the footer, and says no-match', async () => {
    vi.mocked(api.getAuditLog).mockImplementation(async (_limit?: number, params?: { outcome?: string }) =>
      params?.outcome === 'error'
        ? ({ entries: [], total: 0, nextBeforeId: null } as AuditLogResponse)
        : ({ entries: [entry()], total: 2, nextBeforeId: 'a1' } as AuditLogResponse),
    )
    mountPanel()
    expect(await screen.findByText('PUT /api/settings')).toBeTruthy()

    fireEvent.change(screen.getByLabelText(en['audit.filterOutcomeAria']), { target: { value: 'error' } })

    await vi.waitFor(() =>
      expect(screen.getByText(en['audit.showing'].replace('{shown}', '0').replace('{total}', '0'))).toBeTruthy(),
    )
    expect(screen.getByPlaceholderText(en['audit.searchPlaceholder'])).toBeTruthy()
    expect(screen.getByText(en['audit.noMatch'])).toBeTruthy()
  })

  it('load-more appends the cursor page', async () => {
    vi.mocked(api.getAuditLog).mockImplementation(async (_limit?: number, params?: { beforeId?: string }) =>
      params?.beforeId === 'a1'
        ? ({ entries: [entry({ id: 'a2', action: 'login.failed', outcome: 'error' })], total: 2, nextBeforeId: null } as AuditLogResponse)
        : ({ entries: [entry()], total: 2, nextBeforeId: 'a1' } as AuditLogResponse),
    )
    mountPanel()
    expect(await screen.findByText('PUT /api/settings')).toBeTruthy()

    fireEvent.click(await screen.findByRole('button', { name: en['audit.loadMore'] }))

    expect(await screen.findByText('login.failed')).toBeTruthy()
    expect(api.getAuditLog).toHaveBeenCalledWith(50, expect.objectContaining({ beforeId: 'a1' }))
  })
})
