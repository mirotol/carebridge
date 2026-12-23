import { defineConfig, devices } from '@playwright/test'

import { JAR } from './e2e/jar'

// Not 8080, so that the test never talks to a CareBridge that somebody is working with.
const address = 'http://127.0.0.1:8081'

/** Browser tests of the packaged application. They need the jar and the databases: see "Test it" in the README. */
export default defineConfig({
  testDir: './e2e',
  // Creates the users that the tests log in as, with passwords made up for this run, and a sender token.
  globalSetup: './e2e/users.ts',
  // Disables those users and revokes the token, so that a run leaves no account that nobody owns.
  globalTeardown: './e2e/teardown.ts',
  forbidOnly: true,
  reporter: [['list'], ['html', { open: 'never' }]],
  use: {
    ...devices['Desktop Chrome'],
    baseURL: address,
    // Far from the hospital in New York, so that a time converted to the browser's zone is noticed.
    timezoneId: 'Asia/Tokyo',
    trace: 'retain-on-failure',
  },
  webServer: {
    // The laboratory may be quiet for a second only, so that a test can see it go silent.
    command: `java -jar ${JAR} --server.port=8081 --carebridge.mllp.port=0 --management.server.port=0 --logging.level.root=warn --carebridge.hl7.sources.hospital-a-lab.silence-limit=1s`,
    url: address,
    // Spring Boot also writes its errors there.
    stdout: 'pipe',
  },
})
