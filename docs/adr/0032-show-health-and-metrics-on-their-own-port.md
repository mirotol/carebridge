# 32. Show health and metrics on their own port, without a login

Accepted, December 2026

## Context

The [overview](0031-give-each-sender-a-limit-for-silence.md) helps whoever looks at it. At three in the morning nobody
does. Monitoring tools exist to look all the time and to wake somebody up, so CareBridge has to give them its numbers.
They also notice what CareBridge can never report itself: that it is not running.

Such a tool keeps what it reads for weeks, outside CareBridge. Neither the login nor the [audit
trail](0022-keep-an-append-only-audit-trail.md) protects it there.

## Decision

**Spring Boot's Actuator, with two endpoints**: `health`, and `prometheus` for the metrics, in the format that
[Prometheus](https://prometheus.io/docs/concepts/data_model/) and many other tools read. The others stay closed. Some of
them show the settings or the memory.

**A port of their own, 8082, without a login.** Tools then need no secret that somebody has to create, store and revoke.
The port listens on the loopback address only, like everything here. In the container, the Compose project can reach it
too, as `app:8082`. The rule for it names the two endpoints, so one that somebody exposes later stays closed until the
rule changes. If somebody sets both ports to the same number, CareBridge does not start.

**Ready means that CareBridge can store a message.** `/actuator/health/readiness` asks our own database. It does not ask
the FHIR server: while that is down, CareBridge still accepts messages and [writes them
later](0010-retry-from-the-database.md). Taking it out of service then would turn a delay into a refusal. Spring Boot
[leaves such checks out by default](https://docs.spring.io/spring-boot/4.2/reference/actuator/endpoints.html#actuator.endpoints.kubernetes-probes.external-state)
for the same reason. `/actuator/health/liveness` asks nobody, because a restart would repair neither. The container counts
as unhealthy about a minute after the database has stopped.

**Every 30 seconds, CareBridge asks the FHIR server for a patient who does not exist.** The overview and the metrics show
the last answer. Without this, an outage would stay hidden until the next message. We compared three requests with the
real server:

| Request | With its database | Without its database | Leaves behind |
|---|---|---|---|
| `/metadata` | `200`, 2 MB | **`200`**, although nothing works | |
| `Patient?_summary=count` | `200` | not tried | An entry in the server's table of searches |
| `Patient/carebridge-check` | `404`, 192 bytes | No answer | Two lines in the server's log |

The last one is the only small one that tells the truth. The retries of messages can take minutes, so the check has a
thread of its own.

**The metrics are the numbers of the overview**, and Spring Boot's own, such as memory and answer times:

| Metric | Labels | Meaning |
|---|---|---|
| `carebridge_source_last_received_timestamp_seconds` | `source` | When the newest message arrived |
| `carebridge_source_silence_limit_seconds` | `source` | The limit from the settings. Missing if there is none |
| `carebridge_messages_last_day` | `source`, `outcome` | Messages of the last 24 hours. `(unknown)` stands for those that name no configured source |
| `carebridge_messages_unfinished` | `state` | `reading`, `retrying` or `waiting` |
| `carebridge_messages_overdue` | | Those that nobody has started for five minutes, although nothing holds them up |
| `carebridge_messages_oldest_unfinished_timestamp_seconds` | | When the oldest of the unfinished ones arrived |
| `carebridge_database_reachable`, `carebridge_fhir_server_reachable` | | 1 or 0 |

**A label is the name of a source or a word from our code.** Never an ID, a record number or a text from a message. Two
tests check this, one of them after a supervisor has opened a patient, because Spring Boot counts requests by address.
It uses the pattern of the address, `/api/patients/{id}`, and not the address itself.

**The limit for silence is a metric too**, so that an alert rule can read it. There is one place to change it, and the
page and the alert cannot disagree.

## Consequences

- While our database is down, the numbers are `NaN`, "not a number". A rule that compares it with anything is not met, so
  an alert about silence goes away. `carebridge_database_reachable` needs a rule of its own.
- Whoever can reach the port sees the names of the hospital systems and how much they send.
- The numbers count what is in the database now. A message that is retried by hand moves from `failed` to `succeeded`, so
  they can go down.
- An outage of the FHIR server that is shorter than the pause between two checks can go unnoticed. The messages that it
  hit show it.
- CareBridge runs on one computer. A tool on another one needs the port opened to it, and then TLS or a tunnel, as for
  everything else here.
