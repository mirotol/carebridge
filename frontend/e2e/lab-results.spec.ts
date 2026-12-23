import { expect, type Page, test } from '@playwright/test'

import { logIn } from './login'
import { hl7Headers } from './senders'

// New numbers every time, because CareBridge would recognize a repeated control ID and find an earlier patient.
const run = Date.now()
const RECORD_NUMBER = `L${run}`
const ORDER = `O${run}^LAB1`
const PID = `PID|1||${RECORD_NUMBER}^^^HOSP_A^MR||Example^Ada^M^^^^L||19700517|F`

const ADMISSION = [
  `MSH|^~\\&|ADT1|HOSP_A|CAREBRIDGE|CB|20261219083000||ADT^A01^ADT_A01|ADM${run}|P|2.5.1`,
  'EVN||20261219083000',
  PID,
  `PV1|1|I|ICU^101^A||||||||||||||||V${run}^^^HOSP_A^VN|||||||||||||||||||||||||202612190815`,
]

/** @param status F for a final result, C for a correction */
function labResults(controlId: string, status: 'F' | 'C', ...results: string[]): string[] {
  return [
    `MSH|^~\\&|LAB1|HOSP_A|CAREBRIDGE|CB|20261219104500||ORU^R01^ORU_R01|${controlId}|P|2.5.1`,
    PID,
    `OBR|1||${ORDER}|24326-1^Electrolytes panel^LN|||202612190905|||||||||||||||20261219104000||CH|${status}`,
    ...results.map((result, index) => `OBX|${index + 1}|NM|${result}|||${status}`),
  ]
}

/** The row with the potassium, read from the patient page as it is now. */
async function potassium(page: Page) {
  await page.reload()
  return page.getByRole('region', { name: 'Lab results' }).getByRole('row').filter({ hasText: 'Potassium' })
}

test('a supervisor sees a lab result, and later that it was corrected', async ({ page, request }) => {
  async function send(segments: string[]) {
    const answer = await request.post('/api/messages/hl7', {
      headers: hl7Headers(),
      data: segments.join('\r'),
    })
    expect(answer.status(), await answer.text()).toBe(201)
  }
  await send(ADMISSION)
  await send(
    labResults(
      `LAB${run}`,
      'F',
      '2951-2^Sodium^LN||139|mmol/L^^UCUM|136-145|N',
      '2823-3^Potassium^LN||5.30|mmol/L^^UCUM|3.50-5.10|H',
    ),
  )

  // A supervisor, because the test looks at the original message and the patient.
  await logIn(page, 'SUPERVISOR', '/messages')
  const message = page.getByRole('row').filter({ hasText: `LAB${run}` })
  await expect(message).toContainText('Lab results')
  await message.getByRole('link').click()
  await page.getByRole('button', { name: 'Find patient' }).click()
  await page.getByRole('row').filter({ hasText: RECORD_NUMBER }).getByRole('link', { name: 'Ada M Example' }).click()
  await expect(page.getByRole('heading', { name: 'Ada M Example' })).toBeVisible()

  const before = await potassium(page)
  await expect(before).toContainText('5.30 mmol/L')
  await expect(before).toContainText('High')
  await expect(before).toContainText('Final')
  await expect(before).toContainText('19 Dec 2026, 09:05:00 UTC−05:00')

  await send(labResults(`COR${run}`, 'C', '2823-3^Potassium^LN||4.30|mmol/L^^UCUM|3.50-5.10|N'))

  const after = await potassium(page)
  await expect(after).toContainText('4.30 mmol/L')
  await expect(after).toContainText('Corrected')
  await expect(page.getByText('5.30')).toHaveCount(0)
  // The correction had only the potassium. The sodium stays as it was.
  const sodium = page.getByRole('row').filter({ hasText: 'Sodium' })
  await expect(sodium).toContainText('139 mmol/L')
  await expect(sodium).toContainText('Final')
})
