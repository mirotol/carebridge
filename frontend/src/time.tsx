export const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone

const dateAndTime = new Intl.DateTimeFormat('en-GB', { dateStyle: 'medium', timeStyle: 'medium' })
const timeOnly = new Intl.DateTimeFormat('en-GB', { timeStyle: 'medium' })

export function formatTimeOfDay(milliseconds: number): string {
  return timeOnly.format(milliseconds)
}

export function Time({ value }: { value: string }) {
  return <time dateTime={value}>{dateAndTime.format(new Date(value))}</time>
}

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sept', 'Oct', 'Nov', 'Dec']

/** What FHIR R4 allows as a date or dateTime, in parts: https://hl7.org/fhir/R4/datatypes.html#dateTime */
const FHIR_TIME = /^(\d{4})(?:-(0[1-9]|1[0-2])(?:-(\d{2})(?:T([\d:.]+)(Z|[+-]\d{2}:\d{2}))?)?)?$/

/**
 * A date or time from the FHIR server, as it was recorded: with the hospital's own offset, and no more precise than
 * it is. JavaScript's Date would change both, so it is not used.
 */
export function formatRecorded(value: string): string {
  const [, year, month, day, time, offset] = FHIR_TIME.exec(value) ?? []
  if (year === undefined) {
    return value
  }
  const date = [day && Number(day), month && MONTHS[Number(month) - 1], year].filter(Boolean).join(' ')
  return time === undefined || offset === undefined
    ? date
    : `${date}, ${time} UTC${offset === 'Z' ? '' : offset.replace('-', '−')}`
}

export function RecordedTime({ value }: { value: string }) {
  return <time dateTime={value}>{formatRecorded(value)}</time>
}
