import { useQuery } from '@tanstack/react-query'
import type { ReactNode } from 'react'

import { fetchLabReports, type LabReport, type LabResult, type LabValue, type TimeOrPeriod } from '../api'
import { Badge } from '../Badge'
import { Loading } from '../Refreshing'
import { RecordedTime } from '../time'
import { labStatus, summaryOf, WITHDRAWN } from './labStatus'
import { LookupFailed } from './LookupFailed'
import { Numbers } from './Numbers'
import { NotRecorded } from './PatientTable'

/** Loaded apart from the patient, so that the visits stay on the screen if this fails. */
export function LabReports({ patientId, replaced }: { patientId: string; replaced: boolean }) {
  const found = useQuery({
    queryKey: ['lab-reports', patientId],
    queryFn: ({ signal }) => fetchLabReports(patientId, signal),
    // As for the patient: never kept, and never loaded again behind the operator's back.
    gcTime: 0,
    staleTime: Infinity,
  })
  return (
    <section aria-labelledby="lab-results">
      <h2 id="lab-results">Lab results</h2>
      {found.isError ? (
        <LookupFailed what="The lab results" error={found.error} onTryAgain={() => void found.refetch()} />
      ) : found.data === undefined ? (
        <Loading what="the lab results" />
      ) : found.data.reports.length === 0 ? (
        <p>
          {replaced
            ? 'None in this old record. That does not mean that the person has none. Look in the record that replaced it.'
            : 'None. The FHIR server has no report for this patient that is marked as laboratory work.'}
        </p>
      ) : (
        <>
          <p>
            Newest first, by the time of the observation. Like the visits, they have the hospital&rsquo;s own times. Only
            the latest version of each result is shown.
          </p>
          {found.data.hasMore && (
            <p className="notice notice-warning">
              <strong>The patient has more lab reports than these {found.data.reports.length}.</strong> Only the latest
              ones are shown.
            </p>
          )}
          {found.data.reports.map((report, index) => (
            <Report key={report.resourceId} report={report} open={index === 0} />
          ))}
        </>
      )}
    </section>
  )
}

/** @param open whether the results can be seen at first. The line above them is always there. */
function Report({ report, open }: { report: LabReport; open: boolean }) {
  const { kind, label } = labStatus(report.status)
  const withdrawn = report.status === WITHDRAWN
  return (
    <details className="report" open={open}>
      <summary>
        <h3>{report.name ?? 'Report without a name'}</h3> {kind !== null && <Badge kind={kind}>{label}</Badge>}{' '}
        <span className="more">
          {kind === null && `${label}, `}
          <Observed time={report.observed} />, {summaryOf(report.results)}
        </span>
      </summary>
      {withdrawn && (
        <p className="notice notice-error">
          <strong>This report has been withdrawn.</strong> Do not use any of its results.
        </p>
      )}
      {report.hasMoreDetails && (
        <p className="notice notice-warning">
          <strong>This report has more than CareBridge shows,</strong> such as a conclusion or a document.
        </p>
      )}
      <dl className="facts">
        <dt>Released</dt>
        <dd>{report.issued === null ? <NotRecorded /> : <RecordedTime value={report.issued} />}</dd>
        <dt>Order number</dt>
        <dd>
          <Numbers numbers={report.orderNumbers} />
        </dd>
      </dl>
      {report.results.length > 0 && <ResultTable results={report.results} reportWithdrawn={withdrawn} />}
    </details>
  )
}

function ResultTable({ results, reportWithdrawn }: { results: LabResult[]; reportWithdrawn: boolean }) {
  return (
    <table className="records results">
      <thead>
        <tr>
          <th scope="col">Test</th>
          <th scope="col">Value</th>
          <th scope="col">Flag</th>
          <th scope="col">Reference range</th>
          <th scope="col">Status</th>
          <th scope="col">Observed</th>
        </tr>
      </thead>
      <tbody>
        {results.map((result, index) => (
          // The results never change while they are shown, so a position always means the same one.
          // oxlint-disable-next-line react/no-array-index-key
          <Result key={index} result={result} withdrawn={reportWithdrawn || result.status === WITHDRAWN} />
        ))}
      </tbody>
    </table>
  )
}

function Result({ result, withdrawn }: { result: LabResult; withdrawn: boolean }) {
  const test = result.test ?? <span className="unknown">Test without a name</span>
  if (!result.found) {
    return (
      <tr>
        <td className="test">{test}</td>
        <td colSpan={5}>
          <strong>Missing.</strong> The report names this result, but the FHIR server did not return it.
        </td>
      </tr>
    )
  }
  const { kind, label } = labStatus(result.status)
  return (
    <tr>
      <td className="test">{test}</td>
      <td data-label="Value" className="value">
        {/* In words too: screen readers do not mention that a text is struck through. */}
        {withdrawn && <strong className="severity-error">Withdrawn, do not use: </strong>}
        <StruckIf withdrawn={withdrawn}>
          <Value result={result} />
        </StruckIf>
        {result.hasMoreDetails && (
          <p className="severity-warning">This result has more than CareBridge shows, such as a comment.</p>
        )}
      </td>
      <td data-label="Flag">
        {result.flags.length === 0 ? (
          <span className="unknown">None</span>
        ) : (
          <StruckIf withdrawn={withdrawn}>{result.flags.join(', ')}</StruckIf>
        )}
      </td>
      <td data-label="Reference range">
        {result.referenceRanges.length === 0 ? <NotRecorded /> : result.referenceRanges.join('; ')}
      </td>
      <td data-label="Status">
        {kind === null ? label : <Badge kind={kind}>{label}</Badge>}
      </td>
      <td data-label="Observed">
        <Observed time={result.observed} />
      </td>
    </tr>
  )
}

function StruckIf({ withdrawn, children }: { withdrawn: boolean; children: ReactNode }) {
  return withdrawn ? <s>{children}</s> : children
}

function Value({ result: { value, absentReason } }: { result: LabResult }) {
  if (value === null) {
    return <span className="unknown">{absentReason === null ? 'No value' : `No value: ${absentReason}`}</span>
  }
  return <KnownValue value={value} />
}

function KnownValue({ value }: { value: LabValue }) {
  if (value.time !== null) {
    return <Observed time={value.time} />
  }
  return value.text === null ? (
    <span className="severity-warning">There is a value, but CareBridge cannot show this kind ({value.type})</span>
  ) : (
    <strong>{value.text}</strong>
  )
}

function Observed({ time }: { time: TimeOrPeriod | null }) {
  if (time === null) {
    return <span className="unknown">Time not recorded</span>
  }
  if (time.at !== null) {
    return <RecordedTime value={time.at} />
  }
  return (
    <>
      {time.start === null ? 'unknown start' : <RecordedTime value={time.start} />} to{' '}
      {time.end === null ? 'unknown end' : <RecordedTime value={time.end} />}
    </>
  )
}
