import { expect, test } from 'vitest'

import { formatDuration, secondsBetween } from './duration'

test.each([
  [0, 'less than a minute'],
  [59.9, 'less than a minute'],
  [60, '1 minute'],
  [3_599, '59 minutes'],
  [3_600, '1 hour'],
  [14_400, '4 hours'],
  [18_720, '5 hours 12 minutes'],
  [86_399, '23 hours 59 minutes'],
  [86_400, '1 day'],
  // The minutes no longer matter.
  [86_400 + 59 * 60, '1 day'],
  [2 * 86_400 + 3_600 + 60, '2 days 1 hour'],
])('%d seconds are "%s"', (seconds, words) => {
  expect(formatDuration(seconds)).toBe(words)
})

test('a message that arrived between two looks is not from the future', () => {
  expect(secondsBetween('2026-12-23T12:00:00.5Z', '2026-12-23T12:00:00Z')).toBe(0)
  expect(secondsBetween('2026-12-23T11:59:00Z', '2026-12-23T12:00:00Z')).toBe(60)
})
