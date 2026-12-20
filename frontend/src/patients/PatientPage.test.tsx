import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import type { PatientDetails, Visit } from '../api'
import { aPatient, cached, openApp } from '../test/app'
import { formatRecorded } from '../time'

const ADDRESS = '/patients/1000'

const NOTHING_KNOWN: Visit = {
  resourceId: '9',
  visitNumbers: [],
  status: null,
  visitClass: null,
  types: [],
  start: null,
  end: null,
}

const ADMISSION: Visit = {
  resourceId: '1001',
  visitNumbers: [{ system: 'https://hospital-a.example/visit', value: 'V9001' }],
  status: 'in-progress',
  visitClass: {
    system: 'http://terminology.hl7.org/CodeSystem/v3-ActCode',
    code: 'IMP',
    display: 'inpatient encounter',
  },
  types: [],
  start: '2026-12-19T08:15:00-05:00',
  end: null,
}

function open(changes: Partial<PatientDetails> = {}) {
  return openApp(ADDRESS, (path) =>
    path.endsWith('/lab-reports')
      ? { reports: [], hasMore: false }
      : { patient: aPatient(), visits: [], hasMoreVisits: false, ...changes },
  )
}

async function cellsOf(visit: Visit) {
  open({ visits: [visit] })
  const [, row] = within(await screen.findByRole('table')).getAllByRole('row')
  return within(row!).getAllByRole('cell').map((cell) => cell.textContent)
}

describe('the patient', () => {
  test('is shown with demographics and record numbers, but not named in the title', async () => {
    open()

    expect(await screen.findByRole('heading', { name: 'Ada M Example' })).toBeVisible()
    expect(screen.getAllByRole('definition').map((value) => value.textContent)).toEqual([
      '17 May 1970',
      'female',
      '12345 from https://hospital-a.example/mrn',
      '1000',
    ])
    expect(document.title).toBe('Patient · CareBridge')
  })

  test('can have nothing but an ID', async () => {
    open({ patient: { resourceId: '1000', name: null, birthDate: null, gender: null, medicalRecordNumbers: [] } })

    expect(await screen.findByRole('heading', { name: 'Patient without a name' })).toBeVisible()
    expect(screen.getAllByText('Not recorded')).toHaveLength(2)
    expect(screen.getByText('None on the FHIR server.')).toBeVisible()
  })

  test('is forgotten when the operator leaves the page', async () => {
    const app = open()
    await screen.findByRole('heading', { name: 'Ada M Example' })
    expect(cached(app.queryClient)).toContain('Example')

    await app.router.navigate('/patients')

    await screen.findByRole('heading', { name: 'Patients' })
    await waitFor(() => expect(cached(app.queryClient)).not.toContain('Example'))
  })
})

describe('a visit', () => {
  test('is shown at the hospital’s own time', async () => {
    expect(await cellsOf(ADMISSION)).toEqual([
      '19 Dec 2026, 08:15:00 UTC−05:00',
      'Not recorded',
      'inpatient encounter',
      'Not recorded',
      'in-progress',
      'V9001 from https://hospital-a.example/visit',
    ])
    expect(screen.getByText(/the hospital’s own times/)).toBeVisible()
    expect(screen.getByText(/^Message times are shown in your time zone/)).toBeVisible()
  })

  test('shows a code without a text as the code', async () => {
    const cells = await cellsOf({
      ...ADMISSION,
      visitNumbers: [{ system: null, value: 'V1' }],
      visitClass: { system: null, code: 'AMB', display: null },
      types: [
        { text: 'Check-up', codes: [{ system: null, code: '1', display: 'Other text' }] },
        { text: null, codes: [{ system: null, code: '2', display: null }, { system: null, code: 'B', display: 'Follow-up' }] },
        { text: null, codes: [{ system: null, code: '3', display: null }] },
      ],
    })

    expect(cells.slice(2, 4)).toEqual(['AMB', 'Check-up; Follow-up; 3'])
    expect(cells.at(-1)).toBe('V1 from an unknown system')
  })

  test('can have nothing but an ID', async () => {
    expect(await cellsOf(NOTHING_KNOWN)).toEqual([...Array<string>(5).fill('Not recorded'), 'None'])
  })
})

test('says that there are more visits', async () => {
  open({ visits: [ADMISSION, NOTHING_KNOWN], hasMoreVisits: true })

  expect(await screen.findByText('The patient has more visits than these 2.')).toBeVisible()
})

describe('states', () => {
  test('says that it is loading', async () => {
    openApp(ADDRESS, () => new Promise(() => {}))
    expect(await screen.findByText('Loading the patient…')).toBeVisible()
  })

  test('says that there is no such patient, and leads to the search', async () => {
    openApp(ADDRESS, () => new Response(null, { status: 404 }))

    expect(await screen.findByRole('heading', { name: 'Patient not found' })).toBeVisible()
    expect(screen.getByRole('link', { name: 'Search for a patient' })).toHaveAttribute('href', '/patients')
  })

  test.each([
    ['the FHIR server is unavailable', () => new Response(null, { status: 503 }), 'CareBridge itself is running'],
    ['CareBridge cannot be reached', () => Promise.reject(new TypeError('Failed to fetch')), 'CareBridge could not be reached'],
  ])('says that %s', async (_, fail, explanation) => {
    openApp(ADDRESS, fail)
    expect(await screen.findByRole('alert')).toHaveTextContent(explanation)
  })
})

test.each([
  ['2019', '2019'],
  ['2019-03', 'Mar 2019'],
  ['2026-12-19', '19 Dec 2026'],
  ['2026-12-19T08:15:00-05:00', '19 Dec 2026, 08:15:00 UTC−05:00'],
  ['2026-12-19T23:59:59.5+05:30', '19 Dec 2026, 23:59:59.5 UTC+05:30'],
  ['2026-09-01T00:00:00Z', '1 Sept 2026, 00:00:00 UTC'],
  // Not FHIR, so it is left alone.
  ['19.12.2026', '19.12.2026'],
])('the recorded time %s is shown as %s', (recorded, shown) => {
  expect(formatRecorded(recorded)).toBe(shown)
})
