import { type QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, render } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createMemoryRouter, RouterProvider } from 'react-router'
import { vi } from 'vitest'

import type { InboundMessage, PatientSummary, ProcessingAttempt } from '../api'
import { createQueryClient, POLL_INTERVAL_MS } from '../queryClient'
import { routes } from '../routes'

/** Answers a request, or fails it by throwing. The path includes the query. */
export type Answer = (path: string, method: string) => unknown

/**
 * Opens the real application at an address, with a stand-in for the API. An answer is sent as JSON,
 * unless it is a Response. Requests are recorded by path, with the method in front if it is not GET. The clock is fake, so that polling happens when a test asks for it.
 */
export function openApp(address: string, answer: Answer) {
  const requests: string[] = []
  const server = { answer }
  vi.useFakeTimers({ shouldAdvanceTime: true })
  vi.stubGlobal('fetch', async (path: string, { method = 'GET' }: RequestInit) => {
    requests.push(method === 'GET' ? path : `${method} ${path}`)
    const body = await server.answer(path, method)
    return body instanceof Response ? body : Response.json(body)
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
    ...changes,
  }
}

/** Everything that the query cache holds at the moment, as text. */
export function cached(queryClient: QueryClient): string {
  return JSON.stringify(queryClient.getQueryCache().getAll().map((query) => [query.queryKey, query.state.data]))
}
