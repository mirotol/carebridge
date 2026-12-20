import { Link, useNavigate, useSearchParams } from 'react-router'

import type { InboundMessage } from '../api'
import { Loading, NotReachable, OutOfDate } from '../Refreshing'
import { Time } from '../time'
import { addressOf, ALL, type Filter, findFilter, MAIN_FILTERS, STATUS_FILTERS } from './filters'
import { bySeverity, TYPES } from './status'
import { StatusBadge } from './StatusBadge'
import { useMessages } from './useMessages'

export function MessageListPage() {
  const [search] = useSearchParams()
  const filter = findFilter(search.get('show'))
  return (
    <>
      <title>Messages · CareBridge</title>
      <h1>Messages</h1>
      <p className="lead">HL7 v2 messages from the hospital systems, newest first. Refreshed every few seconds.</p>
      <FilterBar current={filter} />
      <MessageList key={filter.name} filter={filter} />
    </>
  )
}

function FilterBar({ current }: { current: Filter }) {
  const navigate = useNavigate()
  const status = STATUS_FILTERS.includes(current) ? current.name : ''
  return (
    <div className="filters">
      <nav aria-label="Filter messages">
        {MAIN_FILTERS.map((filter) => (
          <Link key={filter.name} to={addressOf(filter)} aria-current={filter === current ? 'true' : undefined}>
            {filter.label}
          </Link>
        ))}
      </nav>
      <label>
        Only status
        <select value={status} onChange={(event) => void navigate(addressOf(findFilter(event.target.value)))}>
          <option value="">Choose…</option>
          {STATUS_FILTERS.map((filter) => (
            <option key={filter.name} value={filter.name}>
              {filter.label}
            </option>
          ))}
        </select>
      </label>
    </div>
  )
}

function MessageList({ filter }: { filter: Filter }) {
  const list = useMessages(filter.query)

  if (!list.messages) {
    // Every new try clears the error, so the count is what keeps this from flickering.
    return list.errorUpdateCount > 0 ? <NotReachable what="The messages" /> : <Loading what="messages" />
  }
  return (
    <>
      {list.isRefetchError && <OutOfDate since={list.dataUpdatedAt} />}
      {list.messages.length === 0 ? (
        <p className="empty">
          {filter === ALL
            ? 'No messages have arrived yet. They appear here as soon as a hospital system sends one.'
            : 'No message matches this filter.'}
        </p>
      ) : (
        <MessageTable messages={list.messages} />
      )}
      {list.isFetchNextPageError && (
        <p className="notice notice-error" role="alert">
          Older messages could not be loaded.
        </p>
      )}
      {list.hasNextPage && (
        <button type="button" onClick={() => void list.loadOlder()} disabled={list.isFetchingNextPage}>
          {list.isFetchingNextPage ? 'Loading…' : 'Load older messages'}
        </button>
      )}
    </>
  )
}

function MessageTable({ messages }: { messages: InboundMessage[] }) {
  return (
    <table className="records messages">
      <thead>
        <tr>
          <th scope="col">Status</th>
          <th scope="col">Received</th>
          <th scope="col">Type</th>
          <th scope="col">Source</th>
          <th scope="col">Control ID</th>
          <th scope="col">First problem</th>
        </tr>
      </thead>
      <tbody>
        {messages.map((message) => (
          <tr key={message.id}>
            <td>
              <StatusBadge message={message} />
            </td>
            <td className="received">
              <Time value={message.receivedAt} />
            </td>
            <td>{message.type ? TYPES[message.type] : <span className="unknown">Unknown type</span>}</td>
            <td>{message.source ?? <span className="unknown">Unknown source</span>}</td>
            <td>
              <Link to={`/messages/${message.id}`}>{message.controlId ?? 'No control ID'}</Link>
            </td>
            <td className="problem">
              <FirstProblem message={message} />
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

function FirstProblem({ message }: { message: InboundMessage }) {
  const [first, ...others] = bySeverity(message.issues)
  if (!first) {
    return null
  }
  return (
    <>
      {first.severity === 'WARNING' && 'Warning: '}
      {first.location && <code>{first.location}</code>} {first.description}
      {others.length > 0 && <span className="more"> (+{others.length} more)</span>}
    </>
  )
}
