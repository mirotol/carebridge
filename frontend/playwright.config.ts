import { defineConfig, devices } from '@playwright/test'

// Not 8080, so that the test never talks to a CareBridge that somebody is working with.
const address = 'http://127.0.0.1:8081'

/** Browser tests of the packaged application. They need the jar and the databases: see "Test it" in the README. */
export default defineConfig({
  testDir: './e2e',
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
    command:
      'java -jar ../backend/build/libs/carebridge-backend-0.1.0-SNAPSHOT.jar --server.port=8081 --carebridge.mllp.port=0 --logging.level.root=warn',
    url: address,
    // Spring Boot also writes its errors there.
    stdout: 'pipe',
  },
})
