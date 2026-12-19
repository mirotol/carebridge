import { Navigate, type RouteObject } from 'react-router'

import { Layout } from './Layout'
import { MessageDetailPage } from './messages/MessageDetailPage'
import { MessageListPage } from './messages/MessageListPage'
import { NotFound } from './NotFound'
import { PatientPage } from './patients/PatientPage'
import { PatientSearchPage } from './patients/PatientSearchPage'
import { SearchMemory } from './patients/SearchMemory'

/** A new path must also be added to OperatorUiRoutes in the backend. Otherwise it cannot be reloaded. */
export const routes: RouteObject[] = [
  {
    path: '/',
    Component: Layout,
    children: [
      { index: true, element: <Navigate to="/messages" replace /> },
      { path: 'messages', Component: MessageListPage },
      { path: 'messages/:id', Component: MessageDetailPage },
      {
        path: 'patients',
        Component: SearchMemory,
        children: [
          { index: true, Component: PatientSearchPage },
          { path: ':id', Component: PatientPage },
        ],
      },
      { path: '*', element: <NotFound title="Page not found">There is nothing at this address.</NotFound> },
    ],
  },
]
