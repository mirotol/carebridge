# 10. Retry from the database, with leases

Accepted, December 2026

## Context

Once a message is stored, the sender may never send it again, so delivering it is our job. Three things can interrupt
it: the FHIR server is down, CareBridge stops halfway, or the answer to a write is lost. In the last case nobody can
tell whether the write arrived.

## Decision

**Use the message table as the queue.** A worker looks every second for messages that are due. A broker such as
RabbitMQ would be one more system to run, and a message could end up in the broker but not in the database, or the
other way round. PostgreSQL's `FOR UPDATE SKIP LOCKED` lets several workers share
[a queue-like table](https://www.postgresql.org/docs/16/sql-select.html).

**Claim a message for a limited time.** Each attempt holds a lease of 15 minutes. If it has not finished by then, the
message is due again, so a crash needs no cleaning up. The row itself is locked only for a moment, not while the FHIR
server is called.

**Let only the latest attempt record a result.** A slow attempt cannot notice that its lease has ended. Every result
therefore carries the attempt number, and an outdated one is ignored.

**Repeat the whole attempt after a lost answer.** [Writing the same admission again changes
nothing](0008-write-admissions-safely.md), so CareBridge does not need to find out what happened. Every attempt starts
from the stored bytes.

**Retry only what may pass.** These failures are temporary: no usable answer, HTTP 408, 409, 412, 429, and 5xx except
501, which means that the server [lacks the function](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.6.2).
A 412 to [a merge](0026-merge-patients-with-the-servers-operation.md) is permanent, and so is a 500 if [its cause will
not pass](0026-merge-patients-with-the-servers-operation.md#a-500-that-will-not-pass).
Other refusals and invalid resources are permanent. When in doubt a failure is temporary, because a pointless retry
costs less than giving up on an admission.

**Give up after about a day.** The wait doubles from 10 seconds to 15 minutes, varied by up to a fifth so that messages
do not all return at once. After 100 attempts the message is `FAILED`, and a person has to look at it.

**Answer `202` while we keep trying.** `503` would ask the sender to repeat the message, which is no longer its job.
`FAILED` is answered with `500`.

**Record every attempt**, with its outcome and reason. The history cannot be rebuilt later.

## Consequences

- The lease must be longer than the slowest attempt, or an old attempt could still write after a newer message. An
  admission takes three requests. A message with 1,000 lab results takes nine, or ten if its reports already have up to
  200 other results. With five tries after conflicts and 12 seconds for each request, that is ten minutes. If the timeouts
  for the FHIR server grow, so must the lease.
- With more than about 2,000 results, counting those that the reports already have, a message could take longer than its
  lease. But that needs a conflict in every try, and nearly every request to take as long as it may.
- After a crash, a message can wait for up to 15 minutes, and so can the later messages for that patient. It was five
  minutes before lab results came.
- One worker handles one message at a time. A large backlog clears slowly, and more workers could share it.
- Wrong credentials (401, 403) count as permanent. If the FHIR server ever asks CareBridge to log in, an expired login
  would fail every message, so this has to be reconsidered then. [ADR 20](0020-log-in-with-a-session-and-two-roles.md)
  gave people a login to CareBridge, but the FHIR server still has none and stays on the loopback address, so this
  stays as it is.
- Nobody is told that a message has failed. The operator UI lists it under "Needs attention", but somebody has to look
  there. Since [ADR 32](0032-show-health-and-metrics-on-their-own-port.md), a monitoring tool can read how many have.
