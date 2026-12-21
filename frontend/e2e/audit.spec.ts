import { expect, test } from '@playwright/test'

import { logIn } from './login'
import { hl7Headers } from './senders'
import { USERS } from './users'

test('a supervisor sees who opened an original message, and an operator cannot read the audit trail', async ({
  page,
  browser,
}) => {
  // New numbers every time, and others than those of the tests that run at the same moment.
  const run = Date.now()
  const controlId = `AUD${run}`
  const answer = await page.request.post('/api/messages/hl7', {
    headers: hl7Headers(),
    data: [
      `MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261221083000||ADT^A01^ADT_A01|${controlId}|P|2.5.1`,
      'EVN||20261221083000',
      `PID|1||AUD${run}^^^HOSP_A^MR||Zqxaudit^Ada^M^^^^L||19700517|F`,
      `PV1|1|I|ICU^101^A||||||||||||||||VAUD${run}^^^HOSP_A^VN|||||||||||||||||||||||||202612210815`,
      '',
    ].join('\r'),
  })
  expect(answer.status(), await answer.text()).toBe(201)
  const { id } = (await answer.json()) as { id: string }

  await logIn(page, 'SUPERVISOR', `/messages/${id}`)
  await expect(page.getByRole('heading', { name: `Message ${controlId}` })).toBeVisible()
  // The token of this run sent it.
  await expect(page.getByText(/^Sender token e2e-sender-\d+$/)).toBeVisible()
  await page.getByRole('button', { name: 'Show original' }).click()
  await expect(page.getByText(`Zqxaudit^Ada`)).toBeVisible()

  await page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Audit trail' }).click()
  await expect(page.getByRole('heading', { name: 'Audit trail' })).toBeVisible()
  await page.getByLabel('What').selectOption({ label: 'Viewed an original message' })
  await page.getByLabel('Who').fill(USERS.SUPERVISOR)
  await page.getByRole('button', { name: 'Filter' }).click()

  const entry = page.getByRole('row').filter({ has: page.getByRole('link', { name: `Message ${id.slice(0, 8)}` }) })
  await expect(entry).toHaveCount(1)
  await expect(entry).toContainText('Viewed an original message')
  await expect(entry).toContainText(USERS.SUPERVISOR)
  // An entry names the message by its ID, never with what is in it.
  await expect(page.getByRole('main')).not.toContainText('Zqxaudit')
  await expect(page.getByRole('main')).not.toContainText(`AUD${run}`)

  // Reading the trail is recorded as well.
  await page.getByLabel('What').selectOption({ label: 'Read the audit trail' })
  await page.getByRole('button', { name: 'Filter' }).click()
  await expect(page.getByRole('row').filter({ hasText: USERS.SUPERVISOR }).first()).toContainText(
    'Read the audit trail',
  )

  // The entry leads back to the message.
  await page.getByLabel('What').selectOption({ label: 'Viewed an original message' })
  await page.getByRole('button', { name: 'Filter' }).click()
  await entry.getByRole('link', { name: `Message ${id.slice(0, 8)}` }).click()
  await expect(page.getByRole('heading', { name: `Message ${controlId}` })).toBeVisible()

  // An operator, in a browser of their own.
  const operatorContext = await browser.newContext()
  try {
    const operator = await operatorContext.newPage()
    await logIn(operator, 'OPERATOR')
    await expect(
      operator.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Audit trail' }),
    ).toHaveCount(0)
    await operator.goto('/audit')
    await expect(operator.getByRole('heading', { name: 'For supervisors only' })).toBeVisible()
    await expect(operator.getByText(/The audit trail is shown only to supervisors/)).toBeVisible()
    // Nor does asking the API directly, with the same session.
    expect((await operator.request.get('/api/audit')).status()).toBe(403)
  } finally {
    await operatorContext.close()
  }
})
