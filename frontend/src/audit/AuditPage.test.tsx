import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import type { AuditEntry, AuditPage } from '../api'
import { aMessage, anAttempt, cached, nextPoll, OPERATOR, openApp } from '../test/app'

const MESSAGE_ID = '3f0c1a52-7c1e-4b7a-9f0e-2d6b8a1c4e5f'

function anEntry(changes: Partial<AuditEntry> = {}): AuditEntry {
  return {
    id: 1,
    occurredAt: '2026-12-21T08:30:00.123456Z',
    event: 'LOGIN',
    actorType: 'USER',
    actorName: 'sam',
    messageId: null,
    patientId: null,
    subject: null,
    detail: null,
    found: null,
    foundMore: null,
    ...changes,
  }
}

const onePage = (...entries: AuditEntry[]) => (): AuditPage => ({ entries, nextCursor: null })

function rows() {
  return within(screen.getByRole('table')).getAllByRole('row').slice(1)
}

async function findRow(text: string) {
  const cell = await screen.findByRole('cell', { name: text })
  return cell.closest('tr')!
}

describe('entries', () => {
  test('say what happened, who did it and what it concerns, newest first as the server sends them', async () => {
    openApp(
      '/audit',
      onePage(
        anEntry({ id: 5, event: 'ORIGINAL_MESSAGE_VIEWED', messageId: MESSAGE_ID }),
        anEntry({ id: 4, event: 'LAB_REPORTS_VIEWED', patientId: '1000' }),
        anEntry({ id: 3, event: 'PATIENTS_SEARCHED', detail: 'family name', found: 50, foundMore: true }),
        anEntry({ id: 2, event: 'MESSAGE_PATIENTS_FOUND', messageId: MESSAGE_ID, found: 1, foundMore: false }),
        anEntry({ id: 1, event: 'LOGIN_FAILED', actorType: 'UNKNOWN', actorName: null }),
      ),
    )

    expect(await findRow('Viewed an original message')).toHaveTextContent('sam')
    expect(rows().map((row) => within(row).getAllByRole('cell')[1]!.textContent)).toEqual([
      'Viewed an original message',
      'Viewed lab results',
      'Searched for patients',
      'Looked up the patient of a message',
      'Login refused',
    ])
    expect(within(rows()[0]!).getByRole('link', { name: 'Message 3f0c1a52' })).toHaveAttribute(
      'href',
      `/messages/${MESSAGE_ID}`,
    )
    expect(within(rows()[1]!).getByRole('link', { name: 'Patient 1000' })).toHaveAttribute('href', '/patients/1000')
    expect(rows()[2]).toHaveTextContent('By family name. Showed 50 patients of more')
    expect(rows()[3]).toHaveTextContent('Found 1 patient')
    expect(rows()[4]).toHaveTextContent('UnknownNo user has the name that was typed')
  })

  test('tell a sending system and a person at the server from a user', async () => {
    openApp(
      '/audit',
      onePage(
        anEntry({ id: 3, event: 'MESSAGE_REFUSED', actorType: 'SENDER', actorName: 'lab-engine', detail: 'a source that the token may not send for' }),
        anEntry({ id: 2, event: 'MESSAGE_REFUSED', actorType: 'UNKNOWN', actorName: null, detail: 'no sender token' }),
        anEntry({ id: 1, event: 'USER_CREATED', actorType: 'COMMAND_LINE', actorName: 'root', subject: 'ada', detail: 'role OPERATOR' }),
      ),
    )

    await screen.findByRole('table')
    expect(rows()[0]).toHaveTextContent('Sender token lab-engine')
    expect(rows()[0]).toHaveTextContent('Came with a source that the token may not send for')
    expect(rows()[1]).toHaveTextContent('UnknownCame with no sender token')
    expect(rows()[2]).toHaveTextContent("root on the server's command line")
    expect(rows()[2]).toHaveTextContent('adarole OPERATOR')
  })

  test('are loaded only when the supervisor asks, because each reading is recorded', async () => {
    const app = openApp('/audit', onePage(anEntry()))
    await screen.findByRole('table')

    await nextPoll()
    await nextPoll()
    expect(app.requests).toEqual(['/api/audit?'])

    await app.user.click(screen.getByRole('button', { name: 'Show the newest' }))
    await waitFor(() => expect(app.requests).toEqual(['/api/audit?', '/api/audit?']))
  })

  test('are loaded page by page with the cursor of the page before', async () => {
    const app = openApp('/audit', (path) =>
      path.includes('cursor=7')
        ? { entries: [anEntry({ id: 6, event: 'LOGOUT' })], nextCursor: null }
        : { entries: [anEntry({ id: 7 })], nextCursor: '7' },
    )
    await findRow('Logged in')

    await app.user.click(screen.getByRole('button', { name: 'Load older entries' }))

    expect(await findRow('Logged out')).toBeVisible()
    expect(app.requests).toEqual(['/api/audit?', '/api/audit?cursor=7'])
    expect(screen.queryByRole('button', { name: 'Load older entries' })).not.toBeInTheDocument()
  })

  test('are not kept after the page is left', async () => {
    const app = openApp('/audit', (path) =>
      path.startsWith('/api/audit')
        ? onePage(anEntry({ actorName: 'kept-nowhere' }))()
        : { messages: [], nextCursor: null },
    )
    await findRow('Logged in')
    expect(cached(app.queryClient)).toContain('kept-nowhere')

    await app.router.navigate('/messages')

    await waitFor(() => expect(cached(app.queryClient)).not.toContain('kept-nowhere'))
  })

  test('say that nothing matches a filter', async () => {
    openApp('/audit?event=LOGOUT', onePage())

    expect(await screen.findByText('No entry matches this filter.')).toBeVisible()
  })

  test('show nothing if CareBridge could not record the reading, and can be asked for again', async () => {
    const app = openApp('/audit', () => new Response(null, { status: 500 }))

    expect(await screen.findByRole('alert')).toHaveTextContent('could not record that you read the audit trail')
    app.server.answer = onePage(anEntry())
    await app.user.click(screen.getByRole('button', { name: 'Try again' }))

    expect(await findRow('Logged in')).toBeVisible()
  })
})

