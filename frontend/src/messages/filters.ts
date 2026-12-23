import type { MessageStatus } from '../api'
import { STATUSES } from './status'

export interface Filter {
  /** The value of "show" in the address. */
  name: string
  label: string
  /** The query parameters for the API. */
  query: string
}

/** Whose messages to show: those of one configured system, or those that name none. Null for everybody's. */
export type Sender = { source: string } | 'unknown' | null

export const UNKNOWN_SENDER: Sender = 'unknown'

export const ALL: Filter = { name: '', label: 'All', query: '' }

export const MAIN_FILTERS: Filter[] = [
  ALL,
  { name: 'needs-attention', label: 'Needs attention', query: 'status=FAILED,REJECTED' },
  { name: 'with-warnings', label: 'With warnings', query: 'withWarnings=true' },
]

export const STATUS_FILTERS: Filter[] = (Object.keys(STATUSES) as MessageStatus[]).map((status) => ({
  name: status.toLowerCase().replace('_', '-'),
  label: STATUSES[status].label,
  query: `status=${status}`,
}))

/** An unknown name shows everything, which the highlighted filter then says as well. */
export function findFilter(name: string | null): Filter {
  return [...MAIN_FILTERS, ...STATUS_FILTERS].find((filter) => filter.name === name) ?? ALL
}

export function findSender(search: URLSearchParams): Sender {
  if (search.get('from') === 'unknown') {
    return 'unknown'
  }
  const source = search.get('source')
  return source ? { source } : null
}

export function addressOf(filter: Filter, sender: Sender = null): string {
  const search = new URLSearchParams()
  if (filter !== ALL) {
    search.set('show', filter.name)
  }
  if (sender === 'unknown') {
    search.set('from', 'unknown')
  } else if (sender) {
    search.set('source', sender.source)
  }
  return search.size === 0 ? '/messages' : `/messages?${search}`
}

/** The query parameters for the API. */
export function queryOf(filter: Filter, sender: Sender): string {
  const query = new URLSearchParams(filter.query)
  if (sender === 'unknown') {
    query.set('unknownSource', 'true')
  } else if (sender) {
    query.set('source', sender.source)
  }
  return query.toString()
}
