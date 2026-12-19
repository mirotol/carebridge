import { useInfiniteQuery } from '@tanstack/react-query'
import { useEffect, useRef } from 'react'

import { fetchMessages, type MessagePage } from '../api'
import { POLL_INTERVAL_MS } from '../queryClient'

/**
 * The newest messages, refreshed every few seconds, and as many older pages as the operator asks for.
 *
 * A refresh loads every page again, each with the cursor from the fresh page before it, so a message never
 * appears twice. New messages push older ones off the last page. Once the operator has asked for older
 * messages, another page is added when that happens, so that none of them disappears while being read.
 */
export function useMessages(filter: string) {
  const query = useInfiniteQuery({
    queryKey: ['messages', filter],
    queryFn: ({ pageParam, signal }) => fetchMessages(filter, pageParam, signal),
    initialPageParam: null as string | null,
    getNextPageParam: (page) => page.nextCursor,
    refetchInterval: POLL_INTERVAL_MS,
  })
  const { data, isFetching, isError, hasNextPage, fetchNextPage } = query

  // Already set on the way back from a message, when the pages come from the cache.
  const keepDownTo = useRef(data && data.pages.length > 1 ? oldestTime(data.pages) : null)

  useEffect(() => {
    const wanted = keepDownTo.current
    const oldest = data ? oldestTime(data.pages) : null
    // Not after an error: that would ask again at once, over and over. The next refresh comes soon.
    if (wanted !== null && oldest !== null && oldest > wanted && hasNextPage && !isFetching && !isError) {
      void fetchNextPage()
    }
  }, [data, isFetching, isError, hasNextPage, fetchNextPage])

  async function loadOlder() {
    const result = await fetchNextPage()
    if (result.data && !result.isError) {
      keepDownTo.current = oldestTime(result.data.pages)
    }
  }

  return { ...query, messages: data?.pages.flatMap((page) => page.messages), loadOlder }
}

function oldestTime(pages: MessagePage[]): number | null {
  const oldest = pages.at(-1)?.messages.at(-1)
  return oldest ? Date.parse(oldest.receivedAt) : null
}
