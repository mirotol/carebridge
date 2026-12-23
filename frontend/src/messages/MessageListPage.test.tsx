import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import type { InboundMessage, MessagePage } from '../api'
import { aMessage, nextPoll, openApp } from '../test/app'

const PAGE_SIZE = 3

const nothing = (): MessagePage => ({ messages: [], nextCursor: null })
const oneMessage = (): MessagePage => ({ messages: [aMessage()], nextCursor: null })

/** A hospital that keeps sending. Message 1 is the oldest. */
function feed(count: number) {
  const messages: InboundMessage[] = []
  function arrive() {
    const number = messages.length + 1
    messages.push(
      aMessage({
        id: `id-${number}`,
        controlId: `MSG${number}`,
        receivedAt: new Date(Date.UTC(2026, 11, 19, 8, number)).toISOString(),
      }),
    )
  }
  for (let i = 0; i < count; i++) {
    arrive()
  }
  /** Pages like the real API: a cursor is a place between two messages, not a page number. */
  function page(path: string): MessagePage {
    const cursor = new URL(path, 'http://localhost').searchParams.get('cursor')
    const end = cursor === null ? messages.length : Number(cursor)
    const start = Math.max(0, end - PAGE_SIZE)
    return { messages: messages.slice(start, end).toReversed(), nextCursor: start > 0 ? String(start) : null }
  }
  return { arrive, page }
}

function shownControlIds() {
  return within(screen.getByRole('table'))
    .getAllByRole('link')
    .map((link) => link.textContent)
}

async function findRow(controlId: string) {
  const link = await screen.findByRole('link', { name: controlId })
  return link.closest('tr')!
}

test('says what kind of message each one is', async () => {
  const types = [
    'ADMISSION',
    'PATIENT_UPDATE',
    'DISCHARGE',
    'DISCHARGE_CANCELLED',
    'ADMISSION_CANCELLED',
    'PATIENT_MERGE',
    'LAB_RESULTS',
    null,
  ] as const
  const messages = types.map((type) => aMessage({ id: `${type}`, controlId: `${type}`, type }))
  openApp('/messages', () => ({ messages, nextCursor: null }))

  expect(await findRow('ADMISSION')).toHaveTextContent('Admission')
  expect(await findRow('PATIENT_UPDATE')).toHaveTextContent('Patient update')
  expect(await findRow('DISCHARGE')).toHaveTextContent('Discharge')
  expect(await findRow('DISCHARGE_CANCELLED')).toHaveTextContent('Discharge cancelled')
  expect(await findRow('ADMISSION_CANCELLED')).toHaveTextContent('Admission cancelled')
  expect(await findRow('PATIENT_MERGE')).toHaveTextContent('Patient merge')
  expect(await findRow('LAB_RESULTS')).toHaveTextContent('Lab results')
  expect(await findRow('null')).toHaveTextContent('Unknown type')
})

describe('states', () => {
  test('says that it is loading, and then that nothing has arrived', async () => {
    const answer = Promise.withResolvers<MessagePage>()
    openApp('/messages', () => answer.promise)

    expect(await screen.findByText('Loading messages…')).toBeVisible()

    answer.resolve(nothing())
    expect(await screen.findByText(/No messages have arrived yet/)).toBeVisible()
  })

  test('says that a filter matches nothing', async () => {
    openApp('/messages?show=failed', nothing)

    expect(await screen.findByText('No message matches this filter.')).toBeVisible()
  })

  test('reports an error, and recovers by itself', async () => {
    const app = openApp('/messages', () => new Response(null, { status: 500 }))
    expect(await screen.findByRole('alert')).toHaveTextContent('The messages could not be loaded')

    app.server.answer = oneMessage
    await nextPoll()

    expect(await findRow('MSG00001')).toBeVisible()
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
  })

  test('keeps the last messages when polling fails, and says that they may be out of date', async () => {
    const app = openApp('/messages', oneMessage)
    await findRow('MSG00001')

    app.server.answer = () => Promise.reject(new TypeError('Failed to fetch'))
    await nextPoll()
    expect(await screen.findByText('This may be out of date.')).toBeVisible()
    expect(await findRow('MSG00001')).toBeVisible()

    app.server.answer = oneMessage
    await nextPoll()
    await waitFor(() => expect(screen.queryByText('This may be out of date.')).not.toBeInTheDocument())
  })
})

describe('rows', () => {
  test('tells a success with warnings from a plain one, in words', async () => {
    const warning = { severity: 'WARNING', code: 'UNKNOWN_CODE', location: 'PID-8', description: 'Unknown sex' } as const
    openApp('/messages', () => ({
      messages: [aMessage({ id: 'a', controlId: 'PLAIN' }), aMessage({ id: 'b', controlId: 'WARNED', issues: [warning] })],
      nextCursor: null,
    }))

    const warned = await findRow('WARNED')
    expect(warned).toHaveTextContent('Succeeded1 warning')
    expect(warned).toHaveTextContent('Warning: PID-8 Unknown sex')
    expect(await findRow('PLAIN')).not.toHaveTextContent(/warning/i)
  })

  test('shows an error before a warning, although the API lists the warning first', async () => {
    openApp('/messages', () => ({
      messages: [
        aMessage({
          status: 'REJECTED',
          issues: [
            { severity: 'WARNING', code: 'UNKNOWN_CODE', location: 'PID-8', description: 'Unknown sex' },
            { severity: 'ERROR', code: 'MISSING_VALUE', location: 'PV1-19', description: 'No visit number' },
          ],
        }),
      ],
      nextCursor: null,
    }))

    expect(await findRow('MSG00001')).toHaveTextContent('PV1-19 No visit number (+1 more)')
  })

  test('shows a message without a known source or control ID', async () => {
    openApp('/messages', () => ({
      messages: [aMessage({ status: 'REJECTED', source: null, controlId: null })],
      nextCursor: null,
    }))

    expect(await findRow('No control ID')).toHaveTextContent('Unknown source')
  })
})

