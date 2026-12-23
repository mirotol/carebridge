import { expect, test } from '@playwright/test'

import { logIn } from './login'
import { hl7Headers } from './senders'

test('a supervisor follows an admission from the message to the visit', async ({ page, request }) => {
  // New numbers every time, because CareBridge would recognize a repeated control ID and find an earlier patient.
  const run = Date.now()
  const controlId = `MSG${run}`
  const recordNumber = `${run}`
  const visitNumber = `V${run}`
  const contacts = '12 Example Street^Apt 4^Exampletown^NY^99999^USA^H||^PRN^CP^^1^212^5550102|^WPN^PH^^1^212^5550123^45'
  const pid = `PID|1||${recordNumber}^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F|||${contacts}`

  const answer = await request.post('/api/messages/hl7', {
    headers: hl7Headers(),
    data: [
      `MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|${controlId}|P|2.5.1`,
      'EVN||20261219083000',
      pid,
      // Admitted at 08:15 on the hospital's own clocks. The message does not give an offset.
      `PV1|1|I|ICU^101^A||||||||||||||||${visitNumber}^^^HOSP_A^VN|||||||||||||||||||||||||202612190815`,
      '',
    ].join('\r'),
  })
  expect(answer.status(), await answer.text()).toBe(201)

  // A supervisor, because the test looks at the original message and the patient.
  await logIn(page, 'SUPERVISOR', '/messages')
  await page.getByRole('link', { name: controlId }).click()
  await expect(page.getByRole('heading', { name: `Message ${controlId}` })).toBeVisible()

  // The server has to know this address too, not only the code in the browser.
  await page.reload()
  await expect(page.getByRole('region', { name: 'Status' })).toContainText('Succeeded')

  await page.getByRole('button', { name: 'Show original' }).click()
  await expect(page.getByRole('list', { name: 'Segments' }).getByRole('listitem').nth(2)).toHaveText(pid)

  await page.getByRole('button', { name: 'Find patient' }).click()
  await page.getByRole('row').filter({ hasText: recordNumber }).getByRole('link', { name: 'Ada M Example' }).click()
  await expect(page.getByRole('heading', { name: 'Ada M Example' })).toBeVisible()
  await expect(page.getByText('12 Example Street')).toBeVisible()
  await expect(page.getByRole('listitem').filter({ hasText: 'Mobile phone' })).toContainText('+1 212 5550102')
  await expect(page.getByRole('listitem').filter({ hasText: 'Work phone' })).toContainText('+1 212 5550123 X45')

  const visit = page.getByRole('row').filter({ hasText: visitNumber })
  await expect(visit).toContainText('19 Dec 2026, 08:15:00 UTC−05:00')
  // The message has none, and the FHIR server says so with a code that must not be shown.
  await expect(visit.getByRole('cell').nth(3)).toHaveText('Not recorded')
})
