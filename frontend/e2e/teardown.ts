import { revokeTestTokens } from './senders'
import { USERS, users } from './users'

/**
 * Leaves no account that nobody owns: disables the users that global setup created or enabled, and revokes the
 * sender token of the run. The next run enables the users again with new passwords. A user is never deleted, for the
 * audit trail.
 */
export default function disableUsersAndRevokeSender() {
  const problems: string[] = []
  for (const userName of Object.values(USERS)) {
    const result = users('', 'disable', userName)
    if (result.status !== 0) {
      problems.push(`Could not disable ${userName}: ${result.stderr || result.error?.message}`)
    }
  }
  try {
    revokeTestTokens()
  } catch (error) {
    problems.push(String(error))
  }
  if (problems.length > 0) {
    throw new Error(problems.join('\n'))
  }
}
