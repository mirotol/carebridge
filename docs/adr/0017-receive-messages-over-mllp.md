# 17. Receive messages over MLLP and answer with an ACK

Accepted, December 2026

## Context

Hospital systems rarely send HL7 v2 over HTTP. They open a TCP connection, keep it open, and send one message after
another. TCP does not say where a message ends, so the Minimal Lower Layer Protocol (MLLP) marks it: [`0x0B`, the
message, `0x1C 0x0D`](https://www.hl7.org/documentcenter/public/wg/inm/mllp_transport_specification.PDF). The answer is
not a status code but another HL7 message, the acknowledgment (ACK). Its code tells the sender whether to go on, to
alert somebody or to try again.

The HL7 library that CareBridge uses for parsing also has an MLLP server. In version 2.6.0 it

- listens on every network interface, and only the port can be chosen;
- collects a message without a size limit;
- decodes it before we see it, as ASCII unless told otherwise, so [the exact
  bytes](0004-store-messages-before-processing.md) are lost;
- writes whole messages to its log at debug level, and at info level if they look like an unexpected acknowledgment;
- gives each message to another thread, so a sender that does not wait for the answer can have its messages
  [processed in the wrong order](0011-keep-messages-for-one-patient-in-order.md).

## Decision

**Our own small listener.** It is a second way in, next to HTTP, and everything after it is the same. The library's
*client* sends the messages in our integration test, so that a misunderstanding of the protocol would be noticed.

**One message at a time on each connection.** It is read, stored, processed and answered before the next one is read.
Several connections work side by side, up to a limit.

**The ACK says who has to act next.** This is the original acknowledgment mode of
[HL7 v2.5.1, section 2.9.2](https://www.hl7.eu/HL7v2x/v251/std251/ch02.html):

| Code | When | What the sender should do |
|---|---|---|
| `AA` | Written, or stored and still to be written | Nothing more. Delivery is our job |
| `AE` | Rejected because of its content, a control ID reused for other content, too large, or failed for good | Not send it again unchanged. Somebody has to look at it |
| `AR` | A type, processing ID, version or acknowledgment mode that we do not support | Not send such messages |
| `AR` | Our database is down, so the message may not be stored | Send it again later |

The standard uses `AR` for both of the last two. The sender can tell them apart by the ERR segment: only the second has
no error location, as [IHE](https://profiles.ihe.net/ITI/TF/Volume2/ch-C.html) also has it.
[A repeat](0009-answer-a-repeat-with-the-first-outcome.md) gets the present outcome of the first message.

**`AA` for a message that is not written yet.** `AE` or `AR` would ask the sender to solve a problem that
[we are already solving](0010-retry-from-the-database.md). The ACK then has no error, only warnings.

**Each problem becomes an ERR segment** with the field, the nearest code from
[HL7 table 0357](https://www.hl7.eu/HL7v2x/v251/hl7v251tab0357.htm), our own more exact code, and our text. After 50
problems it stops; the operator UI shows all. The table describes its 200s as rejections, but we choose them by meaning,
so an `AE` can have one.

**An ACK never contains patient data.** It repeats only what the standard asks for: the names of the two systems, the
processing ID and the control ID. The character set goes with them. They are copied byte for byte, with the sender's own
delimiters. A field with control characters or more than 250 characters is left out.

**Only the original mode.** In enhanced mode the sender chooses in MSH-15 and MSH-16 which answers it wants, and one
message can get two. A message is accepted if both fields are empty, or if they are `NE` and `AL`, which the standard
calls equivalent. Anything else is stored as `REJECTED` and answered with `AR`. The rule is part of reading the message,
so it also applies over HTTP. A rule for MLLP alone would have a gap: a later attempt knows only the stored bytes, so
after a crash it could use a message that the sender is then told is refused.

**Only one processing ID.** MSH-11 says what a message is for: `P` for production, `T` for training or `D` for debugging
([table 0103](https://www.hl7.eu/HL7v2x/v251/hl7v251tab0103.htm)). Section 2.9.2.1 wants the receiver to check it, so
that an exercise does not end up in real records. Each installation accepts one value, `P` unless it is configured
otherwise. Another value, or none, is stored as `REJECTED` and answered with `AR`. The ERR segment has code 202 for
another value and 101 for a missing one. Like the rule above, this is part of reading the message, so it applies over
HTTP and to later attempts too. It is one setting and not one for each source, because it describes the installation and
not the sender.

**What cannot be answered properly:**

| Situation | What happens |
|---|---|
| No readable MSH segment | Stored as `REJECTED`. The answer is `AE` with the usual delimiters and an empty MSA-2, because there is no control ID to repeat |
| Larger than 256 KiB, the same limit as for HTTP | Not stored. The rest is read and thrown away, and the answer is `AE` |
| An empty message | Not stored, answered with `AE` |
| The connection ends, or 30 seconds pass, inside a message | Dropped without an answer, and the connection is closed. It was never acknowledged, so it is still the sender's |
| A new message begins inside another one | The incomplete one is dropped. MLLP does not allow the start byte in a message, and joining the two could mix two patients |
| Bytes outside a message | Ignored |

**A connection may be silent for 15 minutes**, then CareBridge closes it. IHE allows this, and the sender has to connect
again. Without a limit, senders that have vanished would use up the connections.

**Stopping is orderly.** CareBridge finishes and answers the messages it is working on, for up to 20 seconds, and reads
no more.

## Consequences

- There is no encryption and no login, and MLLP has neither. It listens on the loopback address only. Before it could be
  used in a network, it would need TLS with certificates for both sides, or a VPN.
- MLLP works only with character sets that never use the framing bytes for anything else. UTF-16 is ruled out, but every
  character set that CareBridge accepts is safe.
- An ACK with an empty MSA-2 breaks the standard, which requires the field. Saying nothing would be worse: the sender
  would repeat the same message for ever.
- The answer comes after the first attempt to write to the FHIR server. If that server hangs, this takes 10 seconds or
  more. A sender that waits for less repeats its message, which does no harm.
- A slow message holds up the ones behind it on the same connection. That is the price of a certain order.
- If CareBridge cannot use its port, it does not start.
- Messages for training need an installation of their own, with its own databases.
- The second part of MSH-11, the processing mode, is ignored. It marks for example an initial load or messages from an
  archive ([table 0207](https://www.hl7.eu/HL7v2x/v251/hl7v251tab0207.htm)), and CareBridge treats them like any other.
- The rules for MSH-11, MSH-15 and MSH-16 are stricter than before, over HTTP too. A message that was stored earlier is
  rejected if it breaks one of them and is tried again.
- Batches (`FHS`, `BHS`) and sequence numbers (MSH-13) are not supported.
