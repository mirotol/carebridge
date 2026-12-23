# 24. Run CareBridge in a container, as an option

Accepted, December 2026

## Context

Until now, trying CareBridge needed Docker for the FHIR server and the databases, and Java 21 and Node 24 for
CareBridge itself, which ran with `./gradlew bootRun`. That suits development, but a visitor who wants to see the demo
has to install two toolchains first.

CareBridge listens on the loopback address only, for HTTP and for MLLP (`server.address` and `carebridge.mllp.address`
in `application.yaml`). There is no TLS yet, and MLLP has no login, so nothing else should be able to connect. Inside a
container, loopback is the container's own. Docker forwards a published port to the container's network interface,
not to its loopback, so a server that listens on loopback only cannot be reached from outside the container at all.

## Decision

**An opt-in Compose profile.** The service `app` in `infra/compose.yaml` has the
[profile](https://docs.docker.com/reference/compose-file/profiles/) `app`, like the interface engine has `engine`.
`./scripts/start.sh --app` builds the image and starts it with the rest, and waits until it is healthy.
`./scripts/start.sh` without the flag, and CI's existing jobs, do what they did before. `bootRun` stays the way to
develop: it needs no image build after a change, and the tests and the browser tests use it.

**A multi-stage image, built from the checkout.** The `Dockerfile` in the repository root

- builds the operator UI in a Node stage, with the same `npm ci` and `npm run build` as the Gradle tasks;
- builds the jar in a JDK stage with the Gradle wrapper, and skips the two Node tasks, because the UI is already there;
- runs the jar on a JRE, as a user of its own without a login, never as root.

All three base images are Docker Official Images, pinned to full versions as `infra/engine/Dockerfile` does: Node
24.24.0, and Eclipse Temurin 21.0.13.1 as JDK and as JRE. Docker's [official-images
library](https://github.com/docker-library/official-images) lists their tags and the repositories that they are built
from. A tag can be rebuilt for updates of the operating system; a digest would freeze it, at the cost of more upkeep.

The image holds no settings that are secret. The database password and the addresses come from Compose, as
environment variables, the same names that `bootRun` reads. A `.dockerignore` lets in only `backend/` and `frontend/`,
without their build output, so that notes, local configuration or copies of specifications cannot end up in an image.

**All interfaces inside the container, loopback on the host.** In the Compose service only, `SERVER_ADDRESS` and
`CAREBRIDGE_MLLP_ADDRESS` are `0.0.0.0`, through [Spring Boot's environment
variables](https://docs.spring.io/spring-boot/4.2/reference/features/external-config.html#features.external-config.typesafe-configuration-properties.relaxed-binding.environment-variables).
The ports are published on the host's `127.0.0.1` only. `application.yaml` keeps loopback as its default, so `bootRun`
and the jar on any other machine are as closed as before.

Who can connect then:

| From | Before (`bootRun`) | Container |
|---|---|---|
| Programs on this computer | Yes | Yes, through the published ports |
| Other computers | No | No, on current Docker. See below |
| Containers in the same Compose project: the databases, the FHIR server, the engine | Only with the engine walkthrough's workaround on Linux | Yes, as `app:8080` and `app:2575` |

The last row is the price. Any container in the project can send MLLP in the name of any hospital, and reach the login.
We accept it because they are all ours, and because the engine needs exactly that: it now sends to `app:2575` inside
the network, on every kind of Docker, without the loopback question of the [engine
walkthrough](../engine-walkthrough.md#how-the-engine-reaches-carebridge).

[Docker's documentation](https://docs.docker.com/engine/network/port-publishing/) warns that before Docker Engine
28.0.0, hosts on the same network segment can reach ports published to localhost. That is a risk on an old Docker Engine
on Linux. The port is never published on `0.0.0.0` of the host.

**The commands run where CareBridge runs.** `scripts/users.sh` and `scripts/senders.sh` go through `scripts/jar.sh`.
When the container runs, it runs the command there with `docker compose exec`, with the container's database settings,
so the visitor needs no Java. Otherwise it runs the jar on this computer, as before. Passwords still go through standard
input or a terminal, never an argument or an environment variable. A terminal is given to the container only when both
standard input and standard output are one, so that a password can be asked for, and so that a token on standard output
is not mixed with the messages on standard error.

The audit trail names the operating-system user who ran a command ([ADR 22](0022-keep-an-append-only-audit-trail.md)).
In the container that would be its own user, `carebridge`, for everybody. So the script passes the name of the user on
this computer as `user.name`. It is a claim, as it was before: anybody who may run the jar can pass another name.

## Left out

- **Publishing the image** to a registry. It is built from the checkout, so it always matches the code.
- **Hardening of the container**, such as a read-only file system, dropped capabilities or limits for memory and CPU.
  The JVM sizes its heap from the memory that the container may use.
- **TLS.** Still the reason for loopback on the host ([ADR 20](0020-log-in-with-a-session-and-two-roles.md)).

## Consequences

- A visitor needs Docker, `curl` and `bash`. The first `./scripts/start.sh --app` downloads the base images, Gradle and
  the libraries; later builds reuse what has not changed.
- The image is about 285 MB to download and about 800 MB on disk. The jar alone is
  about 190 MB, most of it the FHIR libraries and their definitions; the JRE and Ubuntu make most of the rest.
- Since [ADR 32](0032-show-health-and-metrics-on-their-own-port.md), the healthcheck also asks whether CareBridge can
  store a message, and port 8082 is published on the host's `127.0.0.1` like the others.
- The container and `bootRun` use the same host ports, 8080, 8082 and 2575, and the same message database. Only one of them
  can run at a time.
- When the container runs, `APP_DB_URL` on this computer no longer decides where a command writes: the container's
  setting does.
- Stopping the FHIR server does not stop CareBridge's container, so the outage walkthrough works as before. Changing
  CareBridge's settings, as that walkthrough does, means making the container again, which logs everybody out, as a
  restart of `bootRun` does.
