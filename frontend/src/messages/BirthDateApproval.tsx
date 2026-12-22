import { useState } from 'react'

import type { InboundMessage, MessageDetails } from '../api'
import { STATUSES } from './status'
import type { useRetry } from './useRetry'

/**
 * Whether a supervisor may approve the message: a patient update rejected for its birth date alone (ADR 23). Not if a
 * merge has retired its record number, because then the patient's data in it are not used at all (ADR 26).
 */
export function canApproveBirthDate(message: InboundMessage): boolean {
  const [error, ...others] = message.issues.filter((issue) => issue.severity === 'ERROR')
  return (
    message.status === 'REJECTED' &&
    message.type === 'PATIENT_UPDATE' &&
    others.length === 0 &&
    message.issues.every((issue) => issue.code !== 'RETIRED_NUMBER') &&
    error?.code === 'AMBIGUOUS_PATIENT' &&
    error.location === 'PID-7'
  )
}

interface Props {
  details: MessageDetails
  approval: ReturnType<typeof useRetry>
}

/**
 * For supervisors only, and only while the message can be approved. Asks once more before it sends anything, because
 * the update then replaces a birth date that may belong to somebody else. The result stays on the screen.
 */
export function BirthDateApproval({ details, approval }: Props) {
  const [confirming, setConfirming] = useState(false)
  const { message, attempts } = details
  const { result, isRunning } = approval
  const canApprove = canApproveBirthDate(message)

  if (!canApprove && !isRunning && !result) {
    return null
  }
  return (
    <section aria-labelledby="approval-heading">
      <h2 id="approval-heading">Another birth date</h2>
      {canApprove && (
        <>
          <p>
            This update has another birth date than the patient that CareBridge knows by this record number. That can be a
            correction, or a message about somebody else. Compare the original message below with the patient&rsquo;s
            page before you decide.
          </p>
          {confirming ? (
            <div role="group" aria-label="Confirm the approval">
              <p>
                <strong>The update will replace the patient&rsquo;s birth date on the FHIR server</strong>, together with
                everything else in it. CareBridge records in the audit trail that you approved it. Every other check
                still applies.
              </p>
              {/* Not "disabled", which would take the focus away. */}
              <button
                type="button"
                aria-disabled={isRunning}
                onClick={() => {
                  approval.start(attempts.length)
                  setConfirming(false)
                }}
              >
                Approve and write the update
              </button>{' '}
              <button type="button" onClick={() => setConfirming(false)}>
                Cancel
              </button>
            </div>
          ) : (
            <button type="button" aria-disabled={isRunning} onClick={() => setConfirming(true)}>
              {isRunning ? 'Writing the update…' : 'Approve the new birth date…'}
            </button>
          )}
        </>
      )}
      {/* Always there, because screen readers announce changes only in an element that they already know. */}
      <div className="result" role="status">
        {isRunning ? (
          <p className="notice notice-busy">Writing the update. This can take a minute if the FHIR server is slow.</p>
        ) : (
          result && <Result result={result} message={message} />
        )}
      </div>
    </section>
  )
}

function Result({ result, message }: { result: NonNullable<Props['approval']['result']>; message: InboundMessage }) {
  switch (result.kind) {
    case 'refused':
      return (
        <p className="notice notice-warning">
          <strong>CareBridge refused the approval.</strong> {result.reason}.
        </p>
      )
    case 'not-allowed':
      return (
        <p className="notice notice-error">
          <strong>CareBridge did not accept the request, so nothing was approved.</strong> {result.reason}.
        </p>
      )
    case 'lost':
      return (
        <p className="notice notice-warning">
          <strong>No answer came back.</strong> The newest attempt below shows whether the approval arrived. This page
          keeps checking.
        </p>
      )
    case 'tried':
      return message.status === 'SUCCEEDED' ? (
        <p className="notice notice-good">Approved. The update has been written to the FHIR server.</p>
      ) : (
        <p className="notice notice-warning">
          Approved, and the attempt ended as: {STATUSES[message.status].label}. The newest attempt below says why. The
          approval counted for that attempt only.
        </p>
      )
  }
}
