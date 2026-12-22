import { useQuery } from '@tanstack/react-query'
import { Fragment } from 'react'
import { Link, useParams } from 'react-router'

import { type Code, fetchPatientDetails, type PatientDetails, type Visit, type VisitType } from '../api'
import { Badge } from '../Badge'
import { NotFound } from '../NotFound'
import { Loading } from '../Refreshing'
import { RecordedTime } from '../time'
import { Addresses, Contacts } from './Contacts'
import { LabReports } from './LabReports'
import { LookupFailed } from './LookupFailed'
import { Numbers } from './Numbers'
import { Gender, NotRecorded } from './PatientTable'

export function PatientPage() {
  const { id = '' } = useParams()
  const details = useQuery({
    queryKey: ['patient', id],
    queryFn: ({ signal }) => fetchPatientDetails(id, signal),
    // Patient data, so the cache must not keep it.
    gcTime: 0,
    // Loaded when the operator asks, and not again behind their back.
    staleTime: Infinity,
  })

  if (details.data === null) {
    return (
      <NotFound title="Patient not found" next={{ address: '/patients', label: 'Search for a patient' }}>
        The FHIR server has no patient with this ID. It is the server&rsquo;s own ID, not a medical record number.
      </NotFound>
    )
  }
  return (
    <>
      {/* Without the name, because the browser history keeps titles. */}
      <title>Patient · CareBridge</title>
      {details.data ? (
        <Patient details={details.data} />
      ) : (
        <>
          <h1>Patient</h1>
          {details.isError ? (
            <LookupFailed what="The patient" error={details.error} onTryAgain={() => void details.refetch()} />
          ) : (
            <Loading what="the patient" />
          )}
        </>
      )}
    </>
  )
}

function Patient({ details: { patient, addresses, contacts, visits, hasMoreVisits } }: { details: PatientDetails }) {
  return (
    <>
      <h1>{patient.name ?? 'Patient without a name'}</h1>
      {patient.replaced && <Replaced by={patient.replacedBy} />}
      <p className="lead">As on the FHIR server now.</p>
      <dl className="facts">
        <dt>Born</dt>
        <dd>{patient.birthDate === null ? <NotRecorded /> : <RecordedTime value={patient.birthDate} />}</dd>
        <dt>Gender</dt>
        <dd><Gender code={patient.gender} /></dd>
        <dt>Address</dt>
        <dd><Addresses addresses={addresses} /></dd>
        <dt>Phone and email</dt>
        <dd><Contacts contacts={contacts} /></dd>
        <dt>Record numbers</dt>
        <dd>
          <Numbers numbers={patient.medicalRecordNumbers} />
        </dd>
        {patient.retiredRecordNumbers.length > 0 && (
          <>
            <dt>Retired record numbers</dt>
            <dd>
              <Numbers numbers={patient.retiredRecordNumbers} />
            </dd>
          </>
        )}
        <dt>FHIR server ID</dt>
        <dd>
          <code>{patient.resourceId}</code>
        </dd>
      </dl>
      <section>
        <h2>Visits</h2>
        {visits.length === 0 ? (
          <p>
            {patient.replaced
              ? 'None in this old record. That does not mean that the person has none. Look in the record that replaced it.'
              : 'None on the FHIR server.'}
          </p>
        ) : (
          <>
            <p>
              Newest first. These are the hospital&rsquo;s own times, as it recorded them, with the difference from UTC.
              Unlike message times, they are not converted to your time zone.
            </p>
            {hasMoreVisits && (
              <p className="notice notice-warning">
                <strong>The patient has more visits than these {visits.length}.</strong> Only the latest ones are shown.
              </p>
            )}
            <VisitTable visits={visits} />
          </>
        )}
      </section>
      <LabReports patientId={patient.resourceId} replaced={patient.replaced} />
    </>
  )
}

/**
 * Each record shows its own links and does not follow them. After several merges on our FHIR server they lead straight
 * to the last record. Links from another system can go in a circle or lead to nobody, and the reader then sees where.
 */
function Replaced({ by }: { by: string[] }) {
  return (
    <div className="notice notice-warning">
      <p>
        <strong>This is an old record that was replaced. Do not use it any more.</strong> Another record of the same
        person is used instead. Visits and lab results that are missing here can be there.
      </p>
      {by.length === 0 ? (
        <p>The FHIR server does not say which record that is, or it is not on this server.</p>
      ) : (
        by.map((id) => (
          <p key={id}>
            <Link to={`/patients/${encodeURIComponent(id)}`}>Open the record that replaced it</Link> (FHIR server ID{' '}
            <code>{id}</code>)
          </p>
        ))
      )}
    </div>
  )
}

function VisitTable({ visits }: { visits: Visit[] }) {
  return (
    <table className="records">
      <thead>
        <tr>
          <th scope="col">Start</th>
          <th scope="col">End</th>
          <th scope="col">Class</th>
          <th scope="col">Type</th>
          <th scope="col">Status</th>
          <th scope="col">Visit number</th>
        </tr>
      </thead>
      <tbody>
        {visits.map((visit) => (
          <tr key={visit.resourceId}>
            <td data-label="Start">{visit.start === null ? <NotRecorded /> : <RecordedTime value={visit.start} />}</td>
            <td data-label="End">{visit.end === null ? <NotRecorded /> : <RecordedTime value={visit.end} />}</td>
            <td data-label="Class">
              <CodeText code={visit.visitClass} />
            </td>
            <td data-label="Type">
              <Types types={visit.types} />
            </td>
            <td data-label="Status">
              <VisitStatus status={visit.status} />
            </td>
            <td data-label="Visit number">
              <Numbers numbers={visit.visitNumbers} />
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** These visits did not take place, or not for this patient. Without an end, they would look like one that goes on. */
const NOT_A_VISIT = ['cancelled', 'entered-in-error']

function VisitStatus({ status }: { status: string | null }) {
  if (status === null) {
    return <NotRecorded />
  }
  return NOT_A_VISIT.includes(status) ? <Badge kind="bad">{status}</Badge> : status
}

function Types({ types }: { types: VisitType[] }) {
  if (types.length === 0) {
    return <NotRecorded />
  }
  return types.map((type, index) => (
    // The types never change while they are shown, so a position always means the same one.
    // oxlint-disable-next-line react/no-array-index-key
    <Fragment key={index}>
      {index > 0 && '; '}
      {/* The codes all say the same in different code systems, so one is enough. */}
      {type.text ?? <CodeText code={type.codes.find((code) => code.display !== null) ?? type.codes[0] ?? null} />}
    </Fragment>
  ))
}

/** A code without a text is shown as it is. Making one up could change its meaning. */
function CodeText({ code }: { code: Code | null }) {
  if (code?.display) {
    return code.display
  }
  return code?.code ? <code>{code.code}</code> : <NotRecorded />
}
