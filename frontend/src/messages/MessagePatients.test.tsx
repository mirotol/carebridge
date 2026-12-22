import { screen, waitFor, within } from '@testing-library/react'
import { expect, test } from 'vitest'

import type { InboundMessage } from '../api'
import { aMessage, anAttempt, type Answer, aPatient, cached, nextPoll, openApp } from '../test/app'

const EARLIER = '9a1f4c7e-0d52-4f0b-8c55-6b1f2f3f4a5b'

function serve(message: InboundMessage, patients: unknown): Answer {
  return (path) => {
    if (path.endsWith('/patients')) {
      return patients
    }
    return path.endsWith('/attempts') ? [anAttempt()] : message
  }
}

function open(patients: unknown, message = aMessage()) {
  return openApp(`/messages/${message.id}`, serve(message, patients))
}

const find = () => screen.findByRole('button', { name: 'Find patient' })

test('is looked up only on request, and linked', async () => {
  const { user, requests } = open([aPatient()])
  const button = await find()
  expect(requests.filter((path) => path.endsWith('/patients'))).toHaveLength(0)

  await user.click(button)

  expect(await screen.findByRole('link', { name: 'Ada M Example' })).toHaveAttribute('href', '/patients/1000')
  expect(screen.getByText('12345')).toBeVisible()
  expect(screen.queryByText(/share the same record number/)).not.toBeInTheDocument()
})

test('is the one who stayed after a merge, without saying that the message had their number', async () => {
  const retired = [{ system: 'https://hospital-a.example/mrn', value: '67890' }]
  const { user } = open([aPatient({ retiredRecordNumbers: retired })])
  expect(await screen.findByText(/or for the one that has replaced it since in a merge/)).toBeVisible()

  await user.click(await find())

  const [, row] = within(await screen.findByRole('table')).getAllByRole('row')
  expect(within(row!).getAllByRole('listitem').map((item) => item.textContent)).toEqual([
    '12345 from https://hospital-a.example/mrn',
    'Retired: 67890 from https://hospital-a.example/mrn',
  ])
})

test('can be several, who are all shown with the reason why CareBridge does not choose', async () => {
  const { user } = open([aPatient(), aPatient({ resourceId: '2000', name: null, birthDate: '1970' })])

  await user.click(await find())

  expect(await screen.findByText('2 patients share the same record number.')).toBeVisible()
  expect(screen.getByText(/does not guess between them/)).toBeVisible()
  const rows = within(screen.getByRole('table')).getAllByRole('row').slice(1)
  expect(rows).toHaveLength(2)
  expect(within(rows[1]!).getByRole('link', { name: 'No name recorded' })).toHaveAttribute('href', '/patients/2000')
})

test('can be nobody, with the possible reasons', async () => {
  const { user } = open([])

  await user.click(await find())

  expect(await screen.findByText('No patient found.')).toBeVisible()
  expect(screen.getByText(/Nobody on the FHIR server has the record number/)).toBeVisible()
  expect(screen.getByText(/has no record number for this message/)).toBeVisible()
})

test.each(['DUPLICATE', 'REJECTED'] as const)('is in the earlier message if a %s one repeats a control ID', async (status) => {
  open([], aMessage({ status, duplicateOf: EARLIER }))

  expect(await screen.findByRole('link', { name: 'Look in the earlier message' })).toHaveAttribute('href', `/messages/${EARLIER}`)
  expect(screen.queryByRole('button', { name: 'Find patient' })).not.toBeInTheDocument()
})

test('is looked up again when the message has been written', async () => {
  const app = open([], aMessage({ status: 'RETRY_PENDING' }))
  await app.user.click(await find())
  await screen.findByText('No patient found.')

  app.server.answer = serve(aMessage(), [aPatient()])
  await nextPoll()

  expect(await screen.findByRole('link', { name: 'Ada M Example' })).toBeVisible()
})

test('is forgotten when it is hidden', async () => {
  const { user, queryClient } = open([aPatient()])
  await user.click(await find())
  await screen.findByRole('link', { name: 'Ada M Example' })
  expect(cached(queryClient)).toContain('Example')

  await user.click(screen.getByRole('button', { name: 'Hide patient' }))

  await waitFor(() => expect(cached(queryClient)).not.toContain('Example'))
})

test('cannot be found while the FHIR server is unavailable, which is not the fault of CareBridge', async () => {
  const app = open(new Response(null, { status: 503 }))
  await app.user.click(await find())
  expect(await screen.findByRole('alert')).toHaveTextContent('CareBridge itself is running')

  app.server.answer = serve(aMessage(), [aPatient()])
  await app.user.click(screen.getByRole('button', { name: 'Try again' }))

  expect(await screen.findByRole('link', { name: 'Ada M Example' })).toBeVisible()
})
