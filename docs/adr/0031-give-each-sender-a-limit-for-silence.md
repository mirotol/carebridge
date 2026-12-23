# 31. Give each sender a limit for silence

Accepted, December 2026

## Context

CareBridge explains what happened to a message. It could not say whether everything works, and [ADR
10](0010-retry-from-the-database.md) already noted that nobody is told about a failure.

The worst failure leaves no trace at all. If the connection to a hospital breaks at night, no message arrives, so none
fails. It looks like a quiet night. Only somebody who knows how long that system is normally quiet can tell the two
apart.

## Decision

**Each source has a limit for silence, in the settings.** `silence-limit: 4h` means that this system never normally sends
nothing for longer than four hours. After that, CareBridge calls it silent. Only the hospital can say what is normal, so
the values in `application.yaml` are made up. Without a limit, a source is never called silent.

**One limit, for the quietest hours.** Limits by time of day would notice a break at noon sooner, but they need rules for
weekends, holidays and clock changes. Learning what is normal needs weeks of real traffic, which we do not have, and a
warning that nobody can explain is soon ignored.

**Every message counts that names the source**, also one that is rejected or repeats another. Silence is about the
connection. What became of the messages is counted next to it.

**A source that has never sent anything is not silent.** Otherwise every new installation would begin with alarms. The
answer shows that nothing has arrived yet.

**Messages from nobody we know are counted apart.** If a hospital changes the name in MSH-3 or MSH-4, its messages are
rejected, and at the same time the right source falls silent. Side by side, the two explain each other.

**The database's clock decides.** It also says when a message was received, so a wrong clock elsewhere cannot make a
source look silent.

**`GET /api/overview` answers with all of it**, for operators and supervisors. It has names of sources and numbers, and
no patient data:

| Part | Holds |
|---|---|
| `sources` | For each: when its newest message arrived, its limit, whether it is silent, and the messages of the last 24 hours by outcome |
| `unknownSource` | The messages of the last 24 hours that name no configured source |
| `queue` | How many messages are being read, retried or waiting for an earlier one, how many are overdue, and when the oldest of them arrived |

Since [ADR 32](0032-show-health-and-metrics-on-their-own-port.md), it also says whether the FHIR server answers.

- **The last 24 hours, not "today".** Today depends on whose time zone, and is almost empty just after midnight.
- **Overdue** means that a message could be tried again, that no earlier one holds it up, and that nobody has started it
  for five minutes. Then CareBridge cannot keep up, or what looks for due messages has stopped. Messages that wait for
  an earlier one are not overdue, however long that takes.

**It is the first page of the operator UI**, instead of the list of messages, because it says where to look first. Each
number leads to the messages of that source with that outcome. The list goes back further than 24 hours, so it can hold
more than the number says, newest first.

**An index on the source and the time** (migration `V22`). In a trial with one million messages, finding the newest one of
each source took about 0.3 s without it, and less than a millisecond with it. It also serves the list of one source. The state of the queue took about 0.01 s
with 10,000 unfinished messages.

## Consequences

- A break is noticed only after the limit, so a long limit for quiet nights also delays the warning at noon.
- A single lost message is not noticed if others follow. That needs sequence numbers (MSH-13), which CareBridge [does not
  use](0017-receive-messages-over-mllp.md).
- Over MLLP, anybody who can reach the port can send in the name of any source, and so hide its silence.
- After CareBridge itself was stopped for longer than a limit, a source is silent until its next message. That is true,
  but not the sender's fault.
- A source that is removed from the settings keeps its line, without a limit, until its last message is a day old.
- Nobody is told yet. Somebody has to look.
