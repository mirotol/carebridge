// The types mirror the records in backend/src/main/java/io/github/mirotol/carebridge, packages messaging,
// monitoring, fhir and audit.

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

export type MessageType =
  | 'ADMISSION'
  | 'PATIENT_UPDATE'
  | 'DISCHARGE'
  | 'DISCHARGE_CANCELLED'
  | 'ADMISSION_CANCELLED'
  | 'PATIENT_MERGE'
  | 'LAB_RESULTS'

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
  /** The name of the sender token that sent it over HTTP. Null for MLLP, and for messages from before M7. */
  sentBy: string | null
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
  /** The supervisor who let this attempt replace a birth date that contradicts the known one, or null. */
  birthDateApprovedBy: string | null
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
  /** The FHIR code. "unknown" if the sender said so, or if nobody has sent one. */
  gender: string | null
  medicalRecordNumbers: PatientIdentifier[]
  /** No longer valid, for example since a merge. */
  retiredRecordNumbers: PatientIdentifier[]
  /** Another record of the same person has replaced this one, which must no longer be used. */
  replaced: boolean
  /** The FHIR server's IDs of those records. They can be replaced too, or not exist. Empty if none is known here. */
  replacedBy: string[]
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

export interface PatientAddress {
  /** The FHIR code, such as "home" or "old". */
  use: string | null
  /** The FHIR code: "postal", "physical" or "both". */
  type: string | null
  /** As on a letter. Never empty. */
  lines: string[]
  /** FHIR text that can be partial, like the times of a visit. */
  from: string | null
  until: string | null
}

/** A phone number, an email address, or something else by which the patient can be reached. */
export interface PatientContact {
  /** The FHIR code, such as "phone" or "email". */
  system: string | null
  /** The FHIR code, such as "home", "mobile" or "old". */
  use: string | null
  value: string
  from: string | null
  until: string | null
}

