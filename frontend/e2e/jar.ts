import { spawnSync } from 'node:child_process'

/** Built by ./gradlew bootJar. The tests use whatever jar is there. */
export const JAR = '../backend/build/libs/carebridge-backend-0.1.0-SNAPSHOT.jar'

/** Runs a command of the jar, such as `users` or `senders`, against the same database as the application. */
export function command(name: string, args: string[], input = '') {
  return spawnSync('java', ['-jar', JAR, name, ...args, '--logging.level.root=warn'], { input, encoding: 'utf8' })
}
