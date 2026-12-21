import { useMutation, useQueryClient } from '@tanstack/react-query'

import { type MessageDetails, type ProcessingAttempt, type RetryAnswer, retryMessage } from '../api'
import { isUnfinished } from './status'

export type RetryResult =
  | { kind: 'tried' }
  | { kind: 'refused'; reason: string }
  /** CareBridge did not let the request in, for example because the CSRF token was old. Nothing was tried. */
  | { kind: 'not-allowed'; reason: string }
  /** No answer came back, or not in time. Nobody knows yet what has become of the retry. */
  | { kind: 'lost'; at: number; attemptsBefore: number }

/**
 * Retries a message when the operator asks for it, and loads it again whatever the answer is. A supervisor's approval
 * of another birth date is a retry too, with its own request and name.
 */
export function useRetry(id: string, send: (id: string) => Promise<RetryAnswer> = retryMessage, name = 'retry') {
  const queryClient = useQueryClient()
  const mutationKey = [name, id]
  const { mutate, data, isPending } = useMutation({
    mutationKey,
    mutationFn: async (attemptsBefore: number): Promise<RetryResult> => {
      try {
        const answer = await send(id)
        if (answer.kind !== 'tried') {
          return answer
        }
        // Shows the new status at once, also if loading the attempts fails.
        queryClient.setQueryData<MessageDetails | null>(
          ['message', id],
          (details) => details && { ...details, message: answer.message },
        )
        return { kind: 'tried' }
      } catch {
        return { kind: 'lost', at: Date.now(), attemptsBefore }
      }
    },
    onSuccess: () => {
      // Not returned, because the retry would count as running until this is done.
      void queryClient.invalidateQueries({ queryKey: ['message', id] })
    },
  })

  return {
    result: data,
    isRunning: isPending,
    start: (attemptsBefore: number) => {
      // A double click can arrive before the button has been drawn again as disabled.
      if (queryClient.isMutating({ mutationKey }) === 0) {
        mutate(attemptsBefore)
      }
    },
  }
}

/** The attempt that a retry without an answer has made, if CareBridge has recorded one. */
export function newAttempt(
  result: { attemptsBefore: number },
  attempts: ProcessingAttempt[],
): ProcessingAttempt | undefined {
  return attempts.length > result.attemptsBefore ? attempts.at(-1) : undefined
}

/** Whether the message can still change without anybody doing anything. */
export function mayChange({ message, attempts }: MessageDetails, result: RetryResult | undefined): boolean {
  // After a lost answer, the attempt may have been recorded only after the message was loaded.
  const outcomeUnknown = result?.kind === 'lost' && !newAttempt(result, attempts)?.outcome
  return isUnfinished(message) || outcomeUnknown
}
