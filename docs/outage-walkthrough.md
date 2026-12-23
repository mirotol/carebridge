# Walkthrough: an outage

This shows what CareBridge does when the FHIR server goes down while a hospital keeps sending. It takes a few minutes.

Start everything [as the README describes](../README.md#run-it), with a supervisor among the users, and open the
operator UI at <http://127.0.0.1:8080>. Log in as the supervisor, because this walkthrough looks at a patient.
Messages over HTTP need a sender token for `hospital-a` and `hospital-a-lab`. Create one as the README shows, in the
terminal where you run the commands, so that `$sender_header` names the file with it.
Run the commands from the repository root. They send messages and stop the server. Everything else can be seen in the
UI, which refreshes itself every few seconds. The commands are the same whether CareBridge runs in its container or with
`bootRun`; only step 6 differs. Stopping the FHIR server leaves CareBridge's container running.

Two messages are used first, both about the same patient. The second one is a later admission with another surname:

| File | Control ID | Surname | Visit |
|---|---|---|---|
| `adt-a01-admission.hl7` | MSG00001 | Example | V9001 |
| `adt-a01-later-admission.hl7` | MSG00003 | Married | V9002 |

Begin with empty databases. If you have sent these messages before, CareBridge recognizes them and only repeats its
first answer.

## 1. Stop the FHIR server

```bash
docker compose -f infra/compose.yaml stop fhir-server
```

## 2. Send the first admission

```bash
curl -i http://127.0.0.1:8080/api/messages/hl7 \
  -H @"$sender_header" \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/adt-a01-admission.hl7
```

The answer is `202`: the message is stored, and the sender need not do anything. Sending it again does no harm and gives
the same answer.

In the UI, choose **Messages**. The message is **Retrying**. Open it. Under **Attempts** you see why the last attempt failed:

> No usable answer from the FHIR server (ConnectException)

## 3. Send the later admission

```bash
curl -i http://127.0.0.1:8080/api/messages/hl7 \
  -H @"$sender_header" \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/adt-a01-later-admission.hl7
```

This message is **Waiting**. It has to wait for the first one. Otherwise a retry of the first message could later bring
back the old surname.

The **Overview** counts both under **Not finished**, and says how long the oldest one has been there.

## 4. Start the FHIR server again

```bash
docker compose -f infra/compose.yaml up --detach --wait fhir-server
```

Watch the list. Both messages become **Succeeded** without anybody doing anything. The time between attempts doubles
from 10 seconds, so how long it takes depends on how long the server was down.

## 5. See what happened

Open both messages and compare their attempts, newest first:

| MSG00001 | MSG00003 |
|---|---|
| Succeeded | Succeeded |
| Temporary failure | Postponed |
| Temporary failure | |

The number of failed attempts and their reasons depend on the timing. The second message was not tried while it waited.
It was written right after the first one.

Now choose **Find patient** in either message, and open the patient. There is one patient, Ada M Married, with the newer
surname and both visits.

## 6. Let CareBridge give up

After 100 attempts, which take about 24 hours, a message becomes **Failed** and waits for a person. To see this
sooner, start CareBridge again with less patience. This logs you out, because sessions are kept in memory, so log in
again afterwards.

With `bootRun`, stop CareBridge with Ctrl+C and start it again:

```bash
cd backend
CAREBRIDGE_RETRY_MAXATTEMPTS=2 CAREBRIDGE_RETRY_FIRSTWAIT=2s ./gradlew bootRun
```

In the container, Compose passes these two variables on when they are set, and makes the container again with them:

```bash
CAREBRIDGE_RETRY_MAXATTEMPTS=2 CAREBRIDGE_RETRY_FIRSTWAIT=2s \
  docker compose -f infra/compose.yaml --profile app up --detach --wait app
```

When you are done, run `./scripts/start.sh --app` without them, for the usual patience.

Stop the FHIR server as in step 1. Then send a third admission, made from the second one:

```bash
sed 's/MSG00003/MSG00004/; s/V9002/V9003/' fixtures/hl7/adt-a01-later-admission.hl7 |
  curl -i http://127.0.0.1:8080/api/messages/hl7 \
    -H @"$sender_header" \
    -H 'Content-Type: application/hl7-v2' --data-binary @-
```

A few seconds later it appears under **Needs attention**. Open it, start the FHIR server as in step 4, and choose
**Try again now**. The retry works, and the message is **Succeeded**.

If a newer admission for the same patient had been written in the meantime, the retry would have written only the visit,
because the name could be an old one. For the same visit, CareBridge would have refused.
[ADR 18](adr/0018-judge-age-by-the-recorded-time.md) explains this.
