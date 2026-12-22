import { Link } from 'react-router'

import type { PatientSummary } from '../api'
import { Badge } from '../Badge'
import { RecordedTime } from '../time'
import { Numbers } from './Numbers'

export function PatientTable({ patients }: { patients: PatientSummary[] }) {
  return (
    <table className="records">
      <thead>
        <tr>
          <th scope="col">Name</th>
          <th scope="col">Born</th>
          <th scope="col">Gender</th>
          <th scope="col">Record numbers</th>
        </tr>
      </thead>
      <tbody>
        {patients.map((patient) => (
          <tr key={patient.resourceId} className={patient.replaced ? 'replaced' : undefined}>
            <td>
              <Link to={`/patients/${encodeURIComponent(patient.resourceId)}`}>{patient.name ?? 'No name recorded'}</Link>{' '}
              {patient.replaced && <Badge kind="warning">Replaced, do not use</Badge>}
            </td>
            <td data-label="Born">
              {patient.birthDate === null ? <NotRecorded /> : <RecordedTime value={patient.birthDate} />}
            </td>
            <td data-label="Gender"><Gender code={patient.gender} /></td>
            <td data-label="Record numbers">
              <Numbers numbers={patient.medicalRecordNumbers} />
              {patient.retiredRecordNumbers.length > 0 && <Numbers numbers={patient.retiredRecordNumbers} label="Retired" />}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** The FHIR server has "unknown" also if no message said anything, so it must not look like a recorded gender. */
export function Gender({ code }: { code: string | null }) {
  if (code === null) {
    return <NotRecorded />
  }
  return code === 'unknown' ? <span className="unknown">Unknown</span> : code
}

export function NotRecorded() {
  return <span className="unknown">Not recorded</span>
}
