import type { AuditEntry, AuditEvent } from '../api'

/** What happened, in the words of the list. */
export const EVENTS: Record<AuditEvent, string> = {
  LOGIN: 'Logged in',
  LOGIN_FAILED: 'Login refused',
  LOGOUT: 'Logged out',
  ORIGINAL_MESSAGE_VIEWED: 'Viewed an original message',
  MESSAGE_PATIENTS_FOUND: 'Looked up the patient of a message',
  PATIENTS_SEARCHED: 'Searched for patients',
  PATIENT_VIEWED: 'Viewed a patient',
  LAB_REPORTS_VIEWED: 'Viewed lab results',
  RETRY_REQUESTED: 'Asked for a retry',
  BIRTH_DATE_APPROVED: 'Approved another birth date',
  MESSAGE_REFUSED: 'Message refused',
  AUDIT_TRAIL_READ: 'Read the audit trail',
  USER_CREATED: 'Created a user',
  USER_PASSWORD_CHANGED: 'Changed a password',
  USER_DISABLED: 'Disabled a user',
  USER_ENABLED: 'Enabled a user',
  SENDER_TOKEN_CREATED: 'Created a sender token',
  SENDER_TOKEN_REVOKED: 'Revoked a sender token',
}

export interface EventGroup {
  label: string
  events: AuditEvent[]
}

/** The choices of the filter. A group can be chosen as a whole, or one of its events. */
export const EVENT_GROUPS: EventGroup[] = [
  {
    label: 'Patient data',
    events: [
      'ORIGINAL_MESSAGE_VIEWED',
      'MESSAGE_PATIENTS_FOUND',
      'PATIENTS_SEARCHED',
      'PATIENT_VIEWED',
      'LAB_REPORTS_VIEWED',
    ],
  },
  { label: 'Logins', events: ['LOGIN', 'LOGIN_FAILED', 'LOGOUT'] },
  { label: 'Messages', events: ['RETRY_REQUESTED', 'BIRTH_DATE_APPROVED', 'MESSAGE_REFUSED'] },
  {
    label: 'Users and sender tokens',
    events: [
      'USER_CREATED',
      'USER_PASSWORD_CHANGED',
      'USER_DISABLED',
      'USER_ENABLED',
      'SENDER_TOKEN_CREATED',
      'SENDER_TOKEN_REVOKED',
    ],
  },
  { label: 'The audit trail', events: ['AUDIT_TRAIL_READ'] },
]

/** Who did it, said so that a user, a sending system and a person at the server cannot be mistaken for each other. */
export function describeActor({ actorType, actorName }: AuditEntry): string {
  switch (actorType) {
    case 'USER':
      return actorName ?? 'A user'
    case 'SENDER':
      return `Sender token ${actorName}`
    case 'COMMAND_LINE':
      return `${actorName} on the server's command line`
    case 'UNKNOWN':
      return 'Unknown'
  }
}

/** How many patients a search or a lookup found. */
export function describeFound({ found, foundMore }: AuditEntry): string | null {
  if (found === null) {
    return null
  }
  const patients = found === 1 ? '1 patient' : `${found} patients`
  return foundMore ? `Showed ${patients} of more` : `Found ${patients}`
}
