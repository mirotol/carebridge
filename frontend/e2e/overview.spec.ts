import { expect, test } from '@playwright/test'

import { logIn } from './login'
import { hl7Headers } from './senders'

test('an operator sees that a system has gone silent', async ({ page, request }) => {
  const run = Date.now()
  // The laboratory's only message is rejected, but its connection works. playwright.config.ts gives it one second.
  const answer = await request.post('/api/messages/hl7', {
    headers: hl7Headers(),
    data: `MSH|^~\\&|LAB1|HOSP_A|CAREBRIDGE|CB|20261219083000||ORU^R01^ORU_R01|OVR${run}|P|2.5.1\rPID|1||OVR${run}^^^HOSP_A^MR||Silentpatient^Ada\r`,
  })
  expect(answer.status(), await answer.text()).toBe(422)

  await logIn(page, 'OPERATOR')

  const laboratory = page.getByRole('row').filter({ hasText: 'hospital-a-lab' })
  await expect(laboratory).toContainText('Silent', { timeout: 20_000 })
  await expect(page.getByText('A system has gone silent.')).toBeVisible()
  await expect(laboratory).toContainText('rejected')

  const overview = await page.request.get('/api/overview')
  expect(overview.status()).toBe(200)
  expect(await overview.text()).not.toContain(`OVR${run}`)
  expect(await overview.text()).not.toContain('Silentpatient')

  await laboratory.getByRole('link', { name: /rejected/ }).click()
  await expect(page.getByText('Only from hospital-a-lab')).toBeVisible()
  await expect(page.getByRole('link', { name: `OVR${run}` })).toBeVisible()

  // Reloading must work too, because the server has to know the address.
  await page.goto('/overview')
  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible()
})

test('the header fits on a narrow screen', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 740 })
  await logIn(page, 'SUPERVISOR')

  await expect(page.getByRole('link', { name: 'Audit trail' })).toBeVisible()
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)
  expect(overflow).toBeLessThanOrEqual(0)
})
