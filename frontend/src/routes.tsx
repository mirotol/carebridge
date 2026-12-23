import { Navigate, type RouteObject } from 'react-router'

import { AuditPage } from './audit/AuditPage'
import { Layout } from './Layout'
import { MessageDetailPage } from './messages/MessageDetailPage'
import { MessageListPage } from './messages/MessageListPage'
import { NotFound } from './NotFound'
import { OverviewPage } from './overview/OverviewPage'
import { PatientPage } from './patients/PatientPage'
import { PatientSearchPage } from './patients/PatientSearchPage'
import { SearchMemory } from './patients/SearchMemory'
import { LoginPage } from './session/LoginPage'
import { SessionRoot } from './session/Session'
import { SupervisorOnly } from './session/SupervisorOnly'

/**
 * A new path must also be added to OperatorUiRoutes in the backend, and SecurityConfiguration must let everybody
 * open it. Otherwise it cannot be reloaded.
 */
export const routes: RouteObject[] = [
  {
    path: '/',
    Component: SessionRoot,
    children: [
      { path: 'login', Component: LoginPage },
      {
        Component: Layout,
        children: [
          { index: true, element: <Navigate to="/overview" replace /> },
          { path: 'overview', Component: OverviewPage },
          { path: 'messages', Component: MessageListPage },
          { path: 'messages/:id', Component: MessageDetailPage },
          {
            path: 'patients',
            Component: SupervisorOnly,
            children: [
              {
                Component: SearchMemory,
                children: [
                  { index: true, Component: PatientSearchPage },
                  { path: ':id', Component: PatientPage },
                ],
              },
            ],
          },
          {
            path: 'audit',
            element: (
              <SupervisorOnly explanation="The audit trail is shown only to supervisors. You are logged in as an operator." />
            ),
            children: [{ index: true, Component: AuditPage }],
          },
          { path: '*', element: <NotFound title="Page not found">There is nothing at this address.</NotFound> },
        ],
      },
    ],
  },
]
