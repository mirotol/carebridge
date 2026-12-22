import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import type { LabReport, LabReports, LabResult } from '../api'
import { type Answer, aPatient, cached, openApp } from '../test/app'

const AT = { at: '2026-12-19T09:05:00-05:00', start: null, end: null }

function aResult(changes: Partial<LabResult> = {}): LabResult {
  return {
    found: true,
    test: 'Potassium',
    status: 'final',
    value: { type: 'Quantity', text: '4.30 mmol/L', time: null },
    absentReason: null,
    flags: ['Normal'],
    referenceRanges: ['3.50 to 5.10 mmol/L'],
    observed: AT,
    hasMoreDetails: false,
    ...changes,
  }
}

function aReport(changes: Partial<LabReport> = {}): LabReport {
  return {
    resourceId: 'r1',
    orderNumbers: [{ system: 'https://lab.example/order', value: 'L26-1001' }],
    name: 'Electrolytes panel',
    status: 'final',
    observed: AT,
    issued: '2026-12-19T13:10:00-05:00',
    results: [aResult()],
    hasMoreDetails: false,
    ...changes,
  }
}

function serve(labReports: Answer): Answer {
  return (path, method) =>
    path.endsWith('/lab-reports')
      ? labReports(path, method)
      : { patient: aPatient(), addresses: [], contacts: [], visits: [], hasMoreVisits: false }
}

function open(reports: LabReport[], hasMore = false) {
  return openApp('/patients/1000', serve((): LabReports => ({ reports, hasMore })))
}

async function section() {
  return within(await screen.findByRole('region', { name: 'Lab results' }))
}

async function cellsOf(result: LabResult) {
  open([aReport({ results: [result] })])
  const [, row] = within(await (await section()).findByRole('table')).getAllByRole('row')
  return within(row!).getAllByRole('cell')
}

async function textsOf(result: LabResult) {
  return (await cellsOf(result)).map((cell) => cell.textContent)
}

describe('a report', () => {
  test('is shown with the laboratory’s own times and order number', async () => {
    open([aReport({ status: 'corrected', results: [aResult({ status: 'corrected' }), aResult({ test: 'Sodium' })] })])

    const report = within(await (await section()).findByRole('group'))
    expect(report.getByRole('heading', { name: 'Electrolytes panel' })).toBeVisible()
    expect(report.getByText(/2 results/)).toHaveTextContent('19 Dec 2026, 09:05:00 UTC−05:00, 2 results: 1 corrected')
    expect(report.getAllByRole('definition').map((value) => value.textContent)).toEqual([
      '19 Dec 2026, 13:10:00 UTC−05:00',
      'L26-1001 from https://lab.example/order',
    ])
  })

  test('is open if it is the newest one, and the others can be opened', async () => {
    const app = open([aReport(), aReport({ resourceId: 'r2', name: 'Older report' })])

    const [newest, older] = await (await section()).findAllByRole('group')
    expect(within(newest!).getByRole('table')).toBeVisible()
    expect(within(older!).getByText('4.30 mmol/L')).not.toBeVisible()

    await app.user.click(within(older!).getByText('Older report'))

    expect(within(older!).getByText('4.30 mmol/L')).toBeVisible()
  })

  test('that was withdrawn makes every result in it look withdrawn', async () => {
    open([aReport({ status: 'entered-in-error' })])

    expect(await screen.findByText('This report has been withdrawn.')).toBeVisible()
    expect(screen.getByText('Withdrawn, do not use:')).toBeVisible()
    expect(screen.getByText('4.30 mmol/L').closest('s')).not.toBeNull()
  })

  test('says that there is more than is shown', async () => {
    open([aReport({ hasMoreDetails: true })])
    expect(await screen.findByText('This report has more than CareBridge shows,')).toBeVisible()
  })

  test('can have nothing but an ID', async () => {
    open([{ ...aReport(), orderNumbers: [], name: null, status: null, observed: null, issued: null, results: [] }])

    const report = within(await (await section()).findByRole('group'))
    expect(report.getByRole('heading', { name: 'Report without a name' })).toBeVisible()
    expect(report.getByText('No status')).toBeVisible()
    expect(report.getByText(/no results/)).toHaveTextContent('Time not recorded, no results')
    expect(report.queryByRole('table')).not.toBeInTheDocument()
  })
})

