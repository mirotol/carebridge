# Walkthrough: messages from an interface engine

A hospital rarely connects each of its systems to each receiver. An interface engine sits in between. It takes
messages from the hospital's systems, sends them on to whoever needs them, and keeps a copy of each message and each
answer. Mirth Connect is a well-known one. It is now closed source, and [Open Integration
Engine](https://github.com/OpenIntegrationEngine/engine) is its open-source fork.

This walkthrough puts Open Integration Engine 4.7.0 in front of CareBridge. A message goes from `nc`, which plays the
hospital system, to the engine, and from there over MLLP to CareBridge. CareBridge's answer, the ACK, goes back the same
way. It shows the three kinds of answer, and messages for one patient that arrive in the wrong order. It takes about
15 minutes, the first time a bit longer, because the engine is downloaded and built first.

```mermaid
flowchart LR
    nc["nc, as the hospital system"]
    engine["Open Integration Engine<br/>channel CareBridge ADT"]
    cb["CareBridge"]
    fhir["FHIR server"]
    nc -- "MLLP, port 6661" --> engine
    engine -- "MLLP, port 2575" --> cb
    cb --> fhir
```

Start everything [as the README describes](../README.md#run-it), with a supervisor among the users, and open the
operator UI at <http://127.0.0.1:8080>. Log in as the supervisor, because this walkthrough looks at a patient.
Run the commands from the repository root, all in the same terminal, because the later ones use shell variables from the
earlier ones. CareBridge can run in its container or with `bootRun`. Steps 1, 2 and 6 say where the two differ.

Begin with empty databases. If you have sent these messages before, CareBridge recognizes them and only repeats its
first answer.

## 1. Start the engine

The engine is in the Compose file, but only in the profile `engine`, so that `./scripts/start.sh` and CI do not start
it:

```bash
docker compose -f infra/compose.yaml --profile engine up --detach --build --wait engine
```

The project publishes no container image for 4.6 or later, and its last image, 4.5.2, is for Intel processors only. So
[`infra/engine/Dockerfile`](../infra/engine/Dockerfile) builds one from the project's own release: it downloads
[the tarball of 4.7.0](https://github.com/OpenIntegrationEngine/engine/releases/tag/v4.7.0), 243 MB, and refuses it
unless its checksum is the one that the release publishes. Then it follows [the project's own
Dockerfile](https://github.com/OpenIntegrationEngine/engine/blob/v4.7.0/Dockerfile). The engine takes about half a
minute to start.

The engine has an administrator account. In a new installation, version 4.7.0 no longer uses `admin` and `admin`, but
the password in `server.initialadminpassword`, [read only when its database is
created](https://github.com/OpenIntegrationEngine/engine/releases/tag/v4.7.0). The Compose file sets it to
`local-dev-only-engine`, a local value like the database passwords. `ENGINE_ADMIN_PASSWORD` changes it before the first
start.

### How the engine reaches CareBridge

**With CareBridge in its container**, there is nothing to do. Both containers are in the same Compose network, so the
engine reaches CareBridge as `app:2575`, on every kind of Docker. Inside its container, CareBridge listens on all
interfaces; [ADR 24](adr/0024-run-carebridge-in-a-container-as-an-option.md) explains what that allows. Go on with
step 2.

**With `bootRun`**, CareBridge runs on your computer, the engine in a container. The channel sends to `host.docker.internal`, the name of
your computer as the container sees it. But CareBridge listens for MLLP only on `127.0.0.1`, the loopback address,
because MLLP has neither a login nor encryption. Whether a container gets through to a loopback address depends on
Docker:

| Docker | What to do |
|---|---|
| OrbStack on macOS | Nothing. Tried: a connection from a container to `host.docker.internal` arrives on the Mac from `127.0.0.1`, so CareBridge accepts it. [OrbStack's documentation](https://docs.orbstack.dev/docker/network#connecting-to-servers-on-mac) says that `host.docker.internal` reaches servers on the Mac, but not whether that includes servers on loopback only |
| Docker Desktop | Not tried. [Docker's documentation](https://docs.docker.com/desktop/features/networking/networking-how-tos/) says that `host.docker.internal` connects to services on the host, but not to which of its addresses |
| Docker Engine on Linux | Not tried. The Compose file maps `host.docker.internal` to [`host-gateway`](https://docs.docker.com/reference/cli/docker/container/run/#add-host), an address of the host that is not loopback, so CareBridge does not listen there. See below |

On Linux, find the address that the container uses:

```bash
docker compose -f infra/compose.yaml --profile engine exec engine getent hosts host.docker.internal
```

Then start CareBridge with that address instead of `127.0.0.1`, for this walkthrough only. For example, if the address
is `172.17.0.1`:

```bash
cd backend
CAREBRIDGE_MLLP_ADDRESS=172.17.0.1 ./gradlew bootRun
```

This has a cost: every container on the computer can then send messages to CareBridge in the name of any hospital, and so can anything else that can reach that address. Do not use it on a computer that others use, and do
not make it a default. Never use `0.0.0.0`, which means every network the computer is on.

## 2. Load the channel

In an engine, a *channel* connects a source to one or more destinations. The one for CareBridge is in
[`infra/engine/carebridge-adt-channel.xml`](../infra/engine/carebridge-adt-channel.xml), exported from the engine. Its
source listens for MLLP on port 6661 of the container, which Compose makes `127.0.0.1:6661`. Its only destination sends
to CareBridge.

The engine has a REST API on port 8443, over HTTPS with a certificate that it made for itself. That is why `curl` needs
`-k` here: it would otherwise refuse a certificate that nobody has signed. Every request needs the header
`X-Requested-With`, with any value, because the engine's setting `server.api.require-requested-with` is on. First log in, and keep the session cookie in a
file:

```bash
engine=https://127.0.0.1:8443/api
channel=6c5a2f0e-8f3b-4d1a-9c2e-ca7eb71d9e01
jar=$(mktemp)
curl -sk -c "$jar" -H 'X-Requested-With: OpenAPI' \
  --data-urlencode username=admin --data-urlencode password=local-dev-only-engine \
  "$engine/users/_login"
```

The answer says `<status>SUCCESS</status>`. Now store the channel, and start it. `override=true` replaces a channel
with the same ID, so these two commands can be repeated:

```bash
curl -sk -b "$jar" -H 'X-Requested-With: OpenAPI' -H 'Content-Type: application/xml' \
  -X PUT --data-binary @infra/engine/carebridge-adt-channel.xml "$engine/channels/$channel?override=true"
curl -sk -b "$jar" -H 'X-Requested-With: OpenAPI' -X POST "$engine/channels/$channel/_deploy?returnErrors=true"
```

The first answers `{"boolean":true}`, the second nothing.

The channel file sends to `host.docker.internal`, for CareBridge with `bootRun`. **With CareBridge in its container**,
store it with the address `app` by this command instead of the first one, and then start it with the second one. If
you have stored it already, this replaces it:

```bash
sed 's|<remoteAddress>host.docker.internal</remoteAddress>|<remoteAddress>app</remoteAddress>|' \
  infra/engine/carebridge-adt-channel.xml |
  curl -sk -b "$jar" -H 'X-Requested-With: OpenAPI' -H 'Content-Type: application/xml' \
    -X PUT --data-binary @- "$engine/channels/$channel?override=true"
```
 The engine describes its whole API at
<https://127.0.0.1:8443/api>.

### What the engine does by default, and what the channel changes

The channel has no filter and no transformer, so the engine sends each message exactly as it came. The bytes that
CareBridge stores are the bytes of the file. So MSH-11 stays `P`, MSH-12 `2.5.1`, MSH-9 for example `ADT^A03^ADT_A03`,
and MSH-15 and MSH-16 stay empty, which is the original acknowledgment mode. Those are what CareBridge accepts. A system
that asks for the enhanced mode gets `AR`; step 3 shows it.

Three defaults of the engine do not fit, and the channel changes them:

| Setting | Default | In the channel | Why |
|---|---|---|---|
| Answer of the source | An ACK that the engine writes itself, which says only that the engine could read the message | The answer of the destination, CareBridge's ACK | Otherwise the hospital would get `AA` for a message that CareBridge rejects |
| Address of the destination | `127.0.0.1:6660` | `host.docker.internal:2575`, or `app:2575` | CareBridge is outside the engine's container |
| Response timeout | 5 seconds | 30 seconds | CareBridge answers after its first attempt to write to the FHIR server, which can take 10 seconds or more ([ADR 17](adr/0017-receive-messages-over-mllp.md)) |

The rest stays as the engine has it. It works on one message at a time and opens a new connection for each, so the
order in which you send is the order in which CareBridge receives. It keeps every message and every answer. It has no
queue: if CareBridge does not answer, the engine does not try again (step 6).

## 3. The three answers

This sends a file through the engine. It adds the MLLP frame, `0x0B` before the message and `0x1C 0x0D` after it, and
shows the answer with one segment on each line:

```bash
send() { { printf '\013'; cat "$1"; printf '\034\015'; } | nc -w 5 127.0.0.1 6661 | tr '\r' '\n'; }
```

An admission without a medical record number:

```bash
send fixtures/hl7/adt-a01-missing-mrn.hl7
```

```text
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261221013637+0000||ACK^A01^ACK|2C7AGVECJCU7NUZXGDUV|P|2.5.1
MSA|AE|MSG00002
ERR||PID^1^3|101^Required field missing^HL70357|E|MISSING_VALUE^^L|||There is no medical record number (an identifier of type MR)
```

`AE`, *application error*: the message has a problem, and sending it again unchanged will not help. The ACK comes from
CareBridge, as its first segment says: `CAREBRIDGE` is the sending application, and the hospital's `ADT1` the receiving
one. The time and the control ID in MSH-7 and MSH-10 are new for every answer.

A transfer to another bed, ADT^A02. CareBridge does not read this event. The file is made from the admission, with
another event and control ID. In HL7 v2.5.1 an A02 has [the structure
`ADT_A02`](https://www.hl7.eu/HL7v2x/v251/std251/ch03.html#Heading6):

```bash
sed 's/ADT^A01^ADT_A01/ADT^A02^ADT_A02/; s/MSG00001/MSG00011/' fixtures/hl7/adt-a01-admission.hl7 > /tmp/adt-a02.hl7
send /tmp/adt-a02.hl7
```

```text
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261221013637+0000||ACK^A02^ACK|MMN9F5C6TBDSMTAS06N|P|2.5.1
MSA|AR|MSG00011
ERR||MSH^1^9^1^2|201^Unsupported event code^HL70357|E|UNSUPPORTED^^L|||Only ADT\S\A01, ADT\S\A03, ADT\S\A08, ADT\S\A11, ADT\S\A13, ADT\S\A40 and ORU\S\R01 messages are supported
```

`AR`, *application reject*: CareBridge does not take this kind of message at all. ERR-2 points at MSH-9.2, the event.
`\S\` is how HL7 writes its own component separator `^` inside a text.

The same happens to a message that asks for the enhanced acknowledgment mode, with `AL` and `NE` in MSH-15 and MSH-16.
[HL7's own MLLP example](https://www.hl7.org/documentcenter/public/wg/inm/mllp_transport_specification.PDF) has such a
header:

```bash
sed 's/|P|2.5.1/|P|2.5.1|||AL|NE/; s/MSG00001/MSG00012/' fixtures/hl7/adt-a01-admission.hl7 > /tmp/adt-a01-enhanced.hl7
send /tmp/adt-a01-enhanced.hl7
```

```text
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261221013637+0000||ACK^A01^ACK|1W57RYIW6QLXS9R31W6C|P|2.5.1
MSA|AR|MSG00012
ERR||MSH^1^15|207^Application internal error^HL70357|E|UNSUPPORTED^^L|||Enhanced acknowledgment mode is not supported. MSH-15 and MSH-16 must both be empty, or NE and AL
```

The third answer, `AA`, comes in the next step.

The engine has noticed the difference. It counts an `AE` or `AR` as an error:

```bash
curl -sk -b "$jar" -H 'X-Requested-With: OpenAPI' -H 'Accept: application/json' "$engine/channels/$channel/statistics"
```

```json
{"channelStatistics":{"serverId":"0f480658-a4d8-4ea0-bb91-5e3d4d067dab","channelId":"6c5a2f0e-8f3b-4d1a-9c2e-ca7eb71d9e01","received":3,"sent":0,"error":3,"filtered":0,"queued":0}}
```

In a hospital, an engine shows such errors to its own operators, who then talk to the sender or to CareBridge. In the
operator UI of CareBridge, all three are **Rejected**.

## 4. Events in the wrong order

Three messages about the same patient, 12345, and the same visit, V9001. EVN-2 is the time when each one was recorded,
in New York time:

| File | Control ID | Event | Recorded | What it says |
|---|---|---|---|---|
| `adt-a01-admission.hl7` | MSG00001 | A01 admission | 19 Dec, 08:30 | Ada M Example is admitted at 08:15 |
| `adt-a03-discharge.hl7` | MSG00004 | A03 discharge | 19 Dec, 16:50 | She left at 16:40 |
| `adt-a08-new-name.hl7` | MSG00005 | A08 update | 20 Dec, 09:00 | Her surname is now Married. PV1-45, the discharge time, is empty |

Engines and their queues can deliver messages late, for example after an outage. Send them in exactly the wrong order,
the newest first:

```bash
send fixtures/hl7/adt-a08-new-name.hl7
send fixtures/hl7/adt-a03-discharge.hl7
send fixtures/hl7/adt-a01-admission.hl7
```

```text
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261221013644+0000||ACK^A08^ACK|RUT4TJZIPW0H2PR3ZL9|P|2.5.1
MSA|AA|MSG00005
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261221013644+0000||ACK^A03^ACK|24XET89EI07WJD9S66PS|P|2.5.1
MSA|AA|MSG00004
ERR||PID^1|207^Application internal error^HL70357|W|SUPERSEDED^^L|||A newer message has already written this patient's data, so the data in this one was not used
ERR||PV1^1|207^Application internal error^HL70357|W|SUPERSEDED^^L|||A newer message has already written this visit, so the visit data in this one was not used
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261221013644+0000||ACK^A01^ACK|1T1SDGEFBP7DUI6Y0C7X|P|2.5.1
MSA|AA|MSG00001
ERR||PID^1|207^Application internal error^HL70357|W|SUPERSEDED^^L|||A newer message has already written this patient's data, so the data in this one was not used
ERR||PV1^1|207^Application internal error^HL70357|W|SUPERSEDED^^L|||A newer message has already written this visit, so the visit data in this one was not used
```

All three are `AA`, *application accept*: nobody has to do anything. `W` in ERR-4 marks a warning. What happened:

1. **The update** arrives first. CareBridge knows nobody yet, so it creates Ada M Married and her visit. The visit has
   not ended as far as anybody knows, so it is `in-progress`.
2. **The discharge** was recorded earlier than the update. Its name and its visit data are older than what the update
   wrote, so they are left out, with the two warnings. But the update said nothing about the end of the visit, so the
   end of the discharge is still used: the visit is now `finished`, at 16:40.
3. **The admission** is the oldest. Its name and its visit data are outdated as well. It does not reopen the visit,
   because its empty PV1-45 says nothing about an end. Nothing is left to write, and the message has succeeded.

The end of a visit is compared on its own, apart from the rest of the visit, so that an update that does not mention
the end cannot overtake a discharge. [ADR 18](adr/0018-judge-age-by-the-recorded-time.md) explains the recorded time,
and [ADR 19](adr/0019-reopen-a-visit-only-when-told.md) the end of a visit. Sent in the order in which they were recorded,
the three give the same patient and the same visit. The integration tests check this for two orders, and this
walkthrough adds a third.

## 5. See the result

In the operator UI, **Messages** now lists all six, newest first:

| Status | Type | Control ID | First problem |
|---|---|---|---|
| Succeeded, 2 warnings | Admission | MSG00001 | Warning at PID: A newer message has already written this patient's data… (+1 more) |
| Succeeded, 2 warnings | Discharge | MSG00004 | The same |
| Succeeded | Patient update | MSG00005 | |
| Rejected | Admission | MSG00012 | MSH-15: Enhanced acknowledgment mode is not supported… |
| Rejected | Unknown type | MSG00011 | MSH-9: Only ADT^A01, ADT^A03, ADT^A08, ADT^A11, ADT^A13, ADT^A40 and ORU^R01 messages are supported |
| Rejected | Admission | MSG00002 | PID-3: There is no medical record number… |

**With warnings** shows only the two late ones. Open the discharge, choose **Find patient**, and open the patient. Ada M
Married has one visit, V9001, from 19 Dec 2026, 08:15:00 UTC−05:00 to 16:40:00 UTC−05:00, with the status
**finished**.

The FHIR server says the same. This finds its visit, an Encounter, by the visit number.
[`_elements`](https://hl7.org/fhir/R4/search.html#elements) asks for only the status and the period:

```bash
curl -s 'http://127.0.0.1:8090/fhir/Encounter?identifier=https://hospital-a.example/visit|V9001&_elements=status,period'
```

The answer is a search result, a Bundle. Inside it is the visit:

```json
"resource": {
  "resourceType": "Encounter",
  "id": "4049",
  "meta": { "versionId": "2", … },
  "status": "finished",
  "period": {
    "start": "2026-12-19T08:15:00-05:00",
    "end": "2026-12-19T16:40:00-05:00"
  }
}
```

`versionId` 2 says that the visit was written twice: by the update and by the discharge. The admission wrote nothing.
Its history shows both versions, the first one still `in-progress` and without an end. Use the `id` from your answer:

```bash
curl -s 'http://127.0.0.1:8090/fhir/Encounter/4049/_history?_elements=status,period'
```

The patient, by the medical record number, was written only once, by the update:

```bash
curl -s 'http://127.0.0.1:8090/fhir/Patient?identifier=https://hospital-a.example/mrn|12345&_elements=name'
```

```json
"name": [ {
  "use": "official",
  "family": "Married",
  "given": [ "Ada", "M" ]
} ]
```

The engine has counted six messages now. Three were sent, and three are errors:

```bash
curl -sk -b "$jar" -H 'X-Requested-With: OpenAPI' -H 'Accept: application/json' "$engine/channels/$channel/statistics"
```

```json
{"channelStatistics":{"serverId":"0f480658-a4d8-4ea0-bb91-5e3d4d067dab","channelId":"6c5a2f0e-8f3b-4d1a-9c2e-ca7eb71d9e01","received":6,"sent":3,"error":3,"filtered":0,"queued":0}}
```

## 6. When CareBridge does not answer

Stop CareBridge: `bootRun` with Ctrl+C, or its container with
`docker compose -f infra/compose.yaml stop app`. Then send one more admission:

```bash
sed 's/MSG00001/MSG00013/' fixtures/hl7/adt-a01-admission.hl7 > /tmp/adt-a01-down.hl7
send /tmp/adt-a01-down.hl7 | od -c
```

```text
0000000   \v 034  \n
0000003
```

The engine answers with an empty frame: the start byte, nothing, and the end, whose `\r` the function has made a
`\n`. There is no ACK at all. A hospital system treats that as a failure and has to send the message again later. The
engine marks it as an error. With `bootRun` the error is `Connection refused`; with the container stopped, the engine
cannot even find the name `app`. It does not try again by itself, because the channel has no queue. With a queue the engine would keep the message and send it as soon as CareBridge is back, but then it could only
answer the hospital with its own ACK, before CareBridge has seen the message. A real installation would choose one of
the two. Start CareBridge again: `./gradlew bootRun` in `backend/`, or `./scripts/start.sh --app`.

## 7. Stop the engine

```bash
docker compose -f infra/compose.yaml --profile engine stop engine
rm -f "$jar" /tmp/adt-a02.hl7 /tmp/adt-a01-enhanced.hl7 /tmp/adt-a01-down.hl7
```

The engine keeps its own copy of every message and answer, in the volume `carebridge_engine-appdata`. To delete it,
with the channel and the administrator account:

```bash
docker compose -f infra/compose.yaml --profile engine rm --stop --force engine
docker volume rm carebridge_engine-appdata
```

## What this does not show

- **Security.** Nothing between the engine and CareBridge is encrypted or signed in, and both MLLP ports accept anybody
  who can reach them. That is why everything listens on loopback only. A real connection needs TLS with certificates
  for both sides, or a VPN.
- **The engine's own interface.** The Administrator, a desktop program, shows each message and answer of a channel.
  This walkthrough uses only the REST API. Nobody has tried the Administrator with this setup.
- **Transforming.** Engines are often used to change messages on the way, for example to fill MSH-11 or to remove
  MSH-15 and MSH-16. This channel changes nothing, so that a problem in a message is seen by CareBridge and the sender
  hears of it.
