import { useQuery } from '@tanstack/react-query'
import { useId, useState } from 'react'
import { Link } from 'react-router'

import { fetchPatientsOfMessage, type InboundMessage } from '../api'
import { LookupFailed } from '../patients/LookupFailed'
import { PatientTable } from '../patients/PatientTable'
import { Loading } from '../Refreshing'

export function MessagePatients({ message }: { message: InboundMessage }) {
  const [shown, setShown] = useState(false)
  const resultId = useId()
  return (
    <section>
      <h2>Patient</h2>
      {message.duplicateOf === null ? (
        <>
          <p>
            Looks on the FHIR server for the record number in this message, or for the one that has replaced it since in
            a merge. You see the patient as they are now, not as this message left them.
          </p>
          <button type="button" aria-expanded={shown} aria-controls={resultId} onClick={() => setShown(!shown)}>
            {shown ? 'Hide patient' : 'Find patient'}
          </button>
          <div id={resultId} className="result">
            {/* The key looks again when the message has moved on, because that can change who is found. */}
            {shown && <Patients key={message.status} message={message} />}
          </div>
        </>
      ) : (
        <p>
          CareBridge does not store a record number for a message that repeats a control ID, so it cannot look for the
          patient here. <Link to={`/messages/${message.duplicateOf}`}>Look in the earlier message</Link>
        </p>
      )}
    </section>
  )
}

/** Loads the patients when it appears on the screen, and forgets them when it disappears. */
function Patients({ message }: { message: InboundMessage }) {
  const patients = useQuery({
    queryKey: ['message-patients', message.id, message.status],
    queryFn: ({ signal }) => fetchPatientsOfMessage(message.id, signal),
    // Patient data, so the cache must not keep it.
    gcTime: 0,
    // Loaded when the operator asks, and not again behind their back.
    staleTime: Infinity,
  })

  if (patients.isPending) {
    return <Loading what="the patient" />
  }
  if (patients.isError) {
    return <LookupFailed what="The patient" error={patients.error} onTryAgain={() => void patients.refetch()} />
  }
  if (patients.data.length === 0) {
    return (
      <div role="status">
        <p>
          <strong>No patient found.</strong> There are two possible reasons:
        </p>
        <ul>
          <li>
            Nobody on the FHIR server has the record number in this message, or the one that has replaced it in a merge.
          </li>
          <li>
            CareBridge has no record number for this message. It stores none if it rejects a message while reading it, and
            messages from before it began to store them have none either.
          </li>
        </ul>
      </div>
    )
  }
  return (
    <>
      {patients.data.length > 1 && (
        <p className="notice notice-warning" role="status">
          <strong>{patients.data.length} patients share the same record number.</strong> It should belong to one person.
          CareBridge does not guess between them, so it rejects messages with that number until somebody has corrected the
          patients on the FHIR server.
        </p>
      )}
      <PatientTable patients={patients.data} />
    </>
  )
}
