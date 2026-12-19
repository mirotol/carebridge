-- One row for each message a source system has sent us, saved before any processing.
create table inbound_message (
    id          uuid        primary key default gen_random_uuid(),
    status      text        not null default 'RECEIVED',
    -- The bytes exactly as received. Not text: the sender's character set is only known after parsing.
    payload     bytea       not null,
    received_at timestamptz not null default now(),

    constraint inbound_message_status_known
        check (status in ('RECEIVED', 'SUCCEEDED', 'REJECTED', 'FAILED')),
    constraint inbound_message_payload_not_empty
        check (octet_length(payload) > 0)
);
