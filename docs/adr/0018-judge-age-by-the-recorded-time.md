# 18. Judge by the recorded time whether an admission is outdated

Accepted, December 2026

## Context

An HL7 v2 admission is a snapshot: it says how things were when somebody recorded it, not what has changed since. If an
old one arrives late and is applied blindly, it puts an old surname back or reopens a visit that has ended.

[ADR 11](0011-keep-messages-for-one-patient-in-order.md) keeps messages in the order in which they arrived. That helps
against our own retries, but not if the sender, or an interface engine in between, delivers them in the wrong order.

HL7 v2.5.1 requires a field for this: [EVN-2, Recorded Date/Time](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html)
(section 3.4.1). Normally it is the sender's system time when the event was entered. EVN-6, when the event happened, is
something else: a discharge can be entered hours after the patient has left.

## Decision

**A message is newer if it was recorded later, by EVN-2.** If that cannot be told, the one that arrived later is newer.

**The patient and the visit are compared separately.** An admission writes two things: the patient's own data (PID)
and one visit (PV1, with its visit number). If a newer message has written one of them, that part is left out as a
whole, with a warning, and the other is still used:

| Arrives | Recorded | Surname | Visit | What happens |
|---|---|---|---|---|
| First | 10:00 | Married | V2 | Both are written |
| Second | 09:00 | Maiden | V1 | Visit V1 is written. The old surname is not, and the message has a warning |

Since [ADR 19](0019-reopen-a-visit-only-when-told.md), the end of a visit is a third part, so that a message which does
not mention the end cannot overtake a discharge. Since [ADR 25](0025-take-back-a-discharge-or-an-admission.md), whether
the visit takes place at all is a fourth, for the same reason.

Rejecting the whole message would lose a visit that nobody else reports. Comparing single fields would need the time of
every value, also of those that other systems wrote, and FHIR does not give us that.

**Times are compared only within one source.** Each hospital system has a clock of its own, and nobody has compared
them. Between two sources the order of arrival decides.

**A time is a range.** `202612190830` can be any moment in that minute, and `20261219` any moment of that day. One
message is certainly older only if its range ends before the other begins. In every other case, the times do not
decide:

| EVN-2 | What CareBridge does |
|---|---|
| The same second, minute or day as in the other message | The order of arrival decides |
| In the hour that happens twice when the clocks go back, without an offset | The range includes both hours. Against a time outside of them it still decides |
| Missing, not a valid time, or skipped when the clocks went forward | The order of arrival decides, and the message has a warning |
| More than five minutes later than the arrival of the message | The same |

The last one protects against a clock that runs ahead. One message from 2099 would otherwise make every correct one look
old. The time is compared with the arrival and not with the present, so a retry on the next day decides in the same way.

**It is decided before every attempt,** while [the patient is locked](0011-keep-messages-for-one-patient-in-order.md).
Until the attempt ends, nothing else is written for the patient that could change the answer.

**One newer message is enough.** Two ways of comparing can contradict each other. A is recorded at 10:00, then B
arrives without a time, then C arrives and was recorded at 09:00. B is newer than A and C is newer than B, both by
arrival, but A is newer than C by the clock. CareBridge then leaves C out. At worst too little is written, with a
warning, and never something that is known to be outdated.

**Nothing left to write is a success.** The message becomes `SUCCEEDED` with two warnings, because nobody has to do
anything. Lab results keep their own rule: they have no EVN segment, they are used together or not at all, and one that
[was overtaken before it was read](0011-keep-messages-for-one-patient-in-order.md) becomes `FAILED`, because results may
be missing.

**The checks for the wrong patient always run**, whatever is left to write. A message with another birth date is still
rejected.

**An outdated message never creates a patient.** If a newer message has written the patient, but the FHIR server no
longer has them, the visit has nobody to belong to. The message becomes `FAILED` with the issue `UNKNOWN_PATIENT`, and
can be retried once the patient is back.

## Consequences

- If only the older message had a value, such as the birth date, it is left out with the rest of its part.
- CareBridge believes the sender. If a clock is put back by an hour, the messages of the next hour look old, and what
  they say about a patient with newer data is left out. The same happens if somebody enters an earlier time by hand,
  which the standard allows. The warnings show it.
- If a clock is ahead by less than five minutes and somebody corrects it, the messages of the next few minutes can look
  old.
- A source whose messages all have the warning about a time in the future probably has the wrong
  [time zone](0007-time-zone-per-source.md) in the configuration.
- Only messages that came through CareBridge are compared. If another system changes a patient directly on the FHIR
  server, a late admission can still undo that. A visit that was ended there [stays
  ended](0019-reopen-a-visit-only-when-told.md).
- Admissions from before this decision keep the single key that they had, and newer ones are not compared with them. So a
  late message could undo what one of them wrote. That is accepted, because there is only test data. An installation
  with real messages would need a conversion.
- The message table now also holds visit numbers and recorded times. Like record numbers, they stay out of the logs, the
  message list and the details.
- [An update about the patient alone](0019-reopen-a-visit-only-when-told.md), without a visit, writes one part instead
  of two. An admission that arrives after it, but was recorded before it, still writes its visit.
