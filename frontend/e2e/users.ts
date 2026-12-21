import { randomBytes } from 'node:crypto'

import { command } from './jar'
import { createSenderToken } from './senders'

/** The users that the browser tests log in as. */
export const USERS = {
  SUPERVISOR: 'e2e-supervisor',
  OPERATOR: 'e2e-operator',
} as const

export type Role = keyof typeof USERS

/** Where each test process finds the passwords of this run. Never written to a file. */
export function passwordVariable(role: Role): string {
  return `CAREBRIDGE_E2E_${role}_PASSWORD`
}

export function users(input: string, ...args: string[]) {
  // The password goes to standard input, as the README says for scripts, never as an argument.
  return command('users', [...args, '--password-stdin'], input)
}

/**
 * Creates both users with new random passwords, or gives them new ones if an earlier run made them, and a sender
 * token for this run. Works in CI as on a laptop, and no password or token is ever in the repository. The global
 * teardown disables the users and revokes the token again.
 */
export default function createUsersAndSender() {
  for (const role of Object.keys(USERS) as Role[]) {
    const password = randomBytes(24).toString('base64url')
    let result = users(`${password}\n`, 'create', USERS[role], role)
    if (result.status !== 0 && result.stderr.includes('There is already a user named')) {
      result = users(`${password}\n`, 'password', USERS[role])
      if (result.status === 0) {
        result = users('', 'enable', USERS[role])
      }
    }
    if (result.status !== 0) {
      throw new Error(`Could not create ${USERS[role]}: ${result.stderr || result.error?.message}`)
    }
    // Test processes inherit what global setup puts here.
    process.env[passwordVariable(role)] = password
  }
  createSenderToken()
}
