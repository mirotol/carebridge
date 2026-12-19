# 7. Configure a time zone for each source

Accepted, December 2026

## Context

HL7 v2 times usually have no offset: `202612190815` is a quarter past eight on the hospital's own clocks. FHIR
requires a time zone as soon as a value contains a time. Using the server's zone would appear to work until CareBridge
ran somewhere else, and would then move every admission by some hours.

## Decision

- Each source has a configured time zone, as a region such as `America/New_York`. A fixed offset would be wrong for
  part of the year.
- An offset in the message takes priority.
- When the clocks go back, one hour happens twice. The first is used, with a warning: the error is at most an hour, and
  rejecting every admission from that hour would be worse.
- When the clocks go forward, one hour does not exist. A time within it is a mistake by the sender, so the message is
  rejected.
- Nothing is made more precise than the message. A day stays a day and does not become midnight.
- Birth dates are calendar days and are never converted.
- CareBridge converts times itself. The HL7 library's conversion to a Java `Date` uses the zone of the machine, and it
  read the year `2026` as a day in November 2025.

## Consequences

- A source cannot be added without knowing its time zone. A wrong one shifts every time from that source, and
  CareBridge cannot detect this.
- A hospital with sites in several time zones needs one source for each.
