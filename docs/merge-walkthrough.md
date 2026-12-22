# Walkthrough: two records of one person

A hospital registers the same person twice, and later merges the two records. This shows how the visits come together,
how a late lab result with the old number still reaches the right record, and how CareBridge refuses to merge two people
who only seem to be the same. The last step takes back a discharge and an admission. It takes about ten minutes.

Start everything [as the README describes](../README.md#run-it), with a supervisor among the users, and open the
operator UI at <http://127.0.0.1:8080>. Log in as the supervisor, because this walkthrough looks at patients.
Messages over HTTP need a sender token for `hospital-a` and `hospital-a-lab`. Create one as the README shows, in the
terminal where you run the commands, so that `$sender_header` names the file with it.
Run the commands from the repository root. They are the same whether CareBridge runs in its container or with
`bootRun`.

Begin with empty databases. If you have sent these messages before, CareBridge recognizes them and only repeats its
first answer.

Every message over HTTP is sent in the same way, so make a short command for it first. It sends what it reads, and shows
CareBridge's answer and the HTTP status:

```bash
send() {
  curl -s -w '\nHTTP %{http_code}\n' http://127.0.0.1:8080/api/messages/hl7 \
    -H @"$sender_header" -H 'Content-Type: application/hl7-v2' --data-binary @-
}
```

## 1. Register the same person twice

Ada M Example is admitted with the record number 12345. Two days later nobody finds her record, and she gets another one
with the number 67890:

```bash
send < fixtures/hl7/adt-a01-admission.hl7
send < fixtures/hl7/adt-a01-second-record.hl7
```

Both answers end with `HTTP 201`. In the UI, choose **Patients** and search for the family name `Example`. There are two
patients who look the same, each with one visit. CareBridge
[does not guess](adr/0005-reject-rather-than-guess.md) that they are one person.

## 2. Try to merge somebody else

Bea M Example was born on another day. The hospital registers her as 67891, and then merges her into Ada's record by
mistake. Both messages are made from the examples with `sed`:

```bash
sed 's/MSG00009/MSG00014/; s/67890/67891/; s/V9004/V9005/; s/Ada^M/Bea^M/; s/19700517/19700715/' \
  fixtures/hl7/adt-a01-second-record.hl7 | send
sed 's/MSG00010/MSG00015/; s/67890/67891/' fixtures/hl7/adt-a40-merge.hl7 | send
```

The admission works. The merge gets `HTTP 422`, and nothing has been moved:

```json
{
  "status": "REJECTED",
  "type": "PATIENT_MERGE",
  "issues": [
    {
      "severity": "ERROR",
      "code": "AMBIGUOUS_PATIENT",
      "location": "PID-7",
      "description": "The two patients and this message do not all have the same birth date, so they may be different people. If a date is wrong, it has to be corrected first with an update (ADT^A08). The merge can then be sent again with a new control ID"
    }
  ]
}
```

The real answer is on one line and has a few more fields. Open the message in the UI: nobody can approve it, because a
wrong merge cannot simply be undone.

## 3. Merge the two records

Now the right merge. Hospital systems normally send over MLLP, so this one does too. `nc` adds nothing to the message,
so the command adds the three bytes that MLLP needs:

```bash
{ printf '\013'; cat fixtures/hl7/adt-a40-merge.hl7; printf '\034\015'; } | nc -w 5 127.0.0.1 2575 | tr '\r' '\n'
```

The answer is an acknowledgment (ACK). `AA` says that the merge has been done. The time and the ID in the first line are
new each time:

```text
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261222040056+0000||ACK^A40^ACK|1A4G24JABGDLOWIBJKVX|P|2.5.1
MSA|AA|MSG00010
```

The message says that 12345 stays (PID-3) and 67890 is retired (MRG-1). For comparison, the merge from step 2 would get
this answer over MLLP:

```bash
{ printf '\013'; sed 's/MSG00010/MSG00016/; s/67890/67891/' fixtures/hl7/adt-a40-merge.hl7; printf '\034\015'; } |
  nc -w 5 127.0.0.1 2575 | tr '\r' '\n'
```

```text
MSH|^~\&|CAREBRIDGE|CB|ADT1|HOSP_A|20261222040056+0000||ACK^A40^ACK|EJYVI9MOXO9WIIYW499|P|2.5.1
MSA|AE|MSG00016
ERR||PID^1^7|204^Unknown key identifier^HL70357|E|AMBIGUOUS_PATIENT^^L|||The two patients and this message do not all have the same birth date, so they may be different people. If a date is wrong, it has to be corrected first with an update (ADT\S\A08). The merge can then be sent again with a new control ID
```

## 4. Look for the old number

In the UI, choose **Patients** and **Record number**. Search for the number `67890`, assigned by
`https://hospital-a.example/mrn`. There are two matches:

- The record that stays, with the number 12345. Below it is **Retired: 67890**.
- The old record, marked **Replaced, do not use**. It is still found, because somebody may be looking for it.

Open the old record. It says first that it was replaced. It has no visits and no lab results any more, and says that
this does not mean that the person has none. Choose **Open the record that replaced it**: there are both visits, V9001
and V9004.

## 5. Send a late lab result with the old number

The laboratory has not heard of the merge, and sends a result for 67890:

```bash
send < fixtures/hl7/oru-r01-retired-number.hl7
```

The answer is `HTTP 201`, with a warning at PID-3:

> A merge has retired this medical record number, so the message counts for the surviving patient. What it says about the
> patient's own data is not used

Open this message in the UI and choose **Find patient**. You see the record that stays. Open it, and the potassium of
**4.10 mmol/L** is under **Lab results**.

## 6. Take back a discharge and an admission

Ada is discharged from her first visit, but it was a mistake, and the hospital cancels the discharge (A13):

```bash
send < fixtures/hl7/adt-a03-discharge.hl7
send < fixtures/hl7/adt-a13-cancel-discharge.hl7
```

Between the two, the visit V9001 is `finished` and has an end. Afterwards it is `in-progress` again, without one.

Another visit is entered for her, V9002, and half an hour later its admission is cancelled (A11). The second message is
made from the example for V9001:

```bash
send < fixtures/hl7/adt-a01-later-admission.hl7
sed 's/MSG00008/MSG00017/; s/V9001/V9002/; s/20261219094500/20261220150000/g; s/202612190815/202612201420/; s/Example/Married/' \
  fixtures/hl7/adt-a11-cancel-admission.hl7 | send
```

All four answers are `HTTP 201`. Reload the patient's page. The visit V9002 is still in the list, marked **cancelled**.
Her name is now Ada M Married, because the later admission has her new surname.

## Clean up

Revoke the sender token, here with the name from the README, and delete the file with it:

```bash
./scripts/senders.sh revoke demo-sender
rm "$sender_header"
```

## Where the rules are

- [ADR 26](adr/0026-merge-patients-with-the-servers-operation.md) says why the FHIR server moves the data, when
  CareBridge refuses, and what the server cannot merge. [The mapping document](mappings/adt-a40.md) has the fields.
- [ADR 25](adr/0025-take-back-a-discharge-or-an-admission.md) has the rules for A13 and A11, also for messages that
  arrive in the wrong order.
