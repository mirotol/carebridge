import { expect, test } from '@playwright/test'

import { logIn } from './login'
import { hl7Headers } from './senders'

function pid(recordNumber: string, familyName: string): string {
  return `PID|1||${recordNumber}^^^HOSP_A^MR||${familyName}^Ada^M^^^^L||19700517|F`
}

/** The visit has the record number with a V before it. */
function visit(recordNumber: string): string {
  return `PV1|1|I|ICU^101^A||||||||||||||||V${recordNumber}^^^HOSP_A^VN|||||||||||||||||||||||||202612190815`
}

test('a supervisor finds the old number after a merge, and gets from the old record to the one that stays', async ({
  page,
  request,
}) => {
  // New numbers every time, and others than those of the tests that run at the same moment.
  const run = Date.now()
  const staying = `MRGA${run}`
  const retired = `MRGB${run}`
  const send = async (time: string, type: string, segments: string[]) => {
    const answer = await request.post('/api/messages/hl7', {
      headers: hl7Headers(),
      data: [
        `MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|${time}||${type}|MRG${time}${run}|P|2.5.1`,
        `EVN||${time}`,
        ...segments,
        '',
      ].join('\r'),
    })
    expect(answer.status(), await answer.text()).toBe(201)
    return ((await answer.json()) as { id: string }).id
  }
  await send('20261219083000', 'ADT^A01^ADT_A01', [pid(staying, 'Example'), visit(staying)])
  const second = await send('20261221080000', 'ADT^A01^ADT_A01', [pid(retired, 'Maiden'), visit(retired)])
  await send('20261221110000', 'ADT^A40^ADT_A39', [pid(staying, 'Example'), `MRG|${retired}^^^HOSP_A^MR`])

  await logIn(page, 'SUPERVISOR', '/patients')
  await page.getByRole('radio', { name: 'Record number' }).check()
  await page.getByRole('textbox', { name: 'Assigned by' }).fill('https://hospital-a.example/mrn')
  await page.getByRole('textbox', { name: 'Number' }).fill(retired)
  await page.getByRole('button', { name: 'Search' }).click()

  await expect(page.getByRole('status')).toContainText('2 patients match.')
  const old = page.getByRole('row').filter({ hasText: 'Replaced, do not use' })
  await expect(old).toHaveCount(1)
  await expect(page.getByRole('row').filter({ hasText: staying })).toContainText(`Retired: ${retired}`)

  await old.getByRole('link', { name: 'Ada M Maiden' }).click()
  await expect(page.getByRole('heading', { name: 'Ada M Maiden' })).toBeVisible()
  await expect(page.getByText('This is an old record that was replaced.')).toBeVisible()
  await expect(page.getByText(/^None in this old record/)).toHaveCount(2)

  await page.getByRole('link', { name: 'Open the record that replaced it' }).click()
  await expect(page.getByRole('heading', { name: 'Ada M Example' })).toBeVisible()
  await expect(page.getByText('This is an old record that was replaced.')).toHaveCount(0)
  for (const number of [staying, retired]) {
    await expect(page.getByRole('row').filter({ hasText: `V${number}` })).toHaveCount(1)
  }

  // The message that was sent with the old number leads straight to the record that stays.
  await page.goto(`/messages/${second}`)
  await page.getByRole('button', { name: 'Find patient' }).click()
  await expect(page.getByRole('link', { name: 'Ada M Example' })).toBeVisible()
  await expect(page.getByRole('link', { name: 'Ada M Maiden' })).toHaveCount(0)
})
