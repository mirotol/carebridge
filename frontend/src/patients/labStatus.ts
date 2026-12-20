import type { LabResult } from '../api'
import type { BadgeKind } from '../Badge'

/** The laboratory has taken it back, so it must never look like a valid result. */
export const WITHDRAWN = 'entered-in-error'

interface LabStatus {
  label: string
  kind: BadgeKind | null
}

/**
 * What FHIR R4 defines for a report and for a result: https://hl7.org/fhir/R4/valueset-diagnostic-report-status.html
 * and https://hl7.org/fhir/R4/valueset-observation-status.html
 */
const STATUSES: ReadonlyMap<string, LabStatus> = new Map<string, LabStatus>([
  ['registered', { label: 'No result yet', kind: 'busy' }],
  ['partial', { label: 'Partial', kind: 'busy' }],
  ['preliminary', { label: 'Preliminary', kind: 'busy' }],
  // No badge, so that the others stand out. A green one could be read as a normal value.
  ['final', { label: 'Final', kind: null }],
  ['amended', { label: 'Amended', kind: 'warning' }],
  ['corrected', { label: 'Corrected', kind: 'warning' }],
  ['appended', { label: 'Added to', kind: 'warning' }],
  ['cancelled', { label: 'Cancelled', kind: 'bad' }],
  [WITHDRAWN, { label: 'Withdrawn', kind: 'bad' }],
  ['unknown', { label: 'Status unknown', kind: 'warning' }],
])

export function labStatus(status: string | null): LabStatus {
  return status === null
    ? { label: 'No status', kind: 'warning' }
    : (STATUSES.get(status) ?? { label: `Unknown status “${status}”`, kind: 'warning' })
}

/** Such as "4 results: 1 corrected, 1 withdrawn", so that a closed report does not hide that something is not final. */
export function summaryOf(results: LabResult[]): string {
  const counts = new Map<string, number>()
  for (const { found, status } of results) {
    if (status !== 'final') {
      const label = found ? labStatus(status).label.toLowerCase() : 'missing'
      counts.set(label, (counts.get(label) ?? 0) + 1)
    }
  }
  const total = results.length === 1 ? '1 result' : `${results.length === 0 ? 'no' : results.length} results`
  const special = [...counts].map(([label, count]) => `${count} ${label}`)
  return special.length === 0 ? total : `${total}: ${special.join(', ')}`
}
