const UNITS = [
  ['day', 86_400],
  ['hour', 3_600],
  ['minute', 60],
] as const

/** In words, as somebody would say it: the largest unit and the one below it, such as "5 hours 12 minutes". */
export function formatDuration(seconds: number): string {
  const first = UNITS.findIndex(([, length]) => seconds >= length)
  if (first === -1) {
    return 'less than a minute'
  }
  let rest = seconds
  return UNITS.slice(first, first + 2)
    .map(([name, length]) => {
      const count = Math.floor(rest / length)
      rest -= count * length
      return count === 0 ? '' : `${count} ${name}${count === 1 ? '' : 's'}`
    })
    .filter(Boolean)
    .join(' ')
}

/** Never negative: a message can arrive between the two moments that CareBridge has looked at. */
export function secondsBetween(earlier: string, later: string): number {
  return Math.max(0, (Date.parse(later) - Date.parse(earlier)) / 1000)
}
