import { type ReactNode, useEffect, useRef } from 'react'

import type { MessageDetails, MessageStatus } from '../api'
import { newAttempt, type RetryResult, type useRetry } from './useRetry'

interface Props {
  details: MessageDetails
  /** When the details were loaded, in milliseconds. */
  loadedAt: number
  retry: ReturnType<typeof useRetry>
}

/** Offered only for a failed message. The result stays on the screen when the message is no longer failed. */
export function Retry({ details, loadedAt, retry }: Props) {
  const section = useRef<HTMLElement>(null)
  const { message, attempts } = details
  const { result, isRunning } = retry
  const canRetry = message.status === 'FAILED'

  // The button had the focus and is gone, so keyboard users would start at the top again.
  useEffect(() => {
    if (!canRetry && document.activeElement === document.body) {
      section.current?.focus({ preventScroll: true })
    }
  }, [canRetry])

  if (!canRetry && !isRunning && !result) {
    return null
  }
  return (
    <section ref={section} tabIndex={-1} aria-labelledby="retry-heading">
      <h2 id="retry-heading">Retry</h2>
      {canRetry && (
        <>
          <p>
            First look at the newest attempt below and fix what made it fail. A retry makes one attempt at once. CareBridge
            refuses if newer messages have already written what this one contains, because it could bring back older
            data. If only a part is outdated, such as the patient&rsquo;s name in an admission, an update or a discharge,
            the rest is still used.
          </p>
          {/* Not "disabled", which would take the focus away. */}
          <button type="button" aria-disabled={isRunning} onClick={() => retry.start(attempts.length)}>
            {isRunning ? 'Trying again…' : 'Try again now'}
          </button>
        </>
      )}
      {/* Always there, because screen readers announce changes only in an element that they already know. */}
      <div className="result" role="status">
        {isRunning ? (
          <p className="notice notice-busy">Trying again. This can take a minute if the FHIR server is slow.</p>
        ) : (
          result && <Result result={result} details={details} loadedAt={loadedAt} />
        )}
      </div>
    </section>
  )
}

const RESULTS: Record<MessageStatus, { tone: 'good' | 'busy' | 'warning' | 'error'; text: ReactNode }> = {
  SUCCEEDED: { tone: 'good', text: 'The retry worked. The message has been written to the FHIR server.' },
  FAILED: { tone: 'error', text: 'The retry failed as well. The newest attempt below says why.' },
  RETRY_PENDING: {
    tone: 'busy',
    text: 'The message has not been written yet. CareBridge goes on trying by itself, and this page follows it.',
  },
  WAITING: {
    tone: 'busy',
    text: 'An earlier message for the same patient has to be finished first. This one follows by itself.',
  },
  RECEIVED: { tone: 'busy', text: 'CareBridge is working on the message, and this page follows it.' },
  REJECTED: {
    tone: 'error',
    text: 'CareBridge has tried again and rejected the message this time. The problems below say why.',
  },
  DUPLICATE: { tone: 'warning', text: 'CareBridge has tried again and recognized the message as a duplicate.' },
}

/** Describes the message as it is now, so that it stays true while the page follows the message. */
function Result({ result, details, loadedAt }: { result: RetryResult; details: MessageDetails; loadedAt: number }) {
  if (result.kind === 'refused') {
    return (
      <p className="notice notice-warning">
        <strong>CareBridge refused to try again.</strong> {result.reason}.
      </p>
    )
  }
  if (result.kind === 'not-allowed') {
    return (
      <p className="notice notice-error">
        <strong>CareBridge did not accept the request, so nothing was tried.</strong> {result.reason}.
      </p>
    )
  }
  if (result.kind === 'lost') {
    const unclear = whatIsUnclear(result, details, loadedAt)
    if (unclear) {
      return (
        <p className="notice notice-warning">
          <strong>No answer came back.</strong> {unclear}
        </p>
      )
    }
  }
  const { tone, text } = RESULTS[details.message.status]
  return <p className={`notice notice-${tone}`}>{text}</p>
}

function whatIsUnclear(
  result: { at: number; attemptsBefore: number },
  { attempts }: MessageDetails,
  loadedAt: number,
): string | null {
  if (loadedAt < result.at) {
    return 'The retry may have worked all the same, so its outcome is not known yet. Loading the message again…'
  }
  const attempt = newAttempt(result, attempts)
  if (!attempt) {
    return 'CareBridge has not recorded a new attempt so far, so the retry probably never arrived. This page keeps checking, and you can try again.'
  }
  return attempt.outcome === null
    ? 'The attempt has started but has no result yet. This page keeps checking.'
    : null
}
