import { Outlet } from 'react-router'

import { NotFound } from '../NotFound'
import { useUser } from './Session'

/** Patient data is for supervisors (ADR 13 and ADR 20). The server refuses it anyway, so this only explains. */
export function SupervisorOnly() {
  const user = useUser()
  if (user.role !== 'SUPERVISOR') {
    return (
      <NotFound title="For supervisors only">
        Patients and their data are shown only to supervisors. You are logged in as an operator.
      </NotFound>
    )
  }
  return <Outlet />
}
