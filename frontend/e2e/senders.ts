import { command } from './jar'

/** Every sender token of the browser tests has a name that begins with this, and a new one for each run. */
const PREFIX = 'e2e-sender-'

/** Where each test process finds the token of this run. Never written to a file. */
const TOKEN_VARIABLE = 'CAREBRIDGE_E2E_SENDER_TOKEN'

/** The sources in application.yaml: the hospital's admissions and its laboratory. */
const SOURCES = ['hospital-a', 'hospital-a-lab']

/** The names of the browser tests' tokens that still work, also those that a run which broke off left behind. */
function activeTestTokens(): string[] {
  const result = command('senders', ['list'])
  if (result.status !== 0) {
    throw new Error(`Could not list the sender tokens: ${result.stderr || result.error?.message}`)
  }
  return result.stdout
    .split('\n')
    .filter((line) => line.startsWith(PREFIX) && !line.includes(', revoked'))
    .map((line) => line.split(/\s+/, 1).join(''))
}

/**
 * Revokes every token of the browser tests that still works. A revoked token keeps its name, so each run needs a new
 * one.
 */
export function revokeTestTokens() {
  for (const name of activeTestTokens()) {
    const result = command('senders', ['revoke', name])
    if (result.status !== 0) {
      throw new Error(`Could not revoke ${name}: ${result.stderr || result.error?.message}`)
    }
  }
}

/** A new token for this run, which the command prints alone on standard output. */
export function createSenderToken() {
  revokeTestTokens()
  const result = command('senders', ['create', `${PREFIX}${Date.now()}`, ...SOURCES])
  if (result.status !== 0) {
    throw new Error(`Could not create a sender token: ${result.stderr || result.error?.message}`)
  }
  process.env[TOKEN_VARIABLE] = result.stdout.trim()
}

/** The headers of a hospital's system that sends one HL7 message over HTTP. */
export function hl7Headers(): Record<string, string> {
  const token = process.env[TOKEN_VARIABLE]
  if (!token) {
    throw new Error('No sender token. Global setup should have created one.')
  }
  return { 'Content-Type': 'application/hl7-v2', Authorization: `Bearer ${token}` }
}
