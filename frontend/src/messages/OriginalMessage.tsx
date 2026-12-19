import { useQuery } from '@tanstack/react-query'

import { fetchOriginal } from '../api'
import { Loading } from '../Refreshing'

/** Loads the message when it appears on the screen, and forgets it when it disappears. */
export function OriginalMessage({ id }: { id: string }) {
  const original = useQuery({
    queryKey: ['original', id],
    queryFn: ({ signal }) => fetchOriginal(id, signal),
    // The text contains patient data, so the cache must not keep it.
    gcTime: 0,
    // It never changes, so there is no reason to load it again.
    staleTime: Infinity,
  })

  if (original.isPending) {
    return <Loading what="the original message" />
  }
  if (original.isError) {
    return (
      <p className="notice notice-error" role="alert">
        The original message could not be loaded.{' '}
        <button type="button" onClick={() => void original.refetch()}>
          Try again
        </button>
      </p>
    )
  }
  return (
    <ol className="segments" aria-label="Segments">
      {toSegments(original.data).map((segment, index) => (
        // The text never changes, so a position always means the same segment.
        // oxlint-disable-next-line react/no-array-index-key
        <li key={index}>{segment}</li>
      ))}
    </ol>
  )
}

/**
 * HL7 ends every segment with a carriage return, which a browser does not show as a new line. Some senders
 * use other line ends by mistake, and those should be readable too.
 */
export function toSegments(text: string): string[] {
  return text.replace(/[\r\n]+$/, '').split(/\r\n|\r|\n/)
}
