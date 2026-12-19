import type { ReactNode } from 'react'
import { Link } from 'react-router'

interface Props {
  title: string
  children: ReactNode
  /** Where to go from here. */
  next?: { address: string; label: string }
}

const MESSAGES = { address: '/messages', label: 'Go to all messages' }

export function NotFound({ title, children, next = MESSAGES }: Props) {
  return (
    <>
      <title>{`${title} · CareBridge`}</title>
      <h1>{title}</h1>
      <p>{children}</p>
      <p>
        <Link to={next.address}>{next.label}</Link>
      </p>
    </>
  )
}
