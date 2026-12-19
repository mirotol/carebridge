# Walkthrough: an outage

This shows what CareBridge does when the FHIR server goes down while a hospital keeps sending. It takes a few minutes.

Start everything [as the README describes](../README.md#run-it). You also need [`jq`](https://jqlang.org/). Run the
commands from the repository root. Two messages are used, both about the same patient. The second one is a later
admission with another surname:

| File | Surname | Visit |
|---|---|---|
| `adt-a01-admission.hl7` | Example | V9001 |
| `adt-a01-later-admission.hl7` | Married | V9002 |

Begin with empty databases. If you have sent these messages before, CareBridge recognizes them and only repeats its
first answer.

## 1. Stop the FHIR server

```bash
docker compose -f infra/compose.yaml stop fhir-server
```

## 2. Send the first admission

```bash
first=$(curl -s http://127.0.0.1:8080/api/messages/hl7 \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/adt-a01-admission.hl7 | jq -r .id)
curl -s "http://127.0.0.1:8080/api/messages/$first" | jq '{status, issues}'
```

```json
{
  "status": "RETRY_PENDING",
  "issues": [
    {
      "severity": "ERROR",
      "code": "NOT_WRITTEN",
      "location": null,
      "description": "The admission could not be written to the FHIR server yet. CareBridge will try again"
    }
  ]
}
```

The HTTP status was `202`: the message is stored, and the sender need not do anything. Sending it again does no harm
and gives the same answer.

## 3. Send the later admission

```bash
second=$(curl -s http://127.0.0.1:8080/api/messages/hl7 \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/adt-a01-later-admission.hl7 | jq -r .id)
curl -s "http://127.0.0.1:8080/api/messages/$second" | jq -r .status
```

```text
WAITING
```

It has to wait for the first one. Otherwise a retry of the first message could later bring back the old surname.

## 4. Start the FHIR server again

```bash
docker compose -f infra/compose.yaml up --detach --wait fhir-server
```

Now wait for the next attempt. The time between attempts doubles from 10 seconds, so it depends on how long the server
was down:

```bash
until [ "$(curl -s "http://127.0.0.1:8080/api/messages/$second" | jq -r .status)" = SUCCEEDED ]; do sleep 2; done
```

## 5. See what happened

```bash
for id in "$first" "$second"; do
  curl -s "http://127.0.0.1:8080/api/messages/$id/attempts" | jq -r '.[] | "\(.number) \(.outcome) \(.reason // "")"'
  echo
done
```

```text
1 TEMPORARY_FAILURE No usable answer from the FHIR server (ConnectException)
2 TEMPORARY_FAILURE No usable answer from the FHIR server (NoHttpResponseException)
3 SUCCEEDED

1 POSTPONED
2 SUCCEEDED
```

The number of failed attempts and their reasons depend on the timing.

The second message was not tried while it waited. It was written right after the first one.

```bash
curl -s -G http://127.0.0.1:8080/api/patients \
  --data-urlencode 'identifier=https://hospital-a.example/mrn|12345' | jq -r '.patients[].name'
curl -s -G http://127.0.0.1:8090/fhir/Encounter \
  --data-urlencode 'subject:Patient.identifier=https://hospital-a.example/mrn|12345' | jq .total
```

```text
Ada M Married
2
```

There is one patient, with the newer surname, and both visits.

## If the outage lasts longer

After 100 attempts, which take about 24 hours, the message becomes `FAILED` and waits for a person. This tries it again:

```bash
curl -s -X POST "http://127.0.0.1:8080/api/messages/$first/retry" | jq
```

Here the answer is `409`, because the message has already been written.
