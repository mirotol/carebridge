import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, test, vi } from 'vitest'

import type { InboundMessage } from '../api'
import { aMessage, anAttempt, anOverview, type Answer, aPatient, cached, OPERATOR, openApp, SUPERVISOR } from '../test/app'

const MESSAGE = aMessage()
const MESSAGE_ADDRESS = `/messages/${MESSAGE.id}`
const PASSWORD = 'correct horse battery staple'

/** One message, its patient and the patient's page. */
function serve(message: InboundMessage = MESSAGE): Answer {
  return (path) => {
    if (path.startsWith('/api/messages?')) {
      return { messages: [message], nextCursor: null }
    }
    if (path === '/api/overview') {
      return anOverview()
    }
    if (path.endsWith('/attempts')) {
      return [anAttempt()]
    }
    if (path.endsWith('/patients')) {
      return [aPatient()]
    }
    if (path.endsWith('/payload')) {
      return new Response('MSH|^~\\&|ADT1\rPID|1||12345^^^HOSP_A^MR||Example^Ada', {
        headers: { 'Content-Type': 'text/plain' },
      })
    }
    if (path.endsWith('/lab-reports')) {
      return { reports: [], hasMore: false }
    }
    if (path.startsWith('/api/patients/')) {
      return { patient: aPatient(), addresses: [], contacts: [], visits: [], hasMoreVisits: false }
    }
    return message
  }
}

async function logIn(app: ReturnType<typeof openApp>, userName: string, password: string) {
  await app.user.type(await screen.findByLabelText('User name'), userName)
  await app.user.type(screen.getByLabelText('Password'), password)
  await app.user.click(screen.getByRole('button', { name: 'Log in' }))
}

/** What the browser could keep after the session: nothing with a name or a record number. */
function expectNoPatientDataLeft(app: ReturnType<typeof openApp>) {
  expect(app.queryClient.getQueryCache().getAll()).toEqual([])
  expect(cached(app.queryClient)).not.toContain('Ada M Example')
  expect(document.body).not.toHaveTextContent('Ada M Example')
  expect(document.title).not.toContain('Ada')
  expect(app.router.state.location.pathname).toBe('/login')
  expect(localStorage).toHaveLength(0)
  expect(sessionStorage).toHaveLength(0)
}

describe('the login', () => {
  test('is shown instead of any screen, and nothing else is asked for', async () => {
    const app = openApp(MESSAGE_ADDRESS, serve(), { user: null })

    expect(await screen.findByRole('heading', { name: 'Log in' })).toBeVisible()
    expect(document.title).toBe('Log in · CareBridge')
    expect(app.requests).toEqual([])
    expect(screen.queryByRole('status')).not.toBeInTheDocument()
  })

  test('leads back to the screen that was asked for', async () => {
    const app = openApp(MESSAGE_ADDRESS, serve(), { user: null })
    app.server.login = (body) =>
      body.get('username') === 'sam' && body.get('password') === PASSWORD ? SUPERVISOR : null

    await logIn(app, 'sam', PASSWORD)

    expect(await screen.findByRole('heading', { name: 'Message MSG00001' })).toBeVisible()
    expect(app.router.state.location.pathname).toBe(MESSAGE_ADDRESS)
    expect(screen.getByText('sam')).toBeVisible()
    expect(screen.getByText('Supervisor')).toBeVisible()
  })

  test('sends the CSRF token, and asks for a new one afterwards', async () => {
    const app = openApp('/messages', serve(), { user: null })
    app.server.login = () => SUPERVISOR

    await logIn(app, 'sam', PASSWORD)
    await screen.findByRole('heading', { name: 'Messages' })

    const login = app.sessionRequests.find((request) => request.path === '/api/login')
    // The token from the cookie that the first /api/session set.
    expect(login?.csrfHeader).toBe('token-1')
    expect(login?.method).toBe('POST')
    expect(new URLSearchParams(login?.body ?? '').get('username')).toBe('sam')
    // The login threw the token away. The next request got the next one.
    const afterLogin = app.sessionRequests.slice(app.sessionRequests.indexOf(login!) + 1)
    expect(afterLogin.map((request) => request.path)).toEqual(['/api/session'])
    expect(document.cookie).toContain('XSRF-TOKEN=token-2')
  })

  test('says only that the name or the password is wrong, and forgets the password', async () => {
    const app = openApp('/messages', serve(), { user: null })

    await logIn(app, 'sam', 'not the password')

    expect(await screen.findByRole('alert')).toHaveTextContent('The user name or password is wrong.')
    expect(screen.getByLabelText('Password')).toHaveValue('')
    expect(screen.getByLabelText('Password')).toHaveFocus()
    expect(screen.getByLabelText('User name')).toHaveValue('sam')
    expect(app.router.state.location.pathname).toBe('/login')
  })

  test('says so when CareBridge cannot be reached', async () => {
    const app = openApp('/messages', serve(), { user: null })
    app.server.login = () => {
      throw new Error('connection refused')
    }

    await logIn(app, 'sam', PASSWORD)

    expect(await screen.findByRole('alert')).toHaveTextContent('CareBridge could not be reached.')
  })

  test('keeps the password field a password field', async () => {
    openApp('/messages', serve(), { user: null })

    const password = await screen.findByLabelText('Password')
    expect(password).toHaveAttribute('type', 'password')
    expect(password).toHaveAttribute('autocomplete', 'current-password')
    expect(screen.getByLabelText('User name')).toHaveAttribute('autocomplete', 'username')
  })
})

