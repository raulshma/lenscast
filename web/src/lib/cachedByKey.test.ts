import { createMemo, createRoot, createSignal } from 'solid-js'
import { describe, expect, it } from 'vitest'
import { cachedByKey, withRowKeys } from './cachedByKey'

interface Row {
  id: string
  label: string
}

const row = (id: string, label = id): Row => ({ id, label })

describe('cachedByKey', () => {
  it('finds the row for its key in the current list', () => {
    const [list] = createSignal<Row[]>([row('a'), row('b', 'B')])
    const getB = cachedByKey(list, (entry) => entry.id, 'b')

    expect(getB()).toEqual(row('b', 'B'))
  })

  it('returns undefined on an initial miss, before the key was ever seen', () => {
    const [list, setList] = createSignal<Row[]>([])
    const getA = cachedByKey(list, (entry) => entry.id, 'a')

    expect(getA()).toBeUndefined()

    setList([row('a')])
    expect(getA()).toEqual(row('a'))
  })

  it('retains the cached row after the list empties or drops its key', () => {
    const [list, setList] = createSignal<Row[]>([row('a', 'first')])
    const getA = cachedByKey(list, (entry) => entry.id, 'a')

    expect(getA()?.label).toBe('first')

    setList([])
    expect(getA()?.label).toBe('first')

    setList([row('b')])
    expect(getA()?.label).toBe('first')
  })

  it('refreshes the cache when a newer entry with the same key appears', () => {
    const [list, setList] = createSignal<Row[]>([row('a', 'first')])
    const getA = cachedByKey(list, (entry) => entry.id, 'a')

    expect(getA()?.label).toBe('first')

    setList([row('a', 'second')])
    expect(getA()?.label).toBe('second')

    setList([])
    expect(getA()?.label).toBe('second')
  })

  it('caches independently per accessor: a removed row keeps its entry, a never-seen key stays undefined', () => {
    const [list, setList] = createSignal<Row[]>([row('a'), row('b')])
    const getA = cachedByKey(list, (entry) => entry.id, 'a')
    const getB = cachedByKey(list, (entry) => entry.id, 'b')
    const getMissing = cachedByKey(list, (entry) => entry.id, 'missing')

    expect(getA()?.label).toBe('a')
    expect(getB()?.label).toBe('b')

    setList([row('b', 'B2')])
    expect(getA()?.label).toBe('a')
    expect(getB()?.label).toBe('B2')
    expect(getMissing()).toBeUndefined()
  })

  it('matches keys with ===, with no coercion between key types', () => {
    const [list] = createSignal<{ id: string | number }[]>([{ id: 1 }])
    const byNumber = cachedByKey(list, (entry) => entry.id, 1)
    const byString = cachedByKey(list, (entry) => entry.id, '1')

    expect(byNumber()).toEqual({ id: 1 })
    expect(byString()).toBeUndefined()
  })

  it('reads the list inside the getter, so a memo reading the row recomputes when the list changes', () => {
    createRoot((dispose) => {
      const [list, setList] = createSignal<Row[]>([row('a', 'one')])
      const getA = cachedByKey(list, (entry) => entry.id, 'a')
      const derived = createMemo(() => getA()?.label ?? 'missing')

      expect(derived()).toBe('one')

      setList([])
      expect(derived()).toBe('one')

      // Only a list read inside the getter subscribes the memo to `list`;
      // without it this would still report the stale memoised 'one'.
      setList([row('a', 'two')])
      expect(derived()).toBe('two')
      dispose()
    })
  })
})

describe('withRowKeys', () => {
  it('keys that occur once are their own row keys, in the list order', () => {
    const rows = withRowKeys([row('a'), row('b')], (entry) => entry.id)
    expect(rows.map((r) => r.key)).toEqual(['a', 'b'])
    expect(rows.map((r) => r.entry)).toEqual([row('a'), row('b')])
  })

  it('a repeated key: the first of a kind keeps it, each later one carries its rank', () => {
    const rows = withRowKeys([row('p', 'first'), row('q'), row('p', 'second'), row('p', 'third')], (entry) => entry.id)
    expect(rows.map((r) => [r.key, r.entry.label])).toEqual([
      ['p', 'first'],
      ['q', 'q'],
      ['p#1', 'second'],
      ['p#2', 'third'],
    ])
  })

  it('two rows minted from a repeated key each resolve to their own entry, across a refresh', () => {
    createRoot((dispose) => {
      const sessions = (first: string, second: string) => [
        { prefix: 'e502f953', ip: first },
        { prefix: 'e502f953', ip: second },
      ]
      const [list, setList] = createSignal(sessions('192.0.2.10', '192.0.2.20'))
      const rows = createMemo(() => withRowKeys(list(), (entry) => entry.prefix))
      const first = cachedByKey(rows, (r) => r.key, 'e502f953')
      const second = cachedByKey(rows, (r) => r.key, 'e502f953#1')

      expect(rows().map((r) => r.key)).toEqual(['e502f953', 'e502f953#1'])
      expect([first()?.entry.ip, second()?.entry.ip]).toEqual(['192.0.2.10', '192.0.2.20'])

      // The keys are values, so the rows survive a refresh with new objects.
      setList(sessions('192.0.2.30', '192.0.2.40'))
      expect([first()?.entry.ip, second()?.entry.ip]).toEqual(['192.0.2.30', '192.0.2.40'])
      dispose()
    })
  })
})
