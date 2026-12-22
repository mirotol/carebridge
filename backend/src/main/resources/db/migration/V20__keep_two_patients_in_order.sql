alter table inbound_message
    -- A merge is about two patients. This is the record number that it retires, and patient_key is the one that
    -- survives. Empty for every other message. Patient data, so it stays in here. No message has one yet, because
    -- CareBridge still refuses merges.
    add column second_patient_key text,
    add constraint inbound_message_second_patient_needs_first
        check (second_patient_key is null or patient_key is not null);

create index inbound_message_second_patient on inbound_message (second_patient_key, patient_order)
    where second_patient_key is not null;

-- The record numbers that a merge has retired. The messages of a retired number are in the queue of the surviving
-- one, so patient_key and second_patient_key never hold a retired number.
create table retired_patient (
    -- Both are patient data.
    retired_key   text primary key,
    -- Never retired itself. If this number is retired later, the row gets the new one.
    surviving_key text not null,

    constraint retired_patient_survived_by_another
        check (retired_key <> surviving_key)
);

create index retired_patient_survivor on retired_patient (surviving_key);
