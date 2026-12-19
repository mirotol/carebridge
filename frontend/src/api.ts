// The types mirror the records in backend/src/main/java/io/github/mirotol/carebridge/messaging.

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

export interface InboundMessage {
  id: string
  status: MessageStatus
  receivedAt: string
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

/** A server that hangs must count as a failure. Otherwise old data would look up to date. */
const TIMEOUT_MS = 10_000

/**
 * For requests that make CareBridge ask the FHIR server. It waits up to 12 seconds for each of a few answers, and
 * giving up before it does would look as if CareBridge itself could not be reached.
 */
const FHIR_TIMEOUT_MS = 40_000

async function request(path: string, signal: AbortSignal): Promise<Response> {
  return fetch(path, {
    cache: 'no-store',
    signal: AbortSignal.any([signal, AbortSignal.timeout(TIMEOUT_MS)]),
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
