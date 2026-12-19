alter table inbound_message
    -- What the message writes for its patient, such as an admission or a laboratory order. A message can undo
    -- a newer one only if they have a key in common. Order numbers are patient data, so this stays in here.
    add column writes text[];

-- Until now, every message that could be read was an admission.
update inbound_message set writes = array['admission'] where patient_key is not null;

alter table inbound_message
    -- A message without a key could be restarted at any time, so there must be at least one.
    add constraint inbound_message_patient_has_writes
        check ((patient_key is null) = (writes is null) and cardinality(writes) > 0);
