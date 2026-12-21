import { type FormEvent, useId, useRef, useState } from 'react'
import { Navigate, useLocation } from 'react-router'

import { logIn } from '../api'
import { type EndReason, useSession } from './Session'

const WHY: Record<EndReason, string> = {
  expired: 'Your session has ended. Log in again to go on.',
  idle: 'You were logged out because nothing happened on this page for a while. Log in again to go on.',
  'logged-out': 'You have logged out.',
}

type Problem = 'refused' | 'unreachable' | null

/** Where the user was when the session ended. An address of the UI, never one of the API. */
function returnAddress(state: unknown): string {
  const from = (state as { from?: unknown } | null)?.from
  return typeof from === 'string' && from.startsWith('/') && !from.startsWith('//') ? from : '/messages'
}

export function LoginPage() {
  const { state, loggedIn } = useSession()
  const location = useLocation()
  const [problem, setProblem] = useState<Problem>(null)
  const [sending, setSending] = useState(false)
  const password = useRef<HTMLInputElement>(null)
  const errorId = useId()

  if (state.status === 'logged-in') {
    return <Navigate to={returnAddress(location.state)} replace />
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (sending) {
      return
    }
    const form = new FormData(event.currentTarget)
    setSending(true)
    setProblem(null)
    try {
      const answer = await logIn(String(form.get('username')), String(form.get('password')))
      if (answer.kind === 'logged-in') {
        loggedIn(answer.user)
        return
      }
      setProblem('refused')
    } catch {
      setProblem('unreachable')
    } finally {
      setSending(false)
    }
    // The password is not kept, also not in the field.
    if (password.current) {
      password.current.value = ''
      password.current.focus()
    }
  }

  const reason = state.status === 'anonymous' ? state.reason : null
  return (
    <>
      <title>Log in · CareBridge</title>
      <p className="synthetic-note">
        <strong>Synthetic data only.</strong> Every patient is invented. Never send real patient data here.
      </p>
      <header className="site-header">
        <span className="brand">CareBridge</span>
      </header>
      <main className="login">
        <h1>Log in</h1>
        {reason && (
          <p className="notice notice-warning" role="status">
            {WHY[reason]}
          </p>
        )}
        <form onSubmit={(event) => void submit(event)} aria-describedby={problem ? errorId : undefined}>
          <label>
            User name
            <input
              name="username"
              autoComplete="username"
              autoCapitalize="none"
              spellCheck={false}
              required
            />
          </label>
          <label>
            Password
            <input ref={password} name="password" type="password" autoComplete="current-password" required />
          </label>
          {/* Not "disabled", which would take the focus away. */}
          <button type="submit" aria-disabled={sending}>
            {sending ? 'Logging in…' : 'Log in'}
          </button>
          <div id={errorId} role="alert">
            {problem === 'refused' && (
              <p className="notice notice-error">
                <strong>The user name or password is wrong.</strong> Ask whoever manages CareBridge if you have
                forgotten your password.
              </p>
            )}
            {problem === 'unreachable' && (
              <p className="notice notice-error">
                <strong>CareBridge could not be reached.</strong> Try again in a moment.
              </p>
            )}
          </div>
        </form>
      </main>
    </>
  )
}