describe('the logout', () => {
  test('ends the session on the server, drops all data and asks for a new CSRF token', async () => {
    const app = openApp(MESSAGE_ADDRESS, serve())
    await app.user.click(await screen.findByRole('button', { name: 'Find patient' }))
    expect(await screen.findByRole('link', { name: 'Ada M Example' })).toBeVisible()
    const tokenBefore = document.cookie

    await app.user.click(screen.getByRole('button', { name: 'Log out' }))

    expect(await screen.findByText('You have logged out.')).toBeVisible()
    const logout = app.sessionRequests.find((request) => request.path === '/api/logout')
    expect(logout?.method).toBe('POST')
    expect(logout?.csrfHeader).toBe(tokenBefore.replace('XSRF-TOKEN=', ''))
    await waitFor(() => expect(app.sessionRequests.at(-1)?.path).toBe('/api/session'))
    expect(document.cookie).toMatch(/XSRF-TOKEN=token-\d/)
    expect(document.cookie).not.toBe(tokenBefore)
    expectNoPatientDataLeft(app)
  })

  test('does not lead back to where the user was', async () => {
    const app = openApp(MESSAGE_ADDRESS, serve())
    await app.user.click(await screen.findByRole('button', { name: 'Log out' }))
    await screen.findByText('You have logged out.')
    app.server.login = () => SUPERVISOR

    await logIn(app, 'sam', PASSWORD)

    expect(await screen.findByRole('heading', { name: 'Overview' })).toBeVisible()
  })
})

describe('a session that ends', () => {
  test('on the server takes the user to the login, without the patient on the screen', async () => {
    const app = openApp('/patients/1000', serve())
    expect(await screen.findByRole('heading', { name: 'Ada M Example' })).toBeVisible()

    app.server.user = null
    app.server.answer = () => new Response(null, { status: 401 })
    // Patient pages are not refreshed by themselves, so the next thing the user does finds out.
    await app.user.click(screen.getByRole('link', { name: 'Messages' }))

    expect(await screen.findByText(/Your session has ended/)).toBeVisible()
    expectNoPatientDataLeft(app)
  })

  test('while polling takes the user back to the same screen after the next login', async () => {
    const app = openApp('/messages?show=needs-attention', serve())
    await screen.findByRole('link', { name: 'MSG00001' })

    app.server.user = null
    app.server.answer = () => new Response(null, { status: 401 })
    await act(() => vi.advanceTimersByTimeAsync(5_100))
    expect(await screen.findByText(/Your session has ended/)).toBeVisible()

    app.server.answer = serve()
    app.server.login = () => OPERATOR
    await logIn(app, 'olivia', PASSWORD)

    expect(await screen.findByRole('link', { name: 'MSG00001' })).toBeVisible()
    expect(app.router.state.location.search).toBe('?show=needs-attention')
  })

  test('after a time without activity logs out, even though the page keeps polling', async () => {
    const app = openApp('/messages', serve())
    await screen.findByRole('link', { name: 'MSG00001' })

    await act(() => vi.advanceTimersByTimeAsync(800_000))
    expect(screen.queryByText(/nothing happened on this page/)).not.toBeInTheDocument()
    await act(() => vi.advanceTimersByTimeAsync(110_000))

    expect(await screen.findByText(/nothing happened on this page for a while/)).toBeVisible()
    expect(app.sessionRequests.some((request) => request.path === '/api/logout')).toBe(true)
    expectNoPatientDataLeft(app)
  })

  test('does not end while the user does something', async () => {
    openApp('/messages', serve())
    await screen.findByRole('link', { name: 'MSG00001' })

    await act(() => vi.advanceTimersByTimeAsync(800_000))
    fireEvent.keyDown(window, { key: 'Tab' })
    await act(() => vi.advanceTimersByTimeAsync(800_000))

    expect(screen.getByRole('link', { name: 'MSG00001' })).toBeVisible()
  })
})

