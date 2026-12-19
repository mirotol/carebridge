import { QueryClient } from '@tanstack/react-query'

export const POLL_INTERVAL_MS = 5_000

export function createQueryClient() {
  return new QueryClient({
    defaultOptions: {
      queries: {
        // Polling tries again soon anyway, and this way a failure shows at once.
        retry: false,
        // CareBridge runs on this computer, so it can be reached without a network connection.
        networkMode: 'always',
      },
      mutations: {
        // Sending something twice is for the operator to decide.
        retry: false,
        networkMode: 'always',
      },
    },
  })
}
