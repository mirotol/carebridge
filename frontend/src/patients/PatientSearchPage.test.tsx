import { screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test } from 'vitest'

import { type Answer, aPatient, cached, openApp } from '../test/app'

const ADA = { patients: [aPatient()], hasMore: false }

/** Finds these patients, and shows the first one of them without visits and lab results. */
function serve(matches: { patients: ReturnType<typeof aPatient>[]; hasMore: boolean }): Answer {
  return (path) => {
    if (path.endsWith('/lab-reports')) {
      return { reports: [], hasMore: false }
    }
    return path.startsWith('/api/patients?')
      ? matches
      : { patient: matches.patients[0], addresses: [], contacts: [], visits: [], hasMoreVisits: false }
  }
}

async function searchByName(app: ReturnType<typeof openApp>, name: string) {
  await app.user.type(await screen.findByRole('textbox', { name: 'Family name' }), `${name}{Enter}`)
}

describe('the search', () => {
  test('by name asks for what was typed, and asks nothing before that', async () => {
    const app = openApp('/patients', serve(ADA))
    await screen.findByRole('heading', { name: 'Patients' })
    expect(app.requests).toEqual([])

    await searchByName(app, ' Exa ')

    expect(await screen.findByText('1 patient matches.')).toBeVisible()
    expect(app.requests).toEqual(['/api/patients?family=Exa'])
    const [, row] = screen.getAllByRole('row')
    expect(row).toHaveTextContent('17 May 1970')
    expect(row).toHaveTextContent('12345 from https://hospital-a.example/mrn')
    expect(within(row!).getByRole('link', { name: 'Ada M Example' })).toHaveAttribute('href', '/patients/1000')
  })

  test('by number needs the system as well', async () => {
    const app = openApp('/patients', serve(ADA))
    await app.user.click(await screen.findByRole('radio', { name: 'Record number' }))
    expect(screen.getByText(/Two hospitals can give the same number to different people/)).toBeVisible()

    await app.user.type(screen.getByRole('textbox', { name: 'Number' }), '12345{Enter}')
    expect(app.requests).toEqual([])
    await app.user.type(screen.getByRole('textbox', { name: 'Assigned by' }), 'https://hospital-a.example/mrn{Enter}')

    await screen.findByText('1 patient matches.')
    expect(app.requests).toEqual([`/api/patients?identifier=${encodeURIComponent('https://hospital-a.example/mrn|12345')}`])
  })

  test('asks nothing if only spaces were typed', async () => {
    const app = openApp('/patients', serve(ADA))
    await searchByName(app, '   ')
    expect(app.requests).toEqual([])
  })

  test('can be repeated', async () => {
    const app = openApp('/patients', serve({ patients: [], hasMore: false }))
    await searchByName(app, 'Exa')
    expect(await screen.findByText('Nobody on the FHIR server has a family name that starts with “Exa”.')).toBeVisible()

    app.server.answer = serve(ADA)
    await app.user.click(screen.getByRole('button', { name: 'Search' }))

    expect(await screen.findByText('1 patient matches.')).toBeVisible()
  })
})