describe('filter', () => {
  test('asks for the events, the user and the time, and keeps them in the address', async () => {
    const app = openApp('/audit', onePage())
    await screen.findByText('Nothing has been recorded yet.')

    await app.user.selectOptions(screen.getByLabelText('What'), 'All: Patient data')
    await app.user.type(screen.getByLabelText('Who'), '  sam ')
    // A datetime-local field is in the user's time zone. The address and the API get the moment.
    const from = new Date(2026, 11, 21, 8, 0)
    screen.getByLabelText('From').focus()
    await app.user.keyboard('{Control>}a{/Control}')
    await app.user.type(screen.getByLabelText('From'), '2026-12-21T08:00')
    await app.user.click(screen.getByRole('button', { name: 'Filter' }))

    const expected = new URLSearchParams({
      event: 'ORIGINAL_MESSAGE_VIEWED,MESSAGE_PATIENTS_FOUND,PATIENTS_SEARCHED,PATIENT_VIEWED,LAB_REPORTS_VIEWED',
      actor: 'sam',
      from: from.toISOString(),
    }).toString()
    await waitFor(() => expect(app.requests.at(-1)).toBe(`/api/audit?${expected}`))
    expect(app.router.state.location.search).toBe(`?${expected}`)
    expect(screen.getByLabelText('Who')).toHaveValue('sam')
    expect(screen.getByLabelText('From')).toHaveValue('2026-12-21T08:00')

    await app.user.click(screen.getByRole('link', { name: 'Clear the filter' }))
    await waitFor(() => expect(app.requests.at(-1)).toBe('/api/audit?'))
    expect(screen.getByLabelText('What')).toHaveValue('')
  })
})

describe('access', () => {
  test('is for supervisors, who find it in the menu', async () => {
    openApp('/messages', onePage())

    expect(await screen.findByRole('link', { name: 'Audit trail' })).toHaveAttribute('href', '/audit')
  })

  test('is not offered to an operator, who is told why if they open the address', async () => {
    const app = openApp('/audit', onePage(), { user: OPERATOR })

    expect(await screen.findByRole('heading', { name: 'For supervisors only' })).toBeVisible()
    expect(screen.getByText(/The audit trail is shown only to supervisors/)).toBeVisible()
    expect(screen.queryByRole('link', { name: 'Audit trail' })).not.toBeInTheDocument()
    expect(app.requests).toEqual([])
  })
})

test('the message page says which sender token sent a message', async () => {
  openApp(`/messages/${MESSAGE_ID}`, (path) =>
    path.endsWith('/attempts')
      ? [anAttempt()]
      : path.endsWith('/patients')
        ? []
        : aMessage({ sentBy: 'hospital-a-engine' }),
  )

  expect(await screen.findByText('Sender token hospital-a-engine')).toBeVisible()
})
