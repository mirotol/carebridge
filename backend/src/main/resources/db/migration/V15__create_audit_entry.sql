-- Who did what in CareBridge: logins, looking at patient data, retries, refused senders, and what the commands of
-- the jar change. Never a patient's name, record number or birth date, a search term, a password or a token: an
-- entry names a message or a patient only by CareBridge's message ID or the FHIR server's resource ID.
create table audit_entry (
    -- In the order the entries were added. Also the place where a page of the list ends.
    id          bigint      generated always as identity primary key,
    -- The database's clock, at the moment of the insert rather than the start of the transaction.
    occurred_at timestamptz not null default clock_timestamp(),
    -- What happened, such as LOGIN or PATIENT_VIEWED. The application's AuditEvent lists them.
    event       text        not null,
    -- USER: somebody who logged in, or tried to. SENDER: a sending system, by the name of its token.
    -- COMMAND_LINE: the user of the operating system who ran a command of the jar. UNKNOWN: nobody we know.
    actor_type  text        not null,
    actor_name  text,
    -- What the entry is about, if anything.
    message_id  uuid,
    patient_id  text,
    -- The user or sender token that a command created or changed.
    subject     text,
    -- A few words from a fixed set that CareBridge writes, such as "family name" or a role. Never what a person typed.
    detail      text,
    -- How many patients a search or a lookup found, and whether there were more than it showed.
    found       integer,
    found_more  boolean,

    constraint audit_entry_actor_known
        check (actor_type in ('USER', 'SENDER', 'COMMAND_LINE', 'UNKNOWN')),
    constraint audit_entry_actor_named
        check ((actor_type = 'UNKNOWN') = (actor_name is null)),
    constraint audit_entry_lengths
        check (length(actor_name) <= 256 and length(patient_id) <= 64 and length(subject) <= 63
               and length(detail) <= 300),
    constraint audit_entry_found_with_count
        check ((found is null) = (found_more is null) and found >= 0)
);

-- The list is read newest first, often for a time.
create index audit_entry_occurred_at on audit_entry (occurred_at);

-- Entries can be added, and never changed or removed, also not by a mistake in CareBridge or by hand in a
-- database client. A row trigger cannot see TRUNCATE, which removes rows without deleting them one by one, so a
-- statement trigger refuses that. https://www.postgresql.org/docs/16/sql-createtrigger.html
-- This does not stop the owner of the table or a superuser, who can disable the triggers or drop the table.
create function refuse_audit_change() returns trigger
    language plpgsql as $$
begin
    raise exception 'The audit trail can only be added to: % is refused', tg_op
        using errcode = 'insufficient_privilege';
end;
$$;

create trigger audit_entry_never_changes
    before update or delete on audit_entry
    for each row execute function refuse_audit_change();

create trigger audit_entry_never_emptied
    before truncate on audit_entry
    for each statement execute function refuse_audit_change();
