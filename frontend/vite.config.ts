import react from '@vitejs/plugin-react'
import { defineConfig } from 'vitest/config'

export default defineConfig({
  plugins: [react()],
  server: {
    // Loopback only until the API has authentication.
    host: '127.0.0.1',
    port: 5173,
    strictPort: true,
    proxy: { '/api': 'http://127.0.0.1:8080' },
  },
  test: {
    // The browser test in e2e/ is for Playwright.
    dir: 'src',
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
  },
})
