import type { AttemptOutcome, InboundMessage, MessageIssue, MessageStatus, MessageType } from '../api'

type Tone = 'good' | 'bad' | 'busy' | 'neutral'

export const TYPES: Record<MessageType, string> = {
  ADMISSION: 'Admission',
  PATIENT_UPDATE: 'Patient update',
  DISCHARGE: 'Discharge',
  DISCHARGE_CANCELLED: 'Discharge cancelled',
  ADMISSION_CANCELLED: 'Admission cancelled',
  PATIENT_MERGE: 'Patient merge',
  LAB_RESULTS: 'Lab results',
}

export const STATUSES: Record<MessageStatus, { label: string; tone: Tone; explanation: string }> = {
  RECEIVED: {
    label: 'Received',
    tone: 'busy',
    explanation: 'The message is stored, and CareBridge is working on it.',
  },
  WAITING: {
    label: 'Waiting',
    tone: 'busy',
    explanation:
      'An earlier message for the same patient has to be finished first. This one follows by itself, so that older data never replaces newer data.',
  },
  SUCCEEDED: {
    label: 'Succeeded',
    tone: 'good',
    explanation: 'The message has been written to the FHIR server.',
  },
  REJECTED: {
    label: 'Rejected',
    tone: 'bad',
    explanation:
      'CareBridge could not use this message safely, so it wrote nothing. Sending it again unchanged does not help. A corrected message needs a new control ID.',
  },
  RETRY_PENDING: {
    label: 'Retrying',
    tone: 'busy',
    explanation:
      'The message could not be written yet, for a reason that may pass. CareBridge tries again by itself, and the sender need not do anything.',
  },
  FAILED: {
    label: 'Failed',
    tone: 'bad',
    explanation: 'CareBridge has stopped trying to use this message. Somebody has to look at it.',
  },
  DUPLICATE: {
    label: 'Duplicate',
    tone: 'neutral',
    explanation: 'CareBridge already had this message, so it wrote nothing again. The earlier message is the one that counts.',
  },
}

export const OUTCOMES: Record<AttemptOutcome, { label: string; explanation: string | null }> = {
  SUCCEEDED: { label: 'Succeeded', explanation: null },
  REJECTED: { label: 'Rejected', explanation: null },
  DUPLICATE: { label: 'Recognized as a duplicate', explanation: null },
  POSTPONED: {
    label: 'Postponed',
    explanation: 'An earlier message for the same patient had to be finished first.',
  },
  TEMPORARY_FAILURE: { label: 'Temporary failure', explanation: null },
  PERMANENT_FAILURE: { label: 'Permanent failure', explanation: null },
}

const UNFINISHED: ReadonlySet<MessageStatus> = new Set(['RECEIVED', 'WAITING', 'RETRY_PENDING'])

export function isUnfinished(message: InboundMessage): boolean {
  return UNFINISHED.has(message.status)
}

export function warningsOf(message: InboundMessage): MessageIssue[] {
  return message.issues.filter((issue) => issue.severity === 'WARNING')
}

/** Errors before warnings. The API lists warnings first, but an error is what decided the status. */
export function bySeverity(issues: MessageIssue[]): MessageIssue[] {
  return issues.toSorted((a, b) => Number(a.severity === 'WARNING') - Number(b.severity === 'WARNING'))
}
