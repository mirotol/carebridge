// The types mirror the records in backend/src/main/java/io/github/mirotol/carebridge, packages messaging and fhir.

export type MessageStatus =
  | 'RECEIVED'
  | 'WAITING'
  | 'SUCCEEDED'
  | 'REJECTED'
  | 'RETRY_PENDING'
  | 'FAILED'
  | 'DUPLICATE'

export interface MessageIssue {
  severity: 'ERROR' | 'WARNING'
  code: string
  /** The HL7 field or segment, such as "PID-3", or null if the problem is not in the message. */
  location: string | null
  description: string
}

export type MessageType = 'ADMISSION' | 'PATIENT_UPDATE' | 'DISCHARGE' | 'LAB_RESULTS'

export interface InboundMessage {
  id: string
  status: MessageStatus
  receivedAt: string
  /** Null if CareBridge does not support the type, could not read it, or did not record it at that time. */
  type: MessageType | null
  source: string | null
  controlId: string | null
  duplicateOf: string | null
  issues: MessageIssue[]
}

export interface MessagePage {
  messages: InboundMessage[]
  nextCursor: string | null
}

export type AttemptOutcome =
  | 'SUCCEEDED'
  | 'REJECTED'
  | 'DUPLICATE'
  | 'POSTPONED'
  | 'TEMPORARY_FAILURE'
  | 'PERMANENT_FAILURE'

export interface ProcessingAttempt {
  number: number
  startedAt: string
  finishedAt: string | null
  outcome: AttemptOutcome | null
  reason: string | null
}

export interface MessageDetails {
  message: InboundMessage
  attempts: ProcessingAttempt[]
}

/** A business identifier, such as a medical record number. The value is only unique within its system. */
export interface PatientIdentifier {
  system: string
  value: string
}

export interface PatientSummary {
  /** The FHIR server's own ID, not a medical record number. */
  resourceId: string
  name: string | null
  /** FHIR text that can be partial, such as "1970". */
  birthDate: string | null
  gender: string | null
  medicalRecordNumbers: PatientIdentifier[]
}

export interface PatientMatches {
  patients: PatientSummary[]
  hasMore: boolean
}

export interface Code {
  system: string | null
  code: string | null
  display: string | null
}

export interface VisitType {
  text: string | null
  /** The same type in one or more code systems. */
  codes: Code[]
}

export interface Visit {
  resourceId: string
  visitNumbers: { system: string | null; value: string }[]
  status: string | null
  visitClass: Code | null
  types: VisitType[]
  /** FHIR text with the hospital's own offset. It can be partial, such as "2019". */
  start: string | null
  end: string | null
}

export interface PatientDetails {
  patient: PatientSummary
  visits: Visit[]
  hasMoreVisits: boolean
}

/** A moment, or a period that can lack an end. FHIR text, like the times of a visit. */
export interface TimeOrPeriod {
  at: string | null
  start: string | null
  end: string | null
}

export interface LabValue {
  /** The FHIR type, such as "Quantity". */
  type: string
  /** The whole value with its comparator and unit, such as "4.30 mmol/L". Never a number, which would lose the 0. */
  text: string | null
  /** If this is null as well, CareBridge cannot show the value. */
  time: TimeOrPeriod | null
}

export interface LabResult {
  /** False if the report names a result that the FHIR server did not return. */
  found: boolean
  test: string | null
  /** The FHIR code, which can also be one that FHIR does not define. */
  status: string | null
  value: LabValue | null
  absentReason: string | null
  flags: string[]
  referenceRanges: string[]
  observed: TimeOrPeriod | null
  hasMoreDetails: boolean
}

export interface LabReport {
  resourceId: string
  orderNumbers: { system: string | null; value: string }[]
  name: string | null
  status: string | null
  observed: TimeOrPeriod | null
  issued: string | null
  results: LabResult[]
  hasMoreDetails: boolean
}

export interface LabReports {
  reports: LabReport[]
  hasMore: boolean
}

/** A server that hangs must count as a failure. Otherwise old data would look up to date. */
const TIMEOUT_MS = 10_000

/**
 * For requests that make CareBridge ask the FHIR server. It waits up to 12 seconds for each of a few answers, and
 * giving up before it does would look as if CareBridge itself could not be reached.
 */
const FHIR_TIMEOUT_MS = 40_000

/** CareBridge is running, but the FHIR server did not answer it. */
export class FhirServerUnavailable extends Error {}

