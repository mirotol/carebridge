export const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone

const dateAndTime = new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeStyle: 'medium' })
const timeOnly = new Intl.DateTimeFormat('en-GB', { timeStyle: 'medium' })

export function formatTimeOfDay(milliseconds: number): string {
  return timeOnly.format(milliseconds)
}

export function Time({ value }: { value: string }) {
  return <time dateTime={value}>{dateAndTime.format(new Date(value))}</time>
}
