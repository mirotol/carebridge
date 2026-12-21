# 20. Log in with a session, and give each user one of two roles

Accepted, December 2026

## Context

Until now, whoever could reach CareBridge could read every message and every patient, and only the loopback address
limited who that was. [ADR 13](0013-show-patient-data-only-on-request.md) kept patient data out of sight until somebody
asked for it, but anybody could ask.

Most of the work is about messages: why one failed, and whether to try it again. That needs no patient data. Looking at
what the hospital sent, or at the patient a message is about, does. So does what is planned next: approving a corrected
birth date and reading the audit trail.

The [roadmap](../roadmap.md) rules out an external identity provider, so the login has to live in CareBridge.

## Decision

**A session on the server, with a cookie.** The browser gets a random session ID in a cookie, and CareBridge keeps who
is logged in. A JSON Web Token (JWT) would keep that in the browser instead, signed so that it cannot be changed. That
suits many servers that share no memory, which CareBridge does not have. But a JWT cannot simply be taken back before it
expires, and logging out or disabling a user would need a list of revoked tokens. A session ends on the server at
once. Spring Security does this with a form login, through [Spring Boot's
starter](https://docs.spring.io/spring-boot/reference/web/spring-security.html) `spring-boot-starter-security`.

**Two roles, and one role for each user:**

| | Operator | Supervisor |
|---|---|---|
| List messages, see their problems and attempts, retry | Yes | Yes |
| See the original message, find the patient of a message | No | Yes |
| Search patients, see their visits and lab results | No | Yes |
| Read the audit trail ([ADR 22](0022-keep-an-append-only-audit-trail.md)) | No | Yes |
| Approve an update with another birth date ([ADR 23](0023-let-a-supervisor-approve-another-birth-date.md)) | No | Yes |

That follows ADR 13: the screens without patient data are for everybody who works with messages, and patient data is
for fewer people. The rules are in one place, `SecurityConfiguration`, by address. **Every address that is not listed
there is refused**, also for a supervisor, so a new endpoint is closed until somebody decides who may use it. An
unknown address of somebody who is logged in gets `403` rather than `404`, so nobody can tell an endpoint without a rule
from one that does not exist.

**The API answers `401` and `403` as JSON, and never redirects.** `401` means that nobody is logged in, or the session
has ended. `403` means that the role is not enough, or that the CSRF token is missing. A redirect to a login page would
be no use to the operator UI or to a program. The UI shows the login itself when it gets a `401`, and drops everything
it has loaded first.

**No default user and no default password.** Spring Boot would otherwise create a user called `user` with a password
that it writes to the log. Users are created with `scripts/users.sh`, which asks for the password without showing it. A
password is never an argument or an environment variable, which end up in the shell history and can be seen by other
programs. Scripts, such as the browser tests, can pass it on standard input. The same command changes a password and
disables or enables a user. A user is never deleted, so that the audit trail of M7 can still name them.

**Passwords are stored as bcrypt hashes**, through Spring Security's `DelegatingPasswordEncoder`. Its Javadoc names
bcrypt as the algorithm for new passwords, and every hash names its algorithm in front, such as `{bcrypt}`, so that a
later version can change it. A hash cannot be turned back into the password, and bcrypt is slow on purpose, so that
guessing takes long even with a stolen database. A password needs at least 15 characters and nothing else, as
[NIST SP 800-63B-4](https://pages.nist.gov/800-63-4/sp800-63b.html), section 3.1.1.2, asks for a password that is the
only factor. That section forbids rules about mixing kinds of characters.

**The answer to a failed login never says why.** An unknown name, a wrong password and a disabled user get the same
answer. A disabled user is treated as unknown, so Spring Security checks a dummy password for them too, and the answer
takes about as long.

**The session gets a new ID at login.** Somebody who got a browser to use an ID that they know, before the login, can
do nothing with it afterwards. This is Spring Security's default (session fixation protection), written out in the
configuration. Nobody who is not logged in gets a session at all.

**The session cookie is `HttpOnly` and `SameSite=Strict`.** A script in the page cannot read it, and the browser does
not send it with a request that another site starts. The ID is never in an address.

**CSRF tokens, as Spring Security advises [for single-page
applications](https://docs.spring.io/spring-security/reference/servlet/exploits/csrf.html#csrf-integration-javascript-spa).**
Cross-site request forgery means that another site makes the browser send a request to CareBridge, which the browser
would send with the session cookie. Every request that changes something, the login and the logout included, must carry
a token in the header `X-XSRF-TOKEN`. CareBridge sets it in the cookie `XSRF-TOKEN`, which the UI can read. Another site
can neither read that cookie nor set the header. Spring Security throws the token away at login and logout, so the UI
asks `/api/session` again after both, and gets a new one. `SameSite=Strict` would already stop most of this in today's
browsers, but the token does not depend on the browser.

**Logged out after 15 minutes without activity.** The screen can show patient data, and somebody may walk away from it.
The server ends a session after 15 minutes without a request (`server.servlet.session.timeout`). But the UI asks for news
every five seconds, which would keep the session alive for as long as the page is open. So the UI also logs out after
15 minutes without any input, and takes the time from `/api/session`, so that both always agree. Fifteen minutes is our
own choice: short enough for a screen with patient data, and long enough to read a message and look into the cause.

**HTTP intake is not for people.** `POST /api/messages/hl7` needs neither a login nor a CSRF token, because senders are
programs, not people with a browser. When this was decided, it stayed open to anybody. Since [ADR
21](0021-give-each-sender-a-token.md), each sending system needs a token of its own, and a login does not let anybody
send. MLLP is not HTTP, and none of this applies to it.

**The FHIR server keeps no login**, and stays on the loopback address. CareBridge is the only program that talks to it.

## Consequences

- Patient data is now behind a login and a role. Whoever can log in as a supervisor still sees every patient, because
  the roles say what somebody may do, not for which patients.
- Nobody can use the UI or the API before somebody has created a user. The README says how.
- Sessions live in the memory of CareBridge. A restart logs everybody out, and two copies of CareBridge would not share
  them.
- A user who is disabled, or whose password is changed, stays logged in until their session ends: at most 15 minutes
  without activity, or longer if they keep working. Ending sessions at once would need a list of sessions per user.
- Nothing limits how often somebody may try to log in, and no account is locked after failed attempts. NIST SP
  800-63B-4 asks for such a limit (its section 3.2.2). Bcrypt makes each guess slow, but not slow enough to stop a
  determined guesser on a network. Today only the loopback address limits who can try.
- Bcrypt reads only the first 72 bytes of a password, and Spring Security refuses longer ones. NIST asks to permit at
  least 64 characters, which is fewer than 72 bytes only for characters outside ASCII.
- There is no TLS. On the loopback address that is acceptable. Across a network, passwords and session cookies would
  travel in plain text, so the cookie is not marked `Secure` yet.
- There is a single factor, the password. A second one, such as a code from an app, is not planned.
- Who pressed retry, or who looked at which patient, was not recorded at first. Since [ADR
  22](0022-keep-an-append-only-audit-trail.md), the audit trail records it, and every login and logout.
- The roles are checked by address, not in the code behind it. A new endpoint is refused until it has a rule, and the
  tests list every endpoint for every role.
