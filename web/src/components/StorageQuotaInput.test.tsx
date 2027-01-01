// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@solidjs/testing-library'
import { createSignal } from 'solid-js'
import type { AllSettings } from '../types'
import StorageCard from './StorageCard'
import StoragePanel from './next/views/live/StoragePanel'

vi.mock('../hooks/useStorageForecast', () => ({ createStorageForecast: () => ({ forecast: () => null }) }))
afterEach(cleanup)

for (const Card of [StorageCard, StoragePanel]) {
  describe(Card.name, () => {
    it('keeps partial quota edits local through a settings refresh and commits once on blur', () => {
      const save = vi.fn()
      const debounce = vi.fn()
      const [quota, setQuota] = createSignal(2048)
      render(() => <Card
        settings={() => ({ streaming: { storageQuotaMb: quota() } } as AllSettings)}
        updateStreamingAndSave={save} updateStreamingDebounced={debounce}
      />)
      const input = screen.getByLabelText('Storage Quota (MiB)') as HTMLInputElement
      for (const value of ['2', '26', '262', '2621']) fireEvent.input(input, { target: { value } })
      setQuota(4096)
      expect(input.value).toBe('2621')
      expect(save).not.toHaveBeenCalled()
      expect(debounce).not.toHaveBeenCalled()
      fireEvent.input(input, { target: { value: '262144' } })
      fireEvent.blur(input)
      expect(save.mock.calls).toEqual([[{ storageQuotaMb: 262144 }]])
      setQuota(262144)
      for (const value of ['', '5', '123.99', '262145']) {
        fireEvent.input(input, { target: { value } })
        fireEvent.blur(input)
        expect(input.value).toBe('262144')
      }
      expect(save).toHaveBeenCalledOnce()
      input.focus()
      fireEvent.input(input, { target: { value: '100' } })
      fireEvent.keyDown(input, { key: 'Escape' })
      expect(save).toHaveBeenCalledOnce()
      expect(input.value).toBe('262144')
    })
  })
}
