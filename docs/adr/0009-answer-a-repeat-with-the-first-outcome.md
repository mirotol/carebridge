# 9. Answer a repeat with the first outcome

Accepted, December 2026

## Context

A sender that gets no answer sends its message again. It cannot know whether the message or only the answer was lost.
[ADR 5](0005-reject-rather-than-guess.md) made the second copy harmless, but answered it with `409`, so the sender
still did not learn what had happened. It also treated every reuse of a control ID alike, even for another message.

## Decision

- **The same content** gets the first message's record and its present outcome. The copy is stored as `DUPLICATE`.
- **Other content** under a control ID that has been used is stored as `REJECTED`, points to the first message, and is
  answered with `409`. Ignoring it could lose an admission, and using it could be wrong.
- "The same" means byte for byte. Both payloads are in the database, so they are compared directly, without a hash.

## Consequences

- A sender can repeat a message as often as it likes.
- A sender that changes anything in a repeat, such as the message time, gets a conflict. If a real hospital does this,
  the comparison has to be relaxed for that source.
- A message that was rejected because of our own configuration stays rejected after the configuration is corrected.
  The sender needs a new control ID.