async function request(path: string, signal: AbortSignal, timeout = TIMEOUT_MS): Promise<Response> {
  return fetch(path, {
    cache: 'no-store',
    signal: AbortSignal.any([signal, AbortSignal.timeout(timeout)]),
  })
}

async function requestOk(path: string, signal: AbortSignal): Promise<Response> {
  const response = await request(path, signal)
  if (!response.ok) {
    throw new Error(`${path} answered ${response.status}`)
  }
  return response
}

/** @param filter query parameters that choose the messages, such as "status=FAILED" */
export async function fetchMessages(
  filter: string,
  cursor: string | null,
  signal: AbortSignal,
): Promise<MessagePage> {
  const parameters = new URLSearchParams(filter)
  if (cursor !== null) {
    parameters.set('cursor', cursor)
  }
  const response = await requestOk(`/api/messages?${parameters}`, signal)
  return response.json()
}

/** Returns null if there is no such message. An ID that is not a UUID is answered with 400. */
export async function fetchMessageDetails(
  id: string,
  signal: AbortSignal,
): Promise<MessageDetails | null> {
  const path = `/api/messages/${encodeURIComponent(id)}`
  const response = await request(path, signal)
  if (response.status === 404 || response.status === 400) {
    return null
  }
  if (!response.ok) {
    throw new Error(`${path} answered ${response.status}`)
  }
  const message: InboundMessage = await response.json()
  // After the message, so that the attempts of a finished message are always complete.
  const attempts = await requestOk(`${path}/attempts`, signal)
  return { message, attempts: await attempts.json() }
}

/** Patient data. Whoever calls this must not keep the text longer than it is on the screen. */
export async function fetchOriginal(id: string, signal: AbortSignal): Promise<string> {
  const response = await requestOk(`/api/messages/${encodeURIComponent(id)}/payload`, signal)
  return response.text()
}

export type RetryAnswer = { kind: 'tried'; message: InboundMessage } | { kind: 'refused'; reason: string }

/**
 * Makes one attempt to process a failed message, which can take minutes if the FHIR server is slow. An error does
 * not mean that the retry failed: the attempt may be running, or finished with its answer lost.
 */
export async function retryMessage(id: string): Promise<RetryAnswer> {
  const path = `/api/messages/${encodeURIComponent(id)}/retry`
  const response = await fetch(path, { method: 'POST', signal: AbortSignal.timeout(FHIR_TIMEOUT_MS) })
  if (response.status === 409) {
    const problem: { detail: string } = await response.json()
    return { kind: 'refused', reason: problem.detail }
  }
  if (!response.ok) {
    throw new Error(`${path} answered ${response.status}`)
  }
  return { kind: 'tried', message: await response.json() }
}

// Everything below returns patient data. Whoever calls it must not keep the answer longer than it is on the screen.
// The errors leave out the address, because a search has the name or the record number in it.

async function requestPatients(path: string, signal: AbortSignal): Promise<Response> {
  const response = await request(path, signal, FHIR_TIMEOUT_MS)
  if (response.status === 503) {
    throw new FhirServerUnavailable('The FHIR server is unavailable')
  }
  return response
}

async function patientsFrom<T>(response: Response): Promise<T> {
  if (!response.ok) {
    throw new Error(`The patient lookup was answered with ${response.status}`)
  }
  return response.json()
}

/** Everybody who has the record number in the message. */
export async function fetchPatientsOfMessage(id: string, signal: AbortSignal): Promise<PatientSummary[]> {
  return patientsFrom(await requestPatients(`/api/messages/${encodeURIComponent(id)}/patients`, signal))
}

export async function fetchPatients(
  criterion: { family: string } | { identifier: string },
  signal: AbortSignal,
): Promise<PatientMatches> {
  return patientsFrom(await requestPatients(`/api/patients?${new URLSearchParams(criterion)}`, signal))
}

/** Returns null if there is no such patient. */
export async function fetchPatientDetails(id: string, signal: AbortSignal): Promise<PatientDetails | null> {
  const response = await requestPatients(`/api/patients/${encodeURIComponent(id)}`, signal)
  return response.status === 404 || response.status === 400 ? null : patientsFrom(response)
}

export async function fetchLabReports(patientId: string, signal: AbortSignal): Promise<LabReports> {
  return patientsFrom(await requestPatients(`/api/patients/${encodeURIComponent(patientId)}/lab-reports`, signal))
}
