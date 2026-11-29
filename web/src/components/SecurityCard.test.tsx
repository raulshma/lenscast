// @vitest-environment jsdom
import { afterEach, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import { describeAddZoneOverInsecureOrigin } from '../testing/addZone'
import SecurityCard from './SecurityCard'

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

// The issue-#28 regression (Add zone over plain http) is stated once for both
// Detection surfaces in testing/addZone; this file wires it to the classic card.
describeAddZoneOverInsecureOrigin('SecurityCard', (props) => render(() => <SecurityCard {...props} />))