describe('the results', () => {
  test('say that there are more, without giving a total', async () => {
    const patients = Array.from({ length: 50 }, (_, index) => aPatient({ resourceId: `${index}` }))
    const app = openApp('/patients', serve({ patients, hasMore: true }))

    await searchByName(app, 'E')

    expect(await screen.findByText('More than 50 patients match.')).toBeVisible()
    expect(screen.getByRole('status')).toHaveTextContent('Refine the search')
    expect(screen.queryByText('50 patients match.')).not.toBeInTheDocument()
  })

  test('mark a record that was replaced, and do not count it as one more person', async () => {
    const survivor = aPatient({ retiredRecordNumbers: [{ system: 'https://hospital-a.example/mrn', value: '67890' }] })
    const old = aPatient({ resourceId: '1002', replaced: true, replacedBy: ['1000'] })
    const app = openApp('/patients', serve({ patients: [survivor, old], hasMore: false }))

    await searchByName(app, 'E')

    expect(await screen.findByRole('status')).toHaveTextContent(
      '2 patients match. One of them is an old record that was replaced.',
    )
    const [, first, second] = screen.getAllByRole('row')
    expect(first).toHaveTextContent('Retired: 67890 from https://hospital-a.example/mrn')
    expect(first).not.toHaveTextContent('Replaced')
    expect(second).toHaveTextContent('Replaced, do not use')
    // Somebody may be looking for it.
    expect(within(second!).getByRole('link', { name: 'Ada M Example' })).toHaveAttribute('href', '/patients/1002')
  })

  test('can be nothing but an old record, for example by a maiden name', async () => {
    const app = openApp('/patients', serve({ patients: [aPatient({ replaced: true })], hasMore: false }))

    await searchByName(app, 'E')

    expect(await screen.findByRole('status')).toHaveTextContent('1 patient matches. It is an old record that was replaced.')
  })

  test('show what is missing instead of leaving it out', async () => {
    const sparse = aPatient({ name: null, birthDate: null, gender: null, medicalRecordNumbers: [] })
    const app = openApp('/patients', serve({ patients: [sparse], hasMore: false }))

    await searchByName(app, 'E')

    expect(await screen.findByRole('link', { name: 'No name recorded' })).toBeVisible()
    const [, row] = screen.getAllByRole('row')
    expect(within(row!).getAllByText('Not recorded')).toHaveLength(2)
    expect(within(row!).getByText('None')).toBeVisible()
  })

  test('show an old record without a name and with an unknown gender', async () => {
    const old = aPatient({ name: null, gender: 'unknown', replaced: true })
    const app = openApp('/patients', serve({ patients: [old], hasMore: false }))

    await searchByName(app, 'E')

    const [, row] = await screen.findAllByRole('row')
    expect(row).toHaveTextContent('No name recorded Replaced, do not use')
    expect(within(row!).getByText('Unknown')).toHaveClass('unknown')
  })

  test.each([
    ['the FHIR server is unavailable', () => new Response(null, { status: 503 }), 'CareBridge itself is running'],
    ['CareBridge cannot be reached', () => Promise.reject(new TypeError('Failed to fetch')), 'CareBridge could not be reached'],
  ])('say that %s, and can be loaded again', async (_, fail, explanation) => {
    const app = openApp('/patients', fail)
    await searchByName(app, 'Exa')
    expect(await screen.findByRole('alert')).toHaveTextContent(explanation)

    app.server.answer = serve(ADA)
    await app.user.click(screen.getByRole('button', { name: 'Try again' }))

    expect(await screen.findByText('1 patient matches.')).toBeVisible()
  })
})

describe('the way back from a patient', () => {
  test('shows the search and its results, which were neither kept nor put in the address', async () => {
    const app = openApp('/patients', serve(ADA))
    await searchByName(app, 'Exa')
    await app.user.click(await screen.findByRole('link', { name: 'Ada M Example' }))

    expect(await screen.findByRole('heading', { name: 'Ada M Example' })).toBeVisible()
    await waitFor(() => expect(cached(app.queryClient)).not.toContain('"patients"'))
    expect(app.router.state.location).toMatchObject({ pathname: '/patients/1000', search: '', state: null })

    await app.router.navigate(-1)

    expect(await screen.findByRole('textbox', { name: 'Family name' })).toHaveValue('Exa')
    expect(await screen.findByText('1 patient matches.')).toBeVisible()
    expect(app.router.state.location).toMatchObject({ pathname: '/patients', search: '', state: null })
  })

  test('also works for a search by number', async () => {
    const app = openApp('/patients', serve(ADA))
    await app.user.click(await screen.findByRole('radio', { name: 'Record number' }))
    await app.user.type(screen.getByRole('textbox', { name: 'Assigned by' }), 'https://hospital-a.example/mrn')
    await app.user.type(screen.getByRole('textbox', { name: 'Number' }), '12345{Enter}')
    await app.user.click(await screen.findByRole('link', { name: 'Ada M Example' }))
    await screen.findByRole('heading', { name: 'Ada M Example' })

    await app.router.navigate(-1)

    expect(await screen.findByRole('textbox', { name: 'Number' })).toHaveValue('12345')
    expect(screen.getByRole('textbox', { name: 'Assigned by' })).toHaveValue('https://hospital-a.example/mrn')
    expect(await screen.findByText('1 patient matches.')).toBeVisible()
  })

  test('is forgotten once the operator has left the patient screens', async () => {
    const app = openApp('/patients', serve(ADA))
    await searchByName(app, 'Exa')
    await screen.findByText('1 patient matches.')

    app.server.answer = () => ({ messages: [], nextCursor: null })
    await app.user.click(screen.getByRole('link', { name: 'Messages' }))
    await screen.findByRole('heading', { name: 'Messages' })
    await waitFor(() => expect(cached(app.queryClient)).not.toContain('Exa'))
    await app.user.click(screen.getByRole('link', { name: 'Patients' }))

    expect(await screen.findByRole('textbox', { name: 'Family name' })).toHaveValue('')
  })
})