export interface PatientDetails {
  patient: PatientSummary
  addresses: PatientAddress[]
  contacts: PatientContact[]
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
  /** Why there is no value, in words. Null also if the reason is only that it is unknown. */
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

/** Nobody is logged in, or the session has ended. Whoever listens with onNotLoggedIn has been told. */
export class NotLoggedIn extends Error {}

/** The user is logged in, but their role does not allow this, or the request had no valid CSRF token. */
export class NotAllowed extends Error {}

let notLoggedIn: () => void = () => {}

/** Called whenever CareBridge answers 401, so that the UI can drop what it shows and ask for a login. */
export function onNotLoggedIn(listener: () => void) {
  notLoggedIn = listener
}

/** Turns the answers that every request can get into errors. */
function checkAccess(response: Response): Response {
  if (response.status === 401) {
    notLoggedIn()
    throw new NotLoggedIn('Not logged in')
  }
  if (response.status === 403) {
    throw new NotAllowed('Not allowed')
  }
  return response
}

async function request(path: string, signal: AbortSignal, timeout = TIMEOUT_MS): Promise<Response> {
  const response = await fetch(path, {
    cache: 'no-store',
    signal: AbortSignal.any([signal, AbortSignal.timeout(timeout)]),
  })
  return checkAccess(response)
}

export type Role = 'OPERATOR' | 'SUPERVISOR'

export interface CurrentUser {
  userName: string
  role: Role
  /** The UI logs out after this long without any input. Its own polling would keep the session alive. */
  idleTimeoutSeconds: number
}

/**
 * The token that CareBridge sets in a cookie and expects back in a header for everything that changes something.
 * Another site can neither read the cookie nor set the header, so it cannot send a request in the user's name.
 */
function csrfToken(): string | null {
  const cookie = document.cookie.split('; ').find((entry) => entry.startsWith('XSRF-TOKEN='))
  return cookie ? decodeURIComponent(cookie.slice('XSRF-TOKEN='.length)) : null
}

function post(path: string, init: RequestInit = {}): Promise<Response> {
  const token = csrfToken()
  return fetch(path, {
    ...init,
    method: 'POST',
    cache: 'no-store',
    headers: { ...init.headers, ...(token ? { 'X-XSRF-TOKEN': token } : {}) },
  })
}

/**
 * Who is logged in, or null if nobody is. Every answer also brings a CSRF token, which is why this is asked again
 * after a login and a logout: both throw the old token away.
 */
export async function fetchSession(signal?: AbortSignal): Promise<CurrentUser | null> {
  const response = await fetch('/api/session', {
    cache: 'no-store',
    signal: AbortSignal.any([...(signal ? [signal] : []), AbortSignal.timeout(TIMEOUT_MS)]),
  })
  if (response.status === 401) {
    return null
  }
  if (!response.ok) {
    throw new Error(`/api/session answered ${response.status}`)
  }
  return response.json()
}

export type LoginAnswer = { kind: 'logged-in'; user: CurrentUser } | { kind: 'refused' }

/** The answer says only that the name or the password is wrong, never which. */
export async function logIn(userName: string, password: string): Promise<LoginAnswer> {
  const body = new URLSearchParams({ username: userName, password })
  const send = () => post('/api/login', { body, signal: AbortSignal.timeout(TIMEOUT_MS) })
  if (csrfToken() === null) {
    await fetchSession()
  }
  let response = await send()
  if (response.status === 403) {
    // The token was missing or old. The answer to this brings a new one.
    await fetchSession()
    response = await send()
  }
  if (response.status === 401) {
    return { kind: 'refused' }
  }
  if (!response.ok) {
    throw new Error(`The login was answered with ${response.status}`)
  }
  const user = await fetchSession()
  if (user === null) {
    throw new Error('The login worked, but the session is gone')
  }
  return { kind: 'logged-in', user }
}

/** Ends the session on the server, and gets a new CSRF token for the next login. */
export async function logOut(): Promise<void> {
  try {
    await post('/api/logout', { signal: AbortSignal.timeout(TIMEOUT_MS) })
  } finally {
    await fetchSession().catch(() => null)
  }
}

async function requestOk(path: string, signal: AbortSignal): Promise<Response> {
  const response = await request(path, signal)
  if (!response.ok) {
    throw new Error(`${path} answered ${response.status}`)
  }
  return response
}

/** Messages by what has become of them until now. Each counts once. */
export interface MessageCounts {
  succeeded: number
  rejected: number
  failed: number
  /** The same as an earlier message, which is the one that counts. */
  repeated: number
  unfinished: number
}

/** A hospital system that may send messages. */
export interface SourceState {
  name: string
  /** Null if nothing has ever arrived from it. */
  lastReceivedAt: string | null
  /** How long it may normally send nothing. Null if nobody has said so, and then it is never silent. */
  silenceLimitSeconds: number | null
  silent: boolean
  lastDay: MessageCounts
}

export interface QueueState {
  reading: number
  retrying: number
  waiting: number
  /** Nothing holds them up, but nobody has started them for five minutes. */
  overdue: number
  /** Null if every message is finished. */
  oldestReceivedAt: string | null
}

/** What the last check of the FHIR server has shown. CareBridge makes one every half a minute. */
export interface FhirServerState {
  /** Null until the first check has ended. */
  reachable: boolean | null
  since: string | null
}

export interface Overview {
  /** By CareBridge's clock, which can differ from that of this computer. */
  asOf: string
  sources: SourceState[]
  unknownSource: MessageCounts
  queue: QueueState
  fhirServer: FhirServerState
}

export async function fetchOverview(signal: AbortSignal): Promise<Overview> {
  const response = await requestOk('/api/overview', signal)
  return response.json()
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

export type RetryAnswer =
  | { kind: 'tried'; message: InboundMessage }
  | { kind: 'refused'; reason: string }
  /** CareBridge did not let the request in, so nothing was tried. */
  | { kind: 'not-allowed'; reason: string }

/**
 * Makes one attempt to process a failed message, which can take minutes if the FHIR server is slow. An error does
 * not mean that the retry failed: the attempt may be running, or finished with its answer lost.
 */
export async function retryMessage(id: string): Promise<RetryAnswer> {
  return restart(`/api/messages/${encodeURIComponent(id)}/retry`)
}

/**
 * Lets a rejected patient update replace a birth date that contradicts the known one, and makes one attempt at once.
 * Supervisors only. Answered like a retry.
 */
export async function approveBirthDate(id: string): Promise<RetryAnswer> {
  return restart(`/api/messages/${encodeURIComponent(id)}/birth-date-approval`)
}

async function restart(path: string): Promise<RetryAnswer> {
  const response = await post(path, { signal: AbortSignal.timeout(FHIR_TIMEOUT_MS) })
  if (response.status === 409 || response.status === 403) {
    const problem: { detail: string } = await response.json()
    return { kind: response.status === 409 ? 'refused' : 'not-allowed', reason: problem.detail }
  }
  checkAccess(response)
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

/** Everybody who has the record number in the message, or the one that has replaced it in a merge. */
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

// The audit trail, for supervisors. It names patients only by the FHIR server's ID, never with patient data.

export type AuditEvent =
  | 'LOGIN'
  | 'LOGIN_FAILED'
  | 'LOGOUT'
  | 'ORIGINAL_MESSAGE_VIEWED'
  | 'MESSAGE_PATIENTS_FOUND'
  | 'PATIENTS_SEARCHED'
  | 'PATIENT_VIEWED'
  | 'LAB_REPORTS_VIEWED'
  | 'RETRY_REQUESTED'
  | 'BIRTH_DATE_APPROVED'
  | 'MESSAGE_REFUSED'
  | 'AUDIT_TRAIL_READ'
  | 'USER_CREATED'
  | 'USER_PASSWORD_CHANGED'
  | 'USER_DISABLED'
  | 'USER_ENABLED'
  | 'SENDER_TOKEN_CREATED'
  | 'SENDER_TOKEN_REVOKED'

/** USER logged in or tried to, SENDER is a sending system, COMMAND_LINE an operating-system user who ran the jar. */
export type ActorType = 'USER' | 'SENDER' | 'COMMAND_LINE' | 'UNKNOWN'

export interface AuditEntry {
  id: number
  occurredAt: string
  event: AuditEvent
  actorType: ActorType
  /** Null if the actor is unknown. */
  actorName: string | null
  messageId: string | null
  /** The FHIR server's ID of the patient, never a record number. */
  patientId: string | null
  /** The user or sender token that a command created or changed. */
  subject: string | null
  /** A few words that CareBridge wrote, such as which field a search used. Never what somebody typed. */
  detail: string | null
  found: number | null
  foundMore: boolean | null
}

export interface AuditPage {
  entries: AuditEntry[]
  nextCursor: string | null
}

/** @param filter query parameters that choose the entries: event, actor, from and to */
export async function fetchAudit(filter: string, cursor: string | null, signal: AbortSignal): Promise<AuditPage> {
  const parameters = new URLSearchParams(filter)
  if (cursor !== null) {
    parameters.set('cursor', cursor)
  }
  const response = await requestOk(`/api/audit?${parameters}`, signal)
  return response.json()
}
