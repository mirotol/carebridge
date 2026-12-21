import { expect, type Page } from '@playwright/test'

import { passwordVariable, type Role, USERS } from './users'

/** Logs in through the login page, as a person would. */
export async function logIn(page: Page, role: Role, address = '/') {
  const password = process.env[passwordVariable(role)]
  if (!password) {
    throw new Error('No password for the test users. Global setup should have created them.')
  }
  await page.goto(address)
  await expect(page.getByRole('heading', { name: 'Log in' })).toBeVisible()
  await page.getByLabel('User name').fill(USERS[role])
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Log in' }).click()
  await expect(page.getByRole('button', { name: 'Log out' })).toBeVisible()
}
