import { useEffect, useRef } from 'react'
import { NavLink, Outlet, ScrollRestoration, useLocation } from 'react-router'

import { timeZone } from './time'

export function Layout() {
  const main = useRef<HTMLElement>(null)
  const { pathname } = useLocation()
  const shownPath = useRef(pathname)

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
          <NavLink to="/messages">Messages</NavLink>
          <NavLink to="/patients">Patients</NavLink>
        </nav>
      </header>
      <main ref={main} tabIndex={-1}>
        <Outlet />
      </main>
      <footer className="site-footer">Message times are shown in your time zone, {timeZone}.</footer>
      <ScrollRestoration />
    </>
  )
}
