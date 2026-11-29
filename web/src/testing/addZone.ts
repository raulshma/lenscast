import { createSignal } from 'solid-js'
import { fireEvent, screen } from '@solidjs/testing-library'
import { describe, expect, it, vi } from 'vitest'
import type { Mock } from 'vitest'
import settingsFixture from '../../contract/settings.json'
import { en } from '../i18n/en'
import type { AllSettings, DeviceStatus, MotionZone } from '../types'

/** What either Detection surface (classic SecurityCard, beta SecurityPanel) takes from its host. */
export interface AddZoneHostProps {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  updateStreamingAndSave: Mock<(patch: Partial<AllSettings['streaming']>) => void>
  updateStreamingDebounced: Mock<(patch: Partial<AllSettings['streaming']>) => void>
}

function motionSettings(): AllSettings {
  return {
    ...settingsFixture,
    streaming: {
      ...settingsFixture.streaming,
      motionDetectionEnabled: true,
      motionZones: [],
    },
  } as unknown as AllSettings
}

function savedZones(patch: Partial<AllSettings['streaming']> | undefined): MotionZone[] {
  return (patch?.motionZones ?? []) as MotionZone[]
}

/**
 * States the issue-#28 Add zone contract for one Detection surface: over plain
 * http the browser hands out a Crypto object without the UUID mint, and a bare
 * crypto.randomUUID() in the click handler threw before any save — the button
 * did nothing and motionZones stayed []. Classic SecurityCard and beta
 * SecurityPanel speak the same contract, so it is written once here; the
 * surface's test file supplies only its JSX wiring (`mountHost`) and owns the
 * jsdom docblock and the afterEach that cleans up and unstubs the global.
 */
export function describeAddZoneOverInsecureOrigin(subject: string, mountHost: (props: AddZoneHostProps) => void): void {
  describe(`${subject} — Add zone over an insecure origin (issue #28)`, () => {
    function mount() {
      // The surface mounts against a live settings signal — updateStreamingAndSave
      // applies its patch the way useAppState does — so the click must not only
      // fire the save but visibly create the zone.
      const [settings, setSettings] = createSignal(motionSettings())
      const updateStreamingAndSave = vi.fn((patch: Partial<AllSettings['streaming']>) => {
        setSettings((s) => ({ ...s, streaming: { ...s.streaming, ...patch } }))
      })
      mountHost({ settings, status: () => null, updateStreamingAndSave, updateStreamingDebounced: vi.fn() })
      return { updateStreamingAndSave }
    }

    it('creates and saves a zone while the browser offers no UUID mint (plain http)', () => {
      vi.stubGlobal('crypto', {}) // the http://<phone>:8080 shape — no randomUUID
      const { updateStreamingAndSave } = mount()
      expect(screen.getByText(en['security.noZones'])).toBeTruthy()

      fireEvent.click(screen.getByRole('button', { name: en['security.addZone'] }))

      expect(updateStreamingAndSave).toHaveBeenCalledTimes(1)
      const zones = savedZones(updateStreamingAndSave.mock.calls[0][0])
      expect(zones).toHaveLength(1)
      expect(zones[0].id).not.toBe('')
      expect(screen.queryByText(en['security.noZones'])).toBeNull()
      expect(screen.getByText(/\(0\.10, 0\.10\) 0\.25×0\.25/)).toBeTruthy()
    })

    it('appends a second zone with a fresh id on a second click', () => {
      vi.stubGlobal('crypto', {})
      const { updateStreamingAndSave } = mount()
      const add = screen.getByRole('button', { name: en['security.addZone'] })
      fireEvent.click(add)
      fireEvent.click(add)
      const first = savedZones(updateStreamingAndSave.mock.calls[0][0])
      const second = savedZones(updateStreamingAndSave.mock.calls[1][0])
      expect(second).toHaveLength(2)
      expect(second[1].id).not.toBe('')
      expect(second[1].id).not.toBe(first[0].id)
    })
  })
}
