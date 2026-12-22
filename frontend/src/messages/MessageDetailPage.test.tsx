import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import type { InboundMessage } from '../api'
import { aMessage, anAttempt, type Answer, cached, nextPoll, openApp } from '../test/app'

const ID = aMessage().id
const EARLIER = '9a1f4c7e-0d52-4f0b-8c55-6b1f2f3f4a5b'

function serve(message: InboundMessage, attempts = [anAttempt()], original: string | Response = ''): Answer {
  return (path) => {
    if (path.endsWith('/payload')) {
      return original instanceof Response ? original : new Response(original)
    }
    return path.endsWith('/attempts') ? attempts : message
  }
}

describe('states', () => {
  test('says that it is loading', async () => {
    openApp(`/messages/${ID}`, () => new Promise(() => {}))

    expect(await screen.findByText('Loading the message…')).toBeVisible()
  })

  // The API answers 400 if the ID is not a UUID.
  test.each([404, 400])('says that there is no such message when the API answers %i, and stops asking', async (status) => {
    const { requests } = openApp(`/messages/${ID}`, () => new Response(null, { status }))

    expect(await screen.findByRole('heading', { name: 'Message not found' })).toBeVisible()
    await nextPoll()
    expect(requests).toHaveLength(1)
  })

  test('reports an error, and recovers by itself', async () => {
    const app = openApp(`/messages/${ID}`, () => new Response(null, { status: 500 }))
    expect(await screen.findByRole('alert')).toHaveTextContent('The message could not be loaded')

    app.server.answer = serve(aMessage())
    await nextPoll()

    expect(await screen.findByRole('heading', { name: 'Message MSG00001' })).toBeVisible()
  })

  test('keeps the last data when polling fails, and says that it may be out of date', async () => {
    const app = openApp(`/messages/${ID}`, serve(aMessage({ status: 'RETRY_PENDING' })))
    await screen.findByText('Retrying')

    app.server.answer = () => Promise.reject(new TypeError('Failed to fetch'))
    await nextPoll()

    expect(await screen.findByText('This may be out of date.')).toBeVisible()
    expect(screen.getByText('Retrying')).toBeVisible()
  })
})

test.each([
  ['ADMISSION', 'Admission'],
  ['PATIENT_UPDATE', 'Patient update'],
  ['DISCHARGE', 'Discharge'],
  ['DISCHARGE_CANCELLED', 'Discharge cancelled'],
  ['ADMISSION_CANCELLED', 'Admission cancelled'],
  ['PATIENT_MERGE', 'Patient merge'],
  ['LAB_RESULTS', 'Lab results'],
  [null, 'Unknown'],
] as const)('shows the type %s as %s', async (type, shown) => {
  openApp(`/messages/${ID}`, serve(aMessage({ type })))

  expect((await screen.findByText('Type')).nextElementSibling).toHaveTextContent(shown)
})

describe('polling', () => {
  test.each(['RECEIVED', 'WAITING', 'RETRY_PENDING'] as const)('follows a %s message until it is finished', async (status) => {
    const app = openApp(`/messages/${ID}`, serve(aMessage({ status })))
    await screen.findByRole('heading', { name: 'Message MSG00001' })

    app.server.answer = serve(aMessage())
    await nextPoll()
    expect(await within(screen.getByRole('region', { name: 'Status' })).findByText('Succeeded')).toBeVisible()

    const requestsUntilFinished = app.requests.length
    await nextPoll()
    expect(app.requests).toHaveLength(requestsUntilFinished)
  })
})

describe('a repeated control ID', () => {
  test('with the same content is explained as a duplicate', async () => {
    openApp(`/messages/${ID}`, serve(aMessage({ status: 'DUPLICATE', duplicateOf: EARLIER })))

    expect(await screen.findByText(/exactly the same content/)).toBeVisible()
    expect(screen.queryByText(/other content/)).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Open the earlier message' })).toHaveAttribute('href', `/messages/${EARLIER}`)
  })

  test('with other content is explained as a conflict', async () => {
    openApp(`/messages/${ID}`, serve(aMessage({ status: 'REJECTED', duplicateOf: EARLIER })))

    expect(await screen.findByText(/already used this control ID for a message with other content/)).toBeVisible()
    expect(screen.queryByText(/same content/)).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'Open the message that used the control ID first' })).toHaveAttribute(
      'href',
      `/messages/${EARLIER}`,
    )
  })
})

