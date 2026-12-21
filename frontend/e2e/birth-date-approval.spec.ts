import { expect, test } from '@playwright/test'

import { logIn } from './login'
import { hl7Headers } from './senders'

test('a supervisor approves an update with another birth date, and an operator cannot', async ({
  browser,
  page,
  request,
}) => {
  // A patient of this run, so that the update contradicts only the birth date from this run's admission.
  // Prefixed, because other tests use the same clock for their numbers and may start in the same millisecond.
  const run = Date.now()
  const recordNumber = `BD${run}`
  const send = async (event: string, controlId: string, birthDate: string, expected: number) => {
    const answer = await request.post('/api/messages/hl7', {
      headers: hl7Headers(),
      data: [
        `MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261220100000||ADT^${event}^ADT_A01|${controlId}|P|2.5.1`,
        'EVN||20261220100000',
        `PID|1||${recordNumber}^^^HOSP_A^MR||Example^Ada^M^^^^L||${birthDate}|F`,
        `PV1|1|I|ICU^101^A||||||||||||||||BDV${run}^^^HOSP_A^VN|||||||||||||||||||||||||202612190815`,
        '',
      ].join('\r'),
    })
    expect(answer.status(), await answer.text()).toBe(expected)
    return ((await answer.json()) as { id: string }).id
  }
  await send('A01', `BDA${run}`, '19700517', 201)
  const controlId = `BDU${run}`
  const id = await send('A08', controlId, '19700715', 422)

  // An operator, in a browser of their own, sees the rejection but no way to approve it.
  const operatorContext = await browser.newContext()
  try {
    const operator = await operatorContext.newPage()
    await logIn(operator, 'OPERATOR', `/messages/${id}`)
    await expect(operator.getByRole('heading', { name: `Message ${controlId}` })).toBeVisible()
    await expect(operator.getByText('The patient with this medical record number has another birth date')).toBeVisible()
    await expect(operator.getByRole('heading', { name: 'Another birth date' })).toHaveCount(0)
    // Nor does asking the API directly, with the same session and a valid CSRF token.
    const token = (await operatorContext.cookies()).find((cookie) => cookie.name === 'XSRF-TOKEN')?.value ?? ''
    const answer = await operator.request.post(`/api/messages/${id}/birth-date-approval`, {
      headers: { 'X-XSRF-TOKEN': token },
    })
    expect(answer.status()).toBe(403)
  } finally {
    await operatorContext.close()
  }

  await logIn(page, 'SUPERVISOR', `/messages/${id}`)
  await page.getByRole('button', { name: 'Approve the new birth date…' }).click()
  const confirm = page.getByRole('group', { name: 'Confirm the approval' })
  await expect(confirm).toContainText('will replace the patient’s birth date')
  await confirm.getByRole('button', { name: 'Approve and write the update' }).click()

  await expect(page.getByText('Approved. The update has been written to the FHIR server.')).toBeVisible()
  await expect(page.getByRole('region', { name: 'Status' })).toContainText('Succeeded')
  await expect(page.getByText('approved another birth date for this attempt')).toBeVisible()

  // The patient now has the new birth date.
  await page.getByRole('button', { name: 'Find patient' }).click()
  await expect(page.getByRole('row').filter({ hasText: recordNumber })).toContainText('15 Jul 1970')
})
