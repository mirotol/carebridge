import type { ReactNode } from 'react'
import { Link } from 'react-router'

export function NotFound({ title, children }: { title: string; children: ReactNode }) {
  return (
    <>
      <title>{`${title} · CareBridge`}</title>
      <h1>{title}</h1>
      <p>{children}</p>
      <p>
        <Link to="/messages">Go to all messages</Link>
      </p>
    </>
  )
}
