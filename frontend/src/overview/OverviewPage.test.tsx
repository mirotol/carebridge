import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import { anOverview, aSource, counts, nextPoll, openApp, OPERATOR } from '../test/app'

async function row(name: string) {
  const link = await screen.findByRole('link', { name })
  return link.closest('tr')!
}

function linksIn(element: HTMLElement) {
  return within(element)
    .getAllByRole('link')
    .map((link) => [link.textContent, link.getAttribute('href')])
}

test('is where an operator starts', async () => {
  const { router } = openApp('/', () => anOverview(), { user: OPERATOR })

  expect(await screen.findByRole('heading', { name: 'Overview' })).toBeVisible()
  expect(router.state.location.pathname).toBe('/overview')
  expect(document.title).toBe('Overview · CareBridge')
})

describe('hospital systems', () => {
  test('that send as usual raise no alarm', async () => {
    openApp('/overview', () => anOverview())

    const hospital = await row('hospital-a')
    expect(hospital).toHaveTextContent('Sending')
    expect(hospital).toHaveTextContent('Limit: 4 hours')
    expect(hospital).toHaveTextContent('1 hour ago')
    expect(screen.queryByText('A system has gone silent.')).not.toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'From an unknown system' })).not.toBeInTheDocument()
  })

  test('that have gone silent stand out, also without a reload', async () => {
    const app = openApp('/overview', () => anOverview())
    await row('hospital-a')

    app.server.answer = () =>
      anOverview({
        asOf: '2026-12-23T16:12:00Z',
        sources: [aSource({ silent: true, lastDay: counts() }), aSource({ name: 'hospital-b' })],
      })
    await nextPoll()

    expect(await screen.findByText('A system has gone silent.')).toBeVisible()
    const silent = await row('hospital-a')
    expect(silent).toHaveTextContent('Silent')
    expect(silent).toHaveTextContent('5 hours 12 minutes ago')
    expect(silent).toHaveTextContent('No messages')
    expect(await row('hospital-b')).toHaveTextContent('Sending')
  })

  test('that nobody has heard from, or that have no limit, are not called silent', async () => {
    openApp('/overview', () =>
      anOverview({
        sources: [
          aSource({ name: 'new', lastReceivedAt: null, lastDay: counts() }),
          aSource({ name: 'unlimited', silenceLimitSeconds: null }),
        ],
      }),
    )

    expect(await row('new')).toHaveTextContent('Nothing received yetNone yetNo messages')
    expect(await row('unlimited')).toHaveTextContent('No limit for silence')
    expect(screen.queryByText('Sending')).not.toBeInTheDocument()
  })

  test('lead to their messages, problems first', async () => {
    openApp('/overview', () =>
      anOverview({
        sources: [aSource({ lastDay: { succeeded: 5, rejected: 2, failed: 1, repeated: 1, unfinished: 3 } })],
      }),
    )

    const hospital = await row('hospital-a')
    expect(linksIn(hospital)).toEqual([
      ['hospital-a', '/messages?source=hospital-a'],
      ['1 failed', '/messages?show=failed&source=hospital-a'],
      ['2 rejected', '/messages?show=rejected&source=hospital-a'],
      ['5 succeeded', '/messages?show=succeeded&source=hospital-a'],
      ['1 duplicate', '/messages?show=duplicate&source=hospital-a'],
    ])
    expect(hospital).toHaveTextContent('3 not finished')
  })
})

test('shows messages from an unknown system, which may be a silent one with a new name', async () => {
  openApp('/overview', () => anOverview({ unknownSource: counts({ rejected: 4 }) }))

  const strangers = await screen.findByRole('region', { name: 'From an unknown system' })
  expect(linksIn(strangers)).toEqual([['4 rejected', '/messages?show=rejected&from=unknown']])
})

describe('the FHIR server', () => {
  test('answers, most of the time', async () => {
    openApp('/overview', () => anOverview())

    const server = await screen.findByRole('region', { name: 'FHIR server' })
    expect(server).toHaveTextContent('Answers')
    expect(screen.queryByText('The FHIR server does not answer.')).not.toBeInTheDocument()
  })

  test('is down, which stops nobody from sending', async () => {
    openApp('/overview', () => anOverview({ fhirServer: { reachable: false, since: '2026-12-23T11:15:00Z' } }))

    expect(await screen.findByText('The FHIR server does not answer.')).toBeVisible()
    const server = screen.getByRole('region', { name: 'FHIR server' })
    expect(server).toHaveTextContent('still accepts messages')
    expect(server).toHaveTextContent('First noticed 23 Dec 2026')
  })

  test('is not judged before the first check', async () => {
    openApp('/overview', () => anOverview({ fhirServer: { reachable: null, since: null } }))

    expect(await screen.findByText('Not checked yet')).toBeVisible()
  })
})

describe('what is not finished', () => {
  test('is nothing, most of the time', async () => {
    openApp('/overview', () => anOverview())

    expect(await screen.findByText('CareBridge has finished every message.')).toBeVisible()
  })

  test('is counted by its reason, with the oldest', async () => {
    openApp('/overview', () =>
      anOverview({
        queue: { reading: 0, retrying: 1, waiting: 2, overdue: 0, oldestReceivedAt: '2026-12-23T11:15:00Z' },
      }),
    )

    const queue = await screen.findByRole('region', { name: 'Not finished' })
    expect(queue).toHaveTextContent('45 minutes ago')
    expect(linksIn(queue)).toEqual([
      ['1', '/messages?show=retry-pending'],
      ['2', '/messages?show=waiting'],
      ['0', '/messages?show=received'],
    ])
    expect(screen.queryByText('CareBridge is behind.')).not.toBeInTheDocument()
  })

  test.each([
    [1, 'One message could have been tried again'],
    [7, '7 messages could have been tried again'],
  ])('warns if CareBridge does not keep up with %d', async (overdue, words) => {
    openApp('/overview', () =>
      anOverview({
        queue: { reading: 0, retrying: 9, waiting: 0, overdue, oldestReceivedAt: '2026-12-23T11:15:00Z' },
      }),
    )

    expect(await screen.findByText('CareBridge is behind.')).toBeVisible()
    expect(screen.getByRole('region', { name: 'Not finished' })).toHaveTextContent(words)
  })
})

describe('without an answer', () => {
  test('says so, and recovers by itself', async () => {
    const app = openApp('/overview', () => new Response(null, { status: 500 }))
    expect(await screen.findByRole('alert')).toHaveTextContent('The overview could not be loaded')

    app.server.answer = () => anOverview()
    await nextPoll()
    expect(await row('hospital-a')).toBeVisible()
  })

  /** Otherwise an old "Sending" would look like a new one. */
  test('says that what is on the screen may be out of date', async () => {
    const app = openApp('/overview', () => anOverview())
    await row('hospital-a')

    app.server.answer = () => Promise.reject(new TypeError('Failed to fetch'))
    await nextPoll()
    expect(await screen.findByText('This may be out of date.')).toBeVisible()
    expect(await row('hospital-a')).toBeVisible()

    app.server.answer = () => anOverview()
    await nextPoll()
    await waitFor(() => expect(screen.queryByText('This may be out of date.')).not.toBeInTheDocument())
  })
})
