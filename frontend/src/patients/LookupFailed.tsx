import { FhirServerUnavailable, NotAllowed } from '../api'

interface Props {
  what: string
  error: Error
  onTryAgain: () => void
}

/** Says which of the two servers is the problem, because somebody else may have to fix it. */
export function LookupFailed({ what, error, onTryAgain }: Props) {
  return (
    <div className="notice notice-error" role="alert">
      <p>
        <strong>{what} could not be loaded.</strong>{' '}
        {error instanceof FhirServerUnavailable
          ? 'The FHIR server, which holds the patients, is unavailable. CareBridge itself is running.'
          : error instanceof NotAllowed
            ? 'CareBridge does not allow this for your role. Patient data is for supervisors.'
            : 'CareBridge could not be reached or answered with an error.'}
      </p>
      <button type="button" onClick={onTryAgain}>
        Try again
      </button>
    </div>
  )
}
