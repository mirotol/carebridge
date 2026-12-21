# 21. Give each sending system a token for its own sources

Accepted, December 2026

## Context

Since [ADR 20](0020-log-in-with-a-session-and-two-roles.md), people log in, but HL7 over HTTP stayed open. Whoever could
reach `POST /api/messages/hl7` could send an admission in the name of any hospital, and CareBridge would write it to the
FHIR server.

Senders are programs, such as a hospital's admission system or an interface engine. They cannot type a password into a
login page, and they keep no cookies. They need a secret of their own that they send with every message.

A message names its sender in the header: MSH-3 is the sending application and MSH-4 the sending facility. CareBridge
already turns these two into a *source*, one of the names under `carebridge.hl7.sources`, such as `hospital-a`. A
source decides the time zone of a message ([ADR 7](0007-time-zone-per-source.md)), which control IDs must be unique
([ADR 9](0009-answer-a-repeat-with-the-first-outcome.md)) and which times may be compared to keep messages in order
([ADR 18](0018-judge-age-by-the-recorded-time.md)). But MSH-3 and MSH-4 are only text in the message. Anybody can
write `ADT1|HOSP_A` there.

## Decision

**Each sending system gets a token, and each token is for one or more sources.** A message whose MSH-3 and MSH-4 are
not one of those sources is refused with `403` and never stored. So it never takes part in event order, never uses up
a control ID of the real hospital, and never appears in the message list. A message without a readable MSH segment, or
from no configured source, is refused in the same way: nobody can tell whose it is. A source is found exactly as the
parser finds it, by the first component of MSH-3 and MSH-4, so that a token and the event order always agree on what
one source is. Usually a token is for one source. An interface engine that forwards for both the admission system and
the laboratory of a hospital may have one token for both.

**The token is sent as `Authorization: Bearer <token>`**, the header of [RFC 6750, section
2.1](https://www.rfc-editor.org/rfc/rfc6750#section-2.1). The name of the scheme is read without regard to case, as
[RFC 9110, section 11.1](https://www.rfc-editor.org/rfc/rfc9110#section-11.1) says. The other two ways in RFC 6750, a
form field and a parameter in the address, are not accepted: an address ends up in logs ([section
5.3](https://www.rfc-editor.org/rfc/rfc6750#section-5.3)).

**The answers follow [RFC 6750, section 3.1](https://www.rfc-editor.org/rfc/rfc6750#section-3.1)**, and are
problem+json like every other error:

| Situation | Answer | `WWW-Authenticate` |
|---|---|---|
| No token, or another scheme such as `Basic` | `401` | `Bearer realm="CareBridge"`, without an error code, as the RFC asks for a request without credentials |
| A token that is unknown, revoked or malformed | `401` | `Bearer realm="CareBridge", error="invalid_token"` |
| A valid token, but the message names another source | `403` | `Bearer realm="CareBridge", error="insufficient_scope"` |

The `403` names the sources of the token, which its holder knows, and quotes nothing from the message, which may hold
patient data.

**A token is 256 random bits, shown once, and stored only as its SHA-256 hash.** The bits come from Java's `DRBG`,
which implements [NIST SP 800-90A](https://docs.oracle.com/en/java/javase/21/docs/specs/security/standard-names.html#securerandom-number-generation-algorithms),
asked for a [strength of 256 bits](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/security/DrbgParameters.html).
On Linux and macOS, Java's default `SecureRandom` is another generator. Every token begins with `cbs_`, so that a token
that ends up in a file or a log can be recognized, by a person or by a secret scanner. Passwords are stored with bcrypt
because people choose them and they can be guessed; bcrypt makes each guess slow. Nobody can guess 256 random bits, so a
fast hash is enough. NIST SP 800-63B-4 asks for a slow password hash only for [secrets shorter than 112
bits](https://pages.nist.gov/800-63-4/sp800-63b/authenticators/#lookupver), and for longer ones an approved hash, which
SHA-256 is. That section is about look-up secrets, which are used once; applying it to a token that lasts is our own
reading, and no NIST or OWASP text that we found says so for API tokens directly. CareBridge finds the sender by the
hash of what it is sent. It never compares the token itself, so the time of a comparison cannot tell an attacker how
much of a guess was right.

**`scripts/senders.sh` creates, lists and revokes tokens**, like `scripts/users.sh` for users. `create` prints the
token alone on standard output, so that a script can put it straight into a file or a variable without anybody seeing
it. It accepts only sources that are configured. `list` shows names, sources and dates, never a token. `revoke` stops a
token at the next request, because CareBridge looks the token up on every request and keeps nothing in memory. A token
is never deleted, and its name is never given to another one, so that the audit trail ([ADR 22](0022-keep-an-append-only-audit-trail.md)) can still name it.

**To rotate, create a second token for the same sources**, give it to the sender, and then revoke the old one. Both work
in between, so the sender does not have to stop.

**A session does not let anybody send, and a token opens nothing else.** HL7 over HTTP has a [filter chain of its
own](https://docs.spring.io/spring-security/reference/servlet/configuration/java.html#_multiple_httpsecurity_instances)
in Spring Security, which never reads a session ([stateless
authentication](https://docs.spring.io/spring-security/reference/servlet/authentication/session-management.html#stateless-authentication)).
A supervisor who is logged in gets `401` there, like anybody else without a token. Every other address belongs to the
chain for people, which ignores a bearer token. There is no CSRF token for the intake: forgery needs a browser that adds
a credential by itself, such as a cookie, and a browser never adds a bearer token by itself.

**Security says who the sender is; ingestion decides whether the message is theirs.** The security package must know
nothing about HL7, as the architecture tests require. Its filter turns a token into a `Sender`, with a name and its
sources. The HTTP controller asks the parser which source the message names, and compares the two before the message
is stored. The rules did not have to change.

**Neither a token nor a message is ever logged.** A refusal is logged as a warning, with the name of the sender if it
is known, and nothing else.

**MLLP stays as it was**: no login, and the loopback address only. MLLP has no place for a token. Securing it means TLS
with certificates for both sides, or a VPN ([ADR 17](0017-receive-messages-over-mllp.md)), which is out of scope.

## Consequences

- Nobody can send over HTTP until somebody has created a token. The README, the walkthroughs and the tests create one.
- A token is only as safe as the database it is in. Whoever can read the database sees hashes, which do not give the
  token back. Whoever can write to it can add a token of their own, or change the sources of one.
- A token does not expire. It works until somebody revokes it. RFC 6750 advises [short-lived
  tokens](https://www.rfc-editor.org/rfc/rfc6750#section-5.3), which suits tokens that an authorization server hands
  out by itself. A hospital's system is set up by hand, and a token that expires unnoticed would stop admissions.
  Rotation is therefore a task for people, and nothing reminds them of it yet.
- There is no TLS. On the loopback address that is acceptable; across a network a token would travel in plain text,
  and whoever saw it could send until it is revoked. RFC 6750 requires TLS for bearer tokens.
- MLLP is still open on the loopback address. Whoever can reach port 2575 can send in the name of any hospital.
- A sender with a valid token can still send wrong data for its own sources. The token says who sent a message, not
  that its content is right.
- A message without an MSH segment, or from an unknown source, is no longer stored when it comes over HTTP, so the
  operator does not see it. The sender gets the `403` and has to look. Over MLLP such a message is still stored and
  rejected.
- Nothing limits how often somebody may try a token. A guess is hopeless, but the attempts are only logged, not counted.
- Who sent which message was not recorded at first. Since [ADR 22](0022-keep-an-append-only-audit-trail.md), each
  message over HTTP stores the name of its token, and the audit trail records refused requests.
