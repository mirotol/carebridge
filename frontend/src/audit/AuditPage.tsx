import { useInfiniteQuery, useQueryClient } from '@tanstack/react-query'
import { type SubmitEvent, useState } from 'react'
import { Link, useNavigate, useSearchParams } from 'react-router'

import { type AuditEntry, fetchAudit } from '../api'
import { Loading } from '../Refreshing'
import { Time } from '../time'
import { describeActor, describeFound, EVENT_GROUPS, EVENTS } from './events'

/** The filter, as the address holds it. The times are moments, such as 2026-12-21T08:00:00.000Z. */
interface Filter {
  event: string
  actor: string
  from: string
  to: string
}

const FILTER_KEYS = ['event', 'actor', 'from', 'to'] as const

function filterOf(search: URLSearchParams): Filter {
  return {
    event: search.get('event') ?? '',
    actor: search.get('actor') ?? '',
    from: search.get('from') ?? '',
    to: search.get('to') ?? '',
  }
}

/** The query parameters of the address and of the API, which are the same. Empty ones are left out. */
function queryOf(filter: Filter): string {
  const parameters = new URLSearchParams()
  for (const key of FILTER_KEYS) {
    if (filter[key] !== '') {
      parameters.set(key, filter[key])
    }
  }
  return parameters.toString()
}

export function AuditPage() {
  const [search] = useSearchParams()
  const filter = filterOf(search)
  const query = queryOf(filter)
  return (
    <>
      <title>Audit trail · CareBridge</title>
      <h1>Audit trail</h1>
      <p className="lead">
        Who did what in CareBridge, newest first. Entries can only be added: nobody can change or remove one here.
        Opening this page is recorded too.
      </p>
      {/* New ones for another filter. Siblings need keys of their own. */}
      <FilterForm key={`filter ${query}`} filter={filter} />
      <Entries key={`entries ${query}`} query={query} filtered={query !== ''} />
    </>
  )
}

function pad(number: number): string {
  return String(number).padStart(2, '0')
}

