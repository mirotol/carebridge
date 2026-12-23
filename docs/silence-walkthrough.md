# Walkthrough: a silent sender

This shows how a hospital system that stops sending is noticed, although nothing has failed: first on the overview, and
then as an alert, which needs nobody to look. It takes about five minutes.

CareBridge has to run in its container, because Prometheus, the tool that raises the alerts, runs in one too and cannot
reach `bootRun`. Start everything [as the README describes](../README.md#in-a-container), with a user of either role.
Create a sender token for `hospital-a` and `hospital-a-lab` [as the README shows](../README.md#the-first-user), in the
terminal where you run the commands, so that `$sender_header` names the file with it. Run the commands from the
repository root.

## 1. Lower the limit

`hospital-a` normally counts as silent after four hours. Make that one minute, and start Prometheus:

```bash
HOSPITAL_A_SILENCE_LIMIT=1m \
  docker compose -f infra/compose.yaml --profile app --profile monitoring up --detach --wait app prometheus
```

This makes CareBridge's container again, which logs everybody out.

## 2. Send a message

```bash
curl -i http://127.0.0.1:8080/api/messages/hl7 \
  -H @"$sender_header" \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/adt-a01-admission.hl7
```

Log in at <http://127.0.0.1:8080>. The overview says that `hospital-a` is **Sending**. `hospital-a-lab` has a limit of
12 hours. If it has never sent anything, it is not called silent, because there is nothing to compare with.

Open the alerts of Prometheus at <http://127.0.0.1:9090/alerts>. It lists seven rules. None of them is firing, unless
something else is wrong.

## 3. Wait

Do nothing for a minute and a half. That is what a broken connection looks like from here: no error, no failed message,
only nothing.

The overview now says that `hospital-a` is **Silent**. In Prometheus, `HospitalSystemSilent` is **Firing**. Open it to
read what has happened and what to look at. Prometheus asks every 15 seconds, so it can be a little later than the page.

To see the same in the terminal:

```bash
curl -s http://127.0.0.1:9090/api/v1/alerts
```

## 4. Let the sender come back

Send the message of step 2 again. CareBridge recognizes it and writes nothing twice, but it does show that the
connection works, so it counts. Within half a minute the alert is gone, and the overview says **Sending**.

## 5. Stop CareBridge itself

CareBridge cannot report that it is not running. Prometheus can:

```bash
docker compose -f infra/compose.yaml stop app
```

After about a minute and a half, `CareBridgeDown` is firing. The alert about the silent sender does not come back,
because without CareBridge nobody knows whether the sender is silent.

## 6. Clean up

This stops Prometheus and starts CareBridge with its usual limit:

```bash
docker compose -f infra/compose.yaml --profile monitoring rm --stop --force prometheus
./scripts/start.sh --app
```

## What this does not show

- **Waking somebody up.** Prometheus only shows its alerts. Sending them by email or to a phone is the job of its
  companion [Alertmanager](https://prometheus.io/docs/alerting/latest/alertmanager/), or of the tool that a hospital
  already has.
- **A good limit.** Four and twelve hours are invented. A real limit comes from how a system normally sends, and one
  that sends nothing at night needs a long one. [ADR 31](adr/0031-give-each-sender-a-limit-for-silence.md) explains it.
- **The other rules.** [`alerts.yaml`](../infra/monitoring/alerts.yaml) has them, and
  [ADR 33](adr/0033-ship-alert-rules-with-tests.md) explains them.
