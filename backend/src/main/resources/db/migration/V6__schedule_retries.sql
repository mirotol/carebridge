alter table inbound_message
    -- The number of the latest attempt. Only that attempt may still change the message.
    add column attempt integer not null default 1,
    -- When somebody may (again) start processing the message. While an attempt runs, this is the time at
    -- which we assume that it has died. Empty once the message is finished.
    add column due_at  timestamptz;

-- These were left behind when CareBridge stopped in the middle of processing.
update inbound_message set due_at = now() where status = 'RECEIVED';

alter table inbound_message
    drop constraint inbound_message_status_known,
    add constraint inbound_message_status_known
        check (status in ('RECEIVED', 'SUCCEEDED', 'REJECTED', 'RETRY_PENDING', 'FAILED', 'DUPLICATE')),
    add constraint inbound_message_due_until_finished
        check ((status in ('RECEIVED', 'RETRY_PENDING')) = (due_at is not null));

create index inbound_message_due on inbound_message (due_at) where due_at is not null;