describe('an operator', () => {
  test('is not offered the patient screens', async () => {
    openApp('/messages', serve(), { user: OPERATOR })

    const navigation = within(await screen.findByRole('navigation', { name: 'Main' }))
    expect(navigation.getByRole('link', { name: 'Messages' })).toBeVisible()
    expect(navigation.queryByRole('link', { name: 'Patients' })).not.toBeInTheDocument()
    expect(screen.getByText('Operator')).toBeVisible()
  })

  test('sees a message without the original and without its patient', async () => {
    const app = openApp(MESSAGE_ADDRESS, serve(aMessage({ status: 'FAILED' })), { user: OPERATOR })

    expect(await screen.findByRole('heading', { name: 'Message MSG00001' })).toBeVisible()
    expect(screen.getByRole('button', { name: 'Try again now' })).toBeVisible()
    expect(screen.queryByRole('button', { name: 'Show original' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Find patient' })).not.toBeInTheDocument()
    expect(screen.getByText(/shown only to supervisors/)).toBeVisible()
    expect(app.requests.filter((path) => path.endsWith('/payload') || path.endsWith('/patients'))).toEqual([])
  })

  test.each(['/patients', '/patients/1000'])('is told that %s is for supervisors, and nothing is loaded', async (address) => {
    const app = openApp(address, serve(), { user: OPERATOR })

    expect(await screen.findByRole('heading', { name: 'For supervisors only' })).toBeVisible()
    expect(app.requests).toEqual([])
  })

  test('sends the CSRF token with a retry', async () => {
    const app = openApp(MESSAGE_ADDRESS, serve(aMessage({ status: 'FAILED' })), { user: OPERATOR })

    await app.user.click(await screen.findByRole('button', { name: 'Try again now' }))

    await waitFor(() => expect(app.writes).toHaveLength(1))
    expect(app.writes[0]?.path).toBe(`/api/messages/${MESSAGE.id}/retry`)
    expect(app.writes[0]?.csrfHeader).toBe('token-1')
  })
})

describe('a refusal with 403', () => {
  test('of a retry says that nothing was tried, and why', async () => {
    const failed = aMessage({ status: 'FAILED' })
    const app = openApp(MESSAGE_ADDRESS, (path, method) =>
      method === 'POST'
        ? Response.json({ detail: 'The request has no valid CSRF token. Load the page again' }, { status: 403 })
        : serve(failed)(path, method),
    )

    await app.user.click(await screen.findByRole('button', { name: 'Try again now' }))

    const result = within(screen.getByRole('region', { name: 'Retry' })).getByRole('status')
    await waitFor(() => expect(result).toHaveTextContent('did not accept the request, so nothing was tried'))
    expect(result).toHaveTextContent('The request has no valid CSRF token. Load the page again.')
  })

  test('of a patient lookup says that the role does not allow it', async () => {
    const app = openApp(MESSAGE_ADDRESS, (path, method) =>
      path.endsWith('/patients') ? new Response(null, { status: 403 }) : serve()(path, method),
    )

    await app.user.click(await screen.findByRole('button', { name: 'Find patient' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('does not allow this for your role')
  })
})