describe('filters', () => {
  test.each([
    ['', '/api/messages?'],
    ['?show=needs-attention', '/api/messages?status=FAILED%2CREJECTED'],
    ['?show=with-warnings', '/api/messages?withWarnings=true'],
    ['?show=retry-pending', '/api/messages?status=RETRY_PENDING'],
    ['?show=nonsense', '/api/messages?'],
    ['?source=hospital-a', '/api/messages?source=hospital-a'],
    ['?show=failed&source=a%26b', '/api/messages?status=FAILED&source=a%26b'],
    ['?show=rejected&from=unknown', '/api/messages?status=REJECTED&unknownSource=true'],
    ['?source=', '/api/messages?'],
  ])('the address %s asks for %s', async (search, request) => {
    const { requests } = openApp(`/messages${search}`, nothing)

    await waitFor(() => expect(requests).toEqual([request]))
  })

  test('are kept in the address, so that the back button works', async () => {
    const { user, router } = openApp('/messages', nothing)

    await user.click(await screen.findByRole('link', { name: 'Needs attention' }))
    expect(router.state.location.search).toBe('?show=needs-attention')
    expect(screen.getByRole('link', { name: 'Needs attention' })).toHaveAttribute('aria-current')

    await user.selectOptions(screen.getByLabelText('Only status'), 'Waiting')
    expect(router.state.location.search).toBe('?show=waiting')
    expect(screen.getByRole('link', { name: 'Needs attention' })).not.toHaveAttribute('aria-current')

    await router.navigate(-1)
    await waitFor(() => expect(screen.getByRole('link', { name: 'Needs attention' })).toHaveAttribute('aria-current'))
    expect(screen.getByLabelText('Only status')).toHaveDisplayValue('Choose…')
  })
})

describe('the messages of one system', () => {
  test('stay chosen with another filter, until all systems are asked for', async () => {
    const { user, router } = openApp('/messages?source=hospital-a&show=failed', nothing)
    expect(await screen.findByText(/Only from hospital-a/)).toBeVisible()

    await user.click(screen.getByRole('link', { name: 'With warnings' }))
    expect(router.state.location.search).toBe('?show=with-warnings&source=hospital-a')
    await user.selectOptions(screen.getByLabelText('Only status'), 'Waiting')
    expect(router.state.location.search).toBe('?show=waiting&source=hospital-a')

    await user.click(screen.getByRole('link', { name: 'Show all systems' }))
    expect(router.state.location.search).toBe('?show=waiting')
    expect(screen.queryByText(/Only from/)).not.toBeInTheDocument()
  })

  test('can be none, without looking as if nothing had ever arrived', async () => {
    openApp('/messages?source=hospital-a', nothing)

    expect(await screen.findByText('No message matches this filter.')).toBeVisible()
  })

  test('say so if they are from strangers', async () => {
    openApp('/messages?from=unknown', nothing)

    expect(await screen.findByText(/Only from unknown systems/)).toBeVisible()
  })
})

describe('older messages', () => {
  test('are added below, until there are no more', async () => {
    const { user } = openApp('/messages', feed(5).page)
    await findRow('MSG5')
    expect(shownControlIds()).toEqual(['MSG5', 'MSG4', 'MSG3'])

    await user.click(screen.getByRole('button', { name: 'Load older messages' }))

    await findRow('MSG1')
    expect(shownControlIds()).toEqual(['MSG5', 'MSG4', 'MSG3', 'MSG2', 'MSG1'])
    expect(screen.queryByRole('button', { name: 'Load older messages' })).not.toBeInTheDocument()
  })

  test('stay on the screen while new ones arrive, and none is repeated', async () => {
    const hospital = feed(9)
    const { user } = openApp('/messages', hospital.page)
    await findRow('MSG9')
    await user.click(screen.getByRole('button', { name: 'Load older messages' }))
    const lastRead = await findRow('MSG4')

    hospital.arrive()
    hospital.arrive()
    await nextPoll()

    await findRow('MSG11')
    // MSG4 and MSG5 were pushed off the second page, so a third one was added.
    await waitFor(() => expect(shownControlIds()).toEqual([11, 10, 9, 8, 7, 6, 5, 4, 3].map((n) => `MSG${n}`)))
    expect(await findRow('MSG4')).toBeVisible()
    expect(lastRead.textContent).toContain('MSG4')
  })

  test('do not add a page for every new message', async () => {
    const hospital = feed(30)
    const { user } = openApp('/messages', hospital.page)
    await findRow('MSG30')
    await user.click(screen.getByRole('button', { name: 'Load older messages' }))
    await findRow('MSG25')

    for (let i = 0; i < 4; i++) {
      hospital.arrive()
      await nextPoll()
    }

    await waitFor(() => expect(shownControlIds()).toHaveLength(4 * PAGE_SIZE))
    expect(shownControlIds()).toContain('MSG25')
  })

  test('that cannot be loaded leave the list as it was', async () => {
    const hospital = feed(5)
    const { user } = openApp('/messages', (path) =>
      path.includes('cursor') ? new Response(null, { status: 500 }) : hospital.page(path),
    )
    await findRow('MSG5')

    await user.click(screen.getByRole('button', { name: 'Load older messages' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('Older messages could not be loaded.')
    expect(shownControlIds()).toEqual(['MSG5', 'MSG4', 'MSG3'])
  })
})
