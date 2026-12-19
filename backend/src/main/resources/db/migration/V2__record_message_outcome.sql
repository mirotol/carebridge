alter table inbound_message
    -- Both stay empty when the header could not be trusted or read.
    add column source       text,
    add column control_id   text,
    -- The first message with the same source and control ID.
    add column duplicate_of uuid references inbound_message (id),
    -- Why a message was rejected. Names fields, never their values, which are patient data.
    add column issues       jsonb not null default '[]';

alter table inbound_message drop constraint inbound_message_status_known;
alter table inbound_message
    add constraint inbound_message_status_known
        check (status in ('RECEIVED', 'SUCCEEDED', 'REJECTED', 'FAILED', 'DUPLICATE')),
    add constraint inbound_message_duplicate_names_original
        check ((status = 'DUPLICATE') = (duplicate_of is not null));

-- Lets the database decide which message came first, even when two arrive at the same moment.
create unique index inbound_message_control_id_used_once
    on inbound_message (source, control_id)
    where duplicate_of is null;
