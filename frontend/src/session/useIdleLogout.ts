import { useEffect, useRef } from 'react'

/** Things that a person does. Polling and other requests do not count. */
const ACTIVITY = ['pointerdown', 'pointermove', 'keydown', 'wheel', 'touchstart'] as const

const CHECK_EVERY_MS = 10_000

/**
 * Calls onIdle once nobody has touched the page for this long. The server has the same limit, but the UI asks it
 * for news every few seconds, so its session would never end while the page is open.
 */
export function useIdleLogout(timeoutSeconds: number, onIdle: () => void) {
  const lastActivity = useRef(0)
  const callback = useRef(onIdle)

  useEffect(() => {
    callback.current = onIdle
  })

  useEffect(() => {
    lastActivity.current = Date.now()
    const touched = () => {
      lastActivity.current = Date.now()
    }
    // Timers in a hidden tab can be late, so the time is checked again when the tab comes back.
    const check = () => {
      if (Date.now() - lastActivity.current >= timeoutSeconds * 1000) {
        callback.current()
      }
    }
    for (const event of ACTIVITY) {
      window.addEventListener(event, touched, { passive: true })
    }
    document.addEventListener('visibilitychange', check)
    const timer = window.setInterval(check, CHECK_EVERY_MS)
    return () => {
      for (const event of ACTIVITY) {
        window.removeEventListener(event, touched)
      }
      document.removeEventListener('visibilitychange', check)
      window.clearInterval(timer)
    }
  }, [timeoutSeconds])
}