describe('problems', () => {
  test('are grouped by field, errors first', async () => {
    openApp(
      `/messages/${ID}`,
      serve(
        aMessage({
          status: 'FAILED',
          issues: [
            { severity: 'WARNING', code: 'UNKNOWN_CODE', location: 'PID-8', description: 'Unknown sex' },
            { severity: 'ERROR', code: 'MISSING_VALUE', location: 'PID-3', description: 'No record number' },
            { severity: 'ERROR', code: 'UNKNOWN_AUTHORITY', location: 'PID-3', description: 'Unknown authority' },
            { severity: 'ERROR', code: 'NOT_WRITTEN', location: null, description: 'Not written' },
          ],
        }),
      ),
    )

    await screen.findByText('No record number')
    expect(screen.getAllByRole('term').slice(-3).map((term) => term.textContent)).toEqual(['PID-3', 'Not in the message', 'PID-8'])
    expect(screen.getAllByText('PID-3')).toHaveLength(1)
    expect(screen.getByText('Unknown sex')).toHaveTextContent('Warning Unknown sex')
  })
})

describe('attempts', () => {
  test('are shown newest first, with reasons and interruptions', async () => {
    openApp(
      `/messages/${ID}`,
      serve(aMessage({ status: 'RETRY_PENDING' }), [
        anAttempt({ number: 1, outcome: null, finishedAt: null }),
        anAttempt({ number: 2, outcome: 'TEMPORARY_FAILURE', reason: 'HTTP 503 from the FHIR server' }),
        anAttempt({ number: 3, outcome: null, finishedAt: null }),
      ]),
    )

    await screen.findByRole('heading', { name: 'Attempts' })
    const [third, second, first] = screen.getAllByRole('listitem')
    expect(third).toHaveTextContent('No result yet')
    expect(second).toHaveTextContent('Temporary failure')
    expect(second).toHaveTextContent('HTTP 503 from the FHIR server')
    expect(first).toHaveTextContent('Cut off before it finished')
  })
})

describe('the original message', () => {
  const ORIGINAL = 'MSH|^~\\&|ADT1|HOSP_A\rPID|1||12345||<b>Example</b>^Ada\r'

  test('is loaded only on request, and shown as plain text with one segment per line', async () => {
    const { user, requests } = openApp(`/messages/${ID}`, serve(aMessage(), undefined, ORIGINAL))
    const show = await screen.findByRole('button', { name: 'Show original' })
    await nextPoll()
    expect(requests.filter((path) => path.endsWith('/payload'))).toHaveLength(0)

    await user.click(show)

    const segments = within(await screen.findByRole('list', { name: 'Segments' })).getAllByRole('listitem')
    expect(segments.map((segment) => segment.textContent)).toEqual([
      'MSH|^~\\&|ADT1|HOSP_A',
      'PID|1||12345||<b>Example</b>^Ada',
    ])
    expect(requests.filter((path) => path.endsWith('/payload'))).toHaveLength(1)
  })

  test('is forgotten when it is hidden, and when the operator leaves the page', async () => {
    const { user, queryClient, router } = openApp(`/messages/${ID}`, serve(aMessage(), undefined, ORIGINAL))

    await user.click(await screen.findByRole('button', { name: 'Show original' }))
    await screen.findByRole('list', { name: 'Segments' })
    expect(cached(queryClient)).toContain('PID|1')
    await user.click(screen.getByRole('button', { name: 'Hide original' }))
    expect(screen.queryByRole('list', { name: 'Segments' })).not.toBeInTheDocument()
    await waitFor(() => expect(cached(queryClient)).not.toContain('PID|1'))

    await user.click(screen.getByRole('button', { name: 'Show original' }))
    await screen.findByRole('list', { name: 'Segments' })
    await router.navigate(`/messages/${EARLIER}`)
    await screen.findByRole('button', { name: 'Show original' })
    await waitFor(() => expect(cached(queryClient)).not.toContain('PID|1'))
  })

  test('can be asked for again after an error', async () => {
    const app = openApp(`/messages/${ID}`, serve(aMessage(), undefined, new Response(null, { status: 500 })))
    await app.user.click(await screen.findByRole('button', { name: 'Show original' }))
    expect(await screen.findByRole('alert')).toHaveTextContent('could not be loaded')

    app.server.answer = serve(aMessage(), undefined, ORIGINAL)
    await app.user.click(screen.getByRole('button', { name: 'Try again' }))

    expect(await screen.findByRole('list', { name: 'Segments' })).toBeVisible()
  })
})

test('an unknown address leads back to the messages', async () => {
  openApp('/nothing', () => ({ messages: [], nextCursor: null }))

  expect(await screen.findByRole('heading', { name: 'Page not found' })).toBeVisible()
  expect(screen.getByRole('link', { name: 'Go to all messages' })).toHaveAttribute('href', '/messages')
})
