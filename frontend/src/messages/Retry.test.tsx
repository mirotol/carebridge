import { act, fireEvent, screen, within } from '@testing-library/react'
import { expect, test, vi } from 'vitest'

import type { InboundMessage, ProcessingAttempt } from '../api'
import { aMessage, anAttempt, type Answer, nextPoll, openApp } from '../test/app'

const FAILED = aMessage({ status: 'FAILED' })
const ADDRESS = `/messages/${FAILED.id}`
const POST = `POST /api/messages/${FAILED.id}/retry`
const FIRST = anAttempt({ number: 1, outcome: 'TEMPORARY_FAILURE', reason: 'HTTP 503 from the FHIR server' })

/** Stands in for CareBridge with one message. */
function serve(message: InboundMessage, attempts: ProcessingAttempt[], retry: () => unknown = () => null): Answer {
  return (path, method) => {
    if (method === 'POST') {
      return retry()
    }
    return path.endsWith('/attempts') ? attempts : message
  }
}

function open(retry?: () => unknown) {
  return openApp(ADDRESS, serve(FAILED, [FIRST], retry))
}

const button = () => screen.findByRole('button', { name: 'Try again now' })
const region = () => within(screen.getByRole('region', { name: 'Retry' }))
const result = () => region().getByRole('status')

test.each(['RECEIVED', 'WAITING', 'SUCCEEDED', 'REJECTED', 'RETRY_PENDING', 'DUPLICATE'] as const)(
  'is not offered for a %s message',
  async (status) => {
    openApp(ADDRESS, serve(aMessage({ status }), [FIRST]))

    await screen.findByRole('heading', { name: 'Message MSG00001' })
    expect(screen.queryByRole('heading', { name: 'Retry' })).not.toBeInTheDocument()
  },
)

test('that works shows the new status and attempt, and keeps the focus nearby', async () => {
  const app = open(() => {
    app.server.answer = serve(aMessage(), [FIRST, anAttempt({ number: 2 })])
    return aMessage()
  })

  await app.user.click(await button())

  expect(await screen.findByText(/The retry worked/)).toBeVisible()
  expect(result()).toHaveTextContent('The retry worked')
  expect(within(screen.getByRole('region', { name: 'Status' })).getByText('Succeeded')).toBeVisible()
  expect(await screen.findAllByRole('listitem')).toHaveLength(2)
  expect(screen.queryByRole('button', { name: 'Try again now' })).not.toBeInTheDocument()
  expect(screen.getByRole('region', { name: 'Retry' })).toHaveFocus()
})

test('that fails again says so and can be repeated', async () => {
  const app = open(() => {
    app.server.answer = serve(FAILED, [FIRST, anAttempt({ number: 2, outcome: 'PERMANENT_FAILURE', reason: 'HTTP 422' })])
    return FAILED
  })

  await app.user.click(await button())

  expect(await screen.findByText(/The retry failed as well/)).toBeVisible()
  expect(await screen.findByText('HTTP 422')).toBeVisible()
  expect(await button()).toHaveFocus()
})

test('that leaves the message unfinished starts polling again', async () => {
  const pending = aMessage({ status: 'RETRY_PENDING' })
  const app = open(() => {
    app.server.answer = serve(pending, [FIRST, anAttempt({ number: 2, outcome: 'TEMPORARY_FAILURE' })])
    return pending
  })
  await app.user.click(await button())
  expect(await screen.findByText(/goes on trying by itself, and this page follows it/)).toBeVisible()

  app.server.answer = serve(aMessage(), [FIRST, anAttempt({ number: 2 }), anAttempt({ number: 3 })])
  await nextPoll()

  expect(result()).toHaveTextContent('The retry worked')
})

test('that is refused shows the reason', async () => {
  const detail =
    'A newer message for the same patient has been used already, or is being processed now. It is another admission, or it has results for the same order'
  const app = open(() => Response.json({ status: 409, detail }, { status: 409 }))

  await app.user.click(await button())

  expect(await screen.findByText('CareBridge refused to try again.')).toBeVisible()
  expect(result()).toHaveTextContent(`${detail}.`)
  expect(await button()).toBeVisible()
})

test('announces its progress, and a double click sends only one request', async () => {
  const answer = Promise.withResolvers<InboundMessage>()
  const app = open(() => answer.promise)
  const retry = await button()
  expect(result()).toBeEmptyDOMElement()

  // Both in the same moment, before anything can be drawn again.
  act(() => {
    retry.click()
    retry.click()
  })

  expect(await screen.findByRole('button', { name: 'Trying again…' })).toHaveAttribute('aria-disabled', 'true')
  expect(result()).toHaveTextContent('Trying again')
  fireEvent.click(retry)
  expect(app.requests.filter((request) => request === POST)).toHaveLength(1)

  await act(async () => answer.resolve(FAILED))
  expect(await button()).toBeVisible()
})

test('waits longer for the answer than other requests do', async () => {
  const timeout = vi.spyOn(AbortSignal, 'timeout')
  const app = open(() => FAILED)
  const retry = await button()
  timeout.mockClear()

  await app.user.click(retry)
  await screen.findByText(/The retry failed as well/)

  expect(timeout.mock.calls[0]?.[0]).toBeGreaterThan(20_000)
  timeout.mockRestore()
})

test.each([
  ['the connection breaks', () => Promise.reject(new TypeError('Failed to fetch'))],
  ['it takes too long', () => Promise.reject(new DOMException('', 'TimeoutError'))],
  ['CareBridge fails', () => new Response(null, { status: 500 })],
])('whose answer is lost because %s is never sent twice, and the page finds out what happened', async (_, lose) => {
  const app = open(() => {
    // CareBridge is away for a moment, so the message cannot be loaded either.
    app.server.answer = () => Promise.reject(new TypeError('Failed to fetch'))
    return lose()
  })

  await app.user.click(await button())
  expect(await screen.findByText('No answer came back.')).toBeVisible()
  expect(result()).toHaveTextContent('its outcome is not known yet')

  const pending = aMessage({ status: 'RETRY_PENDING' })
  app.server.answer = serve(pending, [FIRST, anAttempt({ number: 2, outcome: null, finishedAt: null })])
  await nextPoll()
  expect(result()).toHaveTextContent('The attempt has started but has no result yet')

  app.server.answer = serve(aMessage(), [FIRST, anAttempt({ number: 2 })])
  await nextPoll()
  expect(result()).toHaveTextContent('The retry worked')

  const requests = app.requests.length
  await nextPoll()
  expect(app.requests).toHaveLength(requests)
  expect(app.requests.filter((request) => request === POST)).toHaveLength(1)
})

test('that never arrived says so and keeps checking', async () => {
  const app = open(() => Promise.reject(new TypeError('Failed to fetch')))

  await app.user.click(await button())
  expect(await screen.findByText(/has not recorded a new attempt so far/)).toBeVisible()
  expect(await button()).toBeVisible()

  app.server.answer = serve(FAILED, [FIRST, anAttempt({ number: 2, outcome: 'TEMPORARY_FAILURE' })])
  await nextPoll()
  expect(result()).toHaveTextContent('The retry failed as well')
})
