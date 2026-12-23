import { useEffect, useRef } from 'react'
import { Navigate, NavLink, Outlet, ScrollRestoration, useLocation } from 'react-router'

import type { CurrentUser } from './api'
import { ROLES } from './session/roles'
import { useSession } from './session/Session'
import { useIdleLogout } from './session/useIdleLogout'
import { timeZone } from './time'

/** Every screen but the login. Nobody sees them without logging in first. */
export function Layout() {
  const { state } = useSession()
  const { pathname, search } = useLocation()
  if (state.status !== 'logged-in') {
    // After a logout there is nothing to return to. The address holds no names or record numbers (ADR 13).
    const from = state.status === 'anonymous' && state.reason === 'logged-out' ? null : { from: pathname + search }
    return <Navigate to="/login" replace state={from} />
  }
  return <Frame user={state.user} />
}

function Frame({ user }: { user: CurrentUser }) {
  const { end } = useSession()
  const main = useRef<HTMLElement>(null)
  const { pathname } = useLocation()
  const shownPath = useRef(pathname)
  useIdleLogout(user.idleTimeoutSeconds, () => end('idle'))

  // The link that was followed is gone, so keyboard and screen reader users would start at the top again.
  useEffect(() => {
    if (shownPath.current !== pathname) {
      shownPath.current = pathname
      main.current?.focus({ preventScroll: true })
    }
  }, [pathname])

  return (
    <>
      <p className="synthetic-note">
        <strong>Synthetic data only.</strong> Every patient is invented. Never send real patient data here.
      </p>
      <header className="site-header">
        <span className="brand">CareBridge</span>
        <nav aria-label="Main">
          <NavLink to="/overview">Overview</NavLink>
          <NavLink to="/messages">Messages</NavLink>
          {user.role === 'SUPERVISOR' && (
            <>
              <NavLink to="/patients">Patients</NavLink>
              <NavLink to="/audit">Audit trail</NavLink>
            </>
          )}
        </nav>
        <div className="account">
          <span>
            {user.userName} <span className="role">{ROLES[user.role]}</span>
          </span>
          <button type="button" onClick={() => end('logged-out')}>
            Log out
          </button>
        </div>
      </header>
      <main ref={main} tabIndex={-1}>
        <Outlet />
      </main>
      <footer className="site-footer">Message times are shown in your time zone, {timeZone}.</footer>
      <ScrollRestoration />
    </>
  )
}
