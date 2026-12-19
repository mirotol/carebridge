import { formatTimeOfDay } from './time'

/** For data that is on the screen but could not be refreshed. */
export function OutOfDate({ since }: { since: number }) {
  return (
    <p className="notice notice-warning" role="status">
      <strong>This may be out of date.</strong> The last refresh failed. You see what was known at{' '}
      {formatTimeOfDay(since)}. Trying again every few seconds.
    </p>
  )
}

/** For a page that has nothing to show yet. Polling goes on, so it recovers by itself. */
export function NotReachable({ what }: { what: string }) {
  return (
    <p className="notice notice-error" role="alert">
      <strong>{what} could not be loaded.</strong> CareBridge could not be reached or answered with an error. Trying
      again every few seconds.
    </p>
  )
}

export function Loading({ what }: { what: string }) {
  return (
    <p className="loading" role="status">
      Loading {what}…
    </p>
  )
}
