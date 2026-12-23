import { type QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { vi } from 'vitest'

import type {
  CurrentUser,
  InboundMessage,
  MessageCounts,
  Overview,
  PatientSummary,
  ProcessingAttempt,
  SourceState,
} from '../api'
import { createQueryClient, POLL_INTERVAL_MS } from '../queryClient'
import { routes } from '../routes'

/** Answers a request, or fails it by throwing. The path includes the query. */
export type Answer = (path: string, method: string) => unknown

export const SUPERVISOR: CurrentUser = { userName: 'sam', role: 'SUPERVISOR', idleTimeoutSeconds: 900 }
export const OPERATOR: CurrentUser = { userName: 'olivia', role: 'OPERATOR', idleTimeoutSeconds: 900 }

function dropToken() {
  document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT'
}

/** A request to the session endpoints, as the stand-in for the server saw it. */
export interface SessionRequest {
  path: string
  method: string
  csrfHeader: string | null
  body: string | null
}

interface Options {
  /** Who is logged in when the page opens. Null for nobody. */
  user?: CurrentUser | null
}

/**
 * Opens the real application at an address, with a stand-in for the API. An answer is sent as JSON,
 * unless it is a Response. Requests are recorded by path, with the method in front if it is not GET. The clock is fake, so that polling happens when a test asks for it.
 *
 * The stand-in also plays the session: /api/session answers with the user or 401, and like CareBridge it sets a new
 * CSRF token in a cookie whenever there is none. Logging out ends the session. A login is answered by
 * server.login, which refuses by default. These requests are recorded apart, in sessionRequests.
 */
export function openApp(address: string, answer: Answer, { user = SUPERVISOR }: Options = {}) {
  const requests: string[] = []
  const sessionRequests: SessionRequest[] = []
  /** Every request that changes something, with its CSRF header. */
  const writes: SessionRequest[] = []
  let tokens = 0
  const server = {
    answer,
    user,
    login: (_body: URLSearchParams): CurrentUser | null => null,
  }
  const giveToken = () => {
    if (!document.cookie.includes('XSRF-TOKEN=')) {
      tokens += 1
      document.cookie = `XSRF-TOKEN=token-${tokens}`
    }
  }
  vi.useFakeTimers({ shouldAdvanceTime: true })
  vi.stubGlobal('fetch', async (path: string, { method = 'GET', headers, body }: RequestInit = {}) => {
    const csrfHeader = new Headers(headers).get('X-XSRF-TOKEN')
    if (path === '/api/session' || path === '/api/login' || path === '/api/logout') {
      sessionRequests.push({ path, method, csrfHeader, body: body ? String(body) : null })
      giveToken()
      if (path === '/api/session') {
        return server.user ? Response.json(server.user) : new Response(null, { status: 401 })
      }
      if (path === '/api/logout') {
        server.user = null
        dropToken()
        return new Response(null, { status: 204 })
      }
      server.user = server.login(new URLSearchParams(String(body)))
      // Like Spring Security, which throws the old token away at a login.
      dropToken()
      return server.user ? new Response(null, { status: 204 }) : new Response(null, { status: 401 })
    }
    requests.push(method === 'GET' ? path : `${method} ${path}`)
    if (method !== 'GET') {
      writes.push({ path, method, csrfHeader, body: body ? String(body) : null })
    }
    const result = await server.answer(path, method)
    return result instanceof Response ? result : Response.json(result)
  })
  const queryClient = createQueryClient()
  const router = createMemoryRouter(routes, { initialEntries: [address] })
  const view = render(
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return {
    requests,
    sessionRequests,
    writes,
    server,
    queryClient,
    router,
    view,
    user: userEvent.setup({ advanceTimers: vi.advanceTimersByTime }),
  }
}

export async function nextPoll() {
  await act(() => vi.advanceTimersByTimeAsync(POLL_INTERVAL_MS + 100))
}

export function aMessage(changes: Partial<InboundMessage> = {}): InboundMessage {
  return {
    id: '3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f',
    status: 'SUCCEEDED',
    receivedAt: '2026-12-19T08:30:00.123456Z',
    type: 'ADMISSION',
    source: 'hospital-a',
    controlId: 'MSG00001',
    duplicateOf: null,
    issues: [],
    sentBy: null,
    ...changes,
  }
}

export function anAttempt(changes: Partial<ProcessingAttempt> = {}): ProcessingAttempt {
  return {
    number: 1,
    startedAt: '2026-12-19T08:30:00.2Z',
    finishedAt: '2026-12-19T08:30:01Z',
    outcome: 'SUCCEEDED',
    reason: null,
    birthDateApprovedBy: null,
    ...changes,
  }
}

export function aPatient(changes: Partial<PatientSummary> = {}): PatientSummary {
  return {
    resourceId: '1000',
    name: 'Ada M Example',
    birthDate: '1970-05-17',
    gender: 'female',
    medicalRecordNumbers: [{ system: 'https://hospital-a.example/mrn', value: '12345' }],
    retiredRecordNumbers: [],
    replaced: false,
    replacedBy: [],
    ...changes,
  }
}

export function counts(changes: Partial<MessageCounts> = {}): MessageCounts {
  return { succeeded: 0, rejected: 0, failed: 0, repeated: 0, unfinished: 0, ...changes }
}

export function aSource(changes: Partial<SourceState> = {}): SourceState {
  return {
    name: 'hospital-a',
    lastReceivedAt: '2026-12-23T11:00:00Z',
    silenceLimitSeconds: 14_400,
    silent: false,
    lastDay: counts({ succeeded: 12 }),
    ...changes,
  }
}

/** Everything works. */
export function anOverview(changes: Partial<Overview> = {}): Overview {
  return {
    asOf: '2026-12-23T12:00:00Z',
    sources: [aSource()],
    unknownSource: counts(),
    queue: { reading: 0, retrying: 0, waiting: 0, overdue: 0, oldestReceivedAt: null },
    fhirServer: { reachable: true, since: '2026-12-23T08:00:00Z' },
    ...changes,
  }
}

/** Everything that the query cache holds at the moment, as text. */
export function cached(queryClient: QueryClient): string {
  return JSON.stringify(queryClient.getQueryCache().getAll().map((query) => [query.queryKey, query.state.data]))
}
