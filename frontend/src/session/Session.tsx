import { useQueryClient } from '@tanstack/react-query'
import { createContext, useCallback, useContext, useEffect, useMemo, useState } from 'react'
import { Outlet } from 'react-router'

import { type CurrentUser, fetchSession, logOut, onNotLoggedIn } from '../api'
import { Loading } from '../Refreshing'

/** Why nobody is logged in. It decides what the login page says. */
export type EndReason = 'expired' | 'idle' | 'logged-out'

export type SessionState =
  | { status: 'checking' }
  /** CareBridge could not be asked who is logged in. */
  | { status: 'unknown' }
  | { status: 'anonymous'; reason: EndReason | null }
  | { status: 'logged-in'; user: CurrentUser }

interface Session {
  state: SessionState
  loggedIn: (user: CurrentUser) => void
  /** Ends the session on the server too, unless it has ended there already. */
  end: (reason: EndReason) => void
}

const SessionContext = createContext<Session | null>(null)

export function useSession(): Session {
  const session = useContext(SessionContext)
  if (session === null) {
    throw new Error('useSession needs a SessionRoot above it')
  }
  return session
}

/** The user who is logged in. Only for screens that cannot be reached without a login. */
export function useUser(): CurrentUser {
  const { state } = useSession()
  if (state.status !== 'logged-in') {
    throw new Error('Nobody is logged in')
  }
  return state.user
}

/**
 * Asks CareBridge once who is logged in, and keeps the answer for every screen. When the session ends, for whatever
 * reason, everything that was loaded is dropped, patient data included, before the login page appears.
 */
export function SessionRoot() {
  const queryClient = useQueryClient()
  const [state, setState] = useState<SessionState>({ status: 'checking' })

  const forget = useCallback(
    (reason: EndReason) => {
      // Stops polling too, because nothing is left to refresh.
      queryClient.clear()
      setState({ status: 'anonymous', reason })
    },
    [queryClient],
  )

  useEffect(() => {
    const controller = new AbortController()
    fetchSession(controller.signal).then(
      (user) => setState(user ? { status: 'logged-in', user } : { status: 'anonymous', reason: null }),
      () => {
        if (!controller.signal.aborted) {
          setState({ status: 'unknown' })
        }
      },
    )
    return () => controller.abort()
  }, [])

  // Once more after the screens are gone, because one that was still open may have loaded something again.
  const anonymous = state.status === 'anonymous'
  useEffect(() => {
    if (anonymous) {
      queryClient.clear()
    }
  }, [anonymous, queryClient])

  useEffect(() => {
    onNotLoggedIn(() => forget('expired'))
    return () => onNotLoggedIn(() => {})
  }, [forget])

  const session = useMemo<Session>(
    () => ({
      state,
      loggedIn: (user) => setState({ status: 'logged-in', user }),
      end: (reason) => {
        forget(reason)
        if (reason !== 'expired') {
          // The screen is cleared at once. A server that does not answer cannot keep the data on it.
          void logOut().catch(() => {})
        }
      },
    }),
    [state, forget],
  )

  if (state.status === 'checking') {
    return <Loading what="CareBridge" />
  }
  if (state.status === 'unknown') {
    return (
      <p className="notice notice-error" role="alert">
        <strong>CareBridge could not be reached.</strong> Load the page again in a moment.
      </p>
    )
  }
  return (
    <SessionContext value={session}>
      <Outlet />
    </SessionContext>
  )
}
