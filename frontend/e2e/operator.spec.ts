import { expect, test } from '@playwright/test'

import { logIn } from './login'
import { hl7Headers } from './senders'
import { USERS } from './users'

test('an operator works with a message but cannot reach patient data', async ({ page, request }) => {
  // New numbers every time, and others than those of the tests that run at the same moment.
  const run = Date.now()
  const controlId = `OPR${run}`
  // As a hospital's system sends it: a sender token, and no login or CSRF token.
  const answer = await request.post('/api/messages/hl7', {
    headers: hl7Headers(),
    data: [
      `MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|${controlId}|P|2.5.1`,
      'EVN||20261219083000',
      `PID|1||OPR${run}^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F`,
      `PV1|1|I|ICU^101^A||||||||||||||||VOPR${run}^^^HOSP_A^VN|||||||||||||||||||||||||202612190815`,
      '',
    ].join('\r'),
  })
  expect(answer.status(), await answer.text()).toBe(201)
  const { id } = (await answer.json()) as { id: string }

  await logIn(page, 'OPERATOR')
  await expect(page.getByRole('banner')).toContainText(USERS.OPERATOR)
  await expect(page.getByRole('navigation', { name: 'Main' }).getByRole('link', { name: 'Patients' })).toHaveCount(0)

  // The first screen says whether everything works, and leads to the messages of each system.
  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible()
  await page.getByRole('link', { name: 'hospital-a', exact: true }).click()
  await expect(page.getByText('Only from hospital-a')).toBeVisible()
  await page.getByRole('link', { name: controlId }).click()
  await expect(page.getByRole('heading', { name: `Message ${controlId}` })).toBeVisible()
  await expect(page.getByRole('region', { name: 'Status' })).toContainText('Succeeded')
  await expect(page.getByRole('button', { name: 'Show original' })).toHaveCount(0)
  await expect(page.getByRole('button', { name: 'Find patient' })).toHaveCount(0)
  await expect(page.getByText(/shown only to supervisors/)).toBeVisible()

  // Typing the address does not help either.
  await page.goto('/patients')
  await expect(page.getByRole('heading', { name: 'For supervisors only' })).toBeVisible()

  // Nor does asking the API directly, with the same session.
  expect((await page.request.get(`/api/messages/${id}`)).status()).toBe(200)
  expect((await page.request.get(`/api/messages/${id}/payload`)).status()).toBe(403)
  expect((await page.request.get(`/api/messages/${id}/patients`)).status()).toBe(403)
  expect((await page.request.get('/api/patients?family=Example')).status()).toBe(403)
  // A login does not let anybody send messages either. Only a sender token does.
  const withSessionOnly = await page.request.post('/api/messages/hl7', {
    headers: { 'Content-Type': 'application/hl7-v2' },
    data: `MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|${controlId}-2|P|2.5.1\r`,
  })
  expect(withSessionOnly.status()).toBe(401)

  await page.goto('/messages')
  await page.getByRole('button', { name: 'Log out' }).click()
  await expect(page.getByText('You have logged out.')).toBeVisible()
  expect((await page.request.get(`/api/messages/${id}`)).status()).toBe(401)
})

test('a wrong password is refused without saying which part was wrong', async ({ page }) => {
  await page.goto('/messages')
  await page.getByLabel('User name').fill(USERS.SUPERVISOR)
  await page.getByLabel('Password').fill('not the password of anybody')
  await page.getByRole('button', { name: 'Log in' }).click()

  await expect(page.getByRole('alert')).toContainText('The user name or password is wrong.')
  await expect(page.getByLabel('Password')).toHaveValue('')

  await page.getByLabel('User name').fill('nobody-has-this-name')
  await page.getByLabel('Password').fill('not the password of anybody')
  await page.getByRole('button', { name: 'Log in' }).click()
  await expect(page.getByRole('alert')).toContainText('The user name or password is wrong.')
})
