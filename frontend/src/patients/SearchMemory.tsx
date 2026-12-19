import { useState } from 'react'
import { Outlet, useOutletContext } from 'react-router'

export type Criterion = { family: string } | { system: string; value: string }

export interface Search {
  criterion: Criterion
  /** Counts up, so that asking the same again is a new search. */
  number: number
}

type Memory = [Search | null, (criterion: Criterion) => void]

/**
 * Remembers the last search while the operator moves between it and the patients it found. Names and record numbers
 * must not end up in the browser history, so the search is neither in the address nor in the history state. It is
 * gone when the operator leaves the patient screens or reloads the page. The results are loaded again each time.
 */
export function SearchMemory() {
  const [search, setSearch] = useState<Search | null>(null)
  const memory: Memory = [
    search,
    (criterion) => setSearch((last) => ({ criterion, number: (last?.number ?? 0) + 1 })),
  ]
  return <Outlet context={memory} />
}

export function useSearch(): Memory {
  return useOutletContext<Memory>()
}
