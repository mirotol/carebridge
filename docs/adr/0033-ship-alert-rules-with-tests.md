# 33. Ship alert rules, with tests

Accepted, December 2026

## Context

CareBridge [publishes its numbers](0032-show-health-and-metrics-on-their-own-port.md), but numbers wake nobody up. Whoever
runs it would have to work out which of them matter, and from which value on. We know that best. And a rule that is wrong
does not complain. It is silent, just like one that has nothing to report.

## Decision

**The rules are part of this project**, in [`alerts.yaml`](../../infra/monitoring/alerts.yaml), for
[Prometheus](https://prometheus.io/docs/prometheus/latest/configuration/alerting_rules/):

| Alert | Raised when | Severity |
|---|---|---|
| `CareBridgeDown` | It has not answered for a minute | critical |
| `CareBridgeDatabaseDown` | Its database has not answered for a minute | critical |
| `HospitalSystemSilent` | A source is past its own [limit for silence](0031-give-each-sender-a-limit-for-silence.md) | critical |
| `FhirServerDown` | The FHIR server has not answered for two minutes | critical |
| `MessagesStuck` | A message has not been finished for 30 minutes | warning |
| `CareBridgeBehind` | Messages that could be tried have been left alone, for another five minutes | warning |
| `MessagesFailed` | CareBridge has given up on a message in the last 24 hours | warning |

Critical means that messages do not get through now. A warning can wait until somebody has time. The times are our own
choice. Only the limit for silence is a setting of CareBridge, and the rule reads it from there.

**There is no alert about rejected messages.** The sender has been told, and only the sender can correct them. The overview
shows them.

**The rules have tests**, which run in CI and with `./scripts/test-alerts.sh`. They play invented numbers to the rules with
[promtool](https://prometheus.io/docs/prometheus/latest/configuration/unit_testing_rules/) and check what is raised, and
what is not. An integration test checks that CareBridge really publishes every metric that a rule names, because a rule
about a metric that does not exist is never met.

**Prometheus is part of the stack only on request**, with `--profile monitoring`, for the
[walkthrough](../silence-walkthrough.md). It keeps nothing when its container is removed.

## Consequences

- Nobody is woken up yet. Alertmanager, or the tool that a hospital already has, must deliver the alerts.
- Something has to watch Prometheus too. If it stops, there are no alerts, and that looks like good news.
- After CareBridge has been down for longer than a limit, a source counts as silent until its next message.
- A failed message that nobody can retry, because a newer one has replaced it, keeps its warning for a day.
- Prometheus in its container cannot reach CareBridge when that runs with `bootRun`, which listens on loopback only.
