# 12. Serve the operator UI from the application

Accepted, December 2026

## Context

The operator UI is a React application that runs in the browser and calls the CareBridge API. It could have a web
server of its own or come from CareBridge itself. It also has to notice when a message changes, because most messages
change without anybody pressing a button.

## Decision

**Put the built UI into the CareBridge jar.** Spring Boot serves it from the same address as the API. There is one thing
to start, and the browser needs no permission to call another address (CORS). During development, Vite serves the UI and
passes API calls on, so that is one address too.

**List the UI's addresses one by one.** The browser decides which screen belongs to an address, so the server has to
answer `/messages/{id}` with the same HTML page as `/messages`. A rule for "everything else" would be shorter, but it
would also answer a mistyped API address with HTML and `200`. Unknown addresses get a `404`.

**Ask again every five seconds instead of pushing changes.** The message list is always refreshed this way, and a single
message as long as it can still change. Patient data is never refreshed by itself. A push over server-sent events or
WebSockets would be faster, but it needs open connections, reconnecting and a way to catch up. Seconds do not matter
here.

**Test the packaged application in a real browser, but only its main paths.** One Playwright test follows an admission
from the message to the visit, and another one a lab result and its correction to the page of the patient. The many
variations are in component tests, which need neither Docker nor a browser.

## Consequences

- Building the jar and `bootRun` now need Node. The backend tests do not.
- A new screen needs its address in two places, `routes.tsx` and `OperatorUiRoutes`. If the second is forgotten, the
  screen works until somebody reloads it. The browser tests cover this for the screens of a message and of a patient.
- The UI and the API are always released together, so they cannot be scaled or updated separately.
- A change can take five seconds to appear. Every open list costs one request in that time, more if the operator has
  loaded older messages, because all loaded pages are refreshed.
- The browser tests run in Chromium. Nobody has tried the UI in Safari or Firefox, or with a screen reader.
