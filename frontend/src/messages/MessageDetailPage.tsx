import { useQuery } from '@tanstack/react-query'
import { useId, useState } from 'react'
import { Link, useParams } from 'react-router'

import { approveBirthDate, fetchMessageDetails, type InboundMessage, type MessageIssue, type ProcessingAttempt } from '../api'
import { NotFound } from '../NotFound'
import { POLL_INTERVAL_MS } from '../queryClient'
import { Loading, NotReachable, OutOfDate } from '../Refreshing'
import { useUser } from '../session/Session'
import { Time } from '../time'
import { BirthDateApproval } from './BirthDateApproval'
import { MessagePatients } from './MessagePatients'
import { OriginalMessage } from './OriginalMessage'
import { Retry } from './Retry'
import { bySeverity, isUnfinished, OUTCOMES, STATUSES, TYPES, warningsOf } from './status'
import { StatusBadge } from './StatusBadge'
import { mayChange, useRetry } from './useRetry'

export function MessageDetailPage() {
  const { id = '' } = useParams()
  // The key makes sure that an original message on the screen is not carried over to another message.
  return <MessageDetail key={id} id={id} />
}

function MessageDetail({ id }: { id: string }) {
  const user = useUser()
  const retry = useRetry(id)
  const approval = useRetry(id, approveBirthDate, 'birth-date-approval')
  const details = useQuery({
    queryKey: ['message', id],
    queryFn: ({ signal }) => fetchMessageDetails(id, signal),
    refetchInterval: ({ state: { data, status } }) =>
      data === undefined ||
      status === 'error' ||
      (data !== null && (mayChange(data, retry.result) || mayChange(data, approval.result)))
        ? POLL_INTERVAL_MS
        : false,
  })

  if (details.data === null) {
    return <NotFound title="Message not found">CareBridge has no message with this ID.</NotFound>
  }
  if (details.data === undefined) {
    return (
      <>
        <title>Message · CareBridge</title>
        <h1>Message</h1>
        {details.errorUpdateCount > 0 ? <NotReachable what="The message" /> : <Loading what="the message" />}
      </>
    )
  }

  const { message, attempts } = details.data
  const name = message.controlId ?? 'without a control ID'
  return (
    <>
      <title>{`Message ${name} · CareBridge`}</title>
      <h1>Message {name}</h1>
      {details.isRefetchError && <OutOfDate since={details.dataUpdatedAt} />}
      <section className="status" aria-label="Status">
        <StatusBadge message={message} />
        <p>{STATUSES[message.status].explanation}</p>
        {message.status === 'SUCCEEDED' && warningsOf(message).length > 0 && (
          <p>Something in it was unclear. The warnings below say what to check.</p>
        )}
        <EarlierMessage message={message} />
      </section>
      <Retry details={details.data} loadedAt={details.dataUpdatedAt} retry={retry} />
      {user.role === 'SUPERVISOR' && <BirthDateApproval details={details.data} approval={approval} />}
      <dl className="facts">
        <dt>Received</dt>
        <dd>
          <Time value={message.receivedAt} />
        </dd>
        <dt>Type</dt>
        <dd>{message.type ? TYPES[message.type] : 'Unknown'}</dd>
        <dt>Source</dt>
        <dd>{message.source ?? 'Unknown'}</dd>
        <dt>Sent by</dt>
        <dd>{message.sentBy ? `Sender token ${message.sentBy}` : 'Not recorded: MLLP, or from before CareBridge recorded it'}</dd>
        <dt>Control ID</dt>
        <dd>{message.controlId ?? 'None that can be used'}</dd>
        <dt>CareBridge ID</dt>
        <dd>
          <code>{message.id}</code>
        </dd>
      </dl>
      <Problems issues={message.issues} />
      {user.role === 'SUPERVISOR' ? (
        <>
          <MessagePatients message={message} />
          <Original id={message.id} />
        </>
      ) : (
        <section>
          <h2>Patient data</h2>
          <p>
            The patient of this message and the original text are shown only to supervisors. The problems above name the
            fields without their contents.
          </p>
        </section>
      )}
      <Attempts attempts={attempts} finished={!isUnfinished(message)} />
    </>
  )
}

/** A repeated control ID means one of two things, and only the status tells which. */
function EarlierMessage({ message }: { message: InboundMessage }) {
  if (message.duplicateOf === null) {
    return null
  }
  const sameContent = message.status === 'DUPLICATE'
  return (
    <p>
      {sameContent
        ? 'Both have exactly the same content. A sender repeats a message if it did not get an answer. '
        : 'The sender had already used this control ID for a message with other content. CareBridge does not guess which one is right. '}
      <Link to={`/messages/${message.duplicateOf}`}>
        {sameContent ? 'Open the earlier message' : 'Open the message that used the control ID first'}
      </Link>
    </p>
  )
}

function Problems({ issues }: { issues: MessageIssue[] }) {
  const byField = new Map<string | null, MessageIssue[]>()
  for (const issue of bySeverity(issues)) {
    byField.set(issue.location, [...(byField.get(issue.location) ?? []), issue])
  }
  return (
    <section>
      <h2>Problems</h2>
      {issues.length === 0 ? (
        <p>None.</p>
      ) : (
        <dl className="problems">
          {[...byField].map(([field, found]) => (
            <div key={field}>
              <dt>{field === null ? 'Not in the message' : <code>{field}</code>}</dt>
              {found.map((issue) => (
                <dd key={issue.code + issue.description}>
                  <strong className={`severity-${issue.severity.toLowerCase()}`}>
                    {issue.severity === 'ERROR' ? 'Error' : 'Warning'}
                  </strong>{' '}
                  {issue.description}
                </dd>
              ))}
            </div>
          ))}
        </dl>
      )}
    </section>
  )
}

function Original({ id }: { id: string }) {
  const [shown, setShown] = useState(false)
  const textId = useId()
  return (
    <section>
      <h2>Original message</h2>
      <p>
        The HL7 v2 text as the hospital sent it, one segment per line. It contains patient data, so it is loaded only
        when you ask for it.
      </p>
      <button type="button" aria-expanded={shown} aria-controls={textId} onClick={() => setShown(!shown)}>
        {shown ? 'Hide original' : 'Show original'}
      </button>
      <div id={textId}>{shown && <OriginalMessage id={id} />}</div>
    </section>
  )
}

function Attempts({ attempts, finished }: { attempts: ProcessingAttempt[]; finished: boolean }) {
  const newest = attempts.at(-1)
  return (
    <section>
      <h2>Attempts</h2>
      {attempts.length === 0 ? (
        <p>None recorded.</p>
      ) : (
        <ol className="attempts" reversed>
          {attempts.toReversed().map((attempt) => (
            <li key={attempt.number}>
              <Attempt attempt={attempt} over={finished || attempt !== newest} />
            </li>
          ))}
        </ol>
      )}
    </section>
  )
}

/** @param over whether the message has moved on, so that an attempt without a result will never get one */
function Attempt({ attempt, over }: { attempt: ProcessingAttempt; over: boolean }) {
  const outcome = attempt.outcome && OUTCOMES[attempt.outcome]
  const explanation = attempt.reason ?? outcome?.explanation
  return (
    <>
      <strong>{outcome?.label ?? (over ? 'Cut off before it finished' : 'No result yet')}</strong>
      <span className="when">
        <Time value={attempt.startedAt} />
      </span>
      {explanation && <p>{explanation}</p>}
      {attempt.birthDateApprovedBy && <p>{attempt.birthDateApprovedBy} approved another birth date for this attempt.</p>}
    </>
  )
}
