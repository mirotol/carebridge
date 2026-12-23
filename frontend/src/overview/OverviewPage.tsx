import { useQuery } from '@tanstack/react-query'
import { useId } from 'react'
import { Link } from 'react-router'

import { fetchOverview, type FhirServerState, type MessageCounts, type QueueState, type SourceState } from '../api'
import { Badge } from '../Badge'
import { addressOf, ALL, findFilter, type Sender, UNKNOWN_SENDER } from '../messages/filters'
import { POLL_INTERVAL_MS } from '../queryClient'
import { Loading, NotReachable, OutOfDate } from '../Refreshing'
import { Time } from '../time'
import { formatDuration, secondsBetween } from './duration'

export function OverviewPage() {
  const overview = useQuery({
    queryKey: ['overview'],
    queryFn: ({ signal }) => fetchOverview(signal),
    refetchInterval: POLL_INTERVAL_MS,
  })
  return (
    <>
      <title>Overview · CareBridge</title>
      <h1>Overview</h1>
      <p className="lead">Whether messages arrive, and whether they are used. Refreshed every few seconds.</p>
      {overview.isRefetchError && <OutOfDate since={overview.dataUpdatedAt} />}
      {overview.data ? (
        <>
          <Sources sources={overview.data.sources} asOf={overview.data.asOf} />
          <Strangers counts={overview.data.unknownSource} />
          <FhirServer state={overview.data.fhirServer} />
          <Queue queue={overview.data.queue} asOf={overview.data.asOf} />
        </>
      ) : overview.errorUpdateCount > 0 ? (
        <NotReachable what="The overview" />
      ) : (
        <Loading what="the overview" />
      )}
    </>
  )
}