describe('a result', () => {
  test('is shown with every digit', async () => {
    expect(await textsOf(aResult())).toEqual([
      'Potassium',
      '4.30 mmol/L',
      'Normal',
      '3.50 to 5.10 mmol/L',
      'Final',
      '19 Dec 2026, 09:05:00 UTC−05:00',
    ])
  })

  test.each([
    ['registered', 'No result yet'],
    ['preliminary', 'Preliminary'],
    ['amended', 'Amended'],
    ['corrected', 'Corrected'],
    ['cancelled', 'Cancelled'],
    ['unknown', 'Status unknown'],
    ['verified', 'Unknown status “verified”'],
    [null, 'No status'],
  ])('that is %s says so in words, also on the line above', async (status, label) => {
    expect((await textsOf(aResult({ status })))[4]).toBe(label)
    expect(screen.getByText(/1 result:/)).toHaveTextContent(`1 result: 1 ${label.toLowerCase()}`)
  })

  test('that was withdrawn is struck through and says so in words', async () => {
    const [, value, flag, , status] = await cellsOf(aResult({ status: 'entered-in-error', flags: ['High'] }))

    expect(value).toHaveTextContent('Withdrawn, do not use: 4.30 mmol/L')
    expect(within(value!).getByText('4.30 mmol/L').closest('s')).not.toBeNull()
    expect(within(flag!).getByText('High').closest('s')).not.toBeNull()
    expect(status).toHaveTextContent('Withdrawn')
  })

  test.each<[string, Partial<LabResult>, string]>([
    ['a comparator', { value: { type: 'Quantity', text: '> 1000 m[IU]/mL', time: null } }, '> 1000 m[IU]/mL'],
    ['a time', { value: { type: 'dateTime', text: null, time: AT } }, '19 Dec 2026, 09:05:00 UTC−05:00'],
    [
      'a period without a start',
      { value: { type: 'Period', text: null, time: { at: null, start: null, end: '2026-12-19' } } },
      'unknown start to 19 Dec 2026',
    ],
    [
      'a kind that CareBridge cannot show',
      { value: { type: 'SampledData', text: null, time: null } },
      'There is a value, but CareBridge cannot show this kind (SampledData)',
    ],
    ['no value', { value: null }, 'No value'],
    ['a value that is still to come', { value: null, absentReason: 'Not known yet' }, 'No value: Not known yet'],
    ['a reason for having no value', { value: null, absentReason: 'Error' }, 'No value: Error'],
    ['more details', { hasMoreDetails: true }, '4.30 mmol/LThis result has more than CareBridge shows, such as a comment.'],
  ])('can have %s', async (_, changes, shown) => {
    expect((await textsOf(aResult(changes)))[1]).toBe(shown)
  })

  test('can have nothing else', async () => {
    const nothing = aResult({ test: null, value: null, flags: [], referenceRanges: [], observed: null })

    expect(await textsOf(nothing)).toEqual([
      'Test without a name',
      'No value',
      'None',
      'Not recorded',
      'Final',
      'Time not recorded',
    ])
  })

  test('that the FHIR server did not return is not left out', async () => {
    expect(await textsOf(aResult({ found: false, status: null, value: null }))).toEqual([
      'Potassium',
      'Missing. The report names this result, but the FHIR server did not return it.',
    ])
    expect(screen.getByText(/1 missing/)).toBeVisible()
  })
})

describe('states', () => {
  test('says that there are no lab results', async () => {
    open([])
    expect(await screen.findByText(/no report for this patient that is marked as laboratory work/)).toBeVisible()
  })

  test('says that there are more', async () => {
    open([aReport(), aReport({ resourceId: 'r2' })], true)
    expect(await screen.findByText('The patient has more lab reports than these 2.')).toBeVisible()
  })

  test('shows the visits while the lab results load', async () => {
    openApp('/patients/1000', serve(() => new Promise(() => {})))

    expect(await screen.findByRole('heading', { name: 'Visits' })).toBeVisible()
    expect(screen.getByText('Loading the lab results…')).toBeVisible()
  })

  test('keeps the visits if only the lab results fail, and tries again when asked', async () => {
    const app = openApp('/patients/1000', serve(() => new Response(null, { status: 503 })))

    expect(await screen.findByRole('alert')).toHaveTextContent('The lab results could not be loaded.')
    expect(screen.getByRole('heading', { name: 'Ada M Example' })).toBeVisible()
    expect(screen.getByRole('heading', { name: 'Visits' })).toBeVisible()

    app.server.answer = serve(() => ({ reports: [aReport()], hasMore: false }))
    await app.user.click(screen.getByRole('button', { name: 'Try again' }))

    expect(await screen.findByText('4.30 mmol/L')).toBeVisible()
    expect(app.requests.filter((path) => path === '/api/patients/1000')).toHaveLength(1)
  })

  test('forgets the lab results when the operator leaves the page', async () => {
    const app = open([aReport()])
    await screen.findByText('4.30 mmol/L')
    expect(cached(app.queryClient)).toContain('Potassium')

    await app.router.navigate('/patients')

    await waitFor(() => expect(cached(app.queryClient)).not.toContain('Potassium'))
  })
})
