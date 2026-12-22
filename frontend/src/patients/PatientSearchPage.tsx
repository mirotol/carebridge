import { useQuery } from '@tanstack/react-query'
import { type SubmitEvent, useId, useState } from 'react'

import { fetchPatients, type PatientMatches } from '../api'
import { Loading } from '../Refreshing'
import { LookupFailed } from './LookupFailed'
import { PatientTable } from './PatientTable'
import { type Criterion, type Search, useSearch } from './SearchMemory'

export function PatientSearchPage() {
  const [search, startSearch] = useSearch()
  return (
    <>
      <title>Patients · CareBridge</title>
      <h1>Patients</h1>
      <p className="lead">Patients on the FHIR server, as they are now.</p>
      <SearchForm last={search?.criterion} onSearch={startSearch} />
      {search && <Results key={search.number} search={search} />}
    </>
  )
}

interface FormProps {
  last: Criterion | undefined
  onSearch: (criterion: Criterion) => void
}

/** Autocomplete is off because the browser would otherwise store names and record numbers. */
function SearchForm({ last, onSearch }: FormProps) {
  const [byNumber, setByNumber] = useState(last !== undefined && 'system' in last)
  const [family, setFamily] = useState(last && 'family' in last ? last.family : '')
  const [system, setSystem] = useState(last && 'system' in last ? last.system : '')
  const [value, setValue] = useState(last && 'system' in last ? last.value : '')
  const hintId = useId()

  function submit(event: SubmitEvent) {
    event.preventDefault()
    onSearch(byNumber ? { system: system.trim(), value: value.trim() } : { family: family.trim() })
  }

  return (
    <form className="search" role="search" autoComplete="off" onSubmit={submit}>
      <fieldset>
        <legend>Search by</legend>
        <label>
          <input type="radio" name="by" checked={!byNumber} onChange={() => setByNumber(false)} /> Family name
        </label>
        <label>
          <input type="radio" name="by" checked={byNumber} onChange={() => setByNumber(true)} /> Record number
        </label>
      </fieldset>
      {byNumber ? (
        <>
          <p id={hintId}>
            Two hospitals can give the same number to different people. A number therefore only identifies a patient
            together with the system that assigned it, which FHIR names with an address such as{' '}
            <code>https://hospital-a.example/mrn</code>. Both have to match exactly.
          </p>
          <div className="fields">
            <label className="wide">
              Assigned by
              <input
                type="text"
                value={system}
                onChange={(event) => setSystem(event.target.value)}
                required
                // The API separates system and number with a bar.
                pattern="[^\|]*[^\|\s][^\|]*"
                title="The address of the system, without the number"
                aria-describedby={hintId}
                spellCheck={false}
              />
            </label>
            <label>
              Number
              <input
                type="text"
                value={value}
                onChange={(event) => setValue(event.target.value)}
                required
                pattern=".*\S.*"
                title="The number"
                spellCheck={false}
              />
            </label>
            <button type="submit">Search</button>
          </div>
        </>
      ) : (
        <>
          <p id={hintId}>Finds names that start with what you type. Capitals and accents make no difference.</p>
          <div className="fields">
            <label>
              Family name
              <input
                type="text"
                value={family}
                onChange={(event) => setFamily(event.target.value)}
                required
                pattern=".*\S.*"
                title="The name, or how it starts"
                aria-describedby={hintId}
                spellCheck={false}
              />
            </label>
            <button type="submit">Search</button>
          </div>
        </>
      )}
    </form>
  )
}

/** Loads the patients when it appears on the screen, and forgets them when it disappears. */
function Results({ search: { criterion, number } }: { search: Search }) {
  const matches = useQuery({
    queryKey: ['patients', criterion, number],
    queryFn: ({ signal }) =>
      fetchPatients(
        'family' in criterion ? criterion : { identifier: `${criterion.system}|${criterion.value}` },
        signal,
      ),
    // Patient data, so the cache must not keep it.
    gcTime: 0,
    // Loaded when the operator asks, and not again behind their back.
    staleTime: Infinity,
  })

  if (matches.isPending) {
    return <Loading what="patients" />
  }
  if (matches.isError) {
    return <LookupFailed what="The patients" error={matches.error} onTryAgain={() => void matches.refetch()} />
  }
  if (matches.data.patients.length === 0) {
    return (
      <p className="empty" role="status">
        {'family' in criterion
          ? `Nobody on the FHIR server has a family name that starts with “${criterion.family}”.`
          : `Nobody on the FHIR server has the number “${criterion.value}” from “${criterion.system}”. Check both, because they have to match exactly.`}
      </p>
    )
  }
  return (
    <>
      <Count matches={matches.data} byName={'family' in criterion} />
      <PatientTable patients={matches.data.patients} />
    </>
  )
}

function Count({ matches: { patients, hasMore }, byName }: { matches: PatientMatches; byName: boolean }) {
  if (hasMore) {
    return (
      <p className="notice notice-warning" role="status">
        <strong>More than {patients.length} patients match.</strong> The others are not shown, and the order means nothing.
        Refine the search{byName && ': type more of the name, or search by record number'}.
      </p>
    )
  }
  const replaced = patients.filter((patient) => patient.replaced).length
  return (
    <p role="status">
      {patients.length === 1 ? '1 patient matches.' : `${patients.length} patients match.`}
      {/* An old record is not one more person, so the count alone would be wrong. */}
      {replaced > 0 &&
        (patients.length === 1
          ? ' It is an old record that was replaced.'
          : replaced === 1
            ? ' One of them is an old record that was replaced.'
            : ` ${replaced} of them are old records that were replaced.`)}
    </p>
  )
}
