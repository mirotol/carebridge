-- One row for each time we tried to process a message. Messages from before this table have none.
create table processing_attempt (
    message_id  uuid        not null references inbound_message (id),
    number      integer     not null,
    started_at  timestamptz not null default now(),
    -- Both stay empty while the attempt runs, and for good if CareBridge stops in the middle of it.
    finished_at timestamptz,
    outcome     text,
    -- Why the attempt failed. Never contains patient data.
    reason      text,

    primary key (message_id, number),
    constraint processing_attempt_number_positive
        check (number > 0),
    constraint processing_attempt_outcome_known
        check (outcome in ('SUCCEEDED', 'REJECTED', 'DUPLICATE', 'TEMPORARY_FAILURE', 'PERMANENT_FAILURE')),
    constraint processing_attempt_finished_with_outcome
        check ((finished_at is null) = (outcome is null)),
    constraint processing_attempt_failure_has_reason
        check ((reason is not null) = coalesce(outcome in ('TEMPORARY_FAILURE', 'PERMANENT_FAILURE'), false))
);