function Sources({ sources, asOf }: { sources: SourceState[]; asOf: string }) {
  const heading = useId()
  return (
    <section aria-labelledby={heading}>
      <h2 id={heading}>Hospital systems</h2>
      {sources.some((source) => source.silent) && (
        <p className="notice notice-error" role="status">
          <strong>A system has gone silent.</strong> Its connection may be broken, although nothing has failed here. If
          CareBridge itself was stopped for a while, this ends with the next message.
        </p>
      )}
      <table className="records sources">
        <thead>
          <tr>
            <th scope="col">System</th>
            <th scope="col">State</th>
            <th scope="col">Newest message</th>
            <th scope="col">Last 24 hours</th>
          </tr>
        </thead>
        <tbody>
          {sources.map((source) => (
            <tr key={source.name}>
              <th scope="row">
                <Link to={addressOf(ALL, { source: source.name })}>{source.name}</Link>
              </th>
              <td>
                <Silence source={source} />
              </td>
              <td data-label="Newest message">
                {source.lastReceivedAt ? (
                  <>
                    <Time value={source.lastReceivedAt} />
                    <span className="ago">{formatDuration(secondsBetween(source.lastReceivedAt, asOf))} ago</span>
                  </>
                ) : (
                  <span className="unknown">None yet</span>
                )}
              </td>
              <td data-label="Last 24 hours">
                <Counts counts={source.lastDay} sender={{ source: source.name }} />
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  )
}

function Silence({ source }: { source: SourceState }) {
  const limit = source.silenceLimitSeconds
  if (source.lastReceivedAt === null) {
    return <Badge kind="neutral">Nothing received yet</Badge>
  }
  if (limit === null) {
    return <Badge kind="neutral">No limit for silence</Badge>
  }
  return (
    <>
      {source.silent ? <Badge kind="bad">Silent</Badge> : <Badge kind="good">Sending</Badge>}
      <span className="ago">Limit: {formatDuration(limit)}</span>
    </>
  )
}

/** Only what there is, because a row of zeros hides the number that matters. */
function Counts({ counts, sender }: { counts: MessageCounts; sender: Sender }) {
  const kinds = [
    { count: counts.failed, label: 'failed', show: 'failed', isProblem: true },
    { count: counts.rejected, label: 'rejected', show: 'rejected', isProblem: true },
    { count: counts.unfinished, label: 'not finished', show: null, isProblem: false },
    { count: counts.succeeded, label: 'succeeded', show: 'succeeded', isProblem: false },
    { count: counts.repeated, label: counts.repeated === 1 ? 'duplicate' : 'duplicates', show: 'duplicate', isProblem: false },
  ].filter(({ count }) => count > 0)
  if (kinds.length === 0) {
    return <span className="unknown">No messages</span>
  }
  return (
    <ul className="counts">
      {kinds.map(({ count, label, show, isProblem }) => (
        <li key={label} className={isProblem ? 'severity-error' : undefined}>
          {/* No filter shows exactly the unfinished ones. */}
          {show ? <Link to={addressOf(findFilter(show), sender)}>{`${count} ${label}`}</Link> : `${count} ${label}`}
        </li>
      ))}
    </ul>
  )
}

/** A system that has changed its name is a stranger here, and silent above. */
function Strangers({ counts }: { counts: MessageCounts }) {
  const heading = useId()
  if (Object.values(counts).every((count) => count === 0)) {
    return null
  }
  return (
    <section aria-labelledby={heading}>
      <h2 id={heading}>From an unknown system</h2>
      <p>
        In the last 24 hours, messages arrived that name none of the systems above. If one of those is silent, it may
        have changed its name (MSH-3 or MSH-4).
      </p>
      <Counts counts={counts} sender={UNKNOWN_SENDER} />
    </section>
  )
}

function FhirServer({ state }: { state: FhirServerState }) {
  const heading = useId()
  return (
    <section aria-labelledby={heading}>
      <h2 id={heading}>FHIR server</h2>
      {state.reachable === false && (
        <p className="notice notice-error" role="status">
          <strong>The FHIR server does not answer.</strong> CareBridge still accepts messages, and writes them by itself
          when the server is back. Patients cannot be looked up until then.
        </p>
      )}
      {state.reachable === null && <Badge kind="neutral">Not checked yet</Badge>}
      {state.reachable === true && <Badge kind="good">Answers</Badge>}
      {state.reachable === false && <Badge kind="bad">Does not answer</Badge>}
      {state.reachable === false && state.since && (
        <span className="when">
          First noticed <Time value={state.since} />
        </span>
      )}
    </section>
  )
}

function Queue({ queue, asOf }: { queue: QueueState; asOf: string }) {
  const heading = useId()
  return (
    <section aria-labelledby={heading}>
      <h2 id={heading}>Not finished</h2>
      {queue.overdue > 0 && (
        <p className="notice notice-warning" role="status">
          <strong>CareBridge is behind.</strong> {queue.overdue === 1 ? 'One message' : `${queue.overdue} messages`}{' '}
          could have been tried again more than five minutes ago. If this does not get better, CareBridge may need a
          restart.
        </p>
      )}
      {queue.oldestReceivedAt === null ? (
        <p>CareBridge has finished every message.</p>
      ) : (
        <dl className="facts">
          <dt>Oldest</dt>
          <dd>
            Received <Time value={queue.oldestReceivedAt} />,{' '}
            {formatDuration(secondsBetween(queue.oldestReceivedAt, asOf))} ago
          </dd>
          <dt>Retrying</dt>
          <dd>
            <Link to={addressOf(findFilter('retry-pending'))}>{queue.retrying}</Link>
            {queue.retrying > 0 && ', after a failure that may pass. CareBridge goes on by itself'}
          </dd>
          <dt>Waiting</dt>
          <dd>
            <Link to={addressOf(findFilter('waiting'))}>{queue.waiting}</Link>
            {queue.waiting > 0 && ', for an earlier message about the same patient'}
          </dd>
          <dt>In their first attempt</dt>
          <dd>
            <Link to={addressOf(findFilter('received'))}>{queue.reading}</Link>
          </dd>
        </dl>
      )}
    </section>
  )
}
