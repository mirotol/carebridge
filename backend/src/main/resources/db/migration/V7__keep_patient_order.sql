create sequence inbound_message_patient_order;

alter table inbound_message
    -- Whose message this is: the record number with its authority. Patient data, so it stays in here.
    add column patient_key             text,
    -- The place among the messages for that patient. Given when the message is first read, because only
    -- then do we know the patient.
    add column patient_order           bigint,
    -- The attempts made before somebody last restarted the message, which no longer count.
    add column attempts_before_restart integer not null default 0,

    drop constraint inbound_message_status_known,
    add constraint inbound_message_status_known
        check (status in ('RECEIVED', 'WAITING', 'SUCCEEDED', 'REJECTED', 'RETRY_PENDING', 'FAILED', 'DUPLICATE')),
    drop constraint inbound_message_due_until_finished,
    add constraint inbound_message_due_until_finished
        check ((status in ('RECEIVED', 'WAITING', 'RETRY_PENDING')) = (due_at is not null)),
    add constraint inbound_message_patient_has_order
        check ((patient_key is null) = (patient_order is null));

create index inbound_message_patient on inbound_message (patient_key, patient_order);

alter table processing_attempt
    drop constraint processing_attempt_outcome_known,
    add constraint processing_attempt_outcome_known
        check (outcome in
            ('SUCCEEDED', 'REJECTED', 'DUPLICATE', 'POSTPONED', 'TEMPORARY_FAILURE', 'PERMANENT_FAILURE'));
