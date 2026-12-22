import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import type { PatientAddress, PatientContact, PatientDetails, PatientSummary, Visit } from '../api'
import { type Answer, aPatient, cached, OPERATOR, openApp } from '../test/app'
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
      : { patient: aPatient(), addresses: [], contacts: [], visits: [], hasMoreVisits: false, ...changes },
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
      'Not recorded',
      'Not recorded',
      '12345 from https://hospital-a.example/mrn',
      '1000',
    ])
    expect(document.title).toBe('Patient · CareBridge')
  })

  test('can have nothing but an ID', async () => {
    open({ patient: aPatient({ name: null, birthDate: null, gender: null, medicalRecordNumbers: [] }) })

    expect(await screen.findByRole('heading', { name: 'Patient without a name' })).toBeVisible()
    expect(screen.getAllByText('Not recorded')).toHaveLength(4)
    expect(screen.getByText('None on the FHIR server.')).toBeVisible()
  })

  test('can have a gender that nobody knows', async () => {
    open({ patient: aPatient({ gender: 'unknown' }) })

    expect(await screen.findByText('Unknown')).toHaveClass('unknown')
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

const HOME: PatientAddress = {
  use: 'home',
  type: null,
  lines: ['12 Example Street', 'Apt 4', 'Exampletown NY 99999', 'USA'],
  from: null,
  until: null,
}

const PHONE: PatientContact = { system: 'phone', use: 'home', value: '+1 212 5550100', from: null, until: null }

/** Each entry in the list after this heading, as text. */
function entriesOf(heading: string) {
  return within(screen.getByText(heading).nextElementSibling as HTMLElement)
    .getAllByRole('listitem')
    .map((entry) => entry.textContent)
}

describe('where to reach the patient', () => {
  test('is shown with what each address is for', async () => {
    open({
      addresses: [
        HOME,
        { ...HOME, use: null, type: 'postal', lines: ['PO Box 9'] },
        { ...HOME, use: 'old', lines: ['1 Former Street'], from: '2019', until: '2026-12-01' },
      ],
    })

    await screen.findByRole('heading', { name: 'Ada M Example' })
    expect(entriesOf('Address')).toEqual([
      'Home address12 Example Street\nApt 4\nExampletown NY 99999\nUSA',
      'Address, for mail onlyPO Box 9',
      'Old address from 2019 until 1 Dec 20261 Former Street',
    ])
  })

  test('is shown with what each number is', async () => {
    open({
      contacts: [
        PHONE,
        { ...PHONE, use: 'mobile', value: '+1 212 5550102' },
        { ...PHONE, system: 'email', use: null, value: 'ada@example.com' },
        { ...PHONE, system: 'fax', use: 'work', until: '2026' },
        // Another system may leave out the system, or use a code of its own.
        { ...PHONE, system: null, use: 'holiday' },
        { ...PHONE, system: 'other', use: 'old' },
      ],
    })

    await screen.findByRole('heading', { name: 'Ada M Example' })
    expect(entriesOf('Phone and email')).toEqual([
      'Home phone +1 212 5550100',
      'Mobile phone +1 212 5550102',
      'Email ada@example.com',
      'Work fax until 2026 +1 212 5550100',
      'Holiday contact +1 212 5550100',
      'Old contact +1 212 5550100',
    ])
    // A link would put the value into an address, or hand it to another program.
    expect(document.querySelector('a[href*="555"], a[href*="ada@"]')).toBeNull()
  })

  test('is not even asked for if an operator opens the page', async () => {
    const { requests } = openApp(ADDRESS, () => new Response(null, { status: 403 }), { user: OPERATOR })

    expect(await screen.findByRole('heading', { name: 'For supervisors only' })).toBeVisible()
    expect(requests).not.toContain('/api/patients/1000')
  })
})

/** Several patients, by their IDs. Nobody else exists. */
function serve(...patients: PatientSummary[]): Answer {
  return (path) => {
    if (path.endsWith('/lab-reports')) {
      return { reports: [], hasMore: false }
    }
    const patient = patients.find(({ resourceId }) => path === `/api/patients/${resourceId}`)
    return patient ? { patient, addresses: [], contacts: [], visits: [], hasMoreVisits: false } : new Response(null, { status: 404 })
  }
}

const REPLACED = 'This is an old record that was replaced. Do not use it any more.'

describe('a merge', () => {
  test('makes the old record say first that it was replaced, and by which one', async () => {
    const { user } = openApp(
      '/patients/1002',
      serve(aPatient({ resourceId: '1002', name: 'Old', replaced: true, replacedBy: ['1000'] }), aPatient()),
    )

    expect(await screen.findByText(REPLACED)).toBeVisible()
    const heading = screen.getByRole('heading', { name: 'Old' })
    expect(heading.nextElementSibling).toHaveTextContent(REPLACED)
    // Nobody must believe that this person has none.
    expect(await screen.findAllByText(/^None in this old record. That does not mean that the person has none/)).toHaveLength(2)
    expect(screen.queryByText('None on the FHIR server.')).not.toBeInTheDocument()

    await user.click(screen.getByRole('link', { name: 'Open the record that replaced it' }))

    expect(await screen.findByRole('heading', { name: 'Ada M Example' })).toBeVisible()
    expect(screen.queryByText(REPLACED)).not.toBeInTheDocument()
    expect(screen.getByText('None on the FHIR server.')).toBeVisible()
  })

  test('leaves the current number and the retired ones on the record that stays', async () => {
    open({ patient: aPatient({ retiredRecordNumbers: [{ system: 'https://hospital-a.example/mrn', value: '67890' }] }) })

    const current = await screen.findByText('Record numbers')
    expect(current.nextElementSibling).toHaveTextContent(/^12345 from \S+$/)
    expect(screen.getByText('Retired record numbers').nextElementSibling).toHaveTextContent(/^67890 from \S+$/)
  })

  test('that another system wrote can lead in a circle, which is shown step by step', async () => {
    const { user, requests } = openApp(
      '/patients/1',
      serve(
        aPatient({ resourceId: '1', name: 'One', replaced: true, replacedBy: ['2'] }),
        aPatient({ resourceId: '2', name: 'Two', replaced: true, replacedBy: ['1'] }),
      ),
    )
    await screen.findByRole('heading', { name: 'One' })
    expect(requests).not.toContain('/api/patients/2')

    await user.click(screen.getByRole('link', { name: 'Open the record that replaced it' }))

    expect(await screen.findByRole('heading', { name: 'Two' })).toBeVisible()
    expect(screen.getByRole('link', { name: 'Open the record that replaced it' })).toHaveAttribute('href', '/patients/1')
  })

  test('can name a record that does not exist', async () => {
    const { user } = openApp('/patients/1', serve(aPatient({ resourceId: '1', replaced: true, replacedBy: ['gone'] })))

    await user.click(await screen.findByRole('link', { name: 'Open the record that replaced it' }))

    expect(await screen.findByRole('heading', { name: 'Patient not found' })).toBeVisible()
  })

  test.each([
    [[], 0],
    [['1000', '2000'], 2],
  ])('can name %j as the new record', async (replacedBy, links) => {
    openApp('/patients/1', serve(aPatient({ resourceId: '1', replaced: true, replacedBy })))

    expect(await screen.findByText(REPLACED)).toBeVisible()
    expect(screen.queryAllByRole('link', { name: 'Open the record that replaced it' })).toHaveLength(links)
    expect(screen.queryAllByText(/does not say which record that is/)).toHaveLength(links === 0 ? 1 : 0)
  })
})

describe('a visit', () => {
  test.each([
    ['cancelled', true],
    ['entered-in-error', true],
    ['in-progress', false],
    ['finished', false],
  ])('that is %s stands out: %s', async (status, standsOut) => {
    open({ visits: [{ ...ADMISSION, status }] })

    expect((await screen.findByText(status)).classList.contains('badge')).toBe(standsOut)
  })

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
