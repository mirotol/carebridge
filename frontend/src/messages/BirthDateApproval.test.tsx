import { screen, within } from '@testing-library/react'
import { expect, test } from 'vitest'

import type { InboundMessage, MessageIssue, ProcessingAttempt } from '../api'
import { aMessage, anAttempt, type Answer, OPERATOR, openApp } from '../test/app'

const OTHER_BIRTH_DATE: MessageIssue = {
  severity: 'ERROR',
  code: 'AMBIGUOUS_PATIENT',
  location: 'PID-7',
  description: 'The patient with this medical record number has another birth date',
}
const REJECTED = aMessage({ status: 'REJECTED', type: 'PATIENT_UPDATE', issues: [OTHER_BIRTH_DATE] })
const ADDRESS = `/messages/${REJECTED.id}`
const FIRST = anAttempt({ outcome: 'REJECTED' })

function serve(message: InboundMessage, attempts: ProcessingAttempt[], approve: () => unknown = () => null): Answer {
  return (path, method) => {
    if (method === 'POST') {
      return approve()
    }
    if (path.endsWith('/attempts')) {
      return attempts
    }
    return path.endsWith('/patients') ? [] : message
  }
}

const offer = () => screen.queryByRole('button', { name: 'Approve the new birth date…' })

test('a supervisor approves after confirming, and sees who approved the new attempt', async () => {
  const app = openApp(
    ADDRESS,
    serve(REJECTED, [FIRST], () => {
      const written = aMessage({ type: 'PATIENT_UPDATE' })
      app.server.answer = serve(written, [FIRST, anAttempt({ number: 2, birthDateApprovedBy: 'sam' })])
      return written
    }),
  )

  await app.user.click(await screen.findByRole('button', { name: 'Approve the new birth date…' }))
  const confirm = within(screen.getByRole('group', { name: 'Confirm the approval' }))
  expect(confirm.getByText(/will replace the patient’s birth date/)).toBeVisible()
  // Nothing is sent before the second click.
  expect(app.writes).toHaveLength(0)

  await app.user.click(confirm.getByRole('button', { name: 'Approve and write the update' }))

  expect(await screen.findByText('Approved. The update has been written to the FHIR server.')).toBeVisible()
  expect(app.writes.map((write) => `${write.method} ${write.path}`)).toEqual([
    `POST /api/messages/${REJECTED.id}/birth-date-approval`,
  ])
  expect(await screen.findByText('sam approved another birth date for this attempt.')).toBeVisible()
  expect(offer()).not.toBeInTheDocument()
})

test('can be cancelled without sending anything', async () => {
  const app = openApp(ADDRESS, serve(REJECTED, [FIRST]))

  await app.user.click(await screen.findByRole('button', { name: 'Approve the new birth date…' }))
  await app.user.click(screen.getByRole('button', { name: 'Cancel' }))

  expect(offer()).toBeVisible()
  expect(app.writes).toHaveLength(0)
})

test('shows why CareBridge refused', async () => {
  const app = openApp(
    ADDRESS,
    serve(REJECTED, [FIRST], () => new Response(JSON.stringify({ detail: 'A newer message has already written this patient’s data' }), { status: 409 })),
  )

  await app.user.click(await screen.findByRole('button', { name: 'Approve the new birth date…' }))
  await app.user.click(screen.getByRole('button', { name: 'Approve and write the update' }))

  expect(await screen.findByText(/CareBridge refused the approval/)).toBeVisible()
  expect(screen.getByText(/A newer message has already written/)).toBeVisible()
})

test('is not offered to an operator', async () => {
  openApp(ADDRESS, serve(REJECTED, [FIRST]), { user: OPERATOR })

  await screen.findByRole('heading', { name: 'Message MSG00001' })
  expect(screen.queryByRole('heading', { name: 'Another birth date' })).not.toBeInTheDocument()
})

test.each([
  ['an admission', aMessage({ status: 'REJECTED', type: 'ADMISSION', issues: [OTHER_BIRTH_DATE] })],
  ['lab results', aMessage({ status: 'REJECTED', type: 'LAB_RESULTS', issues: [OTHER_BIRTH_DATE] })],
  [
    'an update with a record number that a merge has retired',
    aMessage({
      status: 'REJECTED',
      type: 'PATIENT_UPDATE',
      issues: [
        { ...OTHER_BIRTH_DATE, severity: 'WARNING', code: 'RETIRED_NUMBER', location: 'PID-3' },
        OTHER_BIRTH_DATE,
      ],
    }),
  ],
  ['an update that succeeded', aMessage({ type: 'PATIENT_UPDATE' })],
  [
    'an update with another error too',
    aMessage({
      status: 'REJECTED',
      type: 'PATIENT_UPDATE',
      issues: [OTHER_BIRTH_DATE, { ...OTHER_BIRTH_DATE, code: 'AMBIGUOUS_VISIT', location: 'PV1-19' }],
    }),
  ],
])('is not offered for %s', async (_, message) => {
  openApp(ADDRESS, serve(message, [FIRST]))

  await screen.findByRole('heading', { name: 'Message MSG00001' })
  expect(screen.queryByRole('heading', { name: 'Another birth date' })).not.toBeInTheDocument()
})
