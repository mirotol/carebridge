# Walkthrough: a corrected lab result

This shows what happens when a laboratory reports a wrong value and corrects it. It begins with results that arrive
before the patient's admission. It takes a few minutes.

Start everything [as the README describes](../README.md#run-it), with a supervisor among the users, and open the
operator UI at <http://127.0.0.1:8080>. Log in as the supervisor, because this walkthrough looks at a patient.
Messages over HTTP need a sender token for `hospital-a` and `hospital-a-lab`. Create one as the README shows, in the
terminal where you run the commands, so that `$sender_header` names the file with it.
Run the commands from the repository root. They are the same whether CareBridge runs in its container or with
`bootRun`.

The messages are about the same patient and the same order:

| File | Control ID | What it says |
|---|---|---|
| `oru-r01-electrolytes.hl7` | LAB00001 | Four results. Potassium is 5.30, which is too high |
| `adt-a01-admission.hl7` | MSG00001 | The patient is admitted |
| `oru-r01-electrolytes-correction.hl7` | LAB00003 | Potassium was 4.30 |

Begin with empty databases. If you have sent these messages before, CareBridge recognizes them and only repeats its
first answer.

## 1. Send the results too early

```bash
curl -i http://127.0.0.1:8080/api/messages/hl7 \
  -H @"$sender_header" \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/oru-r01-electrolytes.hl7
```

The answer is `500`. The message is stored, but somebody has to look at it. In the UI it is **Failed**. Open it to see
the problem:

> No patient on the FHIR server has this medical record number. Check the number, and retry this message once the
> patient's admission has arrived

CareBridge [does not create a patient from lab results](adr/0016-do-not-create-a-patient-from-lab-results.md).

## 2. Send the admission, and retry

```bash
curl -i http://127.0.0.1:8080/api/messages/hl7 \
  -H @"$sender_header" \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/adt-a01-admission.hl7
```

The answer is `201`. Now choose **Try again now** in the message with the results. The retry works, although a newer
message for the patient has been written: an admission and lab results do not replace each other.

Choose **Find patient**, and open the patient. Under **Lab results** there is an electrolytes panel with four final
results. Potassium is **5.30 mmol/L**, with the flag **High**.

## 3. Change the value without saying so

This sends the first message again with another value. It still calls the result final:

```bash
sed 's/LAB00001/LAB00004/; s/|5.30|/|4.30|/' fixtures/hl7/oru-r01-electrolytes.hl7 |
  curl -i http://127.0.0.1:8080/api/messages/hl7 \
    -H @"$sender_header" \
    -H 'Content-Type: application/hl7-v2' --data-binary @-
```

The answer is `422`, and the message is **Rejected**. The problem is in `OBX[2]-11`, the status of the second result:

> This result is final already, with another value, abnormal flag, reference range or time. To correct it, send it with
> the status C

Nothing was written. Reload the page of the patient, and potassium is still 5.30.

## 4. Send the correction

```bash
curl -i http://127.0.0.1:8080/api/messages/hl7 \
  -H @"$sender_header" \
  -H 'Content-Type: application/hl7-v2' \
  --data-binary @fixtures/hl7/oru-r01-electrolytes-correction.hl7
```

The answer is `201`. Reload the page of the patient. Potassium is now **4.30 mmol/L** with the flag **Normal**, and both
the result and its report are marked **Corrected**. The message had only the potassium, so the other three results are
as they were.

## 5. See the old value

The UI shows only the latest version. The FHIR server has kept the first one too:

```bash
potassium="$(curl -s -G http://127.0.0.1:8090/fhir/Observation --data-urlencode \
  'identifier=https://hospital-a.example/lab1/result|L26-1001/LN/2823-3/1' |
  grep -o 'http[^"]*/Observation/[0-9]*' | head -1)"
curl "$potassium/_history"
```

The answer has two versions, newest first: `corrected` with 4.30, and `final` with 5.30.

## 6. Withdraw the result

The laboratory finds that the blood was from somebody else. This makes a withdrawal from the correction:

```bash
sed 's/LAB00003/LAB00005/; s/|N|||C/|N|||W/' fixtures/hl7/oru-r01-electrolytes-correction.hl7 |
  curl -i http://127.0.0.1:8080/api/messages/hl7 \
    -H @"$sender_header" \
    -H 'Content-Type: application/hl7-v2' --data-binary @-
```

The answer is `201`. After a reload, potassium is still on the page, because somebody may have acted on it. But the value
is struck through, with the words **Withdrawn, do not use**.

[ADR 15](adr/0015-change-a-final-result-only-with-a-correction.md) explains these choices, and
[the mapping document](mappings/oru-r01.md#corrections) has the rules for every status.