/** The value of a datetime-local field, which is in the user's time zone, for a moment. */
function toField(moment: string): string {
  if (moment === '') {
    return ''
  }
  const date = new Date(moment)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

/** Without an offset, JavaScript reads the field's value in the user's time zone. */
function fromField(value: string): string {
  return value === '' ? '' : new Date(value).toISOString()
}

function FilterForm({ filter }: { filter: Filter }) {
  const navigate = useNavigate()
  const [event, setEvent] = useState(filter.event)
  const [actor, setActor] = useState(filter.actor)
  const [from, setFrom] = useState(toField(filter.from))
  const [to, setTo] = useState(toField(filter.to))

  function submit(submitted: SubmitEvent) {
    submitted.preventDefault()
    const query = queryOf({ event, actor: actor.trim(), from: fromField(from), to: fromField(to) })
    void navigate(query === '' ? '/audit' : `/audit?${query}`)
  }

  return (
    <form className="search audit-filter" aria-label="Filter the audit trail" onSubmit={submit}>
      <div className="fields">
        <label>
          What
          <select value={event} onChange={(changed) => setEvent(changed.target.value)}>
            <option value="">Everything</option>
            {EVENT_GROUPS.map((group) => (
              <optgroup key={group.label} label={group.label}>
                {group.events.length > 1 && <option value={group.events.join(',')}>All: {group.label}</option>}
                {group.events.map((name) => (
                  <option key={name} value={name}>
                    {EVENTS[name]}
                  </option>
                ))}
              </optgroup>
            ))}
          </select>
        </label>
        <label>
          Who
          <input
            type="text"
            value={actor}
            onChange={(changed) => setActor(changed.target.value)}
            placeholder="User or sender token"
            spellCheck={false}
            autoComplete="off"
          />
        </label>
        <label>
          From
          <input type="datetime-local" value={from} onChange={(changed) => setFrom(changed.target.value)} />
        </label>
        <label>
          Until
          <input
            type="datetime-local"
            value={to}
            min={from || undefined}
            onChange={(changed) => setTo(changed.target.value)}
          />
        </label>
        <button type="submit">Filter</button>
        <Link to="/audit">Clear the filter</Link>
      </div>
    </form>
  )
}

function Entries({ query, filtered }: { query: string; filtered: boolean }) {
  const queryClient = useQueryClient()
  const queryKey = ['audit', query]
  const list = useInfiniteQuery({
    queryKey,
    queryFn: ({ pageParam, signal }) => fetchAudit(query, pageParam, signal),
    initialPageParam: null as string | null,
    getNextPageParam: (page) => page.nextCursor,
    // Who looked at which patient is close to patient data, so the cache does not keep it.
    gcTime: 0,
    // Each reading is recorded, so the page asks only when the supervisor does.
    staleTime: Infinity,
  })
  const showNewest = () => void queryClient.resetQueries({ queryKey })

  if (list.isPending) {
    return <Loading what="the audit trail" />
  }
  if (list.isError) {
    return (
      <div className="notice notice-error" role="alert">
        <p>
          <strong>The audit trail could not be loaded.</strong> CareBridge could not be reached, or it could not record
          that you read the audit trail and therefore shows nothing.
        </p>
        <button type="button" onClick={() => void list.refetch()}>
          Try again
        </button>
      </div>
    )
  }
  const entries = list.data.pages.flatMap((page) => page.entries)
  return (
    <>
      <p className="audit-actions">
        <button type="button" onClick={showNewest}>
          Show the newest
        </button>
      </p>
      {entries.length === 0 ? (
        <p className="empty">{filtered ? 'No entry matches this filter.' : 'Nothing has been recorded yet.'}</p>
      ) : (
        <EntryTable entries={entries} />
      )}
      {list.isFetchNextPageError && (
        <p className="notice notice-error" role="alert">
          Older entries could not be loaded.
        </p>
      )}
      {list.hasNextPage && (
        <button type="button" onClick={() => void list.fetchNextPage()} disabled={list.isFetchingNextPage}>
          {list.isFetchingNextPage ? 'Loading…' : 'Load older entries'}
        </button>
      )}
    </>
  )
}

function EntryTable({ entries }: { entries: AuditEntry[] }) {
  return (
    <table className="records audit">
      <thead>
        <tr>
          <th scope="col">When</th>
          <th scope="col">What</th>
          <th scope="col">Who</th>
          <th scope="col">Concerns</th>
          <th scope="col">Details</th>
        </tr>
      </thead>
      <tbody>
        {entries.map((entry) => (
          <tr key={entry.id}>
            <td className="received" data-label="When">
              <Time value={entry.occurredAt} />
            </td>
            <td>{EVENTS[entry.event] ?? entry.event}</td>
            <td>
              {entry.actorType === 'UNKNOWN' ? <span className="unknown">{describeActor(entry)}</span> : describeActor(entry)}
            </td>
            <td>
              <Concerns entry={entry} />
            </td>
            <td>{details(entry)}</td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}

/** The message or the patient, by ID only. The page that it links to records whoever opens it. */
function Concerns({ entry }: { entry: AuditEntry }) {
  return (
    <>
      {entry.messageId && (
        <Link to={`/messages/${entry.messageId}`}>
          Message <code>{entry.messageId.slice(0, 8)}</code>
        </Link>
      )}
      {entry.patientId && (
        <Link to={`/patients/${encodeURIComponent(entry.patientId)}`}>
          Patient <code>{entry.patientId}</code>
        </Link>
      )}
      {entry.subject && <code>{entry.subject}</code>}
    </>
  )
}

function details(entry: AuditEntry): string {
  const found = describeFound(entry)
  const words =
    entry.detail === null
      ? null
      : entry.event === 'PATIENTS_SEARCHED'
        ? `By ${entry.detail}`
        : entry.event === 'MESSAGE_REFUSED'
          ? `Came with ${entry.detail}`
          : entry.detail
  if (entry.event === 'LOGIN_FAILED' && entry.actorType === 'UNKNOWN') {
    return 'No user has the name that was typed'
  }
  return [words, found].filter(Boolean).join('. ')
}
