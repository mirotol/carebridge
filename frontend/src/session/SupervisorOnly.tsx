import { Outlet } from 'react-router'

import { NotFound } from '../NotFound'
import { useUser } from './Session'

/**
 * Patient data and the audit trail are for supervisors (ADR 13, ADR 20 and ADR 22). The server refuses them anyway, so
 * this only explains.
 */
export function SupervisorOnly({
  explanation = 'Patients and their data are shown only to supervisors. You are logged in as an operator.',
}: {
  explanation?: string
}) {
  const user = useUser()
  if (user.role !== 'SUPERVISOR') {
    return (
      <NotFound title="For supervisors only">
        {explanation}
      </NotFound>
    )
  }
  return <Outlet />
}
